package dev.cli;

import java.time.Instant;
import java.util.Optional;

import sprouts.Tuple;

/// What the agent did during a run, as pi reports it, carried by [LampEvent.RunProgress].
///
/// The events give every message and tool call the id it keeps in the conversation
/// ([LampMessage#id()], [LampToolCall#id()]), so that a client can draw each one as it is written,
/// and find it again in [LampConversation#transcript()].
///
/// In one run: [ConversationOpened] once; then the prompt's message, whole, as [MessageToAgent];
/// then per message from the agent, [MessageFromAgentStarted], [ReasoningText] and
/// [MessageFromAgentText] pieces, a [ToolCallStarted], [ToolCallArguments] pieces and a
/// [ToolCallEnded] for each tool it calls, and [MessageFromAgentEnded]; and for each of those
/// calls, once the tool is done, a [ToolResult]. A tool the client provides has a
/// [ClientToolWaiting] before its result. A [StateChanged] follows each change the agent makes to
/// the conversation's shared state. While the agent's `spawn_agents` tool runs, a
/// [SubagentsChanged] follows each change of its subagents.
///
/// Every piece of a message from the agent comes after its [MessageFromAgentStarted] and before
/// its [MessageFromAgentEnded]; every piece of a call after its [ToolCallStarted] and before its
/// [ToolCallEnded].
public sealed interface LampAgentProgress {
    /// The conversation the run happens in.
    record ConversationOpened(LampId.Conversation.Full conversationId) implements LampAgentProgress {}
    /// A request to the model failed, and it is tried again: by pi, or by oillamp, which tells the agent
    /// about the error and asks it to go on.
    ///
    /// @param attempt the try this is, from 1
    /// @param most    the tries made before the run fails
    /// @param why     what the model service said
    record Retrying(int attempt, int most, String why) implements LampAgentProgress {}

    // ─── the messages, by their ids ──────────────────────────────────────────────────────

    /// The agent was given the prompt's message, the [LampMessage.ToAgent] `messageId`.
    ///
    /// @param files the files attached to it
    record MessageToAgent(LampId.Message messageId, String text, Tuple<LampFile> files) implements LampAgentProgress {
        public MessageToAgent(LampId.Message messageId, String text) { this(messageId, text, Tuple.of(LampFile.class)); }
    }
    /// The agent begins a message, the [LampMessage.FromAgent] `messageId`.
    record MessageFromAgentStarted(LampId.Message messageId) implements LampAgentProgress {}
    /// Part of a message's text. The parts, joined, are the message's [LampMessage#text()].
    record MessageFromAgentText(LampId.Message messageId, String delta) implements LampAgentProgress {}
    /// Part of what the model thought before its message `messageId`, for models that show it.
    /// The parts, joined, are the message's [LampMessage.FromAgent#reasoning()].
    record ReasoningText(LampId.Message messageId, String delta) implements LampAgentProgress {}
    /// A message from the agent is complete. Its text is what its [MessageFromAgentText] pieces
    /// said, also when it failed. The last one of a run is the run's answer.
    ///
    /// @param failure why the model failed, or that the message was stopped; empty when the
    ///                message is complete as written. It is not part of the message's text
    /// @param model   the model that wrote it, as the service names it, such as
    ///                `azure/gpt-6.1-sol`; empty when pi did not say
    record MessageFromAgentEnded(LampId.Message messageId, Optional<String> failure, Optional<String> model) implements LampAgentProgress {}
    /// The agent's message `messageId` calls a tool.
    record ToolCallStarted(LampId.ToolCall toolCallId, String toolName, LampId.Message messageId) implements LampAgentProgress {}
    /// Part of a tool call's arguments, as the agent writes them: pieces of JSON text, not JSON
    /// values. Joined, they are the call's [LampToolCall#argumentsJson()].
    record ToolCallArguments(LampId.ToolCall toolCallId, String delta) implements LampAgentProgress {}
    /// A tool call is complete, and the tool is carried out next.
    ///
    /// @param messageId the agent's message that calls it
    /// @param call      the call, whole, as the message keeps it in [LampConversation#transcript()]
    record ToolCallEnded(LampId.Message messageId, LampToolCall call) implements LampAgentProgress {}
    /// The agent called a tool the client provides ([LampClientTool]), and waits for a client to
    /// answer with `LampRunHandle#answerToolCall` or `Lamp#answerToolCall`. The run goes on while
    /// it waits: the agent works on nothing else, other runs wait behind it, and the time counts
    /// towards `schedule.max_run_minutes`. [LampEvent.AgentStatus] names the call until it is
    /// answered, so that a program that joins the session later finds it.
    ///
    /// @param answerBy when the agent stops waiting and is told the client did not answer: the time
    ///                 given with the tools, or the end of the run's time, whichever comes first
    record ClientToolWaiting(LampId.ToolCall toolCallId, String toolName, Instant answerBy) implements LampAgentProgress {}
    /// A tool call has its result, a message of its own in the conversation.
    ///
    /// @param messageId  the result's own id, which is not the call's
    /// @param toolCallId the call it answers
    /// @param text       the tool's whole output, also when it is long
    /// @param failed     the tool reported an error, or the client answered that it failed, or did
    ///                   not answer in time
    /// @param files      the files the agent sent with the call, which `Lamp#openFile` reads
    record ToolResult(LampId.Message messageId, LampId.ToolCall toolCallId, String text, boolean failed,
                      Tuple<LampFile> files) implements LampAgentProgress {
        public ToolResult(LampId.Message messageId, LampId.ToolCall toolCallId, String text, boolean failed) {
            this(messageId, toolCallId, text, failed, Tuple.of(LampFile.class));
        }
    }
    /// The agent changed the conversation's shared state.
    ///
    /// @param stateJson the whole state as it is now, as JSON text
    record StateChanged(String stateJson) implements LampAgentProgress {}
    /// The subagents of the agent's `spawn_agents` call `toolCallId` changed: one started, used a
    /// tool, answered or ended. Each event names all of the call's subagents as they are now, so
    /// the last one is all a client needs. They come after the call's [ToolCallEnded] and before
    /// its [ToolResult], which has each subagent's report.
    record SubagentsChanged(LampId.ToolCall toolCallId, Tuple<LampSubagent> subagents) implements LampAgentProgress {}
}
