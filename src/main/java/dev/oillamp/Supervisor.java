package dev.oillamp;

import dev.cli.CliCommand;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.IntFunction;

import dev.cli.LampAguiClient;
import dev.cli.LampAguiServer;
import dev.cli.LampEvent;
import dev.cli.LampId;
import dev.cli.LampPrompt;
import dev.cli.LampExitStatus;
import dev.cli.LampProblem;
import dev.cli.LampSaveKind;
import dev.cli.LampSessionStatus;
import dev.cli.LampWebPort;
import dev.cli.LampWebPublishing;
import dev.oillamp.Relay.Listening.OnLoopbackPort;
import dev.oillamp.Relay.Listening.OnUnixSocket;

import sprouts.Tuple;

/// Runs a session: opens the two windows, holds the SSH relays, the control socket and the egress
/// proxy, watches the container, and shuts everything down when the session ends.
///
/// Without it, ending the session would leave a container, a recording and a lock behind.
///
/// One thread, the event loop in [#loop()], owns the session state. Everything that can
/// happen (a shell connecting, the container dying, Ctrl-C, `oillamp stop`, a second passing)
/// becomes a [SessionEvent] on one queue, and [SessionMachine], a pure function, decides
/// what each means. This class does the parts that cannot be pure: starting processes, moving
/// bytes, stopping the container.
///
/// The closing summary is printed here rather than decided by [SessionMachine], because it
/// needs facts only this class has: how long the session ran and what the shutdown cleaned up.
///
/// `docs/ARCHITECTURE.md`, "The running session", describes the states, threads and
/// shutdown sequence.
final class Supervisor {

    /// How long a window must stay open to count as opened. A window that exits sooner with an error is reported.
    private static final Duration VIEWER_GRACE = Duration.ofSeconds(3);

    /// How often the container is checked. A dead sandbox should be noticed in seconds, not minutes.
    private static final Duration CONTAINER_POLL = Duration.ofSeconds(2);

    /// The most characters of what the agent says it shows that are passed on.
    private static final int LOOK_WORDS_MOST = 200;
    /// How often a health line is printed in the terminal oillamp was started from. Changes, such as
    /// a socket that stops answering, are reported immediately, not at the next health line.
    private static final Duration HEARTBEAT = Duration.ofSeconds(30);
    /// How much longer than `timeouts.stop_seconds` `podman stop` itself may take.
    private static final Duration STOP_GRACE = Duration.ofSeconds(15);
    private static final Duration REMOVE_TIMEOUT = Duration.ofSeconds(30);
    /// How long the shutdown save may take. A save reads every file in the agent's home, and the
    /// first one also stores them all: a few hundred megabytes once a JDK is in there.
    private static final Duration SAVE_ALLOWANCE = Duration.ofMinutes(5);

    /// What the sandbox's SSH server is called in problem messages.
    private static final String SHELL_LABEL = "the shell (SSH)";

    /// How a signal is described in the closing summary. The JVM runs the same shutdown hook for all
    /// three, so it cannot say which one it was.
    private static final String SIGNALLED = "Ctrl-C, this terminal closing, or a kill";

    private final Machine machine;
    private final LampEventSink sink;
    /// The `oillamp at` this session was started by.
    private final CliCommand.At start;
    /// `--embedded`: an application started the session, and ends it.
    private final boolean embedded;
    private final HostFacts host;
    private final LampDirStartupSnapshot lampStartupSnapshot;
    private final SandboxPhase.Running sandbox;
    private final SessionMachine rules;

    /// Every thread may add events here; only the event loop takes them.
    private final BlockingQueue<Timed> events = new LinkedBlockingQueue<>();
    /// How many events were put on the queue, and how many the loop has handled. Together they
    /// let a thread wait until everything posted before a moment has reached the state; see
    /// [#handledSoFar].
    private final AtomicLong posted = new AtomicLong();
    private long handled;
    private final Object handling = new Object();
    private final AtomicBoolean shuttingDown = new AtomicBoolean();

    /// The session's state. Written only by the event loop, but read by four other threads: the
    /// container watcher, the control socket, the shutdown sequence and the JVM's shutdown hook.
    ///
    /// It is `volatile` so that those threads see the latest value. Without it, the shutdown
    /// hook could keep seeing an old state and wait its full time after the session had
    /// already ended.
    private volatile SessionState state;
    private volatile Instant sessionStarted;
    /// What the session serves, once [#openTheSession()] has opened all of it; empty before
    /// that, and for good when opening failed. Set once by the starting thread, and read by the
    /// event loop and the shutdown sequence, so it is `volatile` for the same reason as `state`.
    private volatile Optional<Served> served = Optional.empty();
    /// Every time the agent is woken, by a job or by `oillamp agent <dir> prompt`.
    private final AgentRunner runs;
    /// Everyone following the session with `oillamp follow`. Every event passes through it.
    private final Followers followers = new Followers();
    private volatile Optional<Machine.Window> terminal = Optional.empty();
    /// Whether the application that started this embedded session left it running, so that the
    /// end of oillamp's standard input no longer ends it.
    private volatile boolean leftRunning;
    /// The application that started an embedded session; empty for one started from a terminal.
    private final Optional<ApplicationWatch> application;
    /// What the last health check found, so that only a _change_ is reported.
    private boolean desktopAnswering = true;
    private boolean shellAnswering = true;
    private boolean briefed;
    /// The questions waiting for the person, by the text they were shown, so that the same
    /// question is not asked twice at once. Each is answered by the control request `answer`,
    /// which names its id, declined by the state machine when nobody can be asked, times out
    /// after [Question#PATIENCE], or is refused when the session ends; however it ends, it leaves
    /// this map and the state machine hears that it is closed.
    private final java.util.concurrent.ConcurrentHashMap<String, Waiting> questions =
            new java.util.concurrent.ConcurrentHashMap<>();
    /// How many questions this session has asked, which numbers the next one's id.
    private final java.util.concurrent.atomic.AtomicInteger questionsAsked = new java.util.concurrent.atomic.AtomicInteger();

    /// A question that waits for the person, its id, and the answer it will get.
    private record Waiting(LampId.Question id, Question question, java.util.concurrent.CompletableFuture<Boolean> answer) {}

    /// What became of the ports the agent started listening on during the session, with
    /// `web.publish` `any` or `ask`. One value, swapped whole: the watcher and the person's answers
    /// change it from different threads.
    private volatile LaterPorts later = LaterPorts.NONE;
    private final Object changingLater = new Object();
    /// The lamp's address while the AG-UI server runs with `serve = "anywhere"`.
    private volatile Optional<String> aguiIdentity = Optional.empty();
    /// What programs did with the AG-UI server lately, as the server last told: one value,
    /// swapped whole by a thread of the server's.
    private volatile Tuple<LampAguiClient> aguiClients = Tuple.of(LampAguiClient.class);
    /// Held while the state is announced, so that two threads that announce it at once cannot
    /// pass an older status on after a newer one.
    private final Object announcing = new Object();

    /// Replaces [#later] with `change` applied to it, one change at a time.
    private void changeLater(java.util.function.UnaryOperator<LaterPorts> change) {
        synchronized (changingLater) {
            later = change.apply(later);
        }
    }

    /// The ports the agent opened during the session, as decided so far.
    ///
    /// @param published the ones published, each with its relay
    /// @param asking    the ones the person is being asked about now
    /// @param declined  the ones not to offer again this session: the person said no or did not
    ///                  answer, or publishing failed
    /// @param full      whether [#MOST_LATER_PORTS] was reached, and the person told so
    private record LaterPorts(Tuple<Published> published, Tuple<Integer> asking, Tuple<Integer> declined,
                              boolean full) {
        static final LaterPorts NONE = new LaterPorts(Tuple.of(Published.class), Tuple.of(Integer.class),
                                                      Tuple.of(Integer.class), false);

        /// Every port with a decision made or under way, which the watcher does not offer again.
        Tuple<Integer> decided() {
            return published.mapTo(Integer.class, web -> web.port().sandboxPort()).addAll(asking).addAll(declined);
        }
        LaterPorts asking(int port)    { return new LaterPorts(published, asking.add(port), declined, full); }
        LaterPorts askAgain(int port)  { return new LaterPorts(published, without(asking, port), declined, full); }
        LaterPorts declined(int port)  { return new LaterPorts(published, without(asking, port), declined.add(port), full); }
        LaterPorts published(Published web) {
            return new LaterPorts(published.add(web), without(asking, web.port().sandboxPort()), declined, full);
        }
        LaterPorts filledUp()          { return new LaterPorts(published, asking, declined, true); }
        private static Tuple<Integer> without(Tuple<Integer> ports, int port) {
            return ports.retainIf(other -> other != port);
        }
    }

    private final List<Machine.Window> viewers = new CopyOnWriteArrayList<>();
    private final Optional<Consumer<String>> openCodeLink;
    private final boolean openShell;
    private volatile Optional<Thread> openCodeStartup = Optional.empty();

    /// An event and when it happened. [SessionMachine] gets the time from here rather than asking the clock.
    private record Timed(SessionEvent event, Instant at) {}

    /// @param instructions what the agent is told in addition to pi's own instructions, from
    ///                     `--instructions-env`; empty to leave pi's instructions as they are
    /// @param application  the application that started an embedded session, as its standard
    ///                     input tells; empty for a session started from a terminal
    /// @param embedded     `--embedded`: an application started the session, and ends it
    Supervisor(
            Machine machine,
            LampEventSink sink, 
            CliCommand.At start,
            boolean embedded,
            HostFacts host,
            LampDirStartupSnapshot lampStartupSnapshot, 
            SandboxPhase.Running sandbox, 
            Optional<String> instructions,
            Optional<ApplicationWatch> application, 
            Optional<Consumer<String>> openCodeLink,
            boolean openShell, 
            boolean openViewer
    ) {
        this.machine = machine;
        this.application = application;
        this.openCodeLink = openCodeLink;
        this.openShell = openShell;
        this.sink = sink.andThen(followers);
        this.start = start;
        this.embedded = embedded;
        this.host = host;
        this.lampStartupSnapshot = lampStartupSnapshot;
        this.sandbox = sandbox;
        this.rules = new SessionMachine(new SessionMachine.Settings(
                lampStartupSnapshot.config().timeouts().terminalConnect(),
                openViewer,
                lampStartupSnapshot.config().viewer().viewOnly(),
                lampStartupSnapshot.layout().root().toString(),
                openShell));
        this.sessionStarted = machine.now();
        this.state = new SessionState.Starting(sessionStarted, Tuple.of(HostAccess.RunLog.class));
        // What each run does is kept only for the host-access gate, so a lamp without it keeps
        // nothing, and its event loop is not handed every piece of the agent's thinking.
        // The key is read here, on the host, and kept in memory only. It is never written into
        // the lamp or the sandbox.
        LampTomlConfig.Model configured = lampStartupSnapshot.config().model();
        ModelRoute route = new ModelRoute(configured.service(), configured.keyEnv(),
                machine.environmentVariable(configured.keyEnv()));
        this.runs = new AgentRunner(machine, this.sink, route, start.model().id(), lampStartupSnapshot.layout(), lampStartupSnapshot.config().schedule(),
                                    lampStartupSnapshot.config().autosave(), lampStartupSnapshot.config().history(), lampStartupSnapshot.session(),
                                     instructions, configured.onThisMachine(), lampStartupSnapshot.workspaceSource().isPresent(),
                                    lampStartupSnapshot.config().hostAccess().enabled() ? this::post : event -> { });
    }

