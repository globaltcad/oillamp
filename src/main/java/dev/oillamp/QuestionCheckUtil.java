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
            Optional<LampConversation> keyed = Lamp.conversationWithKey(layout.root(), prompt.conversationKey().get());
            if (keyed.isPresent())
                return Optional.of(ProblemCatalogUtil.conversationKeyTaken(prompt.conversationKey().get(), keyed.get().id()));
        }
        if (prompt.history().isPresent() && prompt.messageId().isPresent()
                && prompt.history().get().messages().stream().map(LampMessage::id).anyMatch(prompt.messageId().get()::equals))
            return Optional.of(ProblemCatalogUtil.messageIdTaken("the new one", prompt.messageId().get()));
        if (prompt.head().isPresent()) {
            Optional<LampProblem> stale = staleHead(layout, prompt.head().get(), prompt.forks());
            if (stale.isPresent()) return stale;
        }
        if (prompt.messageId().isPresent() && prompt.conversation().isPresent()) {
            Optional<ConversationFile> file = ConversationFile.read(layout, prompt.conversation().get());
            if (file.isPresent() && file.get().messageIds().contains(prompt.messageId().get().value()))
                return Optional.of(ProblemCatalogUtil.messageIdTaken(file.get().conversation().id(), prompt.messageId().get()));
        }
        return Optional.empty();
    }

    /// Why `head` no longer describes its conversation; empty while it does. A fork only needs the
    /// head's message to be there in the same history; a question that continues also needs it to
    /// be where its branch ends.
    static Optional<LampProblem> staleHead(LampLayout layout, LampConversationHead head, boolean forks) {
        Optional<LampConversationHead> now = Lamp.conversationHead(layout.root(), head.conversationId(), head.messageId());
        if (now.isEmpty())
            return Optional.of(ProblemCatalogUtil.conversationMovedOn(head.conversationId(),
                    "it has no message '" + head.messageId() + "' any more"));
        if (!now.get().revision().equals(head.revision()))
            return Optional.of(ProblemCatalogUtil.conversationMovedOn(head.conversationId(),
                    "the lamp was restored, reset or switched to another branch of its history since the head was read"));
        if (!forks && ConversationFile.read(layout, head.conversationId()).filter(file -> file.hasMessageAfter(head.messageId().value())).isPresent())
            return Optional.of(ProblemCatalogUtil.conversationMovedOn(head.conversationId(),
                    "a message was added after '" + head.messageId() + "' since the head was read"));
        return Optional.empty();
    }

    /// Where a question with a head goes: the conversation's file, at the entry of the head's
    /// message. A head at a question cannot be continued from, as pi goes before a question
    /// rather than after it.
    static Result<Harness.Target> target(LampLayout layout, LampConversationHead head) {
        Optional<ConversationFile> file = ConversationFile.read(layout, head.conversationId());
        if (file.isEmpty()) return Result.err(ProblemCatalogUtil.noSuchConversation(head.conversationId(), layout.root()));
        if (file.get().isQuestion(head.messageId().value()))
            return Result.err(ProblemCatalogUtil.usage("a question continues after an answer, not after the question '"
                    + head.messageId() + "'; read the head at the answer instead", "LampPrompt.continueFrom, LampPrompt.forkFrom"));
        Optional<String> entry = file.get().entryOf(head.messageId().value());
        if (entry.isEmpty()) return Result.err(ProblemCatalogUtil.noSuchConversation(head.messageId().value(), layout.root()));
        return Result.ok(new Harness.Target(file.get().conversation().file(), entry));
    }
}
