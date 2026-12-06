package dev.lamp;

/// An id of something a lamp keeps, such as a [message][LampMessageId] or a
/// [tool call][LampToolCallId]: its own type for each kind, so that one kind of id is never taken
/// for another, and checked once, as it is made. On the wire it is its [#value()], as text.
public sealed interface LampId permits LampMessageId, LampToolCallId {

    /// The id as text: 1 to 256 characters, without spaces or control characters.
    String value();
}
