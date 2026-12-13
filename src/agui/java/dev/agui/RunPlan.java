package dev.agui;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import dev.cli.LampClientTool;
import dev.cli.LampConversation;
import dev.cli.LampConversationHead;
import dev.cli.LampId;
import dev.cli.LampMessage;
import dev.cli.LampPrompt;
import dev.cli.LampToolCall;
import dev.cli.LampTranscript;

import sprouts.Tuple;

/// What a client's run asks of the agent, worked out from the thread's history the client sent,
/// the agent's conversation for that thread, and the tool calls the agent waits for.
///
/// An AG-UI client sends the thread's whole history with each run, the newest message last. The
/// agent's conversation keeps the same messages, under the same ids: the person's messages under
/// the ids the client gave them, and the agent's under the ids the run's events gave the client.
/// So the last message of the history that the conversation has says where the client stands:
///
/// - a thread the agent has no conversation for starts one, with the history before the newest
///   message as what was said before;
/// - otherwise the new message goes after that last message: where the conversation ends, or on a
///   new branch from earlier, when the person went back;
/// - a history without any message of the conversation's starts it again, instead of its first
///   message.
///
/// The two can differ in what the person said. A client keeps a message the server refused, such as
/// one sent while the agent worked. Such messages after the last one both have reach the agent
/// together with the new one; earlier ones do not matter any more. A message the client sends again,
/// because its connection was lost, has an id the conversation has already; it gets a new one
/// there, on a branch of its own. What the agent said is the conversation's: a history with a
/// message of the agent's that the conversation does not have, or has on another branch, is refused.
///
/// A client answers tools it carries out with their results. When the agent still waits for them,
/// they are its answers, and a message of the person's after them is for when the agent is done
/// with those. When it no longer waits, because the time to answer ran out or the session ended,
/// they reach the agent as a new message that says so, unless another client answered first.
sealed interface RunPlan {

    /// How long the agent waits for a client to answer a call of one of its tools.
    Duration ANSWER_WITHIN = Duration.ofMinutes(10);

    /// The results answer tool calls the agent waits for.
    ///
    /// @param next what the person said after them, for when the agent is done with them
    record Answer(Tuple<RunInput.Message.ToolResult> results, Optional<Said> next) implements RunPlan {}

    /// What the person said: one message, or several the agent has not received yet, as one text.
    ///
    /// @param messageId the client's id for the newest of them
    record Said(String text, String messageId) {
        private static Optional<Said> all(Iterable<RunInput.Message> messages) {
            Optional<Said> said = Optional.empty();
            for (RunInput.Message message : messages)
                if (message instanceof RunInput.Message.User user)
                    said = Optional.of(new Said(said.map(before -> before.text() + "\n\n").orElse("") + user.text(), user.id()));
            return said;
        }
    }

    /// A new message to the agent.
    ///
    /// @param messageId the client's id for the message, which the conversation keeps; empty for
    ///                  a message the server writes, about results that came too late, and for one
    ///                  the conversation has already
    record Prompt(String text, Optional<String> messageId, Where where) implements RunPlan {}

    /// The run is refused before it starts, with an HTTP status and why, for the client.
    sealed interface Refuse extends RunPlan {
        String why();
    }

    /// The run itself is unusable.
    record Unusable(String why) implements Refuse {}

    /// The run does not fit the thread as it is now.
    record Conflict(Refusal reason, String why) implements Refuse {}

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
        List<RunInput.Message> messages = input.messages().toList();
        if (messages.isEmpty()) return new Unusable("the run has no messages");
        if (!waitingFor.isEmpty()) return answer(messages, waitingFor);

