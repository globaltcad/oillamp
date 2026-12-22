package oillamp

import dev.cli.CliCommand
import dev.cli.LampId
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Finding, reopening, renaming and deleting an editor\'s sessions, over ACP')
@Narrative('''
The sessions of an editor that uses `oillamp acp` are conversations of the lamp's agent, kept in the
lamp. So they are still there when the editor starts again: it lists them with `session/list`, and
opens one with `session/load`, which sends the editor everything said in it, or with
`session/resume`, which does not. `session/set_title` and `session/delete` change them.

With `client_may_see_conversations = "all"` under `[acp]`, the lamp's other conversations, begun at a
terminal or in a chat app, are sessions too. The ones the schedule began are not listed.
''')
@Subject(CliCommand.Acp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Reopening_An_Editors_Sessions_Spec extends Specification {

    static final Map HELLO = [protocolVersion: 1, clientInfo: [name: 'zed', version: '1.0'], clientCapabilities: [:]]

    @TempDir Path tmp
    ScenarioHost host
    Lamp lamp
    AcpClient editor
    AcpClient later

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, pi ->
            if (prompt.contains('files')) pi.callTool('read', '{"path":"a.txt"}', 'alpha')
            "${pi.priorMessages().size()} before" as String
        } }
    }

    def cleanup() {
        editor?.close()
        later?.close()
        lamp?.close()
    }

    def 'An editor that starts again loads a session with everything said in it, and goes on'() {
        reportInfo """
            `session/load` sends the conversation as `session/update`s, as if it happened now, and
            is answered once all of it was sent. The next prompt goes on where the conversation
            stopped.
        """
        given: 'a session in which the person asked once, and the agent read a file, in an editor that quit'
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Read the files']]])
            editor.close()
            editor.ended.get(30, TimeUnit.SECONDS)

        when: 'the editor starts again, loads the session and sends another prompt'
            later = AcpClient.on(host, host.lampPath())
            later.request('initialize', HELLO)
            var loaded = later.request('session/load', [sessionId: session, cwd: workspace().toString(), mcpServers: []])
            var replayed = later.updates(session)
            later.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'And now?']]])

        then: 'the question, the tool call with its result, the agent\'s thinking and the answer were sent, in that order'
            loaded.result == [:]
            replayed*.sessionUpdate == ['user_message_chunk', 'tool_call', 'tool_call_update', 'agent_thought_chunk', 'agent_message_chunk']
            replayed[0].content.text == 'Read the files'
            replayed[1].locations == [[path: workspace().resolve('a.txt').toString()]]
            replayed[2].status == 'completed'
            replayed[2].content.first().content.text == '```\nalpha\n```'
            replayed[4].content.text == '0 before'

        and: 'the agent had the earlier messages with the new prompt'
            later.updates(session).drop(replayed.size()).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text.join() == '4 before'
            lamp.conversations().size() == 1
    }

    def 'A session can be resumed without its history being sent again'() {
        reportInfo """
            An editor that kept what was said in a session needs only the session itself back. It asks
            with `session/resume` instead of `session/load`.
        """
        given: 'a session with one prompt'
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Hello']]])

        when: 'another editor window resumes it and sends a prompt'
            later = AcpClient.on(host, host.lampPath())
            later.request('initialize', HELLO)
            var resumed = later.request('session/resume', [sessionId: session, cwd: workspace().toString(), mcpServers: []])
            var resent = later.updates(session)
            later.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Again']]])

        then: 'nothing was sent before the prompt, and the agent went on in the conversation'
            resumed.result == [:]
            resent.isEmpty()
            later.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text.join() == '2 before'
    }

    def 'The editor lists the sessions of the folder it has open, and those begun elsewhere in the lamp'() {
        reportInfo """
            A session belongs to the folder of the workspace it was begun in, and an editor asks for
            the sessions of the folder it has open. A conversation begun at a terminal belongs to
            the workspace itself, and is found by the id the lamp gave it. The lamp lets its
            clients see those too.
        """
        given: 'one session begun in the workspace, one in its folder `docs`, and a conversation from a terminal'
            host.givenConfig(host.lampPath(), 'schema_version = 1\n[acp]\nclient_may_see_conversations = "all"\n')
            startLamp()
            Files.createDirectories(workspace().resolve('docs'))
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var above = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            editor.request('session/prompt', [sessionId: above, prompt: [[type: 'text', text: 'From the workspace']]])
            var inDocs = editor.request('session/new', [cwd: workspace().resolve('docs').toString(), mcpServers: []]).result.sessionId
            editor.request('session/prompt', [sessionId: inDocs, prompt: [[type: 'text', text: 'From docs']]])
            lamp.prompt(LampPrompt.fresh('From a terminal'), { }).awaitEnd()
            var typed = lamp.conversations().find { it.title() == 'From a terminal' }.id().value()

        when: 'the editor lists the sessions of each folder, of all, and of a directory that is not in the workspace'
            var ofWorkspace = editor.request('session/list', [cwd: workspace().toString()]).result.sessions
            var ofDocs = editor.request('session/list', [cwd: workspace().resolve('docs').toString()]).result.sessions
            var all = editor.request('session/list', [:]).result.sessions
            var elsewhere = editor.request('session/list', [cwd: '/']).result.sessions

        then: 'each list has the sessions that belong there, with their directory and title'
            ofWorkspace*.sessionId as Set == [above, typed] as Set
            ofDocs*.sessionId == [inDocs]
            ofDocs.first().cwd == workspace().resolve('docs').toString()
            ofDocs.first().title == 'From docs'
            all*.sessionId as Set == [above, inDocs, typed] as Set
            elsewhere == []

        and: 'the one from the terminal can be loaded'
            editor.request('session/load', [sessionId: typed, cwd: workspace().toString(), mcpServers: []]).result == [:]
            editor.updates(typed).first().content.text == 'From a terminal'
    }

    def 'The editor gives a session another title'() {
        reportInfo """
            The title is the name of the lamp's conversation, so the person finds it under that name in
            the lamp's other programs too. Such a name is one line.
        """
        given: 'a session with one prompt'
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Hello']]])

        when: 'the editor sets a title with a line break in it, and then a blank one'
            var renamed = editor.request('session/set_title', [sessionId: session, title: ' The first\nsession '])
            var blank = editor.request('session/set_title', [sessionId: session, title: '  '])

        then: 'the answer is the title as the lamp keeps it, and the blank one is refused'
            renamed.result == [title: 'The first session']
            blank.error.code == -32602
            lamp.conversations().first().title() == 'The first session'
            editor.request('session/list', [:]).result.sessions.first().title == 'The first session'
    }

    def 'The editor deletes a session, but not one the agent works in'() {
        reportInfo """
            Deleting a conversation the agent works in would make its run fail. The editor is told
            to stop it first. Deleting a session that does not exist succeeds, as ACP asks.
        """
        given: 'a session the agent works in until the scenario lets it go on'
            var working = new CountDownLatch(1)
            var goOn = new CountDownLatch(1)
            host.machine { it.agentAtWork { String prompt, pi -> working.countDown(); goOn.await(); 'Done.' } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            var sent = editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Work']]])
            assert working.await(30, TimeUnit.SECONDS)

        when: 'the editor deletes the session while the agent works, again when it is done, and once more'
            var early = editor.request('session/delete', [sessionId: session])
            goOn.countDown()
            editor.answerTo(sent)
            var deleted = editor.request('session/delete', [sessionId: session])
            var again = editor.request('session/delete', [sessionId: session])

        then: 'the first is refused, the others succeed, and the conversation is gone'
            early.error.code == -32600
            deleted.result == [:]
            again.result == [:]
            lamp.conversationWithKey(new LampId.ConversationKey(session)).empty
            editor.request('session/load', [sessionId: session, cwd: workspace().toString(), mcpServers: []]).error.code == -32002

        cleanup:
            goOn.countDown()
    }

    def 'Closing a session stops the agent in it, and the session can be loaded again'() {
        reportInfo """
            Closing a session is not deleting it: the conversation stays in the lamp. Nobody sees what
            the agent does in a closed session, so its run is stopped.
        """
        given: 'a session the agent works in'
            var working = new CountDownLatch(1)
            host.machine { it.agentAtWork { String prompt, pi -> working.countDown(); Thread.sleep(60_000); 'Done.' } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            var sent = editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Work']]])
            assert working.await(30, TimeUnit.SECONDS)

        when: 'the editor closes the session, and sends another prompt for it'
            var closed = editor.request('session/close', [sessionId: session])
            var stopped = editor.answerTo(sent)
            var after = editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Hello?']]])

        then: 'the prompt was cancelled, and the session is not active until it is loaded'
            closed.result == [:]
            stopped.result == [stopReason: 'cancelled']
            after.error.code == -32002
            editor.request('session/load', [sessionId: session, cwd: workspace().toString(), mcpServers: []]).result == [:]
    }

    def 'A list of more than 100 sessions comes in pages'() {
        reportInfo """
            `session/list` answers with at most 100 sessions. The `nextCursor` it gives is what the
            editor sends as `cursor` to get those after them; the last page has none.
        """
        given: 'a lamp that lets its clients see all of its 101 conversations'
            host.givenConfig(host.lampPath(), 'schema_version = 1\n[acp]\nclient_may_see_conversations = "all"\n')
            startLamp()
            101.times { lamp.prompt(LampPrompt.fresh("Question $it".toString()), { }).awaitEnd() }
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)

        when: 'the editor asks for the sessions, and then for those after them'
            var first = editor.request('session/list', [:]).result
            var second = editor.request('session/list', [cursor: first.nextCursor]).result

        then: 'the pages have 100 sessions and one, each session once'
            first.sessions.size() == 100
            second.sessions.size() == 1
            second.nextCursor == null
            (first.sessions + second.sessions)*.sessionId.toSet().size() == 101
    }

    def 'A cursor that `session/list` did not give is refused'() {
        reportInfo """
            `session/list` answers with at most 100 sessions, and with a `nextCursor` for those after
            them. Any other text as `cursor` is an error of the editor's, and not the first page.
        """
        given: 'a running lamp, and an editor'
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)

        expect: 'wrong parameters'
            editor.request('session/list', [cursor: 'next, please']).error.code == -32602
            editor.request('session/list', [cursor: '-1']).error.code == -32602
            editor.request('session/list', [cursor: '4294967295']).error.code == -32602
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private void startLamp() {
        assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
        lamp = host.client.at(CliCommand.At.of(host.lampPath()))
        assert lamp.awaitRunning(Duration.ofSeconds(30))
    }

    private Path workspace() { Lamp.agentHome(host.lampPath()).orElseThrow().resolve('workspace') }
}
