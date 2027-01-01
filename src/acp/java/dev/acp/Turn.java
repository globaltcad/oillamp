package dev.acp;

import java.io.IOException;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.cli.LampEvent;
import dev.cli.LampToolCall;
import dev.lamp.LampFailedException;
import dev.lamp.LampRunHandle;

import sprouts.Pair;
import sprouts.Tuple;

/// One prompt of the editor's, from when it is read until it is answered, and the lamp run that
/// answers it. The editor may stop it at any time, also before the lamp has accepted the run.
final class Turn {

    private static final Logger LOG = LoggerFactory.getLogger(Turn.class);

    private final Wire wire;
    private final JsonNode requestId;
    private final String sessionId;
    private final PathMapping paths;
    private final ClientMcpServers servers;
    private final Prompt prompt;
    private Translation translation;
    private State state = new State.NotAccepted();
    /// The lamp run this turn owns, once accepted, even after the turn was stopped.
    private Optional<dev.cli.LampId.Run> owningRun = Optional.empty();
    /// The thread that prepares the run, while stopping the turn may interrupt it.
    private Optional<Thread> preparing = Optional.empty();

    private sealed interface State {
        record NotAccepted() implements State {}
        /// The run is to be stopped as soon as the lamp accepts it.
        record StoppedBeforeAccepted() implements State {}
        record Running(LampRunHandle run) implements State {}
        record Stopped() implements State {}
    }

    /// @param requestId the id of the `session/prompt`
    Turn(Wire wire, JsonNode requestId, String sessionId, PathMapping paths, ClientMcpServers servers, Prompt prompt) {
        this.wire = wire;
        this.requestId = requestId;
        this.sessionId = sessionId;
        this.paths = paths;
        this.servers = servers;
        this.prompt = prompt;
        this.translation = Translation.of(paths);
    }

    JsonNode requestId() { return requestId; }

    String sessionId() { return sessionId; }

    PathMapping paths() { return paths; }

    ClientMcpServers servers() { return servers; }

    Prompt prompt() { return prompt; }

    /// An event of the turn's run, in order: the editor is told of it.
    void heard(LampEvent event) {
        Tuple<ObjectNode> updates = switch (event) {
            case LampEvent.RunProgress progress -> {
                synchronized (this) {
                    Translation.Step step = translation.next(progress.progress());
                    translation = step.after();
                    yield step.updates();
                }
            }
            case LampEvent.RunFinished _ -> {
                synchronized (this) {
                    yield translation.over();
                }
            }
            default -> Tuple.of(ObjectNode.class);
        };
        for (ObjectNode update : updates) wire.update(sessionId, update);
    }

    /// The lamp accepted the turn's run.
    void accepted(LampRunHandle accepted) {
        boolean stopNow;
        synchronized (this) {
            owningRun = Optional.of(accepted.run().id());
            stopNow = state instanceof State.StoppedBeforeAccepted;
            state = stopNow ? new State.Stopped() : new State.Running(accepted);
        }
        if (stopNow) cancel(accepted);
    }

    /// Work before the run that can take long.
    interface Preparation<T> {
        T done() throws InterruptedException;
    }

    /// Does `work`, which stopping the turn interrupts.
    ///
    /// @return nothing when the turn is stopped
    <T> Optional<T> unlessStopped(Preparation<T> work) throws InterruptedException {
        synchronized (this) {
            if (isStopped()) return Optional.empty();
            preparing = Optional.of(Thread.currentThread());
        }
        try {
            T result = work.done();
            return isStopped() ? Optional.empty() : Optional.of(result);
        } catch (InterruptedException interrupted) {
            if (isStopped()) return Optional.empty();
            throw interrupted;
        } finally {
            synchronized (this) {
                preparing = Optional.empty();
                // The interrupt was for `work`, and not for what this thread does next.
                if (isStopped()) Thread.interrupted();
            }
        }
    }

    /// Stops the turn. Waits until the lamp was told.
    void stop() {
        LampRunHandle running;
        synchronized (this) {
            switch (state) {
                case State.StoppedBeforeAccepted _, State.Stopped _ -> { return; }
                case State.NotAccepted _ -> {
                    state = new State.StoppedBeforeAccepted();
                    preparing.ifPresent(Thread::interrupt);
                    return;
                }
                case State.Running(LampRunHandle run) -> {
                    state = new State.Stopped();
                    running = run;
                }
            }
        }
        cancel(running);
    }

    synchronized boolean isStopped() { return state instanceof State.StoppedBeforeAccepted || state instanceof State.Stopped; }

    /// The lamp run this turn owns, once the lamp accepted it.
    synchronized Optional<dev.cli.LampId.Run> runId() { return owningRun; }

    /// The id of the call of `tool` that the agent waits for the result of; empty when there is none,
    /// or several, which nothing tells apart.
    synchronized Optional<String> idOfTheOnlyOpenCallOf(String tool) {
        Optional<String> found = Optional.empty();
        for (Pair<String, LampToolCall> call : translation.open()) {
            if (!ToolCallView.plainName(call.second().name()).equals(tool)) continue;
            if (found.isPresent()) return Optional.empty();
            found = Optional.of(call.first());
        }
        return found;
    }

    private static void cancel(LampRunHandle run) {
        try {
            run.cancel();
        } catch (IOException | LampFailedException notStopped) {
            LOG.warn("Could not stop the run {}", run.run().id(), notStopped);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
