package dev.lamp;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import sprouts.Association;
import sprouts.Tuple;

/// A lamp's directory, whether or not a session runs it: what can be done to the lamp at rest,
/// and how to start or join its session. [Lamp#at(Path)] returns one.
///
/// ```
/// LampDirectory north = Lamp.at(Path.of("/home/me/campaigns/north")).onEvent(ui::show);
/// List<LampSave> saves = north.history();      // works whether or not a session runs
/// try (Lamp lamp = north.model("azure/gpt-6.1-sol").start()) { … }
/// ```
///
/// It is immutable: each method that configures it returns a new one and leaves this one as it
/// was. Those methods are of two kinds:
///
/// - [#onEvent] and [#launchedBy] apply to everything this directory does: the session that
///   [#start] or [#join] opens, and every command below.
/// - [#modelService], [#modelKey], [#mcpToken], [#model], [#instructions], [#checkerInstructions],
///   [#enableScheduling], [#wallpaper], [#background], [#applyConfig] and [#applyConfigToml]
///   only say how [#start] starts a session. Nothing is written to the lamp before then, and
///   [#join] ignores them: the session it joins keeps the settings it was started with.
///
/// The other methods act on the lamp itself, such as [#save], [#history], [#restore],
/// [#branches], [#switchTo], [#schedule] and [#remove]. Each one runs a short-lived engine process, waits for it, and
/// passes what it reports to the listeners; each says whether it works while a session runs.
/// The conversation methods read the agent's home directly, and [#prompt] needs a running session.
public final class LampDirectory {

    private static final ObjectMapper JSON = new ObjectMapper();
    // The engine checks for the file under its startup lock.
    private static final String CONFIG_IF_ABSENT_VARIABLE = "OILLAMP_APPLY_CONFIG_TOML_IF_ABSENT";

    private final Path directory;
    private final List<Consumer<LampEvent>> listeners;
    private final LampLauncher launcher;
    private final Optional<URI> modelService;
    private final Optional<String> modelKey;
    private final Optional<String> model;
    private final Optional<String> instructions;
    private final boolean scheduling;
    private final Optional<CheckerInstructions> checkerInstructions;
    private final Optional<LampWallpaper> wallpaper;
    private final Optional<String> background;
    private final Optional<Path> configFile;
    private final Optional<String> configToml;
    /// The tokens from [#mcpToken], by server name.
    private final Association<String, String> mcpTokens;

    /// What the checker judges the agent's host requests against.
    ///
    /// @param text the user's own words: what the agent may not see, change or run. Handed to
    ///             the checker model with every request, and to no one else
    public record CheckerInstructions(String text) {
        public CheckerInstructions {
            if (text == null || text.isBlank())
                throw new IllegalArgumentException("the checker instructions cannot be blank");
            if (text.getBytes(StandardCharsets.UTF_8).length > Lamp.LONGEST_INSTRUCTIONS)
                throw new IllegalArgumentException("the checker instructions cannot be longer than "
                        + Lamp.LONGEST_INSTRUCTIONS / 1024 + " KiB");
        }
    }

    LampDirectory(
            final Path directory,
            final List<Consumer<LampEvent>> listeners,
            final LampLauncher launcher,
            final Optional<URI> modelService,
            final Optional<String> modelKey,
            final Optional<String> model,
            final Optional<String> instructions,
            final boolean scheduling,
            final Optional<CheckerInstructions> checkerInstructions,
            final Optional<LampWallpaper> wallpaper,
            final Optional<String> background,
            final Optional<Path> configFile,
            final Optional<String> configToml,
            final Association<String, String> mcpTokens
    ) {
        this.directory = directory;
        this.listeners = listeners;
        this.launcher = launcher;
        this.modelService = modelService;
        this.modelKey = modelKey;
        this.model = model;
        this.instructions = instructions;
        this.scheduling = scheduling;
        this.checkerInstructions = checkerInstructions;
        this.wallpaper = wallpaper;
        this.background = background;
        this.configFile = configFile;
        this.configToml = configToml;
        this.mcpTokens = mcpTokens;
    }

    /// Receives every event the engine reports, in order, from the moment it starts.
    ///
    /// Called on one thread that reads the engine's output. A listener that takes long holds
    /// up the ones after it, so a Swing application hands the event over to its event thread.
    ///
    /// A listener that throws misses nothing else: the exception goes to the reading thread's
    /// uncaught exception handler, and the other listeners, and the lamp itself, still get
    /// this event and every one after it.
    public LampDirectory onEvent(Consumer<LampEvent> listener) {
        List<Consumer<LampEvent>> more = new ArrayList<>(listeners);
        more.add(listener);
        return new LampDirectory(directory, List.copyOf(more), launcher, modelService, modelKey, model,
                instructions, scheduling, checkerInstructions, wallpaper, background, configFile, configToml, mcpTokens);
    }

    /// Starts the engine with `launcher` instead of the default, which runs `java` from this
    /// JVM with this application's classpath, and runs [Lamp#exec]'s commands with it. For
    /// tests, or for an application that runs the engine some other way.
    public LampDirectory launchedBy(LampLauncher launcher) {
        return new LampDirectory(directory, listeners, launcher, modelService, modelKey, model,
                instructions, scheduling, checkerInstructions, wallpaper, background, configFile, configToml, mcpTokens);
    }

    /// Sends the sandbox's model requests to `service`, in place of the lamp's `model.service`:
    /// `https://api.eu.edenai.run`, say, or a model server on this machine with the path of
    /// its API, such as `http://127.0.0.1:11434/v1` for Ollama. It must be `https`, unless it
    /// is on this machine's loopback; the engine refuses anything else, and the events say why.
    ///
    /// Only Eden AI's models are filtered to those served in the EU. Any other service's
    /// models are all offered, since its model list names no regions.
    public LampDirectory modelService(URI service) {
        return new LampDirectory(directory, listeners, launcher, Optional.of(service), modelKey, model,
                instructions, scheduling, checkerInstructions, wallpaper, background, configFile, configToml, mcpTokens);
    }

    /// Uses `key` for the sandbox's model requests, in place of the one in the variable the
    /// lamp's `model.key_env` names. The sandbox never sees it.
    ///
    /// @throws IllegalArgumentException when `key` is blank, which would only fail later
    public LampDirectory modelKey(String key) {
        if (key.isBlank()) throw new IllegalArgumentException("a model key cannot be blank");
        return new LampDirectory(directory, listeners, launcher, modelService, Optional.of(key.strip()), model,
                instructions, scheduling, checkerInstructions, wallpaper, background, configFile, configToml, mcpTokens);
    }

