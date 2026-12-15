package gui

import dev.cli.LampAguiServing
import dev.cli.LampWebPublishing
import dev.gui.Genies
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.HostAccess
import dev.gui.model.Settings
import oillamp.ScenarioHost
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple

import javax.swing.SwingUtilities
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Waking a genie while its access page has changes that are not saved')
@Narrative('''
A genie's lamp reads its `oillamp.toml` as it wakes, and keeps those settings until it sleeps
again. Changes on the genie's access page reach the file only when the user saves them. A user
who changes a setting, forgets to save, and wakes the genie would find that the genie woke
without the change, and might not see why.

So `Genies.wake` does not wake a sleeping genie while its access page has changes that are not
saved, `HostAccess.unsaved()`. It marks the genie as waiting to wake, `HostAccess.wakeWaits()`,
and shows the access page, on the first part with changes. The user then either saves every part
at once and the genie wakes, `Genies.saveAllAccess`, or discards the changes and the genie
wakes, `Genies.discardAndWake`.

Here the app is driven as its window drives it, through `Genies`; its lamps are oillamp's real
engine, in this JVM, on a simulated machine, with a stand-in pi. Every call to `Genies`, and every
read of its state, is written out in the scenario, on Swing's event thread, as the window makes
it.
''')
@Subject([Genies, HostAccess])
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Waking_A_Genie_With_Unsaved_Access_Changes_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost sandbox
    Genies app
    UUID jafar

    def setup() {
        sandbox = new ScenarioHost(tmp)
        sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                            .agent { String prompt -> 'You said: ' + prompt } }
        // Genies opens as it closed last, with Jafar on its shelf, never woken, and a key in its environment.
        var genie = Genie.named('Jafar')
        jafar = genie.id()
        app = Genies.open(sandbox.home.resolve('genies'), Tuple.of(Genie, genie), Settings.defaults(), sandbox.launcher,
                          { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
    }

    def cleanup() {
        var done = new CountDownLatch(1)
        SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
        done.await(3, TimeUnit.MINUTES)
    }

    def 'Waking a genie whose access page has unsaved changes shows the page with the first changed part, and the genie stays asleep'() {
        reportInfo '''
            Let's consider a user who switches Jafar's AG-UI server on, on the AG-UI part of its
            access page, then opens Jafar's chat and presses Wake without saving. The access page
            has one part with changes, `GeniesState.AccessTab.AGUI`. `Genies.wake` leaves Jafar
            asleep, marks it as waiting to wake, and shows the access page with the AG-UI part,
            where the page says what is not saved.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        and: 'the user switched the AG-UI server on, without saving, and went to Jafar\'s chat'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAgui(
                        genie.hostAccess().draft().agui().withServe(HostAccess.Serving.LOCAL)))) } }
                app.state().update { it.withPage(GeniesState.Page.CHAT) }
            }

        when: 'the user wakes Jafar'
            SwingUtilities.invokeAndWait { app.wake(jafar) }

        then: 'Jafar stays asleep, and waits to wake'
            var access = app.state().get().find(jafar).orElseThrow().hostAccess()
            app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP
            access.wakeWaits()

        and: 'the window shows Jafar\'s access page with its AG-UI part, the one part with changes'
            access.unsaved() == Tuple.of(GeniesState.AccessTab, GeniesState.AccessTab.AGUI)
            app.state().get().selected() == jafar
            app.state().get().page() == GeniesState.Page.HOST_ACCESS
            app.state().get().accessTab() == GeniesState.AccessTab.AGUI
    }

    def 'A genie that waits to wake wakes with the changes once the user saves every part with changes at once'() {
        reportInfo '''
            Let's consider Jafar waiting to wake, with two parts of its access page changed: the
            Web part publishes every web server its agent starts, `HostAccess.Publish.ANY`, and the
            AG-UI part serves on this computer, with a new token. The user presses Save and wake,
            `Genies.saveAllAccess`. Genies writes both parts into the lamp's file in one go, and
            then wakes Jafar, whose lamp reads the file as it wakes.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        and: 'the user changed the Web part and the AG-UI part, which serves with a new token, without saving, and woke Jafar, who waits'
            var token = HostAccess.AguiToken.generate()
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft()
                        .withWeb(genie.hostAccess().draft().web().withPublish(HostAccess.Publish.ANY))
                        .withAgui(genie.hostAccess().draft().agui().withServe(HostAccess.Serving.LOCAL).withToken(token.sha256())))) } }
                app.wake(jafar)
            }
            app.state().get().find(jafar).orElseThrow().hostAccess().unsaved() ==
                Tuple.of(GeniesState.AccessTab, GeniesState.AccessTab.WEB, GeniesState.AccessTab.AGUI)
            app.state().get().find(jafar).orElseThrow().hostAccess().wakeWaits()

        when: 'the user presses Save and wake'
            SwingUtilities.invokeAndWait { app.saveAllAccess(jafar) }

        then: 'Jafar wakes'
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }

        and: 'the access page has nothing left to save, and Jafar no longer waits'
            app.state().get().find(jafar).orElseThrow().hostAccess().unsaved().isEmpty()
            !app.state().get().find(jafar).orElseThrow().hostAccess().wakeWaits()

        and: 'the lamp\'s file publishes every web server, and serves AG-UI on this computer with the token, as the Lamp API reads it'
            var config = sandbox.settingsPage(app.lampOf(jafar)).config()
            config.web().publish() == LampWebPublishing.ANY
            config.agui().serve() == LampAguiServing.LOCAL
            config.agui().tokensAsSha256() == Tuple.of(String, token.sha256())
    }

    def 'A genie that waits to wake wakes with its lamp\'s settings once the user discards the changes'() {
        reportInfo '''
            Let's consider Jafar waiting to wake, with its AG-UI part switched on but not saved.
            The user decides against it and presses Discard and wake, `Genies.discardAndWake`.
            The access page drops the change, shows the settings of the lamp's file again, and
            Jafar wakes with them: its lamp's file still has AG-UI off.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        and: 'the user switched the AG-UI server on, without saving, and woke Jafar, who waits'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAgui(
                        genie.hostAccess().draft().agui().withServe(HostAccess.Serving.LOCAL)))) } }
                app.wake(jafar)
            }
            app.state().get().find(jafar).orElseThrow().hostAccess().wakeWaits()

        when: 'the user presses Discard and wake'
            SwingUtilities.invokeAndWait { app.discardAndWake(jafar) }

        then: 'Jafar wakes'
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }

        and: 'the access page shows AG-UI off again, as the lamp\'s file has it, with nothing left to save'
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().agui().serve() == HostAccess.Serving.OFF
            app.state().get().find(jafar).orElseThrow().hostAccess().unsaved().isEmpty()
            sandbox.settingsPage(app.lampOf(jafar)).config().agui().serve() == LampAguiServing.OFF
    }

    def 'A genie waits to wake only while its access page has changes, and no longer once the user undoes them'() {
        reportInfo '''
            `HostAccess.wakeWaits()` says that the genie waits to wake until the user saves or
            discards the changes on its access page. It holds only while the page has changes,
            `HostAccess.unsaved()`: once the user undoes them with Undo changes,
            `HostAccess.withoutChanges()`, nothing is left to wait for, and a later Wake wakes the
            genie at once.
        '''
        given: 'the access page of a genie that sleeps, as the lamp\'s file has it, with AG-UI off'
            var access = HostAccess.UNREAD.readAs(true, HostAccess.Rules.DEFAULTS)

        when: 'the user switches the AG-UI server on, and wakes the genie, which waits'
            var changed = access.withDraft(access.draft().withAgui(access.draft().agui().withServe(HostAccess.Serving.LOCAL))).withWakeWaiting(true)

        then: 'the page has one part with changes, and the genie waits'
            changed.unsaved() == Tuple.of(GeniesState.AccessTab, GeniesState.AccessTab.AGUI)
            changed.wakeWaits()

        when: 'the user undoes the change'
            var undone = changed.withoutChanges()

        then: 'the page shows the lamp\'s settings, and the genie no longer waits'
            undone.unsaved().isEmpty()
            !undone.wakeWaits()

        and: 'a page without changes cannot make the genie wait'
            !access.withWakeWaiting(true).wakeWaits()
    }

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        var shown = app.state().get().find(jafar).orElseThrow()
        throw new AssertionError("never happened; the genie is ${shown.phase()} (${shown.activity()}), " +
                                 "its host access ${shown.hostAccess()}" as Object)
    }
}
