package dev.acp;

import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;

/// A session that is active on this connection. It works on one prompt at a time, and on none while
/// the editor opens it.
final class Session {

    private sealed interface State {
        /// The editor asked for it, and is not answered yet.
        ///
        /// @param before what the session goes back to if it cannot be opened; empty if it was not active
        record Opening(Optional<Idle> before) implements State {}

        /// @param servers the MCP servers the client brought for the session
        record Idle(PathMapping paths, ClientMcpServers servers) implements State {}

        record Working(PathMapping paths, ClientMcpServers servers, Turn turn) implements State {}
    }

    private final String id;
    private State state;
    private Optional<dev.cli.LampId.Conversation.Full> conversation = Optional.empty();

    private Session(String id, State state) {
        this.id = id;
        this.state = state;
    }

    static Session begun(String id, PathMapping paths, ClientMcpServers servers) { return new Session(id, new State.Idle(paths, servers)); }

    /// A session that is being opened, and was not active before.
    static Session opening(String id) { return new Session(id, new State.Opening(Optional.empty())); }

    String id() { return id; }

    /// The editor opens the session again, although it is active.
    synchronized void openAgain() throws Refused { state = new State.Opening(Optional.of(idle())); }

    void opened(PathMapping paths, ClientMcpServers servers) {
        Optional<ClientMcpServers> before;
        synchronized (this) {
            before = servers();
            state = new State.Idle(paths, servers);
        }
        before.ifPresent(ClientMcpServers::close);
    }

    /// @return whether the session is active all the same, as it was before
    synchronized boolean couldNotBeOpened() {
        if (!(state instanceof State.Opening(Optional<State.Idle> before)) || before.isEmpty()) return false;
        state = before.get();
        return true;
    }

    /// What makes the turn that answers a prompt.
    interface TurnMaker {
        Turn with(PathMapping paths, ClientMcpServers servers) throws Refused;
    }

    /// Begins a turn.
    ///
    /// @throws Refused when the session is not idle, or `maker` refuses the prompt
    synchronized Turn beginTurn(TurnMaker maker) throws Refused {
        State.Idle idle = idle();
        Turn turn = maker.with(idle.paths(), idle.servers());
        state = new State.Working(idle.paths(), idle.servers(), turn);
        return turn;
    }

    synchronized void turnEnded() {
        if (state instanceof State.Working working) state = new State.Idle(working.paths(), working.servers());
    }

    /// Ends the session: stops what it works on, and its MCP servers.
    void close() {
        stop();
        servers().ifPresent(ClientMcpServers::close);
    }

    private synchronized Optional<ClientMcpServers> servers() {
        return switch (state) {
            case State.Opening(Optional<State.Idle> before) -> before.map(State.Idle::servers);
            case State.Idle idle -> Optional.of(idle.servers());
            case State.Working working -> Optional.of(working.servers());
        };
    }

    synchronized boolean isIdle() { return state instanceof State.Idle; }

    /// The turn the session works on, if any.
    synchronized Optional<Turn> workingTurn() {
        return state instanceof State.Working working ? Optional.of(working.turn()) : Optional.empty();
    }

    /// Whether `turn` is the session's turn in progress and owns the run `run`.
    synchronized boolean worksOn(dev.cli.LampId.Run run) {
        return state instanceof State.Working working && working.turn().runId().filter(run::equals).isPresent();
    }

    /// The paths of the session, whichever state it is in.
    synchronized Optional<PathMapping> paths() {
        return switch (state) {
            case State.Opening(Optional<State.Idle> before) -> before.map(State.Idle::paths);
            case State.Idle idle -> Optional.of(idle.paths());
            case State.Working working -> Optional.of(working.paths());
        };
    }

    /// The conversation the session is known to work in, once it has one.
    synchronized Optional<dev.cli.LampId.Conversation.Full> conversationId() { return conversation; }

    /// Notes the conversation the session works in.
    synchronized void usingConversation(dev.cli.LampId.Conversation.Full id) { conversation = Optional.of(id); }

    /// Stops the turn the session works on, if any.
    void stop() { turn().ifPresent(Turn::stop); }

    /// Stops the turn that answers the request `requestId`, if the session works on it.
    void stop(JsonNode requestId) { turn().filter(turn -> turn.requestId().equals(requestId)).ifPresent(Turn::stop); }

    private synchronized Optional<Turn> turn() {
        return state instanceof State.Working working ? Optional.of(working.turn()) : Optional.empty();
    }

    private State.Idle idle() throws Refused {
        return switch (state) {
            case State.Idle idle -> idle;
            case State.Opening _ -> throw new Refused(Refused.INVALID_REQUEST, "the session is still being opened");
            case State.Working _ -> throw new Refused(Refused.INVALID_REQUEST, "the agent still works on this session's last prompt");
        };
    }
}
