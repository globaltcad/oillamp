package dev.acp;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import dev.cli.CliCommand;
import dev.cli.LampAgentProgress;
import dev.cli.LampConfig;
import dev.cli.LampEvent;
import dev.cli.LampId;
import dev.lamp.Lamp;
import dev.lamp.LampClient;
import dev.lamp.LampFailedException;

import sprouts.ValueSet;

/// The lamp's session, which this joins when the first request needs it, and again when the session
/// it had joined ended: an editor may start its agents before the person starts the lamp.
final class RunningLamp implements AutoCloseable {

    private static final Duration JOINING = Duration.ofSeconds(30);

    private final LampClient client;
    private final Path directory;
    private final Consumer<LampEvent> listener;
    private State state = new State.NotJoined();

    private sealed interface State {
        record NotJoined() implements State {}
        record Joined(Lamp lamp, Runs runs) implements State {}
        record Closed() implements State {}
    }

    /// @param listener hears every event of the session
    RunningLamp(LampClient client, Path directory, Consumer<LampEvent> listener) {
        this.client = client;
        this.directory = directory;
        this.listener = listener;
    }

    Path directory() { return directory; }

    LampClient client() { return client; }

    /// The session, and what `[acp]` in the lamp's `oillamp.toml` allows the client now.
    record JoinedSession(Lamp lamp, Runs runs, LampConfig.Acp allowed) {
        /// Whether the agent works in `conversation`, or is about to, for any program or job.
        boolean isBusy(LampId.Conversation.Full conversation) throws IOException, InterruptedException { return runs.anyIn(conversation); }
    }

    /// The way to the lamp for every request, which reads `[acp]` each time, so that a restriction
    /// holds as soon as it is written.
    ///
    /// @throws Refused when `[acp]` lets no client in or cannot be read, or the session does not run
    JoinedSession joinIfClientsMayConnect() throws Refused, IOException, InterruptedException {
        LampConfig.Acp allowed = allowed();
        if (!allowed.clientMayConnect())
            throw new Refused(Refused.INTERNAL_ERROR, "this lamp takes no ACP clients: `client_may_connect` is false under [acp] in "
                    + directory.resolve("oillamp.toml"));
        State.Joined joined = join();
        return new JoinedSession(joined.lamp(), joined.runs(), allowed);
    }

    /// `[acp]` as it is now.
    ///
    /// @throws Refused when the file cannot be read, rather than going on without its restrictions
    LampConfig.Acp allowed() throws Refused, IOException, InterruptedException {
        try {
            return client.run(new CliCommand.Config.ShowEffective(directory, ValueSet.of(CliCommand.Config.Flag.class))).acp();
        } catch (LampFailedException unreadable) {
            throw new Refused(Refused.INTERNAL_ERROR, "the lamp's configuration cannot be read: " + unreadable.problem().whatHappened());
        }
    }

    private synchronized State.Joined join() throws Refused, IOException, InterruptedException {
        switch (state) {
            case State.Closed _ -> throw notRunning();
            case State.Joined joined when joined.lamp().exitStatus().isEmpty() -> { return joined; }
            case State.Joined ended -> {
                ended.lamp().close();
                state = new State.NotJoined();
            }
            case State.NotJoined _ -> { }
        }
        Runs heard = new Runs();
        Lamp lamp = client.onEvent(heard).onEvent(listener).join(directory);
        boolean running = false;
        try {
            running = lamp.awaitRunning(JOINING);
        } finally {
            if (!running) lamp.close();
        }
        if (!running) throw notRunning();
        State.Joined joined = new State.Joined(lamp, heard);
        state = joined;
        return joined;
    }

    private Refused notRunning() {
        return new Refused(Refused.INTERNAL_ERROR, "the lamp " + directory + " is not running; start it with `oillamp at " + directory + "`, and try again");
    }

    /// Stops following the session, which goes on.
    @Override public synchronized void close() {
        if (state instanceof State.Joined joined) joined.lamp().close();
        state = new State.Closed();
    }

    /// The session's runs that have not ended, each with its conversation. A new conversation has no
    /// id until the agent opened it. A session tells a program that joins it what goes on, and ends
    /// that with a [LampEvent.AgentStatus].
    static final class Runs implements Consumer<LampEvent> {
        private final ConcurrentHashMap<LampId.Run, Optional<LampId.Conversation.Full>> going = new ConcurrentHashMap<>();
        private final CountDownLatch caughtUp = new CountDownLatch(1);

        @Override public void accept(LampEvent event) {
            switch (event) {
                case LampEvent.RunQueued queued -> going.put(queued.run().id(), queued.run().conversation());
                case LampEvent.RunStarted started -> going.put(started.run().id(), started.run().conversation());
                case LampEvent.RunProgress(var run, LampAgentProgress.ConversationOpened opened) ->
                        going.computeIfPresent(run, (_, _) -> Optional.of(opened.conversationId()));
                case LampEvent.RunFinished finished -> going.remove(finished.run().id());
                case LampEvent.AgentStatus _ -> caughtUp.countDown();
                default -> { }
            }
        }

        boolean anyIn(LampId.Conversation.Full conversation) throws IOException, InterruptedException {
            if (!caughtUp.await(10, TimeUnit.SECONDS)) throw new IOException("the session does not say what the agent works on");
            return going.containsValue(Optional.of(conversation));
        }
    }
}
