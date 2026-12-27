package dev.oillamp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.function.Consumer;

import sprouts.Association;
import sprouts.Tuple;

/// The machine oillamp runs on: its interface to the outside world.
///
/// Running a command, opening a window, reading a system file, finding an executable, asking the
/// time and generating random ids all go through here. The rest of oillamp takes the results as
/// values.
///
/// This is what makes oillamp testable. A scenario describes a machine, for example "Ubuntu
/// 24.04, GNOME on Wayland, no podman, sudo needs a password", with [#simulated()], and runs
/// the real entry point against it.
///
/// Not everything goes through here. Files inside the lamp directory are read and written by
/// [FilesystemUtil] on the real disk, even in tests, because the lamp's security depends on real
/// permission bits, ownership and symlinks. The sockets of a running session ([Relay],
/// [Control], [Egress]) are also real.
///
/// Public because callers supply it: `main` passes the real machine, tests a simulated one.
public sealed interface Machine permits RealMachine, SimulatedMachine, RedirectedMachine {

    /// A machine that really is this computer.
    static Machine real() { return new RealMachine(); }

    /// Starts describing a simulated machine, for tests.
    ///
    /// The simulated machine answers commands with realistic output (real `podman info`
    /// JSON, real `dpkg-query` lines), so oillamp's real parsers are tested too.
    static SimulationBuilder simulated() { return new SimulationBuilder(); }

    /// The current instant. Taken from here so that session ids and retention are testable.
    Instant now();

    /// The time zone this machine's clock shows. A schedule such as "at nine every weekday" means
    /// nine on this clock.
    ZoneId zone();

    /// [#now] in [#zone], as a [Clock], for what reads a time such as `in 2h` without a machine at
    /// hand, as [CliCommandParserUtil#parse] does.
    default Clock clock() {
        Machine machine = this;
        return new Clock() {
            @Override public ZoneId getZone() { return machine.zone(); }
            @Override public Clock withZone(ZoneId zone) { return Clock.fixed(machine.now(), zone); }
            @Override public Instant instant() { return machine.now(); }
        };
    }

    /// What this machine calls itself, as `os.name` reports it. oillamp requires Linux.
    String operatingSystemName();

    Optional<String> environmentVariable(String name);

    /// This machine's own addresses, each with the prefix length of the network it is on, in CIDR
    /// notation, such as `2001:db8:5:1::7/64`: those of every network interface that is up, its
    /// loopback interface left out. Read anew on every call, because a machine changes networks.
    ///
    /// Many of these networks are not in any private range. An IPv6 network at home is usually
    /// public, and so is the network of a server with a public IPv4 address. The egress proxy
    /// refuses them all the same, because they hold the machine and the devices next to it.
    Tuple<String> localAddresses();

    /// Cryptographically strong randomness for the `agentId` that names a lamp forever.
    ///
    /// @param length how many characters, from the RFC 4648 lowercase base32 alphabet
    String randomToken(int length);

    /// Whether standard input and output are a terminal. Decides whether `sudo` may ask for a
    /// password and whether console output is coloured.
    boolean isInteractive();

    /// This process's standard input.
    ///
    /// An embedded session watches it: the application that started oillamp closes it when it
    /// is done, and the operating system closes it when that application dies. Either way the
    /// session ends.
    InputStream standardInput();

    /// This process's standard output, for `oillamp acp`, which writes a protocol's messages to it.
    /// Everything oillamp says to a person goes through [ConsoleRenderer] instead.
    OutputStream standardOutput();

    /// Runs an external command to completion, or until its timeout expires.
    Outcome run(Command command);

    /// Runs a command like [#run(Command)], and also passes each line of its output (standard
    /// output and standard error) to `eachLine` as soon as it is printed.
    ///
    /// Used for long commands, such as building the image, so that the user can see progress
    /// while they run. The default implementation passes the lines on only once the command has
    /// finished, which is enough for a simulated machine.
    default Outcome run(Command command, Consumer<String> eachLine) {
        Outcome outcome = run(command);
        outcome.output().lines().forEach(eachLine);
        outcome.errorOutput().lines().forEach(eachLine);
        return outcome;
    }

    /// Starts a process and does not wait for it: a terminal window, a viewer, or an interactive
    /// shell.
    ///
    /// Unlike [#run], there is no timeout. These processes live as long as the user keeps
    /// them open, and oillamp only needs to know whether they are still running.
    Window launch(Command command, Window.Stdio stdio);

