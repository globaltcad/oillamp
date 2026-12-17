package gui

import dev.gui.Genies
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.HostAccess
import dev.gui.model.Lang
import dev.gui.model.Settings
import dev.cli.LampConfig
import dev.cli.LampAguiServing
import dev.cli.LampAguiToken
import dev.cli.LampHostAccess
import dev.cli.LampNetworkDecision
import oillamp.ScenarioHost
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

@Title('Saving Genies access tabs through the Lamp configuration API')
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

    def 'Saving the Web part writes the internet switch, the rules in the order the user put them, and the forwards into `[network]`'() {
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
            var written = sandbox.settingsPage(app.lampOf(jafar)).config().network()
            written.byDefault() == LampNetworkDecision.DENY
            written.rules().first() == new LampConfig.Network.Rule('Python packages', LampNetworkDecision.ALLOW,
                    Tuple.of(String, 'pypi.org', '*.pythonhosted.org'), Tuple.of(String, '443'), Tuple.of(String))
            written.rules().size() == 3
            written.forwards() == Tuple.of(LampConfig.Network.Forward, new LampConfig.Network.Forward('llm', 9000, 'llm.corp.example.com:8000'))

        and: 'the host access is still off, as in a new lamp'
            sandbox.settingsPage(app.lampOf(jafar)).config().hostAccess().may() == LampHostAccess.NOTHING
    }

    def 'A token pasted for an MCP server is kept by Genies in a file only the user can read, reaches the engine as the genie wakes, and never enters oillamp.toml'() {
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
            sandbox.settingsPage(app.lampOf(jafar)).config().network().mcp() ==
                Tuple.of(LampConfig.Network.McpServer, new LampConfig.Network.McpServer('wiki', URI.create('https://wiki.example.com/mcp'), '', ''))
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
            engine.environment.get('OILLAMP_MCP_TOKEN_WIKI') == 'tok-pasted-7f3a'
    }

    def 'A new AG-UI token and the address of the genie are one link, which a chat app can scan or the user can paste'() {
        reportInfo """
            A chat app needs two things to talk to a genie: the address of its AG-UI server, and a
            token. Typing 64 digits on a phone is a pain, so the access page shows both in one QR
            code. The code holds a link: the address, then `#token=` and the token. Browsers keep
            what follows a `#` to themselves, so even a camera app that opens the link in a browser
            sends the token to nobody.

            The lamp's file does not say how other machines reach the server, so the page suggests
            an address, and the user can correct it. A domain such as `agent.example.com` is expected
            to have HTTPS in front of it. An IP address or a name of the local network, such as that of a
            VPN, leads to the server's own port.
        """
        given: 'an AG-UI server as the user set it up on the access page, and a token'
            var agui = HostAccess.Agui.DEFAULTS.withServe(serving).withHosts(hosts)
            var token = HostAccess.AguiToken.generate()

        expect: 'the link has the likely address and the token, and is the token alone when no address is known'
            token.withAddress(agui.likelyAddress()) == link.replace('TOKEN', token.token())

        where:
            serving                  | hosts                              || link
            HostAccess.Serving.LOCAL | ''                                 || 'http://127.0.0.1:7700#token=TOKEN'
            HostAccess.Serving.OPEN  | 'agent.example.com\nother.example' || 'https://agent.example.com#token=TOKEN'
            HostAccess.Serving.OPEN  | '100.101.102.103'                  || 'http://100.101.102.103:7700#token=TOKEN'
            HostAccess.Serving.OPEN  | 'homeserver'                       || 'http://homeserver:7700#token=TOKEN'
            HostAccess.Serving.OPEN  | ''                                 || 'TOKEN'
    }

    def 'A new AG-UI token is shown once: only its SHA-256 goes into the lamp\'s file, and the token itself is written nowhere'() {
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
            sandbox.settingsPage(app.lampOf(jafar)).config().agui() ==
                new LampConfig.Agui(LampAguiServing.LOCAL, 7700, Tuple.of(String, token.sha256()), Tuple.of(LampAguiToken.Login), Tuple.of(String), Tuple.of(String), Optional.empty())

        and: 'no file of the lamp, and none on Genies\' shelf, holds the token itself'
            filesHolding(sandbox.home, token.token()).isEmpty()
    }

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
