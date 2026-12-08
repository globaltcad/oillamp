package dev.lamp;

import dev.cli.LampAgentProgress;
import dev.cli.LampConversation;
import dev.cli.LampMessage;
import dev.cli.LampToolCall;

import dev.cli.LampId;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import sprouts.Tuple;

/// Reads one of pi's session files into a [LampConversation]: the one reader of these files, for
/// programs and for the engine alike.
///
/// pi keeps each conversation in a file of its own, one JSON object per line: a header with the
/// conversation's id, then every entry as it happened. Each entry names the one before it, which
/// makes the conversation a tree. The format is described in pi's documentation, in the sandbox at
/// `/usr/lib/node_modules/@earendil-works/pi-coding-agent/docs/session-format.md`.
///
/// Of pi's entries, the messages become the conversation's entries, each under the message before
/// it; the rest, such as a change of model, only link them. What oillamp's extension in the
/// sandbox (`oillamp-conversations.js`) adds to the file:
///
/// - each message's id as `oillampId` in the message. A message without one, such as in a
///   conversation from before, has pi's entry id;
/// - a `custom` entry `oillamp-state` with `data.state`, the shared state as JSON text, for each
///   change, on the line where it happened;
/// - a `custom` entry `oillamp-key` with `data.key`, the key a client gave the conversation.
///
/// The agent writes these files, so they are read as the agent's work: a line that is not an entry
/// is passed over, and so is a message that could not be a [LampMessage], or that has the id of
/// one before it.
///
/// Pure: it is given the lines, and [Lamp] reads the files.
final class InternalPiSessionFileUtil {

    private InternalPiSessionFileUtil() {}

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String STATE = "oillamp-state";
    private static final String KEY = "oillamp-key";

    /// One line of the file that is an entry.
    private record Line(String id, Optional<String> parent, JsonNode record) {
        String type() { return record.path("type").asText(); }
        Optional<String> state() {
            return type().equals("custom") && record.path("customType").asText().equals(STATE) && record.path("data").path("state").isTextual()
                    ? Optional.of(record.path("data").path("state").asText()) : Optional.empty();
        }
    }

    /// Reads the lines of one session file.
    ///
    /// @param file where the file is, relative to the agent's home
    /// @return the conversation, or empty when the lines have no header
    static Optional<LampConversation> parse(String file, Iterable<String> lines) {
        String id = "";
        String name = "";
        Optional<LampId.ConversationKey> key = Optional.empty();
        Instant started = Instant.EPOCH;
        Instant modified = Instant.EPOCH;
        List<Line> entries = new ArrayList<>();
        for (String text : lines) {
            Optional<JsonNode> read = readLine(text);
            if (read.isEmpty()) continue;
            JsonNode record = read.get();
            String type = record.path("type").asText();
            Instant at = time(record.path("timestamp").asText(), modified);
            if (type.equals("session")) {
                if (!id.isEmpty()) continue;
                id = record.path("id").asText("");
                started = at;
                modified = at;
                continue;
            }
            if (!record.path("id").isTextual()) continue;
            if (type.equals("session_info")) name = record.path("name").asText("");
            if (key.isEmpty() && type.equals("custom") && record.path("customType").asText().equals(KEY) && record.path("data").path("key").isTextual())
                key = keyOf(record.path("data").path("key").asText());
            modified = at.isAfter(modified) ? at : modified;
            entries.add(new Line(record.path("id").asText(),
                    record.path("parentId").isTextual() ? Optional.of(record.path("parentId").asText()) : Optional.empty(), record));
        }
        if (!isId(id)) return Optional.empty();
        return Optional.of(new LampConversation(new LampId.Conversation.Full(id), name, file, started, modified, key, messages(entries)));
    }

    /// The messages among `lines`, each under the message before it, with the shared state there.
    private static Tuple<LampConversation.Entry> messages(List<Line> lines) {
        Map<String, Line> byId = new HashMap<>();
        Map<String, List<Line>> children = new HashMap<>();
        for (Line line : lines) {
            byId.put(line.id(), line);
            line.parent().ifPresent(parent -> children.computeIfAbsent(parent, _ -> new ArrayList<>()).add(line));
        }
        Map<String, LampMessage> messages = new LinkedHashMap<>();
        Set<LampId.Message> ids = new HashSet<>();
        for (Line line : lines)
            messageOf(line).filter(message -> ids.add(message.id())).ifPresent(message -> messages.put(line.id(), message));
        Tuple<LampConversation.Entry> entries = Tuple.of(LampConversation.Entry.class);
        for (Line line : lines) {
            LampMessage message = messages.get(line.id());
            if (message == null) continue;
            Optional<LampId.Message> parent = Optional.empty();
            Set<String> seen = new HashSet<>();
            for (Line at = line.parent().map(byId::get).orElse(null); at != null && parent.isEmpty() && seen.add(at.id());
                 at = at.parent().map(byId::get).orElse(null))
                if (messages.containsKey(at.id())) parent = Optional.of(messages.get(at.id()).id());
            entries = entries.add(new LampConversation.Entry(message, parent,
                    time(line.record().path("timestamp").asText(), Instant.EPOCH), trailingState(line, children).or(() -> stateBefore(line, byId))));
        }
        return entries;
    }

