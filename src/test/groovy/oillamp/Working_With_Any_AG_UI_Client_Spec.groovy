package oillamp

import dev.cli.CliCommand
import dev.cli.LampEvent
import dev.cli.LampId
import dev.cli.LampRunOutcome
import dev.lamp.Lamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Working with any AG-UI client')
@Narrative('''
Many programs speak AG-UI: chat apps built with its official TypeScript client, apps for phones, and
scripts. A lamp's AG-UI server has to work with each of them, also with one that was written for a
newer version of AG-UI, or that sends something this agent cannot use.

In AG-UI, a chat is a *thread*, and a *run* is the agent's work on one message. A client sends each
run as `POST` with a JSON `RunAgentInput`, whose `messages` are the thread's whole history as the
client keeps it. The agent keeps the thread as one of its conversations. The two can differ, because
a client also keeps messages that never reached the agent.

The scenarios run the lamp on a simulated machine, with a stand-in for the agent, and talk to the
server over real HTTP on this machine, with the token `first-client-token`.
''')
@Subject(Lamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Working_With_Any_AG_UI_Client_Spec extends Specification {

    @TempDir Path tmp

    def 'The server names AG-UI version 1.0 in `RUN_STARTED`, whether the client says #says'() {
        reportInfo '''
            A client and a server may speak different versions of AG-UI. Each says its own: the
            client in the run's `protocolVersion`, and the server in the `protocolVersion` of
            `RUN_STARTED`. A client from before AG-UI 1.0 does not send the field.

            Within version 1, a newer client only adds things an older server can ignore. So the
            server serves the run of a client that speaks 1.7, and still answers with its own
            version, 1.0, so that the client knows what it can expect.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent answers "Hello."'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Hello.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        when: 'the client sends a run that says #says'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Say hello']]] + version)

        then: 'the server answers the run, and `RUN_STARTED` has the `protocolVersion` 1.0'
            answer.status == 200
            answer.first('RUN_STARTED').protocolVersion == '1.0'
            answer.text() == 'Hello.'

        cleanup:
            lamp?.close()

        where:
            says           | version
            'version 1.0'  | [protocolVersion: '1.0']
            'version 1.7'  | [protocolVersion: '1.7']
            'no version'   | [:]
    }

    def 'A message with the address of an image reaches the agent with a note that the image was left out'() {
        reportInfo '''
            An AG-UI message can have several parts, such as a text and an image. An image's `source`
            holds either its content or a `url`. This server never fetches a `url`: it could reach
            addresses in the user's own network that the client cannot. AG-UI requires that a part
            the agent cannot use does not fail the run.

            The agent must not answer as if there had been no image, either. So the server puts a
            note in the message that says that an image was left out. The note also gives the agent
            something to answer when the person sent nothing but an image.
        '''
        given: 'a lamp that serves AG-UI on this machine, and the messages its agent receives'
            var host = new ScenarioHost(tmp)
            var prompts = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> prompts << prompt; 'I cannot see images.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')
            var image = [type: 'image', source: [type: 'url', value: 'http://127.0.0.1:1/bird.png', mimeType: 'image/png']]

        when: 'the client sends the text "What bird is this?" with the `url` of an image'
            var withText = client.run([threadId: 'thread-1', runId: 'run-1', messages: [
                    [id: 'user-1', role: 'user', content: [[type: 'text', text: 'What bird is this?'], image]]]])

        then: 'the agent receives the text and a note about the image, and its answer reaches the client'
            withText.status == 200
            withText.text() == 'I cannot see images.'
            var received = prompts.poll(5, TimeUnit.SECONDS)
            received.contains('What bird is this?')
            received.contains('image')

        when: 'the client sends only the `url` of an image, in a new thread'
            var withoutText = client.run([threadId: 'thread-2', runId: 'run-2', messages: [[id: 'user-2', role: 'user', content: [image]]]])

        then: 'the agent receives the note alone'
            withoutText.status == 200
            prompts.poll(5, TimeUnit.SECONDS).contains('image')

        cleanup:
            lamp?.close()
    }

    def 'A message whose role the server does not know is left out, and the run goes on'() {
        reportInfo '''
            A later version of AG-UI can add kinds of messages. Let's consider a client that keeps a
            message with the role `narrator` in its history, which AG-UI 1.0 does not have. AG-UI
            requires a server to drop an element of a list that it does not recognise, and to keep
            the rest. The agent receives the person's message, and the new thread begins without the
            narrator's.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes what was said before each message'
            var host = new ScenarioHost(tmp)
            var before = new LinkedBlockingQueue<List<String>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                before << agent.priorMessages()*.text()
                'The answer to: ' + prompt
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        when: 'the client sends "Go on" after a message with the role `narrator`'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', messages: [
                    [id: 'narrator-1', role: 'narrator', content: 'It was a dark night.'],
                    [id: 'user-1', role: 'user', content: 'Go on']]])

        then: 'the agent answers "Go on", with nothing said before it'
            answer.status == 200
            answer.text() == 'The answer to: Go on'
            before.poll(5, TimeUnit.SECONDS) == []

        cleanup:
            lamp?.close()
    }

    def 'A tool and a context entry with an empty description reach the agent'() {
        reportInfo '''
            A client can offer the agent tools, and tell it facts in the run's `context`. Both have
            a `description`, which AG-UI allows to be empty. A developer who adds a tool in a hurry
            leaves it empty, and the chat still has to work: the tool's name and the fact's value
            are worth something without it.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes the tools and the context it is given'
            var host = new ScenarioHost(tmp)
            var tools = new LinkedBlockingQueue<List<String>>()
            var facts = new LinkedBlockingQueue<List<String>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                tools << agent.clientTools()*.name()
                facts << agent.context()*.value()
                'Hello.'
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        when: 'the client sends a run with the tool `ring_bell` and the context value "It is Sunday", both without a description'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1',
                                     tools: [[name: 'ring_bell', description: '', parameters: [type: 'object', properties: [:]]]],
                                     context: [[description: '', value: 'It is Sunday']],
                                     messages: [[id: 'user-1', role: 'user', content: 'Say hello']]])

        then: 'the agent is given both'
            answer.status == 200
            tools.poll(5, TimeUnit.SECONDS) == ['ring_bell']
            facts.poll(5, TimeUnit.SECONDS).contains('It is Sunday')

        cleanup:
            lamp?.close()
    }

    def 'A client\'s `system` and `developer` messages reach the agent as context for the run, not as messages of the conversation'() {
        reportInfo '''
            Some AG-UI clients keep their standing instructions for the agent in the thread, as
            messages with the role `system` or `developer`, such as "Answer in French". The person
            did not write them, so the server does not add them to the agent's conversation. It
            gives the agent their text as context with the run, as it does the run's `context`
            entries.

            Such a message can only be text. An image in it reaches the agent as a note that a part
            of the type `image` was left out, so that the agent knows that something is missing.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes the context it is given and answers "Bonjour."'
            var host = new ScenarioHost(tmp)
            var facts = new LinkedBlockingQueue<List<String>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                facts << agent.context()*.value()
                'Bonjour.'
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')
            var image = [type: 'image', source: [type: 'data', value: 'iVBORw0KGgo=', mimeType: 'image/png']]

        when: 'the client sends "Hello" after a `system` message "Answer in French" and a `developer` message with the text "Be brief" and an image'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', messages: [
                    [id: 'system-1', role: 'system', content: 'Answer in French'],
                    [id: 'developer-1', role: 'developer', content: [[type: 'text', text: 'Be brief'], image]],
                    [id: 'user-1', role: 'user', content: 'Hello']]])

        then: 'the agent is given "Answer in French" as context, and "Be brief" with a note about the image'
            answer.status == 200
            var given = facts.poll(5, TimeUnit.SECONDS)
            given.contains('Answer in French')
            var developer = given.find { it.contains('Be brief') }
            developer.contains('image')
            !developer.contains('iVBORw0KGgo=')

        and: 'the thread\'s conversation keeps only the person\'s message and the agent\'s answer'
            lamp.conversationWithKey(new LampId.ConversationKey('thread-1')).orElseThrow()
                    .transcript().messages()*.text() == ['Hello', 'Bonjour.']

        cleanup:
            lamp?.close()
    }

    def 'The agent is told that a message comes from an AG-UI client, whether it can send files there, and how to show its screen, when the client #says'() {
        reportInfo '''
            The program that opens a lamp can give the agent standing instructions about itself, such
            as "The user talks to you through our app, and sees your desktop". The same person can
            also write to the agent from an AG-UI client on their phone. There, such instructions are
            wrong: the person sees neither the agent's desktop nor the files in the sandbox.

            So with each message from an AG-UI client, the server tells the agent where the message
            comes from, and how the agent can give the person a file. A client that takes files says
            so with `acceptsFiles`, and the agent then has the tool `send_file`.

            `lamp show`, with which the agent asks the person to look at its desktop, does not reach
            an AG-UI client. To show the person its screen in a client that takes files, the agent
            takes a screenshot with `lamp screenshot` and sends the picture with `send_file`.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes the context it is given'
            var host = new ScenarioHost(tmp)
            var contexts = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                contexts << agent.context()*.value().join(' ')
                'Hello.'
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var phone = new AgUiClient(port, 'first-client-token')

        when: 'the phone sends "Say hello" with the `forwardedProps` #forwardedProps'
            var answer = phone.run([threadId: 'thread-1', runId: 'run-1', forwardedProps: forwardedProps,
                                    messages: [[id: 'user-1', role: 'user', content: 'Say hello']]])

        then: 'the context names AG-UI, says whether the agent can send files, and whether it can show its screen with `lamp screenshot`'
            answer.status == 200
            var context = contexts.poll(5, TimeUnit.SECONDS)
            context.contains('AG-UI')
            context.contains(aboutFiles)
            context.contains('`lamp screenshot`') == showsScreenshots

        cleanup:
            lamp?.close()

        where:
            forwardedProps                  | aboutFiles                         | showsScreenshots || says
            [oillamp: [acceptsFiles: true]] | 'use your tool `send_file`'        | true             || 'accepts files'
            [:]                             | 'That app takes no files from you' | false            || 'says nothing about files'
    }

    def 'A message refused while the agent worked reaches the agent with the client\'s next message'() {
        reportInfo '''
            The agent works on one message of a thread at a time, and the server refuses another run
            in that thread with `409` meanwhile. AG-UI's official client keeps the refused message
            in its history all the same, and shows it to the person. So the next run's history has a
            message that the agent never received.

            Let's consider a laptop whose person asks for a cake recipe, and a phone that sends
            "Without nuts" while the agent works. The phone's run is refused. When the agent is
            done, the phone sends "And for six people". The person believes that the agent knows
            about the nuts, so the server gives the agent both messages together.

            The phone keeps sending "Without nuts" as a message of its own in every later run. The
            server finds the thread's newest messages in that history, and goes on after them.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent holds its first answer until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var prompts = new LinkedBlockingQueue<String>()
            var mayFinish = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                prompts << prompt
                mayFinish.await(30, TimeUnit.SECONDS)
                'Noted.'
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var laptop = new AgUiClient(port, 'first-client-token')
            var phone = new AgUiClient(port, 'first-client-token')
            var cake = [id: 'user-1', role: 'user', content: 'Find a cake recipe']
            var nuts = [id: 'user-2', role: 'user', content: 'Without nuts']
            var people = [id: 'user-3', role: 'user', content: 'And for six people']

        and: 'the laptop\'s run "Find a cake recipe", which the agent works on'
            var onLaptop = CompletableFuture.supplyAsync {
                laptop.run([threadId: 'thread-1', runId: 'run-1', messages: [cake]])
            }
            assert prompts.poll(10, TimeUnit.SECONDS) == 'Find a cake recipe'

        and: 'the phone\'s run "Without nuts", which the server refused'
            assert phone.run([threadId: 'thread-1', runId: 'run-2', forwardedProps: [oillamp: [refuseBusy: true]],
                    messages: [cake, nuts]]).status == 409

        when: 'the agent is done, and the phone sends "And for six people" after the answer and the refused message'
            mayFinish.countDown()
            var recipe = onLaptop.get(20, TimeUnit.SECONDS)
            var recipeMessage = [id: recipe.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: 'Noted.']
            var accepted = phone.run([threadId: 'thread-1', runId: 'run-3', messages: [cake, recipeMessage, nuts, people]])

        then: 'the agent receives both messages at once, the older one first'
            accepted.status == 200
            var received = prompts.poll(5, TimeUnit.SECONDS)
            received.contains('Without nuts')
            received.indexOf('Without nuts') < received.indexOf('And for six people')

        when: 'the phone sends "Thank you", with "Without nuts" still in its history'
            var acceptedMessage = [id: accepted.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: 'Noted.']
            var thanks = phone.run([threadId: 'thread-1', runId: 'run-4', messages: [cake, recipeMessage, nuts, people, acceptedMessage,
                                    [id: 'user-4', role: 'user', content: 'Thank you']]])

        then: 'the agent receives only "Thank you"'
            thanks.status == 200
            prompts.poll(5, TimeUnit.SECONDS) == 'Thank you'

        cleanup:
            mayFinish?.countDown()
            lamp?.close()
    }

    def 'A client whose connection dropped sends the same message again, and the agent answers it'() {
        reportInfo '''
            AG-UI cannot resume a broken stream. A client that lost its connection sends a new run
            instead, with a new `runId` and the history it has. Its newest message is the one it
            already sent, with the same id.

            The agent's conversation has that message too, from the run that the lost connection
            stopped. The server must not refuse the message as a duplicate: the agent answers it
            again, and the thread goes on from that answer.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent never finishes its first run, and answers every later one'
            var host = new ScenarioHost(tmp)
            var firstStarted = new CountDownLatch(1)
            var before = new LinkedBlockingQueue<List<String>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (firstStarted.count > 0) {
                    firstStarted.countDown()
                    Thread.sleep(60_000)
                }
                before << agent.priorMessages()*.text()
                'The answer to: ' + prompt
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()

        and: 'a listener that collects the end of every run'
            var ends = new LinkedBlockingQueue<LampEvent.RunFinished>()
            var lamp = host.client.onEvent { LampEvent event -> if (event instanceof LampEvent.RunFinished) ends << event }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')
            var question = [id: 'user-1', role: 'user', content: 'What is 2+2?']

        and: 'a run with "What is 2+2?", which ended `CANCELLED` because its connection closed'
            client.send([threadId: 'thread-1', runId: 'run-1', messages: [question]],
                    ['Authorization': 'Bearer first-client-token']) { Map event -> !firstStarted.await(10, TimeUnit.SECONDS) }
            assert ends.poll(30, TimeUnit.SECONDS).outcome() == LampRunOutcome.CANCELLED

        when: 'the client sends the same message, `user-1`, in the new run `run-2`'
            var answer = client.run([threadId: 'thread-1', runId: 'run-2', messages: [question]])

        then: 'the agent answers it, as the first message of the thread'
            answer.status == 200
            answer.text() == 'The answer to: What is 2+2?'
            before.poll(5, TimeUnit.SECONDS) == []

        when: 'the client goes on with "And 3+3?", after `user-1` and the answer'
            var next = client.run([threadId: 'thread-1', runId: 'run-3', messages: [question,
                    [id: answer.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: answer.text()],
                    [id: 'user-2', role: 'user', content: 'And 3+3?']]])

        then: 'the agent received the question once, and its answer, as what was said before'
            next.status == 200
            before.poll(5, TimeUnit.SECONDS) == ['What is 2+2?', 'The answer to: What is 2+2?']

        cleanup:
            lamp?.close()
    }

    def 'A client whose connection dropped before the answer sends a new message, and the agent knows both'() {
        reportInfo '''
            A phone's system ends a chat app whenever the person leaves it, also while the agent
            answers. Unless the app asked for `keepRunning`, the lamp then stops the agent's run. The
            app keeps the person's message, but has no answer to it.

            Let's consider a person who asks for a cake recipe, closes the app before the agent
            answers, opens it again, and writes "For six people". The history of this run has two
            user messages in a row, and the agent's conversation has the first one already. The
            server must accept the run: otherwise it would refuse every later message as well, as the
            app sends the same history each time, and the person could never use the thread again.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent never finishes its first run, and answers every later one'
            var host = new ScenarioHost(tmp)
            var firstStarted = new CountDownLatch(1)
            var received = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (firstStarted.count > 0) {
                    firstStarted.countDown()
                    Thread.sleep(60_000)
                }
                received << (agent.priorMessages()*.text() + prompt).findAll().join(' | ')
                'Noted.'
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()

        and: 'a listener that collects the end of every run'
            var ends = new LinkedBlockingQueue<LampEvent.RunFinished>()
            var lamp = host.client.onEvent { LampEvent event -> if (event instanceof LampEvent.RunFinished) ends << event }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var phone = new AgUiClient(port, 'first-client-token')
            var cake = [id: 'user-1', role: 'user', content: 'Find a cake recipe']
            var people = [id: 'user-2', role: 'user', content: 'For six people']

        and: 'the phone\'s run "Find a cake recipe", which ended `CANCELLED` because its connection closed'
            phone.send([threadId: 'thread-1', runId: 'run-1', messages: [cake]],
                    ['Authorization': 'Bearer first-client-token']) { Map event -> !firstStarted.await(10, TimeUnit.SECONDS) }
            assert ends.poll(30, TimeUnit.SECONDS).outcome() == LampRunOutcome.CANCELLED

        when: 'the phone sends "For six people" right after "Find a cake recipe" in its history'
            var answer = phone.run([threadId: 'thread-1', runId: 'run-2', messages: [cake, people]])

        then: 'the agent answers, and received each of the two messages once, the older one first'
            answer.status == 200
            answer.text() == 'Noted.'
            received.poll(5, TimeUnit.SECONDS) == 'Find a cake recipe | For six people'

        when: 'the phone sends "Thank you", with the two user messages in a row still in its history'
            var thanks = phone.run([threadId: 'thread-1', runId: 'run-3', messages: [cake, people,
                    [id: answer.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: 'Noted.'],
                    [id: 'user-3', role: 'user', content: 'Thank you']]])

        then: 'the agent receives it after all that was said before'
            thanks.status == 200
            received.poll(5, TimeUnit.SECONDS) == 'Find a cake recipe | For six people | Noted. | Thank you'

        cleanup:
            lamp?.close()
    }

    def 'A client sends a tool\'s result and a new message in one run, and the agent receives both'() {
        reportInfo '''
            A client can carry out tools for the agent. When the agent calls one, the client's run
            ends, and the agent waits until the client's next run has the result.

            Some tools only show something, such as `show_map`. A client can then keep the result to
            itself until the person writes again, because there is nothing new to tell them. Its next
            run has the result, followed by the person's message. The server gives the waiting agent
            the result first, so that it can finish what it was doing, and then the message. The
            client receives what the agent says to both in one stream.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent shows a map of Rome'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (prompt == 'Where is Rome?') return 'Map: ' + agent.callClientTool('show_map', '{"city":"Rome"}').text() + '.'
                'The answer to: ' + prompt
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')
            var showMap = [name: 'show_map', description: 'Shows the person a map.', parameters: [type: 'object', properties: [city: [type: 'string']]]]
            var question = [id: 'user-1', role: 'user', content: 'Where is Rome?']

        and: 'a run that ended with the call of `show_map` pending'
            var first = client.run([threadId: 'thread-1', runId: 'run-1', tools: [showMap], messages: [question]])
            var call = first.first('TOOL_CALL_START')
            assert first.first('RUN_FINISHED').outcome.pendingToolCallIds == [call.toolCallId]

        when: 'the client sends the result "shown", and after it "How far is it?", in one run'
            var second = client.run([threadId: 'thread-1', runId: 'run-2', tools: [showMap], messages: [question,
                    [id: call.parentMessageId, role: 'assistant', content: '',
                     toolCalls: [[id: call.toolCallId, type: 'function', function: [name: 'show_map', arguments: '{"city":"Rome"}']]]],
                    [id: 'tool-1', role: 'tool', toolCallId: call.toolCallId, content: 'shown'],
                    [id: 'user-2', role: 'user', content: 'How far is it?']]])

        then: 'one stream has what the agent says to the result, and then its answer to the message'
            second.status == 200
            second.text() == 'Map: shown.The answer to: How far is it?'
            second.all('RUN_STARTED')*.runId == ['run-2']
            second.events.last() == [type: 'RUN_FINISHED', threadId: 'thread-1', runId: 'run-2']

        cleanup:
            lamp?.close()
    }

    def 'A run that takes longer than `schedule.max_run_minutes` ends as cancelled'() {
        reportInfo '''
            oillamp stops a run that takes longer than `schedule.max_run_minutes`, because an agent
            can wait forever for something that never comes. The run did not fail, and it did not
            finish. AG-UI has the outcome `cancelled` for a run that was stopped, and names a limit
            that the server enforces as one of the reasons. So the client receives `RUN_FINISHED`
            with that outcome, and no `RUN_ERROR`.
        '''
        given: 'a lamp that serves AG-UI on this machine, with runs of at most one minute, on a clock that runs ten minutes a second'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> Thread.sleep(60_000); 'never reached' } }
            host.machine { it.clockRunsFaster(600) }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [schedule]
                max_run_minutes = 1

                [timeouts]
                container_ready_seconds  = 3600
                terminal_connect_seconds = 3600

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        when: 'the client sends "Wait for the post", which the agent never finishes'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Wait for the post']]])

        then: 'the run ends with the outcome `cancelled`'
            answer.events.last() == [type: 'RUN_FINISHED', threadId: 'thread-1', runId: 'run-1', outcome: [type: 'cancelled']]
            !answer.types().contains('RUN_ERROR')

        cleanup:
            lamp?.close()
    }
}
