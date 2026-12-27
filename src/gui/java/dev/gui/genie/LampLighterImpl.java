package dev.gui.genie;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.gui.desktop.Desktop;
import dev.gui.model.Genie;
import dev.gui.model.LampWindow;
import dev.gui.model.Lang;
import dev.gui.model.Settings;
import dev.lamp.Lamp;
import dev.cli.LampEvent;
import dev.cli.CliCommand;
import dev.lamp.LampClient;
import dev.lamp.LampFailedException;
import dev.lamp.LampLauncher;
import dev.cli.LampPrompt;
import dev.cli.LampId;
import dev.lamp.LampRunHandle;
import dev.cli.LampSandbox;
import dev.cli.LampWallpaper;

/// Lights genies' lamps with oillamp, the way any application does: through [Lamp], and nothing
/// else.
///
/// The model service and key from the settings go to the lamp's engine, which keeps the key on
/// the host. The sandbox gets only its fixed relay address and a placeholder. The model from the
/// settings goes to the engine too, which has every run answered by it, in old conversations as
/// in new ones; [Lit#useModel] changes it while the lamp is lit. And the genie's instructions,
/// [GenieInstructionsUtil#about], go to the engine, which puts them where the genie's agent
/// reads them. Which agent that is, and where it keeps its settings, is the engine's business.
///
/// Every lamp is lit with its schedule on, so the jobs on it wake the genie while it is awake.
/// And each is given a wallpaper, which a new lamp keeps; one that has its own already keeps that.
public final class LampLighterImpl implements LampLighter {

    private final Optional<LampLauncher> launcher;
    private final McpTokens tokens;

    public LampLighterImpl() { this(McpTokens.NONE); }

    public LampLighterImpl(LampLauncher launcher) { this(launcher, McpTokens.NONE); }

    public LampLighterImpl(McpTokens tokens) { this(Optional.empty(), tokens); }

    public LampLighterImpl(LampLauncher launcher, McpTokens tokens) { this(Optional.of(launcher), tokens); }

    private LampLighterImpl(Optional<LampLauncher> launcher, McpTokens tokens) {
        this.launcher = launcher;
        this.tokens = tokens;
    }

    @Override public McpTokens mcpTokens() { return tokens; }

    /// The first start of any lamp builds the sandbox image, which takes several minutes, and
    /// longer on a slow network.
    static final Duration WAKING_TIME = Duration.ofMinutes(45);

    @Override
    public Lit light(
        final Path directory,
        final String name,
        final Lang lang,
        final Settings settings,
        final String key,
        final LampWallpaper wallpaper,
        final Consumer<Genie.Activity> progress,
        final Consumer<LampEvent> events,
        final Consumer<Starting> starting
    ) throws IOException, InterruptedException {
        CliCommand.At lampDir;
        try {
            lampDir = CliCommand.At.of(directory).withModel(settings.model().strip());
        } catch (IllegalArgumentException wrong) {
            throw new Failed(new Genie.Broke.NotAModelsName(settings.model().strip()), wrong);
        }
        return light(
                lampDir
                    .withInstructions(new CliCommand.Secret(GenieInstructionsUtil.about(name, lang)))
                    .with(CliCommand.At.Flag.ENABLE_SCHEDULING)
                    .withConfig(CliCommand.ConfigInput.FirstStart.display(Optional.of(wallpaper), Optional.empty())),
                settings,
                key,
                progress,
                events,
                starting
        );
    }

    /// Its own model, instructions and schedule, as its `oillamp.toml` and its agent's home
    /// have them; Genies' model service and key, which are not written anywhere.
    @Override
    public Lit lightAsItIs(
        final Path directory,
        final Settings settings,
        final String key,
        final Consumer<Genie.Activity> progress,
        final Consumer<LampEvent> events,
        final Consumer<Starting> starting
    ) throws IOException, InterruptedException {
        return light(CliCommand.At.of(directory), settings, key, progress, events, starting);
    }

    /// A lamp put out while it starts ends its engine at once, which the engine takes for being
    /// asked to stop starting: it removes what it started, and so does not run.
    private Lit light(
        final CliCommand.At unlit,
        final Settings settings,
        final String key,
        final Consumer<Genie.Activity> progress,
        final Consumer<LampEvent> events,
        final Consumer<Starting> starting
    ) throws IOException, InterruptedException {
        AtomicReference<String> problem = new AtomicReference<>("");
        CliCommand.At start = unlit;
        var kept = tokens.of(unlit.lamp());
        if (!kept.isEmpty()) {
            try {
                // Never pass a credential for a replaced endpoint or an inherited server.
                for (var server : new LampSettingsPage(client(), unlit.lamp()).config().network().mcp()) {
                    var token = McpTokens.forServer(kept, server.name(), server.url());
                    if (token.isPresent()) start = start.withMcpToken(server.name(), token.get());
                }
            } catch (LampFailedException failed) {
                throw new IOException(failed.problem().whatHappened(), failed);
            }
        }
        Lamp lamp = client()
                .onEvent(event -> {
                    if (event instanceof LampEvent.Failure failure)
                        problem.set(failure.problem().title() + ": " + failure.problem().whatHappened());
                    describe(event).ifPresent(progress);
                    events.accept(event);
                })
                .at(start
                        .withModelService(URI.create(settings.service().strip()))
                        .withModelKey(new CliCommand.Secret(key)));
        starting.accept(new Starting() {
            @Override public void putOut() { lamp.close(); }
            @Override public void leaveRunning() { lamp.leaveRunning(); }
        });
        if (!lamp.awaitRunning(WAKING_TIME)) {
            lamp.close();
            String why = Optional.ofNullable(problem.get()).orElse("");
            throw new Failed(why.isEmpty()
                    ? new Genie.Broke.LampDidNotStart(lamp.exitStatus().map(String::valueOf))
                    : new Genie.Broke.Failed(why));
        }
        return lit(lamp);
    }

