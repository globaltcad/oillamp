package gui

import dev.gui.Genies
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.HostAccess
import dev.gui.model.Lang
import dev.gui.model.Settings
import dev.lamp.Lamp
import dev.lamp.LampAguiServing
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
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Where a genie\'s sandbox may connect to, the MCP servers it gets, and the chat apps that may talk to it, read from its lamp and written into it')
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

An MCP server gives the genie's agent tools it does not have built in. The MCP part of the
access page, `GeniesState.AccessTab.MCP`, shows the lamp's own servers, `[[network.mcp]]`, and
writes them back with its Save, `Genies.saveMcp`, through `LampDirectory.mcpServers(Tuple)`. A
token the user pastes for a server is not written there: Genies keeps it itself, as it keeps
the model key, and hands it to the lamp with `LampDirectory.mcpToken` each time the genie
wakes. The servers in the user's own `~/.config/oillamp/config.toml`, which every lamp gets,
are shown apart, and not changed.

Other chat apps may talk to the genie while it is awake over AG-UI, a server its lamp's session
runs: the AG-UI part, `GeniesState.AccessTab.AGUI`, shows the `[agui]` table and writes it back
with its Save, `Genies.saveAgui`, through `LampDirectory.agui(Lamp.Agui)`. Whoever holds one of
its tokens can do what the genie can, so the file keeps only each token's SHA-256, and so does
Genies.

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

    def 'The MCP part shows the lamp\'s own MCP servers apart from the user\'s servers for all lamps, which a server of its own with the same name replaces'() {
        reportInfo '''
            Let's consider a user whose `~/.config/oillamp/config.toml` lists two MCP servers that
            every lamp of theirs gets, `docs` and `calendar`, while Jafar's lamp lists a server
            of its own, also called `docs`, which a program wrote with the Lamp API. When the user
            opens the MCP part of Jafar's access page, `GeniesState.AccessTab.MCP`, Genies reads
            both lists with `LampDirectory.mcpServers()`. The page shows the lamp's own servers in
            the draft, `HostAccess.Rules.mcpServers()`, which the user may change, and the user's
            servers for all lamps apart, in `HostAccess.userWideMcp()`, which Genies only shows:
            they belong to the user's own file. The lamp's own `docs` replaces the user's `docs`
            in Jafar's sessions.
        '''
        given: 'the user\'s own file lists `docs` and `calendar` for all their lamps'
            sandbox.givenGlobalConfig("""\
                [[network.mcp]]
                name = "docs"
                url = "https://docs.example.com/mcp"

                [[network.mcp]]
                name = "calendar"
                url = "https://calendar.example.com/mcp"
                bearer_token_env = "CALENDAR_TOKEN"
                """.stripIndent())

        and: 'Jafar woke once, so it has a lamp, and sleeps, and a program gave the lamp a `docs` of its own'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher)
                .mcpServers(Tuple.of(Lamp.McpServer, new Lamp.McpServer('docs', URI.create('http://127.0.0.1:7801/mcp'), '', 'Our own docs')))

        when: 'the user opens the MCP part of Jafar\'s access page'
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.MCP) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        then: 'the draft holds the lamp\'s own `docs`, without a pasted token'
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().mcpServers() ==
                Tuple.of(HostAccess.McpServer, new HostAccess.McpServer('docs', 'http://127.0.0.1:7801/mcp', 'Our own docs', '', ''))

        and: 'the user\'s servers for all lamps are shown apart, `calendar` with the variable its token comes from'
            app.state().get().find(jafar).orElseThrow().hostAccess().userWideMcp() == Tuple.of(HostAccess.McpServer,
                new HostAccess.McpServer('docs', 'https://docs.example.com/mcp', '', '', ''),
                new HostAccess.McpServer('calendar', 'https://calendar.example.com/mcp', '', 'CALENDAR_TOKEN', ''))
    }

    def 'A token pasted for an MCP server is kept by Genies in a file only the user can read, reaches the engine as the genie wakes, and never enters oillamp.toml'() {
        reportInfo '''
            Let's consider a user who gives Jafar the team wiki as an MCP server. On the MCP part
            of its access page they add a server, name it `wiki`, type its address, and paste its
            token, `HostAccess.McpServer.token()`, rather than naming a variable that holds it.
            They press the MCP part's Save, `Genies.saveMcp`, while Jafar sleeps. Genies writes the
            server into the lamp's `[[network.mcp]]` with `LampDirectory.mcpServers(Tuple)`,
            without any token, and keeps the pasted token in its own `mcp-tokens.json`, a file
            only this user may read or write, as it keeps the model key. When Jafar wakes, Genies
            hands the token to the lamp with `LampDirectory.mcpToken("wiki", token)`, and the
            engine gets it in its environment, as `OILLAMP_MCP_TOKEN_WIKI`, never on its command
            line. oillamp adds it to the agent's requests on this computer, so it never enters
            the sandbox.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the MCP part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.MCP) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user adds `wiki` with its address and a pasted token, and presses the MCP part\'s Save'
            var wiki = HostAccess.McpServer.NEW.withName('wiki').withUrl('https://wiki.example.com/mcp').withToken('tok-pasted-7f3a')
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withMcpServers(
                        genie.hostAccess().draft().mcpServers().add(wiki)))) } }
                app.saveMcp(jafar)
            }

        then: 'the page shows `wiki` with its token as kept, with nothing left to save'
            waitUntil { !app.state().get().find(jafar).orElseThrow().hostAccess().saved().mcpServers().isEmpty() && !app.state().get().find(jafar).orElseThrow().hostAccess().busy() }
            app.state().get().find(jafar).orElseThrow().hostAccess().saved().mcpServers() == Tuple.of(HostAccess.McpServer, wiki)
            !app.state().get().find(jafar).orElseThrow().hostAccess().changed()

        and: 'the lamp\'s file lists `wiki` without a token variable, and holds no token, as the Lamp API reads it'
            Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher).mcpServers().own() ==
                Tuple.of(Lamp.McpServer, new Lamp.McpServer('wiki', URI.create('https://wiki.example.com/mcp'), '', ''))
            !Files.readString(app.lampOf(jafar).resolve('oillamp.toml')).contains('tok-pasted-7f3a')

        and: 'Genies\' own `mcp-tokens.json` holds the token, readable and writable by this user only'
            var kept = sandbox.home.resolve('genies').resolve('mcp-tokens.json')
            Files.readString(kept).contains('tok-pasted-7f3a')
            PosixFilePermissions.toString(Files.getPosixFilePermissions(kept)) == 'rw-------'

        when: 'Jafar wakes'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }

        then: 'the engine that runs its session has the token in its environment, and only the variable\'s name on its command line'
            var engine = sandbox.engines.find { it.arguments.contains('--mcp-token-env') }
            engine.arguments.contains('wiki=OILLAMP_MCP_TOKEN_WIKI')
            !engine.arguments.any { it.contains('tok-pasted-7f3a') }
            engine.environment['OILLAMP_MCP_TOKEN_WIKI'] == 'tok-pasted-7f3a'
    }

    def 'Undo changes on the MCP part takes back the servers and tokens the user changed, and leaves the other parts\' changes'() {
        reportInfo '''
            Let's consider a user who, on the MCP part of Jafar's access page, adds a server with a
            pasted token, and on the Web part shuts the internet off, without saving either. The
            MCP part has changes to save, `HostAccess.mcpChanged()`. Undo changes on the MCP part,
            `HostAccess.withoutMcpChanges`, puts the lamp's own servers back as the lamp and
            Genies keep them, here none, and so drops the pasted token; Shut off stays on the
            Web part, not saved yet.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the MCP part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.MCP) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user adds a server with a pasted token, and shuts the internet off on the Web part'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft()
                        .withMcpServers(Tuple.of(HostAccess.McpServer, HostAccess.McpServer.NEW.withName('wiki').withUrl('https://wiki.example.com/mcp').withToken('tok-pasted-7f3a')))
                        .withNetwork(genie.hostAccess().draft().network().withByDefault(HostAccess.Decision.DENY)))) } }
            }

        then: 'both parts have changes to save'
            app.state().get().find(jafar).orElseThrow().hostAccess().mcpChanged()
            app.state().get().find(jafar).orElseThrow().hostAccess().webChanged()

        when: 'the user presses Undo changes on the MCP part'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withoutMcpChanges()) } } }

        then: 'the lamp has no servers of its own on the page, and the internet is still shut off on the Web part'
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().mcpServers().isEmpty()
            !app.state().get().find(jafar).orElseThrow().hostAccess().mcpChanged()
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().network().byDefault() == HostAccess.Decision.DENY
    }

    def 'An MCP server that oillamp would refuse is named on the MCP part before saving, and Save does not send it'() {
        reportInfo '''
            Let's consider a user who adds an MCP server that oillamp would refuse to write into
            the lamp's file: a name other than up to 32 lowercase letters, digits and dashes, or
            the name `oillamp`, which oillamp's own tools have; an address that is not `http://`
            or `https://` with a host; or a token variable that is not the name of an environment
            variable. The MCP part says which, in the language Genies speaks, with
            `HostAccess.Rules.mcpMistake()`, and its Save, `Genies.saveMcp`, sends nothing while
            there is one: the lamp's file lists no servers.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the MCP part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.MCP) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user adds the server with the mistake, and presses Save'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withMcpServers(Tuple.of(HostAccess.McpServer, server)))) } }
                app.saveMcp(jafar)
            }

        then: 'the page names the mistake, and nothing is on its way'
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().mcpMistake().orElseThrow().words(Lang.ENGLISH) == said
            !app.state().get().find(jafar).orElseThrow().hostAccess().busy()

        and: 'the lamp\'s file lists no MCP servers of its own, as the Lamp API reads it'
            Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher).mcpServers().own().isEmpty()

        where:
            server                                                                                                       || said
            HostAccess.McpServer.NEW.withName('Team Wiki').withUrl('https://wiki.example.com/mcp')                       || '"Team Wiki" cannot name an MCP server. Use up to 32 lowercase letters, digits and dashes, other than oillamp.'
            HostAccess.McpServer.NEW.withName('oillamp').withUrl('https://wiki.example.com/mcp')                         || '"oillamp" cannot name an MCP server. Use up to 32 lowercase letters, digits and dashes, other than oillamp.'
            HostAccess.McpServer.NEW.withName('wiki').withUrl('wiki.example.com/mcp')                                    || '"wiki.example.com/mcp" is not an MCP server\'s address. Write one starting with https:// or http://.'
            HostAccess.McpServer.NEW.withName('wiki').withUrl('https://wiki.example.com/mcp').withTokenEnv('WIKI-TOKEN') || '"WIKI-TOKEN" is not the name of an environment variable. Use letters, digits and underscores, such as WIKI_TOKEN.'
    }

    def 'While the genie is awake, the MCP part\'s Save writes neither its servers nor their tokens'() {
        reportInfo '''
            Let's consider a user who, while Jafar is awake, adds an MCP server with a pasted token
            on the MCP part of its access page. A session reads the lamp's MCP servers and their
            tokens only as it starts, and oillamp refuses to change `[[network.mcp]]` while one
            runs; the page only offers Save while the genie sleeps, and says so. Should the MCP
            part's Save, `Genies.saveMcp`, be called while Jafar is awake all the same, Genies
            sends nothing and keeps nothing: nothing is on its way, the page keeps the user's
            draft, the lamp's file lists no server, and Genies keeps no token.
        '''
        given: 'Jafar is awake, and the user opened the MCP part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.MCP) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user adds a server with a pasted token, and Save is called'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withMcpServers(Tuple.of(HostAccess.McpServer,
                        HostAccess.McpServer.NEW.withName('wiki').withUrl('https://wiki.example.com/mcp').withToken('tok-pasted-7f3a'))))) } }
                app.saveMcp(jafar)
            }

        then: 'nothing is on its way, and the page keeps the server as the user\'s draft'
            !app.state().get().find(jafar).orElseThrow().hostAccess().busy()
            app.state().get().find(jafar).orElseThrow().hostAccess().mcpChanged()

        and: 'the lamp\'s file lists no server, and Genies keeps no token'
            Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher).mcpServers().own().isEmpty()
            !Files.exists(sandbox.home.resolve('genies').resolve('mcp-tokens.json'))
    }

    def 'A new AG-UI token is shown once: only its SHA-256 goes into the lamp\'s file, and the token itself is written nowhere'() {
        reportInfo '''
            Let's consider a user who wants to talk to Jafar from a chat app on their phone. On the
            AG-UI part of Jafar's access page, `GeniesState.AccessTab.AGUI`, they choose a server
            on this computer, `HostAccess.Serving.LOCAL`, and press New token. The page makes the
            token with `HostAccess.AguiToken.generate()`: 32 bytes from a `SecureRandom`, as 64
            hexadecimal digits, and its SHA-256. It shows the token once, for the user to copy,
            and adds only the SHA-256 to the draft, `HostAccess.Agui.withToken`. They press the
            AG-UI part's Save, `Genies.saveAgui`, while Jafar sleeps. Genies writes `[agui]` with
            `LampDirectory.agui(Lamp.Agui)`, whose `tokens_as_sha256` holds the hash: oillamp
            checks a chat app's token against it. The token itself is in no file, neither in
            the lamp nor on Genies' shelf.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the AG-UI part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.AGUI) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the page makes a new token'
            var token = HostAccess.AguiToken.generate()

        then: 'it is 64 hexadecimal digits, and its SHA-256 is the one oillamp computes from its text'
            token.token() ==~ /[0-9a-f]{64}/
            token.sha256() == MessageDigest.getInstance('SHA-256').digest(token.token().getBytes('UTF-8')).encodeHex().toString()

        when: 'the user chooses a server on this computer, the hash goes into the draft, and the user presses the AG-UI part\'s Save'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAgui(
                        genie.hostAccess().draft().agui().withServe(HostAccess.Serving.LOCAL).withToken(token.sha256())))) } }
                app.saveAgui(jafar)
            }

        then: 'the page shows the server with the hash as the file now has it, with nothing left to save'
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().saved().agui().serve() == HostAccess.Serving.LOCAL && !app.state().get().find(jafar).orElseThrow().hostAccess().busy() }
            app.state().get().find(jafar).orElseThrow().hostAccess().saved().agui().hashes() == Tuple.of(String, token.sha256())
            !app.state().get().find(jafar).orElseThrow().hostAccess().changed()

        and: 'the lamp\'s file serves on this computer, on port 7700, with the hash, as the Lamp API reads it'
            Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher).agui() ==
                new Lamp.Agui(LampAguiServing.LOCAL, 7700, Tuple.of(String, token.sha256()), Tuple.of(String), Tuple.of(String))

        and: 'no file of the lamp, and none on Genies\' shelf, holds the token itself'
            filesHolding(sandbox.home, token.token()).isEmpty()
    }

    def 'Undo changes on the AG-UI part takes back its changes only, and a server that is off is not checked'() {
        reportInfo '''
            Let's consider a user who, on the AG-UI part of Jafar's access page, types a port that
            is no port, `80`, while the server is off, `HostAccess.Serving.OFF`. oillamp keeps the
            values of a server that is off without checking them, so the page names no mistake,
            `HostAccess.Rules.aguiMistake()`. Once they open the server to other machines, it names
            the port, since 80 is below 1024. They also let Jafar read files on the Host part.
            Undo changes on the AG-UI part, `HostAccess.withoutAguiChanges`, puts the `[agui]`
            table back as the lamp's file has it, off on port 7700, and leaves the Host part's
            change on the page, not saved yet.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the AG-UI part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.AGUI) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user types port 80 while the server is off, and lets Jafar read files on the Host part'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft()
                        .withAgui(genie.hostAccess().draft().agui().withPort('80'))
                        .withMay(HostAccess.May.READ))) } }
            }

        then: 'the AG-UI part has changes to save, and names no mistake'
            app.state().get().find(jafar).orElseThrow().hostAccess().aguiChanged()
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().aguiMistake().isEmpty()

        when: 'the user opens the server to other machines'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft()
                        .withAgui(genie.hostAccess().draft().agui().withServe(HostAccess.Serving.OPEN)))) } }
            }

        then: 'the page names the port'
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().aguiMistake().orElseThrow().words(Lang.ENGLISH) ==
                '"80" is not a port it can listen on. Write a number from 1024 to 65535.'

        when: 'the user presses Undo changes on the AG-UI part'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withoutAguiChanges()) } } }

        then: 'the server is off on port 7700 again, and the Host part still lets Jafar read files'
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().agui() == HostAccess.Agui.DEFAULTS
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().may() == HostAccess.May.READ
    }

    def 'An `[agui]` table that oillamp would refuse is named on the AG-UI part before saving, and Save does not send it'() {
        reportInfo '''
            Let's consider a user who turns the AG-UI server on with a mistake that oillamp would
            refuse: no token, so that no chat app could sign in; a web page given with a path,
            where only its origin counts; or, for a server open to other machines, a name with
            capitals, where oillamp takes lowercase host names. The AG-UI part says which, in the
            language Genies speaks, with `HostAccess.Rules.aguiMistake()`, and its Save,
            `Genies.saveAgui`, sends nothing while there is one: the lamp's server stays off.
        '''
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the AG-UI part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.AGUI) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user turns the server on with the mistake, and presses Save'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAgui(agui))) } }
                app.saveAgui(jafar)
            }

        then: 'the page names the mistake, and nothing is on its way'
            app.state().get().find(jafar).orElseThrow().hostAccess().draft().aguiMistake().orElseThrow().words(Lang.ENGLISH) == said
            !app.state().get().find(jafar).orElseThrow().hostAccess().busy()

        and: 'the lamp\'s server is still off, as the Lamp API reads it'
            Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher).agui().serve() == LampAguiServing.OFF

        where:
            agui                                                                                                                       || said
            HostAccess.Agui.DEFAULTS.withServe(HostAccess.Serving.LOCAL)                                                               || 'Make a token first: without one, no chat app can sign in.'
            HostAccess.Agui.DEFAULTS.withServe(HostAccess.Serving.LOCAL).withToken('a' * 64).withOrigins('https://chat.example.com/app') || '"https://chat.example.com/app" is not a web page\'s origin. Write one such as https://chat.example.com, without a path.'
            HostAccess.Agui.DEFAULTS.withServe(HostAccess.Serving.OPEN).withToken('a' * 64).withHosts('Agent.Example.com')            || '"Agent.Example.com" is not a host name. Write one in lowercase, such as agent.example.com.'
    }

    def 'While the genie is awake, the AG-UI part\'s Save does not write `[agui]`, and its lamp keeps the server it woke with'() {
        reportInfo '''
            Let's consider a user who, while Jafar is awake, turns its AG-UI server on with a new
            token. A session reads the lamp's file only as it starts, and oillamp refuses to write
            `[agui]` while one runs; the page only offers Save while the genie sleeps, and says
            so. Should the AG-UI part's Save, `Genies.saveAgui`, be called while Jafar is awake all
            the same, Genies sends nothing: nothing is on its way, the page keeps the user's
            draft, and the lamp's server stays off.
        '''
        given: 'Jafar is awake, and the user opened the AG-UI part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.AGUI) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        when: 'the user turns the server on with a new token\'s hash, and Save is called'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAgui(
                        genie.hostAccess().draft().agui().withServe(HostAccess.Serving.LOCAL).withToken(HostAccess.AguiToken.generate().sha256())))) } }
                app.saveAgui(jafar)
            }

        then: 'nothing is on its way, and the page keeps the server as the user\'s draft'
            !app.state().get().find(jafar).orElseThrow().hostAccess().busy()
            app.state().get().find(jafar).orElseThrow().hostAccess().aguiChanged()

        and: 'the lamp\'s server is still off, as the Lamp API reads it'
            Lamp.at(app.lampOf(jafar)).launchedBy(sandbox.launcher).agui().serve() == LampAguiServing.OFF
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /// The files under `root`, up to a megabyte each, that hold `text`.
    private static List<Path> filesHolding(Path root, String text) {
        try (var all = Files.walk(root)) {
            return all.filter { Files.isRegularFile(it) && !Files.isSymbolicLink(it) && Files.size(it) < 1_000_000 }
                      .filter { new String(Files.readAllBytes(it), 'ISO-8859-1').contains(text) }
                      .toList()
        }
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
