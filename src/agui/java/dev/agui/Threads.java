package dev.agui;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import dev.lamp.LampId;

/// What each AG-UI thread is doing on this server. A thread that is in neither state has nothing
/// going on: its next run starts a new lamp run.
final class Threads {

    /// What one thread is doing.
    private sealed interface State {
        /// A client's request streams one of the thread's runs now.
        record Streaming() implements State {}

        /// The agent waits for the client's results of tool calls, in the lamp run `feed`
        /// follows, and the thread's next run brings them.
        record AwaitingClient(RunFeed feed) implements State {}
    }

    /// What a request found when it claimed a thread.
    sealed interface Claim {
        /// Another request streams one of the thread's runs.
        record Busy() implements Claim {}

        /// The request has the thread to itself until it [releases][#release] it. `awaiting` is
        /// the lamp run in which the agent waits for the client, if any.
        record Claimed(Optional<RunFeed> awaiting) implements Claim {}
    }

    private final ConcurrentHashMap<LampId.ConversationKey, State> states = new ConcurrentHashMap<>();

    Claim claim(LampId.ConversationKey thread) {
        Claim[] claim = new Claim[1];
        states.compute(thread, (_, state) -> {
            claim[0] = switch (state) {
                case null -> new Claim.Claimed(Optional.empty());
                case State.Streaming _ -> new Claim.Busy();
                case State.AwaitingClient awaiting -> new Claim.Claimed(Optional.of(awaiting.feed()));
            };
            return claim[0] instanceof Claim.Busy ? state : new State.Streaming();
        });
        return claim[0];
    }

    /// The request that claimed `thread` is done with it. `awaiting` is the lamp run in which the
    /// agent now waits for the client, if any.
    void release(LampId.ConversationKey thread, Optional<RunFeed> awaiting) {
        if (awaiting.isPresent()) states.put(thread, new State.AwaitingClient(awaiting.get()));
        else states.remove(thread);
    }

    /// Forgets that the agent waits for the client in `feed`'s lamp run, which ended. Does
    /// nothing when a request has claimed the thread since.
    void forget(LampId.ConversationKey thread, RunFeed feed) {
        states.remove(thread, new State.AwaitingClient(feed));
    }
}
