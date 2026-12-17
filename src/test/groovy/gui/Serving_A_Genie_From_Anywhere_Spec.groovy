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
device dials is the lamp's identity, 52 base32 characters, which the lamp makes as a key when
`serve = "anywhere"` is saved, and keeps. The lamp's configuration has it in
`LampConfig.Agui.identity()`, both the configuration that saving answers with and the one Genies
reads.

On the AG-UI part of a genie's access page, `HostAccess.Serving.ANYWHERE` stands for that value,
and `HostAccess.aguiIdentity()` holds the address as the lamp's configuration said last. A token
is made only while the genie sleeps, and shown only once, so its link,
`lamp:<identity>#token=<token>`, must be there as soon as the token is saved, without a wake.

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

    def 'Saving `ANYWHERE` with a new token gives the token\'s link `lamp:<identity>#token=<token>` at once, while Jafar sleeps'() {
        reportInfo '''
            Let's consider a user who opens the AG-UI part of sleeping Jafar's access page, chooses
            `HostAccess.Serving.ANYWHERE`, makes a token and saves. Jafar has never served from
            anywhere, so before saving, Genies knows no address: `aguiIdentity()` is empty,
            `waitsForItsAguiAddress()` is true, and `likelyAguiAddress()` is empty, so the page
            has no link to offer.

            `Genies.saveAgui` saves the change into the lamp's file with `config apply`, which
            makes the lamp's key and answers with its identity. So right after saving, without
            Jafar waking, `aguiIdentity()` holds the identity, 52 lowercase base32 characters, the
            same as the last 32 bytes of `.oillamp/keys/agui_ed25519.pub` in the lamp, and the
            token's link is `lamp:<identity>#token=<token>`.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the AG-UI part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.AGUI) } }
            waitUntil { genie().hostAccess().lamp() }

        when: 'the user chooses `ANYWHERE`, at a free port, and makes a new token'
            var port = new ServerSocket(0).withCloseable { it.localPort }
            var token = HostAccess.AguiToken.generate()
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAgui(
                        genie.hostAccess().draft().agui().withServe(HostAccess.Serving.ANYWHERE).withPort(port as String).withToken(token.sha256())))) } }
            }

        then: 'Genies knows no address yet, so the page has none for a link'
            genie().hostAccess().aguiIdentity().isEmpty()
            genie().hostAccess().waitsForItsAguiAddress()
            genie().hostAccess().likelyAguiAddress() == ''

        when: 'the user saves the AG-UI part'
            SwingUtilities.invokeAndWait { app.saveAgui(jafar) }
            waitUntil { !genie().hostAccess().busy() && genie().hostAccess().saved().agui().hashes().contains(token.sha256()) }

        then: 'the lamp\'s file says `serve = "anywhere"`, and Jafar still sleeps'
            Files.readString(lamp().resolve('oillamp.toml')) =~ /(?m)^serve\s*=\s*"anywhere"/
            genie().hostAccess().saved().agui().serve() == HostAccess.Serving.ANYWHERE
            genie().phase() == Genie.Phase.ASLEEP

        and: 'the page has the lamp\'s identity, the last 32 bytes of `agui_ed25519.pub` as 52 lowercase base32 characters'
            var identity = genie().hostAccess().aguiIdentity().orElseThrow()
            identity ==~ /[a-z2-7]{52}/
            identity == base32(Files.readAllBytes(lamp().resolve('.oillamp/keys/agui_ed25519.pub'))[-32..-1] as byte[])
            !genie().hostAccess().waitsForItsAguiAddress()

        and: 'the token\'s link is `lamp:`, the identity, and the token after `#token=`'
            genie().hostAccess().likelyAguiAddress() == 'lamp:' + identity
            token.withAddress(genie().hostAccess().likelyAguiAddress()) == "lamp:${identity}#token=${token.token()}" as String
    }

    def 'Genies reads the lamp\'s identity from its file when it starts again, and keeps no copy of it in `genies.json`'() {
        reportInfo '''
            The lamp keeps its key, so Genies needs no copy of the address. Let's consider Jafar,
            whose lamp serves from anywhere since the user saved `ANYWHERE`, and Genies quitting
            and opening again. `Shelf.keep` writes the genies into `genies.json`, which holds
            Jafar's id and name but nothing of the identity. When Genies opens again, Jafar is
            asleep, and Genies reads its access page from the lamp's configuration with
            `config show-effective`: `aguiIdentity()` is the same identity as before, without a wake.
        '''
        given: 'Jafar has a lamp, and the user saved `ANYWHERE` with a token on the AG-UI part of its access page while it sleeps'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.AGUI) } }
            waitUntil { genie().hostAccess().lamp() }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            var token = HostAccess.AguiToken.generate()
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAgui(
                        genie.hostAccess().draft().agui().withServe(HostAccess.Serving.ANYWHERE).withPort(port as String).withToken(token.sha256())))) } }
                app.saveAgui(jafar)
            }
            waitUntil { !genie().hostAccess().busy() && genie().hostAccess().aguiIdentity().isPresent() }
            var identity = genie().hostAccess().aguiIdentity().get()

        when: 'Genies quits, and opens again from the same directory, with the genies `Shelf.genies()` reads from `genies.json`'
            var done = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
            done.await(3, TimeUnit.MINUTES)
            var shelf = Files.readString(sandbox.home.resolve('genies').resolve('genies.json'))
            var kept = new Shelf(sandbox.home.resolve('genies')).genies()
            app = Genies.open(sandbox.home.resolve('genies'), kept, Settings.defaults(), sandbox.launcher,
                              { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            waitUntil { genie().hostAccess().read() && genie().hostAccess().aguiIdentity().isPresent() }

        then: '`genies.json` has Jafar, but not the identity'
            kept*.id() == [jafar]
            shelf.contains(jafar.toString())
            !shelf.contains(identity)

        and: 'Jafar sleeps, and its page has the same identity, read from the lamp'
            genie().phase() == Genie.Phase.ASLEEP
            genie().hostAccess().aguiIdentity() == Optional.of(identity)
    }

    private Genie genie() { app.state().get().find(jafar).orElseThrow() }

    private Path lamp() { sandbox.home.resolve('genies/lamps').resolve(jafar.toString()) }

    private static String base32(byte[] bytes) {
        var alphabet = 'abcdefghijklmnopqrstuvwxyz234567'
        var bits = bytes.collect { String.format('%8s', Integer.toBinaryString(it & 0xff)).replace(' ', '0') }.join('')
        bits += '0' * ((5 - bits.length() % 5) % 5)
        (0..<bits.length().intdiv(5)).collect { alphabet[Integer.parseInt(bits.substring(it * 5, it * 5 + 5), 2)] }.join('')
    }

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
