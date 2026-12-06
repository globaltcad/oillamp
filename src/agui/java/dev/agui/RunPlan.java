package dev.agui;

import java.time.Duration;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import dev.lamp.LampClientTool;
import dev.lamp.LampConversation;
import dev.lamp.LampConversationHead;
import dev.lamp.LampId;
import dev.lamp.LampMessage;
import dev.lamp.LampPrompt;
import dev.lamp.LampToolCall;
import dev.lamp.LampTranscript;

import sprouts.Tuple;

/// What a client's run asks of the agent, worked out from the thread's history the client sent,
/// the agent's conversation for that thread, and the tool calls the agent waits for.
///
/// An AG-UI client sends the thread's whole history with each run, the newest message last. The
/// agent's conversation keeps the same messages, under the same ids: the person's messages under
/// the ids the client gave them, and the agent's under the ids the run's events gave the client.
/// So the history says where in the conversation the client stands:
///
/// - a thread the agent has no conversation for starts one, with the history before the newest
///   message as what was said before;
/// - a history that is the conversation's line up to one of its messages goes on after that
///   message: where the conversation ends, or on a new branch from earlier, when the person went
///   back;
/// - a history with only the newest message starts the conversation again, instead of its first
///   message;
/// - a history with a message the conversation does not have, or out of its order, is refused:
///   the client and the agent disagree on what was said.
///
/// A client answers tools it carries out with the results as the newest messages. When the agent
/// still waits for them, they are its answers. When it no longer does, because the time to answer
/// ran out or the session ended, they reach the agent as a new message that says so.
sealed interface RunPlan {

    /// How long the agent waits for a client to answer a call of one of its tools.
    Duration ANSWER_WITHIN = Duration.ofMinutes(10);

    /// The results answer tool calls the agent waits for.
    record Answer(Tuple<RunInput.Message.ToolResult> results) implements RunPlan {}

    /// A new message to the agent.
    ///
    /// @param messageId the client's id for the message, which the conversation keeps; empty for
    ///                  a message the server writes, about results that came too late
    record Prompt(String text, Optional<String> messageId, Where where) implements RunPlan {}

    /// The run is refused before it starts, with an HTTP status and why, for the client.
    record Refuse(int status, String why) implements RunPlan {}

    /// Where in the agent's conversations a new message goes.
    sealed interface Where {
        /// In a new conversation for the thread, which begins with `history`, if any.
        record NewConversation(Optional<LampTranscript> history) implements Where {}

        /// After `message`, which ends the conversation's line when `atTheEnd`.
        record After(LampId.Message message, boolean atTheEnd) implements Where {}

        /// Instead of the conversation's first message, `message`.
        record InsteadOfFirst(LampId.Message message) implements Where {}
    }

    /// @param waitingFor the calls of the client's tools the agent waits for in this thread
    static RunPlan of(RunInput input, Optional<LampConversation> conversation, Set<String> waitingFor) {
        Tuple<RunInput.Message> messages = input.messages();
        if (messages.isEmpty()) return new Refuse(400, "the run has no messages");
        Tuple<RunInput.Message.ToolResult> results = trailingResults(messages);

        if (!waitingFor.isEmpty()) {
            Tuple<RunInput.Message.ToolResult> answers = results.retainIf(result -> waitingFor.contains(result.toolCallId()));
            if (!answers.isEmpty()) return new Answer(answers);
            return new Refuse(409, "the agent waits for the result of the tool call " + String.join(", ", waitingFor)
                    + "; send it as a tool message first");
        }

        RunInput.Message newest = messages.last();
        String text;
        Optional<String> messageId;
        Tuple<RunInput.Message> history;
        switch (newest) {
            case RunInput.Message.User user -> {
                text = user.text();
                messageId = Optional.of(user.id());
                history = messages.removeLast();
            }
            case RunInput.Message.ToolResult _ -> {
                if (conversation.isEmpty())
                    return new Refuse(400, "the thread is new to the agent, so it called no tools; a new thread begins with a user message");
                text = tooLate(results);
                messageId = Optional.empty();
                history = messages;
            }
            case RunInput.Message.Assistant _ -> {
                return new Refuse(400, "the newest message is the agent's; send a user message, or the results of its tool calls");
            }
        }

        if (conversation.isEmpty()) {
            if (history.isEmpty()) return new Prompt(text, messageId, new Where.NewConversation(Optional.empty()));
            try {
                return new Prompt(text, messageId, new Where.NewConversation(Optional.of(transcript(history))));
            } catch (IllegalArgumentException unusable) {
                return new Refuse(400, "the thread's history cannot be the start of a conversation: " + unusable.getMessage());
            }
        }
        return placed(text, messageId, history, conversation.get());
    }

    /// The message, after the message of `conversation` that `history` ends at.
    private static RunPlan placed(String text, Optional<String> messageId, Tuple<RunInput.Message> history, LampConversation conversation) {
        if (history.isEmpty()) {
            Optional<LampConversation.Entry> first = conversation.roots().stream()
                    .filter(entry -> entry.message() instanceof LampMessage.ToAgent).findFirst();
            if (first.isEmpty()) return new Refuse(409, "the agent's conversation for this thread does not begin with a user message");
            return new Prompt(text, messageId, new Where.InsteadOfFirst(first.get().id()));
        }
        Tuple<LampId.Message> ids = Tuple.of(LampId.Message.class);
        for (RunInput.Message message : history) {
            Optional<LampId.Message> found = idInConversation(message, conversation);
            if (found.isEmpty())
                return new Refuse(409, "the message " + message.id() + " is not in the agent's conversation for this thread");
            ids = ids.add(found.get());
        }
        LampId.Message last = ids.last();
        Set<LampId.Message> line = new HashSet<>();
        conversation.lineTo(last).forEach(entry -> line.add(entry.id()));
        for (LampId.Message id : ids)
            if (!line.contains(id))
                return new Refuse(409, "the thread's messages are not in the order of the agent's conversation: " + id
                        + " is not on the way to " + last);
        return new Prompt(text, messageId, new Where.After(last, conversation.leaf().filter(last::equals).isPresent()));
    }

