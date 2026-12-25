package gui

import dev.cli.LampConversationTags
import dev.gui.Genies
import dev.gui.model.Genie
import dev.gui.model.Settings
import dev.lamp.Lamp
import oillamp.ScenarioHost
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import spock.util.concurrent.PollingConditions
import sprouts.Tuple

import javax.swing.SwingUtilities
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Telling other apps that a chat in Genies is a chat')
@Narrative('''
A genie can talk to more than Genies. Over AG-UI, a chat app on the user's phone lists the
genie's conversations, and the genie also has conversations that no person started, such as
the runs of its schedule. Such an app keeps the user's chats apart from the rest by the tags a
conversation was started with: `source` says what kind of conversation it is, and `client`
which program started it.

So Genies tags each conversation it starts as a chat, `source` `chat`, from `client` `genies`.
The tags are given once, with the first message, and the conversation keeps them.

This scenario drives Genies through its own interface, as its window does, against oillamp's
engine on a simulated machine, and reads the conversation back through the Lamp API.
''')
@Subject(Genies)
@Timeout(90)
class Telling_Other_Apps_That_A_Genies_Chat_Is_A_Chat_Spec extends Specification {
    @TempDir Path tmp

    def 'A conversation the user starts in Genies is tagged as a chat from Genies, and keeps those tags as it goes on'() {
        reportInfo '''
            The first message starts the conversation and gives it its tags. The second goes on in
            the same conversation, which still has exactly those two tags.
        '''
        given: 'Juniper is awake'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80))
                .agent { String text -> "I heard: $text".toString() } }
            var juniper = Genie.named('Juniper')
            var app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, juniper), Settings.defaults(), host.launcher,
                                  { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.empty() })
            var eventually = new PollingConditions(timeout: 20)
            SwingUtilities.invokeAndWait { app.wake(juniper.id()) }
            eventually.eventually { assert app.state().get().genie().phase() == Genie.Phase.READY }
            var lamp = app.lampOf(juniper.id())

        when: 'the user sends `Good morning` in a new chat'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(juniper.id()) { g -> g.withDraft('Good morning') } }
                app.send()
            }

        then: 'the lamp has one conversation, tagged `source` `chat` and `client` `genies`'
            eventually.eventually {
                assert app.state().get().genie().phase() == Genie.Phase.READY
                assert Lamp.conversations(lamp).size() == 1
            }
            Lamp.conversations(lamp).first().tags().asMap() == [source: 'chat', client: 'genies']
            Lamp.conversations(lamp).first().tags().get(LampConversationTags.SOURCE) == Optional.of(LampConversationTags.SOURCE_CHAT)

        when: 'the user sends `And the weather?` in the same chat'
            SwingUtilities.invokeAndWait {
                app.state().update { it.update(juniper.id()) { g -> g.withDraft('And the weather?') } }
                app.send()
            }

        then: 'it is still one conversation, with the same two tags'
            eventually.eventually {
                assert app.state().get().genie().phase() == Genie.Phase.READY
                assert Lamp.conversations(lamp).first().entries().size() == 4
            }
            Lamp.conversations(lamp).size() == 1
            Lamp.conversations(lamp).first().tags().asMap() == [source: 'chat', client: 'genies']

        cleanup:
            if (app != null) {
                var done = new CountDownLatch(1)
                SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
                done.await(20, TimeUnit.SECONDS)
            }
    }
}
