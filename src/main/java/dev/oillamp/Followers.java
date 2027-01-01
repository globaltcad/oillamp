package dev.oillamp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

import dev.cli.LampEvent;
import dev.cli.LampRun;
import dev.cli.LampAgentProgress;

import sprouts.Tuple;

/// Everyone following a session through `oillamp follow`, and what one who joins late needs to
/// catch up.
///
/// Every event the session reports passes through [#accept], which hands it to each follower and
/// remembers the little that describes the present:
///
/// - [LampEvent.SessionOpened], how to reach the sandbox;
/// - the last [LampEvent.SessionStateChanged];
/// - the run in progress, from its [LampEvent.RunStarted], with what the agent wrote so far. The
///   pieces of text it wrote one after another are joined, so a long answer is a few events;
/// - the runs waiting their turn;
/// - the agent's background tasks that still run.
///
/// The catch-up ends with a [LampEvent.AgentStatus], which the session reports at no other time,
/// so a follower knows where the present ends and the news begins.
///
/// A follower that joins gets those first, then every event as it happens, with nothing missed
/// and nothing twice: both are done under one lock. Its feed ends once the session has ended.
final class Followers implements LampEventSink {

    /// How many events a follower may fall behind before it is dropped. One that reads nothing
    /// would otherwise hold every event of a session that runs for days.
    private static final int MOST_BEHIND = 50_000;

    /// Put on a follower's queue to end its feed.
    private static final LampEvent END = new LampEvent.Info("session", "the session has ended");

    private final Object lock = new Object();
    private Optional<LampEvent.SessionOpened> opened = Optional.empty();
    private Optional<LampEvent.SessionStateChanged> state = Optional.empty();
    private final List<LampEvent> running = new ArrayList<>();
    private final Map<dev.cli.LampId.Run, LampRun> waiting = new LinkedHashMap<>();
    private final Map<dev.cli.LampId.Task, dev.cli.LampTask> tasks = new LinkedHashMap<>();
    /// The client tool's call the run in progress waits for a client to answer, if any.
    private Optional<LampAgentProgress.ClientToolWaiting> toolCallWaiting = Optional.empty();
    private final List<BlockingQueue<LampEvent>> following = new ArrayList<>();
    private boolean ended;

    @Override public void accept(LampEvent event) {
        synchronized (lock) {
            remember(event);
            following.removeIf(queue -> {
                if (queue.size() < MOST_BEHIND) return !queue.add(event);
                // Dropped: its feed ends, and the follower may join again.
                queue.clear();
                queue.add(END);
                return true;
            });
        }
    }

    /// A new follower. The events come from [Feed#next], starting with the catch-up.
    Feed follow() {
        synchronized (lock) {
            BlockingQueue<LampEvent> queue = new LinkedBlockingQueue<>();
            opened.ifPresent(queue::add);
            state.ifPresent(queue::add);
            queue.addAll(running);
            int ahead = 0;
            for (LampRun run : waiting.values()) queue.add(new LampEvent.RunQueued(run, ahead++));
            Optional<LampEvent.AgentStatus.Current> current = running.isEmpty() ? Optional.empty()
                    : Optional.of(new LampEvent.AgentStatus.Current(((LampEvent.RunStarted) running.getFirst()).run(), toolCallWaiting));
            queue.add(new LampEvent.AgentStatus(current, Tuple.of(LampRun.class, List.copyOf(waiting.values())),
                    Tuple.of(dev.cli.LampTask.class, List.copyOf(tasks.values()))));
            if (ended) queue.add(END);
            else following.add(queue);
            return new Feed(this, queue);
        }
    }

    /// Ends every feed, once the session's last event has been passed on.
    void end() {
        synchronized (lock) {
            ended = true;
            following.forEach(queue -> queue.add(END));
            following.clear();
        }
    }

