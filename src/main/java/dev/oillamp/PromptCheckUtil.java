package dev.oillamp;

import java.util.Optional;
import java.util.Set;

import dev.lamp.Lamp;
import dev.cli.LampClientTool;
import dev.cli.LampConversation;
import dev.cli.LampConversationHead;
import dev.cli.LampId;
import dev.cli.LampMessage;
import dev.cli.LampProblem;
import dev.cli.LampPrompt;
import dev.cli.LampPrompt.Placement;

/// The checks a [LampPrompt] passes before the agent gets it: once when the session takes it, so
/// that the program that sent it learns at once, and again when its turn comes, because the
/// conversation may have gone on while it waited. And where in pi's conversations it then goes.
final class PromptCheckUtil {

    /// The tools the agent has whatever the lamp: pi's own, and those oillamp's extensions add.
    static final Set<String> AGENT_TOOLS = Set.of("read", "bash", "edit", "write", "grep", "find", "ls",
            "run_history", "schedule_add", "schedule_list", "schedule_remove", "replace_shared_state",
            "background_start", "background_output", "background_stop", "background_list");
    /// The tool the agent has in a run whose client accepts files, see [LampPrompt#acceptingFiles].
    static final String SEND_FILE = "send_file";

    private PromptCheckUtil() {}

    /// Why `prompt` cannot be sent now; empty when it can.
    static Optional<LampProblem> problem(LampLayout layout, LampPrompt prompt) {
        for (LampClientTool tool : prompt.clientTools().map(LampPrompt.ClientTools::tools).orElse(sprouts.Tuple.of(LampClientTool.class)))
            if (AGENT_TOOLS.contains(tool.name()) || (prompt.acceptsFiles() && tool.name().equals(SEND_FILE)) || tool.name().startsWith("host_") || tool.name().startsWith("oillamp"))
                return Optional.of(ProblemCatalogUtil.clientToolNameTaken(tool.name()));
        return switch (prompt.placement()) {
            case Placement.Fresh fresh -> keyTaken(layout, fresh.key());
            case Placement.Importing importing -> keyTaken(layout, importing.key()).or(() -> prompt.messageId()
                    .filter(id -> importing.history().messages().stream().anyMatch(message -> message.id().equals(id)))
                    .map(id -> ProblemCatalogUtil.messageIdTaken("the new one", id)));
            case Placement.In in -> Lamp.conversation(layout.root(), in.conversation()).isEmpty()
                    ? Optional.of(ProblemCatalogUtil.noSuchConversation(in.conversation().value(), layout.root()))
                    : messageIdTaken(layout, in.conversation(), prompt);
            case Placement.ContinueFrom from -> staleHead(layout, from.head(), false).or(() -> messageIdTaken(layout, from.head().conversationId(), prompt));
            case Placement.ForkFrom from -> staleHead(layout, from.head(), true).or(() -> messageIdTaken(layout, from.head().conversationId(), prompt));
            case Placement.InsteadOf instead -> staleHead(layout, instead.head(), true).or(() -> messageIdTaken(layout, instead.head().conversationId(), prompt));
        };
    }

    /// Where `prompt` goes in pi's conversations: nowhere yet for a new conversation, or the
    /// conversation's file, and the message there to move to first.
    static Result<Optional<Harness.Target>> target(LampLayout layout, LampPrompt prompt) {
        return switch (prompt.placement()) {
            case Placement.Fresh _, Placement.Importing _ -> Result.ok(Optional.empty());
            case Placement.In in -> Lamp.conversation(layout.root(), in.conversation())
                    .map(found -> Result.ok(Optional.of(new Harness.Target(found.file(), Optional.empty()))))
                    .orElseGet(() -> Result.err(ProblemCatalogUtil.noSuchConversation(in.conversation().value(), layout.root())));
            case Placement.ContinueFrom from -> at(layout, from.head(), false);
            case Placement.ForkFrom from -> at(layout, from.head(), false);
            case Placement.InsteadOf instead -> at(layout, instead.head(), true);
        };
    }

    /// A prompt whose conversation, if it names one, is named by its whole id, and that id, as the
    /// prompt's run reports it.
    record Resolved(LampPrompt prompt, Optional<LampId.Conversation.Full> conversation) {}

