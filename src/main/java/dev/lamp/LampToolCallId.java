package dev.lamp;

/// The id of a [LampToolCall], as the model service or the client chose it; the
/// [result][LampMessage.ToolResult] that answers the call names it. Unique within its conversation,
/// on all its branches.
///
/// @param value 1 to 256 characters, without spaces or control characters
public record LampToolCallId(String value) implements LampId {
    /// @throws IllegalArgumentException for an id a tool call cannot have
    public LampToolCallId {
        InternalEventJsonUtil.requireId(value, "a tool call");
    }

    @Override public String toString() { return value; }
}
