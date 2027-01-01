package oillamp

import dev.cli.CliCommand
import dev.cli.LampEvent
import dev.cli.LampId
import dev.cli.LampPrompt
import dev.cli.LampRunOutcome
import dev.lamp.Lamp
import groovy.json.JsonSlurper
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

@Title('Continuing a thread on another device')
@Narrative('''
A person talks to the agent of one lamp from several devices, such as a laptop and a phone. Each
device runs a chat app that is a client of the lamp's AG-UI server. In AG-UI, a chat is a *thread*
with an id, and a *run* is the agent's work on one message. The agent keeps every thread as one of
its conversations.

AG-UI defines how a client sends a message and receives the run's events. It does not define how a
second device finds a thread, reads its messages or rejoins a run. oillamp's server answers three
more requests for that:

- `GET /threads` lists the threads.
- `GET /threads/<threadId>` *opens* a thread. The server streams AG-UI events: the thread's messages
  in a `MESSAGES_SNAPSHOT`, and then what the agent is writing, if it works on a run.
- `POST /threads/<threadId>/stop` stops the thread's run.

A client can also set two options for a run it sends, in the `oillamp` object of the run's
`forwardedProps`, the field AG-UI reserves for an application's own data:

- `keepRunning: true`: the run goes on when the client's connection closes.
- `refuseOutdated: true`: the server refuses the run when the client has not seen the thread's
  newest messages.

The scenarios run the lamp on a simulated machine, with a stand-in for the agent, and talk to the
server over real HTTP on this machine, with the token `first-client-token`.
''')
@Subject(Lamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Continuing_A_Thread_On_Another_Device_Spec extends Specification {

    @TempDir Path tmp

    def 'A run sent with `keepRunning` goes on after the client\'s connection closes, and the thread keeps the answer'() {
        reportInfo '''
            A phone closes its connections when it goes to sleep. An AG-UI server cannot tell that
            from a person who presses stop, because AG-UI clients stop a run by closing its
            connection, and so it cancels the run. A client that sends
            `forwardedProps: {"oillamp": {"keepRunning": true}}` with a run tells the server that a
            closed connection does not mean stop.

            Let's consider a person who asks the agent from their phone to sort 40 photos, and puts
            the phone away as the agent starts. The stand-in agent runs one tool for each photo
            after the phone has closed the connection, so the server has 40 events and more to send
            to a client that is gone. The run still ends with the outcome `FINISHED`, and the
            conversation has the agent's answer for the phone to read later.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent sorts 40 photos once the phone is gone'
            var host = new ScenarioHost(tmp)
            var sortingStarted = new CountDownLatch(1)
            var phoneIsGone = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                sortingStarted.countDown()
                phoneIsGone.await(30, TimeUnit.SECONDS)
                40.times { photo ->
                    agent.callTool('bash', '{"command":"mv photo-' + photo + '.jpg sorted/"}', '')
                    Thread.sleep(50)
                }
                'All 40 photos are sorted.'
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

        when: 'the phone sends "Sort my photos" with `keepRunning`, and closes the connection once the agent has started'
            phone.send([threadId: 'thread-1', runId: 'run-1', forwardedProps: [oillamp: [keepRunning: true]],
                        messages: [[id: 'user-1', role: 'user', content: 'Sort my photos']]],
                    ['Authorization': 'Bearer first-client-token']) { Map event -> !sortingStarted.await(10, TimeUnit.SECONDS) }
            phoneIsGone.countDown()

        then: 'the run ends with the outcome `FINISHED`'
            ends.poll(30, TimeUnit.SECONDS).outcome() == LampRunOutcome.FINISHED

        and: 'the last message of the conversation is the agent\'s answer'
            var conversation = lamp.conversationWithKey(new LampId.ConversationKey('thread-1')).orElseThrow()
            conversation.transcript().messages().last().text() == 'All 40 photos are sorted.'

        cleanup:
            phoneIsGone?.countDown()
            lamp?.close()
    }

    def 'A client that opens a thread during a run receives the finished messages at once, and the unfinished one from its beginning'() {
        reportInfo '''
            Let's consider a phone that loses its connection while the agent writes. The app has the
            first half of what the agent was writing. When the person opens the app again, it opens
            the thread with `GET /threads/thread-1`, and has to show the thread without a gap and
            without repeating that half.

            The server sends `RUN_STARTED` with the id of the run the agent works on, and then a
            `MESSAGES_SNAPSHOT` with every finished message. After it come the events of the message
            the agent is still writing, from that message's beginning, and then each new event.

            AG-UI clients add streamed text to a message they already have. They also keep a
            reasoning message, which holds the model's thinking, when a snapshot does not mention
            it. So the snapshot ends with the unfinished reasoning message, under its id and with an
            empty text. The app's half is replaced by the empty text, and the streamed reasoning
            fills it once. A client takes the reasoning messages of a snapshot to be all there are,
            so the snapshot has the reasoning of the earlier messages too.

            In this scenario the agent looks up trains with the tool `bash`, which is finished when
            the phone leaves, and is thinking about the result.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent pauses in the middle of its thinking until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var mayGoOn = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (prompt == 'Hello') return 'Hello. Where do you want to go?'
                agent.callTool('bash', '{"command":"search-trains Vienna"}', '09:30, 11:30')
                agent.think('The first train is faster.')
                mayGoOn.await(30, TimeUnit.SECONDS)
                agent.think(' It is cheaper too.')
                'Take the train at 09:30.'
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

        and: 'the thread `thread-1`, in which the person said "Hello" and the agent answered'
            var hello = phone.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Hello']]])
            var greeting = [id: hello.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: 'Hello. Where do you want to go?']

        and: 'the run `run-2` with "To Vienna", whose connection the phone closes after the first half of the reasoning'
            var beforeLoss = phone.send([threadId: 'thread-1', runId: 'run-2', forwardedProps: [oillamp: [keepRunning: true]],
                        messages: [[id: 'user-1', role: 'user', content: 'Hello'], greeting, [id: 'user-2', role: 'user', content: 'To Vienna']]],
                    ['Authorization': 'Bearer first-client-token']) { Map event -> event.type != 'REASONING_MESSAGE_CONTENT' }
            var reasoningId = beforeLoss.first('REASONING_MESSAGE_CONTENT').messageId

        when: 'the phone opens `thread-1`, and the agent goes on once the phone has received the first half again'
            var opened = phone.open('thread-1') { Map event ->
                if (event.type == 'REASONING_MESSAGE_CONTENT') mayGoOn.countDown()
                true
            }

        then: 'the stream begins with `RUN_STARTED` for `run-2`, and the snapshot of the messages'
            opened.status == 200
            opened.types().take(2) == ['RUN_STARTED', 'MESSAGES_SNAPSHOT']
            opened.first('RUN_STARTED') == [type: 'RUN_STARTED', threadId: 'thread-1', runId: 'run-2', protocolVersion: '1.0']

        and: 'the snapshot has the messages up to the search\'s result, and the unfinished reasoning message with an empty text'
            var messages = opened.first('MESSAGES_SNAPSHOT').messages
            messages*.role == ['user', 'reasoning', 'assistant', 'user', 'assistant', 'tool', 'reasoning']
            messages.findAll { it.role in ['user', 'assistant'] }.take(3)*.id == ['user-1', greeting.id, 'user-2']
            messages[5].content == '09:30, 11:30'
            messages[6].id == reasoningId
            messages[6].content == ''

        and: 'the search is not streamed again, the whole reasoning is streamed once, and the answer and the end of `run-2` follow'
            !opened.types().contains('TOOL_CALL_START')
            opened.all('REASONING_MESSAGE_CONTENT')*.messageId.unique() == [reasoningId]
            opened.all('REASONING_MESSAGE_CONTENT')*.delta.join() == 'The first train is faster. It is cheaper too.'
            opened.text() == 'Take the train at 09:30.'
            opened.events.last() == [type: 'RUN_FINISHED', threadId: 'thread-1', runId: 'run-2']

        cleanup:
            mayGoOn?.countDown()
            lamp?.close()
    }

    def 'A device opens a thread in which the agent waits for a client\'s tool, and answers the call in place of the first device'() {
        reportInfo '''
            A client can offer the agent tools that the client itself carries out, such as
            `pick_date`, which shows the person a calendar. When the agent calls one, the run the
            client sees ends, and lists the call in `pendingToolCallIds`. The agent waits until a
            client's next run brings the result.

            Let's consider a person who sees the calendar on their laptop, but has to leave. They
            open the thread on their phone. The server streams the call that still has no result,
            and ends with the same `pendingToolCallIds`, so the phone can show its own calendar. The
            phone sends the date, and the agent goes on.

            The calendar is still open on the laptop, where the person later picks a date too. The
            agent has its answer, so the server refuses the laptop's run with `409`. The
            conversation keeps one line.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent calls `pick_date` and books the date it is given'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                'Booked for ' + agent.callClientTool('pick_date', '{"month":"June"}').text() + '.'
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
            var pickDate = [name: 'pick_date', description: 'Shows the person a calendar, and returns the date they pick.',
                            parameters: [type: 'object', properties: [month: [type: 'string']], required: ['month']]]

        and: 'the laptop\'s run "Book a table in June", which ended with the call of `pick_date` pending'
            var onLaptop = laptop.run([threadId: 'thread-1', runId: 'run-1', tools: [pickDate],
                                       messages: [[id: 'user-1', role: 'user', content: 'Book a table in June']]])
            var call = onLaptop.first('TOOL_CALL_START')
            assert onLaptop.first('RUN_FINISHED').outcome.pendingToolCallIds == [call.toolCallId]

        when: 'the phone opens `thread-1`'
            var opened = phone.open('thread-1')

        then: 'it receives the person\'s message in the snapshot, the call as events, and the end with the call pending'
            opened.status == 200
            opened.first('MESSAGES_SNAPSHOT').messages*.id == ['user-1']
            opened.first('TOOL_CALL_START').toolCallId == call.toolCallId
            opened.all('TOOL_CALL_ARGS')*.delta.join() == '{"month":"June"}'
            opened.events.last().outcome == [type: 'success', pendingToolCallIds: [call.toolCallId]]

        when: 'the phone sends the date 2026-06-14 as the call\'s result'
            var history = [[id: 'user-1', role: 'user', content: 'Book a table in June'],
                           [id: call.parentMessageId, role: 'assistant', content: '',
                            toolCalls: [[id: call.toolCallId, type: 'function', function: [name: 'pick_date', arguments: '{"month":"June"}']]]]]
            var booked = phone.run([threadId: 'thread-1', runId: 'run-2', tools: [pickDate],
                                    messages: history + [[id: 'tool-phone', role: 'tool', toolCallId: call.toolCallId, content: '2026-06-14']]])

        then: 'the agent books that date'
            booked.text() == 'Booked for 2026-06-14.'

        when: 'the laptop sends the date 2026-06-20 as the result of the same call'
            var tooLate = laptop.run([threadId: 'thread-1', runId: 'run-3', tools: [pickDate],
                                      messages: history + [[id: 'tool-laptop', role: 'tool', toolCallId: call.toolCallId, content: '2026-06-20']]])

        then: 'the server refuses the run with `409` and the reason `already-answered`, and the conversation ends with the booking for the phone\'s date'
            tooLate.status == 409
            tooLate.headers['oillamp-refusal'] == ['already-answered']
            var conversation = lamp.conversationWithKey(new LampId.ConversationKey('thread-1')).orElseThrow()
            conversation.transcript().messages().last().text() == 'Booked for 2026-06-14.'
            conversation.entries().every { conversation.children(it.id()).size() <= 1 }

        cleanup:
            lamp?.close()
    }

    def 'A client that opens a thread without a run receives its messages and its state, and the stream ends'() {
        reportInfo '''
            Let's consider a person who plans their shopping with the agent on a laptop, and later
            opens the same thread on a phone that has never seen it. The agent has finished its
            work, so the phone only needs what the thread holds.

            The server sends every message in one `MESSAGES_SNAPSHOT`: the person's messages, the
            model's reasoning before each of the agent's messages, the agent's messages with their
            tool calls, and the results of the tools the agent ran. They have the ids under which
            the laptop received them, so the phone can send them back as the history of its own next
            run. A `STATE_SNAPSHOT` carries the thread's shared state, the JSON document that AG-UI
            lets clients and the agent edit together.

            AG-UI allows events only inside a run. So the server sends `RUN_STARTED` before the
            snapshots and `RUN_FINISHED` after them, although the agent does nothing.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent reads `fridge.txt` and puts milk on the shared shopping list'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                agent.callTool('read', '{"path":"fridge.txt"}', 'eggs, butter')
                agent.replaceSharedState('{"shopping":["milk"]}')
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
            var laptop = new AgUiClient(port, 'first-client-token')
            var phone = new AgUiClient(port, 'first-client-token')

        and: 'the thread `thread-1`, in which the laptop asked "What do I need?" and received the answer'
            var onLaptop = laptop.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'What do I need?']]])
            var calls = onLaptop.all('TOOL_CALL_START')

        when: 'the phone opens `thread-1`'
            var opened = phone.open('thread-1')

        then: 'the server sends the two snapshots between `RUN_STARTED` and `RUN_FINISHED`, and nothing else'
            opened.status == 200
            opened.types() == ['RUN_STARTED', 'MESSAGES_SNAPSHOT', 'STATE_SNAPSHOT', 'RUN_FINISHED']
            opened.first('RUN_STARTED').threadId == 'thread-1'
            opened.first('RUN_FINISHED').runId == opened.first('RUN_STARTED').runId

        and: 'the messages are the question, the calls of `read` and `replace_shared_state` with their results, the reasoning and the answer'
            var messages = opened.first('MESSAGES_SNAPSHOT').messages
            messages*.role == ['user', 'assistant', 'tool', 'assistant', 'tool', 'reasoning', 'assistant']
            messages[0].content == 'What do I need?'
            messages[1].toolCalls*.function*.name == ['read']
            new JsonSlurper().parseText(messages[1].toolCalls[0].function.arguments) == [path: 'fridge.txt']
            messages[2].content == 'eggs, butter'
            messages[3].toolCalls*.function*.name == ['replace_shared_state']
            messages[5].content == 'Thinking it over.'
            messages[6].content == 'You need milk.'

        and: 'the messages, the calls and the results have the ids the laptop received'
            messages[0].id == 'user-1'
            [messages[1], messages[3]]*.id == calls*.parentMessageId
            [messages[1], messages[3]].collectMany { it.toolCalls*.id } == calls*.toolCallId
            [messages[2], messages[4]]*.toolCallId == calls*.toolCallId
            [messages[2], messages[4]]*.id == onLaptop.all('TOOL_CALL_RESULT')*.messageId
            messages[5].id == onLaptop.first('REASONING_MESSAGE_START').messageId
            messages[6].id == onLaptop.first('TEXT_MESSAGE_START').messageId

        and: 'the state is the shopping list with milk'
            opened.first('STATE_SNAPSHOT').snapshot == [shopping: ['milk']]

        cleanup:
            lamp?.close()
    }

    def 'Several devices follow one run, and the run goes on when a device that only opened the thread leaves'() {
        reportInfo '''
            Let's consider a person who asks for a report on their laptop, and opens the thread on
            their phone and their tablet while the agent writes it. The laptop sent the run; the
            phone and the tablet opened the thread. Each receives the run's events over a connection
            of its own.

            The phone closes its connection before the report is done, and the agent then runs 20
            tools whose events the server cannot deliver to it. The phone only watched the run, so
            the run goes on, although the laptop sent it without `keepRunning`: that option is about
            the connection that sent the run. The laptop and the tablet receive the whole report.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent runs 20 tools and writes its report once the scenario releases it'
            var host = new ScenarioHost(tmp)
            var writingStarted = new CountDownLatch(1)
            var mayFinish = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                writingStarted.countDown()
                mayFinish.await(30, TimeUnit.SECONDS)
                20.times { month ->
                    agent.callTool('bash', '{"command":"read-sales ' + month + '"}', '')
                    Thread.sleep(50)
                }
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
            var laptop = new AgUiClient(port, 'first-client-token')
            var phone = new AgUiClient(port, 'first-client-token')
            var tablet = new AgUiClient(port, 'first-client-token')

        and: 'the laptop\'s run "Write the report", which the agent works on'
            var onLaptop = CompletableFuture.supplyAsync {
                laptop.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Write the report']]])
            }
            assert writingStarted.await(10, TimeUnit.SECONDS)

        when: 'the tablet opens `thread-1` and stays connected'
            var tabletHasMessages = new CountDownLatch(1)
            var onTablet = CompletableFuture.supplyAsync {
                tablet.open('thread-1') { Map event ->
                    if (event.type == 'MESSAGES_SNAPSHOT') tabletHasMessages.countDown()
                    true
                }
            }

        and: 'the phone opens `thread-1`, and closes the connection after the `MESSAGES_SNAPSHOT`'
            var onPhone = phone.open('thread-1') { Map event -> event.type != 'MESSAGES_SNAPSHOT' }

        then: 'the phone and the tablet received the person\'s message, while the agent still works'
            onPhone.first('MESSAGES_SNAPSHOT').messages*.content == ['Write the report']
            tabletHasMessages.await(10, TimeUnit.SECONDS)
            !onLaptop.isDone()

        when: 'the agent works on, after the phone has left, and finishes the report'
            mayFinish.countDown()

        then: 'the laptop and the tablet receive the report under the same message id, and the end of `run-1`'
            var sent = onLaptop.get(20, TimeUnit.SECONDS)
            var watched = onTablet.get(20, TimeUnit.SECONDS)
            sent.text() == 'Sales went up in May.'
            watched.text() == 'Sales went up in May.'
            watched.first('TEXT_MESSAGE_START').messageId == sent.first('TEXT_MESSAGE_START').messageId
            sent.events.last() == [type: 'RUN_FINISHED', threadId: 'thread-1', runId: 'run-1']
            watched.events.last() == [type: 'RUN_FINISHED', threadId: 'thread-1', runId: 'run-1']

        cleanup:
            mayFinish?.countDown()
            lamp?.close()
    }

    def 'A device stops a run that another device started, and both receive its end as cancelled'() {
        reportInfo '''
            A person starts a long task on their laptop, and notices on the way to the station that
            they asked for the wrong thing. Their phone did not start the run, so it has no
            connection it could close to stop it. It sends `POST /threads/thread-1/stop` instead.

            The server stops the run and answers `204`. Every client that receives the run's events,
            here the laptop, is told with `RUN_FINISHED` and the `outcome` `cancelled`.

            The person may press stop twice, or just as the run ends by itself. A thread without a
            run is already as the person wants it, so the server answers `204` then too.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent works on "Translate the whole library" until it is stopped'
            var host = new ScenarioHost(tmp)
            var translatingStarted = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                translatingStarted.countDown()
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
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var laptop = new AgUiClient(port, 'first-client-token')
            var phone = new AgUiClient(port, 'first-client-token')

        and: 'the laptop\'s run, sent with `keepRunning`, which the agent works on'
            var onLaptop = CompletableFuture.supplyAsync {
                laptop.run([threadId: 'thread-1', runId: 'run-1', forwardedProps: [oillamp: [keepRunning: true]],
                            messages: [[id: 'user-1', role: 'user', content: 'Translate the whole library']]])
            }
            assert translatingStarted.await(10, TimeUnit.SECONDS)

        when: 'the phone stops the run of `thread-1`'
            var stopped = phone.stop('thread-1')

        then: 'the server answers `204`, and the laptop receives the end of `run-1` with the outcome `cancelled`'
            stopped.status == 204
            onLaptop.get(20, TimeUnit.SECONDS).events.last() == [type: 'RUN_FINISHED', threadId: 'thread-1', runId: 'run-1', outcome: [type: 'cancelled']]

        when: 'the phone stops the run of `thread-1` again, although the thread has none any more'
            var stoppedAgain = phone.stop('thread-1')

        then: 'the server answers `204` again'
            stoppedAgain.status == 204

        cleanup:
            lamp?.close()
    }

    def 'A message sent into a thread while the agent works in it is refused with `409`, although no client is connected to the run'() {
        reportInfo '''
            The agent answers one message of a thread at a time, and the next message's history has
            to contain that answer. Let's consider a phone that sent "Sort my photos" with
            `keepRunning` and closed its connection. The agent then runs 20 tools, whose events
            the server cannot deliver to the phone, and is still not done. The laptop has the thread
            on its screen, does not show that the agent is busy, and sends a message too.

            No client is connected to the phone's run, but the agent still works on it. The server
            refuses the laptop's run with `409`, and the agent does not receive its message. The
            laptop can open the thread to follow the phone's run, and send its message after it.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent runs 20 tools once the phone is gone, and then holds its answer until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var prompts = new LinkedBlockingQueue<String>()
            var phoneIsGone = new CountDownLatch(1)
            var toolsAreDone = new CountDownLatch(1)
            var mayFinish = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                prompts << prompt
                phoneIsGone.await(30, TimeUnit.SECONDS)
                20.times { photo ->
                    agent.callTool('bash', '{"command":"mv photo-' + photo + '.jpg sorted/"}', '')
                    Thread.sleep(50)
                }
                toolsAreDone.countDown()
                mayFinish.await(30, TimeUnit.SECONDS)
                'Sorted.'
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
            var laptop = new AgUiClient(port, 'first-client-token')

        and: 'the phone\'s run "Sort my photos", whose connection the phone closed while the agent works on it'
            phone.send([threadId: 'thread-1', runId: 'run-1', forwardedProps: [oillamp: [keepRunning: true]],
                        messages: [[id: 'user-1', role: 'user', content: 'Sort my photos']]],
                    ['Authorization': 'Bearer first-client-token']) { Map event -> false }
            assert prompts.poll(10, TimeUnit.SECONDS) == 'Sort my photos'
            phoneIsGone.countDown()
            assert toolsAreDone.await(20, TimeUnit.SECONDS)

        when: 'the laptop sends "And my videos" in the same thread'
            var refused = laptop.run([threadId: 'thread-1', runId: 'run-2', forwardedProps: [oillamp: [refuseBusy: true]], messages: [
                    [id: 'user-1', role: 'user', content: 'Sort my photos'], [id: 'user-2', role: 'user', content: 'And my videos']]])

        then: 'the server refuses the run with `409`, and gives the reason `busy` in the header `Oillamp-Refusal`'
            refused.status == 409
            refused.headers['oillamp-refusal'] == ['busy']

        when: 'the agent finishes the phone\'s run'
            mayFinish.countDown()

        then: 'the phone\'s run ends with the outcome `FINISHED`, and the agent never received "And my videos"'
            ends.poll(20, TimeUnit.SECONDS).outcome() == LampRunOutcome.FINISHED
            prompts.isEmpty()

        cleanup:
            phoneIsGone?.countDown()
            mayFinish?.countDown()
            lamp?.close()
    }

    def 'The server lists the threads with their titles, the one written to last first, and says in which the agent works'() {
        reportInfo '''
            A chat app that starts on a new device shows the person their chats, so that they can
            pick one. The app asks for them with `GET /threads`. The server answers with a JSON
            object whose `threads` has one entry for each conversation of the agent:

            - `threadId`: the id to open the thread with.
            - `title`: the conversation's name, or its first message when it has no name.
            - `updatedAt`: when its last message was written, as an ISO 8601 timestamp.
            - `running`: whether the agent works on a run of this thread.
            - `tags`: the tags the thread was started with, an empty object when it has none, as
              `Telling_Conversations_Apart_By_Their_Tags_Spec` describes.

            In this scenario the person asked about pasta first and about trains second, and then
            went on with the pasta. The pasta thread is first in the list, because its newest
            message is newer than the trains'.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent holds its answer to "And a dessert?" until the scenario releases it'
            var host = new ScenarioHost(tmp)
            var dessertStarted = new CountDownLatch(1)
            var mayFinish = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt ->
                if (prompt == 'And a dessert?') {
                    dessertStarted.countDown()
                    mayFinish.await(30, TimeUnit.SECONDS)
                }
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
            var laptop = new AgUiClient(port, 'first-client-token')
            var phone = new AgUiClient(port, 'first-client-token')

        and: 'the laptop\'s threads `pasta-chat` and `train-chat`, with one answered message each'
            var pasta = laptop.run([threadId: 'pasta-chat', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'How long does pasta cook?']]])
            laptop.run([threadId: 'train-chat', runId: 'run-2', messages: [[id: 'user-2', role: 'user', content: 'When does the train leave?']]])

        when: 'the phone lists the threads'
            var listed = phone.threads()

        then: 'both are there, titled with their first messages, `train-chat` first, the agent works in neither, and neither has tags'
            listed*.threadId == ['train-chat', 'pasta-chat']
            listed*.title == ['When does the train leave?', 'How long does pasta cook?']
            listed*.running == [false, false]
            Instant.parse(listed[0].updatedAt) > Instant.parse(listed[1].updatedAt)
            listed*.tags == [[:], [:]]

        when: 'the laptop sends "And a dessert?" in `pasta-chat`, and the phone lists the threads while the agent works on it'
            var dessert = CompletableFuture.supplyAsync {
                laptop.run([threadId: 'pasta-chat', runId: 'run-3', messages: [
                        [id: 'user-1', role: 'user', content: 'How long does pasta cook?'],
                        [id: pasta.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: pasta.text()],
                        [id: 'user-3', role: 'user', content: 'And a dessert?']]])
            }
            assert dessertStarted.await(10, TimeUnit.SECONDS)
            var listedDuringRun = phone.threads()

        then: 'the list says that the agent works in `pasta-chat`, and not in `train-chat`'
            listedDuringRun.collectEntries { [it.threadId, it.running] } == ['pasta-chat': true, 'train-chat': false]

        when: 'the agent has answered, and the phone lists the threads again'
            mayFinish.countDown()
            dessert.get(20, TimeUnit.SECONDS)
            var listedAfterRun = phone.threads()

        then: '`pasta-chat` is first, under the title it had before'
            listedAfterRun*.threadId == ['pasta-chat', 'train-chat']
            listedAfterRun*.title == ['How long does pasta cook?', 'When does the train leave?']
            listedAfterRun*.running == [false, false]

        cleanup:
            mayFinish?.countDown()
            lamp?.close()
    }

    def 'A conversation that began in another application is listed under its conversation id, and continued over AG-UI'() {
        reportInfo '''
            AG-UI clients are not the only way to talk to a lamp's agent. A desktop application can
            embed oillamp and start conversations through the `Lamp` API. Such a conversation has no
            AG-UI thread id, unless the application gives it a key.

            The person still wants to continue it on their phone. So the server uses the
            conversation's own id as its `threadId`: in the list, to open it, and for new runs. A
            run the phone sends in that thread continues the application's conversation, and the
            agent receives the earlier messages with it. No second conversation begins.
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
            var phone = new AgUiClient(port, 'first-client-token')

        and: 'a conversation without a key, which a desktop application began with "Plan my trip to Rome"'
            lamp.prompt(LampPrompt.fresh('Plan my trip to Rome'), { LampEvent event -> }).awaitEnd()
            var conversationId = lamp.conversations().first().id().value()
            assert before.poll(5, TimeUnit.SECONDS) == []

        when: 'the phone lists the threads, and opens the only one'
            var listed = phone.threads()
            var messages = phone.open(listed.first().threadId).first('MESSAGES_SNAPSHOT').messages

        then: 'its `threadId` is the conversation\'s id, and the phone has the message and the answer'
            listed*.threadId == [conversationId]
            listed*.title == ['Plan my trip to Rome']
            messages.findAll { it.role != 'reasoning' }*.content == ['Plan my trip to Rome', 'The answer to: Plan my trip to Rome']

        when: 'the phone sends "Three days" in this thread, with the messages it received as the history'
            var answer = phone.run([threadId: conversationId, runId: 'run-1', messages: messages + [[id: 'user-1', role: 'user', content: 'Three days']]])

        then: 'the agent received the trip\'s messages as what was said before'
            answer.text() == 'The answer to: Three days'
            before.poll(5, TimeUnit.SECONDS) == ['Plan my trip to Rome', 'The answer to: Plan my trip to Rome']

        and: 'the lamp still has one conversation, which holds all four messages'
            lamp.conversations()*.id()*.value() == [conversationId]
            lamp.conversations().first().transcript().messages()*.text() ==
                    ['Plan my trip to Rome', 'The answer to: Plan my trip to Rome', 'Three days', 'The answer to: Three days']

        cleanup:
            lamp?.close()
    }

    def 'A run sent with `refuseOutdated` is refused with `409` when the client has not seen the thread\'s newest messages'() {
        reportInfo '''
            An AG-UI client sends the thread's whole history with every run, and the server puts the
            new message after the last message of that history. A history that ends earlier than the
            thread means that the person went back to an earlier message: the new message starts a
            second line there, and the newer messages stay on the first.

            A device that missed what another device wrote sends exactly the same kind of history,
            but its person did not mean to go back. Let's consider a phone that shows a thread as it
            was this morning. The person continued it on their laptop at noon, and now sends a
            message from the phone. Without more information, the server would start a second line,
            and the agent would answer without knowing what was said at noon.

            With `forwardedProps: {"oillamp": {"refuseOutdated": true}}`, the phone says that its
            message belongs at the end of the thread. The server refuses the run with `409`. The
            phone opens the thread, receives the messages it missed, and sends its message again.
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
            var phone = new AgUiClient(port, 'first-client-token')
            var laptop = new AgUiClient(port, 'first-client-token')

        and: 'the thread `thread-1`, which the phone began with "Invite Ada" and the laptop continued with "And Grace"'
            var morning = phone.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'Invite Ada']]])
            var knownToPhone = [[id: 'user-1', role: 'user', content: 'Invite Ada'],
                                [id: morning.first('TEXT_MESSAGE_START').messageId, role: 'assistant', content: morning.text()]]
            assert laptop.run([threadId: 'thread-1', runId: 'run-2', messages: knownToPhone + [[id: 'user-2', role: 'user', content: 'And Grace']]]).status == 200
            before.clear()

        when: 'the phone sends "Who is coming?" with `refuseOutdated`, and a history without the laptop\'s message'
            var question = [id: 'user-3', role: 'user', content: 'Who is coming?']
            var refused = phone.run([threadId: 'thread-1', runId: 'run-3', forwardedProps: [oillamp: [refuseOutdated: true]], messages: knownToPhone + [question]])

        then: 'the server refuses the run with `409` and the reason `outdated`, and the agent does not receive the message'
            refused.status == 409
            refused.headers['oillamp-refusal'] == ['outdated']
            before.isEmpty()

        when: 'the phone opens the thread, and sends the message again after the messages it received'
            var messages = phone.open('thread-1').first('MESSAGES_SNAPSHOT').messages
            var answer = phone.run([threadId: 'thread-1', runId: 'run-4', forwardedProps: [oillamp: [refuseOutdated: true]], messages: messages + [question]])

        then: 'the agent answers, and received the laptop\'s message as part of what was said before'
            answer.text() == 'The answer to: Who is coming?'
            before.poll(5, TimeUnit.SECONDS) == ['Invite Ada', 'The answer to: Invite Ada', 'And Grace', 'The answer to: And Grace']

        cleanup:
            lamp?.close()
    }

    def 'A thread whose id has a slash is opened under a reverse proxy\'s prefix, with the id percent-encoded'() {
        reportInfo '''
            Two things can stand around a thread's id in a request's path. A reverse proxy that
            serves several programs under one domain puts a prefix before the path, here
            `/assistant`. And the client chooses the ids of its threads, so an id can have
            characters that mean something in a path, such as the slash in `family/trip-1`. The
            client writes that slash as `%2F`, and the server reads the id back.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent answers "Have fun."'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Have fun.' } }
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

        and: 'the thread `family/trip-1`'
            assert client.run([threadId: 'family/trip-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'We go to Rome']]]).status == 200

        when: 'the client opens it with `GET /assistant/threads/family%2Ftrip-1`'
            var opened = client.request('GET', '/assistant/threads/family%2Ftrip-1', ['Authorization': 'Bearer first-client-token'])

        then: 'the server sends the messages of `family/trip-1`'
            opened.status == 200
            opened.first('RUN_STARTED').threadId == 'family/trip-1'
            opened.first('MESSAGES_SNAPSHOT').messages.findAll { it.role != 'reasoning' }*.content == ['We go to Rome', 'Have fun.']

        cleanup:
            lamp?.close()
    }

    def 'The server answers `404` to a client that #action a thread the agent has no conversation for'() {
        reportInfo '''
            A client can ask for a thread the agent does not know, such as one whose conversation
            was deleted after the client read the list. The server answers `404`, so that the app
            can tell it from a thread that has no run, and take it off its list. Here the agent has
            had no conversation at all, and the client asks for the thread `unknown-chat`.
        '''
        given: 'a lamp that serves AG-UI on this machine, whose agent has had no conversation'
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

        when: 'the client sends `#method #path`'
            var answer = new AgUiClient(port, 'first-client-token').request(method, path, ['Authorization': 'Bearer first-client-token'])

        then: 'the server answers `404`'
            answer.status == 404

        cleanup:
            lamp?.close()

        where:
            action  | method | path
            'opens' | 'GET'  | '/threads/unknown-chat'
            'stops' | 'POST' | '/threads/unknown-chat/stop'
    }

    def 'The server refuses `#method #path` #how, with #status'() {
        reportInfo '''
            The list of threads, their messages and the stop request are as private as the chat
            itself. The server takes them under the same two conditions as a run: the request
            carries a token whose SHA-256 `tokens_as_sha256` lists, and, when it comes from a web
            page, the page's origin is in `allowed_web_origins`. It refuses a request without a
            token with `401`, and one from another origin with `403`, even with a valid token.

            The thread `thread-1` exists in this scenario, and its title is "My secret plan". The
            refusal must not contain it.
        '''
        given: 'a lamp that serves AG-UI on this machine, and allows no web pages'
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

        and: 'the thread `thread-1`, which begins with "My secret plan"'
            var client = new AgUiClient(port, 'first-client-token')
            assert client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'My secret plan']]]).status == 200

        when: 'someone sends `#method #path` #how'
            var refused = client.request(method, path, headers)

        then: 'the server answers #status, without the thread\'s title'
            refused.status == status
            refused.events.isEmpty()
            !refused.text.contains('My secret plan')

        cleanup:
            lamp?.close()

        where:
            method | path                     | how                                | headers                                                                                  || status
            'GET'  | '/threads'               | 'without a token'                  | [:]                                                                                      || 401
            'GET'  | '/threads/thread-1'      | 'without a token'                  | [:]                                                                                      || 401
            'POST' | '/threads/thread-1/stop' | 'without a token'                  | [:]                                                                                      || 401
            'GET'  | '/threads'               | 'from a web page of another origin' | ['Authorization': 'Bearer first-client-token', 'Origin': 'https://elsewhere.example.org'] || 403
            'GET'  | '/threads/thread-1'      | 'from a web page of another origin' | ['Authorization': 'Bearer first-client-token', 'Origin': 'https://elsewhere.example.org'] || 403
            'POST' | '/threads/thread-1/stop' | 'from a web page of another origin' | ['Authorization': 'Bearer first-client-token', 'Origin': 'https://elsewhere.example.org'] || 403
    }
}
