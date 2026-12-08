package oillamp

import dev.cli.CliCommand
import com.fasterxml.jackson.databind.ObjectMapper
import dev.lamp.Lamp
import dev.cli.LampId
import dev.lamp.LampAgentProgress
import dev.lamp.LampClientTool
import dev.lamp.LampEvent
import dev.lamp.LampMessage
import dev.lamp.LampFailedException
import dev.lamp.LampPrompt
import dev.lamp.LampRunOutcome
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Calling tools the client provides')
@Narrative('''
Some tools can only be carried out by the program that talks to the person, not in the sandbox: a
calendar from which the person picks a date, or a button with which they approve an order. Chat
protocols such as AG-UI let the client offer such tools to the agent with each run.

A client offers them with `LampPrompt.withClientTools(answerWithin, tools…)`, each a
`LampClientTool` with a name, a description for the agent, and the JSON Schema of its arguments.
The agent can call them during that run, as it calls its own tools. When it does, the run reports
the call with `ToolCallStarted`, `ToolCallArguments` and `ToolCallEnded`, and then
`ClientToolWaiting`, and the agent waits, within its run: other runs wait behind it. Any program
connected to the session can answer the call, with `LampRunHandle.answerToolCall` or
`Lamp.answerToolCall`. The agent receives the answer as the tool's output, and the run reports it
as a `ToolResult`. When no answer comes within `answerWithin`, the agent is told so as the tool's
failed result, and goes on.

The scenarios use a stand-in for the agent, which calls the client's tools as the scenario tells it
to.
''')
@Subject(Lamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Calling_Client_Tools_Spec extends Specification {

    private static final ObjectMapper JSON = new ObjectMapper()

    @TempDir Path tmp

    def 'The agent calls a tool the chat window provides, and goes on with the answer the window gives through the run handle'() {
        reportInfo '''
            A chat window offers the agent the tool `pick_date`, which shows the person a
            calendar, and asks "Book a table in June". The agent calls `pick_date` with
            `{"month":"June"}`. The window's observer receives `ClientToolWaiting` with the call's
            id, shows the calendar, and the person picks 2026-06-14. The window answers the call
            with `answerToolCall` on its `LampRunHandle`. The agent receives "2026-06-14" as the
            tool's output and finishes with "Booked for 2026-06-14.".

            The conversation stores the call in the agent's answer and the client's answer as the
            call's `ToolResult` message, like any other tool call. A call can be answered once: a second answer
            to the same call is refused with `OIL-RUN-001`, as is an answer to a call id that the
            agent never made.
        '''
        given: 'a new lamp whose agent calls `pick_date` for June and books the date the client answers'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                var picked = agent.callClientTool('pick_date', '{"month":"June"}')
                'Booked for ' + picked.text() + '.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        and: 'the tool `pick_date`, which takes a month'
            var pickDate = new LampClientTool('pick_date', 'Shows the person a calendar, and returns the date they pick.',
                    '{"type":"object","properties":{"month":{"type":"string"}},"required":["month"]}')

        when: 'the window submits "Book a table in June" with `pick_date`, to be answered within two minutes'
            var progress = new CopyOnWriteArrayList<LampAgentProgress>()
            var waiting = new CountDownLatch(1)
            var booking = lamp.prompt(LampPrompt.fresh('Book a table in June').withClientTools(Duration.ofMinutes(2), pickDate), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) {
                    progress << event.progress()
                    if (event.progress() instanceof LampAgentProgress.ClientToolWaiting) waiting.countDown()
                }
            })

        then: 'the run reports a call of `pick_date` with the month June, and then that the agent waits for its answer'
            waiting.await(10, TimeUnit.SECONDS)
            var call = progress.find { it instanceof LampAgentProgress.ToolCallStarted }
            var closed = progress.find { it instanceof LampAgentProgress.ToolCallEnded }
            var waitingCall = progress.find { it instanceof LampAgentProgress.ClientToolWaiting }
            call.toolName() == 'pick_date'
            closed.call().id() == call.toolCallId()
            JSON.readTree(closed.call().argumentsJson()) == JSON.readTree('{"month":"June"}')
            waitingCall.toolCallId() == call.toolCallId()
            waitingCall.toolName() == 'pick_date'
            progress.indexOf(closed) < progress.indexOf(waitingCall)

        when: 'the window answers the call with "2026-06-14" through its handle'
            booking.answerToolCall(call.toolCallId(), '2026-06-14', false)
            var bookingEnd = booking.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run reported the answer as the call’s `ToolResult`, and the agent finished with the picked date'
            var result = progress.find { it instanceof LampAgentProgress.ToolResult }
            result.toolCallId() == call.toolCallId()
            result.text() == '2026-06-14'
            !result.failed()
            bookingEnd.outcome() == LampRunOutcome.FINISHED
            bookingEnd.answer() == 'Booked for 2026-06-14.'

        and: 'the conversation stores the call in the agent’s message, and the answer as its `ToolResult` message'
            var messages = lamp.conversation(bookingEnd.conversation().orElseThrow()).orElseThrow().transcript().messages()
            messages.find { it.id() == call.messageId() }.toolCalls()*.id() == [call.toolCallId()]
            var stored = messages.find { it instanceof LampMessage.ToolResult }
            stored.id() == result.messageId()
            stored.toolCallId() == call.toolCallId()
            stored.text() == '2026-06-14'

        when: 'the window answers the same call a second time'
            booking.answerToolCall(call.toolCallId(), '2026-06-15', false)

        then: 'Lamp refuses it with `OIL-RUN-001`'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-RUN-001'

        when: 'the window answers a call id the agent never made'
            lamp.answerToolCall(new LampId.ToolCall('no-such-call'), '2026-06-14', false)

        then: 'Lamp refuses that with `OIL-RUN-001` too'
            var refusedUnknown = thrown(LampFailedException)
            refusedUnknown.problem().code().value() == 'OIL-RUN-001'

        cleanup:
            lamp?.close()
    }

    def 'A program that joins while a tool call waits finds the call in the `CliCommand.Status` answer, and answers it as failed'() {
        reportInfo '''
            A chat protocol may end its own request when the agent calls a client tool, and carry
            the client's answer in a later request. A server for that protocol may then answer
            from another program than the one that submitted the run, for example after the
            server was restarted. That program joins the session after the `ClientToolWaiting`
            event was reported, so it never received it. It finds the waiting call in
            the `current` run of the `AgentStatus` that `CliCommand.Status` answers, and answers it with `Lamp.answerToolCall`.
            The `AgentStatus` event the session sends a program as it joins names the call too.

            Here the agent asks the client to confirm order 1042 with `confirm_order`, and the
            person declines. The second program answers "The person declined." with `failed` set,
            so that the agent receives the answer as the tool's error, not as its output.
        '''
        given: 'a new lamp whose agent asks the client to confirm order 1042, and says what the client answered'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                var confirmation = agent.callClientTool('confirm_order', '{"order":1042}')
                (confirmation.failed() ? 'Not shipped: ' : 'Shipped: ') + confirmation.text()
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the first program submits "Ship order 1042" with the tool `confirm_order`, and the agent calls it'
            var confirmOrder = new LampClientTool('confirm_order', 'Asks the person to approve an order.',
                    '{"type":"object","properties":{"order":{"type":"integer"}}}')
            var waiting = new CountDownLatch(1)
            var shipping = lamp.prompt(LampPrompt.fresh('Ship order 1042').withClientTools(Duration.ofMinutes(2), confirmOrder), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress && event.progress() instanceof LampAgentProgress.ClientToolWaiting) waiting.countDown()
            })
            assert waiting.await(10, TimeUnit.SECONDS)

        and: 'a second program joins the session, hearing the session’s events, and reads the agent’s status'
            var heard = new LinkedBlockingQueue<LampEvent>()
            var joined = Lamp.at(host.lampPath()).launchedBy(host.launcher).onEvent { heard << it }.join()
            assert joined.awaitRunning(Duration.ofSeconds(10))
            var status = joined.client().run(new CliCommand.Status(joined.directory()))
            LampEvent caughtUp = null
            while (!(caughtUp instanceof LampEvent.AgentStatus) && (caughtUp = heard.poll(10, TimeUnit.SECONDS)) != null) { }

        then: 'the status names the submitted run as current, and its call of `confirm_order` as waiting'
            status.current().orElseThrow().run().id() == shipping.run().id()
            status.current().orElseThrow().toolCallWaiting().orElseThrow().toolName() == 'confirm_order'

        and: 'so does the status the session sent the second program as it joined'
            caughtUp.current().orElseThrow().toolCallWaiting().orElseThrow().toolName() == 'confirm_order'

        when: 'the second program answers the call with "The person declined." as a failed result'
            joined.answerToolCall(status.current().orElseThrow().toolCallWaiting().orElseThrow().toolCallId(), 'The person declined.', true)
            var shippingEnd = shipping.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the agent received the answer as the tool’s error, finished, and the status names no waiting call any more'
            shippingEnd.outcome() == LampRunOutcome.FINISHED
            shippingEnd.answer() == 'Not shipped: The person declined.'
            joined.client().run(new CliCommand.Status(joined.directory())).current().flatMap { it.toolCallWaiting() }.isEmpty()

        and: 'the conversation stores the result as failed'
            var stored = lamp.conversation(shippingEnd.conversation().orElseThrow()).orElseThrow().transcript().messages().find { it instanceof LampMessage.ToolResult }
            stored.text() == 'The person declined.'
            stored.failed()

        cleanup:
            joined?.close()
            lamp?.close()
    }

    def 'Without an answer in time, the agent receives a failed tool result and finishes its run'() {
        reportInfo '''
            A chat window offers `pick_date` and allows two seconds for an answer. The person has
            closed the window, so no answer comes. The agent must not wait for ever, keeping every
            other question in the queue: after two seconds it receives a failed result that says
            the client did not answer, and goes on. The run reports that result as a failed
            `ToolResult`, and the call can no longer be answered.
        '''
        given: 'a new lamp, whose clock runs as a real one does, and whose agent calls `pick_date` and says whether it got a date'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').clockRuns().agentAtWork { String question, agent ->
                var picked = agent.callClientTool('pick_date', '{"month":"June"}')
                picked.failed() ? 'No date was picked.' : 'Booked for ' + picked.text() + '.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'a window submits "Book a table in June" with `pick_date`, to be answered within two seconds, and never answers'
            var pickDate = new LampClientTool('pick_date', 'Shows the person a calendar.', '{"type":"object"}')
            var results = new CopyOnWriteArrayList<LampAgentProgress.ToolResult>()
            var booking = lamp.prompt(LampPrompt.fresh('Book a table in June').withClientTools(Duration.ofSeconds(2), pickDate), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress && event.progress() instanceof LampAgentProgress.ToolResult) results << event.progress()
            })
            var bookingEnd = booking.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run reported one failed `ToolResult` that says the client did not answer, and the agent finished without a date'
            results.size() == 1
            results[0].failed()
            results[0].text().contains('did not answer')
            bookingEnd.outcome() == LampRunOutcome.FINISHED
            bookingEnd.answer() == 'No date was picked.'

        when: 'the window answers the call late'
            booking.answerToolCall(results[0].toolCallId(), '2026-06-14', false)

        then: 'Lamp refuses it with `OIL-RUN-001`'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-RUN-001'

        cleanup:
            lamp?.close()
    }

    def 'Client tools are offered to the agent for the one run that brought them'() {
        reportInfo '''
            A client's tools exist only while that client is there to carry them out. A chat
            window offers `pick_date` with its first question, and asks a second question in the
            same conversation without offering any tool. The agent is offered `pick_date` in the
            first run only.
        '''
        given: 'a new lamp whose agent records the names of the client tools it is offered in each run'
            var host = new ScenarioHost(tmp)
            var offered = new CopyOnWriteArrayList<List<String>>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                offered << agent.clientTools()*.name()
                'Noted.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'the window asks "Plan a dinner" with `pick_date`, then "Plan a lunch" in the same conversation without tools'
            var pickDate = new LampClientTool('pick_date', 'Shows the person a calendar.', '{"type":"object"}')
            var dinnerEnd = lamp.prompt(LampPrompt.fresh('Plan a dinner').withClientTools(Duration.ofMinutes(2), pickDate), { LampEvent event -> })
                                .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)
            var head = lamp.conversationHead(dinnerEnd.conversation().orElseThrow()).orElseThrow()
            lamp.prompt(LampPrompt.continueFrom(head, 'Plan a lunch'), { LampEvent event -> })
                .completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the agent was offered `pick_date` in the first run and no client tool in the second'
            offered == [['pick_date'], []]

        cleanup:
            lamp?.close()
    }

    def 'Lamp refuses a client tool that has the name of one of the agent’s own tools'() {
        reportInfo '''
            The agent already has tools of its own in the sandbox, such as `bash`. A client tool
            with the same name would leave it unclear which of the two the agent calls, and a call
            meant for the sandbox could reach the client, or the other way round. `Lamp.prompt`
            therefore refuses a client tool named `bash` with `OIL-RUN-002`, and the question
            never reaches the agent.
        '''
        given: 'a new lamp whose agent records each question'
            var host = new ScenarioHost(tmp)
            var questions = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String question ->
                questions << question
                'Done.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'a client submits "List the files" with a client tool named `bash`'
            var observed = new CopyOnWriteArrayList<LampEvent>()
            var clientBash = new LampClientTool('bash', 'Runs a command in the browser.', '{"type":"object"}')
            lamp.prompt(LampPrompt.fresh('List the files').withClientTools(Duration.ofMinutes(2), clientBash), { LampEvent event -> observed << event })

        then: 'Lamp refuses it with `OIL-RUN-002`, the observer received nothing, and the agent never saw the question'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-RUN-002'
            observed.isEmpty()
            questions.isEmpty()

        cleanup:
            lamp?.close()
    }

    def 'Cancelling a run whose tool call waits for the client ends it as `CANCELLED`, and the call can no longer be answered'() {
        reportInfo '''
            The agent waits for the person to pick a date with the client tool `pick_date`, and
            the person presses the window's stop button instead. The window calls `cancel()` on the
            run's `LampRunHandle`. The run ends as `CANCELLED` without waiting for its two minutes
            to pass, and an answer that arrives afterwards is refused with `OIL-RUN-001`.
        '''
        given: 'a new lamp whose agent calls `pick_date`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String question, agent ->
                var picked = agent.callClientTool('pick_date', '{"month":"June"}')
                'Booked for ' + picked.text() + '.'
            } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            var lamp = Lamp.at(host.lampPath()).launchedBy(host.launcher).start()
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'a window submits "Book a table in June" with `pick_date`, and cancels the run while the agent waits'
            var pickDate = new LampClientTool('pick_date', 'Shows the person a calendar.', '{"type":"object"}')
            var waits = new CopyOnWriteArrayList<LampAgentProgress.ClientToolWaiting>()
            var waiting = new CountDownLatch(1)
            var booking = lamp.prompt(LampPrompt.fresh('Book a table in June').withClientTools(Duration.ofMinutes(2), pickDate), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress && event.progress() instanceof LampAgentProgress.ClientToolWaiting) {
                    waits << event.progress()
                    waiting.countDown()
                }
            })
            assert waiting.await(10, TimeUnit.SECONDS)
            booking.cancel()
            var bookingEnd = booking.completion().toCompletableFuture().get(15, TimeUnit.SECONDS)

        then: 'the run ended as `CANCELLED`'
            bookingEnd.outcome() == LampRunOutcome.CANCELLED

        when: 'the window answers the call afterwards'
            booking.answerToolCall(waits[0].toolCallId(), '2026-06-14', false)

        then: 'Lamp refuses it with `OIL-RUN-001`'
            var refused = thrown(LampFailedException)
            refused.problem().code().value() == 'OIL-RUN-001'

        cleanup:
            lamp?.close()
    }
}
