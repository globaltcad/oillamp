package dev.gui.genie;

import java.io.IOException;
import java.io.Serial;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import dev.gui.desktop.Desktop;
import dev.gui.model.Genie;
import dev.gui.model.LampWindow;
import dev.gui.model.Lang;
import dev.gui.model.Settings;
import dev.lamp.Lamp;
import dev.cli.LampEvent;
import dev.lamp.LampFailedException;
import dev.cli.LampPrompt;
import dev.cli.LampId;
import dev.lamp.LampRunHandle;
import dev.lamp.LampClient;
import dev.cli.LampWallpaper;

/// Lights a genie's lamp: starts its sandbox and waits until it runs.
///
/// [LampLighterImpl] does this with oillamp's [dev.lamp.Lamp].
@FunctionalInterface
public interface LampLighter {

    /// Lighting or joining a lamp failed, as [#why] says. Its message says it in English, for the
    /// error log; the window says it in the language Genies speaks.
    final class Failed extends IOException {
        @Serial private static final long serialVersionUID = 1L;

        private final transient Genie.Broke why;

        public Failed(Genie.Broke why) {
            super(why.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)));
            this.why = why;
        }

        public Failed(Genie.Broke why, Throwable cause) {
            super(why.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)), cause);
            this.why = why;
        }

        public Genie.Broke why() { return why; }
    }

    /// Where the tokens the user pasted for the MCP servers of the lamps it lights are kept, which
    /// it hands to each lamp as it lights it. None, unless it says otherwise.
    default McpTokens mcpTokens() { return McpTokens.NONE; }

    /// Starts the lamp in `directory` and returns once its sandbox runs.
    ///
    /// @param name     the genie's name, which it is told in its instructions
    /// @param lang     the language and tone the genie is told to answer in
    /// @param settings the model service and the model the genie answers with
    /// @param key      the model key, which the lamp's engine keeps on the host
    /// @param wallpaper the sandbox desktop's wallpaper, for a lamp lit for the first time; a
    ///                 lamp keeps the one it was made with
    /// @param progress receives what the lamp is doing, in a few words, while it starts
    /// @param events   receives every event of the lamp's session, from any thread, including
    ///                 the progress of the agent's runs
    /// @param starting receives the lamp as soon as it starts, before it runs, so that it can be
    ///                 put out, or left running, while it starts; a lighter that cannot hand it
    ///                 over hands over nothing
    /// @throws IOException when the lamp did not start, as when it was put out while it started;
    ///                     a [Failed] says why
    Lit light(
        final Path directory,
        final String name,
        final Lang lang,
        final Settings settings,
        final String key,
        final LampWallpaper wallpaper,
        final Consumer<Genie.Activity> progress,
        final Consumer<LampEvent> events,
        final Consumer<Starting> starting
    ) throws IOException, InterruptedException;

    /// Starts a lamp someone made elsewhere, with `oillamp at`, as its own configuration has it:
    /// with the settings' model service and key, which the engine keeps to itself, but without
    /// the settings' model and a genie's instructions, which the engine would write into the
    /// agent's home, changing how it answers wherever it is lit next.
    ///
    /// The default lights it as [#light] does, for a lighter that makes no difference. The
    /// wallpaper it gives makes none either: a lamp made elsewhere has its own already.
    default Lit lightAsItIs(
        final Path directory,
        final Settings settings,
        final String key,
        final Consumer<Genie.Activity> progress,
        final Consumer<LampEvent> events,
        final Consumer<Starting> starting
    ) throws IOException, InterruptedException {
        Path name = directory.getFileName();
        return light(directory, name == null ? directory.toString() : name.toString(), new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL), settings, key,
                     LampWallpaper.WAVES_DARK, progress, events, starting);
    }

    /// Sends commands to lamps that are not lit, for what works without their sandbox: their
    /// schedule and their history.
    default LampClient client() {
        return LampClient.local();
    }

    /// Whether the lamp in `directory` is lit already: left running when the app last closed.
    default boolean isLit(Path directory) {
        return LampClient.isRunning(directory);
    }

    /// The directories of the lamps lit on this computer, whoever lit them: Genies, or a person
    /// with `oillamp at`. None, for a lighter that lights no real lamps.
    ///
    /// @throws IOException when it could not be found out; the message says why
    default List<Path> running() throws IOException, InterruptedException {
        return List.of();
    }

    /// Joins the lamp in `directory`, lit already, and returns once its sandbox is reached.
    ///
    /// @param events receives every event of the lamp's session, as for [#light]: first what the
    ///               session is doing now, ending with a [LampEvent.AgentStatus], then the news
    /// @return empty when no lamp is lit there, or it cannot be reached
    default Optional<Lit> join(Path directory, Consumer<LampEvent> events) throws IOException, InterruptedException {
        return Optional.empty();
    }

    /// A lamp that is starting: what can be done with it before its sandbox runs.
    interface Starting {

        /// Stops it starting: its sandbox does not come up, or is removed again. Returns once
        /// that is done. Lighting it then fails, as for a lamp that did not start. A lamp that
        /// came to run just before is put out as one that runs: lighting it may have returned it
        /// already.
        void putOut();

        /// Lets it go on starting, and run on after the app has closed, as [Lit#leaveRunning]
        /// does. Returns at once.
        void leaveRunning();
    }

    /// A lamp whose sandbox runs.
    interface Lit extends AutoCloseable {

        /// Runs a command in the sandbox, as the agent, with the agent's environment.
        Process exec(String... command) throws IOException;

        /// The sandbox's desktop.
        Desktop desktop();

        /// See [Lamp#prompt]: `observer` hears the run's events, and no other run's, from the first.
        LampRunHandle prompt(LampPrompt question, Consumer<LampEvent> observer)
                throws IOException, InterruptedException, LampFailedException;

        /// See [CliCommand.Agent.Cancel].
        void cancel(LampId.Run run) throws IOException, InterruptedException, LampFailedException;

        /// See [CliCommand.Agent.Model]: the genie answers with `model` from its next run on, and
        /// with `key`, if given, its lamp sends that key to the same service from now on.
        void useModel(String model, Optional<String> key) throws IOException, InterruptedException, LampFailedException;

        /// See [CliCommand.Agent.Instructions]: the genie follows `text` from its next run on.
        void useInstructions(String text) throws IOException, InterruptedException, LampFailedException;

        /// See [CliCommand.Agent.Allow]: the user allows or refuses a request the lamp asked them about.
        void decidePermission(LampId.Question question, boolean allowed) throws IOException, InterruptedException, LampFailedException;

        /// Opens `window` onto the sandbox on the user's desktop. See [Lamp#openShell],
        /// [Lamp#openViewer] and [Lamp#openFollower]. A lamp that opens none says so.
        default void open(LampWindow window) throws IOException, InterruptedException, LampFailedException {
            throw new IOException("this lamp opens no windows");
        }

        /// Ends the sandbox, and returns once it is gone.
        @Override void close();

        /// Lets the sandbox run on after the app has closed, until the genie is put to sleep.
        /// [LampLighter#join] finds it again. A lamp that cannot be left running is put out
        /// instead, so no sandbox is left running by mistake.
        default void leaveRunning() { close(); }
    }
}
