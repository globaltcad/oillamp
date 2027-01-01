package dev.agui;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.cli.LampAgentProgress;
import dev.cli.LampEvent;
import dev.cli.LampId;
import dev.cli.LampMessage;
import dev.cli.LampRunOutcome;
import dev.lamp.LampFailedException;
import dev.lamp.LampRunHandle;

import sprouts.Tuple;

/// What the agent does in one thread, from a client's message until the agent is done, for any
/// number of clients that follow it.
///
/// The lamp's thread that reads the session's events hands them to [#offer]. Each becomes AG-UI
/// events ([Translation]), which go to every [Follower]: the client whose message started the run,
/// and each that [opened][#open] the thread since.
///
/// One lamp run can be several AG-UI runs: when the agent calls a tool the client carries out, the
/// AG-UI run ends, and the client's next one, which [brings the result][#resume], goes on with the
/// same lamp run. And one AG-UI run can be two lamp runs, when a client sends a new message along
/// with the result: the agent finishes the first, and then is given the message.
///
/// Its methods may be called from any thread. Commands to the lamp are sent outside the lock, and
/// never from the thread that hands in events, which has to go on reading.
final class RunFeed {

    private static final ObjectMapper JSON = new ObjectMapper();

    /// Starts a lamp run, which hands its events to the observer.
    interface LampRunStarter {
        LampRunHandle start(Consumer<LampEvent> observer) throws IOException, InterruptedException, LampFailedException;
    }

    /// A message for the agent when it is done with what it does now, and the lamp run that gives it.
    record Next(LampMessage.ToAgent message, LampRunStarter run) {}

    /// Where the feed is.
    private sealed interface Phase {
        /// The agent works, and the AG-UI run `runId` tells clients.
        ///
        /// @param next what the client sent along with a tool's result
        record Working(String runId, Optional<Next> next) implements Phase {}

        /// The agent waits for a client's result of a tool call. The AG-UI run `runId` ended so.
        record AwaitingClient(String runId, AgUiEvent end) implements Phase {}

        /// The agent is done.
        record Over() implements Phase {}
    }

    /// One client's connection to the feed: the events it is still to be sent, the last of its
    /// AG-UI run included.
    static final class Follower {
        private final String runId;
        private final LinkedBlockingQueue<AgUiEvent> events = new LinkedBlockingQueue<>();

        Follower(String runId) { this.runId = runId; }

        /// The next event, or empty when none came within `quiet`.
        Optional<AgUiEvent> next(Duration quiet) throws InterruptedException {
            return Optional.ofNullable(events.poll(quiet.toMillis(), TimeUnit.MILLISECONDS));
        }
    }

    private final String threadId;
    private final Consumer<RunFeed> whenOver;
    private final RunMessages messages;
    private final List<Follower> followers = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> over = new CompletableFuture<>();
    private Phase phase;
    private Translation translation;
    /// The lamp run in progress, once the lamp accepted it.
    private CompletableFuture<LampRunHandle> handle = new CompletableFuture<>();
    private Optional<String> state;
    /// Has the person told that the agent is done, or asks something, by what the client of the latest
    /// AG-UI run asked for. Nothing once they stopped the agent themselves.
    private Runnable tellPerson;
    /// Whether the client of the latest AG-UI run watches desktops.
    private boolean watchesDesktop;

    /// A feed whose lamp run [#start] starts.
    ///
    /// @param before      the messages before the one the run answers
    /// @param message     the message the run answers, when its id is known
    /// @param state       the thread's shared state as the run begins, as JSON text
    /// @param clientTools the names of the tools the client carries out
    /// @param tellPerson  run when the AG-UI run ends, other than by the person's own doing
    /// @param watchesDesktop whether the client shows the agent's desktop when the agent runs `lamp show`
    /// @param whenOver    told when the agent is done, before any client is
    RunFeed(String threadId, String runId, Iterable<LampMessage> before, Optional<LampMessage.ToAgent> message,
            Optional<String> state, Set<String> clientTools, Runnable tellPerson, boolean watchesDesktop, Consumer<RunFeed> whenOver) {
        this.watchesDesktop = watchesDesktop;
        this.threadId = threadId;
        this.messages = new RunMessages(before, message);
        this.state = state;
        this.translation = Translation.of(clientTools);
        this.tellPerson = tellPerson;
        this.whenOver = whenOver;
        this.phase = new Phase.Working(runId, Optional.empty());
    }