    private void remember(LampEvent event) {
        switch (event) {
            case LampEvent.SessionOpened session -> opened = Optional.of(session);
            case LampEvent.SessionStateChanged changed -> state = Optional.of(changed);
            case LampEvent.RunQueued queued -> waiting.put(queued.run().id(), queued.run());
            case LampEvent.TaskChanged changed -> {
                if (changed.task().running()) tasks.put(changed.task().id(), changed.task());
                else tasks.remove(changed.task().id());
            }
            case LampEvent.RunStarted started -> {
                waiting.remove(started.run().id());
                running.clear();
                running.add(started);
                toolCallWaiting = Optional.empty();
            }
            case LampEvent.RunProgress progress when !running.isEmpty() -> {
                switch (progress.progress()) {
                    case LampAgentProgress.ClientToolWaiting call -> toolCallWaiting = Optional.of(call);
                    case LampAgentProgress.ToolResult result when toolCallWaiting.filter(call -> call.toolCallId().equals(result.toolCallId())).isPresent() ->
                        toolCallWaiting = Optional.empty();
                    default -> { }
                }
                joinOrAdd(progress);
            }
            case LampEvent.RunFinished finished -> {
                waiting.remove(finished.run().id());
                toolCallWaiting = Optional.empty();
                if (!running.isEmpty() && running.getFirst() instanceof LampEvent.RunStarted started
                        && started.run().id().equals(finished.run().id()))
                    running.clear();
            }
            default -> { }
        }
    }

    /// Adds `progress` to the run in progress, joined to the piece before when both are pieces of
    /// the same kind of the same message or tool call, so that a follower who joins late gets
    /// what was written so far in a few events rather than in every piece.
    private void joinOrAdd(LampEvent.RunProgress progress) {
        // Each names all of its call's subagents, so it takes the place of the call's one before,
        // wherever that is: the agent may run two calls at once, whose news alternate.
        if (progress.progress() instanceof LampAgentProgress.SubagentsChanged changed) {
            for (int i = running.size() - 1; i >= 0; i--)
                if (running.get(i) instanceof LampEvent.RunProgress earlier && earlier.run().equals(progress.run())
                        && earlier.progress() instanceof LampAgentProgress.SubagentsChanged before
                        && before.toolCallId().equals(changed.toolCallId())) {
                    running.set(i, progress);
                    return;
                }
        }
        if (running.getLast() instanceof LampEvent.RunProgress last && last.run().equals(progress.run())) {
            Optional<LampAgentProgress> joined = joined(last.progress(), progress.progress());
            if (joined.isPresent()) {
                running.set(running.size() - 1, new LampEvent.RunProgress(last.run(), joined.get()));
                return;
            }
        }
        running.add(progress);
    }

    private static Optional<LampAgentProgress> joined(LampAgentProgress before, LampAgentProgress now) {
        return switch (before) {
            case LampAgentProgress.MessageFromAgentText text when now instanceof LampAgentProgress.MessageFromAgentText next
                    && text.messageId().equals(next.messageId()) ->
                Optional.of(new LampAgentProgress.MessageFromAgentText(text.messageId(), text.delta() + next.delta()));
            case LampAgentProgress.ReasoningText text when now instanceof LampAgentProgress.ReasoningText next
                    && text.messageId().equals(next.messageId()) ->
                Optional.of(new LampAgentProgress.ReasoningText(text.messageId(), text.delta() + next.delta()));
            case LampAgentProgress.ToolCallArguments arguments when now instanceof LampAgentProgress.ToolCallArguments next
                    && arguments.toolCallId().equals(next.toolCallId()) ->
                Optional.of(new LampAgentProgress.ToolCallArguments(arguments.toolCallId(), arguments.delta() + next.delta()));
            default -> Optional.empty();
        };
    }

    private void leave(BlockingQueue<LampEvent> queue) {
        synchronized (lock) {
            following.remove(queue);
        }
    }

    /// One follower's events.
    static final class Feed implements AutoCloseable {

        private final Followers followers;
        private final BlockingQueue<LampEvent> queue;

        private Feed(Followers followers, BlockingQueue<LampEvent> queue) {
            this.followers = followers;
            this.queue = queue;
        }

        /// The follower has hung up; nothing more is kept for it.
        @Override public void close() { followers.leave(queue); }

        /// The next event, waiting for it if need be; empty once the session has ended.
        Optional<LampEvent> next() throws InterruptedException {
            LampEvent event = queue.take();
            return event == END ? Optional.empty() : Optional.of(event);
        }
    }
}
