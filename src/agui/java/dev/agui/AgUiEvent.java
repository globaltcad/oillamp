package dev.agui;

import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.cli.LampFile;
import dev.cli.LampMessage;
import dev.cli.LampToolCall;

import sprouts.Tuple;

/// One event of the AG-UI protocol, as the server sends it to a client: one Server-Sent Event,
/// whose data is [#json].
///
/// Only the events this server sends are here. Their names and fields are AG-UI 1.0's
/// (`docs.ag-ui.com/spec/1.0`).
sealed interface AgUiEvent {

    ObjectMapper JSON = new ObjectMapper();

    /// The version of AG-UI this server speaks, which every run says.
    String PROTOCOL_VERSION = "1.0";

    /// The event as AG-UI writes it: a JSON object with its `type` first.
    ///
    /// @param here the address the client reached this server by, for the addresses of files
    ObjectNode json(ServedAt here);

    /// Whether the event is the last of its run.
    default boolean endsTheRun() {
        return switch (this) {
            case RunFinished _, RunCancelled _, RunError _ -> true;
            default -> false;
        };
    }

    /// Whether the event tells a part of a message or of a tool call, rather than something about
    /// the run or the whole thread.
    default boolean isOfAMessage() {
        return switch (this) {
            case RunStarted _, RunFinished _, RunCancelled _, RunError _, StateSnapshot _, MessagesSnapshot _ -> false;
            default -> true;
        };
    }

    private static ObjectNode typed(String type) {
        return JSON.createObjectNode().put("type", type);
    }

