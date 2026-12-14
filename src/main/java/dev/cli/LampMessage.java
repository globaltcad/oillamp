package dev.cli;

import java.util.Optional;

import sprouts.Tuple;

/// One message of a conversation, as [LampConversation#transcript()] reads it and as a client
/// hands it to [LampPrompt#importing] in a [LampTranscript]: a message [to the agent][ToAgent], a
/// message [from the agent][FromAgent], or the [result][ToolResult] of a tool the agent called.
/// Each kind holds what that kind of message has, and nothing else.
///
/// A message has the same id while it is being written, in the run's [LampAgentProgress] events,
/// and afterwards, in the transcript. Two messages may have the same text and still be two
/// messages.
///
/// Ids belong to their conversation: no two messages of one conversation have the same id, on any
/// of its branches, but a message imported into another conversation keeps its id there.
///
/// There is no kind for instructions: what the agent is told to follow comes from the lamp
/// (`Lamp#useInstructions`), not from a conversation, and the model's thinking is part of the
/// [FromAgent] it led to.
public sealed interface LampMessage {

    LampId.Message id();

    /// For a message to the agent, the text as the client wrote it; for a message from the agent,
    /// what the model wrote, also when it failed after writing part of it; for a tool result, the
    /// tool's whole output, which for a failed tool is its error.
    String text();

    /// A message to the agent, from a person, a job or a client.
    /// Its constructor refuses a blank text, unless the message has files.
    ///
    /// @param files the files a client attached to it
    record ToAgent(LampId.Message id, String text, Tuple<LampFile> files) implements LampMessage {
        public ToAgent(LampId.Message id, String text) { this(id, text, Tuple.of(LampFile.class)); }
        public ToAgent {
            if (text.isBlank() && files.isEmpty()) throw new IllegalArgumentException("a message to the agent needs something to say");
        }
    }

    /// A message of the agent's: what it wrote, what it thought, and the tools it called.
    ///
    /// @param reasoning what the model thought before it, for models that show it; otherwise empty
    /// @param toolCalls the tools it called, in order
    /// @param model     the model that wrote it, as the service names it; empty when not known
    /// @param failure   why the model failed or the message was stopped, such as the model
    ///                  service's error; empty for a message complete as written
    record FromAgent(LampId.Message id, String text, String reasoning, Tuple<LampToolCall> toolCalls,
                  Optional<String> model, Optional<String> failure) implements LampMessage {
        /// A message complete as written, of an unknown model and with no reasoning shown.
        public FromAgent(LampId.Message id, String text, LampToolCall... toolCalls) {
            this(id, text, "", Tuple.of(LampToolCall.class, toolCalls), Optional.empty(), Optional.empty());
        }

        public boolean failed() { return failure.isPresent(); }
    }

    /// The result of one tool call.
    ///
    /// @param toolCallId the [LampToolCall#id()] it answers
    /// @param failed     the tool reported an error, which is the [#text()]
    /// @param files      the files the agent sent with the call, for a person to open and save
    record ToolResult(LampId.Message id, LampId.ToolCall toolCallId, String text, boolean failed, Tuple<LampFile> files) implements LampMessage {
        public ToolResult(LampId.Message id, LampId.ToolCall toolCallId, String text, boolean failed) {
            this(id, toolCallId, text, failed, Tuple.of(LampFile.class));
        }
    }
}
