package dev.acp;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.cli.CliCommand;
import dev.cli.LampEvent;
import dev.cli.LampId;
import dev.lamp.LampFailedException;

/// Passes the questions the session asks about this editor's runs on to the editor, as
/// `session/request_permission`, and the person's answers back.
///
/// Only about its own runs: a question about another program's run is for the person there.
final class Permissions {

    private static final Logger LOG = LoggerFactory.getLogger(Permissions.class);
    private static final String ALLOW = "allow-once";
    private static final String REJECT = "reject-once";

    /// Sends the person's answer to the session.
    interface Answers {
        void send(boolean yes, LampId.Question question) throws IOException, InterruptedException, LampFailedException;
    }

    /// A question that waits.
    ///
    /// @param request what the editor was asked; empty until it is known that the run is this editor's
    private record WaitingQuestion(LampEvent.HostAccessAsked question, Optional<Wire.Asked> request) {}

    private final Wire wire;
    private final ExecutorService tasks;
    private final Answers answers;
    private final Map<LampId.Run, Turn> turns = new HashMap<>();
    private final Map<LampId.Question, WaitingQuestion> waitingQuestions = new HashMap<>();

    Permissions(Wire wire, ExecutorService tasks, Answers answers) {
        this.wire = wire;
        this.tasks = tasks;
        this.answers = answers;
    }

    /// The run `run` is `turn`'s, and its questions are the editor's to ask if it `mayApprove` host
    /// access. Its first question may have come before the lamp's answer that says so.
    synchronized void began(LampId.Run run, Turn turn, boolean mayApprove) {
        if (!mayApprove) return;
        turns.put(run, turn);
        for (WaitingQuestion waiting : Map.copyOf(waitingQuestions).values())
            if (waiting.request().isEmpty() && waiting.question().run().equals(Optional.of(run))) ask(waiting.question(), turn);
    }

    /// The run is over, or the lamp's session is. Then its last questions were not reported closed, and
    /// the next session gives their ids to its own questions.
    synchronized void ended(LampId.Run run) {
        turns.remove(run);
        for (WaitingQuestion waiting : Map.copyOf(waitingQuestions).values()) {
            if (!waiting.question().run().equals(Optional.of(run))) continue;
            waitingQuestions.remove(waiting.question().question());
            waiting.request().ifPresent(wire::takeBack);
        }
    }

    /// Hears every event of the session.
    synchronized void heard(LampEvent event) {
        switch (event) {
            case LampEvent.HostAccessAsked asked -> {
                waitingQuestions.put(asked.question(), new WaitingQuestion(asked, Optional.empty()));
                asked.run().map(turns::get).ifPresent(turn -> ask(asked, turn));
            }
            // Answered here or elsewhere, or no longer worth an answer: the editor takes it away.
            case LampEvent.QuestionClosed closed -> {
                WaitingQuestion was = waitingQuestions.remove(closed.question());
                if (was != null) was.request().ifPresent(wire::takeBack);
            }
            default -> { }
        }
    }

    private void ask(LampEvent.HostAccessAsked question, Turn turn) {
        ObjectNode params = Wire.JSON.createObjectNode().put("sessionId", turn.sessionId());
        ObjectNode call = params.putObject("toolCall")
                .put("toolCallId", turn.idOfTheOnlyOpenCallOf(ToolCallView.plainName(question.tool())).orElse(question.question().value()))
                .put("title", question.what()).put("kind", ToolCallView.kindOf(question.tool())).put("status", "pending");
        // In full, as an editor may cut a long title short.
        call.putArray("content").addObject().put("type", "content").putObject("content")
                .put("type", "text").put("text", "On your computer, outside the sandbox:\n\n" + Translation.fenced(question.what()));
        ArrayNode options = params.putArray("options");
        options.addObject().put("optionId", ALLOW).put("name", "Allow once").put("kind", "allow_once");
        options.addObject().put("optionId", REJECT).put("name", "Reject").put("kind", "reject_once");
        Wire.Asked request = wire.ask(Wire.Outgoing.REQUEST_PERMISSION, params);
        waitingQuestions.put(question.question(), new WaitingQuestion(question, Optional.of(request)));
        var unused = request.answer().whenComplete((answer, failed) -> {
            try {
                // Not on the thread that reads the editor's messages, as the session takes a moment.
                tasks.execute(() -> answered(question.question(), request, answer));
            } catch (RejectedExecutionException closing) {
                // The run is being stopped, and its question with it.
            }
        });
    }

    /// Anything but the choice to allow is a no.
    ///
    /// @param request what the editor answers. It counts only while it is what the question waits for
    /// @param answer  null when the editor answered with an error
    private void answered(LampId.Question question, Wire.Asked request, @org.jspecify.annotations.Nullable JsonNode answer) {
        synchronized (this) {
            WaitingQuestion waiting = waitingQuestions.get(question);
            if (waiting == null || !waiting.request().equals(Optional.of(request))) return;
        }
        boolean yes = answer != null && answer.path("outcome").path("outcome").asText().equals("selected")
                && answer.path("outcome").path("optionId").asText().equals(ALLOW);
        try {
            answers.send(yes, question);
        } catch (IOException | LampFailedException closedMeanwhile) {
            LOG.debug("The answer to {} came too late", question, closedMeanwhile);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /// The commands that answer, for the lamp at `lamp`.
    static Answers through(RunningLamp lamp) {
        return (yes, question) -> {
            if (yes) lamp.client().run(new CliCommand.Agent.Allow(lamp.directory(), question));
            else lamp.client().run(new CliCommand.Agent.Deny(lamp.directory(), question));
        };
    }
}
