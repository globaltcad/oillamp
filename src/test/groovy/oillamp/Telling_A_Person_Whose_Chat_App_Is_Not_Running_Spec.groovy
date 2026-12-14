package oillamp

import com.sun.net.httpserver.HttpServer
import dev.cli.CliCommand
import dev.lamp.Lamp
import groovy.json.JsonOutput
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import spock.util.environment.RestoreSystemProperties

import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Telling a person whose chat app is not running')
@Narrative('''
A person talks to the agent of a lamp through a chat app, which is a client of the lamp's AG-UI
server. In AG-UI, the app learns of an answer only over the connection of its own request, or when it
opens the thread again. AG-UI has no way for a server to reach an app that is not connected.

The agent may work for minutes or hours, and the app is often not running by then: a phone freezes or
ends apps that are not in front, a browser tab is closed, a laptop sleeps. Then nothing on the person's
side can notice the answer. The only program that is running and knows of it is the AG-UI server.

Phones have *push services* for this: a service on the internet that a phone stays connected to, and
that shows a notification on the phone when someone posts one there. Each push service has a format
and keys of its own. The app knows its push service, and the AG-UI server need not: with its message,
the app sends the address of the push service and the JSON to post there, in
`forwardedProps.oillamp.notify`. The server posts that JSON once the agent has answered.

The scenarios run the lamp on a simulated machine, with a stand-in for the agent, and talk to the
AG-UI server over real HTTP on this machine, with the token `first-client-token`.
''')
@Subject(Lamp)
@RestoreSystemProperties
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Telling_A_Person_Whose_Chat_App_Is_Not_Running_Spec extends Specification {

    @TempDir Path tmp

    def 'Once the agent has answered, the AG-UI server posts the JSON from `notify.body` to `notify.url`'() {
        reportInfo '''
            Let's consider a person who asks the agent from their phone to water the garden, and
            puts the phone away. The chat app sends `notify` along with the message. Its `url` is the
            address of the push service, and its `body` is what this push service expects: here the key
            of the phone in `to`, and the notification to show. The app also sends `keepRunning`, so
            that the agent goes on when the app is no longer connected.

            The server posts nothing while the agent works. Once the agent has answered, the server
            posts `body` as the app wrote it, and adds nothing, not even what the agent said: the
            push service could read that.

            The server only posts to the public internet. For trials, the system property
            `oillamp.agui.trial_notify_url` names one more address that it may post to. Here that is
            the address of a stand-in for the push service on this machine.
        '''
        given: 'a push service on this machine that keeps what is posted to it, at an address allowed for trials'
            var posted = new LinkedBlockingQueue<Map>()
            var pushService = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
            pushService.createContext('/notify') { exchange ->
                posted << [type: exchange.requestHeaders.getFirst('Content-Type'), text: exchange.requestBody.text]
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            }
            pushService.start()
            var pushAddress = "http://127.0.0.1:${pushService.address.port}/notify" as String
            System.setProperty('oillamp.agui.trial_notify_url', pushAddress)

        and: 'a lamp that serves AG-UI on this machine, whose agent answers when the scenario lets it'
            var host = new ScenarioHost(tmp)
            var agentStarted = new CountDownLatch(1)
            var gardenIsWatered = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                agentStarted.countDown()
                gardenIsWatered.await(30, TimeUnit.SECONDS)
                'The tomatoes got two litres.'
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), '''
                schema_version = 1

                [agui]
                serve = "local"
                port = PORT
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            '''.stripIndent().replace('PORT', port as String))
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var phone = new AgUiClient(port, 'first-client-token')

        when: 'the app sends "Water the garden" with `notify`, and closes the connection once the agent has started'
            var body = [to: 'key-of-the-phone', notification: [title: 'Juniper', text: 'New message', sound: true]]
            phone.send([threadId: 'thread-1', runId: 'run-1',
                        forwardedProps: [oillamp: [keepRunning: true, notify: [url: pushAddress, body: body]]],
                        messages: [[id: 'user-1', role: 'user', content: 'Water the garden']]],
                    ['Authorization': 'Bearer first-client-token']) { Map event -> !agentStarted.await(10, TimeUnit.SECONDS) }

        then: 'nothing is posted to the push service while the agent works'
            agentStarted.count == 0
            posted.poll(1, TimeUnit.SECONDS) == null

        when: 'the agent answers'
            gardenIsWatered.countDown()
            var notice = posted.poll(30, TimeUnit.SECONDS)

        then: 'the server posts the JSON that the app wrote'
            notice == [type: 'application/json', text: JsonOutput.toJson(body)]

        and: 'it posts it only once'
            posted.poll(1, TimeUnit.SECONDS) == null

        cleanup:
            gardenIsWatered?.countDown()
            lamp?.close()
            pushService?.stop(0)
    }

    def 'The AG-UI server posts nothing when #why'() {
        reportInfo '''
            Let's consider a person who said "Good morning" to the agent from their phone, and goes on
            in the same thread. The phone should only ring for an answer they wait for on the phone.

            When they go on from their laptop, the chat app there sends no `notify`. The one the
            phone's app sent counted for "Good morning" only, so the server posts nothing.

            When they go on from their phone and then stop the agent, they know that it stopped, so
            the server posts nothing either, although the app sent `notify`.
        '''
        given: 'a push service on this machine that keeps what is posted to it, at an address allowed for trials'
            var posted = new LinkedBlockingQueue<String>()
            var pushService = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
            pushService.createContext('/notify') { exchange ->
                posted << exchange.requestBody.text
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            }
            pushService.start()
            var pushAddress = "http://127.0.0.1:${pushService.address.port}/notify" as String
            System.setProperty('oillamp.agui.trial_notify_url', pushAddress)
            var notify = [url: pushAddress, body: [to: 'key-of-the-phone', text: 'New message']]

        and: 'a lamp that serves AG-UI on this machine, whose agent takes a second to answer'
            var host = new ScenarioHost(tmp)
            var prompts = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                prompts << prompt
                Thread.sleep(1000)
                'Hello.'
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), '''
                schema_version = 1

                [agui]
                serve = "local"
                port = PORT
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            '''.stripIndent().replace('PORT', port as String))
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        and: 'a thread in which the phone\'s app sent "Good morning" with `notify`, and the server posted it'
            var first = client.run([threadId: 'thread-1', runId: 'run-1', forwardedProps: [oillamp: [notify: notify]],
                                    messages: [[id: 'user-1', role: 'user', content: 'Good morning']]])
            assert prompts.poll(10, TimeUnit.SECONDS) != null
            assert posted.poll(10, TimeUnit.SECONDS) != null

        when: 'a chat app sends "Say hello" in the same thread, in the case that #why'
            var stopper = Thread.start {
                prompts.poll(30, TimeUnit.SECONDS)
                if (isStopped) client.stop('thread-1')
            }
            var second = client.run([threadId: 'thread-1', runId: 'run-2', forwardedProps: [oillamp: sendsNotify ? [notify: notify] : [:]],
                                     messages: [[id: 'user-1', role: 'user', content: 'Good morning'],
                                                [id: first.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: 'Hello.'],
                                                [id: 'user-2', role: 'user', content: 'Say hello']]])
            stopper.join()

        then: 'the run ends, and the server posts nothing to the push service'
            second.status == 200
            second.types().last() == 'RUN_FINISHED'
            posted.poll(2, TimeUnit.SECONDS) == null

        cleanup:
            lamp?.close()
            pushService?.stop(0)

        where:
            why                                                  | sendsNotify | isStopped
            'the message comes from a laptop, without `notify`'  | false       | false
            'the person stops the agent'                         | true        | true
    }

    def 'The AG-UI server does not connect to #address, as `notify.url` may only lead to the public internet'() {
        reportInfo '''
            The AG-UI server runs on the person's computer, outside the lamp's sandbox. It can reach
            programs on that computer and devices in the home network, such as the router, which a
            chat app on the internet cannot. If `notify.url` could name any address, a chat app could
            make the server send requests there.

            So the server posts only to `https` addresses, and only when the host's name leads to
            public internet addresses alone. Here a program on the person's computer waits for
            connections. `http://127.0.0.1` leads to that computer, and so does `https://localhost`,
            which shows that `https` alone is not enough.

            The server ignores such a `notify`, and the agent gets the message all the same.
        '''
        given: 'a program on this machine that notes every connection to its port'
            var connections = new LinkedBlockingQueue<Socket>()
            var program = new ServerSocket(0, 50, InetAddress.getByName('127.0.0.1'))
            Thread.startDaemon {
                try {
                    while (true) program.accept().withCloseable { connections << it }
                } catch (SocketException closed) {
                    // The scenario is over.
                }
            }

        and: 'a lamp that serves AG-UI on this machine, whose agent answers "Hello."'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent -> 'Hello.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), '''
                schema_version = 1

                [agui]
                serve = "local"
                port = PORT
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            '''.stripIndent().replace('PORT', port as String))
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        when: 'a chat app sends "Say hello" with a `notify.url` that leads to #address, at the port of that program'
            var notify = [url: "${address}:${program.localPort}/notify" as String, body: [text: 'New message']]
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', forwardedProps: [oillamp: [notify: notify]],
                                     messages: [[id: 'user-1', role: 'user', content: 'Say hello']]])

        then: 'the app gets the agent\'s answer'
            answer.status == 200
            answer.text() == 'Hello.'

        and: 'the server does not connect to the program'
            connections.poll(2, TimeUnit.SECONDS) == null

        cleanup:
            lamp?.close()
            program?.close()

        where:
            address << ['http://127.0.0.1', 'https://localhost']
    }
}
