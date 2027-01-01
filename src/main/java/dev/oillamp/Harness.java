package dev.oillamp;

import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.cli.LampEvent;
import dev.cli.LampId;
import dev.cli.LampRunOutcome;
import dev.cli.LampProblem;
import dev.cli.LampAgentProgress;
import dev.cli.LampSubagent;

import sprouts.Tuple;

/// The agent, as a running session holds it: pi in RPC mode, in the sandbox, reached through ssh.
///
/// A session has at most one, and only the session's runs use it, one at a time, so the agent
/// never works on two things at once. pi starts with the first run and stays for the next ones.
/// A run begins a new pi conversation, named after the run, so that it starts with a clear head;
/// what it should remember from earlier runs is in the prompt. Only a question asked in a
/// conversation continues that one.
///
/// A session given a model with `--model`, or later with `oillamp agent <dir> model`, has every run answered
/// by it, in a new conversation and in an old one alike. Two things see to that:
///
/// - [#prepare] and [#useModel] write the model into pi's settings in the agent's home as pi's
///   default. pi reads its settings whenever it starts or opens a conversation, so a new
///   conversation starts on the session's model by itself.
/// - Before each run, the harness asks pi which model it is on, and tells it to switch only if
///   that is another one. pi remembers in each conversation's file which model it was on, and
///   goes back to that model when the conversation is opened again, whatever its default says;
///   without the switch an old conversation would stay on its first model. Earlier answers keep
///   the model that gave them; only the next answer comes from the session's model.
///
/// pi may know the session's model under another name than the one it was given: Eden AI names
/// a model both by its endpoints, such as `mistral/mistral-small-latest`, and by the name its
/// routing takes, such as `mistral-small-latest`, and which pi offers depends on the version of
/// pi-edenai in the sandbox. When pi refuses the model, the harness asks pi which models it
/// offers. If one is the same model under another name ([ModelNameMatchUtil]), every run of the
/// session uses that name from then on, and the session warns once (`OIL-MODEL-001`). If none is,
/// the run fails, and says which of the models pi offers are most like the one given.
///
/// A session given instructions has [#prepare] write them where pi adds them to its system
/// prompt, and [#useInstructions] writes them again when `oillamp agent <dir> instructions` gives it new
/// ones. pi reads that file whenever it starts or opens a conversation, which every run does
/// first, so new instructions hold from the next run on, in old conversations too. Both files are pi's own, in `~/.pi/agent`; [PiSetupUtil] decides what goes into them.
///
/// pi reads and writes one JSON object per line: commands on its input, and replies and events on
/// its output. Its documentation is in the sandbox, at
/// `/usr/lib/node_modules/@earendil-works/pi-coding-agent/docs/rpc.md`. pi also saves each
/// conversation in the agent's home, so the user can read a run's whole conversation there later.
final class Harness implements AutoCloseable {

    /// How long pi may take to start and to answer a command, as opposed to working on a prompt.
    private static final Duration ANSWER_TIME = Duration.ofMinutes(2);
    /// How long pi gets to wind down after it was told to stop.
    private static final Duration ABORT_TIME = Duration.ofSeconds(30);
    /// The command of oillamp's extension that moves within a conversation, and how it says it could not.
    private static final String MOVE = "oillamp-goto";
    private static final String COULD_NOT_MOVE = "oillamp: could not move: ";
    /// The command of oillamp's extension that continues a run after a failed model request, and how it says so.
    private static final String RECOVER = "oillamp-recover";
    private static final String RECOVERING = "oillamp: recovering";
    private static final String COULD_NOT_RECOVER = "oillamp: could not recover: ";
    /// The command of oillamp's extension that goes on with a run in a message to the agent, and how it says so.
    private static final String CONTINUE = "oillamp-continue";
    private static final String CONTINUING = "oillamp: continuing";
    private static final String COULD_NOT_CONTINUE = "oillamp: could not continue: ";
    /// The model requests that may fail in a row before the run fails with the last error.
    private static final int MOST_FAILURES = 3;
    private static final String PROVIDER = PiSetupUtil.PROVIDER;
    /// The tool of oillamp's extension that starts subagents, whose updates list them.
    private static final String SPAWN_AGENTS = "spawn_agents";

    private final Machine machine;
    private final LampLayout layout;
    /// The model every run is answered by, as the service names it; empty to leave it to pi.
    /// Read once at the start of each run, so a change applies from the next run on.
    private volatile Optional<String> model;
    /// Whether the model runs on this machine, so that pi must wait longer for it to begin an answer.
    private final boolean modelOnThisMachine;
    /// What pi is to add to its system prompt in this session; empty to leave pi's file alone.
    private volatile Optional<String> instructions;
    private Optional<Machine.Conversation> pi = Optional.empty();
    private int commands;
    private volatile boolean stopping;
    /// The models pi knows under another name than the session's, by the session's name: found
    /// when pi first refused one, and used for every run after.
    private final Map<String, String> piNames = new ConcurrentHashMap<>();
    /// Told what the session should hear outside a run's answer, such as a model pi knows by
    /// another name.
    private final LampEventSink report;
    /// The call of a client's tool the run in progress waits for, until it is answered.
    private volatile Optional<WaitingCall> waiting = Optional.empty();
    /// Whether the run in progress takes messages to join it, and those that wait to be sent to
    /// pi; see [#steer].
    private final Object steeringLock = new Object();
    private boolean acceptingSteers;
    private final java.util.ArrayDeque<Steer> steers = new java.util.ArrayDeque<>();

    /// A call of a client's tool that the agent waits for: what the run reported, the request of
    /// oillamp's extension that waits with it, and the answer, once a client gave one.
    private record WaitingCall(LampAgentProgress.ClientToolWaiting call, String request,
                               java.util.concurrent.CompletableFuture<ToolAnswer> answer) {}

    /// A client's answer to a call of its tool.
    private record ToolAnswer(String text, boolean failed) {}

    /// What goes with a question besides its text, as a program sent it with
    /// [dev.cli.LampPrompt]: the question's message id, the shared state the agent starts with,
    /// context, tools the client provides, the key of a new conversation, and the history of an
    /// imported one.
    ///
    /// @param text         the question as the person wrote it, which its message keeps when it has files
    /// @param files        the files that go with it, in the agent's home already
    /// @param acceptsFiles whether the agent has the tool `send_file`
    record Extras(Optional<LampId.Message> messageId, Optional<String> state, sprouts.Tuple<dev.cli.LampContext> context,
                  Optional<dev.cli.LampPrompt.ClientTools> clientTools, Optional<LampId.ConversationKey> key, dev.cli.LampConversationTags tags,
                  Optional<dev.cli.LampTranscript> history, String text, sprouts.Tuple<dev.cli.LampFile> files, boolean acceptsFiles) {
        static final Extras NONE = new Extras(Optional.empty(), Optional.empty(), sprouts.Tuple.of(dev.cli.LampContext.class),
                Optional.empty(), Optional.empty(), dev.cli.LampConversationTags.none(), Optional.empty(), "", sprouts.Tuple.of(dev.cli.LampFile.class), false);
    }

