package dev.cli;

/// An id of something a lamp keeps: its own type for each kind of thing, so that one kind of id
/// is never taken for another, and checked once, as it is made. On the wire an id is its
/// [#value()], as text.
///
/// A snapshot and a conversation are also named by a beginning of their id, as people type it:
/// [Save] and [Conversation] each have a `Full` case, which is all Lamp reports, and a `Partial`
/// one, which Lamp takes as well.
public sealed interface LampId {

    /// The id as text: 1 to 256 characters, without control characters, and, except for a
    /// [File]'s, without spaces.
    String value();

    /// @throws IllegalArgumentException when `id` is empty, longer than 256 characters, or holds
    ///                                  white space or control characters
    private static void requireId(String id, String of) {
        final int LONGEST_ID = 256;
        if (id.isEmpty() || id.length() > LONGEST_ID || !id.codePoints().allMatch(c -> c > ' ' && !Character.isISOControl(c) && !Character.isWhitespace(c)))
            throw new IllegalArgumentException("not an id " + of + " can have: \"" + id + "\"; an id is 1 to "
                    + LONGEST_ID + " characters without spaces or control characters");
    }

    /// @throws IllegalArgumentException when `name` cannot be a branch's, as [Branch] says,
    ///                                  in the words `oillamp history <dir> branch` refuses it with
    private static void requireBranchName(String name) {
        final int LONGEST_BRANCH_NAME = 64;
        if (name.length() > LONGEST_BRANCH_NAME)
            throw notABranchName(name, "a branch's name is at most " + LONGEST_BRANCH_NAME + " characters long");
        if (!name.matches("[a-z0-9][a-z0-9._-]*"))
            throw notABranchName(name, "a branch's name is made of lowercase letters, digits, '-', '_' and '.', "
                                     + "and begins with a letter or a digit");
        if (name.contains("..") || name.endsWith(".") || name.endsWith(".lock"))
            throw notABranchName(name, "a branch's name cannot hold '..', or end in '.' or '.lock', which git refuses");
    }

    private static IllegalArgumentException notABranchName(String name, String why) {
        return new IllegalArgumentException("the branch name '" + name + "': " + why);
    }

    /// The id of a [dev.cli.LampMessage], of any kind: the same while a run reports the message as it is
    /// written and afterwards in [dev.cli.LampConversation#transcript()]. Unique within its conversation,
    /// on all its branches. Lamp gives each message one, unless the client gave its message to
    /// the agent one with [dev.cli.LampPrompt#withMessageId].
    record Message(String value) implements LampId {
        /// @throws IllegalArgumentException for an id a message cannot have
        public Message { requireId(value, "a message"); }
        @Override public String toString() { return value; }
    }

    /// The id of a [dev.cli.LampConversation], as pi chose it, such as
    /// `01a0ec69-de1c-7234-914c-b970a862c13e`: [Full], the whole id, as Lamp reports it, or
    /// [Partial], a beginning of one, as people type it. Where Lamp takes one, either will do; a
    /// [Partial] names the one conversation whose id starts with it.
    sealed interface Conversation extends LampId {

        /// The whole id of a conversation, as every [dev.cli.LampConversation], [dev.cli.LampRun] and event
        /// reports it.
        record Full(String value) implements Conversation {
            /// @throws IllegalArgumentException for an id a conversation cannot have
            public Full { requireId(value, "a conversation"); }
            @Override public String toString() { return value; }
        }

        /// A beginning of a conversation's id, as `oillamp agent <dir> conversations` shows it
        /// shortened: at least four characters, which no other conversation's id begins with.
        /// The whole id is such a beginning too. One that names no conversation, or more than
        /// one, is refused where it is used, as an unknown id is.
        record Partial(String value) implements Conversation {
            /// @throws IllegalArgumentException for text no conversation's id can begin with
            public Partial { requireId(value, "a conversation"); }
            @Override public String toString() { return value; }
        }
    }

    /// The key a client gave a conversation when it started it, such as the id of the client's own
    /// chat, to find it by with [dev.lamp.Lamp#conversationWithKey]. Unique among the lamp's conversations.
    record ConversationKey(String value) implements LampId {
        /// @throws IllegalArgumentException for a key a conversation cannot have
        public ConversationKey { requireId(value, "a conversation key"); }
        @Override public String toString() { return value; }
    }

    /// The id of a [dev.cli.LampRun], such as `run-12`, unique within its session.
    record Run(String value) implements LampId {
        /// @throws IllegalArgumentException for an id a run cannot have
        public Run { requireId(value, "a run"); }
        @Override public String toString() { return value; }
    }

