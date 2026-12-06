package dev.lamp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import sprouts.Tuple;

/// Reads the messages, the shared state and the key of a conversation from pi's session file, for
/// [Lamp#transcript], [Lamp#conversationHead] and [Lamp#conversationWithKey].
///
/// What oillamp adds to pi's file, through its extension in the sandbox (`oillamp-conversations.js`):
///
/// - each message's id as `oillampId` in the message, the id the run reported while it was being
///   written. A message without one, such as in a conversation from before, has pi's entry id;
/// - a `custom` entry of the type `oillamp-state` with `data.state`, the shared state as JSON text,
///   for each change, on the branch where it happened;
/// - a `custom` entry of the type `oillamp-key` with `data.key`, the key a client gave the
///   conversation.
///
/// The engine reads the same things for its own checks (`ConversationFile` in `dev.oillamp`), by the
/// same rules. The agent writes these files, so they are read as the agent's work: a line that is
/// not an entry is passed over, and a message that could not be a [LampMessage] is left out.
final class InternalTranscriptUtil {

    private static final ObjectMapper JSON = new ObjectMapper();
    static final String STATE = "oillamp-state";
    static final String KEY = "oillamp-key";
    /// What the history version is when a lamp was never restored, reset or switched.
    private static final String FIRST_VERSION = "first";

    private InternalTranscriptUtil() {}

    /// One entry of the file.
    record Node(String entryId, Optional<String> parent, String type, JsonNode record) {
        boolean isMessage() {
            return type.equals("message") && Set.of("user", "assistant", "toolResult").contains(record.path("message").path("role").asText());
        }
        /// The message's id: the one oillamp gave it, or pi's entry id.
        String messageId() {
            JsonNode given = record.path("message").path("oillampId");
            return given.isTextual() && validId(given.asText()) ? given.asText() : entryId;
        }
        Optional<String> state() {
            return type.equals("custom") && record.path("customType").asText().equals(STATE) && record.path("data").path("state").isTextual()
                    ? Optional.of(record.path("data").path("state").asText()) : Optional.empty();
        }
    }

    /// The conversation's entries, in the order of the file.
    record Tree(String conversationId, List<Node> nodes) {
        private Map<String, Node> byEntry() {
            Map<String, Node> byEntry = new HashMap<>();
            for (Node node : nodes) byEntry.put(node.entryId(), node);
            return byEntry;
        }

        /// The entries from the first to `entryId`.
        List<Node> lineTo(String entryId) {
            Map<String, Node> byEntry = byEntry();
            List<Node> line = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Node at = byEntry.get(entryId); at != null && seen.add(at.entryId()); at = at.parent().map(byEntry::get).orElse(null))
                line.add(at);
            return line.reversed();
        }

        /// The message written last.
        Optional<Node> lastMessage() {
            for (Node node : nodes.reversed()) if (node.isMessage()) return Optional.of(node);
            return Optional.empty();
        }

        /// The message with the id `messageId`, on any branch.
        Optional<Node> message(String messageId) {
            for (Node node : nodes) if (node.isMessage() && node.messageId().equals(messageId)) return Optional.of(node);
            return Optional.empty();
        }

        /// The shared state at `message`: the last change on the way to it. When the message ends
        /// its branch, changes written after it count too, such as one the agent made just before
        /// its run failed; once another message follows, they belong to that one.
        Optional<String> stateAt(Node message) {
            Optional<String> state = Optional.empty();
            for (Node node : lineTo(message.entryId()))
                if (node.state().isPresent()) state = node.state();
            Optional<String> trailing = state;
            Node at = message;
            while (true) {
                Node current = at;
                List<Node> children = nodes.stream().filter(n -> n.parent().filter(current.entryId()::equals).isPresent()).toList();
                if (children.isEmpty()) return trailing;
                if (children.size() > 1 || children.getFirst().isMessage()) return state;
                at = children.getFirst();
                if (at.state().isPresent()) trailing = at.state();
            }
        }

        Optional<String> key() {
            for (Node node : nodes)
                if (node.type().equals("custom") && node.record().path("customType").asText().equals(KEY)
                        && node.record().path("data").path("key").isTextual())
                    return Optional.of(node.record().path("data").path("key").asText());
            return Optional.empty();
        }

