package dev.lamp;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import dev.cli.CliCommand;
import dev.cli.CliCommand.Agent;
import dev.cli.CliCommand.History;

/// Sends commands to oillamp's engine and returns what they answer: the application's way to do
/// everything the command line does, without a command line.
///
/// ```
/// LampClient client = LampClient.local().onEvent(ui::show);
/// Optional<LampSave> saved = client.run(new CliCommand.History.Save(lamp, "before the upgrade"));
/// ```
///
/// It is immutable: [#onEvent] returns a new client and leaves this one as it was. Each [#run]
/// starts a short-lived engine process, as `oillamp <arguments>` would, passes what the engine
/// reports to the listeners, waits for the process to end and reads the command's answer from
/// what it reported.
public final class LampClient {

    private final LampLauncher launcher;
    private final List<Consumer<LampEvent>> listeners;

    private LampClient(LampLauncher launcher, List<Consumer<LampEvent>> listeners) {
        this.launcher = launcher;
        this.listeners = listeners;
    }

    /// A client that starts the engine as [Lamp#at] does: `java` from this JVM, with this
    /// application's classpath, so that application and engine are the same version of oillamp.
    public static LampClient local() {
        return new LampClient(Lamp::sameJava, List.of());
    }

    /// A client that starts the engine with `launcher`, for tests or for an application that runs
    /// the engine some other way.
    public static LampClient launchedBy(LampLauncher launcher) {
        return new LampClient(launcher, List.of());
    }

    /// A client that starts the engine with `launcher` and passes what it reports to `listeners`.
    static LampClient launchedBy(LampLauncher launcher, List<Consumer<LampEvent>> listeners) {
        return new LampClient(launcher, List.copyOf(listeners));
    }

    /// A client like this one that also passes every event the engine reports to `listener`, in
    /// order. It is called on the thread that reads the engine's output, so a listener that
    /// takes long holds up the ones after it. One that throws misses nothing else: the exception
    /// goes to that thread's uncaught exception handler.
    public LampClient onEvent(Consumer<LampEvent> listener) {
        List<Consumer<LampEvent>> more = new ArrayList<>(listeners);
        more.add(listener);
        return new LampClient(launcher, List.copyOf(more));
    }

    /// Runs `command` as a short-lived engine process, waits for it, and returns its answer.
    /// What the engine reports goes to the listeners on the way.
    ///
    /// The answer of a command that asks first and does only when confirmed, such as
    /// [History.Reset], is what it would do, and the engine's refusal to go on is no failure.
    /// A [Agent.Prompt.NoWait] answers with a [LampRunHandle] that names the run but does not
    /// follow it: [LampRunHandle#completion()] fails and [LampRunHandle#awaitEnd()] throws, since
    /// no session of this client reports the run's events; [Lamp] follows runs.
    ///
    /// @param <R> what `command` answers
    /// @throws IllegalArgumentException for a command that needs what a client cannot send: a
    ///         prompt, or a tool's answer, on the engine's standard input
    /// @throws LampFailedException when the engine refused the command or could not do it; the
    ///         problem says why
    /// @throws IOException when the engine's process could not be started at all
    @SuppressWarnings("unchecked")
    public <R> R run(CliCommand.Answered<R> command) throws IOException, InterruptedException, LampFailedException {
        if ((command instanceof Agent.Prompt prompt && prompt.source() instanceof Agent.Prompt.Source.FromStandardInput)
                || (command instanceof Agent.Prompt.NoWait noWait && noWait.source() instanceof Agent.Prompt.Source.FromStandardInput))
            throw new IllegalArgumentException("a prompt on the engine's standard input cannot be sent yet: "
                    + "give the message with Agent.Prompt.Source.Given");
        if (command instanceof Agent.ToolResult)
            throw new IllegalArgumentException("a tool's answer comes on the engine's standard input, "
                    + "which cannot be sent yet");
        Lamp.Ran ran = Lamp.runToEnd(launcher, listeners, command.arguments().stream().toArray(String[]::new));
        Object answer = switch (command) {
            case CliCommand.Config.ShowEffective _    -> settings(ran);
            case CliCommand.Config.Apply _            -> settings(ran);
            case CliCommand.Stop _                    -> done(ran);
            case CliCommand.Status _                  -> Lamp.answer(ran, LampEvent.AgentStatus.class);
            case CliCommand.List _                    -> Lamp.answer(ran, LampEvent.Sandboxes.class).sandboxes();
            case CliCommand.Remove.Yes _              -> done(ran);
            case History.List _                       -> Lamp.answer(ran, LampEvent.History.class).snapshots();
            case History.List.All _                   -> Lamp.answer(ran, LampEvent.HistoryOfAllBranches.class).snapshots();
            case History.Save _                       -> saved(ran);
            case History.Restore _                    -> Lamp.answer(ran, LampEvent.Restored.class).result();
            case History.Branches _                   -> Lamp.answer(ran, LampEvent.Branches.class).branches();
            case History.Branch _                     -> Lamp.answer(ran, LampEvent.BranchCreated.class).branch();
            case History.Branch.Delete _              -> Lamp.planned(ran, LampEvent.BranchDeletePlanned.class);
            case History.Branch.Delete.Yes _          -> Lamp.answer(ran, LampEvent.BranchDeleted.class);
            case History.Switch _                     -> Lamp.answer(ran, LampEvent.Switched.class).to();
            case History.Reset _                      -> Lamp.planned(ran, LampEvent.ResetPlanned.class);
            case History.Reset.Yes _                  -> Lamp.answer(ran, LampEvent.ResetDone.class);
            case History.Prune _                      -> prunePlanned(ran);
            case History.Prune.Yes _                  -> pruned(ran);
            case Agent.Prompt _                       -> finished(ran);
            case Agent.Prompt.NoWait noWait           -> accepted(ran, noWait.lamp());
            case Agent.Cancel _                       -> done(ran);
            case Agent.Model _                        -> done(ran);
            case Agent.Instructions _                 -> done(ran);
            case Agent.Allow _                        -> done(ran);
            case Agent.Deny _                         -> done(ran);
            case Agent.ToolResult _                   -> done(ran);
            case Agent.Schedule.List _                -> Lamp.answer(ran, LampEvent.Schedule.class);
            case Agent.Schedule.Add _                 -> Lamp.answer(ran, LampEvent.JobAdded.class).job();
            case Agent.Schedule.Remove _              -> done(ran);
            case Agent.Schedule.Enable _              -> done(ran);
            case Agent.Schedule.Disable _             -> done(ran);
            case Agent.Schedule.Pause _               -> done(ran);
            case Agent.Schedule.Resume _              -> done(ran);
        };
        return (R) answer;
    }