    /// The id the conversation keeps `message` under: its own, or, for a result of a tool the
    /// client carries out, which the conversation keeps under an id of its own, the id of the
    /// conversation's result of the same call.
    private static Optional<LampId.Message> idInConversation(RunInput.Message message, LampConversation conversation) {
        Optional<LampId.Message> own = asMessageId(message.id()).flatMap(conversation::entry).map(LampConversation.Entry::id);
        if (own.isPresent() || !(message instanceof RunInput.Message.ToolResult result)) return own;
        return conversation.entries().stream()
                .filter(entry -> entry.message() instanceof LampMessage.ToolResult stored && stored.toolCallId().value().equals(result.toolCallId()))
                .map(LampConversation.Entry::id).findFirst();
    }

    private static Optional<LampId.Message> asMessageId(String id) {
        try {
            return Optional.of(new LampId.Message(id));
        } catch (IllegalArgumentException notAnId) {
            return Optional.empty();
        }
    }

    /// The tool results at the end of the history.
    private static Tuple<RunInput.Message.ToolResult> trailingResults(Tuple<RunInput.Message> messages) {
        Tuple<RunInput.Message.ToolResult> results = Tuple.of(RunInput.Message.ToolResult.class);
        for (int i = messages.size() - 1; i >= 0 && messages.get(i) instanceof RunInput.Message.ToolResult result; i--)
            results = results.addAt(0, result);
        return results;
    }

    /// The message that gives the agent results it stopped waiting for.
    private static String tooLate(Tuple<RunInput.Message.ToolResult> results) {
        StringBuilder text = new StringBuilder("The client sent these results of your tool calls after you had stopped waiting for them.");
        for (RunInput.Message.ToolResult result : results)
            text.append("\n\nThe call ").append(result.toolCallId()).append(result.failed() ? " failed: " : " returned: ").append(result.text());
        return text.toString();
    }

    /// `history` as the messages a new conversation begins with.
    ///
    /// @throws IllegalArgumentException when a message cannot be one, such as a tool result that
    ///                                  answers no call before it
    private static LampTranscript transcript(Tuple<RunInput.Message> history) {
        return new LampTranscript(history.mapTo(LampMessage.class, message -> switch (message) {
            case RunInput.Message.User user -> new LampMessage.ToAgent(new LampId.Message(user.id()), user.text());
            case RunInput.Message.Assistant assistant -> new LampMessage.FromAgent(new LampId.Message(assistant.id()), assistant.text(), "",
                    assistant.toolCalls().mapTo(LampToolCall.class, call ->
                            new LampToolCall(new LampId.ToolCall(call.id()), call.name(), call.argumentsJson())),
                    Optional.empty(), Optional.empty());
            case RunInput.Message.ToolResult result -> new LampMessage.ToolResult(new LampId.Message(result.id()),
                    new LampId.ToolCall(result.toolCallId()), result.text(), result.failed());
        }));
    }

    /// The prompt for `plan`, with what else `input` gives the run: its state, its context and the
    /// client's tools.
    ///
    /// @param heads  the conversation's head at a message, as [dev.lamp.Lamp#conversationHead] reads it
    /// @throws IllegalArgumentException when `input` gives something a prompt cannot have, such as
    ///                                  a blank message or a tool without a description, or the
    ///                                  head is gone
    static LampPrompt prompt(Prompt plan, RunInput input, Function<LampId.Message, Optional<LampConversationHead>> heads) {
        LampPrompt prompt = switch (plan.where()) {
            case Where.NewConversation fresh -> fresh.history()
                    .map(history -> LampPrompt.importing(history, plan.text()))
                    .orElseGet(() -> LampPrompt.fresh(plan.text()))
                    .withConversationKey(input.threadId());
            case Where.After after -> {
                LampConversationHead head = heads.apply(after.message())
                        .orElseThrow(() -> new IllegalArgumentException("the message " + after.message() + " is gone from the conversation"));
                yield after.atTheEnd() ? LampPrompt.continueFrom(head, plan.text()) : LampPrompt.forkFrom(head, plan.text());
            }
            case Where.InsteadOfFirst instead -> LampPrompt.insteadOf(heads.apply(instead.message())
                    .orElseThrow(() -> new IllegalArgumentException("the message " + instead.message() + " is gone from the conversation")),
                    plan.text());
        };
        if (plan.messageId().isPresent()) prompt = prompt.withMessageId(new LampId.Message(plan.messageId().get()));
        if (input.state().isPresent()) prompt = prompt.withState(input.state().get());
        for (RunInput.Context context : input.context()) prompt = prompt.withContext(context.description(), context.value());
        if (!input.tools().isEmpty())
            prompt = prompt.withClientTools(ANSWER_WITHIN, input.tools().stream()
                    .map(tool -> new LampClientTool(tool.name(), tool.description(), tool.parametersJson()))
                    .toArray(LampClientTool[]::new));
        return prompt;
    }
}