    /// Sends `token` to the MCP server `server` of the lamp, as `Authorization: Bearer <token>`,
    /// in place of the token in the variable its `bearer_token_env` names, for the session
    /// [#start] starts. For an application that keeps the person's tokens itself, such as in the
    /// desktop's secret store. Each server keeps the last token given for it.
    ///
    /// Like the [model key][#modelKey], the token goes to the engine in its environment, never on
    /// its command line or into a file, and oillamp's MCP relay adds it on the host, so it never
    /// enters the sandbox. A token for a server the lamp does not list is not used, and the
    /// session says so with a [LampEvent.Warning] with the problem `OIL-NET-015`.
    ///
    /// @param server the server's `name`, as `[[network.mcp]]` lists it, such as `my-wiki`
    /// @throws IllegalArgumentException when `server` is not up to 32 lowercase letters, digits
    ///                                  and dashes, which no server's name is, or `token` is blank
    public LampDirectory mcpToken(String server, String token) {
        if (!server.matches("[a-z0-9][a-z0-9-]{0,31}"))
            throw new IllegalArgumentException("not the name of an MCP server: \"" + server + "\"");
        if (token.isBlank()) throw new IllegalArgumentException("a token for an MCP server cannot be blank");
        Association<String, String> more = mcpTokens.put(server, token.strip());
        return new LampDirectory(directory, listeners, launcher, modelService, modelKey, model,
                instructions, scheduling, checkerInstructions, wallpaper, background, configFile, configToml, more);
    }

    /// Lets jobs on the schedule wake the agent in the session [#start] starts, as
    /// `enabled = true` under `[schedule]` in the lamp's oillamp.toml would. The file is not
    /// changed.
    public LampDirectory enableScheduling() {
        return new LampDirectory(directory, listeners, launcher, modelService, modelKey, model,
                instructions, true, checkerInstructions, wallpaper, background, configFile, configToml, mcpTokens);
    }

    /// Has the agent answer every question with `id`, a model as the service names it, such
    /// as `azure/gpt-6.1-sol` from [Lamp#models]. It applies to new conversations and to old
    /// ones alike: a question in a conversation that was on another model is answered by this
    /// one, and the earlier answers keep the model that gave them.
    ///
    /// The engine also writes it as pi's default model into pi's settings in the agent's home,
    /// keeping the rest of them, so that pi starts a new conversation on it by itself.
    ///
    /// Without it, a new conversation gets whatever default model pi's settings name, and an
    /// old one stays on the model it was last on.
    ///
    /// A model the service does not offer fails each run that needs it, and the run's answer
    /// names the model.
    ///
    /// @throws IllegalArgumentException when `id` is empty or has spaces, which no service's
    ///                                  model has
    public LampDirectory model(String id) {
        if (!id.matches(Lamp.MODEL_ID))
            throw new IllegalArgumentException("not a model as a service names it: \"" + id + "\"");
        return new LampDirectory(directory, listeners, launcher, modelService, modelKey, Optional.of(id),
                instructions, scheduling, checkerInstructions, wallpaper, background, configFile, configToml, mcpTokens);
    }

    /// Tells the agent `text` in addition to pi's own instructions, for the whole session:
    /// what it is, how the user reaches it, where it hands over files. pi adds it to its
    /// system prompt, in every conversation, old and new.
    ///
    /// The engine writes it into the agent's home, where pi reads it, once the sandbox is up
    /// and before pi starts; that is `~/.pi/agent/APPEND_SYSTEM.md`, replacing what was
    /// there. Without this, that file stays as it is, with whatever an earlier session, the
    /// agent or a person put there.
    ///
    /// The text goes to the engine in its environment, like the key: it can be long and run
    /// over many lines, which a command line is poor at, and it is nobody else's business.
    ///
    /// @throws IllegalArgumentException when `text` is blank, or longer than 64 KiB, far more
    ///                                  than any useful instructions
    public LampDirectory instructions(String text) {
        Lamp.checkInstructions(text);
        return new LampDirectory(directory, listeners, launcher, modelService, modelKey, model,
                Optional.of(text), scheduling, checkerInstructions, wallpaper, background, configFile, configToml, mcpTokens);
    }

    /// Says, for the session [#start] starts, what the checker judges the agent's requests to the
    /// host against, in place of `checker_instructions` under `[host_access]` in the lamp's file.
    ///
    /// Every request from the sandbox to the host is first judged by a model, in a
    /// conversation of its own that never sees the agent's messages: it sees these instructions,
    /// the request, and what the run was asked to do and did just before. A refusal is final
    /// for that request. The checker judges by your text and nothing else, so it is the text that
    /// matters: say what must not happen.
    ///
    /// Host access must be on in the lamp's `oillamp.toml` already, with `may` other than
    /// `nothing`: an application gives the instructions, it does not open a door the user never
    /// asked for. What the agent may do, the guards and the allowlists stay as the file has them.
    /// A lamp whose `guards` are `allowlists` has no checker, so the instructions are not used.
    ///
    /// The model that judges is the one the agent answers with, from [#model] and later
    /// [Lamp#useModel], unless the lamp's file names a `checker_model` of its own. A lamp with a
    /// checker and neither does not start: there is no model to judge with.
    ///
    /// The instructions go to the engine in its environment, like [LampDirectory#instructions],
    /// so that they are not on a command line any user of the machine can read.
    ///
    /// @throws IllegalArgumentException when the instructions are blank or longer than 64 KiB
    public LampDirectory checkerInstructions(String text) {
        return new LampDirectory(directory, listeners, launcher, modelService, modelKey, model,
                instructions, scheduling, Optional.of(new CheckerInstructions(text)), wallpaper, background,
                configFile, configToml, mcpTokens);
    }

    /// Gives a new lamp `wallpaper`, the picture behind the sandbox desktop's windows, in place
    /// of the default, [LampWallpaper#LAMP].
    ///
    /// It is for a lamp that [#start] makes: the engine writes it into the new `oillamp.toml`
    /// as `display.wallpaper`, and the first session already has it. A lamp that has its file
    /// already keeps the wallpaper the file names, so this cannot quietly undo the user's
    /// edit; a [LampEvent.Info] then says so. If the application supplies an explicit TOML
    /// overlay with [#applyConfig] or [#applyConfigToml], only that overlay is used.
    public LampDirectory wallpaper(LampWallpaper wallpaper) {
        return new LampDirectory(directory, listeners, launcher, modelService, modelKey, model,
                instructions, scheduling, checkerInstructions, Optional.of(wallpaper), background, configFile, configToml, mcpTokens);
    }

    /// Gives a new lamp `colour`, such as `#15121c`, as the background colour its wallpaper is
    /// drawn on, in place of the wallpaper's own, see [LampWallpaper#background()].
    /// [LampWallpaper#WAVES] has no colour of its own and takes this one on, light or dark, so an
    /// application can make the desktop match its own surface.
    ///
    /// Like [#wallpaper], it is for a lamp that [#start] makes: the engine writes it into the new
    /// `oillamp.toml` as `display.background`, and a lamp that has its file keeps the colour the
    /// file names. An explicit TOML overlay takes precedence over this first-start choice.
    ///
    /// @throws IllegalArgumentException when `colour` is not `#` and six hexadecimal digits
    public LampDirectory background(String colour) {
        if (!LampWallpaper.isColour(colour))
            throw new IllegalArgumentException("not a colour such as \"#15121c\": " + colour);
        return new LampDirectory(directory, listeners, launcher, modelService, modelKey, model,
                instructions, scheduling, checkerInstructions, wallpaper, Optional.of(colour), configFile, configToml, mcpTokens);
    }

