package dev.lamp;


import dev.cli.LampAgentProgress;
import dev.cli.LampClientTool;
import dev.cli.LampConversation;
import dev.cli.LampConversationHead;
import dev.cli.LampEvent;
import dev.cli.LampExitStatus;
import dev.cli.LampFile;
import dev.cli.LampHostAccess;
import dev.cli.LampHostAccessGuards;
import dev.cli.LampMessage;
import dev.cli.LampProblem;
import dev.cli.LampPrompt;
import dev.cli.LampRun;
import dev.cli.LampSaveKind;
import dev.cli.LampSessionStatus;
import dev.cli.LampWebPort;
import dev.cli.LampWebPublishing;

import dev.cli.CliCommand;
import dev.cli.LampId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import sprouts.Tuple;
import sprouts.ValueSet;

/// A lamp's session, as an application holds it after [LampClient#at] or [LampClient#join], until
/// it closes it.
///
/// ```
/// LampClient client = LampClient.local().onEvent(ui::show);
/// try (Lamp lamp = client.at(CliCommand.At.of(Path.of("/home/me/campaigns/north")))) {
///     if (lamp.awaitRunning(Duration.ofMinutes(15))) { … }
/// }   // closing ends the session and waits until the sandbox is gone
/// ```
///
/// That is for a session this application started. Closing one it [joined][LampClient#join],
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
/// client.at(CliCommand.At.of(dir).withModelService(URI.create("https://llm.example.com"))
///                        .withModelKey(new CliCommand.Secret(userKey)))
/// ```
///
/// The key goes to the engine in its environment, which only this user can read, and never onto
/// its command line or into the lamp.
///
/// An application that lets its user choose the model also gives that, with [CliCommand.At#withModel(String)]. The
/// agent then answers every question with it, in old conversations too. And an application that
/// has something to tell the agent about the world it lives in, such as how the user talks to it,
/// gives that with [CliCommand.At#withInstructions(CliCommand.Secret)]. The engine writes both into pi's own files in the
/// agent's home, so the application never needs to know where pi keeps them, or what they look
/// like.
public final class Lamp implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(Lamp.class);

    /// The engine's main class. Named as text, because this package must not depend on the engine.
    static final String ENGINE = "dev.oillamp.OilLamp";
    /// What [#leaveRunning()] writes on the engine's standard input. Named as text for the same
    /// reason as [#ENGINE].
    static final String LEAVE_RUNNING = "leave-running";
    /// Where pi keeps conversations, relative to the agent's home.
    static final String SESSIONS = ".pi/agent/sessions";
    /// How often [#renameConversation] writes the name again when pi wrote at the same moment.
    private static final int MOST_RENAMES = 20;
    /// Session files larger than this are left out. A long conversation with much tool output is
    /// a few megabytes, and pi adds up to five for each picture.
    static final long LARGEST_CONVERSATION = 512L * 1024 * 1024;
    /// The prefix of the agent directory's name in a lamp. Written out, because this package must
    /// not depend on the engine, whose layout says the same.
    static final String AGENT_DIR_PREFIX = "agent-lamp-";
    /// The conversations read so far, of every lamp this program asks about.
    private static final InternalConversationCache CONVERSATIONS = new InternalConversationCache();

    private final Path directory;
    private final LampLauncher launcher;
    private final Process engine;
    private final List<Consumer<LampEvent>> listeners;
    /// The last lines the engine wrote to its error output, for when it ends without a word.
    private final InternalLampUtil.ErrorOutput errors;
    /// Whether the engine reported a [LampEvent.Failure], which then says why it ended.
    private volatile boolean failureReported;
    /// The files of the runs that have not ended, by run.
    private final Map<LampId.Run, List<LampFile>> filesOfRuns = new ConcurrentHashMap<>();
    /// The runs [#prompt] handed over whose observers wait for their events.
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
        return InternalLampUtil.runToEnd(launcher, listeners, sprouts.Association.betweenLinked(String.class, String.class), command);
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

    // ─── conversations ─────────────────────────────────────────────────────────────────────

    /// Every conversation the agent had in the lamp at `directory`, the most recent first. Works
    /// whether or not the lamp is running, and reads the files directly. A file that has not changed
    /// since this program last read it is not read again, so this is quick enough to call whenever
    /// something may have changed.
    ///
    /// The agent writes these files, so they are read as the agent's work: no link is followed,
    /// not even a directory on the way, and a file that is not a conversation is left out.
    public static List<LampConversation> conversations(Path directory) {
        Optional<Path> home = agentHome(directory).map(in -> in.toAbsolutePath().normalize());
        if (home.isEmpty()) return List.of();
        List<LampConversation> found = new ArrayList<>(CONVERSATIONS.all(home.get(), sessionFiles(home.get())));
        found.sort(Comparator.comparing(LampConversation::modified).reversed());
        return List.copyOf(found);
    }

    /// Every file pi may keep a conversation in, relative to the agent's `home`.
    private static List<Path> sessionFiles(Path home) {
        Optional<Path> sessions = directoryWithoutLinks(home, SESSIONS);
        if (sessions.isEmpty()) return List.of();
        return listed(sessions.get()).stream()
                .filter(folder -> Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
                .flatMap(folder -> listed(folder).stream())
                .filter(file -> file.getFileName().toString().endsWith(".jsonl") && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                .map(home::relativize).toList();
    }

    /// The conversation `id` of the lamp at `directory`; empty when it has none such. A
    /// [partial][LampId.Conversation.Partial] id names the conversation whose id begins with it,
    /// when it is at least four characters long and no other conversation's id begins with it.
    public static Optional<LampConversation> conversation(Path directory, LampId.Conversation id) {
        return switch (id) {
            case LampId.Conversation.Full whole -> conversations(directory).stream()
                    .filter(conversation -> conversation.id().equals(whole)).findFirst();
            case LampId.Conversation.Partial beginning -> theOneConversationBeginningWith(directory, beginning);
        };
    }

    private static Optional<LampConversation> theOneConversationBeginningWith(Path directory, LampId.Conversation.Partial beginning) {
        if (beginning.value().length() < 4) return Optional.empty();
        List<LampConversation> matching = conversations(directory).stream()
                .filter(conversation -> conversation.id().value().startsWith(beginning.value())).toList();
        return matching.size() == 1 ? Optional.of(matching.getFirst()) : Optional.empty();
    }

    /// The head of the conversation `id` of the lamp at `directory`, as [#conversationHead(LampId.Conversation)]
    /// reads it, whether or not the lamp is running.
    public static Optional<LampConversationHead> conversationHead(Path directory, LampId.Conversation id) {
        return conversation(directory, id).flatMap(found -> found.leaf().flatMap(found::entry).map(entry -> headOf(directory, found, entry)));
    }

    /// The head of the conversation `id` of the lamp at `directory` at its message `messageId`, as
    /// [#conversationHead(LampId.Conversation, LampId.Message)] reads it, whether or not the lamp is running.
    public static Optional<LampConversationHead> conversationHead(Path directory, LampId.Conversation id, LampId.Message messageId) {
        return conversation(directory, id).flatMap(found -> found.entry(messageId).map(entry -> headOf(directory, found, entry)));
    }

    /// The conversation of the lamp at `directory` that a client started with the key `key`, as
    /// [#conversationWithKey(LampId.ConversationKey)] finds it, whether or not the lamp is running.
    public static Optional<LampConversation> conversationWithKey(Path directory, LampId.ConversationKey key) {
        return conversations(directory).stream().filter(conversation -> conversation.key().filter(key::equals).isPresent()).findFirst();
    }

    /// What the history version is when a lamp was never restored, reset or switched.
    private static final String FIRST_HISTORY_VERSION = "first";

    /// The head at `entry`. Its revision is read from the lamp's history version, in
    /// `.oillamp/history-version`, which the engine renews whenever the lamp is restored, reset or
    /// switched to another branch of its history.
    private static LampConversationHead headOf(Path directory, LampConversation conversation, LampConversation.Entry entry) {
        String version = readSmallFile(directory.resolve(".oillamp").resolve("history-version"))
                .map(String::strip).filter(text -> !text.isEmpty()).orElse(FIRST_HISTORY_VERSION);
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(
                    (version + "\n" + conversation.id() + "\n" + entry.id().value()).getBytes(StandardCharsets.UTF_8));
            return new LampConversationHead(conversation.id(), entry.id(), entry.state(), java.util.HexFormat.of().formatHex(digest, 0, 12));
        } catch (java.security.NoSuchAlgorithmException never) {
            throw new IllegalStateException("every Java runtime has SHA-256", never);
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

    /// Deletes the conversation `id` from the lamp at `directory`, for good.
    ///
    /// Deleting the conversation the agent is working in makes that run fail; the next one starts
    /// afresh. The [files][LampFile] of the conversation are deleted too, except those another
    /// conversation has as well. The lamp's snapshots still have both.
    ///
    /// @throws IOException when there is no such conversation, or it could not be deleted
    public static void deleteConversation(Path directory, LampId.Conversation id) throws IOException {
        deleteConversation(directory, id, Set.of());
    }

    /// @param inUse files to keep even though no conversation may have them yet
    private static void deleteConversation(Path directory, LampId.Conversation id, Set<LampId.File> inUse) throws IOException {
        LampConversation doomed = conversation(directory, id)
                                .orElseThrow(() -> new IOException("the lamp has no conversation called '" + id + "'"));
        Path home = agentHome(directory).orElseThrow(() -> new IOException("the lamp has no agent home"));
        InternalAgentHomeUtil.delete(home, Path.of(doomed.file()));
        Set<LampId.File> unused = filesOf(doomed);
        if (unused.isEmpty()) return;
        unused.removeAll(inUse);
        for (LampConversation other : conversations(directory)) unused.removeAll(filesOf(other));
        for (LampId.File file : unused) {
            try {
                Path directoryOfFile = Path.of(".oillamp", "files", file.hash());
                InternalAgentHomeUtil.delete(home, directoryOfFile.resolve(file.name()));
                InternalAgentHomeUtil.deleteEmptyDirectory(home, directoryOfFile);
            } catch (IOException | InvalidPathException notDeleted) {
                // The agent may have deleted it, or put a link on the way. The conversation is gone.
                LOG.debug("Could not delete the file {}", file, notDeleted);
            }
        }
    }

    private static Set<LampId.File> filesOf(LampConversation conversation) {
        return filesIn(conversation).map(LampFile::id).collect(Collectors.toCollection(HashSet::new));
    }

    private static Stream<LampFile> filesIn(LampConversation conversation) {
        return conversation.entries().stream().flatMap(entry -> switch (entry.message()) {
            case LampMessage.ToAgent toAgent -> toAgent.files().stream();
            case LampMessage.ToolResult result -> result.files().stream();
            case LampMessage.FromAgent _ -> Stream.empty();
        });
    }

    /// Gives the conversation `id` of the lamp at `directory` another name, which is then its
    /// [title][LampConversation#title()]. Works whether or not the lamp is running, also while the
    /// agent works in the conversation. A job's conversation still belongs to its
    /// [job][LampConversation#job()], and the name does not change when the conversation was
    /// [modified][LampConversation#modified()].
    ///
    /// @param name the new name. Line breaks and other control characters in it become spaces
    /// @throws IllegalArgumentException when `name` is blank, or longer than
    ///                                  [LampConversation#LONGEST_NAME] characters
    /// @throws IOException              when there is no such conversation, or its file could not be
    ///                                  written
    public static void renameConversation(Path directory, LampId.Conversation id, String name) throws IOException {
        String plain = name.replaceAll("\\p{Cntrl}+", " ").strip();
        if (plain.isEmpty()) throw new IllegalArgumentException("a conversation's name cannot be blank");
        if (plain.length() > LampConversation.LONGEST_NAME)
            throw new IllegalArgumentException("a conversation's name can be at most " + LampConversation.LONGEST_NAME + " characters long");
        LampConversation renamed = conversation(directory, id)
                                .orElseThrow(() -> new IOException("the lamp has no conversation called '" + id + "'"));
        Path home = agentHome(directory).orElseThrow(() -> new IOException("the lamp has no agent home"));
        Path file = Path.of(renamed.file());
        // pi may add an entry between the look at the last one and the new line. The new line would
        // then be the last in the file without following that entry, and pi, which goes on from the
        // last line when it opens the file, would not see the entry. Another line puts that right.
        for (int attempt = 0; attempt < MOST_RENAMES; attempt++) {
            Optional<String> last = InternalAgentHomeUtil.readLines(home, file, LARGEST_CONVERSATION, InternalPiSessionFileUtil::lastEntry);
            String entry = java.util.UUID.randomUUID().toString().substring(0, 8);
            InternalAgentHomeUtil.append(home, file, (InternalAgentHomeUtil.endsWithALineBreak(home, file) ? "" : "\n")
                    + InternalPiSessionFileUtil.nameEntry(entry, last, Instant.now(), plain) + "\n");
            Optional<String> before = InternalAgentHomeUtil.readLines(home, file, LARGEST_CONVERSATION,
                    lines -> InternalPiSessionFileUtil.entryBefore(entry, lines));
            if (before.equals(last)) return;
        }
    }

    /// Opens the file `id` of the lamp at `directory` for reading: one attached to a message of one
    /// of its conversations, or sent by the agent in one. Works whether or not the lamp is running.
    ///
    /// The agent can change anything in its home, where the files are. So this opens only a file that
    /// a conversation has, only a plain file, and never through a symbolic link, wherever on the way.
    ///
    /// @return the file, open; empty when no conversation has it, or it is not there as a plain file
    public static Optional<LampFileContent> openFile(Path directory, LampId.File id) {
        return openFile(directory, id, Optional.empty());
    }

    /// @param known the file, when it is known to be in a conversation already
    private static Optional<LampFileContent> openFile(Path directory, LampId.File id, Optional<LampFile> known) {
        Optional<Path> home = agentHome(directory);
        Optional<LampFile> file = known.or(() -> conversations(directory).stream().flatMap(Lamp::filesIn)
                .filter(found -> found.id().equals(id)).findFirst());
        if (home.isEmpty() || file.isEmpty()) return Optional.empty();
        try {
            SeekableByteChannel channel = InternalAgentHomeUtil.open(home.get(), Path.of(file.get().pathInAgentHome()));
            try {
                long size = channel.size();
                return Optional.of(new LampFileContent(file.get(), size, new InternalLimitedInputStream(Channels.newInputStream(channel), size)));
            } catch (IOException unreadable) {
                channel.close();
                throw unreadable;
            }
        } catch (IOException | InvalidPathException notThere) {
            LOG.debug("Could not open the file {}", id, notThere);
            return Optional.empty();
        }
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

    /// The models the agent of a lamp given `service` and `key` with [dev.cli.CliCommand.At#withModelService(URI)] and
    /// [dev.cli.CliCommand.At#withModelKey(dev.cli.CliCommand.Secret)] is offered, in the service's order. Asked on this machine, without the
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

    /// The lamp directory.
    public Path directory() { return directory; }

    /// A client that sends commands to this lamp the way this session starts the engine: with the
    /// same [LampLauncher], and what the engine reports goes to this lamp's listeners. For what
    /// can be done while the session runs, such as `client().run(new CliCommand.History.Save(directory(), ""))`.
    public LampClient client() { return LampClient.launchedBy(launcher, listeners); }

    /// Every conversation the agent had in this lamp, the most recent first.
    public List<LampConversation> conversations() { return conversations(directory); }

    /// The conversation `id`; empty when the lamp has none such.
    public Optional<LampConversation> conversation(LampId.Conversation id) { return conversation(directory, id); }

    /// Deletes a conversation for good. See [#deleteConversation(Path, LampId.Conversation)].
    /// The files of a run that has not ended are kept too.
    public void deleteConversation(LampId.Conversation id) throws IOException {
        Set<LampId.File> inUse = new HashSet<>();
        for (List<LampFile> files : filesOfRuns.values()) files.forEach(file -> inUse.add(file.id()));
        deleteConversation(directory, id, inUse);
    }

    /// Opens a file of one of the lamp's conversations for reading. See [#openFile(Path, LampId.File)].
    ///
    /// Also opens the files of a run that has not ended, which its conversation may not have yet: those
    /// attached to a question that waits its turn, and one the agent sent a moment ago. So a
    /// client can read a file as soon as an event names it.
    public Optional<LampFileContent> openFile(LampId.File id) {
        Optional<LampFile> ofARun = filesOfRuns.values().stream().flatMap(List::stream).filter(file -> file.id().equals(id)).findFirst();
        return openFile(directory, id, ofARun);
    }

    /// Gives a conversation another name. See [#renameConversation(Path, LampId.Conversation, String)].
    public void renameConversation(LampId.Conversation id, String name) throws IOException { renameConversation(directory, id, name); }

    // ─── runs, and the conversations they write ─────────────────────────────────────────

    /// Gives the agent `prompt`, and returns at once with the handle of the run that answers it.
    /// [LampRunHandle#awaitEnd()] waits for its end.
    ///
    /// The session holds one agent, which works on one thing at a time. When it is busy, with a
    /// job or with another prompt, the run waits its turn, and [LampEvent.RunQueued] says so.
    ///
    /// `observer` receives that run's events and no others, from the first: it is bound to the run
    /// before the agent can start it, so a client never has to tell its run from another one by
    /// the prompt's text. [LampRunHandle] says which events, and in which order. This lamp's
    /// listeners receive them too, as they do every run's.
    ///
    /// An observer that throws loses that event; the run, and the events after it, go on.
    ///
    /// A prompt's run is not saved by itself. The runs of a chat are saved together, in one
    /// [CHAT][LampSaveKind#CHAT] snapshot, once the chat has been quiet for
    /// `autosave.chat_quiet_minutes`, as a job's run begins, or as the session ends. Only with
    /// `chat_quiet_minutes = 0` is the lamp saved before and after each prompt, as for a job's
    /// run, and the run's end names the snapshot taken after it, unless `autosave.after_run` is off.
    ///
    /// @throws IllegalArgumentException when the prompt cannot be sent as it is, which
    ///                                  [LampPrompt] says where it can tell
    /// @throws LampFailedException      when the conversation, the message or the head is not there
    ///                                  or no longer current (`OIL-CONVERSATION-001`, `-002`), a
    ///                                  message id or conversation key is taken (`-003`, `-004`),
    ///                                  a client tool has the name of one of the agent's own
    ///                                  (`OIL-RUN-002`), or the session is not running
    ///                                  (`OIL-SESSION-001`) or is ending (`OIL-SESSION-003`). No
    ///                                  event reaches `observer` then
    public LampRunHandle prompt(LampPrompt prompt, Consumer<LampEvent> observer)
            throws IOException, InterruptedException, LampFailedException {
        InternalRunBinding binding = new InternalRunBinding(observer);
        bindings.add(binding);
        try {
            Ran ran = InternalLampUtil.runToEnd(launcher, listeners, new CliCommand.Agent.Prompt.NoWait(directory,
                    new CliCommand.Agent.Prompt.Source.FromStandardInput(prompt)));
            for (LampEvent event : ran.events())
                if (event instanceof LampEvent.RunAccepted(LampRun run, boolean joined)) {
                    binding.bind(run.id(), joined);
                    binding.completion().whenComplete((finished, failed) -> bindings.remove(binding));
                    // This program may have stopped reading the session's events meanwhile; then no
                    // event of the run reaches it, and waiting for its end would wait for ever.
                    if (exit.isPresent()) binding.abandon();
                    return new Handle(run, joined, binding);
                }
            ran.orThrow();
            throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no run"));
        } catch (IOException | InterruptedException | LampFailedException | RuntimeException failed) {
            bindings.remove(binding);
            throw failed;
        }
    }

    /// What [#prompt] returns.
    private final class Handle implements LampRunHandle {
        private final LampRun run;
        private final boolean joined;
        private final InternalRunBinding binding;

        Handle(LampRun run, boolean joined, InternalRunBinding binding) {
            this.run = run;
            this.joined = joined;
            this.binding = binding;
        }

        @Override public LampRun run() { return run; }

        @Override public boolean joined() { return joined; }

        @Override public java.util.concurrent.CompletionStage<LampEvent.RunFinished> completion() {
            return binding.completion().minimalCompletionStage();
        }

        @Override public LampEvent.RunFinished awaitEnd() throws InterruptedException {
            try {
                return binding.completion().get();
            } catch (java.util.concurrent.ExecutionException notEnded) {
                throw new IllegalStateException("this program closed its lamp before the run " + run.id() + " ended", notEnded.getCause());
            }
        }

        @Override public void cancel() throws IOException, InterruptedException, LampFailedException {
            if (binding.completion().isDone()) return;
            Ran ran = runToEnd(launcher, listeners, "agent", directory.toString(), "cancel", run.id().value());
            if (ran.status() == LampExitStatus.SUCCESS) return;
            // The run may have ended while the engine was asked; then there was nothing to stop.
            try {
                binding.completion().get(5, TimeUnit.SECONDS);
                return;
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException notEnded) {
                ran.orThrow();
            }
        }

        @Override public void answerToolCall(LampId.ToolCall toolCallId, String result, boolean failed)
                throws IOException, InterruptedException, LampFailedException {
            answer(toolCallId, result, failed, Optional.of(run.id()));
        }
    }

    /// Answers the call `toolCallId` of a [client tool][LampClientTool], which the run in progress
    /// waits for, from any program of the session: the agent receives `result` as the tool's
    /// output, or, with `failed`, as its error, and goes on. The run reports it as a
    /// [LampAgentProgress.ToolResult]. Only the run in progress can wait, so the call alone names
    /// it; [LampEvent.AgentStatus.Current#toolCallWaiting()] says which call that is.
    ///
    /// @throws LampFailedException when no such call is waiting, because there never was one, it
    ///                             was answered already, its run was cancelled, or it stopped
    ///                             waiting (`OIL-RUN-001`)
    public void answerToolCall(LampId.ToolCall toolCallId, String result, boolean failed)
            throws IOException, InterruptedException, LampFailedException {
        answer(toolCallId, result, failed, Optional.empty());
    }

    private void answer(LampId.ToolCall toolCallId, String result, boolean failed, Optional<LampId.Run> run)
            throws IOException, InterruptedException, LampFailedException {
        ValueSet<CliCommand.Agent.ToolResult.Flag> flags = failed
                ? ValueSet.of(CliCommand.Agent.ToolResult.Flag.FAILED) : ValueSet.of(CliCommand.Agent.ToolResult.Flag.class);
        client().run(new CliCommand.Agent.ToolResult(directory, toolCallId, flags, run, Optional.of(result)));
    }

    /// The head of the conversation `id` at its message written last, with the state there. Empty
    /// when there is no such conversation.
    ///
    /// A head read while a run works in the conversation is where the conversation stands at that
    /// moment; a prompt continued from it waits for the run, and conflicts when the run added a
    /// message after it.
    public Optional<LampConversationHead> conversationHead(LampId.Conversation id) {
        return conversationHead(directory, id);
    }

    /// The head of the conversation `id` at its message `messageId`, on whatever branch that
    /// message is. Empty when there is no such conversation, or no such message in it.
    public Optional<LampConversationHead> conversationHead(LampId.Conversation id, LampId.Message messageId) {
        return conversationHead(directory, id, messageId);
    }

    /// The conversation a client started with [LampPrompt#withConversationKey] `key`. Empty when
    /// none has it.
    public Optional<LampConversation> conversationWithKey(LampId.ConversationKey key) {
        return conversationWithKey(directory, key);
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
    /// `oillamp stop <dir>` ends it. [LampClient#join] finds it again.
    ///
    /// For an application that closes while the agent should keep working: on its schedule, say.
    /// The engine is told on its standard input, which is closed after. Its events keep coming
    /// to the listeners until this application exits.
    ///
    /// A lamp that is still starting goes on starting, and runs on in the same way;
    /// [LampClient#join] finds it once its session runs.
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
    /// shut down and the lamp saved. Sends `CliCommand.Stop` as [#client()] does, and then waits
    /// until this lamp has heard the engine end, which `LampClient.run` cannot wait for.
    ///
    /// @throws LampFailedException when no session is running
    public void stop() throws IOException, InterruptedException, LampFailedException {
        client().run(new CliCommand.Stop(directory));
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
        rememberFiles(event);
        InternalLampUtil.passToListeners(listeners, event);
        for (InternalRunBinding binding : bindings) binding.offer(event);
    }

    /// Keeps the files of each run until it ends, when its conversation has them.
    private void rememberFiles(LampEvent event) {
        switch (event) {
            case LampEvent.RunQueued(LampRun run, int _) -> filesOfRuns.put(run.id(), run.files().toList());
            case LampEvent.RunStarted(LampRun run) -> filesOfRuns.put(run.id(), run.files().toList());
            case LampEvent.RunProgress(LampId.Run run, LampAgentProgress.ToolResult result) when !result.files().isEmpty() ->
                    filesOfRuns.merge(run, result.files().toList(), (before, more) -> Stream.concat(before.stream(), more.stream()).toList());
            case LampEvent.RunFinished finished -> filesOfRuns.remove(finished.run().id());
            default -> { }
        }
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
    ///                     runtime cut down for a single application may not, or when the
    ///                     application's files are gone, as after an upgrade
    static Process sameJava(List<String> arguments, sprouts.Association<String, String> environment) throws IOException {
        InternalEngineFilesUtil.EngineFiles files = InternalEngineFilesUtil.find();
        List<String> command = new ArrayList<>(
                List.of(
                        "setsid",
                        files.java().toString(),
                        "-cp",
                        files.classpath(),
                        ENGINE
                )
        );
        command.addAll(arguments);
        ProcessBuilder builder = new ProcessBuilder(command);
        for (sprouts.Pair<String, String> variable : environment)
            builder.environment().put(variable.first(), variable.second());
        return builder.start();
    }
}