    /// A process oillamp started but is not waiting for.
    ///
    /// Not a `Process`, because a window that could not be started at all is a normal
    /// outcome here ([#refused]), not an exception.
    interface Window {

        /// Where the process's input and output go.
        enum Stdio {
            /// A window of its own. oillamp keeps whatever it prints, because a window that closes
            /// straight away explains why only on its standard error.
            DETACHED,
            /// The current terminal, for as long as the process runs. Used by `oillamp shell`.
            TERMINAL
        }

        /// The process id, for the session log and for `status`.
        long pid();

        boolean isRunning();

        /// How it ended, or empty while it is still running.
        Optional<Integer> exitCode();

        /// Why it could not be started at all — empty when it was started.
        Optional<String> failure();

        /// Whatever it has printed. Empty for a window that was given the terminal.
        String output();

        /// Waits for it to end and returns its exit code. Used by `oillamp shell`.
        int waitFor();

        /// Asks it to close. Never throws, because shutdown must not fail here.
        void close();

        /// A window that never opened, because the executable is not there or could not run.
        static Window refused(String executable, String reason) {
            return new Window() {
                @Override public long pid() { return -1; }
                @Override public boolean isRunning() { return false; }
                @Override public Optional<Integer> exitCode() { return Optional.empty(); }
                @Override public Optional<String> failure() {
                    return Optional.of(executable + ": " + reason);
                }
                @Override public String output() { return ""; }
                @Override public int waitFor() { return 127; }
                @Override public void close() { }
            };
        }
    }

    /// Starts a program that oillamp talks to one line at a time, over its standard input and
    /// output, for as long as it runs: pi in RPC mode, in the sandbox, reached through ssh.
    ///
    /// Like [#launch], there is no timeout: the conversation lasts until one side closes it.
    Conversation converse(Command command);

    /// Starts a process whose standard input, output and error the caller reads and writes
    /// itself, byte for byte: a command an application runs in a sandbox, through the ssh
    /// command line a session hands it, as `Lamp.exec` does.
    ///
    /// The engine never calls this: the application starts such a command. A scenario's lamp
    /// does, so that the command reaches the simulated sandbox.
    ///
    /// @throws IOException when the process could not be started at all
    Process exec(Command command) throws IOException;

    /// A running program, and the lines it and oillamp exchange.
    interface Conversation {

        /// Writes one line to the program's standard input.
        ///
        /// @throws java.io.IOException when the program has ended
        void send(String line) throws IOException;

        /// The next line the program wrote, waiting at most `limit` for it.
        ///
        /// @return the line, or empty when none came in time
        /// @throws java.io.EOFException when the program has ended and said everything it had to
        Optional<String> receive(Duration limit) throws IOException, InterruptedException;

        boolean isRunning();

        /// The last lines of its error output, which say why it ended when it ends early.
        String errorOutput();

        /// Ends it: closes its input, which is how pi asks to be ended, and stops it if it has not
        /// ended a few seconds later. Never throws.
        void close();
    }

    /// What a simulated agent does when it is woken, for scenarios about runs.
    @FunctionalInterface
    interface SimulatedAgent {
        /// Does the work the prompt asks for, and returns the agent's last message.
        ///
        /// @throws InterruptedException when the run is stopped while it works
        /// @throws Exception            for an agent, or a model, that fails
        String work(String prompt) throws Exception;
    }

    /// A simulated agent that also tells pi, while it works, which tools it runs and what it
    /// thinks, as a real pi streams those the moment they happen. For scenarios about what a run
    /// had done by the time it asked for something.
    @FunctionalInterface
    interface SimulatedAgentAtWork {
        /// Does the work the prompt asks for, reporting to `pi` as it goes, and returns the
        /// agent's last message.
        ///
        /// @throws InterruptedException when the run is stopped while it works
        /// @throws Exception            for an agent, or a model, that fails
        String work(String prompt, StandInPi pi) throws Exception;
    }

    /// The stand-in pi a [SimulatedAgentAtWork] works in.
    interface StandInPi {
        /// Reports a tool the agent ran, such as `bash` with the command `ls`, started and done.
        void toolCall(String tool, String command);

        /// Reports a piece of the agent's thinking, in the message the agent writes next.
        void think(String text);

