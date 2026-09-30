package dev.gui.genie;

import java.util.Map;
import java.util.Optional;

import dev.gui.model.Conversation;
import dev.gui.pi.PiEvent;
import dev.lamp.LampAgentProgress;
import dev.lamp.LampConversation;
import dev.lamp.LampId;
import dev.lamp.LampMessage;

import sprouts.Tuple;

/// Turns what the Lamp API reports into the values the chat and the tree are drawn from.
final class LampTalk {

    private LampTalk() {}

    /// A conversation as the tree of conversations shows it: only which entries are questions.
    static Conversation conversation(LampConversation conversation) {
        Tuple<Conversation.Step> steps = Tuple.of(Conversation.Step.class);
        for (LampConversation.Entry entry : conversation.entries()) {
            boolean asked = entry.message() instanceof LampMessage.ToAgent;
            steps = steps.add(new Conversation.Step(entry.id().value(), entry.parent().map(LampId.Message::value).orElse(""), asked,
                    asked ? entry.message().text() : ""));
        }
        return new Conversation(conversation.id().value(), conversation.file(), conversation.name(),
                conversation.modified().toString(), steps);
    }

    /// The questions and answers from the start of `conversation` to `leaf`, as the chat shows them.
    static PiEvent.History history(LampConversation conversation, String leaf) {
        Tuple<PiEvent.History.Line> lines = Tuple.of(PiEvent.History.Line.class);
        Tuple<LampConversation.Entry> line = entryNamed(conversation, leaf).map(entry -> conversation.lineTo(entry.id()))
                .orElse(Tuple.of(LampConversation.Entry.class));
        for (LampConversation.Entry entry : line) {
            boolean asked = entry.message() instanceof LampMessage.ToAgent;
            if ((asked || entry.message() instanceof LampMessage.FromAgent) && !entry.message().text().isBlank())
                lines = lines.add(new PiEvent.History.Line(asked, entry.message().text(), entry.id().value()));
        }
        return new PiEvent.History(lines, leaf);
    }

    /// The entry of `conversation` whose message has the id `id`, as Genies keeps it, as text.
    static Optional<LampConversation.Entry> entryNamed(LampConversation conversation, String id) {
        return conversation.entries().stream().filter(entry -> entry.id().value().equals(id)).findFirst();
    }

    /// How much of a tool's output the chat is given, as oillamp cut it before it reported it whole.
    private static final int TOOL_OUTPUT_SHOWN = 4_000;

    /// The chat's event for a step of a run; empty for [LampAgentProgress.ConversationOpened], which the
    /// runner handles itself, and for the progress the chat does not show. `said` holds the text of each
    /// message of the agent's until it ends, which its [LampAgentProgress.MessageFromAgentEnded] reports as a whole.
    static Optional<PiEvent> heard(LampAgentProgress progress, Map<LampId.Message, StringBuilder> said) {
        return switch (progress) {
            case LampAgentProgress.MessageFromAgentText text -> {
                said.computeIfAbsent(text.messageId(), _ -> new StringBuilder()).append(text.delta());
                yield Optional.of(new PiEvent.Said(text.delta()));
            }
            case LampAgentProgress.ReasoningText reasoning -> Optional.of(new PiEvent.Thinking(reasoning.delta()));
            case LampAgentProgress.MessageFromAgentEnded ended -> {
                StringBuilder text = said.remove(ended.messageId());
                yield Optional.of(new PiEvent.Answered(ended.failure().isPresent() || text == null ? "" : text.toString(),
                        ended.failure().orElse(""), 0));
            }
            case LampAgentProgress.ToolCallEnded ended -> Optional.of(new PiEvent.ToolStarted(ended.call().id().value(),
                    ended.call().name(), ended.call().summary()));
            case LampAgentProgress.ToolResult result -> Optional.of(new PiEvent.ToolFinished(result.toolCallId().value(), result.failed(),
                    result.text().length() <= TOOL_OUTPUT_SHOWN ? result.text() : result.text().substring(0, TOOL_OUTPUT_SHOWN) + "\n[…]"));
            case LampAgentProgress.Retrying retrying -> Optional.of(new PiEvent.Retrying(retrying.attempt(), retrying.most(), retrying.why()));
            case LampAgentProgress.ConversationOpened _, LampAgentProgress.MessageToAgent _,
                 LampAgentProgress.MessageFromAgentStarted _, LampAgentProgress.ToolCallStarted _,
                 LampAgentProgress.ToolCallArguments _, LampAgentProgress.ClientToolWaiting _,
                 LampAgentProgress.StateChanged _ -> Optional.empty();
        };
    }
}
