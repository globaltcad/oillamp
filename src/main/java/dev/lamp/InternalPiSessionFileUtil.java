package dev.lamp;

import dev.cli.LampAgentProgress;
import dev.cli.LampConversation;
import dev.cli.LampConversationTags;
import dev.cli.LampFile;
import dev.cli.LampMessage;
import dev.cli.LampToolCall;

import dev.cli.LampId;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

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
/// - the files of a message as `oillampFiles` in the message, a list of `{"id", "mediaType"}`: those
///   attached to a message to the agent, or sent with the agent's tool `send_file`, in its result;
/// - the text of a message with files as `oillampText`, as the person wrote it. The text pi keeps also
///   lists the files for the agent, and what pi has to say about pictures;
/// - a `custom` entry `oillamp-state` with `data.state`, the shared state as JSON text, for each
///   change, on the line where it happened;
/// - a `custom` entry `oillamp-key` with `data.key`, the key a client gave the conversation;
/// - a `custom` entry `oillamp-tags` with `data.tags`, an object of the tags a client gave it. A tag that
///   breaks the rules of [dev.cli.LampConversationTags] is passed over, and so are those after the most.
///
/// pi keeps a conversation's name as a `session_info` entry, and the last one counts.
/// [Lamp#renameConversation] adds one ([#nameEntry]) while pi may be writing to the same file.
/// pi does not hear of it, so the messages that follow may go on from the entry before the name,
/// which then has nothing after it.
///
/// The agent writes these files, so they are read as the agent's work: a line that is not an entry
/// is passed over, and so is a message that could not be a [LampMessage], or that has the id of
/// one before it.
///
/// pi keeps the pictures of a message in its file too. They are passed over, as the conversation has
/// them as files.
///
/// Pure: it is given the lines, and [Lamp] reads the files.
final class InternalPiSessionFileUtil {

    private InternalPiSessionFileUtil() {}

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String STATE = "oillamp-state";
    private static final String KEY = "oillamp-key";
    private static final String TAGS = "oillamp-tags";
    private static final String FILES = "oillampFiles";
    private static final String TEXT = "oillampText";
    /// How pi writes the role of a message of the agent's into its file.
    private static final String FROM_AGENT = "\"role\":\"assistant\"";
    /// How pi writes a picture into its file, up to the data.
    private static final String PICTURE = "\"type\":\"image\",\"data\":\"";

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
    static Optional<LampConversation> parse(String file, Iterator<String> lines) {
        String id = "";
        // The name from before the first message is the engine's, which says the job.
        Optional<String> nameAtTheStart = Optional.empty();
        Optional<String> newName = Optional.empty();
        boolean begun = false;
        Optional<LampId.ConversationKey> key = Optional.empty();
        Optional<LampConversationTags> tags = Optional.empty();
        Instant started = Instant.EPOCH;
        Instant modified = Instant.EPOCH;
        List<Line> entries = new ArrayList<>();
        while (lines.hasNext()) {
            Optional<JsonNode> read = readLine(lines.next());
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
            begun |= type.equals("message") && record.path("message").path("role").asText().equals("user");
            boolean names = type.equals("session_info");
            if (names && begun) newName = Optional.of(record.path("name").asText(""));
            else if (names) nameAtTheStart = Optional.of(record.path("name").asText(""));
            if (key.isEmpty() && type.equals("custom") && record.path("customType").asText().equals(KEY) && record.path("data").path("key").isTextual())
                key = keyOf(record.path("data").path("key").asText());
            if (tags.isEmpty() && type.equals("custom") && record.path("customType").asText().equals(TAGS) && record.path("data").path("tags").isObject())
                tags = Optional.of(tagsOf(record.path("data").path("tags")));
            // Giving a conversation another name does not add to what was said in it.
            if (!names) modified = at.isAfter(modified) ? at : modified;
            entries.add(new Line(record.path("id").asText(),
                    record.path("parentId").isTextual() ? Optional.of(record.path("parentId").asText()) : Optional.empty(), record));
        }
        if (!isId(id)) return Optional.empty();
        LampConversation conversation = new LampConversation(new LampId.Conversation.Full(id), nameAtTheStart.orElse(""), file,
                started, modified, key, tags.orElseGet(LampConversationTags::none), messages(entries));
        return Optional.of(newName.map(conversation::withName).orElse(conversation));
    }

    /// The tags in `object` that keep to the rules, at most as many as a conversation can have.
    private static LampConversationTags tagsOf(JsonNode object) {
        LampConversationTags tags = LampConversationTags.none();
        for (var field : object.properties()) {
            if (tags.asMap().size() == LampConversationTags.MOST_TAGS) break;
            if (!field.getValue().isTextual()) continue;
            try {
                tags = tags.with(field.getKey(), field.getValue().asText());
            } catch (IllegalArgumentException breaksTheRules) {
                // The agent writes the file, so it may have written anything.
            }
        }
        return tags;
    }

