package dev.lamp;

/// An id of something a lamp keeps: its own type for each kind of thing, so that one kind of id
/// is never taken for another, and checked once, as it is made. On the wire an id is its
/// [#value()], as text.
public sealed interface LampId {

    /// The id as text: 1 to 256 characters, without spaces or control characters.
    String value();

    /// The id of a [LampMessage], of any kind: the same while a run reports the message as it is
    /// written and afterwards in [LampConversation#transcript()]. Unique within its conversation,
    /// on all its branches. Lamp gives each message one, unless the client gave its message to
    /// the agent one with [LampPrompt#withMessageId].
    ///
    /// @throws IllegalArgumentException for an id a message cannot have
    record Message(String value) implements LampId {
        public Message { InternalEventJsonUtil.requireId(value, "a message"); }
        @Override public String toString() { return value; }
    }

    /// The id of a [LampConversation], as pi chose it, such as
    /// `01a0ec69-de1c-7234-914c-b970a862c13e`.
    ///
    /// @throws IllegalArgumentException for an id a conversation cannot have
    record Conversation(String value) implements LampId {
        public Conversation { InternalEventJsonUtil.requireId(value, "a conversation"); }
        @Override public String toString() { return value; }
    }

    /// The key a client gave a conversation when it started it, such as the id of the client's own
    /// chat, to find it by with [Lamp#conversationWithKey]. Unique among the lamp's conversations.
    ///
    /// @throws IllegalArgumentException for a key a conversation cannot have
    record ConversationKey(String value) implements LampId {
        public ConversationKey { InternalEventJsonUtil.requireId(value, "a conversation key"); }
        @Override public String toString() { return value; }
    }

    /// The id of a [LampRun], such as `run-12`, unique within its session.
    ///
    /// @throws IllegalArgumentException for an id a run cannot have
    record Run(String value) implements LampId {
        public Run { InternalEventJsonUtil.requireId(value, "a run"); }
        @Override public String toString() { return value; }
    }

    /// The id of a question a running session asks the person, such as `question-3`: a host
    /// request to allow, with a [LampEvent.HostAccessAsked], or a port to publish, with a
    /// [LampEvent.WebPortAsked]. Unique within its session, so that an answer reaches the question
    /// it was given for, and never a later one with the same words.
    ///
    /// @throws IllegalArgumentException for an id a question cannot have
    record Question(String value) implements LampId {
        public Question { InternalEventJsonUtil.requireId(value, "a question"); }
        @Override public String toString() { return value; }
    }

    /// The id of a [LampJob], such as `job-3`, unique among the lamp's jobs.
    ///
    /// @throws IllegalArgumentException for an id a job cannot have
    record Job(String value) implements LampId {
        public Job { InternalEventJsonUtil.requireId(value, "a job"); }
        @Override public String toString() { return value; }
    }

    /// The id of a [LampSave], a snapshot of the lamp: 40 hexadecimal characters, as the lamp's
    /// history names it. The command line also takes a unique beginning of it; the API takes it
    /// whole.
    ///
    /// @throws IllegalArgumentException for an id a snapshot cannot have
    record Save(String value) implements LampId {
        public Save { InternalEventJsonUtil.requireId(value, "a snapshot"); }
        @Override public String toString() { return value; }
    }

    /// The id of a [LampToolCall], as the model service or the client chose it; the
    /// [result][LampMessage.ToolResult] that answers the call names it. Unique within its
    /// conversation, on all its branches.
    ///
    /// @throws IllegalArgumentException for an id a tool call cannot have
    record ToolCall(String value) implements LampId {
        public ToolCall { InternalEventJsonUtil.requireId(value, "a tool call"); }
        @Override public String toString() { return value; }
    }
}
