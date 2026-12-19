package dev.oillamp;

import dev.cli.LampAguiServing;
import dev.cli.LampConfig;
import dev.cli.LampNetworkDecision;
import dev.cli.LampBranch;
import dev.cli.LampEvent;
import dev.cli.LampExitStatus;
import dev.cli.LampJob;
import dev.cli.LampJobAuthor;
import dev.cli.LampProblem;
import dev.cli.LampRun;
import dev.cli.LampRunOutcome;
import dev.cli.LampSandbox;
import dev.cli.LampSave;
import dev.cli.LampSaveKind;
import dev.cli.LampStartupPhase;
import dev.cli.LampStep;

import dev.cli.CliCommand;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

import dev.cli.LampId;
import dev.lamp.*;

import sprouts.Tuple;
import sprouts.ValueSet;

/// Runs what the command line asks for. [#execute] parses it into a [CliCommand] sum type and calls then
/// routes it to a method responsible for that particular command.
///
/// These command handling methods run the phases in order, turn their results into exit codes, and report
/// back through [Context#sink()]. The decisions are made by the pure planners they call.
final class CommandExecutionUtil {

    /// How long `oillamp agent <dir> prompt` waits for its answer. The agent may be busy with other runs first,
    /// each of which may take up to `schedule.max_run_minutes`. If the session ends meanwhile,
    /// the connection closes, and the wait ends with it.
    private static final Duration ASK_PATIENCE = Duration.ofDays(1);

    /// The class `oillamp gui` starts: Oillamp - GUI's entry point, named and never imported.
    private static final String GUI = "dev.gui.Main";

    /// One oillamp container, as `podman ps` describes it.


    private CommandExecutionUtil() {}

    static LampExitStatus execute(
        final Machine machine,
        final LampEventSink sink,
        final ConsoleRenderer console,
        final String version,
        final Tuple<String> arguments
    ) {
        // Before anything is printed, so that even a usage error comes without colour.
        if (arguments.contains("--no-color")) console.turnOffColour();
        // Likewise: an application reading standard output must never see a line that is not JSON.
        if (arguments.contains("--embedded")) console.turnOnPrintAsJson();

        Result<Parsed> parsed = CliCommandParserUtil.parse(arguments, machine.clock());
        if (parsed instanceof Result.Err<Parsed>(Tuple<LampProblem> problems)) {
            console.printBrandedBanner(version, "");
            for (LampProblem problem : problems)
                sink.accept(new LampEvent.Failure(problem));
            return LampExitStatus.USAGE;
        }
        Parsed understood = ((Result.Ok<Parsed>) parsed).value();
        CliCommand command = understood.command();

        // The renderer was created before the command line was read, so tell it now.
        console.verbose(understood.presentation().contains(Presentation.VERBOSE));
        Context context = new Context(sink, understood.presentation(), asksForADryRun(command), version);

        return switch (command) {
            case CliCommand.NoCommand _ -> {
                console.printBrandedBanner(version, "");
                sink.accept(new LampEvent.Answer(CliCommandParserUtil.usage()));
                yield LampExitStatus.USAGE;
            }
            case CliCommand.Version _ -> {
                sink.accept(new LampEvent.Answer("oillamp " + version + "\njava " + Runtime.version()));
                yield LampExitStatus.SUCCESS;
            }
            case CliCommand.Help _ -> {
                sink.accept(new LampEvent.Answer(CliCommandParserUtil.usage()));
                yield LampExitStatus.SUCCESS;
            }
            case CliCommand.About _ -> {
                sink.accept(new LampEvent.Answer(IntroductionTextUtil.about(version)));
                yield LampExitStatus.SUCCESS;
            }
            case CliCommand.Guide _ -> {
                sink.accept(new LampEvent.Answer(IntroductionTextUtil.guide()));
                yield LampExitStatus.SUCCESS;
            }
            case CliCommand.Completion _ -> {
                // Straight to stdout, with no banner: the output is meant to be evaluated by a
                // shell, and anything else printed would be evaluated along with it.
                console.printPlain(GeneratedFileTextUtil.bashCompletion());
                yield LampExitStatus.SUCCESS;
            }
            // Explain that there is no such command, instead of answering "unknown command".
            case CliCommand.Image _ -> {
                sink.accept(new LampEvent.Failure(ProblemCatalogUtil.usage(
                        "there is no 'image' command: oillamp builds the sandbox image again by itself "
                      + "when its settings or oillamp's own image files change. To get newer agent "
                      + "tools, or newer Debian packages, use `oillamp update <dir>` or "
                      + "`oillamp update <dir> --system`",
                        CliCommandParserUtil.usage())));
                yield LampExitStatus.USAGE;
            }
            case CliCommand.Doctor doctor -> {
                console.printBrandedBanner(version, doctor.lamp().map(Path::toString).orElse(""));
                yield doctor(machine, context, doctor.lamp());
            }
            case CliCommand.Config config -> switch (config) {
                case CliCommand.Config.Check _ -> checkConfig(machine, context, config.lamp());
                case CliCommand.Config.ShowEffective _ -> showEffectiveConfig(machine, context, config.lamp());
                case CliCommand.Config.ShowPath _ -> {
                    sink.accept(new LampEvent.Answer(config.lamp().resolve("oillamp.toml").toString()));
                    yield LampExitStatus.SUCCESS;
                }
                case CliCommand.Config.Apply apply -> applyConfig(machine, context, config.lamp(), apply.toml());
            };
            case CliCommand.At at -> {
                console.printBrandedBanner(version, at.lamp().toString());
                yield at(machine, context, at, console);
            }
            case CliCommand.Update update -> {
                console.printBrandedBanner(version, update.lamp().toString());
                yield update(machine, context, update.lamp(), update.flags());
            }
            // These six talk to a running session through its control socket. None of them
            // sets anything up.
            case CliCommand.View view     -> view(machine, context, view.lamp(), view.flags().contains(CliCommand.View.Flag.VIEW_ONLY));
            case CliCommand.Shell shell   -> shell.flags().contains(CliCommand.Shell.Flag.WINDOW)
                    ? inAWindow(machine, context, shell.lamp(), "shell", "an extra shell is opening in a new terminal window")
                    : shell(machine, context, shell.lamp());
            case CliCommand.Stop stop     -> stop(machine, context, stop.lamp());
            case CliCommand.Status status -> status(machine, context, status.lamp());
            case CliCommand.Follow follow -> follow.flags().contains(CliCommand.Follow.Flag.WINDOW)
                    ? inAWindow(machine, context, follow.lamp(), "follow", "a new terminal window is opening, which follows the session")
                    : follow(machine, context, follow.lamp());
            case CliCommand.Acp acp       -> {
                console.printToStandardError();
                yield acp(machine, context, acp);
            }
            case CliCommand.List _        -> list(machine, context);
            case CliCommand.Gui gui       -> gui(machine, context, gui);
            // Talks to no session, and refuses if one answers.
            case CliCommand.Remove remove -> {
                console.printBrandedBanner(version, bannerOfRemoving(remove.lamps()));
                yield remove(machine, context, remove.lamps(), false);
            }
            case CliCommand.Remove.Yes remove -> {
                console.printBrandedBanner(version, bannerOfRemoving(remove.lamps()));
                yield remove(machine, context, remove.lamps(), true);
            }
            case CliCommand.Remove.DryRun remove -> {
                console.printBrandedBanner(version, bannerOfRemoving(remove.lamps()));
                yield remove(machine, context, remove.lamps(), false);
            }
            case CliCommand.Recordings recordings ->
                    recordings(machine, context, recordings.lamp(), recordings.open(),
                            recordings.flags().contains(CliCommand.Recordings.Flag.PRUNE));
            // The lamp's history. `restore`, `switch` and `reset` need the lamp
            // stopped; the others do not.
            case CliCommand.History<?> history -> switch (history) {
                case CliCommand.History.List _ -> history(machine, context, history.lamp(), false);
                case CliCommand.History.List.All _ -> history(machine, context, history.lamp(), true);
                case CliCommand.History.Branches _ -> branches(machine, context, history.lamp());
                case CliCommand.History.Prune _ -> prune(machine, context, history.lamp(), false);
                case CliCommand.History.Prune.Yes _ -> prune(machine, context, history.lamp(), true);
                case CliCommand.History.Save save -> {
                    console.printBrandedBanner(version, history.lamp().toString());
                    yield save(machine, context, history.lamp(), save.message());
                }
                case CliCommand.History.Restore restore -> {
                    console.printBrandedBanner(version, history.lamp().toString());
                    yield restore(machine, context, history.lamp(), restore.snapshot());
                }
                case CliCommand.History.Branch create -> {
                    console.printBrandedBanner(version, history.lamp().toString());
                    yield createBranch(machine, context, history.lamp(), create.name(), create.snapshot());
                }
                case CliCommand.History.Branch.Delete delete -> {
                    console.printBrandedBanner(version, history.lamp().toString());
                    yield deleteBranch(machine, context, history.lamp(), delete.name(), false);
                }
                case CliCommand.History.Branch.Delete.Yes delete -> {
                    console.printBrandedBanner(version, history.lamp().toString());
                    yield deleteBranch(machine, context, history.lamp(), delete.name(), true);
                }
                case CliCommand.History.Switch switched -> {
                    console.printBrandedBanner(version, history.lamp().toString());
                    yield switchBranch(machine, context, history.lamp(), switched.branch());
                }
                case CliCommand.History.Reset reset -> {
                    console.printBrandedBanner(version, history.lamp().toString());
                    yield reset(machine, context, history.lamp(), reset.snapshot(), false);
                }
                case CliCommand.History.Reset.Yes reset -> {
                    console.printBrandedBanner(version, history.lamp().toString());
                    yield reset(machine, context, history.lamp(), reset.snapshot(), true);
                }
            };
            // `oillamp agent <dir> ...`: the schedule, and the agent it wakes. `schedule` works with or
            // without a session; `prompt` needs one, since the session is what holds the agent.
            case CliCommand.Agent agent -> switch (agent) {
                case CliCommand.Agent.Schedule<?> schedule -> schedule(machine, context, schedule);
                case CliCommand.Agent.Conversations conversations ->
                        conversations(machine, context, agent.lamp(), conversations.conversation());
                case CliCommand.Agent.Prompt prompt -> promptBySource(machine, context, agent.lamp(), prompt.source(), true);
                case CliCommand.Agent.Prompt.NoWait prompt -> promptBySource(machine, context, agent.lamp(), prompt.source(), false);
                case CliCommand.Agent.ToolResult result -> toolResult(machine, context, agent.lamp(), result);
                case CliCommand.Agent.Cancel cancel -> cancel(machine, context, agent.lamp(), cancel.run());
                case CliCommand.Agent.Model model -> model(machine, context, agent.lamp(), model.model(), model.keyEnv());
                case CliCommand.Agent.Instructions instructions ->
                        instructions(machine, context, agent.lamp(), instructions.variable());
                case CliCommand.Agent.Allow allow -> answer(machine, context, agent.lamp(), true, allow.question());
                case CliCommand.Agent.Deny deny -> answer(machine, context, agent.lamp(), false, deny.question());
            };
        };
    }

    /// Whether `command` was given `--dry-run`, or is `remove --dry-run`.
    private static boolean asksForADryRun(CliCommand command) {
        return switch (command) {
            case CliCommand.At at -> at.flags().contains(CliCommand.At.Flag.DRY_RUN);
            case CliCommand.Update update -> update.flags().contains(CliCommand.Update.Flag.DRY_RUN);
            case CliCommand.Remove.DryRun _ -> true;
            case CliCommand.Recordings recordings -> recordings.flags().contains(CliCommand.Recordings.Flag.DRY_RUN);
            case CliCommand.Doctor doctor -> doctor.flags().contains(CliCommand.Doctor.Flag.DRY_RUN);
            case CliCommand.Config config -> config.flags().contains(CliCommand.Config.Flag.DRY_RUN);
            default -> false;
        };
    }

    /// What the banner of `oillamp remove` names: the lamp, or how many there are.
    private static String bannerOfRemoving(Tuple<Path> lamps) {
        return lamps.size() == 1 ? lamps.first().toString() : lamps.size() + " lamps";
    }

    /// `oillamp history <dir> prune [--yes]`: say which snapshots retention would delete, or,
    /// `confirmed`, delete them. Without `--yes`, exits 2 when there is something to delete.
    private static LampExitStatus prune(Machine machine, Context context, Path lampPath, boolean confirmed) {
        return whileStopped(machine, context, lampPath, "prune", layout -> {
            Result<Optional<LampEvent.HistoryPruned>> result = historyWriter(machine, context, layout)
                    .flatMap(writer -> writer.prune(confirmed, machine.now()));
            if (result instanceof Result.Err<Optional<LampEvent.HistoryPruned>>(Tuple<LampProblem> problems)) {
                context.sink().acceptProblems(problems);
                return exitStatusFor(problems);
            }
            Optional<LampEvent.HistoryPruned> event = ((Result.Ok<Optional<LampEvent.HistoryPruned>>) result).value();
            event.ifPresent(e -> context.sink().accept(confirmed ? e
                    : new LampEvent.HistoryPrunePlanned(e.removed(), e.boundaries(), e.bytesFreed(), e.remainingBytes(), e.limitBytes())));
            if (event.isEmpty()) context.sink().accept(new LampEvent.Info("history", "nothing to prune"));
            return !confirmed && event.filter(e -> !e.removed().isEmpty() || e.bytesFreed() > 0).isPresent()
                    ? LampExitStatus.USAGE : LampExitStatus.SUCCESS;
        });
    }

    /// `oillamp agent <dir> prompt [--no-wait]`: the message given, or the prompt on standard input.
    private static LampExitStatus promptBySource(Machine machine, Context context, Path lampPath,
                                                 CliCommand.Agent.Prompt.Source source, boolean waitForAnswer) {
        return switch (source) {
            case CliCommand.Agent.Prompt.Source.Given given -> prompt(machine, context, lampPath, given, waitForAnswer);
            case CliCommand.Agent.Prompt.Source.FromStandardInput _ -> promptFromStdin(machine, context, lampPath, waitForAnswer);
        };
    }

    /// `oillamp doctor [<dir>]`: check the host (and the lamp's configuration), change nothing.
    ///
    /// Does not require a graphical session, because finding out that you are on a plain SSH
    /// login is one of the reasons to run it.
    private static LampExitStatus doctor(
        final Machine machine,
        final Context context,
        final Optional<Path> lampPath
    ) {
        HostCheckupOutcome outcome = performHostCompatibilityCheckup(
                machine, context.showingOnly(),
                lampPath.orElse(Path.of(".")), false, Installing.NEVER
        );

        if (!outcome.succeeded()) {
            context.sink().acceptProblems(outcome.result().problems());
            return hostNotReadyExitStatusFor(outcome.result().problems());
        }
        context.sink().acceptProblems(outcome.result().warnings());

        if (lampPath.isEmpty()) {
            context.sink().accept(new LampEvent.Ok("host", "this machine can run oillamp sandboxes"));
            return LampExitStatus.SUCCESS;
        }
        return checkConfiguration(machine, context, lampPath.get(), false);
    }

    /// What the agent is told in addition to pi's own instructions: the text of `variable`, the
    /// one `--instructions-env` names, or empty without that option.
    ///
    /// @return an error when the variable is not set, is empty, or holds more than
    ///         [PiSetupUtil#LONGEST_INSTRUCTIONS]
    private static Result<Optional<String>> instructions(Machine machine, Optional<String> variable, String command) {
        if (variable.isEmpty()) return Result.ok(Optional.empty());
        Optional<String> text = machine.environmentVariable(variable.get());
        Optional<String> wrong = text.isEmpty() ? Optional.of("the variable is not set, or empty")
                               : PiSetupUtil.instructionsProblem(text.get());
        if (wrong.isPresent())
            return Result.err(ProblemCatalogUtil.usage("--instructions-env " + variable.get() + ": " + wrong.get(),
                    CliCommandParserUtil.usageOf(command)));
        return Result.ok(text);
    }

