package dev.lamp;

import java.io.IOException;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import sprouts.Association;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import dev.cli.CliCommand;
import dev.cli.CliCommand.Agent;
import dev.cli.CliCommand.History;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import sprouts.ValueSet;

/// Sends commands to oillamp's engine and returns what they answer: the application's way to do
/// everything the command line does, without a command line.
///
/// ```
/// LampClient client = LampClient.local().onEvent(ui::show);
/// Optional<LampSave> saved = client.run(new CliCommand.History.Save(lamp, "before the upgrade"));
/// try (Lamp session = client.at(CliCommand.At.of(lamp))) { … }
/// ```
///
/// It is immutable: [#onEvent] returns a new client and leaves this one as it was. Each [#run]
/// starts a short-lived engine process, as `oillamp <arguments>` would, passes what the engine
/// reports to the listeners, waits for the process to end and reads the command's answer from
/// what it reported.
public final class LampClient {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final LampLauncher launcher;
    private final List<Consumer<LampEvent>> listeners;

    private LampClient(LampLauncher launcher, List<Consumer<LampEvent>> listeners) {
        this.launcher = launcher;
        this.listeners = listeners;
    }

    /// A client that starts the engine as [Lamp#at] does: `java` from this JVM, with this
    /// application's classpath, so that application and engine are the same version of oillamp.
    public static LampClient local() {
        return new LampClient(Lamp::sameJava, List.of());
    }

    /// A client that starts the engine with `launcher`, for tests or for an application that runs
    /// the engine some other way.
    public static LampClient launchedBy(LampLauncher launcher) {
        return new LampClient(launcher, List.of());
    }

    /// A client that starts the engine with `launcher` and passes what it reports to `listeners`.
    static LampClient launchedBy(LampLauncher launcher, List<Consumer<LampEvent>> listeners) {
        return new LampClient(launcher, List.copyOf(listeners));
    }

    /// A client like this one that also passes every event the engine reports to `listener`, in
    /// order. It is called on the thread that reads the engine's output, so a listener that
    /// takes long holds up the ones after it. One that throws misses nothing else: the exception
    /// goes to that thread's uncaught exception handler.
    public LampClient onEvent(Consumer<LampEvent> listener) {
        List<Consumer<LampEvent>> more = new ArrayList<>(listeners);
        more.add(listener);
        return new LampClient(launcher, List.copyOf(more));
    }

    /// Runs `command` as a short-lived engine process, waits for it, and returns its answer.
    /// What the engine reports goes to the listeners on the way.
    ///
    /// The engine is called with [CliCommand#arguments()], started with
    /// [CliCommand#environment()] in addition to what it inherits, and given
    /// [CliCommand#standardInput()], if there is any, on its standard input, so that a prompt, a
    /// tool's answer, TOML or a [CliCommand.Secret] never appears on a command line.
    ///
    /// The answer of a command that asks first and does only when confirmed, such as
    /// [History.Reset], is what it would do, and the engine's refusal to go on is no failure.
    /// A [Agent.Prompt.NoWait] answers with a [LampRunHandle] that names the run but does not
    /// follow it: [LampRunHandle#completion()] fails and [LampRunHandle#awaitEnd()] throws, since
    /// no session of this client reports the run's events; [Lamp] follows runs.
    ///
    /// @param <R> what `command` answers
    /// @throws LampFailedException when the engine refused the command or could not do it; the
    ///         problem says why
    /// @throws IOException when the engine's process could not be started at all
    @SuppressWarnings("unchecked")
    public <R> R run(CliCommand.Answered<R> command) throws IOException, InterruptedException, LampFailedException {
        Lamp.Ran ran = InternalLampUtil.runToEnd(launcher, listeners, command.environment(), command.standardInput(),
                command.arguments().stream().toArray(String[]::new));
        Object answer = switch (command) {
            case CliCommand.Config.ShowEffective _    -> settings(ran);
            case CliCommand.Config.Apply _            -> settings(ran);
            case CliCommand.Stop _                    -> done(ran);
            case CliCommand.Status _                  -> Lamp.answer(ran, LampEvent.AgentStatus.class);
            case CliCommand.List _                    -> Lamp.answer(ran, LampEvent.Sandboxes.class).sandboxes();
            case CliCommand.Remove.Yes _              -> done(ran);
            case History.List _                       -> Lamp.answer(ran, LampEvent.History.class).snapshots();
            case History.List.All _                   -> Lamp.answer(ran, LampEvent.HistoryOfAllBranches.class).snapshots();
            case History.Save _                       -> saved(ran);
            case History.Restore _                    -> Lamp.answer(ran, LampEvent.Restored.class).result();
            case History.Branches _                   -> Lamp.answer(ran, LampEvent.Branches.class).branches();
            case History.Branch _                     -> Lamp.answer(ran, LampEvent.BranchCreated.class).branch();
            case History.Branch.Delete _              -> Lamp.planned(ran, LampEvent.BranchDeletePlanned.class);
            case History.Branch.Delete.Yes _          -> Lamp.answer(ran, LampEvent.BranchDeleted.class);
            case History.Switch _                     -> Lamp.answer(ran, LampEvent.Switched.class).to();
            case History.Reset _                      -> Lamp.planned(ran, LampEvent.ResetPlanned.class);
            case History.Reset.Yes _                  -> Lamp.answer(ran, LampEvent.ResetDone.class);
            case History.Prune _                      -> prunePlanned(ran);
            case History.Prune.Yes _                  -> pruned(ran);
            case Agent.Prompt _                       -> finished(ran);
            case Agent.Prompt.NoWait noWait           -> accepted(ran, noWait.lamp());
            case Agent.Cancel _                       -> done(ran);
            case Agent.Model _                        -> done(ran);
            case Agent.Instructions _                 -> done(ran);
            case Agent.Allow _                        -> done(ran);
            case Agent.Deny _                         -> done(ran);
            case Agent.ToolResult _                   -> done(ran);
            case Agent.Schedule.List _                -> Lamp.answer(ran, LampEvent.Schedule.class);
            case Agent.Schedule.Add _                 -> Lamp.answer(ran, LampEvent.JobAdded.class).job();
            case Agent.Schedule.Remove _              -> done(ran);
            case Agent.Schedule.Enable _              -> done(ran);
            case Agent.Schedule.Disable _             -> done(ran);
            case Agent.Schedule.Pause _               -> done(ran);
            case Agent.Schedule.Resume _              -> done(ran);
        };
        return (R) answer;
    }

