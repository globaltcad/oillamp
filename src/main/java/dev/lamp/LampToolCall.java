package dev.lamp;

/// A tool an [ASSISTANT][LampMessageRole#ASSISTANT] message called.
///
/// @param id            unique within the conversation, on all its branches, as the model service or
///                      the client chose it: 1 to 256 characters without spaces or control
///                      characters; the [TOOL][LampMessageRole#TOOL] message
///                      that answers the call names it as its [LampMessage#toolCallId()]
/// @param name          the tool's name, such as `bash` or a client's `pick_date`
/// @param argumentsJson the arguments, as the JSON object the agent wrote, whole
public record LampToolCall(String id, String name, String argumentsJson) {
    /// @throws IllegalArgumentException when `id` is not a [message id][LampMessage#id()],
    ///                                  `name` is blank, or `argumentsJson` is not a JSON object
    public LampToolCall {
        InternalJsonTextUtil.requireId(id, "a tool call");
        if (name.isBlank()) throw new IllegalArgumentException("a tool call needs the name of its tool");
        InternalJsonTextUtil.requireObject(argumentsJson, "the arguments of a tool call");
    }
}