    /// Starts the lamp run, and follows it as the client that sent it.
    ///
    /// @throws LampFailedException when the lamp refuses the run; the feed is over then
    Follower start(LampRunStarter run) throws IOException, InterruptedException, LampFailedException {
        Follower follower;
        synchronized (this) {
            follower = follow(List.of(started()), ((Phase.Working) phase).runId());
        }
        begin(run);
        return follower;
    }

    private void begin(LampRunStarter run) throws IOException, InterruptedException, LampFailedException {
        CompletableFuture<LampRunHandle> accepted;
        synchronized (this) {
            accepted = handle;
        }
        try {
            LampRunHandle begun = run.start(this::offer);
            accepted.complete(begun);
            // When the server stops following the session before the run ends, the observer hears
            // nothing more, so the feed ends the run itself.
            begun.completion().whenComplete((_, abandoned) -> {
                if (abandoned != null) offer(new LampEvent.RunFinished(begun.run(), LampRunOutcome.INTERRUPTED,
                        "the AG-UI server stopped following the lamp's session", Optional.empty(), Duration.ZERO, Optional.empty()));
            });
        } catch (IOException | InterruptedException | LampFailedException | RuntimeException refused) {
            accepted.completeExceptionally(refused);
            synchronized (this) {
                end(List.of(new AgUiEvent.RunError("the lamp did not take the message: " + refused.getMessage(), "FAILED")));
            }
            throw refused;
        }
    }

    /// Follows the feed as a client that opens the thread: first the messages so far and the
    /// state, then what the agent writes. Empty when the agent is done.
    synchronized Optional<Follower> open() {
        if (phase instanceof Phase.Over) return Optional.empty();
        List<AgUiEvent> events = new ArrayList<>();
        events.add(started());
        List<AgUiEvent> written = messages.events();
        events.add(written.getFirst());
        stateEvent(state).ifPresent(events::add);
        events.addAll(written.subList(1, written.size()));
        String runId = switch (phase) {
            case Phase.Working working -> working.runId();
            case Phase.AwaitingClient waiting -> waiting.runId();
            case Phase.Over _ -> throw new IllegalStateException("the run is over");
        };
        if (phase instanceof Phase.AwaitingClient waiting) {
            events.add(waiting.end());
            Follower toldAll = new Follower(runId);
            toldAll.events.addAll(events);
            return Optional.of(toldAll);
        }
        return Optional.of(follow(events, runId));
    }

    /// The calls of the client's tools the agent waits for a client to answer.
    synchronized Set<String> owedByClient() {
        return phase instanceof Phase.AwaitingClient ? translation.owedByClient() : Set.of();
    }

    /// Goes on as the AG-UI run `runId`, with a client's results for the calls the agent waits for.
    ///
    /// @param next what the client sent along, for when the agent has finished this lamp run
    /// @param tellPerson run when this AG-UI run ends, other than by the person's own doing
    /// @param watchesDesktop whether the client shows the agent's desktop when the agent runs `lamp show`
    /// @return empty when the agent no longer waits, such as because another client answered
    synchronized Optional<Follower> resume(String runId, Tuple<RunInput.Message.ToolResult> results, Optional<Next> next, Runnable tellPerson,
                                           boolean watchesDesktop) {
        if (owedByClient().isEmpty()) return Optional.empty();
        this.tellPerson = tellPerson;
        this.watchesDesktop = watchesDesktop;
        phase = new Phase.Working(runId, next);
        Translation.Given given = translation.given(results);
        translation = given.after();
        messages.add(results);
        Follower follower = follow(List.of(started()), runId);
        given.answerNow().ifPresent(this::answer);
        return Optional.of(follower);
    }

