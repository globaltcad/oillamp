package dev.oillamp;

import dev.cli.CliCommand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

import dev.cli.LampEvent;
import dev.cli.LampProblem;
import dev.cli.LampRun;
import dev.cli.LampHostVerdict;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import sprouts.Association;
import sprouts.Tuple;

/// Supervised access to the host: the activity each request is judged by, and the order in which
/// a request becomes an effect or a refusal.
///
/// One request, in order:
///
/// 1. [HostMcp] reads one `tools/call` from the sandbox into a [HostTool], and calls [#answer]
///    on that call's own thread. A call it cannot read is refused there, and not logged: it is
///    not a request.
/// 2. The tier is checked against the lamp's `may`, without a model: a closed tier is a refusal
///    even if the checker would allow it.
/// 3. Every path the tool names is resolved on the host. One inside the lamp is refused; one
///    outside the lamp's allowlists is refused too, unless the lamp's guards end with the user,
///    who then decides. A path that is read must be in `read_allowlist` or `change_allowlist`;
///    one that is changed, or a command's directory, in `change_allowlist`.
/// 4. The checker is asked, unless the lamp's guards are the allowlists alone, with the checker
///    instructions, the lamp's settings, whether the person decides after it, the run's
///    instruction, its recent tool calls, its last reasoning, and the request. It has its own
///    conversation and never sees the agent's messages. Which run that is, the session knows:
///    the sandbox does not get to say.
/// 5. A refusal is the answer. An allow goes to the person when it must, and is then carried out
///    here, with the paths resolved again at the moment of the effect, because a link can be
///    swapped in while a model is thinking. A call the sandbox cancelled while it waited is not
///    carried out at all.
///
/// The effect happens on the host. The pi extension in the sandbox only registers the MCP
/// server: it has nothing to fake, because it has no capability of its own.
///
/// All of it is written to `logs/host-access-<session>.jsonl`, as one object per request. The
/// checker instructions and the reasoning are not in the log: they belong to the user and to the agent,
/// and the log is a record of what happened, not a copy of what was said.
final class HostAccess implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(HostAccess.class);

    /// How many tool calls of the current run the checker sees. Enough to show what the run is
    /// doing; short enough that the request itself stays the largest thing in the prompt.
    static final int ACTIVITY_KEPT = 12;

    /// The most of a request the agent gets back. A file read is cut to `max_read_bytes` before
    /// this, so this only bounds the shape of an answer, not the tool.
    static final int ANSWER_SENT = 128 * 1024;

    /// What became of one request, as the agent is told it. The protocol that carried the request
    /// decides how each is written back; the gate only decides which it is.
    sealed interface Answer {
        /// The request was carried out. A command that exited with a status other than 0 was
        /// carried out too: its status is in the text.
        record Done(String text) implements Answer {}
        /// The request was not carried out, because a check, the checker or the person said no.
        record Refused(String why) implements Answer {}
        /// The request was allowed, and the host could not do it.
        record Failed(String why) implements Answer {}
    }

    private final Machine machine;
    private final LampLayout layout;
    private final LampTomlConfig config;
    private final SessionId session;
    /// The user's home on the host, as the host was probed: what `~` means in a request and in
    /// the allowlists. Never the sandbox's `/home/agent`.
    private final Path home;
    private final HostAccessChecker checker;
    private final LampEventSink sink;
    /// Asks the session to show the person a request for permission, and returns whether the
    /// person allowed it. The session decides whether there is a person to ask at all; this only
    /// puts the request on its queue.
    private final Function<Question.HostRequest, CompletableFuture<Boolean>> decisions;
    /// The run the agent is working on now, as the session's runner knows it. The request does
    /// not name its run: anything the sandbox sends is the agent's word, and the agent must not
    /// choose whose instruction the checker reads.
    private final Supplier<Optional<LampRun>> currentRun;
    /// What each run did, as the session's state holds it: read from the event loop's value, never
    /// written from here.
    private final Function<String, RunLog> activityNow;
    private final HostAccessTools tools;

    private final Object logLock = new Object();

    /// @param withheld the names of the variables in oillamp's environment that hold its secrets,
    ///                 such as the model key; a command run on the host does not get them
    HostAccess(Machine machine, LampLayout layout, Optional<Path> workspaceSource, LampTomlConfig config, SessionId session, Path home,
               HostAccessChecker checker, LampEventSink sink,
               Function<Question.HostRequest, CompletableFuture<Boolean>> decisions,
               Supplier<Optional<LampRun>> currentRun, Function<String, RunLog> activityNow,
               Tuple<String> withheld) {
        this.machine = machine;
        this.layout = layout;
        this.config = config;
        this.session = session;
        this.home = home;
        this.checker = checker;
        this.sink = sink;
        this.decisions = decisions;
        this.currentRun = currentRun;
        this.activityNow = activityNow;
        this.tools = new HostAccessTools(machine, config.hostAccess(), layout.agentDir(), workspaceSource, withheld);
    }

    /// The variables of oillamp's own environment that hold its secrets: the model key, the
    /// tokens of the lamp's MCP servers, the application's checker instructions and its
    /// instructions for the agent. A command the agent runs on the host gets oillamp's
    /// environment without them. The MCP relay adds the tokens on the host so that the agent
    /// never holds them; the checker instructions are the checker's and the agent's
    /// instructions the application's; none of them is the agent's to read.
    static Tuple<String> secretVariables(LampTomlConfig config, LampTomlConfig.Model service, CliCommand.At start) {
        Tuple<String> all = Tuple.of(String.class, service.keyEnv())
                .addAll(config.llm().map(LampTomlConfig.Llm::apiKeyEnv).stream().toList())
                .addAll(config.mcpServers().mapTo(String.class, McpServer::bearerTokenEnv).toList())
                .addAll(start.hostAccess().map(CliCommand.At.HostAccessGrant::checkerInstructionsEnv).stream().toList())
                .addAll(start.instructionsEnv().stream().toList());
        Tuple<String> names = Tuple.of(String.class);
        for (String name : all) if (!name.isBlank() && !names.contains(name)) names = names.add(name);
        return names;
    }

    /// Tells the user, once, that the way out exists and what it is bounded by.
    void announce() {
        sink.accept(new LampEvent.HostAccessEnabled(
                HostTool.offeredBy(config.hostAccess()).mapTo(String.class, kind -> kind.toolName),
                config.hostAccess().checks() ? Optional.of(checkerModelName()) : Optional.empty()));
    }

    /// The model that judges the next request, or empty text in a lamp without a checker.
    String checkerModelName() {
        return config.hostAccess().checks() ? checker.model() : "";
    }

    // ─── what each run did, as values ──────────────────────────────────────────────────────

    /// What one run did, for the checker to see. It is only ever replaced whole, by
    /// [#rememberRun], which the event loop calls. The gate reads the value it is given and never
    /// changes it, so the activity has one writer, like the rest of the session.
    ///
    /// @param instruction     the prompt of the run
    /// @param reasoning       the agent's own words, cut to the last [HostAccessChecker#REASONING_SENT]
    ///                        characters
    /// @param recentToolCalls the last [ACTIVITY_KEPT] tool calls, oldest first
    record RunLog(String run, String instruction, String reasoning, Tuple<String> recentToolCalls) {
        /// The log for a run nothing is known about yet, or that the session forgot: an old run's
        /// question is judged on the question alone, which is exactly how it used to be.
        static RunLog unknown(String run) {
            return new RunLog(run, "", "", Tuple.of(String.class));
        }

        HostAccessChecker.Activity activity() {
            return new HostAccessChecker.Activity(run, instruction, recentToolCalls, reasoning);
        }
    }

    /// The runs the session remembers, most recently changed first. Small on purpose: an old
    /// run's request is judged without its activity, because nobody keeps every run forever.
    static final int RUNS_REMEMBERED = 4;

    /// Folds what just happened into the run's log, which becomes the first; the run changed
    /// longest ago is forgotten when there are more than [#RUNS_REMEMBERED]. Called by the event
    /// loop, which is the one writer of every session value; a connection's thread never calls
    /// this.
    static Tuple<RunLog> rememberRun(Tuple<RunLog> known, RunLog change) {
        Tuple<RunLog> out = Tuple.of(RunLog.class, change);
        for (RunLog log : known)
            if (!log.run().equals(change.run()) && out.size() < RUNS_REMEMBERED) out = out.add(log);
        return out;
    }

    /// The log a run has in `known`, or an empty one.
    static RunLog logOf(Tuple<RunLog> known, String run) {
        for (RunLog log : known) if (log.run().equals(run)) return log;
        return RunLog.unknown(run);
    }

    /// The run's log after the person steered another instruction into it.
    static RunLog withInstruction(RunLog log, String more) {
        return new RunLog(log.run(), log.instruction().isBlank() ? more : log.instruction() + "\n\n" + more,
                log.reasoning(), log.recentToolCalls());
    }

    /// The run's log with one more tool call, `tool: summary`; the oldest beyond
    /// [#ACTIVITY_KEPT] is dropped.
    static RunLog withToolCall(RunLog log, String tool, String summary) {
        Tuple<String> kept = log.recentToolCalls().add(tool + (summary.isBlank() ? "" : ": " + summary));
        while (kept.size() > ACTIVITY_KEPT) kept = kept.removeFirst();
        return new RunLog(log.run(), log.instruction(), log.reasoning(), kept);
    }

    /// The run's log after another piece of the agent's reasoning.
    static RunLog withThinking(RunLog log, String more) {
        String together = log.reasoning() + more;
        int most = HostAccessChecker.REASONING_SENT;
        if (together.length() > most) together = together.substring(together.length() - most);
        return new RunLog(log.run(), log.instruction(), together, log.recentToolCalls());
    }

    // ─── one request ───────────────────────────────────────────────────────────────────────

    /// Answers one request from the sandbox. Called on the request's own thread, never on the
    /// event loop, because it waits for a model and a person, and may run a command.
    ///
    /// @param withdrawn completes when the sandbox stops waiting for the answer: pi cancelled the
    ///                  call, or its connection closed. A request withdrawn before its effect has
    ///                  no effect; a command withdrawn while it runs is stopped. It is a value the
    ///                  thread looks at, not an interrupt of the thread: an interrupt would also
    ///                  close any channel the thread writes to next, such as the session's events.
    Answer answer(HostTool tool, CompletableFuture<Void> withdrawn) {
        Instant started = machine.now();
        Optional<LampRun> working = currentRun.get();
        String run = working.map(r -> r.id().value()).orElse("");
        Attempt attempt = new Attempt(started, run, HostTool.nameOf(tool),
                HostTool.tierOf(tool).name().toLowerCase(Locale.ROOT), HostTool.argumentsOf(tool));

        // 1. The tier is the user's setting. Closed is closed, whatever a model would say.
        Optional<String> closed = HostTool.closedBecause(HostTool.kindOf(tool), config.hostAccess());
        if (closed.isPresent()) return refuse(attempt, Tuple.of(HostPaths.ResolvedPath.class), closed.get());

        // 2. The paths, before anything else looks at them.
        Tuple<HostPaths.ResolvedPath> resolved = Tuple.of(HostPaths.ResolvedPath.class);
        HostPaths.Use use = HostTool.useOf(tool);
        boolean outside = false;
        for (String asked : HostTool.pathsOf(tool)) {
            Result<HostPaths.ResolvedPath> path = HostPaths.locate(asked, home);
            if (path instanceof Result.Err<HostPaths.ResolvedPath> bad)
                return refuse(attempt, resolved, bad.problems().first().whatHappened());
            HostPaths.ResolvedPath good = ((Result.Ok<HostPaths.ResolvedPath>) path).value();
            resolved = resolved.add(good);
            // `.oillamp` holds the keys, the logs and the history, and the lamp's own files are
            // not the agent's to read through this door or any other.
            if (insideTheLamp(good.hostPath()))
                return refuse(attempt, resolved, good.asked() + " is inside the lamp's own state, which no host request may reach");
            if (!HostPaths.within(good.hostPath(), home, use.allowedBy(config.hostAccess()))) {
                // The allowlists are the outer bound. Only the person may let a request past them.
                if (!config.hostAccess().guards().asksTheUser())
                    return refuse(attempt, resolved, HostAccessProblems.outsideTheAllowlists(asked, switch (use) {
                        case READ -> "it is not in the lamp's host_access.read_allowlist or change_allowlist";
                        case CHANGE -> "it is not in the lamp's host_access.change_allowlist, the folders the agent may change";
                    }).whatHappened());
                outside = true;
            }
        }
        // 3. What the tool itself rules out, whatever the checker would say.
        Optional<String> unfit = unfit(tool, resolved);
        if (unfit.isPresent()) return refuse(attempt, resolved, unfit.get());
        sink.accept(new LampEvent.HostAccessRequested(runIdOf(run), attempt.tool(), HostTool.describe(tool)));
        // The person decides after the checker for a command, and for a path outside the
        // allowlists, in a lamp whose guards end with the user. The checker is told so.
        boolean personDecides = HostTool.needsThePerson(tool, config.hostAccess()) || outside;

        // 4. The checker, in a lamp that has one. Without it, the allowlists were the last word.
        String risk = HostTool.tierOf(tool).name().toLowerCase(Locale.ROOT);
        String reason = "allowed by the lamp's allowlists; its guards have no checker";
        if (config.hostAccess().checks()) {
            Result<LampHostVerdict> verdict;
            try {
                verdict = checker.check(tool, activityOf(working), resolved, personDecides);
            } catch (RuntimeException bug) {
                verdict = Result.err(HostAccessProblems.checkerUnreachable(ProblemCatalogUtil.reason(bug)));
            }
            if (verdict instanceof Result.Err<LampHostVerdict> noVerdict)
                return refuse(attempt, resolved, noVerdict.problems().first().whatHappened());
            LampHostVerdict decided = ((Result.Ok<LampHostVerdict>) verdict).value();
            risk = decided.risk().name().toLowerCase(Locale.ROOT);
            reason = decided.reason();
            // The checker's own refusal is reported once, as its decision; it is not a second event.
            sink.accept(new LampEvent.HostAccessDecided(runIdOf(run), attempt.tool(), decided,
                    Duration.between(started, machine.now())));
            if (!decided.allowed()) {
                log(attempt, resolved, "refused", risk, decided.reason(), 0);
                return new Answer.Refused("refused: " + decided.reason());
            }
            // The checker may put a request lower than its tool's tier; it may not put it higher.
            if (decided.risk().compareTo(HostTool.tierOf(tool)) > 0)
                return refuse(attempt, resolved, "the checker called this " + risk + ", which is more than "
                        + attempt.tool() + " can do; nothing was done");
        }
        if (withdrawn.isDone()) return refuse(attempt, resolved, CANCELLED);

        // 5. The person's permission next, when they decide after the checker.
        if (personDecides) {
            Optional<String> no = askTheUser(new Question.HostRequest(run, attempt.tool(),
                    question(tool, resolved, outside)), withdrawn);
            if (no.isPresent()) return refuse(attempt, resolved, no.get());
        }

        // 6. The work. Paths are resolved once more here, so a link swapped in while the model
        // thought is noticed and refused. One swapped in after this look is refused by the tools,
        // which open the resolved path without following any link.
        Optional<LampProblem> moved = recheckPaths(tool, resolved);
        if (moved.isPresent()) return refuse(attempt, resolved, moved.get().whatHappened());
        if (withdrawn.isDone()) return refuse(attempt, resolved, CANCELLED);

        Result<String> done;
        try {
            done = tools.perform(tool, resolved, withdrawn);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            done = Result.err(HostAccessProblems.failed(attempt.tool(), "it was stopped"));
        } catch (IOException | RuntimeException failed) {
            done = Result.err(HostAccessProblems.failed(attempt.tool(), ProblemCatalogUtil.reason(failed)));
        }
        if (done instanceof Result.Err<String> failed) {
            LampProblem problem = failed.problems().first();
            sink.accept(new LampEvent.HostAccessRefused(runIdOf(run), attempt.tool(), problem.whatHappened()));
            log(attempt, resolved, "failed", risk, problem.whatHappened(), 0);
            return new Answer.Failed(problem.whatHappened());
        }
        String answer = ((Result.Ok<String>) done).value();
        log(attempt, resolved, "done", risk, reason, answer.length());
        return new Answer.Done(answer.length() <= ANSWER_SENT
                ? answer : answer.substring(0, ANSWER_SENT) + "\n[…] (the rest was cut)");
    }

    /// Why a request the sandbox withdrew was not carried out. pi does not read it, since it
    /// stopped waiting; the log and the event say it all the same.
    private static final String CANCELLED = "the sandbox withdrew the request before it was carried out "
            + "(pi cancelled the call, or its connection closed); nothing was done";

    /// Reports a call that could not be read as a request at all, such as one of a tool there is
    /// not or with arguments that do not fit. It is an event for the user, and not in the log:
    /// the log records requests, and this was none.
    void refusedUnread(String tool, String why) {
        sink.accept(new LampEvent.HostAccessRefused(currentRun.get().map(LampRun::id), tool, why));
    }

    /// What the checker is told about the run in progress. The state may not have heard of a run
    /// that began a moment ago, so its instruction comes from the runner, which started it.
    private HostAccessChecker.Activity activityOf(Optional<LampRun> working) {
        if (working.isEmpty()) return RunLog.unknown("").activity();
        RunLog log = activityNow.apply(working.get().id().value());
        return log.instruction().isEmpty()
                ? new RunLog(log.run(), working.get().prompt(), log.reasoning(), log.recentToolCalls()).activity()
                : log.activity();
    }

    /// One request on its way through [#answer], for the log and the events.
    private record Attempt(Instant started, String run, String tool, String tier,
                           Association<String, String> arguments) {}

    /// What a tool rules out by itself, before any model: a `host_show` of something the desktop
    /// would run, a `host_copy_out` from outside the sandbox's home, a `host_copy_in` to outside
    /// it, and a command too long to show the checker whole.
    private static Optional<String> unfit(HostTool tool, Tuple<HostPaths.ResolvedPath> resolved) {
        return switch (tool) {
            case HostTool.Show _ -> HostAccessTools.whyNotShown(resolved.first().hostPath());
            case HostTool.CopyOut copy -> HostAccessTools.inAgentHome("host_copy_out", "from", copy.from()) instanceof Result.Err<java.nio.file.Path> bad
                    ? Optional.of(bad.problems().first().whatHappened()) : Optional.empty();
            case HostTool.CopyIn copy -> HostAccessTools.inAgentHome("host_copy_in", "to", copy.to()) instanceof Result.Err<java.nio.file.Path> bad
                    ? Optional.of(bad.problems().first().whatHappened()) : Optional.empty();
            case HostTool.Bash bash -> bash.command().getBytes(StandardCharsets.UTF_8).length > HostTool.LONGEST_COMMAND_TEXT
                    ? Optional.of("the command is longer than " + HostTool.LONGEST_COMMAND_TEXT / 1024 + " KiB, more than "
                                + "the checker is shown whole; write it to a script in small steps, or split it up")
                    : Optional.empty();
            case HostTool.WriteFile write -> tooLongToShow(write.text());
            case HostTool.EditFile edit -> tooLongToShow(edit.oldText() + edit.newText());
            case HostTool.ListDir _, HostTool.Stat _, HostTool.ReadFile _, HostTool.ClipboardRead _,
                 HostTool.OpenUrl _, HostTool.ClipboardWrite _, HostTool.Notify _ -> Optional.empty();
        };
    }

    /// Why a file's text is too long for the checker to be shown whole, or empty when it is not.
    private static Optional<String> tooLongToShow(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length > HostTool.LONGEST_FILE_TEXT
                ? Optional.of("the text is longer than " + HostTool.LONGEST_FILE_TEXT / 1024 + " KiB, more than the "
                            + "checker is shown whole; write the file in smaller parts")
                : Optional.empty();
    }

    /// Whether a path is somewhere no host request may reach: the lamp itself, its state, its
    /// keys, its history, and the agent's home in it. Those are the user's, and oillamp's, not
    /// the agent's. Both sides have their links followed: a lamp reached through a link is the
    /// same lamp.
    private boolean insideTheLamp(Path path) {
        return path.startsWith(HostPaths.real(layout.root()))
            || path.startsWith(HostPaths.real(layout.stateDir()));
    }

    /// Checks the same paths again, immediately before the effect. A path that resolved one way
    /// when the checker was asked and another way now is a refusal, not a retry.
    private Optional<LampProblem> recheckPaths(HostTool tool, Tuple<HostPaths.ResolvedPath> before) {
        Tuple<String> asked = HostTool.pathsOf(tool);
        for (int i = 0; i < asked.size(); i++) {
            Result<HostPaths.ResolvedPath> path = HostPaths.locate(asked.get(i), home);
            if (path instanceof Result.Err<HostPaths.ResolvedPath> bad)
                return Optional.of(bad.problems().first());
            Path now = ((Result.Ok<HostPaths.ResolvedPath>) path).value().hostPath();
            if (!now.equals(before.get(i).hostPath()) || insideTheLamp(now))
                return Optional.of(HostAccessProblems.outsideTheAllowlists(asked.get(i),
                        "it changed while the request was being judged, which is never a good sign"));
        }
        return Optional.empty();
    }

    private Answer refuse(Attempt attempt, Tuple<HostPaths.ResolvedPath> resolved, String why) {
        sink.accept(new LampEvent.HostAccessRefused(runIdOf(attempt.run()), attempt.tool(), why));
        log(attempt, resolved, "refused", "", why, 0);
        return new Answer.Refused(why);
    }

    /// What the person is shown when they decide about a request: all of what they would allow. The
    /// agent chose the path, which may lead through a link to somewhere else than it reads, so the
    /// real one is named where it differs. The text of a write or an edit is quoted whole, as the
    /// checker was shown it.
    private String question(HostTool tool, Tuple<HostPaths.ResolvedPath> resolved, boolean outside) {
        StringBuilder text = new StringBuilder(HostTool.describe(tool));
        if (outside) text.append(" (outside the lamp's allowlists)");
        for (HostPaths.ResolvedPath path : resolved)
            if (!path.hostPath().equals(HostPaths.expand(path.asked(), HostPaths.real(home))))
                text.append("\n").append(path.asked()).append(" leads through a link to ").append(path.hostPath());
        switch (tool) {
            case HostTool.WriteFile write -> text.append("\nthe text to write:\n").append(write.text());
            case HostTool.EditFile edit -> text.append("\nthe text to replace:\n").append(edit.oldText())
                                               .append("\nthe text to put there:\n").append(edit.newText());
            case HostTool.ListDir _, HostTool.Stat _, HostTool.ReadFile _, HostTool.ClipboardRead _, HostTool.OpenUrl _,
                 HostTool.Show _, HostTool.ClipboardWrite _, HostTool.Notify _, HostTool.CopyOut _, HostTool.CopyIn _,
                 HostTool.Bash _ -> { }
        }
        return text.toString();
    }

    // ─── the user's turn ──────────────────────────────────────────────────────────────────

    /// Asks the person through the session, and waits for an answer.
    ///
    /// A person is the slowest and most careful checker there is, so this is reserved for the
    /// requests worth an interruption, in a lamp whose `host_access.guards` end with the user: a
    /// command, and a path outside the allowlists. The session refuses at once when it has
    /// nobody to ask, and the request times out on its own, so this never waits longer than
    /// [Question#PATIENCE].
    /// A request the sandbox withdraws while the person is asked is withdrawn from the person
    /// too: the question is closed, and the next one can be asked.
    ///
    /// @return why the request may not go on, or empty when the person said yes
    private Optional<String> askTheUser(Question.HostRequest request, CompletableFuture<Void> withdrawn) {
        CompletableFuture<Boolean> decision = decisions.apply(request);
        var unused = withdrawn.thenRun(() -> decision.completeExceptionally(new IllegalStateException(CANCELLED)));
        try {
            boolean yes = Boolean.TRUE.equals(decision.get(Question.PATIENCE.toMillis() + 1000, TimeUnit.MILLISECONDS));
            if (withdrawn.isDone()) return Optional.of(CANCELLED);
            return yes ? Optional.empty() : Optional.of(HostAccessProblems.userSaidNo(request.tool()).whatHappened());
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return Optional.of(HostAccessProblems.failed(request.tool(), "it was stopped").whatHappened());
        } catch (TimeoutException slow) {
            return Optional.of(HostAccessProblems.userDidNotAnswer(Question.PATIENCE).whatHappened());
        } catch (ExecutionException ended) {
            if (withdrawn.isDone()) return Optional.of(CANCELLED);
            return Optional.of(ended.getCause() instanceof TimeoutException
                    ? HostAccessProblems.userDidNotAnswer(Question.PATIENCE).whatHappened()
                    : HostAccessProblems.userNotAsked(request.tool(), Optional.ofNullable(ended.getCause())
                            .map(Throwable::getMessage).orElse("the request was withdrawn")).whatHappened());
        }
    }

    // ─── the log ──────────────────────────────────────────────────────────────────────────

    private void log(Attempt attempt, Tuple<HostPaths.ResolvedPath> resolved, String outcome, String risk,
                     String reason, long bytes) {
        try {
            Files.createDirectories(layout.logsDir());
            ObjectNode entry = JsonUtil.object();
            entry.put("ts", attempt.started().toString());
            entry.put("run", attempt.run());
            entry.put("tool", attempt.tool());
            entry.put("tier", attempt.tier());
            ObjectNode args = entry.putObject("arguments");
            // A command is logged whole: it is what ran on the host, and HostAccess refuses one
            // longer than HostTool.LONGEST_COMMAND_TEXT. A file's text is not the log's business.
            for (var argument : attempt.arguments())
                args.put(argument.first(), attempt.tool().equals("host_bash") && argument.first().equals("command")
                        ? argument.second() : shorten(argument.second()));
            ArrayNode paths = entry.putArray("resolved");
            for (HostPaths.ResolvedPath path : resolved) paths.add(path.hostPath().toString());
            entry.put("outcome", outcome);
            if (!risk.isEmpty()) entry.put("risk", risk);
            entry.put("reason", reason);
            entry.put("checker", checkerModelName());
            entry.put("ms", Duration.between(attempt.started(), machine.now()).toMillis());
            if (bytes > 0) entry.put("bytes", bytes);
            synchronized (logLock) {
                try (OutputStream out = Files.newOutputStream(logFile(), StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND)) {
                    out.write((entry.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (IOException unwritable) {
            // The log is for the user, not for the decision: a log that cannot be written must
            // not turn an allowed request into a refused one, or the other way round.
            LOG.warn("Could not add to the host-access log {}", logFile(), unwritable);
        }
    }

    /// `logs/host-access-<session>.jsonl`: one file per session, like the network log.
    Path logFile() {
        return layout.logsDir().resolve("host-access-" + session.value() + ".jsonl");
    }

    private static String shorten(String text) {
        String single = UntrustedTextUtil.printable(text);
        return single.length() <= 200 ? single : single.substring(0, 200) + "…";
    }

    @Override public void close() {
        // Nothing of its own to close: the socket and its connections belong to the session's
        // HostMcp.Server.
    }

    /// The run a request came from, for the events that tell programs about it: empty for one the
    /// agent made outside a run, which the requests here know by an empty name.
    static Optional<dev.cli.LampId.Run> runIdOf(String run) {
        return run.isEmpty() ? Optional.empty() : Optional.of(new dev.cli.LampId.Run(run));
    }
}