        /// Calls a tool as pi does: a message of the agent's that calls `tool` with the arguments
        /// `argumentsJson`, a JSON object, and then the tool's result, `output`, each saved in the
        /// conversation.
        void callTool(String tool, String argumentsJson, String output);

        /// Calls a tool that fails with `error`, as [#callTool] calls one that succeeds.
        void callFailingTool(String tool, String argumentsJson, String error);

        /// Calls a tool the client provides for this run, and waits for the client's answer, as
        /// oillamp's extension in pi does.
        ///
        /// @throws InterruptedException when the run is stopped while it waits
        ClientAnswer callClientTool(String tool, String argumentsJson) throws InterruptedException;

        /// Calls several tools the client provides in one message, each with its arguments, in
        /// the order given, and waits for the client's answer to each in turn, as pi does with the
        /// extension's tools, which run one after the other.
        ///
        /// @param argumentsByTool the arguments of each call, as JSON, by the tool's name
        /// @throws InterruptedException when the run is stopped while it waits
        java.util.List<ClientAnswer> callClientTools(java.util.Map<String, String> argumentsByTool) throws InterruptedException;

        /// Sends the file at `path` in the sandbox, such as `/home/agent/workspace/report.pdf`, with
        /// the tool `send_file`, as oillamp's extension in pi does: a message of the agent's that calls
        /// it, and the tool's result. `path` has to be in the agent's home.
        ///
        /// @return the tool's result, which is an error's text when the file cannot be sent
        /// @throws IllegalStateException when the agent does not have the tool in this run
        String sendFile(String path);

        /// Whether the agent has the tool `send_file` in this run.
        boolean canSendFiles();

        /// The pictures pi was given with the run's question, each as its media type.
        java.util.List<String> picturesGiven();

        /// The tools the client provides for this run.
        java.util.List<dev.cli.LampClientTool> clientTools();

        /// The messages of the conversation before this run's question, as the agent is given them.
        java.util.List<dev.cli.LampMessage> priorMessages();

        /// What the client gave the agent to know during this run, besides the question.
        java.util.List<dev.cli.LampContext> context();

        /// The conversation's shared state as it is now, as JSON text; empty when it has none.
        Optional<String> sharedState();

        /// Replaces the conversation's shared state with `json`, as the agent does with its tool
        /// `replace_shared_state`.
        void replaceSharedState(String json);

        /// Calls `spawn_agents`, as oillamp's extension in pi does: a message of the agent's that
        /// calls it, an update of the tool for each of `updates`, and the tool's result, `report`.
        ///
        /// @param updates each the list of subagents an update has in its details, as JSON
        default void spawnAgents(String argumentsJson, java.util.List<String> updates, String report) {
            spawnAgents(argumentsJson, updates, () -> { }, report);
        }

        /// The same, with `beforeTheResult` run after the updates and before the result, as while
        /// the last subagents still work.
        void spawnAgents(String argumentsJson, java.util.List<String> updates, Runnable beforeTheResult, String report);
    }

    /// A client's answer to a call of its tool.
    ///
    /// @param failed the client gave it as the tool's error, or did not answer in time
    record ClientAnswer(String text, boolean failed) {}

    /// Reads a system file such as `/etc/os-release`, `/etc/subuid` or a
    /// `/proc/sys` entry. Empty when it does not exist or cannot be read.
    Optional<String> readSystemFile(Path path);

    /// Lists a host directory such as `/dev/dri`. Empty when it does not exist.
    Tuple<Path> listSystemDirectory(Path path);

    /// Finds an executable on `PATH`.
    Optional<Path> locateExecutable(String name);

