package dev.agui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.cli.LampAgentProgress;
import dev.cli.LampEvent;

import sprouts.Tuple;

/// What is open of a lamp run, as an AG-UI client sees it, and the step from one of the run's
/// [LampEvent]s to the AG-UI events that tell it. A value: [#next] and [#given] return the
/// translation after, and change nothing.
///
/// A lamp run outlives an AG-UI run when the agent calls a tool the client carries out: the
/// AG-UI run ends there, and the client answers in its next run, which goes on with the same lamp
/// run. So one translation spans all the AG-UI runs of one lamp run.
///
/// The agent may call several of the client's tools in one message. The client answers them all
/// at once, but the agent waits for one call at a time, in the order it made them. So the
/// client's results are kept until the agent waits for each ([Then.Answer]).
///
/// AG-UI wants each message and tool call opened before its pieces and closed before the run
/// ends, and no empty piece of text. The agent's messages are opened with their first piece of
/// text, so that a message with only tool calls is no empty bubble, and the model's reasoning,
/// a message of its own in AG-UI, with its first piece.
///
/// @param clientTools      the names of the tools the client carries out
/// @param texts            the agent's messages opened and not closed
/// @param reasonings       the agent's messages whose reasoning is open
/// @param calls            the tool calls opened and not closed
/// @param argumentsSent    the tool calls whose arguments the client was sent in pieces
/// @param unanswered       the calls of the client's tools the agent has no result of, in order
/// @param withoutResult    every call the agent made, of any tool, that has no result yet, in order
/// @param waitingNow       the call the agent waits for now, if any
/// @param resultsInHand    the client's results that the agent has not waited for yet, by call
/// @param answeredByClient the calls the client answered, whose results it has already
record Translation(
    Set<String> clientTools,
    Set<String> texts,
    Set<String> reasonings,
    Set<String> calls,
    Set<String> argumentsSent,
    Set<String> unanswered,
    Set<String> withoutResult,
    Optional<String> waitingNow,
    Map<String, RunInput.Message.ToolResult> resultsInHand,
    Set<String> answeredByClient
) {
    private static final ObjectMapper JSON = new ObjectMapper();

    Translation {
        clientTools = Set.copyOf(clientTools);
        texts = Set.copyOf(texts);
        reasonings = Set.copyOf(reasonings);
        calls = Set.copyOf(calls);
        argumentsSent = Set.copyOf(argumentsSent);
        unanswered = Collections.unmodifiableSet(new LinkedHashSet<>(unanswered));
        withoutResult = Collections.unmodifiableSet(new LinkedHashSet<>(withoutResult));
        resultsInHand = Collections.unmodifiableMap(new LinkedHashMap<>(resultsInHand));
        answeredByClient = Set.copyOf(answeredByClient);
    }

    /// A lamp run that has not begun, in which the client carries out `clientTools`.
    static Translation of(Set<String> clientTools) {
        return new Translation(clientTools, Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Optional.empty(), Map.of(), Set.of());
    }

    /// What comes after a step.
    sealed interface Then {
        /// The AG-UI run goes on.
        record GoOn() implements Then {}

        /// The agent waits for a call whose result the client gave already: give it `result`,
        /// and the AG-UI run goes on.
        record Answer(RunInput.Message.ToolResult result) implements Then {}

        /// The agent waits for the client's results; the AG-UI run ends, and the lamp run goes on
        /// with the client's next AG-UI run.
        record AwaitingClient() implements Then {}

        /// The lamp run ended, and with it the AG-UI run.
        record RunOver() implements Then {}
    }

    /// The translation after an event, the AG-UI events that tell it, and what comes next.
    record Step(Translation after, List<AgUiEvent> events, Then then) {}

    /// The translation after the client gave `results`, and the one to give the agent now, if it
    /// waits for one of them. The others are kept until it waits for them.
    record Given(Translation after, Optional<RunInput.Message.ToolResult> answerNow) {}

    /// The calls of the client's tools that the client owes a result: those the agent has no
    /// result of, and the client gave none.
    Set<String> owedByClient() {
        Set<String> owed = new LinkedHashSet<>(unanswered);
        owed.removeAll(resultsInHand.keySet());
        return owed;
    }

    Given given(Tuple<RunInput.Message.ToolResult> results) {
        Map<String, RunInput.Message.ToolResult> inHand = new LinkedHashMap<>(resultsInHand);
        for (RunInput.Message.ToolResult result : results)
            if (unanswered.contains(result.toolCallId())) inHand.put(result.toolCallId(), result);
        Translation after = new Translation(clientTools, texts, reasonings, calls, argumentsSent, unanswered, withoutResult, waitingNow,
                inHand, answeredByClient);
        if (waitingNow.isEmpty() || !inHand.containsKey(waitingNow.get())) return new Given(after, Optional.empty());
        RunInput.Message.ToolResult now = inHand.get(waitingNow.get());
        return new Given(after.handedOver(now), Optional.of(now));
    }

    /// The same translation, with `result` given to the agent.
    private Translation handedOver(RunInput.Message.ToolResult result) {
        String call = result.toolCallId();
        Map<String, RunInput.Message.ToolResult> inHand = new LinkedHashMap<>(resultsInHand);
        inHand.remove(call);
        return new Translation(clientTools, texts, reasonings, calls, argumentsSent, minus(unanswered, call), minus(withoutResult, call), Optional.empty(),
                inHand, plus(answeredByClient, call));
    }

    /// @param threadId the AG-UI run's thread
    /// @param runId    the AG-UI run's id
    Step next(LampEvent event, String threadId, String runId) {
        return switch (event) {
            case LampEvent.RunProgress progress -> next(progress.progress(), threadId, runId);
            case LampEvent.RunFinished finished -> ended(finished, threadId, runId);
            default -> unchanged();
        };
    }

    private Step next(LampAgentProgress progress, String threadId, String runId) {
        return switch (progress) {
            case LampAgentProgress.MessageFromAgentText text -> text.delta().isEmpty() ? unchanged() : texted(text.messageId().value(), text.delta());
            case LampAgentProgress.ReasoningText reasoning -> reasoning.delta().isEmpty() ? unchanged()
                    : reasoned(reasoning.messageId().value(), reasoning.delta());
            case LampAgentProgress.MessageFromAgentEnded ended -> {
                String id = ended.messageId().value();
                List<AgUiEvent> events = new ArrayList<>(closeReasoning(id));
                if (texts.contains(id)) events.add(new AgUiEvent.TextMessageEnd(id));
                yield goOn(open(minus(texts, id), minus(reasonings, id), calls, argumentsSent), events);
            }
            case LampAgentProgress.ToolCallStarted started -> {
                String id = started.toolCallId().value();
                Translation after = open(texts, reasonings, plus(calls, id), argumentsSent);
                after = after.withUnanswered(clientTools.contains(started.toolName()) ? plus(unanswered, id) : unanswered, plus(withoutResult, id));
                yield goOn(after, List.of(new AgUiEvent.ToolCallStart(id, started.toolName(), started.messageId().value())));
            }
            case LampAgentProgress.ToolCallArguments arguments -> arguments.delta().isEmpty() ? unchanged()
                    : goOn(open(texts, reasonings, calls, plus(argumentsSent, arguments.toolCallId().value())),
                            List.of(new AgUiEvent.ToolCallArgs(arguments.toolCallId().value(), arguments.delta())));
            case LampAgentProgress.ToolCallEnded ended -> {
                String id = ended.call().id().value();
                List<AgUiEvent> events = new ArrayList<>();
                if (!argumentsSent.contains(id)) events.add(new AgUiEvent.ToolCallArgs(id, ended.call().argumentsJson()));
                events.add(new AgUiEvent.ToolCallEnd(id));
                yield goOn(open(texts, reasonings, minus(calls, id), minus(argumentsSent, id)), events);
            }
            case LampAgentProgress.ClientToolWaiting waiting -> {
                String call = waiting.toolCallId().value();
                Optional<RunInput.Message.ToolResult> inHand = Optional.ofNullable(resultsInHand.get(call));
                if (inHand.isPresent()) yield new Step(handedOver(inHand.get()), List.of(), new Then.Answer(inHand.get()));
                // AG-UI ends the run here; the client's next run brings the results.
                Translation after = open(Set.of(), Set.of(), Set.of(), Set.of()).waitingFor(call);
                yield new Step(after, append(closeAll(), new AgUiEvent.RunFinished(threadId, runId, List.copyOf(withoutResult))), new Then.AwaitingClient());
            }
            case LampAgentProgress.ToolResult result -> {
                String call = result.toolCallId().value();
                Translation after = withUnanswered(minus(unanswered, call), minus(withoutResult, call));
                if (waitingNow.filter(call::equals).isPresent()) after = after.waitingFor(Optional.empty());
                // The client has its own message with its answer; a second one would show twice. And
                // when the client did not answer in time, AG-UI leaves the call without a result:
                // only the client may give one.
                yield answeredByClient.contains(call) || unanswered.contains(call) ? goOn(after, List.of())
                        : goOn(after, List.of(new AgUiEvent.ToolCallResult(result.messageId().value(), call, result.text(), result.files())));
            }
            case LampAgentProgress.StateChanged changed -> {
                try {
                    yield goOn(this, List.of(new AgUiEvent.StateSnapshot(JSON.readTree(changed.stateJson()))));
                } catch (JacksonException notJson) {
                    yield unchanged();
                }
            }
            // Not shown to AG-UI clients yet; the call's result has each subagent's report.
            case LampAgentProgress.ConversationOpened _, LampAgentProgress.Retrying _, LampAgentProgress.MessageToAgent _,
                 LampAgentProgress.MessageFromAgentStarted _, LampAgentProgress.SubagentsChanged _ -> unchanged();
        };
    }

    private Step texted(String id, String delta) {
        List<AgUiEvent> events = new ArrayList<>();
        if (!texts.contains(id)) events.add(new AgUiEvent.TextMessageStart(id));
        events.add(new AgUiEvent.TextMessageContent(id, delta));
        return goOn(open(plus(texts, id), reasonings, calls, argumentsSent), events);
    }

    private Step reasoned(String id, String delta) {
        String reasoning = reasoningId(id);
        List<AgUiEvent> events = new ArrayList<>();
        if (!reasonings.contains(id)) {
            events.add(new AgUiEvent.ReasoningStart(reasoning));
            events.add(new AgUiEvent.ReasoningMessageStart(reasoning));
        }
        events.add(new AgUiEvent.ReasoningMessageContent(reasoning, delta));
        return goOn(open(texts, plus(reasonings, id), calls, argumentsSent), events);
    }

    /// The last events of the AG-UI run, for the lamp run's end.
    private Step ended(LampEvent.RunFinished finished, String threadId, String runId) {
        Translation over = new Translation(clientTools, Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Optional.empty(), Map.of(),
                answeredByClient);
        return switch (finished.outcome()) {
            case FINISHED -> new Step(over, append(closeAll(), new AgUiEvent.RunFinished(threadId, runId, List.of())), new Then.RunOver());
            // AG-UI counts a limit the server enforces among the reasons a run is stopped.
            case CANCELLED, TIMED_OUT -> new Step(over, append(closeAll(), new AgUiEvent.RunCancelled(threadId, runId)), new Then.RunOver());
            // RUN_ERROR closes whatever is open.
            case FAILED, INTERRUPTED, CONFLICT -> new Step(over, List.of(new AgUiEvent.RunError(
                    finished.answer().isBlank() ? "the run ended " + finished.outcome().name().toLowerCase(Locale.ROOT).replace('_', ' ')
                            : finished.answer(),
                    finished.outcome().name())), new Then.RunOver());
        };
    }

    /// The events that close everything open.
    List<AgUiEvent> closeAll() {
        List<AgUiEvent> events = new ArrayList<>();
        for (String id : reasonings) events.addAll(closeReasoning(id));
        for (String id : texts) events.add(new AgUiEvent.TextMessageEnd(id));
        for (String id : calls) events.add(new AgUiEvent.ToolCallEnd(id));
        return events;
    }

    private List<AgUiEvent> closeReasoning(String messageId) {
        if (!reasonings.contains(messageId)) return List.of();
        String reasoning = reasoningId(messageId);
        return List.of(new AgUiEvent.ReasoningMessageEnd(reasoning), new AgUiEvent.ReasoningEnd(reasoning));
    }

    /// The id of the reasoning before the agent's message `messageId`: a message of its own in
    /// AG-UI, which the conversation keeps inside the agent's message.
    static String reasoningId(String messageId) { return messageId + "-reasoning"; }

    private Step unchanged() { return goOn(this, List.of()); }

    private static Step goOn(Translation after, List<AgUiEvent> events) { return new Step(after, events, new Then.GoOn()); }

    /// The same translation, with other items open.
    private Translation open(Set<String> texts, Set<String> reasonings, Set<String> calls, Set<String> argumentsSent) {
        return new Translation(clientTools, texts, reasonings, calls, argumentsSent, unanswered, withoutResult, waitingNow, resultsInHand, answeredByClient);
    }

    private Translation withUnanswered(Set<String> unanswered, Set<String> withoutResult) {
        return new Translation(clientTools, texts, reasonings, calls, argumentsSent, unanswered, withoutResult, waitingNow, resultsInHand, answeredByClient);
    }

    private Translation waitingFor(String call) { return waitingFor(Optional.of(call)); }

    private Translation waitingFor(Optional<String> call) {
        return new Translation(clientTools, texts, reasonings, calls, argumentsSent, unanswered, withoutResult, call, resultsInHand, answeredByClient);
    }

    private static List<AgUiEvent> append(List<AgUiEvent> events, AgUiEvent last) {
        List<AgUiEvent> all = new ArrayList<>(events);
        all.add(last);
        return all;
    }

    private static Set<String> plus(Set<String> set, String element) {
        Set<String> more = new LinkedHashSet<>(set);
        more.add(element);
        return more;
    }

    private static Set<String> minus(Set<String> set, String element) {
        Set<String> less = new LinkedHashSet<>(set);
        less.remove(element);
        return less;
    }
}
