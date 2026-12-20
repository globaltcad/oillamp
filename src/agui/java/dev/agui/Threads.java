package dev.agui;

import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import dev.cli.LampId;

/// The run each AG-UI thread has on this server. A thread without one has nothing going on: its
/// next message starts a run.
///
/// A thread has at most one run, from before the lamp is given its message until the lamp run
/// ended, also while no client is connected to it.
final class Threads {

    private final ConcurrentHashMap<LampId.ConversationKey, RunFeed> runs = new ConcurrentHashMap<>();

    /// The run of `thread`, if it has one.
    Optional<RunFeed> run(LampId.ConversationKey thread) { return Optional.ofNullable(runs.get(thread)); }

    /// Makes `run` the run of `thread`, unless the thread has one.
    ///
    /// @return whether it is now
    synchronized boolean begin(LampId.ConversationKey thread, RunFeed run) { return runs.putIfAbsent(thread, run) == null; }

    /// Something done to a thread that has no run.
    interface Change {
        void make() throws IOException;
    }

    /// Makes `change` if `thread` has no run, and lets none begin meanwhile.
    ///
    /// @return whether it was made
    synchronized boolean whileFree(LampId.ConversationKey thread, Change change) throws IOException {
        if (runs.containsKey(thread)) return false;
        change.make();
        return true;
    }

    /// The agent asks the person to look at its desktop, saying it shows `what`: each run tells
    /// its clients that watch desktops. The agent works on one run at a time, so that is its run.
    void showDesktop(String what) { runs.values().forEach(run -> run.showDesktop(what)); }

    /// `run` is over.
    void end(LampId.ConversationKey thread, RunFeed run) { runs.remove(thread, run); }
}
