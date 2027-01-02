package gui

import dev.cli.CliCommand
import dev.gui.Genies
import dev.lamp.LampClient
import dev.gui.model.Conversations
import dev.gui.model.Lang
import dev.gui.model.Entry
import dev.gui.model.Genie
import dev.gui.model.GeniesState
import dev.gui.model.Notice
import dev.gui.model.Settings
import dev.gui.view.GeniesView
import dev.lamp.Lamp
import dev.cli.LampMessage
import oillamp.ScenarioHost
import spock.lang.Specification
import sprouts.From
import sprouts.Tuple
import sprouts.Viewable
import spock.lang.TempDir
import spock.lang.Timeout

import javax.swing.JButton
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import java.awt.Container
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 *  A genie's life: its lamp is lit, messages go to its agent and answers come back, it moves
 *  around its conversations, files go both ways, and it goes to sleep again.
 *
 *  <p>The app is driven as its window drives it, through {@link Genies}, which does all of it
 *  through the Lamp API. Here the lamp is oillamp's real engine, run in this JVM on a simulated
 *  machine, with a stand-in pi that answers the way pi does and keeps its conversations in files
 *  the way pi does. The commands that move files in and out, which reach into the sandbox over
 *  ssh, run in the simulated sandbox: in the genie's home, on this machine.
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class KeepingAGenieAliveSpec extends Specification {

    @TempDir Path tmp
    ScenarioHost host
    Genies app
    UUID jafar
    Path lamp
    /** Jafar as Genies' state shows him, kept up to date as the state changes. */
    Genie genie = Genie.named('Jafar')
    final List<String> prompts = new CopyOnWriteArrayList<>()
    /** Every phase the genie was in, in order, as Genies' state showed it. */
    final List<Genie.Phase> phases = new CopyOnWriteArrayList<>()
    final CountDownLatch release = new CountDownLatch(1)

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)).agent { String prompt ->
            prompts << prompt
            if (prompt.startsWith('draw')) {
                Files.writeString(home().resolve('outbox/map.svg'), '<svg/>')
                return '⚙ bash: draw-map > ~/outbox/map.svg\nYour map is in ~/outbox/map.svg.'
            }
            if (prompt.startsWith('write')) {
                Files.writeString(home().resolve('outbox/poem.txt'), 'roses are red')
                Files.writeString(home().resolve('outbox/song.txt'), 'la la la')
                return 'Your poem and your song are in ~/outbox.'
            }
            if (prompt.startsWith('take your time')) release.await()
            'You said: ' + prompt
        } }
        // Genies opens with Jafar on its shelf, never woken, and a key in its environment.
        jafar = genie.id()
        app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, genie), Settings.defaults(), host.launcher,
                          { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
        lamp = app.lampOf(jafar)
        Viewable.cast(app.state()).onChange(From.ALL, { it ->
            synchronized (this) {
                genie = it.currentValue().orElseNull().find(jafar).orElse(genie)
                phases << genie.phase()
            }
        })
        SwingUtilities.invokeAndWait { app.state().update { it.select(jafar) } }
    }

    def cleanup() {
        release.countDown()
        var done = new CountDownLatch(1)
        SwingUtilities.invokeAndWait { app?.quit(false, Optional.empty(), { done.countDown() }) }
        done.await(3, TimeUnit.MINUTES)
    }

    def 'Waking a genie lights its lamp, and hands the lamp who the genie is and which model it answers with'() {
        reportInfo """
            A genie is an agent that knows it lives in Genies: that the user talks to it in a
            chat, where to put files for the user, how to show the user its desktop. Genies says
            so in the genie's instructions, and gives them to the lamp with the model from the
            settings, through the Lamp API alone. The lamp passes both to its engine: the model
            on the engine's command line, the instructions and the key in variables of its
            environment. Where the agent keeps such things is the engine's business; Genies
            writes nothing into the genie's home itself.
        """
        when: 'Jafar wakes, with a model in the settings and a key in the environment'
            SwingUtilities.invokeAndWait { app.state().update { it.withSettings(Settings.defaults().withModel('mistral/mistral-large-latest')) } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        then: 'the engine was started with the model, and with the names of the variables that hold the instructions and the key'
            var engine = host.engines.find { it.arguments.first() == 'at' }
            engine.arguments.join(' ').contains('--model mistral/mistral-large-latest')
            engine.arguments.join(' ').contains('--instructions-env OILLAMP_INSTRUCTIONS')
            engine.arguments.join(' ').contains('--model-key-env OILLAMP_MODEL_KEY')

        and: 'the instructions tell the genie its name and where things go; the key is only in the environment'
            engine.environment.OILLAMP_INSTRUCTIONS == [
                'You are Jafar, a genie: an assistant with a Linux desktop of your own, in a sandbox. The',
                'user talks to you through the Genies app, which shows this conversation as a chat and',
                'can show your desktop next to it.',
                '',
                '- To hand the user a file, save it in ~/outbox. The app shows it in the chat, and the',
                '  user can save it. Mention the file\'s name when you do.',
                '- Files the user gives you arrive in ~/inbox. The app tells you when one does.',
                '- To show the user something graphical (a picture, a web page, a program), open it on',
                '  your desktop, fullscreen where it can be, and run `lamp show "what it is"`: the app',
                '  then shows your desktop next to the chat, usually at the size of that panel.',
                '- Keep answers short unless the user asks for more.',
                '- Always answer in English, unless the user asks for another language.',
                ''
            ].join('\n')
            engine.environment.OILLAMP_MODEL_KEY == 'sk-key'
            !engine.arguments.any { it.contains('sk-key') }

        and: 'the genie has its inbox and outbox'
            Files.isDirectory(home().resolve('outbox'))
            Files.isDirectory(home().resolve('inbox'))
    }

    def 'With the technical tone, the instructions tell the agent it is in an oillamp sandbox and to answer technically'() {
        reportInfo """
            A user who picks the technical tone on the settings page asks for the technical voice
            in the genie's own answers too. Genies says so in the instructions it gives the lamp
            when the genie wakes: the agent is told it is an AI agent in an oillamp sandbox, and
            to speak of sandboxes, agents, starting and stopping.
        """
        when: 'Jafar wakes while Genies speaks in the technical tone'
            SwingUtilities.invokeAndWait { app.state().update { it.withLang(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.TECHNICAL)) } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        then: 'the engine was given the technical instructions, whole'
            var engine = host.engines.find { it.arguments.first() == 'at' }
            engine.environment.OILLAMP_INSTRUCTIONS == [
                'You are Jafar, an AI agent with a Linux desktop of your own, in an oillamp sandbox. The',
                'user works with you through Oillamp - GUI, a GUI on oillamp, which shows this conversation',
                'as a chat and can show your desktop next to it.',
                '',
                '- To hand the user a file, save it in ~/outbox. The app shows it in the chat, and the',
                '  user can save it. Mention the file\'s name when you do.',
                '- Files the user gives you arrive in ~/inbox. The app tells you when one does.',
                '- To show the user something graphical (a picture, a web page, a program), open it on',
                '  your desktop, fullscreen where it can be, and run `lamp show "what it is"`: the app',
                '  then shows your desktop next to the chat, usually at the size of that panel.',
                '- Keep answers short unless the user asks for more.',
                '- Answer technically: speak of sandboxes, agents, starting and stopping.',
                '- Always answer in English, unless the user asks for another language.',
                ''
            ].join('\n')
    }

    def 'A message goes to the genie, its answer comes back as it is written, and a file it made is announced'() {
        reportInfo """
            The whole round trip of a chat message through the Lamp API: the message goes to the
            lamp's session, which runs it; the answer comes back piece by piece as the run's
            progress, a tool call is shown, and when the run ends the app looks into ~/outbox and
            announces the file the genie put there. The message reaches pi as it was typed.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when:
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('draw me a map') } } }
            SwingUtilities.invokeAndWait { app.send() }

        then:
            waitUntil { genie.phase() == Genie.Phase.READY && genie.handouts().size() == 1 }
            prompts == ['draw me a map']
            var entries = genie.transcript().entries()
            entries.find { it.kind() == Entry.Kind.TOOL }.text() == 'draw-map > ~/outbox/map.svg'
            entries.find { it.kind() == Entry.Kind.GENIE }.text() == 'Your map is in ~/outbox/map.svg.'
            entries.last().kind() == Entry.Kind.FILE
            entries.last().title() == 'map.svg'
    }

    def 'A genie that hands its task to subagents shows them on its `spawn_agents` entry, and their report under it'() {
        reportInfo """
            The round trip of a run in which the genie starts subagents with `spawn_agents`: the
            lamp reports each change of them while the call runs, and the app shows the last one
            on the call's line, in place of the call's arguments. Once the call is done, what it
            printed is the report the tool returned.
        """
        given: 'a genie that hands "tests" and "docs" to subagents, of which "docs" fails'
            host.machine { it.agentAtWork { String prompt, agent ->
                prompts << prompt
                agent.spawnAgents('{"tasks":[{"name":"tests","task":"Run the tests."},{"name":"docs","task":"Read the docs."}]}', [
                        '[{"name":"tests","state":"running","lastTool":"bash"},{"name":"docs","state":"waiting"}]',
                        '[{"name":"tests","state":"done","lastTool":"bash"},{"name":"docs","state":"failed","error":"429 rate limited"}]'],
                        '1 of 2 subagents finished; 1 did not.')
                'The tests pass; the docs could not be read.'
            } }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when: 'the user asks it to check everything'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('check everything') } } }
            SwingUtilities.invokeAndWait { app.send() }

        then: 'the call\'s entry counts one of two done and one failed, and prints the report'
            waitUntil { genie.phase() == Genie.Phase.READY && genie.transcript().entries().any { it.kind() == Entry.Kind.GENIE } }
            prompts == ['check everything']
            with(genie.transcript().entries().find { it.kind() == Entry.Kind.TOOL }) {
                title() == 'spawn_agents'
                text() == '✓ 1/2 · ✗ 1'
                detail() == '1 of 2 subagents finished; 1 did not.'
                state() == Entry.State.DONE
            }
            genie.transcript().entries().last().text() == 'The tests pass; the docs could not be read.'
    }

    def 'The next message continues the conversation, and the tree shows where the chat is'() {
        reportInfo """
            A chat goes on in one conversation: each message goes after the last answer. The
            tree of conversations marks the conversation and the entry the chat is at.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when:
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('and again') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && said().size() == 4 }

        then:
            said() == ['hello', 'You said: hello', 'and again', 'You said: and again']
            var conversations = Lamp.conversations(lamp)
            conversations.size() == 1
            waitUntil { genie.conversations().all()*.id() == [conversations.first().id().value()] }
            genie.conversations().here() == new Conversations.Here(conversations.first().file(), conversations.first().leaf().orElseThrow().value())
    }

    def 'A message sent while the genie still works goes into the same conversation, but after the answer'() {
        reportInfo """
            A task can keep the genie busy for minutes, using one tool after the other. The user
            sends another message meanwhile. It waits for the answer, and then goes on in the
            same conversation, after the answer: it never starts a branch of its own, from where
            the chat stood before the task. Such a branch would be a second agent, working
            without knowing of the task, and paid for twice. 
            
            This is essentially a regression test, because in the past a message sent before the 
            agent managed to finish its work would fork into a completely new conversation!
            (Instead of being appended as soon as the agent is done...)
        """
        given: 'a conversation of the chat'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when: 'the genie takes its time over a task, and the user sends another message meanwhile'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('take your time') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { prompts.contains('take your time') }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('and one more thing') } } }
            SwingUtilities.invokeAndWait { app.send() }
            release.countDown()

        then: 'both are answered, one after the other'
            waitUntil {
                var answered = Lamp.conversations(lamp).any {
                    c -> c.entries().any { it.message().text() == 'You said: and one more thing' }
                }
                return prompts == ['hello', 'take your time', 'and one more thing'] && answered
            }

        and: 'in one conversation, without a branch'
            var conversations = Lamp.conversations(lamp)
            conversations.size() == 1
            conversations.first().line()*.message()*.text() == [
                    'hello', 'You said: hello', 'take your time', 'You said: take your time',
                    'and one more thing', 'You said: and one more thing'
                ]
            conversations.first().entries().every { conversations.first().children(it.id()).size() <= 1 }
    }

    def 'A message sent while the genie is still in the process of answering the first question of a new conversation goes on into that same conversation'() {
        reportInfo """
            The same, in a new conversation. Until the first answer is written, the chat does
            not yet know which conversation pi keeps it in. The next message still goes on in
            it: it never starts another new conversation. This is essentially a regression
            test, because in the past a message sent before the agent managed to finish answering
            would fork into a completely new conversation!
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when:
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('take your time') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { prompts.contains('take your time') }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('and one more thing') } } }
            SwingUtilities.invokeAndWait { app.send() }
            release.countDown()

        then:
            waitUntil {
                var answered = Lamp.conversations(lamp).any {
                    c -> c.entries().any { it.message().text() == 'You said: and one more thing' }
                }
                return prompts == ['take your time', 'and one more thing'] && answered
            }
            var conversations = Lamp.conversations(lamp)
            conversations.size() == 1
            conversations.first().line()*.message()*.text() == [
                    'take your time', 'You said: take your time', 'and one more thing', 'You said: and one more thing'
                ]
    }

    def 'Going back to an earlier answer and asking from there forks the conversation'() {
        reportInfo """
            The user clicks an earlier answer in the tree. The chat shows the conversation up to
            there, and the next message is asked after that answer: the conversation forks, and
            the later questions stay on their own branch.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('and again') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && said().size() == 4 }
            var conversation = Lamp.conversations(lamp).first()
            var firstAnswer = conversation.entries().find { it.message().text() == 'You said: hello' }

        when:
            SwingUtilities.invokeAndWait { app.goTo(jafar, conversation.file(), firstAnswer.id().value()) }
            waitUntil { said() == ['hello', 'You said: hello'] }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('something else') } } }
            SwingUtilities.invokeAndWait { app.send() }

        then:
            waitUntil { genie.phase() == Genie.Phase.READY && said().size() == 4 }
            said() == ['hello', 'You said: hello', 'something else', 'You said: something else']
            Lamp.conversation(lamp, conversation.id()).orElseThrow().children(firstAnswer.id())*.message()*.text() == ['and again', 'something else']
    }

    def 'A question asked differently leaves the old one as a branch'() {
        reportInfo """
            The user edits one of their questions. The new one is asked instead of it; the old
            question and its answer stay in the conversation as a branch of their own.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }
            var question = Lamp.conversations(lamp).first().entries().find { it.message().text() == 'hello' }

        when:
            SwingUtilities.invokeAndWait { app.askInstead(question.id().value(), 'good morning') }

        then:
            waitUntil { genie.phase() == Genie.Phase.READY && said() == ['good morning', 'You said: good morning'] }
            var tree = Lamp.conversations(lamp).first()
            tree.entries().findAll { it.message() instanceof LampMessage.ToAgent }*.message()*.text() == ['hello', 'good morning']
    }

    def 'Editing a message in its bubble leaves the chat alone until Send and fork'() {
        given: 'a conversation with a Markdown question and an unsent composer draft'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait {
                app.state().update { it.withLang(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)).withGenie(it.genie().withDraft('**Hello**')) }
                app.send()
            }
            waitUntil {
                genie.phase() == Genie.Phase.READY &&
                    said() == ['**Hello**', 'You said: **Hello**'] &&
                    !genie.transcript().entries().first().ref().isEmpty()
            }
            var original = genie.transcript()
            GeniesView view
            SwingUtilities.invokeAndWait {
                app.state().update { it.withGenie(it.genie().withDraft('A later question')) }
                view = new GeniesView(app)
            }
            var edit = chatButton(view, '✎  Edit')
            var fork = chatButton(view, 'Send and fork')
            var cancel = descendants(fork.parent).find { it instanceof JButton && it.text == 'Cancel' }
            var actionSlot = edit.parent.parent
            var bubble = actionSlot.parent

        when: 'the user opens the editor beneath their first question'
            SwingUtilities.invokeAndWait { edit.doClick(0) }
            var field = descendants(bubble).find { it instanceof JTextArea } as JTextArea

        then: 'the bubble holds the original source and an unchanged message cannot be sent'
            field.text == '**Hello**'
            !actionSlot.visible
            fork.parent.visible
            !fork.enabled

        and: 'selected text has a contrasting background, not the bubble colour'
            field.selectionColor == app.state().get().palette().SELECTION_EDGE()

        when: 'the user writes a replacement, then cancels'
            SwingUtilities.invokeAndWait { field.text = 'Discard me' }
            SwingUtilities.invokeAndWait { cancel.doClick(0) }

        then: 'the editor is gone, and both the transcript and the composer are untouched'
            descendants(bubble).every { !(it instanceof JTextArea) }
            actionSlot.visible
            !fork.parent.visible
            genie.transcript() == original
            genie.draft() == 'A later question'
            prompts == ['**Hello**']

        when: 'the user starts another edit but leaves the chat before sending'
            SwingUtilities.invokeAndWait { edit.doClick(0) }
            field = descendants(bubble).find { it instanceof JTextArea } as JTextArea
            SwingUtilities.invokeAndWait {
                field.text = 'Another discarded edit'
                app.state().update { it.withPage(GeniesState.Page.HISTORY) }
                app.state().update { it.withPage(GeniesState.Page.CHAT) }
            }

        then: 'returning to the chat shows the unchanged question, not a lingering editor'
            descendants(bubble).every { !(it instanceof JTextArea) }
            actionSlot.visible
            genie.transcript() == original

        when: 'the user opens it again and clears the text'
            SwingUtilities.invokeAndWait { edit.doClick(0) }
            field = descendants(bubble).find { it instanceof JTextArea } as JTextArea
            var reopened = field.text
            SwingUtilities.invokeAndWait { field.text = '  \n  ' }

        then: 'the discarded draft was not recovered, and a blank replacement cannot be sent'
            reopened == '**Hello**'
            !fork.enabled

        when: 'the user sends a changed question from the bubble'
            SwingUtilities.invokeAndWait { field.text = '  Good morning  ' }
            SwingUtilities.invokeAndWait { fork.doClick(0) }

        then: 'the chat continues from the trimmed replacement without sending the composer draft'
            waitUntil { genie.phase() == Genie.Phase.READY && said() == ['Good morning', 'You said: Good morning'] }
            genie.draft() == 'A later question'

        and: 'the original question and its answer are still on disk alongside the new branch'
            var tree = Lamp.conversations(lamp).first()
            tree.entries()*.message()*.text().containsAll([
                '**Hello**', 'You said: **Hello**',
                'Good morning', 'You said: Good morning'
            ])
    }

    private static JButton chatButton(Container view, String text) {
        descendants(view).find { it instanceof JButton && it.text == text } as JButton
    }

    private static List descendants(Container parent) {
        parent.components.collectMany { it instanceof Container ? [it] + descendants(it) : [it] }
    }

    def 'A sleeping genie\'s conversations can be read and gone through without waking it'() {
        reportInfo """
            The conversations are files in the lamp, so a sleeping genie's tree is full, and the
            chat can show any of them. The genie only wakes when the user wants to say something.
        """
        given: 'two conversations, one of them asked from a terminal'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', 'from a terminal').succeeded()
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }
            var other = Lamp.conversations(lamp).find { it.title() == 'from a terminal' }

        when:
            SwingUtilities.invokeAndWait { app.goTo(jafar, other.file(), '') }

        then:
            waitUntil { said() == ['from a terminal', 'You said: from a terminal'] }
            genie.phase() == Genie.Phase.ASLEEP
            genie.conversations().all().size() == 2
    }

    def 'While the genie answers, the user can read another conversation and come back to the answer'() {
        reportInfo """
            An answer can take long. Meanwhile the user may read their other conversations: the
            chat shows the one they pick, and the one the genie answers in is put aside, still
            growing. Nothing can be sent from elsewhere, as it would only wait for that answer.
            Going back shows the question and the answer as far as it got, and follows it on.
        """
        given: 'a conversation of the chat, and one asked from a terminal'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', 'from a terminal').succeeded()
            var mine = Lamp.conversations(lamp).find { it.title() == 'hello' }
            var other = Lamp.conversations(lamp).find { it.title() == 'from a terminal' }

        when: 'the genie takes its time over the next question, and the user goes to the other'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('take your time') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { prompts.contains('take your time') }
            SwingUtilities.invokeAndWait { app.goTo(jafar, other.file(), '') }

        then: 'the chat shows the other, the genie still works, and nothing can be sent from here'
            waitUntil { said() == ['from a terminal', 'You said: from a terminal'] }
            genie.phase() == Genie.Phase.WORKING
            !genie.withDraft('one more thing').canSend()

        when: 'the user goes back'
            SwingUtilities.invokeAndWait { app.goTo(jafar, mine.file(), '') }

        then: 'the question is there, and the answer arrives in it'
            waitUntil { said() == ['hello', 'You said: hello', 'take your time'] }
            genie.conversations().aside().isEmpty()

        when:
            release.countDown()

        then:
            waitUntil { genie.phase() == Genie.Phase.READY && said().size() == 4 }
            said().last() == 'You said: take your time'
            genie.withDraft('one more thing').canSend()
    }

    def 'An answer that ends while the user reads elsewhere leaves them where they are'() {
        reportInfo """
            The genie finishes while the user reads another conversation. The chat does not
            jump back: it stays where the user is, and the genie is ready. The answer is in its
            conversation when the user goes there.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', 'from a terminal').succeeded()
            var mine = Lamp.conversations(lamp).find { it.title() == 'hello' }
            var other = Lamp.conversations(lamp).find { it.title() == 'from a terminal' }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('take your time') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { prompts.contains('take your time') }
            SwingUtilities.invokeAndWait { app.goTo(jafar, other.file(), '') }
            waitUntil { said() == ['from a terminal', 'You said: from a terminal'] }

        when:
            release.countDown()

        then: 'the chat stays on the other conversation'
            waitUntil { genie.phase() == Genie.Phase.READY && genie.conversations().aside().isEmpty() }
            said() == ['from a terminal', 'You said: from a terminal']
            genie.conversations().here().file() == other.file()

        when: 'the user goes back'
            SwingUtilities.invokeAndWait { app.goTo(jafar, mine.file(), '') }

        then: 'the answer is there'
            waitUntil { said() == ['hello', 'You said: hello', 'take your time', 'You said: take your time'] }
    }

    def 'While the genie answers elsewhere, nothing sent from the conversation the user reads reaches it'() {
        reportInfo """
            The genie answers in one conversation, and the user reads another meanwhile. Send
            does nothing there: the draft stays in the composer, and no message goes to the
            genie, neither into the run it works on, nor after it. Once the run has ended, the
            same draft is sent where the user reads, and goes on in that conversation.
        """
        given: 'two conversations, the genie taking its time in the first, the user reading the other'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', 'from a terminal').succeeded()
            var mine = Lamp.conversations(lamp).find { it.title() == 'hello' }
            var other = Lamp.conversations(lamp).find { it.title() == 'from a terminal' }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('take your time') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { prompts.contains('take your time') }
            SwingUtilities.invokeAndWait { app.goTo(jafar, other.file(), '') }
            waitUntil { said() == ['from a terminal', 'You said: from a terminal'] }

        when: 'the user writes there and presses Send'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('over here') } } }
            SwingUtilities.invokeAndWait { app.send() }
            Thread.sleep(500)

        then: 'nothing is sent, and the draft stays'
            prompts == ['hello', 'from a terminal', 'take your time']
            genie.draft() == 'over here'
            said() == ['from a terminal', 'You said: from a terminal']

        when: 'the run ends, and the user presses Send again'
            release.countDown()
            waitUntil { genie.phase() == Genie.Phase.READY && genie.conversations().aside().isEmpty() }
            SwingUtilities.invokeAndWait { app.send() }

        then: 'the message goes on in the conversation the user reads, and the genie\'s work stays in its own'
            waitUntil { genie.phase() == Genie.Phase.READY && said().last() == 'You said: over here' }
            prompts == ['hello', 'from a terminal', 'take your time', 'over here']
            Lamp.conversation(lamp, other.id()).get().line()*.message()*.text() ==
                    ['from a terminal', 'You said: from a terminal', 'over here', 'You said: over here']
            Lamp.conversation(lamp, mine.id()).get().line()*.message()*.text() ==
                    ['hello', 'You said: hello', 'take your time', 'You said: take your time']
    }

    def 'Putting a genie to sleep while it answers ends the run, and keeps what it said so far'() {
        reportInfo """
            The genie works on a question, and the user puts it to sleep. Its lamp goes out, which
            ends the run: the genie is asleep, not broken, and no answer arrives later. The
            question stays in the conversation, as pi saved it.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('take your time') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { prompts == ['take your time'] && genie.phase() == Genie.Phase.WORKING }

        when:
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }
            release.countDown()
            Thread.sleep(500)

        then: 'the genie sleeps, and its lamp is out'
            genie.phase() == Genie.Phase.ASLEEP
            !LampClient.isRunning(lamp)

        and: 'no answer arrived, and the chat still shows the question'
            said() == ['take your time']
            !phases.contains(Genie.Phase.BROKEN)
    }

    def 'A new conversation the genie answers in has a row to come back to'() {
        reportInfo """
            pi writes a new conversation to disk only once there is an answer in it, so while
            the genie answers the first question of one, the user's tree has no row for it. When
            the user goes elsewhere meanwhile, the tree shows a "New conversation" row at the
            top, which leads back to it.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }
            var first = Lamp.conversations(lamp).first()
            SwingUtilities.invokeAndWait { app.startAfresh(jafar) }
            waitUntil { genie.transcript().isEmpty() }

        when: 'the user asks in the new conversation, and goes back to the first one meanwhile'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('take your time') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { prompts.contains('take your time') }
            SwingUtilities.invokeAndWait { app.goTo(jafar, first.file(), '') }
            waitUntil { said() == ['hello', 'You said: hello'] }

        then: 'the new one has a row of its own at the top'
            var rows = genie.conversations().chats(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL))
            rows.first().id() == Conversations.ASIDE
            rows.first().title() == 'New conversation'
            genie.conversations().fileOf(Conversations.ASIDE) == Optional.of('')

        when: 'the user goes there'
            SwingUtilities.invokeAndWait { app.goTo(jafar, genie.conversations().fileOf(Conversations.ASIDE).orElseThrow(), '') }

        then:
            waitUntil { said() == ['take your time'] }

        when:
            release.countDown()

        then: 'the answer arrives, and the chat is in the conversation pi saved it in'
            waitUntil { genie.phase() == Genie.Phase.READY && said() == ['take your time', 'You said: take your time'] }
            waitUntil { genie.conversations().current().map { it.title(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) } == Optional.of('take your time') }
    }

    def 'Stopping the genie stops the run it works on, and it is ready again'() {
        reportInfo """
            The stop button cancels the run that answers the chat. The genie is then ready for
            the next message.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when:
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('take your time') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { prompts == ['take your time'] }
            SwingUtilities.invokeAndWait { app.stop(jafar) }

        then:
            waitUntil { genie.phase() == Genie.Phase.READY }
    }

    def 'Deleting the conversation the chat shows starts a new one'() {
        reportInfo """
            A conversation is deleted for good. The chat that showed it empties, and the next
            message starts a new conversation.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }
            var conversation = Lamp.conversations(lamp).first()

        when:
            SwingUtilities.invokeAndWait { app.forget(jafar, conversation.file()) }

        then:
            waitUntil { genie.conversations().all().isEmpty() && genie.transcript().isEmpty() }
            genie.conversations().here() == Conversations.Here.UNKNOWN
            Lamp.conversations(lamp).isEmpty()
    }

    def 'A run the chat did not ask for changes only the tree'() {
        reportInfo """
            The lamp's agent also answers others: a scheduled job, or a question asked from a
            terminal. Their runs are in conversations of their own. The chat stays as it is, and
            the tree gains the new conversation.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when:
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', 'from a terminal').succeeded()

        then:
            waitUntil { genie.conversations().all().size() == 2 }
            said() == ['hello', 'You said: hello']
    }

    def 'Files go both ways, and only where the user chose on the host'() {
        reportInfo """
            A file the genie handed over is copied to the place the user picked in a file
            dialog, never anywhere else on the host. A file the user gives the genie lands in its
            ~/inbox under its own name, and the chat notes it.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            Files.writeString(home().resolve('outbox/poem.txt'), 'roses are red')
            var gift = Files.writeString(tmp.resolve('recipe.md'), '# soup')

        when:
            SwingUtilities.invokeAndWait { app.saveOutboxFile(jafar, 'poem.txt', tmp.resolve('saved-poem.txt')) }
            SwingUtilities.invokeAndWait { app.giveFile(jafar, gift) }

        then:
            // A file is there, still empty, before its content is.
            waitUntil { Files.exists(tmp.resolve('saved-poem.txt')) && Files.readString(tmp.resolve('saved-poem.txt')) == 'roses are red' }
            waitUntil { Files.exists(home().resolve('inbox/recipe.md')) && Files.readString(home().resolve('inbox/recipe.md')) == '# soup' }
            waitUntil { genie.transcript().entries().any { it.kind() == Entry.Kind.FILE && it.title() == 'recipe.md' } }
    }

    def 'A file the user deletes from the outbox is gone from the genie\'s home and from the chat'() {
        reportInfo """
            Let's consider the user deletes a file from the outbox, after the window asked them
            whether they are sure. Genies deletes it from the genie's ~/outbox through the
            lamp's ssh command, and looks into the outbox again, so the chat no longer offers to
            save it. The other files stay.
        """
        given: 'two files the genie put into its outbox as it answered'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('write me a poem and a song') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.handouts().size() == 2 }

        when:
            SwingUtilities.invokeAndWait { app.removeOutboxFile(jafar, 'poem.txt') }

        then:
            waitUntil { genie.handouts()*.name() == ['song.txt'] }
            !Files.exists(home().resolve('outbox/poem.txt'))
            Files.exists(home().resolve('outbox/song.txt'))
    }

    def 'A folder given to the genie stays on the host, and the chat says only files can be given'() {
        reportInfo """
            Let's consider `Genies.giveFile` is handed a folder rather than a file. A genie
            is given files one by one, each copied through the lamp's ssh command, so Genies
            copies nothing and adds a failed entry to the chat that names the folder. Without
            it, the user would read the error of a copy that failed.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            var folder = Files.createDirectory(tmp.resolve('recipes'))

        when:
            SwingUtilities.invokeAndWait { app.giveFile(jafar, folder) }

        then: 'the chat has a failed entry that names the folder'
            waitUntil { genie.transcript().entries().any { it.notice().filter { it instanceof Notice.NotAFile }.isPresent() } }
            var entry = genie.transcript().entries().find { it.notice().filter { it instanceof Notice.NotAFile }.isPresent() }
            entry.state() == Entry.State.FAILED
            entry.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)) == 'Only files can be given to the genie, and recipes is a folder.'

        and: 'nothing called recipes is in the genie\'s ~/inbox'
            !Files.exists(home().resolve('inbox/recipes'))
    }

    def 'A lamp that cannot be lit leaves a broken genie that says why'() {
        reportInfo """
            The first wake of a genie builds the sandbox, and much can go wrong on the way: no
            podman, no disk space, no network. The lamp's reason is shown as the genie's status
            and in its chat.
        """
        given: 'a computer whose disk is full, so that the sandbox image cannot be built'
            host.machine { it.commandFailing('podman build', 1, 'Error: no space left on device') }

        when:
            SwingUtilities.invokeAndWait { app.wake(jafar) }

        then:
            waitUntil { genie.phase() == Genie.Phase.BROKEN }
            genie.activity().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)).contains('no space left on device')
            genie.transcript().entries().last().isFailed()
    }

    def 'When the lamp stops under the genie, the genie says so'() {
        reportInfo """
            The sandbox can end without the app asking, for example with oillamp stop from a
            terminal. The genie is then broken, with the reason, and waking it starts afresh.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when:
            assert host.oillamp.run('stop', lamp.toString()).succeeded()

        then:
            waitUntil { genie.phase() == Genie.Phase.BROKEN }
            genie.activity().words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)).contains('stopped')
            app.desktopOf(jafar).isEmpty()
    }

    def 'While a genie wakes, the user can go to another conversation at once, and stays there once it is awake'() {
        reportInfo """
            Lighting a lamp can take a while, as the sandbox image is built. The conversations are
            files in the lamp, so the chat can show them meanwhile: going to another conversation
            while Jafar wakes shows it at once, not once the lamp runs. Once Jafar is awake, the
            chat stays in the conversation the user went to, rather than going back to the one it
            showed as Jafar began to wake.
        """
        given: 'two conversations, "hello" and "from a terminal", and Jafar asleep with the chat in "from a terminal"'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY }
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', 'from a terminal').succeeded()
            var hello = Lamp.conversations(lamp).find { it.title() == 'hello' }
            var terminal = Lamp.conversations(lamp).find { it.title() == 'from a terminal' }
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }
            SwingUtilities.invokeAndWait { app.goTo(jafar, terminal.file(), '') }
            waitUntil { said() == ['from a terminal', 'You said: from a terminal'] }

        and: 'Jafar waking again, its lamp building a sandbox image that takes twenty seconds'
            host.machine { it.imageBuildTakes(Duration.ofSeconds(20)) }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.activity() instanceof Genie.Activity.MakingTheSandbox }

        when: 'the user goes to the "hello" conversation'
            SwingUtilities.invokeAndWait { app.goTo(jafar, hello.file(), '') }

        then: 'the chat shows "hello" while Jafar still wakes'
            waitUntil { said() == ['hello', 'You said: hello'] }
            genie.phase() == Genie.Phase.WAKING

        when: 'the lamp is lit'
            waitUntil(60_000) { genie.phase() == Genie.Phase.READY }

        then: 'the chat still shows "hello", not "from a terminal", where it was as Jafar began to wake'
            genie.conversations().here().file() == hello.file()
            said() == ['hello', 'You said: hello']
    }

    def 'Putting a genie to sleep while it wakes stops its lamp starting, at once'() {
        reportInfo """
            Let's consider Jafar, woken for the first time, so that its lamp builds the sandbox
            image, which takes minutes. The user puts Jafar to sleep meanwhile. Its lamp stops
            starting there and then, rather than once it runs: Jafar falls asleep, and is asleep
            within seconds, never broken on the way, and nothing runs for its lamp.
        """
        given: 'a sandbox image that takes five minutes to build'
            host.machine { it.imageBuildTakes(Duration.ofMinutes(5)) }

        and: 'Jafar waking, its lamp building the image'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.activity() instanceof Genie.Activity.MakingTheSandbox }

        when: 'the user puts Jafar to sleep'
            var asked = System.nanoTime()
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }
            var took = Duration.ofNanos(System.nanoTime() - asked)

        then: 'Jafar was asleep within seconds, not after the build'
            took < Duration.ofSeconds(30)

        and: 'it fell asleep, and was never broken'
            phases.contains(Genie.Phase.FALLING_ASLEEP)
            !phases.contains(Genie.Phase.BROKEN)
            !genie.transcript().entries().any { entry -> entry.notice().filter { notice -> notice instanceof Notice.Broke }.isPresent() }

        and: 'nothing runs for its lamp'
            app.desktopOf(jafar).isEmpty()
            !LampClient.isRunning(lamp)
            host.client.run(new CliCommand.List()).isEmpty()
    }

    def 'Closing Genies with a genie still waking, kept running, returns at once, and its lamp comes up all the same'() {
        reportInfo """
            Let's consider Jafar, waking, its lamp building the sandbox image, when the user
            closes Genies and asks that the genies keep running. Genies does not wait until the
            lamp runs, which could take minutes: `Genies.quit` tells the lamp to go on without
            Genies, and is done at once. The lamp goes on starting, and its
            session comes up.
        """
        given: 'a sandbox image that takes two seconds to build'
            host.machine { it.imageBuildTakes(Duration.ofSeconds(2)) }

        and: 'Jafar waking, its lamp building the image'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.activity() instanceof Genie.Activity.MakingTheSandbox }

        when: 'Genies closes, keeping its genies running'
            var asked = System.nanoTime()
            var done = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(true, Optional.empty(), { done.countDown() }) }
            assert done.await(3, TimeUnit.MINUTES)
            var took = Duration.ofNanos(System.nanoTime() - asked)

        then: 'it was done at once'
            took < Duration.ofSeconds(1)

        and: 'the lamp\'s session comes up all the same'
            waitUntil { LampClient.isRunning(lamp) }

        cleanup:
            host.oillamp.run('stop', lamp.toString())
    }

    def 'Closing Genies with a genie still waking, put to sleep, stops its lamp starting within seconds'() {
        reportInfo """
            Let's consider Jafar, waking, its lamp building the sandbox image, which takes minutes,
            when the user closes Genies and asks that the genies be put to sleep.
            `Genies.quit` stops the lamp starting, and is done as soon as it has, within
            seconds, so that Genies can close; nothing runs for the lamp then.
        """
        given: 'a sandbox image that takes five minutes to build'
            host.machine { it.imageBuildTakes(Duration.ofMinutes(5)) }

        and: 'Jafar waking, its lamp building the image'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.activity() instanceof Genie.Activity.MakingTheSandbox }

        when: 'Genies closes, putting its genies to sleep'
            var asked = System.nanoTime()
            var done = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(false, Optional.empty(), { done.countDown() }) }
            assert done.await(3, TimeUnit.MINUTES)
            var took = Duration.ofNanos(System.nanoTime() - asked)

        then: 'it was done within seconds, with Jafar asleep'
            took < Duration.ofSeconds(30)
            genie.phase() == Genie.Phase.ASLEEP

        and: 'nothing runs for its lamp'
            !LampClient.isRunning(lamp)
            host.client.run(new CliCommand.List()).isEmpty()
    }

    def 'A waking genie can be put to sleep while its lamp is lit, but not while Genies joins a lamp that runs already'() {
        reportInfo """
            Let's consider what `Genie.canSleep()` tells the window, which offers Sleep by it. An
            awake genie can be put to sleep, and so can one whose lamp is being lit: the lamp then
            stops starting. A genie whose lamp Genies joins, lit elsewhere or left running, is
            waking too, for a moment, but cannot: its session is not Genies' to end before Genies
            has joined it. Asleep, there is nothing to put to sleep.
        """
        given:
            var jafar = Genie.named('Jafar')

        expect: 'awake, and while its lamp is lit, it can be put to sleep'
            jafar.waking().awake().canSleep()
            jafar.waking().canSleep()
            jafar.waking().lampSays(new Genie.Activity.MakingTheSandbox()).canSleep()

        and: 'not while Genies joins its lamp, nor asleep'
            !jafar.waking().withActivity(new Genie.Activity.JoiningLitElsewhere()).canSleep()
            !jafar.waking().withActivity(new Genie.Activity.JoiningLeftRunning()).canSleep()
            !jafar.asleep().canSleep()
    }

    def 'Waking a genie whose lamp runs already joins it, rather than lighting it a second time'() {
        reportInfo """
            Let's consider Jafar, whose lamp a Genies that closed left running, and a Genies that
            did not find it then: it was still starting, say. The user presses Wake. Lighting the
            lamp again would find it taken, and leave Jafar broken. `Genies.wake` joins the
            lamp that runs instead, and Jafar is awake in it.
        """
        given: 'Jafar\'s lamp, still starting as a Genies that closed left it running'
            host.machine { it.imageBuildTakes(Duration.ofSeconds(5)) }
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.activity() instanceof Genie.Activity.MakingTheSandbox }
            var closedDown = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(true, Optional.empty(), { closedDown.countDown() }) }
            assert closedDown.await(1, TimeUnit.MINUTES)

        and: 'a Genies that opened before the lamp ran, and so holds no lamp of Jafar\'s'
            app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, app.state().get().find(jafar).orElseThrow()), Settings.defaults(), host.launcher,
                              { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
            Viewable.cast(app.state()).onChange(From.ALL, { it ->
                synchronized (this) { genie = it.currentValue().orElseNull().find(jafar).orElse(genie) }
            })
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar) } }
            waitUntil { LampClient.isRunning(lamp) }
            assert app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.ASLEEP
            var engines = host.engines.size()

        when: 'the user wakes Jafar'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            // Asked of the Genies that is open: the closed one, in this same JVM, still hears the lamp
            // it left starting, and changes the field `genie` too.
            waitUntil { app.state().get().find(jafar).orElseThrow().phase() == Genie.Phase.READY }

        then: 'Genies joined the lamp, and lit nothing'
            host.engines.drop(engines)*.arguments*.first().findAll { it in ['at', 'follow'] } == ['follow']
            app.desktopOf(jafar).isPresent()
    }

    def 'When the genie shows the user something, its desktop opens next to the chat, saying what'() {
        reportInfo """
            The genie opened a map on its desktop and ran `lamp show "the map you asked for"`. The
            lamp reports that it asks the user to look, and the genie's desktop opens next to the
            chat, with what it shows. When the user closes the desktop, that is forgotten. The app
            also learns the desktop's own size, which the desktop gets back when it was shown at
            the size of the panel.
        """
        given:
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }

        when:
            var shown = lampShow('the map you asked for')

        then:
            shown.status == 0
            waitUntil { genie.desktopShown() }
            genie.showing() == 'the map you asked for'

        and: 'the desktop, as the app reaches it'
            var desktop = app.desktopOf(jafar).orElseThrow()
            desktop.socket().endsWith('sockets/infra/vnc.sock')
            [desktop.ownWidth(), desktop.ownHeight()] == [1920, 1080]

        when: 'the user closes the desktop'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDesktopShown(false) } } }

        then:
            genie.showing() == ''
    }

    def 'A genie left running when the app closed is awake again when it opens, where it was'() {
        reportInfo """
            Closing Genies, the user may keep a genie running, so that it keeps to its schedule.
            When Genies opens again, it finds the genie's lamp still lit and joins it. The genie
            is awake at once, without waking it again, and shows the conversation it was in. It
            answers as before, and putting it to sleep ends its lamp, as for one Genies lit.
        """
        given: 'a genie that was asked something, and left running as the app closed'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello there') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && said().contains('You said: hello there') }
            var file = genie.conversations().here().file()
            var closedDown = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(true, Optional.empty(), { closedDown.countDown() }) }
            assert closedDown.await(1, TimeUnit.MINUTES)

        when: 'the app opens again'
            genie = Genie.named('Jafar')
            app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, app.state().get().find(jafar).orElseThrow()), Settings.defaults(), host.launcher,
                              { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
            Viewable.cast(app.state()).onChange(From.ALL, { it ->
                synchronized (this) { genie = it.currentValue().orElseNull().find(jafar).orElse(genie) }
            })
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar) } }

        then: 'the genie is awake, in the conversation it was in'
            waitUntil { genie.phase() == Genie.Phase.READY && said() == ['hello there', 'You said: hello there'] }
            genie.conversations().here().file() == file
            app.desktopOf(jafar).isPresent()

        when: 'the user asks something more'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('and now?') } } }
            SwingUtilities.invokeAndWait { app.send() }

        then: 'it answers'
            waitUntil { genie.phase() == Genie.Phase.READY && said().last() == 'You said: and now?' }

        when: 'it is put to sleep'
            SwingUtilities.invokeAndWait { app.sleep(jafar) }
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }

        then: 'its lamp is out'
            !LampClient.isRunning(lamp)
    }

    def 'A genie left running while it answers is found answering, and the answer comes in'() {
        reportInfo """
            The user may close Genies while the genie works on their question. Kept running, the
            genie goes on with it. When Genies opens again, the chat shows that conversation with
            the question, and the genie working on it, as if Genies had never closed. The answer
            arrives there, once.
        """
        given: 'a genie working on a question, left running as the app closed'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('take your time') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { prompts.contains('take your time') }
            var closedDown = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(true, Optional.empty(), { closedDown.countDown() }) }
            assert closedDown.await(1, TimeUnit.MINUTES)

        when: 'the app opens again'
            genie = Genie.named('Jafar')
            app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, app.state().get().find(jafar).orElseThrow()), Settings.defaults(), host.launcher,
                              { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
            Viewable.cast(app.state()).onChange(From.ALL, { it ->
                synchronized (this) { genie = it.currentValue().orElseNull().find(jafar).orElse(genie) }
            })
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar) } }

        then: 'the genie is working on the question'
            waitUntil { genie.phase() == Genie.Phase.WORKING && said() == ['take your time'] }

        when: 'it is done'
            release.countDown()

        then: 'the answer is in the chat, and the genie waits for the user'
            waitUntil { genie.phase() == Genie.Phase.READY && said() == ['take your time', 'You said: take your time'] }
    }

    def 'A message sent while a genie found answering still answers waits for that answer, then goes on after it'() {
        reportInfo """
            Genies opens again, and finds the genie it left running still answering a question.
            It shows that conversation as it stood before the question, with the genie at work.
            The user sends another message meanwhile. It does not go after the entry the chat
            showed before the question, which would fork the conversation: it waits for the
            answer, and then goes on after it, in the same conversation.
        """
        given: 'a genie that answered once, then was left running while it takes its time over the next question'
            SwingUtilities.invokeAndWait { app.wake(jafar) }
            waitUntil { genie.phase() == Genie.Phase.READY }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('hello') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { genie.phase() == Genie.Phase.READY && said().contains('You said: hello') }
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('take your time') } } }
            SwingUtilities.invokeAndWait { app.send() }
            waitUntil { prompts.contains('take your time') }
            var closedDown = new CountDownLatch(1)
            SwingUtilities.invokeAndWait { app.quit(true, Optional.empty(), { closedDown.countDown() }) }
            assert closedDown.await(1, TimeUnit.MINUTES)

        and: 'the app opens again, and finds it answering'
            genie = Genie.named('Jafar')
            app = Genies.open(host.home.resolve('genies'), Tuple.of(Genie, app.state().get().find(jafar).orElseThrow()), Settings.defaults(), host.launcher,
                              { name -> name == Settings.KEY_VARIABLE ? Optional.of('sk-key') : Optional.<String>empty() })
            Viewable.cast(app.state()).onChange(From.ALL, { it ->
                synchronized (this) { genie = it.currentValue().orElseNull().find(jafar).orElse(genie) }
            })
            SwingUtilities.invokeAndWait { app.state().update { it.select(jafar) } }
            waitUntil { genie.phase() == Genie.Phase.WORKING && said() == ['hello', 'You said: hello', 'take your time'] }

        when: 'the user sends a message while it still answers, and the answer then comes'
            SwingUtilities.invokeAndWait { app.state().update { it.update(jafar) { genie -> genie.withDraft('and one more thing') } } }
            SwingUtilities.invokeAndWait { app.send() }
            Thread.sleep(500)
            release.countDown()

        then: 'both are answered, one after the other'
            waitUntil { prompts == ['hello', 'take your time', 'and one more thing'] && genie.phase() == Genie.Phase.READY }

        and: 'in one conversation, without a branch'
            waitUntil { Lamp.conversations(lamp).first().line().size() == 6 }
            var conversations = Lamp.conversations(lamp)
            conversations.size() == 1
            conversations.first().line()*.message()*.text() == [
                    'hello', 'You said: hello', 'take your time', 'You said: take your time',
                    'and one more thing', 'You said: and one more thing'
                ]
            conversations.first().entries().every { conversations.first().children(it.id()).size() <= 1 }
    }

    def 'A genie whose lamp is out stays asleep when the app opens'() {
        reportInfo """
            Genies looks for a lamp left running under every genie it keeps. Most are out, and
            those genies stay as they were: asleep, with nothing lit.
        """
        when: 'Genies opened, as it did before this scenario, and looked for Jafar\'s lamp'
            Thread.sleep(500)

        then:
            genie.phase() == Genie.Phase.ASLEEP
            app.desktopOf(jafar).isEmpty()
    }

    def 'Closing Genies with genies awake asks what becomes of them, by name'() {
        reportInfo """
            Closing Genies used to put every genie to sleep. Now, when any is awake, Genies asks
            first: put them to sleep, keep them running in the background, or not close after
            all. The question names the genies, and says what keeping them running means, in
            the language Genies speaks, as its answers and its title do.
        """
        given: 'the words of the dialogs, in English and in German'
            def english = new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL).DIALOGS()
            def german = new Lang(Lang.Spoken.GERMAN, Lang.Tone.PLAYFUL).DIALOGS()
        expect:
            english.ARE_AWAKE_PUT_THEM_TO_SLEEP_OR_KEEP_THEM_RUNNING_IN_THE_BACKGROUND(['Jafar']) ==
                    'Jafar is awake. Put it to sleep, or keep it running in the background?\n' +
                    'Kept running, it finishes what it is doing and keeps to its schedule, and Genies finds it again when it opens.'
            english.ARE_AWAKE_PUT_THEM_TO_SLEEP_OR_KEEP_THEM_RUNNING_IN_THE_BACKGROUND(['Jafar', 'Iago', 'Abu'])
                    .startsWith('Jafar, Iago and Abu are awake. Put them to sleep')
        and: 'in German, the question, its title and its answers are German'
            german.ARE_AWAKE_PUT_THEM_TO_SLEEP_OR_KEEP_THEM_RUNNING_IN_THE_BACKGROUND(['Jafar', 'Iago'])
                    .startsWith('Jafar und Iago sind wach.')
            german.GENIES_ARE_AWAKE() == 'Dschinns sind wach'
            [german.PUT_TO_SLEEP(), german.KEEP_RUNNING(), german.CANCEL()] == ['Schlafen legen', 'Weiterlaufen lassen', 'Abbrechen']
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private Path home() { Lamp.agentHome(lamp).orElseThrow() }

    /** Runs the sandbox's real `lamp show`, as the genie does, against the session's desktop socket. */
    private Map lampShow(String what) {
        var socket = Files.list(host.runtime.resolve('oillamp')).findFirst().orElseThrow().resolve('sockets/host/desktop.sock')
        var process = new ProcessBuilder('bash', 'src/main/resources/image/rootfs/usr/local/bin/lamp', 'show', what)
                .redirectErrorStream(true)
        process.environment().put('LAMP_DESKTOP_SOCKET', socket.toString())
        var started = process.start()
        var output = started.inputStream.text
        started.waitFor()
        [status: started.exitValue(), output: output]
    }

    /** The questions and answers in the chat, leaving out the model's thinking and the tools. */
    private List<String> said() {
        genie.transcript().entries().findAll { it.kind() in [Entry.Kind.YOU, Entry.Kind.GENIE] }*.text()
    }

    private void waitUntil(Closure<Boolean> condition) {
        waitUntil(30_000, condition)
    }

    private void waitUntil(long millis, Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw new AssertionError("never happened; the genie is ${genie.phase()} (${genie.activity()}), " +
                                 "saying ${said()}" as Object)
    }
}