    /// Joins the run in progress with a message the person sent, as the AG-UI run `runId`, and
    /// follows it. Empty when the agent no longer works on the run, which then did not take the
    /// message. The lamp queued it as a run of its own then, which nothing here follows, and the
    /// client is told the thread is busy and sends it again: so that run is taken back.
    ///
    /// The feed follows the lamp run already; the joined prompt's observer hears none of its
    /// events ([LampRunHandle#joined()]).
    Optional<Follower> steer(String runId, LampRunStarter run, Runnable tellPerson, boolean watchesDesktop)
            throws IOException, InterruptedException, LampFailedException {
        synchronized (this) {
            if (!(phase instanceof Phase.Working)) return Optional.empty();
        }
        LampRunHandle handle = run.start(_ -> { });
        if (!handle.joined()) {
            handle.cancel();
            return Optional.empty();
        }
        synchronized (this) {
            if (!(phase instanceof Phase.Working)) return Optional.empty();
            this.tellPerson = tellPerson;
            this.watchesDesktop = watchesDesktop;
            return Optional.of(follow(List.of(new AgUiEvent.RunStarted(threadId, runId)), runId));
        }
    }

    /// The agent asks the person to look at its desktop, saying it shows `what`. The followers of
    /// the AG-UI run in progress are told if its client watches desktops.
    synchronized void showDesktop(String what) {
        if (phase instanceof Phase.Working && watchesDesktop)
            send(List.of(new AgUiEvent.DesktopShown(UUID.randomUUID() + "-desktop", what)));
    }

    /// The client of `follower` is gone. The agent works on.
    void leave(Follower follower) { followers.remove(follower); }

    /// Stops the agent, and waits a moment for it to be done, so that a message sent right after
    /// finds the thread free.
    void stop() throws InterruptedException {
        CompletableFuture<LampRunHandle> running;
        synchronized (this) {
            if (phase instanceof Phase.Working working) phase = new Phase.Working(working.runId(), Optional.empty());
            tellPerson = () -> { };
            running = handle;
        }
        try {
            running.get(10, TimeUnit.SECONDS).cancel();
            over.get(10, TimeUnit.SECONDS);
        } catch (IOException | LampFailedException | ExecutionException alreadyOver) {
            // The run or the session ended; there is nothing left to stop.
        } catch (TimeoutException takesLonger) {
            // The lamp was told; clients hear of the end when it comes.
        }
    }

    // ─── what the lamp reports ────────────────────────────────────────────────────────────

    private synchronized void offer(LampEvent event) {
        switch (phase) {
            case Phase.Over _ -> { }
            case Phase.Working working -> take(event, working);
            case Phase.AwaitingClient _ -> {
                if (event instanceof LampEvent.RunFinished) {
                    // The AG-UI run ended when the agent began to wait.
                    end(List.of());
                } else if (event instanceof LampEvent.RunProgress) {
                    // No client answered in time, and the agent went on. A run of the server's own
                    // tells clients that open the thread.
                    Phase.Working alone = new Phase.Working(newRunId(), Optional.empty());
                    phase = alone;
                    take(event, alone);
                }
            }
        }
    }

