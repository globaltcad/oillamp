package oillamp

import dev.cli.CliCommand
import com.fasterxml.jackson.databind.ObjectMapper
import dev.lamp.Lamp
import dev.cli.LampId
import dev.cli.LampAgentProgress
import dev.cli.LampEvent
import dev.lamp.LampFailedException
import dev.cli.LampMessage
import dev.cli.LampPrompt
import dev.cli.LampRunOutcome
import dev.cli.LampToolCall
import dev.cli.LampTranscript
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@Title('Keeping the messages of a run')
@Narrative('''
A chat window draws the agent's answer from the `RunProgress` events of the run while the agent
writes it. When the window opens the conversation again later, it reads it with `Lamp.conversation`
and that conversation's `transcript()`, a `LampTranscript`: the conversation's `LampMessage`s in order, each a `ToAgent`, a
`FromAgent` or a `ToolResult`. Both views identify each message by the same id, so the window can
tell which drawn message a stored one is.

- `MessageToAgent` reports the run's question, whole, with its id. The events `MessageFromAgentStarted`,
  `MessageFromAgentText`, `ReasoningText` and `MessageFromAgentEnded` carry the id of the answer they belong to. Two
  messages can have the same text and still be two messages.
- A tool call has an id of its own. `ToolCallStarted` names the call, its tool and the message that
  made it; `ToolCallArguments` carries the arguments as the agent writes them, and `ToolCallEnded`
  all of them at once. The run reports the tool's result as a `ToolResult` event, and the
  conversation stores it as a `LampMessage.ToolResult`, with an id of its own and the id of the
  call it answers.
- `LampPrompt.importing(transcript, question)` starts a new conversation that begins with the
  messages of a transcript, as what was said before. A client may also build a transcript itself
  with `LampTranscript.of`, such as from a chat it kept in another program.

The scenarios use a stand-in for the agent, which answers and calls tools as the scenario tells it
to. The examples compare tool arguments as parsed JSON values, not as text.
''')
@Subject(Lamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Keeping_Run_Messages_Spec extends Specification {

    private static final ObjectMapper JSON = new ObjectMapper()

    @TempDir Path tmp

    def 'A streamed answer keeps its message id when the conversation is read again in the next session'() {
        reportInfo '''
            A person asks "Did you check?" twice in one conversation, and the agent answers
            "I checked." both times. The chat window draws each answer as it arrives: it opens a
            message at `MessageFromAgentStarted`, adds each `MessageFromAgentText` piece to the message with the same
            `messageId`, and closes it at `MessageFromAgentEnded`. Each question is reported whole, as
            `MessageToAgent`, with its own id.

            After the lamp was stopped and started again, the window reads the conversation's
            `transcript()`. It must find four messages, two questions and two answers with the
            same texts, each under the id the window saw while the message was written. Matching
            by text would mix the two answers up, since both read "I checked.".
        '''
        given: 'a new lamp whose agent always answers "I checked."'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String question -> 'I checked.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var directory = CliCommand.At.of(host.lampPath())
            var lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the window asks "Did you check?" twice in the same conversation, recording the progress of both runs'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var record = { LampEvent event -> if (event instanceof LampEvent.RunProgress) progress << event.progress() }
            var firstEnd = lamp.prompt(LampPrompt.fresh('Did you check?'), record).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var conversationId = firstEnd.conversation().orElseThrow()
            var head = lamp.conversationHead(conversationId).orElseThrow()
            var secondEnd = lamp.prompt(LampPrompt.continueFrom(head, 'Did you check?'), record).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'both runs finished'
            firstEnd.outcome() == LampRunOutcome.FINISHED
            secondEnd.outcome() == LampRunOutcome.FINISHED

        and: 'each run reported its question, then opened an answer, four messages with an id of their own'
            var reported = progress.findAll { it instanceof LampAgentProgress.MessageToAgent || it instanceof LampAgentProgress.MessageFromAgentStarted }
            reported*.getClass() == [LampAgentProgress.MessageToAgent, LampAgentProgress.MessageFromAgentStarted,
                                     LampAgentProgress.MessageToAgent, LampAgentProgress.MessageFromAgentStarted]
            reported*.messageId().unique().size() == 4
            reported.findAll { it instanceof LampAgentProgress.MessageToAgent }*.text() == ['Did you check?', 'Did you check?']

        and: 'every piece of an answer came between its `MessageFromAgentStarted` and its `MessageFromAgentEnded`, and the pieces of each answer join to "I checked."'
            reported.findAll { it instanceof LampAgentProgress.MessageFromAgentStarted }.every { open ->
                var pieces = progress.findAll { it instanceof LampAgentProgress.MessageFromAgentText && it.messageId() == open.messageId() }
                var close = progress.find { it instanceof LampAgentProgress.MessageFromAgentEnded && it.messageId() == open.messageId() }
                close != null && !pieces.empty &&
                        progress.indexOf(open) < progress.indexOf(pieces.first()) &&
                        progress.indexOf(pieces.last()) < progress.indexOf(close) &&
                        pieces*.delta().join('') == 'I checked.'
            }

        when: 'the lamp is stopped and started again, and the window reads the transcript of the conversation'
            lamp.close()
            lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var messages = lamp.conversation(conversationId).orElseThrow().transcript().messages()

        then: 'the transcript holds the two questions and the two answers, in order, under the ids the window saw'
            messages*.getClass() == [LampMessage.ToAgent, LampMessage.FromAgent, LampMessage.ToAgent, LampMessage.FromAgent]
            messages*.text() == ['Did you check?', 'I checked.', 'Did you check?', 'I checked.']
            messages*.id() == reported*.messageId()

        cleanup:
            lamp?.close()
    }

    def 'A question keeps the message id the client gave it, and Lamp refuses an id the conversation already has'() {
        reportInfo '''
            A chat protocol has its clients choose the id of each message they send, such as
            `question-1`, and refers to messages by those ids afterwards. The client therefore
            submits its question with `withMessageId("question-1")`. The run reports the question
            under that id, and the transcript stores it under that id, so the client and Lamp
            name the same message alike.

            Ids are unique within a conversation. When the client submits a second question with
            `question-1` in the same conversation, `Lamp.prompt` refuses it with
            `OIL-CONVERSATION-003`, and the agent never receives it.
        '''
        given: 'a new lamp whose agent records each question and answers "Noted."'
            var host = new ScenarioHost(tmp)
            var questions = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String question ->
                questions << question
                'Noted.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the client submits "Remember the blue folder" with the message id `question-1`'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var noteEnd = lamp.prompt(LampPrompt.fresh('Remember the blue folder').withMessageId(new LampId.Message('question-1')), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var conversationId = noteEnd.conversation().orElseThrow()

        then: 'the run reported the question under `question-1`, and the transcript stores it under that id'
            progress.find { it instanceof LampAgentProgress.MessageToAgent }.messageId() == new LampId.Message('question-1')
            lamp.conversation(conversationId).orElseThrow().transcript().messages().first() == new LampMessage.ToAgent(new LampId.Message('question-1'), 'Remember the blue folder')

        when: 'the client submits "Forget the blue folder" in the same conversation, again with `question-1`'
            var head = lamp.conversationHead(conversationId).orElseThrow()
            lamp.prompt(LampPrompt.continueFrom(head, 'Forget the blue folder').withMessageId(new LampId.Message('question-1')), { LampEvent event -> })

        then: 'Lamp refuses it with `OIL-CONVERSATION-003`, and the agent received only the first question'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-CONVERSATION-003'
            questions == ['Remember the blue folder']

        and: 'the conversation still stands where it stood'
            lamp.conversationHead(conversationId).orElseThrow() == head

        cleanup:
            lamp?.close()
    }

    def 'Two calls of the same tool with the same arguments keep their arguments whole and their results apart'() {
        reportInfo '''
            The agent looks up the same room twice with the tool `room_lookup` and the same
            arguments, `{"path":"rooms.json","floor":2}`. The first lookup returns "Available."
            and the second "Booked.". A window that shows each result under its call must pair
            them by the tool call id, because the tool name and the arguments are the same.

            Each call is reported with `ToolCallStarted`, which names the agent's message that made
            it; `ToolCallArguments` pieces, which join to the arguments; and `ToolCallEnded` with
            the arguments whole. Each result is a `ToolResult` message with its own id, naming the
            call it answers. After the lamp was stopped and started again, the transcript holds
            the same calls, in the agent's messages, and the same results, with the same ids.
        '''
        given: 'a new lamp whose agent calls `room_lookup` twice for floor 2, with different results'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                agent.callTool('room_lookup', '{"path":"rooms.json","floor":2}', 'Available.')
                agent.callTool('room_lookup', '{"path":"rooms.json","floor":2}', 'Booked.')
                'I checked.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var directory = CliCommand.At.of(host.lampPath())
            var lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the window submits "Check room availability twice", recording the run’s progress'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var lookupEnd = lamp.prompt(LampPrompt.fresh('Check room availability twice'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var calls = progress.findAll { it instanceof LampAgentProgress.ToolCallStarted }
            var closed = progress.findAll { it instanceof LampAgentProgress.ToolCallEnded }
            var results = progress.findAll { it instanceof LampAgentProgress.ToolResult }

        then: 'the run reported two calls of `room_lookup` with different ids, each made by a message the run opened'
            lookupEnd.outcome() == LampRunOutcome.FINISHED
            calls*.toolName() == ['room_lookup', 'room_lookup']
            calls*.toolCallId().unique().size() == 2
            var answerIds = progress.findAll { it instanceof LampAgentProgress.MessageFromAgentStarted }*.messageId()
            calls.every { answerIds.contains(it.messageId()) }

        and: 'each call’s `ToolCallArguments` pieces join to the arguments in its `ToolCallEnded`, which are the path and the floor'
            closed*.call()*.id() == calls*.toolCallId()
            closed.every { close ->
                progress.findAll { it instanceof LampAgentProgress.ToolCallArguments && it.toolCallId() == close.call().id() }*.delta().join('') == close.call().argumentsJson()
            }
            closed.every { JSON.readTree(it.call().argumentsJson()) == JSON.readTree('{"path":"rooms.json","floor":2}') }

        and: 'the two results have ids of their own, answer the first and the second call, and read "Available." and "Booked."'
            results*.toolCallId() == calls*.toolCallId()
            results*.messageId().unique().size() == 2
            !results*.messageId().any { calls*.toolCallId().contains(it) }
            results*.text() == ['Available.', 'Booked.']

        when: 'the lamp is stopped and started again, and the window reads the transcript'
            lamp.close()
            lamp = host.client.at(directory)
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var messages = lamp.conversation(lookupEnd.conversation().orElseThrow()).orElseThrow().transcript().messages()
            var storedResults = messages.findAll { it instanceof LampMessage.ToolResult }

        then: 'each call is stored in the answer that made it, with its id and its arguments'
            calls.every { call ->
                var stored = messages.find { it.id() == call.messageId() }.toolCalls().find { it.id() == call.toolCallId() }
                stored.name() == 'room_lookup' &&
                        JSON.readTree(stored.argumentsJson()) == JSON.readTree('{"path":"rooms.json","floor":2}')
            }

        and: 'the stored results have the ids, the calls and the texts the run reported'
            storedResults*.id() == results*.messageId()
            storedResults*.toolCallId() == results*.toolCallId()
            storedResults*.text() == ['Available.', 'Booked.']

        cleanup:
            lamp?.close()
    }

    def 'A tool result keeps the tool’s whole output, and says when the tool failed'() {
        reportInfo '''
            The agent reads a log file of 10,000 characters with the tool `read_log`, and then calls
            `restart_service`, which fails with the error "permission denied". A window that shows
            the log must not be given a shortened copy: the `ToolResult` event and the stored
            `ToolResult` message both carry the whole output. A failed tool is marked as such with
            `failed`, so that the window can tell an error from an output that only reads like one.
        '''
        given: 'a log of 10,000 characters, and a new lamp whose agent reads it and then fails to restart a service'
            var log = ('0123456789' * 1_000)
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                agent.callTool('read_log', '{"path":"service.log"}', log)
                agent.callFailingTool('restart_service', '{"name":"web"}', 'permission denied')
                'The service could not be restarted.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'a window submits "Restart the web service", recording the run’s tool results'
            var results = new CopyOnWriteArrayList<LampAgentProgress.ToolResult>()
            var restartEnd = lamp.prompt(LampPrompt.fresh('Restart the web service'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress && event.progress() instanceof LampAgentProgress.ToolResult) results << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var stored = lamp.conversation(restartEnd.conversation().orElseThrow()).orElseThrow().transcript()
                             .messages().findAll { it instanceof LampMessage.ToolResult }

        then: 'the live result and the stored result of `read_log` hold all 10,000 characters, and are not failed'
            results[0].text() == log
            !results[0].failed()
            stored[0].text() == log
            !stored[0].failed()

        and: 'the live result and the stored result of `restart_service` hold "permission denied" and are failed'
            results[1].text() == 'permission denied'
            results[1].failed()
            stored[1].text() == 'permission denied'
            stored[1].failed()

        cleanup:
            lamp?.close()
    }

    def 'The model’s thinking streams under the id of the answer it leads to, and is stored with that answer'() {
        reportInfo '''
            Some models show what they think before they answer. A window can show that thinking
            in a collapsible box above the answer. Each piece of it arrives as a `ReasoningText`
            event carrying the id of the answer it leads to, between that answer's `MessageFromAgentStarted`
            and `MessageFromAgentEnded`. The transcript stores the thinking with that `FromAgent` as
            `reasoning`, apart from its `text`.
        '''
        given: 'a new lamp whose agent thinks "The user wants a number." before it answers "42."'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                agent.think('The user wants a number.')
                '42.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'a window submits "Pick a number", recording the run’s progress'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var numberEnd = lamp.prompt(LampPrompt.fresh('Pick a number'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var answer = progress.find { it instanceof LampAgentProgress.MessageFromAgentStarted }
            var thinking = progress.findAll { it instanceof LampAgentProgress.ReasoningText }
            var closed = progress.find { it instanceof LampAgentProgress.MessageFromAgentEnded && it.messageId() == answer.messageId() }

        then: 'every piece of thinking carries the answer’s id, comes between its opening and its closing, and the pieces join to the thought'
            thinking.every { it.messageId() == answer.messageId() }
            progress.indexOf(answer) < progress.indexOf(thinking.first())
            progress.indexOf(thinking.last()) < progress.indexOf(closed)
            thinking*.delta().join('') == 'The user wants a number.'

        and: 'the transcript stores the thinking as the answer’s `reasoning`, and "42." as its `text`'
            var stored = lamp.conversation(numberEnd.conversation().orElseThrow()).orElseThrow().transcript().messages().last()
            stored.id() == answer.messageId()
            stored.reasoning() == 'The user wants a number.'
            stored.text() == '42.'

        cleanup:
            lamp?.close()
    }

    def 'The transcript to a message reads the branch that ends there, not the branch written last'() {
        reportInfo '''
            A person plans a trip, asks the agent to plan it by train, and then, from the answer
            before the train question, asks for a plan by bus instead, with `LampPrompt.forkFrom`.
            The conversation now has two branches. The conversation's `transcript()` reads the
            branch written last, the bus branch. A window that shows the train branch asks for it
            with `transcriptTo(messageId)`, for the message id of the train answer, and receives
            the messages from the first one to that answer, without the bus question. A head or a
            conversation asked for by an id the lamp does not know is empty.
        '''
        given: 'a new lamp whose agent answers each question with "Planned: " and the question'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String question -> 'Planned: ' + question } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "Plan a trip", then "Go by train", then forks from the first answer with "Go by bus"'
            var tripEnd = lamp.prompt(LampPrompt.fresh('Plan a trip'), { LampEvent event -> }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var conversationId = tripEnd.conversation().orElseThrow()
            var afterTrip = lamp.conversationHead(conversationId).orElseThrow()
            lamp.prompt(LampPrompt.continueFrom(afterTrip, 'Go by train'), { LampEvent event -> }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var afterTrain = lamp.conversationHead(conversationId).orElseThrow()
            lamp.prompt(LampPrompt.forkFrom(afterTrip, 'Go by bus'), { LampEvent event -> }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the transcript of the conversation is the bus branch, written last'
            lamp.conversation(conversationId).orElseThrow().transcript().messages()*.text() ==
                    ['Plan a trip', 'Planned: Plan a trip', 'Go by bus', 'Planned: Go by bus']

        and: 'the transcript of the head at the train answer is the train branch'
            lamp.conversation(afterTrain.conversationId()).orElseThrow().transcriptTo(afterTrain.messageId()).messages()*.text() ==
                    ['Plan a trip', 'Planned: Plan a trip', 'Go by train', 'Planned: Go by train']

        and: 'a message id the conversation does not have, and a conversation id the lamp does not have, find nothing'
            lamp.conversationHead(conversationId, new LampId.Message('no-such-message')).isEmpty()
            lamp.conversationHead(new LampId.Conversation.Full('no-such-conversation')).isEmpty()
            lamp.conversation(new LampId.Conversation.Full('no-such-conversation')).isEmpty()

        cleanup:
            lamp?.close()
    }

    def 'A client imports a transcript as earlier history, and the agent does not carry out its tool calls again'() {
        reportInfo '''
            A client wants the agent to reason from an earlier conversation, in which it looked up
            a room twice, but keep the new work apart from it. It reads that conversation's
            `transcript()` and passes it to `LampPrompt.importing` with the new message to the
            agent, "Use the earlier result".

            The new conversation begins with the imported messages, under their ids, and the
            agent receives them as what was said before. The run reports no tool calls or results
            for the imported ones, because nothing is carried out again. The earlier conversation
            does not change.
        '''
        given: 'a new lamp whose agent looks up a room twice for the first question, and records the history it receives for the second'
            var host = new ScenarioHost(tmp)
            var historyReceived = new CopyOnWriteArrayList<List<LampMessage>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                if (question == 'Check room availability twice') {
                    agent.callTool('room_lookup', '{"path":"rooms.json","floor":2}', 'Available.')
                    agent.callTool('room_lookup', '{"path":"rooms.json","floor":2}', 'Booked.')
                } else {
                    historyReceived << agent.priorMessages().toList()
                }
                'I checked.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the client asks for the two room lookups and reads the transcript of that conversation'
            var sourceEnd = lamp.prompt(LampPrompt.fresh('Check room availability twice'), { LampEvent event -> })
                                .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var sourceId = sourceEnd.conversation().orElseThrow()
            var history = lamp.conversation(sourceId).orElseThrow().transcript()

        then: 'the transcript holds the two tool results'
            history.messages().findAll { it instanceof LampMessage.ToolResult }*.text() == ['Available.', 'Booked.']

        when: 'the client submits the transcript as history with the question "Use the earlier result", recording the run’s progress'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var importedEnd = lamp.prompt(LampPrompt.importing(history, 'Use the earlier result'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) progress << event.progress()
            }).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var importedId = importedEnd.conversation().orElseThrow()
            var importedMessages = lamp.conversation(importedId).orElseThrow().transcript().messages().toList()

        then: 'the run finished in a new conversation, and the agent received the imported messages as its history'
            importedEnd.outcome() == LampRunOutcome.FINISHED
            importedId != sourceId
            historyReceived == [history.messages().toList()]

        and: 'the new conversation begins with the imported messages and their ids, followed by the new question and its answer'
            importedMessages.take(history.messages().size()) == history.messages().toList()
            importedMessages.drop(history.messages().size())*.text() == ['Use the earlier result', 'I checked.']

        and: 'the run reported no tool call and no tool result, and the earlier conversation is unchanged'
            !progress.any { it instanceof LampAgentProgress.ToolCallStarted || it instanceof LampAgentProgress.ToolResult }
            lamp.conversation(sourceId).orElseThrow().transcript() == history

        cleanup:
            lamp?.close()
    }

    def 'A client imports a transcript it built itself, and the new conversation keeps the client’s message ids'() {
        reportInfo '''
            A web page kept a chat in the person's browser before it was connected to this lamp:
            the question `u1` "Is room 2 free?", the answer `a1`, which called `room_lookup` as
            the call `c1`, the result `t1` "Available.", and the answer `a2` "Room 2 is free.". The
            page builds a `LampTranscript` of these messages with `LampTranscript.of` and starts a
            new conversation with it and the question "Book it", which it gives the id `u2`.

            The agent receives the four messages as its history. The new conversation keeps every
            id the page chose, so that the page can go on naming the messages by its own ids. Those
            ids now belong to the new conversation: a later question with the id `u1` is refused
            with `OIL-CONVERSATION-003`, as for any id the conversation already has.
        '''
        given: 'a new lamp whose agent records the history it receives and answers "Booked."'
            var host = new ScenarioHost(tmp)
            var historyReceived = new CopyOnWriteArrayList<List<LampMessage>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                historyReceived << agent.priorMessages().toList()
                'Booked.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        and: 'the chat the page kept, as a transcript'
            var kept = LampTranscript.of(
                    new LampMessage.ToAgent(new LampId.Message('u1'), 'Is room 2 free?'),
                    new LampMessage.FromAgent(new LampId.Message('a1'), '', new LampToolCall(new LampId.ToolCall('c1'), 'room_lookup', '{"floor":2}')),
                    new LampMessage.ToolResult(new LampId.Message('t1'), new LampId.ToolCall('c1'), 'Available.', false),
                    new LampMessage.FromAgent(new LampId.Message('a2'), 'Room 2 is free.'))

        when: 'the page imports it with the question "Book it" under the id `u2`'
            var bookingEnd = lamp.prompt(LampPrompt.importing(kept, 'Book it').withMessageId(new LampId.Message('u2')), { LampEvent event -> })
                                 .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var messages = lamp.conversation(bookingEnd.conversation().orElseThrow()).orElseThrow().transcript().messages()

        then: 'the agent received the page’s messages as its history'
            bookingEnd.outcome() == LampRunOutcome.FINISHED
            historyReceived == [kept.messages().toList()]

        and: 'the conversation holds the page’s messages under their ids, then `u2` and the agent’s answer'
            messages.take(4) == kept.messages().toList()
            messages[4] == new LampMessage.ToAgent(new LampId.Message('u2'), 'Book it')
            messages[5] instanceof LampMessage.FromAgent
            messages[5].text() == 'Booked.'

        when: 'the page asks "Book room 3 too" in that conversation, giving it the imported id `u1` by mistake'
            var head = lamp.conversationHead(bookingEnd.conversation().orElseThrow()).orElseThrow()
            lamp.prompt(LampPrompt.continueFrom(head, 'Book room 3 too').withMessageId(new LampId.Message('u1')), { LampEvent event -> })

        then: 'Lamp refuses it with `OIL-CONVERSATION-003`, because the imported question has that id'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-CONVERSATION-003'
            historyReceived.size() == 1

        cleanup:
            lamp?.close()
    }

    def 'An answer names the model that wrote it, and a failed answer carries its failure apart from its text'() {
        reportInfo '''
            A chat window shows under each answer the model that wrote it, and shows an answer that
            failed with its error in red, apart from anything the model wrote before it failed.
            The `MessageFromAgentEnded` event that ends an answer carries both: `model`, as the model
            service names it, and `failure`, which is empty for an answer that is complete. The
            transcript stores the `FromAgent` with the same `model` and the same `failure`, while its
            `text` holds only what the model wrote.

            Here the agent answers "Hello." to the first question, and its model service fails with
            "The model service is overloaded." from the second question on, before the model wrote
            anything. Three consecutive failures end that run.
        '''
        given: 'a new lamp whose agent answers "Hello." the first time and fails from the second time on'
            var host = new ScenarioHost(tmp)
            var questions = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String question ->
                questions << question
                if (questions.size() >= 2) throw new IllegalStateException('The model service is overloaded.')
                'Hello.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'a window asks "Say hello" and then "Say it again", recording each `MessageFromAgentEnded`'
            var closings = new CopyOnWriteArrayList<LampAgentProgress.MessageFromAgentEnded>()
            var record = { LampEvent event ->
                if (event instanceof LampEvent.RunProgress && event.progress() instanceof LampAgentProgress.MessageFromAgentEnded) closings << event.progress()
            }
            var helloEnd = lamp.prompt(LampPrompt.fresh('Say hello'), record).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var head = lamp.conversationHead(helloEnd.conversation().orElseThrow()).orElseThrow()
            var againEnd = lamp.prompt(LampPrompt.continueFrom(head, 'Say it again'), record).completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var stored = lamp.conversation(helloEnd.conversation().orElseThrow()).orElseThrow().transcript().messages().findAll { it instanceof LampMessage.FromAgent }

        then: 'the first answer closed without a failure and named its model, and the transcript stores it with that model'
            helloEnd.outcome() == LampRunOutcome.FINISHED
            closings[0].failure().isEmpty()
            closings[0].model().isPresent()
            stored[0].id() == closings[0].messageId()
            stored[0].text() == 'Hello.'
            !stored[0].failed()
            stored[0].model() == closings[0].model()

        and: 'the second answer closed with the service’s error as its failure, and the transcript stores it with that failure and an empty text'
            againEnd.outcome() == LampRunOutcome.FAILED
            closings[1].failure().orElseThrow().contains('The model service is overloaded.')
            stored[1].id() == closings[1].messageId()
            stored[1].failure() == closings[1].failure()
            stored[1].text() == ''

        cleanup:
            lamp?.close()
    }

    def 'A transcript cannot be made when #problem'() {
        reportInfo '''
            `LampPrompt.importing` gives the agent a transcript as its history, and the agent's
            harness relies on its shape: every message has an id of its own, and every tool result
            answers exactly one call that an earlier answer made. A client that builds a transcript
            itself can get this wrong. `LampTranscript.of` checks the shape as the transcript is
            made, and throws an `IllegalArgumentException` that names the offending id, so that
            no broken transcript can reach a lamp.
        '''
        when: 'a client builds a transcript of messages in which #problem'
            LampTranscript.of(messages as LampMessage[])

        then: 'an `IllegalArgumentException` names the offending id'
            var refused = thrown(IllegalArgumentException)
            refused.message.contains(offending)

        where:
            problem                                                | offending | messages
            'two messages have the same id'                        | '"m1"'    | [new LampMessage.ToAgent(new LampId.Message('m1'), 'Hello'), new LampMessage.FromAgent(new LampId.Message('m1'), 'Hi')]
            'a tool result answers a call no answer made'          | '"c9"'    | [new LampMessage.ToAgent(new LampId.Message('m1'), 'Look it up'), new LampMessage.ToolResult(new LampId.Message('m2'), new LampId.ToolCall('c9'), 'Found.', false)]
            'a tool result comes before the answer that calls it'  | '"c1"'    | [new LampMessage.ToolResult(new LampId.Message('m1'), new LampId.ToolCall('c1'), 'Found.', false), new LampMessage.FromAgent(new LampId.Message('m2'), '', new LampToolCall(new LampId.ToolCall('c1'), 'lookup', '{}'))]
            'two tool results answer the same call'                | '"c1"'    | [new LampMessage.FromAgent(new LampId.Message('m1'), '', new LampToolCall(new LampId.ToolCall('c1'), 'lookup', '{}')), new LampMessage.ToolResult(new LampId.Message('m2'), new LampId.ToolCall('c1'), 'Found.', false), new LampMessage.ToolResult(new LampId.Message('m3'), new LampId.ToolCall('c1'), 'Found again.', false)]
            'two answers make calls with the same id'              | '"c1"'    | [new LampMessage.FromAgent(new LampId.Message('m1'), '', new LampToolCall(new LampId.ToolCall('c1'), 'lookup', '{}')), new LampMessage.FromAgent(new LampId.Message('m2'), '', new LampToolCall(new LampId.ToolCall('c1'), 'lookup', '{}'))]
    }
}
