package dev.gui.genie

import dev.cli.LampConversation
import dev.cli.LampEvent
import dev.cli.LampMessage
import dev.cli.LampPrompt
import dev.cli.LampRunOutcome
import dev.cli.LampWallpaper
import dev.gui.model.Genie
import dev.gui.model.Lang
import dev.gui.model.Notice
import dev.gui.model.Settings
import dev.lamp.Lamp
import dev.lamp.LampRunHandle
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import oillamp.ScenarioHost
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout

import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.function.UnaryOperator

@Narrative('''
Where a message goes when the user sends it while the genie works: into the run in progress, as
a steering message, after that run, or in a conversation of its own. These scenarios pin exactly
what `GenieRunner` sends to the lamp today, with which placement, and what comes of it in the
conversation pi keeps, so that its inner workings can change without changing any of this.

Each scenario runs oillamp's real engine in this JVM on a simulated machine, with a stand-in pi
that holds its answer to a prompt until the scenario lets it go. The lighter is the real one,
wrapped so that every prompt Genies hands the lamp is noted as it was sent.
''')
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Sending_While_The_Genie_Works_Spec extends Specification {

    /** The command of the agent's background task: it ends once the scenario opens its gate. */
    static final String TASK_COMMAND = 'while [ ! -f ~/task-gate ]; do sleep 0.1; done'
    /** The session's notice of the task's end, which wakes the agent or joins its run. */
    static final String TASK_WAKE = '[oillamp] Background task task-1 finished successfully.\nCommand: ' + TASK_COMMAND +
            '\n\nUse background_output("task-1") to read more, or background_list to see all tasks.'

    @TempDir Path tmp
    ScenarioHost host
    Path lamp
    Genie genie = Genie.named('Jafar')
    GenieRunner runner
    /** Every prompt the lamp took from the runner, in the order it took them. */
    final List<LampPrompt> sent = new CopyOnWriteArrayList<>()
    /** Every prompt the stand-in pi was given, in order: questions and steering messages alike. */
    final List<String> prompts = new CopyOnWriteArrayList<>()
    /** Prompts whose answer waits until released, by prompt, and whether each began. */
    final Map<String, CountDownLatch> holds = new ConcurrentHashMap<>()
    final Map<String, CountDownLatch> began = new ConcurrentHashMap<>()
    /** The question in whose run the agent starts its background task. */
    String startsTheTask = 'start the build'
    /** Every run the lamp's session reported finished, with its outcome. */
    final List<LampEvent.RunFinished> finished = new CopyOnWriteArrayList<>()

    def setup() {
        host = new ScenarioHost(tmp)
        lamp = host.lampPath('jafar')
        host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(100)).agent { String prompt ->
            prompts << prompt
            if (prompt == startsTheTask) assert askTheSession([op: 'start', command: TASK_COMMAND, label: '', cwd: '', toolCall: 'call-1']).ok
            began.computeIfAbsent(prompt, { new CountDownLatch(1) }).countDown()
            var hold = holds.get(prompt)
            if (hold != null) hold.await(60, TimeUnit.SECONDS)
            'You said: ' + prompt
        } }
        var real = new LampLighterImpl(host.launcher)
        runner = new GenieRunner(lamp, [
                light: { Path directory, String name, Lang lang, Settings settings, String key, LampWallpaper wallpaper,
                         Consumer<Genie.Activity> progress, Consumer<LampEvent> events, Consumer<LampLighter.Starting> starting ->
                    noting(real.light(directory, name, lang, settings, key, wallpaper, progress, { LampEvent event ->
                        if (event instanceof LampEvent.RunFinished) finished << (LampEvent.RunFinished) event
                        events.accept(event)
                    } as Consumer<LampEvent>, starting))
                },
                client: { real.client() }] as LampLighter,
                { UnaryOperator<Genie> change -> synchronized (this) { genie = change.apply(genie) } } as Consumer)
    }

    def cleanup() {
        holds.values().each { it.countDown() }
        runner?.sleepAndWait(30)
    }

    def 'A message sent while the genie answers in the shown conversation joins that run, as a steering message'() {
        reportInfo """
            The genie works on a task in the conversation the chat shows. The user sends another
            message meanwhile. Genies sends it into that conversation, by its id, asking the lamp
            to let it join the run in progress (`WhileWorking.STEER`). The lamp takes it in at
            the agent's next turn: one run answers both, and no second run starts for it.
        """
        given: 'a conversation the genie answered in, and a task it takes its time over'
            awake()
            var conversation = askedAndAnswered('hello')
            holding('take your time')

        when: 'the user sends a message while the genie works on the task'
            runner.sendMessage('take your time')
            waitFor('take your time')
            runner.sendMessage('and one more thing')
            waitUntil { sent.size() == 3 }
            release('take your time')
            waitUntil { prompts.size() == 3 && genie.phase() == Genie.Phase.READY && finished.size() == 2 }

        then: 'Genies sent it into that conversation, to join the run'
            sent*.text() == ['hello', 'take your time', 'and one more thing']
            sent[2].placement() == new LampPrompt.Placement.In(conversation.id())
            sent[2].whileWorking() == LampPrompt.WhileWorking.STEER

        and: 'one run answered the task and the message, and no other run started for it'
            finished*.run()*.prompt() == ['hello', 'take your time']
            finished.every { it.outcome() == LampRunOutcome.FINISHED }

        and: 'the conversation has both, in order, on one line'
            unforked(conversation)
            toAgent(conversation) == ['hello', 'take your time', 'and one more thing']
    }

    def 'A message sent while a background wake-up works in the shown conversation joins that run, as a steering message'() {
        reportInfo """
            A background task ended, and its wake-up runs in the conversation the chat shows. The
            chat follows that run as its own, though Genies did not send it. A message the user
            sends meanwhile joins it, as it would join a run Genies sent: into that conversation,
            by its id, with `WhileWorking.STEER`. One run answers the wake-up and the message.
            It never goes after the entry the chat showed before the wake-up, which would fork.
        """
        given: 'a conversation the genie answered in'
            awake()
            var conversation = askedAndAnswered('start the build')
            holding(TASK_WAKE)

        when: 'the background task wakes the agent there, and the user sends a message meanwhile'
            theTaskEnds()
            waitFor(TASK_WAKE)
            waitUntil { genie.phase() == Genie.Phase.WORKING }
            runner.sendMessage('is the build done?')
            waitUntil { sent.size() == 2 }
            release(TASK_WAKE)
            waitUntil { prompts.size() == 3 && genie.phase() == Genie.Phase.READY && finished.size() == 2 }

        then: 'Genies sent it into that conversation, to join the wake-up\'s run'
            sent*.text() == ['start the build', 'is the build done?']
            sent[1].placement() == new LampPrompt.Placement.In(conversation.id())
            sent[1].whileWorking() == LampPrompt.WhileWorking.STEER

        and: 'the wake-up\'s run answered both, and no other run started'
            finished*.run()*.prompt() == ['start the build', TASK_WAKE]

        and: 'the conversation has the wake-up before the message, on one line'
            unforked(conversation)
            toAgent(conversation) == ['start the build', TASK_WAKE, 'is the build done?']
    }

    def 'Several messages sent while the genie works all reach it, once each, in the order they were sent'() {
        reportInfo """
            The user sends three messages while the genie works on a task in the conversation the
            chat shows. Each joins the run, in the order sent; none is lost, none is sent twice.
        """
        given:
            awake()
            var conversation = askedAndAnswered('hello')
            holding('take your time')

        when:
            runner.sendMessage('take your time')
            waitFor('take your time')
            runner.sendMessage('one')
            runner.sendMessage('two')
            runner.sendMessage('three')
            waitUntil { sent.size() == 5 }
            release('take your time')
            waitUntil { prompts.size() == 5 && genie.phase() == Genie.Phase.READY && finished.size() == 2 }

        then:
            sent*.text() == ['hello', 'take your time', 'one', 'two', 'three']
            sent.drop(2).every { it.whileWorking() == LampPrompt.WhileWorking.STEER }
            prompts == ['hello', 'take your time', 'one', 'two', 'three']
            finished*.run()*.prompt() == ['hello', 'take your time']
            toAgent(conversation) == ['hello', 'take your time', 'one', 'two', 'three']
            unforked(conversation)
    }

    def 'A message sent while the genie answers a question asked differently joins that answer, on the new branch'() {
        reportInfo """
            The user asks one of their questions differently. pi keeps the old question and its
            answer as a branch, and answers the new one on a branch of its own. While it does, the
            user sends another message. It joins that run, as a steering message, so it lands on
            the new branch: never after the old answer the chat showed before.
        """
        given: 'a conversation of one question'
            awake()
            var conversation = askedAndAnswered('hello')
            var question = Lamp.conversation(lamp, conversation.id()).get().entries().find { it.message().text() == 'hello' }
            var answer = Lamp.conversation(lamp, conversation.id()).get().entries().find { it.message().text() == 'You said: hello' }
            holding('take your time')

        when: 'the user asks it differently, and sends a message while the genie works on that'
            runner.askInstead(question.id().value(), 'take your time')
            waitFor('take your time')
            runner.sendMessage('and one more thing')
            waitUntil { sent.size() == 3 }
            release('take your time')
            waitUntil { prompts.size() == 3 && genie.phase() == Genie.Phase.READY && finished.size() == 2 }
            var after = Lamp.conversation(lamp, conversation.id()).get()

        then: 'the question went instead of the old one, and the message joined its run'
            sent[1].placement() instanceof LampPrompt.Placement.InsteadOf
            sent[2].placement() == new LampPrompt.Placement.In(conversation.id())
            sent[2].whileWorking() == LampPrompt.WhileWorking.STEER
            finished*.run()*.prompt() == ['hello', 'take your time']

        and: 'the message is on the new branch, and nothing follows the old answer'
            toAgent(after) == ['take your time', 'and one more thing']
            after.children(answer.id()).isEmpty()
    }

    def 'A background wake-up in a conversation the chat does not show changes only the tree'() {
        reportInfo """
            A background task started in one conversation ends while the chat shows another. Its
            wake-up runs in the conversation it was started in. The chat does not follow it: the
            genie stays ready, a message the user sends goes out at once where the chat is, and
            the tree learns of the wake-up's answer when its run ends.
        """
        given: 'two conversations, the chat showing the second'
            awake()
            var first = askedAndAnswered('start the build')
            freshConversation()
            var second = askedAndAnswered('another topic')
            holding(TASK_WAKE)

        when: 'the background task started in the first conversation ends'
            theTaskEnds()
            waitFor(TASK_WAKE)
            Thread.sleep(300)

        then: 'the chat does not follow it: the genie is ready'
            genie.phase() == Genie.Phase.READY
            genie.conversations().here().file() == second.file()

        when: 'the user sends a message where the chat is, while the wake-up works'
            runner.sendMessage('still here')
            waitUntil { sent.size() == 3 }

        then: 'it goes out at once, as a run of its own, in the conversation the chat shows'
            sent[2].text() == 'still here'
            sent[2].placement() == new LampPrompt.Placement.In(second.id())
            sent[2].whileWorking() == LampPrompt.WhileWorking.QUEUE

        when: 'the wake-up ends'
            release(TASK_WAKE)
            waitUntil { finished.size() == 4 && genie.phase() == Genie.Phase.READY }

        then: 'each went on in its own conversation, and the tree learns of the wake-up'
            toAgent(first) == ['start the build', TASK_WAKE]
            toAgent(second) == ['another topic', 'still here']
            waitUntil { genie.conversations().all().size() == 2 }
    }

    def 'Stopping the genie while it works on a background wake-up in the shown conversation stops that run'() {
        reportInfo """
            The chat follows a background task's wake-up in the conversation it shows. The Stop
            button stops the run the chat follows, whoever started it: here the wake-up's. The
            genie is then ready again.
        """
        given:
            awake()
            var conversation = askedAndAnswered('start the build')
            holding(TASK_WAKE)
            theTaskEnds()
            waitFor(TASK_WAKE)
            waitUntil { genie.phase() == Genie.Phase.WORKING }

        when:
            runner.stopAnswering()

        then:
            waitUntil { finished.size() == 2 && genie.phase() == Genie.Phase.READY }
            finished[1].run().prompt() == TASK_WAKE
            finished[1].outcome() == LampRunOutcome.CANCELLED
    }

    def 'A background wake-up in the shown conversation moves a chat that stood at an earlier answer to its end'() {
        reportInfo """
            The user went back to an earlier answer of the conversation the chat shows. A
            background task's wake-up then runs in that conversation. The chat follows it as its
            own, as it shows that conversation, and when the run ends the chat stands where the
            conversation now ends. So the user's next message goes on after the wake-up, in the
            same conversation: it does not fork from the answer they went back to.

            This pins what Genies does now. Whether a chat the user moved on purpose should stay
            where they put it is still to be decided.
        """
        given: 'a conversation of two questions, the first of which started a background task, and the chat at the first answer'
            startsTheTask = 'hello'
            awake()
            var conversation = askedAndAnswered('hello')
            askedAndAnswered('and again')
            var firstAnswer = Lamp.conversation(lamp, conversation.id()).get().entries().find { it.message().text() == 'You said: hello' }
            runner.goToConversation(conversation.file(), firstAnswer.id().value())
            waitUntil { genie.conversations().here().leaf() == firstAnswer.id().value() }

        when: 'the background task ends, and its wake-up in that conversation ends'
            theTaskEnds()
            waitUntil { finished.size() == 3 && genie.phase() == Genie.Phase.READY }

        then: 'the chat stands where the conversation now ends'
            var woken = Lamp.conversation(lamp, conversation.id()).get()
            waitUntil { genie.conversations().here().leaf() == woken.leaf().orElseThrow().value() }

        when: 'the user then asks something'
            runner.sendMessage('something else')
            waitUntil { finished.size() == 4 && genie.phase() == Genie.Phase.READY }

        then: 'it went to the end of that conversation, after the wake-up, without forking'
            sent*.text() == ['hello', 'and again', 'something else']
            sent[2].placement() == new LampPrompt.Placement.In(conversation.id())
            unforked(conversation)
            toAgent(conversation) == ['hello', 'and again', TASK_WAKE, 'something else']
    }



    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private void awake() {
        runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
        waitUntil { genie.phase() == Genie.Phase.READY }
    }

    /** Sends `text` where the chat is, waits until it is answered, and gives the conversation it went to. */
    private LampConversation askedAndAnswered(String text) {
        int before = finished.size()
        runner.sendMessage(text)
        waitUntil { finished.size() == before + 1 && genie.phase() == Genie.Phase.READY }
        var id = finished.last().conversation().orElseThrow()
        waitUntil { Lamp.conversation(lamp, id).map { it.line()*.message()*.text().contains('You said: ' + text) }.orElse(false) }
        var conversation = Lamp.conversation(lamp, id).get()
        waitUntil { genie.conversations().here() == new dev.gui.model.Conversations.Here(conversation.file(), conversation.leaf().orElseThrow().value()) }
        conversation
    }

    /** Has the chat start a new conversation, and waits until the next message would begin one. */
    private void freshConversation() {
        runner.startAfresh()
        waitUntil { genie.conversations().here() == dev.gui.model.Conversations.Here.UNKNOWN }
    }

    private void holding(String prompt) { holds.put(prompt, new CountDownLatch(1)) }

    private void release(String prompt) { holds.get(prompt).countDown() }

    private void waitFor(String prompt) {
        assert began.computeIfAbsent(prompt, { new CountDownLatch(1) }).await(30, TimeUnit.SECONDS)
    }

    /** The messages to the agent on the line the conversation stands on, as saved now. */
    private List<String> toAgent(LampConversation conversation) {
        Lamp.conversation(lamp, conversation.id()).get().line()*.message()
                .findAll { it instanceof LampMessage.ToAgent }*.text()
    }

    private boolean unforked(LampConversation conversation) {
        var now = Lamp.conversation(lamp, conversation.id()).get()
        now.entries().every { now.children(it.id()).size() <= 1 }
    }

    /** Opens the gate the agent's background task waits for, so that its command ends. */
    private void theTaskEnds() {
        Files.writeString(Lamp.agentHome(lamp).orElseThrow().resolve('task-gate'), '')
    }

    /** Asks the session what the agent's background task tools ask it. */
    private Map askTheSession(Map request) {
        var socket = host.runtime.resolve('oillamp/k3v7x2ab/sockets/host/background.sock')
        SocketChannel.open(UnixDomainSocketAddress.of(socket)).withCloseable { channel ->
            channel.write(ByteBuffer.wrap((JsonOutput.toJson(request) + '\n')
                    .getBytes(StandardCharsets.UTF_8)))
            channel.shutdownOutput()
            var answer = new ByteArrayOutputStream()
            var buffer = ByteBuffer.allocate(8192)
            while (channel.read(buffer) >= 0) {
                answer.write(buffer.array(), 0, buffer.position())
                buffer.clear()
            }
            (Map) new JsonSlurper().parseText(answer.toString(StandardCharsets.UTF_8).readLines().first())
        }
    }

    /** `lit`, noting every prompt the runner hands it. */
    private LampLighter.Lit noting(LampLighter.Lit lit) {
        new LampLighter.Lit() {
            Process exec(String... command) { lit.exec(command) }
            dev.gui.desktop.Desktop desktop() { lit.desktop() }
            LampRunHandle prompt(LampPrompt question, Consumer<LampEvent> observer) {
                // Noted once the lamp took it: a steering message noted before then could still find
                // the run ended, once the scenario lets the run go on.
                var handle = lit.prompt(question, observer)
                sent << question
                handle
            }
            void cancel(dev.cli.LampId.Run run) { lit.cancel(run) }
            void useModel(String model, Optional<String> key) { lit.useModel(model, key) }
            void useInstructions(String text) { lit.useInstructions(text) }
            void decidePermission(dev.cli.LampId.Question question, boolean allowed) { lit.decidePermission(question, allowed) }
            void close() { lit.close() }
            void leaveRunning() { lit.leaveRunning() }
        }
    }

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw new AssertionError("never happened; the genie is ${genie.phase()} (${genie.activity()}); " +
                "sent ${sent*.text()}; prompts ${prompts}; finished ${finished*.run()*.prompt()}; " +
                "chat at ${genie.conversations().here()} showing ${genie.transcript().entries().collect { it.kind().toString() + ':' + it.text() }}" as Object)
    }
}
