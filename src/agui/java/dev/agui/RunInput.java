package dev.agui;

import java.util.Optional;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.lamp.LampId;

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
/// @param context  what the agent is to know during this run: the client's `context`, and its
///                 `system` and `developer` messages
record RunInput(
    LampId.ConversationKey threadId,
    String runId,
    Tuple<Message> messages,
    Optional<String> state,
    Tuple<Tool> tools,
    Tuple<Context> context
) {

    private static final ObjectMapper JSON = new ObjectMapper();

    /// One message of the thread's history.
    sealed interface Message {
        String id();

        /// A message of the person's: `role` `user`.
        record User(String id, String text) implements Message {}

        /// A message of the agent's, `role` `assistant`.
        ///
        /// @param toolCalls the tools it calls, each with its arguments as JSON text
        record Assistant(String id, String text, Tuple<ToolCall> toolCalls) implements Message {}

        /// The result of a tool call, `role` `tool`.
        ///
        /// @param failed whether the client gave an `error`; `text` then says what went wrong
        record ToolResult(String id, String toolCallId, String text, boolean failed) implements Message {}
    }

    record ToolCall(String id, String name, String argumentsJson) {}

    /// A tool the client carries out.
    ///
    /// @param parametersJson the JSON Schema of its arguments
    record Tool(String name, String description, String parametersJson) {}

    record Context(String description, String value) {}

    /// Reads a request's body.
    ///
    /// @throws IllegalArgumentException when `body` is not a `RunAgentInput` this server can take,
    ///                                  saying why, for the client
    static RunInput read(String body) {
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
            String id = text(message, "id");
            switch (message.path("role").asText()) {
                case "user" -> messages = messages.add(new Message.User(id, content(message, "user message " + id)));
                case "assistant" -> messages = messages.add(new Message.Assistant(id, message.path("content").asText(""),
                        toolCalls(message.path("toolCalls"), id)));
                case "tool" -> messages = messages.add(new Message.ToolResult(id, text(message, "toolCallId"),
                        toolOutput(message, id), message.path("error").isTextual()));
                case "system", "developer" -> context = context.add(new Context(
                        "a " + message.path("role").asText() + " message of the client's", content(message, "message " + id)));
                case "activity", "reasoning" -> { }
                default -> throw new IllegalArgumentException("the message " + id + " has the role \""
                        + message.path("role").asText() + "\", which AG-UI does not have");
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
        return new RunInput(threadId, runId, messages, stateJson, tools, context);
    }

    /// The text of a message's `content`: a string, or the text parts of a list of parts.
    private static String content(JsonNode message, String what) {
        JsonNode content = message.path("content");
        if (content.isTextual()) return content.asText();
        if (!content.isArray()) throw new IllegalArgumentException("the " + what + " has no content");
        StringBuilder text = new StringBuilder();
        for (JsonNode part : content) {
            if (!part.path("type").asText().equals("text"))
                throw new IllegalArgumentException("the " + what + " has a part of the type \"" + part.path("type").asText()
                        + "\"; this agent takes text only");
            if (!text.isEmpty()) text.append('\n');
            text.append(part.path("text").asText(""));
        }
        return text.toString();
    }

    /// What a tool message says: its content, or, when it has none, its error.
    private static String toolOutput(JsonNode message, String id) {
        boolean contentGiven = message.path("content").isTextual() || message.path("content").isArray();
        if (!contentGiven && message.path("error").isTextual()) return message.path("error").asText();
        return content(message, "tool message " + id);
    }

    private static Tuple<ToolCall> toolCalls(JsonNode calls, String messageId) {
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
