package dev.agui;

import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.cli.LampMessage;
import dev.cli.LampToolCall;

/// One event of the AG-UI protocol, as the server sends it to a client: one Server-Sent Event,
/// whose data is [#json()].
///
/// Only the events this server sends are here. Their names and fields are AG-UI 1.0's
/// (`docs.ag-ui.com/spec/1.0`).
sealed interface AgUiEvent {

    ObjectMapper JSON = new ObjectMapper();

    /// The version of AG-UI this server speaks, which every run says.
    String PROTOCOL_VERSION = "1.0";

    /// The event as AG-UI writes it: a JSON object with its `type` first.
    ObjectNode json();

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
        @Override public ObjectNode json() {
            return typed("RUN_STARTED").put("threadId", threadId).put("runId", runId).put("protocolVersion", PROTOCOL_VERSION);
        }
    }

    /// The last event of a run that ended well, or that the agent ended by calling tools the
    /// client carries out. `pendingToolCallIds` then lists every call without a result, as AG-UI
    /// has it, also one of a tool of the agent's own that waits its turn behind the client's.
    record RunFinished(String threadId, String runId, List<String> pendingToolCallIds) implements AgUiEvent {
        @Override public ObjectNode json() {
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
        @Override public ObjectNode json() {
            ObjectNode json = typed("RUN_FINISHED").put("threadId", threadId).put("runId", runId);
            json.putObject("outcome").put("type", "cancelled");
            return json;
        }
    }

    /// The last event of a run that failed.
    ///
    /// @param code how it failed, such as `FAILED` or `INTERRUPTED`
    record RunError(String message, String code) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("RUN_ERROR").put("message", message).put("code", code); }
    }

    record TextMessageStart(String messageId) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("TEXT_MESSAGE_START").put("messageId", messageId).put("role", "assistant"); }
    }

    /// @param delta never empty
    record TextMessageContent(String messageId, String delta) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("TEXT_MESSAGE_CONTENT").put("messageId", messageId).put("delta", delta); }
    }

    record TextMessageEnd(String messageId) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("TEXT_MESSAGE_END").put("messageId", messageId); }
    }

    /// The model's reasoning begins, as a message of its own, `messageId`.
    record ReasoningStart(String messageId) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("REASONING_START").put("messageId", messageId); }
    }

    record ReasoningMessageStart(String messageId) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("REASONING_MESSAGE_START").put("messageId", messageId).put("role", "reasoning"); }
    }

    record ReasoningMessageContent(String messageId, String delta) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("REASONING_MESSAGE_CONTENT").put("messageId", messageId).put("delta", delta); }
    }

    record ReasoningMessageEnd(String messageId) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("REASONING_MESSAGE_END").put("messageId", messageId); }
    }

    record ReasoningEnd(String messageId) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("REASONING_END").put("messageId", messageId); }
    }

    /// @param parentMessageId the agent's message that calls the tool
    record ToolCallStart(String toolCallId, String toolCallName, String parentMessageId) implements AgUiEvent {
        @Override public ObjectNode json() {
            return typed("TOOL_CALL_START").put("toolCallId", toolCallId).put("toolCallName", toolCallName)
                    .put("parentMessageId", parentMessageId);
        }
    }

    /// @param delta a piece of the call's arguments, as JSON text
    record ToolCallArgs(String toolCallId, String delta) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("TOOL_CALL_ARGS").put("toolCallId", toolCallId).put("delta", delta); }
    }

    record ToolCallEnd(String toolCallId) implements AgUiEvent {
        @Override public ObjectNode json() { return typed("TOOL_CALL_END").put("toolCallId", toolCallId); }
    }

    /// The result of a tool the agent carried out itself, a message of its own, `messageId`.
    record ToolCallResult(String messageId, String toolCallId, String content) implements AgUiEvent {
        @Override public ObjectNode json() {
            return typed("TOOL_CALL_RESULT").put("messageId", messageId).put("toolCallId", toolCallId)
                    .put("content", content).put("role", "tool");
        }
    }

    /// The conversation's shared state, whole, as it is now.
    record StateSnapshot(JsonNode snapshot) implements AgUiEvent {
        @Override public ObjectNode json() {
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
        @Override public ObjectNode json() {
            ObjectNode json = typed("MESSAGES_SNAPSHOT");
            ArrayNode list = json.putArray("messages");
            for (LampMessage message : messages) {
                String id = message.id().value();
                switch (message) {
                    case LampMessage.ToAgent toAgent -> list.addObject().put("id", id).put("role", "user").put("content", toAgent.text());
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
                                .put("toolCallId", result.toolCallId().value()).put("content", result.text());
                        if (result.failed()) tool.put("error", result.text());
                    }
                }
            }
            openReasoning.ifPresent(id -> list.addObject().put("id", id).put("role", "reasoning").put("content", ""));
            return json;
        }
    }
}