    /// One external command, fully described before it runs.
    ///
    /// The command is an argument list passed directly to the program, never a string given to a
    /// shell, so nothing inside a configuration value can become a second command. Every command has
    /// a timeout, so a tool that hangs cannot hang oillamp.
    record Command(Tuple<String> argv,
                   Association<String, String> environment,
                   Optional<Path> workingDirectory,
                   Duration timeout,
                   String label,
                   boolean shielded) {

        public Command {
            if (argv.isEmpty())
                throw new IllegalArgumentException("A command needs at least an executable");
        }

        public static Command of(String... argv) {
            return new Command(Tuple.of(String.class, argv),
                               Association.between(String.class, String.class),
                               Optional.empty(), Duration.ofSeconds(30),
                               argv.length == 0 ? "" : argv[0], false);
        }

        /// The same, for an argv that was assembled rather than typed — a terminal or a viewer.
        public static Command of(Tuple<String> argv) {
            return new Command(argv, Association.between(String.class, String.class),
                               Optional.empty(), Duration.ofSeconds(30),
                               argv.isEmpty() ? "" : argv.first(), false);
        }

        public Command withTimeout(Duration timeout) {
            return new Command(argv, environment, workingDirectory, timeout, label, shielded);
        }

        public Command labelled(String label) {
            return new Command(argv, environment, workingDirectory, timeout, label, shielded);
        }

        public Command withEnvironment(Association<String, String> environment) {
            return new Command(argv, environment, workingDirectory, timeout, label, shielded);
        }

        /// Runs this command so that Ctrl-C in the terminal does not reach it.
        ///
        /// Programs oillamp starts share its process group, so Ctrl-C in the terminal goes to all
        /// of them. Users often press Ctrl-C again while shutdown is running, which would kill the
        /// `podman stop` that is finishing the recording. A shielded command runs in its own
        /// session (`setsid`), out of reach of the terminal's signals.
        public Command shieldedFromSignals() {
            return new Command(argv, environment, workingDirectory, timeout, label, true);
        }

        public String executable() { return argv.first(); }

        /// The command line as a person would type it, for logs and problem evidence.
        public String commandLine() { return String.join(" ", argv); }
    }

    /// How a command ended. Sealed, so no caller can forget that "not found" is a real outcome.
    sealed interface Outcome {
        record Finished(int exitCode, String standardOutput, String standardError, Duration took) implements Outcome {}
        record NotFound(String executable) implements Outcome {}
        record TimedOut(Duration after, String standardOutputSoFar) implements Outcome {}

        default boolean succeeded() {
            return this instanceof Finished finished && finished.exitCode() == 0;
        }

        /// Standard output, or empty text for the outcomes that never produced any.
        default String output() {
            return switch (this) {
                case Finished finished -> finished.standardOutput();
                case NotFound ignored  -> "";
                case TimedOut timedOut -> timedOut.standardOutputSoFar();
            };
        }

        default String errorOutput() {
            return switch (this) {
                case Finished finished -> finished.standardError();
                case NotFound notFound -> notFound.executable() + ": command not found";
                case TimedOut timedOut -> "timed out after " + timedOut.after();
            };
        }

        default int exitCode() {
            return switch (this) {
                case Finished finished -> finished.exitCode();
                case NotFound ignored  -> 127;
                case TimedOut ignored  -> 124;
            };
        }
    }

    /// An API for describing a simulated machine and a [#build()] method create a [SimulatedMachine].
    /// The desktop of a simulated sandbox, as a viewer sees it through the VNC socket: a VNC server
    /// (RFB 3.8, without a password, as wayvnc in a real sandbox) whose whole screen has one
    /// colour. [SimulationBuilder#desktop] puts it into the sandbox.
    ///
    /// A scenario paints it another colour with [#paint], and learns which sizes viewers asked it to
    /// take from [#sizesAsked]. It takes each size asked, as wayvnc does for an unrecorded desktop.
    final class SimulatedDesktop {

        private int width;
        private int height;
        private int rgb;
        private final java.util.List<String> sizesAsked = new java.util.ArrayList<>();
        private final java.util.List<Consumer<Object>> viewers = new java.util.concurrent.CopyOnWriteArrayList<>();

        /// A desktop of `width` by `height` pixels, all of the colour `rgb`, such as `0xff0000` for red.
        public SimulatedDesktop(int width, int height, int rgb) {
            this.width = width;
            this.height = height;
            this.rgb = rgb;
        }

        /// Paints the whole desktop `rgb`, and sends it to each viewer that waits for a change.
        public void paint(int rgb) {
            synchronized (this) {
                this.rgb = rgb;
            }
            changed(this);
        }

        /// The sizes viewers asked the desktop to take, in order, each as `<width>x<height>`.
        public synchronized java.util.List<String> sizesAsked() { return java.util.List.copyOf(sizesAsked); }

        /// The desktop's size now, as `<width>x<height>`.
        public synchronized String size() { return width + "x" + height; }

        /// Its width, height and colour now.
        synchronized int[] now() { return new int[] {width, height, rgb}; }