        RunInput.Message newest = messages.getLast();
        List<RunInput.Message> history = messages.subList(0, messages.size() - 1);
        return switch (newest) {
            case RunInput.Message.Assistant _ ->
                new Unusable("the newest message is the agent's; send a user message, or the results of its tool calls");
            case RunInput.Message.User user -> conversation.isPresent() ? placed(user, history, conversation.get(), input.options())
                    : beginning(user, history);
            case RunInput.Message.ToolResult _ -> conversation.isPresent() ? late(messages, conversation.get())
                    : new Unusable("the thread is new to the agent, so it called no tools; a new thread begins with a user message");
        };
    }

    /// The answers among `messages` to the calls the agent waits for, and what the person said
    /// after them.
    private static RunPlan answer(List<RunInput.Message> messages, Set<String> waitingFor) {
        Tuple<RunInput.Message.ToolResult> answers = Tuple.of(RunInput.Message.ToolResult.class);
        Set<String> missing = new LinkedHashSet<>(waitingFor);
        int last = -1;
        for (int i = 0; i < messages.size(); i++)
            if (messages.get(i) instanceof RunInput.Message.ToolResult result && missing.remove(result.toolCallId())) {
                answers = answers.add(result);
                last = i;
            }
        Optional<Said> next = Said.all(messages.subList(last + 1, messages.size()));
        if (answers.isEmpty() || (next.isPresent() && !missing.isEmpty()))
            return new Conflict(Refusal.WAITING_FOR_TOOL, "the agent waits for the result of the tool call " + String.join(", ", missing)
                    + "; send it as a tool message first");
        return new Answer(answers, next);
    }

    private static RunPlan beginning(RunInput.Message.User newest, List<RunInput.Message> history) {
        if (history.isEmpty()) return new Prompt(newest.text(), Optional.of(newest.id()), new Where.NewConversation(Optional.empty()));
        try {
            return new Prompt(newest.text(), Optional.of(newest.id()), new Where.NewConversation(Optional.of(transcript(history))));
        } catch (IllegalArgumentException unusable) {
            return new Unusable("the thread's history cannot be the start of a conversation: " + unusable.getMessage());
        }
    }

    /// The results at the end of `messages`, which the agent does not wait for.
    private static RunPlan late(List<RunInput.Message> messages, LampConversation conversation) {
        Tuple<RunInput.Message.ToolResult> results = trailingResults(messages);
        for (RunInput.Message.ToolResult result : results)
            // When no client answered in time, the conversation has a failed result.
            if (conversation.entries().stream().anyMatch(entry -> entry.message() instanceof LampMessage.ToolResult stored
                    && stored.toolCallId().value().equals(result.toolCallId()) && !stored.failed()))
                return new Conflict(Refusal.ALREADY_ANSWERED, "the tool call " + result.toolCallId() + " has been answered already");
        return switch (place(messages, conversation)) {
            case Place.Refused refused -> new Conflict(Refusal.DIFFERENT_HISTORY, refused.why());
            case Place.Found found -> new Prompt(tooLate(results), Optional.empty(), found.where());
        };
    }

    /// The new message, with those before it that the agent has not received, where the client
    /// stands in `conversation`.
    private static RunPlan placed(RunInput.Message.User newest, List<RunInput.Message> history, LampConversation conversation, RunInput.Options options) {
        return switch (place(history, conversation)) {
            case Place.Refused refused -> new Conflict(Refusal.DIFFERENT_HISTORY, refused.why());
            case Place.Found found -> {
                if (options.refuseOutdated() && !(found.where() instanceof Where.After(var _, var atTheEnd) && atTheEnd))
                    yield new Conflict(Refusal.OUTDATED, "the thread has messages this history does not have; open the thread, and send the message again");
                List<RunInput.Message> unreceived = new ArrayList<>(found.unreceived());
                unreceived.add(newest);
                boolean sentBefore = asMessageId(newest.id()).flatMap(conversation::entry).isPresent();
                yield new Prompt(Said.all(unreceived).orElseThrow().text(), sentBefore ? Optional.empty() : Optional.of(newest.id()), found.where());
            }
        };
    }

    /// Where a history ends in a conversation.
    sealed interface Place {
        /// @param unreceived the messages of the history after that, which the conversation lacks
        record Found(Where where, List<RunInput.Message> unreceived) implements Place {}

        /// The two disagree on what the agent said.
        record Refused(String why) implements Place {}
    }

    private static Place place(List<RunInput.Message> history, LampConversation conversation) {
        Optional<LampId.Message> last = Optional.empty();
        List<RunInput.Message> unreceived = new ArrayList<>();
        List<LampId.Message> fromAgent = new ArrayList<>();
        for (RunInput.Message message : history) {
            Optional<LampId.Message> found = idInConversation(message, conversation);
            if (found.isPresent()) {
                last = found;
                unreceived.clear();
            }
            if (message instanceof RunInput.Message.User) {
                if (found.isEmpty()) unreceived.add(message);
            } else if (found.isPresent()) {
                fromAgent.add(found.get());
            } else {
                return new Place.Refused("the message " + message.id() + " is not in the agent's conversation for this thread");
            }
        }
        if (last.isEmpty())
            return conversation.roots().stream().filter(entry -> entry.message() instanceof LampMessage.ToAgent).findFirst()
                    .<Place>map(first -> new Place.Found(new Where.InsteadOfFirst(first.id()), unreceived))
                    .orElseGet(() -> new Place.Refused("the agent's conversation for this thread does not begin with a user message"));

        LampId.Message end = last.get();
        Set<LampId.Message> line = new HashSet<>();
        conversation.lineTo(end).forEach(entry -> line.add(entry.id()));
        for (LampId.Message id : fromAgent)
            if (!line.contains(id))
                return new Place.Refused("the thread's messages are not in the order of the agent's conversation: " + id
                        + " is not on the way to " + end);
        return new Place.Found(new Where.After(end, conversation.leaf().filter(end::equals).isPresent()), unreceived);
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
    private static Tuple<RunInput.Message.ToolResult> trailingResults(List<RunInput.Message> messages) {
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
    private static LampTranscript transcript(List<RunInput.Message> history) {
        return new LampTranscript(Tuple.of(RunInput.Message.class, history).mapTo(LampMessage.class, message -> switch (message) {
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
        return withWhatTheClientGives(prompt, input);
    }

    /// The prompt for what the person said after a tool's result, at the end of `head`'s line.
    ///
    /// @throws IllegalArgumentException as [#prompt(Prompt, RunInput, Function)] does
    static LampPrompt prompt(Said said, RunInput input, LampConversationHead head) {
        return withWhatTheClientGives(LampPrompt.continueFrom(head, said.text()).withMessageId(new LampId.Message(said.messageId())), input);
    }

    /// `prompt`, with the client's context and tools. AG-UI lets a description be empty, and the
    /// agent needs one.
    private static LampPrompt withWhatTheClientGives(LampPrompt prompt, RunInput input) {
        for (RunInput.Context context : input.context())
            prompt = prompt.withContext(context.description().isBlank() ? "what the client says" : context.description(), context.value());
        if (!input.tools().isEmpty())
            prompt = prompt.withClientTools(ANSWER_WITHIN, input.tools().stream()
                    .map(tool -> new LampClientTool(tool.name(), tool.description().isBlank() ? tool.name() : tool.description(), tool.parametersJson()))
                    .toArray(LampClientTool[]::new));
        return prompt;
    }

    /// The messages before the new one, for clients that open the thread while the agent answers.
    static Iterable<LampMessage> before(Prompt plan, Optional<LampConversation> conversation) {
        return switch (plan.where()) {
            case Where.NewConversation fresh -> fresh.history().map(LampTranscript::messages).orElse(Tuple.of(LampMessage.class));
            case Where.After after -> conversation.orElseThrow().transcriptTo(after.message()).messages();
            case Where.InsteadOfFirst _ -> Tuple.of(LampMessage.class);
        };
    }
}
