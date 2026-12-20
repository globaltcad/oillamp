package oillamp

import dev.lamp.Lamp
import dev.cli.CliCommand
import dev.oillamp.OilLamp
import dev.oillamp.Machine.SimulatedDesktop
import groovy.json.JsonOutput
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Watching the agent\'s desktop over AG-UI')
@Narrative('''
An agent shows the person what it does on its desktop by running `lamp show "what it shows"` in its
sandbox. A program on the lamp's own machine, such as Genies, then opens the desktop. A chat app on
the person's phone has no access to the desktop's VNC socket, and AG-UI has no way to stream a
desktop. So oillamp's AG-UI server adds two things of its own, which other AG-UI clients never see:

- A client that says `watchesDesktop` in `forwardedProps.oillamp` is told in the run's stream when
  the agent runs `lamp show`: an `ACTIVITY_SNAPSHOT` event of the type `oillamp.desktop`, whose
  content holds the agent's words and the address to watch the desktop at.
- `GET /desktop?width=<w>&height=<h>` streams the desktop as JPEG pictures, in
  `multipart/x-mixed-replace`. The desktop takes the size the client asks for, the size of the
  panel it shows the desktop in, and gets its own size back when the client stops watching. As the
  desktop has one size, one client watches it at a time.
''')
@Subject(OilLamp)
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Watching_The_Agents_Desktop_Over_AG_UI_Spec extends Specification {

    static final int RED = 0xff0000, BLUE = 0x0000ff

    @TempDir Path tmp
    ScenarioHost host
    Lamp lamp
    final SimulatedDesktop desktop = new SimulatedDesktop(1920, 1080, RED)

    def cleanup() {
        lamp?.close()
    }

    def 'When the agent runs `lamp show`, a client that watches desktops gets an `oillamp.desktop` activity in the run\'s stream, and the agent is told to use `lamp show` (#client)'() {
        reportInfo '''
            A client that can show the agent's desktop says so with `watchesDesktop: true` in
            `forwardedProps.oillamp`. The agent is then told, in the context of the run, that
            `lamp show` shows the person its desktop. When the agent runs `lamp show "the chart"`
            during the run, the run's stream has an `ACTIVITY_SNAPSHOT` event with the
            `activityType` `oillamp.desktop`, and the content `{what: "the chart", url: ".../desktop"}`,
            whose address begins as the client's request did, as the addresses of files do.

            A client that does not say `watchesDesktop` gets no such event, which it would not know,
            and the agent is not told about `lamp show`.
        '''
        given: 'a lamp that serves AG-UI, whose agent runs `lamp show "the chart"` and answers "Look."'
            var contexts = new LinkedBlockingQueue<String>()
            var phone = aLampServingAgUi { String prompt, agent ->
                contexts << agent.context()*.value().join(' ')
                agentRunsLampShow('the chart')
                'Look.'
            }

        when: 'the phone sends "Show me the chart" with the `forwardedProps` #forwardedProps'
            var answer = phone.run([threadId: 'thread-1', runId: 'run-1', forwardedProps: forwardedProps,
                                    messages: [[id: 'user-1', role: 'user', content: 'Show me the chart']]])

        then: 'the run\'s stream has an `oillamp.desktop` activity with "the chart" and the address of `/desktop` only for a client that watches desktops'
            answer.status == 200
            answer.all('ACTIVITY_SNAPSHOT').collect { [it.activityType, it.content] } == (watches ? [['oillamp.desktop', [what: 'the chart', url: "http://127.0.0.1:${phone.port}/desktop".toString()]]] : [])
            answer.text() == 'Look.'

        and: 'the agent was told about `lamp show` only by a client that watches desktops'
            contexts.poll(5, TimeUnit.SECONDS).contains('run `lamp show') == watches

        where:
            forwardedProps                                        | watches || client
            [oillamp: [watchesDesktop: true, acceptsFiles: true]] | true    || 'a client that watches desktops'
            [oillamp: [acceptsFiles: true]]                       | false   || 'a client that does not'
    }

    def 'The list of threads says that the desktop can be watched, so a client can offer it before the agent shows it'() {
        reportInfo '''
            The person may want to look at the agent's desktop at any time, as in Genies, not only
            when the agent runs `lamp show`. `can` in the answer to `GET /threads` names `desktop`,
            beside what a client can do with threads, so that a chat app offers the desktop only for
            a server that has one.
        '''
        given: 'a lamp that serves AG-UI, whose agent has not shown its desktop'
            var phone = aLampServingAgUi { String prompt, agent -> 'Hello.' }

        expect: 'its list of threads names `desktop` in `can`'
            phone.threadList().can.contains('desktop')
    }

    def 'A client watches the desktop at the size of its panel with `GET /desktop`, and the desktop gets its own size back when the client stops'() {
        reportInfo '''
            The phone shows the desktop in a panel of 800 by 600 pixels, and asks for it with
            `GET /desktop?width=800&height=600`. The server asks the desktop to take that size, and
            streams it as JPEG pictures, each a part of `multipart/x-mixed-replace`. When the
            desktop changes, the next picture shows the change.

            When the phone closes the connection, the server asks the desktop to take its own size
            again, 1920 by 1080, as `[display]` in `oillamp.toml` has it by default.
        '''
        given: 'a lamp that serves AG-UI, whose desktop is 1920 by 1080 pixels and red'
            var phone = aLampServingAgUi { String prompt, agent -> 'Hello.' }

        when: 'the phone watches the desktop at 800 by 600'
            var watch = phone.watchDesktop(800, 600)

        then: 'the server answers with a stream of JPEG pictures, and the desktop was asked to take 800 by 600'
            watch.status == 200
            watch.headers['content-type'].first().startsWith('multipart/x-mixed-replace')
            desktop.sizesAsked() == ['800x600']

        and: 'a picture of 800 by 600 pixels shows the red desktop'
            var first = watch.nextPicture()
            [first.width, first.height] == [800, 600]
            AgUiClient.sameColour(AgUiClient.colourAtTheMiddleOf(first), RED)

        when: 'the desktop turns blue'
            desktop.paint(BLUE)

        then: 'a later picture shows it blue'
            AgUiClient.sameColour(AgUiClient.colourAtTheMiddleOf(watch.nextPictureOtherThan(RED)), BLUE)

        when: 'the phone closes the connection'
            watch.close()

        then: 'the desktop was asked to take its own size again'
            eventually { desktop.sizesAsked() == ['800x600', '1920x1080'] }
    }

    def 'One client watches the desktop at a time: another one is refused with `409` and `desktop-taken` until the first one stops'() {
        reportInfo '''
            The desktop takes the size of the panel the watching client shows it in, and it has one
            size at a time. So one client watches it at a time. While the phone watches, the
            laptop's `GET /desktop` is refused with `409`, the header `Oillamp-Refusal:
            desktop-taken`, and a line that says why, which the laptop shows the person. Once the
            phone has closed its connection, the laptop's next `GET /desktop` is served.
        '''
        given: 'a lamp that serves AG-UI, and the phone watching its desktop'
            var phone = aLampServingAgUi { String prompt, agent -> 'Hello.' }
            var laptop = new AgUiClient(phone.port, phone.token)
            var watching = phone.watchDesktop(800, 600)
            watching.nextPicture()

        when: 'the laptop asks to watch the desktop too'
            var refused = laptop.watchDesktop(1280, 720)

        then: 'it is refused with `409` and `desktop-taken`, and the desktop keeps the phone\'s size'
            refused.status == 409
            refused.headers['oillamp-refusal'] == ['desktop-taken']
            refused.text.contains('watches the desktop')
            desktop.size() == '800x600'

        when: 'the phone closes its connection, and the laptop asks again'
            watching.close()
            var served = eventually { laptop.watchDesktop(1280, 720).with { it.status == 200 ? it : null } }

        then: 'the laptop is served, at its own panel\'s size'
            served.nextPicture().width == 1280
            desktop.size() == '1280x720'

        cleanup:
            served?.close()
    }

    def 'A client that watches the desktop again under the same `watcher` replaces its own stream, at the new size, without waiting'() {
        reportInfo '''
            When the panel of the phone's chat app changes its size, such as when the phone is
            turned, the app asks for the desktop again at the new size. The server learns that the
            phone's first connection is gone only when a write to it fails, seconds later. So a
            client names itself with the parameter `watcher`, an id of its own choosing. A
            `GET /desktop` with the `watcher` that watches now ends that stream, and is served at
            once. The desktop goes from the old size to the new one, without its own size in between.
            A client with another `watcher`, or with none, is still refused.
        '''
        given: 'a lamp that serves AG-UI, and the phone watching its desktop at 800 by 600 as `watcher=phone-1`'
            var phone = aLampServingAgUi { String prompt, agent -> 'Hello.' }
            var upright = phone.watchDesktop(800, 600, 'phone-1')
            upright.nextPicture()

        when: 'the phone asks again as `phone-1`, at 600 by 800'
            var turned = phone.watchDesktop(600, 800, 'phone-1')

        then: 'it is served at once, at 600 by 800, and the desktop went straight from 800 by 600 to 600 by 800'
            turned.status == 200
            [turned.nextPicture().width, desktop.size()] == [600, '600x800']
            desktop.sizesAsked() == ['800x600', '600x800']

        when: 'the laptop asks as `laptop-1`'
            var laptop = phone.watchDesktop(1280, 720, 'laptop-1')

        then: 'it is refused with `desktop-taken`'
            laptop.status == 409
            laptop.headers['oillamp-refusal'] == ['desktop-taken']

        cleanup:
            turned?.close()
            upright?.close()
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** Starts a lamp whose desktop is [#desktop], that serves AG-UI on a free port, and whose agent answers with `agentAtWork`. */
    private AgUiClient aLampServingAgUi(Closure<String> agentAtWork) {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen').desktop(desktop).agentAtWork(agentAtWork) }
        var port = new ServerSocket(0).withCloseable { it.localPort }
        host.givenConfig(host.lampPath(), """
            schema_version = 1

            [agui]
            serve = "local"
            port = ${port}
            tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
        """.stripIndent())
        assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
        lamp = host.client.at(CliCommand.At.of(host.lampPath()))
        assert lamp.awaitRunning(Duration.ofSeconds(30))
        new AgUiClient(port, 'first-client-token')
    }

    /** What the real `lamp show "<what>"` sends the session, through the sandbox's desktop socket. */
    private void agentRunsLampShow(String what) {
        var socket = host.runtime.resolve('oillamp/k3v7x2ab/sockets/host/desktop.sock')
        SocketChannel.open(UnixDomainSocketAddress.of(socket)).withCloseable { channel ->
            channel.write(ByteBuffer.wrap((JsonOutput.toJson([op: 'show', what: what]) + '\n').getBytes(StandardCharsets.UTF_8)))
            channel.shutdownOutput()
            var buffer = ByteBuffer.allocate(8192)
            while (channel.read(buffer) >= 0) buffer.clear()
        }
    }

    /** What `condition` gives once it is true, within ten seconds. */
    private static <T> T eventually(Closure<T> condition) {
        var deadline = System.currentTimeMillis() + 10_000
        while (true) {
            var result = condition()
            if (result) return result
            assert System.currentTimeMillis() < deadline : 'it did not come to pass within ten seconds'
            Thread.sleep(50)
        }
    }
}
