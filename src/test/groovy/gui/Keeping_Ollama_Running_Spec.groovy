package gui

import com.sun.net.httpserver.HttpServer
import dev.cli.CliCommand
import dev.cli.LampPrompt
import dev.gui.Genies
import dev.gui.genie.OllamaKeeper
import dev.gui.model.Entry
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.Settings
import dev.lamp.Lamp
import oillamp.ScenarioHost
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple
import sprouts.Var

import javax.swing.SwingUtilities
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Keeping Ollama running for the genies')
@Narrative('''
A genie whose model runs on this computer needs Ollama for every answer. Ollama is a program of its
own, which can end while the genie is awake: the user ends it, it crashes, or the computer runs out
of memory. Genies then starts it again, so that the user does not have to know that it exists.

In these scenarios, the lamp is oillamp's real engine on a simulated machine, with a stand-in for
the agent. The `ollama` program is a shell script that notes that it was started; the scenario then
opens a small web server at Ollama's address, which answers as a running Ollama does.
''')
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Keeping_Ollama_Running_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host
    Genies app
    Var<GeniesState> state
    UUID jafar
    int port
    volatile HttpServer ollama
    /** Whether the Ollama that runs has answered Genies, which then knows that it started. */
    volatile boolean ollamaAnswered
    Thread computer
    /** For each question that reached the agent, whether Ollama ran by then. */
    final List<Boolean> ollamaRanWhenAsked = new CopyOnWriteArrayList<>()
    final List<String> prompts = new CopyOnWriteArrayList<>()
    /** While this is false, an Ollama that was started is not ready to answer yet. */
    volatile boolean ollamaIsQuick = true
    volatile int modelRequestsThatFail = 0

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)).agent { String prompt ->
            prompts << prompt
            ollamaRanWhenAsked << (ollama != null)
            if (modelRequestsThatFail > 0) {
                modelRequestsThatFail--
                throw new IllegalStateException('500 the connection to the model was closed')
            }
            'You said: ' + prompt
        } }
        port = new ServerSocket(0).withCloseable { it.localPort }
        var installed = Files.createDirectories(tmp.resolve('ollama/bin')).resolve('ollama')
        Files.writeString(installed, "#!/bin/sh\ntouch '${tmp}/ollama-started'\n")
        installed.toFile().setExecutable(true)
        computer = Thread.startDaemon {
            while (!Thread.interrupted()) {
                if (ollamaIsQuick && Files.deleteIfExists(tmp.resolve('ollama-started'))) startOllama()
                try { Thread.sleep(20) } catch (InterruptedException over) { return }
            }
        }
        var genie = Genie.named('Jafar')
        jafar = genie.id()
        var settings = Settings.defaults().withPlace(Settings.Place.THIS_MACHINE).withModel('genies/qwen3:8b')
        app = Genies.open(tmp.resolve('shelf'), Tuple.of(Genie, genie), settings, host.launcher,
                          { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() },
                          new OllamaKeeper(tmp.resolve('ollama'), URI.create("http://127.0.0.1:$port"), ''))
        state = app.state()
    }

    def cleanup() {
        var closed = new CountDownLatch(1)
        SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { closed.countDown() }) }
        closed.await(1, TimeUnit.MINUTES)
        computer.interrupt()
        ollama?.stop(0)
    }

    def 'When Ollama ended while a genie is awake, the user\'s next message starts it again before the genie gets the message'() {
        reportInfo """
            Let's consider Jafar, awake and answering with the model `genies/qwen3:8b` of the Ollama
            on this computer. While the user reads the last answer, Ollama ends. Nothing in the chat
            shows that, so the user simply writes the next message. Genies first starts Ollama, waits
            until it answers, and only then hands the message to Jafar.
        """
        given: 'Jafar woke, which started Ollama, and Ollama ended since'
            wakeJafar()
            endOllama()

        when: 'the user sends "Name a colour"'
            send('Name a colour')

        then: 'Jafar got the message once, when Ollama ran again, and answered it'
            waitUntil { answers() == ['You said: Name a colour'] }
            prompts == ['Name a colour']
            ollamaRanWhenAsked == [true]
    }

    def 'Once Genies started Ollama for a genie that woke, the model settings show that Ollama runs'() {
        reportInfo """
            Genies looked for Ollama as it opened, and found it installed but not running. Waking
            Jafar starts it. The settings and Jafar's own model page both show what Genies last
            found, so Genies looks again after it started Ollama. Otherwise they would go on saying
            that Ollama is not running, and offer to download models that it has.
        """
        expect: 'before Jafar wakes, Genies knows of no Ollama that runs'
            !state.get().ollama().found().isRunning()

        when: 'Jafar wakes'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { phase() == Genie.Phase.READY }

        then: 'the state behind the model settings names the version of the Ollama that runs now'
            waitUntil { state.get().ollama().found().version() == '0.40.26' }
    }

    def 'A message goes to the conversation it was written in, even if the user opens another one while Ollama starts'() {
        reportInfo """
            Ollama can take many seconds to start, and the user need not wait for it: they can read
            another of Jafar's conversations meanwhile. The message must not follow them there.
        """
        given: 'Jafar has two conversations, one that began with "ALPHA" and one that began with "BETA"'
            wakeJafar()
            send('ALPHA')
            waitUntil { phase() == Genie.Phase.READY && answers() == ['You said: ALPHA'] && !conversationShown().isEmpty() }
            var alpha = conversationShown()
            SwingUtilities.invokeAndWait { app.startAfresh(jafar) }
            waitUntil { answers() == [] && conversationShown().isEmpty() }
            send('BETA')
            waitUntil { phase() == Genie.Phase.READY && answers() == ['You said: BETA'] && !conversationShown().isEmpty() }
            var beta = conversationShown()

        and: 'Ollama ended, and starts slowly'
            endOllama()
            ollamaIsQuick = false

        when: 'the user sends "GAMMA" in the second conversation, and opens the first while Ollama starts'
            send('GAMMA')
            waitUntil { Files.exists(tmp.resolve('ollama-started')) }
            SwingUtilities.invokeAndWait { app.goTo(jafar, alpha, '') }
            waitUntil { conversationShown() == alpha }
            ollamaIsQuick = true

        then: 'the question and its answer are in the second conversation, and nowhere else'
            waitUntil { conversationsWith('You said: GAMMA') == [beta] }
            conversationsWith('GAMMA') == [beta]
    }

    def 'Stop, pressed while Ollama starts, keeps the message from being asked'() {
        given: 'Jafar is awake, and Ollama ended, and starts slowly'
            wakeJafar()
            endOllama()
            ollamaIsQuick = false

        when: 'the user sends a message, and presses Stop while Ollama starts'
            send('Delete my notes')
            waitUntil { Files.exists(tmp.resolve('ollama-started')) }
            SwingUtilities.invokeAndWait { app.stop(jafar) }

        then: 'Jafar is ready for another message at once'
            waitUntil { phase() == Genie.Phase.READY }

        when: 'Ollama is ready, and the user sends "Name a colour"'
            ollamaIsQuick = true
            send('Name a colour')

        then: 'that is the only message Jafar ever got'
            waitUntil { answers() == ['You said: Name a colour'] }
            prompts == ['Name a colour']
    }

    def 'When a request to the model fails in a run the user did not start, such as a job\'s, Genies starts Ollama again as well'() {
        reportInfo """
            A scheduled job runs while nobody looks. Here another program, joined to Jafar's lamp,
            starts the run, which is the same to Genies: a run that it did not send. The lamp
            reports `Retrying` when a request to the model failed, before the agent asks again.
        """
        given: 'Jafar is awake, and Ollama ended'
            wakeJafar()
            endOllama()
            modelRequestsThatFail = 1

        when: 'another program asks Jafar something, and the first request to the model fails'
            var other = host.client.join(app.lampOf(jafar))
            other.prompt(LampPrompt.fresh('Water the plants'), { })

        then: 'Ollama runs again'
            waitUntil { ollama != null }

        cleanup:
            other?.close()
    }

    def 'Genies starts no Ollama for a lamp that someone lit with `oillamp at`'() {
        reportInfo """
            Genies also shows lamps that were made and lit outside of it. Such a lamp answers with
            the model service that it was lit with, whatever the settings of Genies say. Here they
            say Ollama, and it is not even installed. Genies must not complain about that.
        """
        given: 'a computer without Ollama, and the errors that Genies reports'
            Files.delete(tmp.resolve('ollama/bin/ollama'))
            var errors = new CopyOnWriteArrayList<String>()
            var before = Thread.defaultUncaughtExceptionHandler
            Thread.setDefaultUncaughtExceptionHandler { _, error -> errors << error.toString() }

        and: 'the lamp "north", lit with `oillamp at`'
            var north = host.lampPath('north')
            var person = Thread.startDaemon { host.oillamp.run('at', north.toString(), '--no-viewer', '--no-shell', '--no-windows') }
            waitUntil { host.client.run(new CliCommand.List())*.lamp().contains(north) }

        when: 'Genies finds it and joins it, and the user sends it a message'
            SwingUtilities.invokeAndWait { app.lookForLamps() }
            waitUntil { state.get().genies().any { it.fromElsewhere() && it.phase() == Genie.Phase.READY } }
            send('Name a colour', state.get().genies().find { it.fromElsewhere() }.id())
            waitUntil { prompts == ['Name a colour'] }

        then: 'no error was reported'
            errors.isEmpty()

        cleanup:
            Thread.setDefaultUncaughtExceptionHandler(before)
            host.oillamp.run('stop', north.toString())
            person?.join(20_000)
    }

    def 'Where Linux runs Ollama as a service, Genies waits for Linux to start it again, instead of starting another'() {
        reportInfo """
            Ollama's own installer sets Ollama up as a service of systemd's, which starts it again 3
            seconds after it ended. The service has its models in a folder of its own. An Ollama
            that Genies started in those seconds would run as the user, take the service's address,
            and know none of these models.
        """
        given: 'the link that systemd keeps for a service that is switched on'
            var services = tmp.resolve('systemd')
            Files.createSymbolicLink(Files.createDirectories(services.resolve('default.target.wants')).resolve('ollama.service'), Path.of('/nowhere/ollama.service'))
            var keeper = new OllamaKeeper(tmp.resolve('ollama'), URI.create("http://127.0.0.1:$port"), '', services)

        when: 'Genies needs Ollama a moment before Linux starts it again'
            var linux = Thread.startDaemon { Thread.sleep(1500); startOllama() }
            keeper.start()

        then: 'the service answers, and Genies did not run the `ollama` program'
            ollama != null
            !Files.exists(tmp.resolve('ollama/serve.log'))

        cleanup:
            linux?.join()
    }

    def 'A genie that woke with Eden AI gets the user\'s message without Ollama being started, although the settings name Ollama since'() {
        reportInfo """
            A genie's lamp sends every request for a model to the service that the genie woke with,
            until the genie sleeps and wakes again. Let's consider Jafar, who woke with Eden AI and
            is still awake when the user chooses "On this computer" in the settings. Jafar goes on
            answering through Eden AI, so his messages need no Ollama. If Genies started it all the
            same, the message would wait for a program that Jafar does not use, and where Ollama is
            not installed, Genies would report an error.
        """
        given: 'Jafar woke with Eden AI, and Ollama does not run'
            chooseInTheSettings(Settings.Place.EDEN_AI)
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { phase() == Genie.Phase.READY }

        and: 'an Ollama that would not answer once it is started'
            ollamaIsQuick = false

        when: 'the user chooses "On this computer" in the settings, and sends Jafar "Name a colour"'
            chooseInTheSettings(Settings.Place.THIS_MACHINE)
            send('Name a colour')

        then: 'Jafar answers it, and Genies did not run the `ollama` program'
            waitUntil { answers() == ['You said: Name a colour'] }
            !Files.exists(tmp.resolve('ollama-started'))
    }

    def 'A genie that woke with a model of Ollama gets Ollama started again, although the settings name Eden AI since'() {
        reportInfo """
            A genie's lamp sends every request for a model to the service that the genie woke with,
            until the genie sleeps and wakes again. Let's consider Jafar, who woke with the model
            `genies/qwen3:8b` of the Ollama on this computer and is still awake when the user chooses
            Eden AI in the settings. Jafar's next answer still comes from Ollama, so Genies has to
            start Ollama again if it ended.
        """
        given: 'Jafar woke, which started Ollama'
            wakeJafar()

        when: 'the user chooses Eden AI in the settings, Ollama ends, and the user sends Jafar "Name a colour"'
            chooseInTheSettings(Settings.Place.EDEN_AI)
            endOllama()
            send('Name a colour')

        then: 'Ollama ran again by the time Jafar got the message, and Jafar answered it'
            waitUntil { answers() == ['You said: Name a colour'] }
            ollamaRanWhenAsked == [true]
    }

    def 'Whether an awake genie answers with a model on this computer depends on the settings it woke with'() {
        reportInfo """
            While a genie with a model on this computer thinks for long, the chat explains that such
            an answer can take minutes to begin. A genie's lamp sends every request for a model to
            the service that the genie woke with, until the genie sleeps and wakes again. So for a
            genie that is awake, `Genies.usesAModelOnThisComputer` must not follow a change of the
            settings.
        """
        given: 'Jafar woke with this row\'s place for the model'
            chooseInTheSettings(wokeWith)
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { phase() == Genie.Phase.READY }

        when: 'the user chooses the other place in the settings'
            chooseInTheSettings(chosenSince)

        then: 'the answer is still the one for the place that Jafar woke with'
            app.usesAModelOnThisComputer(jafar) == onThisComputer

        where:
            wokeWith                    | chosenSince                 || onThisComputer
            Settings.Place.THIS_MACHINE | Settings.Place.EDEN_AI      || true
            Settings.Place.EDEN_AI      | Settings.Place.THIS_MACHINE || false
    }

    private void chooseInTheSettings(Settings.Place place) {
        SwingUtilities.invokeAndWait { state.update { it.withSettings(it.settings().withPlace(place)) } }
    }

    private void wakeJafar() {
        SwingUtilities.invokeAndWait { app.wake(jafar) }
        waitUntil { phase() == Genie.Phase.READY && ollamaAnswered }
    }

    private void endOllama() {
        ollama.stop(0)
        ollama = null
    }

    private void send(String text, UUID genie = jafar) {
        SwingUtilities.invokeAndWait { state.update { it.select(genie).update(genie) { it.withDraft(text) } } }
        SwingUtilities.invokeAndWait { app.send() }
    }

    /** The file of the conversation Jafar's chat shows, or empty for a new one. */
    private String conversationShown() { state.get().find(jafar).get().conversations().here().file() }

    /** The files of Jafar's conversations in which someone said exactly `text`. */
    private List<String> conversationsWith(String text) {
        Lamp.conversations(app.lampOf(jafar)).findAll { it.line().any { it.message().text() == text } }*.file()
    }

    private List<String> answers() {
        state.get().find(jafar).get().transcript().entries().findAll { it.kind() == Entry.Kind.GENIE && !it.isWriting() }*.text()
    }

    private Genie.Phase phase() { state.get().find(jafar).get().phase() }

    /** What `ollama serve` does: from now on, Ollama answers at its address. */
    private void startOllama() {
        var server = HttpServer.create(new InetSocketAddress('127.0.0.1', port), 0)
        server.createContext('/api/') { exchange ->
            var answer = '{"version":"0.40.26","models":[]}'.bytes
            exchange.sendResponseHeaders(200, answer.length)
            exchange.responseBody.withCloseable { it.write(answer) }
            ollamaAnswered = true
        }
        server.start()
        ollama = server
    }

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw new AssertionError("never happened; the genie is ${phase()}, and the chat says ${answers()}" as Object)
    }
}
