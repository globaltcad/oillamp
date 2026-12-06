package dev.oillamp;

import java.util.Optional;
import java.util.Set;

import dev.lamp.Lamp;
import dev.lamp.LampClientTool;
import dev.lamp.LampConversation;
import dev.lamp.LampConversationHead;
import dev.lamp.LampMessage;
import dev.lamp.LampProblem;
import dev.lamp.LampPrompt;

/// The checks a question a program sent with [LampPrompt#toJson] passes before the agent gets it:
/// once when the session takes it, so that the program learns at once, and again when its turn
/// comes, because the conversation may have gone on while it waited.
final class QuestionCheckUtil {

    /// The tools the agent has whatever the lamp: pi's own, and those oillamp's extensions add.
    static final Set<String> AGENT_TOOLS = Set.of("read", "bash", "edit", "write", "grep", "find", "ls",
            "run_history", "schedule_add", "schedule_list", "schedule_remove", "replace_shared_state");

    private QuestionCheckUtil() {}

    /// Why `prompt` cannot be asked now; empty when it can.
    static Optional<LampProblem> problem(LampLayout layout, LampPrompt prompt) {
        for (LampClientTool tool : prompt.clientTools())
            if (AGENT_TOOLS.contains(tool.name()) || tool.name().startsWith("host_") || tool.name().startsWith("oillamp"))
                return Optional.of(ProblemCatalogUtil.clientToolNameTaken(tool.name()));
        if (prompt.conversationKey().isPresent()) {
            Optional<LampConversation> keyed = Lamp.conversationWithKey(layout.root(), new dev.lamp.LampId.ConversationKey(prompt.conversationKey().get()));
            if (keyed.isPresent())
                return Optional.of(ProblemCatalogUtil.conversationKeyTaken(prompt.conversationKey().get(), keyed.get().id().value()));
        }
        if (prompt.history().isPresent() && prompt.messageId().isPresent()
                && prompt.history().get().messages().stream().map(LampMessage::id).anyMatch(prompt.messageId().get()::equals))
            return Optional.of(ProblemCatalogUtil.messageIdTaken("the new one", prompt.messageId().get()));
        if (prompt.head().isPresent()) {
            Optional<LampProblem> stale = staleHead(layout, prompt.head().get(), prompt.forks());
            if (stale.isPresent()) return stale;
        }
        if (prompt.messageId().isPresent() && prompt.conversation().isPresent()) {
            Optional<LampConversation> conversation = ConversationLookupUtil.byIdOrItsStart(layout.root(), prompt.conversation().get());
            if (conversation.flatMap(found -> found.entry(prompt.messageId().get())).isPresent())
                return Optional.of(ProblemCatalogUtil.messageIdTaken(conversation.get().id().value(), prompt.messageId().get()));
        }
        return Optional.empty();
    }

    /// Why `head` no longer describes its conversation; empty while it does. A fork only needs the
    /// head's message to be there in the same history; a question that continues also needs it to
    /// be where its branch ends.
    static Optional<LampProblem> staleHead(LampLayout layout, LampConversationHead head, boolean forks) {
        Optional<LampConversationHead> now = Lamp.conversationHead(layout.root(), head.conversationId(), head.messageId());
        if (now.isEmpty())
            return Optional.of(ProblemCatalogUtil.conversationMovedOn(head.conversationId().value(),
                    "it has no message '" + head.messageId() + "' any more"));
        if (!now.get().revision().equals(head.revision()))
            return Optional.of(ProblemCatalogUtil.conversationMovedOn(head.conversationId().value(),
                    "the lamp was restored, reset or switched to another branch of its history since the head was read"));
        if (!forks && Lamp.conversation(layout.root(), head.conversationId())
                .filter(conversation -> !conversation.children(head.messageId()).isEmpty()).isPresent())
            return Optional.of(ProblemCatalogUtil.conversationMovedOn(head.conversationId().value(),
                    "a message was added after '" + head.messageId() + "' since the head was read"));
        return Optional.empty();
    }

    /// Where a question with a head goes: the conversation's file, at the head's message. A head
    /// at a message to the agent cannot be continued from, as pi goes before such a message
    /// rather than after it.
    static Result<Harness.Target> target(LampLayout layout, LampConversationHead head) {
        Optional<LampConversation> conversation = Lamp.conversation(layout.root(), head.conversationId());
        if (conversation.isEmpty()) return Result.err(ProblemCatalogUtil.noSuchConversation(head.conversationId().value(), layout.root()));
        Optional<LampConversation.Entry> at = conversation.get().entry(head.messageId());
        if (at.isEmpty()) return Result.err(ProblemCatalogUtil.noSuchConversation(head.messageId().value(), layout.root()));
        if (at.get().message() instanceof LampMessage.ToAgent)
            return Result.err(ProblemCatalogUtil.usage("a message continues after the agent's, not after the message to the agent '"
                    + head.messageId() + "'; read the head at the agent's message instead", "LampPrompt.continueFrom, LampPrompt.forkFrom"));
        return Result.ok(new Harness.Target(conversation.get().file(), Optional.of(head.messageId())));
    }
}
