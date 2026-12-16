package gui

import dev.gui.Genies
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.HostAccess
import dev.gui.model.Settings
import oillamp.AgUiClient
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

@Title('Seeing a genie\'s AG-UI server on its access page')
@Narrative('''
A user who sets up a chat app for a genie needs to know whether the genie's AG-UI server runs,
where it listens, and, when the chat app cannot connect, why the server refused it. The lamp's
file says only how the server should run. So the AG-UI part of the access page shows the server
as the genie's lamp reports it while the genie is awake, `HostAccess.aguiServer()`: its address,
the `[agui]` settings it started with, and the chat apps that used it lately, each with what the
server did with their requests.

Here the app is driven as its window drives it, through `Genies`; its lamps are oillamp's real
engine, in this JVM, on a simulated machine, with a stand-in pi. A chat app talks to the genie's
AG-UI server over real HTTP on this machine. Every call to `Genies`, and every read of its state,
is written out in the scenario, on Swing's event thread, as the window makes it.
''')
@Subject([Genies, HostAccess])
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Seeing_A_Genies_AG_UI_Server_Spec extends Specification {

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

    def 'While the genie is awake, its access page shows where its AG-UI server listens, and which chat apps it served or refused'() {
        reportInfo '''
            Let's consider a user who switches Jafar's AG-UI server on, on this computer, at a free
            port, with one new token, and saves it while Jafar sleeps. Jafar wakes. Two chat apps
            try the server: `ChatApp/1.2 (Linux)` with the new token, and `ChatApp/1.2 (Phone)`
            with a token the user mistyped. The access page shows the server listening at
            `http://127.0.0.1:<port>`, with the settings the user saved, and both chat apps: the
            first served with the token whose SHA-256 begins with the first 8 digits of the one
            on the page, the second refused for an unknown token. When Jafar sleeps, the page
            shows no server.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the AG-UI part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.AGUI) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        and: 'the user switched the server on, on this computer, at a free port, with a new token, and saved it'
            var port = new ServerSocket(0).withCloseable { it.localPort }
            var token = HostAccess.AguiToken.generate()
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAgui(
                        genie.hostAccess().draft().agui().withServe(HostAccess.Serving.LOCAL).withPort(port as String).withToken(token.sha256())))) } }
                app.saveAgui(jafar)
            }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().saved().agui().serve() == HostAccess.Serving.LOCAL }

        and: 'while Jafar sleeps, the page shows no server'
            app.state().get().find(jafar).orElseThrow().hostAccess().aguiServer().isEmpty()

        when: 'Jafar wakes'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().aguiServer().isPresent() }

        then: 'the page shows the server listening at `http://127.0.0.1:<port>`, with the settings the user saved'
            var server = app.state().get().find(jafar).orElseThrow().hostAccess().aguiServer().orElseThrow()
            server.shortAddress() == "http://127.0.0.1:${port}"
            server.settings() == app.state().get().find(jafar).orElseThrow().hostAccess().saved().agui()
            !app.state().get().find(jafar).orElseThrow().hostAccess().aguiServerDiffers()

        and: 'no chat app has used it yet'
            server.clients().isEmpty()

        when: 'one chat app lists Jafar\'s threads with the new token, and another with a mistyped token'
            assert new AgUiClient(port, token.token()).request('GET', '/threads',
                    ['Authorization': 'Bearer ' + token.token(), 'User-Agent': 'ChatApp/1.2 (Linux)']).status == 200
            assert new AgUiClient(port, 'mistyped').request('GET', '/threads',
                    ['Authorization': 'Bearer mistyped', 'User-Agent': 'ChatApp/1.2 (Phone)']).status == 401
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().aguiServer().map { it.clients().size() == 2 }.orElse(false) }

        then: 'the page shows both, the latest first: the phone refused for an unknown token, the other served with the new token'
            var clients = app.state().get().find(jafar).orElseThrow().hostAccess().aguiServer().orElseThrow().clients()
            clients*.program() == ['ChatApp/1.2 (Phone)', 'ChatApp/1.2 (Linux)']
            clients*.answer() == [new HostAccess.AguiAnswer.UnknownToken(), new HostAccess.AguiAnswer.Served(token.sha256().substring(0, 8), '')]
            clients*.requests() == [1, 1]

        when: 'Jafar falls asleep'
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }

        then: 'the page shows no server'
            app.state().get().find(jafar).orElseThrow().hostAccess().aguiServer().isEmpty()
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
