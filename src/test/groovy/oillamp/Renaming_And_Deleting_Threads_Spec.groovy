package oillamp

import dev.cli.CliCommand
import dev.cli.LampEvent
import dev.cli.LampId
import dev.cli.LampPrompt
import dev.lamp.Lamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Renaming and deleting threads')
@Narrative('''
A chat app shows a person the list of their chats with the agent. After some weeks the list is
long: some chats have a title that says little, because it is the beginning of the first message,
and others are no longer needed. The app lets the person rename a chat and delete one.

A lamp's AG-UI server keeps each chat, a *thread* in AG-UI, as one of the agent's conversations.
AG-UI does not define how a client renames or deletes a thread, so oillamp's server answers two
requests of its own:

- `PATCH /threads/<threadId>` with `{"title": "…"}` renames a thread.
- `DELETE /threads/<threadId>` deletes a thread, unless the agent has work to do in it.

`GET /threads`, the list of the threads, says in `can` that the server does both. A Java program
renames and deletes the same conversations with `Lamp.renameConversation` and
`Lamp.deleteConversation`.

The scenarios run the lamp on a simulated machine, with a stand-in for the agent, and talk to the
server over real HTTP on this machine, with the token `first-client-token`.
''')
@Subject(Lamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Renaming_And_Deleting_Threads_Spec extends Specification {

    @TempDir Path tmp

    def 'A renamed thread has its new title on every device, and the agent still knows what was said in it'() {
        reportInfo '''
            Let's consider a person who asked the agent "What do tomatoes need?" on their laptop.
            The title of the thread is that question. They rename it to "The garden" on their
            phone, and the laptop's list then has the new title too.

            The name is kept in the same file as the messages, a file that the agent's program, pi,
            opens again for the next message. Renaming a thread must not cut that file's chain of
            messages. So the laptop then asks a second question in the thread, and the agent is
            given the first question and its answer with it.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent notes the messages it is given with each question'
            var host = new ScenarioHost(tmp)
            var given = new LinkedBlockingQueue<List<String>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                given << agent.priorMessages()*.text()
                prompt.contains('tomatoes') ? 'Sun and water.' : 'Twice a week.'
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

        and: 'the thread `thread-1`, in which the laptop asked "What do tomatoes need?"'
            laptop.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'What do tomatoes need?']]])
            given.clear()

        expect: 'the list has the thread under the question, and says that threads can be renamed and deleted'
            phone.threadList().can.containsAll(['rename', 'delete'])
            phone.threads()*.title == ['What do tomatoes need?']

        when: 'the phone renames `thread-1` to "The garden"'
            var renamed = phone.rename('thread-1', [title: 'The garden'])

        then: 'the server answers `204`, and the laptop\'s list has the new title'
            renamed.status == 204
            laptop.threads()*.title == ['The garden']

        when: 'the laptop asks "How often?" in `thread-1`, with the thread\'s messages as it opens it'
            var messages = laptop.open('thread-1').first('MESSAGES_SNAPSHOT').messages
            var answer = laptop.run([threadId: 'thread-1', runId: 'run-2', messages: messages + [[id: 'user-2', role: 'user', content: 'How often?']]])

        then: 'the agent was given the first question and its answer, and the title is still "The garden"'
            answer.text() == 'Twice a week.'
            given.poll(5, TimeUnit.SECONDS) == ['What do tomatoes need?', 'Sun and water.']
            laptop.threads()*.title == ['The garden']

        cleanup:
            lamp?.close()
    }

    def 'A thread can be renamed while the agent works in it, and keeps the answer and the shared state'() {
        reportInfo '''
            Let's consider a person who asks for a shopping list and, while the agent still works,
            renames the thread. Two programs then write to the conversation's file: pi adds the
            agent's messages, and the server adds the name. pi does not notice the name, so its next
            message follows the message before the name, and the file branches at that point.

            That branch has a name and no messages, so it is not a second version of the chat. After
            the run the thread has the question, the agent's tool call with its result, the answer,
            and the state the agent wrote before the thread was renamed.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent writes the shared state, and holds its answer until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var listWritten = new CountDownLatch(1)
            var mayFinish = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                agent.replaceSharedState('{"shopping":["milk"]}')
                listWritten.countDown()
                mayFinish.await(30, TimeUnit.SECONDS)
                'You need milk.'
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

        and: 'a run in `thread-1`, in which the agent has written the state `{"shopping": ["milk"]}` and still works'
            var run = CompletableFuture.supplyAsync {
                client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'What do I need?']]])
            }
            assert listWritten.await(10, TimeUnit.SECONDS)

        when: 'the client renames `thread-1` to "Shopping", and the agent then finishes'
            var renamed = client.rename('thread-1', [title: 'Shopping'])
            mayFinish.countDown()

        then: 'the server answers `204`, and the run ends with the agent\'s answer'
            renamed.status == 204
            run.get(20, TimeUnit.SECONDS).text() == 'You need milk.'

        and: 'the thread is called "Shopping", and has every message and the state'
            client.threads()*.title == ['Shopping']
            var opened = client.open('thread-1')
            opened.first('MESSAGES_SNAPSHOT').messages.findAll { it.role != 'reasoning' }*.role == ['user', 'assistant', 'tool', 'assistant']
            opened.first('MESSAGES_SNAPSHOT').messages.last().content == 'You need milk.'
            opened.first('STATE_SNAPSHOT').snapshot == [shopping: ['milk']]

        cleanup:
            mayFinish?.countDown()
            lamp?.close()
    }

    def 'The server refuses #title as a title with `400`, and the thread keeps the title it has'() {
        reportInfo '''
            A title has to be text, must not be blank, and can have at most 200 characters. The
            server answers anything else with `400` and a sentence that says what is wrong, and
            changes nothing.
        '''
        given: 'a lamp that serves AG-UI on this machine, with the thread `thread-1`, which began with "What do tomatoes need?"'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Sun and water.' } }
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
            client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'What do tomatoes need?']]])

        when: 'the client sends the title'
            var answer = client.rename('thread-1', body)

        then: 'the server answers `400` and says what is wrong, and the title is still the first question'
            answer.status == 400
            answer.text.contains(reason)
            client.threads()*.title == ['What do tomatoes need?']

        cleanup:
            lamp?.close()

        where:
            title                       | body                  || reason
            'a blank text'              | [title: '  ']         || 'blank'
            'no text at all'            | [name: 'The garden']  || '"title"'
            'a number'                  | [title: 5]            || '"title"'
            'a text of 201 characters'  | [title: 'a' * 201]    || '200 characters'
    }

    def 'The conversation of a job can be renamed, and still belongs to the job'() {
        reportInfo '''
            A *job* wakes the agent at a set time. oillamp names the conversation of such a run after
            the run and the job, such as `run-1 (job-1)`, and `LampConversation.job()` says which
            job it was, so that an application can list a job's conversations under the job.

            Let's consider a person who gives the conversation of `job-1` the name "Monday's
            report". The conversation has that title now, and `job()` still says `job-1`.

            The other way round, a person can call any conversation `run-7 (job-9)`. That name does
            not make it the conversation of a job.

            The job is added at 9:00 for 9:05. The session starts at 9:10, and so runs it at once.
        '''
        given: 'a lamp with its schedule on, to which `job-1` was added at 9:00, for 9:05'
            var host = new ScenarioHost(tmp)
            var nine = Instant.parse('2026-09-21T09:00:00Z')
            host.machine { it.reallyRuns('ssh-keygen').clockAt(nine).agent { String prompt -> 'Done.' } }
            host.givenConfig(host.lampPath(), 'schema_version = 1\n\n[schedule]\nenabled = true\n')
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            assert host.oillamp.run('agent', host.lampPath().toString(), 'schedule', 'add', '--at', 'in 5m', 'Write the report').succeeded()

        and: 'a session that started at 9:10, in which the agent has run the job'
            host.machine { it.clockAt(nine + Duration.ofMinutes(10)) }
            var ends = new LinkedBlockingQueue<LampEvent.RunFinished>()
            var lamp = host.client.onEvent { LampEvent event -> if (event instanceof LampEvent.RunFinished) ends << event }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var ofTheJob = ends.poll(30, TimeUnit.SECONDS).conversation().orElseThrow()

        and: 'a conversation in which a person asked "Hello?"'
            var ofThePerson = lamp.prompt(LampPrompt.fresh('Hello?'), { LampEvent event -> }).awaitEnd().conversation().orElseThrow()

        when: 'the job\'s conversation is renamed to "Monday\'s report", and the person\'s to "run-7 (job-9)"'
            lamp.renameConversation(ofTheJob, "Monday's report")
            lamp.renameConversation(ofThePerson, 'run-7 (job-9)')

        then: 'both have their new titles'
            lamp.conversation(ofTheJob).orElseThrow().title() == "Monday's report"
            lamp.conversation(ofThePerson).orElseThrow().title() == 'run-7 (job-9)'

        and: 'the first conversation still belongs to `job-1`, and the second to no job'
            lamp.conversation(ofTheJob).orElseThrow().job() == Optional.of(new LampId.Job('job-1'))
            lamp.conversation(ofThePerson).orElseThrow().job().isEmpty()

        cleanup:
            lamp?.close()
    }

    def 'A deleted thread is gone for every device, and the other threads stay'() {
        reportInfo '''
            Let's consider a person with two threads, who deletes one of them on their phone. The
            laptop's list then has only the other one.

            The laptop may still show the deleted thread on its screen. When the person renames,
            opens or deletes it there, the server answers `404`: the agent has no such conversation.
        '''
        given: 'a lamp that serves AG-UI on this machine, with the threads `thread-1` and `thread-2`'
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
            var laptop = new AgUiClient(port, 'first-client-token')
            var phone = new AgUiClient(port, 'first-client-token')
            laptop.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Water the garden']]])
            laptop.run([threadId: 'thread-2', runId: 'run-2', messages: [[id: 'user-2', role: 'user', content: 'Sort my photos']]])

        when: 'the phone deletes `thread-1`'
            var deleted = phone.delete('thread-1')

        then: 'the server answers `204`, and the laptop\'s list has only `thread-2`'
            deleted.status == 204
            laptop.threads()*.threadId == ['thread-2']

        and: 'the laptop can no longer open, rename or delete `thread-1`'
            laptop.open('thread-1').status == 404
            laptop.rename('thread-1', [title: 'The garden']).status == 404
            laptop.delete('thread-1').status == 404

        cleanup:
            lamp?.close()
    }

    def 'A thread the agent works in, or has yet to begin with, is not deleted'() {
        reportInfo '''
            Deleting a thread takes its messages away for good, so the server does not do it while
            the agent still adds to them. It answers `409`, with `busy` in the header
            `Oillamp-Refusal`, by which a chat app can tell its person that the agent is still busy
            there.

            A lamp has one agent, which does one thing at a time. Let's consider a person who sends a
            message in `thread-1`, which the agent works on, and another in `thread-2`, which waits
            until the agent is done with the first. Neither thread can be deleted. Once both runs
            have ended, both can.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent holds each answer until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var working = new CountDownLatch(1)
            var mayFinish = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                working.countDown()
                mayFinish.await(30, TimeUnit.SECONDS)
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
            var waiting = new CountDownLatch(1)
            var lamp = host.client.onEvent { LampEvent event -> if (event instanceof LampEvent.RunQueued) waiting.countDown() }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        and: 'a run in `thread-1` the agent works on, and a run in `thread-2` that waits for it'
            var first = CompletableFuture.supplyAsync {
                client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Water the garden']]])
            }
            assert working.await(10, TimeUnit.SECONDS)
            var second = CompletableFuture.supplyAsync {
                client.run([threadId: 'thread-2', runId: 'run-2', messages: [[id: 'user-2', role: 'user', content: 'Sort my photos']]])
            }
            assert waiting.await(10, TimeUnit.SECONDS)

        when: 'the client deletes both threads'
            var refused = [client.delete('thread-1'), client.delete('thread-2')]

        then: 'the server answers each with `409` and `Oillamp-Refusal: busy`'
            refused*.status == [409, 409]
            refused.collect { it.headers['oillamp-refusal'] } == [['busy'], ['busy']]

        when: 'the agent finishes both runs, and the client deletes both threads again'
            mayFinish.countDown()
            var answers = [first, second]*.get(20, TimeUnit.SECONDS)*.text()
            var deleted = [client.delete('thread-1'), client.delete('thread-2')]

        then: 'the agent answered both messages, and the threads are gone'
            answers == ['Done.', 'Done.']
            deleted*.status == [204, 204]
            client.threads().isEmpty()

        cleanup:
            mayFinish?.countDown()
            lamp?.close()
    }

    def 'A thread in which the agent waits for a client to carry out a tool is not deleted'() {
        reportInfo '''
            An AG-UI client can offer the agent tools that the client itself carries out, here
            `ask_person`. When the agent calls one, the client's AG-UI run ends, and the client
            brings the result with its next run. In between, the stream is closed and nothing seems
            to go on, but the agent waits in the middle of its work, so the thread still has a run.

            The server refuses to delete the thread with `409` and `busy`. When the person does not
            want the work any more, the client stops the run, and can then delete the thread.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent asks the person with `ask_person`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                agent.callClientTool('ask_person', '{"question":"Which garden?"}').text()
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

        and: 'a run in `thread-1` that ended with the agent\'s call of `ask_person`'
            var asked = client.run([threadId: 'thread-1', runId: 'run-1',
                                    tools   : [[name: 'ask_person', description: 'Asks the person', parameters: [type: 'object']]],
                                    messages: [[id: 'user-1', role: 'user', content: 'Water the garden']]])
            assert asked.first('TOOL_CALL_START').toolCallName == 'ask_person'

        when: 'the client deletes `thread-1`'
            var refused = client.delete('thread-1')

        then: 'the server answers `409` with `Oillamp-Refusal: busy`'
            refused.status == 409
            refused.headers['oillamp-refusal'] == ['busy']

        when: 'the client stops the run, and deletes `thread-1` again'
            var stopped = client.stop('thread-1')
            var deleted = client.delete('thread-1')

        then: 'the server answers both with `204`, and the thread is gone'
            stopped.status == 204
            deleted.status == 204
            client.threads().isEmpty()

        cleanup:
            lamp?.close()
    }

    def 'A thread is not deleted while the agent works in it for another program'() {
        reportInfo '''
            AG-UI clients are not the only ones who give the agent work. A desktop app that holds the
            lamp sends its prompts through the Lamp API, here `lamp.prompt`. The AG-UI server lists
            the conversation as a thread all the same, under the conversation's own id.

            Let's consider a person who asks for a report in the desktop app, and whose phone deletes
            that thread while the agent writes the report. No AG-UI client sent the run, but the
            server knows from the session's events that the agent works there, and answers `409` and
            `busy`.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent holds its answer until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var working = new CountDownLatch(1)
            var mayFinish = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                working.countDown()
                mayFinish.await(30, TimeUnit.SECONDS)
                'Sales went up in May.'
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

        and: 'the prompt "Write the report", sent with `lamp.prompt`, which the agent works on'
            var run = lamp.prompt(LampPrompt.fresh('Write the report'), { LampEvent event -> })
            assert working.await(10, TimeUnit.SECONDS)

        when: 'the phone deletes the one thread in the list'
            var thread = phone.threads().first().threadId as String
            var refused = phone.delete(thread)

        then: 'the server answers `409` with `Oillamp-Refusal: busy`'
            refused.status == 409
            refused.headers['oillamp-refusal'] == ['busy']

        when: 'the agent finishes the report'
            mayFinish.countDown()
            run.awaitEnd()

        then: 'the thread is still there, with the report'
            phone.open(thread).first('MESSAGES_SNAPSHOT').messages.last().content == 'Sales went up in May.'

        cleanup:
            mayFinish?.countDown()
            lamp?.close()
    }

    def 'A web page from an allowed origin may rename and delete threads'() {
        reportInfo '''
            A browser asks a server with an `OPTIONS` request, a *preflight*, before a web page may
            send it a `PATCH` or a `DELETE`. The server has to name both methods in
            `Access-Control-Allow-Methods`, or the browser refuses to send them. It does so for pages
            from an origin in `allowed_web_origins`, here `https://chat.example.com`.
        '''
        given: 'a lamp that serves AG-UI on this machine, also to pages from `https://chat.example.com`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Done.' } }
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

        when: 'the browser sends the preflight for a page from `https://chat.example.com`'
            var allowed = new AgUiClient(port, 'first-client-token').preflight('https://chat.example.com')

        then: 'the server allows the page to send `PATCH` and `DELETE`'
            allowed.statusCode() == 204
            allowed.headers().firstValue('Access-Control-Allow-Methods').orElse('').split(', ').toList().containsAll(['PATCH', 'DELETE'])

        cleanup:
            lamp?.close()
    }
}