    private static LampSettings settings(Lamp.Ran ran) throws LampFailedException {
        return new LampSettings(Lamp.hostAccessOf(ran), Lamp.webOf(ran), Lamp.autosaveOf(ran), Lamp.maxGrowthOf(ran));
    }

    /// Starts a session as `oillamp at` would, with `command`'s arguments and its environment,
    /// and returns at once with the [Lamp] that holds it. The sandbox is running when
    /// [Lamp#awaitRunning] says so; building its image the first time takes several minutes.
    /// Every event the engine reports, from the moment it starts, goes to the listeners, in
    /// order.
    ///
    /// Closing the [Lamp] ends the session, unless it was [left running][Lamp#leaveRunning()].
    /// Nothing is written to the lamp before the engine starts, and the settings `command` holds,
    /// such as [CliCommand.At#model()], apply to this session only.
    ///
    /// ```
    /// Lamp lamp = client.at(CliCommand.At.of(directory).withModel("azure/gpt-6.1-sol")
    ///                                    .withModelKey(new CliCommand.Secret(key)));
    /// ```
    ///
    /// @throws IOException when the engine's process could not be started at all
    public Lamp at(CliCommand.At command) throws IOException {
        List<String> arguments = new ArrayList<>(command.arguments().stream().toList());
        arguments.add("--embedded");
        Path directory = command.lamp().toAbsolutePath();
        Process engine = launcher.launch(List.copyOf(arguments), command.environment());
        Lamp lamp = new Lamp(directory, launcher, engine, listeners, true);
        Thread.ofVirtual().name("lamp-events-" + directory.getFileName()).start(lamp::readEvents);
        return lamp;
    }

    /// Joins the session already running the lamp in `directory`, whoever started it: this
    /// application before it was closed and [left it running][Lamp#leaveRunning()], another
    /// application, or a person at a terminal. Returns at once.
    ///
    /// The lamp returned is used as one this application started. Its listeners first hear
    /// what the session is doing now: [LampEvent.SessionOpened], after which
    /// [Lamp#awaitRunning] is true; the session's state; the run in progress, from its
    /// [LampEvent.RunStarted], with what the agent wrote so far; a [LampEvent.RunQueued]
    /// for each run waiting; and last a [LampEvent.AgentStatus], which marks the end of the
    /// catching up. Then they hear every event as it happens. The model settings are
    /// those the session was started with.
    ///
    /// Closing it only stops following; the session goes on. [Lamp#stop()] ends it.
    ///
    /// Where no session runs, [Lamp#awaitRunning] is false, and a [LampEvent.Failure]
    /// with problem `OIL-SESSION-001` says so.
    ///
    /// @throws IOException when the engine's process could not be started at all
    public Lamp join(Path directory) throws IOException {
        Path lampDirectory = directory.toAbsolutePath();
        List<String> arguments = new ArrayList<>(
                new CliCommand.Follow(lampDirectory, ValueSet.of(CliCommand.Follow.Flag.class)).arguments().stream().toList());
        arguments.add("--embedded");
        Process follower = launcher.launch(List.copyOf(arguments), Association.betweenLinked(String.class, String.class));
        Lamp lamp = new Lamp(lampDirectory, launcher, follower, listeners, false);
        Thread.ofVirtual().name("lamp-events-" + lampDirectory.getFileName()).start(lamp::readEvents);
        return lamp;
    }

