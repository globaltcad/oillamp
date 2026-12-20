package dev.agui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.cli.LampAgentProgress;
import dev.cli.LampId;
import dev.cli.LampMessage;
import dev.cli.LampToolCall;

import sprouts.Tuple;

/// The messages of a thread while a run writes into it, for clients that open the thread
/// meanwhile: those that are finished, whole, and the events of the one that is not.
///
/// A message of the agent's is finished when it has ended and each tool it calls has its result.
/// The agent writes one message at a time, and begins the next when the one before is finished, so
/// at most one is unfinished.
///
/// They are put together from the run's events rather than read from the conversation's file: the
/// agent writes a message to its file at about the time its event arrives, so the two would not
/// always agree on which messages are finished.
///
/// Mutable, and guarded by the [RunFeed] it belongs to: a long answer arrives in thousands of
/// pieces, and a copy of it for each would be costly.
final class RunMessages {

    /// The message of the agent's that is not finished.
    private static final class Unfinished {
        final LampId.Message id;
        final StringBuilder reasoning = new StringBuilder();
        final StringBuilder text = new StringBuilder();
        final List<LampToolCall> calls = new ArrayList<>();
        final Map<LampId.ToolCall, LampMessage.ToolResult> results = new LinkedHashMap<>();
        /// What clients were sent of it and of its tools' results.
        final List<AgUiEvent> events = new ArrayList<>();
        boolean ended;

        Unfinished(LampId.Message id) { this.id = id; }

        boolean isFinished() { return ended && calls.stream().allMatch(call -> results.containsKey(call.id())); }
    }

    private final List<LampMessage> finished;
    private Optional<Unfinished> unfinished = Optional.empty();
    /// The message the agent is to answer, until it reports that it was given it: a run that waits
    /// behind others has not begun, and a client that opens its thread is shown the message.
    private Optional<LampMessage.ToAgent> waiting;

    /// @param before  the messages before the one the run answers
    /// @param waiting the message the run answers, when its id is known
    RunMessages(Iterable<LampMessage> before, Optional<LampMessage.ToAgent> waiting) {
        finished = new ArrayList<>();
        before.forEach(finished::add);
        this.waiting = waiting;
    }

    /// The agent is to answer `message` next.
    void next(LampMessage.ToAgent message) { waiting = Optional.of(message); }

    /// Takes in what the agent did, and the `events` that told clients.
    void add(LampAgentProgress progress, List<AgUiEvent> events) {
        switch (progress) {
            case LampAgentProgress.MessageToAgent asked -> {
                waiting = Optional.empty();
                finished.add(new LampMessage.ToAgent(asked.messageId(), asked.text(), asked.files()));
            }
            case LampAgentProgress.MessageFromAgentStarted started -> {
                finish();
                unfinished = Optional.of(new Unfinished(started.messageId()));
            }
            case LampAgentProgress.ReasoningText piece -> unfinished.ifPresent(message -> message.reasoning.append(piece.delta()));
            case LampAgentProgress.MessageFromAgentText piece -> unfinished.ifPresent(message -> message.text.append(piece.delta()));
            case LampAgentProgress.ToolCallEnded ended -> unfinished.ifPresent(message -> message.calls.add(ended.call()));
            case LampAgentProgress.MessageFromAgentEnded _ -> unfinished.ifPresent(message -> message.ended = true);
            case LampAgentProgress.ToolResult result -> unfinished.ifPresent(message -> message.results.put(result.toolCallId(),
                    new LampMessage.ToolResult(result.messageId(), result.toolCallId(), result.text(), result.failed(), result.files())));
            case LampAgentProgress.ConversationOpened _, LampAgentProgress.Retrying _, LampAgentProgress.ToolCallStarted _,
                 LampAgentProgress.ToolCallArguments _, LampAgentProgress.ClientToolWaiting _, LampAgentProgress.StateChanged _,
                 LampAgentProgress.SubagentsChanged _ -> { }
        }
        unfinished.ifPresent(message -> events.stream().filter(AgUiEvent::isOfAMessage).forEach(message.events::add));
        if (unfinished.filter(Unfinished::isFinished).isPresent()) finish();
    }

    /// Takes in the results a client gave. The agent's own report of each follows, with the id the
    /// conversation keeps it under.
    void add(Tuple<RunInput.Message.ToolResult> results) {
        unfinished.ifPresent(message -> {
            for (RunInput.Message.ToolResult result : results) {
                LampId.ToolCall call = new LampId.ToolCall(result.toolCallId());
                if (message.calls.stream().anyMatch(made -> made.id().equals(call)))
                    message.results.putIfAbsent(call, new LampMessage.ToolResult(new LampId.Message(result.id()), call, result.text(), result.failed()));
            }
        });
    }

    private void finish() {
        unfinished.ifPresent(message -> finished.addAll(whole(message)));
        unfinished = Optional.empty();
    }

    private static List<LampMessage> whole(Unfinished message) {
        List<LampMessage> whole = new ArrayList<>();
        whole.add(new LampMessage.FromAgent(message.id, message.text.toString(), message.reasoning.toString(),
                Tuple.of(LampToolCall.class, message.calls), Optional.empty(), Optional.empty()));
        whole.addAll(message.results.values());
        return whole;
    }

    /// What a client that opens the thread is sent: a snapshot of the finished messages, and the
    /// events of the unfinished one, from its beginning.
    ///
    /// The results a client gave count at once, so that a message whose calls all have one is in
    /// the snapshot, although the agent has not reported them yet.
    List<AgUiEvent> events() {
        List<LampMessage> snapshot = new ArrayList<>(finished);
        waiting.ifPresent(snapshot::add);
        Optional<Unfinished> written = unfinished.filter(message -> !message.isFinished());
        if (written.isEmpty()) unfinished.ifPresent(message -> snapshot.addAll(whole(message)));
        List<AgUiEvent> events = new ArrayList<>();
        events.add(new AgUiEvent.MessagesSnapshot(snapshot, written.filter(message -> !message.reasoning.isEmpty())
                .map(message -> Translation.reasoningId(message.id.value()))));
        written.ifPresent(message -> events.addAll(message.events));
        return events;
    }
}
