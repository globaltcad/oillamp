package dev.lamp;

import dev.cli.LampId;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import sprouts.Tuple;

/// A message to the agent, where in its conversations it goes, and what goes with its run.
/// [Lamp#prompt] and [LampDirectory#prompt] take one.
///
/// The factory methods say where it goes, its [Placement]. The `with…` methods each return a new
/// prompt with one more thing for the run: a shared state, an id for the message, a key for a new
/// conversation, context, or tools the client provides.
///
/// [#toJson] is the form in which it travels to the engine, and [#fromJson] reads it back.
///
/// @param text        the message, as the agent reads it; never blank
/// @param placement   where in the agent's conversations it goes
/// @param state       the conversation's shared state from this message on, as JSON text, given
///                    with [#withState]; empty to keep the state the conversation has there
/// @param messageId   the message's id, given with [#withMessageId]; empty for one Lamp chooses
/// @param context     what the agent is to know during this run, given with [#withContext]
/// @param clientTools the tools the client provides for this run, given with [#withClientTools]
public record LampPrompt(
    String text,
    Placement placement,
    Optional<String> state,
    Optional<LampId.Message> messageId,
    Tuple<LampContext> context,
    Optional<ClientTools> clientTools
) {
    /// The largest shared state [#withState] takes, in bytes of UTF-8.
    public static final int LARGEST_STATE = 1024 * 1024;

    /// @throws IllegalArgumentException when `text` is blank, or `state` is not one JSON value of at
    ///                                  most [1 MiB][#LARGEST_STATE] in UTF-8
    public LampPrompt {
        if (text.isBlank()) throw new IllegalArgumentException("a message to the agent needs something to say");
        state.ifPresent(json -> {
            if (json.getBytes(StandardCharsets.UTF_8).length > LARGEST_STATE)
                throw new IllegalArgumentException("a shared state can be at most 1 MiB of UTF-8");
            InternalEventJsonUtil.requireJson(json, "the shared state");
        });
    }

    /// Where in the agent's conversations a message goes.
    public sealed interface Placement {
        /// In a new conversation, which the client may give a key to find it by.
        record Fresh(Optional<LampId.ConversationKey> key) implements Placement {}

        /// In a new conversation that begins with `history`, such as the transcript of another
        /// conversation, or a chat the client kept elsewhere. The messages keep their ids. The
        /// agent receives them as what was said before; it does not carry out their tool calls
        /// again, and the run reports none of them. The conversation `history` came from does
        /// not change.
        record Importing(LampTranscript history, Optional<LampId.ConversationKey> key) implements Placement {}

        /// In `conversation`, wherever it stands when the run's turn comes: after the message
        /// written last, also one that a run queued before this one adds. The conversation may be
        /// named by a [beginning][LampId.Conversation.Partial] of its id; the run reports it whole.
        record In(LampId.Conversation conversation) implements Placement {}

        /// In `head`'s conversation, after its message, which must still be where its branch
        /// ends, with the shared state `head` has. This is how a client continues what it last
        /// read without overwriting what another client added since.
        ///
        /// Lamp compares `head` with the conversation when it accepts the run, and again when the
        /// run's turn comes. When a message follows `head`'s by then, or `head`'s
        /// [revision][LampConversationHead#revision()] is from another version of the lamp's
        /// history, the run does not start: [Lamp#prompt] refuses it with `OIL-CONVERSATION-002`,
        /// or, found at its turn, it ends as [LampRunOutcome#CONFLICT]. It never starts a branch;
        /// [ForkFrom] does.
        record ContinueFrom(LampConversationHead head) implements Placement {}

        /// In `head`'s conversation, on a new branch after its message, with the shared state
        /// `head` has, whether or not the conversation went on after that message since. The
        /// branch that went on stays as it is. This is how a client sends again, or sends
        /// something else instead, from an earlier message of the agent's. Refused, or ended as
        /// [LampRunOutcome#CONFLICT], only when `head`'s revision is from another version of the
        /// lamp's history, such as before a restore.
        record ForkFrom(LampConversationHead head) implements Placement {}

        /// In `head`'s conversation, instead of the message to the agent that `head` stands at:
        /// on a new branch from the message before it, with the shared state the old message was
        /// sent with. The old message and what followed it stay, as a branch of their own. Refused as [ForkFrom] is,
        /// and when `head` stands at a message of the agent's.
        record InsteadOf(LampConversationHead head) implements Placement {}
    }

    /// Tools the client carries out, offered to the agent for one run. When no client answers a
    /// call within `answerWithin`, the agent is told so as the call's failed result, and goes on.
    ///
    /// @throws IllegalArgumentException when two tools have the same name, or `answerWithin` is
    ///                                  not positive
    public record ClientTools(Duration answerWithin, Tuple<LampClientTool> tools) {
        public ClientTools {
            if (answerWithin.isNegative() || answerWithin.isZero())
                throw new IllegalArgumentException("the time to answer a tool call must be positive");
            Set<String> names = new HashSet<>();
            for (LampClientTool tool : tools)
                if (!names.add(tool.name())) throw new IllegalArgumentException("two client tools are called " + tool.name());
        }
    }

    private static LampPrompt at(Placement placement, String text) {
        return new LampPrompt(text, placement, Optional.empty(), Optional.empty(), Tuple.of(LampContext.class), Optional.empty());
    }

    /// In a new conversation. See [Placement.Fresh].
    public static LampPrompt fresh(String text) { return at(new Placement.Fresh(Optional.empty()), text); }

    /// In a new conversation that begins with `history`. See [Placement.Importing].
    public static LampPrompt importing(LampTranscript history, String text) {
        return at(new Placement.Importing(history, Optional.empty()), text);
    }

    /// In `conversation`, where it stands when the run's turn comes. See [Placement.In].
    public static LampPrompt in(LampId.Conversation conversation, String text) { return at(new Placement.In(conversation), text); }

    /// After `head`'s message, which must still end its branch. See [Placement.ContinueFrom].
    public static LampPrompt continueFrom(LampConversationHead head, String text) { return at(new Placement.ContinueFrom(head), text); }

    /// On a new branch after `head`'s message. See [Placement.ForkFrom].
    public static LampPrompt forkFrom(LampConversationHead head, String text) { return at(new Placement.ForkFrom(head), text); }

    /// Instead of the message to the agent that `head` stands at. See [Placement.InsteadOf].
    public static LampPrompt insteadOf(LampConversationHead head, String text) { return at(new Placement.InsteadOf(head), text); }

    /// This prompt, with `stateJson` as the conversation's shared state from this message on.
    /// Without it, the agent starts with the state the conversation has where the message goes,
    /// or with none in a new conversation. The JSON value `null` is a state, not the lack of one.
    ///
    /// @param stateJson one JSON value, as text, of at most [1 MiB][#LARGEST_STATE] in UTF-8
    /// @throws IllegalArgumentException when `stateJson` is not one JSON value, or is larger
    public LampPrompt withState(String stateJson) {
        return new LampPrompt(text, placement, Optional.of(stateJson), messageId, context, clientTools);
    }

    /// This prompt, with `messageId` as its message's id, rather than one Lamp chooses. A client
    /// that keeps its own ids, as a chat protocol does, finds its message by it. [Lamp#prompt]
    /// refuses an id the conversation has already, on any branch, imported ones among them, with
    /// `OIL-CONVERSATION-003`.
    public LampPrompt withMessageId(LampId.Message messageId) {
        return new LampPrompt(text, placement, state, Optional.of(messageId), context, clientTools);
    }

    /// This prompt, which starts a new conversation, with `key` for the client to find that
    /// conversation by, with [Lamp#conversationWithKey], such as the id the client's own chat has.
    /// The conversation keeps it, across sessions and snapshots. [Lamp#prompt] refuses a key
    /// another conversation of the lamp has with `OIL-CONVERSATION-004`.
    ///
    /// @throws IllegalArgumentException for a prompt that does not start a new conversation
    public LampPrompt withConversationKey(LampId.ConversationKey key) {
        Placement keyed = switch (placement) {
            case Placement.Fresh _ -> new Placement.Fresh(Optional.of(key));
            case Placement.Importing importing -> new Placement.Importing(importing.history(), Optional.of(key));
            case Placement.In _, Placement.ContinueFrom _, Placement.ForkFrom _, Placement.InsteadOf _ ->
                throw new IllegalArgumentException("only a message that starts a conversation can give it a key");
        };
        return new LampPrompt(text, keyed, state, messageId, context, clientTools);
    }

    /// This prompt, with `value` for the agent to know during this run, besides the message and
    /// the context given before. See [LampContext].
    public LampPrompt withContext(String description, String value) {
        return new LampPrompt(text, placement, state, messageId, context.add(new LampContext(description, value)), clientTools);
    }

    /// This prompt, with `tools` that the client carries out, offered to the agent for this run
    /// only, in place of any given before. See [LampClientTool] and [ClientTools].
    ///
    /// [Lamp#prompt] refuses a tool with the name of one of the agent's own tools with
    /// `OIL-RUN-002`.
    ///
    /// @throws IllegalArgumentException when two tools have the same name, or `answerWithin` is
    ///                                  not positive
    public LampPrompt withClientTools(Duration answerWithin, LampClientTool... tools) {
        return new LampPrompt(text, placement, state, messageId, context,
                Optional.of(new ClientTools(answerWithin, Tuple.of(LampClientTool.class, tools))));
    }

    /// The conversation it goes in; empty for a new one.
    public Optional<LampId.Conversation> conversation() {
        return switch (placement) {
            case Placement.Fresh _, Placement.Importing _ -> Optional.empty();
            case Placement.In in -> Optional.of(in.conversation());
            case Placement.ContinueFrom from -> Optional.of(from.head().conversationId());
            case Placement.ForkFrom from -> Optional.of(from.head().conversationId());
            case Placement.InsteadOf instead -> Optional.of(instead.head().conversationId());
        };
    }

    /// This prompt as one line of JSON, the form in which it travels to the engine.
    public String toJson() { return InternalEventJsonUtil.writeValue(this); }

    /// Reads a prompt written by [#toJson].
    ///
    /// @throws IllegalArgumentException when `json` is not such a prompt
    public static LampPrompt fromJson(String json) { return InternalEventJsonUtil.readValue(json, LampPrompt.class); }
}
