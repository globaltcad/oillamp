package dev.lamp;

import java.time.Instant;
import java.util.Optional;

/// What the agent did during a run, as pi reports it, carried by [LampEvent.RunProgress].
///
/// The events give every message and tool call the id it keeps in the conversation
/// ([LampMessage#id()], [LampToolCall#id()]), so that a client can draw each one as it is written,
/// and find it again in [Lamp#transcript].
///
/// In one run: [Opened] once; then the question, whole, as [QuestionAsked]; then per answer of
/// the agent's, [AnswerOpened], [ReasoningText] and [AnswerText] pieces, a [ToolCallOpened],
/// [ToolCallArguments] pieces and a [ToolCallClosed]
/// for each tool it calls, and [AnswerClosed]; and for each of those calls, once the tool is done,
/// a [ToolResult]. A tool the client provides has a [ClientToolWaiting] before its result. A
/// [StateChanged] follows each change the agent makes to the conversation's shared state.
///
/// Every piece of an answer comes after its [AnswerOpened] and before its [AnswerClosed]; every
/// piece of a call after its [ToolCallOpened] and before its [ToolCallClosed].
public sealed interface LampAgentProgress {
    /// The conversation the run happens in.
    record Opened(String conversation) implements LampAgentProgress {}
    /// A request to the model failed, and pi tries it again.
    ///
    /// @param attempt the try this is, from 1
    /// @param most    the tries pi makes before the run fails
    /// @param why     what the model service said
    record Retrying(int attempt, int most, String why) implements LampAgentProgress {}

    // ─── the messages, by their ids ──────────────────────────────────────────────────────

    /// The agent was given the run's question, the [LampMessage.Question] `messageId`.
    record QuestionAsked(String messageId, String text) implements LampAgentProgress {}
    /// The agent begins an answer, the [LampMessage.Answer] `messageId`.
    record AnswerOpened(String messageId) implements LampAgentProgress {}
    /// Part of an answer's text. The parts, joined, are the answer's [LampMessage#text()].
    record AnswerText(String messageId, String delta) implements LampAgentProgress {}
    /// Part of what the model thought before the answer `messageId`, for models that show it.
    /// The parts, joined, are the answer's [LampMessage.Answer#reasoning()].
    record ReasoningText(String messageId, String delta) implements LampAgentProgress {}
    /// An answer is complete. Its text is what its [AnswerText] pieces said, also when it failed.
    /// The last answer of a run is what the run answered.
    ///
    /// @param failure why the model failed, or that the answer was stopped; empty when the answer
    ///                is complete as written. It is not part of the answer's text
    /// @param model   the model that wrote it, as the service names it, such as
    ///                `azure/gpt-6.1-sol`; empty when pi did not say
    record AnswerClosed(String messageId, Optional<String> failure, Optional<String> model) implements LampAgentProgress {}
    /// The agent's answer `messageId` calls a tool.
    record ToolCallOpened(String toolCallId, String toolName, String messageId) implements LampAgentProgress {}
    /// Part of a tool call's arguments, as the agent writes them: pieces of JSON text, not JSON
    /// values. Joined, they are the call's [LampToolCall#argumentsJson()].
    record ToolCallArguments(String toolCallId, String delta) implements LampAgentProgress {}
    /// A tool call is complete, and the tool is carried out next.
    ///
    /// @param messageId the answer that calls it
    /// @param call      the call, whole, as the answer keeps it in [Lamp#transcript]
    record ToolCallClosed(String messageId, LampToolCall call) implements LampAgentProgress {}
    /// The agent called a tool the client provides ([LampClientTool]), and waits for a client to
    /// answer with [LampRunHandle#answerToolCall] or [Lamp#answerToolCall]. The run goes on while
    /// it waits: the agent works on nothing else, other runs wait behind it, and the time counts
    /// towards `schedule.max_run_minutes`. [LampEvent.AgentStatus] names the call until it is
    /// answered, so that a program that joins the session later finds it.
    ///
    /// @param answerBy when the agent stops waiting and is told the client did not answer: the time
    ///                 given with the tools, or the end of the run's time, whichever comes first
    record ClientToolWaiting(String toolCallId, String toolName, Instant answerBy) implements LampAgentProgress {}
    /// A tool call has its result, a message of its own in the conversation.
    ///
    /// @param messageId  the result's own id, which is not the call's
    /// @param toolCallId the call it answers
    /// @param text       the tool's whole output, also when it is long
    /// @param failed     the tool reported an error, or the client answered that it failed, or did
    ///                   not answer in time
    record ToolResult(String messageId, String toolCallId, String text, boolean failed) implements LampAgentProgress {}
    /// The agent changed the conversation's shared state.
    ///
    /// @param stateJson the whole state as it is now, as JSON text
    record StateChanged(String stateJson) implements LampAgentProgress {}
}