    /// How long joining may take. The session answers at once; this allows for a busy machine.
    static final Duration JOINING_TIME = Duration.ofSeconds(30);

    @Override
    public Optional<Lit> join(Path directory, Consumer<LampEvent> events) throws IOException, InterruptedException {
        if (!LampClient.isRunning(directory)) return Optional.empty();
        Lamp lamp = client().onEvent(events).join(directory);
        if (!lamp.awaitRunning(JOINING_TIME)) {
            lamp.close();
            return Optional.empty();
        }
        return Optional.of(lit(lamp));
    }

    /// A lamp this app started or joined. Putting out one it joined ends its session, as for one
    /// it started.
    private static Lit lit(Lamp lamp) {
        return new Lit() {
            @Override public Process exec(String... command) throws IOException { return lamp.exec(command); }
            @Override public Desktop desktop() {
                LampEvent.SessionOpened session = lamp.session();
                return new Desktop(session.desktop(), session.desktopWidth(), session.desktopHeight());
            }
            @Override public LampRunHandle prompt(LampPrompt question, Consumer<LampEvent> observer)
                    throws IOException, InterruptedException, LampFailedException { return lamp.prompt(question, observer); }
            @Override public void cancel(LampId.Run run)
                    throws IOException, InterruptedException, LampFailedException { lamp.client().run(new CliCommand.Agent.Cancel(lamp.directory(), Optional.of(run))); }
            @Override public void useModel(String model, Optional<String> key)
                    throws IOException, InterruptedException, LampFailedException { lamp.client().run(key
                            .map(given -> new CliCommand.Agent.Model(lamp.directory(), model, new CliCommand.Secret(given)))
                            .orElseGet(() -> new CliCommand.Agent.Model(lamp.directory(), model))); }
            @Override public void useInstructions(String text)
                    throws IOException, InterruptedException, LampFailedException { lamp.client().run(new CliCommand.Agent.Instructions(lamp.directory(),
                            CliCommand.Agent.Instructions.VARIABLE, Optional.of(new CliCommand.Secret(text)))); }
            @Override public void decidePermission(LampId.Question question, boolean allowed)
                    throws IOException, InterruptedException, LampFailedException { lamp.client().run(allowed
                            ? new CliCommand.Agent.Allow(lamp.directory(), question)
                            : new CliCommand.Agent.Deny(lamp.directory(), question)); }
            @Override public void open(LampWindow window) throws IOException, InterruptedException, LampFailedException {
                switch (window) {
                    case SHELL -> lamp.openShell();
                    case DESKTOP -> lamp.openViewer();
                    case FOLLOWING -> lamp.openFollower();
                }
            }
            @Override public void close() {
                if (lamp.holds()) {
                    lamp.close();
                    return;
                }
                try {
                    lamp.stop();
                } catch (IOException | LampFailedException alreadyOut) {
                    // Nothing is running that could be stopped; following ends below all the same.
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    lamp.close();
                }
            }
            @Override public void leaveRunning() { lamp.leaveRunning(); }
        };
    }

    @Override
    public List<Path> running() throws IOException, InterruptedException {
        try {
            return client().run(new CliCommand.List()).stream().map(LampSandbox::lamp).toList();
        } catch (LampFailedException failed) {
            throw new IOException(failed.problem().title() + ": " + failed.problem().whatHappened(), failed);
        }
    }

    @Override
    public LampClient client() {
        return launcher.isPresent() ? LampClient.launchedBy(launcher.get()) : LampClient.local();
    }

    /// What podman prints as it begins a step of building the image, such as `STEP 7/23: RUN …`.
    private static final Pattern BUILD_STEP = Pattern.compile("STEP (\\d{1,4})/(\\d{1,4}): ");

    /// What the lamp is doing, in the few words the genie's status has room for.
    static Optional<Genie.Activity> describe(LampEvent event) {
        return switch (event) {
            case LampEvent.PhaseStarted started -> Optional.of(switch (started.phase()) {
                case HOST_CHECKUP -> new Genie.Activity.CheckingThisComputer();
                case LAMP_DIR_PREPARATION -> new Genie.Activity.PreparingTheLamp();
                case IMAGE_PREPARATION -> new Genie.Activity.CheckingTheSandboxImage();
                case SANDBOX_LAUNCH -> new Genie.Activity.StartingTheSandbox();
            });
            case LampEvent.StepStarted step when step.step().kind().equals("BuildImage") -> Optional.of(new Genie.Activity.MakingTheSandbox());
            case LampEvent.StepStarted step -> Optional.of(new Genie.Activity.LampSays(step.step().describe()));
            case LampEvent.Output(String _, String line) -> {
                Matcher step = BUILD_STEP.matcher(line);
                yield step.lookingAt()
                    ? Optional.of(new Genie.Activity.MakingTheSandboxStep(Integer.parseInt(step.group(1)), Integer.parseInt(step.group(2))))
                    : Optional.empty();
            }
            case LampEvent.Ok ok -> Optional.of(new Genie.Activity.LampSays(ok.text()));
            case LampEvent.Warning warning -> Optional.of(new Genie.Activity.LampSays(warning.problem().title()));
            default -> Optional.empty();
        };
    }
}