    /// `oillamp at <dir>`: prepare the host and the lamp, then run a session.
    ///
    /// Runs the phases in order: host, lamp, image and sandbox, then the [Supervisor]. It
    /// does not return when the sandbox is up, but when the session is over, so that one Ctrl-C,
    /// one closed window or one `oillamp stop` takes down everything it created.
    private static LampExitStatus at(
        final Machine machine,
        final Context context,
        final CliCommand.At start,
        final ConsoleRenderer console
    ) {
        Path lampPath = start.lamp();
        Optional<Path> workspaceSource = start.workspaceSource();
        // Read now, before anything changes on the machine, so that a missing variable stops
        // the session before it starts rather than leave the agent without its instructions.
        Result<Optional<String>> instructions = instructions(machine, start.instructionsEnv(), "at");
        if (instructions instanceof Result.Err<Optional<String>>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return LampExitStatus.USAGE;
        }
        Result<Optional<StartupOverlay>> input = readConfigInput(machine, context, start.configInput());
        if (input instanceof Result.Err<Optional<StartupOverlay>>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        Optional<StartupOverlay> overlay = ((Result.Ok<Optional<StartupOverlay>>) input).value();
        Optional<String> agentInstructions = ((Result.Ok<Optional<String>>) instructions).value();
        // The application that started an embedded session is watched from now on: if it goes
        // away while the sandbox starts, the start ends, as for a Ctrl-C.
        Optional<ApplicationWatch> application = context.embedded()
                                                        ? Optional.of(ApplicationWatch.start(machine))
                                                        : Optional.empty();

        HostFacts facts = HostProbeUtil.probe(machine, lampPath);
        Result<Path> location = LampLocationUtil.validate(LampDirSetupUtil.resolve(machine, lampPath), facts.user());
        if (location instanceof Result.Err<Path>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        Path root = ((Result.Ok<Path>) location).value();
        if (context.dryRun()) return startLamp(machine, context, start, root, facts, overlay,
                workspaceSource, agentInstructions, application, console);

        // The lock also serializes preparation, including the read, merge and write of the TOML.
        Path stateDir = LampLayout.stateDirOf(root);
        Path lockFile = LampLayout.lockFileOf(root);
        try {
            if (Files.isSymbolicLink(stateDir) || Files.isSymbolicLink(lockFile)) {
                context.sink().accept(new LampEvent.Failure(ProblemCatalogUtil.lampNotWritable(root,
                        "the lamp state directory or lock is a symbolic link")));
                return LampExitStatus.ERROR;
            }
            if (!Files.exists(lockFile)) {
                // A missing lamp needs directories just to take its lock. Reject a bad source
                // before creating them; startLamp checks the source again under the lock.
                if (workspaceSource.isPresent() && Files.notExists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    Result<Path> source = WorkspaceMount.validateSource(machine, root, facts.runtimeDirectory(), workspaceSource.get());
                    if (source instanceof Result.Err<Path>(Tuple<LampProblem> problems)
                            && Files.notExists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        context.sink().acceptProblems(problems);
                        return exitStatusFor(problems);
                    }
                }
                Result<LampState> setup = LampDirSetupUtil.checkSetup(root, facts, start.flags().contains(CliCommand.At.Flag.INIT));
                if (setup instanceof Result.Err<LampState>(Tuple<LampProblem> problems) && !Files.exists(lockFile)) {
                    context.sink().acceptProblems(problems);
                    return exitStatusFor(problems);
                }
                if (overlay.isPresent() && !overlay.get().ifAbsent() && !Files.exists(lockFile)) {
                    var candidate = LampDirSetupUtil.startupConfiguration(context, facts.user().home(),
                            LampLayout.configOf(root), overlay.map(StartupOverlay::source));
                    if (candidate instanceof Result.Err<LampDirSetupUtil.AppliedConfiguration>(Tuple<LampProblem> problems)) {
                        context.sink().acceptProblems(problems);
                        return exitStatusFor(problems);
                    }
                }
                createStartupDirectory(root, PosixMode.PUBLIC_DIR);
                createStartupDirectory(stateDir, PosixMode.PRIVATE_DIR);
            }
            Optional<LampLock> lock = LampLock.tryAcquire(lockFile);
            if (lock.isEmpty()) {
                context.sink().accept(new LampEvent.Failure(busyProblem(root, stateDir.resolve("session.json"))));
                return LampExitStatus.LAMP_BUSY;
            }
            try (LampLock _ = lock.get()) {
                FilesystemUtil.setMode(stateDir, PosixMode.PRIVATE_DIR);
                return startLamp(machine, context, start, root, facts, overlay, workspaceSource,
                        agentInstructions, application, console);
            }
        } catch (IOException e) {
            context.sink().accept(new LampEvent.Failure(ProblemCatalogUtil.lampNotWritable(root, ProblemCatalogUtil.reason(e))));
            return LampExitStatus.ERROR;
        }
    }

    private static void createStartupDirectory(Path path, PosixMode mode) throws IOException {
        try {
            FilesystemUtil.createDirectories(path, mode);
        } catch (java.nio.file.FileAlreadyExistsException madeMeanwhile) {
            if (!Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw madeMeanwhile;
        }
    }

    private static LampExitStatus startLamp(Machine machine, Context context, CliCommand.At start, Path lampPath, HostFacts facts,
                                            Optional<StartupOverlay> overlay, Optional<Path> workspaceSource,
                                            Optional<String> instructions, Optional<ApplicationWatch> application,
                                            ConsoleRenderer console) {
        Result<LampState> setup = LampDirSetupUtil.checkSetup(lampPath, facts, start.flags().contains(CliCommand.At.Flag.INIT));
        if (setup instanceof Result.Err<LampState>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        LampState state = ((Result.Ok<LampState>) setup).value();
        LampLayout layout = LampDirSetupUtil.layoutFor(machine, state, facts);
        Result<WorkspaceMount> mount = WorkspaceMount.plan(machine, layout, workspaceSource);
        if (mount instanceof Result.Err<WorkspaceMount>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        WorkspaceMount workspace = ((Result.Ok<WorkspaceMount>) mount).value();
        Path lampConfig = layout.config();
        // Embedded display preferences are defaults for a new file. Decide under the startup lock
        // so an earlier start can finish creating a file before this start checks it.
        if (overlay.isPresent() && overlay.get().ifAbsent()
                && !Files.notExists(lampConfig, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            context.sink().accept(new LampEvent.Info("lamp", "keeping the display settings in " + lampConfig
                    + "; the application's choices apply only when creating oillamp.toml"));
            overlay = Optional.empty();
        }
        Result<LampDirSetupUtil.AppliedConfiguration> config = LampDirSetupUtil.startupConfiguration(context,
                facts.user().home(), lampConfig, overlay.map(StartupOverlay::source));
        if (config instanceof Result.Err<LampDirSetupUtil.AppliedConfiguration>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        var loaded = ((Result.Ok<LampDirSetupUtil.AppliedConfiguration>) config).value();
        context.sink().acceptProblems(config.warnings());
        LampTomlConfig.OpenOnStart opening = loaded.config().openOnStart().forSession(start.flags(), context.embedded());
        // A pairing link grants access. Print it in the starting terminal only, not to followers.
        Optional<Consumer<String>> openCodeLink = opening.opencodeWeb() ? Optional.of(console::printPlain) : Optional.empty();
        if (openCodeLink.isPresent() && !loaded.config().web().published().any(port -> port.name().equals("opencode"))) {
            context.sink().accept(new LampEvent.Failure(ProblemCatalogUtil.openCodeWebNotPublished(
                    start.flags().contains(CliCommand.At.Flag.SPAWN_OPENCODE_WEB))));
            return LampExitStatus.ERROR;
        }
        Installing install = start.flags().contains(CliCommand.At.Flag.NO_INSTALL) ? Installing.DECLINED
                : loaded.config().host().autoInstall() ? Installing.ALLOWED : Installing.DECLINED_IN_CONFIG;
        // Only a session that opens windows needs the host's display.
        HostCheckupOutcome checkup = performHostCompatibilityCheckup(machine, context, lampPath,
                opening.shell() || opening.viewer(), install, facts, opening.shell(), opening.viewer());
        context.sink().acceptProblems(checkup.result().problems());

        if (!checkup.succeeded())
            return hostNotReadyExitStatusFor(checkup.result().problems());
        HostFacts host = checkup.facts();
        Result<LampDirStartupSnapshot> lamp = StartupPhaseUtil.report(
                                                    machine, context, LampStartupPhase.LAMP_DIR_PREPARATION,
                                                    () -> LampDirSetupUtil.prepare(machine, context, start, state, layout, host, loaded, workspace)
                                                );

        if (lamp instanceof Result.Err<LampDirStartupSnapshot>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        LampDirStartupSnapshot prepared = ((Result.Ok<LampDirStartupSnapshot>) lamp).value();
        context.sink().acceptProblems(lamp.warnings());

        // A dry run also plans the image and container steps, so the full podman command is
        // shown. It takes no lock, so it cannot block a session that is really running.
        if (context.dryRun()) {
            Result<SandboxPhase.Running> planned =
                    new SandboxPhase(machine, context, new ImageBook(machine, context)).start(prepared, host);
            if (planned instanceof Result.Err<SandboxPhase.Running>(Tuple<LampProblem> problems)) {
                context.sink().acceptProblems(problems);
                return LampExitStatus.ERROR;
            }
            context.sink().acceptProblems(planned.warnings());
            context.sink().acceptProblems(saveWorkspace(machine, context, layout, workspace));
            if (openCodeLink.isPresent())
                context.sink().accept(new LampEvent.Info("web", "would start OpenCode 2, print a one-time sign-in link"
                        + (!start.flags().contains(CliCommand.At.Flag.NO_WINDOWS) ? ", and open it in the default browser" : "")));
            context.sink().accept(new LampEvent.Info("lamp", "dry run — nothing above was actually done"));
            return LampExitStatus.SUCCESS;
        }

        // A process killed during a run leaves its base pin behind. No session is alive while we
        // hold this lock, so that pin is no longer in use and must not defeat future retention.
        new History(prepared.layout()).releaseBase();
        // Before the sandbox runs, so the snapshot holds the lamp exactly as the last session
        // left it, and this session can always be undone; when `autosave.startup` is on. A save
        // that fails is a warning: the session is still worth having.
        if (prepared.config().autosave().startup())
            for (LampProblem problem : saveLamp(context.sink(), prepared.layout(), LampSaveKind.STARTUP, "",
                                            Optional.of(prepared.session()), machine.now(), prepared.config().history()))
                context.sink().accept(new LampEvent.Warning(problem));
        // Until the supervisor takes over, nothing else would remove a container this run started:
        // not a failed start, and not a Ctrl-C while the image builds or the desktop comes up.
        ContainerName container = prepared.layout().containerName();
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread abandon = new Thread(() -> {
            interrupted.set(true);
            context.sink().accept(new LampEvent.Info("session",
                    "interrupted while the sandbox was starting — removing it"));
            removeUnfinishedSandbox(machine, context, container, "interrupted while the sandbox was starting");
        }, "oillamp-abandon-start");
        Runtime.getRuntime().addShutdownHook(abandon);
        try {
            context.sink().accept(new LampEvent.Ok("lamp", "ready — agent " + prepared.layout().agentId()
                    + ", desktop " + prepared.config().display().size()
                    + ", renderer " + prepared.gpu().renderer()));

            // An application gone already started nothing to remove.
            if (application.isPresent() && !application.get().whileStarting(Thread.currentThread())) {
                context.sink().accept(new LampEvent.Info("session",
                        "the application that started the session went away before its sandbox started"));
                return LampExitStatus.INTERRUPTED;
            }
            ImageBook imageBook = new ImageBook(machine, context);
            Result<SandboxPhase.Running> sandbox;
            boolean applicationGone;
            try {
                sandbox = new SandboxPhase(machine, context, imageBook).start(prepared, host);
            } finally {
                applicationGone = application.map(ApplicationWatch::started).orElse(false);
            }
            if (sandbox instanceof Result.Err<SandboxPhase.Running> failure) {
                // After a Ctrl-C the start fails because the hook removed the container. Saying
                // "the sandbox stopped while starting up" would blame the sandbox for the user's
                // own interrupt.
                if (interrupted.get()) return LampExitStatus.INTERRUPTED;
                // Nor is it the sandbox's fault when the application that started the session went
                // away, which interrupted the start.
                if (applicationGone) {
                    context.sink().accept(new LampEvent.Info("session",
                            "the application that started the session went away while its sandbox was starting"
                            + " — removing it"));
                    removeUnfinishedSandbox(machine, context, container,
                            "the application went away while the sandbox was starting");
                    return LampExitStatus.INTERRUPTED;
                }
                context.sink().acceptProblems(failure.problems());
                removeUnfinishedSandbox(machine, context, container, "it did not start");
                return LampExitStatus.ERROR;
            }
            context.sink().acceptProblems(sandbox.warnings());

            // Keep the last working source if the build or the new mount fails. We still hold
            // the startup lock, and the startup cleanup can remove the sandbox if saving fails.
            Tuple<LampProblem> saveProblems = saveWorkspace(machine, context, layout, workspace);
            context.sink().acceptProblems(saveProblems);
            if (saveProblems.any(LampProblem::isError)) {
                removeUnfinishedSandbox(machine, context, container, "the workspace source could not be saved");
                return LampExitStatus.ERROR;
            }

            SandboxPhase.Running running = ((Result.Ok<SandboxPhase.Running>) sandbox).value();
            context.sink().accept(new LampEvent.Ok("session", "sandbox running — container " + running.container()));
            // oillamp connected to both sockets (CheckEndpoints) before printing this.
            context.sink().accept(new LampEvent.Ok("session", "desktop and shell both answering — "
                    + "oillamp connected to each socket before handing it over"));

            // From here `at` does not return until the session is over, and the supervisor
            // removes the container however the session ends.
            stopWatching(abandon);
            // Only now that the lamp runs from its image can the one it used before go. Beside the
            // session, because removing images takes a while, and until the supervisor answers,
            // `oillamp stop` would take the sandbox for the remains of a crash.
            Thread imageCleanup = Thread.ofVirtual().name("oillamp-image-cleanup").start(() ->
                    imageBook.settle(running.image(), prepared.layout(), running.imageBuilt()));
            try {
                // A sandbox that started although the application went away is handed to the
                // supervisor all the same, which hears that it is gone and shuts the session down.
                return new Supervisor(machine, context.sink(), start, context.embedded(), host, prepared, running, instructions, application,
                        openCodeLink, opening.shell(), opening.viewer()).run();
            } finally {
                awaitImageCleanup(imageCleanup);
            }
        } catch (RuntimeException bug) {
            // A bug while the sandbox starts reaches the user as a problem; the container it
            // started must not outlive it.
            removeUnfinishedSandbox(machine, context, container, "oillamp failed while it started");
            throw bug;
        } finally {
            stopWatching(abandon);
        }
    }

    /// Lets the cleanup finish after a short session, but not for long. One that is cut off does no
    /// harm: the record still lists the image, and the next start goes on from there.
    private static void awaitImageCleanup(Thread imageCleanup) {
        try {
            imageCleanup.join(Duration.ofSeconds(10));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Tuple<LampProblem> saveWorkspace(Machine machine, Context context, LampLayout layout, WorkspaceMount workspace) {
        if (!(workspace instanceof WorkspaceMount.SaveExternal(Path source))) return Tuple.of(LampProblem.class);
        return StepRunnerUtil.run(machine, context, Plan.of(Tuple.of(Step.class,
                new Step.WriteFile(layout.workspaceSourceFile(), source.toString(),
                        PosixMode.PRIVATE_FILE, Step.WritePolicy.ALWAYS)))).problems();
    }

    private record StartupOverlay(ConfigSource source, boolean ifAbsent) {}

    private static Result<Optional<StartupOverlay>> readConfigInput(Machine machine, Context context,
                                                                   Optional<CliCommand.ConfigInput> input) {
        if (input.isEmpty()) return Result.ok(Optional.empty());
        if (input.get() instanceof CliCommand.ConfigInput.Inline(String text)) {
            // Private launch protocol with LampClient.at; ordinary CLI overlays still edit existing files.
            boolean ifAbsent = context.embedded()
                    && machine.environmentVariable("OILLAMP_APPLY_CONFIG_TOML_IF_ABSENT").filter("1"::equals).isPresent();
            return Result.ok(Optional.of(new StartupOverlay(
                    ConfigSource.overlay(Path.of("<--apply-config-toml>"), text), ifAbsent)));
        }
        Path requested = ((CliCommand.ConfigInput.File) input.get()).path();
        Path path = machine.environmentVariable("PWD").map(Path::of).orElse(Path.of(""))
                .resolve(requested).toAbsolutePath().normalize();
        try {
            return Result.ok(Optional.of(new StartupOverlay(ConfigSource.overlay(path, Files.readString(path)), false)));
        } catch (IOException e) {
            return Result.err(ProblemCatalogUtil.configUnparseable(path, ProblemCatalogUtil.reason(e)));
        }
    }

    /// `oillamp update <dir> [--system]`: build a new image for this lamp, with opencode, pi and
    /// opencode's model list installed again, and start nothing.
    ///
    /// Without `system`, podman's cache keeps every layer before the harness layer, and the base
    /// image is the one podman already has. With it, the base image is pulled again and every
    /// layer runs again, so Debian's packages are updated too.
    ///
    /// The lamp switches to the new image only after the build succeeded: only then is the new
    /// revision written to `.oillamp/image/tools-revision`, which every later start passes as a
    /// build argument. A failed update therefore leaves the lamp on the image it had. The agent's
    /// home is not touched.
    private static LampExitStatus update(Machine machine, Context context, Path lampPath, ValueSet<CliCommand.Update.Flag> flags) {
        boolean system = flags.contains(CliCommand.Update.Flag.SYSTEM);
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems2)) {
            context.sink().acceptProblems(problems2);
            return exitStatusFor(problems2);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        Result<LampTomlConfig> loaded = loadConfig(machine, context, layout.root());
        if (loaded instanceof Result.Err<LampTomlConfig>(Tuple<LampProblem> problems1)) {
            context.sink().acceptProblems(problems1);
            return exitStatusFor(problems1);
        }
        LampTomlConfig config = ((Result.Ok<LampTomlConfig>) loaded).value();
        context.sink().acceptProblems(loaded.warnings());
        Installing installing = flags.contains(CliCommand.Update.Flag.NO_INSTALL) ? Installing.DECLINED
                : config.host().autoInstall() ? Installing.ALLOWED : Installing.DECLINED_IN_CONFIG;
        HostCheckupOutcome host = performHostCompatibilityCheckup(machine, context, layout.root(), false, installing);
        if (!host.succeeded()) {
            context.sink().acceptProblems(host.result().problems());
            return hostNotReadyExitStatusFor(host.result().problems());
        }
        context.sink().acceptProblems(host.result().warnings());

        // The same lock a session holds, so an update cannot build underneath a running sandbox.
        // A dry run takes no lock, as with `at`.
        Optional<LampLock> lock = Optional.empty();
        try {
            if (!context.dryRun()) {
                lock = LampLock.tryAcquire(layout.lockFile());
                if (lock.isEmpty()) {
                    context.sink().acceptProblems(Tuple.of(LampProblem.class, busyProblem(layout)));
                    return LampExitStatus.LAMP_BUSY;
                }
            }
            String previous = FilesystemUtil.readString(layout.toolRevision()).orElse("").strip();
            ImageTag previousImage = ImageTag.ofHash(SandboxImageFilesUtil.hashOf(
                    SandboxPhase.buildArgumentsFor(config, previous)));
            String revision = nextToolRevision(layout.agentId(), previous, machine.now());
            var arguments = SandboxPhase.buildArgumentsFor(config, revision);
            // The tag is computed before strict mode is added, so it is exactly the tag a later
            // start computes, and that start finds this image.
            ImageTag image = ImageTag.ofHash(SandboxImageFilesUtil.hashOf(arguments));
            arguments.put("AGENT_TOOLS_STRICT", "true");

            ImageBook imageBook = new ImageBook(machine, context);
            if (!context.dryRun()) {
                // The lamp may have been updated by an oillamp that did not record images yet. The
                // image of an update contains the lamp's id, so only a copy of the lamp could use it too.
                if (!previous.isEmpty()) imageBook.reserve(previousImage, layout, true);
                imageBook.reserve(image, layout, true);
            }

            context.sink().accept(new LampEvent.Info("tools", (system
                    ? "building the whole image again, from the newest " + config.image().base()
                      + "; this takes as long as a first build"
                    : "installing opencode and pi again, and fetching opencode's model list")
                  + "; the agent's home is not touched"));
            for (String tool : Tuple.of("opencode", "pi")) {
                Path executable = layout.agentDir().resolve(".local").resolve("bin").resolve(tool);
                if (FilesystemUtil.exists(executable))
                    context.sink().accept(new LampEvent.Info("tools", "⚠️ " + executable
                            + " takes precedence over /usr/bin/" + tool
                            + " inside the sandbox; update does not change that copy"));
            }
            boolean supportsSlirp4netns = host.facts().podman().filter(PodmanFacts::supportsSlirp4netns).isPresent();
            Result<Plan> built = StartupPhaseUtil.report(
                                    machine, context, LampStartupPhase.IMAGE_PREPARATION,
                                    () -> StepRunnerUtil.run(
                                            machine, context,
                                            Plan.of(Tuple.of(Step.class,
                                                        new Step.ExtractImageContext(layout.imageContext()),
                                                        new Step.BuildImage(
                                                                image, layout.imageContext(),
                                                                SandboxPhase.asAssociation(arguments), system, supportsSlirp4netns
                                                        )
                                                )
                                            )
                                    )
                                );
            if (built instanceof Result.Err<Plan>(Tuple<LampProblem> problems)) {
                context.sink().acceptProblems(problems);
                context.sink().accept(new LampEvent.Info("tools",
                        "update failed — the lamp keeps the image it had"));
                return LampExitStatus.ERROR;
            }
            if (context.dryRun()) {
                context.sink().accept(new LampEvent.Info("tools", "dry run — no image built, the lamp is unchanged"));
                return LampExitStatus.SUCCESS;
            }
            FilesystemUtil.writeFile(layout.toolRevision(), revision + "\n", PosixMode.PRIVATE_FILE);
            context.sink().accept(new LampEvent.Ok("tools", "updated image " + image
                    + " — used from the next `oillamp at " + layout.root() + "`"));
            // Removes the image the lamp used before, unless another lamp uses it too.
            imageBook.settle(image, layout, true);
            return LampExitStatus.SUCCESS;
        } catch (IOException e) {
            context.sink().acceptProblems(Tuple.of(LampProblem.class,
                    ProblemCatalogUtil.lampNotWritable(layout.root(), ProblemCatalogUtil.reason(e))));
            return LampExitStatus.ERROR;
        } finally {
            lock.ifPresent(CommandExecutionUtil::release);
        }
    }

    /// The revision for the next update: the lamp's id and the time in milliseconds, such as
    /// `k3v7x2ab-1790000000000`.
    ///
    /// The lamp's id makes the updated image this lamp's alone, so the update after it may remove
    /// it. The time makes each update a new image. If the clock has not moved since the last
    /// update, the time is moved on by one, so the revision still changes.
    static String nextToolRevision(AgentId lamp, String previous, Instant now) {
        long millis = now.toEpochMilli();
        String prefix = lamp.value() + "-";
        if (previous.startsWith(prefix)) {
            try {
                millis = Math.max(millis, Long.parseLong(previous.substring(prefix.length())) + 1);
            } catch (NumberFormatException ignored) {
                // Not written by this version of oillamp. Any new revision differs from it.
            }
        }
        return prefix + millis;
    }

    /// Removes the container a start left behind, if there is one. Called when the start failed,
    /// and from a shutdown hook when the user pressed Ctrl-C before the supervisor took over.
    private static void removeUnfinishedSandbox(
        final Machine machine,
        final Context context,
        final ContainerName container,
        final String why
    ) {
        boolean exists = machine.run(Machine.Command.of("podman", "container", "exists", container.value())
                .withTimeout(Duration.ofSeconds(20)).labelled("podman container exists")
                .shieldedFromSignals()).succeeded();
        if (!exists) return;
        Result<Plan> removed = StepRunnerUtil.run(machine, context, Plan.of(
                Tuple.of(Step.class, new Step.RemoveContainer(container, why))));
        if (removed instanceof Result.Err<Plan>(Tuple<LampProblem> problems)) context.sink().acceptProblems(problems);
        else context.sink().accept(new LampEvent.Info("session",
                "removed the sandbox that did not start, so nothing is left running"));
    }

    private static void stopWatching(Thread hook) {
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException alreadyShuttingDown) {
            // The JVM is already running the hook, which cleans up itself.
        }
    }

    private static Path home(Machine machine) {
        return machine.environmentVariable("HOME").map(Path::of).orElse(Path.of("/nonexistent"));
    }

    // ─── commands that talk to a running session through its control socket ─────────────

    /// `oillamp view <dir> [--view-only]`: open another viewer onto the same desktop.
    private static LampExitStatus view(Machine machine, Context context, Path lampPath, boolean viewOnly) {
        return askTheSession(machine, context, lampPath, "view",
                Control.Request.of("view").with("view_only", String.valueOf(viewOnly)),
                _ -> context.sink().accept(new LampEvent.Ok("view", "another viewer window is opening")));
    }

    /// `oillamp shell <dir>`: an extra shell in this terminal.
    ///
    /// The supervisor returns the ssh command and this process runs it, because the shell belongs
    /// in the terminal the user typed this into. Closing it does not end the session.
    private static LampExitStatus shell(Machine machine, Context context, Path lampPath) {
        Result<Control.Reply> reply = askTheSession(machine, lampPath, "shell", Control.Request.of("shell"));
        if (reply instanceof Result.Err<Control.Reply>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        Tuple<String> argv = ((Result.Ok<Control.Reply>) reply).value().argv();
        if (argv.isEmpty()) {
            context.sink().acceptProblems(Tuple.of(LampProblem.class,
                    ProblemCatalogUtil.internal("shell", "the session did not say how to reach it")));
            return LampExitStatus.ERROR;
        }
        context.sink().accept(new LampEvent.Info("shell", "connecting — closing this shell does not end the session"));
        int code = machine.launch(Machine.Command.of(argv).labelled("shell"),
                                  Machine.Window.Stdio.TERMINAL).waitFor();
        return code == 0 ? LampExitStatus.SUCCESS : LampExitStatus.ERROR;
    }

    /// `oillamp shell <dir> --window` and `oillamp follow <dir> --window`: the same, in a new
    /// terminal window.
    ///
    /// The session opens the window, as it opened its own terminal, so the window outlives this
    /// process and is the terminal the lamp's `terminal` setting names.
    private static LampExitStatus inAWindow(Machine machine, Context context, Path lampPath, String command, String opening) {
        return askTheSession(machine, context, lampPath, command,
                Control.Request.of(command).with("window", "true"),
                _ -> context.sink().accept(new LampEvent.Ok(command, opening)));
    }

    /// `oillamp gui`: Oillamp - GUI, the desktop app, in this terminal until its window is closed.
    ///
    /// Oillamp - GUI is an application built on oillamp, which starts the engine as any
    /// application does, so the engine never refers to it by more than its name. It runs in a
    /// process of its own, on this process's Java runtime and classpath, which hold it too.
    /// The command's environment names the default tone, technical unless `--personal` was given.
    private static LampExitStatus gui(Machine machine, Context context, CliCommand.Gui gui) {
        Tuple<String> argv = Tuple.of(String.class,
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), GUI);
        context.sink().accept(new LampEvent.Info("gui", "opening Oillamp - GUI — it runs until its window is closed"));
        Machine.Window window = machine.launch(Machine.Command.of(argv).withEnvironment(gui.environment()).labelled("gui"),
                                               Machine.Window.Stdio.TERMINAL);
        if (window.failure().isPresent()) {
            context.sink().acceptProblems(Tuple.of(LampProblem.class,
                    ProblemCatalogUtil.guiNotStarted(argv, window.failure().get())));
            return LampExitStatus.ERROR;
        }
        return window.waitFor() == 0 ? LampExitStatus.SUCCESS : LampExitStatus.ERROR;
    }

    /// `oillamp stop <dir>`: ask the running session to end.
    ///
    /// It asks the supervisor rather than removing the container, because the supervisor holds
    /// the lock, the relays and the recording and must run its own shutdown. If no supervisor
    /// answers, it removes a container left behind by one that died.
    private static LampExitStatus stop(Machine machine, Context context, Path lampPath) {
        Result<Control.Reply> reply = askTheSession(machine, lampPath, "stop", Control.Request.of("stop"));
        if (reply instanceof Result.Ok<Control.Reply>) {
            context.sink().accept(new LampEvent.Ok("stop", "the session is shutting down"));
            return LampExitStatus.SUCCESS;
        }
        return cleanUpAfterACrashedSession(machine, context, lampPath, reply.problems());
    }

    /// `oillamp remove <dir>...`: delete one lamp or several.
    ///
    /// A lamp cannot be deleted with `rm -rf`: the infra sockets and the recordings belong
    /// to the infra user, which is a subordinate id on the host that the lamp's owner cannot delete
    /// files of. This command deletes them through `podman unshare`.
    ///
    /// It deletes only what oillamp created. The lamp directory itself is removed only if nothing
    /// else is left in it, because the user may keep their own files there.
    ///
    /// It requires `--yes`, because it deletes the agent's home and all its work, and there
    /// is no interactive prompt. Without `--yes` it lists what would be deleted and exits 2.
    ///
    /// Several lamps are usually named by a shell pattern such as `test*`, which may match more
    /// than the user meant. So every one is checked before anything is deleted: if any of them is
    /// not a lamp, or is still running, nothing is removed and each problem is reported.
    private static LampExitStatus remove(Machine machine, Context context, Tuple<Path> lampPaths, boolean confirmed) {
        LinkedHashSet<Path> roots = new LinkedHashSet<>();
        for (Path lampPath : lampPaths) roots.add(LampDirSetupUtil.resolve(machine, lampPath));

        Tuple<LampPlanUtil.Removal> removals = Tuple.of(LampPlanUtil.Removal.class);
        Tuple<LampProblem> refusals = Tuple.of(LampProblem.class);
        boolean anyInUse = false;
        for (Path root : roots) {
            Result<LampPlanUtil.Removal> examined = examineForRemoval(machine, root);
            if (examined instanceof Result.Ok<LampPlanUtil.Removal> ok) removals = removals.add(ok.value());
            else refusals = refusals.addAll(examined.problems());
            anyInUse |= examined.problems().stream().anyMatch(p -> p.code().equals(ProblemCatalogUtil.LAMP_STILL_RUNNING));
        }
        if (!refusals.isEmpty()) {
            context.sink().acceptProblems(refusals);
            if (roots.size() > 1)
                context.sink().accept(new LampEvent.Answer("Nothing has been removed: " + refusals.size() + " of the "
                        + roots.size() + " directories cannot be. Name only the lamps to remove."));
            // A lamp in use is worth its own exit code: stopping it is all it takes to retry.
            return anyInUse ? LampExitStatus.LAMP_BUSY : LampExitStatus.USAGE;
        }

        boolean several = removals.size() > 1;
        for (LampPlanUtil.Removal found : removals)
            context.sink().accept(new LampEvent.Answer((several ? "── " + found.root() + "\n\n" : "")
                    + describeWhatWouldGo(found)));
        if (!confirmed && !context.dryRun()) {
            StringBuilder command = new StringBuilder("oillamp remove");
            for (LampPlanUtil.Removal found : removals) command.append(' ').append(found.root());
            context.sink().accept(new LampEvent.Answer("Nothing has been removed. To go ahead"
                    + (several ? " and delete all " + removals.size() + " lamps" : "") + ":\n\n  "
                    + command + " --yes"));
            return LampExitStatus.USAGE;
        }

        // Every lamp was checked above and the user confirmed them all, so one that fails to
        // delete does not stop the others.
        Tuple<LampProblem> failures = Tuple.of(LampProblem.class);
        int removed = 0;
        ImageBook imageBook = new ImageBook(machine, context);
        for (LampPlanUtil.Removal found : removals) {
            Result<Plan> done = StepRunnerUtil.run(machine, context, LampPlanUtil.planRemoval(found));
            if (done instanceof Result.Err<Plan>(Tuple<LampProblem> problems)) {
                context.sink().acceptProblems(problems);
                failures = failures.addAll(problems);
                continue;
            }
            context.sink().acceptProblems(done.warnings());
            if (context.dryRun()) continue;
            removed++;
            imageBook.forget(found.root(), found.agentId());
            // The rest of the sentence names the directory, so it needs no prefix for several.
            context.sink().accept(new LampEvent.Ok("remove", "the lamp is gone" + removeTheRootIfEmpty(found.root())));
        }
        if (several && !context.dryRun())
            context.sink().accept(new LampEvent.Answer(removed == removals.size()
                    ? "All " + removed + " lamps were removed."
                    : removed + " of " + removals.size() + " lamps were removed; the others are "
                      + "reported above."));
        return failures.isEmpty() ? LampExitStatus.SUCCESS : exitStatusFor(failures);
    }

    /// What `remove` would delete for one lamp, or why it must not: the directory holds nothing
    /// of oillamp's, or the lamp is still running.
    private static Result<LampPlanUtil.Removal> examineForRemoval(Machine machine, Path root) {
        DirListing listing = FilesystemUtil.list(root);
        Tuple<Path> agentDirs = Tuple.of(Path.class);
        for (String entry : listing.entries())
            if (entry.startsWith(LampLayout.AGENT_DIR_PREFIX)) agentDirs = agentDirs.add(root.resolve(entry));

        boolean anythingOfOurs = !agentDirs.isEmpty()
                || FilesystemUtil.exists(LampLayout.stateDirOf(root))
                || FilesystemUtil.exists(LampLayout.configOf(root));
        if (!anythingOfOurs)
            return Result.err(ProblemCatalogUtil.lampNotWritable(root,
                    "this is not an oillamp lamp — there is nothing of oillamp's in " + root));

        // A lamp half-deleted by hand may have lost lamp.json, and with it the agent id that names
        // the container and the runtime directory. Everything else can still be removed.
        Optional<LampLayout> layout = layoutOf(machine, root) instanceof Result.Ok<LampLayout> ok
                ? Optional.of(ok.value())
                : Optional.empty();

        Optional<String> inUse = whatIsStillRunning(machine, root, layout);
        if (inUse.isPresent())
            return Result.err(ProblemCatalogUtil.lampStillRunning(root, inUse.get()));

        return Result.ok(new LampPlanUtil.Removal(root, agentDirs, layout.map(LampLayout::agentId),
                layout.map(LampLayout::runtimeDir)));
    }

    /// What is still running for this lamp, if anything: a container, a supervisor that answers, or
    /// a container left behind by a supervisor that died. In each case the user is told to run
    /// `oillamp stop` first.
    private static Optional<String> whatIsStillRunning(Machine machine, Path root, Optional<LampLayout> layout) {
        Optional<String> container = runningSandboxFor(machine, root);
        if (container.isPresent())
            return Optional.of("the sandbox container " + container.get()
                    + " is still running for this lamp");
        if (layout.isPresent() && Control.ask(layout.get().controlSocket(), root,
                Control.Request.of("status"), "remove") instanceof Result.Ok<Control.Reply>)
            return Optional.of("a session is running: its supervisor is answering on "
                    + layout.get().controlSocket());
        if (layout.isPresent() && machine.run(Machine.Command.of("podman", "container", "exists",
                layout.get().containerName().value()).labelled("podman container exists")).succeeded())
            return Optional.of("the sandbox container " + layout.get().containerName().value()
                    + " is still there, left behind by a session that did not finish");
        return Optional.empty();
    }

    /// A container podman is running for this lamp, found by its `oillamp.lamp` label.
    ///
    /// Found by label rather than by name, because the name comes from `lamp.json`, which
    /// may already have been deleted by hand. The label holds the lamp's path.
    private static Optional<String> runningSandboxFor(Machine machine, Path root) {
        Machine.Outcome outcome = listRunningSandboxes(machine);
        if (!outcome.succeeded()) return Optional.empty();
        return runningSandboxesIn(outcome.output()).stream()
                .filter(sandbox -> sandbox.lamp().equals(root))
                .map(LampSandbox::container).findFirst();
    }

    /// Every container with an `oillamp.agent-id` label that podman is running.
    ///
    /// JSON rather than a --format template: the template field names differ between podman
    /// 4 and 5, and this must work with both.
    private static Machine.Outcome listRunningSandboxes(Machine machine) {
        return machine.run(Machine.Command
                .of("podman", "ps", "--filter", "label=oillamp.agent-id", "--format", "json")
                .withTimeout(Duration.ofSeconds(20)).labelled("podman ps"));
    }

    /// Reads the output of [#listRunningSandboxes]. Output that is not the expected JSON counts
    /// as no containers at all, rather than as a failure, and so does a container without the
    /// `oillamp.lamp` label, which says which lamp it belongs to.
    private static Tuple<LampSandbox> runningSandboxesIn(String json) {
        Tuple<LampSandbox> found = Tuple.of(LampSandbox.class);
        com.fasterxml.jackson.databind.JsonNode listing =
                JsonUtil.parse(json).orElse(com.fasterxml.jackson.databind.node.NullNode.getInstance());
        if (!listing.isArray()) return found;
        for (com.fasterxml.jackson.databind.JsonNode container : listing) {
            // podman 4 and 5 give the names as a list; older versions as one string.
            com.fasterxml.jackson.databind.JsonNode names = container.path("Names");
            String name = names.isArray() && !names.isEmpty() ? names.get(0).asText() : names.asText("");
            String lamp = container.path("Labels").path("oillamp.lamp").asText("");
            if (lamp.isBlank()) continue;
            found = found.add(new LampSandbox(name, JsonUtil.text(container, "State"), Path.of(lamp)));
        }
        return found;
    }

    /// The list of what `remove` would delete, shown before the user adds `--yes`. The
    /// agent's home is listed entry by entry, so the user can see which repositories would go.
    private static String describeWhatWouldGo(LampPlanUtil.Removal found) {
        StringBuilder out = new StringBuilder("`oillamp remove` permanently deletes:\n\n");
        for (Path agentDir : found.agentDirs()) {
            out.append("  ").append(agentDir.getFileName()).append("/\n      the agent's home");
            DirListing home = FilesystemUtil.list(agentDir);
            if (!home.readable())    out.append(" (cannot be read from here)");
            else if (home.isEmpty()) out.append(" (empty)");
            else                     out.append(" — ").append(String.join(", ", home.entries()));
            out.append('\n');
        }
        if (FilesystemUtil.exists(LampLayout.stateDirOf(found.root())))
            out.append("  .oillamp/\n      this lamp's identity, keys, logs, recordings and sockets\n");
        if (FilesystemUtil.exists(LampLayout.configOf(found.root())))
            out.append("  oillamp.toml\n      your configuration for this lamp\n");
        if (FilesystemUtil.exists(LampLayout.readmeOf(found.root())))
            out.append("  README.txt\n");
        found.runtimeDir().ifPresent(runtime -> out.append("  ").append(runtime)
                .append("\n      the sockets this lamp uses while it runs\n"));
        out.append("\nThe directory itself, ").append(found.root())
           .append(", stays — unless this empties it.\n");
        return out.toString();
    }

    /// Removes the lamp directory itself, but only if nothing else is left in it.
    private static String removeTheRootIfEmpty(Path root) {
        DirListing left = FilesystemUtil.list(root);
        if (!left.readable() || !left.isEmpty())
            return " — " + root + " itself is untouched";
        try {
            FilesystemUtil.deleteIfPresent(root);
            return ", and " + root + " with it: oillamp was all that was in it";
        } catch (IOException e) {
            return " — " + root + " is empty now, but could not be removed: " + ProblemCatalogUtil.reason(e);
        }
    }

    /// `oillamp status <dir>`: what the running session is doing.
    private static LampExitStatus status(Machine machine, Context context, Path lampPath) {
        Result<Control.Reply> reply = askTheSession(machine, lampPath, "status", Control.Request.of("status"));
        if (reply instanceof Result.Err<Control.Reply>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        Control.Reply answer = ((Result.Ok<Control.Reply>) reply).value();
        StringBuilder out = new StringBuilder();
        for (String key : Tuple.of(String.class, "state", "detail", "lamp", "session", "container",
                                            "desktop", "renderer", "uptime", "shells", "agent", "schedule", "web", "viewer"))
            answer.values().get(key).ifPresent(value ->
                    out.append(pad(key, 12)).append(value).append('\n')
            );
        context.sink().accept(new LampEvent.Answer(out.toString().stripTrailing()));
        answer.values().get("agent_status").flatMap(LampEvent::fromJson).ifPresent(context.sink()::accept);
        return LampExitStatus.SUCCESS;
    }

    /// `oillamp list`: every oillamp container running on this host, found by its
    /// `oillamp.agent-id` label. oillamp keeps no list of its own that could go out of date.
    private static LampExitStatus list(Machine machine, Context context) {
        Machine.Outcome outcome = listRunningSandboxes(machine);
        if (!outcome.succeeded()) {
            context.sink().acceptProblems(Tuple.of(LampProblem.class, ProblemCatalogUtil.podmanFailed(
                    "podman ps", outcome.exitCode(), outcome.errorOutput().strip())));
            return LampExitStatus.ERROR;
        }
        context.sink().accept(new LampEvent.Sandboxes(runningSandboxesIn(outcome.output())));
        return LampExitStatus.SUCCESS;
    }

    // ─── the lamp's history ────────────────────────────────────────────────────────────────

    /// `oillamp history <dir> save [--message <text>]`: take a snapshot of the lamp now.
    ///
    /// Works while a session is running, so a person can save just before letting the agent try
    /// something risky. The snapshot then says it was taken while the session ran, because a
    /// program writing at that moment may have left a file half written.
    private static LampExitStatus save(Machine machine, Context context, Path lampPath, String message) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems2)) {
            context.sink().acceptProblems(problems2);
            return exitStatusFor(problems2);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        // Holding the lamp's lock while saving also keeps a session from starting halfway through.
        Result<LampTomlConfig> config = loadConfig(machine, context, layout.root());
        if (config instanceof Result.Err<LampTomlConfig>(Tuple<LampProblem> problems1)) {
            context.sink().acceptProblems(problems1);
            return exitStatusFor(problems1);
        }
        Optional<LampLock> idle;
        try {
            idle = LampLock.tryAcquire(layout.lockFile());
        } catch (IOException e) {
            context.sink().acceptProblems(
                Tuple.of(LampProblem.class, ProblemCatalogUtil.lampNotWritable(layout.root(), ProblemCatalogUtil.reason(e)))
            );
            return LampExitStatus.ERROR;
        }
        try {
            if (idle.isPresent())
                new History(layout).releaseBase();
            Optional<SessionId> session =
                    idle.isPresent()
                            ? Optional.empty()
                            : FilesystemUtil.readString(layout.sessionMeta()).flatMap(JsonUtil::parse)
                                .flatMap(json -> SessionId.parse(JsonUtil.text(json, "session")));

            if (idle.isEmpty())
                context.sink().accept(new LampEvent.Info("history",
                        "a session is running, so programs in the sandbox may be "
                        + "writing while this saves; the snapshot is marked as a running save"));

            Tuple<LampProblem> problems = saveLamp(
                    context.sink(), layout,
                    idle.isPresent() ? LampSaveKind.IDLE : LampSaveKind.RUNNING, message, session, machine.now(),
                    ((Result.Ok<LampTomlConfig>) config).value().history()
            );
            context.sink().acceptProblems(problems);

            return exitStatusFor(problems);
        } finally {
            idle.ifPresent(CommandExecutionUtil::release);
        }
    }

    /// `oillamp history <dir> [list] [--all]`: the snapshots on the lamp's current branch, newest
    /// first, or with `all` those on every branch, each with the branches it is on.
    private static LampExitStatus history(Machine machine, Context context, Path lampPath, boolean all) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems1)) {
            context.sink().acceptProblems(problems1);
            return exitStatusFor(problems1);
        }
        History history = new History(((Result.Ok<LampLayout>) found).value());
        Result<LampEvent> listed = history.currentBranch().flatMap(branch -> all
                ? history.snapshotsOfAllBranches().<LampEvent>map(snapshots -> new LampEvent.HistoryOfAllBranches(branch, snapshots))
                : history.snapshots().<LampEvent>map(snapshots -> new LampEvent.History(branch, snapshots)));
        if (listed instanceof Result.Err<LampEvent>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        context.sink().accept(((Result.Ok<LampEvent>) listed).value());
        history.boundaries().map(ids -> {
            if (!ids.isEmpty())
                context.sink().accept(
                        new LampEvent.Info("history",
                            "older snapshots were deleted to keep the history within [history].max_growth_gb; "
                            + "the oldest kept: " + ids.map(id -> id.substring(0, 8)).join(", ")
                        )
                );
            return ids;
        });
        return LampExitStatus.SUCCESS;
    }

    /// `oillamp history <dir> branches`: every branch of the lamp's history, with its newest
    /// snapshot, and which one the lamp is on.
    private static LampExitStatus branches(Machine machine, Context context, Path lampPath) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems1)) {
            context.sink().acceptProblems(problems1);
            return exitStatusFor(problems1);
        }
        Result<Tuple<LampBranch>> branches = new History(((Result.Ok<LampLayout>) found).value()).branches();
        if (branches instanceof Result.Err<Tuple<LampBranch>>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        context.sink().accept(new LampEvent.Branches(((Result.Ok<Tuple<LampBranch>>) branches).value()));
        return LampExitStatus.SUCCESS;
    }

    /// `oillamp history <dir> branch <name> [<snapshot>]`: start a branch, and stay where the lamp is.
    ///
    /// Works while a session runs: it writes only the new branch's file in the history, which no
    /// session reads.
    private static LampExitStatus createBranch(
            Machine machine, Context context, Path lampPath, LampId.Branch name, Optional<LampId.Save> snapshot
    ) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems1)) {
            context.sink().acceptProblems(problems1);
            return exitStatusFor(problems1);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        History history = new History(layout);
        Result<LampBranch> created = history.createBranch(name, snapshot);
        if (created instanceof Result.Err<LampBranch>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        context.sink().accept(new LampEvent.BranchCreated(((Result.Ok<LampBranch>) created).value()));
        context.sink().accept(new LampEvent.Info("history", "the lamp stays on "
                + history.currentBranch().map(LampId.Branch::value).orElseGet(_ -> History.FIRST_BRANCH)
                + "; to work on " + name + ", run: oillamp history " + layout.root() + " switch " + name));
        return LampExitStatus.SUCCESS;
    }

    /// `oillamp history <dir> branch --delete <name> [--yes]`: delete a branch other than the
    /// current one. Without `--yes`, say how many snapshots only that branch holds, change
    /// nothing, and exit 2, as `remove` does.
    private static LampExitStatus deleteBranch(Machine machine, Context context, Path lampPath, LampId.Branch name,
                                               boolean confirmed) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems1)) {
            context.sink().acceptProblems(problems1);
            return exitStatusFor(problems1);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        Result<Integer> counted = new History(layout).deleteBranch(name, confirmed);
        if (counted instanceof Result.Err<Integer>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        int only = ((Result.Ok<Integer>) counted).value();
        if (confirmed) {
            context.sink().accept(new LampEvent.BranchDeleted(name, only));
            return LampExitStatus.SUCCESS;
        }
        context.sink().accept(new LampEvent.BranchDeletePlanned(name, only));
        context.sink().accept(new LampEvent.Answer("Nothing has been deleted. To go ahead:\n\n  oillamp history "
                + layout.root() + " branch --delete " + name + " --yes"));
        return LampExitStatus.USAGE;
    }

    /// `oillamp history <dir> switch <name>`: bring the lamp to another branch, and save to it from
    /// now on.
    ///
    /// Refused while a session runs, as a restore is. What changed since the last snapshot is
    /// saved first, on the branch the lamp leaves.
    private static LampExitStatus switchBranch(Machine machine, Context context, Path lampPath, LampId.Branch name) {
        return whileStopped(machine, context, lampPath, "switch", layout -> {
            Result<History.Switching> switched = recoveryWriter(machine, context, layout).switchTo(name, machine.now());
            context.sink().acceptProblems(switched.warnings());
            if (switched instanceof Result.Err<History.Switching>(Tuple<LampProblem> problems)) {
                context.sink().acceptProblems(problems);
                return exitStatusFor(problems);
            }
            History.Switching done = ((Result.Ok<History.Switching>) switched).value();
            done.safety().ifPresent(safety -> context.sink().accept(new LampEvent.Saved(safety, 0)));
            if (!done.from().equals(done.to().name())) renewHistoryVersion(context, layout);
            context.sink().accept(new LampEvent.Switched(done.from(), done.to()));
            if (!done.from().equals(done.to().name()))
                context.sink().accept(new LampEvent.Info("history", "to go back, run: oillamp history "
                        + layout.root() + " switch " + done.from()));
            return LampExitStatus.SUCCESS;
        });
    }

    /// Gives the lamp a new history version, after a restore, a reset or a switch brought back
    /// another state of its conversations: the revisions of the conversation heads read before then
    /// no longer match, so that a client holding one reads the head again before it asks.
    private static void renewHistoryVersion(Context context, LampLayout layout) {
        try {
            FilesystemUtil.writeBytes(layout.historyVersion(), (java.util.UUID.randomUUID() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    PosixMode.PRIVATE_FILE);
        } catch (IOException unwritable) {
            context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.historyVersionNotWritten(layout.historyVersion(),
                    ProblemCatalogUtil.reason(unwritable))));
        }
    }

