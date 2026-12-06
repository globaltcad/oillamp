package dev.lamp;

/// The id of a [LampMessage], the same while a run reports the message as it is written and
/// afterwards in [LampConversation#transcript()]. Unique within its conversation, on all its branches. Lamp gives
/// each message one, unless the client gave its message one with [LampPrompt#withMessageId].
///
/// @param value 1 to 256 characters, without spaces or control characters
public record LampMessageId(String value) implements LampId {
    /// @throws IllegalArgumentException for an id a message cannot have
    public LampMessageId {
        InternalEventJsonUtil.requireId(value, "a message");
    }

    @Override public String toString() { return value; }
}