    /// Queues a message into the run in progress, if pi is taking messages for it now.
    ///
    /// Only marks it as taken: [#follow] sends it to pi on its own thread, between two events,
    /// and only while pi is still working. A message that comes as pi settles is never sent, and
    /// the caller hears so: it returns false then, and the prompt waits for a run of its own
    /// instead. Sending it straight from here could have pi queue it after its last turn, where
    /// nothing would answer it and the next conversation pi opens would take it in.
    ///
    /// @return whether the run took it; false when no run is in progress, or it is winding down
    boolean steer(String text, sprouts.Tuple<dev.cli.LampFile> files, dev.cli.LampPrompt.WhileWorking how,
                  Optional<LampId.Message> messageId) {
        if (how == dev.cli.LampPrompt.WhileWorking.QUEUE) return false;
        Steer steer = new Steer(text, files, how, messageId, new java.util.concurrent.CompletableFuture<>());
        synchronized (steeringLock) {
            if (!acceptingSteers) return false;
            steers.add(steer);
        }
        try {
            return steer.taken().get(ANSWER_TIME.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return withdrawn(steer);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException notTaken) {
            return withdrawn(steer);
        }
    }

    /// Takes `steer` back, unless [#follow] took it meanwhile.
    private boolean withdrawn(Steer steer) {
        synchronized (steeringLock) {
            steers.remove(steer);
        }
        return steer.taken().getNow(false);
    }

    /// A message for the run in progress, and whether pi got it, once [#follow] knows.
    private record Steer(String text, sprouts.Tuple<dev.cli.LampFile> files, dev.cli.LampPrompt.WhileWorking how,
                         Optional<LampId.Message> messageId, java.util.concurrent.CompletableFuture<Boolean> taken) {}

    /// Sends pi the messages that wait to join the run, while it is still working; called by
    /// [#follow] between two events. pi takes a steering message in after the tool calls in
    /// progress, and a follow-up when it would otherwise stop.
    private void sendSteers(Machine.Conversation agent, Messages messages) {
        while (true) {
            Steer next;
            synchronized (steeringLock) {
                next = steers.poll();
            }
            if (next == null) return;
            try {
                announceId(agent, next);
                ObjectNode command = command(next.how() == dev.cli.LampPrompt.WhileWorking.FOLLOW_UP ? "follow_up" : "steer")
                        .put("message", next.text());
                addPictures(command, next.files());
                send(agent, command);
                messages.steered(next);
                next.taken().complete(true);
            } catch (IOException gone) {
                next.taken().complete(false);
            }
        }
    }

    /// Tells oillamp's extension which id the next message to the agent is saved under.
    private void announceId(Machine.Conversation agent, Steer steer) throws IOException {
        send(agent, command("prompt").put("message", "/oillamp-message-id "
                + steer.messageId().map(LampId.Message::value).orElse("-")));
    }

    /// pi settled with messages it was sent to join the run but never started: they came after its
    /// last look at its queue. They are taken out of pi's queue, and the run goes on with them, in
    /// the order they were sent: the first starts a turn through oillamp's extension, and the
    /// others join that turn as before.
    ///
    /// @return why the run could not go on with them, or empty once it does
    private Optional<String> goOnWith(Machine.Conversation agent, java.util.List<Steer> undelivered, Instant deadline,
                                      BooleanSupplier cancelled) throws IOException, InterruptedException {
        // pi keeps them queued, and would give them to the next conversation it opens.
        answer(agent, command("clear_queue"), deadline, cancelled);
        Steer first = undelivered.getFirst();
        // The extension still holds the ids it was told for them, in this order.
        ObjectNode argument = JsonUtil.object().put("text", first.text());
        addPictures(argument, first.files());
        Optional<String> couldNot = extensionCommand(agent, CONTINUE, argument.toString(), CONTINUING, COULD_NOT_CONTINUE, deadline, cancelled);
        if (couldNot.isPresent()) return couldNot;
        for (Steer steer : undelivered.subList(1, undelivered.size())) {
            ObjectNode command = command(steer.how() == dev.cli.LampPrompt.WhileWorking.FOLLOW_UP ? "follow_up" : "steer")
                    .put("message", steer.text());
            addPictures(command, steer.files());
            send(agent, command);
        }
        return Optional.empty();
    }

    /// Stops taking messages for the run: those not yet sent to pi wait for runs of their own.
    private void stopAcceptingSteers() {
        synchronized (steeringLock) {
            acceptingSteers = false;
            for (Steer left; (left = steers.poll()) != null; ) left.taken().complete(false);
        }
    }

    /// The call of a client's tool the run in progress waits for, if any.
    Optional<LampAgentProgress.ClientToolWaiting> toolCallWaiting() {
        return waiting.filter(call -> !call.answer().isDone()).map(WaitingCall::call);
    }

    /// Gives the agent a client's answer to the call `toolCallId` it waits for.
    Result<LampId.ToolCall> answerToolCall(LampId.ToolCall toolCallId, String text, boolean failed) {
        Optional<WaitingCall> now = waiting;
        if (now.isEmpty() || !now.get().call().toolCallId().equals(toolCallId))
            return Result.err(ProblemCatalogUtil.noToolCallWaiting(toolCallId, "the agent waits for no such call"));
        if (!now.get().answer().complete(new ToolAnswer(text, failed)))
            return Result.err(ProblemCatalogUtil.noToolCallWaiting(toolCallId, "it was answered already, or stopped waiting"));
        return Result.ok(toolCallId);
    }

    Harness(Machine machine, LampLayout layout, Optional<String> model, boolean modelOnThisMachine,
            Optional<String> instructions, LampEventSink report) {
        this.machine = machine;
        this.layout = layout;
        this.model = model;
        this.modelOnThisMachine = modelOnThisMachine;
        this.instructions = instructions;
        this.report = report;
    }

    /// The model the next run is answered by; empty when the session leaves it to pi.
    Optional<String> model() { return model; }

    /// Writes the session's instructions and model into pi's files in the agent's home, before
    /// the first run starts pi: the instructions into `APPEND_SYSTEM.md`, replacing what was
    /// there, and the model as pi's default into `settings.json`, keeping its other settings. A
    /// session without instructions, or without a model, leaves that file as it is.
    ///
    /// Called once the sandbox is up, not before: the sandbox's first start copies pi's settings
    /// from the image into the agent's home, but only where the home has no such file yet, so a
    /// settings file written before then would keep pi from loading its extensions.
    ///
    /// @param report told what was written, and, as a warning, what was not and why. The session
    ///               goes on either way
    void prepare(LampEventSink report) {
        writeInstructions(report);
        writeDefaultModel(report);
        writeSkillDirectories(report);
    }

    /// Adds the agent's own skills directory, `~/.genie/skills`, and that of the pulled skills to the
    /// skills pi loads, in its settings, keeping everything else in them. Settings that list both
    /// already are left alone, and so are settings that are not there: written now, a file with only
    /// this in it would keep the sandbox's next start from copying pi's settings in from the image,
    /// with the packages pi needs.
    ///
    /// One at a time with [#writeDefaultModel], which reads and writes the same file.
    private synchronized void writeSkillDirectories(LampEventSink report) {
        Path home = layout.agentDir();
        Path file = layout.piSettings();
        String withoutIt = "pi does not load the skills in " + String.join(" and ", PiSetupUtil.SKILL_DIRECTORIES);
        try {
            Optional<String> merged = FilesystemUtil.readInAgentHome(home, home.relativize(file))
                    .flatMap(PiSetupUtil::withSkillDirectories);
            if (merged.isEmpty()) return;
            FilesystemUtil.writeInAgentHome(home, home.relativize(file), merged.get(), PosixMode.PUBLIC_FILE);
            report.accept(new LampEvent.Info("agent", "pi loads skills from "
                    + String.join(" and ", PiSetupUtil.SKILL_DIRECTORIES) + " (" + file + ")"));
        } catch (FilesystemUtil.LinkInAgentHome link) {
            report.accept(new LampEvent.Warning(ProblemCatalogUtil.agentFileBehindALink(file, link.link(), withoutIt)));
        } catch (IOException failed) {
            report.accept(new LampEvent.Warning(
                    ProblemCatalogUtil.agentFileNotWritten(file, ProblemCatalogUtil.reason(failed), withoutIt)));
        }
    }

    /// Has pi add `text` to its system prompt from the next run on, in place of the session's
    /// instructions so far. The run in progress, if any, keeps the instructions it started with.
    ///
    /// @param report as for [#prepare]
    void useInstructions(String text, LampEventSink report) {
        this.instructions = Optional.of(text);
        writeInstructions(report);
    }

    /// Writes the session's instructions, as they are now, into pi's instructions file; without
    /// instructions, leaves it alone. One at a time, and with what [#instructions] holds when
    /// its turn comes, for the reason [#writeDefaultModel] gives.
    private synchronized void writeInstructions(LampEventSink report) {
        Optional<String> now = instructions;
        if (now.isEmpty()) return;
        String text = now.get();
        changeInAgentHome(layout.piInstructions(),
                "pi works without the instructions this session was given",
                "pi adds the session's instructions to its system prompt", report, (home, relative) -> {
                    FilesystemUtil.writeInAgentHome(home, relative, text, PosixMode.PUBLIC_FILE);
                    return Optional.empty();
                });
    }

    /// How a run ended, the agent's last message, and the conversation it happened in.
    ///
    /// @param conversation pi's id for the conversation, when pi said which it was
    record Answer(LampRunOutcome outcome, String text, Optional<String> conversation) {
        Answer(LampRunOutcome outcome, String text) { this(outcome, text, Optional.empty()); }
        Answer in(Optional<String> conversation) { return new Answer(outcome, text, conversation); }
    }

    /// Where a question goes, when it is not a new conversation.
    ///
    /// @param file   the conversation's file, relative to the agent's home
    /// @param moveTo the message to move to first: after a message of the agent's, the message to
    ///               the agent continues after it; at a message to the agent, it is sent instead
    ///               of that one. Empty to continue where the conversation stands
    record Target(String file, Optional<LampId.Message> moveTo) {
        Target {
            if (!file.startsWith(".pi/agent/sessions/") || file.contains("..") || file.contains("\n"))
                throw new IllegalArgumentException("not one of pi's conversations: " + file);
        }
    }

    /// Gives pi `prompt`, in a new conversation or where `target` says, and waits until it is
    /// done, `limit` has passed, or [#stop] was called. Called by one thread at a time.
    ///
    /// @param name what a new conversation is called in pi's list, such as `run-12 (job-3)`; empty
    ///             to leave it to be known by its first question
    /// @param extras    what goes with the question besides its text
    /// @param cancelled whether someone cancelled this run; asked again and again while it lasts
    /// @param progress told what the agent does, as it does it
    Answer run(Optional<String> name, String prompt, Duration limit, Optional<Target> target, Extras extras,
               BooleanSupplier cancelled, Consumer<LampAgentProgress> progress) {
        if (stopping) return new Answer(LampRunOutcome.INTERRUPTED, "the session was ending, so the agent was not woken");
        // A call an earlier run waited for, whose pi ended before it was answered, is gone with it.
        waiting = Optional.empty();
        try {
            Machine.Conversation agent = started();
            if (extras.history().isPresent() && target.isEmpty()) {
                Optional<String> imported = imported(extras.history().get());
                if (imported.isEmpty()) return failed("the conversation to import could not be written into the agent's home");
                target = Optional.of(new Target(imported.get(), Optional.empty()));
            }
            if (target.isEmpty()) {
                if (!accepted(answer(agent, command("new_session"))))
                    return failed("pi would not start a new conversation");
                if (name.isPresent()) send(agent, command("set_session_name").put("name", name.get()));
            } else {
                if (!accepted(answer(agent, command("switch_session").put("sessionPath", "/home/agent/" + target.get().file()))))
                    return failed("pi could not open the conversation " + target.get().file());
                if (target.get().moveTo().isPresent()) {
                    Optional<String> couldNot = moveTo(agent, target.get().moveTo().get());
                    if (couldNot.isPresent()) return failed("pi could not go to message " + target.get().moveTo().get() + ": " + couldNot.get());
                }
            }
            Optional<JsonNode> state = answer(agent, command("get_state"));
            Optional<String> conversation = state
                    .map(s -> s.path("data").path("sessionId").asText("")).filter(id -> !id.isEmpty());
            conversation.ifPresent(id -> progress.accept(new LampAgentProgress.ConversationOpened(new dev.cli.LampId.Conversation.Full(id))));
            Optional<String> wanted = model;
            if (wanted.isPresent()) {
                Optional<String> couldNot = switchModel(agent, state, wanted.get());
                if (couldNot.isPresent())
                    return failed("pi could not switch to the model " + wanted.get() + ": " + couldNot.get()).in(conversation);
            }
            if (cancelled.getAsBoolean()) return new Answer(LampRunOutcome.CANCELLED, "").in(conversation);
            String prefix = "m" + java.util.HexFormat.of().toHexDigits(java.util.concurrent.ThreadLocalRandom.current().nextInt());
            Optional<String> couldNotBegin = begin(agent, prefix, extras);
            if (couldNotBegin.isPresent()) return failed("pi could not begin the run: " + couldNotBegin.get()).in(conversation);
            ObjectNode ask = command("prompt").put("message", prompt);
            addPictures(ask, extras.files());
            if (!accepted(answer(agent, ask))) return failed("pi did not accept the prompt").in(conversation);
            return follow(agent, machine.now().plus(limit), cancelled, progress, prefix, extras).in(conversation);
        } catch (EOFException ended) {
            return failed("pi ended" + pi.map(p -> p.errorOutput().isBlank() ? "" : ": " + p.errorOutput().strip()).orElse(""));
        } catch (IOException e) {
            return failed("pi could not be reached: " + ProblemCatalogUtil.reason(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Answer(LampRunOutcome.INTERRUPTED, "");
        }
    }

    /// Adds the pictures among `files` to the prompt, for the model to see. pi makes a large picture
    /// smaller, leaves out one it cannot decode, and tells a model that cannot see pictures that one was
    /// left out (pi 1.10: `_normalizePromptImages` in `core/agent-session.js`,
    /// `downgradeUnsupportedImages` in pi-ai's `api/transform-messages.js`).
    private void addPictures(ObjectNode ask, sprouts.Tuple<dev.cli.LampFile> files) {
        for (dev.cli.LampFile file : files)
            AttachmentUtil.picture(layout, file).ifPresent(picture -> ask.withArray("images").addObject()
                    .put("type", "image").put("data", picture.base64()).put("mimeType", picture.mediaType()));
    }

    /// Reads what pi reports until it has settled: it has finished, including any retries and
    /// follow-ups of its own. Tells it to stop when the time is up or the session is ending.
    private Answer follow(Machine.Conversation agent, Instant deadline, BooleanSupplier cancelled,
                          Consumer<LampAgentProgress> progress, String prefix, Extras extras) throws IOException, InterruptedException {
        Messages messages = new Messages(prefix, extras, progress);
        synchronized (steeringLock) {
            acceptingSteers = true;
        }
        // pi is busy from here on: the prompt was accepted, and only `agent_settled` says it is done.
        boolean piWorks = true;
        try {
        String said = "";
        String stopReason = "";
        String error = "";
        int failures = 0;
        Optional<LampRunOutcome> stoppedBecause = Optional.empty();
        Instant giveUp = Instant.MAX;
        while (true) {
            Instant now = machine.now();
            boolean cancel = cancelled.getAsBoolean();
            if (stoppedBecause.isEmpty() && (stopping || cancel || now.isAfter(deadline))) {
                stoppedBecause = stoppedOutcome(stopping, cancel, now.isAfter(deadline));
                stopAcceptingSteers();
                // Otherwise pi goes on with queued steering messages after the abort.
                send(agent, command("clear_queue"));
                send(agent, command("abort"));
                giveUp = now.plus(ABORT_TIME);
                // A client tool's call that waits would keep its tool from returning.
                Optional<WaitingCall> unanswered = waiting;
                waiting = Optional.empty();
                if (unanswered.isPresent()) {
                    unanswered.get().answer().complete(new ToolAnswer("the run was stopped", true));
                    send(agent, JsonUtil.object().put("type", "extension_ui_response")
                            .put("id", unanswered.get().request()).put("cancelled", true));
                }
            }
            Optional<WaitingCall> call = waiting;
            if (call.isPresent() && stoppedBecause.isEmpty()) {
                if (!call.get().answer().isDone() && now.isAfter(call.get().call().answerBy()))
                    call.get().answer().complete(new ToolAnswer("the client did not answer in time, by "
                            + call.get().call().answerBy() + "; go on without its answer", true));
                if (call.get().answer().isDone()) {
                    waiting = Optional.empty();
                    ToolAnswer given = call.get().answer().join();
                    send(agent, JsonUtil.object().put("type", "extension_ui_response").put("id", call.get().request())
                            .put("value", JsonUtil.object().put("text", given.text()).put("failed", given.failed()).toString()));
                }
            }
            if (now.isAfter(giveUp)) {
                // pi did not stop when asked, so it is ended; the next run starts a new one.
                close();
                break;
            }
            if (piWorks && stoppedBecause.isEmpty()) sendSteers(agent, messages);
            Optional<String> line = agent.receive(Duration.ofSeconds(1));
            if (line.isEmpty()) continue;
            Optional<JsonNode> record = JsonUtil.parse(line.get());
            if (record.isEmpty()) continue;
            JsonNode event = record.get();
            try {
                messages.heard(event);
            } catch (IllegalArgumentException unusable) {
                // An id pi gave that no message or tool call could have: the event is left out.
            }
            switch (event.path("type").asText()) {
                case "message_end" -> {
                    JsonNode message = event.path("message");
                    if (message.path("role").asText().equals("assistant")) {
                        String text = text(message.path("content"));
                        if (!text.isBlank()) said = text;
                        stopReason = message.path("stopReason").asText();
                        error = message.path("errorMessage").asText("");
                        if (!stopReason.equals("error")) failures = 0;
                    }
                }
                case "auto_retry_start" -> progress.accept(new LampAgentProgress.Retrying(
                        event.path("attempt").asInt(), event.path("maxAttempts").asInt(), event.path("errorMessage").asText()));
                case "extension_ui_request" -> {
                    if (event.path("method").asText().equals("input") && event.path("title").asText().startsWith(CLIENT_TOOL))
                        clientToolCalled(agent, event, deadline, extras, progress);
                    else declineDialog(agent, event);
                }
                case "agent_settled" -> {
                    piWorks = false;
                    java.util.List<Steer> undelivered = messages.undelivered();
                    if (!undelivered.isEmpty() && stoppedBecause.isEmpty()
                            && stoppedOutcome(stopping, cancelled.getAsBoolean(), machine.now().isAfter(deadline)).isEmpty()) {
                        Optional<String> couldNot = goOnWith(agent, undelivered, deadline, cancelled);
                        if (couldNot.isEmpty()) {
                            piWorks = true;
                            stopReason = "";
                            error = "";
                            failures = 0;
                            continue;
                        }
                        report.accept(new LampEvent.Warning(ProblemCatalogUtil.runFailed("the run in progress",
                                "a message sent to it while it ended did not reach the agent: " + couldNot.get())));
                    }
                    // From here on pi takes no more messages into this run: a retry below starts a
                    // turn of its own, without the person's.
                    stopAcceptingSteers();
                    if (stoppedBecause.isPresent())
                        return answer(stoppedBecause, stopReason, said, error);
                    Optional<LampRunOutcome> stopped = stoppedOutcome(stopping, cancelled.getAsBoolean(), machine.now().isAfter(deadline));
                    if (stopped.isPresent())
                        return answer(stopped, stopReason, said, error);
                    if (!stopReason.equals("error") || ++failures >= MOST_FAILURES)
                        return answer(stoppedBecause, stopReason, said, error);
                    String why = error.isBlank() ? "the model failed" : error;
                    // pi asked several times already, waiting longer each time, and there is nothing
                    // the agent could do differently: no request reached a model. A service on the
                    // web can be back in a moment, as when the computer changes its network, so
                    // for that one the further attempts go on.
                    if (modelOnThisMachine && why.contains(Egress.CANNOT_REACH_THE_MODEL_SERVICE)) return answer(stoppedBecause, stopReason, said, error);
                    progress.accept(new LampAgentProgress.Retrying(failures, MOST_FAILURES, why));
                    if (exceedsContext(why)) answer(agent, command("compact"), deadline, cancelled);
                    if (stoppedOutcome(stopping, cancelled.getAsBoolean(), machine.now().isAfter(deadline)).isPresent()) continue;
                    Optional<String> couldNot = extensionCommand(agent, RECOVER,
                            JsonUtil.object().put("text", recoveryPrompt(why)).toString(), RECOVERING, COULD_NOT_RECOVER,
                            deadline, cancelled);
                    if (stoppedOutcome(stopping, cancelled.getAsBoolean(), machine.now().isAfter(deadline)).isPresent()) continue;
                    if (couldNot.isPresent()) return answer(stoppedBecause, stopReason, said, error);
                    stopReason = "";
                    error = "";
                }
                default -> { }
            }
        }
        return answer(stoppedBecause, stopReason, said, error);
        } finally {
            stopAcceptingSteers();
        }
    }

    /// oillamp's extension calls a client's tool by asking for input with this title, followed by
    /// the call as JSON: `{"toolCallId":…,"toolName":…}`. The answer goes back as the input, as JSON:
    /// `{"text":…,"failed":…}`.
    private static final String CLIENT_TOOL = "oillamp-client-tool:";
    /// The command of oillamp's extension that prepares pi for the next prompt, and what it says.
    private static final String BEGIN = "oillamp-begin";
    private static final String BEGAN = "oillamp: began";
    private static final String COULD_NOT_BEGIN = "oillamp: could not begin: ";

    /// The agent called a client's tool: the run says so, and waits for a client's answer.
    private void clientToolCalled(Machine.Conversation agent, JsonNode request, Instant deadline, Extras extras,
                                  Consumer<LampAgentProgress> progress) throws IOException {
        JsonNode call = JsonUtil.parse(request.path("title").asText().substring(CLIENT_TOOL.length())).orElse(JsonUtil.object());
        Instant answerBy = machine.now().plus(extras.clientTools().map(dev.cli.LampPrompt.ClientTools::answerWithin).orElse(Duration.ofMinutes(10)));
        if (answerBy.isAfter(deadline)) answerBy = deadline;
        LampId.ToolCall id;
        try {
            id = new LampId.ToolCall(call.path("toolCallId").asText());
        } catch (IllegalArgumentException notAnId) {
            // No client could name this call, so none can answer it: the tool fails at once.
            declineDialog(agent, request);
            return;
        }
        LampAgentProgress.ClientToolWaiting waits = new LampAgentProgress.ClientToolWaiting(id, call.path("toolName").asText(), answerBy);
        waiting = Optional.of(new WaitingCall(waits, request.path("id").asText(), new java.util.concurrent.CompletableFuture<>()));
        progress.accept(waits);
    }

    /// Prepares pi for the next prompt through oillamp's extension: the ids its messages get, and
    /// what goes with the question.
    ///
    /// @return why it could not, or empty once it has
    private Optional<String> begin(Machine.Conversation agent, String prefix, Extras extras) throws IOException, InterruptedException {
        ObjectNode begin = JsonUtil.object().put("prefix", prefix);
        extras.messageId().ifPresent(id -> begin.put("questionId", id.value()));
        extras.state().ifPresent(state -> begin.put("state", state));
        extras.key().ifPresent(key -> begin.put("key", key.value()));
        if (!extras.tags().isEmpty()) extras.tags().asMap().forEach(begin.putObject("tags")::put);
        var context = begin.putArray("context");
        for (dev.cli.LampContext one : extras.context()) context.addObject().put("description", one.description()).put("value", one.value());
        var tools = begin.putArray("clientTools");
        for (dev.cli.LampClientTool tool : extras.clientTools().map(dev.cli.LampPrompt.ClientTools::tools).orElse(sprouts.Tuple.of(dev.cli.LampClientTool.class)))
            tools.addObject().put("name", tool.name()).put("description", tool.description())
                 .set("parameters", JsonUtil.parse(tool.parametersJson()).orElse(JsonUtil.object()));
        if (!extras.files().isEmpty()) {
            begin.put("questionText", extras.text());
            begin.set("questionFiles", PiConversationImportUtil.asJson(extras.files()));
        }
        begin.put("acceptsFiles", extras.acceptsFiles());
        return extensionCommand(agent, BEGIN, begin.toString(), BEGAN, COULD_NOT_BEGIN);
    }

    /// Runs a command of oillamp's extension, which says with a notification when it is done.
    ///
    /// @return why it could not, or empty once it is done
    private Optional<String> extensionCommand(Machine.Conversation agent, String name, String argument, String done, String couldNot)
            throws IOException, InterruptedException {
        return extensionCommand(agent, name, argument, done, couldNot, Instant.MAX, () -> false);
    }

    private Optional<String> extensionCommand(Machine.Conversation agent, String name, String argument, String done, String couldNot,
                                              Instant limit, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        Optional<JsonNode> commands = answer(agent, command("get_commands"), limit, cancelled);
        boolean known = false;
        for (JsonNode command : commands.map(reply -> reply.path("data").path("commands")).orElse(JsonUtil.object()))
            known |= command.path("name").asText().equals(name);
        if (!known) return Optional.of("pi does not have oillamp's extension; start the session again to add it");
        send(agent, command("prompt").put("message", "/" + name + " " + argument));
        Instant deadline = machine.now().plus(ANSWER_TIME);
        if (limit.isBefore(deadline)) deadline = limit;
        while (machine.now().isBefore(deadline) && !stopping && !cancelled.getAsBoolean()) {
            Optional<String> line = agent.receive(Duration.ofSeconds(1));
            if (line.isEmpty()) continue;
            Optional<JsonNode> record = JsonUtil.parse(line.get());
            if (record.isEmpty() || !record.get().path("type").asText().equals("extension_ui_request")) continue;
            String message = record.get().path("message").asText();
            if (message.equals(done)) return Optional.empty();
            if (message.startsWith(couldNot)) return Optional.of(message.substring(couldNot.length()));
            declineDialog(agent, record.get());
        }
        return Optional.of("pi did not say it had done it");
    }

    /// Writes `history` into a new conversation file of pi's, as pi writes one, and returns where,
    /// relative to the agent's home. Each message keeps its id as `oillampId`, so that the
    /// transcript reads it back.
    private Optional<String> imported(dev.cli.LampTranscript history) {
        String id = java.util.UUID.randomUUID().toString();
        Instant now = machine.now();
        String relative = PiConversationImportUtil.FOLDER + "/" + now.toString().replace(':', '-') + "_" + id + ".jsonl";
        try {
            FilesystemUtil.writeInAgentHome(layout.agentDir(), Path.of(relative),
                    PiConversationImportUtil.lines(id, now, history), PosixMode.PUBLIC_FILE);
            return Optional.of(relative);
        } catch (IOException failed) {
            report.accept(new LampEvent.Warning(ProblemCatalogUtil.agentFileNotWritten(layout.agentDir().resolve(relative),
                    ProblemCatalogUtil.reason(failed), "the conversation was not imported")));
            return Optional.empty();
        }
    }

    /// Turns what pi reports about its messages into the run's message events, with the ids
    /// oillamp's extension gives the same messages: each message, in the order pi starts them,
    /// is `<prefix>-<n>` from 1 on, except that the run's question, the first message, has the id
    /// the client gave it, if any. The extension counts the same way, and writes each id into the
    /// message as pi saves it.
    private static final class Messages {
        private final String prefix;
        private final Extras extras;
        private final Consumer<LampAgentProgress> progress;
        private int count;
        /// The messages sent to pi to join the run that it has not yet started, oldest first.
        private final java.util.ArrayDeque<Steer> inFlight = new java.util.ArrayDeque<>();
        private LampId.Message current = new LampId.Message("none");
        private String currentRole = "";
        private final Map<Integer, LampId.ToolCall> callsByBlock = new java.util.HashMap<>();
        private final Map<LampId.ToolCall, String> toolsByCall = new java.util.HashMap<>();

        Messages(String prefix, Extras extras, Consumer<LampAgentProgress> progress) {
            this.prefix = prefix;
            this.extras = extras;
            this.progress = progress;
        }

        /// `steer` was sent to pi: the next message to the agent that pi starts is it, with the
        /// client's id when it gave one.
        void steered(Steer steer) { inFlight.add(steer); }

        /// The messages sent to pi to join the run that it did not start, oldest first.
        java.util.List<Steer> undelivered() { return java.util.List.copyOf(inFlight); }

        void heard(JsonNode event) {
            JsonNode message = event.path("message");
            String role = message.path("role").asText();
            switch (event.path("type").asText()) {
                case "message_start" -> {
                    if (!Set.of("user", "assistant", "toolResult").contains(role)) return;
                    count++;
                    if (count == 1 && role.equals("user") && extras.messageId().isPresent()) {
                        current = extras.messageId().get();
                    } else if (role.equals("user") && count > 1 && !inFlight.isEmpty()) {
                        Optional<LampId.Message> given = inFlight.poll().messageId();
                        current = given.orElseGet(() -> new LampId.Message(prefix + "-" + count));
                    } else {
                        current = new LampId.Message(prefix + "-" + count);
                    }
                    currentRole = role;
                    callsByBlock.clear();
                    switch (role) {
                        // With files, pi's message also lists them for the agent, and says what pi did to
                        // pictures.
                        case "user" -> progress.accept(count == 1 && !extras.files().isEmpty()
                                ? new LampAgentProgress.MessageToAgent(current, extras.text(), extras.files())
                                : new LampAgentProgress.MessageToAgent(current, text(message.path("content"))));
                        case "assistant" -> progress.accept(new LampAgentProgress.MessageFromAgentStarted(current));
                        default -> { }
                    }
                }
                case "message_update" -> {
                    if (!currentRole.equals("assistant")) return;
                    JsonNode update = event.path("assistantMessageEvent");
                    int block = update.path("contentIndex").asInt(-1);
                    switch (update.path("type").asText()) {
                        case "text_delta" -> progress.accept(new LampAgentProgress.MessageFromAgentText(current, update.path("delta").asText()));
                        case "thinking_delta" -> progress.accept(new LampAgentProgress.ReasoningText(current, update.path("delta").asText()));
                        case "toolcall_start" -> {
                            LampId.ToolCall call = new LampId.ToolCall(update.path("id").asText());
                            callsByBlock.put(block, call);
                            toolsByCall.put(call, update.path("toolName").asText());
                            progress.accept(new LampAgentProgress.ToolCallStarted(call, update.path("toolName").asText(), current));
                        }
                        case "toolcall_delta" -> {
                            LampId.ToolCall call = callsByBlock.get(block);
                            if (call != null) progress.accept(new LampAgentProgress.ToolCallArguments(call, update.path("delta").asText()));
                        }
                        case "toolcall_end" -> {
                            JsonNode call = update.path("toolCall");
                            JsonNode arguments = call.path("arguments");
                            LampId.ToolCall id = new LampId.ToolCall(call.path("id").asText());
                            progress.accept(new LampAgentProgress.ToolCallEnded(current, new dev.cli.LampToolCall(id,
                                    call.path("name").asText(toolsByCall.getOrDefault(id, "")),
                                    arguments.isObject() ? arguments.toString() : "{}")));
                        }
                        default -> { }
                    }
                }
                case "message_end" -> {
                    switch (role) {
                        case "assistant" -> {
                            String stop = message.path("stopReason").asText();
                            boolean failed = stop.equals("error") || stop.equals("aborted");
                            String error = message.path("errorMessage").asText("");
                            progress.accept(new LampAgentProgress.MessageFromAgentEnded(current,
                                    failed ? Optional.of(error.isBlank() ? (stop.equals("aborted") ? "the answer was stopped" : "the model failed") : error)
                                           : Optional.empty(),
                                    Optional.of(message.path("model").asText("")).filter(model -> !model.isBlank())));
                        }
                        case "toolResult" -> progress.accept(new LampAgentProgress.ToolResult(current,
                                new LampId.ToolCall(message.path("toolCallId").asText()), text(message.path("content")), message.path("isError").asBoolean(false), filesSent(message)));
                        default -> { }
                    }
                    currentRole = "";
                }
                // The subagents of a spawn_agents call, which oillamp's extension reports with
                // each change; see src/main/resources/agent/oillamp-subagents.js.
                case "tool_execution_update" -> {
                    if (!event.path("toolName").asText("").equals(SPAWN_AGENTS)) return;
                    Optional<Tuple<LampSubagent>> subagents = subagents(event.path("partialResult").path("details").path("oillampSubagents"));
                    if (subagents.isPresent())
                        progress.accept(new LampAgentProgress.SubagentsChanged(new LampId.ToolCall(event.path("toolCallId").asText()), subagents.get()));
                }
                case "tool_execution_end" -> {
                    String tool = event.path("toolName").asText("");
                    JsonNode state = event.path("result").path("details").path("state");
                    if (tool.equals("replace_shared_state") && !event.path("isError").asBoolean(false) && state.isTextual())
                        progress.accept(new LampAgentProgress.StateChanged(state.asText()));
                }
                default -> { }
            }
        }
    }

    /// The subagents in the details of a `spawn_agents` update, as the extension lists them; empty
    /// when there is no such list. One the list describes in a way oillamp does not know, as an
    /// extension the agent changed might, is left out.
    private static Optional<Tuple<LampSubagent>> subagents(JsonNode list) {
        if (!list.isArray()) return Optional.empty();
        Tuple<LampSubagent> subagents = Tuple.of(LampSubagent.class);
        for (JsonNode agent : list) {
            try {
                String error = agent.path("error").asText("");
                subagents = subagents.add(new LampSubagent(
                        agent.path("name").asText(""),
                        LampSubagent.State.valueOf(agent.path("state").asText("").toUpperCase(java.util.Locale.ROOT)),
                        agent.path("lastTool").asText(""),
                        Math.max(0, agent.path("turns").asInt(0)),
                        Math.max(0, agent.path("tokens").asLong(0)),
                        error.isBlank() ? Optional.empty() : Optional.of(error)));
            } catch (IllegalArgumentException unknown) {
                // left out, as said above
            }
        }
        return Optional.of(subagents);
    }

    /// The file the agent sent, in the result of its tool `send_file`, which is the extension's. Another
    /// tool's result has none, whatever it says.
    private static sprouts.Tuple<dev.cli.LampFile> filesSent(JsonNode result) {
        sprouts.Tuple<dev.cli.LampFile> none = sprouts.Tuple.of(dev.cli.LampFile.class);
        JsonNode file = result.path("details").path("oillampFile");
        if (!result.path("toolName").asText().equals(PromptCheckUtil.SEND_FILE) || result.path("isError").asBoolean(false) || !file.isObject()) return none;
        try {
            return none.add(new dev.cli.LampFile(new LampId.File(file.path("id").asText()), file.path("mediaType").asText("")));
        } catch (IllegalArgumentException notAFile) {
            return none;
        }
    }

    private static final java.util.regex.Pattern CONTEXT_TOO_LONG = java.util.regex.Pattern.compile(
            "context[_ ]length|context window|context overflow|model_context_window_exceeded"
          + "|too many tokens|prompt (?:is )?too long|prompt exceeds max length|maximum prompt length"
          + "|input is too long|reduce the length of the messages|token limit exceeded"
          + "|input token count.*exceeds the maximum|exceeds (?:the )?(?:model'?s )?maximum context length"
          + "|exceeds the limit of \\d+|request_too_large",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    /// Whether a model service's `error` says the request was longer than the model's context allows.
    private static boolean exceedsContext(String error) {
        return CONTEXT_TOO_LONG.matcher(error).find();
    }

    /// What the agent is told, unseen by the person, after a request to the model failed.
    private static String recoveryPrompt(String error) {
        return "The last request to the model failed with this error:\n\n" + error
             + "\n\nContinue the task from where you left off, and adjust your next step so that the request does not fail the same way.";
    }

    private static Optional<LampRunOutcome> stoppedOutcome(boolean stopping, boolean cancelled, boolean timedOut) {
        if (stopping) return Optional.of(LampRunOutcome.INTERRUPTED);
        if (cancelled) return Optional.of(LampRunOutcome.CANCELLED);
        if (timedOut) return Optional.of(LampRunOutcome.TIMED_OUT);
        return Optional.empty();
    }

    private static Answer answer(Optional<LampRunOutcome> stoppedBecause, String stopReason, String said, String error) {
        if (stoppedBecause.isPresent()) return new Answer(stoppedBecause.get(), said);
        if (stopReason.equals("error") || stopReason.equals("aborted"))
            return new Answer(LampRunOutcome.FAILED, error.isBlank() ? said : said.isBlank() ? error : said + "\n\n" + error);
        return new Answer(LampRunOutcome.FINISHED, said);
    }

    /// An extension in the sandbox asked a question, such as "allow this command?". Nobody is
    /// there to answer during a run, and pi would wait for the answer forever, so it is declined.
    private void declineDialog(Machine.Conversation agent, JsonNode request) throws IOException {
        String method = request.path("method").asText();
        if (!Set.of("select", "confirm", "input", "editor").contains(method)) return;
        send(agent, JsonUtil.object().put("type", "extension_ui_response")
                .put("id", request.path("id").asText()).put("cancelled", true));
    }

    /// Has every run from the next one on answered by `model`, and writes it as pi's default, so
    /// that a new conversation starts on it. The run in progress, if any, keeps the model it
    /// started with.
    ///
    /// @param report as for [#prepare]
    void useModel(String model, LampEventSink report) {
        this.model = Optional.of(model);
        writeDefaultModel(report);
    }

    /// Writes the session's model, as it is now, as pi's default into its settings, keeping
    /// everything else in them; without a model, leaves them alone.
    ///
    /// [#prepare] runs as the sandbox comes up, and [#useModel] whenever `oillamp agent <dir> model` asks, on
    /// another thread, so the two can overlap. Each reads the settings, changes them and writes
    /// them back, so this is one at a time, and writes [#model] as it is when its turn comes, not
    /// the model its caller had: whichever write comes last then holds the newest model, and an
    /// older one cannot land on top of it. The overlap cannot be made to happen on purpose in a
    /// scenario, since both sides run inside the engine, so it is not one.
    private synchronized void writeDefaultModel(LampEventSink report) {
        Optional<String> now = model;
        if (now.isEmpty()) return;
        String id = piNames.getOrDefault(now.get(), now.get());
        changeInAgentHome(layout.piSettings(),
                "pi starts a new conversation on its own default model; each run still switches it to "
              + id + " first, which costs an entry in the conversation's file",
                "pi starts new conversations on " + id, report, (home, relative) -> {
                    Optional<String> merged = PiSetupUtil.withDefaultModel(FilesystemUtil.readInAgentHome(home, relative), id, modelOnThisMachine);
                    if (merged.isEmpty()) return Optional.of("it holds something other than a JSON object, which pi cannot read either");
                    FilesystemUtil.writeInAgentHome(home, relative, merged.get(), PosixMode.PUBLIC_FILE);
                    return Optional.empty();
                });
    }

    /// A change to a file in the agent's home.
    @FunctionalInterface
    private interface AgentFileChange {
        /// @param home     the agent's home
        /// @param relative the file, relative to it
        /// @return why the file was left alone; empty once it is written
        Optional<String> make(Path home, Path relative) throws IOException;
    }

    /// Makes `change` to `file` in the agent's home, and reports how it went: what was written,
    /// or, as a warning, why not. A link on the way is never followed.
    ///
    /// @param withoutIt what the session does when the file was not written
    /// @param done      what the session says once it is written
    private void changeInAgentHome(Path file, String withoutIt, String done, LampEventSink report,
                                   AgentFileChange change) {
        Path home = layout.agentDir();
        Optional<LampProblem> problem;
        try {
            problem = change.make(home, home.relativize(file))
                    .map(why -> ProblemCatalogUtil.agentFileNotWritten(file, why, withoutIt));
        } catch (FilesystemUtil.LinkInAgentHome link) {
            problem = Optional.of(ProblemCatalogUtil.agentFileBehindALink(file, link.link(), withoutIt));
        } catch (IOException failed) {
            problem = Optional.of(ProblemCatalogUtil.agentFileNotWritten(file, ProblemCatalogUtil.reason(failed), withoutIt));
        }
        report.accept(problem.<LampEvent>map(LampEvent.Warning::new)
                             .orElseGet(() -> new LampEvent.Info("agent", done + " (" + file + ")")));
    }

    /// Asks the current run to stop, and every later one not to start: the session is ending.
    void stop() { stopping = true; }


    /// Ends pi, if it runs.
    @Override public void close() {
        pi.ifPresent(Machine.Conversation::close);
        pi = Optional.empty();
    }

    private Machine.Conversation started() {
        if (pi.isPresent() && pi.get().isRunning()) return pi.get();
        close();
        Machine.Conversation started = machine.converse(Machine.Command.of(SandboxSshUtil.harnessArgv(layout))
                .labelled("pi").shieldedFromSignals());
        pi = Optional.of(started);
        return started;
    }

    private synchronized ObjectNode command(String type) {
        commands++;
        return JsonUtil.object().put("id", "oillamp-" + commands).put("type", type);
    }

    private static void send(Machine.Conversation agent, ObjectNode command) throws IOException {
        agent.send(command.toString());
    }

    /// Sends a command and waits for pi's reply to it, passing over events that come first.
    ///
    /// @return the reply, or empty when none came in time
    private Optional<JsonNode> answer(Machine.Conversation agent, ObjectNode command) throws IOException, InterruptedException {
        return answer(agent, command, Instant.MAX, () -> false);
    }

    private Optional<JsonNode> answer(Machine.Conversation agent, ObjectNode command, Instant limit, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        send(agent, command);
        String id = command.path("id").asText();
        Instant deadline = machine.now().plus(ANSWER_TIME);
        if (limit.isBefore(deadline)) deadline = limit;
        while (machine.now().isBefore(deadline) && !stopping && !cancelled.getAsBoolean()) {
            Optional<String> line = agent.receive(Duration.ofSeconds(1));
            if (line.isEmpty()) continue;
            Optional<JsonNode> record = JsonUtil.parse(line.get());
            if (record.isEmpty()) continue;
            if (record.get().path("type").asText().equals("extension_ui_request")) declineDialog(agent, record.get());
            if (record.get().path("type").asText().equals("response") && record.get().path("id").asText().equals(id))
                return record;
        }
        return Optional.empty();
    }

    /// Whether pi carried a command out: it said it succeeded, and no extension cancelled it.
    private static boolean accepted(Optional<JsonNode> reply) {
        return reply.filter(r -> r.path("success").asBoolean(false) && !r.path("data").path("cancelled").asBoolean(false))
                    .isPresent();
    }

    /// Moves within the open conversation to `entry`, through oillamp's extension in the sandbox,
    /// which says when it has moved.
    ///
    /// The extension must be there: without it, pi would take the command for a question and
    /// send it to the model.
    ///
    /// @return why it could not, or empty once it has moved
    private Optional<String> moveTo(Machine.Conversation agent, LampId.Message to) throws IOException, InterruptedException {
        Optional<JsonNode> commands = answer(agent, command("get_commands"));
        boolean known = false;
        for (JsonNode command : commands.map(reply -> reply.path("data").path("commands")).orElse(JsonUtil.object()))
            known |= command.path("name").asText().equals(MOVE);
        if (!known) return Optional.of("pi does not have oillamp's extension; start the session again to add it");
        send(agent, command("prompt").put("message", "/" + MOVE + " " + to.value()));
        Instant deadline = machine.now().plus(ANSWER_TIME);
        while (machine.now().isBefore(deadline) && !stopping) {
            Optional<String> line = agent.receive(Duration.ofSeconds(1));
            if (line.isEmpty()) continue;
            Optional<JsonNode> record = JsonUtil.parse(line.get());
            if (record.isEmpty() || !record.get().path("type").asText().equals("extension_ui_request")) continue;
            String message = record.get().path("message").asText();
            if (message.equals("oillamp: moved")) return Optional.empty();
            if (message.startsWith(COULD_NOT_MOVE)) return Optional.of(message.substring(COULD_NOT_MOVE.length()));
            declineDialog(agent, record.get());
        }
        return Optional.of("pi did not say it had moved");
    }

    /// Makes pi answer with `wanted` from now on, unless it already does.
    ///
    /// pi is only told when its model is another one, because telling it is not free of
    /// consequences even for the model it is on: it writes a `model_change` entry into the
    /// conversation's file every time, and sets the thinking level again from its settings,
    /// which can differ from the level the conversation was on.
    ///
    /// @param state pi's answer to `get_state`, which says the model it is on now
    /// @return why pi could not, or empty once it answers with `wanted`
    ///
    /// When pi refuses `wanted`, it is asked which models it offers. If it offers the same model
    /// under another name, it is switched to that, and that name is used for the rest of the
    /// session, with one warning. Otherwise the reason says which models pi offers that are most
    /// like `wanted`.
    private Optional<String> switchModel(Machine.Conversation agent, Optional<JsonNode> state, String wanted)
            throws IOException, InterruptedException {
        String asked = piNames.getOrDefault(wanted, wanted);
        JsonNode current = state.map(s -> s.path("data").path("model")).orElse(JsonUtil.object());
        if (current.path("provider").asText().equals(PROVIDER) && current.path("id").asText().equals(asked))
            return Optional.empty();
        Optional<JsonNode> reply = answer(agent, command("set_model").put("provider", PROVIDER).put("modelId", asked));
        if (reply.isEmpty()) return Optional.of("pi did not answer");
        if (accepted(reply)) return Optional.empty();
        String refused = reply.get().path("error").asText("pi refused");
        Optional<List<String>> offered = offeredModels(agent);
        if (offered.isEmpty()) return Optional.of(refused);
        Optional<String> same = ModelNameMatchUtil.sameModel(wanted, offered.get());
        if (same.isPresent() && same.get().equals(wanted) && !asked.equals(wanted)) {
            // pi took another name for it earlier, and now takes the session's own again, as after
            // it fell back on its built-in list once and has the service's list now.
            piNames.remove(wanted);
            Optional<JsonNode> again = answer(agent, command("set_model").put("provider", PROVIDER).put("modelId", wanted));
            if (accepted(again)) {
                writeDefaultModel(report);
                return Optional.empty();
            }
        } else if (same.isPresent() && !same.get().equals(asked)) {
            Optional<JsonNode> again = answer(agent, command("set_model").put("provider", PROVIDER).put("modelId", same.get()));
            if (accepted(again)) {
                piNames.put(wanted, same.get());
                report.accept(new LampEvent.Warning(ProblemCatalogUtil.modelNamedOtherwise(wanted, same.get(), layout.root())));
                // New conversations start on it by themselves from now on, without a switch.
                writeDefaultModel(report);
                return Optional.empty();
            }
        }
        return Optional.of(refused.replaceAll("[.\\s]+$", "") + ". " + ModelNameMatchUtil.whatPiOffers(wanted, offered.get(), PROVIDER));
    }

    /// The models pi offers from [#PROVIDER], in pi's order; empty when pi would not say, as a
    /// pi too old for `get_available_models` would not.
    private Optional<List<String>> offeredModels(Machine.Conversation agent) throws IOException, InterruptedException {
        Optional<JsonNode> reply = answer(agent, command("get_available_models"));
        if (!accepted(reply)) return Optional.empty();
        List<String> ids = new ArrayList<>();
        for (JsonNode model : reply.get().path("data").path("models"))
            if (model.path("provider").asText().equals(PROVIDER) && !model.path("id").asText("").isBlank())
                ids.add(model.path("id").asText());
        return Optional.of(List.copyOf(ids));
    }

    /// pi failed, unless the session is ending: then it stopped waiting for pi, and pi did not fail.
    private Answer failed(String why) {
        close();
        if (stopping) return new Answer(LampRunOutcome.INTERRUPTED, "the session ended before pi was ready");
        return new Answer(LampRunOutcome.FAILED, why);
    }

    /// The text of a message's content: a string, or a list of blocks of which only the text ones count.
    private static String text(JsonNode content) {
        if (content.isTextual()) return content.asText();
        StringBuilder text = new StringBuilder();
        for (JsonNode block : content)
            if (block.path("type").asText().equals("text")) text.append(block.path("text").asText());
        return text.toString();
    }
}