    /// `oillamp history <dir> reset <snapshot> [--yes]`: bring the lamp and its current branch back
    /// to a snapshot on that branch, throwing away what came after.
    ///
    /// Refused while a session runs. Without `--yes`, say what would be lost, change nothing, and
    /// exit 2, as `remove` does; when nothing would be lost there is nothing to confirm, and it
    /// exits 0.
    private static LampExitStatus reset(Machine machine, Context context, Path lampPath, LampId.Save snapshot,
                                        boolean confirmed) {
        return whileStopped(machine, context, lampPath, "reset", layout -> {
            Result<History.Resetting> reset = new History(layout).reset(snapshot, confirmed);
            if (reset instanceof Result.Err<History.Resetting>(Tuple<LampProblem> problems)) {
                context.sink().acceptProblems(problems);
                return exitStatusFor(problems);
            }
            History.Resetting done = ((Result.Ok<History.Resetting>) reset).value();
            if (confirmed) {
                renewHistoryVersion(context, layout);
                context.sink().accept(new LampEvent.ResetDone(done.target(), done.dropped(), done.unsaved()));
                return LampExitStatus.SUCCESS;
            }
            context.sink().accept(new LampEvent.ResetPlanned(done.target(), done.dropped(), done.unsaved()));
            if (done.dropped() == 0 && !done.unsaved()) return LampExitStatus.SUCCESS;
            context.sink().accept(new LampEvent.Answer("Nothing has been changed. To go ahead:\n\n  oillamp history "
                    + layout.root() + " reset " + done.target().shortId() + " --yes"));
            return LampExitStatus.USAGE;
        });
    }

