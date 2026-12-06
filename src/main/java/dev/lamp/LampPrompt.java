package dev.lamp;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import sprouts.Tuple;

/// Something to ask the agent, where in its conversations it goes, and what goes with it.
/// [Lamp#submit], [Lamp#ask(LampPrompt)], [Lamp#send] and [LampDirectory#ask] take one.
///
/// The factory methods say where the question goes: a new conversation ([#fresh], [#importing]),
/// the end of one ([#in]), after an entry ([#after]) or instead of a question ([#insteadOf]), and
/// after a [head][LampConversationHead] that a client read ([#continueFrom], [#forkFrom]). The
/// `with…` methods each return a new prompt with one more thing for the run: a shared state, an
/// id for the question, a key for a new conversation, context, or tools the client provides.
///
/// A prompt is a value: two prompts with the same parts are equal. [#toJson] is the form in which
/// it travels to the engine, and [#fromJson] reads it back.
public final class LampPrompt {

    /// The largest shared state [#withState] takes, in bytes of UTF-8.
    public static final int LARGEST_STATE = 1024 * 1024;

    private final String prompt;
    private final Optional<String> conversation;
    private final Optional<String> after;
    private final Optional<String> insteadOf;
    private final Optional<LampConversationHead> head;
    private final boolean fork;
    private final Optional<LampTranscript> history;
    private final Optional<String> state;
    private final Optional<String> messageId;
    private final Optional<String> conversationKey;
    private final Tuple<LampContext> context;
    private final Tuple<LampClientTool> clientTools;
    private final Optional<Duration> answerWithin;

    /// A question in a new conversation, or in `conversation`, where it stands, after an entry,
    /// or instead of a question. The factory methods say the same more clearly.
    ///
    /// @param prompt       the text, as the agent reads it; never blank
    /// @param conversation the conversation it continues, by its id or a unique start of it; empty
    ///                     for a new conversation
    /// @param after        an entry of that conversation to continue after, such as an earlier
    ///                     answer, which starts a branch there if the conversation went on since
    /// @param insteadOf    a question of that conversation to ask this instead of. The old question
    ///                     and what followed stay, as a branch of their own
    /// @throws IllegalArgumentException when `prompt` is blank, when `after` or `insteadOf` is
    ///                                  given without `conversation`, or when both are given
    public LampPrompt(String prompt, Optional<String> conversation, Optional<String> after, Optional<String> insteadOf) {
        this(prompt, conversation, after, insteadOf, Optional.empty(), false, Optional.empty(), Optional.empty(),
             Optional.empty(), Optional.empty(), Tuple.of(LampContext.class), Tuple.of(LampClientTool.class), Optional.empty());
    }

    private LampPrompt(String prompt, Optional<String> conversation, Optional<String> after, Optional<String> insteadOf,
                       Optional<LampConversationHead> head, boolean fork, Optional<LampTranscript> history,
                       Optional<String> state, Optional<String> messageId, Optional<String> conversationKey,
                       Tuple<LampContext> context, Tuple<LampClientTool> clientTools, Optional<Duration> answerWithin) {
        if (prompt.isBlank()) throw new IllegalArgumentException("a question needs something to ask");
        if ((after.isPresent() || insteadOf.isPresent()) && conversation.isEmpty())
            throw new IllegalArgumentException("an entry belongs to a conversation; name the conversation too");
        if (after.isPresent() && insteadOf.isPresent())
            throw new IllegalArgumentException("a question goes after an entry or instead of a question, not both");
        this.prompt = prompt;
        this.conversation = conversation;
        this.after = after;
        this.insteadOf = insteadOf;
        this.head = head;
        this.fork = fork;
        this.history = history;
        this.state = state;
        this.messageId = messageId;
        this.conversationKey = conversationKey;
        this.context = context;
        this.clientTools = clientTools;
        this.answerWithin = answerWithin;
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
        return fresh(prompt).at(head, false);
    }

    /// In `head`'s conversation, on a new branch after its message, with the shared state `head`
    /// has, whether or not the conversation went on after that message since. The branch that
    /// went on stays as it is. This is how a client asks again, or asks something else instead,
    /// from an earlier point. Refused with `OIL-CONVERSATION-002`, or ended as
    /// [LampRunOutcome#CONFLICT], only when `head`'s revision is from another version of the
    /// lamp's history, such as before a restore.
    public static LampPrompt forkFrom(LampConversationHead head, String prompt) {
        return fresh(prompt).at(head, true);
    }