    /// The id of a question a running session asks the person, such as `question-3`: a host
    /// request to allow, with a [dev.cli.LampEvent.HostAccessAsked], or a port to publish, with a
    /// [dev.cli.LampEvent.WebPortAsked]. Unique within its session, so that an answer reaches the question
    /// it was given for, and never a later one with the same words.
    record Question(String value) implements LampId {
        /// @throws IllegalArgumentException for an id a question cannot have
        public Question { requireId(value, "a question"); }
        @Override public String toString() { return value; }
    }

    /// The id of a [dev.cli.LampJob], such as `job-3`, unique among the lamp's jobs.
    record Job(String value) implements LampId {
        /// @throws IllegalArgumentException for an id a job cannot have
        public Job { requireId(value, "a job"); }
        @Override public String toString() { return value; }
    }

    /// The id of a [dev.cli.LampTask], a command the agent runs in the background: `task-` and a
    /// number, such as `task-3`, unique among the tasks of the lamp's sandbox. The number is also
    /// in the name of the task's log, `~/.genie/tasks/task-3.log` in the agent's home.
    record Task(String value) implements LampId {
        /// @throws IllegalArgumentException for an id that is not `task-` and a number
        public Task {
            if (!value.matches("task-[1-9][0-9]{0,8}"))
                throw new IllegalArgumentException("not an id a task can have: \"" + value + "\"; a task's id is `task-` and a number, such as task-3");
        }
        @Override public String toString() { return value; }
    }

    /// The id of a [dev.cli.LampSave], a snapshot of the lamp: 40 hexadecimal characters, as the lamp's
    /// history names it: [Full], the whole id, as Lamp reports it, or [Partial], a beginning of
    /// one, as people type it. Where Lamp takes one, either will do; a [Partial] names the one
    /// snapshot whose id starts with it.
    sealed interface Save extends LampId {

        /// The whole id of a snapshot, as every [dev.cli.LampSave] and event reports it.
        record Full(String value) implements Save {
            /// @throws IllegalArgumentException for an id a snapshot cannot have
            public Full { requireId(value, "a snapshot"); }
            @Override public String toString() { return value; }
        }

        /// A beginning of a snapshot's id, as `oillamp history <dir>` shows it shortened: at
        /// least four hexadecimal characters, which no other snapshot's id begins with. The whole
        /// id is such a beginning too. One that names no snapshot, or more than one, is refused
        /// with `OIL-HISTORY-001`, as an unknown snapshot is.
        record Partial(String value) implements Save {
            /// @throws IllegalArgumentException for text no snapshot's id can begin with
            public Partial { requireId(value, "a snapshot"); }
            @Override public String toString() { return value; }
        }
    }

    /// The name of a branch of a lamp's history, such as `main` or `rust-rewrite`: lowercase
    /// letters, digits, `-`, `_` and `.`, beginning with a letter or a digit, at most 64
    /// characters long, and neither holding `..` nor ending in `.` or `.lock`, which git refuses.
    /// Lowercase only, so that no two branches differ by case alone, which some file systems
    /// cannot tell apart.
    record Branch(String value) implements LampId {
        /// @throws IllegalArgumentException for a name a branch cannot have
        public Branch { requireBranchName(value); }
        @Override public String toString() { return value; }
    }

    /// The id of a [dev.cli.LampFile]: the beginning of its content's SHA-256, as 32 hexadecimal digits,
    /// a `/`, and its name, such as `9f86d081884c7d659a2feaa0c55ad015/holiday.jpg`. The same content
    /// under the same name has the same id, in whatever conversation it is.
    record File(String value) implements LampId {
        static final int HASH_LENGTH = 32;

        /// @throws IllegalArgumentException for an id a file cannot have
        public File {
            if (!value.matches("(?s)[0-9a-f]{" + HASH_LENGTH + "}/.+")
                    || !InternalFileNameUtil.safe(value.substring(HASH_LENGTH + 1)).equals(value.substring(HASH_LENGTH + 1)))
                throw new IllegalArgumentException("not an id a file can have: \"" + value + "\"");
        }

        public String hash() { return value.substring(0, HASH_LENGTH); }

        public String name() { return value.substring(HASH_LENGTH + 1); }

        @Override public String toString() { return value; }
    }

    /// The id of a [dev.cli.LampToolCall], as the model service or the client chose it; the
    /// [result][dev.cli.LampMessage.ToolResult] that answers the call names it. Unique within its
    /// conversation, on all its branches.
    record ToolCall(String value) implements LampId {
        /// @throws IllegalArgumentException for an id a tool call cannot have
        public ToolCall { requireId(value, "a tool call"); }
        @Override public String toString() { return value; }
    }
}
