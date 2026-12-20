package oillamp

import dev.cli.LampToolCall

import dev.lamp.LampClient
import dev.cli.CliCommand
import dev.lamp.Lamp
import dev.cli.LampPrompt
import dev.cli.LampEvent
import dev.cli.LampId
import dev.cli.LampAgentProgress
import dev.cli.LampSubagent
import dev.cli.LampRunOutcome
import dev.lamp.LampFailedException
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Following a run')
@Narrative('''
Following a run as it happens, and stopping it: `Lamp.prompt`, `RunProgress`, `Agent.Cancel` and
`CliCommand.Status` sent with `LampClient.run`, and on the command line `oillamp agent <dir> prompt --no-wait` and `oillamp agent <dir> cancel`.

A chat app does not wait in silence while the agent works. It hands over the question, gets back
the run that answers it, and then draws the answer as it is written, each tool as it runs, and the
end. It shows whether the agent is busy, and has a button to stop it.

The program here holds its lamp through the `Lamp` API, as a real chat app would. The stand-in pi
streams its answers the way pi does.
''')
@Subject([Lamp, OilLamp])
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Following_A_Run_Spec extends Specification {

    /// A `bash` command of 267 characters, longer than one line of a chat window.
    static final String LONG_COMMAND =
        'find ~/workspace -name "*.java" -not -path "*/build/*" -print0 ' +
        '| xargs -0 grep -n -E "TODO|FIXME" | sort -t: -k1,1 -k2,2n ' +
        '| awk -F: \'{ print $1 }\' | uniq -c | sort -rn | head -n 40 ' +
        '> ~/outbox/open-todos.txt && wc -l ~/outbox/open-todos.txt && echo "the list is ready"'

    @TempDir Path tmp
    ScenarioHost host

    Path lamp
    Lamp held
    final List<LampEvent> heard = new java.util.concurrent.CopyOnWriteArrayList<>()
    final List<String> prompts = new java.util.concurrent.CopyOnWriteArrayList<>()
    final CountDownLatch release = new CountDownLatch(1)

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
        lamp = host.lampPath()
        // Each question is saved as its run ends, as a job's run is, so that its end carries its snapshot.
        host.givenConfig(lamp, 'schema_version = 1\n[autosave]\nchat_quiet_minutes = 0\n')
        assert host.oillamp.run('at', lamp.toString()).succeeded()
        host.machine { it.agentAtWork { String prompt, agent ->
            prompts << prompt
            // Hands two tasks to subagents, one of which fails, with a third the tool describes strangely.
            if (prompt.startsWith('check everything')) {
                agent.spawnAgents('{"tasks":[{"name":"tests","task":"Run the tests."},{"name":"docs","task":"Read the docs."}]}', [
                        '[{"name":"tests","state":"running","lastTool":"","turns":0,"tokens":0},{"name":"docs","state":"waiting","lastTool":"","turns":0,"tokens":0}]',
                        '[{"name":"tests","state":"running","lastTool":"bash","turns":1,"tokens":120},{"name":"docs","state":"running","lastTool":"","turns":0,"tokens":0},{"name":"odd","state":"dancing"}]',
                        '[{"name":"tests","state":"done","lastTool":"bash","turns":2,"tokens":300},{"name":"docs","state":"failed","lastTool":"read","turns":1,"tokens":80,"error":"429 rate limited"}]'],
                        '1 of 2 subagents finished; 1 did not.')
                return 'The tests pass; the docs could not be read.'
            }
            if (prompt.startsWith('wait')) release.await()
            if (prompt.startsWith('forever')) Thread.sleep(60_000)
            if (prompt.startsWith('todos')) return '⚙ bash: ' + LONG_COMMAND + '\nThe list is in ~/outbox.'
            if (prompt.startsWith('files')) {
                Files.writeString(Lamp.agentHome(lamp).orElseThrow().resolve('workspace/list.txt'), 'a\nb\n')
                return '⚙ bash: ls ~/workspace\nThere are two files here.'
            }
            'Done: ' + prompt
        } }
        held = host.client.onEvent { heard << it }.at(CliCommand.At.of(lamp))
        assert held.awaitRunning(Duration.ofSeconds(30))
    }

    def cleanup() {
        release.countDown()
        held?.close()
    }

    def 'A program built on oillamp follows a run with `Lamp.prompt` and `RunProgress`: the answer as it is written, and each tool as it runs'() {
        reportInfo """
            Let's consider a chat app built on oillamp, which holds its lamp through oillamp's Java
            API, `Lamp`. It hands over a question with `Lamp.prompt`, which at once returns the run
            that will answer it. The events of that run reach every listener the lamp was given
            with `onEvent`, whoever asked: which conversation the run is in, each tool the agent
            calls and what the tool put out, what the model thinks, and the answer piece by piece
            until it is closed. Put together, the pieces are exactly the answer the run ends with.
        """
        when: '`Lamp.prompt` hands over "files, please", and the run finishes'
            var run = held.prompt(LampPrompt.fresh('files, please'), { LampEvent event -> }).run()
            var finished = waitFor(LampEvent.RunFinished) { it.run().id() == run.id() }

        then: 'the send came back with the run, before the run was done'
            run.prompt() == 'files, please'

        and: 'the `RunProgress` events came in the order it happened: opened, the tool, the thought, the pieces of the answer, its closing'
            var steps = progressOf(run.id())
            steps.first() instanceof LampAgentProgress.ConversationOpened
            steps.first().conversationId() == finished.conversation().orElseThrow()
            var tool = steps.find { it instanceof LampAgentProgress.ToolCallEnded }.call()
            tool.name() == 'bash'
            tool.summary() == 'ls ~/workspace'
            steps.find { it instanceof LampAgentProgress.ToolResult }.toolCallId() == tool.id()
            steps.findAll { it instanceof LampAgentProgress.ReasoningText }*.delta().join('') == 'Thinking it over.'
            steps.findAll { it instanceof LampAgentProgress.MessageFromAgentText }*.delta().join('').endsWith('There are two files here.')
            steps.last() instanceof LampAgentProgress.MessageFromAgentEnded
            steps.last().failure().isEmpty()

        and: 'the run ends with the same answer, and with a snapshot'
            finished.outcome() == LampRunOutcome.FINISHED
            finished.answer() == 'There are two files here.'
            finished.snapshot().isPresent()
    }

    def 'While the agent\'s subagents work, `SubagentsChanged` names each of them as it is, and the last one before the result says how each ended'() {
        reportInfo """
            An agent can hand parts of a task to subagents with its tool `spawn_agents`, which
            runs them in parallel and returns when all have finished. While they work, the run
            reports `SubagentsChanged` for the call, each time one of them starts, uses a tool or
            ends, so that a chat app can show who is working on what. Each names all of them as
            they are now. A subagent the tool describes in a way oillamp does not know is left out.
        """
        when: '`Lamp.prompt` hands over "check everything" to an agent that hands two tasks to subagents, one of which fails, with a third the tool describes strangely, and the run finishes'
            var run = held.prompt(LampPrompt.fresh('check everything'), { LampEvent event -> }).run()
            waitFor(LampEvent.RunFinished) { it.run().id() == run.id() }
            var steps = progressOf(run.id())
            var ended = steps.find { it instanceof LampAgentProgress.ToolCallEnded }
            var result = steps.find { it instanceof LampAgentProgress.ToolResult }
            var changes = steps.findAll { it instanceof LampAgentProgress.SubagentsChanged }

        then: 'three `SubagentsChanged` came for the `spawn_agents` call, after it was called and before its result'
            ended.call().name() == 'spawn_agents'
            changes.size() == 3
            changes.every { it.toolCallId() == ended.call().id() }
            steps.indexOf(changes.first()) > steps.indexOf(ended)
            steps.indexOf(changes.last()) < steps.indexOf(result)

        and: 'the first says "tests" runs and "docs" waits; the second leaves out the subagent it does not know'
            changes[0].subagents()*.state() == [LampSubagent.State.RUNNING, LampSubagent.State.WAITING]
            changes[1].subagents()*.name() == ['tests', 'docs']

        and: 'the last says how each ended, and the result has the report'
            changes.last().subagents().stream().toList() == [
                    new LampSubagent('tests', LampSubagent.State.DONE, 'bash', 2, 300, Optional.empty()),
                    new LampSubagent('docs', LampSubagent.State.FAILED, 'read', 1, 80, Optional.of('429 rate limited'))]
            result.text() == '1 of 2 subagents finished; 1 did not.'
    }

    def 'A tool call carries a long command whole as its `input`, and shortened as its `summary`'() {
        reportInfo """
            Let's consider a chat app built on oillamp that shows each tool the agent runs: one
            short line per tool in a list, and the whole command for a user who wants to read
            it before trusting what it printed. The `LampToolCall` of the `ToolCallEnded`
            progress, which oillamp sends while the run goes on, carries both. Its `input` is the command as the agent wrote
            it, however long. Its `summary` is worked out from the input: one line of at most
            160 characters, cut short with "…".
        """
        when: '`Lamp.prompt` hands over a question, which the agent answers by running a `bash` command of 267 characters'
            var run = held.prompt(LampPrompt.fresh('todos, please'), { LampEvent event -> }).run()
            waitFor(LampEvent.RunFinished) { it.run().id() == run.id() }

        then: 'the `input` of the closed tool call is the whole command'
            LONG_COMMAND.length() == 267
            var tool = progressOf(run.id()).find { it instanceof LampAgentProgress.ToolCallEnded }.call()
            tool.name() == 'bash'
            tool.input() == LONG_COMMAND

        and: 'its `summary` is the command\'s first 159 characters and "…"'
            tool.summary() == LONG_COMMAND.substring(0, 159) + '…'
    }

    def '`CliCommand.Status` names the run the agent works on, and the runs waiting behind it'() {
        reportInfo """
            A program built on oillamp shows whether the agent is busy, for example to mark a
            question as waiting. `CliCommand.Status`, sent with `LampClient.run`, names the run in progress and the ones queued
            behind it, and says the agent is idle once they are done.
        """
        when: '`Lamp.prompt` hands over a question the agent works on until it is let go, then a second; `CliCommand.Status` is sent while the agent works, and again once both are done'
            var first = held.prompt(LampPrompt.fresh('wait for me'), { LampEvent event -> }).run()
            waitFor(LampEvent.RunStarted) { it.run().id() == first.id() }
            var second = held.prompt(LampPrompt.fresh('then me'), { LampEvent event -> }).run()
            var busy = held.client().run(new CliCommand.Status(held.directory()))
            release.countDown()
            waitFor(LampEvent.RunFinished) { it.run().id() == second.id() }
            var idle = held.client().run(new CliCommand.Status(held.directory()))

        then: 'while it worked, the agent was busy with the first run, and the second waited'
            busy.busy()
            busy.current().map { it.run().id() } == Optional.of(first.id())
            busy.waiting()*.id() == [second.id()]
            heard.any { it instanceof LampEvent.RunQueued && it.run().id() == second.id() }

        and: 'once both were done, the agent was idle'
            !idle.busy()
    }

    def '`Agent.Cancel` stops the run in progress, and a run still waiting never reaches the agent'() {
        reportInfo """
            A program built on oillamp has a stop button that sends `Agent.Cancel` with `LampClient.run`. The session
            tells the run in progress to stop, and saves what it did until then in a snapshot, as
            for any run, with a message that says it was cancelled. Given a run's id,
            `Agent.Cancel` takes a run that still waits out of the queue, and the agent never sees
            its question. Sent when nothing runs, it throws `LampFailedException`, saying the
            agent is not working on anything.
        """
        when: 'a question the agent works on for a minute is sent, then a second; `Agent.Cancel` is sent with the second\'s id, and then without one'
            var working = held.prompt(LampPrompt.fresh('forever and ever'), { LampEvent event -> }).run()
            waitFor(LampEvent.RunStarted) { it.run().id() == working.id() }
            var waiting = held.prompt(LampPrompt.fresh('never asked'), { LampEvent event -> }).run()
            held.client().run(new CliCommand.Agent.Cancel(held.directory(), Optional.of(waiting.id())))
            held.client().run(new CliCommand.Agent.Cancel(held.directory(), Optional.empty()))
            var stopped = waitFor(LampEvent.RunFinished) { it.run().id() == working.id() }

        then: 'the waiting run ended `CANCELLED`, without the agent seeing its question'
            var skipped = heard.find { it instanceof LampEvent.RunFinished && it.run().id() == waiting.id() }
            skipped.outcome() == LampRunOutcome.CANCELLED
            !prompts.contains('never asked')

        and: 'the run in progress ended `CANCELLED`, and its snapshot says it was cancelled'
            stopped.outcome() == LampRunOutcome.CANCELLED
            stopped.snapshot().map { it.message().contains('cancelled') } == Optional.of(true)

        when: 'nothing runs any more, and `Agent.Cancel` is sent'
            held.client().run(new CliCommand.Agent.Cancel(held.directory(), Optional.empty()))

        then: 'it throws `LampFailedException`: the agent is not working on anything'
            var failed = thrown(LampFailedException)
            failed.problem().whatHappened().contains('the agent is not working on anything')
    }

    def 'From a terminal, `oillamp agent <dir> prompt --no-wait` hands over a question and `oillamp agent <dir> cancel` stops its run'() {
        reportInfo """
            Someone at a terminal, or a script, can follow and stop a run too:
            `oillamp agent <dir> prompt --no-wait` says which run will answer, and returns at once;
            `oillamp status` says which run the agent is working on; and `oillamp agent <dir> cancel` stops it.
            Cancelling again, when nothing runs, is reported as `OIL-SESSION-003`.
        """
        when: '`oillamp agent <dir> prompt --no-wait` hands over a long question, `oillamp status` and `oillamp agent <dir> cancel` are run while the agent works on it, and `oillamp agent <dir> cancel` once more after the run ended'
            var asked = host.oillamp.run('agent', lamp.toString(), 'prompt', '--no-wait', 'forever, please')
            var run = asked.events().find { it instanceof LampEvent.RunAccepted }.run()
            waitFor(LampEvent.RunStarted) { it.run().id() == run.id() }
            var status = host.oillamp.run('status', lamp.toString())
            var cancelled = host.oillamp.run('agent', lamp.toString(), 'cancel', run.id().value())
            waitFor(LampEvent.RunFinished) { it.run().id() == run.id() }
            var nothing = host.oillamp.run('agent', lamp.toString(), 'cancel')

        then: 'each command says what it did, and the second `cancel` reports `OIL-SESSION-003`'
            asked.succeeded()
            asked.console().contains('the agent answers this as ' + run.id())
            status.console().contains('working on ' + run.id())
            cancelled.succeeded()
            cancelled.console().contains('cancelled ' + run.id())
            nothing.reported('OIL-SESSION-003')
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private List<LampAgentProgress> progressOf(LampId.Run run) {
        heard.findAll { it instanceof LampEvent.RunProgress && it.run() == run }*.progress()
    }

    private <T extends LampEvent> T waitFor(Class<T> kind, Closure<Boolean> which = { true }) {
        var deadline = System.currentTimeMillis() + 60_000
        while (true) {
            var found = heard.find { kind.isInstance(it) && which(it) }
            if (found != null) return (T) found
            assert System.currentTimeMillis() < deadline : "no ${kind.simpleName} came"
            Thread.sleep(20)
        }
    }
}
