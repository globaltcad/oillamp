package dev.lamp;

import java.time.Duration;
import java.util.Optional;

/// Something to ask the agent, and where in its conversations it goes. [Lamp#ask(LampPrompt)],
/// [Lamp#send] and [LampDirectory#ask] take one. The factory methods cover the four places it
/// can go: a new conversation, the end of one, after an entry, or instead of a question.
///
/// @param prompt       the text, as the agent reads it; never blank
/// @param conversation the conversation it continues, by its id or a unique start of it; empty
///                     for a new conversation
/// @param after        an entry of that conversation to continue after, such as an earlier
///                     answer, which starts a branch there if the conversation went on since
/// @param insteadOf    a question of that conversation to ask this instead of. The old question
///                     and what followed stay, as a branch of their own
public record LampPrompt(
    String prompt,
    Optional<String> conversation,
    Optional<String> after,
    Optional<String> insteadOf
) {
    /// @throws IllegalArgumentException when `prompt` is blank, when `after` or `insteadOf` is
    ///                                  given without `conversation`, or when both are given
    public LampPrompt {
        if (prompt.isBlank()) throw new IllegalArgumentException("a question needs something to ask");
        if ((after.isPresent() || insteadOf.isPresent()) && conversation.isEmpty())
            throw new IllegalArgumentException("an entry belongs to a conversation; name the conversation too");
        if (after.isPresent() && insteadOf.isPresent())
            throw new IllegalArgumentException("a question goes after an entry or instead of a question, not both");
    }

    /// In a new conversation.
    public static LampPrompt fresh(String prompt) {
        return new LampPrompt(prompt, Optional.empty(), Optional.empty(), Optional.empty());
    }

    /// In `conversation`, where it stands: after the entry written last.
    public static LampPrompt in(String conversation, String prompt) {
        return new LampPrompt(prompt, Optional.of(conversation), Optional.empty(), Optional.empty());
    }

    /// In `conversation`, after `entry`, such as an earlier answer. Where the conversation went
    /// on since, this starts a branch there.
    public static LampPrompt after(String conversation, String entry, String prompt) {
        return new LampPrompt(prompt, Optional.of(conversation), Optional.of(entry), Optional.empty());
    }

    /// In `conversation`, instead of the question `entry`. The old question and what followed it
    /// stay, as a branch of their own.
    public static LampPrompt insteadOf(String conversation, String entry, String prompt) {
        return new LampPrompt(prompt, Optional.of(conversation), Optional.empty(), Optional.of(entry));
    }

    // ─── heads, history and what goes with a question ─────────────────────────────────────
    //
    // Specified by Submitting_A_Run_Spec, Keeping_Run_Messages_Spec,
    // Sharing_Conversation_State_Spec and Calling_Client_Tools_Spec; not implemented yet.

    /// In `head`'s conversation, after its message, which must still be where its branch ends,
    /// with the shared state `head` has. This is how a client continues what it last read without
    /// overwriting what another client added since.
    ///
    /// Lamp compares `head` with the conversation when it accepts the run, and again when the run's
    /// turn comes. When a message follows `head`'s by then, or `head`'s
    /// [revision][LampConversationHead#revision()] is from another version of the lamp's history,
    /// the run does not start: [Lamp#submit] refuses it with `OIL-CONVERSATION-002`, or, found at
    /// its turn, it ends as [LampRunOutcome#CONFLICT]. Unlike [#after], it never starts a branch by
    /// itself; [#forkFrom] does that.
    public static LampPrompt continueFrom(LampConversationHead head, String prompt) {
        throw notYet();
    }

    /// In `head`'s conversation, on a new branch after its message, with the shared state `head`
    /// has, whether or not the conversation went on after that message since. The branch that
    /// went on stays as it is. This is how a client asks again, or asks something else instead,
    /// from an earlier point. Refused with `OIL-CONVERSATION-002`, or ended as
    /// [LampRunOutcome#CONFLICT], only when `head`'s revision is from another version of the
    /// lamp's history, such as before a restore.
    public static LampPrompt forkFrom(LampConversationHead head, String prompt) {
        throw notYet();
    }

    /// In a new conversation that begins with `history`, such as the transcript of another
    /// conversation, or a chat the client kept elsewhere. The messages keep their ids. The agent
    /// receives them as what was said before; it does not carry out their tool calls again, and the
    /// run reports none of them. The conversation `history` came from does not change.
    public static LampPrompt importing(LampTranscript history, String prompt) {
        throw notYet();
    }

    /// This prompt, with `stateJson` as the conversation's shared state from this question on.
    /// Without it, the agent starts with the state the conversation has where the question goes,
    /// or with none in a new conversation. The JSON value `null` is a state, not the lack of one.
    ///
    /// @param stateJson one JSON value, as text, of at most 1 MiB in UTF-8
    /// @throws IllegalArgumentException when `stateJson` is not one JSON value, or is larger
    public LampPrompt withState(String stateJson) {
        throw notYet();
    }

    /// This prompt, with `messageId` as its question's [LampMessage#id()], rather than one Lamp
    /// chooses. A client that keeps its own ids, as a chat protocol does, finds its question by it.
    /// [Lamp#submit] refuses an id the conversation has already, on any branch, imported ones
    /// among them, with `OIL-CONVERSATION-003`.
    ///
    /// @throws IllegalArgumentException for an id a message cannot have
    public LampPrompt withMessageId(String messageId) {
        throw notYet();
    }

    /// This prompt, which starts a new conversation, with `key` for the client to find that
    /// conversation by, with [Lamp#conversationWithKey], such as the id the client's own chat has.
    /// The conversation keeps it, across sessions and snapshots. [Lamp#submit] refuses a key
    /// another conversation of the lamp has with `OIL-CONVERSATION-004`.
    ///
    /// @throws IllegalArgumentException for a prompt that continues a conversation, or a key that
    ///                                  is not 1 to 256 characters without spaces or control
    ///                                  characters
    public LampPrompt withConversationKey(String key) {
        throw notYet();
    }

    /// This prompt, with `value` for the agent to know during this run, besides the question and
    /// the context given before. See [LampContext].
    public LampPrompt withContext(String description, String value) {
        throw notYet();
    }

    /// This prompt, with `tools` that the client carries out, offered to the agent for this run
    /// only. See [LampClientTool]. When no client answers a call within `answerWithin`, the agent
    /// is told so as the call's failed result, and goes on.
    ///
    /// [Lamp#submit] refuses a tool with the name of one of the agent's own tools with
    /// `OIL-RUN-002`.
    ///
    /// @throws IllegalArgumentException when two tools have the same name, or `answerWithin` is
    ///                                  not positive
    public LampPrompt withClientTools(Duration answerWithin, LampClientTool... tools) {
        throw notYet();
    }

    private static UnsupportedOperationException notYet() {
        return new UnsupportedOperationException("specified, but not implemented yet");
    }
}
