package dev.lamp;

import dev.cli.LampEvent;

import dev.cli.LampId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/// Ties an observer given to [Lamp#prompt] to the run it submitted, from the run's first event.
///
/// The run's id is known only once the engine has accepted the run, and by then the session may
/// already have reported the run's first events on the lamp's event stream. So the binding exists
/// before the question goes to the engine, and keeps every run event that arrives until the id is
/// known. Then it hands the observer that run's events from what it kept, in order, drops the
/// others, and from then on passes the run's events on as they come. One lock keeps the observer
/// from being called twice at once.
final class InternalRunBinding {

    private final Consumer<LampEvent> observer;
    private final CompletableFuture<LampEvent.RunFinished> completion = new CompletableFuture<>();
    private final List<LampEvent> kept = new ArrayList<>();
    private Optional<LampId.Run> run = Optional.empty();
    /// Whether the prompt joined a run already going on: the observer then hears none of its
    /// events, which whoever follows that run hears already, and only its end completes this.
    private boolean joined;

    InternalRunBinding(Consumer<LampEvent> observer) {
        this.observer = observer;
    }

    CompletableFuture<LampEvent.RunFinished> completion() { return completion; }

    /// Called with every event the lamp reads, on the thread that reads them.
    synchronized void offer(LampEvent event) {
        Optional<LampId.Run> of = runOf(event);
        if (of.isEmpty() || completion.isDone()) return;
        if (run.isEmpty()) kept.add(event);
        else if (run.get().equals(of.get())) pass(event);
    }

    /// The engine accepted the run as `id`: hands the observer what came of it so far, unless the
    /// prompt `joined` a run already going on.
    synchronized void bind(LampId.Run id, boolean joined) {
        run = Optional.of(id);
        this.joined = joined;
        for (LampEvent event : kept)
            if (runOf(event).filter(id::equals).isPresent() && !completion.isDone()) pass(event);
        kept.clear();
    }

    /// The lamp stopped reading events before the run ended.
    synchronized void abandon() {
        kept.clear();
        completion.completeExceptionally(new IllegalStateException(
                "this program stopped following the session before the run ended"));
    }

    private void pass(LampEvent event) {
        if (joined) {
            if (event instanceof LampEvent.RunFinished finished) completion.complete(finished);
            return;
        }
        try {
            observer.accept(event);
        } catch (RuntimeException failed) {
            InternalLampUtil.reportToThreadExceptionHandler(failed);
        }
        if (event instanceof LampEvent.RunFinished finished) completion.complete(finished);
    }

    private static Optional<LampId.Run> runOf(LampEvent event) {
        return switch (event) {
            case LampEvent.RunQueued queued -> Optional.of(queued.run().id());
            case LampEvent.RunStarted started -> Optional.of(started.run().id());
            case LampEvent.RunProgress progress -> Optional.of(progress.run());
            case LampEvent.RunFinished finished -> Optional.of(finished.run().id());
            default -> Optional.empty();
        };
    }
}