    /// When [#start] launches the engine, it reads `file` as a TOML overlay, as with
    /// `oillamp at <dir> --apply-config <file>`. The engine validates the merged configuration
    /// and saves the overlay's settings in the lamp's `oillamp.toml`, even if it already exists.
    /// Relative paths are resolved by the engine as on the command line. This method does not
    /// read the file. It replaces any earlier file choice and takes precedence over [#wallpaper]
    /// and [#background].
    ///
    /// @throws IllegalArgumentException when this directory already has an overlay from [#applyConfigToml]
    public LampDirectory applyConfig(Path file) {
        if (configToml.isPresent())
            throw new IllegalArgumentException("choose either applyConfig or applyConfigToml");
        return new LampDirectory(directory, listeners, launcher, modelService, modelKey, model,
                instructions, scheduling, checkerInstructions, wallpaper, background, Optional.of(file), configToml, mcpTokens);
    }

    /// Gives [#start] `toml` to merge into the lamp's `oillamp.toml`, as with
    /// `oillamp at <dir> --apply-config-toml <text>`. The engine validates and saves the settings
    /// as for [#applyConfig]. This method does not parse the text or write any files. It replaces
    /// any earlier inline text and takes precedence over [#wallpaper] and [#background].
    ///
    /// @throws IllegalArgumentException when this directory already has an overlay from [#applyConfig]
    public LampDirectory applyConfigToml(String toml) {
        if (configFile.isPresent())
            throw new IllegalArgumentException("choose either applyConfig or applyConfigToml");
        return new LampDirectory(directory, listeners, launcher, modelService, modelKey, model,
                instructions, scheduling, checkerInstructions, wallpaper, background, configFile, Optional.of(toml), mcpTokens);
    }

    /// Starts the engine, and returns at once. The sandbox is running when
    /// [Lamp#awaitRunning] says so; building its image the first time takes several minutes.
    ///
    /// @throws IOException when the engine's process could not be started at all
    public Lamp start() throws IOException {
        List<String> arguments = new ArrayList<>(List.of("at", directory.toString(), "--embedded"));
        modelService.ifPresent(service -> arguments.addAll(List.of("--model-service", service.toString())));
        modelKey.ifPresent(_ -> arguments.addAll(List.of("--model-key-env", Lamp.MODEL_KEY_VARIABLE)));
        model.ifPresent(id -> arguments.addAll(List.of("--model", id)));
        instructions.ifPresent(_ -> arguments.addAll(List.of("--instructions-env", Lamp.INSTRUCTIONS_VARIABLE)));
        checkerInstructions.ifPresent(_ -> arguments.addAll(List.of("--checker-instructions-env",
                Lamp.CHECKER_INSTRUCTIONS_VARIABLE)));
        if (!mcpTokens.isEmpty()) {
            List<String> serversAndVariables = new ArrayList<>();
            for (var serverAndToken : mcpTokens)
                serversAndVariables.add(serverAndToken.first() + "=" + mcpTokenVariable(serverAndToken.first()));
            arguments.addAll(List.of("--mcp-token-env", String.join(",", serversAndVariables)));
        }
        if (scheduling) arguments.add("--enable-scheduling");
        Map<String, String> environment = new HashMap<>();
        if (configFile.isPresent()) {
            arguments.addAll(List.of("--apply-config", configFile.get().toString()));
        } else if (configToml.isPresent()) {
            arguments.addAll(List.of("--apply-config-toml", configToml.get()));
            // Override an inherited first-start setting: explicit TOML also updates existing files.
            environment.put(CONFIG_IF_ABSENT_VARIABLE, "0");
        } else if (wallpaper.isPresent() || background.isPresent()) {
            String display = "[display]\n"
                    + wallpaper.map(chosen -> "wallpaper = \"" + chosen.configName() + "\"\n").orElse("")
                    + background.map(colour -> "background = \"" + colour + "\"\n").orElse("");
            arguments.addAll(List.of("--apply-config-toml", display));
            environment.put(CONFIG_IF_ABSENT_VARIABLE, "1");
        }
        modelKey.ifPresent(key -> environment.put(Lamp.MODEL_KEY_VARIABLE, key));
        for (var serverAndToken : mcpTokens)
            environment.put(mcpTokenVariable(serverAndToken.first()), serverAndToken.second());
        instructions.ifPresent(text -> environment.put(Lamp.INSTRUCTIONS_VARIABLE, text));
        checkerInstructions.ifPresent(given -> environment.put(Lamp.CHECKER_INSTRUCTIONS_VARIABLE, given.text()));
        Process engine = launcher.launch(List.copyOf(arguments), Map.copyOf(environment));
        Lamp lamp = new Lamp(directory, launcher, engine, listeners, true);
        Thread.ofVirtual().name("lamp-events-" + directory.getFileName()).start(lamp::readEvents);
        return lamp;
    }

    /// The variable in the engine's environment that holds the token for `server`, such as
    /// `OILLAMP_MCP_TOKEN_MY_WIKI` for `my-wiki`.
    private static String mcpTokenVariable(String server) {
        return Lamp.MCP_TOKEN_VARIABLE_PREFIX + server.toUpperCase(java.util.Locale.ROOT).replace('-', '_');
    }

    /// Joins the session already running this lamp, whoever started it: this application
    /// before it was closed and [left it running][Lamp#leaveRunning()], another application,
    /// or a person at a terminal. Returns at once.
    ///
    /// The lamp returned is used as one this application started. Its listeners first hear
    /// what the session is doing now: [LampEvent.SessionOpened], after which
    /// [Lamp#awaitRunning] is true; the session's state; the run in progress, from its
    /// [LampEvent.RunStarted], with what the agent wrote so far; a [LampEvent.RunQueued]
    /// for each run waiting; and last a [LampEvent.AgentStatus], which marks the end of the
    /// catching up. Then they hear every event as it happens. The model settings are
    /// those the session was started with.
    ///
    /// Closing it only stops following; the session goes on. [Lamp#stop()] ends it.
    ///
    /// Where no session runs, [Lamp#awaitRunning] is false, and a [LampEvent.Failure]
    /// with problem `OIL-SESSION-001` says so.
    ///
    /// @throws IOException when the engine's process could not be started at all
    public Lamp join() throws IOException {
        Process follower = launcher.launch(List.of("follow", directory.toString(), "--embedded"), Map.of());
        Lamp lamp = new Lamp(directory, launcher, follower, listeners, false);
        Thread.ofVirtual().name("lamp-events-" + directory.getFileName()).start(lamp::readEvents);
        return lamp;
    }