    /// Runs the session to its end and reports how it ended.
    ///
    /// Returns only once the container is stopped and everything the session created is gone,
    /// however it ended.
    LampExitStatus run() {
        sessionStarted = machine.now();
        state = new SessionState.Starting(sessionStarted, Tuple.of(HostAccess.RunLog.class));

        Result<Opened> opened = openTheSession();
        if (opened instanceof Result.Err<Opened>(Tuple<LampProblem> problems)) {
            // The session could not be opened, but the container is already running and must
            // not be left behind. What was opened is already closed again.
            sink.acceptProblems(problems);
            sink.acceptProblems(shutDown(new SessionState.ShutdownReason.StartupFailed(
                    problems.first())));
            followers.end();
            return LampExitStatus.SESSION_FAILED;
        }
        Opened open = ((Result.Ok<Opened>) opened).value();
        served = Optional.of(open.served());
        sink.acceptProblems(open.warnings());

        Thread hook = new Thread(this::onSignal, "oillamp-shutdown-hook");
        Runtime.getRuntime().addShutdownHook(hook);
        watchTheSandbox();
        awaitTheSandboxsEnd();
        application.ifPresent(this::watchTheApplication);
        post(new SessionEvent.ContainerReady(ReadyInfo.parse(sandbox.readyJson())));

        LampExitStatus status;
        try {
            status = loop();
        } catch (RuntimeException bug) {
            status = endAfterACrash(bug);
        }
        followers.end();
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException alreadyShuttingDown) {
            // The JVM is on its way out and running the hook itself; the sequence is idempotent.
        }
        return status;
    }

    // ─── the event loop ────────────────────────────────────────────────────────────────────

    /// Takes one event at a time, asks the rules what it means, and carries out the answer.
    ///
    /// When no event arrives within a second, a `Tick` is processed instead. That is how
    /// timeouts are noticed, without a separate timer thread.
    private LampExitStatus loop() {
        LampExitStatus exit = LampExitStatus.SUCCESS;
        while (!state.isFinal()) {
            Timed timed;
            try {
                timed = events.poll(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                // The interrupt is handled here by turning it into an event, so the interrupt flag
                // is not set again. If it were, every later poll would throw at once and the loop
                // would spin instead of shutting down.
                post(new SessionEvent.Interrupted("interrupt"));
                continue;
            }
            Instant now = timed == null ? machine.now() : timed.at();
            SessionEvent event = timed == null ? new SessionEvent.Tick(now) : timed.event();

            SessionState before = state;
            SessionMachine.Transition transition = rules.step(state, event, now);
            state = transition.next();
            if (!before.getClass().equals(state.getClass())) announceState();
            for (SessionAction action : transition.actions()) {
                if (action instanceof SessionAction.Exit(LampExitStatus status)) exit = status;
                else perform(action);
            }
            // The viewer can open on the same transition that brings a session up without a shell.
            if (state instanceof SessionState.Running)
                dispatchUserBriefing();
            if (timed != null)
                synchronized (handling) {
                    handled++;
                    handling.notifyAll();
                }
        }
        return exit;
    }

    /// The state, once every event posted before this call has been handled, or after
    /// [#HANDLING_PATIENCE] as it is then. The host-access gate reads a run's activity this way:
    /// pi's report of a tool call is posted before anyone hears of it, so a request made after
    /// that is judged with the call in it, not by how fast the loop happened to be.
    private SessionState handledSoFar() {
        long upTo = posted.get();
        long deadline = System.nanoTime() + HANDLING_PATIENCE.toNanos();
        synchronized (handling) {
            try {
                while (handled < upTo && !state.isFinal()) {
                    long left = deadline - System.nanoTime();
                    if (left <= 0) break;
                    TimeUnit.NANOSECONDS.timedWait(handling, left);
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }
        return state;
    }

    /// How long [#handledSoFar] waits at most. The loop handles an event in far less; this only
    /// bounds a loop that is busy shutting down.
    private static final Duration HANDLING_PATIENCE = Duration.ofSeconds(2);

    /// Ends the session after the event loop failed.
    ///
    /// The event loop is what ends a session. Without it, nothing would stop the sandbox, and the
    /// shutdown hook would wait the whole shutdown allowance for a loop that is gone. So the
    /// shutdown sequence runs here, or, if the loop had begun it, is waited for.
    private LampExitStatus endAfterACrash(RuntimeException bug) {
        LampProblem crash = ProblemCatalogUtil.crash(bug);
        sink.accept(new LampEvent.Failure(crash));
        // The loop failed after the session had already ended: nothing is left to shut down.
        if (state instanceof SessionState.Stopped(var ended, LampExitStatus exit)) return exit;
        SessionState.ShutdownReason reason = new SessionState.ShutdownReason.Crashed(crash);
        if (shuttingDown.compareAndSet(false, true)) {
            sink.acceptProblems(shutDown(reason));
            summarise(reason);
        } else {
            awaitTheShutdown();
        }
        state = new SessionState.Stopped(reason, reason.exitStatus());
        announceState();
        return reason.exitStatus();
    }

    /// Waits until the shutdown sequence the event loop began has finished, and reports what it
    /// could not clean up.
    private void awaitTheShutdown() {
        Instant deadline = Instant.now().plus(longestShutdown());
        try {
            while (Instant.now().isBefore(deadline)) {
                Timed timed = events.poll(1, TimeUnit.SECONDS);
                if (timed != null && timed.event() instanceof SessionEvent.ShutdownCompleted(Tuple<LampProblem> problems)) {
                    sink.acceptProblems(problems);
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /// Puts an event on the queue, stamped with the time it happened. Safe from any thread.
    private void post(SessionEvent event) {
        posted.incrementAndGet();
        events.add(new Timed(event, machine.now()));
    }

    private void announceState() {
        synchronized (announcing) {
            sink.accept(new LampEvent.SessionStateChanged(new LampSessionStatus(
                    state.name(), describeState(), uptime(), state.extraShells(), webPorts(), aguiServer())));
        }
    }

    /// The AG-UI server, from when it listens until the session begins to shut down, which closes it.
    private Optional<LampAguiServer> aguiServer() {
        if (shuttingDown.get() || served.flatMap(Served::agui).isEmpty()) return Optional.empty();
        return switch (lampStartupSnapshot.config().agui()) {
            case LampTomlConfig.AgUi.Off _ -> Optional.empty();
            case LampTomlConfig.AgUi.Serving serving -> Optional.of(new LampAguiServer(
                    URI.create("http://127.0.0.1:" + serving.port() + "/"),
                    CommandExecutionUtil.aguiOf(serving, aguiIdentity), aguiClients));
        };
    }

    /// The AG-UI server told what programs did with it lately.
    private void heardOfAguiClients(List<LampAguiClient> latestFirst) {
        aguiClients = Tuple.of(LampAguiClient.class, latestFirst);
        announceState();
    }

    /// The published web servers, or none before the session has opened them.
    private Tuple<LampWebPort> webPorts() {
        return served.map(Served::webPorts).orElse(Tuple.of(LampWebPort.class))
                .addAll(later.published().mapTo(LampWebPort.class, Published::port));
    }

    private String describeState() {
        return switch (state) {
            case SessionState.Starting ignored -> "the sandbox is coming up";
            case SessionState.AwaitingTerminal ignored -> "waiting for your terminal window";
            case SessionState.Running running -> leftRunning
                    ? "running on its own; the application that started it left it running"
                    : embedded
                    ? "running, for the application that started it"
                     : start.flags().contains(CliCommand.At.Flag.NO_WINDOWS)
                     ? "running, with no windows opened"
                     : !openShell
                     ? "running, without a startup shell window"
                    : running.shellWindowOpen()
                    ? "your shell is connected"
                    : "running; the shell window oillamp opened is closed";
            case SessionState.ShuttingDown shutting -> shutting.reason().describe();
            case SessionState.Stopped stopped -> stopped.reason().describe();
        };
    }

    private Duration uptime() { return Duration.between(sessionStarted, machine.now()); }

    // ─── what the machine asks for ─────────────────────────────────────────────────────────

    /// Puts a question on the event queue, where [SessionMachine] decides whether this session
    /// has a person to ask, and returns what the person answers.
    ///
    /// The future completes with the answer, or fails with the reason there was none: nobody to
    /// ask, no answer in time, or the session ending. A question with the same text as one that
    /// already waits is not asked twice; it is declined.
    private java.util.concurrent.CompletableFuture<Boolean> awaitAnswered(Question question) {
        var answer = new java.util.concurrent.CompletableFuture<Boolean>();
        Waiting waiting = new Waiting(new LampId.Question("question-" + questionsAsked.incrementAndGet()), question, answer);
        if (questions.putIfAbsent(question.text(), waiting) != null)
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException(
                    "the person is already being asked about the same request"));
        var unused = answer.orTimeout(Question.PATIENCE.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)
              .whenComplete((yes, failed) -> {
                  questions.remove(question.text(), waiting);
                  post(new SessionEvent.UserAnswered(question, Boolean.TRUE.equals(yes)));
              });
        post(new SessionEvent.QuestionAsked(question));
        return answer;
    }

    /// How the person is shown a question: the public event the terminal prints, `oillamp follow`
    /// relays and an application renders, with the id the answer names.
    private static LampEvent shown(Waiting waiting) {
        return switch (waiting.question()) {
            case Question.HostRequest request ->
                    new LampEvent.HostAccessAsked(waiting.id(), HostAccess.runIdOf(request.run()), request.tool(), request.what());
            case Question.PublishPort publish ->
                    new LampEvent.WebPortAsked(waiting.id(), publish.sandboxPort(), publish.text(), publish.program());
        };
    }

    private void perform(SessionAction action) {
        switch (action) {
            case SessionAction.Announce announce -> sink.accept(announce.event());
            case SessionAction.LaunchViewer viewer -> openViewer(viewer.viewOnly());
            case SessionAction.LaunchTerminal ignored -> openTerminal();
            case SessionAction.CloseShells ignored -> served.ifPresent(open -> open.extras().close());
            case SessionAction.BeginShutdown shutdown -> beginShutdown(shutdown.reason());
            // The state machine decided the person should be asked; here it is turned into the
            // event the terminal shows (and `oillamp follow` relays, and an application renders).
            case SessionAction.AskTheUser asked -> Optional.ofNullable(questions.get(asked.question().text()))
                    .ifPresent(waiting -> {
                        sink.accept(shown(waiting));
                        // However it ends. Only here, so that a question nobody was shown is not
                        // reported closed, and one that was is reported asked first.
                        var unused = waiting.answer().whenComplete((yes, failed) ->
                                sink.accept(new LampEvent.QuestionClosed(waiting.id())));
                    });
            case SessionAction.DeclineQuestion declined -> Optional.ofNullable(questions.get(declined.question().text()))
                    .ifPresent(waiting -> waiting.answer().completeExceptionally(new IllegalStateException(declined.why())));
            // Handled by the loop, which records the exit code. Listed so that a new kind of action
            // does not compile until it is handled here.
            case SessionAction.Exit ignored -> { }
        }
    }

    /// Opens the desktop viewer in a window of its own.
    ///
    /// Closing the viewer does not end the session: the user only stopped watching. A viewer that
    /// closes immediately with an error is reported as a warning (`OIL-VIEW-001`).
    private Control.Reply openViewer(boolean viewOnly) {
        Tuple<String> argv = VncViewerUtil.argv(lampStartupSnapshot.layout(), lampStartupSnapshot.config(), viewOnly);
        Machine.Window window = machine.locateExecutable(VncViewerUtil.EXECUTABLE).isPresent()
                ? machine.launch(Machine.Command.of(argv).labelled("viewer"), Machine.Window.Stdio.DETACHED)
                : Machine.Window.refused(VncViewerUtil.EXECUTABLE, "not on PATH; install TigerVNC to open the desktop viewer");
        if (window.failure().isPresent()) {
            String reason = window.failure().get();
            post(new SessionEvent.ActionFailed(new SessionAction.LaunchViewer(viewOnly),
                    ProblemCatalogUtil.viewerDiedImmediately(argv, 127, reason)));
            return Control.Reply.failed(reason);
        }
        viewers.add(window);
        sink.accept(new LampEvent.WindowOpened("the desktop viewer", argv));
        watchBriefly(window, argv, exitCode -> new SessionEvent.ActionFailed(
                new SessionAction.LaunchViewer(viewOnly),
                ProblemCatalogUtil.viewerDiedImmediately(argv, exitCode, window.output())));
        return Control.Reply.ok();
    }

    /// Opens the sandbox shell in a _new_ terminal window.
    ///
    /// Never the terminal oillamp was started from, which keeps printing what the session is
    /// doing.
    private void openTerminal() {
        Result<Tuple<String>> command = terminalCommand();
        if (command instanceof Result.Err<Tuple<String>>(Tuple<LampProblem> problems)) {
            post(new SessionEvent.ActionFailed(new SessionAction.LaunchTerminal(),
                    problems.first()));
            return;
        }
        Tuple<String> argv = ((Result.Ok<Tuple<String>>) command).value();
        Machine.Window window = machine.launch(Machine.Command.of(argv).labelled("terminal"),
                                               Machine.Window.Stdio.DETACHED);
        if (window.failure().isPresent()) {
            post(new SessionEvent.ActionFailed(new SessionAction.LaunchTerminal(),
                    ProblemCatalogUtil.terminalNotStarted(argv, window.failure().get(), window.output())));
            return;
        }
        terminal = Optional.of(window);
        sink.accept(new LampEvent.WindowOpened("your shell, in a new terminal window", argv));
        watchBriefly(window, argv, exitCode -> new SessionEvent.ActionFailed(
                new SessionAction.LaunchTerminal(),
                ProblemCatalogUtil.terminalNotStarted(argv, "it exited with code " + exitCode, window.output())));
    }

    /// Opens one more terminal window, which runs `command`: an extra shell, or `oillamp follow`.
    ///
    /// Asked for with `oillamp shell --window` or `oillamp follow --window`, while the session
    /// runs, so a window that does not open ends nothing: whoever asked is told why. The window
    /// closes by itself when the session ends, as what runs in it ends then.
    private Control.Reply openExtraWindow(String what, Tuple<String> command) {
        Result<Tuple<String>> rendered = terminalCommand(command);
        if (rendered instanceof Result.Err<Tuple<String>>(Tuple<LampProblem> problems))
            return Control.Reply.failed(problems.first().whatHappened());
        Tuple<String> argv = ((Result.Ok<Tuple<String>>) rendered).value();
        Machine.Window window = machine.launch(Machine.Command.of(argv).labelled("terminal"),
                                               Machine.Window.Stdio.DETACHED);
        if (window.failure().isPresent())
            return Control.Reply.failed("starting " + argv.first() + " failed: " + window.failure().get());
        sink.accept(new LampEvent.WindowOpened(what, argv));
        return Control.Reply.ok();
    }

    /// `oillamp follow <lamp>`, run by the Java runtime and from the classpath this session runs
    /// on, so that it is this version of oillamp wherever `oillamp` is, or is not, on the PATH.
    private Tuple<String> followCommand() {
        return Tuple.of(String.class,
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), OilLamp.class.getName(),
                "follow", lampStartupSnapshot.layout().root().toString());
    }

    /// The terminal emulator's command line, with the ssh command of the session's own shell
    /// inside it.
    private Result<Tuple<String>> terminalCommand() {
        return terminalCommand(SandboxSshUtil.clientArgv(lampStartupSnapshot.layout(), SandboxSshUtil.SocketRole.PRIMARY));
    }

    /// The terminal emulator's command line, with `shell` inside it.
    private Result<Tuple<String>> terminalCommand(Tuple<String> shell) {
        String title = TerminalEmulatorUtil.titleFor(lampStartupSnapshot.layout().name());
        return switch (lampStartupSnapshot.config().terminal()) {
            case LampTomlConfig.Terminal.Custom custom ->
                    Result.ok(TerminalEmulatorUtil.render(custom.template(), title, shell));
            case LampTomlConfig.Terminal.Profile profile ->
                    TerminalEmulatorUtil.choose(Optional.of(profile.id()), host.terminals(), host.session())
                             .map(chosen -> TerminalEmulatorUtil.render(chosen.template(), title, shell));
            case LampTomlConfig.Terminal.Auto ignored ->
                    TerminalEmulatorUtil.choose(Optional.empty(), host.terminals(), host.session())
                             .map(chosen -> TerminalEmulatorUtil.render(chosen.template(), title, shell));
        };
    }

    /// Watches a window for the first few seconds only.
    ///
    /// A window still running after three seconds counts as opened. One that exits sooner with a
    /// non-zero code is reported, with its own output, so "the window flashed and disappeared" comes
    /// with an explanation.
    private void watchBriefly(Machine.Window window, Tuple<String> argv,
                              IntFunction<SessionEvent> onEarlyExit) {
        Thread.ofVirtual().name("oillamp-window-" + argv.first()).start(() -> {
            Instant deadline = Instant.now().plus(VIEWER_GRACE);
            while (Instant.now().isBefore(deadline)) {
                if (!window.isRunning()) {
                    int code = window.exitCode().orElse(0);
                    if (code != 0) post(onEarlyExit.apply(code));
                    return;
                }
                sleep(Duration.ofMillis(100));
            }
        });
    }

    // ─── opening and closing the session ───────────────────────────────────────────────────

    /// Everything an open session serves.
    ///
    /// The relays, the control socket and the egress proxy are always there: a session that
    /// could not open one of them does not run. The rest depend on the configuration, or, for the
    /// desktop socket, are tolerated missing.
    ///
    /// @param scheduleDesk   the socket through which the agent reads and changes the schedule;
    ///                       only with `schedule.enabled`
    /// @param desktopDesk    the socket through which the agent asks the user to look at its
    ///                       desktop; failing to open it is only a warning
    /// @param hostAccessDesk the socket of supervised access to the host; only with
    ///                       host access on, `host_access.may` other than `nothing`
    /// @param published      the web servers in the sandbox the browser can open, one relay each;
    ///                       a port the session could not listen for is missing, with a warning
    private record Served(Relay<OnUnixSocket> primary, Relay<OnUnixSocket> extras,
                          Control.Server control, Egress egress,
                          Optional<Control.Server> scheduleDesk, Optional<Control.Server> desktopDesk,
                          Optional<HostMcp.Server> hostAccessDesk, Tuple<Published> published,
                          Optional<AutoCloseable> agui) {

        /// Step 0 of the shutdown: the agent's own sockets, so it cannot start anything new.
        void closeTheAgentsDesks() {
            scheduleDesk.ifPresent(Control.Server::close);
            desktopDesk.ifPresent(Control.Server::close);
            hostAccessDesk.ifPresent(HostMcp.Server::close);
        }

        /// Step 1 of the shutdown: no new shells or web connections, and the open ones dropped,
        /// while the sandbox still runs.
        void closeTheWaysIn() {
            agui.ifPresent(Supervisor::closeQuietly);
            primary.close();
            extras.close();
            for (Published web : published) web.relay().close();
        }

        /// Step 4 of the shutdown, once the container is gone: the host-only sockets.
        void closeTheHostSockets() {
            egress.close();
            control.close();
        }

        Tuple<LampWebPort> webPorts() { return published.mapTo(LampWebPort.class, Published::port); }
    }

    /// One published web server: the relay from a loopback port on this machine into the
    /// sandbox's `web-<name>.sock`, and what the user is told about it.
    private record Published(Relay<OnLoopbackPort> relay, LampWebPort port) {}

    /// The link to a published web server: the lamp's id under `localhost`, which browsers send to
    /// the loopback address. A host name of its own gives each lamp's pages their own cookies,
    /// rather than sharing them with everything else on `localhost`.
    private URI webLink(int hostPort) {
        return URI.create("http://" + lampStartupSnapshot.layout().agentId().value() + ".localhost:" + hostPort + "/");
    }

    /// Opens the relay for one published web port. Failing to is a warning: the session runs
    /// without that link.
    ///
    /// @param program the command line of the program that listens on the port, or empty
    private Result<Published> publish(LampTomlConfig.Web.Port port, String program) {
        Result<Relay<OnLoopbackPort>> opened = Relay.openOnLoopback(new Relay.Route<>(
                new OnLoopbackPort(0), lampStartupSnapshot.layout().webSocket(port), new Relay.Admission.AnyNumber(),
                "the web server '" + port.name() + "' (port " + port.port() + " in the sandbox)"),
                new WebListener(port));
        return switch (opened) {
            case Result.Err<Relay<OnLoopbackPort>>(Tuple<LampProblem> problems) ->
                    Result.err(ProblemCatalogUtil.webPortNotPublished(port, problems.first()));
            case Result.Ok<Relay<OnLoopbackPort>> ok -> {
                int hostPort = ok.value().listening().port();
                yield Result.ok(new Published(ok.value(),
                        new LampWebPort(port.name(), port.port(), hostPort, webLink(hostPort), program)));
            }
        };
    }

    /// What [#openTheSession()] opened, and what it has to warn about.
    private record Opened(Served served, Tuple<LampProblem> warnings) {}

    /// Binds everything a session needs before anything is allowed to connect.
    ///
    /// The sockets are bound before `session.json` is written, so that whenever
    /// `session.json` exists, the control socket is already answering.
    ///
    /// When one of them cannot be opened, or something throws, the ones opened before it are
    /// closed again, newest first, before this returns, so nothing is left listening. Each server
    /// that opens adds its closer to `opened`, so a failure further on cannot forget it.
    private Result<Opened> openTheSession() {
        Tuple<Runnable> opened = Tuple.of(Runnable.class);
        try {
            LampLayout layout = lampStartupSnapshot.layout();
            // The primary relay belongs to the terminal window oillamp opened, so a second
            // connection is refused and `oillamp shell` suggested.
            Result<Relay<OnUnixSocket>> primaryRelay = Relay.open(new Relay.Route<>(
                    new OnUnixSocket(layout.primarySshSocket()), layout.agentSshSocket(),
                    new Relay.Admission.OnlyOne(ProblemCatalogUtil.extraPrimaryRejected(layout.primarySshSocket())),
                    SHELL_LABEL), new PrimaryListener());
            if (primaryRelay instanceof Result.Err<Relay<OnUnixSocket>>(Tuple<LampProblem> problems))
                return abandon(problems, opened);
            Relay<OnUnixSocket> primary = ((Result.Ok<Relay<OnUnixSocket>>) primaryRelay).value();
            opened = opened.add(primary::close);

            Result<Relay<OnUnixSocket>> extraRelay = Relay.open(new Relay.Route<>(
                    new OnUnixSocket(layout.extraSshSocket()), layout.agentSshSocket(),
                    new Relay.Admission.AnyNumber(), SHELL_LABEL), new ExtraListener());
            if (extraRelay instanceof Result.Err<Relay<OnUnixSocket>>(Tuple<LampProblem> problems))
                return abandon(problems, opened);
            Relay<OnUnixSocket> extras = ((Result.Ok<Relay<OnUnixSocket>>) extraRelay).value();
            opened = opened.add(extras::close);

            // Before anyone can send a prompt: what a program that died had not cleared away.
            FilesystemUtil.deleteTree(layout.handoverDir());
            Result<Control.Server> server = Control.Server.open(layout.controlSocket(), this::answer);
            if (server instanceof Result.Err<Control.Server>(Tuple<LampProblem> problems)) return abandon(problems, opened);
            Control.Server control = ((Result.Ok<Control.Server>) server).value();
            opened = opened.add(control::close);

            // The sandbox has no network of its own. Without the proxy, every outbound connection the
            // agent makes fails, so failing to start it fails the session.
            Result<Egress> proxy = Egress.open(layout, lampStartupSnapshot.config(), lampStartupSnapshot.session(),
                    runs::route, machine::environmentVariable, machine::localAddresses, new EgressListener());
            if (proxy instanceof Result.Err<Egress>(Tuple<LampProblem> problems)) return abandon(problems, opened);
            Egress egress = ((Result.Ok<Egress>) proxy).value();
            opened = opened.add(egress::close);

            // The agent's way to the schedule, in the directory of sockets the host serves to the sandbox.
            Optional<Control.Server> scheduleDesk = Optional.empty();
            if (lampStartupSnapshot.config().schedule().enabled()) {
                Result<Control.Server> desk = Control.Server.open(layout.scheduleSocket(), runs::answerAgent);
                if (desk instanceof Result.Err<Control.Server>(Tuple<LampProblem> problems)) return abandon(problems, opened);
                Control.Server schedule = ((Result.Ok<Control.Server>) desk).value();
                opened = opened.add(schedule::close);
                scheduleDesk = Optional.of(schedule);
            }

            // The agent's background task tools ask the session, which runs the tasks.
            Result<Control.Server> backgroundDesk = Control.Server.open(layout.backgroundSocket(), runs::answerBackground);
            if (backgroundDesk instanceof Result.Err<Control.Server>(Tuple<LampProblem> problems)) return abandon(problems, opened);
            Control.Server background = ((Result.Ok<Control.Server>) backgroundDesk).value();
            opened = opened.add(background::close);

            Tuple<LampProblem> warnings = Tuple.of(LampProblem.class);

            // The way out to the host. Every request on it passes the lamp's guards, and its effect
            // happens here. A lamp that did not ask for it has no socket at all.
            Optional<HostMcp.Server> hostAccessDesk = Optional.empty();
            if (lampStartupSnapshot.config().hostAccess().enabled()) {
                LampTomlConfig.Model service = lampStartupSnapshot.config().model();
                if (runs.route().key().isEmpty() && lampStartupSnapshot.config().hostAccess().checks())
                    warnings = warnings.add(HostAccessProblems.checkerHasNoKey(runs.route().keyEnv()));
                HostAccess granted = new HostAccess(machine, layout, lampStartupSnapshot.workspaceSource(),
                        lampStartupSnapshot.config(), lampStartupSnapshot.session(), host.user().home(),
                        HostAccessChecker.forSession(lampStartupSnapshot.config(), runs::route, runs::model),
                        sink, this::awaitAnswered, runs::currentRun,
                        run -> HostAccess.logOf(handledSoFar().runs(), run),
                        HostAccess.secretVariables(lampStartupSnapshot.config(), service, start));
                Result<HostMcp.Server> door = HostMcp.Server.open(layout.hostAccessSocket(), granted, lampStartupSnapshot.config().hostAccess());
                if (door instanceof Result.Err<HostMcp.Server>(Tuple<LampProblem> problems)) return abandon(problems, opened);
                HostMcp.Server hostAccess = ((Result.Ok<HostMcp.Server>) door).value();
                opened = opened.add(hostAccess::close);
                hostAccessDesk = Optional.of(hostAccess);
                granted.announce();
            }

            // The agent's way to ask the user to look at its desktop. Without it, the session works
            // as before, and the agent is told so when it asks; so failing to open it is a warning.
            Result<Control.Server> look = Control.Server.open(layout.desktopSocket(), this::answerAboutTheDesktop);
            Optional<Control.Server> desktopDesk = Optional.empty();
            if (look instanceof Result.Err<Control.Server>(Tuple<LampProblem> problems)) warnings = warnings.addAll(problems);
            else {
                Control.Server desktop = ((Result.Ok<Control.Server>) look).value();
                opened = opened.add(desktop::close);
                desktopDesk = Optional.of(desktop);
            }

            // The web servers the browser may open. Each that cannot be published is a warning.
            Tuple<Published> published = Tuple.of(Published.class);
            for (LampTomlConfig.Web.Port port : lampStartupSnapshot.config().web().published()) {
                Result<Published> web = publish(port, "");
                if (web instanceof Result.Err<Published>(Tuple<LampProblem> problems)) warnings = warnings.addAll(problems);
                else {
                    Published one = ((Result.Ok<Published>) web).value();
                    opened = opened.add(one.relay()::close);
                    published = published.add(one);
                }
            }

            // The AG-UI server that `[agui]` asks for. Its clients would find nothing without it,
            // so failing to start it fails the session.
            Optional<AutoCloseable> agui = Optional.empty();
            if (lampStartupSnapshot.config().agui() instanceof LampTomlConfig.AgUi.Serving serving) {
                Result<AgUiServerStartUtil.Started> started = AgUiServerStartUtil.start(machine, layout, serving, this::heardOfAguiClients);
                if (started instanceof Result.Err<AgUiServerStartUtil.Started>(Tuple<LampProblem> problems)) return abandon(problems, opened);
                AutoCloseable aguiServer = ((Result.Ok<AgUiServerStartUtil.Started>) started).value().server();
                aguiIdentity = ((Result.Ok<AgUiServerStartUtil.Started>) started).value().identity();
                opened = opened.add(() -> closeQuietly(aguiServer));
                agui = Optional.of(aguiServer);
            }

            try {
                FilesystemUtil.writeFile(layout.sessionMeta(), sessionJson(), PosixMode.PRIVATE_FILE);
            } catch (IOException e) {
                // session.json is only informational (the lock decides), so this is a warning.
                warnings = warnings.add(ProblemCatalogUtil.internal("session.json", ProblemCatalogUtil.reason(e)));
            }
            return Result.ok(new Opened(new Served(primary, extras, control, egress,
                    scheduleDesk, desktopDesk, hostAccessDesk, published, agui), warnings));
        } catch (RuntimeException bug) {
            closeNewestFirst(opened);
            throw bug;
        }
    }

    /// Closes the AG-UI server, which says nothing about how that went: the session ends either way.
    private static void closeQuietly(AutoCloseable server) {
        try {
            server.close();
        } catch (Exception alreadyClosed) {
            // Nothing is left to stop.
        }
    }

    /// Gives up opening the session: closes what was opened so far and passes the problems on.
    private static Result<Opened> abandon(Tuple<LampProblem> problems, Tuple<Runnable> opened) {
        closeNewestFirst(opened);
        return Result.err(problems);
    }

    /// Closes in the reverse order of opening, the usual order for undoing. On a failed start
    /// nothing is connected yet, so the shutdown sequence's order does not matter here.
    private static void closeNewestFirst(Tuple<Runnable> opened) {
        for (Runnable close : opened.reversed()) close.run();
    }

    /// The session's own record, read by `oillamp at` on a busy lamp and by `status`.
    private String sessionJson() {
        return JsonUtil.readable(JsonUtil.object()
                .put("session", lampStartupSnapshot.session().toString())
                .put("agentId", lampStartupSnapshot.layout().agentId().toString())
                .put("container", sandbox.container().toString())
                .put("image", sandbox.image().toString())
                .put("startedAt", sessionStarted.toString())
                .put("supervisorPid", ProcessHandle.current().pid())
                .put("controlSocket", lampStartupSnapshot.layout().controlSocket().toString()));
    }

    private void beginShutdown(SessionState.ShutdownReason reason) {
        if (!shuttingDown.compareAndSet(false, true)) return;
        Thread.ofVirtual().name("oillamp-shutdown").start(() -> {
            Tuple<LampProblem> problems;
            try {
                problems = shutDown(reason);
                summarise(reason);
            } catch (RuntimeException e) {
                // Without ShutdownCompleted the event loop would wait for ever.
                problems = Tuple.of(LampProblem.class, ProblemCatalogUtil.internal("shutdown", ProblemCatalogUtil.reason(e)));
            }
            post(new SessionEvent.ShutdownCompleted(problems));
        });
    }

    /// The shutdown sequence. Every step runs even if an earlier one failed, because they are
    /// independent cleanups: stopping at the first failure would leave the sockets and
    /// `session.json` behind as well.
    private Tuple<LampProblem> shutDown(SessionState.ShutdownReason reason) {
        Tuple<LampProblem> problems = Tuple.of(LampProblem.class);
        openCodeStartup.ifPresent(Thread::interrupt);
        sink.accept(new LampEvent.Info("session", "shutting down — " + reason.describe()));

        // 0. Stop the agent's run, if one is going, and save it, while the sandbox still runs.
        if (runs.busy()) sink.accept(new LampEvent.Info("run",
                "stopping the agent's run and saving what it did"));
        served.ifPresent(Served::closeTheAgentsDesks);
        questions.values().forEach(waiting -> waiting.answer().completeExceptionally(
                new IllegalStateException("the session is ending")));
        runs.stop();

        // 1. Stop accepting shells and web connections, and drop the ones that are open.
        served.ifPresent(Served::closeTheWaysIn);
        for (Published web : later.published()) web.relay().close();

        // 2. Ask the container to stop, so the entrypoint can finish the recording on SIGTERM.
        //    Both podman commands are shielded from Ctrl-C, which would otherwise reach them
        //    through the terminal's process group if the user pressed it again during shutdown.
        Duration stopTimeout = lampStartupSnapshot.config().timeouts().stop();
        sink.accept(new LampEvent.Info("session", "stopping the sandbox — up to "
                + stopTimeout.toSeconds() + "s while the container finishes"
                + (lampStartupSnapshot.config().recording().enabled() ? " and the recording is finalised" : "")));
        Machine.Outcome stopped = machine.run(Machine.Command
                .of("podman", "stop", "--time", String.valueOf(stopTimeout.toSeconds()),
                    sandbox.container().value())
                .withTimeout(stopTimeout.plus(STOP_GRACE)).labelled("podman stop").shieldedFromSignals());

        // 3. Remove it either way, so the next session does not find the name taken.
        Machine.Outcome removed = machine.run(Machine.Command
                .of("podman", "rm", "-f", sandbox.container().value())
                .withTimeout(REMOVE_TIMEOUT).labelled("podman rm").shieldedFromSignals());

        // What matters is whether the container is gone. `podman stop` failing and then
        // `podman rm -f` succeeding is a complete shutdown, not an error.
        if (!stopped.succeeded() && !removed.succeeded())
            problems = problems.add(ProblemCatalogUtil.containerNotRemoved(sandbox.container().value(),
                    stopped.errorOutput().strip(), removed.errorOutput().strip()));
        else if (!stopped.succeeded())
            sink.accept(new LampEvent.Info("session", "the container had to be forced — "
                    + describeFailure(stopped) + (lampStartupSnapshot.config().recording().enabled()
                        ? "; the recording may end a moment early" : "")));

        // 4. The host-only sockets, and the windows that were opened onto the session.
        served.ifPresent(Served::closeTheHostSockets);
        for (Machine.Window viewer : viewers) viewer.close();
        terminal.ifPresent(Machine.Window::close);

        // 5. Delete session.json last, because while it exists other oillamp commands assume a
        //    session is running.
        try {
            FilesystemUtil.deleteIfPresent(lampStartupSnapshot.layout().sessionMeta());
        } catch (IOException e) {
            problems = problems.add(ProblemCatalogUtil.internal("session.json", ProblemCatalogUtil.reason(e)));
        }
        problems = problems.addAll(recordLastSession());

        // 6. Save the lamp as the session left it, when `autosave.shutdown` is on. The container
        //    is gone, so nothing is writing. Here rather than after the session, because after
        //    Ctrl-C this sequence is the last thing that runs before the JVM exits.
        if (lampStartupSnapshot.config().autosave().shutdown())
            problems = problems.addAll(CommandExecutionUtil.saveLamp(sink, lampStartupSnapshot.layout(),
                    LampSaveKind.SHUTDOWN, "", Optional.of(lampStartupSnapshot.session()), machine.now(), lampStartupSnapshot.config().history()));
        return problems;
    }

    /// Why a cleanup command did not succeed, in a few words.
    ///
    /// A command killed by a signal prints nothing, so an empty error output is common and needs
    /// its own wording.
    private static String describeFailure(Machine.Outcome outcome) {
        return switch (outcome) {
            case Machine.Outcome.NotFound missing -> missing.executable() + " is not installed";
            case Machine.Outcome.TimedOut timedOut -> "it did not finish within "
                    + timedOut.after().toSeconds() + "s";
            case Machine.Outcome.Finished finished -> finished.standardError().isBlank()
                    ? "it exited " + finished.exitCode() + " without saying why"
                      + (finished.exitCode() > 128 ? " (killed by a signal)" : "")
                    : finished.standardError().strip();
        };
    }

    /// Updates `lastSessionAt` in `lamp.json`.
    private Tuple<LampProblem> recordLastSession() {
        Path metaFile = lampStartupSnapshot.layout().lampMeta();
        Optional<String> json = FilesystemUtil.readString(metaFile);
        if (json.isEmpty()) return Tuple.of(LampProblem.class);
        LampState meta = LampDirectoryUtil.classify(lampStartupSnapshot.layout().root(),
                FilesystemUtil.list(lampStartupSnapshot.layout().root()), json);
        if (!(meta instanceof LampState.Existing existing)) return Tuple.of(LampProblem.class);
        try {
            FilesystemUtil.writeFile(metaFile,
                    LampDirectoryUtil.render(existing.meta().usedAt(machine.now())),
                    PosixMode.PUBLIC_FILE);
            return Tuple.of(LampProblem.class);
        } catch (IOException e) {
            return Tuple.of(LampProblem.class, ProblemCatalogUtil.internal("lamp.json", ProblemCatalogUtil.reason(e)));
        }
    }

    /// Prints the closing summary: why the session ended, how long it ran, and where the recording is.
    private void summarise(SessionState.ShutdownReason reason) {
        Tuple<String> lines = Tuple.of(String.class,
                "ended because   " + reason.describe(),
                "ran for         " + describe(uptime()),
                "session         " + lampStartupSnapshot.session(),
                "sandbox         " + sandbox.container() + " (removed)");
        Path recording = lampStartupSnapshot.layout().recording(lampStartupSnapshot.session());
        if (lampStartupSnapshot.config().recording().enabled() && FilesystemUtil.exists(recording))
            lines = lines.add("recording       " + recording);
        sink.accept(new LampEvent.Summary("session " + lampStartupSnapshot.session(), lines));
    }

    private static String describe(Duration duration) {
        long seconds = Math.max(0, duration.toSeconds());
        return seconds < 60 ? seconds + "s"
             : seconds < 3600 ? seconds / 60 + "m " + seconds % 60 + "s"
             : seconds / 3600 + "h " + (seconds % 3600) / 60 + "m";
    }

    // ─── the producers ─────────────────────────────────────────────────────────────────────

    /// Ends an embedded session when the application that started it goes away, as [application]
    /// tells, unless it left the session running first.
    ///
    /// The session then shuts down as it would for `oillamp stop`. An application that left it
    /// running, with [ApplicationWatch#LEAVE_RUNNING], whether before the session ran or since,
    /// leaves it to end only as a session started from a terminal with `--no-windows` does, with
    /// `oillamp stop`.
    private void watchTheApplication(ApplicationWatch application) {
        application.handOver(new ApplicationWatch.Listener() {
            @Override public void leftRunning() {
                leftRunning = true;
                sink.accept(new LampEvent.Info("session",
                        "the application left the session running; it ends with `oillamp stop "
                        + lampStartupSnapshot.layout().root() + "`"));
                announceState();
            }

            @Override public void gone() {
                post(new SessionEvent.StopRequested("the application that started it"));
            }
        });
    }

    /// Checks every two seconds that the sandbox's sockets answer, and prints a health line every
    /// 30 seconds. Whether the container still runs is not asked here: [#awaitTheSandboxsEnd]
    /// hears of its end.
    private void watchTheSandbox() {
        Thread.ofVirtual().name("oillamp-sandbox-watch").start(() -> {
            // The first health line comes straight away, then one every 30 seconds.
            Instant nextHeartbeat = Instant.now();
            while (!shuttingDown.get() && !state.isFinal()) {
                sleep(CONTAINER_POLL);
                if (shuttingDown.get() || state.isFinal()) return;
                boolean due = !Instant.now().isBefore(nextHeartbeat);
                checkTheEndpoints(due);
                lookForNewWebServers();
                if (due) {
                    heartbeat();
                    nextHeartbeat = Instant.now().plus(HEARTBEAT);
                }
            }
        });
    }

    // ─── web servers the agent starts ──────────────────────────────────────────────────────

    /// With `web.publish` `any` or `ask`, looks at what the agent listens on in the sandbox, and
    /// offers each new port: publishes it with `any`, asks the person with `ask`. Called by the
    /// watcher, every two seconds, while the session runs.
    private void lookForNewWebServers() {
        java.util.Optional<java.util.function.IntConsumer> offer = switch (lampStartupSnapshot.config().web().publish()) {
            case OFF, LISTED -> Optional.empty();
            case ANY -> Optional.of(port -> publishLater(port, programListeningOn(port)));
            case ASK -> Optional.of(this::askToPublish);
        };
        if (offer.isEmpty() || !(state instanceof SessionState.Running) || served.isEmpty() || later.full()) return;
        Tuple<Integer> listening = ListeningPortsUtil.agentPorts(listenersInTheSandbox(), LampPlanUtil.AGENT_UID);
        for (int port : ListeningPortsUtil.newPorts(listening, notToOffer())) {
            if (atTheLimit()) return;
            offer.get().accept(port);
        }
    }

    /// The most ports the session publishes while it runs, besides the listed ones. Each costs a
    /// loopback port on this machine, a relay and a bridge in the sandbox; an agent that opens
    /// hundreds of ports, such as a test suite that starts a server per test, must not get
    /// hundreds of each. A port the person needs beyond these can be listed in `web.ports`.
    static final int MOST_LATER_PORTS = 16;

    /// Whether [#MOST_LATER_PORTS] ports were published during the session. The first time it is
    /// reached, the person is told, once. Under `ask` only allowed ports count, because only those
    /// are published.
    private boolean atTheLimit() {
        synchronized (changingLater) {
            if (later.full()) return true;
            if (later.published().size() < MOST_LATER_PORTS) return false;
            later = later.filledUp();
        }
        sink.accept(new LampEvent.Warning(ProblemCatalogUtil.tooManyWebPorts(MOST_LATER_PORTS)));
        return true;
    }

    /// oillamp's own ports in the sandbox (with `lamp fetch`'s Marionette port), the forwards',
    /// and every port already published or decided about.
    private Tuple<Integer> notToOffer() {
        return Tuple.of(Integer.class, Forward.PROXY_PORT, Forward.MODEL_PORT, Forward.MCP_PORT, Forward.MARIONETTE_PORT)
                .addAll(lampStartupSnapshot.config().forwards().mapTo(Integer.class, Forward::port))
                .addAll(served.map(Served::webPorts).orElse(Tuple.of(LampWebPort.class))
                        .mapTo(Integer.class, LampWebPort::sandboxPort))
                .addAll(later.decided());
    }

    /// The text of the container's `/proc/net/tcp` and `/proc/net/tcp6`, read as the infra user.
    /// Empty when podman could not say; the next look tries again.
    private String listenersInTheSandbox() {
        return machine.run(Machine.Command
                .of("podman", "exec", "--user", "lamp", sandbox.container().value(),
                    "cat", "/proc/net/tcp", "/proc/net/tcp6")
                .withTimeout(Duration.ofSeconds(10)).labelled("podman exec")).output();
    }

    /// The command line of the program that listens on `sandboxPort` in the sandbox, as
    /// [UntrustedTextUtil] makes it fit to show, or empty when the session cannot tell. Looked up
    /// once, when a port is offered, so the poll every two seconds costs nothing more, and within
    /// [#PROGRAM_LOOKUP].
    ///
    /// `ss -p` names the process that holds the listening socket, and `/proc/<pid>/cmdline` its
    /// command line. Both run as the agent's user, because only the owner of a process may see
    /// which sockets it holds; the infra user, which reads `/proc/net/tcp`, sees none of them.
    private String programListeningOn(int sandboxPort) {
        Machine.Outcome found = machine.run(Machine.Command
                .of("podman", "exec", "--user", Integer.toString(LampPlanUtil.AGENT_UID), sandbox.container().value(),
                    "sh", "-c", PROGRAM_ON_PORT, "sh", Integer.toString(sandboxPort))
                .withTimeout(PROGRAM_LOOKUP).labelled("podman exec"));
        return found.succeeded() ? UntrustedTextUtil.oneLine(found.output(), PROGRAM_MOST) : "";
    }

    /// Prints the command line of the process listening on the TCP port `$1`, its arguments
    /// separated by spaces, and fails when there is none the caller may see.
    private static final String PROGRAM_ON_PORT =
            "pid=$(ss -Hltnp \"sport = :$1\" | sed -n 's/.*pid=\\([0-9]*\\).*/\\1/p' | head -n 1); "
          + "[ -n \"$pid\" ] && tr '\\0' ' ' < \"/proc/$pid/cmdline\"";

    /// How long the lookup of a port's program may take. It runs on the watcher's thread, between
    /// the checks of the sandbox's sockets, which nothing waits on but the health warnings. A
    /// `podman exec` takes a fraction of a second; one that hangs costs at most this, once per
    /// new port, and the port is then offered without its program, which is only a description.
    private static final Duration PROGRAM_LOOKUP = Duration.ofSeconds(5);

    /// The most characters of a program's command line that are passed on.
    private static final int PROGRAM_MOST = 120;

    /// Asks the person whether to publish `sandboxPort`, naming the program that listens on it. A
    /// yes publishes it. A no, or no answer in time, is remembered, and the port is not offered
    /// again this session. A question declined unasked, because another one waits or the session
    /// is not running, is no answer: the port is offered again on a later look.
    private void askToPublish(int sandboxPort) {
        changeLater(ports -> ports.asking(sandboxPort));
        String program = programListeningOn(sandboxPort);
        var unused = awaitAnswered(new Question.PublishPort(sandboxPort, program)).whenComplete((yes, failed) -> {
            if (Boolean.TRUE.equals(yes))
                // Not on the thread that answered, which is the control socket's, waiting to reply.
                Thread.ofVirtual().name("oillamp-publish").start(() -> publishLater(sandboxPort, program));
            else if (failed == null || failed instanceof java.util.concurrent.TimeoutException)
                changeLater(ports -> ports.declined(sandboxPort));
            else
                changeLater(ports -> ports.askAgain(sandboxPort));
        });
    }

    /// Publishes a port the agent opened during the session, as `port-<n>`: starts the bridge in
    /// the sandbox, the same socat the entrypoint starts for a listed port, then the relay on
    /// this machine, and reports the link. A port that fails is a warning, and is not offered
    /// again. A port whose server stops again stays published for the session; its link then
    /// opens nothing.
    ///
    /// @param program the command line of the program that listens on the port, or empty
    private void publishLater(int sandboxPort, String program) {
        // Several yeses may arrive close together; each checks the limit for itself.
        if (atTheLimit()) {
            changeLater(ports -> ports.declined(sandboxPort));
            return;
        }
        LampTomlConfig.Web.Port port = new LampTomlConfig.Web.Port("port-" + sandboxPort, sandboxPort);
        Machine.Outcome bridge = machine.run(Machine.Command
                .of("podman", "exec", "--detach", "--user", "lamp", sandbox.container().value(),
                    "socat", "UNIX-LISTEN:/oillamp/sockets/infra/" + port.socketFileName() + ",fork,unlink-early,mode=666",
                    "TCP:127.0.0.1:" + sandboxPort)
                .withTimeout(Duration.ofSeconds(15)).labelled("podman exec"));
        Result<Published> opened = bridge.succeeded() ? publish(port, program)
                : Result.err(ProblemCatalogUtil.webPortNotPublished(port, ProblemCatalogUtil.podmanFailed(
                        "podman exec", bridge.exitCode(), bridge.errorOutput().strip())));
        switch (opened) {
            case Result.Err<Published>(Tuple<LampProblem> problems) -> {
                changeLater(ports -> ports.declined(sandboxPort));
                sink.acceptProblems(problems);
            }
            case Result.Ok<Published> ok -> {
                changeLater(ports -> ports.published(ok.value()));
                // The shutdown may have closed the published relays a moment ago; this one too.
                if (shuttingDown.get()) ok.value().relay().close();
                else {
                    sink.accept(new LampEvent.WebPublished(ok.value().port(), true));
                    announceState();
                }
            }
        }
    }

    /// Connects to the desktop, shell and proxy sockets, and reports when one stops or starts
    /// answering.
    ///
    /// A desktop that dies during a session looks fine from the container's point of view, so
    /// the sockets themselves are checked. A failure does not end the session, because a session
    /// with a working shell is still usable, but the user is told.
    private void checkTheEndpoints(boolean reportEvenIfUnchanged) {
        boolean desktop = Relay.answers(lampStartupSnapshot.layout().vncSocket());
        boolean shell = Relay.answers(lampStartupSnapshot.layout().agentSshSocket());
        if (desktop != desktopAnswering)
            sink.accept(desktop
                    ? new LampEvent.Ok("health", "the desktop is answering again")
                    : new LampEvent.Warning(ProblemCatalogUtil.sandboxEndpointDead("the desktop (VNC)",
                            lampStartupSnapshot.layout().vncSocket(), sandbox.container().value(),
                            lastLinesOfTheSandboxLog())));
        if (shell != shellAnswering)
            sink.accept(shell
                    ? new LampEvent.Ok("health", "the shell is answering again")
                    : new LampEvent.Warning(ProblemCatalogUtil.sandboxEndpointDead(SHELL_LABEL,
                            lampStartupSnapshot.layout().agentSshSocket(), sandbox.container().value(),
                            lastLinesOfTheSandboxLog())));
        desktopAnswering = desktop;
        shellAnswering = shell;
        // The proxy is the sandbox's only way out. If it stopped answering, the agent could not
        // fetch anything, and nothing else would look different.
        boolean network = Egress.answers(lampStartupSnapshot.layout().proxySocket());
        if (reportEvenIfUnchanged && desktop && shell && state.isLive())
            sink.accept(new LampEvent.Info("health", network
                    ? "desktop, shell and network all still answering"
                    : "desktop and shell answering — the egress proxy is NOT"));
    }

    /// The health line printed every 30 seconds in the terminal oillamp was started from.
    private void heartbeat() {
        if (!state.isLive()) return;
        sink.accept(new LampEvent.Info("session", "up " + describe(uptime())
                + " — " + sandbox.container()
                + ", " + lampStartupSnapshot.config().display().size()
                + ", " + state.extraShells() + " extra shell"
                + (state.extraShells() == 1 ? "" : "s")
                + " (`oillamp status " + lampStartupSnapshot.layout().root() + "` for more)"));
    }

    private String lastLinesOfTheSandboxLog() {
        Machine.Outcome outcome = machine.run(Machine.Command
                .of("podman", "logs", "--tail", "20", sandbox.container().value())
                .withTimeout(Duration.ofSeconds(20)).labelled("podman logs"));
        String text = (outcome.output() + outcome.errorOutput()).strip();
        return text.isEmpty() ? "(the container logged nothing)" : text;
    }

    /// The briefing printed once the session is running: the desktop, how to open more windows,
    /// the one directory the agent can see, the network policy, the recording, and the three ways
    /// to end the session.
    private void dispatchUserBriefing() {
        if (briefed) return;
        briefed = true;
        LampLayout layout = lampStartupSnapshot.layout();
        LampTomlConfig config = lampStartupSnapshot.config();
        String agentFiles = lampStartupSnapshot.workspaceSource()
                .map(source -> "the agent sees " + layout.agentDir() + " with " + source + " at ~/workspace")
                .orElseGet(() -> "the agent sees " + layout.agentDir() + " and nothing else of this lamp");
        sink.accept(new LampEvent.SessionOpened(lampStartupSnapshot.session().value(), SandboxSshUtil.commandArgv(layout),
                layout.vncSocket(), config.display().width(), config.display().height(),
                lampStartupSnapshot.workspaceSource()));
        for (LampWebPort port : webPorts()) sink.accept(new LampEvent.WebPublished(port, false));
        openCodeLink.ifPresent(this::startOpenCodeWeb);
        // The sandbox is up, so the agent can be woken from now on. Only now, so that an
        // application hears of a job's run only after it has heard that the session is open.
        runs.begin();
        if (embedded) {
            sink.accept(new LampEvent.Summary("your session is up", Tuple.of(String.class,
                    "started by      an application, which ends it when it is done",
                    agentFiles,
                    "look inside     `oillamp shell " + layout.root() + "`, `oillamp view "
                            + layout.root() + "`",
                    "network log     " + layout.networkLog(lampStartupSnapshot.session()),
                    "to finish early `oillamp stop " + layout.root() + "`").addAll(aguiLine("agui            "))));
            return;
        }
        if (start.flags().contains(CliCommand.At.Flag.NO_WINDOWS)) {
            // Nothing opened, so these lines are the only way the user learns how to get in.
            sink.accept(new LampEvent.Summary("your session is up", Tuple.of(String.class,
                    "windows        none opened (--no-windows); attach from any terminal:",
                    "shell          `oillamp shell " + layout.root() + "`",
                    // Said per machine: the ssh line run on this machine only fails, and says why
                    // in a way that does not point back here.
                    "desktop        on this machine: `oillamp view " + layout.root() + "`, or any VNC viewer",
                    "               given the socket: vncviewer " + layout.vncSocket(),
                    "               from another machine (needs an ssh server here), run there:",
                    "               ssh -N -L 5901:" + layout.vncSocket() + " <you>@<this machine>",
                    "               then point a VNC viewer there at localhost:5901",
                    agentFiles,
                    "network log    " + layout.networkLog(lampStartupSnapshot.session()),
                    scheduleLine()).addAll(aguiLine("agui           ")).addAll(Tuple.of(String.class,
                    "this terminal  keeps reporting the sandbox's health until the session ends",
                    "to finish      press Ctrl-C here, close this terminal, "
                            + "or run `oillamp stop " + layout.root() + "`"))));
            return;
        }
        Tuple<String> lines = Tuple.of(String.class,
                "desktop        " + config.display().size() + ", renderer " + lampStartupSnapshot.gpu().renderer()
                        + (lampStartupSnapshot.gpu() instanceof DesktopRendererUtil.Decision.Hardware ? " (hardware)" : " (software)"),
                // What is actually open: with `--no-viewer`, or if the viewer failed, there is none.
                (viewers.isEmpty()
                        ? "viewer         none — open one with `oillamp view " + layout.root() + "`"
                        : "viewer         open now — another with `oillamp view " + layout.root() + "`"),
                (openShell ? "shell          open now — more with `oillamp shell " + layout.root() + "`"
                           : "shell          none — attach with `oillamp shell " + layout.root() + "`"),
                agentFiles,
                // Described by what the agent can reach, not by how the policy is written.
                "network        " + (config.network().defaultDecision() == Decision.ALLOW
                        ? "the open web, through oillamp's proxy"
                        : "denied by default — only what the rules allow")
                        + " (" + config.network().rules().size() + " rule(s), "
                        + config.forwards().size() + " forward(s))",
                "               the host's own loopback and private ranges stay out of reach"
                        + (config.network().consoleDenied() ? "; denials are printed here" : ""),
                "network log    " + layout.networkLog(lampStartupSnapshot.session()),
                scheduleLine()).addAll(aguiLine("agui           "));
        // Recording is off by default, so say whether it is on, and how to turn it on if not.
        lines = config.recording().enabled()
                ? lines.add("recording      " + layout.recording(lampStartupSnapshot.session()))
                : lines.add("recording      off — set `recording.enabled = true` in "
                          + layout.config() + " to record this desktop");
        lines = lines.add("this terminal  keeps reporting the sandbox's health until the session ends");
        lines = lines.add("to finish      press Ctrl-C here, close this terminal, "
                        + "or run `oillamp stop " + layout.root() + "`");
        lines = lines.add("               closing the shell or viewer windows leaves the session running");
        sink.accept(new LampEvent.Summary("your session is up", lines));
    }

    /// Where the AG-UI server listens, for the briefing; nothing when `[agui]` has it off.
    ///
    /// @param label the line's label, padded to the briefing's column
    private Tuple<String> aguiLine(String label) {
        return switch (lampStartupSnapshot.config().agui()) {
            case LampTomlConfig.AgUi.Off _ -> Tuple.of(String.class);
            case LampTomlConfig.AgUi.Serving serving -> Tuple.of(String.class, label + switch (serving.reach()) {
                case LampTomlConfig.AgUi.Reach.Local _ -> "http://127.0.0.1:" + serving.port() + "/ for AG-UI clients on this machine";
                case LampTomlConfig.AgUi.Reach.Anywhere _ -> "http://127.0.0.1:" + serving.port() + "/ for AG-UI clients on this machine, and from anywhere through the lamp's address";
                case LampTomlConfig.AgUi.Reach.Open open -> "port " + serving.port() + " on every address, for AG-UI clients"
                        + (open.hosts().isEmpty() ? "" : " reaching it as " + String.join(", ", open.hosts()))
                        + " — put HTTPS in front of it";
            } + ", with a token");
        };
    }

    private void startOpenCodeWeb(Consumer<String> printLink) {
        Optional<LampWebPort> port = webPorts().stream().filter(web -> web.name().equals("opencode")).findFirst();
        if (port.isEmpty()) {
            sink.accept(new LampEvent.Warning(ProblemCatalogUtil.openCodeWebNotStarted(
                    "the session could not open the host relay for the published 'opencode' port")));
            return;
        }
        Thread startup = Thread.ofVirtual().name("oillamp-opencode-web").unstarted(() -> {
            try {
                Result<URI> result = OpenCodeWebUtil.startServerAndCreateSignInLink(machine, sandbox.container(), port.get());
                if (!state.isLive() || Thread.currentThread().isInterrupted()) return;
                if (result instanceof Result.Err<URI>(Tuple<LampProblem> problems)) {
                    sink.acceptProblems(problems);
                    return;
                }
                URI link = ((Result.Ok<URI>) result).value();
                printLink.accept("OpenCode sign-in link (one use, expires in five minutes): " + link);
                sink.accept(new LampEvent.Ok("web", "OpenCode is ready — the sign-in link is in the starting terminal"));
                if (!start.flags().contains(CliCommand.At.Flag.NO_WINDOWS) && state.isLive() && !Thread.currentThread().isInterrupted())
                    openOpenCodeBrowser(link);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        openCodeStartup = Optional.of(startup);
        startup.start();
    }

    private void openOpenCodeBrowser(URI link) {
        // Don't put the pairing link into a WindowOpened event or quote the opener's output.
        Tuple<String> argv = Tuple.of(String.class, "xdg-open", link.toString());
        Machine.Window browser = machine.launch(Machine.Command.of(argv).labelled("OpenCode browser"),
                Machine.Window.Stdio.DETACHED);
        boolean failed = browser.failure().isPresent();
        Instant deadline = Instant.now().plus(VIEWER_GRACE);
        while (!failed && browser.isRunning() && Instant.now().isBefore(deadline)) {
            sleep(Duration.ofMillis(100));
            if (Thread.currentThread().isInterrupted()) return;
        }
        if (failed || browser.exitCode().orElse(0) != 0)
            sink.accept(new LampEvent.Warning(ProblemCatalogUtil.openCodeBrowserNotOpened()));
    }

    /// What the briefing says about the schedule: whether jobs wake the agent in this session.
    private String scheduleLine() {
        String lamp = lampStartupSnapshot.layout().root().toString();
        if (!lampStartupSnapshot.config().schedule().enabled())
            return "schedule       off — jobs do not run; `oillamp agent " + lamp + " prompt \"…\"` still wakes the agent";
        int jobs = new ScheduleBook(lampStartupSnapshot.layout()).read().map(schedule -> schedule.jobs().size()).orElseGet(_ -> 0);
        return "schedule       on — " + jobs + (jobs == 1 ? " job" : " jobs") + " may wake the agent while this "
             + "session runs; `oillamp agent " + lamp + " schedule` lists them";
    }

    /// How long one `podman wait` is left waiting before it is started again.
    private static final Duration LONGEST_WAIT = Duration.ofHours(1);

    /// Tells the event loop when the container has ended, and with which exit code.
    ///
    /// Without this, a container that died during a session would leave the user typing into a
    /// terminal connected to nothing, with no explanation.
    ///
    /// One `podman wait` answers when the container ends, so podman is started once for a
    /// session, not every two seconds to be asked the same question. It is shielded from Ctrl-C,
    /// which would otherwise end it through the terminal's process group and look like a podman
    /// that failed.
    ///
    /// Only a clear answer ends the session: the container's exit code, or podman saying that
    /// the container no longer exists. A podman that fails, for example while another lamp's
    /// image is being built, is reported as a warning, once, and asked again two seconds later.
    /// Ending a working session because podman was busy would lose the user's shell for nothing.
    private void awaitTheSandboxsEnd() {
        Thread.ofVirtual().name("oillamp-sandbox-end").start(() -> {
            boolean podmanSilent = false;
            while (!shuttingDown.get() && !state.isFinal()) {
                Machine.Outcome outcome = machine.run(Machine.Command
                        .of("podman", "wait", sandbox.container().value())
                        .withTimeout(LONGEST_WAIT).labelled("podman wait").shieldedFromSignals());
                // The session's own `podman stop` ends the wait too.
                if (shuttingDown.get() || state.isFinal()) return;
                switch (outcome) {
                    case Machine.Outcome.Finished finished when finished.exitCode() == 0 -> {
                        post(new SessionEvent.ContainerExited(exitCodeIn(finished.standardOutput())));
                        return;
                    }
                    case Machine.Outcome.Finished finished
                            when finished.standardError().toLowerCase(Locale.ROOT).contains("no such container") -> {
                        post(new SessionEvent.ContainerExited(-1));
                        return;
                    }
                    // The container outlasted the wait, which says that podman answers.
                    case Machine.Outcome.TimedOut ignored -> podmanSilent = false;
                    case Machine.Outcome ignored -> {
                        if (!podmanSilent)
                            sink.accept(new LampEvent.Warning(ProblemCatalogUtil.sandboxStateUnknown(
                                    sandbox.container().value(), describeFailure(outcome))));
                        podmanSilent = true;
                        sleep(CONTAINER_POLL);
                    }
                }
            }
        });
    }

    /// The exit code `podman wait` printed, or -1 when it printed something else.
    private static int exitCodeIn(String printed) {
        try {
            return Integer.parseInt(printed.strip());
        } catch (NumberFormatException unknown) {
            return -1;
        }
    }

    private final class PrimaryListener implements Relay.Listener {
        @Override public void connected()    { post(new SessionEvent.PrimaryConnected()); }
        @Override public void disconnected() { post(new SessionEvent.PrimaryDisconnected()); }
        @Override public void trouble(LampProblem problem) { sink.accept(new LampEvent.Warning(problem)); }
    }

    /// `oillamp shell`. Closing one of these ends nothing.
    private final class ExtraListener implements Relay.Listener {
        @Override public void connected()    { post(new SessionEvent.ShellConnected()); }
        @Override public void disconnected() { post(new SessionEvent.ShellDisconnected()); }
        @Override public void trouble(LampProblem problem) { sink.accept(new LampEvent.Warning(problem)); }
    }

    /// A published web server. Browsers open many connections, so none is reported on its own.
    /// When the sandbox does not answer, that is reported once, and again only after a connection
    /// got through in between, so a page that keeps retrying does not fill the terminal.
    private final class WebListener implements Relay.Listener {
        private final LampTomlConfig.Web.Port port;
        private final AtomicBoolean told = new AtomicBoolean();
        WebListener(LampTomlConfig.Web.Port port) { this.port = port; }
        @Override public void connected()    { told.set(false); }
        @Override public void disconnected() { }
        @Override public void trouble(LampProblem problem) {
            if (told.compareAndSet(false, true)) sink.accept(new LampEvent.Warning(problem));
        }
        /// Nothing in the sandbox took the connection: a server to start, not a sandbox to remove.
        @Override public void sandboxRefused(String label, Path sandbox, String reason) {
            trouble(ProblemCatalogUtil.webServerNotAnswering(port, reason));
        }
    }

    /// What `oillamp status` says about the published web servers: one per line, or why none.
    private String describeWeb() {
        Tuple<LampWebPort> ports = webPorts();
        if (ports.isEmpty())
            return lampStartupSnapshot.config().web().publish() == LampWebPublishing.OFF
                    ? "off" : "nothing published";
        Tuple<String> lines = ports.mapTo(String.class, port ->
                port.name() + ": " + port.link() + " → port " + port.sandboxPort() + " in the sandbox"
                + (port.program().isEmpty() ? "" : ", " + port.program()));
        return String.join("\n" + " ".repeat(12), lines);
    }

    /// Reports what the egress proxy has to say. With `network.console_denied` on (the
    /// default), every denied connection is printed with the rule that denied it, so the user knows
    /// which rule to change.
    private final class EgressListener implements Egress.Listener {
        @Override public void denied(Egress.Journey journey) {
            if (lampStartupSnapshot.config().network().consoleDenied())
                sink.accept(new LampEvent.Info("network", "denied " + journey.describe()));
        }
        @Override public void trouble(LampProblem problem) { sink.accept(new LampEvent.Warning(problem)); }
    }

    /// Runs on Ctrl-C, SIGTERM or SIGHUP: asks for a clean shutdown and waits for it.
    ///
    /// SIGHUP is what the terminal oillamp was started from sends when it is closed. That terminal
    /// is where the session reports what it is doing, so closing it ends the session.
    ///
    /// The JVM exits as soon as this returns, so it waits as long as the shutdown sequence may
    /// take: `podman stop` gets `timeouts.stop_seconds` and 15 seconds more, `podman rm` 30.
    /// Returning earlier would leave the container running, or cut a recording short.
    private void onSignal() {
        post(new SessionEvent.Interrupted(SIGNALLED));
        Instant deadline = Instant.now().plus(longestShutdown());
        while (!state.isFinal() && Instant.now().isBefore(deadline)) sleep(Duration.ofMillis(100));
        // Last resort: the event loop never began the sequence, so run it here. Once begun, it is
        // not started a second time: its `podman rm -f` would kill the container in the middle
        // of the first one's `podman stop`, while the recording is being finished.
        if (!state.isFinal() && shuttingDown.compareAndSet(false, true))
            shutDown(new SessionState.ShutdownReason.UserInterrupt(SIGNALLED, false));
    }

    /// The longest the shutdown sequence can take, with a margin for everything besides podman.
    ///
    /// The save at the end has [#SAVE_ALLOWANCE]. A save cut short by the JVM exiting leaves the
    /// history as it was, so a limit here costs a snapshot, never the history.
    private Duration longestShutdown() {
        return lampStartupSnapshot.config().timeouts().stop().plus(STOP_GRACE).plus(REMOVE_TIMEOUT)
                       .plus(SAVE_ALLOWANCE).plus(AgentRunner.WIND_DOWN).plusSeconds(15);
    }

    // ─── the control socket ────────────────────────────────────────────────────────────────

    /// Answers the agent, which asks through the desktop socket in the sandbox. It can ask for one
    /// thing: that the user look at its desktop. What it says it shows is passed on as text to
    /// read, never acted on.
    private Control.Reply answerAboutTheDesktop(Control.Request request) {
        if (!request.op().equals("show"))
            return Control.Reply.failed("unknown request: " + request.op() + ". The one request here is show.");
        sink.accept(new LampEvent.LookAtDesktop(
                UntrustedTextUtil.oneLine(request.arguments().get("what").orElse(""), LOOK_WORDS_MOST)));
        return Control.Reply.ok().with("text", "The user was asked to look at your desktop. Whether and when they"
                + " look is up to them.");
    }

    /// Answers one request from another oillamp process, such as `oillamp stop` or
    /// `oillamp status`.
    ///
    /// The request arrived on the control socket, `run/control.sock` in the runtime directory.
    /// [Control.Server] reads it, calls this method on that connection's own thread, and writes the
    /// returned reply back on the same connection. This method does no socket work itself.
    ///
    /// Because it runs outside the event loop, it never changes the state. It reads it (the field
    /// is volatile) and posts events: `stop` posts [SessionEvent.StopRequested] and replies at once,
    /// and the event loop shuts the session down as it would for Ctrl-C. `view` opens a viewer
    /// directly. `shell` opens nothing: it returns the ssh command, and the asking process runs it
    /// in its own terminal. Asked for a window, `shell` and `follow` open a terminal directly.
    private Control.Reply answer(Control.Request request) {
        return switch (request.op()) {
            case "status" -> Control.Reply.ok()
                    .with("state", state.name())
                    .with("detail", describeState())
                    .with("lamp", lampStartupSnapshot.layout().root().toString())
                    .with("session", lampStartupSnapshot.session().value())
                    .with("container", sandbox.container().value())
                    .with("renderer", lampStartupSnapshot.gpu().renderer())
                    .with("desktop", lampStartupSnapshot.config().display().size())
                    .with("uptime", describe(uptime()))
                    .with("shells", String.valueOf(state.extraShells()))
                    .with("agent", runs.describe())
                    .with("agent_status", runs.status().toJson())
                    .with("schedule", lampStartupSnapshot.config().schedule().enabled() ? "on" : "off")
                    .with("web", describeWeb())
                    .with("viewer", lampStartupSnapshot.layout().vncSocket().toString());
            case "stop" -> {
                post(new SessionEvent.StopRequested("oillamp stop"));
                yield Control.Reply.ok().with("state", "shutting-down");
            }
            case "view" -> {
                if (!state.isLive()) yield Control.Reply.failed("this session is already ending");
                yield openViewer(request.flag("view_only") || lampStartupSnapshot.config().viewer().viewOnly());
            }
            // The extra shell runs in the terminal where the user typed `oillamp shell`, so the
            // supervisor returns the ssh command instead of running it.
            // Asked for a window, it opens a terminal for it, as for the session's own shell.
            case "shell" -> {
                if (!state.isLive()) yield Control.Reply.failed("this session is already ending");
                Tuple<String> shell = SandboxSshUtil.clientArgv(lampStartupSnapshot.layout(), SandboxSshUtil.SocketRole.EXTRA);
                yield request.flag("window")
                        ? openExtraWindow("an extra shell, in a new terminal window", shell)
                        : Control.Reply.ok().withArgv(shell);
            }
            // Answered once the run has ended, which is what `oillamp agent <dir> prompt` waits for. Checked now,
            // so that the program that sent it learns at once, and again when its turn comes.
            case "prompt" -> {
                if (!state.isLive()) yield Control.Reply.failed("this session is already ending");
                LampPrompt prompt;
                try {
                    prompt = LampPrompt.fromJson(request.arguments().get("prompt_json").orElse(""));
                } catch (IllegalArgumentException wrong) {
                    yield Control.Reply.failed(ProblemCatalogUtil.reason(wrong));
                }
                // A conversation named by a beginning of its id is named whole from here on, so
                // that the run goes where the beginning named now, whatever is added before its turn.
                Result<PromptCheckUtil.Resolved> named = PromptCheckUtil.resolved(lampStartupSnapshot.layout(), prompt);
                if (!(named instanceof Result.Ok<PromptCheckUtil.Resolved>(PromptCheckUtil.Resolved resolved, var _)))
                    yield Control.Reply.refused(named.problems().first());
                Optional<LampProblem> refused = PromptCheckUtil.problem(lampStartupSnapshot.layout(), resolved.prompt())
                        .or(() -> PromptCheckUtil.target(lampStartupSnapshot.layout(), resolved.prompt()).problems().stream().findFirst());
                if (refused.isPresent()) yield Control.Reply.refused(refused.get());
                Result<AgentRunner.Queued> queued = runs.queue(resolved);
                if (!(queued instanceof Result.Ok<AgentRunner.Queued>(AgentRunner.Queued taken, var _)))
                    yield Control.Reply.refused(queued.problems().first());
                // Answered at once, for an application that follows the run on the session's events.
                if (request.flag("no_wait")) yield Control.Reply.ok().with("run", taken.run().id().value())
                        .with("joined", String.valueOf(taken.joined()))
                        .with("files", AttachmentUtil.filesAsText(taken.run().files()));
                try {
                    LampEvent.RunFinished finished = taken.done().get();
                    String answer = finished.answer();
                    Control.Reply reply = Control.Reply.ok()
                            .with("run", finished.run().id().value())
                            .with("outcome", finished.outcome().name())
                            .with("answer", answer.length() <= ANSWER_SENT ? answer : answer.substring(0, ANSWER_SENT) + "\n[…]")
                            .with("seconds", String.valueOf(finished.took().toSeconds()));
                    Control.Reply withConversation = finished.conversation().map(id -> reply.with("conversation", id.value())).orElse(reply);
                    yield finished.snapshot().map(snapshot -> withConversation.with("snapshot", snapshot.id().value())).orElse(withConversation);
                } catch (ExecutionException failed) {
                    yield Control.Reply.failed(ProblemCatalogUtil.reason(failed.getCause() == null ? failed : failed.getCause()));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    yield Control.Reply.failed("the session is ending");
                }
            }
            case "answer_tool" -> {
                dev.cli.LampId.ToolCall call;
                try {
                    call = new dev.cli.LampId.ToolCall(request.arguments().get("call").orElse(""));
                } catch (IllegalArgumentException notAnId) {
                    yield Control.Reply.failed(String.valueOf(notAnId.getMessage()));
                }
                Result<dev.cli.LampId.ToolCall> answered = runs.answerToolCall(call,
                        request.arguments().get("result").orElse(""), request.flag("failed"), request.arguments().get("run"));
                if (answered instanceof Result.Err<dev.cli.LampId.ToolCall> refused) yield Control.Reply.refused(refused.problems().first());
                yield Control.Reply.ok().with("call", call.value());
            }
            // Applies from the next run on; the run in progress keeps its model.
            case "model" -> {
                Optional<String> model = request.arguments().get("model");
                Optional<String> wrong = model.isEmpty() ? Optional.of("no model was given")
                                       : CliCommand.ModelOverride.idProblem(model.get());
                if (wrong.isPresent()) yield Control.Reply.failed(wrong.get());
                // A new key, from the same place: the relay and the checker send it from the next
                // request on, the run in progress included.
                request.arguments().get("key").filter(key -> !key.isBlank()).ifPresent(runs::useKey);
                runs.useModel(model.get());
                sink.accept(new LampEvent.Ok("run", "the agent answers with " + model.get() + " from its next run on"));
                yield Control.Reply.ok().with("model", model.get());
            }
            // Like the model: from the next run on.
            case "instructions" -> {
                Optional<String> text = request.arguments().get("text");
                Optional<String> wrong = text.isEmpty() ? Optional.of("no instructions were given")
                                       : PiSetupUtil.instructionsProblem(text.get());
                if (wrong.isPresent()) yield Control.Reply.failed(wrong.get());
                runs.useInstructions(text.get());
                sink.accept(new LampEvent.Ok("run", "the agent follows the new instructions from its next run on"));
                yield Control.Reply.ok();
            }
            case "cancel" -> {
                Result<String> cancelled = runs.cancel(request.arguments().get("run").filter(run -> !run.isBlank()));
                yield cancelled instanceof Result.Ok<String>(String run, var _)
                        ? Control.Reply.ok().with("run", run)
                        : Control.Reply.failed(cancelled.problems().first().whatHappened());
            }
            // Answered with every event from now on, after what a newcomer needs to catch up.
            // Asked for a window, it opens a terminal in which `oillamp follow` asks again.
            case "follow" -> request.flag("window")
                    ? state.isLive()
                        ? openExtraWindow("what the session reports, in a new terminal window", followCommand())
                        : Control.Reply.failed("this session is already ending")
                    : Control.Reply.ok().withStream(out -> {
                try (Followers.Feed feed = followers.follow()) {
                    for (Optional<LampEvent> event = feed.next(); event.isPresent(); event = feed.next())
                        out.write(event.get().toJson());
                }
            });
            // The answer to a question the person was asked, named by the id the event gave it.
            // An id that no longer waits, answered or timed out, is refused, so a late answer never
            // reaches a later question with the same words. The state machine closes the question,
            // and whoever asked hears the answer.
            case "answer" -> {
                String id = request.arguments().get("question").orElse("");
                if (id.isEmpty()) yield Control.Reply.failed("say which question, by the id the event gave it, such as question-3");
                var waiting = questions.values().stream().filter(asked -> asked.id().value().equals(id)).findFirst();
                if (waiting.isEmpty())
                    yield Control.Reply.failed("no question " + id + " waits: it was answered already, its minute "
                            + "ran out, or this session never asked it");
                boolean yes = request.flag("yes");
                // Closing the question tells the state machine; see awaitAnswered.
                waiting.get().answer().complete(yes);
                yield Control.Reply.ok().with("question", id).with("answer", yes ? "yes" : "no")
                        .with("area", waiting.get().question().area());
            }
            case "schedule-changed" -> {
                runs.scheduleChanged();
                yield Control.Reply.ok();
            }
            default -> Control.Reply.failed("unknown request: " + request.op());
        };
    }

    /// The most of an agent's answer sent back to `oillamp agent <dir> prompt`. The whole of it is in the event
    /// the session reports, and a control reply is one line of limited length.
    private static final int ANSWER_SENT = 64 * 1024;

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
