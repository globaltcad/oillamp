package dev.oillamp;

import dev.cli.LampPrompt;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.cli.LampFile;
import dev.cli.LampMessage;
import dev.cli.LampId;
import dev.cli.LampToolCall;
import dev.cli.LampTranscript;

import sprouts.Tuple;

/// Writes a transcript a program imports with `LampPrompt.importing` as a conversation file of
/// pi's, in the form pi writes one (`docs/session-format.md` in pi's package): a header, then one
/// `message` entry per message, each after the one before. pi opens it as it opens any of its
/// conversations, and gives the messages to the model as what was said before.
///
/// Each message keeps the id the transcript gave it as `oillampId`, and its files as `oillampFiles`,
/// so that the transcript reads back with the same ids and files. The pictures among them are not
/// shown to the model again: the agent is told where each file is, and can read it. pi needs a provider and a model for every answer: an imported answer
/// names the provider `oillamp-imported`, and keeps the model the transcript gave, if any, as
/// `oillampModel`, which is what the transcript reads back. pi passes it to the model as an
/// earlier answer like any other.
final class PiConversationImportUtil {

    /// Where pi keeps the conversations of the agent's workspace, relative to the agent's home.
    static final String FOLDER = ".pi/agent/sessions/--home-agent-workspace--";
    /// The provider of an imported answer, as pi needs one; the model it names is `oillampModel`,
    /// the model the transcript gave, if any.
    static final String IMPORTED = "oillamp-imported";

    private PiConversationImportUtil() {}

    static String lines(String conversationId, Instant at, LampTranscript history) {
        StringBuilder lines = new StringBuilder();
        lines.append(JsonUtil.object().put("type", "session").put("version", 3).put("id", conversationId)
                .put("timestamp", at.toString()).put("cwd", "/home/agent/workspace")).append('\n');
        Map<LampId.ToolCall, String> tools = new HashMap<>();
        Optional<String> parent = Optional.empty();
        int entries = 0;
        for (LampMessage message : history.messages()) {
            entries++;
            String entry = String.format("%08x", 0x2000_0000 + entries);
            ObjectNode written = JsonUtil.object().put("type", "message").put("id", entry);
            if (parent.isPresent()) written.put("parentId", parent.get()); else written.putNull("parentId");
            written.put("timestamp", at.toString());
            ObjectNode body = written.putObject("message");
            switch (message) {
                case LampMessage.ToAgent question -> {
                    body.put("role", "user").put("content", AttachmentUtil.withFiles(question.text(), question.files()));
                    if (!question.files().isEmpty()) body.put("oillampText", question.text());
                    putFiles(body, question.files());
                }
                case LampMessage.FromAgent answer -> {
                    body.put("role", "assistant");
                    ArrayNode content = body.putArray("content");
                    if (!answer.reasoning().isEmpty()) content.addObject().put("type", "thinking").put("thinking", answer.reasoning());
                    if (!answer.text().isEmpty()) content.addObject().put("type", "text").put("text", answer.text());
                    for (LampToolCall call : answer.toolCalls()) {
                        tools.put(call.id(), call.name());
                        content.addObject().put("type", "toolCall").put("id", call.id().value()).put("name", call.name())
                               .set("arguments", JsonUtil.parse(call.argumentsJson()).orElse(JsonUtil.object()));
                    }
                    body.put("api", "openai-completions").put("provider", IMPORTED)
                        .put("model", answer.model().orElse(IMPORTED));
                    answer.model().ifPresent(model -> body.put("oillampModel", model));
                    ObjectNode usage = body.putObject("usage").put("input", 0).put("output", 0).put("cacheRead", 0)
                                           .put("cacheWrite", 0).put("totalTokens", 0);
                    usage.putObject("cost").put("input", 0).put("output", 0).put("cacheRead", 0).put("cacheWrite", 0).put("total", 0);
                    body.put("stopReason", answer.failed() ? "error" : answer.toolCalls().isEmpty() ? "stop" : "toolUse");
                    answer.failure().ifPresent(failure -> body.put("errorMessage", failure));
                }
                case LampMessage.ToolResult result -> {
                    body.put("role", "toolResult").put("toolCallId", result.toolCallId().value())
                        .put("toolName", tools.getOrDefault(result.toolCallId(), ""));
                    body.putArray("content").addObject().put("type", "text").put("text", result.text());
                    body.put("isError", result.failed());
                    putFiles(body, result.files());
                }
            }
            body.put("timestamp", at.toEpochMilli()).put("oillampId", message.id().value());
            lines.append(written).append('\n');
            parent = Optional.of(entry);
        }
        return lines.toString();
    }

    private static void putFiles(ObjectNode message, Tuple<LampFile> files) {
        if (!files.isEmpty()) message.set("oillampFiles", asJson(files));
    }

    /// `files` as the conversation keeps them: a list of `{"id", "mediaType"}`.
    static ArrayNode asJson(Tuple<LampFile> files) {
        ArrayNode list = JsonUtil.object().arrayNode();
        for (LampFile file : files) list.addObject().put("id", file.id().value()).put("mediaType", file.mediaType());
        return list;
    }
}
