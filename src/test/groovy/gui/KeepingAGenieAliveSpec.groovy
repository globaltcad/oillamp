package gui

import dev.cli.CliCommand
import dev.lamp.LampClient
import dev.gui.genie.GenieRunner
import dev.gui.genie.LampLighterImpl
import dev.gui.genie.LampLighter
import dev.gui.model.Conversations
import dev.gui.model.Lang
import dev.gui.model.Entry
import dev.gui.model.Genie
import dev.gui.model.Notice
import dev.gui.model.Settings
import dev.lamp.Lamp
import dev.cli.LampEvent
import dev.cli.LampMessage
import dev.cli.LampPrompt
import dev.cli.LampId
import dev.lamp.LampRunHandle
import dev.cli.LampSessionStatus
import dev.cli.LampWallpaper
import dev.cli.LampWebPort
import oillamp.ScenarioHost
import spock.lang.Specification
import sprouts.Tuple
import spock.lang.TempDir
import spock.lang.Timeout

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.function.UnaryOperator

/**
 *  A genie's life: its lamp is lit, messages go to its agent and answers come back, it moves
 *  around its conversations, files go both ways, and it goes to sleep again.
 *
 *  <p>{@link GenieRunner} does all of it through the Lamp API. Here the lamp is oillamp's real
 *  engine, run in this JVM on a simulated machine, with a stand-in pi that answers the way pi
 *  does and keeps its conversations in files the way pi does. The commands that move files in
 *  and out, which reach into the sandbox over ssh, run in the simulated sandbox: in the genie's
 *  home, on this machine.
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class KeepingAGenieAliveSpec extends Specification {

    @TempDir Path tmp
    ScenarioHost host
    Path lamp
    Genie genie = Genie.named('Jafar')
    final List<String> prompts = new CopyOnWriteArrayList<>()
    final List<String> closed = new CopyOnWriteArrayList<>()
    /** Every phase the genie was in, in order, as the runner's changes left it. */
    final List<Genie.Phase> phases = new CopyOnWriteArrayList<>()
    final CountDownLatch release = new CountDownLatch(1)
    GenieRunner runner

    def setup() {
        host = new ScenarioHost(tmp)
        lamp = host.lampPath('jafar')
        host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)).agent { String prompt ->
            prompts << prompt
            if (prompt.startsWith('draw')) {
                Files.writeString(home().resolve('outbox/map.svg'), '<svg/>')
                return '⚙ bash: draw-map > ~/outbox/map.svg\nYour map is in ~/outbox/map.svg.'
            }
            if (prompt.startsWith('take your time')) release.await()
            'You said: ' + prompt
        } }
        runner = new GenieRunner(lamp, lighter(), { UnaryOperator<Genie> change ->
            synchronized (this) {
                genie = change.apply(genie)
                phases << genie.phase()
            }
        } as Consumer)
    }

    def cleanup() {
        release.countDown()
        runner?.sleepAndWait(30)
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
        when: 'Jafar wakes, with a model and a key in the settings'
            runner.wake('Jafar', Settings.defaults().withModel('mistral/mistral-large-latest'), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { genie.phase() == Genie.Phase.READY }

        then: 'the engine was started with the model, and with the names of the variables that hold the instructions and the key'
            var engine = host.engines.first()
            engine.arguments.join(' ').contains('--model mistral/mistral-large-latest')
            engine.arguments.join(' ').contains('--instructions-env OILLAMP_INSTRUCTIONS')
            engine.arguments.join(' ').contains('--model-key-env OILLAMP_MODEL_KEY')

        and: 'the instructions tell the genie its name and where things go; the key is only in the environment'
            engine.environment.OILLAMP_INSTRUCTIONS.startsWith('You are Jafar, a genie')
            engine.environment.OILLAMP_INSTRUCTIONS.contains('~/outbox')
            engine.environment.OILLAMP_MODEL_KEY == 'sk-key'
            !engine.arguments.any { it.contains('sk-key') }

        and: 'the genie has its inbox and outbox'
            Files.isDirectory(home().resolve('outbox'))
            Files.isDirectory(home().resolve('inbox'))
    }

    def 'A message goes to the genie, its answer comes back as it is written, and a file it made is announced'() {
        reportInfo """
            The whole round trip of a chat message through the Lamp API: the message goes to the
            lamp's session, which runs it; the answer comes back piece by piece as the run's
            progress, a tool call is shown, and when the run ends the app looks into ~/outbox and
            announces the file the genie put there. The message reaches pi as it was typed.
        """
        given:
            awake()

        when:
            say('draw me a map')

        then:
            waitUntil { genie.phase() == Genie.Phase.READY && genie.handouts().size() == 1 }
            prompts == ['draw me a map']
            var entries = genie.transcript().entries()
            entries.find { it.kind() == Entry.Kind.TOOL }.text() == 'draw-map > ~/outbox/map.svg'
            entries.find { it.kind() == Entry.Kind.GENIE }.text() == 'Your map is in ~/outbox/map.svg.'
            entries.last().kind() == Entry.Kind.FILE
            entries.last().title() == 'map.svg'
    }

    def 'The next message continues the conversation, and the tree shows where the chat is'() {
        reportInfo """
            A chat goes on in one conversation: each message goes after the last answer. The
            tree of conversations marks the conversation and the entry the chat is at.
        """
        given:
            awake()

        when:
            say('hello')
            waitUntil { genie.phase() == Genie.Phase.READY }
            say('and again')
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
            awake()
            say('hello')
            waitUntil { genie.phase() == Genie.Phase.READY }

        when: 'the genie takes its time over a task, and the user sends another message meanwhile'
            say('take your time')
            waitUntil { prompts.contains('take your time') }
            say('and one more thing')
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
            awake()

        when:
            say('take your time')
            waitUntil { prompts.contains('take your time') }
            say('and one more thing')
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
            awake()
            say('hello')
            waitUntil { genie.phase() == Genie.Phase.READY }
            say('and again')
            waitUntil { genie.phase() == Genie.Phase.READY && said().size() == 4 }
            var conversation = Lamp.conversations(lamp).first()
            var firstAnswer = conversation.entries().find { it.message().text() == 'You said: hello' }

        when:
            runner.goToConversation(conversation.file(), firstAnswer.id().value())
            waitUntil { said() == ['hello', 'You said: hello'] }
            say('something else')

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
            awake()
            say('hello')
            waitUntil { genie.phase() == Genie.Phase.READY }
            var question = Lamp.conversations(lamp).first().entries().find { it.message().text() == 'hello' }

        when:
            synchronized (this) { genie = genie.askInstead(question.id().value(), 'good morning') }
            runner.askInstead(question.id().value(), 'good morning')

        then:
            waitUntil { genie.phase() == Genie.Phase.READY && said() == ['good morning', 'You said: good morning'] }
            var tree = Lamp.conversations(lamp).first()
            tree.entries().findAll { it.message() instanceof LampMessage.ToAgent }*.message()*.text() == ['hello', 'good morning']
    }

    def 'A sleeping genie\'s conversations can be read and gone through without waking it'() {
        reportInfo """
            The conversations are files in the lamp, so a sleeping genie's tree is full, and the
            chat can show any of them. The genie only wakes when the user wants to say something.
        """
        given: 'two conversations, one of them asked from a terminal'
            awake()
            say('hello')
            waitUntil { genie.phase() == Genie.Phase.READY }
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', 'from a terminal').succeeded()
            runner.sleep()
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }
            var other = Lamp.conversations(lamp).find { it.title() == 'from a terminal' }

        when:
            runner.reloadConversations()
            runner.goToConversation(other.file(), '')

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
            awake()
            say('hello')
            waitUntil { genie.phase() == Genie.Phase.READY }
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', 'from a terminal').succeeded()
            var mine = Lamp.conversations(lamp).find { it.title() == 'hello' }
            var other = Lamp.conversations(lamp).find { it.title() == 'from a terminal' }

        when: 'the genie takes its time over the next question, and the user goes to the other'
            say('take your time')
            waitUntil { prompts.contains('take your time') }
            runner.goToConversation(other.file(), '')

        then: 'the chat shows the other, the genie still works, and nothing can be sent from here'
            waitUntil { said() == ['from a terminal', 'You said: from a terminal'] }
            genie.phase() == Genie.Phase.WORKING
            !genie.withDraft('one more thing').canSend()

        when: 'the user goes back'
            runner.goToConversation(mine.file(), '')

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
            awake()
            say('hello')
            waitUntil { genie.phase() == Genie.Phase.READY }
            assert host.oillamp.run('agent', lamp.toString(), 'prompt', 'from a terminal').succeeded()
            var mine = Lamp.conversations(lamp).find { it.title() == 'hello' }
            var other = Lamp.conversations(lamp).find { it.title() == 'from a terminal' }
            say('take your time')
            waitUntil { prompts.contains('take your time') }
            runner.goToConversation(other.file(), '')
            waitUntil { said() == ['from a terminal', 'You said: from a terminal'] }

        when:
            release.countDown()

        then: 'the chat stays on the other conversation'
            waitUntil { genie.phase() == Genie.Phase.READY && genie.conversations().aside().isEmpty() }
            said() == ['from a terminal', 'You said: from a terminal']
            genie.conversations().here().file() == other.file()

        when: 'the user goes back'
            runner.goToConversation(mine.file(), '')

        then: 'the answer is there'
            waitUntil { said() == ['hello', 'You said: hello', 'take your time', 'You said: take your time'] }
    }

    def 'A new conversation the genie answers in has a row to come back to'() {
        reportInfo """
            pi writes a new conversation to disk only once there is an answer in it, so while
            the genie answers the first question of one, the user's tree has no row for it. When
            the user goes elsewhere meanwhile, the tree shows a "New conversation" row at the
            top, which leads back to it.
        """
        given:
            awake()
            say('hello')
            waitUntil { genie.phase() == Genie.Phase.READY }
            var first = Lamp.conversations(lamp).first()
            runner.startAfresh()
            waitUntil { genie.transcript().isEmpty() }

        when: 'the user asks in the new conversation, and goes back to the first one meanwhile'
            say('take your time')
            waitUntil { prompts.contains('take your time') }
            runner.goToConversation(first.file(), '')
            waitUntil { said() == ['hello', 'You said: hello'] }

        then: 'the new one has a row of its own at the top'
            var rows = genie.conversations().chats(Lang.ENGLISH)
            rows.first().id() == Conversations.ASIDE
            rows.first().title() == 'New conversation'
            genie.conversations().fileOf(Conversations.ASIDE) == Optional.of('')

        when: 'the user goes there'
            runner.goToConversation(genie.conversations().fileOf(Conversations.ASIDE).orElseThrow(), '')

        then:
            waitUntil { said() == ['take your time'] }

        when:
            release.countDown()

        then: 'the answer arrives, and the chat is in the conversation pi saved it in'
            waitUntil { genie.phase() == Genie.Phase.READY && said() == ['take your time', 'You said: take your time'] }
            waitUntil { genie.conversations().current().map { it.title(Lang.ENGLISH) } == Optional.of('take your time') }
    }

    def 'Stopping the genie stops the run it works on, and it is ready again'() {
        reportInfo """
            The stop button cancels the run that answers the chat. The genie is then ready for
            the next message.
        """
        given:
            awake()

        when:
            say('take your time')
            waitUntil { prompts == ['take your time'] }
            runner.stopAnswering()

        then:
            waitUntil { genie.phase() == Genie.Phase.READY }
    }

    def 'Deleting the conversation the chat shows starts a new one'() {
        reportInfo """
            A conversation is deleted for good. The chat that showed it empties, and the next
            message starts a new conversation.
        """
        given:
            awake()
            say('hello')
            waitUntil { genie.phase() == Genie.Phase.READY }
            var conversation = Lamp.conversations(lamp).first()

        when:
            runner.forgetConversation(conversation.file())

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
            awake()
            say('hello')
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
            awake()
            Files.writeString(home().resolve('outbox/poem.txt'), 'roses are red')
            var gift = Files.writeString(tmp.resolve('recipe.md'), '# soup')

        when:
            runner.saveOutboxFile('poem.txt', tmp.resolve('saved-poem.txt'))
            runner.giveFile(gift)

        then:
            waitUntil { Files.exists(tmp.resolve('saved-poem.txt')) && Files.exists(home().resolve('inbox/recipe.md')) }
            Files.readString(tmp.resolve('saved-poem.txt')) == 'roses are red'
            Files.readString(home().resolve('inbox/recipe.md')) == '# soup'
            waitUntil { genie.transcript().entries().any { it.kind() == Entry.Kind.FILE && it.title() == 'recipe.md' } }
    }

    def 'A file the user deletes from the outbox is gone from the genie\'s home and from the chat'() {
        reportInfo """
            Let's consider the user deletes a file from the outbox, after the window asked them
            whether they are sure. The runner deletes it from the genie's ~/outbox through the
            lamp's ssh command, and looks into the outbox again, so the chat no longer offers to
            save it. The other files stay.
        """
        given:
            awake()
            Files.writeString(home().resolve('outbox/poem.txt'), 'roses are red')
            Files.writeString(home().resolve('outbox/song.txt'), 'la la la')
            runner.checkOutbox()
            waitUntil { genie.handouts().size() == 2 }

        when:
            runner.removeOutboxFile('poem.txt')

        then:
            waitUntil { genie.handouts()*.name() == ['song.txt'] }
            !Files.exists(home().resolve('outbox/poem.txt'))
            Files.exists(home().resolve('outbox/song.txt'))
    }

    def 'A folder given to the genie stays on the host, and the chat says only files can be given'() {
        reportInfo """
            Let's consider `GenieRunner.giveFile` is handed a folder rather than a file. A genie
            is given files one by one, each copied through the lamp's ssh command, so the runner
            copies nothing and adds a failed entry to the chat that names the folder. Without
            it, the user would read the error of a copy that failed.
        """
        given:
            awake()
            var folder = Files.createDirectory(tmp.resolve('recipes'))

        when:
            runner.giveFile(folder)

        then: 'the chat has a failed entry that names the folder'
            waitUntil { genie.transcript().entries().any { it.notice().filter { it instanceof Notice.NotAFile }.isPresent() } }
            var entry = genie.transcript().entries().find { it.notice().filter { it instanceof Notice.NotAFile }.isPresent() }
            entry.state() == Entry.State.FAILED
            entry.words(Lang.ENGLISH) == 'Only files can be given to the genie, and recipes is a folder.'

        and: 'nothing called recipes is in the genie\'s ~/inbox'
            !Files.exists(home().resolve('inbox/recipes'))
    }

    def 'A lamp that cannot be lit leaves a broken genie that says why'() {
        reportInfo """
            The first wake of a genie builds the sandbox, and much can go wrong on the way: no
            podman, no disk space, no network. The lamp's reason is shown as the genie's status
            and in its chat.
        """
        given:
            runner = new GenieRunner(lamp, { dir, name, lang, settings, key, wallpaper, progress, events, starting ->
                progress.accept(new Genie.Activity.CheckingThisComputer())
                throw new IOException('podman is not installed')
            } as LampLighter, { UnaryOperator<Genie> change -> synchronized (this) { genie = change.apply(genie) } } as Consumer)

        when:
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)

        then:
            waitUntil { genie.phase() == Genie.Phase.BROKEN }
            genie.activity().words(Lang.ENGLISH) == 'podman is not installed'
            genie.transcript().entries().last().isFailed()
    }

    def 'When the lamp stops under the genie, the genie says so'() {
        reportInfo """
            The sandbox can end without the app asking, for example with oillamp stop from a
            terminal. The genie is then broken, with the reason, and waking it starts afresh.
        """
        given:
            awake()

        when:
            assert host.oillamp.run('stop', lamp.toString()).succeeded()

        then:
            waitUntil { genie.phase() == Genie.Phase.BROKEN }
            genie.activity().words(Lang.ENGLISH).contains('stopped')
            !runner.isAwake()
    }

    def 'A lamp put out to sleep cannot break the genie once it woke again, whatever it reports late'() {
        reportInfo """
            Let's consider Jafar, woken, put to sleep, and woken again, as happens when the user
            goes back to an earlier moment. Each lamp reports its events on a thread of its own,
            so the first lamp's last `SessionStateChanged`, saying its session stopped because
            Genies, which started it, asked it to, can arrive after the second lamp is lit. That
            event is old news: `GenieRunner` hears a lamp's events only until it puts that lamp
            out, so Jafar stays awake rather than being shown broken.
        """
        given: 'a lighter that keeps where each lamp it lit sends its events'
            var real = lighter()
            var listeners = new CopyOnWriteArrayList<Consumer<LampEvent>>()
            runner = new GenieRunner(lamp, [
                    light: { Path directory, String name, Lang lang, Settings settings, String key, LampWallpaper wallpaper, Consumer<Genie.Activity> progress, Consumer<LampEvent> events, Consumer<LampLighter.Starting> starting ->
                        listeners << events
                        real.light(directory, name, lang, settings, key, wallpaper, progress, events, starting)
                    },
                    client: { real.client() }] as LampLighter,
                    { UnaryOperator<Genie> change -> synchronized (this) { genie = change.apply(genie) } } as Consumer)

        and: 'Jafar woke, slept, and woke again'
            awake()
            runner.sleep()
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }
            awake()

        when: 'the first lamp reports, late, that its session stopped'
            listeners.first().accept(new LampEvent.SessionStateChanged(
                    new LampSessionStatus('stopped', 'asked to stop by the application that started it', Duration.ofMinutes(1), 0, Tuple.of(LampWebPort))))

        then: 'Jafar is still awake, in its second lamp'
            genie.phase() == Genie.Phase.READY
            runner.isAwake()

    }

    def 'Putting a genie to sleep never shows it broken, though its session reports that it stopped'() {
        reportInfo """
            Let's consider Jafar, awake, put to sleep by the user. Genies ends the session it
            started, and while it waits for the sandbox to go, the session reports how it ends,
            down to its `SessionStateChanged` saying that it stopped. That is the end the user
            asked for, not the sandbox stopping under the genie: Jafar falls asleep and is
            asleep, never broken on the way, and the chat holds no broken notice.
        """
        given: 'a lighter that notes every event the lamp reports'
            var real = lighter()
            var heard = new CopyOnWriteArrayList<LampEvent>()
            runner = new GenieRunner(lamp, [
                    light: { Path directory, String name, Lang lang, Settings settings, String key, LampWallpaper wallpaper, Consumer<Genie.Activity> progress, Consumer<LampEvent> events, Consumer<LampLighter.Starting> starting ->
                        real.light(directory, name, lang, settings, key, wallpaper, progress, { LampEvent event ->
                            heard << event
                            events.accept(event)
                        } as Consumer<LampEvent>, starting)
                    },
                    client: { real.client() }] as LampLighter,
                    { UnaryOperator<Genie> change ->
                        synchronized (this) {
                            genie = change.apply(genie)
                            phases << genie.phase()
                        }
                    } as Consumer)

        and: 'Jafar is awake'
            awake()
            phases.clear()

        when:
            runner.sleep()
            waitUntil { genie.phase() == Genie.Phase.ASLEEP && !runner.isAwake() }

        then: 'the session reported that it stopped'
            heard.any { event -> event instanceof LampEvent.SessionStateChanged && event.status().state() == 'stopped' }

        and: 'Jafar fell asleep, and was never broken'
            phases.contains(Genie.Phase.FALLING_ASLEEP)
            !phases.contains(Genie.Phase.BROKEN)

        and: 'the chat has no broken notice'
            !genie.transcript().entries().any { entry -> entry.notice().filter { notice -> notice instanceof Notice.Broke }.isPresent() }
    }

    def 'A lamp that stopped under the genie cannot break it once it woke again, whatever it reports late'() {
        reportInfo """
            Let's consider Jafar, awake, whose session someone ends with `oillamp stop` from a
            terminal. Jafar is shown broken, and the user wakes it again, in a new lamp. The
            first lamp's events come on a thread of their own, so one of them can still arrive
            after that: here, a `SessionStateChanged` saying that its session stopped.
            `GenieRunner` stops hearing a lamp as soon as it went out by itself, as it does
            for one it put out, so Jafar stays awake in its new lamp rather than being shown
            broken.
        """
        given: 'a lighter that keeps where each lamp it lit sends its events'
            var real = lighter()
            var listeners = new CopyOnWriteArrayList<Consumer<LampEvent>>()
            runner = new GenieRunner(lamp, [
                    light: { Path directory, String name, Lang lang, Settings settings, String key, LampWallpaper wallpaper, Consumer<Genie.Activity> progress, Consumer<LampEvent> events, Consumer<LampLighter.Starting> starting ->
                        listeners << events
                        real.light(directory, name, lang, settings, key, wallpaper, progress, events, starting)
                    },
                    client: { real.client() }] as LampLighter,
                    { UnaryOperator<Genie> change -> synchronized (this) { genie = change.apply(genie) } } as Consumer)

        and: 'Jafar woke, its session was stopped from a terminal, and it woke again'
            awake()
            assert host.oillamp.run('stop', lamp.toString()).succeeded()
            waitUntil { genie.phase() == Genie.Phase.BROKEN }
            awake()

        when: 'the first lamp reports, late, that its session stopped'
            listeners.first().accept(new LampEvent.SessionStateChanged(
                    new LampSessionStatus('stopped', 'asked to stop with oillamp stop', Duration.ofMinutes(1), 0, Tuple.of(LampWebPort))))

        then: 'Jafar is still awake, in its second lamp'
            listeners.size() == 2
            genie.phase() == Genie.Phase.READY
            runner.isAwake()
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
            var heard = new CopyOnWriteArrayList<LampEvent>()
            runner = new GenieRunner(lamp, lighterNoting(heard), { UnaryOperator<Genie> change ->
                synchronized (this) {
                    genie = change.apply(genie)
                    phases << genie.phase()
                }
            } as Consumer)

        and: 'Jafar waking, its lamp building the image'
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { buildingTheImage(heard) }

        when: 'the user puts Jafar to sleep'
            var asked = System.nanoTime()
            runner.sleep()
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }
            var took = Duration.ofNanos(System.nanoTime() - asked)

        then: 'Jafar was asleep within seconds, not after the build'
            took < Duration.ofSeconds(30)

        and: 'it fell asleep, and was never broken'
            phases.contains(Genie.Phase.FALLING_ASLEEP)
            !phases.contains(Genie.Phase.BROKEN)
            !genie.transcript().entries().any { entry -> entry.notice().filter { notice -> notice instanceof Notice.Broke }.isPresent() }

        and: 'nothing runs for its lamp'
            !runner.isAwake()
            !LampClient.isRunning(lamp)
            host.client.run(new CliCommand.List()).isEmpty()
    }

    def 'Closing Genies with a genie still waking, kept running, returns at once, and its lamp comes up all the same'() {
        reportInfo """
            Let's consider Jafar, waking, its lamp building the sandbox image, when the user
            closes Genies and asks that the genies keep running. Genies does not wait until the
            lamp runs, which could take minutes: `GenieRunner.leaveRunningAndWait` tells the lamp
            to go on without Genies, and returns at once. The lamp goes on starting, and its
            session comes up.
        """
        given: 'a sandbox image that takes two seconds to build'
            host.machine { it.imageBuildTakes(Duration.ofSeconds(2)) }
            var heard = new CopyOnWriteArrayList<LampEvent>()
            runner = new GenieRunner(lamp, lighterNoting(heard), { UnaryOperator<Genie> change ->
                synchronized (this) { genie = change.apply(genie) }
            } as Consumer)

        and: 'Jafar waking, its lamp building the image'
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { buildingTheImage(heard) }

        when: 'Genies closes, keeping its genies running'
            var asked = System.nanoTime()
            runner.leaveRunningAndWait(180)
            var took = Duration.ofNanos(System.nanoTime() - asked)

        then: 'it returned at once'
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
            `GenieRunner.sleepAndWait` stops the lamp starting, and returns as soon as it has,
            within seconds, so that Genies can close; nothing runs for the lamp then.
        """
        given: 'a sandbox image that takes five minutes to build'
            host.machine { it.imageBuildTakes(Duration.ofMinutes(5)) }
            var heard = new CopyOnWriteArrayList<LampEvent>()
            runner = new GenieRunner(lamp, lighterNoting(heard), { UnaryOperator<Genie> change ->
                synchronized (this) { genie = change.apply(genie) }
            } as Consumer)

        and: 'Jafar waking, its lamp building the image'
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { buildingTheImage(heard) }

        when: 'Genies closes, putting its genies to sleep'
            var asked = System.nanoTime()
            runner.sleepAndWait(180)
            var took = Duration.ofNanos(System.nanoTime() - asked)

        then: 'it returned within seconds, with Jafar asleep'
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
            lamp again would find it taken, and leave Jafar broken. `GenieRunner.wake` joins the
            lamp that runs instead, and Jafar is awake in it.
        """
        given: 'Jafar\'s lamp, left running by a Genies that closed'
            awake()
            runner.leaveRunningAndWait(30)
            assert LampClient.isRunning(lamp)

        and: 'a Genies that holds no lamp of Jafar\'s'
            synchronized (this) { genie = Genie.named('Jafar') }
            runner = new GenieRunner(lamp, lighter(), { UnaryOperator<Genie> change ->
                synchronized (this) { genie = change.apply(genie) }
            } as Consumer)
            var engines = host.engines.size()

        when: 'the user wakes Jafar'
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { genie.phase() == Genie.Phase.READY }

        then: 'Genies joined the lamp, and lit nothing'
            host.engines.drop(engines)*.arguments*.first() == ['follow']
            runner.isAwake()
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
            awake()

        when:
            var shown = lampShow('the map you asked for')

        then:
            shown.status == 0
            waitUntil { genie.desktopShown() }
            genie.showing() == 'the map you asked for'

        and: 'the desktop, as the app reaches it'
            var desktop = runner.desktop().orElseThrow()
            desktop.socket().endsWith('sockets/infra/vnc.sock')
            [desktop.ownWidth(), desktop.ownHeight()] == [1920, 1080]

        when: 'the user closes the desktop'
            synchronized (this) { genie = genie.withDesktopShown(false) }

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
            awake()
            say('hello there')
            waitUntil { genie.phase() == Genie.Phase.READY && said().contains('You said: hello there') }
            var file = genie.conversations().here().file()
            runner.leaveRunningAndWait(30)

        when: 'the app opens again'
            genie = Genie.named('Jafar')
            runner = new GenieRunner(lamp, lighter(), { UnaryOperator<Genie> change ->
                synchronized (this) { genie = change.apply(genie) }
            } as Consumer)
            runner.rejoin(file, '')

        then: 'the genie is awake, in the conversation it was in'
            waitUntil { genie.phase() == Genie.Phase.READY && said() == ['hello there', 'You said: hello there'] }
            runner.isAwake()

        when: 'the user asks something more'
            say('and now?')

        then: 'it answers'
            waitUntil { genie.phase() == Genie.Phase.READY && said().last() == 'You said: and now?' }

        when: 'it is put to sleep'
            runner.sleepAndWait(30)

        then: 'its lamp is out'
            !new LampLighterImpl(host.launcher).isLit(lamp)
    }

    def 'A genie left running while it answers is found answering, and the answer comes in'() {
        reportInfo """
            The user may close Genies while the genie works on their question. Kept running, the
            genie goes on with it. When Genies opens again, the chat shows that conversation with
            the question, and the genie working on it, as if Genies had never closed. The answer
            arrives there, once.
        """
        given: 'a genie working on a question, left running as the app closed'
            awake()
            say('take your time')
            waitUntil { prompts.contains('take your time') }
            runner.leaveRunningAndWait(30)

        when: 'the app opens again'
            genie = Genie.named('Jafar')
            runner = new GenieRunner(lamp, lighter(), { UnaryOperator<Genie> change ->
                synchronized (this) { genie = change.apply(genie) }
            } as Consumer)
            runner.rejoin('', '')

        then: 'the genie is working on the question'
            waitUntil { genie.phase() == Genie.Phase.WORKING && said() == ['take your time'] }

        when: 'it is done'
            release.countDown()

        then: 'the answer is in the chat, and the genie waits for the user'
            waitUntil { genie.phase() == Genie.Phase.READY && said() == ['take your time', 'You said: take your time'] }
    }

    def 'A genie whose lamp is out stays asleep when the app opens'() {
        reportInfo """
            Genies looks for a lamp left running under every genie it keeps. Most are out, and
            those genies stay as they were: asleep, with nothing lit.
        """
        when:
            runner.rejoin('', '')
            Thread.sleep(500)

        then:
            genie.phase() == Genie.Phase.ASLEEP
            !runner.isAwake()
    }

    def 'Closing Genies with genies awake asks what becomes of them, by name'() {
        reportInfo """
            Closing Genies used to put every genie to sleep. Now, when any is awake, Genies asks
            first: put them to sleep, keep them running in the background, or not close after
            all. The question names the genies, and says what keeping them running means, in
            the language Genies speaks, as its answers and its title do.
        """
        given: 'the words of the dialogs, in English and in German'
            def english = Lang.ENGLISH.DIALOGS()
            def german = Lang.GERMAN.DIALOGS()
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

    private void awake() {
        runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
        waitUntil { genie.phase() == Genie.Phase.READY }
    }

    private void say(String text) {
        synchronized (this) { genie = genie.withDraft(text).send() }
        runner.sendMessage(text)
    }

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

    /** oillamp's engine in this JVM, through the Lamp API, noting when the genie's lamp is put out. */
    private LampLighter lighter() {
        var real = new LampLighterImpl(host.launcher)
        var light = { Path directory, String name, Lang lang, Settings settings, String key, LampWallpaper wallpaper, Consumer<Genie.Activity> progress, Consumer<LampEvent> events, Consumer<LampLighter.Starting> starting ->
            noted(real.light(directory, name, lang, settings, key, wallpaper, progress, events, starting))
        }
        var join = { Path directory, Consumer<LampEvent> events ->
            real.join(directory, events).map { noted(it) }
        }
        return [light: light, join: join, isLit: { Path directory -> real.isLit(directory) },
                client: { real.client() }] as LampLighter
    }

    /** oillamp's engine in this JVM, through the Lamp API, noting every event its lamps report in `heard`. */
    private LampLighter lighterNoting(List<LampEvent> heard) {
        var real = lighter()
        return [light: { Path directory, String name, Lang lang, Settings settings, String key, LampWallpaper wallpaper, Consumer<Genie.Activity> progress, Consumer<LampEvent> events, Consumer<LampLighter.Starting> starting ->
                    real.light(directory, name, lang, settings, key, wallpaper, progress, { LampEvent event ->
                        heard << event
                        events.accept(event)
                    } as Consumer<LampEvent>, starting)
                },
                isLit: { Path directory -> real.isLit(directory) },
                client: { real.client() }] as LampLighter
    }

    /** Whether the lamp has begun to build its sandbox image, as `heard` tells. */
    private static boolean buildingTheImage(List<LampEvent> heard) {
        heard.any { it instanceof LampEvent.StepStarted && it.step().kind() == 'BuildImage' }
    }

    /** `lit`, except that putting it out is noted. */
    private LampLighter.Lit noted(LampLighter.Lit lit) {
            new LampLighter.Lit() {
                Process exec(String... command) { lit.exec(command) }
                dev.gui.desktop.Desktop desktop() { lit.desktop() }
                LampRunHandle prompt(LampPrompt question, Consumer<LampEvent> observer) { lit.prompt(question, observer) }
                void cancel(LampId.Run run) { lit.cancel(run) }
                void useModel(String model, Optional<String> key) { lit.useModel(model, key) }
                void useInstructions(String text) { lit.useInstructions(text) }
                void decidePermission(dev.cli.LampId.Question question, boolean allowed) { lit.decidePermission(question, allowed) }
                void close() { closed << 'closed'; lit.close() }
                void leaveRunning() { lit.leaveRunning() }
            }
    }

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw new AssertionError("never happened; the genie is ${genie.phase()} (${genie.activity()}), " +
                                 "saying ${said()}" as Object)
    }
}
