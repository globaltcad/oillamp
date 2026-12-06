package dev.lamp;

import java.util.Optional;

import sprouts.Tuple;

/// One message of a conversation, as [Lamp#transcript] reads it and as a client hands it to
/// [LampPrompt#importing] in a [LampTranscript]: a [Question] to the agent, an [Answer] of the
/// agent's, or the [ToolResult] of a tool an answer called. Each kind holds what that kind of
/// message has, and nothing else.
///
/// A message has the same id while it is being written, in the run's [LampAgentProgress] events,
/// and afterwards, in the transcript. Two messages may have the same text and still be two
/// messages.
///
/// Ids belong to their conversation: no two messages of one conversation have the same id, on any
/// of its branches, but a message imported into another conversation keeps its id there.
///
/// There is no kind for instructions: what the agent is told to follow comes from the lamp
/// ([Lamp#useInstructions]), not from a conversation, and the model's thinking is part of the
/// [Answer] it led to.
public sealed interface LampMessage {

    /// 1 to 256 characters, without spaces or control characters. Lamp gives each message one,
    /// unless the client gave its question one with [LampPrompt#withMessageId].
    String id();

    /// For a question, the text as the client wrote it; for an answer, what the model wrote, also
    /// when it failed after writing part of it; for a tool result, the tool's whole output, which
    /// for a failed tool is its error.
    String text();

    /// A question or other message to the agent, from a person, a job or a client.
    ///
    /// @throws IllegalArgumentException for an id a message cannot have, or a blank text
    record Question(String id, String text) implements LampMessage {
        public Question {
            InternalJsonTextUtil.requireId(id, "a message");
            if (text.isBlank()) throw new IllegalArgumentException("a question needs something to ask");
        }
    }

    /// A message of the agent's: what it wrote, what it thought, and the tools it called.
    ///
    /// @param reasoning what the model thought before it, for models that show it; otherwise empty
    /// @param toolCalls the tools it called, in order
    /// @param model     the model that wrote it, as the service names it; empty when not known
    /// @param failure   why the model failed or the answer was stopped, such as the model
    ///                  service's error; empty for an answer complete as written
    /// @throws IllegalArgumentException for an id a message cannot have
    record Answer(String id, String text, String reasoning, Tuple<LampToolCall> toolCalls,
                  Optional<String> model, Optional<String> failure) implements LampMessage {
        public Answer {
            InternalJsonTextUtil.requireId(id, "a message");
        }

        /// An answer complete as written, of an unknown model and with no reasoning shown.
        public Answer(String id, String text, LampToolCall... toolCalls) {
            this(id, text, "", Tuple.of(LampToolCall.class, toolCalls), Optional.empty(), Optional.empty());
        }

        public boolean failed() { return failure.isPresent(); }
    }

    /// The result of one tool call.
    ///
    /// @param toolCallId the [LampToolCall#id()] it answers
    /// @param failed     the tool reported an error, which is the [#text()]
    /// @throws IllegalArgumentException for an id a message or a tool call cannot have
    record ToolResult(String id, String toolCallId, String text, boolean failed) implements LampMessage {
        public ToolResult {
            InternalJsonTextUtil.requireId(id, "a message");
            InternalJsonTextUtil.requireId(toolCallId, "a tool call");
        }
    }
}
