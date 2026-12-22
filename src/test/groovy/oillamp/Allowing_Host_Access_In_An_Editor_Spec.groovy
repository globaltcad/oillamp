package oillamp

import dev.cli.CliCommand
import dev.cli.LampEvent
import dev.cli.LampPrompt
import dev.lamp.Lamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@Title('Allowing the agent a command on the computer, in the editor, over ACP')
@Narrative('''
With `host_access.guards = "allowlists_checker_user"`, oillamp asks the person before the agent runs
a command on their computer. When the run came from an editor through `oillamp acp`, the editor asks
the person, with ACP's `session/request_permission`. The question can also be answered elsewhere, as
with `oillamp agent <dir> allow <question>`; the first answer counts, and the editor is told that its
question is closed.

`env` and `bash` really run here, in a temporary directory. A stand-in model service plays the
checker, and the stand-in agent speaks MCP to the session's host-access socket, as pi does.
''')
@Subject(CliCommand.Acp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Allowing_Host_Access_In_An_Editor_Spec extends Specification {

    static final Map HELLO = [protocolVersion: 1, clientInfo: [name: 'zed', version: '1.0'], clientCapabilities: [:]]
    static final String COMMAND = 'echo built > done.txt'

    @TempDir Path tmp
    ScenarioHost host
    StandInChecker checker
    final List<LampEvent> events = new CopyOnWriteArrayList<>()
    Lamp lamp
    AcpClient editor
    Path project

    def setup() {
        host = new ScenarioHost(tmp)
        project = Files.createDirectories(host.home.resolve('project'))
        checker = new StandInChecker()
        checker.verdict = '{"decision":"allow","risk":"executing","reason":"A build in the project."}'
        host.machine { it.reallyRuns('ssh-keygen', 'env', 'bash').agentAtWork { String prompt, pi ->
            var ran = McpClient.initialized(hostAccessSocket()).withCloseable { it.call('host_bash', [command: COMMAND, cwd: '~/project']) }
            ran.isError ? 'refused' : 'allowed'
        } }
        host.givenConfig(host.lampPath(), """
            schema_version = 1
            [host_access]
            may = "read_change_run"
            guards = "allowlists_checker_user"
            read_allowlist = ["${project}"]
            change_allowlist = ["${project}"]
            checker_instructions = "You may build ~/project."
        """.stripIndent())
        lamp = host.client.onEvent { events << it }.at(CliCommand.At.of(host.lampPath()).withModelService(checker.address())
                .withModel('azure/gpt-6.1-sol').withModelKey(new CliCommand.Secret('sk-0123456789')))
        assert lamp.awaitRunning(Duration.ofSeconds(30))
        editor = AcpClient.on(host, host.lampPath())
        editor.request('initialize', HELLO)
    }

    def cleanup() {
        editor?.close()
        lamp?.close()
        checker?.close()
    }

    def 'The person #decides in the editor, and the command #happens'() {
        reportInfo """
            The question names the command in full, so that the person knows what they allow. Only
            the choice to allow is a yes: a dialog that was closed, or an answer the server does
            not know, is a no.
        """
        given: 'a session in the editor whose agent runs a command on the computer'
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            var sent = editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Build it']]])

        when: 'the editor is asked, and answers'
            var question = editor.awaitReceived { it.method == 'session/request_permission' }
            var before = Files.exists(project.resolve('done.txt'))
            editor.answer(question, [outcome: outcome])
            var answer = editor.answerTo(sent)

        then: 'the question was about the session, showed the command, and nothing ran before the answer'
            question.params.sessionId == session
            question.params.toolCall.title.contains(COMMAND)
            question.params.options*.kind == ['allow_once', 'reject_once']
            !before

        and: 'the command #happens, and the turn ends as usual'
            answer.result == [stopReason: 'end_turn']
            Files.exists(project.resolve('done.txt')) == ran
            editor.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text.join() == (ran ? 'allowed' : 'refused')

        where:
            decides             | outcome                                          || ran   | happens
            'allows it'         | [outcome: 'selected', optionId: 'allow-once']    || true  | 'runs'
            'rejects it'        | [outcome: 'selected', optionId: 'reject-once']   || false | 'does not run'
            'closes the dialog' | [outcome: 'cancelled']                           || false | 'does not run'
            'answers oddly'     | [outcome: 'maybe']                               || false | 'does not run'
    }

    def 'A question that is answered elsewhere is taken back from the editor'() {
        reportInfo """
            The person may answer in the terminal while the editor still shows the question. The
            session reports every closed question, with `QuestionClosed`, and `oillamp acp` cancels
            its request, so that the editor does not go on asking what is decided.
        """
        given: 'an editor that shows the question'
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            var sent = editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Build it']]])
            var question = editor.awaitReceived { it.method == 'session/request_permission' }

        when: 'the person allows it in the terminal'
            var asked = events.find { it instanceof LampEvent.HostAccessAsked } as LampEvent.HostAccessAsked
            assert host.oillamp.run('agent', host.lampPath().toString(), 'allow', asked.question().value()).succeeded()

        then: 'the editor\'s request is cancelled, the command runs, and the session reported the question closed once'
            editor.awaitReceived { it.method == '$/cancel_request' }.params.requestId == question.id
            editor.answerTo(sent).result == [stopReason: 'end_turn']
            Files.exists(project.resolve('done.txt'))
            events.findAll { it instanceof LampEvent.QuestionClosed } == [new LampEvent.QuestionClosed(asked.question())]
    }

    def 'Stopping the agent while the editor asks takes the question back, and nothing runs'() {
        reportInfo """
            The question is about a run that is over. An editor should answer it with `cancelled`, and
            this one does not: the agent is stopped all the same.
        """
        given: 'an editor that shows the question'
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            var sent = editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Build it']]])
            var question = editor.awaitReceived { it.method == 'session/request_permission' }

        when: 'the person stops the agent'
            editor.tell('session/cancel', [sessionId: session])

        then: 'the turn is cancelled, the question is taken back, and the command did not run'
            editor.answerTo(sent).result == [stopReason: 'cancelled']
            editor.awaitReceived { it.method == '$/cancel_request' }.params.requestId == question.id
            !Files.exists(project.resolve('done.txt'))
    }

    def 'The editor is not asked about a run it did not start'() {
        reportInfo """
            A lamp can have several programs working with its agent. The person who sent a prompt
            knows what it is for, and is asked there.
        """
        given: 'an editor with a session, so that it follows the lamp'
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'another program has the agent run a command, and answers the question itself'
            var run = lamp.prompt(LampPrompt.fresh('Build it'), { })
            LampEvent.HostAccessAsked asked = null
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (asked == null && System.nanoTime() < until) {
                asked = events.find { it instanceof LampEvent.HostAccessAsked } as LampEvent.HostAccessAsked
                Thread.sleep(20)
            }
            host.client.run(new CliCommand.Agent.Allow(host.lampPath(), asked.question()))
            run.awaitEnd()

        and: 'the person then has the agent run it from the editor, and allows that there'
            var sent = editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Build it']]])
            var question = editor.awaitReceived { it.method == 'session/request_permission' }
            editor.answer(question, [outcome: [outcome: 'selected', optionId: 'allow-once']])
            editor.answerTo(sent)

        then: 'the editor was asked once, about its own run'
            editor.received.findAll { it.method == 'session/request_permission' } == [question]
            question.params.sessionId == session
            events.count { it instanceof LampEvent.HostAccessAsked } == 2
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private Path workspace() { Lamp.agentHome(host.lampPath()).orElseThrow().resolve('workspace') }

    /** The host-access socket of the running lamp, under the short runtime directory. */
    private Path hostAccessSocket() {
        Files.list(host.runtime.resolve('oillamp')).withCloseable { lamps ->
            lamps.map { it.resolve('sockets/host/host-access.sock') }.filter { Files.exists(it) }.findFirst().orElseThrow() }
    }
}
