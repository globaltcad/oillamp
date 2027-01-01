package oillamp

import dev.cli.CliCommand
import dev.cli.LampAgentProgress
import dev.cli.LampEvent
import dev.cli.LampId
import dev.cli.LampPrompt
import dev.cli.LampRun
import dev.cli.LampTask
import dev.cli.LampRunOutcome
import dev.lamp.Lamp
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout

import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Multitasking_Spec extends Specification {

    @TempDir Path tmp

    static final Map HELLO = [protocolVersion: 1, clientInfo: [name: 'zed', version: '1.0'], clientCapabilities: [:]]
    static final String TOKEN_HASH = 'e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b'

    def 'A prompt sent with `WhileWorking.STEER` joins the run in progress and keeps the client message id'() {
        reportInfo """
            Normally a prompt waits until the agent has finished its current run. A prompt created with
            `LampPrompt.withWhileWorking(LampPrompt.WhileWorking.STEER)` for the conversation the agent
            is working in joins that run instead. `AgentRunner` hands the message to `Harness`, which
            sends pi's `steer` command, and answers the prompt with the run already in progress:
            `RunAccepted.joined` is `true` and the run id is the original run's. The steered message
            keeps the client's `LampId.Message` id in the conversation.

            The agent in this scenario holds its answer to the first prompt until the scenario releases
            it. While that run works, the scenario sends a second message for the same conversation with
            `WhileWorking.STEER` and message id `m-2`. After release, pi processes the steered message
            in the same run, and both answers appear in the conversation.
        """
        given: 'a lamp whose agent holds its answer to the first prompt until released'
            var host = new ScenarioHost(tmp)
            var started = new CountDownLatch(1)
            var release = new CountDownLatch(1)
            var prompts = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                prompts << prompt
                if (prompt == 'First') { started.countDown(); release.await(30, TimeUnit.SECONDS); return 'First answer' }
                'Second answer'
            } }
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n[autosave]\nchat_quiet_minutes = 0\n')
            var start = host.oillamp.run('at', lamp.toString())
            var api = host.client.at(CliCommand.At.of(lamp))
            var running = api.awaitRunning(Duration.ofSeconds(30))
            var conversation = new CompletableFuture<LampId.Conversation.Full>()
            var first = api.prompt(LampPrompt.fresh('First').withMessageId(new LampId.Message('m-1')), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) {
                    var progress = ((LampEvent.RunProgress) event).progress()
                    if (progress instanceof LampAgentProgress.ConversationOpened)
                        conversation.complete(((LampAgentProgress.ConversationOpened) progress).conversationId())
                }
            })
            var startedFirst = started.await(30, TimeUnit.SECONDS)

        expect: 'the session is running, and the agent has begun the first run'
            start.succeeded()
            running
            startedFirst

        when: 'the person sends a second message with `WhileWorking.STEER` and message id `m-2` into the same conversation'
            var cid = conversation.get(10, TimeUnit.SECONDS)
            var second = api.prompt(LampPrompt.in(cid, 'Second').withMessageId(new LampId.Message('m-2'))
                    .withWhileWorking(LampPrompt.WhileWorking.STEER), { })
            release.countDown()
            var firstEnd = first.awaitEnd()
            var secondEnd = second.awaitEnd()

        then: 'the second prompt reports having joined the first run, with the same run id'
            second.joined()
            second.run().id() == first.run().id()
            secondEnd.run().id() == first.run().id()
            firstEnd.outcome() == LampRunOutcome.FINISHED

        and: 'both messages and both answers are in the conversation, under the client message ids'
            prompts == ['First', 'Second']
            var stored = Lamp.conversation(lamp, cid).orElseThrow()
            stored.transcript().messages()*.text() == ['First', 'First answer', 'Second', 'Second answer']
            var ids = stored.transcript().messages()*.id()*.value()
            ids[0] == 'm-1'
            ids[2] == 'm-2'
            ids[1] != 'm-1' && ids[1] != 'm-2'

        cleanup:
            api?.close()
    }

    def 'A background task outlives the run that started it, and its end wakes the agent in the same conversation'() {
        reportInfo """
            The agent's tool `background_start` asks the session, over
            `/oillamp/sockets/host/background.sock`, to run a shell command in the background. The
            session starts it in the sandbox, detached from the run, names it `task-1`, and reports
            `LampEvent.TaskChanged` with the task `RUNNING`. The command's output goes to
            `~/.genie/tasks/task-1.log` in the agent's home.

            When the command ends and the agent is not working in the task's conversation, the
            session reports the task as `Exited` and queues a run in that conversation. The run's
            `LampRun.cause` is `Cause.TaskEnded` with the task's id, and its prompt is the session's
            notice with the end of the task's output. Such a run continues the work of the run that
            started the task, so `schedule.max_agent_runs_per_day = 0`, which stops the agent's own
            jobs, does not stop it.

            In this scenario the agent's first run starts a task that waits for the file
            `~/gate` and then prints `built`. The scenario creates the file only after that run has
            finished.
        """
        given: 'a lamp that allows the agent\'s own jobs no runs, and an agent that starts a background task for "Start the build"'
            var host = new ScenarioHost(tmp)
            var events = new CopyOnWriteArrayList<LampEvent>()
            var prompts = new CopyOnWriteArrayList<String>()
            var socket = host.runtime.resolve('oillamp/k3v7x2ab/sockets/host/background.sock')
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                prompts << prompt
                if (prompt != 'Start the build') return 'Saw the task end'
                var started = ask(socket, [op: 'start', command: 'while [ ! -f ~/gate ]; do sleep 0.1; done; echo built',
                        label: 'build', cwd: '/home/agent/workspace', toolCall: 'call-1'])
                assert started.ok
                'Started ' + started.task
            } }
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n[schedule]\nenabled = true\nmax_agent_runs_per_day = 0\n')
            var api = host.client.onEvent { events << it }.at(CliCommand.At.of(lamp))
            api.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "Start the build", and the run finishes'
            var first = api.prompt(LampPrompt.fresh('Start the build'), { }).awaitEnd()
            var cid = first.conversation().orElseThrow()

        then: 'the run finished while the task still runs'
            first.outcome() == LampRunOutcome.FINISHED
            tasksReported(events).last().state() == new LampTask.State.Running()
            with(tasksReported(events).last()) {
                id() == new LampId.Task('task-1')
                conversation() == cid
                startedIn() == first.run().id()
                toolCall() == new LampId.ToolCall('call-1')
                label() == 'build'
            }

        when: 'the task\'s command finds `~/gate` and ends'
            Files.writeString(Lamp.agentHome(lamp).orElseThrow().resolve('gate'), '')
            var woken = waitFor(events) { it instanceof LampEvent.RunFinished && it.run().cause() instanceof LampRun.Cause.TaskEnded } as LampEvent.RunFinished

        then: 'the session reports the task as exited with status 0, and its log holds what it printed'
            tasksReported(events).last().state() == new LampTask.State.Exited(0)
            Files.readString(Lamp.agentHome(lamp).orElseThrow().resolve('.genie/tasks/task-1.log')) == 'built\n'

        and: 'a run caused by the end of `task-1` told the agent in the same conversation, with the task\'s output'
            woken.run().cause() == new LampRun.Cause.TaskEnded(new LampId.Task('task-1'))
            woken.run().conversation() == Optional.of(cid)
            woken.outcome() == LampRunOutcome.FINISHED
            prompts.size() == 2
            prompts[1].startsWith('[oillamp] Background task task-1 (build) finished successfully.')
            prompts[1].contains('Last output:\nbuilt')
            Lamp.conversations(lamp).size() == 1
            Lamp.conversation(lamp, cid).orElseThrow().transcript().messages()*.text()
                    .containsAll(['Start the build', prompts[1], 'Saw the task end'])

        cleanup:
            api?.close()
    }

    def 'A background task that ends while the agent works in its conversation joins that run'() {
        reportInfo """
            When a background task ends while a run works in the conversation the task was started
            in, the session does not queue a run of its own: it steers the notice of the task's end
            into the run in progress, as a message that joins it. The agent reads the notice in the
            same run, and no run with `Cause.TaskEnded` starts.

            In this scenario the agent starts a task that prints `quick` and ends at once, then keeps
            working until the session has reported the task as exited.
        """
        given: 'an agent that starts a short background task for "Check quickly" and works on until the task has ended'
            var host = new ScenarioHost(tmp)
            var events = new CopyOnWriteArrayList<LampEvent>()
            var prompts = new CopyOnWriteArrayList<String>()
            var socket = host.runtime.resolve('oillamp/k3v7x2ab/sockets/host/background.sock')
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                prompts << prompt
                if (prompt != 'Check quickly') return 'Read the notice'
                assert ask(socket, [op: 'start', command: 'echo quick', label: '', cwd: '', toolCall: 'call-1']).ok
                assert waitUntil(30_000) { tasksReported(events).any { !it.running() } }
                'Still at it'
            } }
            var lamp = host.lampPath()
            var api = host.client.onEvent { events << it }.at(CliCommand.At.of(lamp))
            api.awaitRunning(Duration.ofSeconds(30))

        when: 'the person asks "Check quickly", and the run finishes'
            var run = api.prompt(LampPrompt.fresh('Check quickly'), { }).awaitEnd()

        then: 'the agent read the notice of `task-1`\'s end in that same run'
            run.outcome() == LampRunOutcome.FINISHED
            prompts.size() == 2
            prompts[1].startsWith('[oillamp] Background task task-1 finished successfully.')
            Lamp.conversation(lamp, run.conversation().orElseThrow()).orElseThrow().transcript().messages()*.text() ==
                    ['Check quickly', 'Still at it', prompts[1], 'Read the notice']

        and: 'no run of its own started for the task\'s end'
            Thread.sleep(500)
            events.findAll { it instanceof LampEvent.RunStarted }*.run()*.cause() == [new LampRun.Cause.Asked()]

        cleanup:
            api?.close()
    }

    def 'A program that joins while a background task runs finds it in `AgentStatus`, and `background_stop` ends it without waking the agent'() {
        reportInfo """
            `LampEvent.AgentStatus`, which `CliCommand.Status` answers and which ends the catch-up of
            a program that joins a running session, lists the background tasks that still run, so
            that a program that was not there when a task started still learns of it.

            The agent's tool `background_stop` asks the session to stop a task. The session stops
            the command with every process it started and reports the task as `Stopped`. The agent
            asked for that itself, so the session does not tell it again: no run starts.
        """
        given: 'an agent that starts a task that writes its process id to `~/server.pid` and sleeps for a minute, in its run for "Serve it"'
            var host = new ScenarioHost(tmp)
            var events = new CopyOnWriteArrayList<LampEvent>()
            var prompts = new CopyOnWriteArrayList<String>()
            var socket = host.runtime.resolve('oillamp/k3v7x2ab/sockets/host/background.sock')
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                prompts << prompt
                assert ask(socket, [op: 'start', command: 'sleep 60 & echo $! > ~/server.pid; wait', label: 'server', cwd: '', toolCall: 'call-1']).ok
                'Serving'
            } }
            var lamp = host.lampPath()
            var api = host.client.onEvent { events << it }.at(CliCommand.At.of(lamp))
            api.awaitRunning(Duration.ofSeconds(30))
            api.prompt(LampPrompt.fresh('Serve it'), { }).awaitEnd()

        when: 'a program asks the session for the agent\'s status'
            var status = host.client.run(new CliCommand.Status(lamp))

        then: 'the status lists `task-1` as running'
            status.tasks()*.id() == [new LampId.Task('task-1')]
            status.tasks()*.state() == [new LampTask.State.Running()]

        when: 'the agent calls `background_stop` for `task-1`'
            var stopped = ask(socket, [op: 'stop', task: 'task-1'])
            waitFor(events) { it instanceof LampEvent.TaskChanged && !it.task().running() }
            Thread.sleep(500)

        then: 'the session reports the task as stopped, and the process the command started has ended too'
            stopped.ok
            !ProcessHandle.of(Long.parseLong(Files.readString(Lamp.agentHome(lamp).orElseThrow().resolve('server.pid')).strip())).map { it.alive }.orElse(false)

        and: 'no run starts, and the status lists no task'
            tasksReported(events).last().state() == new LampTask.State.Stopped()
            prompts == ['Serve it']
            host.client.run(new CliCommand.Status(lamp)).tasks().isEmpty()

        cleanup:
            api?.close()
    }

    def 'The session refuses to start a background task outside a run, and names no task it does not hold'() {
        reportInfo """
            A task's end is reported in the conversation of the run that started it, so the session
            starts a task only while a run is in progress, and takes the conversation from that
            run, not from the request. A `start` request while the agent is idle is refused, and an
            `output` request for a task this session does not hold is refused too.
        """
        given: 'a running lamp whose agent is idle'
            var host = new ScenarioHost(tmp)
            var events = new CopyOnWriteArrayList<LampEvent>()
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Hello' } }
            var lamp = host.lampPath()
            var api = host.client.onEvent { events << it }.at(CliCommand.At.of(lamp))
            api.awaitRunning(Duration.ofSeconds(30))
            var socket = host.runtime.resolve('oillamp/k3v7x2ab/sockets/host/background.sock')

        when: 'the sandbox asks to start a task, and for the output of `task-7`'
            var start = ask(socket, [op: 'start', command: 'echo hi', label: '', cwd: '', toolCall: 'call-1'])
            var output = ask(socket, [op: 'output', task: 'task-7'])

        then: 'both requests are refused, and no task was reported'
            !start.ok
            start.error.contains('only be started during a run')
            !output.ok
            output.error.contains("no task called 'task-7'")
            tasksReported(events).isEmpty()

        cleanup:
            api?.close()
    }

    def 'A prompt without a client message id and one sent with `oillamp agent prompt --steer` both join the running run'() {
        reportInfo """
            Steering does not require a client-supplied message id: when `LampPrompt.messageId()` is
            empty, `Harness` and `oillamp-conversations.js` number the steered message as part of the
            run's message sequence. The command line exposes the same behavior through
            `oillamp agent <dir> prompt --in <conversation> --steer`, which sends a `LampPrompt` with
            `WhileWorking.STEER` over the control socket. With `--no-wait`, the command reports the
            accepted run and whether it joined a run already in progress.

            In this scenario the agent is still working on "First". The scenario steers "Second" through
            the `Lamp` API without a message id, then sends "Third" with `--steer --no-wait`. Both join
            the first run, and the conversation records the two prompts and their answers in send order.
        """
        given: 'a lamp whose agent holds its answer to the first prompt until released'
            var host = new ScenarioHost(tmp)
            var started = new CountDownLatch(1)
            var release = new CountDownLatch(1)
            var prompts = new CopyOnWriteArrayList<String>()
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                prompts << prompt
                if (prompt == 'First') { started.countDown(); release.await(30, TimeUnit.SECONDS); return 'First answer' }
                'Answer to ' + prompt
            } }
            var lamp = host.lampPath()
            var start = host.oillamp.run('at', lamp.toString())
            var api = host.client.at(CliCommand.At.of(lamp))
            var running = api.awaitRunning(Duration.ofSeconds(30))
            var conversation = new CompletableFuture<LampId.Conversation.Full>()
            var first = api.prompt(LampPrompt.fresh('First'), { LampEvent event ->
                if (event instanceof LampEvent.RunProgress) {
                    var progress = ((LampEvent.RunProgress) event).progress()
                    if (progress instanceof LampAgentProgress.ConversationOpened)
                        conversation.complete(((LampAgentProgress.ConversationOpened) progress).conversationId())
                }
            })
            var startedFirst = started.await(30, TimeUnit.SECONDS)

        expect: 'the session is running, and the agent has begun the first run'
            start.succeeded()
            running
            startedFirst

        when: 'a program steers "Second" without a message id, and the person sends "Third" with `--steer`'
            var cid = conversation.get(10, TimeUnit.SECONDS)
            var second = api.prompt(LampPrompt.in(cid, 'Second').withWhileWorking(LampPrompt.WhileWorking.STEER), { })
            var typed = host.oillamp.run('agent', lamp.toString(), 'prompt', '--in', cid.value(), '--steer', '--no-wait', 'Third')
            release.countDown()
            var firstEnd = first.awaitEnd()

        then: 'both prompts join the first run and are answered in it, in the order they were sent'
            second.joined()
            var accepted = typed.events().find { it instanceof LampEvent.RunAccepted } as LampEvent.RunAccepted
            accepted.joined()
            firstEnd.outcome() == LampRunOutcome.FINISHED
            prompts == ['First', 'Second', 'Third']
            Lamp.conversation(lamp, cid).orElseThrow().transcript().messages()*.text() ==
                    ['First', 'First answer', 'Second', 'Answer to Second', 'Third', 'Answer to Third']
            Lamp.conversations(lamp).size() == 1

        cleanup:
            api?.close()
    }

    def 'An editor steers a running turn over ACP, and an idle steering request can answer `promptRequired`'() {
        reportInfo """
            ACP has no base-protocol request for joining a turn in progress, so oillamp advertises the
            steering extension in the `initialize` result at `_meta.steering.supported`. The editor sends
            `_session/steering` with the same prompt content blocks as `session/prompt`. While the
            session has a working turn, `Requests.steer` sends the message with
            `WhileWorking.STEER` into that turn and answers `{"outcome":"injected"}`.

            When no turn is working, an editor can set `_meta.steering.idleBehavior` to
            `"promptRequired"`. The server then leaves the message unconsumed and answers
            `{"outcome":"promptRequired","reason":"noRunningTurn"}` instead of starting a new turn.
            The scenario checks both the injected case and the idle case on the same session.
        """
        given: 'a lamp whose agent holds its answer to the first prompt until released, and an editor with a session'
            var host = new ScenarioHost(tmp)
            var started = new CountDownLatch(1)
            var release = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                if (prompt == 'First') { started.countDown(); release.await(30, TimeUnit.SECONDS); return 'First answer' }
                'Changed answer'
            } }
            var start = host.oillamp.run('at', host.lampPath().toString())
            var api = host.client.at(CliCommand.At.of(host.lampPath()))
            var running = api.awaitRunning(Duration.ofSeconds(30))
            var editor = AcpClient.on(host, host.lampPath())
            var hello = editor.request('initialize', HELLO).result
            var session = editor.request('session/new', [cwd: Lamp.agentHome(host.lampPath()).orElseThrow().resolve('workspace').toRealPath().toString(), mcpServers: []]).result.sessionId

        expect: 'the session is running and the editor has a session with steering advertised'
            start.succeeded()
            running
            session != null
            hello._meta.steering.supported == true

        when: 'the person sends a prompt'
            var promptId = editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'First']]])

        then: 'the agent begins working on the turn'
            started.await(30, TimeUnit.SECONDS)

        when: 'while the turn works, the person steers "Second" into it'
            var steer = editor.request('_session/steering', [sessionId: session, prompt: [[type: 'text', text: 'Second']],
                    _meta: [steering: [idleBehavior: 'promptRequired']]])
            release.countDown()
            var answer = editor.answerTo(promptId)
            var text = editor.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text.join()

        then: 'the steering request is injected, and the turn ends with both answers in its updates'
            steer.result == [outcome: 'injected']
            answer.result == [stopReason: 'end_turn']
            text == 'First answerChanged answer'

        when: 'the person asks to steer while no turn is running'
            var idle = editor.request('_session/steering', [sessionId: session, prompt: [[type: 'text', text: 'Later']],
                    _meta: [steering: [idleBehavior: 'promptRequired']]])

        then: 'the server answers `promptRequired` with `noRunningTurn` and does not consume the message'
            idle.result == [outcome: 'promptRequired', reason: 'noRunningTurn']

        cleanup:
            editor?.close()
            api?.close()
    }

    def 'An AG-UI chat client steers a second message into a running thread and both streams finish under their own run ids'() {
        reportInfo """
            An AG-UI client sends one HTTP request per run. Without
            `forwardedProps.oillamp.refuseBusy`, a new user message in a thread the agent is already
            working in is not refused with `409`: the server sends it with `WhileWorking.STEER` into the
            running lamp run. The new request joins the existing `RunFeed` as another AG-UI run, with
            its own `runId` in `RUN_STARTED` and in its `RUN_FINISHED`, while the first request keeps
            streaming the same lamp run under its own `runId`. Because the message carries the client's
            `user-2` message id, the conversation keeps it under that id.

            The agent holds its answer to the first message until the scenario releases it, so the phone's
            second request arrives while the lamp run is still working. The first stream receives both
            answers; the second stream receives the steered answer. Both finish, each under its own run id.
        """
        given: 'a lamp serving AG-UI, whose agent holds its answer to the first prompt until released'
            var host = new ScenarioHost(tmp)
            var prompts = new LinkedBlockingQueue<String>()
            var started = new CountDownLatch(1)
            var release = new CountDownLatch(1)
            host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, agent ->
                prompts << prompt
                if (prompt == 'First') { started.countDown(); release.await(30, TimeUnit.SECONDS); return 'First answer' }
                'Second answer'
            } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1
                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["${TOKEN_HASH}"]
            """.stripIndent())
            var start = host.oillamp.run('at', host.lampPath().toString())
            var api = host.client.at(CliCommand.At.of(host.lampPath()))
            var running = api.awaitRunning(Duration.ofSeconds(30))
            var client = new AgUiClient(port, 'first-client-token')

        expect: 'the session and the AG-UI server are running'
            start.succeeded()
            running

        when: 'the laptop sends a run with the message "First" in `thread-1`'
            var firstFuture = CompletableFuture.supplyAsync {
                client.run([threadId: 'thread-1', runId: 'run-1', messages: [[id: 'user-1', role: 'user', content: 'First']]])
            }

        then: 'the agent receives "First" and holds its answer'
            prompts.poll(15, TimeUnit.SECONDS) == 'First'

        when: 'while that run works, the phone sends "Second" in the same thread under message id `user-2`'
            var secondFuture = CompletableFuture.supplyAsync {
                client.run([threadId: 'thread-1', runId: 'run-2',
                        messages: [[id: 'user-1', role: 'user', content: 'First'], [id: 'user-2', role: 'user', content: 'Second']]])
            }
            Thread.sleep(500)
            release.countDown()
            var first = firstFuture.get(30, TimeUnit.SECONDS)
            var second = secondFuture.get(30, TimeUnit.SECONDS)

        then: 'both requests stream the run, each under its own AG-UI run id'
            first.status == 200
            second.status == 200
            first.first('RUN_STARTED').runId == 'run-1'
            second.first('RUN_STARTED').runId == 'run-2'
            first.first('RUN_FINISHED').runId == 'run-1'
            second.first('RUN_FINISHED').runId == 'run-2'
            first.text().contains('First answer')
            first.text().contains('Second answer')
            second.text().contains('Second answer')
            prompts.poll(5, TimeUnit.SECONDS) == 'Second'
            prompts.isEmpty()

        and: 'the conversation keeps the second message under `user-2`, after the first answer, in one line'
            var stored = api.conversationWithKey(new LampId.ConversationKey('thread-1')).orElseThrow()
            stored.transcript().messages()*.text() == ['First', 'First answer', 'Second', 'Second answer']
            stored.transcript().messages()*.id()*.value().take(1) == ['user-1']
            stored.transcript().messages().find { it.text() == 'Second' }.id().value() == 'user-2'

        cleanup:
            api?.close()
    }

    private static List<LampTask> tasksReported(List<LampEvent> events) {
        events.findAll { it instanceof LampEvent.TaskChanged }*.task()
    }

    private static LampEvent waitFor(List<LampEvent> events, Closure<Boolean> wanted) {
        assert waitUntil(30_000) { events.any(wanted) }
        events.find(wanted)
    }

    private static boolean waitUntil(long millis, Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < deadline) {
            if (condition.call()) return true
            Thread.sleep(50)
        }
        return condition.call()
    }

    private static Map ask(Path socket, Map request) {
        SocketChannel.open(java.net.UnixDomainSocketAddress.of(socket)).withCloseable { channel ->
            channel.write(ByteBuffer.wrap((JsonOutput.toJson(request) + '\n').getBytes(StandardCharsets.UTF_8)))
            channel.shutdownOutput()
            var answer = new ByteArrayOutputStream()
            var buffer = ByteBuffer.allocate(8192)
            while (channel.read(buffer) >= 0) {
                answer.write(buffer.array(), 0, buffer.position())
                buffer.clear()
            }
            (Map) new JsonSlurper().parseText(answer.toString(StandardCharsets.UTF_8).readLines().first())
        }
    }
}
