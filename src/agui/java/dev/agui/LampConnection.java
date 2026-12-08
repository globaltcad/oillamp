package dev.agui;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

import dev.lamp.Lamp;
import dev.lamp.LampClient;

/// The server's connection to the lamp's session: a [Lamp] that joined it, made when the first
/// request needs it, because the server starts while the session is still starting, and made
/// again when the one before stopped following.
final class LampConnection implements AutoCloseable {

    private static final Duration JOINING = Duration.ofSeconds(30);

    private final LampClient client;
    private final Path directory;
    private Optional<Lamp> lamp = Optional.empty();
    private boolean closed;

    LampConnection(LampClient client, Path directory) {
        this.client = client;
        this.directory = directory;
    }

    /// The session, joined; empty when it is not running, or not yet.
    synchronized Optional<Lamp> lamp() throws IOException, InterruptedException {
        if (closed) return Optional.empty();
        if (lamp.isPresent() && lamp.get().exitStatus().isEmpty()) return lamp;
        lamp.ifPresent(Lamp::close);
        lamp = Optional.empty();
        Lamp joined = client.join(directory);
        try {
            if (joined.awaitRunning(JOINING)) lamp = Optional.of(joined);
        } finally {
            // Not running, or the wait was interrupted, as when the server closes.
            if (lamp.isEmpty()) joined.close();
        }
        return lamp;
    }

    /// Stops following the session, which goes on.
    @Override public synchronized void close() {
        closed = true;
        lamp.ifPresent(Lamp::close);
        lamp = Optional.empty();
    }
}
