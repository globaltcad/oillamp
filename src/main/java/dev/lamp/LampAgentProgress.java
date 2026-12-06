package dev.lamp;

import java.time.Instant;
import java.util.Optional;

/// What the agent did during a run, as pi reports it, carried by [LampEvent.RunProgress].
///
/// Two sets of events describe the same run, while programs move from the first to the second:
///
/// - [Said], [Thought], [Answered], [ToolStarted] and [ToolFinished] describe what the agent
///   wrote and did, without saying which message each piece belongs to.
/// - The message events give every message and tool call the id it keeps in the conversation
///   ([LampMessage#id()], [LampToolCall#id()]), so that a client can draw each one as it is
///   written, and find it again in [Lamp#transcript]. They replace the first set, which goes once
///   no program uses it any more.
///
/// In one run: [Opened] once; then the question, as [MessageOpened] with
/// [USER][LampMessageRole#USER], [MessageText] and [MessageClosed]; then per message of the
/// agent's, [MessageOpened] with [ASSISTANT][LampMessageRole#ASSISTANT], [ReasoningText] and
/// [MessageText] pieces, a [ToolCallOpened], [ToolCallArguments] pieces and a [ToolCallClosed]
/// for each tool it calls, and [MessageClosed]; and for each of those calls, once the tool is done,
/// a [ToolResult]. A tool the client provides has a [ClientToolWaiting] before its result. A
/// [StateChanged] follows each change the agent makes to the conversation's shared state.
///
/// Every piece of a message comes after its [MessageOpened] and before its [MessageClosed]; every
/// piece of a call after its [ToolCallOpened] and before its [ToolCallClosed].
public sealed interface LampAgentProgress {
    /// The conversation the run happens in.
    record Opened(String conversation) implements LampAgentProgress {}
    /// Part of the agent's message. The parts, joined, are the text [Answered] reports.
    record Said(String text) implements LampAgentProgress {}
    /// Part of the model's thinking, for models that show it.
    record Thought(String text) implements LampAgentProgress {}
    /// A message of the agent's is complete. The last one of a run is its answer.
    ///
    /// @param text   the message; when it failed, the error
    /// @param failed the model failed, or the message was stopped
    /// @param model  the model that wrote it, or failed to, as the service names it, such as
    ///               `azure/gpt-6.1-sol`; empty when pi did not say
    record Answered(String text, boolean failed, Optional<String> model) implements LampAgentProgress {}
    /// A tool call began.
    ///
    /// @param call  the id the matching [ToolFinished] has
    /// @param input what the tool was given, as the agent wrote it: the command for `bash`, the
    ///              path for the file tools, otherwise the arguments as JSON
    record ToolStarted(String call, String tool, String input) implements LampAgentProgress {
        /// [#input] on one line, its line breaks shown as " ⏎ ", at most 160 characters.
        public String summary() { return InternalToolSummaryUtil.summaryOf(input); }
    }
    /// A tool call ended.
    ///
    /// @param failed the tool reported an error
    /// @param output the first 4,000 characters of the output
    record ToolFinished(String call, boolean failed, String output) implements LampAgentProgress {}
    /// A request to the model failed, and pi tries it again.
    ///
    /// @param attempt the try this is, from 1
    /// @param most    the tries pi makes before the run fails
    /// @param why     what the model service said
    record Retrying(int attempt, int most, String why) implements LampAgentProgress {}

    // ─── the messages, by their ids ──────────────────────────────────────────────────────

    /// A message begins: the run's question, or a message of the agent's.
    record MessageOpened(String messageId, LampMessageRole role) implements LampAgentProgress {}
    /// Part of a message's text. The parts, joined, are the message's [LampMessage#text()].
    record MessageText(String messageId, String delta) implements LampAgentProgress {}
    /// Part of what the model thought before the message `messageId`, for models that show it.
    /// The parts, joined, are the message's [LampMessage#reasoning()].
    record ReasoningText(String messageId, String delta) implements LampAgentProgress {}
    /// A message is complete. Its text is what its [MessageText] pieces said, also when it failed.
    ///
    /// @param error why the model failed, or that the message was stopped; empty when the message
    ///              is complete as written. It is not part of the message's text
    /// @param model the model that wrote an answer, as the service names it; empty for a question,
    ///              and when pi did not say
    record MessageClosed(String messageId, Optional<String> error, Optional<String> model) implements LampAgentProgress {}
    /// The agent's message `messageId` calls a tool.
    record ToolCallOpened(String toolCallId, String toolName, String messageId) implements LampAgentProgress {}
    /// Part of a tool call's arguments, as the agent writes them: pieces of JSON text, not JSON
    /// values. Joined, they are [ToolCallClosed#argumentsJson()].
    record ToolCallArguments(String toolCallId, String delta) implements LampAgentProgress {}
    /// A tool call is complete, and the tool is carried out next.
    ///
    /// @param argumentsJson the arguments, whole, as a JSON object
    record ToolCallClosed(String toolCallId, String argumentsJson) implements LampAgentProgress {}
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
    /// @param text       the tool's whole output
    /// @param failed     the tool reported an error, or the client answered that it failed, or did
    ///                   not answer in time
    record ToolResult(String messageId, String toolCallId, String text, boolean failed) implements LampAgentProgress {}
    /// The agent changed the conversation's shared state.
    ///
    /// @param stateJson the whole state as it is now, as JSON text
    record StateChanged(String stateJson) implements LampAgentProgress {}
}
