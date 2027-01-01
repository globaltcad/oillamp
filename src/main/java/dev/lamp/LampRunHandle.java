package dev.lamp;

import dev.cli.LampClientTool;
import dev.cli.LampEvent;
import dev.cli.LampRun;
import dev.cli.LampRunOutcome;

import dev.cli.LampId;
import java.io.IOException;
import java.util.concurrent.CompletionStage;

/// A run that [Lamp#prompt] handed to the agent, for the client that submitted it.
///
/// The observer given to [Lamp#prompt] receives the run's own events, from the first: a
/// [LampEvent.RunQueued] when the agent is busy, a [LampEvent.RunStarted], its
/// [LampEvent.RunProgress], and last one [LampEvent.RunFinished]. It receives them in the order the
/// session reports them, and no event of another run. It is called one event at a time, never
/// twice at once: on the thread that reads this lamp's events, after the
/// [onEvent][LampClient#onEvent] listeners, and, for the events that came before [Lamp#prompt]
/// knew the run's id, on the thread that called it. A slow observer holds up this program's
/// listeners, never the agent.
///
/// When the session ends while the run is waiting or in progress, the run ends
/// [interrupted][LampRunOutcome#INTERRUPTED], and the observer and [#completion()] learn so as
/// usual. When this program closes its [Lamp] first, without ending the session, the run goes on
/// without it: [#completion()] then completes exceptionally with an [IllegalStateException]. A run that ends before it
/// starts, because it was cancelled while waiting or it conflicts with its conversation, has a
/// [LampEvent.RunFinished] and no [LampEvent.RunStarted]. The lamp's [onEvent][LampClient#onEvent]
/// listeners receive the same events as well.
public interface LampRunHandle {

    /// The run, with the id its events carry.
    LampRun run();

    /// Whether the prompt joined a run that was already going on in its conversation, rather
    /// than starting a run of its own: then [#run()] is the run it joined, and [#completion()] and
    /// [#awaitEnd()] complete with that run's end. The observer given to [Lamp#prompt] hears none
    /// of that run's events then: whoever follows the run hears them already, the message among
    /// them, as a [dev.cli.LampAgentProgress.MessageToAgent].
    default boolean joined() { return false; }

    /// Completes with the run's [LampEvent.RunFinished] after the observer received it. An
    /// observer that throws does not change the result.
    CompletionStage<LampEvent.RunFinished> completion();

    /// Waits for the run's end, which can take minutes, and returns its [LampEvent.RunFinished],
    /// as [#completion()] completes with it.
    ///
    /// @throws IllegalStateException when this program closed its [Lamp] before the run ended
    LampEvent.RunFinished awaitEnd() throws InterruptedException;

    /// Stops this run: the one in progress, which ends [cancelled][LampRunOutcome#CANCELLED], also
    /// while it waits for a client to answer a tool call, or a waiting one, which never reaches the
    /// agent. Other runs go on. A run that has ended stays as it ended, and this does nothing.
    ///
    /// @throws LampFailedException when the session is not running
    void cancel() throws IOException, InterruptedException, LampFailedException;

    /// Answers a call of one of this run's [client tools][LampClientTool], as
    /// [Lamp#answerToolCall] does.
    ///
    /// @throws LampFailedException when this run has no such call waiting (`OIL-RUN-001`)
    void answerToolCall(LampId.ToolCall toolCallId, String result, boolean failed)
            throws IOException, InterruptedException, LampFailedException;
}
