package dev.gui.genie;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import dev.gui.model.Settings;
import dev.lamp.Lamp;
import dev.lamp.LampEvent;
import dev.lamp.LampDirectory;
import dev.lamp.LampFailedException;
import dev.lamp.LampLauncher;
import dev.lamp.LampPrompt;
import dev.lamp.LampId;
import dev.lamp.LampRunHandle;

/// Lights genies' lamps with oillamp, the way any application does: through [Lamp].
///
/// The model service and key from the settings go to the lamp's engine, which keeps the key on
/// the host. The sandbox gets only its fixed relay address and a placeholder.
///
/// Every lamp is lit with its schedule on, so the jobs on it wake the genie while it is awake.
public final class LampLighter implements Lighter {

    private final Optional<LampLauncher> launcher;

    /// Starts each lamp's engine in a process of its own, from this application's classpath.
    public LampLighter() { this(Optional.empty()); }

    /// Starts each lamp's engine with `launcher`, as the scenarios do, to run it in their own JVM.
    public LampLighter(LampLauncher launcher) { this(Optional.of(launcher)); }

    private LampLighter(Optional<LampLauncher> launcher) {
        this.launcher = launcher;
    }

    /// The first start of any lamp builds the sandbox image, which takes several minutes, and
    /// longer on a slow network.
    static final Duration WAKING_TIME = Duration.ofMinutes(45);

    @Override
    public Lit light(Path directory, Settings settings, String key, Consumer<String> progress,
                     Consumer<LampEvent> events) throws IOException, InterruptedException {
        AtomicReference<String> problem = new AtomicReference<>("");
        Lamp lamp = unlit(directory)
                .enableScheduling()
                .modelService(URI.create(settings.service().strip()))
                .modelKey(key)
                .onEvent(event -> {
                    if (event instanceof LampEvent.Failure failure)
                        problem.set(failure.problem().title() + ": " + failure.problem().whatHappened());
                    describe(event).ifPresent(progress);
                    events.accept(event);
                })
                .start();
        if (!lamp.awaitRunning(WAKING_TIME)) {
            lamp.close();
            String why = Optional.ofNullable(problem.get()).orElse("");
            throw new IOException(why.isEmpty()
                    ? "The genie's lamp did not start" + lamp.exitStatus().map(status -> " (" + status + ")").orElse(" in time")
                    : why);
        }
        return new Lit() {
            @Override public Process exec(String... command) throws IOException { return lamp.exec(command); }
            @Override public Path desktop() { return lamp.desktop(); }
            @Override public LampRunHandle prompt(LampPrompt question, Consumer<LampEvent> observer)
                    throws IOException, InterruptedException, LampFailedException { return lamp.prompt(question, observer); }
            @Override public void cancel(LampId.Run run)
                    throws IOException, InterruptedException, LampFailedException { lamp.cancel(run); }
            @Override public void close() { lamp.close(); }
        };
    }

    @Override
    public LampDirectory unlit(Path directory) {
        LampDirectory lamp = Lamp.at(directory);
        return launcher.isPresent() ? lamp.launchedBy(launcher.get()) : lamp;
    }

    /// What the lamp is doing, in the few words the genie's status has room for.
    static Optional<String> describe(LampEvent event) {
        return switch (event) {
            case LampEvent.PhaseStarted started -> Optional.of(switch (started.phase()) {
                case HOST_CHECKUP -> "checking this computer";
                case LAMP_DIR_PREPARATION -> "preparing the lamp";
                case IMAGE_PREPARATION -> "making the sandbox; the first time takes several minutes";
                default -> "starting the sandbox";
            });
            case LampEvent.StepStarted step -> Optional.of(step.step().describe());
            case LampEvent.Ok ok -> Optional.of(ok.text());
            case LampEvent.Warning warning -> Optional.of(warning.problem().title());
            default -> Optional.empty();
        };
    }
}
