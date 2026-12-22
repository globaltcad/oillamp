package dev.acp;

import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.cli.LampAgentProgress;
import dev.cli.LampFile;
import dev.cli.LampId;
import dev.cli.LampMessage;
import dev.cli.LampSubagent;
import dev.cli.LampToolCall;
import dev.cli.LampTranscript;

import sprouts.Association;
import sprouts.Pair;
import sprouts.Tuple;

/// The step from what the agent does to the `session/update`s that tell the editor, and what it has
/// to remember in between: the tool calls that have no result yet. A value: each step returns the
/// translation after, and changes nothing.
///
/// @param paths how the paths of the session differ on the two sides
/// @param open  the calls without a result, by their id
/// @param beingWritten the text the agent is writing, if it is
/// @param sanitizers how far each text of the agent's current message is known, by its id
record Translation(PathMapping paths, Association<String, LampToolCall> open, Optional<Writing> beingWritten,
                   Association<String, SafeMarkdown> sanitizers) {

    /// A message or its reasoning, of which the agent has written a part.
    ///
    /// @param kind the updates that tell it, `agent_message_chunk` or `agent_thought_chunk`
    /// @param id   the message's id in ACP
    private record Writing(String kind, String id) {}

    /// The translation after a step, and the updates that tell it, in order.
    record Step(Translation after, Tuple<ObjectNode> updates) {}

    /// A translation of a run that has not begun.
    static Translation of(PathMapping paths) {
        return new Translation(paths, Association.betweenLinked(String.class, LampToolCall.class), Optional.empty(), noSanitizers());
    }

    private static Association<String, SafeMarkdown> noSanitizers() {
        return Association.between(String.class, SafeMarkdown.class);
    }

    Step next(LampAgentProgress progress) {
        return switch (progress) {
            case LampAgentProgress.MessageFromAgentText written -> wrote("agent_message_chunk", written.messageId().value(), written.delta());
            case LampAgentProgress.ReasoningText reasoning ->
                    wrote("agent_thought_chunk", reasoningId(reasoning.messageId()), reasoning.delta());
            // Its arguments are still being written; the editor sees that the agent is about to use it.
            case LampAgentProgress.ToolCallStarted started -> textEndedThen(update("tool_call", started.toolCallId())
                    .put("title", ToolCallView.plainName(started.toolName())).put("name", started.toolName())
                    .put("kind", ToolCallView.kindOf(started.toolName())).put("status", "pending"));
            case LampAgentProgress.MessageFromAgentEnded _ -> textEnded();
            case LampAgentProgress.MessageFromAgentStarted _ -> {
                Step ended = textEnded();
                yield new Step(new Translation(paths, ended.after().open, Optional.empty(), noSanitizers()), ended.updates());
            }
            case LampAgentProgress.ToolCallEnded ended -> new Step(with(ended.call()), Tuple.of(ObjectNode.class, called("tool_call_update", ended.call())));
            case LampAgentProgress.ToolResult result -> resulted(result.toolCallId(), result.text(), result.failed(), result.files());
            // The call's result, with the subagents' reports, replaces it.
            case LampAgentProgress.SubagentsChanged changed -> {
                ObjectNode update = update("tool_call_update", changed.toolCallId()).put("status", "in_progress");
                wrapped(update.putArray("content")).put("type", "text").put("text", fenced(howFarAre(changed.subagents())));
                yield new Step(this, Tuple.of(ObjectNode.class, update));
            }
            // The editor shows the person's message itself, and ACP has nothing for the others.
            case LampAgentProgress.MessageToAgent _, LampAgentProgress.ConversationOpened _, LampAgentProgress.Retrying _,
                 LampAgentProgress.ToolCallArguments _, LampAgentProgress.ClientToolWaiting _,
                 LampAgentProgress.StateChanged _ -> new Step(this, Tuple.of(ObjectNode.class));
        };
    }

    /// The updates that tell the editor a whole conversation, as if it happened now.
    static Tuple<ObjectNode> replayed(LampTranscript transcript, PathMapping paths) {
        Tuple<ObjectNode> updates = Tuple.of(ObjectNode.class);
        Translation at = of(paths);
        for (LampMessage message : transcript.messages()) {
            switch (message) {
                case LampMessage.ToAgent toAgent -> {
                    if (!toAgent.text().isEmpty()) updates = updates.add(chunk("user_message_chunk", toAgent.id().value(), SafeMarkdown.of(toAgent.text())));
                    for (LampFile file : toAgent.files()) {
                        ObjectNode chunk = Wire.JSON.createObjectNode().put("sessionUpdate", "user_message_chunk").put("messageId", toAgent.id().value());
                        updates = updates.add(chunk.set("content", link(file, paths)));
                    }
                }
                case LampMessage.FromAgent fromAgent -> {
                    if (!fromAgent.reasoning().isEmpty())
                        updates = updates.add(chunk("agent_thought_chunk", reasoningId(fromAgent.id()), SafeMarkdown.of(fromAgent.reasoning())));
                    if (!fromAgent.text().isEmpty()) updates = updates.add(chunk("agent_message_chunk", fromAgent.id().value(), SafeMarkdown.of(fromAgent.text())));
                    for (LampToolCall call : fromAgent.toolCalls()) {
                        updates = updates.add(at.called("tool_call", call));
                        at = at.with(call);
                    }
                }
                case LampMessage.ToolResult result -> {
                    Step step = at.resulted(result.toolCallId(), result.text(), result.failed(), result.files());
                    updates = updates.addAll(step.updates());
                    at = step.after();
                }
            }
        }
        updates = updates.addAll(at.over());
        return updates;
    }

    /// The updates that pass on the rest of a text, and close the calls without a result, once the run
    /// is over, such as one that was stopped. Nothing carries them out any more, and the editor would show them as running.
    Tuple<ObjectNode> over() {
        Tuple<ObjectNode> updates = textEnded().updates();
        for (Pair<String, LampToolCall> call : open)
            updates = updates.add(update("tool_call_update", call.second().id()).put("status", "failed"));
        return updates;
    }

    /// The id of the reasoning before a message: a message of its own in ACP.
    private static String reasoningId(LampId.Message message) { return message.value() + "-reasoning"; }

    private Translation with(LampToolCall call) { return new Translation(paths, open.put(call.id().value(), call), beingWritten, sanitizers); }

    /// The agent wrote `piece` of a text, after the rest of the one before if this is another.
    private Step wrote(String kind, String id, String piece) {
        Step before = beingWritten.filter(now -> !now.id().equals(id)).isPresent() ? textEnded() : new Step(this, Tuple.of(ObjectNode.class));
        SafeMarkdown.Step step = before.after().sanitizers.get(id).orElse(SafeMarkdown.empty()).next(piece);
        Tuple<ObjectNode> updates = before.updates();
        if (!step.text().isEmpty()) updates = updates.add(chunk(kind, id, step.text()));
        return new Step(new Translation(paths, open, Optional.of(new Writing(kind, id)), before.after().sanitizers.put(id, step.after())), updates);
    }

    /// The agent goes on to something else: what was held of its text is passed on.
    private Step textEnded() {
        if (beingWritten.isEmpty()) return new Step(this, Tuple.of(ObjectNode.class));
        Writing ended = beingWritten.get();
        SafeMarkdown.Step rest = sanitizers.get(ended.id()).orElse(SafeMarkdown.empty()).interrupted();
        return new Step(new Translation(paths, open, Optional.empty(), sanitizers.put(ended.id(), rest.after())),
                rest.text().isEmpty() ? Tuple.of(ObjectNode.class) : Tuple.of(ObjectNode.class, chunk(ended.kind(), ended.id(), rest.text())));
    }

    private Step textEndedThen(ObjectNode update) {
        Step ended = textEnded();
        Tuple<ObjectNode> updates = ended.updates();
        updates = updates.add(update);
        return new Step(ended.after(), updates);
    }

    private static ObjectNode update(String kind, LampId.ToolCall call) {
        return Wire.JSON.createObjectNode().put("sessionUpdate", kind).put("toolCallId", call.value());
    }

    static ObjectNode chunk(String kind, String messageId, String text) {
        ObjectNode update = Wire.JSON.createObjectNode().put("sessionUpdate", kind).put("messageId", messageId);
        update.putObject("content").put("type", "text").put("text", text);
        return update;
    }

    /// A call whose arguments are complete: the tool is carried out next.
    private ObjectNode called(String kind, LampToolCall call) {
        ToolCallView view = ToolCallView.of(call, paths);
        ObjectNode update = update(kind, call.id()).put("title", view.title()).put("name", call.name())
                .put("kind", view.kind()).put("status", "in_progress");
        update.set("rawInput", view.input());
        if (!view.locations().isEmpty()) update.set("locations", view.locations());
        if (!view.diffs().isEmpty()) update.set("content", view.diffs());
        return update;
    }

    private Step resulted(LampId.ToolCall id, String text, boolean failed, Tuple<LampFile> files) {
        ObjectNode update = update("tool_call_update", id).put("status", failed ? "failed" : "completed");
        boolean showsADiff = open.get(id.value()).map(call -> !ToolCallView.of(call, paths).diffs().isEmpty()).orElse(false);
        // New content replaces the content before, and a diff says more than "edited the file".
        if (failed || !showsADiff) {
            ArrayNode content = Wire.JSON.createArrayNode();
            if (!text.isEmpty()) wrapped(content).put("type", "text").put("text", fenced(text));
            for (LampFile file : files) content.addObject().put("type", "content").set("content", link(file, paths));
            update.set("content", content);
        }
        return new Step(new Translation(paths, open.remove(id.value()), beingWritten, sanitizers), Tuple.of(ObjectNode.class, update));
    }

    /// A line for each subagent, such as `reviewer: running, 4 turns, last used read`.
    private static String howFarAre(Tuple<LampSubagent> subagents) {
        StringBuilder lines = new StringBuilder();
        for (LampSubagent subagent : subagents) {
            lines.append(onOneLine(subagent.name())).append(": ").append(switch (subagent.state()) {
                case WAITING -> "waiting for a free place";
                case RUNNING -> "running";
                case DONE -> "done";
                case FAILED -> "failed";
                case STOPPED -> "stopped";
            });
            if (subagent.turns() > 0) lines.append(", ").append(subagent.turns()).append(subagent.turns() == 1 ? " turn" : " turns");
            if (subagent.state() == LampSubagent.State.RUNNING && !subagent.lastTool().isBlank())
                lines.append(", last used ").append(onOneLine(subagent.lastTool()));
            subagent.error().ifPresent(error -> lines.append(" (").append(onOneLine(error)).append(')'));
            lines.append('\n');
        }
        return lines.toString();
    }

    private static String onOneLine(String text) { return text.replaceAll("[\\p{Cntrl}\\s]+", " ").strip(); }

    private static ObjectNode wrapped(ArrayNode content) { return content.addObject().put("type", "content").putObject("content"); }

    private static ObjectNode link(LampFile file, PathMapping paths) {
        return Wire.JSON.createObjectNode().put("type", "resource_link").put("name", file.name()).put("mimeType", file.mediaType())
                .put("uri", paths.home().resolve(file.pathInAgentHome()).toUri().toString());
    }

    /// A tool's output as a Markdown code block. An editor shows text as Markdown, which would take
    /// the output's own `*`, `#` and line breaks for formatting. The fence is longer than any row of
    /// backticks in the text, so that the text cannot end it.
    static String fenced(String text) {
        int longest = 0;
        int row = 0;
        for (int i = 0; i < text.length(); i++) {
            row = text.charAt(i) == '`' ? row + 1 : 0;
            longest = Math.max(longest, row);
        }
        String fence = "`".repeat(Math.max(3, longest + 1));
        return fence + "\n" + text + (text.endsWith("\n") ? "" : "\n") + fence;
    }
}
