package dev.oillamp;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;

import dev.lamp.Lamp;
import dev.lamp.LampConversation;

/// One of pi's conversation files, as the session reads it to check a question before the agent
/// gets it: which message ids the conversation has, which entry holds a message, whether a
/// message has a successor, and the key a client gave it.
///
/// A message's id is the `oillampId` oillamp's extension wrote into it, or else pi's entry id: the
/// same rule `dev.lamp`'s transcript reader follows (`InternalTranscriptUtil`). The agent writes
/// the file, so it is read as the agent's work: through [FilesystemUtil#readInAgentHome], and
/// a line that is not an entry is passed over.
final class ConversationFile {

    /// The `custom` entry that holds a conversation's key.
    static final String KEY = "oillamp-key";

    private record Node(String entryId, Optional<String> parent, boolean message, boolean question, String messageId,
                        Optional<String> key) {}

    private final LampConversation conversation;
    private final List<Node> nodes;

    private ConversationFile(LampConversation conversation, List<Node> nodes) {
        this.conversation = conversation;
        this.nodes = nodes;
    }

    /// The conversation `id` of the lamp, by its id or a unique beginning of it; empty when there is
    /// no such conversation or its file cannot be read.
    static Optional<ConversationFile> read(LampLayout layout, String id) {
        Optional<LampConversation> found = Lamp.conversation(layout.root(), id);
        if (found.isEmpty()) return Optional.empty();
        try {
            Optional<String> text = FilesystemUtil.readInAgentHome(layout.agentDir(), Path.of(found.get().file()));
            return text.map(lines -> new ConversationFile(found.get(), nodesOf(lines)));
        } catch (IOException unreadable) {
            return Optional.empty();
        }
    }

    LampConversation conversation() { return conversation; }

    /// Every message id the conversation has, on all its branches.
    Set<String> messageIds() {
        Set<String> ids = new HashSet<>();
        for (Node node : nodes) if (node.message()) ids.add(node.messageId());
        return ids;
    }

    /// The entry that holds the message `messageId`.
    Optional<String> entryOf(String messageId) {
        return message(messageId).map(Node::entryId);
    }

    /// Whether `messageId` is a question, a message to the agent.
    boolean isQuestion(String messageId) {
        return message(messageId).filter(Node::question).isPresent();
    }

    /// Whether a message follows the message `messageId`, on any branch after it.
    boolean hasMessageAfter(String messageId) {
        Optional<Node> start = message(messageId);
        if (start.isEmpty()) return false;
        Set<String> reached = new HashSet<>(Set.of(start.get().entryId()));
        boolean grew = true;
        while (grew) {
            grew = false;
            for (Node node : nodes)
                if (node.parent().filter(reached::contains).isPresent() && reached.add(node.entryId())) {
                    if (node.message()) return true;
                    grew = true;
                }
        }
        return false;
    }

    Optional<String> key() {
        return nodes.stream().flatMap(node -> node.key().stream()).findFirst();
    }

    private Optional<Node> message(String messageId) {
        return nodes.stream().filter(node -> node.message() && node.messageId().equals(messageId)).findFirst();
    }

    private static List<Node> nodesOf(String text) {
        List<Node> nodes = new ArrayList<>();
        for (String line : text.lines().toList()) {
            Optional<JsonNode> record = JsonUtil.parse(line).filter(JsonNode::isObject);
            if (record.isEmpty() || !record.get().path("id").isTextual()) continue;
            JsonNode entry = record.get();
            String type = entry.path("type").asText();
            String role = entry.path("message").path("role").asText();
            boolean message = type.equals("message") && Set.of("user", "assistant", "toolResult").contains(role);
            JsonNode given = entry.path("message").path("oillampId");
            String entryId = entry.path("id").asText();
            String messageId = given.isTextual() && validId(given.asText()) ? given.asText() : entryId;
            Optional<String> key = type.equals("custom") && entry.path("customType").asText().equals(KEY)
                    && entry.path("data").path("key").isTextual()
                    ? Optional.of(entry.path("data").path("key").asText()) : Optional.empty();
            nodes.add(new Node(entryId, entry.path("parentId").isTextual() ? Optional.of(entry.path("parentId").asText()) : Optional.empty(),
                    message, message && role.equals("user"), messageId, key));
        }
        return List.copyOf(nodes);
    }

    /// The ids `dev.lamp` accepts for a message: 1 to 256 characters without spaces or control
    /// characters.
    static boolean validId(String id) {
        return !id.isEmpty() && id.length() <= 256
                && id.codePoints().allMatch(c -> c > ' ' && !Character.isISOControl(c) && !Character.isWhitespace(c));
    }
}
