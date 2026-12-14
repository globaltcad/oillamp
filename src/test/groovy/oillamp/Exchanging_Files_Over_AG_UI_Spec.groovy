package oillamp

import com.sun.net.httpserver.HttpServer
import dev.cli.CliCommand
import dev.lamp.Lamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Title('Exchanging files over AG-UI')
@Narrative('''
A person attaches a photo in a chat app on their phone, and the agent answers with a report. The chat app
and the lamp's AG-UI server exchange both files in the parts of AG-UI messages:

- The client sends a file as a part of a `user` message, such as
  `{"type": "document", "source": {"type": "data", "value": "<base64>", "mimeType": "text/plain"},
  "metadata": {"filename": "plan.txt"}}`.
- The server names a file by its address, with a `source` of the type `url`. `GET` on that address
  returns the file to a client with the server's token. A client may name a file by this address in
  a new message, too.
- A client that can take files from the agent says so with `forwardedProps.oillamp.acceptsFiles`. The
  agent then has the tool `send_file` during the run.

The scenarios run the lamp on a simulated machine, with a stand-in for the agent, and talk to the
server over real HTTP on this machine, with the token `first-client-token`.
''')
@Subject(Lamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Exchanging_Files_Over_AG_UI_Spec extends Specification {

    @TempDir Path tmp

    def 'A file the phone attaches reaches the agent, and the laptop can open it in the same thread'() {
        reportInfo '''
            Let's consider a person who sends `plan.txt` with the text "When do we leave?" from their
            phone. The agent receives the text and the path of the file in its home.

            Later the person opens the thread on their laptop. The `MESSAGES_SNAPSHOT` event has the
            message as a list of parts: the text as the person wrote it, and the file with its name, its
            media type and the address the laptop can get it from.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes the messages it receives'
            var host = new ScenarioHost(tmp)
            var questions = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> questions << prompt; 'On Friday.' } }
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
            var laptop = new AgUiClient(port, 'first-client-token')

        when: 'the phone sends the text with `plan.txt` in `thread-1`'
            var answer = phone.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'text', text: 'When do we leave?'],
                    [type: 'document', source: [type: 'data', value: 'Friday, 7:40'.bytes.encodeBase64().toString(), mimeType: 'text/plain'], metadata: [filename: 'plan.txt']]]]]])

        then: 'the agent received the text and the path of the file'
            answer.text() == 'On Friday.'
            var question = questions.poll(5, TimeUnit.SECONDS)
            question.startsWith('When do we leave?')
            question.contains('/home/agent/.oillamp/files/')
            question.contains('/plan.txt')

        when: 'the laptop opens `thread-1`'
            var content = laptop.open('thread-1').first('MESSAGES_SNAPSHOT').messages.first().content

        then: 'the message has the text as the person wrote it, and the file'
            content.size() == 2
            content[0] == [type: 'text', text: 'When do we leave?']
            content[1].type == 'document'
            content[1].metadata == [filename: 'plan.txt']
            content[1].source.type == 'url'
            content[1].source.mimeType == 'text/plain'

        when: 'the laptop gets the file from its address'
            var file = laptop.download(content[1].source.value as String)

        then: 'the server returns the content the phone sent'
            file.statusCode() == 200
            new String(file.body(), 'UTF-8') == 'Friday, 7:40'

        cleanup:
            lamp?.close()
    }

    def 'A new thread that begins with a history keeps the files of the history\'s user messages'() {
        reportInfo '''
            A chat app can continue a chat it had elsewhere: it sends a thread the server does not know,
            with all its messages. Files in the earlier `user` messages come along as base64. The server
            keeps them with their messages, so that every device finds them in the thread.
        '''
        given: 'a lamp that serves AG-UI on this machine'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'By train.' } }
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

        when: 'the client sends `thread-1` with an earlier message that has only the file `plan.txt`, an answer, and a new question'
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [
                    [id: 'user-1', role: 'user', content: [[type: 'document', source: [type: 'data', value: 'Friday'.bytes.encodeBase64().toString(), mimeType: 'text/plain'], metadata: [filename: 'plan.txt']]]],
                    [id: 'answer-1', role: 'assistant', content: 'You leave on Friday.'],
                    [id: 'user-2', role: 'user', content: 'And how?']]])
            var messages = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages

        then: 'the thread has the file in its first message, and the server returns its content'
            messages*.id.take(3) == ['user-1', 'answer-1', 'user-2']
            messages[0].content*.metadata*.filename == ['plan.txt']
            new String(client.download(messages[0].content[0].source.value as String).body(), 'UTF-8') == 'Friday'

        cleanup:
            lamp?.close()
    }

    def 'A person who changes a message with a file on another device keeps the file, although that device only has its address'() {
        reportInfo '''
            Let's consider a person who sent `plan.txt` with "When do we leve?" from their phone, opens
            the thread on their laptop, and corrects the question there. The laptop has the file only as
            the address in the `MESSAGES_SNAPSHOT` event, and sends that address in the corrected message.

            The server fetches nothing from an address. The path of this one ends in
            `/files/<hash>/<name>`, as those of the server's own files do, and a conversation of the lamp has
            that file, so the server gives it to the agent again. The host in the address does not matter,
            as each device may reach the server by another one.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes the messages it receives'
            var host = new ScenarioHost(tmp)
            var questions = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> questions << prompt; 'On Friday.' } }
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

        and: 'the thread `thread-1`, in which the phone sent "When do we leve?" with `plan.txt`'
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'text', text: 'When do we leve?'],
                    [type: 'document', source: [type: 'data', value: 'Friday, 7:40'.bytes.encodeBase64().toString(), mimeType: 'text/plain'], metadata: [filename: 'plan.txt']]]]]])
            questions.clear()

        when: 'the laptop opens the thread through a reverse proxy, and sends the corrected question with the file\'s address instead of the first message'
            var file = client.request('GET', '/agent/threads/thread-1', ['Authorization': 'Bearer first-client-token', 'X-Forwarded-Proto': 'https'])
                    .first('MESSAGES_SNAPSHOT').messages[0].content[1]
            assert file.source.type == 'url'
            file.source.value = file.source.value.replaceFirst('127.0.0.1:[0-9]+', 'agent.example.com')
            var answer = client.run([threadId: 'thread-1', runId: 'run-2', messages: [
                    [id: 'user-2', role: 'user', content: [[type: 'text', text: 'When do we leave?'], file]]]])

        then: 'the agent received the corrected question with the path of the file, and no note that something was left out'
            answer.text() == 'On Friday.'
            var question = questions.poll(5, TimeUnit.SECONDS)
            question.startsWith('When do we leave?')
            question.contains('/plan.txt')
            !question.contains('Left out')

        and: 'the thread has the corrected question with the file, which the server returns'
            var asked = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages[0]
            asked.content[0].text == 'When do we leave?'
            asked.content[1].metadata == [filename: 'plan.txt']
            new String(client.download(asked.content[1].source.value as String).body(), 'UTF-8') == 'Friday, 7:40'

        cleanup:
            lamp?.close()
    }

    def 'A new thread that begins with the snapshot of another one keeps the files of both the person and the agent'() {
        reportInfo '''
            A chat app can let a person go on from an old chat in a new one. It sends a new `threadId` with
            the messages of the old thread's `MESSAGES_SNAPSHOT`, and a new question after them. All files
            in these messages are addresses of the server's: the one the person attached, in a `user`
            message, and the one the agent sent, in a `tool` message.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent answers the first question with the file `report.csv`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (agent.canSendFiles()) {
                    Files.writeString(Lamp.agentHome(host.lampPath()).orElseThrow().resolve('report.csv'), 'tomatoes,12')
                    agent.sendFile('/home/agent/report.csv')
                }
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
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        and: 'the thread `thread-1`, with `garden.txt` from the person and `report.csv` from the agent'
            client.run([threadId: 'thread-1', runId: 'run-1', forwardedProps: [oillamp: [acceptsFiles: true]], messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'document', source: [type: 'data', value: 'beds: 3'.bytes.encodeBase64().toString(), mimeType: 'text/plain'], metadata: [filename: 'garden.txt']]]]]])
            var old = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages

        when: 'the client sends the messages of `thread-1` and the question "And next year?" as `thread-2`'
            client.run([threadId: 'thread-2', runId: 'run-2', messages: old + [[id: 'user-2', role: 'user', content: 'And next year?']]])
            var messages = client.open('thread-2').first('MESSAGES_SNAPSHOT').messages

        then: '`thread-2` has the same content in the first message and in the `tool` message, with both files'
            messages[0].content == old[0].content
            messages[0].content*.metadata*.filename == ['garden.txt']
            var sent = messages.find { it.role == 'tool' }.content
            sent == old.find { it.role == 'tool' }.content
            sent[1].metadata.filename == 'report.csv'

        when: 'the client deletes `thread-1`'
            assert client.delete('thread-1').status == 204

        then: 'the server still returns both files, as `thread-2` has them'
            new String(client.download(messages[0].content[0].source.value as String).body(), 'UTF-8') == 'beds: 3'
            new String(client.download(sent[1].source.value as String).body(), 'UTF-8') == 'tomatoes,12'

        cleanup:
            lamp?.close()
    }

    def 'The server fetches nothing from an address, also when it ends like one of its own'() {
        reportInfo '''
            Whoever has a token could otherwise let the server reach addresses that only this computer
            can, such as a router's. So the server looks only at the end of an address's path, and
            only to find a file that a conversation of the lamp has. The agent is told of any other part
            that it was left out.
        '''
        given: 'a web server on this machine that counts the requests it gets'
            var requests = new AtomicInteger()
            var web = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
            web.createContext('/') { exchange -> requests.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close() }
            web.start()

        and: 'a lamp that serves AG-UI on this machine, whose agent notes the messages it receives'
            var host = new ScenarioHost(tmp)
            var questions = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> questions << prompt; 'I have no picture.' } }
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

        when: 'the client sends two pictures by addresses of that web server, one of which ends in `/files/<hash>/bird.png`'
            var address = "http://127.0.0.1:${web.address.port}"
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'image', source: [type: 'url', value: address + '/bird.png', mimeType: 'image/png']],
                    [type: 'image', source: [type: 'url', value: address + '/files/' + 'a' * 32 + '/bird.png', mimeType: 'image/png']]]]]])

        then: 'the agent is told twice that a picture was left out, and the web server got no request'
            questions.poll(5, TimeUnit.SECONDS).count('Left out here: a part of the type "image", sent as an address') == 2
            requests.get() == 0

        cleanup:
            web?.stop(0)
            lamp?.close()
    }

    def 'A client answers the agent\'s call of its tool and sends a message with a file in one run, and the agent gets both'() {
        reportInfo '''
            Let's consider an agent that waits for the client's tool `show_map`. The person writes "Is this
            the way?" meanwhile, and attaches `route.txt`. The client sends the result of `show_map` and that message
            in one run. The waiting agent gets the result first, and then the message with its file.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent shows a map first, and then notes the messages it receives'
            var host = new ScenarioHost(tmp)
            var questions = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (prompt == 'Where is Rome?') return 'Map: ' + agent.callClientTool('show_map', '{"city":"Rome"}').text() + '.'
                questions << prompt
                'Yes.'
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
            var call = client.run([threadId: 'thread-1', runId: 'run-1', tools: [showMap], messages: [question]]).first('TOOL_CALL_START')

        when: 'the client sends the result "shown", and after it "Is this the way?" with `route.txt`'
            var second = client.run([threadId: 'thread-1', runId: 'run-2', tools: [showMap], messages: [question,
                    [id: call.parentMessageId, role: 'assistant', content: '',
                     toolCalls: [[id: call.toolCallId, type: 'function', function: [name: 'show_map', arguments: '{"city":"Rome"}']]]],
                    [id: 'tool-1', role: 'tool', toolCallId: call.toolCallId, content: 'shown'],
                    [id: 'user-2', role: 'user', content: [
                        [type: 'text', text: 'Is this the way?'],
                        [type: 'document', source: [type: 'data', value: 'left, then right'.bytes.encodeBase64().toString(), mimeType: 'text/plain'], metadata: [filename: 'route.txt']]]]]])

        then: 'the stream has what the agent says to both, and the agent received the question with the path of the file'
            second.text() == 'Map: shown.Yes.'
            var received = questions.poll(5, TimeUnit.SECONDS)
            received.startsWith('Is this the way?')
            received.contains('/route.txt')

        and: 'the thread has the file in that message'
            var asked = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages.find { it.id == 'user-2' }
            asked.content[1].metadata == [filename: 'route.txt']
            new String(client.download(asked.content[1].source.value as String).body(), 'UTF-8') == 'left, then right'

        cleanup:
            lamp?.close()
    }

    def 'A client that accepts files gets the file the agent sends, for the person, in `TOOL_CALL_RESULT` and in the snapshot'() {
        reportInfo '''
            The agent sends a file with its tool `send_file`. The `content` of the call's
            `TOOL_CALL_RESULT` is then a list of two parts: the text the agent read, and the file. The
            file's `metadata.audience` is `["user"]`, so that a client knows that the file is for the person
            and does not hide it among the details of a tool call. A client that opens the thread
            later finds the same two parts in the `tool` message.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent sends `report.csv`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                Files.writeString(Lamp.agentHome(host.lampPath()).orElseThrow().resolve('report.csv'), 'tomatoes,12')
                agent.sendFile('/home/agent/report.csv')
                'I sent you the report.'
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

        when: 'the client asks for the report with `acceptsFiles`, and opens the thread afterwards'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', forwardedProps: [oillamp: [acceptsFiles: true]],
                                     messages: [[id: 'user-1', role: 'user', content: 'How many tomatoes do we have?']]])
            var live = answer.first('TOOL_CALL_RESULT').content
            var kept = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages.find { it.role == 'tool' }.content

        then: 'the result has a text and the file, marked as for the person, and the snapshot has the same'
            live*.type == ['text', 'document']
            live[1].metadata == [filename: 'report.csv', audience: ['user']]
            live[1].source.type == 'url'
            kept == live

        and: 'the server returns the file'
            new String(client.download(live[1].source.value as String).body(), 'UTF-8') == 'tomatoes,12'

        cleanup:
            lamp?.close()
    }

    def 'Without `acceptsFiles` the agent has no `send_file`, and messages without files stay plain text'() {
        reportInfo '''
            A client that knows nothing of files must not notice that the server does. The agent
            cannot send one, and the `content` of every message in the snapshot is a text, as before.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes whether it has `send_file`'
            var host = new ScenarioHost(tmp)
            var has = new LinkedBlockingQueue<Boolean>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                has << agent.canSendFiles()
                agent.callTool('bash', '{"command":"date"}', 'Monday')
                'It is Monday.'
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

        when: 'the client asks a question without `forwardedProps`, and opens the thread'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'What day is it?']]])
            var messages = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages

        then: 'the agent had no `send_file`, and the contents are texts'
            has.poll(5, TimeUnit.SECONDS) == false
            answer.first('TOOL_CALL_RESULT').content == 'Monday'
            messages.find { it.role == 'user' }.content == 'What day is it?'
            messages.find { it.role == 'tool' }.content == 'Monday'

        cleanup:
            lamp?.close()
    }

    def 'Two devices that came by different addresses each get the address of a file by their own'() {
        reportInfo '''
            Let's consider a laptop that reaches the server as `127.0.0.1`, and a phone that reaches it
            through a reverse proxy at `https://localhost/agent/`. An address that works for one does not
            work for the other. So the server makes the address of a file for each request, from its
            `Host` header, its `X-Forwarded-Proto` header and the path before `/threads`.
        '''
        given: 'a lamp that serves AG-UI on this machine, with a thread that has the file `my plan.txt`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'Thanks.' } }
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
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'document', source: [type: 'data', value: 'Friday'.bytes.encodeBase64().toString(), mimeType: 'text/plain'], metadata: [filename: 'my plan.txt']]]]]])
            var address = { AgUiClient.Answer opened -> opened.first('MESSAGES_SNAPSHOT').messages[0].content[0].source.value as String }

        when: 'the laptop opens the thread directly, and the phone as the reverse proxy passes it on'
            var direct = address(client.open('thread-1'))
            var proxied = address(client.request('GET', '/agent/threads/thread-1', ['Authorization': 'Bearer first-client-token', 'X-Forwarded-Proto': 'https']))

        then: 'each has an address of its own, which ends in the hash and the encoded name'
            direct ==~ "http://127\\.0\\.0\\.1:${port}/files/[0-9a-f]{32}/my%20plan\\.txt"
            proxied ==~ "https://127\\.0\\.0\\.1:${port}/agent/files/[0-9a-f]{32}/my%20plan\\.txt"

        and: 'the server also returns the file under the path the proxy passes on'
            client.download(proxied.replace('https:', 'http:')).statusCode() == 200

        cleanup:
            lamp?.close()
    }

    def 'A phone that loses its connection goes on with the download where it was'() {
        reportInfo '''
            Let's consider a phone that gets a film of 5 MB, and loses its connection after 2 MB. The server gave
            an `ETag` with the file, which stands for exactly this content. The phone asks for the rest
            with `Range`, and with that `ETag` in `If-Range`, so that it only gets the rest if the
            content is still the same.
        '''
        given: 'a thread with a `film.mp4` of 5 MB, in a lamp that serves AG-UI on this machine'
            var film = new byte[5_000_000]
            new Random(1).nextBytes(film)
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'Thanks.' } }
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
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'document', source: [type: 'data', value: film.encodeBase64().toString(), mimeType: 'video/mp4'], metadata: [filename: 'film.mp4']]]]]])
            String address = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages[0].content[0].source.value

        when: 'the phone reads 2 MB of the file, and its connection ends'
            var first = client.beginDownload(address)
            var received = first.body().withCloseable { it.readNBytes(2_000_000) }

        then: 'the server had said that it gives parts of the file, and which content this is'
            first.statusCode() == 200
            first.headers().firstValue('Accept-Ranges').get() == 'bytes'
            var etag = first.headers().firstValue('ETag').get()
            etag ==~ '"[0-9a-f]{64}"'

        when: 'the phone asks for the bytes from 2,000,000 on'
            var rest = client.download(address, [Range: 'bytes=2000000-', 'If-Range': etag])

        then: 'it gets them with `206`, and both parts together are the film'
            rest.statusCode() == 206
            rest.headers().firstValue('Content-Range').get() == 'bytes 2000000-4999999/5000000'
            rest.headers().firstValue('ETag').get() == etag
            var both = new ByteArrayOutputStream()
            both.write(received)
            both.write(rest.body())
            Arrays.equals(both.toByteArray(), film)

        when: 'the phone, which has the whole film now, asks for it with `If-None-Match`'
            var again = client.download(address, ['If-None-Match': etag])

        then: 'the server says with `304` that nothing changed, and sends no content'
            again.statusCode() == 304
            again.body().length == 0

        cleanup:
            lamp?.close()
    }

    def 'A file that was changed during a broken-off download is sent whole'() {
        reportInfo '''
            The files of a conversation are in the agent's home, and the agent can write into them. The
            address stays the same then. The `ETag` does not, because the server makes it from the content each
            time. Otherwise a phone would put together the beginning of one content and the end of another.
        '''
        given: 'a thread with `notes.txt`, in a lamp that serves AG-UI on this machine'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'Thanks.' } }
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
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'document', source: [type: 'data', value: 'one two three'.bytes.encodeBase64().toString(), mimeType: 'text/plain'], metadata: [filename: 'notes.txt']]]]]])
            String address = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages[0].content[0].source.value

        and: 'a client that has got the file'
            var etag = client.download(address).headers().firstValue('ETag').get()

        when: 'the agent writes other text of the same length into the file, and the client asks for the rest of what it had'
            var kept = Lamp.agentHome(host.lampPath()).orElseThrow().resolve('.oillamp/files').resolve(address.split('/files/')[1])
            assert kept.toFile().setWritable(true)
            Files.writeString(kept, 'uno dos tres.')
            var answer = client.download(address, [Range: 'bytes=4-', 'If-Range': etag])

        then: 'it gets all of the new text with `200`, under another `ETag`'
            answer.statusCode() == 200
            new String(answer.body(), 'UTF-8') == 'uno dos tres.'
            answer.headers().firstValue('ETag').get() != etag

        cleanup:
            lamp?.close()
    }

    def 'A download breaks off when the agent changes the file in the middle of it'() {
        reportInfo '''
            The server reads the file once for its `ETag`, and compares what it sends with that, a MiB at a
            time. So a client never gets bytes under an `ETag` that belong to another content. It sees a broken
            connection, and its next request gets the new content.
        '''
        given: 'a thread with a `film.mp4` of 40 MiB, in a lamp that serves AG-UI on this machine'
            var film = new byte[40 * 1024 * 1024]
            new Random(1).nextBytes(film)
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'Thanks.' } }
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
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'document', source: [type: 'data', value: film.encodeBase64().toString(), mimeType: 'video/mp4'], metadata: [filename: 'film.mp4']]]]]])
            String address = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages[0].content[0].source.value

        when: 'a client reads the first MiB, the agent changes the last byte of the file, and the client reads on'
            var download = client.beginDownload(address).body()
            var received = new ByteArrayOutputStream()
            received.write(download.readNBytes(1024 * 1024))
            var kept = Lamp.agentHome(host.lampPath()).orElseThrow().resolve('.oillamp/files').resolve(address.split('/files/')[1])
            assert kept.toFile().setWritable(true)
            new RandomAccessFile(kept.toFile(), 'rw').withCloseable { it.seek(film.length - 1); it.write(film[-1] + 1) }
            var buffer = new byte[64 * 1024]
            int read
            while ((read = download.read(buffer)) >= 0) received.write(buffer, 0, read)

        then: 'the connection breaks off'
            thrown(IOException)

        and: 'all the client has got is of the film as it was'
            var part = received.toByteArray()
            part.length < film.length
            Arrays.equals(part, Arrays.copyOf(film, part.length))

        cleanup:
            download?.close()
            lamp?.close()
    }

    def 'The server answers `Range: #range` for a file of ten bytes with #status'() {
        reportInfo '''
            One range can have a first and a last byte, only a first one, or only a number of bytes
            from the end. The server answers a range that begins behind the end with `416`, and says how
            long the file is. It sends the whole file for a range it cannot read, and for several at once, as
            HTTP allows.
        '''
        given: 'a thread with a file `digits.txt` that has "0123456789", in a lamp that serves AG-UI on this machine'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'Thanks.' } }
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
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'document', source: [type: 'data', value: '0123456789'.bytes.encodeBase64().toString(), mimeType: 'text/plain'], metadata: [filename: 'digits.txt']]]]]])
            String address = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages[0].content[0].source.value

        when: 'a client asks for the range'
            var answer = client.download(address, [Range: range])

        then: 'the answer has the status, the bytes and the `Content-Range`'
            answer.statusCode() == status
            new String(answer.body(), 'UTF-8') == content
            answer.headers().firstValue('Content-Range').orElse('none') == contentRange

        and: 'it is as safe to open in a browser as the whole file'
            answer.headers().firstValue('Content-Disposition').get().startsWith('attachment')
            answer.headers().firstValue('X-Content-Type-Options').get() == 'nosniff'
            answer.headers().firstValue('Content-Security-Policy').get() == "default-src 'none'; sandbox"

        and: 'nobody gets it without the token'
            client.request('GET', URI.create(address).rawPath, [Range: range]).status == 401

        cleanup:
            lamp?.close()

        where:
            range                  || status | content      | contentRange
            'bytes=2-4'            || 206    | '234'        | 'bytes 2-4/10'
            'bytes=7-'             || 206    | '789'        | 'bytes 7-9/10'
            'bytes=7-100'          || 206    | '789'        | 'bytes 7-9/10'
            'bytes=-3'             || 206    | '789'        | 'bytes 7-9/10'
            'bytes=-100'           || 206    | '0123456789' | 'bytes 0-9/10'
            'bytes=10-'            || 416    | ''           | 'bytes */10'
            'bytes=-0'             || 416    | ''           | 'bytes */10'
            'bytes=4-2'            || 200    | '0123456789' | 'none'
            'bytes=0-1,4-5'        || 200    | '0123456789' | 'none'
            'lines=1-2'            || 200    | '0123456789' | 'none'
    }

    def 'A web page that may use the server can ask for parts of a file and read what the answer says'() {
        reportInfo '''
            A browser asks the server first which headers a page of another origin may send, and hides the
            headers of the answer from the page unless the server names them.
        '''
        given: 'a thread with the file `digits.txt`, in a lamp whose `allowed_web_origins` has `https://chat.example.com`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'Thanks.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                allowed_web_origins = ["https://chat.example.com"]
                tokens_as_sha256 = ["e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b"]
            """.stripIndent())
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'document', source: [type: 'data', value: '0123456789'.bytes.encodeBase64().toString(), mimeType: 'text/plain'], metadata: [filename: 'digits.txt']]]]]])
            String address = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages[0].content[0].source.value

        when: 'the browser asks for `https://chat.example.com`, and the page then gets a part of the file'
            var allowed = client.preflight('https://chat.example.com').headers().firstValue('Access-Control-Allow-Headers').get().toLowerCase().split(', ')
            var answer = client.download(address, [Range: 'bytes=2-4', Origin: 'https://chat.example.com'])

        then: 'the page may send `Range`, `If-Range` and `If-None-Match`'
            allowed.toList().containsAll(['range', 'if-range', 'if-none-match'])

        and: 'it may read `Accept-Ranges`, `Content-Range` and `ETag`'
            answer.headers().firstValue('Access-Control-Allow-Origin').get() == 'https://chat.example.com'
            answer.headers().firstValue('Access-Control-Expose-Headers').get().split(', ').toList().containsAll(['Accept-Ranges', 'Content-Range', 'ETag'])

        cleanup:
            lamp?.close()
    }

    def 'A browser saves a web page from the conversation, and never runs it, and nobody gets it without the token'() {
        reportInfo '''
            A file in a conversation may be a web page that the agent or a stranger wrote. If a browser
            opened it at the server's address, its scripts would run as part of the server's own
            site. So the server sends every file with `Content-Disposition: attachment`, forbids the
            browser to guess another type, and calls a web page `application/octet-stream`.
        '''
        given: 'a lamp that serves AG-UI on this machine, with a thread that has the file `page.html`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { 'Thanks.' } }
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
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'document', source: [type: 'data', value: '<script>alert(1)</script>'.bytes.encodeBase64().toString(), mimeType: 'text/html'], metadata: [filename: 'page.html']]]]]])
            var address = client.open('thread-1').first('MESSAGES_SNAPSHOT').messages[0].content[0].source.value as String

        when: 'the client gets the file'
            var headers = client.download(address).headers()

        then: 'the headers tell a browser to save it, under its name, and to run nothing'
            headers.firstValue('Content-Disposition').get() == "attachment; filename*=UTF-8''page.html"
            headers.firstValue('X-Content-Type-Options').get() == 'nosniff'
            headers.firstValue('Content-Type').get() == 'application/octet-stream'
            headers.firstValue('Content-Security-Policy').get().contains('sandbox')

        expect: 'a request without the token is refused, and a file no conversation has, or a path out of the directory, is not found'
            client.request('GET', URI.create(address).path, [:]).status == 401
            client.request('GET', '/files/' + '0' * 32 + '/page.html', ['Authorization': 'Bearer first-client-token']).status == 404
            client.request('GET', '/files/' + '0' * 32 + '/..%2F..%2F..%2F.ssh%2Fid_ed25519', ['Authorization': 'Bearer first-client-token']).status == 404

        cleanup:
            lamp?.close()
    }

    def 'A part that is not valid base64 does not fail the run, and the agent is told that it was left out'() {
        reportInfo '''
            Let's consider a client with an error, which sends an image whose `source.value` is not valid
            base64. The server cannot make a file of it. AG-UI requires that a part the agent cannot
            use does not fail the run, and an agent that knew nothing of the image would answer as
            if the person had sent none. So the server puts a note in the place of the image.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes the messages it receives'
            var host = new ScenarioHost(tmp)
            var questions = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> questions << prompt; 'Please send it again.' } }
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

        when: 'the client sends "What is this?" with an image whose `source.value` is "not base64!"'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'text', text: 'What is this?'], [type: 'image', source: [type: 'data', value: 'not base64!', mimeType: 'image/png']]]]]])

        then: 'the run goes on, and the agent received the text with a note that the image was left out'
            answer.text() == 'Please send it again.'
            var question = questions.poll(5, TimeUnit.SECONDS)
            question.startsWith('What is this?')
            question.contains('Left out here: a part of the type "image", whose content is not valid base64')

        cleanup:
            lamp?.close()
    }

    def 'The server takes 20 MB of files in one message, and answers a request over 64 MiB with `413`'() {
        reportInfo '''
            Files come as base64 inside the request, which makes them a third longer: 20 MB of files are
            27 MB. The server reads a request into memory, so there has to be a limit. Beyond 64 MiB it
            answers `413` with a sentence for the person, and the agent is not asked. The second
            request does not announce its length, so that the server has to count what it reads.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes the messages it receives'
            var host = new ScenarioHost(tmp)
            var questions = new LinkedBlockingQueue<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> questions << prompt; 'Received.' } }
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

        when: 'the client sends a file of 20 MB'
            var answer = client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: [
                    [type: 'video', source: [type: 'data', value: new byte[20_000_000].encodeBase64().toString(), mimeType: 'video/mp4'], metadata: [filename: 'garden.mp4']]]]]])

        then: 'the agent receives it'
            answer.text() == 'Received.'
            questions.poll(5, TimeUnit.SECONDS).contains('garden.mp4')

        when: 'the client sends a request of 65 MiB without a `Content-Length`'
            var tooLarge = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:${port}/"))
                    .header('Authorization', 'Bearer first-client-token').header('Content-Type', 'application/json')
                    .POST(HttpRequest.BodyPublishers.ofInputStream { new ByteArrayInputStream(('{"threadId":"' + 'x' * (65 * 1024 * 1024)).bytes) })
                    .build(), HttpResponse.BodyHandlers.ofString())

        then: 'the server answers `413` with the limit, and the agent is asked nothing'
            tooLarge.statusCode() == 413
            tooLarge.body().contains('larger than 64 MiB')
            questions.empty

        cleanup:
            lamp?.close()
    }
}
