package dev.lamp;

import dev.cli.LampId;
import java.util.Optional;

/// Where a conversation stands at one of its messages, and the state that goes with it: what
/// [Lamp#conversationHead] reads, and what [LampPrompt#continueFrom] and [LampPrompt#forkFrom]
/// take.
///
/// A conversation can carry a JSON document that clients and the agent share, such as a plan both
/// edit. Each change to it is stored on the branch where it happened, so every branch of the
/// conversation has its own state.
///
/// @param conversationId the conversation's id
/// @param messageId      the [message][LampMessage#id()] it stands at; for the head of the whole
///                       conversation, the message written last
/// @param state          the shared state at that message: the last change before it on its
///                       branch, or, for a message that ends its branch, the last change at all. As
///                       JSON text; empty when the branch never had any. The JSON value `null` is a
///                       state
/// @param revision       which version of the lamp's history the head was read from. Opaque:
///                       compare it, never read it. Two heads at the same message read from the
///                       same history have the same revision; one read after the lamp was restored,
///                       reset or switched to another branch of its history has another, even where
///                       the message and the state look as they did. Stopping and starting the lamp
///                       does not change it
public record LampConversationHead(LampId.Conversation.Full conversationId, LampId.Message messageId, Optional<String> state, String revision) {}
