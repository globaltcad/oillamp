package oillamp

import dev.oillamp.Machine
import dev.oillamp.OilLamp

import java.nio.file.Files
import java.nio.file.Path

/**
 * A place to run oillamp against, for the scenarios in this package.
 *
 * <p>Note what this file can and cannot see: it lives outside {@code dev.oillamp}, so the only
 * oillamp types it can touch are the public ones. Every scenario in this package is
 * therefore written against the same surface a real caller has, not because a rule says so,
 * but because the compiler will not allow anything else.
 */
class ScenarioHost {

    final Path home
    final Path runtime
    private Machine.SimulationBuilder simulation

    ScenarioHost(Path temporaryDirectory) {
        home = Files.createDirectories(temporaryDirectory.resolve('home/dev'))
        runtime = shortRuntimeDirectory()
        simulation =
                Machine.simulated()
                .ubuntuWithEverything()
                .user('dev', 1000, 1000, home)
                .runtimeDirectory(runtime)
    }

    /**
     * A stand-in for {@code $XDG_RUNTIME_DIR}, and deliberately not inside the scenario's own
     * temporary directory.
     *
     * <p>The sockets a session binds are real, and the kernel caps a Unix socket path at 107
     * bytes, which is why oillamp reaches them through {@code $XDG_RUNTIME_DIR} rather than
     * through the lamp. Spock's temporary directories are named after the scenario and are long
     * enough on their own to break that, so a scenario run from one would fail for a reason that
     * has nothing to do with what it is testing. A real runtime directory is {@code /run/user/1000};
     * this is the same shape and the same length.
     */
    private static Path shortRuntimeDirectory() {
        Path base = Path.of('/tmp', 'oil-t')
        Path directory = Files.createTempDirectory(Files.createDirectories(base), '')
        directory.toFile().deleteOnExit()
        directory
    }

    /** Adjusts the machine, e.g. {@code sandbox.machine { it.withoutPodman() }}. */
    ScenarioHost machine(Closure<Machine.SimulationBuilder> change) {
        synchronized (simulation) {
            simulation = change(simulation)
        }
        this
    }

    OilLamp getOillamp() {
        OilLamp.on(buildMachineSynchronized())
    }

    // EngineInThisProcess also builds under this lock: build() changes the shared builder.
    private Machine buildMachineSynchronized() {
        synchronized (simulation) {
            simulation.build()
        }
    }

    /**
     * Starts the engine the way a {@link dev.lamp.Lamp} does, but on this machine: in this JVM,
     * against the simulation. Each engine started is kept in {@link #engines}. A command the lamp
     * runs in its sandbox, with {@link dev.lamp.Lamp#exec}, runs in the simulated sandbox too.
     */
    dev.lamp.LampLauncher getLauncher() {
        return new dev.lamp.LampLauncher() {
            Process launch(List<String> arguments, sprouts.Association<String, String> environment) {
                var engine = new EngineInThisProcess(simulation, arguments, environment)
                engines << engine
                engine
            }
            Process exec(List<String> commandLine) {
                buildMachineSynchronized().exec(Machine.Command.of(commandLine as String[]))
            }
        }
    }

    /** A client that starts the engine as {@link #launcher} does, in this JVM, against the simulation. */
    dev.lamp.LampClient getClient() { dev.lamp.LampClient.launchedBy(launcher) }

    /** What an application's settings page does with a lamp, through {@link #client}. */
    SettingsPage settingsPage(Path lamp) { new SettingsPage(client, lamp) }

    final List<EngineInThisProcess> engines = new java.util.concurrent.CopyOnWriteArrayList<>()

    /**
     * oillamp's images on the disk of this machine, as {@code podman images} lists them. For a
     * machine with {@code podmanKeepsImages()}.
     */
    Set<String> getImages() {
        var listing = simulation.build().run(Machine.Command.of('podman', 'images', '--format', 'json', 'localhost/oillamp/sandbox'))
        new groovy.json.JsonSlurper().parseText(listing.output())*.Names.flatten() as Set
    }

    /** A path inside the sandbox's home that does not exist yet. */
    Path lampPath(String name = 'feature-x') { home.resolve('lamps').resolve(name) }

    /** Writes a lamp configuration file, creating the lamp directory if needed. */
    Path givenConfig(Path lamp, String toml) {
        Files.createDirectories(lamp)
        Path file = lamp.resolve('oillamp.toml')
        Files.writeString(file, toml)
        file
    }

    /** Writes the user-global configuration at {@code ~/.config/oillamp/config.toml}. */
    void givenGlobalConfig(String toml) {
        Path file = home.resolve('.config/oillamp/config.toml')
        Files.createDirectories(file.parent)
        Files.writeString(file, toml)
    }
}
