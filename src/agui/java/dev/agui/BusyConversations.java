package dev.agui;

import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import dev.cli.LampAgentProgress;
import dev.cli.LampEvent;
import dev.cli.LampId;

/// The conversations the lamp's runs are in, worked out from the session's events: the run the
/// agent works on, and those that wait. [Threads] knows the runs that came over AG-UI; this also
/// knows a job's, and those another program sent.
///
/// A session first tells a program that joins it what goes on, and ends that with a
/// [LampEvent.AgentStatus]. Until then this knows too little, and waits.
final class BusyConversations implements Consumer<LampEvent> {

    /// Each run that has not ended, with its conversation. A new conversation has no id until pi
    /// opened it.
    private final ConcurrentHashMap<LampId.Run, Optional<LampId.Conversation.Full>> runs = new ConcurrentHashMap<>();
    private final CountDownLatch caughtUp = new CountDownLatch(1);

    @Override public void accept(LampEvent event) {
        switch (event) {
            case LampEvent.RunQueued queued -> runs.put(queued.run().id(), queued.run().conversation());
            case LampEvent.RunStarted started -> runs.put(started.run().id(), started.run().conversation());
            case LampEvent.RunProgress(var run, LampAgentProgress.ConversationOpened opened) ->
                    runs.computeIfPresent(run, (_, _) -> Optional.of(opened.conversationId()));
            case LampEvent.AgentStatus _ -> caughtUp.countDown();
            case LampEvent.RunFinished finished -> runs.remove(finished.run().id());
            default -> { }
        }
    }

    /// Whether a run is in `conversation`, or waits to be.
    ///
    /// @throws IOException when the session does not say what goes on
    boolean contains(LampId.Conversation.Full conversation) throws IOException, InterruptedException {
        if (!caughtUp.await(10, TimeUnit.SECONDS)) throw new IOException("the session does not say what the agent works on");
        return runs.containsValue(Optional.of(conversation));
    }
}
