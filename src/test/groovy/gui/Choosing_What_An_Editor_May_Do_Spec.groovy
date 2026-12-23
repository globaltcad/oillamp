package gui

import dev.cli.LampAcpConversations
import dev.cli.LampConfig
import dev.gui.Genies
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.HostAccess
import dev.gui.model.Settings
import oillamp.ScenarioHost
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

@Title('Choosing what an editor that works with a genie over ACP may do')
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Choosing_What_An_Editor_May_Do_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost sandbox
    Genies app
    UUID jafar

    def setup() {
        sandbox = new ScenarioHost(tmp)
        sandbox.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                            .agent { String prompt -> 'You said: ' + prompt } }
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

    def 'Saving the ACP part writes every setting of `[acp]`, and an emptied list of MCP servers allows none again'() {
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the ACP part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.ACP) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        expect: 'the page shows what a new lamp allows: everything but other conversations and MCP servers'
            app.state().get().find(jafar).orElseThrow().hostAccess().saved().acp() ==
                new HostAccess.Acp(true, HostAccess.AcpConversations.BEGUN_OVER_ACP, true, true, true, '')

        when: 'the user changes all six settings, with two MCP servers and a blank line between them, and presses Save'
            var wanted = new HostAccess.Acp(false, HostAccess.AcpConversations.ALL, false, false, false, 'jetbrains_air_ide\n\n issues ')
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAcp(wanted))) } }
                app.saveAcp(jafar)
            }
            waitUntil { !app.state().get().find(jafar).orElseThrow().hostAccess().busy() }

        then: 'the lamp\'s file has them, and the page has nothing left to save'
            sandbox.settingsPage(app.lampOf(jafar)).config().acp() ==
                new LampConfig.Acp(false, LampAcpConversations.ALL, false, false, false, Tuple.of(String, 'jetbrains_air_ide', 'issues'))
            app.state().get().find(jafar).orElseThrow().hostAccess().problem().isEmpty()
            !app.state().get().find(jafar).orElseThrow().hostAccess().changed()

        when: 'the user empties the list and presses Save'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft().withAcp(
                        genie.hostAccess().draft().acp().withMcpServers('')))) } }
                app.saveAcp(jafar)
            }
            waitUntil { !app.state().get().find(jafar).orElseThrow().hostAccess().busy() }

        then: 'no MCP server is allowed, and the other settings are as they were'
            sandbox.settingsPage(app.lampOf(jafar)).config().acp() ==
                new LampConfig.Acp(false, LampAcpConversations.ALL, false, false, false, Tuple.of(String))
    }

    def 'Saving another part leaves the changes of the ACP part on the page, where they can be undone'() {
        given: 'Jafar woke once, so it has a lamp, and sleeps, and the user opened the ACP part of its access page'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar).withPage(GeniesState.Page.HOST_ACCESS).withAccessTab(GeniesState.AccessTab.ACP) } }
            waitUntil { app.state().get().find(jafar).orElseThrow().hostAccess().lamp() }

        and: 'the user refuses pictures on the ACP part, and lets the browser open every web server on the Web part'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(jafar) { genie -> genie.withHostAccess(genie.hostAccess().withDraft(genie.hostAccess().draft()
                        .withAcp(genie.hostAccess().draft().acp().withPictures(false))
                        .withWeb(genie.hostAccess().draft().web().withPublish(HostAccess.Publish.ANY)))) } }
            }

        when: 'the user presses the Web part\'s Save'
            SwingUtilities.invokeAndWait { app.saveWeb(jafar) }
            waitUntil { !app.state().get().find(jafar).orElseThrow().hostAccess().busy() }

        then: 'the ACP part alone still has changes, and the lamp\'s file still allows pictures'
            app.state().get().find(jafar).orElseThrow().hostAccess().unsaved() == Tuple.of(GeniesState.AccessTab, GeniesState.AccessTab.ACP)
            !app.state().get().find(jafar).orElseThrow().hostAccess().draft().acp().pictures()
            sandbox.settingsPage(app.lampOf(jafar)).config().acp().clientMaySendPictures()

        and: 'undoing them leaves nothing to save'
            !app.state().get().find(jafar).orElseThrow().hostAccess().withoutAcpChanges().changed()
    }

    def 'The page warns about MCP servers of an editor only while an editor can bring them'() {
        expect: 'a warning while editors may connect and the list names a server'
            HostAccess.Acp.DEFAULTS.withConnect(connect).withMcpServers(servers).leadsOutOfTheSandbox() == warns

        where:
            connect | servers             || warns
            true    | 'jetbrains_air_ide' || true
            false   | 'jetbrains_air_ide' || false
            true    | ' \n'               || false
    }

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        var shown = app.state().get().find(jafar).orElseThrow()
        throw new AssertionError("never happened; the genie is ${shown.phase()}, its host access ${shown.hostAccess()}" as Object)
    }
}
