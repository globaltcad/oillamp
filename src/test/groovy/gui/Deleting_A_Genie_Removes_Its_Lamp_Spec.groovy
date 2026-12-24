package gui

import dev.gui.Genies
import dev.gui.model.Genie
import dev.gui.model.Settings
import oillamp.ScenarioHost
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple

import javax.swing.SwingUtilities
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Deleting a genie of Genies\' own removes its lamp directory from the shelf')
@Narrative('''
Genies makes the lamp of each of its genies in a directory on its shelf, and `Genies.delete`
removes the genie from the list at once, then puts its lamp out and removes the lamp directory
in the background. When the user deletes a genie of Genies' own, its lamp directory must be
gone from the shelf afterwards, also when the user closes Genies before it is removed.

Here the app is driven as its window drives it, through `Genies`; Jafar is woken on the
scenario's simulated machine with a stand-in pi, and the shelf is a temporary directory.
''')
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Deleting_A_Genie_Removes_Its_Lamp_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost sandbox
    Genies app
    UUID jafar

    def setup() {
        sandbox = new ScenarioHost(tmp)
        sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                            .agent { String prompt -> 'You said: ' + prompt } }
        // Genies opens with Jafar on its shelf, never woken, and a key in its environment.
        var genie = Genie.named('Jafar')
        jafar = genie.id()
        app = Genies.open(sandbox.home.resolve('genies'), Tuple.of(Genie, genie), Settings.defaults(), sandbox.launcher,
                          { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
    }

    def cleanup() {
        var done = new CountDownLatch(1)
        SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
        done.await(3, TimeUnit.MINUTES)
    }

    def 'Deleting a sleeping genie removes its lamp directory from the shelf'() {
        reportInfo '''
            Let's consider the genie Jafar, which Genies made, woke once, and put to sleep again,
            so that its lamp directory, `Genies.lampOf(jafar)`, exists on the shelf and no
            session runs in it. The user deletes Jafar with `Genies.delete`. Jafar leaves the
            list at once. In the background Genies removes the lamp directory with everything in
            it, so the shelf no longer holds a lamp for Jafar.
        '''
        given: 'Jafar was woken and put to sleep, so its lamp directory exists on the shelf'
            Path lamp = app.lampOf(jafar)
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            assert Files.isDirectory(lamp)

        when: 'the user deletes Jafar'
            SwingUtilities.invokeAndWait { app.delete(jafar) }

        then: 'Jafar left the list'
            app.state().get().find(jafar).isEmpty()

        and: 'its lamp directory is gone from the shelf'
            waitUntil { !Files.exists(lamp) }
            !Files.exists(lamp)
    }

    def 'Genies closes only after the lamp directory of a genie deleted just before, #phase, is removed'() {
        reportInfo """
            A deleted genie leaves the list at once, but removing its lamp takes longer: an awake
            genie's sandbox has to stop first, and then oillamp's engine deletes the lamp
            directory. The user may close Genies meanwhile.

            If Genies did not wait, the program would end before the lamp directory is removed.
            The genie would be gone from the list, so the user could not delete it again, while the
            agent's home stayed on the disk, and oillamp kept the sandbox image for that lamp.

            `Genies.quit` calls `whenDone` when Genies may end; the window's program exits then. So
            this scenario looks at the lamp directory at the moment `whenDone` is called.
        """
        given: 'Jafar was woken, so its lamp directory exists on the shelf, and is #phase'
            Path lamp = app.lampOf(jafar)
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            if (phase == Genie.Phase.ASLEEP) SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == phase }
            assert Files.isDirectory(lamp)

        when: 'the user deletes Jafar, and closes Genies right after'
            var lampWasLeft = new CompletableFuture<Boolean>()
            SwingUtilities.invokeAndWait {
                app.delete(jafar)
                app.quit(false, Optional.empty(), { lampWasLeft.complete(Files.exists(lamp)) })
            }

        then: 'when Genies may end, the lamp directory is gone from the shelf'
            !lampWasLeft.get(60, TimeUnit.SECONDS)

        where:
            phase << [Genie.Phase.READY, Genie.Phase.ASLEEP]
    }

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw new AssertionError("never happened; the genies are ${app.state().get().genies().collect { it.name() + ' ' + it.phase() }}" as Object)
    }
}