    private void take(LampEvent event, Phase.Working working) {
        Translation.Step step = translation.next(event, threadId, working.runId());
        if (event instanceof LampEvent.RunProgress progress) {
            messages.add(progress.progress(), step.events());
            if (progress.progress() instanceof LampAgentProgress.StateChanged changed) state = Optional.of(changed.stateJson());
        }
        List<AgUiEvent> closing = translation.closeAll();
        translation = step.after();
        switch (step.then()) {
            case Translation.Then.GoOn _ -> send(step.events());
            case Translation.Then.Answer answer -> {
                send(step.events());
                answer(answer.result());
            }
            case Translation.Then.AwaitingClient _ -> {
                phase = new Phase.AwaitingClient(working.runId(), step.events().getLast());
                send(step.events());
                tellPerson.run();
            }
            case Translation.Then.RunOver _ -> {
                boolean finished = event instanceof LampEvent.RunFinished(var _, var outcome, var _, var _, var _, var _)
                        && outcome == LampRunOutcome.FINISHED;
                if (finished && working.next().isPresent()) {
                    send(closing);
                    goOnWith(working.next().get(), working.runId());
                } else {
                    end(step.events());
                    tellPerson.run();
                }
            }
        }
    }

    /// Starts the lamp run with the message the client sent along with a tool's result.
    private void goOnWith(Next next, String runId) {
        messages.next(next.message());
        phase = new Phase.Working(runId, Optional.empty());
        translation = Translation.of(translation.clientTools());
        handle = new CompletableFuture<>();
        Thread.startVirtualThread(() -> {
            try {
                begin(next.run());
            } catch (IOException | LampFailedException | RuntimeException told) {
                // The clients were told that the run failed.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Gives the agent a client's result of the call it waits for.
    private void answer(RunInput.Message.ToolResult result) {
        CompletableFuture<LampRunHandle> running = handle;
        Thread.startVirtualThread(() -> {
            try {
                running.get().answerToolCall(new LampId.ToolCall(result.toolCallId()), result.text(), result.failed());
            } catch (IOException | LampFailedException | ExecutionException noLongerWaiting) {
                // The agent stopped waiting already, and its run goes on or ended without the result.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    // ─── what clients are sent ────────────────────────────────────────────────────────────

    private AgUiEvent started() {
        String runId = switch (phase) {
            case Phase.Working working -> working.runId();
            case Phase.AwaitingClient waiting -> waiting.runId();
            case Phase.Over _ -> throw new IllegalStateException("the run is over");
        };
        return new AgUiEvent.RunStarted(threadId, runId);
    }

    private Follower follow(List<AgUiEvent> first, String runId) {
        Follower follower = new Follower(runId);
        follower.events.addAll(first);
        followers.add(follower);
        return follower;
    }

    /// Sends every follower `events`; those that had the last event of their run are followers no
    /// longer. When a follower joined an ongoing lamp run as its own AG-UI run, the terminal
    /// event carries that follower's run id.
    private void send(List<AgUiEvent> events) {
        for (Follower follower : followers) {
            for (AgUiEvent event : events) {
                AgUiEvent forFollower = event;
                if (event instanceof AgUiEvent.RunFinished finished && !finished.runId().equals(follower.runId))
                    forFollower = new AgUiEvent.RunFinished(finished.threadId(), follower.runId, finished.pendingToolCallIds());
                else if (event instanceof AgUiEvent.RunCancelled cancelled && !cancelled.runId().equals(follower.runId))
                    forFollower = new AgUiEvent.RunCancelled(cancelled.threadId(), follower.runId);
                follower.events.add(forFollower);
            }
        }
        if (events.stream().anyMatch(AgUiEvent::endsTheRun)) followers.clear();
    }

    /// The thread is free before any client hears of the end, so that its next message is taken.
    private void end(List<AgUiEvent> last) {
        if (phase instanceof Phase.Over) return;
        phase = new Phase.Over();
        whenOver.accept(this);
        send(last);
        over.complete(null);
    }

    /// The event with a thread's whole state; empty when it has none.
    static Optional<AgUiEvent> stateEvent(Optional<String> stateJson) {
        return stateJson.flatMap(json -> {
            try {
                return Optional.of(new AgUiEvent.StateSnapshot(JSON.readTree(json)));
            } catch (JacksonException notJson) {
                return Optional.empty();
            }
        });
    }

    /// An id for an AG-UI run no client asked for.
    static String newRunId() { return "oillamp-" + UUID.randomUUID(); }
}
