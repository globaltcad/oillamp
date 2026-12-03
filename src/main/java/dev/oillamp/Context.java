package dev.oillamp;

import java.net.URI;
import java.util.Optional;
import java.util.function.Consumer;

import dev.lamp.LampEvent;
import dev.lamp.LampProblem;
import dev.lamp.LampWallpaper;

import sprouts.Tuple;

/// Three values that one run of oillamp hands to every class doing the work: [CommandExecutionUtil],
/// the phases, [StepRunner], [Supervisor] and [AgentRunner]. They are bundled only so that those classes
/// take one parameter instead of three; they have nothing else in common.
///
/// @param sink    the only way oillamp says anything. It never prints directly: everything it has
///                to say is a [LampEvent] given to this consumer, which [OilLamp#run] builds to
///                record the event for tests, render it on the console (or as JSON lines when
///                embedded) and pass it to listeners. The supervisor extends it with
///                [#alsoTelling] to reach `oillamp follow` as well
/// @param cliOptions the cliOptions from the command line
/// @param version oillamp's version, which `lamp.json` records
record Context(Consumer<LampEvent> sink, CliOptions cliOptions, String version) {

    /// The cliOptions from the command line.
    ///
    /// @param debug       `--debug`; currently has no effect beyond turning on `verbose`
    /// @param dryRun      `--dry-run`: print the complete plan and change nothing
    /// @param autoInstall whether oillamp may install host packages; `--no-install` turns it off
    /// @param init        `--init`: accept a non-empty directory as a new lamp
    /// @param openViewer  false with `--no-viewer`
    /// @param openWindows false with `--no-windows`: neither the shell window nor the viewer
    ///                    opens, so no display is needed; the user attaches with `oillamp shell`
    ///                    and `oillamp view`, or forwards the desktop's socket over ssh
    /// @param embedded    `--embedded`: an application started oillamp and owns the session. No
    ///                    windows open, events go to standard output as JSON lines, and the
    ///                    session ends when standard input closes
    /// @param model       `--model-service`, `--model-key-env` and `--model`: where model requests
    ///                    go, which variable holds the key, in place of the lamp's `[model]`
    ///                    settings, and which model the agent answers with
    /// @param enableScheduling `--enable-scheduling`: `schedule.enabled` is true for this session,
    ///                    whatever oillamp.toml says
    /// @param instructionsEnv `--instructions-env`: the environment variable that holds what the
    ///                    agent is told in addition to pi's own instructions, for this session
    /// @param wallpaper   `--wallpaper`: the wallpaper written into a new lamp's oillamp.toml. A
    ///                    lamp that has its file already keeps the wallpaper the file names
    /// @param background  `--background`: the colour the wallpaper is drawn on, written into a new
    ///                    lamp's oillamp.toml the same way
    public record CliOptions(
            boolean verbose,
            boolean debug,
            boolean dryRun,
            boolean autoInstall,
            boolean init,
            boolean openViewer,
            boolean openWindows,
            boolean embedded,
            ModelOverride model,
            boolean enableScheduling,
            Optional<String> instructionsEnv,
            Optional<HostAccessGrant> hostAccess,
            Optional<LampWallpaper> wallpaper,
            Optional<String> background
    ) {

        /// What an application asked for through the `Lamp` API, in front of the lamp's file: the
        /// name of the variable that holds the checker instructions. The text itself reaches the
        /// engine in its environment, never on its command line, because it is long and it is
        /// nobody else's business.
        public record HostAccessGrant(String checkerInstructionsEnv) {}

        public static CliOptions defaults() {
            return new CliOptions(false, false, false, true, false, true, true, false, ModelOverride.NONE, false,
                               Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
        }

        public CliOptions withInstructionsEnv(Optional<String> instructionsEnv) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withModel(ModelOverride model) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withDryRun(boolean dryRun) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withAutoInstall(boolean autoInstall) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withInit(boolean init) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withVerbose(boolean verbose) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withDebug(boolean debug) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withViewer(boolean openViewer) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withWindows(boolean openWindows) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withEmbedded(boolean embedded) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withHostAccess(Optional<HostAccessGrant> hostAccess) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withWallpaper(Optional<LampWallpaper> wallpaper) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withBackground(Optional<String> background) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }

        public CliOptions withScheduling(boolean enableScheduling) {
            return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, wallpaper, background);
        }
    }

    /// The model settings given on the command line. Each one that is present replaces the
    /// lamp's own, for this session only. The key itself is never on the command line, which
    /// other users of the machine can read: only the name of the variable that holds it.
    ///
    /// @param id the model the agent answers with in every run of this session, as the service
    ///           names it, such as `azure/gpt-6.1-sol`. It applies to new conversations and to old
    ///           ones alike. oillamp.toml has no such setting, because pi keeps its own default
    ///           model in its settings in the agent's home. Without one, pi decides as it always
    ///           does: its default for a new conversation, and the model a conversation was last
    ///           on for an old one
    public record ModelOverride(Optional<URI> service, Optional<String> keyEnv, Optional<String> id) {

        static final ModelOverride NONE = new ModelOverride(Optional.empty(), Optional.empty(), Optional.empty());

        public ModelOverride {
            Optional<String> wrong = id.flatMap(ModelOverride::idProblem);
            if (wrong.isPresent()) throw new IllegalArgumentException("model \"" + id.get() + "\": " + wrong.get());
        }

        /// Why `id` cannot be a model's id, or empty if it can. Services name their models with
        /// letters, digits and punctuation, such as `azure/gpt-6.1-sol` or `llama3.2:3b`, never
        /// with spaces.
        static Optional<String> idProblem(String id) {
            if (id.matches("[\\x21-\\x7E]{1,200}")) return Optional.empty();
            return Optional.of("expected a model as the service names it, such as azure/gpt-6.1-sol, "
                             + "without spaces");
        }

        public LampTomlConfig.Model applyTo(LampTomlConfig.Model configured) {
            return new LampTomlConfig.Model(service.orElse(configured.service()),
                                        keyEnv.orElse(configured.keyEnv()));
        }
    }

    /// The same, with every event also passed to `more`.
    public Context alsoTelling(Consumer<LampEvent> more) {
        return new Context(sink.andThen(more), cliOptions, version);
    }

    /// Each problem as a [LampEvent.Failure] if it is an error, otherwise as a [LampEvent.Warning].
    public void sinkAcceptProblems(Tuple<LampProblem> problems) {
        for (LampProblem problem : problems)
            sink.accept(problem.isError() ? new LampEvent.Failure(problem) : new LampEvent.Warning(problem));
    }
}
