package gui

import dev.gui.Genies
import dev.gui.genie.Shelf
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.Settings
import oillamp.ScenarioHost
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple

import javax.swing.SwingUtilities
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Waking a genie, and changing its model, by the settings it goes by')
@Narrative('''
A genie may answer with a model of its own instead of the one every genie shares. Genies lights
its lamp with the model service, key and model of the settings it goes by, and changes the model
of an awake genie when those settings change: the shared settings, for the genies that use
them, and nothing for a genie with a model of its own; its own, for that genie alone, as the user
leaves the page where they set them.

Here the app is driven as its window drives it, through `Genies`; its lamps are oillamp's real
engine, in this JVM, on a simulated machine, with a stand-in pi. What Genies gave a lamp is read
from the engine's command lines, as the scenarios' launcher recorded them.
''')
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Giving_A_Genie_Its_Own_Model_Spec extends Specification {

    static final String SHARED = 'azure/gpt-6.1-sol'
    static final String SHARED_LATER = 'azure/gpt-6.2-sol'
    static final String OWN = 'tensorx/deepseek/deepseek-v4.1-flash'
    static final String OWN_LATER = 'tensorx/deepseek/deepseek-v4.2-flash'

    @TempDir Path tmp
    ScenarioHost sandbox
    Genies app
    UUID juniper
    UUID sage

    def setup() {
        sandbox = new ScenarioHost(tmp)
        sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(100))
                            .agent { String prompt -> 'You said: ' + prompt } }
        // Genies opens with Juniper, who has a model of her own, and Sage, who has none.
        var first = Genie.named('Juniper').withOwnModel(Optional.of(Settings.defaults().withModel(OWN)))
        var second = Genie.named('Sage')
        juniper = first.id()
        sage = second.id()
        app = Genies.open(sandbox.home.resolve('genies'), Tuple.of(Genie, first, second), Settings.defaults().withModel(SHARED), sandbox.launcher,
                          { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
    }

    def cleanup() {
        var done = new CountDownLatch(1)
        SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
        done.await(3, TimeUnit.MINUTES)
    }

    def 'Let\'s consider a genie with a model of its own and one without: each is lit with the model it goes by'() {
        when:
            wakeBoth()

        then:
            modelGivenWhenLit(juniper) == OWN
            modelGivenWhenLit(sage) == SHARED
    }

    def 'Let\'s consider the shared model changed while both are awake: only the genie that uses it is told'() {
        given:
            wakeBoth()

        when: 'the user changes the shared model, and leaves the settings page'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(it.settings().withModel(SHARED_LATER)).withPage(GeniesState.Page.SETTINGS) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withPage(GeniesState.Page.CHAT) } }

        then:
            eventually { toldModel(sage) == [SHARED_LATER] }
            toldModel(juniper).isEmpty()
    }

    def 'Let\'s consider a genie\'s own model changed: only that genie is told, as the user leaves its model'() {
        given:
            wakeBoth()

        when: 'the user changes Juniper\'s model on her model page'
            SwingUtilities.invokeAndWait { app.state().update { it.select(juniper).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.MODEL) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withOwnModel(juniper, Optional.of(it.settingsFor(juniper).withModel(OWN_LATER))) } }

        then: 'nothing yet: the user is still on the page'
            toldModel(juniper).isEmpty()

        when: 'and goes to another part of the page'
            SwingUtilities.invokeAndWait { app.state().update { it.withAccessTab(GeniesState.AccessTab.HOST) } }

        then:
            eventually { toldModel(juniper) == [OWN_LATER] }
            toldModel(sage).isEmpty()

        and: 'her model is kept on the shelf'
            new Shelf(sandbox.home.resolve('genies')).genies().find { it.id() == juniper }.ownModel().get().model() == OWN_LATER
    }

    def 'Let\'s consider a genie that gives up its own model: it answers with the shared one from then on'() {
        given:
            wakeBoth()

        when:
            SwingUtilities.invokeAndWait { app.state().update { it.select(juniper).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.MODEL) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withOwnModel(juniper, Optional.empty()) } }
            SwingUtilities.invokeAndWait { app.state().update { it.withPage(GeniesState.Page.CHAT) } }

        then:
            eventually { toldModel(juniper) == [SHARED] }
            toldModel(sage).isEmpty()
            new Shelf(sandbox.home.resolve('genies')).genies().find { it.id() == juniper }.ownModel().isEmpty()
    }

    def 'Let\'s consider a genie whose own model cannot be reached: it does not wake, and says why, where it can be set'() {
        given:
            SwingUtilities.invokeAndWait { app.state().update { it.withOwnModel(juniper, Optional.of(it.settingsFor(juniper).withModel(''))) } }

        when:
            SwingUtilities.invokeAndWait { app.wake(juniper) }

        then:
            app.state().get().find(juniper).get().phase() == Genie.Phase.ASLEEP
            app.state().get().find(juniper).get().transcript().entries().any { it.notice().isPresent() }
            sandbox.engines.findAll { it.arguments.first() == 'at' }.isEmpty()

        and: 'the window shows the genie\'s model page, where its model is set, and not the settings every genie shares'
            app.state().get().page() == GeniesState.Page.HOST_ACCESS
            app.state().get().accessTab() == GeniesState.AccessTab.MODEL
            app.state().get().selected() == juniper
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private void wakeBoth() {
        // One after the other: two lamps lit at once on the simulated machine fight for its ports.
        SwingUtilities.invokeAndWait { app.wake(juniper) }
        waitUntil(juniper) { it.phase() == Genie.Phase.READY }
        SwingUtilities.invokeAndWait { app.wake(sage) }
        waitUntil(sage) { it.phase() == Genie.Phase.READY }
    }

    /// The model the genie's lamp was lit with, from its engine's command line.
    private String modelGivenWhenLit(UUID genie) {
        var arguments = sandbox.engines.find { it.arguments.first() == 'at' && it.arguments.contains(app.lampOf(genie).toString()) }.arguments
        arguments[arguments.indexOf('--model') + 1]
    }

    /// The models the genie's lamp was told to answer with, since it was lit, in order.
    private List<String> toldModel(UUID genie) {
        sandbox.engines.findAll { it.arguments.size() > 3 && it.arguments[0] == 'agent' && it.arguments[1] == app.lampOf(genie).toString() && it.arguments[2] == 'model' }
                       .collect { it.arguments[3] }
    }

    private void eventually(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw new AssertionError('never happened' as Object)
    }

    private void waitUntil(UUID id, Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline) {
            if (condition(app.state().get().find(id).orElseThrow())) return
            Thread.sleep(20)
        }
        var shown = app.state().get().find(id).orElseThrow()
        throw new AssertionError("never happened; the genie is ${shown.phase()} (${shown.activity()})" as Object)
    }
}