    /// Whether a session is running this lamp, so that [#join] finds it: it keeps a record
    /// while it runs, and its engine answers on the control socket that record names. The
    /// application must reach that socket where the engine made it, as an application does that
    /// starts the engine on this computer, as its own user.
    ///
    /// A session whose engine was killed, or whose computer lost power, leaves its record
    /// behind, with no one answering. That lamp is not running: [#start] starts it, and clears
    /// away what the old session left. A record that names no socket, or cannot be read, is
    /// taken at its word.
    public boolean isRunning() {
        Path record = directory.resolve(".oillamp").resolve("session.json");
        if (!Files.exists(record)) return false;
        Optional<Path> socket;
        try {
            socket = Optional.ofNullable(JSON.readTree(record.toFile()))
                             .map(session -> session.path("controlSocket"))
                             .filter(JsonNode::isTextual)
                             .map(name -> Path.of(name.asText()));
        } catch (IOException | RuntimeException unreadable) {
            return true;
        }
        return socket.map(LampDirectory::answers).orElse(true);
    }

    /// Whether a server listens on the Unix socket `socket`. A file left where a server listened
    /// once refuses the connection. The session's engine is handed an empty connection, and lets
    /// it go.
    private static boolean answers(Path socket) {
        try (SocketChannel channel = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            return channel.isConnected();
        } catch (IOException | RuntimeException refused) {
            return false;
        }
    }

    /// Deletes this lamp for good: the agent's home with everything the agent made in it,
    /// the lamp's state and its configuration. Files in the directory that oillamp did not
    /// make are left, and so is the directory then.
    ///
    /// Part of a lamp belongs to the sandbox's own users, so neither the application nor
    /// `rm -rf` can delete it; the engine can, as `oillamp remove <dir> --yes`. A lamp whose
    /// sandbox is still running is refused: close it first.
    ///
    /// Blocks until the engine is done. What it reports goes to the listeners.
    ///
    /// @return [LampExitStatus#SUCCESS] once the lamp is gone; otherwise the events said why
    /// @throws IOException when the engine's process could not be started at all
    public LampExitStatus remove() throws IOException, InterruptedException {
        return Lamp.runToEnd(launcher, listeners, "remove", directory.toString(), "--yes").status();
    }

    /// Takes a snapshot of this lamp: the agent's home, its `oillamp.toml` and its schedule, as
    /// they are now. [#restore] brings the lamp back to it later. Works whether or not the lamp's
    /// sandbox is running; see [Lamp#save(LampLauncher, List, Path, String)] for one this application holds.
    ///
    /// Blocks until the engine is done. What it reports goes to the listeners.
    ///
    /// @param message what to remember the snapshot by; may be empty
    /// @return the snapshot, or empty when nothing changed since the last one
    /// @throws LampFailedException when the lamp could not be saved; the problem says why
    /// @throws IOException when the engine's process could not be started at all
    public Optional<LampSave> save(String message) throws IOException, InterruptedException, LampFailedException {
        return Lamp.save(launcher, listeners, directory, message);
    }

    /// Every snapshot on the branch this lamp is on, newest first. Works whether or not a session
    /// runs.
    ///
    /// @throws LampFailedException when the lamp's history could not be read; the problem says why
    /// @throws IOException when the engine's process could not be started at all
    public List<LampSave> history() throws IOException, InterruptedException, LampFailedException {
        return List.copyOf(Lamp.answer(Lamp.runToEnd(launcher, listeners, "history", directory.toString()),
                LampEvent.History.class).snapshots().toList());
    }

    /// Every snapshot on every branch of this lamp, newest first, each once, with the branches it
    /// is on, as `oillamp history <dir> list --all` lists them. Works whether or not a session runs.
    ///
    /// @throws LampFailedException when the lamp's history could not be read; the problem says why
    /// @throws IOException when the engine's process could not be started at all
    public List<LampSaveOnBranches> historyOfAllBranches() throws IOException, InterruptedException, LampFailedException {
        return List.copyOf(Lamp.answer(Lamp.runToEnd(launcher, listeners, "history", directory.toString(), "list", "--all"),
                LampEvent.HistoryOfAllBranches.class).snapshots().toList());
    }

