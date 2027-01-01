package dev.oillamp;

import java.io.EOFException;
import java.util.function.Consumer;
import java.nio.charset.StandardCharsets;
import java.nio.channels.Channels;
import java.io.DataOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import sprouts.Association;
import sprouts.Tuple;

/// A [Machine] described by a test, such as "Ubuntu without podman", "Fedora" or "no display".
/// Tests build one with [Machine#simulated()].
///
/// It answers with realistic command output (real `/etc/os-release` text, real
/// `podman info` JSON, real `dpkg-query` lines), so oillamp's real parsers are tested.
/// It also imitates the container well enough for a whole session to run: see
/// [#startSimulatedSandbox].
final class SimulatedMachine implements Machine {

    /// How `sudo` behaves on the simulated machine.
    enum Sudo { PASSWORDLESS, NEEDS_PASSWORD, UNAVAILABLE }

    private final String operatingSystemName;
    private final Map<String, String> systemFiles;
    private final Map<String, String> environment;
    private final Tuple<String> localAddresses;
    private final Map<String, Outcome> scriptedCommands;
    // What the repositories offer: explicit versions, and the packages they do not have at all.
    private final Map<String, String> offeredVersions;
    private final Set<String> notOffered;
    private final String defaultPodmanOffer;
    private final Map<String, Path> executables;
    private final Map<String, List<Path>> systemDirectories;
    private final Instant clock;
    private final boolean clockRuns;
    /// How many simulated seconds pass in one real second, when the clock runs.
    private final long clockSpeed;
    private final ZoneId zone;
    /// Wall-clock reference for a running clock, taken once so that `now()` stays monotonic.
    private final Instant built = Instant.now();
    private final String randomToken;
    private final boolean interactive;
    private final Set<String> passThrough;
    private final Set<String> deadEndpoints;
    private final Optional<Machine.SimulatedDesktop> desktop;
    private final Set<String> refusedWindows;
    private final Duration terminalStaysOpen;
    private final boolean terminalConnects;
    private final Duration stopsAfterClosingTheShell;
    private final Optional<Duration> sandboxDiesAfter;
    private final Duration applicationLeavesAfter;
    /// Counted down once the simulated sandbox runs, from when the application's time counts.
    private final CountDownLatch sandboxRan = new CountDownLatch(1);
    private final Optional<Duration> imageBuildTakes;
    private final Duration imageRemovalTakes;
    private final Optional<InputStream> standardInput;
    private final OutputStream standardOutput;
    private final RealMachine realMachine = new RealMachine();
    private final Optional<SimulatedAgentAtWork> agent;
    private final Optional<Tuple<String>> modelsOffered;

    /// The sockets the simulated container is listening on, and whether it is still up.
    ///
    /// These are real sockets, not files, so that session scenarios really test [Relay],
    /// which binds sockets and copies bytes and has no pure part that could be tested otherwise.
    private final Map<String, ServerSocketChannel> listening = new ConcurrentHashMap<>();
    private volatile boolean containerRunning;
    /// The containers running on the simulated machine, by name, with their labels, as `podman ps`
    /// lists them. Shared with every other machine of the same simulation; see [Builder].
    private final Map<String, Map<String, String>> containers;
    /// The images of the simulated podman, if the scenario asked for one that keeps them.
    /// Shared like the containers.
    private final Optional<Images> images;
    /// The exit code of a simulated container that exited on its own and has not been removed.
    private volatile Optional<Integer> containerExitedWith = Optional.empty();

    private SimulatedMachine(Builder builder) {
        this.passThrough = Set.copyOf(builder.passThrough);
        this.deadEndpoints = Set.copyOf(builder.deadEndpoints);
        this.desktop = builder.desktop;
        this.refusedWindows = Set.copyOf(builder.refusedWindows);
        this.terminalStaysOpen = builder.terminalStaysOpen;
        this.terminalConnects = builder.terminalConnects;
        this.stopsAfterClosingTheShell = builder.stopsAfterClosingTheShell;
        this.sandboxDiesAfter = builder.sandboxDiesAfter;
        this.applicationLeavesAfter = builder.applicationLeavesAfter;
        this.imageBuildTakes = builder.imageBuildTakes;
        this.imageRemovalTakes = builder.imageRemovalTakes;
        this.standardInput = builder.standardInput;
        this.standardOutput = builder.standardOutput;
        this.operatingSystemName = builder.operatingSystemName;
        this.systemFiles = Map.copyOf(builder.systemFiles);
        this.environment = Map.copyOf(builder.environment);
        this.localAddresses = Tuple.of(String.class, builder.localAddresses);
        this.scriptedCommands = new LinkedHashMap<>(builder.scriptedCommands);
        this.offeredVersions = Map.copyOf(builder.offeredVersions);
        this.notOffered = Set.copyOf(builder.notOffered);
        this.defaultPodmanOffer = builder.podmanVersion.orElse("5.4.2");
        this.executables = Map.copyOf(builder.executables);
        this.systemDirectories = Map.copyOf(builder.systemDirectories);
        this.clock = builder.clock;
        this.clockRuns = builder.clockRuns;
        this.clockSpeed = builder.clockSpeed;
        this.zone = builder.zone;
        this.randomToken = builder.randomToken;
        this.interactive = builder.interactive;
        this.agent = builder.agent;
        this.modelsOffered = builder.modelsOffered;
        this.containers = builder.containers;
        this.images = builder.images;
    }

    /// A clock that stands still, unless a scenario asked for one that moves.
    ///
    /// Standing still is what makes session ids, file names and retention decisions repeatable.
    /// But a supervisor is the one part of oillamp whose job includes waiting, and a timeout that
    /// can never be reached cannot be tested at all, so a scenario about waiting can ask for time
    /// to pass, and only those scenarios pay for it.
    @Override public ZoneId zone() { return zone; }

    @Override public Instant now() {
        return clockRuns ? clock.plus(Duration.between(built, Instant.now()).multipliedBy(clockSpeed)) : clock;
    }

    @Override public String operatingSystemName() { return operatingSystemName; }

    @Override public Optional<String> environmentVariable(String name) {
        return Optional.ofNullable(environment.get(name)).filter(value -> !value.isEmpty());
    }

    @Override public Tuple<String> localAddresses() { return localAddresses; }

    @Override public String randomToken(int length) {
        String value = randomToken;
        while (value.length() < length) value += value;
        return value.substring(0, length);
    }

    @Override public boolean isInteractive() { return interactive; }

    @Override public OutputStream standardOutput() { return standardOutput; }

