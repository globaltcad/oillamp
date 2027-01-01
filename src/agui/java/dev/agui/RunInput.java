package dev.agui;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.cli.LampConversationTags;
import dev.cli.LampFile;
import dev.cli.LampId;

import sprouts.Tuple;

/// What an AG-UI client sends to start a run, its `RunAgentInput`, as far as this server reads it.
///
/// @param threadId the client's thread: which conversation of the agent's it is
/// @param runId    the client's id for this run, which the run's events carry back
/// @param messages the thread's whole history as the client keeps it, the newest last. Messages
///                 of the client's own, `activity` and `reasoning`, are left out
/// @param state    the thread's shared state, as the client has it; empty when the client sent
///                 none, or an empty object, which clients send when they do not use the state
/// @param tools    the tools the client carries out, offered to the agent for this run
/// @param options  what the client asks of this server besides AG-UI
/// @param context  what the agent is to know during this run: the client's `context`, and its
///                 `system` and `developer` messages
record RunInput(
    LampId.ConversationKey threadId,
    String runId,
    Tuple<Message> messages,
    Optional<String> state,
    Tuple<Tool> tools,
    Tuple<Context> context,
    Options options
) {

    /// A file comes as one long text, for which Jackson's own limit of 20 million characters is too low.
    /// The size of the whole request is limited before this reads it.
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build());

    /// One message of the thread's history.
    sealed interface Message {
        String id();

        /// What it says, and its files.
        ///
        /// @param kept the file of an id, if one of the lamp's conversations has it
        Content content(Function<LampId.File, Optional<LampFile>> kept);

        /// A message of the person's: `role` `user`.
        record User(String id, Tuple<Part> parts) implements Message {
            @Override public Content content(Function<LampId.File, Optional<LampFile>> kept) {
                Content content = Content.of(parts, kept);
                // The agent cannot be given an empty one.
                return content.text().isBlank() && content.files().isEmpty() ? new Content("[An empty message.]", content.files()) : content;
            }
        }

        /// A message of the agent's, `role` `assistant`.
        ///
        /// @param toolCalls the tools it calls, each with its arguments as JSON text
        record Assistant(String id, String text, Tuple<ToolCall> toolCalls) implements Message {
            @Override public Content content(Function<LampId.File, Optional<LampFile>> kept) { return new Content(text, Tuple.of(MessageFile.class)); }
        }

        /// The result of a tool call, `role` `tool`.
        ///
        /// @param failed whether the client gave an `error`; [#text()] then says what went wrong
        record ToolResult(String id, String toolCallId, Tuple<Part> parts, boolean failed) implements Message {
            @Override public Content content(Function<LampId.File, Optional<LampFile>> kept) { return Content.of(parts, kept); }

            /// The result as an answer to the agent's call, which can only be text.
            String text() { return Content.textOf(parts); }
        }
    }

    /// One part of a message's `content`.
    sealed interface Part {
        /// A text, or a note in the place of a part the agent cannot use.
        record Text(String text) implements Part {}

        /// A file whose content came with the message.
        record Sent(String type, MessageFile.Sent file) implements Part {}

        /// A file the message only names, by an address that ends as those of this server's files do.
        /// The lamp may have it.
        record Named(String type, LampId.File file) implements Part {}
    }

    /// What a message says, and its files.
    record Content(String text, Tuple<MessageFile> files) {

        private static final String NOT_FETCHED = "sent as an address. This agent only receives files whose content is in the message, or that it has already.";

        private static Content of(Tuple<Part> parts, Function<LampId.File, Optional<LampFile>> kept) {
            Tuple<MessageFile> files = Tuple.of(MessageFile.class);
            List<String> texts = new ArrayList<>();
            for (Part part : parts)
                switch (part) {
                    case Part.Text(String text) -> texts.add(text);
                    case Part.Sent(var _, MessageFile.Sent file) -> files = files.add(file);
                    case Part.Named(String type, LampId.File id) -> {
                        Optional<LampFile> found = kept.apply(id);
                        if (found.isPresent()) files = files.add(new MessageFile.Kept(found.get()));
                        else texts.add(leftOut(type, NOT_FETCHED));
                    }
                }
            return new Content(String.join("\n", texts), files);
        }

        private static String textOf(Tuple<Part> parts) {
            return parts.mapTo(String.class, part -> switch (part) {
                case Part.Text(String text) -> text;
                case Part.Sent(String type, var _) -> leftOut(type, "as this message can only be text.");
                case Part.Named(String type, var _) -> leftOut(type, "as this message can only be text.");
            }).join("\n");
        }

        private static String leftOut(String type, String why) { return "[Left out here: a part of the type \"" + type + "\", " + why + "]"; }
    }

    record ToolCall(String id, String name, String argumentsJson) {}

    /// A tool the client carries out.
    ///
    /// @param parametersJson the JSON Schema of its arguments
    record Tool(String name, String description, String parametersJson) {}

    record Context(String description, String value) {}

    /// The options of oillamp's own, from the object `oillamp` in the run's `forwardedProps`, which
    /// AG-UI keeps free for such. Each is off unless the client sets them to `true`.
    ///
    /// @param keepRunning    the run goes on when the connection that sent it closes
    /// @param refuseOutdated the run is refused when its history does not reach the thread's end
    /// @param refuseBusy     a new message sent while the agent works in the thread is refused with
    ///                       `409` instead of steering into the run in progress
    /// @param acceptsFiles   the client can take files from the agent, so that it may send some
    /// @param watchesDesktop the client shows the agent's desktop when the agent runs `lamp show`
    /// @param notice         what to post, and where, once the agent is done or asks something
    /// @param tags           what the thread is, for a run that starts it; a later run's are passed over
    record Options(boolean keepRunning, boolean refuseOutdated, boolean refuseBusy, boolean acceptsFiles, boolean watchesDesktop, Optional<Notice> notice, LampConversationTags tags) {}

    /// Reads a request's body.
    ///
    /// @throws IllegalArgumentException when `body` is not a `RunAgentInput` this server can take,
    ///                                  saying why, for the client
    /// @throws IOException              when `body` cannot be read to its end
    static RunInput read(InputStream body) throws IOException {
        JsonNode input;
        try {
            input = JSON.readTree(body);
        } catch (JacksonException notJson) {
            throw new IllegalArgumentException("the request body is not JSON: " + notJson.getOriginalMessage());
        }
        if (input == null || !input.isObject()) throw new IllegalArgumentException("the request body is not a JSON object");
        LampId.ConversationKey threadId = new LampId.ConversationKey(text(input, "threadId"));
        String runId = text(input, "runId");
        if (runId.isBlank()) throw new IllegalArgumentException("\"runId\" is empty");

        Tuple<Message> messages = Tuple.of(Message.class);
        Tuple<Context> context = Tuple.of(Context.class);
        JsonNode given = input.path("messages");
        if (!given.isArray()) throw new IllegalArgumentException("\"messages\" is not a list");
        for (JsonNode message : given) {
            switch (text(message, "role")) {
                case "user" -> messages = messages.add(new Message.User(text(message, "id"), parts(message, "user message")));
                case "assistant" -> messages = messages.add(new Message.Assistant(text(message, "id"), message.path("content").asText(""),
                        toolCalls(message.path("toolCalls"))));
                case "tool" -> messages = messages.add(new Message.ToolResult(text(message, "id"), text(message, "toolCallId"),
                        toolOutput(message), message.path("error").isTextual()));
                case "system", "developer" -> context = context.add(new Context(
                        "a " + message.path("role").asText() + " message of the client's", Content.textOf(parts(message, "message"))));
                // `activity` and `reasoning` are the client's own. A role this version of AG-UI does
                // not have is left out, as AG-UI asks, so that a newer client's run goes on.
                default -> { }
            }
        }

        Tuple<Tool> tools = Tuple.of(Tool.class);
        for (JsonNode tool : input.path("tools")) {
            JsonNode parameters = tool.path("parameters");
            tools = tools.add(new Tool(text(tool, "name"), tool.path("description").asText(""),
                    parameters.isObject() ? parameters.toString() : "{\"type\":\"object\",\"properties\":{}}"));
        }
        for (JsonNode item : input.path("context"))
            context = context.add(new Context(item.path("description").asText(""), item.path("value").asText("")));

        JsonNode state = input.path("state");
        Optional<String> stateJson = state.isMissingNode() || state.isNull() || (state.isObject() && state.isEmpty())
                ? Optional.empty() : Optional.of(state.toString());
        JsonNode options = input.path("forwardedProps").path("oillamp");
        return new RunInput(threadId, runId, messages, stateJson, tools, context,
                new Options(options.path("keepRunning").asBoolean(false), options.path("refuseOutdated").asBoolean(false),
                        options.path("refuseBusy").asBoolean(false),
                        options.path("acceptsFiles").asBoolean(false), options.path("watchesDesktop").asBoolean(false), Notice.read(options.path("notify")), tags(options.path("tags"))));
    }

    /// The tags in `tags`, an object of texts, or none when it is missing.
    ///
    /// @throws IllegalArgumentException when it is something else, or the tags break the rules of
    ///                                  [LampConversationTags#of]
    private static LampConversationTags tags(JsonNode tags) {
        if (tags.isMissingNode() || tags.isNull()) return LampConversationTags.none();
        if (!tags.isObject()) throw new IllegalArgumentException("\"forwardedProps.oillamp.tags\" is not an object");
        Map<String, String> read = new LinkedHashMap<>();
        for (var tag : tags.properties()) {
            if (!tag.getValue().isTextual())
                throw new IllegalArgumentException("the value of the tag \"" + tag.getKey() + "\" is not a text");
            read.put(tag.getKey(), tag.getValue().asText());
        }
        return LampConversationTags.of(read);
    }

    /// A part that is not a text. One the agent cannot use leaves a note in its place: AG-UI asks that
    /// it does not fail the run, and the agent should know that something is missing.
    ///
    /// A file is not fetched from an address, as the server could reach what the client cannot. An
    /// address that ends as those of the server's own files do names one the lamp may have.
    private static Part part(JsonNode part) {
        String type = part.path("type").asText("");
        if (!isAFile(part)) return new Part.Text(Content.leftOut(type, "which this agent cannot receive."));
        JsonNode source = part.path("source");
        String value = source.path("value").asText("");
        return switch (source.path("type").asText("")) {
            case "data" -> {
                try {
                    if (!source.path("value").isTextual()) throw new IllegalArgumentException("no content");
                    byte[] content = Base64.getDecoder().decode(value);
                    String mediaType = source.path("mimeType").asText("");
                    yield new Part.Sent(type, MessageFile.Sent.of(nameOf(part, mediaType), mediaType, content));
                } catch (IllegalArgumentException notBase64) {
                    yield new Part.Text(Content.leftOut(type, "whose content is not valid base64."));
                }
            }
            case "url" -> pathOf(value).flatMap(ServedAt::fileAt).<Part>map(file -> new Part.Named(type, file))
                    .orElseGet(() -> new Part.Text(Content.leftOut(type, Content.NOT_FETCHED)));
            default -> new Part.Text(Content.leftOut(type, "which this agent cannot receive."));
        };
    }

    private static Optional<String> pathOf(String address) {
        try {
            return Optional.ofNullable(new URI(address).getRawPath());
        } catch (URISyntaxException notAnAddress) {
            return Optional.empty();
        }
    }

    private static boolean isAFile(JsonNode part) {
        return switch (part.path("type").asText("")) {
            case "image", "audio", "video", "document" -> true;
            default -> false;
        };
    }

    /// The name the client gave a file, or one made from what it is, such as `image.png`.
    private static String nameOf(JsonNode part, String mediaType) {
        String given = part.path("metadata").path("filename").asText("");
        if (!given.isBlank()) return given;
        String subtype = mediaType.replaceFirst("^[^/]*/", "").replaceFirst(";.*", "");
        return part.path("type").asText() + (subtype.matches("[a-z0-9]{1,5}") ? "." + subtype : "");
    }

    /// The parts of a message's `content`: a string, which is one text, or a list of parts.
    private static Tuple<Part> parts(JsonNode message, String what) {
        JsonNode content = message.path("content");
        if (content.isTextual()) return Tuple.of(Part.class, new Part.Text(content.asText()));
        if (!content.isArray()) throw new IllegalArgumentException("the " + what + " " + message.path("id").asText() + " has no content");
        Tuple<Part> parts = Tuple.of(Part.class);
        for (JsonNode part : content)
            parts = parts.add(part.path("type").asText("").equals("text") ? new Part.Text(part.path("text").asText("")) : part(part));
        return parts;
    }

    /// What a tool message says: its content, or, when it has none, its error.
    private static Tuple<Part> toolOutput(JsonNode message) {
        boolean contentGiven = message.path("content").isTextual() || message.path("content").isArray();
        if (!contentGiven && message.path("error").isTextual()) return Tuple.of(Part.class, new Part.Text(message.path("error").asText()));
        return parts(message, "tool message");
    }

    private static Tuple<ToolCall> toolCalls(JsonNode calls) {
        Tuple<ToolCall> read = Tuple.of(ToolCall.class);
        for (JsonNode call : calls) {
            JsonNode function = call.path("function");
            String arguments = function.path("arguments").asText("");
            read = read.add(new ToolCall(text(call, "id"), text(function, "name"), arguments.isBlank() ? "{}" : arguments));
        }
        return read;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual()) throw new IllegalArgumentException("\"" + field + "\" is missing, or not text");
        return value.asText();
    }
}
