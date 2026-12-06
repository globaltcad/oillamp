package dev.lamp;

import java.util.Optional;

import sprouts.Tuple;

/// One message of a conversation, as [Lamp#transcript] reads it and as a client hands it to
/// [LampPrompt#importing] in a [LampTranscript].
///
/// A message has the same id while it is being written, in the run's
/// [LampAgentProgress] events, and afterwards, in the transcript. Two messages may have the same
/// text and still be two messages.
///
/// Ids belong to their conversation: no two messages of one conversation have the same id, on any
/// of its branches, but a message imported into another conversation keeps its id there.
///
/// @param id         1 to 256 characters, without spaces or control characters. Lamp gives each
///                   message one, unless the client gave its question one with
///                   [LampPrompt#withMessageId]
/// @param role       who wrote it
/// @param text       for a question, the text as the client wrote it; for an answer, what the
///                   model wrote, also when it failed after writing part of it; for a tool result,
///                   the tool's whole output, which for a failed tool is its error
/// @param reasoning  for an answer, what the model thought before it, for models that show it;
///                   otherwise empty
/// @param toolCalls  for an answer, the tools it called, in order; otherwise empty
/// @param toolCallId for a tool result, the [LampToolCall#id()] it answers; otherwise empty
/// @param failed     for an answer, the model failed or was stopped; for a tool result, the tool
///                   reported an error; for a question, false
/// @param error      for a failed answer, why it failed, such as the model service's error;
///                   otherwise empty
/// @param model      for an answer, the model that wrote it, as the service names it; otherwise
///                   empty, and empty for an answer whose model is not known
public record LampMessage(
    String id,
    LampMessageRole role,
    String text,
    String reasoning,
    Tuple<LampToolCall> toolCalls,
    Optional<String> toolCallId,
    boolean failed,
    Optional<String> error,
    Optional<String> model
) {
    /// @throws IllegalArgumentException for an id a message cannot have, or a field its role has
    ///                                  no use for: tool calls or a model outside an answer,
    ///                                  reasoning outside an answer, a tool call id outside a
    ///                                  tool result, an error outside a failed answer, a failed
    ///                                  question, or a blank question
    public LampMessage {
        InternalJsonTextUtil.requireId(id, "a message");
        switch (role) {
            case USER -> {
                if (text.isBlank()) throw new IllegalArgumentException("a question needs something to ask");
                if (failed) throw new IllegalArgumentException("a question cannot fail");
            }
            case ASSISTANT -> { }
            case TOOL -> {
                if (toolCallId.isEmpty()) throw new IllegalArgumentException("a tool result must name the tool call it answers");
            }
        }
        if (role != LampMessageRole.ASSISTANT && !toolCalls.isEmpty())
            throw new IllegalArgumentException("only an answer calls tools");
        if (role != LampMessageRole.ASSISTANT && !reasoning.isEmpty())
            throw new IllegalArgumentException("only an answer has reasoning");
        if (role != LampMessageRole.ASSISTANT && model.isPresent())
            throw new IllegalArgumentException("only an answer has a model");
        if (role != LampMessageRole.TOOL && toolCallId.isPresent())
            throw new IllegalArgumentException("only a tool result answers a tool call");
        if (error.isPresent() && !(role == LampMessageRole.ASSISTANT && failed))
            throw new IllegalArgumentException("only a failed answer has an error");
    }

    /// A question to the agent.
    public static LampMessage user(String id, String text) {
        return new LampMessage(id, LampMessageRole.USER, text, "", Tuple.of(LampToolCall.class),
                               Optional.empty(), false, Optional.empty(), Optional.empty());
    }

    /// An answer of the agent's, which may call tools.
    public static LampMessage assistant(String id, String text, LampToolCall... toolCalls) {
        return new LampMessage(id, LampMessageRole.ASSISTANT, text, "", Tuple.of(LampToolCall.class, toolCalls),
                               Optional.empty(), false, Optional.empty(), Optional.empty());
    }

    /// The result of the tool call `toolCallId`.
    public static LampMessage toolResult(String id, String toolCallId, String text, boolean failed) {
        return new LampMessage(id, LampMessageRole.TOOL, text, "", Tuple.of(LampToolCall.class),
                               Optional.of(toolCallId), failed, Optional.empty(), Optional.empty());
    }
}