    /// The last change of the state on the way to `line`, itself included.
    private static Optional<String> stateBefore(Line line, Map<String, Line> byId) {
        Set<String> seen = new HashSet<>();
        for (Line at = line; at != null && seen.add(at.id()); at = at.parent().map(byId::get).orElse(null))
            if (at.state().isPresent()) return at.state();
        return Optional.empty();
    }

    /// A change of the state after `line` that still belongs to it: on the single way on from it,
    /// up to the next message or fork.
    private static Optional<String> trailingState(Line line, Map<String, List<Line>> children) {
        Optional<String> trailing = Optional.empty();
        Set<String> seen = new HashSet<>();
        Line at = line;
        while (seen.add(at.id())) {
            List<Line> next = children.getOrDefault(at.id(), List.of());
            if (next.size() != 1 || next.getFirst().type().equals("message")) return next.isEmpty() ? trailing : Optional.empty();
            at = next.getFirst();
            if (at.state().isPresent()) trailing = at.state();
        }
        return Optional.empty();
    }

    /// The message an entry holds; empty for any other entry, and for a message that could not be
    /// a [LampMessage].
    private static Optional<LampMessage> messageOf(Line line) {
        if (!line.type().equals("message")) return Optional.empty();
        JsonNode message = line.record().path("message");
        JsonNode content = message.path("content");
        JsonNode given = message.path("oillampId");
        try {
            LampId.Message id = new LampId.Message(given.isTextual() && isId(given.asText()) ? given.asText() : line.id());
            return switch (message.path("role").asText()) {
                case "user" -> Optional.of(new LampMessage.ToAgent(id, text(content)));
                case "assistant" -> Optional.of(new LampMessage.FromAgent(id, text(content), thinking(content), calls(content),
                        modelOf(message), failureOf(message)));
                case "toolResult" -> Optional.of(new LampMessage.ToolResult(id, new LampId.ToolCall(message.path("toolCallId").asText("")),
                        text(content), message.path("isError").asBoolean(false)));
                default -> Optional.empty();
            };
        } catch (IllegalArgumentException unusable) {
            return Optional.empty();
        }
    }

    private static Optional<LampId.ConversationKey> keyOf(String text) {
        return isId(text) ? Optional.of(new LampId.ConversationKey(text)) : Optional.empty();
    }

    private static boolean isId(String text) {
        try {
            new LampId.Message(text);
            return true;
        } catch (IllegalArgumentException notAnId) {
            return false;
        }
    }

    /// Why an answer pi recorded failed or was stopped; empty for one complete as written. The
    /// engine says the same while the answer is written, in its
    /// [LampAgentProgress.MessageFromAgentEnded].
    private static Optional<String> failureOf(JsonNode message) {
        String stop = message.path("stopReason").asText();
        if (!stop.equals("error") && !stop.equals("aborted")) return Optional.empty();
        String error = message.path("errorMessage").asText("");
        return Optional.of(!error.isBlank() ? error : stop.equals("aborted") ? "the answer was stopped" : "the model failed");
    }

    /// The model of an answer: as pi recorded it, or, for an answer imported from a transcript,
    /// the model the transcript gave, if any.
    private static Optional<String> modelOf(JsonNode message) {
        String model = message.path("provider").asText().equals("oillamp-imported")
                ? message.path("oillampModel").asText("") : message.path("model").asText("");
        return Optional.of(model).filter(given -> !given.isBlank());
    }

    private static Optional<JsonNode> readLine(String line) {
        if (line.isBlank()) return Optional.empty();
        try {
            return Optional.ofNullable(JSON.readTree(line)).filter(JsonNode::isObject);
        } catch (JacksonException notJson) {
            return Optional.empty();
        }
    }

    private static Instant time(String text, Instant fallback) {
        try {
            return text.isEmpty() ? fallback : Instant.parse(text);
        } catch (DateTimeParseException unreadable) {
            return fallback;
        }
    }

    /// The text of a message's content: a string, or a list of blocks of which the text ones count.
    private static String text(JsonNode content) {
        if (content.isTextual()) return content.asText();
        StringBuilder text = new StringBuilder();
        for (JsonNode block : content)
            if (block.path("type").asText().equals("text")) text.append(block.path("text").asText());
        return text.toString();
    }

    private static String thinking(JsonNode content) {
        StringBuilder text = new StringBuilder();
        for (JsonNode block : content)
            if (block.path("type").asText().equals("thinking")) text.append(block.path("thinking").asText());
        return text.toString();
    }

    private static Tuple<LampToolCall> calls(JsonNode content) {
        Map<String, LampToolCall> calls = new LinkedHashMap<>();
        for (JsonNode block : content)
            if (block.path("type").asText().equals("toolCall")) {
                JsonNode arguments = block.path("arguments");
                calls.putIfAbsent(block.path("id").asText(""), new LampToolCall(new LampId.ToolCall(block.path("id").asText("")),
                        block.path("name").asText(""), arguments.isObject() ? arguments.toString() : "{}"));
            }
        return Tuple.of(LampToolCall.class, List.copyOf(calls.values()));
    }
}
