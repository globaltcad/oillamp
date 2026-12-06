package dev.lamp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import sprouts.Tuple;

/// A lamp's session, as an application holds it after [LampDirectory#start] or
/// [LampDirectory#join], until it closes it.
///
/// ```
/// try (Lamp lamp = Lamp.at(Path.of("/home/me/campaigns/north")).onEvent(ui::show).start()) {
///     if (lamp.awaitRunning(Duration.ofMinutes(15))) { … }
/// }   // closing ends the session and waits until the sandbox is gone
/// ```
///
/// That is for a session this application started. Closing one it [joined][LampDirectory#join],
/// or [left running][#leaveRunning()], only stops following it, and the session goes on.
///
/// The sandbox itself is run by oillamp's engine, in a separate Java process started from the
/// same classpath as the application: `oillamp at <dir> --embedded`. This object holds that
/// process:
///
/// - its **standard output** carries every [LampEvent] as a line of JSON, which is read on a
///   thread of its own and passed to the listeners;
/// - its **standard input** stays open for as long as the application wants the session. Closing
///   it, in [#close()], ends the session. If the application dies, the operating system closes it,
///   so the sandbox never outlives the application.
///
/// Model requests from the sandbox go through the engine, which adds the key. By default the
/// engine uses the lamp's `[model]` settings and reads the key from its environment, which it
/// inherits from the application. An application with its own settings screen gives both instead:
///
/// ```
/// Lamp.at(dir).modelService(URI.create("https://llm.example.com")).modelKey(userKey).start()
/// ```
///
/// The key goes to the engine in its environment, which only this user can read, and never onto
/// its command line or into the lamp.
///
/// An application that lets its user choose the model also gives that, with [LampDirectory#model(String)]. The
/// agent then answers every question with it, in old conversations too. And an application that
/// has something to tell the agent about the world it lives in, such as how the user talks to it,
/// gives that with [LampDirectory#instructions(String)]. The engine writes both into pi's own files in the
/// agent's home, so the application never needs to know where pi keeps them, or what they look
/// like.
public final class Lamp implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(Lamp.class);

    /// The engine's main class. Named as text, because this package must not depend on the engine.
    static final String ENGINE = "dev.oillamp.OilLamp";
    /// What [#leaveRunning()] writes on the engine's standard input. Named as text for the same
    /// reason as [#ENGINE].
    static final String LEAVE_RUNNING = "leave-running";
    /// The variable in the engine's environment that holds a key given with [LampDirectory#modelKey(String)].
    static final String MODEL_KEY_VARIABLE = "OILLAMP_MODEL_KEY";
    /// The variable in the engine's environment that holds instructions given with
    /// [LampDirectory#instructions(String)].
    static final String INSTRUCTIONS_VARIABLE = "OILLAMP_INSTRUCTIONS";
    /// The variable in the engine's environment that holds the checker instructions given with
    /// [LampDirectory#checkerInstructions(String)], or written with
    /// [LampDirectory#hostAccess(HostAccess)].
    static final String CHECKER_INSTRUCTIONS_VARIABLE = "OILLAMP_CHECKER_INSTRUCTIONS";
    /// The longest instructions, in bytes of UTF-8. The engine checks the same.
    static final int LONGEST_INSTRUCTIONS = 64 * 1024;
    /// What a model's id may be: printable ASCII without spaces, as every service names its
    /// models. The engine checks the same, for the command line.
    static final String MODEL_ID = "[\\x21-\\x7E]{1,200}";
    /// Where pi keeps conversations, relative to the agent's home.
    static final String SESSIONS = ".pi/agent/sessions";
    /// Session files larger than this are left out. A long conversation with much tool output is
    /// a few megabytes.
    static final long LARGEST_CONVERSATION = 64L * 1024 * 1024;
    /// The prefix of the agent directory's name in a lamp. Written out, because this package must
    /// not depend on the engine, whose layout says the same.
    static final String AGENT_DIR_PREFIX = "agent-lamp-";


    private final Path directory;
    private final LampLauncher launcher;
    private final Process engine;
    private final List<Consumer<LampEvent>> listeners;
    /// The last lines the engine wrote to its error output, for when it ends without a word.
    private final InternalLampUtil.ErrorOutput errors;
    /// Whether the engine reported a [LampEvent.Failure], which then says why it ended.
    private volatile boolean failureReported;
    /// The runs [#submit] handed over whose observers wait for their events.
    private final List<InternalRunBinding> bindings = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final CountDownLatch runningOrEnded = new CountDownLatch(1);
    private final CountDownLatch ended = new CountDownLatch(1);
    /// How to run a command in the sandbox, once the engine has said so. Present means running.
    private volatile Optional<LampEvent.SessionOpened> opened = Optional.empty();
    private volatile Optional<LampExitStatus> exit = Optional.empty();
    /// Whether the session ends when this lamp is closed: true for a lamp this application
    /// started, until it is left running; false for one it joined.
    private volatile boolean holding;

    Lamp(
            final Path directory,
            final LampLauncher launcher,
            final Process engine,
            final List<Consumer<LampEvent>> listeners,
            final boolean holding
    ) {
        this.directory = directory;
        this.launcher = launcher;
        this.engine = engine;
        this.listeners = listeners;
        this.holding = holding;
        this.errors = new InternalLampUtil.ErrorOutput(engine, "lamp-engine-errors-" + directory.getFileName());
    }

    /// Starts describing the lamp in `directory`, which oillamp creates if it does not exist.
    public static LampDirectory at(Path directory) {
        return new LampDirectory(directory.toAbsolutePath(), List.of(), Lamp::sameJava,
                            Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), false,
                            Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    /// Everything an engine said, and how it ended.
    record Ran(LampExitStatus status, List<LampEvent> events) {

        /// Throws the first error the engine reported, if it did not succeed.
        void orThrow() throws LampFailedException {
            if (status.isSuccess()) return;
            for (LampEvent event : events)
                if (event instanceof LampEvent.Failure(LampProblem problem)) throw new LampFailedException(status, problem);
            throw new LampFailedException(status, InternalLampUtil.internal("the engine exited with " + status + " without saying why"));
        }
    }

    /// Runs the engine for one command that ends by itself, passes each event to the listeners,
    /// and waits for it to exit.
    static Ran runToEnd(
        final LampLauncher launcher,
        final List<Consumer<LampEvent>> listeners,
        final String... command
    ) throws IOException, InterruptedException {
        return InternalLampUtil.runToEnd(launcher, listeners, Map.of(), command);
    }

    static Optional<LampSave> save(
        final LampLauncher launcher,
        final List<Consumer<LampEvent>> listeners,
        final Path directory,
        final String message
    ) throws IOException, InterruptedException, LampFailedException {
        Ran ran = message.isBlank()
                ? runToEnd(launcher, listeners, "history", directory.toString(), "save")
                : runToEnd(launcher, listeners, "history", directory.toString(), "save", "--message", message);
        ran.orThrow();
        for ( LampEvent event : ran.events() )
            if (event instanceof LampEvent.Saved saved)
                return Optional.of(saved.snapshot());
        return Optional.empty();
    }

    /// The event of `kind` that answers a command, once the engine succeeded.
    ///
    /// @throws LampFailedException when the engine failed, or reported no such event
    static <T extends LampEvent> T answer(Ran ran, Class<T> kind) throws LampFailedException {
        ran.orThrow();
        for (LampEvent event : ran.events()) if (kind.isInstance(event)) return kind.cast(event);
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no " + kind.getSimpleName()));
    }

    /// The event of `kind` that says what a command without `--yes` would do. Such a command exits
    /// with [LampExitStatus#USAGE] whenever it changed nothing because it was not confirmed, so the
    /// event counts, not the status.
    ///
    /// @throws LampFailedException when the engine reported a problem instead
    static <T extends LampEvent> T planned(Ran ran, Class<T> kind) throws LampFailedException {
        for (LampEvent event : ran.events()) if (kind.isInstance(event)) return kind.cast(event);
        ran.orThrow();
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no " + kind.getSimpleName()));
    }

    static List<LampBranch> branches(LampLauncher launcher, List<Consumer<LampEvent>> listeners, Path directory)
            throws IOException, InterruptedException, LampFailedException {
        return List.copyOf(answer(runToEnd(launcher, listeners, "history", directory.toString(), "branches"),
                LampEvent.Branches.class).branches().toList());
    }

    /// `oillamp history <dir> branch <name> [<snapshot>]`.
    static LampBranch branch(LampLauncher launcher, List<Consumer<LampEvent>> listeners, Path directory, String... nameAndSnapshot)
            throws IOException, InterruptedException, LampFailedException {
        List<String> command = new ArrayList<>(List.of("history", directory.toString(), "branch"));
        command.addAll(List.of(nameAndSnapshot));
        return answer(runToEnd(launcher, listeners, command.toArray(String[]::new)), LampEvent.BranchCreated.class).branch();
    }

    /// The values the engine reported as a [LampEvent.HostAccessSettings], which is only how
    /// they travel from the engine to here.
    static HostAccess hostAccessOf(Ran ran) throws LampFailedException {
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.HostAccessSettings settings)
                return new HostAccess(settings.may(), settings.guards(), settings.readAllowlist(),
                                      settings.changeAllowlist(), settings.checkerInstructions());
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no host access settings"));
    }

    /// The values the engine reported as a [LampEvent.AutosaveSettings].
    static Autosave autosaveOf(Ran ran) throws LampFailedException {
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.AutosaveSettings(
                    boolean startup, boolean shutdown, boolean beforeRun, boolean afterRun, int chatQuietMinutes
            ))
                return new Autosave(startup, shutdown, beforeRun, afterRun, chatQuietMinutes);
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no autosave settings"));
    }

    /// The values the engine reported as a [LampEvent.WebSettings].
    static Web webOf(Ran ran) throws LampFailedException {
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.WebSettings(LampWebPublishing publish, Tuple<Web.ListedPort> ports))
                return new Web(publish, ports);
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no web settings"));
    }

    /// The servers the engine reported as a [LampEvent.McpSettings].
    static Tuple<McpServer> mcpOf(Ran ran) throws LampFailedException {
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.McpSettings(Tuple<McpServer> servers)) return servers;
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no MCP servers"));
    }

    /// The value the engine reported as a [LampEvent.HistoryGrowthLimit].
    static double maxGrowthOf(Ran ran) throws LampFailedException {
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.HistoryGrowthLimit(double maxGrowthGb)) return maxGrowthGb;
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no history size limit"));
    }

    static String onOff(boolean on) { return on ? "on" : "off"; }

    static LampEvent.Schedule schedule(
        final LampLauncher launcher,
        final List<Consumer<LampEvent>> listeners,
        final Path directory
    ) throws IOException, InterruptedException, LampFailedException {
        Ran ran = runToEnd(launcher, listeners, "schedule", directory.toString());
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.Schedule schedule) return schedule;
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no schedule"));
    }

    static LampJob addJob(
        final LampLauncher launcher,
        final List<Consumer<LampEvent>> listeners,
        final Path directory,
        final String option,
        final String when,
        final String prompt,
        final String... more
    ) throws IOException, InterruptedException, LampFailedException
    {
        List<String> command = new ArrayList<>(List.of("schedule", directory.toString(), "add", option, when));
        command.addAll(List.of(more));
        command.addAll(List.of("--", prompt));
        Ran ran = runToEnd(launcher, listeners, command.toArray(String[]::new));
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.JobAdded(LampJob job)) return job;
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no job"));
    }

    /// The values in the `[host_access]` table of a lamp's `oillamp.toml` that a person decides
    /// on, as [LampDirectory#hostAccess()] reads them and [LampDirectory#hostAccess(HostAccess)]
    /// writes them.
    ///
    /// `may` says what the agent may do on the host at all. `guards` says what each request
    /// passes through first, in this order: the allowlists, which oillamp checks itself; then
    /// the checker, a model that judges the request against `checkerInstructions`; then the
    /// person, asked about every command and about a path outside the allowlists. A session
    /// tells a program about such a question with a [LampEvent.HostAccessAsked], and the program
    /// answers with [Lamp#decidePermission].
    ///
    /// Each folder in an allowlist includes everything below it, and links are followed before
    /// a path is compared with it, so a link cannot lead out. A folder is `~`, starts with `~/`
    /// (the user's home on the host), or is absolute. Reading needs a path inside either list,
    /// changing one or running a command in it a path inside `changeAllowlist`.
    ///
    /// @param may                 what the agent may do on the host
    /// @param guards              what each request passes through before it happens
    /// @param readAllowlist       the folders the agent may read
    /// @param changeAllowlist     the folders the agent may read and change, and run commands in
    /// @param checkerInstructions the text the checker model judges every host request against;
    ///                            unused with [LampHostAccessGuards#ALLOWLISTS]
    public record HostAccess(LampHostAccess may, LampHostAccessGuards guards, Tuple<String> readAllowlist,
                             Tuple<String> changeAllowlist, String checkerInstructions) {
        public HostAccess {
            for (String folder : readAllowlist.addAll(changeAllowlist))
                if (folder.contains(":") || folder.contains("\n"))
                    throw new IllegalArgumentException("an allowlist folder cannot hold a colon or a line break: " + folder);
        }

        /// Whether commands would run with nothing but the allowlists in their way: no checker,
        /// and nobody asked. Allowed, because it is the user's machine; oillamp warns loudly
        /// whenever a lamp is set up so, with the problem `OIL-HOSTACCESS-016`.
        public boolean runsCommandsUnchecked() {
            return may == LampHostAccess.MAY_READ_CHANGE_RUN && !guards.checks();
        }
    }

    /// When oillamp saves a lamp by itself, so that it can go back there: the `[autosave]` table
    /// of its `oillamp.toml`, as [LampDirectory#autosave()] reads it and [LampDirectory#autosave(Autosave)]
    /// writes it. A save someone asks for, with [LampDirectory#save(String)], happens whatever these say.
    ///
    /// @param startup   as a session starts, before the sandbox runs. Off unless switched on
    /// @param shutdown  as a session ends, after the sandbox has stopped. Off unless switched on
    /// @param beforeRun just before a job's run wakes the agent, so that what the person changed
    ///                  and what the run changed are separate snapshots. On unless switched off
    /// @param afterRun  as a job's run ends, with the agent's last message. A job's prompt tells
    ///                  the agent what its last runs said and changed from these, so without them
    ///                  it is told nothing about them. On unless switched off
    /// @param chatQuietMinutes how long a chat must have been quiet before its questions are
    ///                  saved, together. They are saved too as a job's run begins, and as the
    ///                  session ends, whatever `shutdown` says. 0 saves around each question as
    ///                  `beforeRun` and `afterRun` say for a job's run instead. 10 unless changed,
    ///                  and at most a day, 1440
    public record Autosave(boolean startup, boolean shutdown, boolean beforeRun, boolean afterRun, int chatQuietMinutes) {}

    /// Which web servers inside a lamp's sandbox the host's browser may open: the `[web]` table
    /// of its `oillamp.toml`, as [LampDirectory#web()] reads it and [LampDirectory#web(Web)]
    /// writes it.
    ///
    /// A session publishes the listed ports as it opens, unless `publish` is
    /// [LampWebPublishing#OFF], whether or not anything in the sandbox listens on them yet. With
    /// [LampWebPublishing#ASK] and [LampWebPublishing#ANY], ports the agent opens during the
    /// session may follow. Each published port reaches the host as a [LampWebPort], in
    /// [LampSessionStatus#webPorts()].
    ///
    /// @param publish which ports are published
    /// @param ports   the listed ports, sorted by name, as the file reads back
    public record Web(LampWebPublishing publish, Tuple<ListedPort> ports) {

        /// One entry of `web.ports`: a name, and the port inside the sandbox it names.
        ///
        /// The engine refuses a name other than up to 32 lowercase letters, digits and dashes, a
        /// port outside 1024–65535 or one of oillamp's own in the sandbox (3128, 3129 and 2828),
        /// a port of one of the lamp's `[[network.forwards]]`, and a name or port listed twice.
        ///
        /// @param name        what the port is for, such as `opencode`; a published port's
        ///                    [LampWebPort#name()]
        /// @param sandboxPort the port inside the sandbox, such as `4096`
        public record ListedPort(String name, int sandboxPort) {
            public ListedPort {
                if (name.contains(",") || name.contains("="))
                    throw new IllegalArgumentException("a listed port's name cannot hold a comma or an equals sign: " + name);
            }
        }
    }

    /// An MCP server that a lamp's harnesses get, pi and opencode alike: one `[[network.mcp]]`
    /// entry of its `oillamp.toml` or of `~/.config/oillamp/config.toml`, as
    /// [LampDirectory#mcp()] reads them and [LampDirectory#mcp(McpServer)] writes one.
    ///
    /// MCP, the Model Context Protocol, is how a harness finds tools it does not have built in.
    /// The harnesses inside the sandbox never connect to [#url()] themselves: oillamp, on the
    /// host, sends each of their requests on to it, and adds the token when the server has one.
    /// The token never enters the sandbox. A session sets the servers up in both harnesses as it
    /// starts, and takes away any that the files no longer list.
    ///
    /// The engine refuses a name other than up to 32 lowercase letters, digits and dashes, the
    /// name `oillamp`, which its host tools have, an address other than `http://` or `https://`
    /// with a host, a token variable that is not the name of an environment variable, and a
    /// description of more than one line or 300 characters.
    ///
    /// @param name           what the harnesses call the server, such as `my-knowledge-mcp`
    /// @param url            where oillamp sends the requests, such as `https://mcp.corp.example.com/mcp`
    /// @param bearerTokenEnv the variable, in the environment the engine is started from, that
    ///                       holds the token oillamp sends as `Authorization: Bearer <token>`;
    ///                       empty for a server that needs none
    /// @param description    what the server offers, in a sentence, for the agent; may be empty
    public record McpServer(String name, URI url, String bearerTokenEnv, String description) {}

    // ─── conversations ─────────────────────────────────────────────────────────────────────

    /// Every conversation the agent had in the lamp at `directory`, the most recent first. Works
    /// whether or not the lamp is running, and reads the files directly, so it is quick enough
    /// to call whenever something may have changed.
    ///
    /// The agent writes these files, so they are read as the agent's work: no link is followed,
    /// not even a directory on the way, and a file that is not a conversation is left out.
    public static List<LampConversation> conversations(Path directory) {
        Optional<Path> sessions = agentHome(directory).flatMap(home -> directoryWithoutLinks(home, SESSIONS));
        if (sessions.isEmpty()) return List.of();
        List<LampConversation> found = new ArrayList<>();
        for (Path folder : listed(sessions.get())) {
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) continue;
            for (Path file : listed(folder)) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".jsonl") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    continue;
                try {
                    if (Files.size(file) > LARGEST_CONVERSATION) continue;
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    InternalPiSessionFileUtil.parse(SESSIONS + "/" + folder.getFileName() + "/" + name, lines).ifPresent(found::add);
                } catch (IOException | UncheckedIOException unreadable) {
                    // Being written, or gone since it was listed: left out until the next look.
                    LOG.debug("Left out the conversation {}, which could not be read", file, unreadable);
                }
            }
        }
        found.sort(Comparator.comparing(LampConversation::modified).reversed());
        return List.copyOf(found);
    }

    /// The conversation named `id`, or by a unique beginning of it of at least four characters.
    public static Optional<LampConversation> conversation(Path directory, String id) {
        String wanted = id.strip();
        if (wanted.length() < 4) return Optional.empty();
        List<LampConversation> matching = conversations(directory).stream().filter(c -> c.id().startsWith(wanted)).toList();
        return matching.size() == 1 ? Optional.of(matching.getFirst()) : Optional.empty();
    }

    /// The head of the conversation `id` of the lamp at `directory`, as [#conversationHead(String)]
    /// reads it, whether or not the lamp is running.
    public static Optional<LampConversationHead> conversationHead(Path directory, String id) {
        return treeOf(directory, id).flatMap(tree -> tree.lastMessage().map(last -> headOf(directory, tree, last)));
    }

    /// The head of the conversation `id` of the lamp at `directory` at its message `messageId`, as
    /// [#conversationHead(String, String)] reads it, whether or not the lamp is running.
    public static Optional<LampConversationHead> conversationHead(Path directory, String id, LampMessageId messageId) {
        return treeOf(directory, id).flatMap(tree -> tree.message(messageId.value()).map(message -> headOf(directory, tree, message)));
    }

    /// The transcript of the conversation `id` of the lamp at `directory`, as
    /// [#transcript(String)] reads it, whether or not the lamp is running.
    public static Optional<LampTranscript> transcript(Path directory, String id) {
        return treeOf(directory, id).flatMap(tree -> tree.lastMessage().map(tree::transcriptTo));
    }

    /// The transcript of the conversation of `head` up to its message, as
    /// [#transcript(LampConversationHead)] reads it, whether or not the lamp is running.
    public static Optional<LampTranscript> transcript(Path directory, LampConversationHead head) {
        return treeOf(directory, head.conversationId())
                .flatMap(tree -> tree.message(head.messageId().value()).map(tree::transcriptTo));
    }

    /// The conversation of the lamp at `directory` that a client started with the key `key`, as
    /// [#conversationWithKey(String)] finds it, whether or not the lamp is running.
    public static Optional<LampConversation> conversationWithKey(Path directory, String key) {
        for (LampConversation conversation : conversations(directory))
            if (linesOf(directory, conversation).flatMap(InternalTranscriptUtil::tree)
                    .flatMap(InternalTranscriptUtil.Tree::key).filter(key::equals).isPresent())
                return Optional.of(conversation);
        return Optional.empty();
    }

    private static LampConversationHead headOf(Path directory, InternalTranscriptUtil.Tree tree, InternalTranscriptUtil.Node message) {
        String version = InternalTranscriptUtil.historyVersion(readSmallFile(directory.resolve(".oillamp").resolve("history-version")));
        return new LampConversationHead(tree.conversationId(), new LampMessageId(message.messageId()), tree.stateAt(message),
                InternalTranscriptUtil.revision(version, tree.conversationId(), message.messageId()));
    }

    private static Optional<InternalTranscriptUtil.Tree> treeOf(Path directory, String id) {
        return conversation(directory, id).flatMap(found -> linesOf(directory, found)).flatMap(InternalTranscriptUtil::tree);
    }

    /// The lines of `conversation`'s file, read as [#conversations] reads them: without following
    /// a link on the way.
    static Optional<List<String>> linesOf(Path directory, LampConversation conversation) {
        Optional<Path> home = agentHome(directory);
        Path relative = Path.of(conversation.file());
        if (home.isEmpty() || relative.getParent() == null) return Optional.empty();
        Optional<Path> folder = directoryWithoutLinks(home.get(), relative.getParent().toString());
        if (folder.isEmpty()) return Optional.empty();
        Path file = folder.get().resolve(relative.getFileName());
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > LARGEST_CONVERSATION) return Optional.empty();
            return Optional.of(Files.readAllLines(file, StandardCharsets.UTF_8));
        } catch (IOException | UncheckedIOException unreadable) {
            return Optional.empty();
        }
    }

    private static Optional<String> readSmallFile(Path file) {
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 4096) return Optional.empty();
            return Optional.of(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException unreadable) {
            return Optional.empty();
        }
    }

    /// Deletes the conversation named `id` from the lamp at `directory`, for good.
    ///
    /// Deleting the conversation the agent is working in makes that run fail; the next one starts
    /// afresh.
    ///
    /// @throws IOException when there is no such conversation, or it could not be deleted
    public static void forget(Path directory, String id) throws IOException {
        LampConversation doomed = conversation(directory, id)
                                .orElseThrow(() -> new IOException("the lamp has no conversation called '" + id + "'"));
        Path home = agentHome(directory).orElseThrow(() -> new IOException("the lamp has no agent home"));
        Path file = home.resolve(doomed.file());
        // Found by listing without following links, so it is a plain file where it should be.
        Files.delete(file);
    }

    private static Optional<Path> directoryWithoutLinks(Path from, String relative) {
        Path at = from;
        for (Path part : Path.of(relative)) {
            at = at.resolve(part);
            if (!Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        }
        return Optional.of(at);
    }

    private static List<Path> listed(Path directory) {
        try (var entries = Files.list(directory)) {
            return entries.toList();
        } catch (IOException unreadable) {
            return List.of();
        }
    }

    /// The agent's home in the lamp at `directory`: the directory the sandbox sees as
    /// `/home/agent`. Nothing, before the lamp was first started.
    /// A host workspace mounted over `~/workspace` is separate from this directory.
    ///
    /// For an application that reads what the agent keeps there, such as a harness's saved
    /// conversations, while the sandbox runs or not. The agent writes it, so read it as the
    /// agent's work: never follow a link in it, and never trust a name in it to be a plain name.
    public static Optional<Path> agentHome(Path directory) {
        try (var entries = Files.list(directory)) {
            List<Path> homes = entries.filter(entry -> entry.getFileName().toString().startsWith(AGENT_DIR_PREFIX))
                                .filter(entry -> Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS))
                                .toList();
            return homes.size() == 1 ? Optional.of(homes.getFirst()) : Optional.empty();
        } catch (IOException notThere) {
            return Optional.empty();
        }
    }

    /// The models the agent of a lamp given `service` and `key` with [LampDirectory#modelService(URI)] and
    /// [LampDirectory#modelKey(String)] is offered, in the service's order. Asked on this machine, without the
    /// engine, so an application can offer them in its settings before any lamp runs.
    ///
    /// The service is asked where the engine's relay asks it: under its own path, such as
    /// `http://127.0.0.1:11434/v1/models` for Ollama, or under `/v3` without one, as for Eden AI.
    /// The key goes with the request as `Authorization: Bearer`, and nowhere else: no proxy, no
    /// redirect. For Eden AI only the models served in the EU are listed, as in the sandbox.
    ///
    /// @throws IllegalArgumentException when the engine would refuse `service`, such as plain
    ///                                  `http` anywhere but on this machine
    /// @throws IOException              when the service cannot be asked, or refuses; the message
    ///                                  says why, in words an application can show
    public static List<String> models(URI service, String key) throws IOException, InterruptedException {
        return InternalModelListUtil.of(service, Optional.of(key));
    }

    /// The models a service offers without a key, such as a model server on this machine or
    /// Eden AI, whose list is public. See [#models(URI, String)].
    public static List<String> models(URI service) throws IOException, InterruptedException {
        return InternalModelListUtil.of(service, Optional.empty());
    }

    /// The sandboxes running on this machine, whoever started them: this application, another
    /// one, or a person with `oillamp at`. What `oillamp list` answers. Each names its lamp's
    /// directory, so an application can find lamps it did not make, and [LampDirectory#join]
    /// them.
    ///
    /// Asked of podman, by the labels oillamp gives each sandbox, not of a list oillamp keeps:
    /// such a list could be wrong, and would be after a session was killed. A lamp whose sandbox
    /// does not run is not among them; nothing on this machine knows of it but its directory.
    ///
    /// @throws LampFailedException when podman could not be asked; the problem says why
    /// @throws IOException         when the engine's process could not be started at all
    public static List<LampSandbox> running() throws IOException, InterruptedException, LampFailedException {
        return running(Lamp::sameJava);
    }

    /// The sandboxes running on the machine the engine `launcher` starts runs on. See [#running()].
    public static List<LampSandbox> running(LampLauncher launcher) throws IOException, InterruptedException, LampFailedException {
        return List.copyOf(answer(runToEnd(launcher, List.of(), "list"), LampEvent.Sandboxes.class).sandboxes().toList());
    }

    /// The lamp directory.
    public Path directory() { return directory; }

    /// Takes a snapshot of this lamp while its sandbox runs, as [LampDirectory#save] does. Programs in
    /// the sandbox may be writing at that moment, so the snapshot is marked as a running save.
    ///
    /// Blocks until it is done. What the engine reports goes to this lamp's listeners.
    ///
    /// @return the snapshot, or empty when nothing changed since the last one
    /// @throws LampFailedException      when the lamp could not be saved; the problem says why
    /// @throws IOException when the engine's process could not be started at all
    public Optional<LampSave> save(String message) throws IOException, InterruptedException, LampFailedException {
        return save(launcher, listeners, directory, message);
    }

    /// Every branch of this lamp's history, as [LampDirectory#branches] lists them.
    public List<LampBranch> branches() throws IOException, InterruptedException, LampFailedException {
        return branches(launcher, listeners, directory);
    }

    /// Starts a branch at the newest snapshot of the branch this lamp is on, while its sandbox
    /// runs, as [LampDirectory#branch(String)] does: [#save] first, and the branch holds the lamp
    /// as it is now. The session goes on, on the branch it was on.
    public LampBranch branch(String name) throws IOException, InterruptedException, LampFailedException {
        return branch(launcher, listeners, directory, name);
    }

    /// Starts a branch at `snapshot`, which may be on any branch, as
    /// [LampDirectory#branch(String, String)] does. The session goes on, on the branch it was on.
    public LampBranch branch(String name, String snapshot) throws IOException, InterruptedException, LampFailedException {
        return branch(launcher, listeners, directory, name, snapshot);
    }

    /// This lamp's schedule, as [LampDirectory#schedule] reads it.
    public LampEvent.Schedule schedule() throws IOException, InterruptedException, LampFailedException {
        return schedule(launcher, listeners, directory);
    }

    /// Adds a repeating job, as [LampDirectory#repeat] does. The running session sees it at once.
    public LampJob repeat(String cron, String prompt) throws IOException, InterruptedException, LampFailedException {
        return addJob(launcher, listeners, directory, "--cron", cron, prompt);
    }

    /// Adds a job that runs once, as [LampDirectory#once] does. The running session sees it at once.
    public LampJob once(String at, String prompt) throws IOException, InterruptedException, LampFailedException {
        return addJob(launcher, listeners, directory, "--at", at, prompt);
    }

    /// Every conversation the agent had in this lamp, the most recent first.
    public List<LampConversation> conversations() { return conversations(directory); }

    /// The conversation named by `id` or a unique beginning of it.
    public Optional<LampConversation> conversation(String id) { return conversation(directory, id); }

    /// Deletes a conversation for good. See [Lamp#forget(Path, String)].
    public void forget(String conversation) throws IOException { forget(directory, conversation); }

    /// Takes a job off the schedule, as [LampDirectory#unschedule] does.
    public void unschedule(String job) throws IOException, InterruptedException, LampFailedException {
        runToEnd(launcher, listeners, "schedule", directory.toString(), "remove", job).orThrow();
    }

    /// Allows or refuses what the session asked the person about: a host request, with a
    /// [LampEvent.HostAccessAsked], or publishing a port, with a [LampEvent.WebPortAsked].
    /// Allowing lets that one request go on, or publishes that one port; it allows no other.
    /// A question nobody decides about is answered no after a minute.
    ///
    /// Runs `oillamp answer <dir> yes|no -- <request>` as a short-lived engine process.
    ///
    /// @param request the event's `what` ([LampEvent.HostAccessAsked#what()] or
    ///                [LampEvent.WebPortAsked#what()]), as it was given
    /// @throws LampFailedException when the session waits on no such request, or is not running
    public void decidePermission(String request, boolean allowed) throws IOException, InterruptedException, LampFailedException {
        runToEnd(launcher, listeners, "answer", directory.toString(), allowed ? "yes" : "no", "--", request).orThrow();
    }

    /// Wakes the agent with `prompt`, and waits until it has answered.
    ///
    /// The session holds one agent, which works on one thing at a time. When it is busy, with a
    /// job or with another question, this waits its turn.
    ///
    /// A question is not saved by itself. The questions of a chat are saved together, in one
    /// [CHAT][LampSaveKind#CHAT] snapshot, once the chat has been quiet for
    /// `autosave.chat_quiet_minutes`, as a job's run begins, or as the session ends, so the
    /// result names no snapshot. Only with `chat_quiet_minutes = 0` is the lamp saved before and
    /// after each question, as for a job's run, and the result names the snapshot taken after it,
    /// unless `autosave.after_run` is off.
    ///
    /// Blocks until the agent is done, which can take minutes. What the engine reports goes to
    /// this lamp's listeners.
    ///
    /// @return how it ended, and what the agent said at the end
    /// @throws LampFailedException      when the session is not running or is ending; the problem says why
    /// @throws IOException when the engine's process could not be started at all
    public LampEvent.RunFinished ask(String prompt) throws IOException, InterruptedException, LampFailedException {
        return ask(LampPrompt.fresh(prompt));
    }

    /// Asks the agent `question`, where it says: in a new conversation, or in one of the agent's
    /// conversations, where it stands, after one of its entries, or instead of one of its
    /// questions. Otherwise as [#ask(String)].
    ///
    /// @throws LampFailedException when the conversation or the entry is not there, or the session is not
    ///                running; the problem says which
    public LampEvent.RunFinished ask(LampPrompt question) throws IOException, InterruptedException, LampFailedException {
        return ask(launcher, listeners, directory, question);
    }

    /// Hands the agent `question`, and returns at once with the run that will answer it.
    ///
    /// For an application that shows the answer as it is written: the run's events, from
    /// [LampEvent.RunStarted] through each [LampEvent.RunProgress] to [LampEvent.RunFinished],
    /// arrive at this lamp's listeners, with the returned run's id. When the agent is busy, the
    /// run waits its turn, and [LampEvent.RunQueued] says so.
    ///
    /// @throws LampFailedException when the conversation or the entry is not there, or the session is ending
    public LampRun send(LampPrompt question) throws IOException, InterruptedException, LampFailedException {
        Ran ran = InternalLampUtil.runToEnd(launcher, listeners, Map.of(), Optional.of(question.toJson()),
                InternalLampUtil.askFromInput(directory, "--no-wait"));
        for ( LampEvent event : ran.events() )
            if (event instanceof LampEvent.RunAccepted(LampRun run))
                return run;
        ran.orThrow();
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no run"));
    }

    // ─── runs a client follows, and the conversations they write ──────────────────────────
    //
    // Specified by Submitting_A_Run_Spec, Keeping_Run_Messages_Spec,
    // Sharing_Conversation_State_Spec and Calling_Client_Tools_Spec; not implemented yet.

    /// Hands the agent `question`, and returns at once with the handle of the run that answers it.
    ///
    /// `observer` receives that run's events and no others, from the first: it is bound to the run
    /// before the agent can start it, so a client never has to tell its run from another one by
    /// the question's text. [LampRunHandle] says which events, and in which order. This lamp's
    /// listeners receive them too, as they do every run's.
    ///
    /// An observer that throws loses that event; the run, and the events after it, go on.
    ///
    /// Every question goes through the same checks whether it is submitted, [asked][#ask(LampPrompt)]
    /// or [sent][#send]: a client may give any [LampPrompt] to those too.
    ///
    /// @throws IllegalArgumentException when the question cannot be asked as it is, which
    ///                                  [LampPrompt] says where it can tell
    /// @throws LampFailedException      when the conversation, the entry or the head is not there
    ///                                  or no longer current (`OIL-CONVERSATION-001`, `-002`), a
    ///                                  message id or conversation key is taken (`-003`, `-004`),
    ///                                  a client tool has the name of one of the agent's own
    ///                                  (`OIL-RUN-002`), or the session is not running
    ///                                  (`OIL-SESSION-001`) or is ending (`OIL-SESSION-003`). No
    ///                                  event reaches `observer` then
    public LampRunHandle submit(LampPrompt question, Consumer<LampEvent> observer)
            throws IOException, InterruptedException, LampFailedException {
        InternalRunBinding binding = new InternalRunBinding(observer);
        bindings.add(binding);
        try {
            Ran ran = InternalLampUtil.runToEnd(launcher, listeners, Map.of(), Optional.of(question.toJson()),
                    InternalLampUtil.askFromInput(directory, "--no-wait"));
            for (LampEvent event : ran.events())
                if (event instanceof LampEvent.RunAccepted(LampRun run)) {
                    binding.bind(run.id());
                    binding.completion().whenComplete((finished, failed) -> bindings.remove(binding));
                    return new Handle(run, binding);
                }
            ran.orThrow();
            throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no run"));
        } catch (IOException | InterruptedException | LampFailedException | RuntimeException failed) {
            bindings.remove(binding);
            throw failed;
        }
    }

    /// What [#submit] returns.
    private final class Handle implements LampRunHandle {
        private final LampRun run;
        private final InternalRunBinding binding;

        Handle(LampRun run, InternalRunBinding binding) {
            this.run = run;
            this.binding = binding;
        }

        @Override public LampRun run() { return run; }

        @Override public java.util.concurrent.CompletionStage<LampEvent.RunFinished> completion() {
            return binding.completion().minimalCompletionStage();
        }

        @Override public void cancel() throws IOException, InterruptedException, LampFailedException {
            if (binding.completion().isDone()) return;
            Ran ran = runToEnd(launcher, listeners, "cancel", directory.toString(), run.id());
            if (ran.status() == LampExitStatus.SUCCESS) return;
            // The run may have ended while the engine was asked; then there was nothing to stop.
            try {
                binding.completion().get(5, TimeUnit.SECONDS);
                return;
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException notEnded) {
                ran.orThrow();
            }
        }

        @Override public void answerToolCall(LampToolCallId toolCallId, String result, boolean failed)
                throws IOException, InterruptedException, LampFailedException {
            answer(toolCallId, result, failed, Optional.of(run.id()));
        }
    }

    /// Answers the call `toolCallId` of a [client tool][LampClientTool], which the run in progress
    /// waits for, from any program of the session: the agent receives `result` as the tool's
    /// output, or, with `failed`, as its error, and goes on. The run reports it as a
    /// [LampAgentProgress.ToolResult]. Only the run in progress can wait, so the call alone names
    /// it; [LampEvent.AgentStatus#toolCallWaiting()] says which call that is.
    ///
    /// @throws LampFailedException when no such call is waiting, because there never was one, it
    ///                             was answered already, its run was cancelled, or it stopped
    ///                             waiting (`OIL-RUN-001`)
    public void answerToolCall(LampToolCallId toolCallId, String result, boolean failed)
            throws IOException, InterruptedException, LampFailedException {
        answer(toolCallId, result, failed, Optional.empty());
    }

    private void answer(LampToolCallId toolCallId, String result, boolean failed, Optional<String> run)
            throws IOException, InterruptedException, LampFailedException {
        List<String> command = new ArrayList<>(List.of("answer", directory.toString()));
        if (failed) command.add("--failed");
        run.ifPresent(id -> command.addAll(List.of("--run", id)));
        command.addAll(List.of("--", "tool", toolCallId.value()));
        InternalLampUtil.runToEnd(launcher, listeners, Map.of(), Optional.of(result), command.toArray(String[]::new)).orThrow();
    }

    /// The head of the conversation named by `id`, or a unique beginning of it, as the other
    /// methods here take it too: at its message written last, with the state there. Empty when
    /// there is no such conversation.
    ///
    /// A head read while a run works in the conversation is where the conversation stands at that
    /// moment; a question continued from it waits for the run, and conflicts when the run added a
    /// message after it.
    public Optional<LampConversationHead> conversationHead(String id) {
        return conversationHead(directory, id);
    }

    /// The head of the conversation `id` at its message `messageId`, on whatever branch that
    /// message is. Empty when there is no such conversation, or no such message in it.
    public Optional<LampConversationHead> conversationHead(String id, LampMessageId messageId) {
        return conversationHead(directory, id, messageId);
    }

    /// The messages of the conversation `id` from its first one to the one written last, on that
    /// message's branch. Empty when there is no such conversation.
    ///
    /// Every message is there, also those the agent's harness no longer gives the model because
    /// it summed them up to save room; the summary is not a message.
    public Optional<LampTranscript> transcript(String id) {
        return transcript(directory, id);
    }

    /// The messages of `head`'s conversation from the first one to `head`'s message, on that
    /// message's branch, as [#transcript(String)] reads them. Empty when there is no such
    /// conversation or message.
    public Optional<LampTranscript> transcript(LampConversationHead head) {
        return transcript(directory, head);
    }

    /// The conversation a client started with [LampPrompt#withConversationKey] `key`. Empty when
    /// none has it.
    public Optional<LampConversation> conversationWithKey(String key) {
        return conversationWithKey(directory, key);
    }

    /// Has the agent answer with `id`, a model as the service names it, from its next run on, as
    /// [LampDirectory#model(String)] would have had it from the start: in new conversations and in old ones,
    /// for questions and scheduled jobs alike, and as pi's default. A run in progress finishes on
    /// the model it started with. The session's service and key stay as they are; changing those
    /// needs a new session.
    ///
    /// @throws IllegalArgumentException when `id` is empty or has spaces, which no service's
    ///                                  model has
    /// @throws LampFailedException when the session is not running
    public void useModel(String id) throws IOException, InterruptedException, LampFailedException {
        if (!id.matches(MODEL_ID))
            throw new IllegalArgumentException("not a model as a service names it: \"" + id + "\"");
        runToEnd(launcher, listeners, "model", directory.toString(), id).orThrow();
    }

    /// Has the agent follow `text` from its next run on, in place of the instructions the session
    /// had, as [LampDirectory#instructions(String)] would have had it from the start: in new
    /// conversations and in old ones, for questions and scheduled jobs alike. A run in progress
    /// finishes with the instructions it started with. For instructions that depend on what the
    /// user may change while the agent is awake, such as the language it is to answer in.
    ///
    /// The text goes to the engine in its environment, as at the start.
    ///
    /// @throws IllegalArgumentException when `text` is blank, or longer than 64 KiB
    /// @throws LampFailedException when the session is not running
    public void useInstructions(String text) throws IOException, InterruptedException, LampFailedException {
        checkInstructions(text);
        InternalLampUtil.runToEnd(launcher, listeners, Map.of(INSTRUCTIONS_VARIABLE, text),
                "instructions", directory.toString(), "--instructions-env", INSTRUCTIONS_VARIABLE).orThrow();
    }

    /// Throws [IllegalArgumentException] for instructions the engine would refuse: blank, or
    /// longer than [#LONGEST_INSTRUCTIONS].
    static void checkInstructions(String text) {
        if (text.isBlank()) throw new IllegalArgumentException("instructions cannot be blank");
        if (text.getBytes(StandardCharsets.UTF_8).length > LONGEST_INSTRUCTIONS)
            throw new IllegalArgumentException("instructions cannot be longer than " + LONGEST_INSTRUCTIONS / 1024 + " KiB");
    }

    /// Stops the run the agent is working on. What it did until then is saved, as for any run,
    /// and its [LampEvent.RunFinished] says it was [cancelled][LampRunOutcome#CANCELLED].
    ///
    /// @throws LampFailedException when the agent is not working on anything
    public void cancel() throws IOException, InterruptedException, LampFailedException {
        runToEnd(launcher, listeners, "cancel", directory.toString()).orThrow();
    }

    /// Stops `run`: the one in progress, or one still waiting, which then never starts.
    ///
    /// @throws LampFailedException when no such run is in progress or waiting
    public void cancel(String run) throws IOException, InterruptedException, LampFailedException {
        runToEnd(launcher, listeners, "cancel", directory.toString(), run).orThrow();
    }

    /// What the agent is doing: the run in progress, if any, and the runs waiting.
    ///
    /// @throws LampFailedException when the session is not running
    public LampEvent.AgentStatus agentStatus() throws IOException, InterruptedException, LampFailedException {
        Ran ran = runToEnd(launcher, listeners, "status", directory.toString());
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.AgentStatus status) return status;
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no status of the agent"));
    }

    /// Opens a shell into the sandbox, as the agent user, in a new terminal window on the user's
    /// desktop: the terminal the lamp's `terminal` setting names, or the desktop's own. Closing
    /// the window does not end the session; the session ending closes the shell.
    ///
    /// Runs `oillamp shell <dir> --window` as a short-lived engine process.
    ///
    /// @throws LampFailedException when the session is not running, or no terminal could be opened
    public void openShell() throws IOException, InterruptedException, LampFailedException {
        runToEnd(launcher, listeners, "shell", directory.toString(), "--window").orThrow();
    }

    /// Opens the sandbox's desktop in a viewer window of its own on the user's desktop, as
    /// `oillamp view <dir>` does. Closing the window does not end the session. A viewer that
    /// could not be started is reported by the session, as a [LampEvent.Warning].
    ///
    /// @throws LampFailedException when the session is not running
    public void openViewer() throws IOException, InterruptedException, LampFailedException {
        runToEnd(launcher, listeners, "view", directory.toString()).orThrow();
    }

    /// Opens a new terminal window on the user's desktop that reports what the session reports,
    /// as it happens, as `oillamp follow <dir>` does in a terminal. Closing the window does not
    /// end the session; the session ending ends the following.
    ///
    /// Runs `oillamp follow <dir> --window` as a short-lived engine process.
    ///
    /// @throws LampFailedException when the session is not running, or no terminal could be opened
    public void openFollower() throws IOException, InterruptedException, LampFailedException {
        runToEnd(launcher, listeners, "follow", directory.toString(), "--window").orThrow();
    }

    /// Waits until the session is running, the engine has ended, or `limit` has passed.
    ///
    /// @return true once the session is running. False if it ended without getting there, in
    ///         which case the events said why, or if it is still starting after `limit`
    public boolean awaitRunning(Duration limit) throws InterruptedException {
        runningOrEnded.await(limit.toMillis(), TimeUnit.MILLISECONDS);
        return opened.isPresent() && exit.isEmpty();
    }

    /// Runs a command in the sandbox, as the agent user, with the agent's shell environment and
    /// no terminal. The returned process's standard input, output and error are the command's.
    ///
    /// For example `lamp.exec("opencode", "acp")` starts a harness whose standard input and output
    /// the application then speaks a protocol over.
    ///
    /// @throws IllegalStateException when the session is not running
    /// @throws IOException           when ssh could not be started at all
    public Process exec(String... command) throws IOException {
        return launcher.exec(commandLine(command));
    }

    /// The command line [#exec] runs: the engine's ssh command, followed by `command`, each
    /// argument quoted so the sandbox's shell receives it exactly as given.
    ///
    /// For an application that wants to start the process itself, for example with its own
    /// working directory or redirections.
    ///
    /// @throws IllegalStateException when the session is not running
    public List<String> commandLine(String... command) {
        LampEvent.SessionOpened session = opened.filter(ignored -> exit.isEmpty())
                .orElseThrow(() -> new IllegalStateException(
                        "the lamp at " + directory + " is not running"));
        List<String> line = new ArrayList<>();
        for (String part : session.command()) line.add(part);
        for (String argument : command) line.add(quoted(argument));
        return List.copyOf(line);
    }

    /// ssh joins its arguments with spaces and gives them to a shell in the sandbox. Quoting each
    /// one keeps spaces, quotes and `$` in an argument from being read by that shell.
    private static String quoted(String argument) {
        return "'" + argument.replace("'", "'\\''") + "'";
    }

    /// The Unix socket of the sandbox's desktop, for an application that shows it in a window of
    /// its own. It speaks VNC (RFB 3.8) with no password: only this user can open the socket.
    ///
    /// @throws IllegalStateException when the session is not running
    public Path desktop() {
        return opened.filter(ignored -> exit.isEmpty()).map(LampEvent.SessionOpened::desktop)
                .orElseThrow(() -> new IllegalStateException("the lamp at " + directory + " is not running"));
    }

    /// What the session said when it opened: how to reach its sandbox, its desktop, and the
    /// desktop's own size.
    ///
    /// @throws IllegalStateException when the session is not running
    public LampEvent.SessionOpened session() {
        return opened.filter(ignored -> exit.isEmpty())
                .orElseThrow(() -> new IllegalStateException("the lamp at " + directory + " is not running"));
    }

    /// How the engine ended, once it has. For a joined lamp, how following ended:
    /// [LampExitStatus#SUCCESS] when the session ended, or when this lamp was closed.
    public Optional<LampExitStatus> exitStatus() { return exit; }

    /// Ends the session and waits until the engine has shut the sandbox down.
    ///
    /// Closing the engine's standard input is the signal. The engine then stops the container,
    /// which takes up to `timeouts.stop_seconds`, and exits. A lamp that is still starting stops
    /// starting, as `oillamp at` does on Ctrl-C: a sandbox image being built is not finished, a
    /// sandbox that came up part of the way is removed, and [#exitStatus()] is then
    /// [LampExitStatus#INTERRUPTED].
    ///
    /// After [#leaveRunning()], this ends nothing and returns at once.
    ///
    /// Interrupting the waiting thread stops the wait, not the shutdown.
    @Override public void close() {
        try {
            engine.getOutputStream().close();
        } catch (IOException alreadyGone) {
            // The pipe could not be closed because the engine is no longer reading it.
        }
        if (!holding) return;
        try {
            ended.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /// Lets the session go on after this application is gone, until [#stop()] or
    /// `oillamp stop <dir>` ends it. [LampDirectory#join] finds it again.
    ///
    /// For an application that closes while the agent should keep working: on its schedule, say.
    /// The engine is told on its standard input, which is closed after. Its events keep coming
    /// to the listeners until this application exits.
    ///
    /// A lamp that is still starting goes on starting, and runs on in the same way;
    /// [LampDirectory#join] finds it once its session runs.
    ///
    /// Without this, the session ends when the application does, however it ends, so a crash
    /// never leaves a sandbox running. On a lamp this application joined, it is the same as
    /// [#close()].
    public void leaveRunning() {
        holding = false;
        try (var input = engine.getOutputStream()) {
            input.write((LEAVE_RUNNING + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException alreadyGone) {
            // The engine has ended, so there is nothing left to leave running.
        }
    }

    /// Ends the session, whoever started it, and waits until it has ended: the sandbox is
    /// shut down and the lamp saved.
    ///
    /// @throws LampFailedException when no session is running
    public void stop() throws IOException, InterruptedException, LampFailedException {
        runToEnd(launcher, listeners, "stop", directory.toString()).orThrow();
        ended.await();
    }

    /// Whether the session ends when this lamp is closed: true for a lamp this application
    /// started, until it was left running.
    public boolean holds() { return holding; }

    void readEvents() {
        try (
            var output = new BufferedReader(new InputStreamReader(engine.getInputStream(), StandardCharsets.UTF_8))
        ) {
            String line;
            while ((line = output.readLine()) != null) {
                try {
                    LampEvent.fromJson(line).ifPresent(this::deliver);
                } catch (RuntimeException unexpected) {
                    InternalLampUtil.reportToThreadExceptionHandler(unexpected);
                }
            }
        } catch (IOException ended) {
            // The engine's output closed; it has exited, or is about to.
        } catch (Error broken) {
            // Reading broke off. No one may wait for the session on an event that will not come,
            // and the engine may go on until it is closed.
            runningOrEnded.countDown();
            throw broken;
        } finally {
            int code;
            try {
                code = engine.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                code = -1;
            }
            // Before anyone waiting hears that it ended, so that they hear why with it.
            if (code >= 0 && InternalLampUtil.endedUnexplained(code, failureReported))
                deliver(new LampEvent.Failure(InternalLampUtil.engineEnded(code, errors.text())));
            exit = Optional.of(LampExitStatus.ofCode(code).orElse(LampExitStatus.ERROR));
            for (InternalRunBinding binding : bindings) binding.abandon();
            runningOrEnded.countDown();
            ended.countDown();
        }
    }

    private void deliver(LampEvent event) {
        // The engine reports this once the session is running, with how to reach the sandbox.
        if (event instanceof LampEvent.SessionOpened session) {
            opened = Optional.of(session);
            runningOrEnded.countDown();
        }
        if (event instanceof LampEvent.Failure) failureReported = true;
        InternalLampUtil.passToListeners(listeners, event);
        for (InternalRunBinding binding : bindings) binding.offer(event);
    }

    static LampEvent.RunFinished ask(
            final LampLauncher launcher,
            final List<Consumer<LampEvent>> listeners,
            final Path directory,
            final LampPrompt question
    ) throws IOException, InterruptedException, LampFailedException
    {
        Ran ran = InternalLampUtil.runToEnd(launcher, listeners, Map.of(), Optional.of(question.toJson()),
                InternalLampUtil.askFromInput(directory));
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.RunFinished finished) return finished;
        ran.orThrow();
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no answer"));
    }

    /// Starts the engine with this process's own Java runtime and classpath, so that the
    /// application and the engine are always the same version of oillamp. The engine's error
    /// output is passed on to the application's, and its last lines are kept, to say why it
    /// ended when it could not report that itself.
    ///
    /// The engine runs in a session of its own (`setsid`), so a session left running is not hung
    /// up when the terminal the application was started from closes. One still held ends anyway,
    /// with the application.
    ///
    /// @throws IOException when this Java runtime has no `java` to start the engine with, as a
    ///                     runtime cut down for a single application may not
    private static Process sameJava(List<String> arguments, Map<String, String> environment) throws IOException {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        if (!Files.isExecutable(java))
            throw new IOException("cannot start oillamp's engine: this Java runtime has no " + java);
        List<String> command = new ArrayList<>(
                List.of(
                        "setsid",
                        java.toString(),
                        "-cp",
                        System.getProperty("java.class.path"),
                        ENGINE
                )
        );
        command.addAll(arguments);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().putAll(environment);
        return builder.start();
    }
}
