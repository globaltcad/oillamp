package gui

import dev.gui.Genies
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.HostAccess
import dev.gui.model.Lang
import dev.gui.model.Settings
import dev.lamp.Lamp
import dev.lamp.LampHostAccess
import dev.lamp.LampNetworkDecision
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

@Title('Where a genie\'s sandbox may connect to, read from its lamp and written into it')
@Narrative('''
A genie's sandbox has no network of its own. Every connection a program in it makes goes
through oillamp's proxy on this computer, which decides with the `[network]` table of the
genie's lamp's `oillamp.toml`. Genies shows that table on the Web part of the genie's access
page, `GeniesState.AccessTab.WEB`, beside the `[web]` table, and writes both back with the
Web part's Save, `Genies.saveWeb`, through the Lamp API's `LampDirectory.network(Lamp.Network)`
and `LampDirectory.web(Lamp.Web)`:

| On the page, in `HostAccess.Network` | In the lamp's file, under `[network]` |
|---|---|
| `byDefault`: Allowed or Shut off, for a connection no rule matches | `default`, `allow` or `deny` |
| `rules`: in the order they are checked, the first match deciding | `[[network.rules]]` |
| each rule's `label`, `action`, and its `hosts`, `cidrs` and `ports`, one per line | `label`, `action`, `hosts`, `cidrs`, `ports` |
| `forwards`: fixed ways from a port in the sandbox to one address | `[[network.forwards]]` |
| `logAllowed`, `consoleDenied`: what the network log records and reports | `log_allowed`, `console_denied` |

The model service, the MCP servers and the forwards are not connections through the proxy:
oillamp makes them itself, so the rules never stop them, and Shut off leaves them working.

Here the app is driven as its window drives it, through `Genies`; its lamps are oillamp's real
engine, in this JVM, on a simulated machine, with a stand-in pi.

Each scenario reads on its own, and shows how the window talks to the app: every call to
`Genies`, and every read of its state, is written out where it happens, on Swing's event
thread as the window makes it. No helper method stands between a scenario and that API, as
one would hide the API the scenario is about; repeating a call is fine, hiding one is not.
Helpers that do not touch the app, such as waiting for a condition, are fine.
''')
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Configuring_A_Genies_Connections_Spec extends Specification {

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

    def 'A new lamp lets the sandbox reach the internet, except through the two rules oillamp ships'() {
        reportInfo '''
            Let's consider Jafar, woken once, so that it has a lamp that nobody changed. When the
            user opens the Web part of its access page, Genies reads the `[network]` table with
            `LampDirectory.network()`. A new lamp's file has no rules of its own, and oillamp
            then decides with the two it ships, which refuse Eden AI's global endpoint and the
            private, internal and loopback networks. The page shows those two as the first rules,
            each with its label and what it matches, with the internet Allowed for everything
            else: `HostAccess.Network.DEFAULTS`.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }

        when: 'the user opens the Web part of Jafar\'s access page'
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.WEB) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        then: 'the page shows the internet allowed, and oillamp\'s two refusing rules first'
            var network = app.state().get().find(jafar).orElseThrow().hostAccess().saved().network()
            network == HostAccess.Network.DEFAULTS
            network.byDefault() == HostAccess.Decision.ALLOW
            network.rules()*.label() == ['Eden AI only through its EU endpoint', 'block private, internal and loopback ranges']
            network.rules()*.action() == [HostAccess.Decision.DENY, HostAccess.Decision.DENY]
            network.rules().first().hostList() == Tuple.of(String, 'api.edenai.run')
            network.rules().last().cidrList().contains('10.0.0.0/8')
            network.forwards().isEmpty()
    }

    def 'Saving the Web part writes the internet switch, the rules in the order the user put them, and the forwards into `[network]`'() {
        reportInfo '''
            Let's consider a user who wants Jafar to install Python packages and nothing else from
            the internet, and to reach the company's model server. On the Web part they choose
            Shut off, `byDefault = DENY`. They add a rule, which comes at the bottom of the list,
            name it, let it allow `pypi.org` and `*.pythonhosted.org` on port 443, and move it to
            the top with `HostAccess.Network.withRuleMoved`, where it is checked first. They type
            a forward to add, `HostAccess.Forward.typed`: the name `llm`, the port `9000` in the
            sandbox and the target `llm.corp.example.com:8000`. They press the Web part's Save,
            `Genies.saveWeb`, while Jafar sleeps. Genies writes `[network]` with
            `LampDirectory.network(Lamp.Network)`, each list of a rule split into its lines. The
            page then shows the table as the file now has it, with nothing left to save, and the
            host access in `[host_access]` stays as it was.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }

        and: 'the user opened the Web part of its access page'
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.WEB) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user shuts the internet off, adds a rule for PyPI and moves it to the top, and adds a forward'
            var pypi = HostAccess.Rule.NEW.withLabel('Python packages').withHosts('pypi.org\n*.pythonhosted.org').withPorts('443')
            var llm = HostAccess.Forward.typed('llm', '9000', 'llm.corp.example.com:8000').orElseThrow()
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withNetwork(
                        genie.hostAccess().draft().network().withByDefault(HostAccess.Decision.DENY).withRuleAdded(pypi).withRuleMoved(2, 0).with(llm)))) } }
            }

        then: 'the Web part has changes to save, and the rule for PyPI is now the first, above oillamp\'s two'
            app.state().get().find(jafar).orElseThrow().hostAccess().webChanged()
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().network().rules()*.label() ==
                ['Python packages', 'Eden AI only through its EU endpoint', 'block private, internal and loopback ranges']

        when: 'the user presses the Web part\'s Save'
            SwingUtilities.invokeAndWait { app.saveWeb(jafar) }

        then: 'the page shows the table as the file now has it, with nothing left to save'
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().saved().network().byDefault() == HostAccess.Decision.DENY && !app.state().get().find(jafar).orElseThrow().hostAccess().busy() }
            !app.state().get().find(jafar).orElseThrow().hostAccess().changed()
            app.state().get().find(jafar).orElseThrow().hostAccess().saved().network().rules()*.label() ==
                ['Python packages', 'Eden AI only through its EU endpoint', 'block private, internal and loopback ranges']

        and: 'the lamp\'s file has the rules in that order, each list item by item, and the forward, as the Lamp API reads them'
            var written = Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher).network()
            written.byDefault() == LampNetworkDecision.DENY
            written.rules().first() == new Lamp.Network.Rule('Python packages', LampNetworkDecision.ALLOW,
                    Tuple.of(String, 'pypi.org', '*.pythonhosted.org'), Tuple.of(String, '443'), Tuple.of(String))
            written.rules().size() == 3
            written.forwards() == Tuple.of(Lamp.Network.Forward, new Lamp.Network.Forward('llm', 9000, 'llm.corp.example.com:8000'))

        and: 'the host access is still off, as in a new lamp'
            Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher).hostAccess().may() == LampHostAccess.NOTHING
    }

    def 'Moving a rule changes only where it is checked, and Undo changes on the Web part puts it back while the Host part keeps its changes'() {
        reportInfo '''
            Let's consider a user who moves oillamp's rule against private networks above the one
            against Eden AI's global endpoint: `HostAccess.Network.withRuleMoved(1, 0)` moves the
            second rule to the top, and the others keep their order around it. Moving a rule
            past the top or the bottom of the list changes nothing. Before saving, they also
            change the Host part, letting Jafar read files. Undo changes on the Web part,
            `HostAccess.withoutWebChanges`, puts the rules back as the lamp's file has them,
            and leaves the Host part's change on the page, not saved yet.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the Web part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.WEB) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user moves the second rule to the top, tries to move the first one higher still, and lets Jafar read files on the Host part'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft()
                        .withNetwork(genie.hostAccess().draft().network().withRuleMoved(1, 0).withRuleMoved(0, -1))
                        .withMay(HostAccess.May.READ))) } }
            }

        then: 'the rule against private networks is checked first, and both parts have changes to save'
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().network().rules()*.label() ==
                ['block private, internal and loopback ranges', 'Eden AI only through its EU endpoint']
            app.state().get().find(jafar).orElseThrow().hostAccess().webChanged()
            app.state().get().find(jafar).orElseThrow().hostAccess().hostAccessChanged()

        when: 'the user presses Undo changes on the Web part'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withoutWebChanges()) } } }

        then: 'the rules are in the order the lamp\'s file has them, and the Host part still lets Jafar read files'
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().network() == HostAccess.Network.DEFAULTS
            !app.state().get().find(jafar).orElseThrow().hostAccess().webChanged()
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().may() == HostAccess.May.READ
    }

    def 'A rule that oillamp would refuse is named on the Web part before saving, and Save does not send it'() {
        reportInfo '''
            Let's consider a user who adds a rule with a mistake that oillamp would refuse to
            write into the lamp's file: a rule without a name, which the network log and a
            refused program would have nothing to quote by; a host that is neither a name, `*.`
            and a name, nor `*`; a port that is neither a number from 1 to 65535 nor a range; or
            a network without its prefix length. The Web part says which, in the language Genies
            speaks, with `HostAccess.Rules.webMistake()`, and its Save, `Genies.saveWeb`, sends
            nothing while there is one: the lamp's file keeps oillamp's two rules.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the Web part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.WEB) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user adds the rule with the mistake, and presses Save'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withNetwork(
                        genie.hostAccess().draft().network().withRuleAdded(rule)))) } }
                app.saveWeb(jafar)
            }

        then: 'the page names the mistake, and nothing is on its way'
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().webMistake().orElseThrow().words(Lang.ENGLISH) == said
            !app.state().get().find(jafar).orElseThrow().hostAccess().busy()

        and: 'the lamp\'s file still has oillamp\'s two rules only, as the Lamp API reads it'
            Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher).network().rules().size() == 2

        where:
            rule                                                                      || said
            HostAccess.Rule.NEW.withHosts('pypi.org')                                 || 'Rule 3 has no name. Give it one: the network log quotes it.'
            HostAccess.Rule.NEW.withLabel('PyPI').withHosts('https://pypi.org')       || '"https://pypi.org" is not a host. Write a name such as pypi.org, *. and a name, or *.'
            HostAccess.Rule.NEW.withLabel('Web').withPorts('443\n70000')              || '"70000" is not a port. Write a number from 1 to 65535, or a range such as 8000-8100.'
            HostAccess.Rule.NEW.withLabel('Office').withCidrs('192.168.1.0')          || '"192.168.1.0" is not a network. Write an address with its prefix length, such as 10.0.0.0/8.'
    }

    def 'While the genie is awake, the Web part\'s Save does not write `[network]`, and its lamp keeps the rules it woke with'() {
        reportInfo '''
            Let's consider a user who, while Jafar is awake, chooses Shut off on the Web part of
            its access page. A session reads the lamp's file only as it starts, and oillamp
            refuses to write `[network]` while one runs; the page only offers Save while the
            genie sleeps, and says so. Should the Web part's Save, `Genies.saveWeb`, be called
            while Jafar is awake all the same, Genies sends nothing: nothing is on its way, the
            page keeps the user's draft, and the lamp's file keeps `default = "allow"`.
        '''
        given: 'Jafar is awake, and the user opened the Web part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.WEB) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user chooses Shut off, and Save is called'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withNetwork(
                        genie.hostAccess().draft().network().withByDefault(HostAccess.Decision.DENY)))) } }
                app.saveWeb(jafar)
            }

        then: 'nothing is on its way, and the page keeps Shut off as the user\'s draft, while Allowed stays saved'
            !app.state().get().find(jafar).orElseThrow().hostAccess().busy()
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().network().byDefault() == HostAccess.Decision.DENY
            app.state().get().find(jafar).orElseThrow().hostAccess().saved().network().byDefault() == HostAccess.Decision.ALLOW

        and: 'the lamp\'s file still allows the internet, as the Lamp API reads it'
            Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher).network().byDefault() == LampNetworkDecision.ALLOW
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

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
