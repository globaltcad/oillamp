package dev.agui;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Runs a dedicated Tor child for the lamp's onion service, independently of local AG-UI.
final class TorDaemon {
    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");
    private static final Pattern CONTROL = Pattern.compile("PORT=127\\.0\\.0\\.1:([0-9]{1,5})");
    private static final Logger LOG = LoggerFactory.getLogger(TorDaemon.class);

    private TorDaemon() {}

    static Optional<MeetingPoint> configured() {
        Path executable = bundled();
        if (executable == null) return Optional.empty();
        return Optional.of((identity, target) -> start(executable, identity, target, true));
    }

    private static @Nullable Path bundled() {
        String configured = System.getenv("OILLAMP_ANYWHERE_TOR");
        if (configured != null && !configured.isBlank()) return Path.of(configured);
        configured = System.getProperty("oillamp.anywhere.tor");
        if (configured != null && !configured.isBlank()) return Path.of(configured);
        try {
            var source = AgUiServer.class.getProtectionDomain().getCodeSource();
            if (source != null) {
                Path location = Path.of(source.getLocation().toURI());
                Path directory = Files.isDirectory(location) ? location : location.getParent();
                if (directory == null) return null;
                for (Path candidate : new Path[]{
                        directory.resolve("tor/tor"), directory.resolve("../libexec/tor/tor"),
                        directory.resolve("../../libexec/tor/tor"), Path.of("/usr/bin/tor")}) {
                    Path normalized = candidate.toAbsolutePath().normalize();
                    if (Files.isRegularFile(normalized) && Files.isExecutable(normalized)) return normalized;
                }
            }
        } catch (Exception ignored) { /* No bundled Tor means Iroh and local AG-UI still work. */ }
        return null;
    }

    static AutoCloseable start(Path executable, KeyPair identity, InetSocketAddress target, boolean network) {
        if (!executable.isAbsolute() || !Files.isRegularFile(executable) || !Files.isExecutable(executable)) {
            unavailable("OILLAMP_ANYWHERE_TOR must name an absolute path to an executable Tor binary");
            return () -> {};
        }
        var worker = Thread.ofVirtual().name("oillamp-tor").start(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    try (var tor = launch(executable, identity, target, network)) {
                        LOG.info("Tor registered the lamp's onion service locally; remote reachability is not yet known");
                        tor.process.waitFor();
                        unavailable("daemon exited; retrying");
                    } catch (IOException failure) {
                        if (Thread.currentThread().isInterrupted()) break;
                        unavailable("could not launch or register the onion service; retrying");
                    } catch (RuntimeException failure) {
                        unavailable("could not initialize its controller (" + failure.getClass().getSimpleName() + ")");
                        break;
                    }
                    Thread.sleep(10_000);
                }
            } catch (InterruptedException closing) {
                Thread.currentThread().interrupt();
            }
        });
        return () -> {
            worker.interrupt();
            boolean interrupted = Thread.interrupted();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            try {
                while (worker.isAlive()) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        unavailable("controller did not stop within 10 seconds");
                        break;
                    }
                    try { worker.join(java.time.Duration.ofNanos(remaining)); }
                    catch (InterruptedException closing) { interrupted = true; }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        };
    }

    static Running launch(Path executable, KeyPair identity, InetSocketAddress target, boolean network)
            throws IOException, InterruptedException {
        Path state = Files.createTempDirectory("oillamp-tor-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Process process = null;
        Socket control = null;
        try {
            Path port = state.resolve("control");
            Path cookie = state.resolve("control_auth_cookie");
            Path empty = Files.createFile(state.resolve("torrc"));
            var builder = new ProcessBuilder(executable.toString(), "--defaults-torrc", empty.toString(),
                    "-f", empty.toString(), "--DataDirectory", state.toString(), "--DisableNetwork", network ? "0" : "1",
                    "--SocksPort", "0", "--ControlPort", "127.0.0.1:auto", "--CookieAuthentication", "1",
                    "--ControlPortWriteToFile", port.toString(),
                    "--__OwningControllerProcess", Long.toString(ProcessHandle.current().pid()));
            // The expert bundle keeps its private libraries next to the executable.
            var environment = builder.environment();
            String libraries = environment.get("LD_LIBRARY_PATH");
            environment.put("LD_LIBRARY_PATH", executable.getParent() + (libraries == null || libraries.isEmpty() ? "" : ":" + libraries));
            builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            process = builder.start();
            control = connect(process, port, cookie);
            byte[] secret = Files.readAllBytes(cookie);
            String name;
            try { name = TorOnion.register(control, secret, identity, target); }
            finally { Arrays.fill(secret, (byte) 0); }
            return new Running(process, control, state, name);
        } catch (IOException | InterruptedException | RuntimeException | Error failed) {
            stop(process, control, state);
            throw failed;
        }
    }

    private static Socket connect(Process process, Path port, Path cookie) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) throw new IOException("Tor exited before opening its control socket");
            if (Files.exists(port) && Files.exists(cookie) && Files.size(cookie) == 32) {
                var match = CONTROL.matcher(Files.readString(port).strip());
                if (match.matches()) {
                    var socket = new Socket(Proxy.NO_PROXY);
                    try {
                        socket.connect(new InetSocketAddress(LOOPBACK, Integer.parseInt(match.group(1))), 1_000);
                        return socket;
                    } catch (IOException | RuntimeException failed) {
                        socket.close();
                        throw failed;
                    }
                }
            }
            Thread.sleep(25);
        }
        throw new IOException("Tor did not publish its loopback control socket and cookie");
    }

    record Running(Process process, Socket control, Path state, String onion) implements AutoCloseable {
        @Override public void close() { stop(process, control, state); }
    }

    private static void stop(@Nullable Process process, @Nullable Socket control, Path state) {
        if (control != null) {
            try { control.close(); }
            catch (IOException ignored) { /* The child is stopped below even if control failed. */ }
        }
        boolean interrupted = Thread.interrupted();
        try {
            if (process != null) {
                for (boolean force : new boolean[]{false, true}) {
                    if (!process.isAlive()) break;
                    if (force) process.destroyForcibly();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                    while (process.isAlive()) {
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0) break;
                        try {
                            if (process.waitFor(remaining, TimeUnit.NANOSECONDS)) break;
                        } catch (InterruptedException closing) {
                            // Reap and remove the cookie before restoring interruption.
                            interrupted = true;
                        }
                    }
                }
                if (process.isAlive()) {
                    unavailable("daemon did not exit; retained its private state directory");
                    return;
                }
            }
            try (var files = Files.walk(state)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            } catch (IOException failed) {
                unavailable("could not remove private daemon state");
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    static void unavailable(String why) { LOG.warn("Anywhere Tor: {}", why); }
}