        /// A viewer asked it to take `width` by `height`.
        void resize(int width, int height) {
            synchronized (this) {
                sizesAsked.add(width + "x" + height);
                this.width = width;
                this.height = height;
            }
        }

        /// Tells each viewer that the desktop changed, and who changed it: a viewer that asked it to
        /// take a size, or the desktop itself.
        void changed(Object by) { viewers.forEach(viewer -> viewer.accept(by)); }

        /// `viewer` is told of each change from now on, and who made it.
        void connected(Consumer<Object> viewer) { viewers.add(viewer); }

        void disconnected(Consumer<Object> viewer) { viewers.remove(viewer); }
    }

    /// Instances of this can create any number of simulated machine instances.
    ///
    /// Start from [#ubuntuWithEverything()] when the host is not what a scenario is
    /// about, and take things away from it when it is.
    final class SimulationBuilder {

        private final SimulatedMachine.Builder builder = new SimulatedMachine.Builder();

        SimulationBuilder() {}

        // ─── the distribution ──────────────────────────────────────────────────────────────

        public SimulationBuilder ubuntu(String versionId) {
            return distribution("ubuntu", "debian", versionId, "Ubuntu " + versionId + " LTS");
        }

        public SimulationBuilder debian(String versionId) {
            return distribution("debian", "", versionId, "Debian GNU/Linux " + versionId);
        }

        public SimulationBuilder fedora(String versionId) {
            return distribution("fedora", "", versionId, "Fedora Linux " + versionId);
        }

        public SimulationBuilder opensuse(String versionId) {
            return distribution("opensuse-leap", "suse opensuse", versionId, "openSUSE Leap " + versionId);
        }

        public SimulationBuilder arch() {
            return distribution("arch", "", "", "Arch Linux");
        }

        public SimulationBuilder distribution(String id, String idLike, String versionId, String prettyName) {
            builder.osRelease(id, idLike, versionId, prettyName);
            return this;
        }

        /// Makes this machine claim not to be Linux, to test that oillamp refuses to run.
        public SimulationBuilder notLinux(String osName) {
            builder.operatingSystemName(osName);
            return this;
        }

        // ─── the user and their directories ────────────────────────────────────────────────

        public SimulationBuilder user(String name, int uid, int gid, Path home) {
            builder.user(name, uid, gid, home);
            return this;
        }

        public SimulationBuilder memberOfGroups(String... groups) {
            builder.groups(Tuple.of(String.class, groups));
            return this;
        }

        /// Where `$XDG_RUNTIME_DIR` points. The short socket paths are under it.
        public SimulationBuilder runtimeDirectory(Path path) {
            builder.runtimeDirectory(path);
            return this;
        }

        /// An address of this machine, with the prefix length of the network it is on, such as
        /// `2001:db8:5:1::7/64`. Each call adds one.
        public SimulationBuilder localAddress(String addressAndPrefix) {
            builder.localAddress(addressAndPrefix);
            return this;
        }

        /// An environment variable set in the user's own environment, where oillamp starts.
        public SimulationBuilder environmentVariable(String name, String value) {
            builder.environmentVariable(name, value);
            return this;
        }

        public SimulationBuilder processors(int count) {
            builder.processors(count);
            return this;
        }

        // ─── the desktop session ───────────────────────────────────────────────────────────

        public SimulationBuilder waylandSession(String desktop) {
            builder.session("wayland-0", "", desktop);
            return this;
        }

        public SimulationBuilder x11Session(String desktop) {
            builder.session("", ":0", desktop);
            return this;
        }

        /// No display at all, as when oillamp is run over a plain SSH login.
        public SimulationBuilder noGraphicalSession() {
            builder.session("", "", "");
            return this;
        }

        // ─── host packages ─────────────────────────────────────────────────────────────────

        public SimulationBuilder withPackages(String... packages) {
            builder.installPackages(Tuple.of(String.class, packages));
            return this;
        }

        /// The repositories offer this package at this version, which is what
        /// `oillamp` learns before it installs anything. Every package is offered unless a
        /// scenario says it is not.
        public SimulationBuilder offering(String pkg, String version) {
            builder.offering(pkg, version);
            return this;
        }

        /// The repositories do not have this package, as Ubuntu 22.04 has no `passt`.
        public SimulationBuilder notOffering(String pkg) {
            builder.notOffering(pkg);
            return this;
        }