    /// The id of the entry written last among `lines`, where pi goes on when it opens the file.
    static Optional<String> lastEntry(Iterator<String> lines) {
        Optional<String> last = Optional.empty();
        while (lines.hasNext()) last = entryId(lines.next()).or(optional(last));
        return last;
    }

    /// The id of the entry written last before the entry `id`, or the last of all when there is no
    /// such entry.
    static Optional<String> entryBefore(String id, Iterator<String> lines) {
        Optional<String> last = Optional.empty();
        while (lines.hasNext()) {
            Optional<String> entry = entryId(lines.next());
            if (entry.filter(id::equals).isPresent()) return last;
            last = entry.or(optional(last));
        }
        return last;
    }

    private static Optional<String> entryId(String line) {
        return readLine(line).filter(record -> !record.path("type").asText().equals("session") && record.path("id").isTextual())
                             .map(record -> record.path("id").asText());
    }

    private static <T> Supplier<Optional<T>> optional(Optional<T> value) { return () -> value; }

    /// The line that names a conversation `name`, as pi writes one.
    ///
    /// @param id     the new entry's id
    /// @param parent the entry before it. pi goes on from the entry written last when it opens the
    ///               file, so without the right one it would lose what was said before
    static String nameEntry(String id, Optional<String> parent, Instant at, String name) {
        ObjectNode entry = JSON.createObjectNode().put("type", "session_info").put("id", id);
        if (parent.isPresent()) entry.put("parentId", parent.get()); else entry.putNull("parentId");
        return entry.put("timestamp", at.toString()).put("name", name).toString();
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
    /// up to the next message or fork. A name with nothing after it is no fork.
    private static Optional<String> trailingState(Line line, Map<String, List<Line>> children) {
        Optional<String> trailing = Optional.empty();
        Set<String> seen = new HashSet<>();
        Line at = line;
        while (seen.add(at.id())) {
            List<Line> next = children.getOrDefault(at.id(), List.of()).stream().filter(child -> !isOnlyNames(child, children)).toList();
            if (next.size() != 1 || next.getFirst().type().equals("message")) return next.isEmpty() ? trailing : Optional.empty();
            at = next.getFirst();
            if (at.state().isPresent()) trailing = at.state();
        }
        return Optional.empty();
    }

    /// Whether `line` names the conversation, and nothing but other names comes after it.
    private static boolean isOnlyNames(Line line, Map<String, List<Line>> children) {
        Set<String> seen = new HashSet<>();
        List<Line> left = new ArrayList<>(List.of(line));
        while (!left.isEmpty()) {
            Line at = left.removeLast();
            if (!at.type().equals("session_info")) return false;
            if (seen.add(at.id())) left.addAll(children.getOrDefault(at.id(), List.of()));
        }
        return true;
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
                case "user" -> Optional.of(new LampMessage.ToAgent(id, message.path(TEXT).isTextual() ? message.path(TEXT).asText() : text(content), files(message)));
                case "assistant" -> Optional.of(new LampMessage.FromAgent(id, text(content), thinking(content), calls(content),
                        modelOf(message), failureOf(message)));
                case "toolResult" -> Optional.of(new LampMessage.ToolResult(id, new LampId.ToolCall(message.path("toolCallId").asText("")),
                        text(content), message.path("isError").asBoolean(false), files(message)));
                default -> Optional.empty();
            };
        } catch (IllegalArgumentException unusable) {
            return Optional.empty();
        }
    }

    /// The files of a message. The agent can write anything here, so what could not be a file is left out.
    private static Tuple<LampFile> files(JsonNode message) {
        Tuple<LampFile> files = Tuple.of(LampFile.class);
        for (JsonNode file : message.path(FILES)) {
            try {
                files = files.add(new LampFile(new LampId.File(file.path("id").asText("")), file.path("mediaType").asText("")));
            } catch (IllegalArgumentException notAFile) {
                // Passed over, as a line that is no entry is.
            }
        }
        return files;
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
            return Optional.ofNullable(JSON.readTree(withoutPictures(line))).filter(JsonNode::isObject);
        } catch (JacksonException notJson) {
            return Optional.empty();
        }
    }

    /// `line` without the data of its pictures, which can be megabytes. A quotation mark inside a text
    /// is written `\"`, so what is cut out is never part of what someone wrote.
    ///
    /// A message of the agent's is left whole: it has no pictures in its content, and the arguments of
    /// a tool it calls can look like one. A message to the agent and a tool's result have no
    /// arguments, and nothing that is read from them but the texts of their content.
    private static String withoutPictures(String line) {
        int at = line.indexOf(PICTURE);
        if (at < 0 || line.contains(FROM_AGENT)) return line;
        StringBuilder rest = new StringBuilder();
        int kept = 0;
        while (at >= 0) {
            int data = at + PICTURE.length();
            int end = line.indexOf('"', data);
            if (end < 0) break;
            rest.append(line, kept, data);
            kept = end;
            at = line.indexOf(PICTURE, end);
        }
        return rest.append(line, kept, line.length()).toString();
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