    /// A standard input that stays open for a while and then closes, the way an application that
    /// started an embedded session closes it when it is done. The time counts from when this
    /// machine's sandbox first ran: oillamp reads it from the start of the session, and an
    /// application that went away while the sandbox started would end that start. Where no
    /// sandbox runs within a minute, as when the session never gets that far, it closes then.
    @Override public InputStream standardInput() {
        if (standardInput.isPresent()) return standardInput.get();
        return new InputStream() {
            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                return read();
            }

            @Override public int read() throws IOException {
                try {
                    sandboxRan.await(1, TimeUnit.MINUTES);
                    Thread.sleep(applicationLeavesAfter);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("interrupted");
                }
                return -1;
            }
        };
    }

    @Override public Outcome run(Command command) {
        if (passThrough.contains(command.executable())) return realMachine.run(command);
        String commandLine = command.commandLine();
        // A scenario that scripts a command outranks the built-in simulation of it. Without this
        // the behaviours modelled below could not be made to fail, and a scenario that cannot
        // fail is not evidence of anything.
        for (Map.Entry<String, Outcome> scripted : scriptedCommands.entrySet())
            if (commandLine.startsWith(scripted.getKey())) return scripted.getValue();
        Optional<Outcome> offer = simulatedOffer(command);
        if (offer.isPresent()) return offer.get();
        if (commandLine.startsWith("podman run ")) return startSimulatedSandbox(command);
        if (images.isPresent()) {
            Optional<Outcome> answer = simulatedImages(command, images.get());
            if (answer.isPresent()) return answer.get();
        }
        if (commandLine.startsWith("podman build ") && imageBuildTakes.isPresent()) return takesAWhile(imageBuildTakes.get());
        if (commandLine.startsWith("podman stop ") || commandLine.startsWith("podman rm ")) {
            command.argv().forEach(containers::remove);
            return stopSimulatedSandbox();
        }
        if (commandLine.startsWith("podman ps")) return listSimulatedSandboxes(command);
        if (commandLine.startsWith("podman container inspect")) return inspectSimulatedSandbox(command);
        if (commandLine.startsWith("podman wait ")) return awaitSimulatedSandbox(command);
        // Absence is a non-zero exit. The simulated container exists from `podman run` until
        // `podman stop` or `podman rm`, so a scenario can tell whether one was left behind.
        if (commandLine.startsWith("podman container exists"))
            return new Outcome.Finished(containerRunning || containerExitedWith.isPresent() ? 0 : 1,
                    "", "", Duration.ofMillis(5));
        if (commandLine.startsWith("podman unshare rm ")) return simulatedUnshareRemove(command);
        if (commandLine.contains("UNIX-CONNECT:")) return simulatedConnect(command);
        if (!executables.containsKey(command.executable()))
            return new Outcome.NotFound(command.executable());
        return new Outcome.Finished(0, "", "", Duration.ofMillis(1));
    }

    /// Imitates the package manager's answer to which packages the repositories offer, in its own
    /// format, so that oillamp's real parser reads it. Unless a scenario says otherwise, every
    /// package is offered, podman at the version of the simulated podman.
    private Optional<Outcome> simulatedOffer(Command command) {
        for (PackageManager manager : PackageManager.values()) {
            Tuple<String> prefix = manager.offered(Tuple.of(String.class));
            if (command.argv().size() < prefix.size()) continue;
            boolean matches = true;
            for (int i = 0; i < prefix.size(); i++)
                if (!command.argv().get(i).equals(prefix.get(i))) matches = false;
            if (!matches) continue;
            StringBuilder out = new StringBuilder();
            for (int at = prefix.size(); at < command.argv().size(); at++) {
                String pkg = command.argv().get(at);
                Optional<String> version = notOffered.contains(pkg) ? Optional.empty()
                        : Optional.of(offeredVersions.getOrDefault(pkg,
                                pkg.equals("podman") ? defaultPodmanOffer : "1.0-1"));
                switch (manager) {
                    case APT -> out.append(pkg).append(":\n  Installed: (none)\n  Candidate: ")
                            .append(version.orElse("(none)")).append("\n  Version table:\n");
                    case DNF -> version.ifPresent(v -> out.append(pkg).append(' ').append(v).append("\n\n"));
                    case ZYPPER, PACMAN -> version.ifPresent(v -> out.append("Name           : ").append(pkg)
                            .append("\nVersion        : ").append(v).append("\n\n"));
                }
            }
            return Optional.of(new Outcome.Finished(0, out.toString(), "", Duration.ofMillis(5)));
        }
        return Optional.empty();
    }

    /// Imitates what the container's entrypoint does on `podman run`: binds the VNC and SSH
    /// sockets and writes `ready.json` for the session.
    ///
    /// The socket directory is taken from the `--volume` argument oillamp actually passed,
    /// so if oillamp forgot the mount, the simulation fails as the real container would.
    ///
    /// It does not simulate the desktop, the VNC server or the recording. The spike tests check
    /// those against the real tools.
    private Outcome startSimulatedSandbox(Command command) {
        Optional<Path> infraMount = mountedHostPath(command, "/oillamp/sockets/infra");
        Optional<Path> agentMount = mountedHostPath(command, "/oillamp/sockets/agent");
        if (infraMount.isEmpty() || agentMount.isEmpty())
            return new Outcome.Finished(125, "",
                    "Error: the sandbox has nowhere to report readiness — no --volume was mounted "
                  + "at /oillamp/sockets/infra and /oillamp/sockets/agent\n", Duration.ofMillis(30));
        // Same reasoning as the sockets mount: the session id comes from the runtime.env the host
        // actually wrote, so a host that stops writing it fails here exactly as the real
        // entrypoint does: it refuses to start without OILLAMP_SESSION.
        Optional<String> session = simulatedSessionId(command);
        if (session.isEmpty())
            return new Outcome.Finished(70, "",
                    "[entrypoint] runtime.env is missing OILLAMP_SESSION\n", Duration.ofMillis(30));
        try {
            Path infra = infraMount.get();
            Files.createDirectories(infra);
            Files.createDirectories(agentMount.get());
            // Bound through the short runtime-directory path, not through the lamp, because lamp
            // paths are often longer than the 107-byte limit on socket paths. A broken symlink
            // therefore fails here as it would on a real machine.
            Path shortSockets = shortSocketsDirectory(command)
                    .orElseGet(() -> infra.resolveSibling("."));
            // The sockets before the readiness file, in that order, because that is the promise
            // ready.json makes: both servers are already accepting connections.
            bind(shortSockets.resolve("infra").resolve("vnc.sock"));
            bind(shortSockets.resolve("agent").resolve("ssh.sock"));
            Files.writeString(infra.resolve("ready.json"),
                    "{\"renderer\":\"pixman\",\"gpu_fallback\":false,\"simulated\":true,"
                  + "\"session\":\"" + session.get() + "\"}\n");
        } catch (IOException e) {
            return new Outcome.Finished(125, "", "Error: " + e.getMessage() + "\n", Duration.ofMillis(30));
        }
        containerRunning = true;
        containerExitedWith = Optional.empty();
        sandboxRan.countDown();
        Optional<String> name = argumentAfter(command, "--name");
        name.ifPresent(it -> {
            containers.put(it, labels(command));
            images.ifPresent(kept -> kept.ofContainer().put(it, command.argv().last()));
        });
        sandboxDiesAfter.ifPresent(delay -> Thread.ofVirtual().name("simulated-sandbox-death").start(() -> {
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                return;
            }
            if (!containerRunning) return;
            name.ifPresent(containers::remove);
            closeListeningSockets();
            containerExitedWith = Optional.of(70);
            containerRunning = false;
        }));
        return new Outcome.Finished(0, "simulated-container-id\n", "", Duration.ofMillis(120));
    }

    /// A `podman build` that takes `duration`, unless the thread that waits for it is interrupted
    /// first. Then, as [RealMachine] does, the build is stopped, and it did not finish.
    private static Outcome takesAWhile(Duration duration) {
        Instant started = Instant.now();
        try {
            Thread.sleep(duration);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return new Outcome.TimedOut(Duration.between(started, Instant.now()), "");
        }
        return new Outcome.Finished(0, "", "", duration);
    }

    /// The value after `option` on the command line, such as the name after `--name`.
    private static Optional<String> argumentAfter(Command command, String option) {
        Tuple<String> argv = command.argv();
        for (int i = 0; i < argv.size() - 1; i++)
            if (argv.get(i).equals(option)) return Optional.of(argv.get(i + 1));
        return Optional.empty();
    }

    /// The images a simulated podman keeps.
    ///
    /// @param built       each image by name, and when it was built
    /// @param ofContainer the image each container was started from, by the container's name
    private record Images(Map<String, Instant> built, Map<String, String> ofContainer) {}

    /// Imitates the podman commands about images, for a simulated podman that keeps the images it
    /// builds, with podman's own exit codes and JSON. Empty for any other command.
    private Optional<Outcome> simulatedImages(Command command, Images images) {
        Tuple<String> argv = command.argv();
        String line = command.commandLine();
        String last = argv.last();
        if (line.startsWith("podman build ")) {
            Outcome built = takesAWhile(imageBuildTakes.orElse(Duration.ZERO));
            if (built.succeeded())
                argumentAfter(command, "--tag").ifPresent(tag -> images.built().put(tag, now()));
            return Optional.of(built);
        }
        if (line.startsWith("podman image exists "))
            return Optional.of(new Outcome.Finished(images.built().containsKey(last) ? 0 : 1, "", "", Duration.ofMillis(5)));
        if (line.startsWith("podman image inspect ") && images.built().containsKey(last))
            return Optional.of(new Outcome.Finished(0, "[{\"Created\": \"" + images.built().get(last) + "\"}]", "", Duration.ofMillis(5)));
        if (line.startsWith("podman images ")) {
            var listing = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
            new TreeMap<>(images.built()).forEach((name, built) -> {
                if (!name.startsWith(last + ":")) return;
                var image = listing.addObject().put("Created", built.getEpochSecond());
                image.putArray("Names").add(name);
            });
            return Optional.of(new Outcome.Finished(0, listing + "\n", "", Duration.ofMillis(20)));
        }
        if (line.startsWith("podman image rm ")) {
            if (!images.built().containsKey(last))
                return Optional.of(new Outcome.Finished(1, "", "Error: " + last + ": image not known\n", Duration.ofMillis(5)));
            // Forced, podman would remove the container along with its image.
            boolean forced = argv.contains("--force") || argv.contains("-f");
            if (!forced && containers.keySet().stream().anyMatch(name -> last.equals(images.ofContainer().get(name))))
                return Optional.of(new Outcome.Finished(2, "", "Error: image used by a container: image is in use by a container\n", Duration.ofMillis(5)));
            Outcome removed = takesAWhile(imageRemovalTakes);
            if (!removed.succeeded()) return Optional.of(removed);
            images.built().remove(last);
            return Optional.of(new Outcome.Finished(0, "Untagged: " + last + "\n", "", Duration.ofMillis(20)));
        }
        return Optional.empty();
    }

    /// The labels `podman run` gives the container: each `--label key=value`.
    private static Map<String, String> labels(Command command) {
        Map<String, String> labels = new TreeMap<>();
        Tuple<String> argv = command.argv();
        for (int i = 0; i < argv.size() - 1; i++) {
            if (!argv.get(i).equals("--label")) continue;
            String label = argv.get(i + 1);
            int equals = label.indexOf('=');
            if (equals > 0) labels.put(label.substring(0, equals), label.substring(equals + 1));
        }
        return Map.copyOf(labels);
    }

    /// `podman ps --filter label=<key> --format json`: the running containers that have the label,
    /// as podman 5 writes them, with their names as a list.
    private Outcome listSimulatedSandboxes(Command command) {
        Optional<String> wanted = argumentAfter(command, "--filter")
                .filter(it -> it.startsWith("label=")).map(it -> it.substring("label=".length()));
        com.fasterxml.jackson.databind.node.ArrayNode listing = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
        new TreeMap<>(containers).forEach((name, labels) -> {
            if (wanted.isPresent() && !labels.containsKey(wanted.get())) return;
            var container = listing.addObject();
            container.putArray("Names").add(name);
            container.put("State", "running");
            var labelled = container.putObject("Labels");
            labels.forEach(labelled::put);
        });
        return new Outcome.Finished(0, listing.toString() + "\n", "", Duration.ofMillis(20));
    }

    /// `$XDG_RUNTIME_DIR/oillamp/<agentId>/sockets`: the short path the host connects on.
    ///
    /// Taken from the container's own name rather than from a field, so that a simulation can
    /// never bind somewhere the host would not look: if oillamp stopped passing `--name`,
    /// this would stop finding it, exactly as the host would.
    private Optional<Path> shortSocketsDirectory(Command command) {
        Tuple<String> argv = command.argv();
        for (int i = 0; i < argv.size() - 1; i++) {
            if (!argv.get(i).equals("--name")) continue;
            String agentId = argv.get(i + 1).replaceFirst("^oillamp-", "");
            return Optional.ofNullable(environment.get("XDG_RUNTIME_DIR"))
                    .map(runtime -> Path.of(runtime, "oillamp", agentId, "sockets"));
        }
        return Optional.empty();
    }

    /// Starts listening where the container's server would.
    ///
    /// A socket named by [SimulationBuilder#endpointRefusingConnections] is created as an
    /// ordinary file instead, and nothing binds it, which is precisely the failure that got this
    /// simulation written: wayvnc could not take a path the previous session had left behind, so
    /// the file was there and no server was.
    private void bind(Path socket) throws IOException {
        Path fileName = socket.getFileName();
        String name = fileName == null ? "" : fileName.toString();
        Files.deleteIfExists(socket);
        if (deadEndpoints.contains(name)) {
            Files.writeString(socket, "");
            return;
        }
        ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(socket));
        listening.put(socket.toString(), server);
        Optional<Machine.SimulatedDesktop> shown = name.equals("vnc.sock") ? desktop : Optional.empty();
        Thread.ofVirtual().name("simulated-sandbox-" + name).start(() -> {
            if (shown.isPresent()) serveDesktop(server, shown.get());
            else accept(server);
        });
    }


    /// Serves viewers of `desktop` on `server` until it closes, as wayvnc does in a real sandbox:
    /// RFB 3.8 without a password. It sends pixels only in the format the AG-UI server's viewer asks
    /// for: 32 bits, blue in the first byte, red in the third. It knows the client messages of RFC
    /// 6143, and the SetDesktopSize request of its ExtendedDesktopSize extension.
    private static void serveDesktop(ServerSocketChannel server, Machine.SimulatedDesktop desktop) {
        while (server.isOpen()) {
            try {
                SocketChannel channel = server.accept();
                Thread.ofVirtual().name("simulated-desktop-viewer").start(() -> new DesktopViewer(channel, desktop).run());
            } catch (IOException closed) {
                return;
            }
        }
    }

    /// One viewer's connection.
    private static final class DesktopViewer {
        private final Machine.SimulatedDesktop desktop;
        private final SocketChannel channel;
        private final DataInputStream in;
        private final DataOutputStream out;
        /// The viewer asked for an update, and gets one with the next change.
        private boolean waiting;
        /// The desktop changed while the viewer did not wait; it gets the change with its next request.
        private boolean missed;
        /// The change missed was a size this viewer asked for.
        private boolean missedItsSize;
        /// Tells this viewer of a change of the desktop, and who made it.
        private final Consumer<Object> told = by -> changed(by == this);

        DesktopViewer(SocketChannel channel, Machine.SimulatedDesktop desktop) {
            this.channel = channel;
            this.desktop = desktop;
            this.in = new DataInputStream(Channels.newInputStream(channel));
            this.out = new DataOutputStream(Channels.newOutputStream(channel));
        }

        void run() {
            try (channel) {
                greet();
                desktop.connected(told);
                while (true) read(in.readUnsignedByte());
            } catch (EOFException | java.nio.channels.ClosedChannelException gone) {
                // The viewer went away, which is how a viewer ends.
            } catch (IOException gone) {
                // The same, with the connection reset.
            } finally {
                desktop.disconnected(told);
            }
        }

        private void greet() throws IOException {
            out.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
            in.readNBytes(12);
            out.write(new byte[] {1, 1});                // one security type: none
            in.readUnsignedByte();
            out.writeInt(0);                             // security passed
            in.readUnsignedByte();                       // shared or not: a simulated desktop shares
            byte[] name = "simulated sandbox".getBytes(StandardCharsets.UTF_8);
            int[] now = desktop.now();
            out.writeShort(now[0]);
            out.writeShort(now[1]);
            out.write(new byte[] {32, 24, 0, 1, 0, (byte) 255, 0, (byte) 255, 0, (byte) 255, 16, 8, 0, 0, 0, 0});
            out.writeInt(name.length);
            out.write(name);
            out.flush();
        }

        private void read(int type) throws IOException {
            switch (type) {
                case 0 -> in.skipNBytes(19);                                   // SetPixelFormat
                case 2 -> { in.skipNBytes(1); in.skipNBytes(4L * in.readUnsignedShort()); }   // SetEncodings
                case 3 -> {                                                    // FramebufferUpdateRequest
                    boolean incremental = in.readUnsignedByte() != 0;
                    in.skipNBytes(8);
                    boolean now, asked;
                    synchronized (this) {
                        waiting = true;
                        now = !incremental || missed;
                        asked = missedItsSize;
                        missed = false;
                        missedItsSize = false;
                    }
                    if (now) changed(asked);
                }
                case 4 -> in.skipNBytes(7);                                    // KeyEvent
                case 5 -> in.skipNBytes(5);                                    // PointerEvent
                case 6 -> { in.skipNBytes(3); in.skipNBytes(Integer.toUnsignedLong(in.readInt())); }   // ClientCutText
                case 251 -> {                                                  // SetDesktopSize
                    in.skipNBytes(1);
                    int w = in.readUnsignedShort(), h = in.readUnsignedShort();
                    int screens = in.readUnsignedByte();
                    in.skipNBytes(1 + 16L * screens);
                    desktop.resize(w, h);
                    desktop.changed(this);
                }
                default -> throw new IOException("a message no viewer sends: " + type);
            }
        }

        /// Sends the whole desktop if the viewer waits for it, with its new size first if it
        /// changed. `asked` says whether this viewer asked for that size.
        synchronized void changed(boolean asked) {
            if (!waiting) {
                missed = true;
                missedItsSize |= asked;
                return;
            }
            waiting = false;
            int[] now = desktop.now();
            int w = now[0], h = now[1], colour = now[2];
            try {
                out.writeByte(0);
                out.writeByte(0);
                out.writeShort(2);
                // The size, as ExtendedDesktopSize says it: who changed it, and that it went well.
                out.writeShort(asked ? 1 : 0);
                out.writeShort(0);
                out.writeShort(w);
                out.writeShort(h);
                out.writeInt(-308);
                out.write(new byte[] {1, 0, 0, 0});
                out.writeInt(1);
                out.writeShort(0);
                out.writeShort(0);
                out.writeShort(w);
                out.writeShort(h);
                out.writeInt(0);
                // The pixels, raw.
                out.writeShort(0);
                out.writeShort(0);
                out.writeShort(w);
                out.writeShort(h);
                out.writeInt(0);
                byte[] row = new byte[w * 4];
                for (int x = 0; x < w; x++) {
                    row[4 * x] = (byte) colour;
                    row[4 * x + 1] = (byte) (colour >> 8);
                    row[4 * x + 2] = (byte) (colour >> 16);
                }
                for (int y = 0; y < h; y++) out.write(row);
                out.flush();
            } catch (IOException gone) {
                // The viewer went away; its reading thread ends the connection.
            }
        }
    }

    /// A simulated server: it answers, reads whatever is sent, and goes away when the client does.
    private static void accept(ServerSocketChannel server) {
        while (server.isOpen()) {
            try {
                SocketChannel client = server.accept();
                Thread.ofVirtual().start(() -> {
                    try (client) {
                        ByteBuffer buffer = ByteBuffer.allocate(4096);
                        while (client.read(buffer) >= 0) buffer.clear();
                    } catch (IOException closed) {
                        // The other end went away, which is the normal end of a connection.
                    }
                });
            } catch (IOException closed) {
                return;
            }
        }
    }

    /// `podman stop` and `podman rm`: the container and its sockets are gone.
    private Outcome stopSimulatedSandbox() {
        containerRunning = false;
        containerExitedWith = Optional.empty();
        closeListeningSockets();
        return new Outcome.Finished(0, "simulated-container-id\n", "", Duration.ofMillis(40));
    }

    private void closeListeningSockets() {
        for (ServerSocketChannel server : listening.values()) {
            try {
                server.close();
            } catch (IOException ignored) {
                // Closing a socket that is already closed is not a failure worth modelling.
            }
        }
        listening.clear();
    }

    /// Answers the two questions the supervisor asks about a container it is watching.
    ///
    /// Without this, a simulated `podman container inspect` would succeed with no output,
    /// the supervisor would read that as "not running", and every simulated session would report
    /// its sandbox as having died the moment it started.
    private Outcome inspectSimulatedSandbox(Command command) {
        String format = "";
        Tuple<String> argv = command.argv();
        for (int i = 0; i < argv.size() - 1; i++)
            if (argv.get(i).equals("--format")) format = argv.get(i + 1);
        if (containerExitedWith.isPresent()) {
            String answer = format.contains("ExitCode") ? containerExitedWith.get().toString() : "false";
            return new Outcome.Finished(0, answer + "\n", "", Duration.ofMillis(5));
        }
        if (!containerRunning)
            return new Outcome.Finished(125, "",
                    "Error: no such container\n", Duration.ofMillis(5));
        String answer = format.contains("ExitCode") ? "0" : "true";
        return new Outcome.Finished(0, answer + "\n", "", Duration.ofMillis(5));
    }

    /// Answers as `podman wait` does: with the container's exit code, once the container has ended,
    /// and not before. A container that was stopped and removed is none podman knows.
    private Outcome awaitSimulatedSandbox(Command command) {
        long deadline = System.nanoTime() + command.timeout().toNanos();
        while (containerRunning) {
            if (System.nanoTime() > deadline) return new Outcome.TimedOut(command.timeout(), "");
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Outcome.TimedOut(command.timeout(), "");
            }
        }
        return containerExitedWith
                .<Outcome>map(code -> new Outcome.Finished(0, code + "\n", "", Duration.ofMillis(5)))
                .orElseGet(() -> new Outcome.Finished(125, "", "Error: no such container\n", Duration.ofMillis(5)));
    }

    /// Deletes for real, because the scenarios that matter here are about files that outlive a
    /// container: a socket the previous session left behind, and a `ready.json` that answers
    /// a question the host has not asked yet. A simulation that only pretended to delete them
    /// would make every one of those scenarios pass while the bug stayed.
    private Outcome simulatedUnshareRemove(Command command) {
        Tuple<String> argv = command.argv();
        // `-r` matters: `oillamp remove` passes whole directories, and a simulation that could
        // only unlink single files would send every removal down the fallback path instead of the
        // one the real command takes.
        boolean recursive = false;
        for (String argument : argv)
            if (argument.startsWith("-") && argument.contains("r")) recursive = true;
        for (int i = 3; i < argv.size(); i++) {
            String argument = argv.get(i);
            if (argument.startsWith("-")) continue;
            Path path = Path.of(argument);
            if (recursive) {
                Tuple<Path> survivors = FilesystemUtil.deleteTree(path);
                if (!survivors.isEmpty())
                    return new Outcome.Finished(1, "",
                            "rm: cannot remove '" + survivors.first() + "': Permission denied\n",
                            Duration.ofMillis(5));
                continue;
            }
            try {
                Files.deleteIfExists(path);
            } catch (IOException e) {
                return new Outcome.Finished(1, "",
                        "rm: cannot remove '" + argument + "': " + e.getMessage() + "\n",
                        Duration.ofMillis(5));
            }
        }
        return new Outcome.Finished(0, "", "", Duration.ofMillis(20));
    }

    /// Imitates connecting to a Unix socket, the check that tells a listening server apart from a
    /// leftover file with the right name.
    ///
    /// In simulation a socket "answers" when the file is there, which is enough to catch the
    /// host forgetting to create one or clean one up. [SimulationBuilder#endpointRefusingConnections]
    /// models the other case, where the file exists and nothing is listening, which once let a
    /// session with a dead VNC server report itself healthy.
    private Outcome simulatedConnect(Command command) {
        Optional<Path> socket = unixConnectTarget(command);
        if (socket.isEmpty()) return new Outcome.Finished(0, "", "", Duration.ofMillis(5));
        // Really connect. The simulated container binds real sockets, so this is the same
        // question the host's check asks and the same one the user's viewer asks a second later:
        // is something listening, or is this only a file with the right name?
        try (SocketChannel channel = SocketChannel.open(
                UnixDomainSocketAddress.of(socket.get()))) {
            return channel.isConnected()
                    ? new Outcome.Finished(0, "", "", Duration.ofMillis(5))
                    : new Outcome.Finished(1, "", "socat: E connect: not connected\n", Duration.ofMillis(5));
        } catch (IOException refused) {
            return new Outcome.Finished(1, "",
                    "socat: E connect(, AF=1 \"" + socket.get() + "\"): "
                  + ProblemCatalogUtil.reason(refused) + "\n",
                    Duration.ofMillis(5));
        }
    }

    /// The socket a command line is aimed at, wherever `UNIX-CONNECT:` appears in it.
    ///
    /// It appears in two shapes, and both matter. The readiness check passes it as its own
    /// argument (`socat -u /dev/null UNIX-CONNECT:/path`), while the terminal's ssh command
    /// carries it inside one (`-o ProxyCommand=socat - UNIX-CONNECT:/path`), which is how
    /// a shell reaches the sandbox, and therefore the one a simulated session has to find.
    private static Optional<Path> unixConnectTarget(Command command) {
        for (String argument : command.argv()) {
            int at = argument.indexOf("UNIX-CONNECT:");
            if (at < 0) continue;
            String rest = argument.substring(at + "UNIX-CONNECT:".length());
            int end = rest.indexOf(' ');
            String path = end < 0 ? rest : rest.substring(0, end);
            if (!path.isBlank()) return Optional.of(Path.of(path));
        }
        return Optional.empty();
    }

    /// The session id the host wrote into runtime.env, which the real entrypoint insists on.
    private static Optional<String> simulatedSessionId(Command command) {
        Optional<Path> sessionDir = mountedHostPath(command, "/oillamp/session");
        if (sessionDir.isEmpty()) return Optional.empty();
        try {
            return Files.readAllLines(sessionDir.get().resolve("runtime.env")).stream()
                    .filter(line -> line.startsWith("OILLAMP_SESSION="))
                    // The host writes shell quoting, because the entrypoint sources this file.
                    .map(line -> line.substring("OILLAMP_SESSION=".length()).strip()
                                     .replaceAll("^['\"]|['\"]$", ""))
                    .filter(value -> !value.isEmpty())
                    .findFirst();
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /// The host side of `--volume <host>:<inContainer>`, if oillamp asked for that mount.
    private static Optional<Path> mountedHostPath(Command command, String inContainer) {
        Tuple<String> argv = command.argv();
        for (int i = 0; i < argv.size() - 1; i++) {
            if (!argv.get(i).equals("--volume") && !argv.get(i).equals("-v")) continue;
            String mount = argv.get(i + 1);
            int separator = mount.indexOf(':');
            if (separator < 0) continue;
            String target = mount.substring(separator + 1);
            if (target.equals(inContainer) || target.startsWith(inContainer + ":"))
                return Optional.of(Path.of(mount.substring(0, separator)));
        }
        return Optional.empty();
    }

    /// Opens a simulated window. If its command line connects to a Unix socket, as the terminal's
    /// ssh does to the primary relay, the window really connects to it.
    ///
    /// So a simulated session runs as a real one would: the relay accepts, the supervisor reaches
    /// `Running`, and the window closes. Closing it does not end a real session, so the simulated
    /// user then does what a real one does when they are finished: runs `oillamp stop`, which
    /// goes through the session's real control socket.
    @Override public Window launch(Command command, Window.Stdio stdio) {
        if (refusedWindows.contains(command.executable()))
            return Window.refused(command.executable(), "No such file or directory");
        // A program is started by its name, or by the path locateExecutable found for it.
        if (!executables.containsKey(command.executable()) && !executables.containsValue(Path.of(command.executable())))
            return Window.refused(command.executable(), "command not found");
        Optional<Path> socket = unixConnectTarget(command);
        Optional<Path> stopThrough = socket
                .filter(path -> path.getFileName() != null
                             && path.getFileName().toString().equals("ssh-primary.sock"))
                .map(path -> path.resolveSibling("control.sock"));
        return new SimulatedWindow(terminalConnects ? socket : Optional.empty(), terminalStaysOpen,
                terminalConnects ? stopThrough : Optional.empty(), stopsAfterClosingTheShell);
    }

    /// pi in RPC mode, if the command runs it and the machine has an agent; otherwise a program
    /// that ends at once, as `pi` does in a sandbox that has none. A background task's wrapper
    /// really runs, in the agent's home, as [#exec] runs a command in the sandbox.
    @Override public Conversation converse(Command command) {
        Optional<Path> home = agentHome(command);
        if (command.argv().any(argument -> argument.contains(" oillamp-task ")) && home.isPresent())
            return realMachine.converse(new Command(Tuple.of(String.class, "sh", "-c", String.join(" ", remoteCommand(command))),
                    Association.between(String.class, String.class).put("HOME", home.get().toString()),
                    home, command.timeout(), command.label(), false));
        boolean pi = command.argv().any(argument -> argument.contains("pi --mode rpc"));
        if (!pi || agent.isEmpty())
            return new SimulatedPi.Gone(pi ? "bash: line 1: pi: command not found" : "not simulated: " + command.commandLine());
        return new SimulatedPi(agent.get(), home, modelsOffered);
    }

    /// A command run in a lamp's sandbox through ssh runs here instead, in the agent's home, as
    /// the user, with `HOME` there: ssh joins what follows the host with spaces and gives it to
    /// the sandbox's shell, and so does this, to `sh -c`. Any other command runs as it is, if the
    /// scenario lets it really run.
    @Override public Process exec(Command command) throws IOException {
        if (passThrough.contains(command.executable())) return realMachine.exec(command);
        Optional<Path> home = agentHome(command);
        if (!command.executable().equals("ssh") || home.isEmpty())
            throw new IOException("not simulated: " + command.commandLine());
        ProcessBuilder builder = new ProcessBuilder("sh", "-c", String.join(" ", remoteCommand(command)));
        builder.environment().put("HOME", home.get().toString());
        builder.directory(home.get().toFile());
        return builder.start();
    }

    /// What an ssh command line runs on the other side: everything after its options and the
    /// host.
    private static List<String> remoteCommand(Command command) {
        List<String> argv = command.argv().toList();
        int at = 1;
        while (at < argv.size() && argv.get(at).startsWith("-")) {
            String option = argv.get(at);
            // ssh's options that take a value, given as the next argument.
            boolean valued = option.length() == 2 && "BbcDEeFIiJLlmOoPpRSWw".indexOf(option.charAt(1)) >= 0;
            at += valued ? 2 : 1;
        }
        return argv.subList(Math.min(at + 1, argv.size()), argv.size());
    }

    /// The agent's home of the lamp an ssh command reaches, found from the `ssh_config` it names,
    /// which is in the lamp's state directory.
    private static Optional<Path> agentHome(Command command) {
        List<String> argv = command.argv().toList();
        int config = argv.indexOf("-F");
        if (config < 0 || config + 1 >= argv.size()) return Optional.empty();
        Path state = Path.of(argv.get(config + 1)).getParent();
        Path lamp = state == null ? null : state.getParent();
        if (lamp == null) return Optional.empty();
        try (var entries = Files.list(lamp)) {
            return entries.filter(entry -> entry.getFileName().toString().startsWith(LampLayout.AGENT_DIR_PREFIX)).findFirst();
        } catch (IOException unreadable) {
            return Optional.empty();
        }
    }

    /// pi in RPC mode, as far as oillamp uses it. It keeps its conversations as pi does, in session
    /// files in the agent's home, starts and opens them, moves within them with oillamp's
    /// extension command, hands each prompt to the scenario's [SimulatedAgentAtWork], and reports the
    /// answer the way pi does.
    ///
    /// It keeps track of its model as pi does, too. A new conversation starts on the default
    /// model in pi's settings in the agent's home, read again for each conversation as pi reads
    /// it, and records it with its first entry after its name. A default the service does not
    /// offer is passed over for one it does, as pi passes over a model it cannot find. An opened
    /// conversation goes back to the model it was last on: the last `model_change` entry or answer
    /// in its file. `set_model` switches the model and records a `model_change`, even when the
    /// model is the one it was on, and each answer names the model that gave it.
    /// `get_available_models` lists the models the service offers; when no list was given, and
    /// `set_model` takes any model, it lists none.
    private static final class SimulatedPi implements Conversation {

        private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
        private static final String SESSIONS = ".pi/agent/sessions/--home-agent-workspace--";
        /// The provider pi-edenai adds, and the model pi starts on when its settings name none.
        private static final String PROVIDER = "edenai";
        private static final String DEFAULT_MODEL = "openai/gpt-4o";

        private final SimulatedAgentAtWork agent;
        private final Optional<Path> home;
        /// The models `set_model` accepts; empty to accept any.
        private final Optional<Tuple<String>> offered;
        /// The model pi answers with now, as provider and id.
        private String provider = PROVIDER;
        private String model = DEFAULT_MODEL;
        /// The `model_change` a new conversation starts with. Like pi, the stand-in writes it only
        /// with the conversation's first entry after its name, so that a conversation is never in
        /// its file without the name a job's run gives it.
        private Optional<com.fasterxml.jackson.databind.node.ObjectNode> startingModel = Optional.empty();
        private final BlockingQueue<Optional<String>> output = new LinkedBlockingQueue<>();
        private volatile Optional<Thread> working = Optional.empty();
        private volatile boolean closed;
        /// The conversation open now: its file, its id, and the entry it stands at.
        private Optional<Path> file = Optional.empty();
        private String sessionId = "";
        private Optional<String> leaf = Optional.empty();
        private int entries;
        /// Messages queued with pi's `steer` and `follow_up` commands, each with its pictures.
        private record QueuedSteer(String message, List<String> pictures) {}
        private final BlockingQueue<QueuedSteer> steers = new LinkedBlockingQueue<>();
        private final BlockingQueue<QueuedSteer> followUps = new LinkedBlockingQueue<>();
        /// The ids the next steered messages are to be saved under, in order, set by
        /// `/oillamp-message-id`; an empty one keeps the count's id. Kept until the next
        /// `/oillamp-begin`, as oillamp's extension keeps them.
        private final java.util.ArrayDeque<String> pendingUserIds = new java.util.ArrayDeque<>();

        SimulatedPi(SimulatedAgentAtWork agent, Optional<Path> home, Optional<Tuple<String>> offered) {
            this.agent = agent;
            this.home = home;
            this.offered = offered;
            useTheDefaultModel();
        }

        @Override public synchronized void send(String line) throws IOException {
            if (closed) throw new IOException("pi has ended");
            com.fasterxml.jackson.databind.JsonNode command = JSON.readTree(line);
            String type = command.path("type").asText();
            String id = command.path("id").asText("");
            switch (type) {
                case "new_session" -> {
                    start();
                    say(response(id, type, true).set("data", JSON.createObjectNode().put("cancelled", false)));
                }
                case "switch_session" -> {
                    String path = command.path("sessionPath").asText();
                    Optional<Path> opened = home.filter(h -> path.startsWith("/home/agent/"))
                            .map(h -> h.resolve(path.substring("/home/agent/".length())))
                            .filter(Files::isRegularFile);
                    if (opened.isEmpty()) {
                        say(response(id, type, false).put("error", "no such session: " + path));
                        return;
                    }
                    open(opened.get());
                    say(response(id, type, true).set("data", JSON.createObjectNode().put("cancelled", false)));
                }
                case "set_session_name" -> {
                    write(JSON.createObjectNode().put("type", "session_info").put("name", command.path("name").asText()));
                    say(response(id, type, true));
                }
                case "get_state" -> {
                    com.fasterxml.jackson.databind.node.ObjectNode data = JSON.createObjectNode()
                            .put("sessionId", sessionId).put("sessionFile", file.map(Path::toString).orElse(""));
                    data.putObject("model").put("provider", provider).put("id", model);
                    say(response(id, type, true).set("data", data));
                }
                case "set_model" -> {
                    String wantedProvider = command.path("provider").asText();
                    String wanted = command.path("modelId").asText();
                    if (!wantedProvider.equals(PROVIDER) || offered.filter(models -> !models.contains(wanted)).isPresent()) {
                        say(response(id, type, false).put("error", "Model not found: " + wantedProvider + "/" + wanted));
                        return;
                    }
                    provider = wantedProvider;
                    model = wanted;
                    writeTheStartingModel();
                    write(modelChange());
                    say(response(id, type, true).set("data", JSON.createObjectNode().put("provider", provider).put("id", model)));
                }
                case "get_available_models" -> {
                    com.fasterxml.jackson.databind.node.ObjectNode data = JSON.createObjectNode();
                    var models = data.putArray("models");
                    for (String offeredModel : offered.orElse(Tuple.of(String.class)))
                        models.addObject().put("provider", PROVIDER).put("id", offeredModel);
                    say(response(id, type, true).set("data", data));
                }
                case "get_commands" -> {
                    com.fasterxml.jackson.databind.node.ObjectNode data = JSON.createObjectNode();
                    var commands = data.putArray("commands");
                    commands.addObject().put("name", "oillamp-goto").put("source", "extension");
                    commands.addObject().put("name", "oillamp-begin").put("source", "extension");
                    commands.addObject().put("name", "oillamp-recover").put("source", "extension");
                    commands.addObject().put("name", "oillamp-continue").put("source", "extension");
                    commands.addObject().put("name", "oillamp-message-id").put("source", "extension");
                    say(response(id, type, true).set("data", data));
                }
                case "compact" -> {
                    // As pi does: a `compaction` entry, after which the earlier messages are no longer given to the model.
                    if (file.isEmpty() || leaf.isEmpty()) {
                        say(response(id, type, false).put("error", "Nothing to compact"));
                        return;
                    }
                    write(JSON.createObjectNode().put("type", "compaction").put("summary", "The conversation so far.")
                            .put("firstKeptEntryId", questionEntry.orElse(leaf.get())).put("tokensBefore", 0));
                    say(response(id, type, true).set("data", JSON.createObjectNode().put("summary", "The conversation so far.")));
                }
                case "extension_ui_response" -> {
                    var waiting = uiRequests.remove(command.path("id").asText());
                    if (waiting != null) waiting.complete(command);
                }
                case "abort" -> {
                    say(response(id, type, true));
                    working.ifPresent(Thread::interrupt);
                }
                // As pi does, also when it is not working: the message then waits in the queue
                // for the next turn, which nothing may start.
                case "steer", "follow_up" -> {
                    List<String> pictures = new ArrayList<>();
                    for (com.fasterxml.jackson.databind.JsonNode image : command.path("images"))
                        pictures.add(image.path("mimeType").asText());
                    QueuedSteer queued = new QueuedSteer(command.path("message").asText(), List.copyOf(pictures));
                    (type.equals("steer") ? steers : followUps).add(queued);
                    say(response(id, type, true).set("data", JSON.createObjectNode().put("disposition", "queued")));
                }
                case "clear_queue" -> {
                    var data = JSON.createObjectNode();
                    var steering = data.putArray("steering");
                    for (QueuedSteer queued : steers) steering.add(queued.message());
                    steers.clear();
                    var followUp = data.putArray("followUp");
                    for (QueuedSteer queued : followUps) followUp.add(queued.message());
                    followUps.clear();
                    say(response(id, type, true).set("data", data));
                }
                case "prompt" -> {
                    String prompt = command.path("message").asText();
                    if (prompt.startsWith("/oillamp-goto ")) {
                        say(response(id, type, true));
                        moveTo(prompt.substring("/oillamp-goto ".length()).strip());
                        return;
                    }
                    if (prompt.startsWith("/oillamp-begin ")) {
                        say(response(id, type, true));
                        if (file.isEmpty()) start();
                        begin(prompt.substring("/oillamp-begin ".length()).strip());
                        return;
                    }
                    if (prompt.startsWith("/oillamp-message-id ")) {
                        say(response(id, type, true));
                        String given = prompt.substring("/oillamp-message-id ".length()).strip();
                        pendingUserIds.add(given.equals("-") ? "" : given);
                        return;
                    }
                    if (prompt.startsWith("/oillamp-continue ")) {
                        say(response(id, type, true));
                        var given = parsed(prompt.substring("/oillamp-continue ".length()));
                        List<String> shown = new ArrayList<>();
                        for (com.fasterxml.jackson.databind.JsonNode image : given.path("images")) shown.add(image.path("mimeType").asText());
                        notify("oillamp: continuing");
                        Begun run = running;
                        String text = given.path("text").asText();
                        working = Optional.of(Thread.ofVirtual().name("simulated-pi").start(() -> {
                            deliverSteeredUser(text, List.copyOf(shown), run);
                            work(text, provider, model, run, List.copyOf(shown));
                        }));
                        return;
                    }
                    if (prompt.startsWith("/oillamp-recover ")) {
                        say(response(id, type, true));
                        String text = parsed(prompt.substring("/oillamp-recover ".length())).path("text").asText();
                        notify("oillamp: recovering");
                        // A hidden message, which starts a turn of the run in progress; it is not a message to the agent.
                        working = Optional.of(Thread.ofVirtual().name("simulated-pi").start(() -> work(text, provider, model, running, List.of())));
                        return;
                    }
                    if (working.filter(Thread::isAlive).isPresent()) {
                        say(response(id, type, false).put("error", "the agent is busy"));
                        return;
                    }
                    if (file.isEmpty()) start();
                    say(response(id, type, true));
                    writeTheStartingModel();
                    Begun run = begun;
                    running = run;
                    begun = Begun.NONE;
                    Optional<String> question = run.nextId("user");
                    com.fasterxml.jackson.databind.node.ObjectNode asked = message("user", prompt, "stop", "");
                    com.fasterxml.jackson.databind.node.ObjectNode body = (com.fasterxml.jackson.databind.node.ObjectNode) asked.path("message");
                    // pi keeps a question with pictures as a list of blocks, with the pictures in it.
                    List<String> pictures = new ArrayList<>();
                    if (!command.path("images").isEmpty()) {
                        var content = body.putArray("content");
                        content.addObject().put("type", "text").put("text", prompt);
                        for (com.fasterxml.jackson.databind.JsonNode image : command.path("images")) {
                            content.addObject().put("type", "image").put("data", image.path("data").asText()).put("mimeType", image.path("mimeType").asText());
                            pictures.add(image.path("mimeType").asText());
                        }
                    }
                    question.ifPresent(given -> body.put("oillampId", given));
                    com.fasterxml.jackson.databind.node.ObjectNode started = JSON.createObjectNode().put("type", "message_start");
                    started.set("message", asked.path("message").deepCopy());
                    say(started);
                    run.question().ifPresent(body::setAll);
                    write(asked);
                    com.fasterxml.jackson.databind.node.ObjectNode ended = JSON.createObjectNode().put("type", "message_end");
                    ended.set("message", asked.path("message"));
                    say(ended);
                    questionEntry = leaf;
                    working = Optional.of(Thread.ofVirtual().name("simulated-pi").start(() -> work(prompt, provider, model, run, List.copyOf(pictures))));
                    return;
                }
                default -> say(response(id, type, false).put("error", "not simulated: " + type));
            }
        }

        /// The tools pi has whatever the lamp, which a client's tool must not be called like.
        private static final Set<String> OWN_TOOLS = Set.of("read", "bash", "edit", "write", "grep", "find", "ls",
                "run_history", "schedule_add", "schedule_list", "schedule_remove", "replace_shared_state", "spawn_agents",
                "background_start", "background_output", "background_stop", "background_list");

        /// What oillamp's extension does with `/oillamp-begin`: remembers the run's ids, context and
        /// client tools, and saves the key and the state.
        private void begin(String json) throws IOException {
            pendingUserIds.clear();
            com.fasterxml.jackson.databind.JsonNode given = JSON.readTree(json);
            List<dev.cli.LampClientTool> tools = new ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode tool : given.path("clientTools")) {
                if (OWN_TOOLS.contains(tool.path("name").asText())) {
                    notify("oillamp: could not begin: the agent has a tool called " + tool.path("name").asText() + " already");
                    return;
                }
                tools.add(new dev.cli.LampClientTool(tool.path("name").asText(), tool.path("description").asText(),
                        tool.path("parameters").toString()));
            }
            List<dev.cli.LampContext> context = new ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode one : given.path("context"))
                context.add(new dev.cli.LampContext(one.path("description").asText(), one.path("value").asText()));
            if (given.path("tags").isObject() && !hasCustom("oillamp-tags")) {
                com.fasterxml.jackson.databind.node.ObjectNode tags = JSON.createObjectNode().put("type", "custom").put("customType", "oillamp-tags");
                tags.putObject("data").set("tags", given.path("tags"));
                write(tags);
            }
            if (given.path("key").isTextual() && !hasCustom("oillamp-key")) {
                com.fasterxml.jackson.databind.node.ObjectNode key = JSON.createObjectNode().put("type", "custom").put("customType", "oillamp-key");
                key.putObject("data").put("key", given.path("key").asText());
                write(key);
            }
            if (given.path("state").isTextual() && !sharedStateHere().equals(Optional.of(given.path("state").asText())))
                writeState(given.path("state").asText());
            boolean acceptsFiles = given.path("acceptsFiles").asBoolean(false);
            if (acceptsFiles && tools.stream().anyMatch(tool -> tool.name().equals("send_file"))) {
                notify("oillamp: could not begin: the agent has a tool called send_file already");
                return;
            }
            Optional<com.fasterxml.jackson.databind.node.ObjectNode> question = Optional.empty();
            if (given.path("questionFiles").isArray()) {
                com.fasterxml.jackson.databind.node.ObjectNode kept = JSON.createObjectNode().put("oillampText", given.path("questionText").asText());
                kept.set("oillampFiles", given.path("questionFiles"));
                question = Optional.of(kept);
            }
            begun = new Begun(given.path("prefix").asText("m"),
                    given.path("questionId").isTextual() ? Optional.of(given.path("questionId").asText()) : Optional.empty(),
                    List.copyOf(context), List.copyOf(tools), question, acceptsFiles, new java.util.concurrent.atomic.AtomicInteger());
            notify("oillamp: began");
        }

        /// The run that `/oillamp-begin` prepared: the ids its messages get, as the extension
        /// gives them, its context and its client tools, what is saved with a question that has files,
        /// and whether the agent has the tool `send_file`.
        private record Begun(String prefix, Optional<String> questionId, List<dev.cli.LampContext> context,
                             List<dev.cli.LampClientTool> clientTools, Optional<com.fasterxml.jackson.databind.node.ObjectNode> question,
                             boolean acceptsFiles, java.util.concurrent.atomic.AtomicInteger count) {
            static final Begun NONE = new Begun("", Optional.empty(), List.of(), List.of(), Optional.empty(), false, new java.util.concurrent.atomic.AtomicInteger());

            /// The id the next message gets; empty when no run was begun, as the extension then gives none.
            Optional<String> nextId(String role) {
                if (prefix.isEmpty()) return Optional.empty();
                int n = count.incrementAndGet();
                return Optional.of(n == 1 && role.equals("user") && questionId.isPresent() ? questionId.get() : prefix + "-" + n);
            }
        }

        private boolean hasCustom(String type) {
            if (file.isEmpty()) return false;
            try {
                for (String line : Files.readAllLines(file.get()))
                    if (JSON.readTree(line).path("customType").asText().equals(type)) return true;
            } catch (IOException unreadable) {
                return false;
            }
            return false;
        }

        /// The entries from the first to the one the conversation stands at.
        private synchronized List<com.fasterxml.jackson.databind.JsonNode> branch() {
            if (file.isEmpty() || leaf.isEmpty()) return List.of();
            Map<String, com.fasterxml.jackson.databind.JsonNode> byId = new HashMap<>();
            try {
                for (String line : Files.readAllLines(file.get())) {
                    com.fasterxml.jackson.databind.JsonNode record = JSON.readTree(line);
                    if (record.path("id").isTextual()) byId.put(record.path("id").asText(), record);
                }
            } catch (IOException unreadable) {
                return List.of();
            }
            List<com.fasterxml.jackson.databind.JsonNode> line = new ArrayList<>();
            for (var at = byId.get(leaf.get()); at != null; at = byId.get(at.path("parentId").asText(""))) line.add(at);
            return line.reversed();
        }

        private Optional<String> sharedStateHere() {
            Optional<String> state = Optional.empty();
            for (var entry : branch())
                if (entry.path("customType").asText().equals("oillamp-state") && entry.path("data").path("state").isTextual())
                    state = Optional.of(entry.path("data").path("state").asText());
            return state;
        }

        private void writeState(String state) {
            com.fasterxml.jackson.databind.node.ObjectNode entry = JSON.createObjectNode().put("type", "custom").put("customType", "oillamp-state");
            entry.putObject("data").put("state", state);
            write(entry);
        }

        /// The extension's questions to the session that wait for an answer, by their id.
        private final Map<String, java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode>> uiRequests =
                new java.util.concurrent.ConcurrentHashMap<>();
        /// The run's question, once it is written.
        private Optional<String> questionEntry = Optional.empty();
        /// The run prepared by `/oillamp-begin`, until the next prompt takes it.
        private Begun begun = Begun.NONE;
        /// The run the last prompt began, which a recovery from a failed request goes on with.
        private Begun running = Begun.NONE;

        /// A new conversation, in a file of its own, as pi names them, on pi's default model.
        private void start() {
            sessionId = UUID.randomUUID().toString();
            leaf = Optional.empty();
            file = home.map(h -> h.resolve(SESSIONS).resolve(Instant.now().toString().replace(':', '-') + "_" + sessionId + ".jsonl"));
            append(JSON.createObjectNode().put("type", "session").put("version", 3).put("id", sessionId)
                    .put("timestamp", Instant.now().toString()).put("cwd", "/home/agent/workspace"));
            useTheDefaultModel();
            startingModel = Optional.of(modelChange());
        }

        /// Opens a conversation, which stands at its last entry, on the model it was last on.
        private void open(Path opened) throws IOException {
            file = Optional.of(opened);
            leaf = Optional.empty();
            startingModel = Optional.empty();
            useTheDefaultModel();
            for (String line : Files.readAllLines(opened)) {
                com.fasterxml.jackson.databind.JsonNode record = JSON.readTree(line);
                if (record.path("type").asText().equals("session")) sessionId = record.path("id").asText();
                else if (record.path("id").isTextual()) {
                    leaf = Optional.of(record.path("id").asText());
                    entries = Math.max(entries, numberOf(record.path("id").asText()));
                }
                if (record.path("type").asText().equals("model_change")) {
                    provider = record.path("provider").asText();
                    model = record.path("modelId").asText();
                } else if (record.path("message").path("role").asText().equals("assistant")
                        && record.path("message").path("model").isTextual()) {
                    provider = record.path("message").path("provider").asText();
                    model = record.path("message").path("model").asText();
                }
            }
        }

        /// The model pi's settings in the agent's home name, as the session writes them, or pi's
        /// own default when they name none. When the service does not offer it, the first model
        /// the service offers.
        private void useTheDefaultModel() {
            provider = PROVIDER;
            model = DEFAULT_MODEL;
            Optional<Path> settings = home.map(h -> h.resolve(".pi/agent/settings.json")).filter(Files::isRegularFile);
            if (settings.isPresent()) {
                try {
                    com.fasterxml.jackson.databind.JsonNode read = JSON.readTree(Files.readString(settings.get()));
                    if (read.path("defaultModel").isTextual()) {
                        provider = read.path("defaultProvider").asText(PROVIDER);
                        model = read.path("defaultModel").asText();
                    }
                } catch (IOException unreadable) {
                    // pi starts on its own default then, too.
                }
            }
            if (offered.isPresent() && !offered.get().isEmpty() && !offered.get().contains(model)) {
                provider = PROVIDER;
                model = offered.get().first();
            }
        }

        /// The entry recording the model pi is on, as pi writes one when a conversation starts and
        /// whenever it is told to switch.
        private com.fasterxml.jackson.databind.node.ObjectNode modelChange() {
            return JSON.createObjectNode().put("type", "model_change").put("provider", provider).put("modelId", model);
        }

        /// Writes the `model_change` a new conversation starts with, if it is not written yet.
        private void writeTheStartingModel() {
            startingModel.ifPresent(this::write);
            startingModel = Optional.empty();
        }

        /// What oillamp's extension does: find the message, by its `oillampId` or else its entry's
        /// id; at a message to the agent, stand just before it; at any other, stand there.
        private void moveTo(String message) throws IOException {
            Optional<com.fasterxml.jackson.databind.JsonNode> target = Optional.empty();
            if (file.isPresent())
                for (String line : Files.readAllLines(file.get())) {
                    com.fasterxml.jackson.databind.JsonNode record = JSON.readTree(line);
                    if (record.path("type").asText().equals("message")
                            && record.path("message").path("oillampId").asText(record.path("id").asText()).equals(message))
                        target = Optional.of(record);
                }
            String entry = target.map(found -> found.path("id").asText()).orElse(message);
            if (target.isEmpty()) {
                notify("oillamp: could not move: no message " + message);
                return;
            }
            com.fasterxml.jackson.databind.JsonNode found = target.get();
            boolean question = found.path("message").path("role").asText().equals("user");
            leaf = question ? (found.path("parentId").isTextual() ? Optional.of(found.path("parentId").asText()) : Optional.empty())
                            : Optional.of(entry);
            notify("oillamp: moved");
        }

        private void notify(String message) {
            say(JSON.createObjectNode().put("type", "extension_ui_request").put("id", UUID.randomUUID().toString())
                    .put("method", "notify").put("message", message));
        }

        /// Hands `prompt` to the scenario's agent, and reports what it does as pi does: each message
        /// of the agent's as it is written, from `message_start` through its pieces to
        /// `message_end`, the tools it calls, and each tool's result as a message of its own. Each
        /// message is saved in the conversation, with the id oillamp's extension gives it, when the
        /// run was begun with `/oillamp-begin`. The answer is given by the model pi was on when the
        /// prompt came: `answeringProvider` and `answering`.
        private void work(String prompt, String answeringProvider, String answering, Begun run, List<String> pictures) {
            say(JSON.createObjectNode().put("type", "agent_start"));
            try {
                String asking = prompt;
                List<String> shownPictures = pictures;
                while (true) {
                    Writing writing = new Writing(run, answeringProvider, answering, shownPictures);
                    String stop = "stop";
                    String text = "";
                    String error = "";
                    try {
                        text = agent.work(asking, writing);
                    } catch (InterruptedException aborted) {
                        stop = "aborted";
                        error = "Request was aborted";
                    } catch (Exception failed) {
                        stop = "error";
                        error = String.valueOf(failed.getMessage());
                    }
                    // A line `⚙ tool: what it does` at the start of the answer stands for a tool the agent ran.
                    List<String> lines = new ArrayList<>(text.lines().toList());
                    while (!lines.isEmpty() && lines.getFirst().startsWith("⚙ ") && lines.getFirst().contains(": ")) {
                        String call = lines.removeFirst().substring(2);
                        writing.toolCall(call.substring(0, call.indexOf(": ")), call.substring(call.indexOf(": ") + 2));
                    }
                    text = String.join("\n", lines);
                    writing.answer(text, stop, error);
                    if (!stop.equals("stop")) break;
                    QueuedSteer next = steers.poll();
                    if (next == null) next = followUps.poll();
                    if (next == null) break;
                    deliverSteeredUser(next.message(), next.pictures(), run);
                    asking = next.message();
                    shownPictures = next.pictures();
                }
            } finally {
                say(JSON.createObjectNode().put("type", "agent_end"));
                say(JSON.createObjectNode().put("type", "agent_settled"));
            }
        }

        /// Writes a steering message as pi does: a user message of the run, with its id from
        /// oillamp's extension, saved in the conversation, before the next model turn.
        private void deliverSteeredUser(String prompt, List<String> pictures, Begun run) {
            Optional<String> id = run.nextId("user");
            String told = pendingUserIds.poll();
            if (told != null && !told.isEmpty()) id = Optional.of(told);
            com.fasterxml.jackson.databind.node.ObjectNode asked = message("user", prompt, "stop", "");
            com.fasterxml.jackson.databind.node.ObjectNode body = (com.fasterxml.jackson.databind.node.ObjectNode) asked.path("message");
            if (!pictures.isEmpty()) {
                var content = body.putArray("content");
                content.addObject().put("type", "text").put("text", prompt);
                for (String mimeType : pictures)
                    content.addObject().put("type", "image").put("data", "").put("mimeType", mimeType);
            }
            id.ifPresent(given -> body.put("oillampId", given));
            com.fasterxml.jackson.databind.node.ObjectNode started = JSON.createObjectNode().put("type", "message_start");
            started.set("message", asked.path("message").deepCopy());
            say(started);
            write(asked);
            com.fasterxml.jackson.databind.node.ObjectNode ended = JSON.createObjectNode().put("type", "message_end");
            ended.set("message", asked.path("message"));
            say(ended);
            questionEntry = leaf;
        }

        /// The stand-in pi's side of a run: what the scenario's agent does, reported and saved as
        /// pi reports and saves it.
        private final class Writing implements StandInPi {
            private final Begun run;
            private final String answeringProvider;
            private final String answering;
            private final List<String> pictures;
            /// The message of the agent's that is being written, if any: its record, its content
            /// blocks so far, and whether it has thought anything yet.
            private Optional<com.fasterxml.jackson.databind.node.ObjectNode> open = Optional.empty();
            private boolean thought;

            Writing(Begun run, String answeringProvider, String answering, List<String> pictures) {
                this.run = run;
                this.pictures = pictures;
                this.answeringProvider = answeringProvider;
                this.answering = answering;
            }

            @Override public void toolCall(String tool, String command) {
                call(tool, JSON.createObjectNode().put("command", command).toString(), "done", false, Optional.empty());
            }

            @Override public void think(String thinking) {
                com.fasterxml.jackson.databind.node.ObjectNode message = opened();
                int index = message.withArray("content").size();
                message.withArray("content").addObject().put("type", "thinking").put("thinking", thinking);
                say(update("thinking_delta", index, "delta", thinking));
                thought = true;
            }

            @Override public void callTool(String tool, String argumentsJson, String output) {
                call(tool, argumentsJson, output, false, Optional.empty());
            }

            @Override public void callFailingTool(String tool, String argumentsJson, String error) {
                call(tool, argumentsJson, error, true, Optional.empty());
            }

            @Override public ClientAnswer callClientTool(String tool, String argumentsJson) throws InterruptedException {
                String id = "call-" + toolCalls.incrementAndGet();
                callingMessage(id, tool, argumentsJson);
                return awaitClient(id, tool, argumentsJson);
            }

            @Override public List<ClientAnswer> callClientTools(Map<String, String> argumentsByTool) throws InterruptedException {
                List<String> ids = new ArrayList<>();
                for (Map.Entry<String, String> call : argumentsByTool.entrySet()) {
                    String id = "call-" + toolCalls.incrementAndGet();
                    ids.add(id);
                    writeCall(id, call.getKey(), call.getValue());
                }
                close("toolUse", "");
                List<ClientAnswer> answers = new ArrayList<>();
                int next = 0;
                for (Map.Entry<String, String> call : argumentsByTool.entrySet())
                    answers.add(awaitClient(ids.get(next++), call.getKey(), call.getValue()));
                return answers;
            }

            /// Carries out a client tool's call that the agent's message made: asks the client, as
            /// the extension does, and waits for its answer.
            private ClientAnswer awaitClient(String id, String tool, String argumentsJson) throws InterruptedException {
                com.fasterxml.jackson.databind.node.ObjectNode start = JSON.createObjectNode()
                        .put("type", "tool_execution_start").put("toolCallId", id).put("toolName", tool);
                start.set("args", JSON.valueToTree(parsed(argumentsJson)));
                say(start);
                String request = UUID.randomUUID().toString();
                var answered = new java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode>();
                uiRequests.put(request, answered);
                say(JSON.createObjectNode().put("type", "extension_ui_request").put("id", request).put("method", "input")
                        .put("title", "oillamp-client-tool:" + JSON.createObjectNode().put("toolCallId", id).put("toolName", tool))
                        .put("placeholder", ""));
                com.fasterxml.jackson.databind.JsonNode response;
                try {
                    response = answered.get();
                } catch (java.util.concurrent.ExecutionException never) {
                    throw new IllegalStateException(never);
                }
                if (response.path("cancelled").asBoolean(false)) throw new InterruptedException("the run was stopped");
                com.fasterxml.jackson.databind.JsonNode answer = parsed(response.path("value").asText("{}"));
                ClientAnswer given = new ClientAnswer(answer.path("text").asText(), answer.path("failed").asBoolean(false));
                result(id, tool, given.text(), given.failed(), Optional.empty());
                return given;
            }

            @Override public List<dev.cli.LampClientTool> clientTools() { return run.clientTools(); }

            @Override public List<String> picturesGiven() { return pictures; }

            @Override public boolean canSendFiles() { return run.acceptsFiles(); }

            @Override public String sendFile(String path) {
                if (!run.acceptsFiles()) throw new IllegalStateException("the agent has no tool called send_file in this run");
                String arguments = JSON.createObjectNode().put("path", path).toString();
                Path agentHome = home.orElseThrow();
                Path file = agentHome.resolve(path.substring("/home/agent/".length()));
                String refused = !Files.exists(file) ? "There is no file " + path + "."
                        : Files.isDirectory(file) ? path + " is a directory. Send a file, such as a zip archive of it." : "";
                if (!refused.isEmpty()) {
                    callFailingTool("send_file", arguments, refused);
                    return refused;
                }
                try {
                    byte[] content = Files.readAllBytes(file);
                    dev.cli.LampAttachment named = dev.cli.LampAttachment.of(file);
                    dev.cli.LampFile kept = dev.cli.LampFile.of(named.name(), named.mediaType(), content);
                    Path copy = agentHome.resolve(kept.pathInAgentHome());
                    Files.createDirectories(copy.getParent());
                    Files.deleteIfExists(copy);
                    Files.write(copy, content);
                    String said = "A copy of " + kept.name() + " is in the conversation now, where the person can open and save it.";
                    String id = "call-" + toolCalls.incrementAndGet();
                    callingMessage(id, "send_file", arguments);
                    say(JSON.createObjectNode().put("type", "tool_execution_start").put("toolCallId", id).put("toolName", "send_file")
                            .set("args", JSON.valueToTree(parsed(arguments))));
                    result(id, "send_file", said, false, Optional.empty(), Optional.of(JSON.createObjectNode().put("id", kept.id().value()).put("mediaType", kept.mediaType())));
                    return said;
                } catch (IOException failed) {
                    throw new UncheckedIOException(failed);
                }
            }

            @Override public List<dev.cli.LampContext> context() { return run.context(); }

            @Override public Optional<String> sharedState() { return sharedStateHere(); }

            @Override public void replaceSharedState(String json) {
                call("replace_shared_state", JSON.createObjectNode().put("state", json).toString(),
                        "The shared state is replaced.", false, Optional.of(json));
            }

            @Override public void spawnAgents(String argumentsJson, List<String> updates, Runnable beforeTheResult, String report) {
                String id = "call-" + toolCalls.incrementAndGet();
                callingMessage(id, "spawn_agents", argumentsJson);
                com.fasterxml.jackson.databind.node.ObjectNode start = JSON.createObjectNode()
                        .put("type", "tool_execution_start").put("toolCallId", id).put("toolName", "spawn_agents");
                start.set("args", JSON.valueToTree(parsed(argumentsJson)));
                say(start);
                for (String subagents : updates) {
                    com.fasterxml.jackson.databind.node.ObjectNode update = JSON.createObjectNode()
                            .put("type", "tool_execution_update").put("toolCallId", id).put("toolName", "spawn_agents");
                    var partial = update.putObject("partialResult");
                    partial.putArray("content").addObject().put("type", "text").put("text", "subagents at work");
                    partial.putObject("details").set("oillampSubagents", parsed(subagents));
                    say(update);
                }
                beforeTheResult.run();
                result(id, "spawn_agents", report, false, Optional.empty());
            }

            @Override public List<dev.cli.LampMessage> priorMessages() {
                Optional<String> before = Optional.empty();
                Map<String, com.fasterxml.jackson.databind.JsonNode> byId = new HashMap<>();
                List<com.fasterxml.jackson.databind.JsonNode> line = branch();
                for (var entry : line) byId.put(entry.path("id").asText(), entry);
                // The question's line, up to the last message before it.
                Optional<String> at = questionEntry.map(byId::get).map(entry -> entry.path("parentId").asText(""));
                while (at.isPresent() && byId.containsKey(at.get())) {
                    var entry = byId.get(at.get());
                    if (entry.path("type").asText().equals("message")) {
                        before = Optional.of(entry.path("message").path("oillampId").asText(entry.path("id").asText()));
                        break;
                    }
                    at = Optional.of(entry.path("parentId").asText(""));
                }
                Optional<Path> lamp = home.map(Path::getParent);
                if (before.isEmpty() || lamp.isEmpty()) return List.of();
                dev.cli.LampId.Message last = new dev.cli.LampId.Message(before.get());
                // What the latest compaction on the way replaced is not given to the model any more.
                Optional<String> keptFrom = Optional.empty();
                for (int i = line.size() - 1; i >= 0; i--) {
                    var entry = line.get(i);
                    if (entry.path("type").asText().equals("compaction")) {
                        keptFrom = Optional.of(entry.path("firstKeptEntryId").asText(""));
                        break;
                    }
                }
                java.util.Set<String> compacted = new java.util.HashSet<>();
                if (keptFrom.isPresent()) {
                    for (var entry : line) {
                        if (entry.path("id").asText().equals(keptFrom.get())) break;
                        if (entry.path("type").asText().equals("message"))
                            compacted.add(entry.path("message").path("oillampId").asText(entry.path("id").asText()));
                    }
                }
                boolean compactedHere = keptFrom.isPresent();
                return dev.lamp.Lamp.conversation(lamp.get(), new dev.cli.LampId.Conversation.Full(sessionId))
                        .map(conversation -> conversation.transcriptTo(last).messages().toList()).orElse(List.of())
                        .stream().filter(message -> !compactedHere || !compacted.contains(message.id().value()))
                        .map(message -> asGiven(message, line)).toList();
            }

            /// `message` with the text pi gives the model. For a question with files this is not what
            /// the person wrote, which is all the conversation shows, but also lists the files.
            private static dev.cli.LampMessage asGiven(dev.cli.LampMessage message, List<com.fasterxml.jackson.databind.JsonNode> line) {
                if (!(message instanceof dev.cli.LampMessage.ToAgent question) || question.files().isEmpty()) return message;
                for (var entry : line) {
                    var body = entry.path("message");
                    if (!body.path("oillampId").asText(entry.path("id").asText()).equals(question.id().value())) continue;
                    var content = body.path("content");
                    return new dev.cli.LampMessage.ToAgent(question.id(), content.isTextual() ? content.asText() : content.path(0).path("text").asText(), question.files());
                }
                return message;
            }

            /// A message of the agent's that calls `tool`, and the tool's result after it.
            private void call(String tool, String argumentsJson, String output, boolean failed, Optional<String> state) {
                String id = "call-" + toolCalls.incrementAndGet();
                callingMessage(id, tool, argumentsJson);
                com.fasterxml.jackson.databind.node.ObjectNode start = JSON.createObjectNode()
                        .put("type", "tool_execution_start").put("toolCallId", id).put("toolName", tool);
                start.set("args", JSON.valueToTree(parsed(argumentsJson)));
                say(start);
                result(id, tool, output, failed, state);
            }

            /// Writes a message of the agent's that calls `tool`, its arguments in two pieces, as a
            /// model streams them, and ends it.
            private void callingMessage(String id, String tool, String argumentsJson) {
                writeCall(id, tool, argumentsJson);
                close("toolUse", "");
            }

            /// Writes a call of `tool` into the message being written, its arguments in two pieces.
            private void writeCall(String id, String tool, String argumentsJson) {
                com.fasterxml.jackson.databind.node.ObjectNode message = opened();
                var content = message.withArray("content");
                int index = content.size();
                content.addObject().put("type", "toolCall").put("id", id).put("name", tool)
                       .set("arguments", JSON.valueToTree(parsed(argumentsJson)));
                say(update("toolcall_start", index, "id", id, "toolName", tool));
                int half = argumentsJson.length() / 2;
                say(update("toolcall_delta", index, "delta", argumentsJson.substring(0, half)));
                say(update("toolcall_delta", index, "delta", argumentsJson.substring(half)));
                com.fasterxml.jackson.databind.node.ObjectNode end = update("toolcall_end", index);
                ((com.fasterxml.jackson.databind.node.ObjectNode) end.path("assistantMessageEvent")).set("toolCall", content.get(index));
                say(end);
            }

            /// The tool's end, and its result as a message of its own. A change of the shared state
            /// is saved before the result, as the extension's tool saves it.
            private void result(String id, String tool, String output, boolean failed, Optional<String> state) {
                result(id, tool, output, failed, state, Optional.empty());
            }

            /// @param sent the file `send_file` copied, for the result's details. The extension saves it with
            ///             the message, too
            private void result(String id, String tool, String output, boolean failed, Optional<String> state,
                                Optional<com.fasterxml.jackson.databind.node.ObjectNode> sent) {
                state.ifPresent(SimulatedPi.this::writeState);
                com.fasterxml.jackson.databind.node.ObjectNode end = JSON.createObjectNode()
                        .put("type", "tool_execution_end").put("toolCallId", id).put("toolName", tool).put("isError", failed);
                var result = end.putObject("result");
                result.putArray("content").addObject().put("type", "text").put("text", output);
                state.ifPresent(json -> result.putObject("details").put("state", json));
                say(end);
                com.fasterxml.jackson.databind.node.ObjectNode message = JSON.createObjectNode().put("role", "toolResult")
                        .put("toolCallId", id).put("toolName", tool).put("isError", failed);
                message.putArray("content").addObject().put("type", "text").put("text", output);
                sent.ifPresent(file -> message.putObject("details").set("oillampFile", file));
                run.nextId("toolResult").ifPresent(given -> message.put("oillampId", given));
                say(JSON.createObjectNode().put("type", "message_start").set("message", message));
                sent.ifPresent(file -> message.putArray("oillampFiles").add(file));
                com.fasterxml.jackson.databind.node.ObjectNode entry = JSON.createObjectNode().put("type", "message");
                entry.set("message", message);
                synchronized (SimulatedPi.this) {
                    write(entry);
                }
                say(JSON.createObjectNode().put("type", "message_end").set("message", message));
            }

            /// The agent's last message: its text, after a moment's thought if it had none, or the
            /// error it failed with.
            void answer(String text, String stop, String error) {
                if (stop.equals("stop")) {
                    com.fasterxml.jackson.databind.node.ObjectNode message = opened();
                    if (!thought) think("Thinking it over.");
                    var content = message.withArray("content");
                    int index = content.size();
                    content.addObject().put("type", "text").put("text", text);
                    for (String word : text.split("(?<= )"))
                        if (!word.isEmpty()) say(update("text_delta", index, "delta", word));
                } else {
                    opened();
                }
                close(stop, error);
            }

            /// The message of the agent's being written, started now if none is.
            private com.fasterxml.jackson.databind.node.ObjectNode opened() {
                if (open.isPresent()) return open.get();
                com.fasterxml.jackson.databind.node.ObjectNode message = JSON.createObjectNode().put("role", "assistant");
                message.putArray("content");
                run.nextId("assistant").ifPresent(given -> message.put("oillampId", given));
                say(JSON.createObjectNode().put("type", "message_start").set("message", message.deepCopy()));
                thought = false;
                open = Optional.of(message);
                return message;
            }

            /// Ends the message being written, and saves it.
            private void close(String stop, String error) {
                com.fasterxml.jackson.databind.node.ObjectNode message = opened();
                message.put("stopReason", stop).put("provider", answeringProvider).put("model", answering);
                if (!error.isEmpty()) message.put("errorMessage", error);
                com.fasterxml.jackson.databind.node.ObjectNode entry = JSON.createObjectNode().put("type", "message");
                entry.set("message", message);
                synchronized (SimulatedPi.this) {
                    write(entry);
                }
                say(JSON.createObjectNode().put("type", "message_end").set("message", message));
                open = Optional.empty();
            }

            /// A `message_update` of the kind `type` for the content block `index`, with the
            /// fields `named` of its `assistantMessageEvent`, given as name and value in turn.
            private com.fasterxml.jackson.databind.node.ObjectNode update(String type, int index, String... named) {
                com.fasterxml.jackson.databind.node.ObjectNode update = JSON.createObjectNode().put("type", "message_update");
                com.fasterxml.jackson.databind.node.ObjectNode event = update.putObject("assistantMessageEvent")
                        .put("type", type).put("contentIndex", index);
                for (int i = 0; i + 1 < named.length; i += 2) event.put(named[i], named[i + 1]);
                return update;
            }
        }

        private static com.fasterxml.jackson.databind.JsonNode parsed(String json) {
            try {
                return JSON.readTree(json);
            } catch (IOException notJson) {
                return JSON.createObjectNode();
            }
        }

        /// How many tool calls this pi has reported, for their ids.
        private final java.util.concurrent.atomic.AtomicInteger toolCalls = new java.util.concurrent.atomic.AtomicInteger();


        private static com.fasterxml.jackson.databind.node.ObjectNode message(String role, String text, String stop, String error) {
            com.fasterxml.jackson.databind.node.ObjectNode message = JSON.createObjectNode().put("role", role);
            if (role.equals("user")) {
                message.put("content", text);
            } else {
                message.put("stopReason", stop);
                message.putArray("content").addObject().put("type", "text").put("text", text);
                if (!error.isEmpty()) message.put("errorMessage", error);
            }
            com.fasterxml.jackson.databind.node.ObjectNode entry = JSON.createObjectNode().put("type", "message");
            entry.set("message", message);
            return entry;
        }

        /// Adds an entry to the open conversation, after the one it stands at, and stands at it.
        /// Which of the entries this pi wrote `id` is, counted as `write` counts them; 0 for an id
        /// someone else gave. Pi opening a conversation again counts on from there, so that, like
        /// the real pi's random ids, no new entry has the id of an old one.
        private static int numberOf(String id) {
            try {
                return Math.max(0, Integer.parseInt(id, 16) - 0x1000_0000);
            } catch (NumberFormatException notOurs) {
                return 0;
            }
        }

        private void write(com.fasterxml.jackson.databind.node.ObjectNode entry) {
            entries++;
            String id = String.format("%08x", 0x1000_0000 + entries);
            entry.put("id", id);
            if (leaf.isPresent()) entry.put("parentId", leaf.get()); else entry.putNull("parentId");
            entry.put("timestamp", Instant.now().toString());
            leaf = Optional.of(id);
            append(entry);
        }

        private void append(com.fasterxml.jackson.databind.JsonNode record) {
            file.ifPresent(path -> {
                try {
                    Files.createDirectories(path.getParent());
                    Files.writeString(path, record + "\n", StandardOpenOption.CREATE,
                            StandardOpenOption.APPEND);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }

        private static com.fasterxml.jackson.databind.node.ObjectNode response(String id, String command, boolean success) {
            com.fasterxml.jackson.databind.node.ObjectNode node = JSON.createObjectNode();
            if (!id.isEmpty()) node.put("id", id);
            return node.put("type", "response").put("command", command).put("success", success);
        }

        private void say(com.fasterxml.jackson.databind.JsonNode record) { output.add(Optional.of(record.toString())); }

        @Override public Optional<String> receive(Duration limit) throws IOException, InterruptedException {
            Optional<String> line = output.poll(limit.toMillis(), TimeUnit.MILLISECONDS);
            if (line == null) return Optional.empty();
            if (line.isEmpty()) {
                output.add(line);
                throw new EOFException("pi has ended");
            }
            return line;
        }

        @Override public boolean isRunning() { return !closed; }

        @Override public String errorOutput() { return ""; }

        @Override public void close() {
            closed = true;
            working.ifPresent(Thread::interrupt);
            output.add(Optional.empty());
        }

        /// A pi that is not there.
        record Gone(String why) implements Conversation {
            @Override public void send(String line) throws IOException { throw new IOException(why); }
            @Override public Optional<String> receive(Duration limit) throws IOException {
                throw new EOFException(why);
            }
            @Override public boolean isRunning() { return false; }
            @Override public String errorOutput() { return why; }
            @Override public void close() { }
        }
    }

    /// A window that is open for a while, holding a connection if it was given one to hold.
    private static final class SimulatedWindow implements Window {

        private final AtomicBoolean running = new AtomicBoolean(true);
        private volatile Optional<SocketChannel> connection = Optional.empty();

        /// @param stopThrough the session's control socket, for the shell window oillamp opens: the
        ///                    simulated user asks it to stop `stopAfter` once they close the window
        private SimulatedWindow(Optional<Path> connectTo, Duration staysOpen,
                                Optional<Path> stopThrough, Duration stopAfter) {
            Thread.ofVirtual().name("simulated-window").start(() -> {
                if (connectTo.isPresent()) {
                    try {
                        connection = Optional.of(SocketChannel.open(
                                UnixDomainSocketAddress.of(connectTo.get())));
                    } catch (IOException refused) {
                        // A window that cannot reach the session is one the user sees open and
                        // close again, which is exactly what the supervisor has to notice.
                    }
                }
                try {
                    Thread.sleep(staysOpen);
                    close();
                    if (stopThrough.isEmpty()) return;
                    Thread.sleep(stopAfter);
                    Path control = stopThrough.get();
                    Control.ask(control, control, Control.Request.of("stop"), "stop");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    close();
                }
            });
        }

        @Override public long pid() { return 4242; }
        @Override public boolean isRunning() { return running.get(); }
        @Override public Optional<Integer> exitCode() {
            return running.get() ? Optional.empty() : Optional.of(0);
        }
        @Override public Optional<String> failure() { return Optional.empty(); }
        @Override public String output() { return ""; }
        @Override public int waitFor() {
            while (running.get()) {
                try {
                    Thread.sleep(Duration.ofMillis(10));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return 130;
                }
            }
            return 0;
        }

        @Override public void close() {
            running.set(false);
            connection.ifPresent(channel -> {
                try {
                    channel.close();
                } catch (IOException ignored) {
                    // Already gone; the session sees the disconnection either way.
                }
            });
        }
    }

    @Override public Optional<String> readSystemFile(Path path) {
        return Optional.ofNullable(systemFiles.get(path.toString()));
    }

    @Override public Tuple<Path> listSystemDirectory(Path path) {
        List<Path> entries = systemDirectories.get(path.toString());
        return entries == null ? Tuple.of(Path.class) : Tuple.of(Path.class, entries);
    }

    @Override public Optional<Path> locateExecutable(String name) {
        return Optional.ofNullable(executables.get(name));
    }

    // ───────────────────────────────────────────────────────────────────────────────────────

    /// Internally assembles the canned answers. Driven by `Machine.Simulation`, which is the public face.
    static final class Builder {

        private String operatingSystemName = "Linux";
        /// The containers running on the simulated machine, by name, with their labels. Shared
        /// by every machine this builds, as one podman is by every process on a real machine: a
        /// session starts its sandbox on one, and `oillamp list` finds it on another.
        private final Map<String, Map<String, String>> containers = new ConcurrentHashMap<>();
        private Optional<Images> images = Optional.empty();
        private final Map<String, String> systemFiles = new TreeMap<>();
        private final Map<String, String> environment = new TreeMap<>();
        private final List<String> localAddresses = new ArrayList<>();
        private final Map<String, Outcome> scriptedCommands = new LinkedHashMap<>();
        private final Map<String, String> offeredVersions = new TreeMap<>();
        private final Set<String> notOffered = new TreeSet<>();
        private final Map<String, Path> executables = new TreeMap<>();
        private final Map<String, List<Path>> systemDirectories = new TreeMap<>();
        private final List<String> installedPackages = new ArrayList<>();
        private final List<RenderNode> renderNodes = new ArrayList<>();
        private final List<String> foreignSubIds = new ArrayList<>();
        private final List<String> passThrough = new ArrayList<>();
        private final List<String> deadEndpoints = new ArrayList<>();
        private Optional<Machine.SimulatedDesktop> desktop = Optional.empty();
        private final List<String> refusedWindows = new ArrayList<>();

        /// How long a simulated window stays open.
        ///
        /// Long enough for the relay to accept the connection and the session to reach
        /// `Running`, short enough that a scenario running a whole session finishes in the
        /// time a scenario should. A real session ends when the user closes the window; a
        /// simulated one ends when this elapses, and the path through the code is the same.
        private Duration terminalStaysOpen = Duration.ofMillis(250);
        private boolean terminalConnects = true;
        /// How long the simulated user waits after closing the shell window before running
        /// `oillamp stop`. Long enough for the session to report the window closing first.
        private Duration stopsAfterClosingTheShell = Duration.ofMillis(200);
        private Optional<Duration> sandboxDiesAfter = Optional.empty();
        /// How long the application that started an embedded session keeps it, from when its
        /// sandbox runs. Long enough for the session to come up and say so.
        private Duration applicationLeavesAfter = Duration.ofMillis(500);
        private Optional<Duration> imageBuildTakes = Optional.empty();
        private Duration imageRemovalTakes = Duration.ZERO;
        private Optional<InputStream> standardInput = Optional.empty();
        private OutputStream standardOutput = OutputStream.nullOutputStream();
        private Optional<SimulatedAgentAtWork> agent = Optional.empty();
        private Optional<Tuple<String>> modelsOffered = Optional.empty();

        private Instant clock = Instant.parse("2026-09-22T14:15:03Z");
        private ZoneId zone = ZoneOffset.UTC;
        private boolean clockRuns = false;
        private long clockSpeed = 1;
        // Valid base32: the alphabet has no 0, 1, 8 or 9.
        private String randomToken = "k3v7x2ab";
        private boolean interactive = true;

        private String userName = "dev";
        private int uid = 1000;
        private int gid = 1000;
        private Path home = Path.of("/home/dev");
        private Tuple<String> groups = Tuple.of(String.class, "dev", "sudo");
        private int processors = 8;
        private String filesystemType = "ext2/ext3";

        private String osId = "ubuntu";
        private String osIdLike = "debian";
        private String osVersionId = "24.04";
        private String osPrettyName = "Ubuntu 24.04 LTS";

        private Optional<String> podmanVersion = Optional.empty();
        private String ociRuntime = "crun";
        private boolean rootless = true;
        private String storageDriver = "overlay";
        private boolean usernsWorks = true;
        private boolean apparmorRestricted = false;

        private Optional<int[]> subIds = Optional.empty();
        private Sudo sudo = Sudo.PASSWORDLESS;

        private record RenderNode(String path, String group, String driver) {}

        void operatingSystemName(String name) { this.operatingSystemName = name; }
        void osRelease(String id, String idLike, String versionId, String prettyName) {
            this.osId = id; this.osIdLike = idLike; this.osVersionId = versionId; this.osPrettyName = prettyName;
        }
        void user(String name, int uid, int gid, Path home) {
            this.userName = name; this.uid = uid; this.gid = gid; this.home = home;
        }
        void groups(Tuple<String> groups) { this.groups = groups; }
        void runtimeDirectory(Path path) { environment.put("XDG_RUNTIME_DIR", path.toString()); }
        void environmentVariable(String name, String value) { environment.put(name, value); }
        void localAddress(String addressAndPrefix) { localAddresses.add(addressAndPrefix); }
        void processors(int count) { this.processors = count; }
        void session(String waylandDisplay, String x11Display, String desktop) {
            environment.put("WAYLAND_DISPLAY", waylandDisplay);
            environment.put("DISPLAY", x11Display);
            environment.put("XDG_CURRENT_DESKTOP", desktop);
        }
        void installPackages(Tuple<String> packages) {
            for (String pkg : packages) if (!installedPackages.contains(pkg)) installedPackages.add(pkg);
        }
        void removePackages(Tuple<String> packages) {
            for (String pkg : packages) installedPackages.remove(pkg);
        }
        void podman(String version, String ociRuntime, boolean rootless) {
            this.podmanVersion = Optional.of(version);
            this.ociRuntime = ociRuntime;
            this.rootless = rootless;
            installPackages(Tuple.of(String.class, "podman"));
        }
        void storageDriver(String driver) { this.storageDriver = driver; }
        void podmanBringsCatatonit() {
            systemDirectories.put("/usr/libexec/podman", List.of(Path.of("/usr/libexec/podman/catatonit")));
        }
        void offering(String pkg, String version) { notOffered.remove(pkg); offeredVersions.put(pkg, version); }
        void notOffering(String pkg) { offeredVersions.remove(pkg); notOffered.add(pkg); }
        void noPodman() {
            this.podmanVersion = Optional.empty();
            removePackages(Tuple.of(String.class, "podman"));
        }
        void usernsFails(boolean apparmor) { this.usernsWorks = false; this.apparmorRestricted = apparmor; }
        void subIds(int start, int count) { this.subIds = Optional.of(new int[] { start, count }); }
        void noSubIds() { this.subIds = Optional.empty(); }
        void foreignSubIds(String user, int start, int count) {
            foreignSubIds.add(user + ":" + start + ":" + count);
        }
        void executables(Tuple<String> names) {
            for (String name : names) executables.put(name, Path.of("/usr/bin", name));
        }
        void clearTerminals() {
            for (var id : TerminalProfileId.values())
                executables.remove(id.executable());
        }
        void removeExecutable(String name) { executables.remove(name); }
        void sudo(Sudo sudo) { this.sudo = sudo; }
        void interactive(boolean interactive) { this.interactive = interactive; }
        void renderNode(String path, String group, String driver) {
            renderNodes.add(new RenderNode(path, group, driver));
        }
        void clearRenderNodes() { renderNodes.clear(); }
        void clock(Instant instant) { this.clock = instant; }
        void clockRuns() { this.clockRuns = true; }
        void clockRunsFaster(long times) { this.clockRuns = true; this.clockSpeed = times; }
        void zone(ZoneId zone) { this.zone = zone; }
        void agent(SimulatedAgentAtWork agent) { this.agent = Optional.of(agent); }
        void modelsOffered(Tuple<String> models) { this.modelsOffered = Optional.of(models); }
        void randomToken(String token) { this.randomToken = token; }
        void scriptCommand(String prefix, Outcome outcome) { scriptedCommands.put(prefix, outcome); }
        void answeringNormally(String prefix) { scriptedCommands.remove(prefix); }
        void filesystemType(String type) { this.filesystemType = type; }
        void desktop(Machine.SimulatedDesktop desktop) { this.desktop = Optional.of(desktop); }

        void endpointRefusingConnections(String socketFileName) {
            deadEndpoints.add(socketFileName);
        }
        void windowRefusing(String executable) { refusedWindows.add(executable); }
        void commandTimingOut(String prefix, Duration after) {
            scriptedCommands.put(prefix, new Outcome.TimedOut(after, ""));
        }
        void commandFailing(String prefix, int exitCode, String stderr) {
            scriptedCommands.put(prefix,
                    new Outcome.Finished(exitCode, "", stderr, Duration.ofMillis(5)));
        }
        void terminalStaysOpen(Duration duration) { this.terminalStaysOpen = duration; }
        void terminalNeverConnects() { this.terminalConnects = false; }
        void stopsAfterClosingTheShell(Duration duration) { this.stopsAfterClosingTheShell = duration; }

        void sandboxDiesAfter(Duration duration) { this.sandboxDiesAfter = Optional.of(duration); }
        void applicationLeavesAfter(Duration duration) { this.applicationLeavesAfter = duration; }
        void podmanKeepsImages() {
            if (images.isEmpty()) images = Optional.of(new Images(new ConcurrentHashMap<>(), new ConcurrentHashMap<>()));
        }
        void podmanHasImage(String name, Instant builtAt) {
            podmanKeepsImages();
            images.orElseThrow().built().put(name, builtAt);
        }
        void podmanNoLongerHasImage(String name) {
            images.ifPresent(kept -> kept.built().remove(name));
        }
        void imageBuildTakes(Duration duration) { this.imageBuildTakes = Optional.of(duration); }
        void imageRemovalTakes(Duration duration) { this.imageRemovalTakes = duration; }
        void standardInput(InputStream input) { this.standardInput = Optional.of(input); }
        void standardOutput(OutputStream output) { this.standardOutput = output; }

        void passThrough(Tuple<String> executables) {
            for (String executable : executables) {
                passThrough.add(executable);
                executables(Tuple.of(String.class, executable));
            }
        }

        Machine build() {
            environment.putIfAbsent("HOME", home.toString());
            environment.putIfAbsent("USER", userName);
            environment.putIfAbsent("XDG_RUNTIME_DIR", "/run/user/" + uid);

            systemFiles.put("/etc/os-release", osReleaseText());
            systemFiles.put("/etc/subuid", subIdText());
            systemFiles.put("/etc/subgid", subIdText());
            if (apparmorRestricted)
                systemFiles.put("/proc/sys/kernel/apparmor_restrict_unprivileged_userns", "1\n");

            executables.put("sh", Path.of("/bin/sh"));
            executables.put("id", Path.of("/usr/bin/id"));
            executables.put("nproc", Path.of("/usr/bin/nproc"));
            executables.put("stat", Path.of("/usr/bin/stat"));
            for (String pkg : installedPackages) {
                if (pkg.equals("openssh-client")) { executables.put("ssh", Path.of("/usr/bin/ssh"));
                                                    executables.put("ssh-keygen", Path.of("/usr/bin/ssh-keygen")); }
                if (pkg.equals("socat"))          executables.put("socat", Path.of("/usr/bin/socat"));
                if (pkg.equals("podman"))         executables.put("podman", Path.of("/usr/bin/podman"));
                if (pkg.equals("tigervnc-viewer"))executables.put("vncviewer", Path.of("/usr/bin/vncviewer"));
                if (pkg.equals("xdg-utils"))      executables.put("xdg-open", Path.of("/usr/bin/xdg-open"));
            }
            if (sudo != Sudo.UNAVAILABLE) executables.put("sudo", Path.of("/usr/bin/sudo"));

            List<Path> driNodes = new ArrayList<>();
            for (RenderNode node : renderNodes) {
                driNodes.add(Path.of(node.path()));
                String name = Path.of(node.path()).getFileName().toString();
                systemFiles.put("/sys/class/drm/" + name + "/device/uevent", "DRIVER=" + node.driver() + "\n");
                script("stat -c %G " + node.path(), node.group() + "\n");
            }
            if (!driNodes.isEmpty()) systemDirectories.put("/dev/dri", driNodes);

            script("id -u", uid + "\n");
            script("id -g", gid + "\n");
            script("id -Gn", String.join(" ", groups) + "\n");
            script("nproc", processors + "\n");
            script("dpkg-query", dpkgQueryOutput(), installedPackages.isEmpty() ? 1 : 0);
            script("rpm -q", rpmQueryOutput(), installedPackages.isEmpty() ? 1 : 0);
            script("pacman -Q", pacmanQueryOutput(), installedPackages.isEmpty() ? 1 : 0);
            script("sudo -n true", "", sudo == Sudo.PASSWORDLESS ? 0 : 1);

            podmanVersion.ifPresentOrElse(version -> {
                script("podman version --format json",
                        "{\"Client\":{\"Version\":\"" + version + "\"}}\n");
                script("podman info --format json",
                        """
                        {"host":{"security":{"rootless":%s},"ociRuntime":{"name":"%s"},\
                        "cgroupVersion":"v2"},"store":{"graphDriverName":"%s"}}
                        """.formatted(rootless, ociRuntime, storageDriver));
                if (usernsWorks) script("podman unshare true", "");
                else scriptedCommands.putIfAbsent("podman unshare true", new Outcome.Finished(1, "",
                        apparmorRestricted
                            ? "Error: cannot clone: Operation not permitted\n"
                            + "user namespaces are not enabled in /proc/sys/user/max_user_namespaces\n"
                            : "Error: cannot set up namespace using \"/usr/bin/newuidmap\": exit status 1\n",
                        Duration.ofMillis(20)));
            }, () -> { });

            // A machine that has never run this lamp has no image. `podman image exists` reports
            // absence with a non-zero exit, not with output, so the default "any known executable
            // succeeds" would have said it was present, and oillamp would have skipped the build.
            // `podman container exists` is answered from the simulated container instead.
            // Unless the simulated podman keeps its images, and answers from those.
            if (images.isEmpty()) script("podman image exists", "", 1);

            script("stat -f -c %T", filesystemType + "\n");
            return new SimulatedMachine(this);
        }

        private void script(String prefix, String output) { script(prefix, output, 0); }

        private void script(String prefix, String output, int exitCode) {
            scriptedCommands.putIfAbsent(prefix,
                    new Outcome.Finished(exitCode, output, "", Duration.ofMillis(5)));
        }

        private String osReleaseText() {
            return "PRETTY_NAME=\"" + osPrettyName + "\"\n"
                 + "NAME=\"" + osPrettyName + "\"\n"
                 + "VERSION_ID=\"" + osVersionId + "\"\n"
                 + "ID=" + osId + "\n"
                 + (osIdLike.isEmpty() ? "" : "ID_LIKE=" + osIdLike + "\n");
        }

        private String subIdText() {
            StringBuilder out = new StringBuilder();
            for (String foreign : foreignSubIds) {
                String[] parts = foreign.split(":", -1);
                out.append(parts[0]).append(':').append(parts[1]).append(':').append(parts[2]).append('\n');
            }
            subIds.ifPresent(range ->
                    out.append(userName).append(':').append(range[0]).append(':').append(range[1]).append('\n'));
            return out.toString();
        }

        /// Mimics `rpm -q --queryformat '%{NAME}\n'`: the bare names of the installed packages.
        private String rpmQueryOutput() {
            StringBuilder out = new StringBuilder();
            for (String pkg : installedPackages) out.append(pkg).append('\n');
            return out.toString();
        }

        /// Mimics `pacman -Q`: the name and version of each installed package.
        private String pacmanQueryOutput() {
            StringBuilder out = new StringBuilder();
            for (String pkg : installedPackages) out.append(pkg).append(" 1.0-1\n");
            return out.toString();
        }

        /// Mimics `dpkg-query -W -f='${Package} ${Status}\n'`: found lines only, plus a non-zero exit.
        private String dpkgQueryOutput() {
            StringBuilder out = new StringBuilder();
            for (String pkg : installedPackages)
                out.append(pkg).append(" install ok installed\n");
            return out.toString();
        }
    }
}