    /// `oillamp history <dir> restore <snapshot>`: bring the lamp back to an earlier snapshot on
    /// its current branch.
    ///
    /// Refused while a session runs. The lamp is saved first, so every restore can be undone by
    /// restoring that save.
    private static LampExitStatus restore(Machine machine, Context context, Path lampPath, LampId.Save snapshot) {
        return whileStopped(machine, context, lampPath, "restore", layout -> {
            Result<History.Restoring> restored = recoveryWriter(machine, context, layout).restore(snapshot, machine.now());
            context.sink().acceptProblems(restored.warnings());
            if (restored instanceof Result.Err<History.Restoring>(Tuple<LampProblem> problems)) {
                context.sink().acceptProblems(problems);
                return exitStatusFor(problems);
            }
            History.Restoring done = ((Result.Ok<History.Restoring>) restored).value();
            done.safety().ifPresent(safety -> context.sink().accept(new LampEvent.Saved(safety, 0)));
            if (done.result().isPresent()) renewHistoryVersion(context, layout);
            context.sink().accept(new LampEvent.Restored(done.target(), done.result().orElse(done.target())));
            if (done.result().isEmpty()) return LampExitStatus.SUCCESS;
            done.safety().ifPresent(safety -> context.sink().accept(new LampEvent.Info("history",
                    "to undo this, run: oillamp history "
                    + layout.root() + " restore " + safety.shortId())));
            return LampExitStatus.SUCCESS;
        });
    }

