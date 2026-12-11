package dev.gui.genie

import dev.cli.LampEvent
import dev.cli.LampSessionStatus
import dev.cli.LampWallpaper
import dev.cli.LampWebPort
import dev.gui.model.Genie
import dev.gui.model.Lang
import dev.gui.model.Notice
import dev.gui.model.Settings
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

    private void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw new AssertionError("never happened; the genie is ${genie.phase()} (${genie.activity()})" as Object)
    }
}
