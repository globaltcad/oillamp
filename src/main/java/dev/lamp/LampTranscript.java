package dev.lamp;

import dev.cli.LampId;
import java.util.HashSet;
import java.util.Set;

import sprouts.Tuple;

/// The messages of one line of a conversation, in order: what [LampConversation#transcript()] reads, and what a
/// client hands to [LampPrompt#importing] as the history of a new conversation.
///
/// A client may build one itself, such as from a chat it kept in another program. It is checked
/// as it is made, so that every transcript is one the agent can be given: each message id occurs
/// once, and each tool result answers a call of an earlier answer, which no other result answers.
///
/// @param messages the messages, the first one first
public record LampTranscript(Tuple<LampMessage> messages) {

    /// @throws IllegalArgumentException when two messages, or two tool calls, have the same id, or
    ///                                  a tool result answers no call of an earlier answer, or a
    ///                                  call another result answered already
    public LampTranscript {
        Set<LampId.Message> messageIds = new HashSet<>();
        Set<LampId.ToolCall> calls = new HashSet<>();
        Set<LampId.ToolCall> answered = new HashSet<>();
        for (LampMessage message : messages) {
            if (!messageIds.add(message.id()))
                throw new IllegalArgumentException("two messages have the id \"" + message.id() + "\"");
            switch (message) {
                case LampMessage.ToAgent _ -> { }
                case LampMessage.FromAgent answer -> {
                    for (LampToolCall call : answer.toolCalls())
                        if (!calls.add(call.id()))
                            throw new IllegalArgumentException("two tool calls have the id \"" + call.id() + "\"");
                }
                case LampMessage.ToolResult result -> {
                    if (!calls.contains(result.toolCallId()))
                        throw new IllegalArgumentException("the tool result \"" + result.id() + "\" answers \""
                                + result.toolCallId() + "\", which no earlier answer called");
                    if (!answered.add(result.toolCallId()))
                        throw new IllegalArgumentException("the tool call \"" + result.toolCallId() + "\" has two results");
                }
            }
        }
    }

    public static LampTranscript of(LampMessage... messages) {
        return new LampTranscript(Tuple.of(LampMessage.class, messages));
    }
}