        /// A sandbox socket whose file exists but which refuses connections.
        ///
        /// This happened for real: wayvnc could not bind because the previous session's socket
        /// file was still there, so the path existed with nothing listening behind it.
        public SimulationBuilder endpointRefusingConnections(String socketFileName) {
            builder.endpointRefusingConnections(socketFileName);
            return this;
        }

        /// A sandbox whose desktop speaks VNC through its socket, as wayvnc in a real sandbox does,
        /// and shows `desktop`. Without it, the socket takes connections and answers nothing.
        public SimulationBuilder desktop(SimulatedDesktop desktop) {
            builder.desktop(desktop);
            return this;
        }

        /// A window program that cannot be started at all. A viewer failing this way is a warning;
        /// a terminal failing this way ends the session, because it did not start as asked.
        public SimulationBuilder windowRefusing(String executable) {
            builder.windowRefusing(executable);
            return this;
        }

        /// How long the simulated windows stay open before the user "closes" them.
        ///
        /// Closing the shell window does not end a session, so the simulated user then runs
        /// `oillamp stop`, 200 ms later unless [#userStopsTheSessionAfter] says otherwise.
        public SimulationBuilder windowsStayOpenFor(Duration duration) {
            builder.terminalStaysOpen(duration);
            return this;
        }

        /// The simulated sandbox exits on its own, with the entrypoint's failure code 70, this long
        /// after it started, as it does when a critical process such as the compositor dies.
        public SimulationBuilder sandboxDiesAfter(Duration duration) {
            builder.sandboxDiesAfter(duration);
            return this;
        }

        /// How long the simulated user leaves the session running after closing its shell window,
        /// before they end it with `oillamp stop`.
        public SimulationBuilder userStopsTheSessionAfter(Duration duration) {
            builder.stopsAfterClosingTheShell(duration);
            return this;
        }

        /// The terminal window opens but its shell never connects to the sandbox, for example
        /// because the terminal rejected its arguments. oillamp reports `OIL-TERM-002`.
        public SimulationBuilder terminalThatNeverConnects() {
            builder.terminalNeverConnects();
            return this;
        }

        /// How long the application that started an embedded session keeps it, once its sandbox
        /// runs, before it closes oillamp's standard input.
        public SimulationBuilder applicationLeavesAfter(Duration duration) {
            builder.applicationLeavesAfter(duration);
            return this;
        }

        /// A `podman build` that takes `duration`, as building the sandbox image does on a real
        /// machine, unless it is stopped first.
        public SimulationBuilder imageBuildTakes(Duration duration) {
            builder.imageBuildTakes(duration);
            return this;
        }

        /// A `podman image rm` that takes `duration`, as removing a large image can, in a podman that
        /// keeps its images, see [#podmanKeepsImages].
        public SimulationBuilder imageRemovalTakes(Duration duration) {
            builder.imageRemovalTakes(duration);
            return this;
        }

        /// A podman that keeps the images it builds, so that a scenario can tell which are on the
        /// disk: a later start finds its image, and `podman images` and `podman image rm` work.
        /// Without this, no image is ever found, so every start builds one.
        public SimulationBuilder podmanKeepsImages() {
            builder.podmanKeepsImages();
            return this;
        }

        /// An image that is already in podman, in a podman that keeps them, see [#podmanKeepsImages].
        public SimulationBuilder podmanHasImage(String name, Instant builtAt) {
            builder.podmanHasImage(name, builtAt);
            return this;
        }

        /// The user removed an image from podman.
        public SimulationBuilder podmanNoLongerHasImage(String name) {
            builder.podmanNoLongerHasImage(name);
            return this;
        }

        /// A real stream as the simulated machine's standard input, for a scenario in which a real
        /// application holds it, as `dev.lamp.Lamp` does.
        public SimulationBuilder standardInput(InputStream input) {
            builder.standardInput(input);
            return this;
        }

        /// A real stream as the simulated machine's standard output, for a scenario in which an
        /// editor reads what `oillamp acp` writes. Without one, what is written there is lost.
        public SimulationBuilder standardOutput(OutputStream output) {
            builder.standardOutput(output);
            return this;
        }

