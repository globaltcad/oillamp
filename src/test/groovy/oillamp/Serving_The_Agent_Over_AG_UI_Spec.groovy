package oillamp

import dev.cli.CliCommand
import dev.lamp.Lamp
import dev.cli.LampEvent
import dev.cli.LampExitStatus
import dev.cli.LampId
import dev.cli.LampMessage
import dev.cli.LampPrompt
import dev.cli.LampRunOutcome
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Serving the agent over AG-UI')
@Narrative('''
AG-UI is a protocol through which chat clients talk to an agent: a web page, an app on a phone, a
script. When `[agui]` in a lamp's `oillamp.toml` sets `serve = "local"` or `serve = "open"`, the
lamp's session runs an AG-UI server on the `port` it names, from when the session starts until it
ends.

A client sends each run as `POST` with a JSON `RunAgentInput`: the thread's id, the run's id, and
the thread's whole history as the client keeps it, the newest message last. The server answers
with the run's events as Server-Sent Events: `RUN_STARTED` first, then the agent's messages and
tool calls as they are written, and `RUN_FINISHED` or `RUN_ERROR` last. A request the server
cannot take is answered with an HTTP error status and a line of text that says why.

Each thread is one of the agent's conversations, which keeps the thread's id as its key. Every
request must carry, as `Authorization: Bearer <token>`, a token whose SHA-256 the
`tokens_as_sha256` of `[agui]` lists.

The scenarios run the lamp on a simulated machine, with a stand-in for the agent, and talk to the
server over real HTTP on this machine, with the token `first-client-token`.
''')
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Serving_The_Agent_Over_AG_UI_Spec extends Specification {

    @TempDir Path tmp

    def 'A client sends a message in a new thread, and receives the agent\'s answer as AG-UI events'() {
        reportInfo '''
            Let's consider a chat app on the same machine as a lamp whose `[agui]` section sets
            `serve = "local"`. The person starts a new chat, `thread-1`, and writes "Say hello to
            Ada". The app sends a run, `run-1`, whose messages are that one user message, with the
            app's own id for it, `user-1`.

            The server answers `200` with the run's events: `RUN_STARTED` with the thread's and the
            run's id, the agent's message from `TEXT_MESSAGE_START` to `TEXT_MESSAGE_END` with its
            text in `TEXT_MESSAGE_CONTENT` pieces, and last `RUN_FINISHED`. The agent's
            conversation for the thread, found by the key `thread-1`, keeps the person's message
            under the app's id, `user-1`, and the agent's message under the id its events carried,
            so that the app can send both back in its next run.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent answers "Hello, Ada."'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Hello, Ada.' } }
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

        when: 'the app sends the run `run-1` in the thread `thread-1`, with the user message `user-1`'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', state: [:], tools: [], context: [], forwardedProps: [:],
                                     messages: [[id: 'user-1', role: 'user', content: 'Say hello to Ada']]])

        then: 'the server streams `RUN_STARTED`, the agent\'s message, and `RUN_FINISHED`'
            answer.status == 200
            answer.headers['content-type'] == ['text/event-stream']
            answer.types().first() == 'RUN_STARTED'
            answer.types().last() == 'RUN_FINISHED'
            answer.types().indexOf('TEXT_MESSAGE_START') < answer.types().indexOf('TEXT_MESSAGE_CONTENT')
            answer.types().lastIndexOf('TEXT_MESSAGE_CONTENT') < answer.types().indexOf('TEXT_MESSAGE_END')
            answer.first('RUN_STARTED').subMap(['type', 'threadId', 'runId']) == [type: 'RUN_STARTED', threadId: 'thread-1', runId: 'run-1']
            answer.first('RUN_FINISHED') == [type: 'RUN_FINISHED', threadId: 'thread-1', runId: 'run-1']
            answer.first('TEXT_MESSAGE_START').role == 'assistant'
            answer.text() == 'Hello, Ada.'

        and: 'the conversation with the key `thread-1` keeps the message under `user-1`, and the answer under the id of its events'
            var conversation = lamp.conversationWithKey(new LampId.ConversationKey('thread-1')).orElseThrow()
            conversation.transcript().messages()*.id()*.value() == ['user-1', answer.first('TEXT_MESSAGE_START').messageId]
            conversation.transcript().messages().first().text() == 'Say hello to Ada'

        cleanup:
            lamp?.close()
    }

    def 'The server refuses a run #how, with #status, and the agent receives nothing'() {
        reportInfo '''
            Whoever can use the AG-UI server can do what the agent can do. So the server takes a
            run only with a token whose SHA-256 `tokens_as_sha256` lists, and refuses any other
            with `401` and `WWW-Authenticate: Bearer`, before the agent sees anything.

            A web page in a browser also says where it comes from, in the `Origin` header, which
            the page cannot change. A page whose origin `allowed_web_origins` does not list is
            refused with `403`, even when it carries a valid token: a page that got hold of a
            token, from anywhere on the web, still cannot use it from the person's browser.
        '''
        given: 'a lamp that serves AG-UI on this machine to the token `first-client-token`, and to web pages from https://chat.example.com'
            var host = new ScenarioHost(tmp)
            var prompts = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> prompts << prompt; 'Done.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
                allowed_web_origins = ["https://chat.example.com"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        when: 'a client sends a run #how'
            var answer = client.send([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Delete my files']]],
                    headers) { true }

        then: 'the server answers #status, says why, and the agent received no prompt'
            answer.status == status
            answer.text.contains(why)
            answer.events.isEmpty()
            prompts.isEmpty()
            status != 401 || answer.headers['www-authenticate'] == ['Bearer']

        cleanup:
            lamp?.close()

        where:
            how                                                          | headers                                                                           || status | why
            'without a token'                                            | [:]                                                                               || 401    | 'no token'
            'with a token whose SHA-256 is not listed'                   | ['Authorization': 'Bearer second-client-token']                                   || 401    | 'no token'
            'from the web page https://elsewhere.example, with the token' | ['Authorization': 'Bearer first-client-token', 'Origin': 'https://elsewhere.example'] || 403 | 'https://elsewhere.example'
    }

    def 'The server refuses a run whose body #what with `400` and the reason, and the agent receives nothing'() {
        reportInfo '''
            A client with a bug can send a run that is no `RunAgentInput` the server can read. The
            server answers such a request with `400` and a line of text that says what is wrong,
            so that whoever writes the client can find the mistake, and it streams no event: the
            agent receives nothing of the run.
        '''
        given: 'a lamp that serves AG-UI on this machine, and the prompts its agent receives'
            var host = new ScenarioHost(tmp)
            var prompts = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> prompts << prompt; 'Done.' } }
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

        when: 'the client sends, with its token, a run whose body #what'
            var answer = client.post(body)

        then: 'the server answers `400` with a reason that contains #why, and streams no event'
            answer.status == 400
            answer.text.contains(why)
            answer.events.isEmpty()

        and: 'the agent received no prompt'
            prompts.poll(1, TimeUnit.SECONDS) == null

        cleanup:
            lamp?.close()

        where:
            what                                       | body                                                                                                || why
            'is cut off in the middle of its JSON'     | '{"threadId": "thread-1", "runId": "run-1", "messages": ['                                         || 'not JSON'
            'is a JSON list'                           | '[]'                                                                                                || 'not a JSON object'
            'has an empty `runId`'                     | '{"threadId": "thread-1", "runId": "", "messages": []}'                                             || '"runId"'
            'has `messages` that are not a list'       | '{"threadId": "thread-1", "runId": "run-1", "messages": "Hello"}'                                   || '"messages" is not a list'
            'has a user message without `content`'     | '{"threadId": "thread-1", "runId": "run-1", "messages": [{"id": "user-1", "role": "user"}]}'        || 'user-1'
            'has a `threadId` with a space in it'      | '{"threadId": "thread 1", "runId": "run-1", "messages": [{"id": "user-1", "role": "user", "content": "Hi"}]}' || 'thread 1'
    }

    def 'A web page from an allowed origin passes the browser\'s preflight, and may read the run\'s events'() {
        reportInfo '''
            Let's consider a chat page at https://chat.example.com, which the person opens in a
            browser to talk to their agent. Before the page may send a run with a token to another
            origin, the browser asks the server, with an `OPTIONS` request that carries no token,
            whether the page may: the preflight. The server answers `204`, names the page's origin
            in `Access-Control-Allow-Origin`, and allows `POST` with the `Authorization` header.
            Its answer to the run itself names the origin as well, without which the browser would
            not let the page read the events.
        '''
        given: 'a lamp that serves AG-UI on this machine to web pages from https://chat.example.com'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Hello.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
                allowed_web_origins = ["https://chat.example.com"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        when: 'the browser sends the preflight for the page'
            var preflight = client.preflight('https://chat.example.com')

        then: 'the server answers `204`, and allows the page to send `POST` with the `Authorization` header'
            preflight.statusCode() == 204
            preflight.headers().firstValue('Access-Control-Allow-Origin').orElse('') == 'https://chat.example.com'
            preflight.headers().firstValue('Access-Control-Allow-Methods').orElse('').contains('POST')
            preflight.headers().firstValue('Access-Control-Allow-Headers').orElse('').contains('authorization')

        when: 'the page sends a run with the token'
            var answer = client.send([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Hi']]],
                    ['Authorization': 'Bearer first-client-token', 'Origin': 'https://chat.example.com']) { true }

        then: 'the run\'s answer names the page\'s origin, and holds the agent\'s message'
            answer.status == 200
            answer.headers['access-control-allow-origin'] == ['https://chat.example.com']
            answer.text() == 'Hello.'

        cleanup:
            lamp?.close()
    }

    def 'The server refuses a request addressed to a host name it does not serve, with `421`'() {
        reportInfo '''
            In the rare case of a web page that makes its own host name, such as
            `attacker.example`, point at the person's machine for a moment, the browser believes
            it is talking to that page's own site, and lets the page read the answers: DNS
            rebinding. What it cannot change is the name the request is addressed to, in the
            `Host` header. So a server with `serve = "local"` answers only requests addressed to
            `localhost`, `127.0.0.1` or `[::1]`, and refuses any other with `421`, before it looks
            at the token. Host names do not depend on case, so `LocalHost` is `localhost` too.
        '''
        given: 'a lamp that serves AG-UI on this machine'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Done.' } }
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

        when: 'a request with the token is addressed to `attacker.example:<port>`'
            var refused = client.statusLineAddressedTo("attacker.example:${port}")

        and: 'the same request is addressed to `localhost:<port>`, `LocalHost:<port>` and `[::1]:<port>`'
            var served = ["localhost:${port}", "LocalHost:${port}", "[::1]:${port}"].collect { client.statusLineAddressedTo(it) }

        then: 'the server refuses the first with `421`, and takes the others past that check'
            refused.startsWith('HTTP/1.1 421')
            served.every { !it.startsWith('HTTP/1.1 421') }

        cleanup:
            lamp?.close()
    }

    def 'A client goes on in a thread, and goes back to an earlier answer, and the conversation keeps both lines'() {
        reportInfo '''
            An AG-UI client sends the thread's whole history with every run. The server finds
            where in the agent's conversation that history ends, by the messages' ids, and puts the
            new message there.

            Let's consider a person who asks "What is 2+2?" in `thread-1`, and then "And 3+3?":
            the second run's history is the first message and the agent's answer, so the new
            message follows the answer, and the agent receives both as what was said before. Then
            the person goes back to the first answer, and asks "And 4+4?" instead: the third run's
            history ends at the first answer again. The new message starts a second line after
            that answer, and "And 3+3?" stays in the conversation, on the first line.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent answers each question and notes what it was told before'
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

        when: 'the person asks "What is 2+2?" in `thread-1`'
            var first = client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'What is 2+2?']]])
            var firstAnswer = [id: first.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: first.text()]

        and: 'then "And 3+3?", with the first message and the agent\'s answer as the history'
            var second = client.run([threadId: 'thread-1', runId: 'run-2', messages: [
                    [id: 'user-1', role: 'user', content: 'What is 2+2?'], firstAnswer,
                    [id: 'user-2', role: 'user', content: 'And 3+3?']]])

        then: 'the agent received the first question and its answer as what was said before'
            second.text() == 'The answer to: And 3+3?'
            before.poll(5, TimeUnit.SECONDS) == []
            before.poll(5, TimeUnit.SECONDS) == ['What is 2+2?', 'The answer to: What is 2+2?']

        when: 'the person goes back to the first answer, and asks "And 4+4?" instead'
            var third = client.run([threadId: 'thread-1', runId: 'run-3', messages: [
                    [id: 'user-1', role: 'user', content: 'What is 2+2?'], firstAnswer,
                    [id: 'user-3', role: 'user', content: 'And 4+4?']]])

        then: 'the agent received the same history as for "And 3+3?"'
            third.text() == 'The answer to: And 4+4?'
            before.poll(5, TimeUnit.SECONDS) == ['What is 2+2?', 'The answer to: What is 2+2?']

        and: 'the conversation has both questions after the first answer, and stands on the line of "And 4+4?"'
            var conversation = lamp.conversationWithKey(new LampId.ConversationKey('thread-1')).orElseThrow()
            conversation.children(new LampId.Message(firstAnswer.id))*.id()*.value() == ['user-2', 'user-3']
            conversation.transcript().messages()*.text() == ['What is 2+2?', 'The answer to: What is 2+2?', 'And 4+4?', 'The answer to: And 4+4?']

        cleanup:
            lamp?.close()
    }

    def 'A thread new to the agent, with a history the client kept, starts a conversation that begins with that history'() {
        reportInfo '''
            Let's consider a chat app that kept a chat with another agent, and now sends its next
            message to this lamp's agent, in the same thread, `thread-7`. The agent has no
            conversation for `thread-7`. The server starts one that begins with the history, the
            messages before the newest one, under the ids the app gave them, and the agent receives
            them as what was said before.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes the ids of what it was told before'
            var host = new ScenarioHost(tmp)
            var before = new CompletableFuture<List<String>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                before.complete(agent.priorMessages()*.id()*.value())
                'Paris has two million people.'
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

        when: 'the app sends "How many people live there?" in `thread-7`, after a question and an answer it kept'
            var answer = client.run([threadId: 'thread-7', runId: 'run-1', messages: [
                    [id: 'kept-1', role: 'user', content: 'What is the capital of France?'],
                    [id: 'kept-2', role: 'assistant', content: 'Paris.'],
                    [id: 'user-3', role: 'user', content: 'How many people live there?']]])

        then: 'the agent received the kept question and answer, under the app\'s ids, and answered'
            answer.text() == 'Paris has two million people.'
            before.get(5, TimeUnit.SECONDS) == ['kept-1', 'kept-2']

        and: 'the conversation for `thread-7` begins with them'
            lamp.conversationWithKey(new LampId.ConversationKey('thread-7')).orElseThrow()
                    .transcript().messages()*.id()*.value().take(3) == ['kept-1', 'kept-2', 'user-3']

        cleanup:
            lamp?.close()
    }

    def 'The server refuses a run whose history has a message the agent\'s conversation does not have, with `409`'() {
        reportInfo '''
            In the rare case that a client's history and the agent's conversation for the thread
            disagree, such as after the client edited an answer of the agent's, the server cannot
            tell where the new message belongs. It refuses the run with `409` and names the
            message it does not know, rather than guess, and the agent receives nothing.
        '''
        given: 'a lamp that serves AG-UI on this machine, with a conversation for `thread-1`'
            var host = new ScenarioHost(tmp)
            var prompts = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> prompts << prompt; 'Four.' } }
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
            assert client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'What is 2+2?']]]).status == 200
            prompts.clear()

        when: 'the client sends a run whose history has an answer `edited-1` that the agent never wrote'
            var answer = client.run([threadId: 'thread-1', runId: 'run-2', messages: [
                    [id: 'user-1', role: 'user', content: 'What is 2+2?'],
                    [id: 'edited-1', role: 'assistant', content: 'Five.'],
                    [id: 'user-2', role: 'user', content: 'Are you sure?']]])

        then: 'the server answers `409` with the reason `different-history`, names `edited-1`, and the agent received nothing'
            answer.status == 409
            answer.headers['oillamp-refusal'] == ['different-history']
            answer.text.contains('edited-1')
            prompts.isEmpty()

        cleanup:
            lamp?.close()
    }

    def 'The agent calls a tool the client provides: the run ends with the call pending, and the client\'s next run brings the result'() {
        reportInfo '''
            AG-UI lets a client offer the agent tools that the client carries out, in a run's
            `tools`: here `pick_date`, which shows the person a calendar. When the agent calls one,
            the run's events show the call, `TOOL_CALL_START`, `TOOL_CALL_ARGS` and
            `TOOL_CALL_END`, and the run ends with `RUN_FINISHED`, whose `outcome` lists the call
            in `pendingToolCallIds`. The agent waits meanwhile, within its run.

            The client shows the calendar, and sends its next run in the same thread with the
            result as a `tool` message after the agent's message that made the call. The server
            gives the waiting agent that result, and streams the rest of the agent's work as the
            new run, without a `TOOL_CALL_RESULT` of its own for the call: the client has the
            result already.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent calls `pick_date` for June and books the date it is given'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                var picked = agent.callClientTool('pick_date', '{"month":"June"}')
                'Booked for ' + picked.text() + '.'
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
            var pickDate = [name: 'pick_date', description: 'Shows the person a calendar, and returns the date they pick.',
                            parameters: [type: 'object', properties: [month: [type: 'string']], required: ['month']]]

        when: 'the client sends "Book a table in June" with the tool `pick_date`'
            var first = client.run([threadId: 'thread-1', runId: 'run-1', tools: [pickDate],
                                    messages: [[id: 'user-1', role: 'user', content: 'Book a table in June']]])
            var call = first.first('TOOL_CALL_START')

        then: 'the run shows the call of `pick_date` with the month June, and ends with the call pending'
            call.toolCallName == 'pick_date'
            first.all('TOOL_CALL_ARGS')*.delta.join() == '{"month":"June"}'
            first.first('TOOL_CALL_END').toolCallId == call.toolCallId
            first.types().last() == 'RUN_FINISHED'
            first.first('RUN_FINISHED').outcome == [type: 'success', pendingToolCallIds: [call.toolCallId]]
            !first.types().contains('TOOL_CALL_RESULT')

        when: 'the client sends its next run with the date 2026-06-14 as the call\'s result'
            var second = client.run([threadId: 'thread-1', runId: 'run-2', tools: [pickDate], messages: [
                    [id: 'user-1', role: 'user', content: 'Book a table in June'],
                    [id: call.parentMessageId, role: 'assistant', content: '',
                     toolCalls: [[id: call.toolCallId, type: 'function', function: [name: 'pick_date', arguments: '{"month":"June"}']]]],
                    [id: 'tool-1', role: 'tool', toolCallId: call.toolCallId, content: '2026-06-14']]])

        then: 'the new run streams the agent\'s booking, and no result of its own for the call'
            second.status == 200
            second.first('RUN_STARTED').runId == 'run-2'
            second.text() == 'Booked for 2026-06-14.'
            second.types().last() == 'RUN_FINISHED'
            !second.types().contains('TOOL_CALL_RESULT')

        cleanup:
            lamp?.close()
    }

    def 'The agent calls two of the client\'s tools in one message, and the client\'s next run answers both at once'() {
        reportInfo '''
            Let's consider an agent that books a table and needs both a date and a time from the
            person. It calls the client's tools `pick_date` and `pick_time` in one message. The run
            ends with both calls in `pendingToolCallIds`, and the client asks the person for both,
            then sends its next run with both results.

            The agent carries out its tool calls one after the other, so it waits for the date
            first, and for the time only once it has the date. The server gives it each result when
            it waits for that call, and streams the agent's booking as the client's next run, which
            ends with `RUN_FINISHED` and nothing pending.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent calls `pick_date` and `pick_time` in one message and books what it is given'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                var picked = agent.callClientTools([pick_date: '{"month":"June"}', pick_time: '{"meal":"dinner"}'])
                'Booked for ' + picked[0].text() + ' at ' + picked[1].text() + '.'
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
            var tools = [[name: 'pick_date', description: 'Shows the person a calendar.', parameters: [type: 'object', properties: [:]]],
                         [name: 'pick_time', description: 'Shows the person a clock.', parameters: [type: 'object', properties: [:]]]]

        when: 'the client sends "Book a table in June" with both tools'
            var first = client.run([threadId: 'thread-1', runId: 'run-1', tools: tools,
                                    messages: [[id: 'user-1', role: 'user', content: 'Book a table in June']]])
            var dateCall = first.all('TOOL_CALL_START').find { it.toolCallName == 'pick_date' }
            var timeCall = first.all('TOOL_CALL_START').find { it.toolCallName == 'pick_time' }

        then: 'the run shows both calls in one message of the agent\'s, and ends with both pending, the date first'
            dateCall.parentMessageId == timeCall.parentMessageId
            first.first('RUN_FINISHED').outcome == [type: 'success', pendingToolCallIds: [dateCall.toolCallId, timeCall.toolCallId]]

        when: 'the client\'s next run brings both results, 2026-06-14 and 19:30'
            var second = client.run([threadId: 'thread-1', runId: 'run-2', tools: tools, messages: [
                    [id: 'user-1', role: 'user', content: 'Book a table in June'],
                    [id: dateCall.parentMessageId, role: 'assistant', content: '', toolCalls: [
                            [id: dateCall.toolCallId, type: 'function', function: [name: 'pick_date', arguments: '{"month":"June"}']],
                            [id: timeCall.toolCallId, type: 'function', function: [name: 'pick_time', arguments: '{"meal":"dinner"}']]]],
                    [id: 'tool-1', role: 'tool', toolCallId: dateCall.toolCallId, content: '2026-06-14'],
                    [id: 'tool-2', role: 'tool', toolCallId: timeCall.toolCallId, content: '19:30']]])

        then: 'the agent received both, and the run streams its booking and ends with nothing pending'
            second.status == 200
            second.text() == 'Booked for 2026-06-14 at 19:30.'
            second.first('RUN_FINISHED') == [type: 'RUN_FINISHED', threadId: 'thread-1', runId: 'run-2']
            !second.types().contains('TOOL_CALL_RESULT')

        cleanup:
            lamp?.close()
    }

    def 'The shared state a client sends reaches the agent, and the agent\'s change comes back as `STATE_SNAPSHOT`'() {
        reportInfo '''
            AG-UI lets a client and the agent share a JSON document, the thread's state, such as a
            shopping list both edit. The client sends it as the run's `state`, and the agent
            starts the run with it. When the agent changes it, the run sends the whole state as it
            is now, in a `STATE_SNAPSHOT` event.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent adds "milk" to the shopping list it is given'
            var host = new ScenarioHost(tmp)
            var given = new CompletableFuture<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                given.complete(agent.sharedState().orElse(''))
                agent.replaceSharedState('{"shopping":["bread","milk"]}')
                'Added milk.'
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

        when: 'the client sends "Add milk" with the state `{"shopping":["bread"]}`'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', state: [shopping: ['bread']],
                                     messages: [[id: 'user-1', role: 'user', content: 'Add milk']]])

        then: 'the agent started with that state, and the run sent the changed state as `STATE_SNAPSHOT`'
            new groovy.json.JsonSlurper().parseText(given.get(5, TimeUnit.SECONDS)) == [shopping: ['bread']]
            answer.first('STATE_SNAPSHOT').snapshot == [shopping: ['bread', 'milk']]
            answer.text() == 'Added milk.'

        cleanup:
            lamp?.close()
    }

    def 'The model\'s reasoning reaches the client as a reasoning message before the agent\'s answer'() {
        reportInfo '''
            Some models show what they think before they answer. AG-UI carries that as a message
            of its own, with the role `reasoning`: `REASONING_START`, `REASONING_MESSAGE_START`,
            its text in `REASONING_MESSAGE_CONTENT` pieces, `REASONING_MESSAGE_END` and
            `REASONING_END`. The agent's answer follows as its own message.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent thinks "Two and two make four." before it answers'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                agent.think('Two and two make four.')
                'Four.'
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

        when: 'the client sends "What is 2+2?"'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'What is 2+2?']]])
            var types = answer.types()

        then: 'the reasoning comes as a message of its own, opened and closed, with the thought as its text'
            answer.all('REASONING_MESSAGE_CONTENT')*.delta.join() == 'Two and two make four.'
            answer.first('REASONING_MESSAGE_START').role == 'reasoning'
            types.indexOf('REASONING_START') < types.indexOf('REASONING_MESSAGE_START')
            types.indexOf('REASONING_MESSAGE_END') < types.indexOf('REASONING_END')
            types.contains('REASONING_END')

        and: 'the answer is a message of its own after the reasoning began'
            answer.text() == 'Four.'
            types.indexOf('REASONING_MESSAGE_START') < types.indexOf('TEXT_MESSAGE_START')
            answer.first('REASONING_START').messageId != answer.first('TEXT_MESSAGE_START').messageId

        cleanup:
            lamp?.close()
    }

    def 'A run that waits behind another starts at once with `RUN_STARTED`, and its events follow when its turn comes'() {
        reportInfo '''
            A lamp's agent works on one run at a time. Let's consider a chat window of the person's
            that asked the agent something first, through the `Lamp` API, while a chat app sends a
            run over AG-UI. The app's run waits behind the window's. The server sends
            `RUN_STARTED` at once all the same, so that the app knows its run was taken, and the
            stream stays quiet until the run's turn comes; then the agent's answer follows.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent holds its answer to "Write a novel" until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var novelStarted = new CountDownLatch(1)
            var releaseNovel = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                if (prompt == 'Write a novel') {
                    novelStarted.countDown()
                    releaseNovel.await(30, TimeUnit.SECONDS)
                    return 'The end.'
                }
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

        and: 'the window\'s run "Write a novel", which the agent works on'
            var novel = lamp.prompt(LampPrompt.fresh('Write a novel'), { LampEvent event -> })
            assert novelStarted.await(10, TimeUnit.SECONDS)

        when: 'the app sends "Say hello" over AG-UI, and the scenario waits for its first event'
            var firstEvent = new CompletableFuture<Map>()
            var app = CompletableFuture.supplyAsync {
                client.send([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Say hello']]],
                        ['Authorization': 'Bearer first-client-token']) { Map event -> firstEvent.complete(event); true }
            }

        then: 'the app receives `RUN_STARTED` while the agent still works on the novel'
            firstEvent.get(10, TimeUnit.SECONDS).type == 'RUN_STARTED'
            !novel.completion().toCompletableFuture().isDone()

        when: 'the agent finishes the novel'
            releaseNovel.countDown()

        then: 'the app\'s run follows, with the agent\'s answer'
            var answer = app.get(20, TimeUnit.SECONDS)
            answer.text() == 'Hello.'
            answer.types().last() == 'RUN_FINISHED'

        cleanup:
            releaseNovel?.countDown()
            lamp?.close()
    }

    def 'A client that goes away during a run stops the run, as a chat\'s stop button does'() {
        reportInfo '''
            An AG-UI client stops a run by closing its connection: that is what a chat app's stop
            button does. The server notices when it next writes to the connection, at the latest
            within a few seconds, and stops the agent's run, which ends `CANCELLED`, so that the
            agent does not go on working for no one.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent works on "Count to a million" until it is stopped'
            var host = new ScenarioHost(tmp)
            var countingStarted = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                countingStarted.countDown()
                Thread.sleep(60_000)
                'Done.'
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
            var ends = new LinkedBlockingQueue<LampEvent.RunFinished>()
            var lamp = host.client.onEvent { LampEvent event -> if (event instanceof LampEvent.RunFinished) ends << event }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        when: 'the client sends "Count to a million", and closes the connection once the agent has started'
            client.send([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Count to a million']]],
                    ['Authorization': 'Bearer first-client-token']) { Map event -> !countingStarted.await(10, TimeUnit.SECONDS) }

        then: 'the agent\'s run ends `CANCELLED`'
            ends.poll(30, TimeUnit.SECONDS).outcome() == LampRunOutcome.CANCELLED

        cleanup:
            lamp?.close()
    }

    def 'The session\'s summary names the address of the AG-UI server'() {
        reportInfo '''
            Let's consider a person who turned on `[agui]` with `serve = "local"` and port 7700,
            and starts the lamp with `oillamp at <dir>`. To set up their chat app, they need the
            server's address. The summary the session prints once it is up says it, in the line
            `agui`: `http://127.0.0.1:7700/`, for AG-UI clients on this machine, with a token. A
            lamp without `[agui]` gets no such line.
        '''
        given: 'a lamp that serves AG-UI on this machine, on a port that is free'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())

        and: 'a lamp without `[agui]`'
            host.givenConfig(host.lampPath('plain'), 'schema_version = 1\n')

        when: '`oillamp at <dir>` runs a session of each'
            var serving = host.oillamp.run('at', host.lampPath().toString())
            var plain = host.oillamp.run('at', host.lampPath('plain').toString())

        then: 'the first summary says where the server listens, and the second has no `agui` line'
            serving.succeeded()
            serving.console().contains("agui           http://127.0.0.1:${port}/ for AG-UI clients on this machine, with a token")
            plain.succeeded()
            !plain.console().contains('agui ')
    }

    def 'A run sent to a path under a reverse proxy\'s prefix is served as one sent to `/`'() {
        reportInfo '''
            A reverse proxy that serves the AG-UI server under a path of its own, such as
            `https://example.com/agent/`, often passes that path on, so that the request reaches
            the server as `POST /agent/`. The server has one endpoint, so it serves a run whatever
            its path.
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

        when: 'a client sends a run to `/agent/`'
            var response = java.net.http.HttpClient.newHttpClient().send(
                    java.net.http.HttpRequest.newBuilder(URI.create("http://127.0.0.1:${port}/agent/"))
                            .header('Authorization', 'Bearer first-client-token').header('Content-Type', 'application/json')
                            .POST(java.net.http.HttpRequest.BodyPublishers.ofString(groovy.json.JsonOutput.toJson(
                                    [threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Hi']]])))
                            .build(), java.net.http.HttpResponse.BodyHandlers.ofString())

        then: 'the server streams the run'
            response.statusCode() == 200
            response.body().contains('"type":"RUN_STARTED"')
            response.body().contains('"delta":"Hello."')

        cleanup:
            lamp?.close()
    }

    def 'A session whose AG-UI port is taken does not start, and reports `OIL-AGUI-001`'() {
        reportInfo '''
            Let's consider a lamp whose `[agui]` asks for port 7700 on a machine where another
            program already listens there. A session without its server would leave the person's
            chat apps unanswered, and they would look for the fault in the app. So the session does
            not start, and reports `OIL-AGUI-001`, which names the port and how to choose another.
        '''
        given: 'a lamp that serves AG-UI on a port where another program already listens'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var taken = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${taken.localPort}
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())

        when: '`oillamp at <dir>` starts the session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session does not start, and reports `OIL-AGUI-001` with the port'
            !outcome.succeeded()
            outcome.reported('OIL-AGUI-001')
            outcome.console().contains(taken.localPort.toString())

        cleanup:
            taken?.close()
    }

    def 'The AG-UI server stops when the session ends'() {
        reportInfo '''
            The AG-UI server belongs to the lamp's session: it starts with it, and stops with it.
            Once the session has ended, nothing listens on the port any more, and a client's
            connection is refused, rather than taken by a server that has no agent behind it.
        '''
        given: 'a running lamp that serves AG-UI on this machine'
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
            assert client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Hi']]]).status == 200

        when: 'the session ends'
            lamp.close()

        and: 'a client connects to the port'
            new Socket('127.0.0.1', port).close()

        then: 'the connection is refused'
            thrown(ConnectException)
    }
}
