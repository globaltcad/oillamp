package dev.lamp;

/// An id of something a lamp keeps: its own type for each kind of thing, so that one kind of id
/// is never taken for another, and checked once, as it is made. On the wire an id is its
/// [#value()], as text.
///
/// A snapshot and a conversation are also named by a beginning of their id, as people type it:
/// [Save] and [Conversation] each have a `Full` case, which is all Lamp reports, and a `Partial`
/// one, which Lamp takes as well.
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
    /// `01a0ec69-de1c-7234-914c-b970a862c13e`: [Full], the whole id, as Lamp reports it, or
    /// [Partial], a beginning of one, as people type it. Where Lamp takes one, either will do; a
    /// [Partial] names the one conversation whose id starts with it.
    sealed interface Conversation extends LampId {

        /// The whole id of a conversation, as every [LampConversation], [LampRun] and event
        /// reports it.
        ///
        /// @throws IllegalArgumentException for an id a conversation cannot have
        record Full(String value) implements Conversation {
            public Full { InternalEventJsonUtil.requireId(value, "a conversation"); }
            @Override public String toString() { return value; }
        }

        /// A beginning of a conversation's id, as `oillamp agent <dir> conversations` shows it
        /// shortened: at least four characters, which no other conversation's id begins with.
        /// The whole id is such a beginning too. One that names no conversation, or more than
        /// one, is refused where it is used, as an unknown id is.
        ///
        /// @throws IllegalArgumentException for text no conversation's id can begin with
        record Partial(String value) implements Conversation {
            public Partial { InternalEventJsonUtil.requireId(value, "a conversation"); }
            @Override public String toString() { return value; }
        }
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
    /// history names it: [Full], the whole id, as Lamp reports it, or [Partial], a beginning of
    /// one, as people type it. Where Lamp takes one, either will do; a [Partial] names the one
    /// snapshot whose id starts with it.
    sealed interface Save extends LampId {

        /// The whole id of a snapshot, as every [LampSave] and event reports it.
        ///
        /// @throws IllegalArgumentException for an id a snapshot cannot have
        record Full(String value) implements Save {
            public Full { InternalEventJsonUtil.requireId(value, "a snapshot"); }
            @Override public String toString() { return value; }
        }

        /// A beginning of a snapshot's id, as `oillamp history <dir>` shows it shortened: at
        /// least four hexadecimal characters, which no other snapshot's id begins with. The whole
        /// id is such a beginning too. One that names no snapshot, or more than one, is refused
        /// with `OIL-HISTORY-001`, as an unknown snapshot is.
        ///
        /// @throws IllegalArgumentException for text no snapshot's id can begin with
        record Partial(String value) implements Save {
            public Partial { InternalEventJsonUtil.requireId(value, "a snapshot"); }
            @Override public String toString() { return value; }
        }
    }

    /// The name of a branch of a lamp's history, such as `main` or `rust-rewrite`: lowercase
    /// letters, digits, `-`, `_` and `.`, beginning with a letter or a digit, at most 64
    /// characters long, and neither holding `..` nor ending in `.` or `.lock`, which git refuses.
    /// Lowercase only, so that no two branches differ by case alone, which some file systems
    /// cannot tell apart.
    ///
    /// @throws IllegalArgumentException for a name a branch cannot have
    record Branch(String value) implements LampId {
        public Branch { InternalEventJsonUtil.requireBranchName(value); }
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