    private static LampSettings settings(Lamp.Ran ran) throws LampFailedException {
        return new LampSettings(Lamp.hostAccessOf(ran), Lamp.webOf(ran), Lamp.autosaveOf(ran), Lamp.maxGrowthOf(ran));
    }

    private static CliCommand.Done done(Lamp.Ran ran) throws LampFailedException {
        ran.orThrow();
        return new CliCommand.Done();
    }

    private static Optional<LampSave> saved(Lamp.Ran ran) throws LampFailedException {
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.Saved saved) return Optional.of(saved.snapshot());
        return Optional.empty();
    }

    private static Optional<LampEvent.HistoryPrunePlanned> prunePlanned(Lamp.Ran ran) throws LampFailedException {
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.HistoryPrunePlanned planned) return Optional.of(planned);
        ran.orThrow();
        return Optional.empty();
    }

    private static Optional<LampEvent.HistoryPruned> pruned(Lamp.Ran ran) throws LampFailedException {
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.HistoryPruned pruned) return Optional.of(pruned);
        return Optional.empty();
    }

    private static LampEvent.RunFinished finished(Lamp.Ran ran) throws LampFailedException {
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.RunFinished finished) return finished;
        ran.orThrow();
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no answer"));
    }

    private LampRunHandle accepted(Lamp.Ran ran, Path lamp) throws LampFailedException {
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.RunAccepted(LampRun run)) return new Submitted(run, lamp);
        ran.orThrow();
        throw new LampFailedException(ran.status(), InternalLampUtil.internal("the engine reported no run"));
    }

    /// A run that was handed to the agent, which this client does not follow.
    private final class Submitted implements LampRunHandle {
        private static final String NOT_FOLLOWED = "a LampClient does not follow the run; a Lamp that holds the session does";
        private final LampRun run;
        private final Path lamp;

        Submitted(LampRun run, Path lamp) {
            this.run = run;
            this.lamp = lamp;
        }

        @Override public LampRun run() { return run; }

        @Override public CompletionStage<LampEvent.RunFinished> completion() {
            return CompletableFuture.failedFuture(new IllegalStateException(NOT_FOLLOWED));
        }

        @Override public LampEvent.RunFinished awaitEnd() {
            throw new IllegalStateException(NOT_FOLLOWED);
        }

        @Override public void cancel() throws IOException, InterruptedException, LampFailedException {
            LampClient.this.run(new Agent.Cancel(lamp, Optional.of(run.id())));
        }

        @Override public void answerToolCall(dev.cli.LampId.ToolCall toolCallId, String result, boolean failed) {
            throw new UnsupportedOperationException("a tool's answer comes on the engine's standard input, which a LampClient cannot send yet");
        }
    }
}