        /// A command, identified by the start of its command line, that always fails with the given
        /// exit code and error output. For example `podman stop` dying with exit 130 and no
        /// output, as it did when a second Ctrl-C reached it.
        public SimulationBuilder commandFailing(String commandPrefix, int exitCode, String stderr) {
            builder.commandFailing(commandPrefix, exitCode, stderr);
            return this;
        }

        /// A command, identified by the start of its command line, that has not answered when
        /// `after` is over, as podman on a machine too busy to run it. The scenario does not wait.
        public SimulationBuilder commandTimingOut(String commandPrefix, Duration after) {
            builder.commandTimingOut(commandPrefix, after);
            return this;
        }

        /// A command that a scenario made fail, time out or succeed is answered as usual again.
        public SimulationBuilder answeringNormally(String commandPrefix) {
            builder.answeringNormally(commandPrefix);
            return this;
        }

        /// A command that succeeds with the given output. For example `podman container exists`, which the simulation otherwise answers with "no" for commands it does not model.
        public SimulationBuilder commandSucceeding(String commandPrefix, String stdout) {
            builder.scriptCommand(commandPrefix,
                    new Outcome.Finished(0, stdout, "", Duration.ofMillis(1)));
            return this;
        }

        /// The user's own git identity, as `git config --global` reports it. Without this the
        /// machine has no git at all.
        public SimulationBuilder gitIdentity(String name, String email) {
            builder.executables(Tuple.of(String.class, "git"));
            builder.scriptCommand("git config --global --includes --get user.name",
                    new Outcome.Finished(0, name + "\n", "", Duration.ofMillis(1)));
            builder.scriptCommand("git config --global --includes --get user.email",
                    new Outcome.Finished(0, email + "\n", "", Duration.ofMillis(1)));
            return this;
        }

        public SimulationBuilder withoutPackages(String... packages) {
            builder.removePackages(Tuple.of(String.class, packages));
            return this;
        }

        // ─── podman ────────────────────────────────────────────────────────────────────────

        public SimulationBuilder podman(String version, String ociRuntime) {
            builder.podman(version, ociRuntime, true);
            return this;
        }

        /// podman present but not rootless, which oillamp refuses.
        public SimulationBuilder rootfulPodman(String version) {
            builder.podman(version, "runc", false);
            return this;
        }

        /// The storage driver `podman info` reports: `overlay`, unless this says otherwise.
        public SimulationBuilder podmanStorageDriver(String driver) {
            builder.storageDriver(driver);
            return this;
        }

        public SimulationBuilder withoutPodman() {
            builder.noPodman();
            return this;
        }

        /// podman's own package contains `catatonit`, as on Red Hat Enterprise Linux and Rocky Linux.
        public SimulationBuilder podmanBringsCatatonit() {
            builder.podmanBringsCatatonit();
            return this;
        }

        /// User namespaces blocked by AppArmor, as can happen on Ubuntu 23.10 and newer.
        public SimulationBuilder userNamespacesBlockedByAppArmor() {
            builder.usernsFails(true);
            return this;
        }

        public SimulationBuilder userNamespacesBroken() {
            builder.usernsFails(false);
            return this;
        }

        // ─── subordinate ids ───────────────────────────────────────────────────────────────

        public SimulationBuilder subordinateIds(int start, int count) {
            builder.subIds(start, count);
            return this;
        }

        public SimulationBuilder withoutSubordinateIds() {
            builder.noSubIds();
            return this;
        }

        /// Ranges belonging to other users, which a new allocation has to step around.
        public SimulationBuilder subordinateIdsTakenBy(String otherUser, int start, int count) {
            builder.foreignSubIds(otherUser, start, count);
            return this;
        }

        // ─── tools on PATH ─────────────────────────────────────────────────────────────────

        public SimulationBuilder terminals(String... executables) {
            builder.executables(Tuple.of(String.class, executables));
            return this;
        }

        public SimulationBuilder withoutTerminals() {
            builder.clearTerminals();
            return this;
        }

        public SimulationBuilder withoutVncViewer() {
            builder.removeExecutable("vncviewer");
            return this;
        }

        // ─── sudo ──────────────────────────────────────────────────────────────────────────

        public SimulationBuilder passwordlessSudo() { builder.sudo(SimulatedMachine.Sudo.PASSWORDLESS); return this; }
        public SimulationBuilder sudoNeedsPassword() { builder.sudo(SimulatedMachine.Sudo.NEEDS_PASSWORD); return this; }
        public SimulationBuilder withoutSudo()       { builder.sudo(SimulatedMachine.Sudo.UNAVAILABLE); return this; }