        /// The messages on the line to `message`, as a transcript. Lenient: a message that could
        /// not be a [LampMessage], a tool result that answers no call before it, and a second
        /// message with an id already used are left out, so that a file the agent damaged still
        /// reads.
        LampTranscript transcriptTo(Node message) {
            List<LampMessage> messages = new ArrayList<>();
            Set<LampMessageId> ids = new HashSet<>();
            Set<LampToolCallId> calls = new HashSet<>();
            Set<LampToolCallId> answered = new HashSet<>();
            for (Node node : lineTo(message.entryId())) {
                if (!node.isMessage()) continue;
                Optional<LampMessage> read = messageOf(node);
                if (read.isEmpty() || ids.contains(read.get().id())) continue;
                switch (read.get()) {
                    case LampMessage.ToAgent _ -> { }
                    case LampMessage.FromAgent answer -> {
                        if (answer.toolCalls().stream().anyMatch(call -> calls.contains(call.id()))) continue;
                        answer.toolCalls().forEach(call -> calls.add(call.id()));
                    }
                    case LampMessage.ToolResult result -> {
                        if (!calls.contains(result.toolCallId()) || !answered.add(result.toolCallId())) continue;
                    }
                }
                ids.add(read.get().id());
                messages.add(read.get());
            }
            return new LampTranscript(Tuple.of(LampMessage.class, messages));
        }
    }

    /// Reads the lines of a session file into its entries; empty without a header.
    static Optional<Tree> tree(Iterable<String> lines) {
        String id = "";
        List<Node> nodes = new ArrayList<>();
        for (String line : lines) {
            Optional<JsonNode> read = readLine(line);
            if (read.isEmpty()) continue;
            JsonNode record = read.get();
            String type = record.path("type").asText();
            if (type.equals("session")) {
                if (id.isEmpty()) id = record.path("id").asText("");
                continue;
            }
            if (!record.path("id").isTextual()) continue;
            nodes.add(new Node(record.path("id").asText(),
                    record.path("parentId").isTextual() ? Optional.of(record.path("parentId").asText()) : Optional.empty(),
                    type, record));
        }
        return id.isBlank() ? Optional.empty() : Optional.of(new Tree(id, List.copyOf(nodes)));
    }

    /// The message an entry holds, as a [LampMessage].
    static Optional<LampMessage> messageOf(Node node) {
        JsonNode message = node.record().path("message");
        JsonNode content = message.path("content");
        try {
            return Optional.of(switch (message.path("role").asText()) {
                case "user" -> new LampMessage.ToAgent(new LampMessageId(node.messageId()), text(content));
                case "assistant" -> new LampMessage.FromAgent(new LampMessageId(node.messageId()), text(content), thinking(content),
                        calls(content), modelOf(message), failureOf(message));
                default -> new LampMessage.ToolResult(new LampMessageId(node.messageId()), new LampToolCallId(message.path("toolCallId").asText("")), text(content),
                        message.path("isError").asBoolean(false));
            });
        } catch (IllegalArgumentException unusable) {
            return Optional.empty();
        }
    }

    /// Why an answer pi recorded failed or was stopped; empty for an answer complete as written.
    /// The engine says the same while the answer is written, in its [LampAgentProgress.MessageFromAgentEnded].
    static Optional<String> failureOf(JsonNode message) {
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

    /// The revision of a head at `messageId` of `conversationId`, read from the history `version`.
    static String revision(String version, String conversationId, String messageId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((version + "\n" + conversationId + "\n" + messageId).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException never) {
            throw new IllegalStateException("every Java runtime has SHA-256", never);
        }
    }

    /// The history version a lamp's `.oillamp/history-version` holds; the first one when there is
    /// no such file.
    static String historyVersion(Optional<String> file) {
        return file.map(String::strip).filter(text -> !text.isEmpty()).orElse(FIRST_VERSION);
    }

    static boolean validId(String id) {
        try {
            InternalEventJsonUtil.requireId(id, "a message");
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static Optional<JsonNode> readLine(String line) {
        if (line.isBlank()) return Optional.empty();
        try {
            return Optional.ofNullable(JSON.readTree(line)).filter(JsonNode::isObject);
        } catch (JacksonException notJson) {
            return Optional.empty();
        }
    }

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
                calls.putIfAbsent(block.path("id").asText(""), new LampToolCall(new LampToolCallId(block.path("id").asText("")), block.path("name").asText(""),
                        arguments.isObject() ? arguments.toString() : "{}"));
            }
        return Tuple.of(LampToolCall.class, List.copyOf(calls.values()));
    }
}