    /// Whether a session is running the lamp in `directory`, so that [#join] finds it: it keeps a
    /// record while it runs, and its engine answers on the control socket that record names. The
    /// application must reach that socket where the engine made it, as an application does that
    /// starts the engine on this computer, as its own user.
    ///
    /// A session whose engine was killed, or whose computer lost power, leaves its record
    /// behind, with no one answering. That lamp is not running: [#at] starts it, and clears
    /// away what the old session left. A record that names no socket, or cannot be read, is
    /// taken at its word.
    public static boolean isRunning(Path directory) {
        Path record = directory.resolve(".oillamp").resolve("session.json");
        if (!Files.exists(record)) return false;
        Optional<Path> socket;
        try {
            socket = Optional.ofNullable(JSON.readTree(record.toFile()))
                             .map(session -> session.path("controlSocket"))
                             .filter(JsonNode::isTextual)
                             .map(name -> Path.of(name.asText()));
        } catch (IOException | RuntimeException unreadable) {
            return true;
        }
        return socket.map(LampClient::answers).orElse(true);
    }

    /// Whether a server listens on the Unix socket `socket`. A file left where a server listened
    /// once refuses the connection. The session's engine is handed an empty connection, and lets
    /// it go.
    private static boolean answers(Path socket) {
        try (SocketChannel channel = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            return channel.isConnected();
        } catch (IOException | RuntimeException refused) {
            return false;
        }
    }

    private static CliCommand.Done done(Lamp.Ran ran) throws LampFailedException {
        ran.orThrow();
        return new CliCommand.Done();
    }

    private static Optional<LampSave> saved(Lamp.Ran ran) throws LampFailedException {
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.Saved saved) return Optional.of(saved.snapshot());
        return Optional.empty();
    }

    private static Optional<LampEvent.HistoryPrunePlanned> prunePlanned(Lamp.Ran ran) throws LampFailedException {
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.HistoryPrunePlanned planned) return Optional.of(planned);
        ran.orThrow();
        return Optional.empty();
    }

    private static Optional<LampEvent.HistoryPruned> pruned(Lamp.Ran ran) throws LampFailedException {
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.HistoryPruned pruned) return Optional.of(pruned);
        return Optional.empty();
    }

    private static LampEvent.RunFinished finished(Lamp.Ran ran) throws LampFailedException {
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.RunFinished finished) return finished;
        ran.orThrow();
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no answer"));
    }

    private LampRunHandle accepted(Lamp.Ran ran, Path lamp) throws LampFailedException {
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.RunAccepted(LampRun run)) return new Submitted(run, lamp);
        ran.orThrow();
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no run"));
    }

    /// A run that was handed to the agent, which this client does not follow.
    private final class Submitted implements LampRunHandle {
        private static final String NOT_FOLLOWED = "a LampClient does not follow the run; a Lamp that holds the session does";
        private final LampRun run;
        private final Path lamp;

        Submitted(LampRun run, Path lamp) {
            this.run = run;
            this.lamp = lamp;
        }

        @Override public LampRun run() { return run; }

        @Override public CompletionStage<LampEvent.RunFinished> completion() {
            return CompletableFuture.failedFuture(new IllegalStateException(NOT_FOLLOWED));
        }

        @Override public LampEvent.RunFinished awaitEnd() {
            throw new IllegalStateException(NOT_FOLLOWED);
        }

        @Override public void cancel() throws IOException, InterruptedException, LampFailedException {
            LampClient.this.run(new Agent.Cancel(lamp, Optional.of(run.id())));
        }

        @Override public void answerToolCall(dev.cli.LampId.ToolCall toolCallId, String result, boolean failed) {
            throw new UnsupportedOperationException("a tool's answer comes on the engine's standard input, which a LampClient cannot send yet");
        }
    }
}