    /// Does `work` on a lamp while holding the lamp's lock, so that no session starts meanwhile.
    /// Refused with `OIL-HISTORY-005` while a session runs.
    ///
    /// @param action what is refused, as the problem says it: `restore`, `switch` or `reset`
    private static LampExitStatus whileStopped(Machine machine, Context context, Path lampPath, String action,
                                               Function<LampLayout, LampExitStatus> work) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        Optional<LampLock> lock;
        try {
            lock = LampLock.tryAcquire(layout.lockFile());
        } catch (IOException e) {
            context.sink().acceptProblems(Tuple.of(LampProblem.class,
                    ProblemCatalogUtil.lampNotWritable(layout.root(), ProblemCatalogUtil.reason(e))));
            return LampExitStatus.ERROR;
        }
        if (lock.isEmpty()) {
            Tuple<LampProblem> refused = Tuple.of(LampProblem.class,
                    ProblemCatalogUtil.restoreWhileRunning(layout.root(), action));
            context.sink().acceptProblems(refused);
            return exitStatusFor(refused);
        }
        try {
            return work.apply(layout);
        } finally {
            release(lock.get());
        }
    }

    /// Saves a lamp, reports the snapshot or that nothing changed, and returns the problems to
    /// report. Also used by `at` as a session starts and by the supervisor as it ends.
    static Tuple<LampProblem> saveLamp(LampEventSink sink, LampLayout layout, LampSaveKind kind, String message,
                                   Optional<SessionId> session, Instant now, LampTomlConfig.History policy) {
        String activity = "saving lamp state now — this may take a while";
        sink.accept(new LampEvent.StepStarted(new LampStep(
                "SaveLamp", activity + " (" + kind.label() + ")",
                "save " + layout.root() + " (" + kind.label() + ")")));
        // Saved, Info (nothing changed), or the caller's Warning/Failure ends the activity line.
        Result<History.Saving> saved = new History(layout, policy, sink).save(kind, message, session, now);
        if (saved instanceof Result.Err<History.Saving>(Tuple<LampProblem> problems)) return problems;
        History.Saving saving = ((Result.Ok<History.Saving>) saved).value();
        if (saving.made().isPresent())
            sink.accept(new LampEvent.Saved(saving.made().get(), saving.files()));
        else
            sink.accept(new LampEvent.Info("history", saving.latest()
                    .map(latest -> "nothing changed since " + latest.shortId() + " (" + latest.kind().label()
                                 + "), so there was nothing to save")
                    .orElse("nothing to save yet")));
        return saving.skipped().isEmpty() ? Tuple.of(LampProblem.class)
                : Tuple.of(LampProblem.class, ProblemCatalogUtil.filesNotSaved(layout.root(), saving.skipped()));
    }

    private static Result<History> historyWriter(Machine machine, Context context, LampLayout layout) {
        return loadConfig(machine, context, layout.root()).map(config -> new History(layout, config.history(), context.sink(), true));
    }

    /// A broken current config must not prevent restoring a saved, valid config.
    private static History recoveryWriter(Machine machine, Context context, LampLayout layout) {
        Result<LampTomlConfig> loaded = loadConfig(machine, context, layout.root());
        if (loaded instanceof Result.Ok<LampTomlConfig> ok)
            return new History(layout, ok.value().history(), context.sink(), true);
        context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.historyPruningFailed(layout.root(),
                "history pruning is disabled for this recovery because the current configuration is invalid")));
        return new History(layout, new LampTomlConfig.History(0), context.sink(), true);
    }

    // ─── the schedule, and asking the agent ────────────────────────────────────────────────

    /// `oillamp agent <dir> schedule [<action>]`: list the lamp's jobs, or change them.
    ///
    /// Works whether or not a session runs. A running session reads the schedule again when it
    /// changes, so a job added now can run straight away.
    private static LampExitStatus schedule(Machine machine, Context context, CliCommand.Agent.Schedule<?> asked) {
        Result<LampLayout> found = layoutOf(machine, asked.lamp());
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems2)) {
            context.sink().acceptProblems(problems2);
            return exitStatusFor(problems2);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        Result<LampTomlConfig> config = loadConfig(machine, context, layout.root());
        if (config instanceof Result.Err<LampTomlConfig>(Tuple<LampProblem> problems1)) {
            context.sink().acceptProblems(problems1);
            return exitStatusFor(problems1);
        }
        LampTomlConfig.Schedule limits = scheduleInForce(layout, ((Result.Ok<LampTomlConfig>) config).value().schedule());
        ScheduleBook book = new ScheduleBook(layout);
        ZoneId zone = machine.zone();
        Instant now = machine.now();
        Result<LampEvent> done = switch (asked) {
            case CliCommand.Agent.Schedule.List _ -> book.read().map(schedule -> describe(schedule, limits, zone, now));
            case CliCommand.Agent.Schedule.Add add -> book.update(schedule -> schedule.add(
                            new Schedule.Request(add.when(), add.prompt(), add.expires()),
                            LampJobAuthor.USER, now, zone, limits), Schedule.Changed::schedule)
                    .map(added -> new LampEvent.JobAdded(added.job().describe(zone, now)));
            case CliCommand.Agent.Schedule.Remove remove -> book.update(schedule -> schedule.remove(remove.job().value(),
                            LampJobAuthor.USER, layout.root()), Schedule.Changed::schedule)
                    .map(removed -> new LampEvent.JobRemoved(removed.job().describe(zone, now), "removed by you"));
            case CliCommand.Agent.Schedule.Enable enable -> book.update(schedule -> schedule.enable(enable.job().value(),
                            true, now, layout.root()), Schedule.Changed::schedule)
                    .map(changed -> new LampEvent.ScheduleChanged(changed.job().id() + " is switched on"));
            case CliCommand.Agent.Schedule.Disable disable -> book.update(schedule -> schedule.enable(disable.job().value(),
                            false, now, layout.root()), Schedule.Changed::schedule)
                    .map(changed -> new LampEvent.ScheduleChanged(changed.job().id() + " is switched off"));
            case CliCommand.Agent.Schedule.Pause _ -> book.update(schedule -> Result.ok(schedule.paused(true, now)),
                            Function.<Schedule>identity())
                    .map(_ -> new LampEvent.ScheduleChanged(
                            "the schedule is paused: no job runs until `oillamp agent " + layout.root() + " schedule resume`"));
            case CliCommand.Agent.Schedule.Resume _ -> book.update(schedule -> Result.ok(schedule.paused(false, now)),
                            Function.<Schedule>identity())
                    .map(_ -> new LampEvent.ScheduleChanged("the schedule runs again"));
        };
        if (done instanceof Result.Err<LampEvent>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        context.sink().accept(((Result.Ok<LampEvent>) done).value());
        if (!(asked instanceof CliCommand.Agent.Schedule.List)) {
            if (!limits.enabled()) context.sink().acceptProblems(Tuple.of(LampProblem.class,
                    ProblemCatalogUtil.scheduleOff(layout.config())));
            // A running session looks at the schedule every half minute; this makes it look now.
            // Without a session there is nothing to tell, and that is fine.
            if (FilesystemUtil.exists(layout.controlSocket()))
                Control.ask(layout.controlSocket(), layout.root(), Control.Request.of("schedule-changed"), "agent <dir> schedule");
        }
        return LampExitStatus.SUCCESS;
    }

    /// `configured`, switched on when a running session has the schedule on, as it does when it
    /// was started with `--enable-scheduling`.
    private static LampTomlConfig.Schedule scheduleInForce(LampLayout layout, LampTomlConfig.Schedule configured) {
        if (configured.enabled() || !FilesystemUtil.exists(layout.controlSocket()))
            return configured;

        boolean on = Boolean.TRUE.equals(Control.ask(layout.controlSocket(), layout.root(), Control.Request.of("status"), "agent <dir> schedule")
                .map(reply -> reply.values().get("schedule").map("on"::equals).orElse(false))
                .orElseGet(_ -> false));

        return on ? configured.switchedOn() : configured;
    }

    private static LampEvent describe(
            Schedule schedule, LampTomlConfig.Schedule limits, ZoneId zone, Instant now
    ) {
        Tuple<LampJob> jobs = Tuple.of(LampJob.class);
        for (ScheduledJob job : schedule.jobs()) jobs = jobs.add(job.describe(zone, now));
        return new LampEvent.Schedule(limits.enabled(), schedule.paused(), zone.getId(), jobs);
    }

    /// `oillamp agent <dir> conversations [<conversation>]`: the agent's conversations, or one in full.
    ///
    /// Read from pi's files in the agent's home, so it works whether or not a session runs.
    private static LampExitStatus conversations(Machine machine, Context context, Path lampPath, Optional<LampId.Conversation> which) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        Path root = ((Result.Ok<LampLayout>) found).value().root();
        if (which.isEmpty()) {
            context.sink().accept(new LampEvent.Conversations(Tuple.of(dev.cli.LampConversation.class,
                    dev.lamp.Lamp.conversations(root))));
            return LampExitStatus.SUCCESS;
        }
        Optional<dev.cli.LampConversation> conversation = dev.lamp.Lamp.conversation(root, which.get());
        if (conversation.isEmpty()) {
            Tuple<LampProblem> missing = Tuple.of(LampProblem.class, ProblemCatalogUtil.noSuchConversation(which.get().value(), root));
            context.sink().acceptProblems(missing);
            return exitStatusFor(missing);
        }
        context.sink().accept(new LampEvent.ConversationShown(conversation.get()));
        return LampExitStatus.SUCCESS;
    }

    /// `oillamp agent <dir> prompt <message>`: wake the agent with a message, and wait for its answer.
    ///
    /// The session does the work, because it is the one that holds the agent: this sends the
    /// prompt over the control socket and waits. When the agent is busy, the prompt waits its turn.
    ///
    /// The prompt goes into a new conversation, unless `--in` names one; `--after` or
    /// `--instead-of` then name a message in it. Without waiting, the run's id is reported, and the
    /// answer comes on the session's own events.
    private static LampExitStatus prompt(Machine machine, Context context, Path lampPath,
                                         CliCommand.Agent.Prompt.Source.Given given, boolean waitForAnswer) {
        if (given.message().isBlank()) {
            Tuple<LampProblem> refused = Tuple.of(LampProblem.class, ProblemCatalogUtil.usage(
                    "`oillamp agent <dir> prompt` needs a message for the agent", CliCommandParserUtil.usageOf("agent <dir> prompt")));
            context.sink().acceptProblems(refused);
            return LampExitStatus.USAGE;
        }
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        Result<dev.cli.LampPrompt> prompt = promptFor(given, layout.root());
        if (prompt instanceof Result.Err<dev.cli.LampPrompt>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        return send(context, layout, ((Result.Ok<dev.cli.LampPrompt>) prompt).value(), waitForAnswer);
    }

    /// `oillamp agent <dir> prompt --prompt-stdin`: as `oillamp agent <dir> prompt`, for the whole prompt a program built
    /// on oillamp wrote to standard input: where it goes, and what goes with it. The session
    /// checks the rest, such as a head that is out of date, when it takes the prompt.
    private static LampExitStatus promptFromStdin(Machine machine, Context context, Path lampPath, boolean waitForAnswer) {
        dev.cli.LampPrompt prompt;
        try {
            byte[] read = machine.standardInput().readNBytes(LONGEST_PROMPT + 1);
            if (read.length > LONGEST_PROMPT) throw new IllegalArgumentException("the prompt is larger than 32 MiB");
            prompt = dev.cli.LampPrompt.fromJson(new String(read, java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException | IllegalArgumentException unreadable) {
            Tuple<LampProblem> refused = Tuple.of(LampProblem.class, ProblemCatalogUtil.usage(
                    "`oillamp agent <dir> prompt --prompt-stdin` could not read the prompt on standard input: "
                    + ProblemCatalogUtil.reason(unreadable), CliCommandParserUtil.usageOf("agent <dir> prompt")));
            context.sink().acceptProblems(refused);
            return LampExitStatus.USAGE;
        }
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        return send(context, ((Result.Ok<LampLayout>) found).value(), prompt, waitForAnswer);
    }

    /// Gives the session `given`, and reports the run: at once, or once it has ended. A
    /// conversation named by a beginning of its id is named whole first, as the session would.
    private static LampExitStatus send(Context context, LampLayout layout, dev.cli.LampPrompt given, boolean waitForAnswer) {
        Result<PromptCheckUtil.Resolved> named = PromptCheckUtil.resolved(layout, given);
        if (!(named instanceof Result.Ok<PromptCheckUtil.Resolved>(PromptCheckUtil.Resolved resolved, var _))) {
            context.sink().acceptProblems(named.problems());
            return exitStatusFor(named.problems());
        }
        dev.cli.LampPrompt prompt = resolved.prompt();
        Control.Request request = Control.Request.of("prompt").with("prompt_json", prompt.toJson());
        if (!waitForAnswer) {
            Result<Control.Reply> taken = Control.ask(layout.controlSocket(), layout.root(), request.with("no_wait", "true"), "agent <dir> prompt");
            if (taken instanceof Result.Err<Control.Reply>(Tuple<LampProblem> problems)) {
                context.sink().acceptProblems(problems);
                return exitStatusFor(problems);
            }
            var accepted = ((Result.Ok<Control.Reply>) taken).value().values();
            context.sink().accept(new LampEvent.RunAccepted(new LampRun(new dev.cli.LampId.Run(accepted.get("run").orElse("run")),
                    Optional.empty(), prompt.text(), resolved.conversation(), AttachmentUtil.filesFromText(accepted.get("files").orElse(""))),
                    Boolean.parseBoolean(accepted.get("joined").orElse("false"))));
            return LampExitStatus.SUCCESS;
        }
        context.sink().accept(new LampEvent.Info("run", "prompting the agent; its answer comes once it is done, which can take a while"));
        Result<Control.Reply> reply = Control.ask(layout.controlSocket(), layout.root(), request, "agent <dir> prompt", ASK_PATIENCE);
        if (reply instanceof Result.Err<Control.Reply>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        Control.Reply answer = ((Result.Ok<Control.Reply>) reply).value();
        LampRunOutcome outcome = LampRunOutcome.valueOf(answer.values().get("outcome").orElse("FAILED"));
        Optional<LampSave> snapshot = Optional.empty();
        Optional<String> saved = answer.values().get("snapshot");
        if (saved.isPresent() && new History(layout).snapshots() instanceof Result.Ok<Tuple<LampSave>>(Tuple<LampSave> all, var _))
            snapshot = all.stream().filter(s -> s.id().value().equals(saved.get())).findFirst();
        Optional<dev.cli.LampId.Conversation.Full> conversation = answer.values().get("conversation").map(dev.cli.LampId.Conversation.Full::new);
        context.sink().accept(new LampEvent.RunFinished(
                new LampRun(new dev.cli.LampId.Run(answer.values().get("run").orElse("run")), Optional.empty(), prompt.text(),
                        conversation.or(resolved::conversation)),
                outcome, answer.values().get("answer").orElse(""), snapshot,
                Duration.ofSeconds(Long.parseLong(answer.values().get("seconds").orElse("0"))), conversation));
        return outcome == LampRunOutcome.FINISHED ? LampExitStatus.SUCCESS : LampExitStatus.ERROR;
    }

    /// The largest question `oillamp agent <dir> prompt --prompt-stdin` reads, in bytes.
    private static final int LONGEST_PROMPT = 32 * 1024 * 1024 - 64 * 1024;

    /// `oillamp agent <dir> tool-result <call>`: the answer, on standard input, to the call of a client's
    /// tool that the run in progress waits for.
    private static LampExitStatus toolResult(Machine machine, Context context, Path lampPath,
                                             CliCommand.Agent.ToolResult answer) {
        String result;
        try {
            byte[] read = machine.standardInput().readNBytes(LONGEST_PROMPT + 1);
            if (read.length > LONGEST_PROMPT) throw new IOException("the answer is larger than 32 MiB");
            result = new String(read, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            context.sink().acceptProblems(Tuple.of(LampProblem.class, ProblemCatalogUtil.usage(
                    "`oillamp agent <dir> tool-result` could not read the answer on standard input: " + ProblemCatalogUtil.reason(unreadable),
                    CliCommandParserUtil.usageOf("agent <dir> tool-result"))));
            return LampExitStatus.USAGE;
        }
        Control.Request request = Control.Request.of("answer_tool").with("call", answer.call().value())
                .with("result", result).with("failed", String.valueOf(answer.flags().contains(CliCommand.Agent.ToolResult.Flag.FAILED)));
        if (answer.run().isPresent()) request = request.with("run", answer.run().get().value());
        return askTheSession(machine, context, lampPath, "agent <dir> tool-result", request,
                _ -> context.sink().accept(new LampEvent.Ok("run", "answered the tool call " + answer.call().value())));
    }

    /// The prompt `oillamp agent <dir> prompt` sends, with the conversation found by its id or the start of it,
    /// and the message `--after` or `--instead-of` names checked, so that a mistake is reported
    /// here, before anything is saved or started.
    private static Result<dev.cli.LampPrompt> promptFor(CliCommand.Agent.Prompt.Source.Given given, Path lamp) {
        String message = given.message();
        Optional<LampId.Conversation> conversation = switch (given.placement()) {
            case CliCommand.Agent.Prompt.Placement.Fresh _ -> Optional.empty();
            case CliCommand.Agent.Prompt.Placement.In in -> Optional.of(in.conversation());
            case CliCommand.Agent.Prompt.Placement.After after -> Optional.of(after.conversation());
            case CliCommand.Agent.Prompt.Placement.InsteadOf insteadOf -> Optional.of(insteadOf.conversation());
        };
        if (conversation.isEmpty()) return Result.ok(dev.cli.LampPrompt.fresh(message).withWhileWorking(given.whileWorking()));
        Optional<dev.cli.LampConversation> found = dev.lamp.Lamp.conversation(lamp, conversation.get());
        if (found.isEmpty()) return Result.err(ProblemCatalogUtil.noSuchConversation(conversation.get().value(), lamp));
        Result<dev.cli.LampPrompt> placed = switch (given.placement()) {
            case CliCommand.Agent.Prompt.Placement.After after -> headOf(found.get(), after.message(), true, lamp)
                    .map(head -> dev.cli.LampPrompt.forkFrom(head, message));
            case CliCommand.Agent.Prompt.Placement.InsteadOf insteadOf -> headOf(found.get(), insteadOf.message(), false, lamp)
                    .map(head -> dev.cli.LampPrompt.insteadOf(head, message));
            default -> Result.ok(dev.cli.LampPrompt.in(found.get().id(), message));
        };
        return placed.map(prompt -> prompt.withWhileWorking(given.whileWorking()));
    }

    /// Where `entry`, the message `--after` (when `after`) or `--instead-of` names, stands in
    /// `conversation`, checked to be a message of the agent's for `--after`, and one to the agent
    /// for `--instead-of`.
    private static Result<dev.cli.LampConversationHead> headOf(dev.cli.LampConversation conversation, String entry,
                                                              boolean after, Path lamp) {
        Optional<dev.cli.LampConversationHead> head;
        try {
            head = dev.lamp.Lamp.conversationHead(lamp, conversation.id(), new dev.cli.LampId.Message(entry));
        } catch (IllegalArgumentException notAnId) {
            head = Optional.empty();
        }
        if (head.isEmpty()) return Result.err(ProblemCatalogUtil.noSuchConversation(entry, lamp));
        boolean toAgent = conversation.entry(head.get().messageId()).filter(e -> e.message() instanceof dev.cli.LampMessage.ToAgent).isPresent();
        if (after && toAgent)
            return Result.err(ProblemCatalogUtil.usage("--after " + entry + " names a message to the agent; to send something "
                    + "instead of it, give --instead-of " + entry, CliCommandParserUtil.usageOf("agent <dir> prompt")));
        if (!after && !toAgent)
            return Result.err(ProblemCatalogUtil.usage("--instead-of " + entry + " does not name a message to the agent; to "
                    + "continue after it, give --after " + entry, CliCommandParserUtil.usageOf("agent <dir> prompt")));
        return Result.ok(head.get());
    }

    /// `oillamp agent <dir> cancel [<run>]`: stop the run in progress, or one that is waiting.
    private static LampExitStatus cancel(Machine machine, Context context, Path lampPath, Optional<LampId.Run> run) {
        Control.Request request = Control.Request.of("cancel");
        if (run.isPresent()) request = request.with("run", run.get().value());
        return askTheSession(
                machine, context, lampPath, "agent <dir> cancel", request,
                reply -> context.sink().accept(
                    new LampEvent.Ok("run",
                        "cancelled " + reply.values().get("run").orElse("the run")
                        + "; what the agent did until now is saved as the run ends"
                    )
                )
        );
    }

    /// `oillamp agent <dir> model <id> [--model-key-env <name>]`: the running session's agent answers
    /// with `model` from its next run on, and with the key in `keyEnv`, if named, the session sends
    /// that key to the model service from now on.
    private static LampExitStatus model(Machine machine, Context context, Path lampPath, String model,
                                        Optional<String> keyEnv) {
        Control.Request request = Control.Request.of("model").with("model", model);
        if (keyEnv.isPresent()) {
            Optional<String> key = machine.environmentVariable(keyEnv.get()).filter(text -> !text.isBlank());
            if (key.isEmpty()) {
                context.sink().acceptProblems(Tuple.of(LampProblem.class, ProblemCatalogUtil.usage(
                        "--model-key-env " + keyEnv.get() + ": the variable is not set, or empty",
                        CliCommandParserUtil.usageOf("agent <dir> model"))));
                return LampExitStatus.USAGE;
            }
            request = request.with("key", key.get());
        }
        return askTheSession(machine, context, lampPath, "agent <dir> model", request,
                _ -> context.sink().accept(
                        new LampEvent.Ok("run", "the agent answers with " + model + " from its next run on")
                    )
        );
    }

    /// `oillamp agent <dir> instructions --instructions-env <name>`: the running session's agent follows
    /// the instructions in that variable from its next run on, in place of the ones it had.
    private static LampExitStatus instructions(Machine machine, Context context, Path lampPath, String variable) {
        Result<Optional<String>> instructions = instructions(machine, Optional.of(variable), "agent <dir> instructions");
        if (instructions instanceof Result.Err<Optional<String>>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return LampExitStatus.USAGE;
        }
        String text = ((Result.Ok<Optional<String>>) instructions).value().orElseThrow();
        return askTheSession(machine, context, lampPath, "agent <dir> instructions",
                Control.Request.of("instructions").with("text", text),
                _ -> context.sink().accept(
                        new LampEvent.Ok("run", "the agent follows the new instructions from its next run on")
                )
        );
    }

    /// `oillamp config <dir> apply <file>` or `apply-toml <text>`: merges the TOML into the lamp's
    /// `oillamp.toml`, as `oillamp at --apply-config` does, while no session runs, and prints the
    /// settings the lamp then has, as `show-effective` does.
    ///
    /// The merged settings, the user-wide file's included, are checked before anything is written,
    /// and a file that already says what the TOML says is left as it is. Refused while a session
    /// runs, which read the file as it started and would not see the change.
    private static LampExitStatus applyConfig(Machine machine, Context context, Path lampPath, CliCommand.ConfigText given) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        if (!FilesystemUtil.exists(layout.config())) {
            Tuple<LampProblem> none = Tuple.of(LampProblem.class, ProblemCatalogUtil.lampNotWritable(layout.root(),
                    "there is no oillamp.toml here — run `oillamp at " + layout.root() + "` to create one"));
            context.sink().acceptProblems(none);
            return exitStatusFor(none);
        }
        String toml;
        Path origin;
        try {
            switch (given) {
                case CliCommand.ConfigText.Inline(String text) -> {
                    toml = text;
                    origin = Path.of("<oillamp config apply-toml>");
                }
                case CliCommand.ConfigText.StandardInput _ -> {
                    toml = new String(machine.standardInput().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    origin = Path.of("<oillamp config apply ->");
                }
                case CliCommand.ConfigText.Patch _ -> {
                    toml = new String(machine.standardInput().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    origin = Path.of("<oillamp config apply - --patch>");
                }
                case CliCommand.ConfigText.File(Path path) -> {
                    // As `oillamp at --apply-config` finds its file.
                    origin = machine.environmentVariable("PWD").map(Path::of).orElse(Path.of(""))
                            .resolve(path).toAbsolutePath().normalize();
                    toml = Files.readString(origin);
                }
            }
        } catch (IOException e) {
            Tuple<LampProblem> unread = Tuple.of(LampProblem.class,
                    ProblemCatalogUtil.configUnparseable(given instanceof CliCommand.ConfigText.File(Path path)
                            ? path : Path.of("<standard input>"), ProblemCatalogUtil.reason(e)));
            context.sink().acceptProblems(unread);
            return exitStatusFor(unread);
        }
        Optional<LampLock> lock;
        try {
            lock = LampLock.tryAcquire(layout.lockFile());
        } catch (IOException e) {
            context.sink().acceptProblems(Tuple.of(LampProblem.class,
                    ProblemCatalogUtil.lampNotWritable(layout.root(), ProblemCatalogUtil.reason(e))));
            return LampExitStatus.ERROR;
        }
        if (lock.isEmpty()) {
            Tuple<LampProblem> busy = Tuple.of(LampProblem.class, busyProblem(layout));
            context.sink().acceptProblems(busy);
            return exitStatusFor(busy);
        }
        try {
            String file = FilesystemUtil.readString(layout.config()).orElse("");
            Result<String> merged = ConfigLoadingUtil.mergeLampToml(ConfigSource.lamp(layout.config(), file),
                    ConfigSource.overlay(origin, toml), given instanceof CliCommand.ConfigText.Patch);
            Result<LampTomlConfig> after = merged.flatMap(text -> ConfigLoadingUtil.loadAndParseTomlFromDiskAndDefaults(
                    LampDirSetupUtil.configurationFiles(home(machine), layout.config())
                            .retainIf(source -> source.kind() == ConfigSource.Kind.USER_GLOBAL)
                            .add(ConfigSource.lamp(layout.config(), text))));
            if (after instanceof Result.Err<LampTomlConfig>(Tuple<LampProblem> problems)) {
                context.sink().acceptProblems(problems);
                return exitStatusFor(problems);
            }
            String changed = ((Result.Ok<String>) merged).value();
            LampTomlConfig config = ((Result.Ok<LampTomlConfig>) after).value();
            // `serve = "anywhere"` needs the lamp's identity key for its address, so it is made
            // now, as the session would make it, and the answer names the address at once, for a
            // new token's link. A key that cannot be used refuses the change, and stays as it is.
            // A dry run makes nothing, and names the address only of a key that is there.
            Optional<String> identity = Optional.empty();
            if (servesAnywhere(config) && context.dryRun()) identity = AgUiIdentityUtil.existingIdentity(layout);
            else if (servesAnywhere(config)) {
                Result<KeyPair> key = AgUiIdentityUtil.loadOrMake(layout);
                if (key instanceof Result.Err<KeyPair>(Tuple<LampProblem> problems)) {
                    context.sink().acceptProblems(problems);
                    return exitStatusFor(problems);
                }
                identity = Optional.of(AgUiIdentityUtil.identityOf(((Result.Ok<KeyPair>) key).value()));
            }
            if (!changed.equals(file) && !context.dryRun())
                FilesystemUtil.writeFile(layout.config(), changed, PosixMode.PRIVATE_FILE);
            context.sink().acceptProblems(after.warnings());
            context.sink().accept(new LampEvent.Answer(describe(config)));
            if (context.embedded())
                reportSettings(context, config, LampDirSetupUtil.configurationFiles(home(machine), layout.config())
                        .retainIf(source -> source.kind() == ConfigSource.Kind.USER_GLOBAL)
                        .add(ConfigSource.lamp(layout.config(), changed)), identity);
            return LampExitStatus.SUCCESS;
        } catch (IOException e) {
            context.sink().acceptProblems(Tuple.of(LampProblem.class,
                    ProblemCatalogUtil.lampNotWritable(layout.root(), ProblemCatalogUtil.reason(e))));
            return LampExitStatus.ERROR;
        } finally {
            release(lock.get());
        }
    }

    /// `oillamp agent <dir> allow <question>` or `deny <question>`: the person's answer to a question the running
    /// session asked, named by the id its event gave it: a host request, or publishing a port.
    private static LampExitStatus answer(
        final Machine machine,
        final Context context,
        final Path lampPath,
        final boolean yes,
        final LampId.Question question
    ) {
        return askTheSession(
                machine, context, lampPath, yes ? "agent <dir> allow" : "agent <dir> deny",
                Control.Request.of("answer").with("question", question.value()).with("yes", String.valueOf(yes)),
                reply -> context.sink().accept(
                        new LampEvent.Ok(
                                reply.values().get("area").orElse("host access"),
                                "answered " + (yes ? "yes" : "no")
                        )
                )
        );
    }

    /// `oillamp follow <dir>`: report everything a running session reports, as it happens,
    /// until it ends.
    ///
    /// It starts with what a latecomer needs: how to reach the sandbox, the session's state, the
    /// run in progress from its start, and the runs waiting. Following ends nothing: Ctrl-C here
    /// leaves the session running. Embedded, following ends when standard input closes, as the
    /// session itself would for the application that started it.
    private static LampExitStatus follow(Machine machine, Context context, Path lampPath) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems1)) {
            context.sink().acceptProblems(problems1);
            return exitStatusFor(problems1);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        Result<Control.Reply> followed = Control.follow(layout.controlSocket(), layout.root(),
                Control.Request.of("follow"), "follow",
                line -> LampEvent.fromJson(line).ifPresent(context.sink()::accept),
                context.embedded() ? Optional.of(machine.standardInput()) : Optional.empty());
        if (followed instanceof Result.Err<Control.Reply>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        return LampExitStatus.SUCCESS;
    }

    /// `oillamp acp <dir> [--model <id>]`: serve the editor that started this process, until it closes standard
    /// input. An editor may also end the process; what it asked of the agent is stopped then too,
    /// unless it kills the process outright.
    private static LampExitStatus acp(Machine machine, Context context, CliCommand.Acp acp) {
        Result<AcpServerStartUtil.Server> made = AcpServerStartUtil.on(machine, acp, context.version());
        if (made instanceof Result.Err<AcpServerStartUtil.Server>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        AcpServerStartUtil.Server server = ((Result.Ok<AcpServerStartUtil.Server>) made).value();
        Thread close = new Thread(() -> {
            try {
                server.closing().close();
            } catch (Exception failed) {
                context.sink().accept(new LampEvent.Failure(ProblemCatalogUtil.acpNotStarted(ProblemCatalogUtil.reason(failed))));
            }
        }, "oillamp-acp-close");
        Runtime.getRuntime().addShutdownHook(close);
        try {
            server.serving().run();
        } finally {
            stopWatching(close);
        }
        return LampExitStatus.SUCCESS;
    }

    private static void release(LampLock lock) {
        try {
            lock.close();
        } catch (IOException ignored) {
            // The kernel releases it when this process ends, moments from now.
        }
    }

    // ─── reaching the supervisor ───────────────────────────────────────────────────────────

    private static LampExitStatus askTheSession(
            Machine machine, Context context, Path lampPath, String command,
            Control.Request request, Consumer<Control.Reply> onSuccess
    ) {
        Result<Control.Reply> reply = askTheSession(machine, lampPath, command, request);
        if (reply instanceof Result.Err<Control.Reply>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        onSuccess.accept(((Result.Ok<Control.Reply>) reply).value());
        return LampExitStatus.SUCCESS;
    }

    /// `oillamp recordings <dir> [--open <session>] [--prune]`: list, play or prune the lamp's
    /// recordings.
    ///
    /// The recordings belong to the infra user, so this user can read them but not delete them
    /// directly; `--prune` deletes through `podman unshare`.
    ///
    /// Works while a session is running. The file being recorded is listed with its current size
    /// and duration.
    private static LampExitStatus recordings(Machine machine, Context context, Path lampPath, Optional<String> open, boolean prune) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems2)) {
            context.sink().acceptProblems(problems2);
            return exitStatusFor(problems2);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        Tuple<RecordingFile> existing = FilesystemUtil.listRecordings(layout.recordingsDir());

        if (open.isPresent())
            return openRecording(machine, context, existing, open.get(), layout);

        context.sink().accept(new LampEvent.Answer(describeRecordings(existing, layout)));
        if (!prune)
            return LampExitStatus.SUCCESS;

        Result<LampTomlConfig> loaded = loadConfig(machine, context, lampPath);
        if (loaded instanceof Result.Err<LampTomlConfig>(Tuple<LampProblem> problems1)) {
            context.sink().acceptProblems(problems1);
            return exitStatusFor(problems1);
        }
        LampTomlConfig.Recording policy = ((Result.Ok<LampTomlConfig>) loaded).value().recording();
        Tuple<RecordingFile> doomed = RecordingRetentionUtil.select(existing, policy, machine.now());
        if (doomed.isEmpty()) {
            context.sink().accept(
                new LampEvent.Ok(
                    "recordings", "nothing is beyond the configured retention of "
                    + policy.maxAgeDays() + " days / " + policy.maxTotalGb() + " GB"
                )
            );
            return LampExitStatus.SUCCESS;
        }
        Result<Plan> done = StepRunnerUtil.run(machine, context, LampPlanUtil.planPrune(doomed, policy));
        if (done instanceof Result.Err<Plan>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        context.sink().acceptProblems(done.warnings());
        if (context.dryRun()) return LampExitStatus.SUCCESS;
        context.sink().accept(new LampEvent.Ok("recordings", doomed.size() + " recording(s) deleted"));
        return LampExitStatus.SUCCESS;
    }

    private static LampExitStatus openRecording(
            Machine machine, Context context, Tuple<RecordingFile> existing, String session, LampLayout layout
    ) {
        for (RecordingFile file : existing)
            if (file.session().map(id -> id.value().equals(session)).orElse(false)) {
                // Not waited for: with some players xdg-open only returns when the video is closed.
                Machine.Window window = machine.launch(
                        Machine.Command.of("xdg-open", file.path().toString()).labelled("xdg-open"),
                        Machine.Window.Stdio.DETACHED);
                if (window.failure().isPresent()) {
                    context.sink().acceptProblems(Tuple.of(LampProblem.class,
                            ProblemCatalogUtil.recordingNotOpened(file.path(), window.failure().get())));
                    return LampExitStatus.ERROR;
                }
                context.sink().accept(new LampEvent.Ok("recordings", "opened " + file.path()));
                return LampExitStatus.SUCCESS;
            }
        context.sink().acceptProblems(Tuple.of(LampProblem.class,
                ProblemCatalogUtil.noSuchRecording(session, layout.root(), layout.recordingsDir(), existing)));
        return LampExitStatus.USAGE;
    }

    private static String describeRecordings(Tuple<RecordingFile> existing, LampLayout layout) {
        if (existing.isEmpty())
            return "no recordings in " + layout.recordingsDir()
                 + "\nrecording is off unless `recording.enabled = true` is set in oillamp.toml";
        StringBuilder out = new StringBuilder(layout.recordingsDir() + "\n\n");
        long total = 0;
        for (RecordingFile file : existing) {
            total += file.sizeBytes();
            Path name = file.path().getFileName();
            out.append("  ").append(name == null ? file.path().toString() : name.toString())
               .append("  ").append(pad(describeDuration(file), 9))
               .append("  ").append(pad(describeSize(file.sizeBytes()), 8))
               .append("  ").append(file.recordedAt().truncatedTo(ChronoUnit.SECONDS))
               .append('\n');
        }
        return out.append("\n  ").append(existing.size()).append(" recording(s), ")
                  .append(describeSize(total)).append(" in total").toString();
    }

    /// `text` followed by spaces up to `width`, for the columns of `status`, `list` and
    /// `recordings`.
    private static String pad(String text, int width) {
        return text.length() >= width ? text : text + " ".repeat(width - text.length());
    }

    /// "-" for a file whose duration is unknown.
    private static String describeDuration(RecordingFile file) {
        return file.duration()
                .map(gap -> gap.toHours() > 0
                        ? "%dh%02dm".formatted(gap.toHours(), gap.toMinutesPart())
                        : "%dm%02ds".formatted(gap.toMinutes(), gap.toSecondsPart()))
                .orElse("-");
    }

    private static String describeSize(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return "%.1f GB".formatted(bytes / (1024.0 * 1024 * 1024));
        if (bytes >= 1024L * 1024)        return "%.1f MB".formatted(bytes / (1024.0 * 1024));
        return "%d kB".formatted(bytes / 1024);
    }

    private static Result<Control.Reply> askTheSession(
            Machine machine, Path lampPath, String command, Control.Request request
    ) {
        Result<LampLayout> layout = layoutOf(machine, lampPath);
        if (layout instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems))
            return Result.err(problems);

        LampLayout found = ((Result.Ok<LampLayout>) layout).value();
        return Control.ask(found.controlSocket(), found.root(), request, command);
    }

    /// Finds a lamp's paths without creating or changing anything. Used by `view`,
    /// `shell`, `stop`, `status` and `recordings`.
    private static Result<LampLayout> layoutOf(Machine machine, Path lampPath) {
        Path root = LampDirSetupUtil.resolve(machine, lampPath);
        LampState state = LampDirectoryUtil.classify(root, FilesystemUtil.list(root),
                FilesystemUtil.readString(root.resolve(".oillamp").resolve("lamp.json")));
        if (!(state instanceof LampState.Existing existing))
            return Result.err(
                    ProblemCatalogUtil.lampNotWritable(
                        root, "this is not an oillamp lamp — run `oillamp at " + lampPath + "` to make one"
                    )
                );
        return Result.ok(new LampLayout(root, existing.meta().agentId(), HostProbeUtil.runtimeDirectory(machine)));
    }

    /// No supervisor answered. Either nothing is running, or a supervisor was killed without
    /// cleaning up. In that case its container, its control socket and `session.json` are left
    /// behind; this removes them. Without removing the socket, every later `status` would say
    /// "the session did not answer, run `oillamp stop`", and `stop` would say the same.
    ///
    /// A supervisor that answered at all, even to say no, is alive, and nothing is removed.
    private static LampExitStatus cleanUpAfterACrashedSession(Machine machine, Context context, Path lampPath,
                                                          Tuple<LampProblem> why) {
        Result<LampLayout> found = layoutOf(machine, lampPath);
        if (found instanceof Result.Err<LampLayout>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return exitStatusFor(problems);
        }
        LampLayout layout = ((Result.Ok<LampLayout>) found).value();
        if (Relay.answers(layout.controlSocket())) {
            context.sink().acceptProblems(why);
            return exitStatusFor(why);
        }
        ContainerName container = layout.containerName();
        boolean containerLeft = machine.run(Machine.Command
                .of("podman", "container", "exists", container.value())
                .labelled("podman container exists")).succeeded();
        boolean filesLeft = FilesystemUtil.exists(layout.controlSocket())
                || FilesystemUtil.exists(layout.sessionMeta());
        if (!containerLeft && !filesLeft) {
            context.sink().acceptProblems(why);
            return exitStatusFor(why);
        }
        context.sink().accept(new LampEvent.Info("stop",
                "no supervisor is running, but its session left things behind — cleaning up"));
        if (containerLeft) {
            Machine.Outcome removed = machine.run(Machine.Command
                    .of("podman", "rm", "-f", container.value())
                    .withTimeout(Duration.ofSeconds(30)).labelled("podman rm"));
            if (!removed.succeeded()) {
                context.sink().acceptProblems(Tuple.of(LampProblem.class, ProblemCatalogUtil.podmanFailed(
                        "podman rm", removed.exitCode(), removed.errorOutput().strip())));
                return LampExitStatus.ERROR;
            }
        }
        for (Path leftover : Tuple.of(Path.class, layout.controlSocket(), layout.primarySshSocket(),
                                                layout.extraSshSocket(), layout.sessionMeta())) {
            try {
                FilesystemUtil.deleteIfPresent(leftover);
            } catch (IOException e) {
                context.sink().acceptProblems(Tuple.of(LampProblem.class,
                        ProblemCatalogUtil.internal("cleanup", ProblemCatalogUtil.reason(e))));
            }
        }
        context.sink().accept(new LampEvent.Ok("stop", containerLeft
                ? "the sandbox left by the previous session has been removed"
                : "removed what the previous session left behind; its sandbox was already gone"));
        return LampExitStatus.SUCCESS;
    }

    /// `oillamp config <dir> check`: validate the lamp's configuration without changing anything.
    private static LampExitStatus checkConfig(Machine machine, Context context, Path lampPath) {
        HostCheckupOutcome host = performHostCompatibilityCheckup(
                    machine,
                    context.showingOnly(),
                    lampPath, false, Installing.NEVER
                );
        context.sink().acceptProblems(host.result().warnings());
        return checkConfiguration(machine, context, lampPath, true);
    }

    /// `oillamp config <dir> show-effective`: print a summary of the validated configuration,
    /// the global file and the lamp's merged, as `at` would use it.
    private static LampExitStatus showEffectiveConfig(Machine machine, Context context, Path lampPath) {
        Result<LampTomlConfig> loaded = loadConfig(machine, context, lampPath);
        if (loaded instanceof Result.Err<LampTomlConfig>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return LampExitStatus.USAGE;
        }
        LampTomlConfig config = ((Result.Ok<LampTomlConfig>) loaded).value();
        context.sink().acceptProblems(loaded.warnings());
        context.sink().accept(new LampEvent.Answer(describe(config)));
        if (context.embedded()) {
            // Only reads the lamp's identity key: one that is missing stays missing.
            Optional<String> identity = servesAnywhere(config) && layoutOf(machine, lampPath) instanceof Result.Ok<LampLayout> found
                    ? AgUiIdentityUtil.existingIdentity(found.value()) : Optional.empty();
            reportSettings(context, config, LampDirSetupUtil.configurationFiles(home(machine), lampPath.resolve("oillamp.toml")), identity);
        }
        return LampExitStatus.SUCCESS;
    }

    /// The configuration that an application's settings pages read, as the one event, for
    /// `config show-effective` and `config apply` run by an application.
    ///
    /// @param files the files `config` was read from, so that the lamp's own MCP servers can be
    ///              told apart from those of the user-wide file
    /// @param identity [LampConfig.Agui#identity()]
    private static void reportSettings(Context context, LampTomlConfig config, Tuple<ConfigSource> files,
                                       Optional<String> identity) {
        context.sink().accept(new LampEvent.ConfigReported(configOf(config, files, identity)));
    }

    /// Whether `config` has `serve = "anywhere"`, which needs the lamp's identity key.
    private static boolean servesAnywhere(LampTomlConfig config) {
        return config.agui() instanceof LampTomlConfig.AgUi.Serving serving
                && serving.reach() instanceof LampTomlConfig.AgUi.Reach.Anywhere;
    }

    private static LampConfig configOf(LampTomlConfig config, Tuple<ConfigSource> files, Optional<String> identity) {
        LampTomlConfig.HostAccess access = config.hostAccess();
        NetworkPolicy network = config.network();
        return new LampConfig(
                new LampConfig.Model(config.model().service(), config.model().keyEnv()),
                new LampConfig.HostAccess(access.may(), access.guards(), access.readAllowlist(),
                        access.changeAllowlist(), access.checkerInstructions()),
                new LampConfig.Network(decisionOf(network.defaultDecision()), network.logAllowed(), network.consoleDenied(),
                        network.rules().mapTo(LampConfig.Network.Rule.class, rule -> new LampConfig.Network.Rule(
                                rule.label(), decisionOf(rule.action()),
                                rule.hosts().mapTo(String.class, HostPattern::text),
                                rule.ports().mapTo(String.class, PortRange::toString),
                                rule.cidrs().mapTo(String.class, Cidr::toString))),
                        config.forwards().mapTo(LampConfig.Network.Forward.class,
                                forward -> new LampConfig.Network.Forward(forward.name(), forward.port(), forward.target().toString())),
                        mcpServersOf(files, ConfigSource.Kind.LAMP),
                        mcpServersOf(files, ConfigSource.Kind.USER_GLOBAL)),
                new LampConfig.Web(config.web().publish(),
                        config.web().ports().mapTo(LampConfig.Web.ListedPort.class,
                                port -> new LampConfig.Web.ListedPort(port.name(), port.port()))),
                aguiOf(config.agui(), identity),
                config.acp(),
                new LampConfig.History(config.history().maxGrowthGb()),
                new LampConfig.Autosave(config.autosave().startup(), config.autosave().shutdown(),
                        config.autosave().beforeRun(), config.autosave().afterRun(), config.autosave().chatQuietMinutes()),
                new LampConfig.Schedule(config.schedule().enabled(), config.schedule().maxAgentJobs(),
                        config.schedule().minAgentIntervalMinutes(), config.schedule().maxAgentDays(),
                        config.schedule().maxAgentRunsPerDay(), config.schedule().maxRunMinutes(),
                        config.schedule().notesMaxKb(), config.schedule().maxDelayMinutes()));
    }

    /// The MCP servers that the file of `kind` among `files` lists itself.
    private static Tuple<LampConfig.Network.McpServer> mcpServersOf(Tuple<ConfigSource> files, ConfigSource.Kind kind) {
        Tuple<LampConfig.Network.McpServer> servers = Tuple.of(LampConfig.Network.McpServer.class);
        for (ConfigSource file : files.retainIf(source -> source.kind() == kind))
            for (McpServer server : ConfigLoadingUtil.mcpServersIn(file))
                servers = servers.add(new LampConfig.Network.McpServer(server.name(), server.url(),
                        server.bearerTokenEnv(), server.description()));
        return servers;
    }

    private static LampNetworkDecision decisionOf(Decision decision) {
        return switch (decision) {
            case ALLOW -> LampNetworkDecision.ALLOW;
            case DENY -> LampNetworkDecision.DENY;
        };
    }

    /// `[agui]` as the public API has it, for a settings page and for a session's status.
    ///
    /// @param identity the lamp's address with `serve = "anywhere"`: [LampConfig.Agui#identity()];
    ///                 left out with the other values of `serve`
    static LampConfig.Agui aguiOf(LampTomlConfig.AgUi agui, Optional<String> identity) {
        return switch (agui) {
            case LampTomlConfig.AgUi.Off off -> new LampConfig.Agui(LampAguiServing.OFF, off.port(),
                    off.tokens().mapTo(String.class, LampTomlConfig.AgUi.TokenSha256::hex), off.logins(),
                    off.webOrigins().mapTo(String.class, LampTomlConfig.AgUi.WebOrigin::value), off.hosts(), Optional.empty());
            case LampTomlConfig.AgUi.Serving serving -> new LampConfig.Agui(
                    switch (serving.reach()) {
                        case LampTomlConfig.AgUi.Reach.Local _ -> LampAguiServing.LOCAL;
                        case LampTomlConfig.AgUi.Reach.Anywhere _ -> LampAguiServing.ANYWHERE;
                        case LampTomlConfig.AgUi.Reach.Open _ -> LampAguiServing.OPEN;
                    },
                    serving.port(),
                    serving.tokens().mapTo(String.class, LampTomlConfig.AgUi.TokenSha256::hex), serving.logins(),
                    serving.webOrigins().mapTo(String.class, LampTomlConfig.AgUi.WebOrigin::value),
                    serving.reach() instanceof LampTomlConfig.AgUi.Reach.Open open ? open.hosts() : Tuple.of(String.class),
                    serving.reach() instanceof LampTomlConfig.AgUi.Reach.Anywhere ? identity : Optional.empty());
        };
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private static LampExitStatus checkConfiguration(Machine machine, Context context, Path lampPath, boolean quiet) {
        Result<LampTomlConfig> loaded = loadConfig(machine, context, lampPath);
        if (loaded instanceof Result.Err<LampTomlConfig>(Tuple<LampProblem> problems)) {
            context.sink().acceptProblems(problems);
            return LampExitStatus.USAGE;
        }
        context.sink().acceptProblems(loaded.warnings());
        if (!quiet) context.sink().accept(new LampEvent.Ok("lamp", "configuration is valid"));
        else context.sink().accept(new LampEvent.Ok("config", "valid"));
        return LampExitStatus.SUCCESS;
    }

    /// The lamp's configuration merged over the global one, exactly as `at` reads it. A lamp
    /// file with keys of an older oillamp is rewritten in the new ones first,
    /// as `at` does, except in a dry run, which changes nothing.
    private static Result<LampTomlConfig> loadConfig(Machine machine, Context context, Path lampPath) {
        Path lampConfig = lampPath.resolve("oillamp.toml");
        if (!FilesystemUtil.exists(lampConfig))
            return Result.err(ProblemCatalogUtil.lampNotWritable(lampPath,
                    "there is no oillamp.toml here — run `oillamp at " + lampPath + "` to create one"));
        if (!context.dryRun()) LampDirSetupUtil.upgradeLampFile(lampConfig);
        return ConfigLoadingUtil.loadAndParseTomlFromDiskAndDefaults(LampDirSetupUtil.configurationFiles(home(machine), lampConfig));
    }

    private static String describe(LampTomlConfig config) {
        return "display      " + config.display().size() + " scale " + config.display().scale()
                + " gpu " + config.display().gpu().configName()
                + ", " + config.display().windows().configName() + " windows"
                + ", wallpaper " + config.display().wallpaper().configName()
                + " on " + config.display().backgroundShown() + "\n"
             + "at start     " + describeOpenOnStart(config.openOnStart()) + "\n"
             + "viewer       clipboard " + config.viewer().clipboard().configName()
                + ", " + config.viewer().maxFps() + " fps"
                + (config.viewer().viewOnly() ? ", view only" : "") + "\n"
             + "recording    " + (config.recording().enabled()
                    ? config.recording().codec() + " crf " + config.recording().crf()
                      + ", keep " + config.recording().maxAgeDays() + " days / "
                      + config.recording().maxTotalGb() + " GB"
                    : "off") + "\n"
             + "limits       memory " + config.limits().memory()
                + ", cpus " + (config.limits().cpus() == 0 ? "all but one" : config.limits().cpus())
                + ", pids " + config.limits().pids() + "\n"
             + "network      default " + config.network().defaultDecision().configName()
                + ", " + config.network().rules().size() + " rule(s), "
                + config.forwards().size() + " forward(s)\n"
             + "mcp          " + describeMcp(config.mcpServers()) + "\n"
             + "skills       " + describeSkills(config.skills()) + "\n"
             + "web          " + describeWeb(config.web()) + "\n"
             + "agui         " + describeAgUi(config.agui()) + "\n"
             + "acp          " + describeAcp(config.acp()) + "\n"
             + "image        " + config.image().base() + ", " + config.image().jdkPackage()
                + ", node " + config.image().nodeVersion()
                + (config.image().extraAptPackages().isEmpty() ? ""
                   : ", packages " + String.join(" ", config.image().extraAptPackages()))
                + (config.image().extraSetupScript().isBlank() ? "" : ", with a setup script")
             + "\nenvironment  " + describeEnvironment(config.environment())
             + "\nhost access  " + describeHostAccess(config.hostAccess())
             + "\nautosave     " + describeAutosave(config.autosave())
             + "\nhistory      " + describeHistory(config.history());
    }

    /// What a session opens without flags that say otherwise, as `show-effective` prints it.
    private static String describeOpenOnStart(LampTomlConfig.OpenOnStart opening) {
        return "shell " + onOff(opening.shell()) + ", viewer " + onOff(opening.viewer())
               + ", opencode web " + onOff(opening.opencodeWeb());
    }

    /// What the agent's shells get from `[environment]`, as `show-effective` prints it: the
    /// variables' names, not their values.
    private static String describeEnvironment(LampTomlConfig.Environment environment) {
        if (environment.variables().isEmpty() && environment.prependToPath().isEmpty()) return "nothing added";
        Tuple<String> names = Tuple.of(String.class);
        for (var variable : environment.variables()) names = names.add(variable.first());
        return (names.isEmpty() ? "no variables" : "variables " + String.join(" ", names))
               + (environment.prependToPath().isEmpty() ? ""
                  : ", in front of PATH " + String.join(":", environment.prependToPath()));
    }

    /// When oillamp saves the lamp by itself, as `show-effective` prints it.
    private static String describeAutosave(LampTomlConfig.Autosave autosave) {
        return "startup " + onOff(autosave.startup()) + ", shutdown " + onOff(autosave.shutdown())
               + ", before a job's run " + onOff(autosave.beforeRun()) + ", after a job's run " + onOff(autosave.afterRun())
               + (autosave.chatQuietMinutes() == 0 ? ", and around each question too"
                  : ", a chat once quiet for " + autosave.chatQuietMinutes() + " minutes");
    }

    private static String onOff(boolean on) {
        return on ? "on" : "off";
    }

    /// How far the lamp's history may grow, as `show-effective` prints it.
    private static String describeHistory(LampTomlConfig.History history) {
        return history.maxGrowthGb() == 0 ? "max_growth_gb 0: no snapshot is ever deleted"
               : "may grow " + java.math.BigDecimal.valueOf(history.maxGrowthGb()).stripTrailingZeros().toPlainString()
                 + " GB beyond its first snapshot before old snapshots are deleted";
    }

    /// The MCP servers the harnesses get: each name, the address oillamp sends its requests to,
    /// and the variable its token is read from. Never the token itself.
    private static String describeMcp(Tuple<McpServer> servers) {
        if (servers.isEmpty()) return "none";
        return String.join(", ", servers.mapTo(String.class, server -> server.name() + " " + server.url()
                + (server.hasToken() ? " (token from " + server.bearerTokenEnv() + ")" : "")));
    }

    /// The repositories the lamp's skills are pulled from, as `show-effective` prints them.
    private static String describeSkills(Tuple<SkillSource> sources) {
        if (sources.isEmpty()) return "none pulled";
        return String.join("; ", sources.mapTo(String.class, source -> String.join(", ", source.include())
                + " from " + source.pullFrom() + (source.ref().isEmpty() ? "" : " at " + source.ref())));
    }

    /// Which web servers in the sandbox the browser may open: `off`, or the level and the listed
    /// ports.
    private static String describeWeb(LampTomlConfig.Web web) {
        Tuple<String> ports = Tuple.of(String.class);
        for (LampTomlConfig.Web.Port port : web.ports()) ports = ports.add(port.name() + " " + port.port());
        String listed = ports.isEmpty() ? "no ports" : String.join(", ", ports);
        return switch (web.publish()) {
            case OFF -> "off";
            case LISTED -> "listed: " + listed;
            case ANY -> "any: " + listed + ", and every port the agent opens";
            case ASK -> "ask: " + listed + ", and each port the agent opens that you allow";
        };
    }

    /// What a program that connects with `oillamp acp` may do, as `show-effective` prints it.
    private static String describeAcp(LampConfig.Acp acp) {
        if (!acp.clientMayConnect()) return "off";
        return "clients see " + switch (acp.clientMaySeeConversations()) {
                    case BEGUN_OVER_ACP -> "conversations begun over ACP";
                    case ALL -> "all conversations";
               }
               + ", pictures " + onOff(acp.clientMaySendPictures())
               + ", file contents " + onOff(acp.clientMaySendFileContents()) + ", approving host access " + onOff(acp.clientMayApproveHostAccess())
               + ", their MCP servers " + (acp.clientMayProvideMcpServers().isEmpty() ? "off" : String.join(", ", acp.clientMayProvideMcpServers()));
    }

    /// Whether the session serves the agent over AG-UI, and to whom: `off`, or the reach, the port,
    /// how many tokens, and the web origins. Never the hashes.
    private static String describeAgUi(LampTomlConfig.AgUi agui) {
        return switch (agui) {
            case LampTomlConfig.AgUi.Off _ -> "off";
            case LampTomlConfig.AgUi.Serving serving -> {
                String reach = switch (serving.reach()) {
                    case LampTomlConfig.AgUi.Reach.Local _ -> "local";
                    case LampTomlConfig.AgUi.Reach.Anywhere _ -> "anywhere";
                    case LampTomlConfig.AgUi.Reach.Open open ->
                            open.hosts().isEmpty() ? "open" : "open as " + String.join(", ", open.hosts());
                };
                Tuple<String> origins = serving.webOrigins().mapTo(String.class, LampTomlConfig.AgUi.WebOrigin::value);
                int logins = serving.logins().size();
                yield reach + " on port " + serving.port() + ", " + serving.tokens().size()
                        + (serving.tokens().size() == 1 ? " token" : " tokens") + ", "
                        + (logins == 0 ? "" : logins + (logins == 1 ? " login, " : " logins, "))
                        + (origins.isEmpty() ? "no web pages" : "web pages from " + String.join(", ", origins));
            }
        };
    }

    /// What the sandbox may reach on the host, and what it is judged by. The checker instructions
    /// are the user's own text and are printed as written: this is the command they use to check
    /// them.
    private static String describeHostAccess(LampTomlConfig.HostAccess access) {
        if (!access.enabled()) return "off";
        return "may " + access.may().configName() + ", guards " + access.guards().configName()
             + (access.checks() && access.checkerInstructions().isBlank() ? " (no checker instructions!)" : "") + "\n"
             + "               read " + folders(access.readAllowlist())
             + "; read and change " + folders(access.changeAllowlist()) + "\n"
             + (access.checks()
                ? "               checker " + (access.checkerModel().isBlank() ? "the agent's model" : access.checkerModel())
                  + ", judging against:\n"
                  + access.checkerInstructions().lines().map(line -> "                 | " + line)
                          .reduce("", (a, b) -> a + (a.isEmpty() ? "" : "\n") + b)
                : "               no checker: the allowlists are the only guard");
    }

    /// An allowlist as `show-effective` prints it.
    private static String folders(Tuple<String> allowlist) {
        return allowlist.isEmpty() ? "no folder" : String.join(", ", allowlist);
    }

    /// Says who holds the lamp, from the `session.json` the running session wrote. Without one
    /// that can be read, no session can be named: the lamp is held by a session that is starting
    /// or ending, or by another command, for a while.
    private static LampProblem busyProblem(LampLayout layout) {
        return busyProblem(layout.root(), layout.sessionMeta());
    }

    private static LampProblem busyProblem(Path root, Path sessionMeta) {
        Optional<com.fasterxml.jackson.databind.JsonNode> session =
                FilesystemUtil.readString(sessionMeta).flatMap(JsonUtil::parse);
        if (session.isEmpty()) return ProblemCatalogUtil.lockBusyWithoutSession(root, sessionMeta);
        return ProblemCatalogUtil.lockBusy(root,
                session.get().path("supervisorPid").asLong(0),
                Optional.of(JsonUtil.text(session.get(), "startedAt")).filter(when -> !when.isEmpty())
                        .orElse("an earlier time"));
    }

    /// The exit code for a list of problems: 4 for a busy lamp, 2 for configuration errors and for a
    /// snapshot or branch that cannot be the one meant, otherwise 1.
    private static LampExitStatus exitStatusFor(Tuple<LampProblem> problems) {
        for (LampProblem problem : problems) {
            String code = problem.code().value();
            if (code.equals("OIL-LOCK-001") || code.equals("OIL-HISTORY-005")) return LampExitStatus.LAMP_BUSY;
            if (code.equals("OIL-HISTORY-001") || code.equals("OIL-HISTORY-008") || code.equals("OIL-HISTORY-009")
                    || code.equals("OIL-HISTORY-010") || code.equals("OIL-HISTORY-011")) return LampExitStatus.USAGE;
            if (code.startsWith("OIL-CONFIG-")) return LampExitStatus.USAGE;
        }
        for (LampProblem problem : problems)
            if (problem.isError()) return LampExitStatus.ERROR;
        return LampExitStatus.SUCCESS;
    }

    /// The facts and the outcome, so the caller can reuse the facts without probing a third time.
    ///
    /// Nothing in the result has been reported yet, warnings included: the caller reports it,
    /// once, whichever way the phase went.
    record HostCheckupOutcome(HostFacts facts, Result<Plan> result) {
        boolean succeeded() { return result.isOk(); }
    }

    /// Probes the host, fixes what it is allowed to fix, then probes again and verifies.
    /// It is the "host phase": makes sure this machine can run a sandbox. Used by `oillamp at` and, without
    /// changing anything, by `doctor` and `config check`.
    ///
    /// It probes the host, plans the fixes, runs them, and then **probes and plans again**. The
    /// second round is necessary: the first probe may have run before podman was installed, so its
    /// answers about podman meant nothing.
    ///
    /// @param installing whether this run may install what is missing. `doctor` and
    ///                   `config check` pass [Installing#NEVER], which is not the same
    ///                   as a user declining with `--no-install`: it changes what the user is
    ///                   told to do about missing packages.
    static HostCheckupOutcome performHostCompatibilityCheckup(
            Machine machine, Context context,
            Path lampPathHint,
            boolean requiresDisplay,
            Installing installing
    ) {
        return performHostCompatibilityCheckup(machine, context, lampPathHint, requiresDisplay, installing,
                HostProbeUtil.probe(machine, lampPathHint));
    }

    private static HostCheckupOutcome performHostCompatibilityCheckup(Machine machine, Context context, Path lampPathHint,
                                                                      boolean requiresDisplay, Installing installing,
                                                                      HostFacts facts) {
        return performHostCompatibilityCheckup(machine, context, lampPathHint, requiresDisplay, installing, facts, requiresDisplay, true);
    }

    private static HostCheckupOutcome performHostCompatibilityCheckup(Machine machine, Context context, Path lampPathHint,
                                                                      boolean requiresDisplay, Installing installing,
                                                                      HostFacts facts, boolean requiresTerminal, boolean requiresViewerPackage) {
        return StartupPhaseUtil.report(
                machine, context, LampStartupPhase.HOST_CHECKUP,
                () -> checkUpHost(machine, context, lampPathHint, requiresDisplay, installing, facts, requiresTerminal, requiresViewerPackage),
                HostCheckupOutcome::succeeded
        );
    }

    private static HostCheckupOutcome checkUpHost(Machine machine, Context context, Path lampPathHint,
                                                  boolean requiresDisplay, Installing installing,
                                                  HostFacts facts, boolean requiresTerminal, boolean requiresViewerPackage) {
        // A dry run is allowed to plan things it could not currently carry out: the user asked
        // what oillamp *would* do, and "I cannot sudo right now" is not an answer to that.
        HostPlanUtil.Options options = new HostPlanUtil.Options(
                installing, requiresDisplay, requiresTerminal, requiresViewerPackage, false, !context.dryRun());

        Result<Plan> planned = HostPlanUtil.plan(facts, options);
        if (planned instanceof Result.Err<Plan> failure)
            return new HostCheckupOutcome(facts, failure);

        Plan plan = ((Result.Ok<Plan>) planned).value();
        describe(context, facts);

        if (plan.steps().isEmpty())
            return new HostCheckupOutcome(facts, planned);

        // A dry run asks for no password, so it has none to explain.
        if (!context.dryRun())
            PasswordNoticeUtil.noticeFor(plan, facts.rootAccess()).ifPresent(context.sink()::accept);

        Result<Plan> executed = StepRunnerUtil.run(machine, context, plan);
        if (executed instanceof Result.Err<Plan> failure)
            return new HostCheckupOutcome(facts, failure);
        Plan done = ((Result.Ok<Plan>) executed).value();
        if (context.dryRun())
            return new HostCheckupOutcome(facts, Result.ok(done, planned.warnings().addAll(executed.warnings())));

        // Re-probe: the machine is not the one we planned against any more.
        HostFacts after = HostProbeUtil.probe(machine, lampPathHint);
        Result<Plan> verified = HostPlanUtil.plan(after, options.verifying());
        if (verified instanceof Result.Err<Plan>(Tuple<LampProblem> problems))
            return new HostCheckupOutcome(after, Result.err(problems));
        describe(context, after);
        return new HostCheckupOutcome(after, Result.ok(((Result.Ok<Plan>) verified).value(),
                verified.warnings().addAll(executed.warnings())));
    }

    private static void describe(Context context, HostFacts facts) {
        context.sink().accept(new LampEvent.Ok("host", facts.os().prettyName() + ", " + facts.session().describe()));
        facts.podman().ifPresent(podman -> context.sink().accept(new LampEvent.Ok("host",
                "podman " + podman.version()
                        + (podman.rootless() ? ", rootless" : ", NOT rootless")
                        + ", " + podman.ociRuntime())));
    }

    /// Exit code 3 when the host is not ready (missing packages, podman or subordinate ids), otherwise 1.
    static LampExitStatus hostNotReadyExitStatusFor(Tuple<LampProblem> problems) {
        for (LampProblem problem : problems) {
            String code = problem.code().value();
            if (code.startsWith("OIL-PKG-") || code.startsWith("OIL-PODMAN-")
                    || code.equals("OIL-HOST-010"))
                return LampExitStatus.PREREQUISITES_MISSING;
        }
        return LampExitStatus.ERROR;
    }
}