    /// Previews retention using `[history].max_growth_gb`, how far the history may grow beyond its
    /// first snapshot, as [#historyMaxGrowthGb()] reads it. Empty when nothing would be pruned. The sandbox must be stopped.
    public Optional<LampEvent.HistoryPrunePlanned> wouldPruneHistory()
            throws IOException, InterruptedException, LampFailedException {
        Lamp.Ran ran = Lamp.runToEnd(launcher, listeners, "history", directory.toString(), "prune");
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.HistoryPrunePlanned planned) return Optional.of(planned);
        ran.orThrow();
        return Optional.empty();
    }

    /// Applies history retention now. Each new snapshot also applies it automatically. Empty
    /// when nothing was pruned. The sandbox must be stopped; each branch's newest state survives.
    public Optional<LampEvent.HistoryPruned> pruneHistory()
            throws IOException, InterruptedException, LampFailedException {
        Lamp.Ran ran = Lamp.runToEnd(launcher, listeners, "history", directory.toString(), "prune", "--yes");
        ran.orThrow();
        for (LampEvent event : ran.events())
            if (event instanceof LampEvent.HistoryPruned pruned) return Optional.of(pruned);
        return Optional.empty();
    }

    /// Brings this lamp back to `snapshot`: the agent's home, `oillamp.toml` and the schedule
    /// become what they were when it was saved; a snapshot from before oillamp saved the schedule
    /// leaves the schedule as it is. The snapshot must be on the branch the lamp is on; to go to
    /// another branch's snapshot, start a branch at it with [#branch(String, LampId.Save)] and switch to
    /// that with [#switchTo]. The lamp is saved first, so a restore can be undone by restoring
    /// that save. A lamp whose sandbox is running is refused: close it first.
    ///
    /// @param snapshot a snapshot's [id][LampSave#id()]
    /// @return the snapshot that records the restore, or the one restored when the lamp
    ///         already was in that state
    /// @throws LampFailedException when there is no such snapshot, it is on another branch
    ///                     (`OIL-HISTORY-008`), the sandbox is running, or the restore did not
    ///                     finish; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public LampSave restore(LampId.Save snapshot) throws IOException, InterruptedException, LampFailedException {
        return Lamp.answer(Lamp.runToEnd(launcher, listeners, "history", directory.toString(), "restore", snapshot.value()),
                LampEvent.Restored.class).result();
    }

    /// Every branch of this lamp's history, in alphabetical order: alternative states of the lamp,
    /// each a line of snapshots with its own agent home, `oillamp.toml` and schedule. One of them
    /// is [current][LampBranch#current()]. Works whether or not a session runs.
    ///
    /// @throws LampFailedException when the lamp's history could not be read; the problem says why
    /// @throws IOException when the engine's process could not be started at all
    public List<LampBranch> branches() throws IOException, InterruptedException, LampFailedException {
        return Lamp.branches(launcher, listeners, directory);
    }

    /// Starts the branch `name` at the newest snapshot of the branch this lamp is on. The lamp stays
    /// on its branch; [#switchTo] goes to the new one. Works whether or not a session runs.
    ///
    /// @param name lowercase letters, digits, `-`, `_` and `.`, beginning with a letter or a digit,
    ///             at most 64 characters
    /// @throws LampFailedException when the name cannot be a branch's, a branch has it already
    ///                     (`OIL-HISTORY-010`), or the lamp was never saved; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public LampBranch branch(String name) throws IOException, InterruptedException, LampFailedException {
        return Lamp.branch(launcher, listeners, directory, name);
    }

    /// Starts the branch `name` at `snapshot`, which may be on any branch: the way to start a new
    /// state of the lamp from another state's past. The lamp stays on its branch.
    ///
    /// @param snapshot a snapshot's [id][LampSave#id()]
    /// @throws LampFailedException when the name cannot be a branch's, a branch has it already, or
    ///                     there is no such snapshot; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public LampBranch branch(String name, LampId.Save snapshot) throws IOException, InterruptedException, LampFailedException {
        return Lamp.branch(launcher, listeners, directory, name, snapshot.value());
    }

    /// Switches this lamp to the branch `name`: what changed since the newest snapshot of the
    /// branch it is on is saved there first, then the agent's home, `oillamp.toml` and the schedule
    /// become as `name`'s newest snapshot holds them, and every save goes to `name` from now on.
    /// Switching to the branch the lamp is on changes nothing. A lamp whose sandbox is running is
    /// refused: close it first.
    ///
    /// @return the branch the lamp is on now
    /// @throws LampFailedException when there is no such branch (`OIL-HISTORY-009`), the sandbox
    ///                     is running (`OIL-HISTORY-005`), or the switch did not finish; the
    ///                     problem says which
    /// @throws IOException when the engine's process could not be started at all
    public LampBranch switchTo(String name) throws IOException, InterruptedException, LampFailedException {
        return Lamp.answer(Lamp.runToEnd(launcher, listeners, "history", directory.toString(), "switch", name),
                LampEvent.Switched.class).to();
    }

    /// What [#deleteBranch] would do, without doing it: how many snapshots are on the branch `name`
    /// and on no other, so that an application can ask its user first.
    ///
    /// @throws LampFailedException when there is no such branch, or it is the one the lamp is on
    ///                     (`OIL-HISTORY-011`); the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public LampEvent.BranchDeletePlanned wouldDeleteBranch(String name)
            throws IOException, InterruptedException, LampFailedException {
        return Lamp.planned(Lamp.runToEnd(launcher, listeners, "history", directory.toString(), "branch", "--delete", name),
                LampEvent.BranchDeletePlanned.class);
    }

    /// Deletes the branch `name`, which must not be the one the lamp is on, as
    /// `oillamp history <dir> branch --delete <name> --yes` does. Only the branch goes: its
    /// snapshots stay in the history's files, and those on no other branch are on none from now on.
    /// Works whether or not a session runs.
    ///
    /// @throws LampFailedException when there is no such branch, or it is the one the lamp is on;
    ///                     the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public LampEvent.BranchDeleted deleteBranch(String name) throws IOException, InterruptedException, LampFailedException {
        return Lamp.answer(Lamp.runToEnd(launcher, listeners, "history", directory.toString(), "branch", "--delete", name, "--yes"),
                LampEvent.BranchDeleted.class);
    }

    /// What [#reset] would throw away, without doing it: how many snapshots would leave the branch,
    /// and whether the lamp has changes no snapshot holds, so that an application can ask its user
    /// first. A lamp whose sandbox is running is refused.
    ///
    /// @throws LampFailedException when there is no such snapshot, it is on another branch, or the
    ///                     sandbox is running; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public LampEvent.ResetPlanned wouldReset(LampId.Save snapshot) throws IOException, InterruptedException, LampFailedException {
        return Lamp.planned(Lamp.runToEnd(launcher, listeners, "history", directory.toString(), "reset", snapshot.value()),
                LampEvent.ResetPlanned.class);
    }

    /// Brings this lamp and the branch it is on back to `snapshot`, which must be on that branch, as
    /// `oillamp history <dir> reset <snapshot> --yes` and `git reset --hard` do: the snapshots
    /// after it are no longer on the branch, and changes not yet saved are thrown away. Nothing is
    /// saved first, so this cannot be undone with [#restore]; the snapshots that left the branch
    /// stay on any other branch they are on. A lamp whose sandbox is running is refused.
    ///
    /// @throws LampFailedException when there is no such snapshot, it is on another branch, the
    ///                     sandbox is running, or the reset did not finish; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public LampEvent.ResetDone reset(LampId.Save snapshot) throws IOException, InterruptedException, LampFailedException {
        return Lamp.answer(Lamp.runToEnd(launcher, listeners, "history", directory.toString(), "reset", snapshot.value(), "--yes"),
                LampEvent.ResetDone.class);
    }

    /// Reads what a person decides on in the `[host_access]` table of this lamp's
    /// `oillamp.toml`: `may`, `guards`, `read_allowlist`, `change_allowlist` and
    /// `checker_instructions`, merged over `~/.config/oillamp/config.toml` as a session reads
    /// them.
    ///
    /// Runs `oillamp config <dir> show-effective` as a short-lived engine process. It only reads
    /// the settings, so it works whether or not a session is running. A file written before these
    /// keys existed is first rewritten in them, as every engine command that reads it does.
    ///
    /// @throws LampFailedException when the directory is not a lamp, or its configuration is not
    ///                     valid; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.HostAccess hostAccess() throws IOException, InterruptedException, LampFailedException {
        return Lamp.hostAccessOf(settings());
    }

    /// Sets the five values of [Lamp.HostAccess] in the `[host_access]` table of this lamp's
    /// `oillamp.toml`: `may`, `guards`, `read_allowlist`, `change_allowlist` and
    /// `checker_instructions`. Returns them as the file now has them.
    ///
    /// Runs `oillamp config <dir> apply -` as a short-lived engine process, with these keys as TOML
    /// on its standard input, so that nothing of them appears in the process list. The engine
    /// merges them into the file as `oillamp at --apply-config` does, keeping the comments, and
    /// writes the file only when the result is a valid configuration. `checker_model` and `max_read_bytes`
    /// stay as they are.
    ///
    /// Refused with [LampExitStatus#LAMP_BUSY] while a session runs this lamp, because a session
    /// reads the file only when it starts.
    ///
    /// @param wanted the values to write. The instructions may be empty only when `may` is
    ///               [LampHostAccess#NOTHING] or `guards` is [LampHostAccessGuards#ALLOWLISTS]
    /// @return the values as the file now has them
    /// @throws LampFailedException when the sandbox is running, or the settings are not valid, such
    ///                     as a checker with no instructions; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.HostAccess hostAccess(Lamp.HostAccess wanted)
            throws IOException, InterruptedException, LampFailedException {
        return Lamp.hostAccessOf(applied("[host_access]\n"
                + "may = " + InternalLampUtil.tomlText(wanted.may().configName()) + "\n"
                + "guards = " + InternalLampUtil.tomlText(wanted.guards().configName()) + "\n"
                + "read_allowlist = " + InternalLampUtil.tomlList(wanted.readAllowlist()) + "\n"
                + "change_allowlist = " + InternalLampUtil.tomlList(wanted.changeAllowlist()) + "\n"
                + "checker_instructions = " + InternalLampUtil.tomlText(wanted.checkerInstructions()) + "\n"));
    }

    /// Reads which web servers inside this lamp's sandbox the host's browser may open: `publish`
    /// and `ports` in the `[web]` table of its `oillamp.toml`, merged over
    /// `~/.config/oillamp/config.toml` as a session reads them. With `[web]` in neither file,
    /// that is [LampWebPublishing#LISTED] and one listed port, `opencode` on 4096.
    ///
    /// Runs `oillamp config <dir> show-effective` as a short-lived engine process. It only reads
    /// the settings, so it works whether or not a session is running. What a running session published, the ports
    /// the agent opened among them, is in [LampSessionStatus#webPorts()] instead.
    ///
    /// @throws LampFailedException when the directory is not a lamp, or its configuration is not
    ///                     valid; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.Web web() throws IOException, InterruptedException, LampFailedException {
        return Lamp.webOf(settings());
    }

    /// Sets which web servers inside this lamp's sandbox the host's browser may open: `publish`
    /// and `ports` in the `[web]` table of its `oillamp.toml`. Returns them as the file now has
    /// them.
    ///
    /// Runs `oillamp config <dir> apply -` as a short-lived engine process, with these keys as TOML
    /// on its standard input, so that nothing of them appears in the process list. The engine
    /// merges them into the file as `oillamp at --apply-config` does, keeping the comments, and
    /// writes the file only when the result is a valid configuration.
    ///
    /// Refused with [LampExitStatus#LAMP_BUSY] while a session runs this lamp, because a session
    /// reads the file only when it starts.
    ///
    /// @param wanted the values to write; see [Lamp.Web.ListedPort] for the ports the engine refuses
    /// @return the values as the file now has them
    /// @throws LampFailedException when the sandbox is running, or a listed port is refused; the
    ///                     problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.Web web(Lamp.Web wanted) throws IOException, InterruptedException, LampFailedException {
        return Lamp.webOf(applied("[web]\n"
                + "publish = " + InternalLampUtil.tomlText(wanted.publish().configName()) + "\n"
                + "ports = { " + String.join(", ", wanted.ports().mapTo(String.class,
                        port -> InternalLampUtil.tomlText(port.name()) + " = " + port.sandboxPort())) + " }\n"));
    }

    /// Reads where this lamp's sandbox may connect to: `default`, `log_allowed`,
    /// `console_denied`, the rules and the forwards in the `[network]` table of its
    /// `oillamp.toml`, merged over `~/.config/oillamp/config.toml` as a session reads them. With
    /// no rules in either file, the rules are oillamp's shipped ones.
    ///
    /// Runs `oillamp config <dir> show-effective` as a short-lived engine process. It only reads
    /// the settings, so it works whether or not a session is running.
    ///
    /// @throws LampFailedException when the directory is not a lamp, or its configuration is not
    ///                     valid; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.Network network() throws IOException, InterruptedException, LampFailedException {
        return Lamp.networkOf(settings());
    }

    /// Sets where this lamp's sandbox may connect to: `default`, `log_allowed`, `console_denied`,
    /// the rules and the forwards in the `[network]` table of its `oillamp.toml`. The two lists
    /// are written whole, so the file then has exactly the rules and forwards `wanted` holds, in
    /// its order. The MCP servers stay as they are. Returns the values as the file now has them.
    ///
    /// Runs `oillamp config <dir> apply -` as a short-lived engine process, with these keys as TOML
    /// on its standard input. The engine merges them into the file as `oillamp at --apply-config`
    /// does, keeping the comments, and writes the file only when the result is a valid
    /// configuration.
    ///
    /// Refused with [LampExitStatus#LAMP_BUSY] while a session runs this lamp, because a session
    /// reads the file only when it starts.
    ///
    /// @param wanted the values to write; see [Lamp.Network.Rule] and [Lamp.Network.Forward] for
    ///               what the engine refuses
    /// @return the values as the file now has them
    /// @throws LampFailedException when the sandbox is running, or a rule or forward is refused; the
    ///                     problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.Network network(Lamp.Network wanted) throws IOException, InterruptedException, LampFailedException {
        StringBuilder toml = new StringBuilder("[network]\n")
                .append("default = ").append(InternalLampUtil.tomlText(wanted.byDefault().configName())).append('\n')
                .append("log_allowed = ").append(wanted.logAllowed()).append('\n')
                .append("console_denied = ").append(wanted.consoleDenied()).append('\n')
                .append("rules = [\n");
        for (Lamp.Network.Rule rule : wanted.rules()) {
            toml.append("  { label = ").append(InternalLampUtil.tomlText(rule.label()))
                .append(", action = ").append(InternalLampUtil.tomlText(rule.action().configName()));
            if (!rule.hosts().isEmpty()) toml.append(", hosts = ").append(InternalLampUtil.tomlList(rule.hosts()));
            if (!rule.ports().isEmpty())
                toml.append(", ports = [").append(String.join(", ", rule.ports().mapTo(String.class,
                        // A port is a number in the file, as people write it; a range is text.
                        port -> port.matches("[1-9][0-9]{0,4}") ? port : InternalLampUtil.tomlText(port)))).append(']');
            if (!rule.cidrs().isEmpty()) toml.append(", cidrs = ").append(InternalLampUtil.tomlList(rule.cidrs()));
            toml.append(" },\n");
        }
        toml.append("]\nforwards = [\n");
        for (Lamp.Network.Forward forward : wanted.forwards())
            toml.append("  { name = ").append(InternalLampUtil.tomlText(forward.name()))
                .append(", port = ").append(forward.port())
                .append(", target = ").append(InternalLampUtil.tomlText(forward.target())).append(" },\n");
        toml.append("]\n");
        return Lamp.networkOf(applied(toml.toString()));
    }

    /// Reads the MCP servers this lamp's harnesses get: those `[[network.mcp]]` lists in its
    /// `oillamp.toml`, and apart from them those it lists in `~/.config/oillamp/config.toml`.
    ///
    /// Runs `oillamp config <dir> show-effective` as a short-lived engine process. It only reads
    /// the settings, so it works whether or not a session is running.
    ///
    /// @throws LampFailedException when the directory is not a lamp, or its configuration is not
    ///                     valid; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.McpServers mcpServers() throws IOException, InterruptedException, LampFailedException {
        return Lamp.mcpServersOf(settings());
    }

    /// Sets the MCP servers of this lamp's own `oillamp.toml` to exactly `own`, in its order: a
    /// server it leaves out is removed from the file, and with none, the file lists none. The
    /// servers of `~/.config/oillamp/config.toml` stay as they are, and the lamp still gets them.
    /// Returns the servers as the files now have them.
    ///
    /// Runs `oillamp config <dir> apply - --replace network.mcp` as a short-lived engine process,
    /// with the servers as TOML on its standard input. Applied TOML merges MCP servers by name, so
    /// it could add or change a server but never remove one; `--replace network.mcp` has the
    /// TOML's list replace the file's as a whole instead. The engine keeps the file's comments,
    /// and writes the file only when the result is a valid configuration.
    ///
    /// Refused with [LampExitStatus#LAMP_BUSY] while a session runs this lamp, because a session
    /// reads the file only when it starts.
    ///
    /// @param own the lamp's own servers; see [Lamp.McpServer] for what the engine refuses
    /// @return the servers as the files now have them
    /// @throws LampFailedException when the sandbox is running, or a server is refused; the
    ///                     problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.McpServers mcpServers(Tuple<Lamp.McpServer> own) throws IOException, InterruptedException, LampFailedException {
        StringBuilder toml = new StringBuilder();
        if (!own.isEmpty()) {
            toml.append("[network]\nmcp = [\n");
            for (Lamp.McpServer server : own) {
                toml.append("  { name = ").append(InternalLampUtil.tomlText(server.name()))
                    .append(", url = ").append(InternalLampUtil.tomlText(server.url().toString()));
                if (!server.bearerTokenEnv().isEmpty())
                    toml.append(", bearer_token_env = ").append(InternalLampUtil.tomlText(server.bearerTokenEnv()));
                if (!server.description().isEmpty())
                    toml.append(", description = ").append(InternalLampUtil.tomlText(server.description()));
                toml.append(" },\n");
            }
            toml.append("]\n");
        }
        return Lamp.mcpServersOf(InternalLampUtil.runToEnd(launcher, listeners, Map.of(), Optional.of(toml.toString()),
                "config", directory.toString(), "apply", "-", "--replace", "network.mcp"));
    }

    /// Reads whether this lamp's session serves its agent over AG-UI, and to whom: `serve`,
    /// `port`, `tokens_as_sha256`, `allowed_web_origins` and `hosts` in the `[agui]` table of its
    /// `oillamp.toml`, merged over `~/.config/oillamp/config.toml` as a session reads them. With
    /// `[agui]` in neither file, that is [LampAguiServing#OFF] on port 7700, with no tokens.
    ///
    /// Runs `oillamp config <dir> show-effective` as a short-lived engine process. It only reads
    /// the settings, so it works whether or not a session is running.
    ///
    /// @throws LampFailedException when the directory is not a lamp, or its configuration is not
    ///                     valid; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.Agui agui() throws IOException, InterruptedException, LampFailedException {
        return Lamp.aguiOf(settings());
    }

    /// Sets whether this lamp's session serves its agent over AG-UI, and to whom: all five values
    /// in the `[agui]` table of its `oillamp.toml`. Returns them as the file now has them.
    ///
    /// Runs `oillamp config <dir> apply -` as a short-lived engine process, with these keys as TOML
    /// on its standard input. The engine merges them into the file as `oillamp at --apply-config`
    /// does, keeping the comments, and writes the file only when the result is a valid
    /// configuration.
    ///
    /// Refused with [LampExitStatus#LAMP_BUSY] while a session runs this lamp, because a session
    /// reads the file only when it starts.
    ///
    /// @param wanted the values to write; see [Lamp.Agui] for what the engine refuses
    /// @return the values as the file now has them
    /// @throws LampFailedException when the sandbox is running, or a value is refused; the problem
    ///                     says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.Agui agui(Lamp.Agui wanted) throws IOException, InterruptedException, LampFailedException {
        return Lamp.aguiOf(applied("[agui]\n"
                + "serve = " + InternalLampUtil.tomlText(wanted.serve().configName()) + "\n"
                + "port = " + wanted.port() + "\n"
                + "tokens_as_sha256 = " + InternalLampUtil.tomlList(wanted.tokensAsSha256()) + "\n"
                + "allowed_web_origins = " + InternalLampUtil.tomlList(wanted.allowedWebOrigins()) + "\n"
                + "hosts = " + InternalLampUtil.tomlList(wanted.hosts()) + "\n"));
    }

    /// Reads when oillamp saves this lamp by itself: the values in the `[autosave]` table of
    /// its `oillamp.toml`, merged over `~/.config/oillamp/config.toml` as a session reads them.
    ///
    /// Runs `oillamp config <dir> show-effective` as a short-lived engine process. It only reads
    /// the settings, so it works whether or not a session is running.
    ///
    /// @throws LampFailedException when the directory is not a lamp, or its configuration is not
    ///                     valid; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.Autosave autosave() throws IOException, InterruptedException, LampFailedException {
        return Lamp.autosaveOf(settings());
    }

    /// Sets when oillamp saves this lamp by itself: all five values in the `[autosave]` table
    /// of its `oillamp.toml`. Returns them as the file now has them.
    ///
    /// Runs `oillamp config <dir> apply -` as a short-lived engine process, with these keys as TOML
    /// on its standard input, so that nothing of them appears in the process list. The engine
    /// merges them into the file as `oillamp at --apply-config` does, keeping the comments, and
    /// writes the file only when the result is a valid configuration.
    ///
    /// Refused with [LampExitStatus#LAMP_BUSY] while a session runs this lamp, because a session
    /// reads the file only when it starts.
    ///
    /// @throws LampFailedException when the sandbox is running, or the lamp's file is not valid; the
    ///                     problem says which
    /// @throws IOException when the engine's process could not be started at all
    public Lamp.Autosave autosave(Lamp.Autosave wanted) throws IOException, InterruptedException, LampFailedException {
        return Lamp.autosaveOf(applied("[autosave]\n"
                + "startup = " + wanted.startup() + "\n"
                + "shutdown = " + wanted.shutdown() + "\n"
                + "before_run = " + wanted.beforeRun() + "\n"
                + "after_run = " + wanted.afterRun() + "\n"
                + "chat_quiet_minutes = " + wanted.chatQuietMinutes() + "\n"));
    }

    /// Reads how far this lamp's history may grow beyond its first snapshot, its baseline, in GB
    /// of 1024³ bytes, on all branches together: the value of `max_growth_gb` in the `[history]`
    /// table of its `oillamp.toml`, merged over `~/.config/oillamp/config.toml` as a session reads
    /// it. Past it, each save deletes the snapshots saved longest ago; zero never deletes one.
    ///
    /// Runs `oillamp config <dir> show-effective` as a short-lived engine process. It only reads
    /// the settings, so it works whether or not a session is running.
    ///
    /// @throws LampFailedException when the directory is not a lamp, or its configuration is not
    ///                     valid; the problem says which
    /// @throws IOException when the engine's process could not be started at all
    public double historyMaxGrowthGb() throws IOException, InterruptedException, LampFailedException {
        return Lamp.maxGrowthOf(settings());
    }

    /// Sets how far this lamp's history may grow beyond its first snapshot, in GB: the value of
    /// `max_growth_gb` in the `[history]` table of its `oillamp.toml`. Returns it as the file now
    /// has it. The next save deletes what the new size leaves no room for, and so does
    /// [#pruneHistory]; [#wouldPruneHistory] says what that would be.
    ///
    /// Runs `oillamp config <dir> apply -` as a short-lived engine process, with the key as TOML on
    /// its standard input. The engine merges it into the file as `oillamp at --apply-config` does,
    /// keeping the comments.
    ///
    /// Refused with [LampExitStatus#LAMP_BUSY] while a session runs this lamp, because a session
    /// reads the file only when it starts.
    ///
    /// @param gb from 0 to 10000; 0 never deletes a snapshot
    /// @throws IllegalArgumentException when `gb` is outside that range, which would only fail later
    /// @throws LampFailedException when the sandbox is running, or the lamp's file is not valid; the
    ///                     problem says which
    /// @throws IOException when the engine's process could not be started at all
    public double historyMaxGrowthGb(double gb) throws IOException, InterruptedException, LampFailedException {
        if (!Double.isFinite(gb) || gb < 0 || gb > 10_000)
            throw new IllegalArgumentException("the history's growth is from 0 to 10000 GB, not " + gb);
        return Lamp.maxGrowthOf(applied("[history]\nmax_growth_gb = "
                + BigDecimal.valueOf(gb).stripTrailingZeros().toPlainString() + "\n"));
    }

    /// The lamp's settings, merged as a session reads them, each group as the event of its own:
    /// `oillamp config <dir> show-effective`.
    private Lamp.Ran settings() throws IOException, InterruptedException {
        return Lamp.runToEnd(launcher, listeners, "config", directory.toString(), "show-effective");
    }

    /// `toml` merged into the lamp's `oillamp.toml` while the lamp sleeps, and the settings it then
    /// has: `oillamp config <dir> apply -`, with the TOML on standard input.
    private Lamp.Ran applied(String toml) throws IOException, InterruptedException {
        return InternalLampUtil.runToEnd(launcher, listeners, Map.of(), Optional.of(toml),
                "config", directory.toString(), "apply", "-");
    }

    /// This lamp's schedule: the jobs that wake the agent while a session runs.
    ///
    /// @throws LampFailedException when the schedule could not be read; the problem says why
    /// @throws IOException when the engine's process could not be started at all
    public LampEvent.Schedule schedule() throws IOException, InterruptedException, LampFailedException {
        return Lamp.schedule(launcher, listeners, directory);
    }

    /// Adds a job that wakes the agent again and again, as `cron` says.
    ///
    /// @param cron   five fields, as cron has them, on this machine's clock, such as
    ///               `0 9 * * 1-5` for nine on every weekday
    /// @param prompt what the agent is asked each time
    /// @throws LampFailedException when the expression cannot be read; the problem says why
    public LampJob repeat(String cron, String prompt) throws IOException, InterruptedException, LampFailedException {
        return Lamp.addJob(launcher, listeners, directory, "--cron", cron, prompt);
    }

    /// The same, taken off the schedule at `until`.
    public LampJob repeat(String cron, String prompt, Instant until) throws IOException, InterruptedException, LampFailedException {
        return Lamp.addJob(launcher, listeners, directory, "--cron", cron, prompt, "--expires", until.toString());
    }

    /// Adds a job that wakes the agent once.
    ///
    /// @param at when: `2026-10-01 09:00` on this machine's clock, `2026-10-01T07:00Z`, or
    ///           `in 2h`
    /// @throws LampFailedException when the time cannot be read or has passed; the problem says why
    public LampJob once(String at, String prompt) throws IOException, InterruptedException, LampFailedException {
        return Lamp.addJob(launcher, listeners, directory, "--at", at, prompt);
    }

    /// Adds a job that wakes the agent once, at `at`.
    ///
    /// @throws LampFailedException when `at` has passed
    public LampJob once(Instant at, String prompt) throws IOException, InterruptedException, LampFailedException {
        return once(at.toString(), prompt);
    }

    /// Switches a job back on. A repeating job then runs at its next time from now, not once
    /// for each time it was off.
    ///
    /// @throws LampFailedException when there is no such job
    public void enable(LampId.Job job) throws IOException, InterruptedException, LampFailedException {
        Lamp.runToEnd(launcher, listeners, "agent", directory.toString(), "schedule", "enable", job.value()).orThrow();
    }

    /// Switches a job off. It stays on the schedule, and does not run until it is switched on.
    ///
    /// @throws LampFailedException when there is no such job
    public void disable(LampId.Job job) throws IOException, InterruptedException, LampFailedException {
        Lamp.runToEnd(launcher, listeners, "agent", directory.toString(), "schedule", "disable", job.value()).orThrow();
    }

    /// Pauses the whole schedule: no job runs until [#resume].
    public void pause() throws IOException, InterruptedException, LampFailedException {
        Lamp.runToEnd(launcher, listeners, "agent", directory.toString(), "schedule", "pause").orThrow();
    }

    /// Lets the schedule run again after [#pause]. Each repeating job counts as if it had just
    /// run, and runs at its next time from now; the times the pause covered are not missed.
    public void resume() throws IOException, InterruptedException, LampFailedException {
        Lamp.runToEnd(launcher, listeners, "agent", directory.toString(), "schedule", "resume").orThrow();
    }

    /// Every conversation the agent had in this lamp, the most recent first. See
    /// [Lamp#conversations(Path)].
    public List<LampConversation> conversations() {
        return Lamp.conversations(directory);
    }

    /// The conversation `id`.
    public Optional<LampConversation> conversation(LampId.Conversation id) {
        return Lamp.conversation(directory, id);
    }

    /// Deletes a conversation for good. See [Lamp#deleteConversation(Path, LampId.Conversation)].
    public void deleteConversation(LampId.Conversation id) throws IOException {
        Lamp.deleteConversation(directory, id);
    }

    /// Gives the agent `prompt` in the session that is running this lamp, whoever started it, and
    /// waits for the run's end, which can take minutes. A program that holds the session follows
    /// the run instead, with [Lamp#prompt].
    ///
    /// @throws LampFailedException when no session is running, or the prompt has no place to go
    public LampEvent.RunFinished prompt(LampPrompt prompt) throws IOException, InterruptedException, LampFailedException {
        return Lamp.promptAndWait(launcher, listeners, directory, prompt);
    }

    /// Takes a job off the schedule, whoever added it.
    ///
    /// @param job such as `job-3`
    /// @throws LampFailedException when there is no such job
    public void unschedule(LampId.Job job) throws IOException, InterruptedException, LampFailedException {
        Lamp.runToEnd(launcher, listeners, "agent", directory.toString(), "schedule", "remove", job.value()).orThrow();
    }
}