    /// The first event of a run: the server accepted it. The run may still wait behind others.
    record RunStarted(String threadId, String runId) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) {
            return typed("RUN_STARTED").put("threadId", threadId).put("runId", runId).put("protocolVersion", PROTOCOL_VERSION);
        }
    }

    /// The last event of a run that ended well, or that the agent ended by calling tools the
    /// client carries out. `pendingToolCallIds` then lists every call without a result, as AG-UI
    /// has it, also one of a tool of the agent's own that waits its turn behind the client's.
    record RunFinished(String threadId, String runId, List<String> pendingToolCallIds) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) {
            ObjectNode json = typed("RUN_FINISHED").put("threadId", threadId).put("runId", runId);
            if (!pendingToolCallIds.isEmpty()) {
                ObjectNode outcome = json.putObject("outcome").put("type", "success");
                ArrayNode pending = outcome.putArray("pendingToolCallIds");
                pendingToolCallIds.forEach(pending::add);
            }
            return json;
        }
    }

    /// The last event of a run that was stopped, by a person or at the lamp's time limit.
    record RunCancelled(String threadId, String runId) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) {
            ObjectNode json = typed("RUN_FINISHED").put("threadId", threadId).put("runId", runId);
            json.putObject("outcome").put("type", "cancelled");
            return json;
        }
    }

    /// The last event of a run that failed.
    ///
    /// @param code how it failed, such as `FAILED` or `INTERRUPTED`
    record RunError(String message, String code) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("RUN_ERROR").put("message", message).put("code", code); }
    }

    record TextMessageStart(String messageId) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("TEXT_MESSAGE_START").put("messageId", messageId).put("role", "assistant"); }
    }

    /// @param delta never empty
    record TextMessageContent(String messageId, String delta) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("TEXT_MESSAGE_CONTENT").put("messageId", messageId).put("delta", delta); }
    }

    record TextMessageEnd(String messageId) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("TEXT_MESSAGE_END").put("messageId", messageId); }
    }

    /// The model's reasoning begins, as a message of its own, `messageId`.
    record ReasoningStart(String messageId) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("REASONING_START").put("messageId", messageId); }
    }

    record ReasoningMessageStart(String messageId) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("REASONING_MESSAGE_START").put("messageId", messageId).put("role", "reasoning"); }
    }

    record ReasoningMessageContent(String messageId, String delta) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("REASONING_MESSAGE_CONTENT").put("messageId", messageId).put("delta", delta); }
    }

    record ReasoningMessageEnd(String messageId) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("REASONING_MESSAGE_END").put("messageId", messageId); }
    }

    record ReasoningEnd(String messageId) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("REASONING_END").put("messageId", messageId); }
    }

    /// @param parentMessageId the agent's message that calls the tool
    record ToolCallStart(String toolCallId, String toolCallName, String parentMessageId) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) {
            return typed("TOOL_CALL_START").put("toolCallId", toolCallId).put("toolCallName", toolCallName)
                    .put("parentMessageId", parentMessageId);
        }
    }

    /// @param delta a piece of the call's arguments, as JSON text
    record ToolCallArgs(String toolCallId, String delta) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("TOOL_CALL_ARGS").put("toolCallId", toolCallId).put("delta", delta); }
    }

    record ToolCallEnd(String toolCallId) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) { return typed("TOOL_CALL_END").put("toolCallId", toolCallId); }
    }

    /// The result of a tool the agent carried out itself, a message of its own, `messageId`.
    ///
    /// @param files the files the agent sent with the call
    record ToolCallResult(String messageId, String toolCallId, String content, Tuple<LampFile> files) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) {
            ObjectNode json = typed("TOOL_CALL_RESULT").put("messageId", messageId).put("toolCallId", toolCallId);
            json.set("content", said(content, files, true, here));
            return json.put("role", "tool");
        }
    }

    /// What a message says: its text, or, with files, a list of parts, the text first if there is any.
    ///
    /// @param forThePerson whether the files are for the person, and not something the agent read
    private static JsonNode said(String text, Tuple<LampFile> files, boolean forThePerson, ServedAt here) {
        if (files.isEmpty()) return JSON.getNodeFactory().textNode(text);
        ArrayNode parts = JSON.createArrayNode();
        if (!text.isBlank()) parts.addObject().put("type", "text").put("text", text);
        for (LampFile file : files) {
            String family = file.mediaType().substring(0, file.mediaType().indexOf('/'));
            ObjectNode part = parts.addObject().put("type", switch (family) {
                case "image", "audio", "video" -> family;
                default -> "document";
            });
            part.putObject("source").put("type", "url").put("value", here.addressOf(file)).put("mimeType", file.mediaType());
            ObjectNode metadata = part.putObject("metadata").put("filename", file.name());
            if (forThePerson) metadata.putArray("audience").add("user");
        }
        return parts;
    }

    /// The conversation's shared state, whole, as it is now.
    /// The agent asks the person to look at its desktop, with `lamp show`: an activity of
    /// oillamp's own, for clients that watch desktops, with the agent's words and the address of
    /// [Endpoint]'s `GET /desktop`. AG-UI has clients pass over activities they do not know.
    record DesktopShown(String messageId, String what) implements AgUiEvent {
        static final String TYPE = "oillamp.desktop";

        @Override public ObjectNode json(ServedAt here) {
            ObjectNode json = typed("ACTIVITY_SNAPSHOT").put("messageId", messageId).put("activityType", TYPE);
            json.putObject("content").put("what", what).put("url", here.base() + "/desktop");
            return json;
        }
    }

    record StateSnapshot(JsonNode snapshot) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) {
            ObjectNode json = typed("STATE_SNAPSHOT");
            json.set("snapshot", snapshot);
            return json;
        }
    }

    /// The finished messages of the thread, whole and in order. A client replaces what it has of
    /// them, and drops the messages it has and the snapshot has not.
    ///
    /// What the model thought before a message is a reasoning message of its own in AG-UI. A client
    /// takes a snapshot with any reasoning message to have them all, so it has them all.
    ///
    /// @param openReasoning the id of the reasoning message whose events follow the snapshot, if
    ///                      any. It is last, and empty, so that the events fill it: a client that
    ///                      has a part of it would otherwise add the whole text to that part
    record MessagesSnapshot(List<LampMessage> messages, Optional<String> openReasoning) implements AgUiEvent {
        @Override public ObjectNode json(ServedAt here) {
            ObjectNode json = typed("MESSAGES_SNAPSHOT");
            ArrayNode list = json.putArray("messages");
            for (LampMessage message : messages) {
                String id = message.id().value();
                switch (message) {
                    case LampMessage.ToAgent toAgent -> list.addObject().put("id", id).put("role", "user")
                            .set("content", said(toAgent.text(), toAgent.files(), false, here));
                    case LampMessage.FromAgent fromAgent -> {
                        if (!fromAgent.reasoning().isEmpty())
                            list.addObject().put("id", Translation.reasoningId(id)).put("role", "reasoning").put("content", fromAgent.reasoning());
                        ObjectNode assistant = list.addObject().put("id", id).put("role", "assistant").put("content", fromAgent.text());
                        if (fromAgent.toolCalls().isEmpty()) continue;
                        ArrayNode calls = assistant.putArray("toolCalls");
                        for (LampToolCall call : fromAgent.toolCalls())
                            calls.addObject().put("id", call.id().value()).put("type", "function")
                                    .putObject("function").put("name", call.name()).put("arguments", call.argumentsJson());
                    }
                    case LampMessage.ToolResult result -> {
                        ObjectNode tool = list.addObject().put("id", id).put("role", "tool")
                                .put("toolCallId", result.toolCallId().value());
                        tool.set("content", said(result.text(), result.files(), true, here));
                        if (result.failed()) tool.put("error", result.text());
                    }
                }
            }
            openReasoning.ifPresent(id -> list.addObject().put("id", id).put("role", "reasoning").put("content", ""));
            return json;
        }
    }
}
