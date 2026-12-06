package dev.agui;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import dev.lamp.LampAgentProgress;
import dev.lamp.LampEvent;
import dev.lamp.LampFailedException;
import dev.lamp.LampId;
import dev.lamp.LampRunHandle;
import dev.lamp.LampRunOutcome;

import sprouts.Tuple;

/// One lamp run, as the AG-UI runs of one thread follow it: its events in order, queued until an
/// AG-UI run streams them, and what of it is open ([Translation]).
///
/// The lamp's thread that reads the session's events puts them here, through [Inbox#offer]. One
/// AG-UI run at a time takes them out, with [#next]: the one that started the lamp run, and, after
/// the agent called a tool the client carries out, the next one, which brings the results.
/// Between the two the feed is unattended, and when the lamp run ends then, `whenEndedUnattended`
/// runs, so that the thread forgets it.
final class RunFeed {

    private final LinkedBlockingQueue<LampEvent> events = new LinkedBlockingQueue<>();
    private final LampRunHandle handle;
    private final Runnable whenEndedUnattended;
    /// Taken and replaced only by the request that has the thread.
    private Translation translation;
    private volatile boolean attached = true;

    private RunFeed(LampRunHandle handle, Translation translation, Runnable whenEndedUnattended) {
        this.handle = handle;
        this.translation = translation;
        this.whenEndedUnattended = whenEndedUnattended;
    }

    /// Where a run's events go until it has a feed: [dev.lamp.Lamp#prompt] passes the first ones
    /// on before it returns the run's handle.
    static final class Inbox {
        private final LinkedBlockingQueue<LampEvent> events = new LinkedBlockingQueue<>();
        private Optional<RunFeed> feed = Optional.empty();

        synchronized void offer(LampEvent event) {
            if (feed.isPresent()) feed.get().offer(event);
            else events.add(event);
        }

        /// The feed of the run `handle` is for, with every event that came before it.
        ///
        /// When the server stops following the session before the run ends, the run's observer
        /// hears nothing more; the feed then ends the run itself, as interrupted, so that no
        /// stream waits for an end that never comes.
        synchronized RunFeed feed(LampRunHandle handle, Set<String> clientTools, Runnable whenEndedUnattended) {
            RunFeed made = new RunFeed(handle, Translation.of(clientTools), whenEndedUnattended);
            events.drainTo(made.events);
            feed = Optional.of(made);
            handle.completion().whenComplete((_, abandoned) -> {
                if (abandoned != null) offer(new LampEvent.RunFinished(handle.run(), LampRunOutcome.INTERRUPTED,
                        "the AG-UI server stopped following the lamp's session", Optional.empty(), Duration.ZERO, Optional.empty()));
            });
            return made;
        }
    }

    private void offer(LampEvent event) {
        events.add(event);
        if (event instanceof LampEvent.RunFinished && !attached) whenEndedUnattended.run();
    }

    /// Whether the lamp run ended, with events of it maybe still to stream.
    boolean ended() { return events.stream().anyMatch(LampEvent.RunFinished.class::isInstance); }

    /// The calls of the client's tools the agent still waits for the client to answer: none once
    /// the run ended, and none whose result the agent has had since, such as that the client did
    /// not answer in time, also when no AG-UI run streamed that yet.
    Set<String> owedByClient() {
        if (ended()) return Set.of();
        Set<String> owed = new java.util.LinkedHashSet<>(translation.owedByClient());
        for (LampEvent event : events)
            if (event instanceof LampEvent.RunProgress(LampId.Run _, LampAgentProgress.ToolResult result))
                owed.remove(result.toolCallId().value());
        return owed;
    }

    /// The next event's step, or empty when none came within `quiet`.
    Optional<Translation.Step> next(Duration quiet, String threadId, String runId) throws InterruptedException {
        LampEvent event = events.poll(quiet.toMillis(), TimeUnit.MILLISECONDS);
        if (event == null) return Optional.empty();
        Translation.Step step = translation.next(event, threadId, runId);
        translation = step.after();
        return Optional.of(step);
    }

    /// Takes the client's results, and returns the one the agent waits for now, if any; the
    /// others are given to it when it waits for them.
    Optional<RunInput.Message.ToolResult> given(Tuple<RunInput.Message.ToolResult> results) {
        Translation.Given given = translation.given(results);
        translation = given.after();
        return given.answerNow();
    }

    /// Gives the agent the client's result of the call it waits for.
    ///
    /// @throws LampFailedException when the agent no longer waits for it (`OIL-RUN-001`)
    void answer(RunInput.Message.ToolResult result) throws IOException, InterruptedException, LampFailedException {
        handle.answerToolCall(new LampId.ToolCall(result.toolCallId()), result.text(), result.failed());
    }

    /// An AG-UI run streams the feed from now on.
    void attach() { attached = true; }

    /// No AG-UI run streams the feed any more; if the lamp run ended, now or before, the thread
    /// forgets it. Called once the thread's state says that it waits for the client.
    void detach() {
        attached = false;
        if (ended()) whenEndedUnattended.run();
    }

    /// Stops the lamp run, because the client stopped following it, as a chat's stop button does.
    void cancel() {
        try {
            handle.cancel();
        } catch (IOException | LampFailedException alreadyOver) {
            // The run or the session ended; there is nothing left to stop.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