    /// `prompt`, with the conversation that [Placement.In] names by a
    /// [beginning][LampId.Conversation.Partial] of its id named by the whole id, so that the run
    /// goes in the conversation that beginning named when the prompt was taken. A beginning that
    /// names no conversation, or more than one, is refused.
    static Result<Resolved> resolved(LampLayout layout, LampPrompt prompt) {
        return switch (prompt.placement()) {
            case Placement.Fresh _, Placement.Importing _ -> Result.ok(new Resolved(prompt, Optional.empty()));
            case Placement.In(LampId.Conversation.Full whole) -> Result.ok(new Resolved(prompt, Optional.of(whole)));
            case Placement.In(LampId.Conversation.Partial beginning) -> Lamp.conversation(layout.root(), beginning)
                    .map(found -> Result.ok(new Resolved(new LampPrompt(prompt.text(), new Placement.In(found.id()), prompt.state(),
                            prompt.messageId(), prompt.context(), prompt.clientTools(), prompt.attachments(), prompt.historyFiles(),
                            prompt.acceptsFiles(), prompt.whileWorking()), Optional.of(found.id()))))
                    .orElseGet(() -> Result.err(ProblemCatalogUtil.noSuchConversation(beginning.value(), layout.root())));
            case Placement.ContinueFrom from -> Result.ok(new Resolved(prompt, Optional.of(from.head().conversationId())));
            case Placement.ForkFrom from -> Result.ok(new Resolved(prompt, Optional.of(from.head().conversationId())));
            case Placement.InsteadOf instead -> Result.ok(new Resolved(prompt, Optional.of(instead.head().conversationId())));
        };
    }

    /// The head's message, to move to: a message of the agent's to continue after it, or, for a
    /// message sent instead of another, the message to the agent to replace, which pi goes before.
    private static Result<Optional<Harness.Target>> at(LampLayout layout, LampConversationHead head, boolean insteadOf) {
        Optional<LampConversation> conversation = Lamp.conversation(layout.root(), head.conversationId());
        if (conversation.isEmpty()) return Result.err(ProblemCatalogUtil.noSuchConversation(head.conversationId().value(), layout.root()));
        Optional<LampConversation.Entry> entry = conversation.get().entry(head.messageId());
        if (entry.isEmpty()) return Result.err(ProblemCatalogUtil.noSuchConversation(head.messageId().value(), layout.root()));
        boolean toAgent = entry.get().message() instanceof LampMessage.ToAgent;
        if (toAgent && !insteadOf)
            return Result.err(ProblemCatalogUtil.usage("a message continues after the agent's, not after the message to the agent '"
                    + head.messageId() + "'; send it instead of that one with LampPrompt.insteadOf, or read the head at the agent's message",
                    "LampPrompt.continueFrom, LampPrompt.forkFrom, LampPrompt.insteadOf"));
        if (!toAgent && insteadOf)
            return Result.err(ProblemCatalogUtil.usage("a message is sent instead of a message to the agent, not instead of the agent's '"
                    + head.messageId() + "'; continue after it with LampPrompt.forkFrom", "LampPrompt.insteadOf, LampPrompt.forkFrom"));
        return Result.ok(Optional.of(new Harness.Target(conversation.get().file(), Optional.of(head.messageId()))));
    }

    private static Optional<LampProblem> keyTaken(LampLayout layout, Optional<LampId.ConversationKey> key) {
        return key.flatMap(wanted -> Lamp.conversationWithKey(layout.root(), wanted)
                .map(keyed -> ProblemCatalogUtil.conversationKeyTaken(wanted.value(), keyed.id().value())));
    }

    private static Optional<LampProblem> messageIdTaken(LampLayout layout, LampId.Conversation conversation, LampPrompt prompt) {
        return prompt.messageId()
                .filter(id -> Lamp.conversation(layout.root(), conversation).flatMap(found -> found.entry(id)).isPresent())
                .map(id -> ProblemCatalogUtil.messageIdTaken(conversation.value(), id));
    }

    /// Why `head` no longer describes its conversation; empty while it does. A fork only needs the
    /// head's message to be there in the same history; a message that continues also needs it to
    /// be where its branch ends.
    private static Optional<LampProblem> staleHead(LampLayout layout, LampConversationHead head, boolean forks) {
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
}