        /// pkexec, which asks for a password in a window of the desktop session.
        public SimulationBuilder withPkexec()    { builder.executables(Tuple.of(String.class, "pkexec")); return this; }
        public SimulationBuilder withoutPkexec() { builder.removeExecutable("pkexec"); return this; }

        /// Whether a person is at a terminal. Decides whether sudo may ask for a password and whether output is coloured.
        public SimulationBuilder interactive(boolean interactive) {
            builder.interactive(interactive);
            return this;
        }

        // ─── graphics ──────────────────────────────────────────────────────────────────────

        public SimulationBuilder renderNode(String path, String group, String driver) {
            builder.renderNode(path, group, driver);
            return this;
        }

        public SimulationBuilder withoutRenderNodes() {
            builder.clearRenderNodes();
            return this;
        }

        // ─── determinism ───────────────────────────────────────────────────────────────────

        public SimulationBuilder clockAt(Instant instant) {
            builder.clock(instant);
            return this;
        }

        /// Lets the clock move. By default the simulated clock stands still, so session ids and
        /// retention decisions are the same on every run. Scenarios about timeouts need it to move.
        public SimulationBuilder clockRuns() {
            builder.clockRuns();
            return this;
        }

        /// An agent in the sandbox: pi, answering prompts the way `agent` does. Without one, the
        /// sandbox has no pi, and waking the agent fails as it would then.
        public SimulationBuilder agent(SimulatedAgent agent) {
            builder.agent((prompt, pi) -> agent.work(prompt));
            return this;
        }

        /// An agent in the sandbox that reports its tool calls and thinking to pi while it works,
        /// as a real one's pi does, rather than only when it is done.
        public SimulationBuilder agentAtWork(SimulatedAgentAtWork agent) {
            builder.agent(agent);
            return this;
        }

        /// The only models the agent's pi can be switched to, as the service names them, such as
        /// a service would list them. Without this, pi takes any model it is given.
        public SimulationBuilder modelsOffered(String... models) {
            builder.modelsOffered(Tuple.of(String.class, models));
            return this;
        }

        /// Lets the clock move `times` as fast as a real one, so that a scenario can wait for a
        /// minute to pass in a second. Only what oillamp measures with its clock is sped up, such as
        /// how long a run has taken; waiting itself takes real time.
        public SimulationBuilder clockRunsFaster(long times) {
            builder.clockRunsFaster(times);
            return this;
        }

        /// The time zone the machine's clock shows, such as `Europe/Berlin`. UTC unless set.
        public SimulationBuilder timeZone(String zone) {
            builder.zone(ZoneId.of(zone));
            return this;
        }

        /// Fixes the generated `agentId`, so paths and names are predictable in a scenario.
        public SimulationBuilder generatedAgentId(String agentId) {
            builder.randomToken(agentId);
            return this;
        }

        /// Lets these programs really run instead of being simulated. Needed when a scenario depends
        /// on what a command creates, such as the key files `ssh-keygen` writes.
        public SimulationBuilder reallyRuns(String... executables) {
            builder.passThrough(Tuple.of(String.class, executables));
            return this;
        }

        /// Overrides what one command does, for the rare scenario that is about a command failing.
        public SimulationBuilder command(String commandLinePrefix, Outcome outcome) {
            builder.scriptCommand(commandLinePrefix, outcome);
            return this;
        }

        /// The filesystem type the lamp is on, for example `nfs`, which oillamp refuses.
        public SimulationBuilder lampFilesystemType(String type) {
            builder.filesystemType(type);
            return this;
        }

        /// An Ubuntu 24.04 desktop with everything oillamp needs. Most scenarios start from this.
        public SimulationBuilder ubuntuWithEverything() {
            return ubuntu("24.04")
                    .waylandSession("GNOME")
                    .withPackages("podman", "crun", "slirp4netns", "passt", "uidmap", "catatonit", "socat",
                                  "openssh-client", "tigervnc-viewer")
                    .podman("5.4.2", "crun")
                    .subordinateIds(100_000, 65_536)
                    .terminals("ptyxis")
                    .passwordlessSudo()
                    .withPkexec()
                    .interactive(true);
        }

        public Machine build() { return builder.build(); }
    }
}
