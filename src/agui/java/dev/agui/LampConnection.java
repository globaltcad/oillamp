package dev.agui;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;

import dev.cli.LampEvent;
import dev.cli.LampId;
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
    private BusyConversations busy = new BusyConversations();

    private final Consumer<String> desktopShown;

    /// @param desktopShown told what the agent shows each time it runs `lamp show`
    LampConnection(LampClient client, Path directory, Consumer<String> desktopShown) {
        this.client = client;
        this.directory = directory;
        this.desktopShown = desktopShown;
    }

    /// The session, joined; empty when it is not running, or not yet.
    synchronized Optional<Lamp> lamp() throws IOException, InterruptedException {
        if (closed) return Optional.empty();
        if (lamp.isPresent() && lamp.get().exitStatus().isEmpty()) return lamp;
        lamp.ifPresent(Lamp::close);
        lamp = Optional.empty();
        BusyConversations heard = new BusyConversations();
        Lamp joined = client.onEvent(heard.andThen(event -> {
            if (event instanceof LampEvent.LookAtDesktop look) desktopShown.accept(look.what());
        })).join(directory);
        busy = heard;
        try {
            if (joined.awaitRunning(JOINING)) lamp = Optional.of(joined);
        } finally {
            // Not running, or the wait was interrupted, as when the server closes.
            if (lamp.isEmpty()) joined.close();
        }
        return lamp;
    }

    /// Whether a run of the session, from any program or job, is in `conversation` or waits to be.
    synchronized boolean isBusy(LampId.Conversation.Full conversation) throws IOException, InterruptedException { return busy.contains(conversation); }

    /// Stops following the session, which goes on.
    @Override public synchronized void close() {
        closed = true;
        lamp.ifPresent(Lamp::close);
        lamp = Optional.empty();
    }
}
