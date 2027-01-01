package dev.acp;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.cli.CliCommand;
import dev.cli.LampAgentProgress;
import dev.cli.LampAttachment;
import dev.cli.LampClientTool;
import dev.cli.LampConfig;
import dev.cli.LampConversation;
import dev.cli.LampConversationTags;
import dev.cli.LampEvent;
import dev.cli.LampId;
import dev.cli.LampPrompt;
import dev.lamp.Lamp;
import dev.lamp.LampClient;
import dev.lamp.LampFailedException;
import dev.lamp.LampRunHandle;

import sprouts.Tuple;

/// Answers the editor's requests. What takes time runs on a thread of its own, so that the editor
/// can stop a prompt, or answer a question about it, while it waits for the prompt's answer.
final class Requests implements Wire.Receiver, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(Requests.class);

    private static final int PROTOCOL_VERSION = 1;
    /// The most sessions one `session/list` answers with.
    private static final int PAGE = 100;
    /// The tag that keeps the folder of the workspace a conversation was begun in.
    private static final String FOLDER_TAG = "acp.folder";
    /// The tag of every conversation begun over ACP, with the value `acp`.
    private static final String PROTOCOL_TAG = "protocol";
    private static final String ACP = "acp";

    /// What the agent is told with every message. Without it, an agent asked about ACP looks for a server
    /// in its sandbox, finds none, and says that it does not speak ACP.
    private static final String WHERE_IT_COMES_FROM = """
            The person writes to you from an editor or another program on their computer, with the Agent \
            Client Protocol (ACP). oillamp speaks it for you: `oillamp acp` runs on their computer, outside \
            your sandbox, and passes messages between that program and you. So you are used over ACP now, \
            although nothing in your sandbox shows it, and you need no ACP server or adapter of your own. \
            If you were told that they use another app, that does not hold for this message. \
            The program shows them what you write, your tool calls and your changes to files. You see \
            files as they are saved, not what is unsaved in an editor; only contents that come with a message \
            are as the editor has them. The program takes no files from you: \
            to give them one, write it in your workspace and say where it is. Images in what you write \
            are shown as text.""";

    /// What the agent is told when it has tools of the client's MCP servers.
    private static final String WHERE_THEIR_TOOLS_RUN = """
            Your tools whose names begin with `client__` belong to the program the person writes from, \
            such as their IDE. They run on the person's computer, not in your sandbox, so the paths they \
            take and return are those of that computer. When the person speaks of what they have open or \
            selected and did not send it, one of these tools may tell you.""";

    /// How long the agent waits for a tool of the client's: a build in an IDE takes a while.
    private static final Duration ANSWER_WITHIN = Duration.ofMinutes(10);

    /// Whether the editor has introduced itself.
    private sealed interface Introduction {
        record Awaited() implements Introduction {}
        record Given(String editorName) implements Introduction {}
    }

    /// What answers a request, on a thread of its own.
    private interface Work {
        ObjectNode result() throws Refused, IOException, InterruptedException, LampFailedException;
    }

    private final Wire wire;
    private final String version;
    /// The model the lamp is given before each prompt; empty to leave it as it is.
    private final Optional<String> model;
    private final RunningLamp lamp;
    private final Permissions permissions;
    private final ExecutorService tasks = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Session> active = new ConcurrentHashMap<>();
    /// Runs the editor did not start, such as a task's wake-up, streamed to the session of their
    /// conversation while it is active.
    private final Map<LampId.Run, BackgroundStream> backgroundStreams = new ConcurrentHashMap<>();
    private record BackgroundStream(String sessionId, Translation translation) {}
    private volatile Introduction introduction = new Introduction.Awaited();
    private boolean closed;

    Requests(Wire wire, LampClient client, Path directory, Optional<String> model, String version) {
        this.wire = wire;
        this.version = version;
        this.model = model;
        this.lamp = new RunningLamp(client, directory, this::heard);
        this.permissions = new Permissions(wire, tasks, Permissions.through(lamp));
    }

    private void heard(LampEvent event) {
        permissions.heard(event);
        switch (event) {
            case LampEvent.RunProgress(var run, LampAgentProgress.ConversationOpened opened) -> {
                for (Session session : active.values())
                    if (session.worksOn(run)) { session.usingConversation(opened.conversationId()); break; }
                streamBackgroundProgress(event, run);
            }
            case LampEvent.RunStarted started -> {
                if (active.values().stream().anyMatch(session -> session.worksOn(started.run().id()))) break;
                Optional<LampId.Conversation.Full> conversation = started.run().conversation();
                if (conversation.isEmpty()) break;
                for (Session session : active.values()) {
                    if (session.conversationId().filter(conversation.get()::equals).isEmpty()) continue;
                    if (session.paths().isPresent())
                        backgroundStreams.put(started.run().id(), new BackgroundStream(session.id(), Translation.of(session.paths().get())));
                    break;
                }
            }
            case LampEvent.RunProgress progress -> streamBackgroundProgress(event, progress.run());
            case LampEvent.RunFinished finished -> {
                BackgroundStream stream = backgroundStreams.remove(finished.run().id());
                if (stream != null) for (ObjectNode update : stream.translation().over()) wire.update(stream.sessionId(), update);
            }
            default -> { }
        }
    }

    private void streamBackgroundProgress(LampEvent event, LampId.Run run) {
        BackgroundStream stream = backgroundStreams.get(run);
        if (stream == null) return;
        if (event instanceof LampEvent.RunProgress progress) {
            Translation.Step step = stream.translation().next(progress.progress());
            for (ObjectNode update : step.updates()) wire.update(stream.sessionId(), update);
            backgroundStreams.put(run, new BackgroundStream(stream.sessionId(), step.after()));
        }
    }

    @Override public void request(JsonNode id, String method, JsonNode params) {
        try {
            if (introduction instanceof Introduction.Awaited && !method.equals("initialize"))
                throw new Refused(Refused.INVALID_REQUEST, "`initialize` comes first");
            switch (EditorRequest.of(method, params)) {
                case EditorRequest.Initialize(String editorName) -> {
                    introduction = new Introduction.Given(editorName);
                    work(id, this::introduceOurselves);
                }
                // Begun here, so that a `session/cancel` right after it finds it.
                case EditorRequest.SendPrompt sent -> prompt(id, sent);
                case EditorRequest.Steer steer -> work(id, () -> steer(steer));
                case EditorRequest.NewSession begun -> work(id, () -> begin(begun.setup()));
                // Opened and closed in the order asked, although the rest of the work runs side by side.
                case EditorRequest.ReopenSession reopened -> {
                    Session session = beginOpening(reopened.sessionId());
                    work(id, () -> reopen(session, reopened));
                }
                case EditorRequest.ListSessions listed -> work(id, () -> list(listed));
                case EditorRequest.RenameSession renamed -> work(id, () -> rename(renamed));
                case EditorRequest.DeleteSession deleted -> work(id, () -> delete(deleted.sessionId()));
                case EditorRequest.CloseSession closing -> {
                    Optional<Session> session = Optional.ofNullable(active.remove(closing.sessionId()));
                    work(id, () -> {
                        session.ifPresent(Session::close);
                        return Wire.JSON.createObjectNode();
                    });
                }
            }
        } catch (Refused refused) {
            wire.fail(id, refused);
        } catch (RuntimeException unexpected) {
            // Not thrown on, as that would end the connection for every session.
            LOG.warn("The request {} could not be read", method, unexpected);
            wire.fail(id, Refused.params(String.valueOf(unexpected.getMessage())));
        }
    }

    @Override public void notification(String method, JsonNode params) {
        switch (method) {
            case "session/cancel" -> {
                Session session = active.get(params.path("sessionId").asText());
                if (session != null) inTheBackground(session::stop);
            }
            case "$/cancel_request" -> {
                JsonNode requestId = params.path("requestId");
                for (Session session : active.values()) inTheBackground(() -> session.stop(requestId));
            }
            default -> { }
        }
    }

    // ─── how requests are answered ─────────────────────────────────────────────────────────

    private void work(JsonNode id, Work work) {
        inTheBackground(() -> {
            try {
                wire.answer(id, work.result());
            } catch (Refused refused) {
                wire.fail(id, refused);
            } catch (LampFailedException failed) {
                wire.fail(id, new Refused(Refused.INTERNAL_ERROR, failed.problem().whatHappened()));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                wire.fail(id, new Refused(Refused.INTERNAL_ERROR, "oillamp is stopping"));
            } catch (IOException | RuntimeException unexpected) {
                LOG.warn("A request of the editor's failed", unexpected);
                wire.fail(id, new Refused(Refused.INTERNAL_ERROR, String.valueOf(unexpected.getMessage())));
            }
        });
    }

    private void inTheBackground(Runnable task) {
        try {
            tasks.execute(task);
        } catch (RejectedExecutionException closing) {
            // The editor is gone, and nobody waits for it.
        }
    }

    /// Stops the runs of this editor and waits for that, and then stops following the session.
    ///
    /// The lock is kept throughout: when the program is told to end while it closes already, that call
    /// must wait too, or the program would be gone before the runs are stopped.
    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        wire.end();
        for (Session session : active.values()) inTheBackground(session::stop);
        tasks.shutdown();
        try {
            // A run ends soon after it is stopped, and with it the task that waits for its answer.
            if (!tasks.awaitTermination(15, TimeUnit.SECONDS)) tasks.shutdownNow();
        } catch (InterruptedException interrupted) {
            tasks.shutdownNow();
            Thread.currentThread().interrupt();
        }
        for (Session session : active.values()) session.close();
        backgroundStreams.clear();
        lamp.close();
    }

    // ─── the requests ──────────────────────────────────────────────────────────────────────

    private ObjectNode introduceOurselves() throws IOException, InterruptedException {
        // The one version this server speaks, whichever the editor asked for: ACP leaves it to the
        // editor to go away when it does not speak it too.
        ObjectNode result = Wire.JSON.createObjectNode().put("protocolVersion", PROTOCOL_VERSION);
        boolean pictures;
        boolean fileContents;
        try {
            LampConfig.Acp allowed = lamp.allowed();
            pictures = allowed.clientMaySendPictures();
            fileContents = allowed.clientMaySendFileContents();
        } catch (Refused unreadable) {
            // The first request for a session says why.
            pictures = false;
            fileContents = false;
        }
        ObjectNode can = result.putObject("agentCapabilities").put("loadSession", true);
        can.putObject("promptCapabilities").put("image", pictures).put("audio", false).put("embeddedContext", fileContents);
        can.putObject("mcpCapabilities").put("http", false).put("sse", false);
        ObjectNode sessions = can.putObject("sessionCapabilities");
        for (String each : List.of("list", "delete", "title", "resume", "close")) sessions.putObject(each);
        result.putObject("agentInfo").put("name", "oillamp").put("title", "oillamp").put("version", version);
        result.putArray("authMethods");
        result.putObject("_meta").putObject("steering").put("supported", true);
        return result;
    }

    private ObjectNode begin(EditorRequest.SessionSetup setup) throws Refused, IOException, InterruptedException {
        PathMapping paths = pathsFor(setup);
        // The conversation begins with the first prompt, and has this id as its key.
        String id = UUID.randomUUID().toString();
        active.put(id, Session.begun(id, paths, new ClientMcpServers(setup.mcpServers())));
        return Wire.JSON.createObjectNode().put("sessionId", id);
    }

    /// The session `id`, which takes no prompts until [#reopen] has opened it.
    private Session beginOpening(String id) throws Refused {
        Session opening = Session.opening(id);
        Session before = active.putIfAbsent(id, opening);
        if (before == null) return opening;
        before.openAgain();
        return before;
    }

    private ObjectNode reopen(Session session, EditorRequest.ReopenSession asked) throws Refused, IOException, InterruptedException {
        String id = session.id();
        boolean opened = false;
        try {
            PathMapping paths = pathsFor(asked.setup());
            LampConversation conversation = conversation(lamp.joinIfClientsMayConnect(), id).orElseThrow(() -> Refused.noSuchSession(id));
            if (asked.replay()) for (ObjectNode update : Translation.replayed(conversation.transcript(), paths)) wire.update(id, update);
            session.opened(paths, new ClientMcpServers(asked.setup().mcpServers()));
            session.usingConversation(conversation.id());
            opened = true;
        } finally {
            if (!opened && !session.couldNotBeOpened()) active.remove(id, session);
        }
        return Wire.JSON.createObjectNode();
    }

    private void prompt(JsonNode id, EditorRequest.SendPrompt sent) throws Refused {
        Session session = active.get(sent.sessionId());
        if (session == null) throw Refused.noSuchSession(sent.sessionId());
        Turn turn = session.beginTurn((paths, servers) -> new Turn(wire, id, session.id(), paths, servers, Prompt.of(sent.content(), paths)));
        work(id, () -> {
            try {
                return Wire.JSON.createObjectNode().put("stopReason", answered(session, turn));
            } catch (Refused | LampFailedException notAnswered) {
                // ACP wants this answer to every prompt the editor stopped, whatever else went wrong.
                if (turn.isStopped()) return Wire.JSON.createObjectNode().put("stopReason", "cancelled");
                throw notAnswered;
            } finally {
                // Before the answer is sent, so that the editor's next prompt is always taken.
                session.turnEnded();
            }
        });
    }

    /// `_session/steering`: joins the turn that is running, or, when there is none, refuses or
    /// starts a new turn as `_meta.steering.idleBehavior` asks.
    private ObjectNode steer(EditorRequest.Steer asked) throws Refused, IOException, InterruptedException, LampFailedException {
        Session session = active.get(asked.sessionId());
        if (session == null) throw Refused.noSuchSession(asked.sessionId());
        RunningLamp.JoinedSession joined = lamp.joinIfClientsMayConnect();
        Lamp running = joined.lamp();
        Optional<Turn> working = session.workingTurn();
        if (working.isEmpty()) {
            if (asked.promptRequired())
                return Wire.JSON.createObjectNode().put("outcome", "promptRequired").put("reason", "noRunningTurn");
            Turn turn;
            try {
                turn = session.beginTurn((paths, servers) -> new Turn(wire, Wire.JSON.nullNode(), session.id(), paths, servers, Prompt.of(asked.content(), paths)));
            } catch (Refused notIdle) {
                if (asked.promptRequired())
                    return Wire.JSON.createObjectNode().put("outcome", "promptRequired").put("reason", "noRunningTurn");
                throw notIdle;
            }
            inTheBackground(() -> {
                try {
                    answered(session, turn);
                } catch (Refused | LampFailedException notAnswered) {
                    LOG.debug("A turn started by steering did not finish", notAnswered);
                } catch (IOException | RuntimeException failed) {
                    LOG.warn("A turn started by steering failed", failed);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    session.turnEnded();
                }
            });
            return Wire.JSON.createObjectNode().put("outcome", "startedNewTurn");
        }
        Turn turn = working.get();
        if (turn.isStopped()) {
            if (asked.promptRequired())
                return Wire.JSON.createObjectNode().put("outcome", "promptRequired").put("reason", "noRunningTurn");
            throw new Refused(Refused.INVALID_REQUEST, "the session's turn is being stopped");
        }
        Prompt prompt = Prompt.of(asked.content(), turn.paths());
        if (!prompt.pictures().isEmpty() && !joined.allowed().clientMaySendPictures())
            throw Refused.params("this lamp takes no pictures: `client_may_send_pictures` is false under [acp] in its oillamp.toml");
        if (prompt.hasFileContents() && !joined.allowed().clientMaySendFileContents())
            throw Refused.params("this lamp takes links to files, and not their contents: `client_may_send_file_contents` is false under [acp] in its oillamp.toml");
        Optional<LampConversation> conversation = conversation(joined, session.id())
                .or(() -> session.conversationId().flatMap(id -> running.conversation(id).filter(found -> maySee(found, joined.allowed()))));
        if (conversation.isEmpty())
            throw new Refused(Refused.INTERNAL_ERROR, "the session's conversation is not ready to take a steering message yet");
        LampAttachment[] attachments = prompt.pictures().addAll(prompt.files()).stream().toArray(LampAttachment[]::new);
        LampPrompt message = LampPrompt.in(conversation.get().id(), prompt.text(), attachments)
                .withWhileWorking(LampPrompt.WhileWorking.STEER)
                .withContext("where this message comes from", WHERE_IT_COMES_FROM);
        LampRunHandle handle = running.prompt(message, event -> { });
        if (handle.joined()) return Wire.JSON.createObjectNode().put("outcome", "injected");
        // The turn ended as the message came, and the lamp queued it as a run of its own. An editor
        // that sends it again with `session/prompt` would have it answered twice.
        if (asked.promptRequired()) {
            handle.cancel();
            return Wire.JSON.createObjectNode().put("outcome", "promptRequired").put("reason", "noRunningTurn");
        }
        return Wire.JSON.createObjectNode().put("outcome", "startedNewTurn");
    }

    /// Has the agent answer the turn's prompt, and returns why it stopped.
    private String answered(Session session, Turn turn)
            throws Refused, IOException, InterruptedException, LampFailedException {
        Prompt prompt = turn.prompt();
        RunningLamp.JoinedSession joined;
        try {
            joined = lamp.joinIfClientsMayConnect();
        } catch (Refused notLetIn) {
            // What allowed them no longer holds, or cannot be read.
            turn.servers().stopAll();
            throw notLetIn;
        }
        Lamp running = joined.lamp();
        if (!prompt.pictures().isEmpty() && !joined.allowed().clientMaySendPictures())
            throw Refused.params("this lamp takes no pictures: `client_may_send_pictures` is false under [acp] in its oillamp.toml");
        if (prompt.hasFileContents() && !joined.allowed().clientMaySendFileContents())
            throw Refused.params("this lamp takes links to files, and not their contents: `client_may_send_file_contents` is false under [acp] in its oillamp.toml");
        LampPrompt message;
        LampAttachment[] attachments = prompt.pictures().addAll(prompt.files()).stream().toArray(LampAttachment[]::new);
        Optional<LampConversation> conversation = anyConversation(running, session.id());
        if (conversation.isPresent() && !maySee(conversation.get(), joined.allowed())) throw Refused.noSuchSession(session.id());
        conversation.ifPresent(found -> session.usingConversation(found.id()));
        if (conversation.isPresent()) {
            message = LampPrompt.in(conversation.get().id(), prompt.text(), attachments);
        } else {
            LampConversationTags tags = LampConversationTags.of(Map.of(
                    LampConversationTags.SOURCE, LampConversationTags.SOURCE_CHAT, LampConversationTags.CLIENT, editorName(), PROTOCOL_TAG, ACP));
            String folder = turn.paths().folder();
            if (!folder.isEmpty() && folder.length() <= LampConversationTags.LONGEST_VALUE) tags = tags.with(FOLDER_TAG, folder);
            message = LampPrompt.fresh(prompt.text(), attachments)
                    .withConversationKey(new LampId.ConversationKey(session.id())).withConversationTags(tags);
        }
        Optional<ClientMcpServers.Offer> offer = turn.unlessStopped(() -> turn.servers().offer(joined.allowed().clientMayProvideMcpServers()));
        if (offer.isEmpty()) return "cancelled";
        ClientMcpServers.Offer mcp = offer.get();
        if (!mcp.described().isEmpty())
            message = message.withClientTools(ANSWER_WITHIN, mcp.described().stream().toArray(LampClientTool[]::new)).withContext("tools of the person's program", WHERE_THEIR_TOOLS_RUN);
        if (mcp.instructions().isPresent())
            message = message.withContext("how to use the tools of the person's program", mcp.instructions().get());
        McpCalls calls = new McpCalls(running::answerToolCall, tasks, mcp.byName());
        if (turn.isStopped()) return "cancelled";
        // Each time, since the lamp has one model for all, and another program may have changed it.
        if (model.isPresent()) lamp.client().run(new CliCommand.Agent.Model(lamp.directory(), model.get()));
        mcp.notice().ifPresent(notice ->
                wire.update(session.id(), Translation.chunk("agent_message_chunk", UUID.randomUUID().toString(), notice)));
        LampRunHandle run = running.prompt(turn.paths().explainedTo(message.withContext("where this message comes from", WHERE_IT_COMES_FROM)), event -> {
            turn.heard(event);
            calls.heard(event);
        });
        LampEvent.RunFinished finished;
        permissions.began(run.run().id(), turn, joined.allowed().clientMayApproveHostAccess());
        try {
            turn.accepted(run);
            finished = run.awaitEnd();
        } catch (IllegalStateException gone) {
            throw new Refused(Refused.INTERNAL_ERROR, "the lamp's session ended");
        } finally {
            permissions.ended(run.run().id());
        }
        // ACP wants this answer to every prompt the editor stopped, however its run ended.
        if (turn.isStopped()) return "cancelled";
        return switch (finished.outcome()) {
            case FINISHED -> "end_turn";
            case CANCELLED -> "cancelled";
            case TIMED_OUT -> throw failed(finished, "the agent took longer than `schedule.max_run_minutes` in oillamp.toml allows");
            case INTERRUPTED -> throw failed(finished, "the lamp's session ended while the agent was working");
            case FAILED -> throw failed(finished, "the agent failed");
            case CONFLICT -> throw failed(finished, "the conversation changed meanwhile");
        };
    }

    private static Refused failed(LampEvent.RunFinished finished, String what) {
        return new Refused(Refused.INTERNAL_ERROR, finished.answer().isBlank() ? what : what + ": " + SafeMarkdown.of(finished.answer()));
    }

    private ObjectNode list(EditorRequest.ListSessions asked) throws Refused, IOException, InterruptedException {
        RunningLamp.JoinedSession joined = lamp.joinIfClientsMayConnect();
        Lamp running = joined.lamp();
        Path workspace = workspaceOf(running);
        ObjectNode result = Wire.JSON.createObjectNode();
        ArrayNode sessions = result.putArray("sessions");
        Optional<PathMapping> only = Optional.empty();
        if (asked.cwd().isPresent()) {
            only = mapping(asked.cwd().get(), running);
            // Another project of the editor's: this lamp has no sessions there.
            if (only.isEmpty()) return result;
        }
        int at = 0;
        for (LampConversation conversation : running.conversations()) {
            if (!maySee(conversation, joined.allowed())) continue;
            // An editor cannot tell the agent's own scheduled work from the person's sessions, and
            // would bury these under it.
            if (conversation.tags().get(LampConversationTags.SOURCE).equals(Optional.of(LampConversationTags.SOURCE_SCHEDULE))) continue;
            String folder = conversation.tags().get(FOLDER_TAG).orElse("");
            if (only.isPresent() && !only.get().folder().equals(folder)) continue;
            if (at++ < asked.from()) continue;
            if (sessions.size() == PAGE) {
                result.put("nextCursor", String.valueOf(asked.from() + PAGE));
                break;
            }
            Path root = only.map(PathMapping::workspace).orElse(workspace);
            sessions.addObject().put("sessionId", conversation.key().map(LampId.ConversationKey::value).orElse(conversation.id().value()))
                    .put("cwd", root.resolve(folder).toString())
                    .put("title", conversation.title()).put("updatedAt", conversation.modified().toString());
        }
        return result;
    }

    private ObjectNode rename(EditorRequest.RenameSession asked) throws Refused, IOException, InterruptedException {
        String id = asked.sessionId();
        RunningLamp.JoinedSession joined = lamp.joinIfClientsMayConnect();
        Lamp running = joined.lamp();
        Optional<LampConversation> conversation = conversation(joined, id);
        if (conversation.isEmpty() && active.containsKey(id))
            throw new Refused(Refused.INVALID_REQUEST, "the session can be given a title once its first message is sent");
        running.renameConversation(conversation.orElseThrow(() -> Refused.noSuchSession(id)).id(), asked.title());
        return Wire.JSON.createObjectNode().put("title", asked.title());
    }

    private ObjectNode delete(String id) throws Refused, IOException, InterruptedException {
        Session session = active.get(id);
        RunningLamp.JoinedSession joined = lamp.joinIfClientsMayConnect();
        Lamp running = joined.lamp();
        Optional<LampConversation> conversation = conversation(joined, id);
        if ((session != null && !session.isIdle()) || (conversation.isPresent() && joined.isBusy(conversation.get().id())))
            throw new Refused(Refused.INVALID_REQUEST, "the agent still works in this session; stop it, or delete the session when it is done");
        active.remove(id);
        if (session != null) session.close();
        if (conversation.isPresent()) running.deleteConversation(conversation.get().id());
        return Wire.JSON.createObjectNode();
    }

    // ─── what they have in common ──────────────────────────────────────────────────────────

    private String editorName() {
        return switch (introduction) {
            case Introduction.Given(String name) -> name;
            case Introduction.Awaited _ -> throw new IllegalStateException("no request is answered before `initialize`");
        };
    }

    /// The conversation of a session, if the client may see it. One it may not see is to it as if it
    /// did not exist.
    private static Optional<LampConversation> conversation(RunningLamp.JoinedSession joined, String sessionId) {
        return anyConversation(joined.lamp(), sessionId).filter(found -> maySee(found, joined.allowed()));
    }

    private static boolean maySee(LampConversation conversation, LampConfig.Acp allowed) {
        return switch (allowed.clientMaySeeConversations()) {
            case ALL -> true;
            case BEGUN_OVER_ACP -> conversation.tags().get(PROTOCOL_TAG).equals(Optional.of(ACP));
        };
    }

    /// The conversation of a session: by its key, or, for one another program or a person at a
    /// terminal began without a key, by its whole id.
    private static Optional<LampConversation> anyConversation(Lamp lamp, String sessionId) {
        try {
            Optional<LampConversation> keyed = lamp.conversationWithKey(new LampId.ConversationKey(sessionId));
            return keyed.isPresent() ? keyed : lamp.conversation(new LampId.Conversation.Full(sessionId));
        } catch (IllegalArgumentException noId) {
            return Optional.empty();
        }
    }

    /// How the paths of a session differ on the two sides.
    ///
    /// @throws Refused when the agent cannot work in the session's directory
    private PathMapping pathsFor(EditorRequest.SessionSetup setup) throws Refused, IOException, InterruptedException {
        Lamp running = lamp.joinIfClientsMayConnect().lamp();
        Path cwd = setup.cwd();
        Optional<PathMapping> paths = mapping(cwd, running);
        if (paths.isEmpty())
            throw Refused.params("this lamp's agent works in " + workspaceOf(running) + " and cannot see " + cwd
                    + "; open that directory or a folder in it, or stop the lamp and start it with `oillamp at " + lamp.directory()
                    + " --mount-workspace-to " + cwd + "`");
        return paths.get();
    }

    /// @return nothing when `cwd` is not in the lamp's workspace, or does not exist
    private static Optional<PathMapping> mapping(Path cwd, Lamp lamp) throws IOException {
        Path real;
        try {
            real = cwd.toRealPath();
        } catch (IOException notThere) {
            return Optional.empty();
        }
        return PathMapping.of(cwd, real, workspaceOf(lamp), homeOf(lamp));
    }

    /// The lamp's workspace on this computer. The one in the agent's home is not resolved further:
    /// the agent could have put a link in its place, to any directory of the person's.
    private static Path workspaceOf(Lamp lamp) throws IOException {
        Optional<Path> mounted = lamp.session().mountedWorkspace();
        return mounted.isPresent() ? mounted.get().toRealPath() : homeOf(lamp).resolve("workspace");
    }

    private static Path homeOf(Lamp lamp) throws IOException {
        return Lamp.agentHome(lamp.directory()).orElseThrow(() -> new IOException("the lamp has no agent home")).toRealPath();
    }
}