    /// In a new conversation that begins with `history`, such as the transcript of another
    /// conversation, or a chat the client kept elsewhere. The messages keep their ids. The agent
    /// receives them as what was said before; it does not carry out their tool calls again, and the
    /// run reports none of them. The conversation `history` came from does not change.
    public static LampPrompt importing(LampTranscript history, String prompt) {
        LampPrompt fresh = fresh(prompt);
        return new LampPrompt(fresh.prompt, Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), false,
                Optional.of(history), Optional.empty(), Optional.empty(), Optional.empty(), fresh.context, fresh.clientTools,
                Optional.empty());
    }

    private LampPrompt at(LampConversationHead head, boolean fork) {
        return new LampPrompt(prompt, Optional.of(head.conversationId()), Optional.empty(), Optional.empty(), Optional.of(head),
                fork, Optional.empty(), state, messageId, conversationKey, context, clientTools, answerWithin);
    }

    /// This prompt, with `stateJson` as the conversation's shared state from this question on.
    /// Without it, the agent starts with the state the conversation has where the question goes,
    /// or with none in a new conversation. The JSON value `null` is a state, not the lack of one.
    ///
    /// @param stateJson one JSON value, as text, of at most [1 MiB][#LARGEST_STATE] in UTF-8
    /// @throws IllegalArgumentException when `stateJson` is not one JSON value, or is larger
    public LampPrompt withState(String stateJson) {
        if (stateJson.getBytes(StandardCharsets.UTF_8).length > LARGEST_STATE)
            throw new IllegalArgumentException("a shared state can be at most 1 MiB of UTF-8");
        InternalEventJsonUtil.requireJson(stateJson, "the shared state");
        return new LampPrompt(prompt, conversation, after, insteadOf, head, fork, history, Optional.of(stateJson),
                messageId, conversationKey, context, clientTools, answerWithin);
    }

    /// This prompt, with `messageId` as its question's [LampMessage#id()], rather than one Lamp
    /// chooses. A client that keeps its own ids, as a chat protocol does, finds its question by it.
    /// [Lamp#submit] refuses an id the conversation has already, on any branch, imported ones
    /// among them, with `OIL-CONVERSATION-003`.
    ///
    /// @throws IllegalArgumentException for an id a message cannot have
    public LampPrompt withMessageId(String messageId) {
        InternalEventJsonUtil.requireId(messageId, "a message");
        return new LampPrompt(prompt, conversation, after, insteadOf, head, fork, history, state,
                Optional.of(messageId), conversationKey, context, clientTools, answerWithin);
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
        if (conversation.isPresent())
            throw new IllegalArgumentException("only a question that starts a conversation can give it a key");
        InternalEventJsonUtil.requireId(key, "a conversation key");
        return new LampPrompt(prompt, conversation, after, insteadOf, head, fork, history, state,
                messageId, Optional.of(key), context, clientTools, answerWithin);
    }

    /// This prompt, with `value` for the agent to know during this run, besides the question and
    /// the context given before. See [LampContext].
    public LampPrompt withContext(String description, String value) {
        return new LampPrompt(prompt, conversation, after, insteadOf, head, fork, history, state,
                messageId, conversationKey, context.add(new LampContext(description, value)), clientTools, answerWithin);
    }

    /// This prompt, with `tools` that the client carries out, offered to the agent for this run
    /// only, in place of any given before. See [LampClientTool]. When no client answers a call
    /// within `answerWithin`, the agent is told so as the call's failed result, and goes on.
    ///
    /// [Lamp#submit] refuses a tool with the name of one of the agent's own tools with
    /// `OIL-RUN-002`.
    ///
    /// @throws IllegalArgumentException when two tools have the same name, or `answerWithin` is
    ///                                  not positive
    public LampPrompt withClientTools(Duration answerWithin, LampClientTool... tools) {
        if (answerWithin.isNegative() || answerWithin.isZero())
            throw new IllegalArgumentException("the time to answer a tool call must be positive");
        Set<String> names = new HashSet<>();
        for (LampClientTool tool : tools)
            if (!names.add(tool.name())) throw new IllegalArgumentException("two client tools are called " + tool.name());
        return new LampPrompt(prompt, conversation, after, insteadOf, head, fork, history, state, messageId,
                conversationKey, context, Tuple.of(LampClientTool.class, tools), Optional.of(answerWithin));
    }

    /// The text, as the agent reads it.
    public String prompt() { return prompt; }
    /// The conversation it continues, by its id or a unique start of it; empty for a new one.
    public Optional<String> conversation() { return conversation; }
    /// The entry it continues after, given with [#after].
    public Optional<String> after() { return after; }
    /// The question it is asked instead of, given with [#insteadOf].
    public Optional<String> insteadOf() { return insteadOf; }
    /// The head it continues from, given with [#continueFrom] or [#forkFrom].
    public Optional<LampConversationHead> head() { return head; }
    /// Whether it starts a branch after its [#head()], as [#forkFrom] does.
    public boolean forks() { return fork; }
    /// The messages a new conversation begins with, given with [#importing].
    public Optional<LampTranscript> history() { return history; }
    /// The shared state given with [#withState], as JSON text.
    public Optional<String> state() { return state; }
    /// The question's message id, given with [#withMessageId].
    public Optional<String> messageId() { return messageId; }
    /// The new conversation's key, given with [#withConversationKey].
    public Optional<String> conversationKey() { return conversationKey; }
    /// What the agent is told besides the question, given with [#withContext], in order.
    public Tuple<LampContext> context() { return context; }
    /// The tools the client provides, given with [#withClientTools].
    public Tuple<LampClientTool> clientTools() { return clientTools; }
    /// How long the agent waits for an answer to a client tool's call; empty without client tools.
    public Optional<Duration> answerWithin() { return answerWithin; }

    /// This prompt as one line of JSON, the form in which it travels to the engine.
    public String toJson() { return InternalPromptJsonUtil.write(this); }

    /// Reads a prompt written by [#toJson].
    ///
    /// @throws IllegalArgumentException when `json` is not such a prompt
    public static LampPrompt fromJson(String json) { return InternalPromptJsonUtil.read(json); }

    /// Rebuilds a prompt from all its parts, for [InternalPromptJsonUtil].
    static LampPrompt of(String prompt, Optional<String> conversation, Optional<String> after, Optional<String> insteadOf,
                         Optional<LampConversationHead> head, boolean fork, Optional<LampTranscript> history,
                         Optional<String> state, Optional<String> messageId, Optional<String> conversationKey,
                         List<LampContext> context, List<LampClientTool> clientTools, Optional<Duration> answerWithin) {
        LampPrompt prompted = new LampPrompt(prompt, conversation, after, insteadOf, head, fork, history, Optional.empty(),
                Optional.empty(), Optional.empty(), Tuple.of(LampContext.class, context), Tuple.of(LampClientTool.class), Optional.empty());
        if (state.isPresent()) prompted = prompted.withState(state.get());
        if (messageId.isPresent()) prompted = prompted.withMessageId(messageId.get());
        if (conversationKey.isPresent()) prompted = prompted.withConversationKey(conversationKey.get());
        if (answerWithin.isPresent()) prompted = prompted.withClientTools(answerWithin.get(), clientTools.toArray(LampClientTool[]::new));
        return prompted;
    }

    @Override public boolean equals(Object other) {
        return other instanceof LampPrompt that
                && prompt.equals(that.prompt) && conversation.equals(that.conversation) && after.equals(that.after)
                && insteadOf.equals(that.insteadOf) && head.equals(that.head) && fork == that.fork
                && history.equals(that.history) && state.equals(that.state) && messageId.equals(that.messageId)
                && conversationKey.equals(that.conversationKey) && context.equals(that.context)
                && clientTools.equals(that.clientTools) && answerWithin.equals(that.answerWithin);
    }

    @Override public int hashCode() {
        return Objects.hash(prompt, conversation, after, insteadOf, head, fork, history, state, messageId, conversationKey,
                context, clientTools, answerWithin);
    }

    @Override public String toString() {
        return "LampPrompt[prompt=" + prompt + ", conversation=" + conversation + ", after=" + after
                + ", insteadOf=" + insteadOf + ", head=" + head + ", forks=" + fork + ", history=" + history.isPresent()
                + ", state=" + state.isPresent() + ", messageId=" + messageId + ", conversationKey=" + conversationKey
                + ", context=" + context.size() + ", clientTools=" + clientTools.size() + "]";
    }
}
