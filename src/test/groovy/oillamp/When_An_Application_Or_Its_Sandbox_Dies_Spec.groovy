package oillamp

import dev.lamp.LampClient
import dev.cli.CliCommand
import dev.lamp.LampExitStatus
import dev.lamp.Lamp
import dev.lamp.LampEvent
import dev.lamp.LampLauncher
import spock.lang.Narrative
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Tag
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

import static oillamp.RealLamps.*

@Title('When a program or its sandbox dies')
@Narrative('''
The two ways a lamp ends without anyone asking: the program built on oillamp that holds it
crashes, or the sandbox itself dies. This is a spike: both run on this machine, with real podman.

Neither is rare. A game is killed by its player, by the desktop or by a bug; a container is
killed for using too much memory, or by someone tidying up with podman. What matters is what is
left afterwards, and who is told.
''')
@Subject(Lamp)
@Tag('spike')
@Requires({ Spike.containerNetworkWorks() })
class When_An_Application_Or_Its_Sandbox_Dies_Spec extends Specification {

    Path directory
    Lamp lamp
    final List<LampEvent> heard = new CopyOnWriteArrayList<>()

    def cleanup() {
        lamp?.close()
        remove(directory)
    }

    def 'When the program that holds a lamp is killed, its sandbox shuts itself down cleanly'() {
        reportInfo """
            A program built on oillamp's Java API, such as a game, runs the engine as a child
            process, and holds the engine's standard input. A program killed with `kill -9` runs
            no shutdown code at all: it cannot close its lamps, and nothing it planned for its last
            moments happens. What the kernel does is close every file the process held, and one of
            them is the engine's standard input. The engine notices that its input has ended, and
            shuts the session down as if it had been asked: the container stops, the session's
            files go, the lock is released.

            Here a stand-in process holds the engine's input in place of the program, and it is
            that process which is killed. From the engine's side there is no difference: the
            process at the other end of its input is gone, without a word.
        """
        given: 'an engine whose standard input is held by a stand-in for the program'
            directory = newLampPath('killed-application')
            var standIn = directory.parent.resolve('application.pid')
            lamp = LampClient.launchedBy(engineWithInputHeldBy(standIn)).onEvent { heard << it }.at(CliCommand.At.of(directory))
            lamp.awaitRunning(FIRST_START)
            var container = containerOf(directory)
            containerExists(container)

        when: 'the stand-in is killed without warning'
            Spike.run('kill', '-9', Files.readString(standIn).strip())

        then: 'the engine shuts the session down by itself, and exits with success'
            eventually(Duration.ofSeconds(90)) { lamp.exitStatus().isPresent() }
            lamp.exitStatus() == Optional.of(LampExitStatus.SUCCESS)

        and: 'it says why: the program that started it closed its standard input'
            heard.any { it instanceof LampEvent.Summary
                        && it.lines().toList().any { line -> line.contains('asked to stop by the application') } }

        and: 'nothing is left running, and the lamp is free for the next start'
            !containerExists(container)
            !Files.exists(directory.resolve('.oillamp/session.json'))
            oillamp('status', directory.toString()).reported('OIL-SESSION-001')
    }

    def 'When the sandbox dies, the program that holds the lamp is told, and the lamp is cleaned up'() {
        reportInfo """
            The container can die under a running session: killed for using too much memory, or
            removed by hand with podman. The engine checks on it every two seconds, so the program
            built on oillamp that holds the lamp learns of it within moments, rather than when its
            next command hangs. The engine reports the session as failed, not as a normal end, and
            removes the container. The `Lamp` then throws `IllegalStateException` for further
            commands, rather than hand out an ssh command that cannot connect.
        """
        given: 'a running lamp'
            directory = newLampPath('killed-sandbox')
            lamp = LampClient.local().onEvent { heard << it }.at(CliCommand.At.of(directory))
            lamp.awaitRunning(FIRST_START)
            var container = containerOf(directory)

        when: '`podman kill` kills the container from outside'
            Spike.run('podman', 'kill', container)

        then: 'the engine notices, and ends the session with `SESSION_FAILED`'
            eventually(Duration.ofSeconds(90)) { lamp.exitStatus().isPresent() }
            lamp.exitStatus() == Optional.of(LampExitStatus.SESSION_FAILED)

        and: 'the program heard what happened, in words it can show'
            heard.any { it instanceof LampEvent.Summary
                        && it.lines().toList().any { line -> line.contains('the sandbox container exited') } }

        and: 'nothing is left behind'
            !containerExists(container)
            !Files.exists(directory.resolve('.oillamp/session.json'))

        when: 'the program asks the lamp for a command line anyway, with `Lamp.commandLine`'
            lamp.commandLine('true')

        then: 'the lamp refuses with an `IllegalStateException`'
            thrown(IllegalStateException)
    }

    /**
     * Starts the engine the way {@link Lamp} normally does, from this JVM's classpath, but with its
     * standard input coming from a separate process, whose id is written to {@code pidFile}.
     *
     * <p>In the shell pipeline {@code stand-in | engine}, the stand-in is the only process holding
     * the pipe's writing end. The stand-in writes its own process id, then becomes {@code sleep}
     * (same process), which holds the pipe open and writes nothing, as a live application does.
     */
    private static LampLauncher engineWithInputHeldBy(Path pidFile) {
        return { List<String> arguments, Map<String, String> environment ->
            var java = Path.of(System.getProperty('java.home'), 'bin', 'java').toString()
            var command = ['bash', '-c', '{ echo $BASHPID > "$0"; exec sleep infinity; } | exec "$@"',
                           pidFile.toString(),
                           java, '-cp', System.getProperty('java.class.path'), 'dev.oillamp.OilLamp',
                           *arguments]
            var engine = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
            assert eventually(Duration.ofSeconds(10)) { Files.exists(pidFile) && Files.size(pidFile) > 0 }
            engine
        } as LampLauncher
    }
}
