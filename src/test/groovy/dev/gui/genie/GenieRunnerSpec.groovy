package dev.gui.genie

import dev.cli.LampConversation
import dev.cli.LampEvent
import dev.cli.LampMessage
import dev.cli.LampSessionStatus
import dev.cli.LampWallpaper
import dev.cli.LampWebPort
import dev.gui.model.Genie
import dev.gui.model.Lang
import dev.gui.model.Notice
import dev.gui.model.Settings
import dev.lamp.Lamp
import oillamp.ScenarioHost
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout
import sprouts.Tuple

import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.function.UnaryOperator

@Narrative('''
The backend's own tests of `GenieRunner`, an internal class of Genies, for what cannot be reached
through `Genies`: a lamp's late events, which arrive on a thread of their own after the lamp went
out. The scenarios hand the runner a lighter that keeps where each lamp sends its events, or notes
them, around oillamp's real engine, run in this JVM on a simulated machine.

How a genie lives, as the window sees it, is specified through `Genies` in `gui.KeepingAGenieAliveSpec`.
''')
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class GenieRunnerSpec extends Specification {

    @TempDir Path tmp
    ScenarioHost host
    Path lamp
    Genie genie = Genie.named('Jafar')
    /** Every phase the genie was in, in order, as the runner's changes left it. */
    final List<Genie.Phase> phases = new CopyOnWriteArrayList<>()
    GenieRunner runner

    def setup() {
        host = new ScenarioHost(tmp)
        lamp = host.lampPath('jafar')
        host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(80)).agent { String prompt -> 'You said: ' + prompt } }
    }

    def cleanup() {
        runner?.sleepAndWait(30)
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
            var real = new LampLighterImpl(host.launcher)
            var listeners = new CopyOnWriteArrayList<Consumer<LampEvent>>()
            runner = new GenieRunner(lamp, [
                    light: { Path directory, String name, Lang lang, Settings settings, String key, LampWallpaper wallpaper, Consumer<Genie.Activity> progress, Consumer<LampEvent> events, Consumer<LampLighter.Starting> starting ->
                        listeners << events
                        real.light(directory, name, lang, settings, key, wallpaper, progress, events, starting)
                    },
                    client: { real.client() }] as LampLighter,
                    { UnaryOperator<Genie> change -> synchronized (this) { genie = change.apply(genie) } } as Consumer)

        and: 'Jafar woke, slept, and woke again'
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { genie.phase() == Genie.Phase.READY }
            runner.sleep()
            waitUntil { genie.phase() == Genie.Phase.ASLEEP }
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { genie.phase() == Genie.Phase.READY }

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
            var real = new LampLighterImpl(host.launcher)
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
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { genie.phase() == Genie.Phase.READY }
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
            var real = new LampLighterImpl(host.launcher)
            var listeners = new CopyOnWriteArrayList<Consumer<LampEvent>>()
            runner = new GenieRunner(lamp, [
                    light: { Path directory, String name, Lang lang, Settings settings, String key, LampWallpaper wallpaper, Consumer<Genie.Activity> progress, Consumer<LampEvent> events, Consumer<LampLighter.Starting> starting ->
                        listeners << events
                        real.light(directory, name, lang, settings, key, wallpaper, progress, events, starting)
                    },
                    client: { real.client() }] as LampLighter,
                    { UnaryOperator<Genie> change -> synchronized (this) { genie = change.apply(genie) } } as Consumer)

        and: 'Jafar woke, its session was stopped from a terminal, and it woke again'
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { genie.phase() == Genie.Phase.READY }
            assert host.oillamp.run('stop', lamp.toString()).succeeded()
            waitUntil { genie.phase() == Genie.Phase.BROKEN }
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { genie.phase() == Genie.Phase.READY }

        when: 'the first lamp reports, late, that its session stopped'
            listeners.first().accept(new LampEvent.SessionStateChanged(
                    new LampSessionStatus('stopped', 'asked to stop with oillamp stop', Duration.ofMinutes(1), 0, Tuple.of(LampWebPort))))

        then: 'Jafar is still awake, in its second lamp'
            listeners.size() == 2
            genie.phase() == Genie.Phase.READY
            runner.isAwake()
    }

    def 'A message sent while the wake-up of a background task works in the shown conversation never forks it'() {
        reportInfo """
            Let's consider Jafar, whose background task ended while he was idle. The session then
            wakes the agent with the task's end, in the conversation the task was started in,
            which the chat shows: a run whose `LampRun.cause` is `TaskEnded`. `GenieRunner` did
            not send that run, but it follows it as the chat's own. While it works, the user
            sends a message.

            That message must go to the end of the conversation: joined to the run, or after it.
            It must never be placed after the entry the chat showed before the wake-up began. That
            would be `LampPrompt.forkFrom` an older entry, and pi would start a second branch beside
            the wake-up's work. The agent would then no longer see what it did in that run.

            The agent holds its answer to the wake-up until the scenario lets it go, so the message
            arrives while the run works.
        """
        given: 'an agent that holds its answer to a background task\'s wake-up until released'
            var wakeStarted = new java.util.concurrent.CountDownLatch(1)
            var releaseWake = new java.util.concurrent.CountDownLatch(1)
            var prompts = new CopyOnWriteArrayList<String>()
            var socket = host.runtime.resolve('oillamp/k3v7x2ab/sockets/host/background.sock')
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                prompts << prompt
                if (prompt == 'Start the build in the background')
                    assert ask(socket, [op: 'start', command: 'while [ ! -f ~/task-gate ]; do sleep 0.1; done',
                            label: '', cwd: '', toolCall: 'call-1']).ok
                if (prompt.startsWith('[oillamp] Background task')) {
                    wakeStarted.countDown()
                    releaseWake.await(30, TimeUnit.SECONDS)
                    return 'Read the task\'s output'
                }
                'You said: ' + prompt
            } }
            runner = new GenieRunner(lamp, new LampLighterImpl(host.launcher),
                    { UnaryOperator<Genie> change -> synchronized (this) { genie = change.apply(genie) } } as Consumer)

        and: 'Jafar is awake and answered a first message, in a conversation the chat shows'
            runner.wake('Jafar', Settings.defaults(), 'sk-key', LampWallpaper.WAVES_DARK)
            waitUntil { genie.phase() == Genie.Phase.READY }
            runner.sendMessage('Start the build in the background')
            waitUntil { prompts.size() == 1 && genie.phase() == Genie.Phase.READY && conversations().size() == 1 && conversations().first().line().size() == 2 }
            var conversation = conversations().first()

        when: 'the background task ends, and wakes the agent in that conversation'
            java.nio.file.Files.writeString(Lamp.agentHome(lamp).orElseThrow().resolve('task-gate'), '')
            assert wakeStarted.await(30, TimeUnit.SECONDS)
            waitUntil { genie.phase() == Genie.Phase.WORKING }

        and: 'the user sends a message while that run works, and the run then ends'
            runner.sendMessage('Is the build done?')
            Thread.sleep(500)
            releaseWake.countDown()
            waitUntil { prompts.size() == 3 && genie.phase() == Genie.Phase.READY }
            waitUntil { Lamp.conversation(lamp, conversation.id()).get().entries().size() >= 6 }
            var after = Lamp.conversation(lamp, conversation.id()).get()

        then: 'the agent heard the first message, the wake-up and then the user\'s message'
            prompts == ['Start the build in the background', WAKE, 'Is the build done?']

        and: 'the conversation never forked: every message has at most one message after it'
            after.entries().findAll { entry -> after.children(entry.id()).size() > 1 }.isEmpty()

        and: 'the line it stands on holds the wake-up and its answer before the user\'s message'
            after.line()*.message().findAll { it instanceof LampMessage.ToAgent }*.text() ==
                    ['Start the build in the background', WAKE, 'Is the build done?']
    }

    private List<LampConversation> conversations() { Lamp.conversations(lamp) }

    /** The session's notice of the end of the task the scenario's agent starts. */
    static final String WAKE = '[oillamp] Background task task-1 finished successfully.\n' +
            'Command: while [ ! -f ~/task-gate ]; do sleep 0.1; done\n\n' +
            'Use background_output("task-1") to read more, or background_list to see all tasks.'

    private static Map ask(Path socket, Map request) {
        java.nio.channels.SocketChannel.open(java.net.UnixDomainSocketAddress.of(socket)).withCloseable { channel ->
            channel.write(java.nio.ByteBuffer.wrap((groovy.json.JsonOutput.toJson(request) + '\n').getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            channel.shutdownOutput()
            var answer = new ByteArrayOutputStream()
            var buffer = java.nio.ByteBuffer.allocate(8192)
            while (channel.read(buffer) >= 0) {
                answer.write(buffer.array(), 0, buffer.position())
                buffer.clear()
            }
            (Map) new groovy.json.JsonSlurper().parseText(answer.toString(java.nio.charset.StandardCharsets.UTF_8).readLines().first())
        }
    }

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw new AssertionError("never happened; the genie is ${genie.phase()} (${genie.activity()})" as Object)
    }
}
