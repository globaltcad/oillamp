package dev.lamp;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import sprouts.Tuple;

/// How a [LampPrompt] travels from an application to the engine: one JSON object, which the
/// application writes to the standard input of `oillamp ask --prompt-stdin`. Both ends are the
/// same version of oillamp, so the format has no version of its own; reading checks everything
/// the factory methods check, so that the engine never takes a prompt an application could not
/// have made.
final class InternalPromptJsonUtil {

    private static final ObjectMapper JSON = new ObjectMapper();

    private InternalPromptJsonUtil() {}

    static String write(LampPrompt prompt) {
        ObjectNode out = JSON.createObjectNode().put("prompt", prompt.prompt());
        prompt.conversation().ifPresent(value -> out.put("conversation", value));
        prompt.after().ifPresent(value -> out.put("after", value));
        prompt.insteadOf().ifPresent(value -> out.put("insteadOf", value));
        prompt.head().ifPresent(head -> {
            ObjectNode written = out.putObject("head").put("conversationId", head.conversationId())
                    .put("messageId", head.messageId()).put("revision", head.revision());
            head.state().ifPresent(state -> written.put("state", state));
        });
        if (prompt.forks()) out.put("fork", true);
        prompt.history().ifPresent(history -> {
            ArrayNode messages = out.putArray("history");
            for (LampMessage message : history.messages()) messages.add(message(message));
        });
        prompt.state().ifPresent(value -> out.put("state", value));
        prompt.messageId().ifPresent(value -> out.put("messageId", value));
        prompt.conversationKey().ifPresent(value -> out.put("conversationKey", value));
        ArrayNode context = out.putArray("context");
        for (LampContext one : prompt.context()) context.addObject().put("description", one.description()).put("value", one.value());
        ArrayNode tools = out.putArray("clientTools");
        for (LampClientTool tool : prompt.clientTools())
            tools.addObject().put("name", tool.name()).put("description", tool.description()).put("parametersJson", tool.parametersJson());
        prompt.answerWithin().ifPresent(within -> out.put("answerWithinMillis", within.toMillis()));
        return out.toString();
    }

    /// The JSON form of one message, also as the engine writes it into a conversation it imports.
    static ObjectNode message(LampMessage message) {
        ObjectNode out = JSON.createObjectNode().put("id", message.id()).put("role", message.role().name())
                .put("text", message.text()).put("reasoning", message.reasoning()).put("failed", message.failed());
        ArrayNode calls = out.putArray("toolCalls");
        for (LampToolCall call : message.toolCalls())
            calls.addObject().put("id", call.id()).put("name", call.name()).put("argumentsJson", call.argumentsJson());
        message.toolCallId().ifPresent(value -> out.put("toolCallId", value));
        message.error().ifPresent(value -> out.put("error", value));
        message.model().ifPresent(value -> out.put("model", value));
        return out;
    }

    static LampPrompt read(String json) {
        JsonNode in;
        try {
            in = JSON.readTree(json);
        } catch (JacksonException notJson) {
            throw new IllegalArgumentException("not a prompt: " + notJson.getOriginalMessage(), notJson);
        }
        if (in == null || !in.isObject()) throw new IllegalArgumentException("not a prompt: not a JSON object");
        Optional<LampConversationHead> head = Optional.empty();
        if (in.path("head").isObject()) {
            JsonNode written = in.path("head");
            head = Optional.of(new LampConversationHead(text(written, "conversationId").orElseThrow(),
                    text(written, "messageId").orElseThrow(), text(written, "state"), text(written, "revision").orElseThrow()));
        }
        Optional<LampTranscript> history = Optional.empty();
        if (in.path("history").isArray()) {
            List<LampMessage> messages = new ArrayList<>();
            for (JsonNode message : in.path("history")) messages.add(message(message));
            history = Optional.of(new LampTranscript(Tuple.of(LampMessage.class, messages)));
        }
        List<LampContext> context = new ArrayList<>();
        for (JsonNode one : in.path("context"))
            context.add(new LampContext(one.path("description").asText(), one.path("value").asText()));
        List<LampClientTool> tools = new ArrayList<>();
        for (JsonNode tool : in.path("clientTools"))
            tools.add(new LampClientTool(tool.path("name").asText(), tool.path("description").asText(), tool.path("parametersJson").asText()));
        Optional<Duration> answerWithin = in.path("answerWithinMillis").isNumber()
                ? Optional.of(Duration.ofMillis(in.path("answerWithinMillis").asLong())) : Optional.empty();
        if (answerWithin.isEmpty() && !tools.isEmpty())
            throw new IllegalArgumentException("not a prompt: client tools without the time to answer them");
        return LampPrompt.of(text(in, "prompt").orElse(""), text(in, "conversation"), text(in, "after"), text(in, "insteadOf"),
                head, in.path("fork").asBoolean(false), history, text(in, "state"), text(in, "messageId"),
                text(in, "conversationKey"), context, tools, answerWithin);
    }

    /// Reads one message of the JSON form [#message(LampMessage)] writes.
    static LampMessage message(JsonNode in) {
        List<LampToolCall> calls = new ArrayList<>();
        for (JsonNode call : in.path("toolCalls"))
            calls.add(new LampToolCall(call.path("id").asText(), call.path("name").asText(), call.path("argumentsJson").asText()));
        LampMessageRole role;
        try {
            role = LampMessageRole.valueOf(in.path("role").asText());
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException("not a message role: " + in.path("role").asText(), unknown);
        }
        return new LampMessage(in.path("id").asText(), role, in.path("text").asText(), in.path("reasoning").asText(""),
                Tuple.of(LampToolCall.class, calls), text(in, "toolCallId"), in.path("failed").asBoolean(false),
                text(in, "error"), text(in, "model"));
    }

    private static Optional<String> text(JsonNode node, String field) {
        return node.path(field).isTextual() ? Optional.of(node.path(field).asText()) : Optional.empty();
    }
}
