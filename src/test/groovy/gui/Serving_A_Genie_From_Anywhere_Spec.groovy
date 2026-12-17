package gui

import dev.gui.Genies
import dev.gui.genie.Shelf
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
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Serving a genie from anywhere, for the user\'s own devices')
@Narrative('''
`serve = "anywhere"` in `[agui]` of a lamp's `oillamp.toml` lets the user's own devices, such as
their phone, reach the genie's AG-UI server from anywhere, through a meeting point. The address a
device dials is the lamp's identity, which the lamp's session reports in
`LampAguiServer.identity()`, 52 base32 characters, once it has made its key: at its first session
with `serve = "anywhere"`. The lamp keeps that key, so the address stays the same.

On the AG-UI part of a genie's access page, `HostAccess.Serving.ANYWHERE` stands for that value,
and `HostAccess.aguiIdentity()` holds the address as the session said last. Genies keeps it while
the genie sleeps, and on its shelf from one start to the next, because a new token is made only
while the genie sleeps, and its link, `lamp:<identity>#token=<token>`, needs the address.

Here the app is driven as its window drives it, through `Genies`; its lamps are oillamp's real
engine, in this JVM, on a simulated machine, with a stand-in pi. Every call to `Genies`, and every
read of its state, is written out in the scenario, on Swing's event thread, as the window makes it.
''')
@Subject([Genies, HostAccess, Shelf])
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Serving_A_Genie_From_Anywhere_Spec extends Specification {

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

    def 'The access page learns the lamp\'s address when the genie first wakes serving from anywhere, keeps it while the genie sleeps, and links a new token to it'() {
        reportInfo '''
            Let's consider a user who chooses `HostAccess.Serving.ANYWHERE` for Jafar's AG-UI
            server, with a token, and saves it while Jafar sleeps. The lamp's file then says
            `serve = "anywhere"`, and Genies reads it back as `ANYWHERE`. Jafar has never served
            from anywhere, so Genies knows no address yet: `likelyAguiAddress()` is empty and
            `waitsForItsAguiAddress()` is true, and the page offers no link.

            Jafar wakes. Its lamp's session reports the identity, which the page takes into
            `aguiIdentity()`. Jafar falls asleep again: the server is gone from the page, the
            identity stays. A token the user makes now has the link
            `lamp:<identity>#token=<token>`.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the AG-UI part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.AGUI) } }
            waitUntil { genie().hostAccess().lamp() }

        when: 'the user chooses `ANYWHERE`, at a free port, with a new token, and saves it'
            var port = new ServerSocket(0).withCloseable { it.localPort }
            var first = HostAccess.AguiToken.generate()
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAgui(
                        genie.hostAccess().draft().agui().withServe(HostAccess.Serving.ANYWHERE).withPort(port as String).withToken(first.sha256())))) } }
                app.saveAgui(jafar)
            }
            waitUntil { !genie().hostAccess().busy() && genie().hostAccess().saved().agui().hashes().contains(first.sha256()) }

        then: 'the lamp\'s file says `serve = "anywhere"`, and Genies read it back from the file as `ANYWHERE`'
            Files.readString(sandbox.home.resolve('genies/lamps').resolve(jafar.toString()).resolve('oillamp.toml')) =~ /(?m)^serve\s*=\s*"anywhere"/
            genie().hostAccess().saved().agui().serve() == HostAccess.Serving.ANYWHERE
            !genie().hostAccess().aguiChanged()

        and: 'Genies knows no address yet, so the page has none for a link'
            genie().hostAccess().aguiIdentity().isEmpty()
            genie().hostAccess().waitsForItsAguiAddress()
            genie().hostAccess().likelyAguiAddress() == ''

        when: 'Jafar wakes'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie().hostAccess().aguiServer().isPresent() }

        then: 'the page shows the server running with `ANYWHERE`, and the lamp\'s identity, 52 lowercase base32 characters'
            genie().hostAccess().aguiServer().orElseThrow().settings().serve() == HostAccess.Serving.ANYWHERE
            var identity = genie().hostAccess().aguiIdentity().orElseThrow()
            identity ==~ /[a-z2-7]{52}/
            !genie().hostAccess().waitsForItsAguiAddress()

        when: 'Jafar falls asleep'
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie().phase() == Genie.Phase.ASLEEP }

        then: 'the page shows no server, and keeps the identity'
            genie().hostAccess().aguiServer().isEmpty()
            genie().hostAccess().aguiIdentity() == Optional.of(identity)

        when: 'the user makes another token, as the page does while Jafar sleeps'
            var second = HostAccess.AguiToken.generate()

        then: 'its link is `lamp:`, the identity, and the token after `#token=`'
            genie().hostAccess().likelyAguiAddress() == 'lamp:' + identity
            second.withAddress(genie().hostAccess().likelyAguiAddress()) == "lamp:${identity}#token=${second.token()}" as String
    }

    def 'Genies keeps a lamp\'s address on its shelf, so it knows it from its next start on, before the genie wakes'() {
        reportInfo '''
            Let's consider Genies closing with Jafar, whose lamp served from anywhere and reported
            its identity, and Iago, whose lamp never did. `Shelf.keep` writes the genies into
            `genies.json`. When Genies starts again, `Shelf.genies()` gives Jafar back with the
            identity in `HostAccess.aguiIdentity()`, before Jafar wakes, and Iago with none.
        '''
        given: 'Jafar\'s lamp reported an identity, and Iago\'s none'
            var identity = 'k7q3mzx2a4bfh6yjc5ndwe2rtupl3vgo7xs4ikqa5mfzbj6hwyda'
            var shown = Genie.named('Jafar')
            shown = shown.withHostAccess(shown.hostAccess().withAguiIdentity(Optional.of(identity)))
            var iago = Genie.named('Iago')

        when: 'Genies puts both on its shelf, and reads them from it at its next start'
            new Shelf(tmp.resolve('shelf')).keep(Tuple.of(Genie, shown, iago))
            var found = new Shelf(tmp.resolve('shelf')).genies()

        then: 'Jafar has the identity, and Iago none'
            found*.name() == ['Jafar', 'Iago']
            found[0].hostAccess().aguiIdentity() == Optional.of(identity)
            found[1].hostAccess().aguiIdentity().isEmpty()
    }

    private Genie genie() { app.state().get().find(jafar).orElseThrow() }

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        var shown = genie()
        throw new AssertionError("never happened; the genie is ${shown.phase()} (${shown.activity()}), " +
                                 "its host access ${shown.hostAccess()}" as Object)
    }
}
