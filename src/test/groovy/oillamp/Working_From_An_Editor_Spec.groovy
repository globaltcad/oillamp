package oillamp

import dev.cli.CliCommand
import dev.cli.LampExitStatus
import dev.cli.LampId
import dev.cli.LampMessage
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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Working with a lamp\'s agent from an editor, over ACP')
@Narrative('''
An editor that speaks the Agent Client Protocol (ACP), such as Zed, starts its agents itself, and
exchanges JSON-RPC messages with them over standard input and output, one on a line. `oillamp acp
<dir>` is such an agent: it passes what the person writes in the editor on to the agent of the
running lamp, and reports back what that agent says and does.

The agent works in a sandbox, where the project the person has open is `/home/agent/workspace`. So
`oillamp acp` translates the paths ACP has fields for, and tells the agent about the paths the
person may write in plain text.

```
 editor                       oillamp acp <dir>              the lamp's session
 ──────                       ─────────────────              ──────────────────
 session/prompt    ───────▶   the prompt, with its   ─────▶  the agent, in its sandbox
                              paths translated
 session/update    ◀───────   text, tool calls,      ◀─────  the run's events
                              paths translated back
 the answer        ◀───────   why the agent stopped  ◀─────  the run's end
```

The engine and the command run in this JVM against the simulated machine. `AcpClient` plays the
editor, over real pipes, and a stand-in plays the agent.
''')
@Subject(CliCommand.Acp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Working_From_An_Editor_Spec extends Specification {

    static final Map HELLO = [protocolVersion: 1, clientInfo: [name: 'zed', version: '1.0'], clientCapabilities: [:]]

    @TempDir Path tmp
    ScenarioHost host
    Lamp lamp
    AcpClient editor

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
    }

    def cleanup() {
        editor?.close()
        lamp?.close()
    }

    def 'A person asks the agent something in the editor, and sees its thinking, its tool calls and its answer'() {
        reportInfo """
            The editor introduces itself with `initialize`, begins a session with `session/new`
            in the directory it has open, and sends what the person wrote with `session/prompt`.
            While the agent works, the editor gets a `session/update` for each thing the agent
            does, and once it is done, the answer to `session/prompt`, with `end_turn`.

            The session is a conversation of the lamp's agent, with the session's id as its key,
            so every other program that uses the lamp finds it too.
        """
        given: 'a running lamp whose agent thinks, lists its files and answers'
            host.machine { it.agentAtWork { String prompt, pi ->
                pi.think('A look at the files first.')
                pi.callTool('bash', '{"command":"ls"}', 'README.md')
                'There is one file, `README.md`.'
            } }
            startLamp()

        when: 'the editor begins a session in the lamp\'s workspace and sends the person\'s question'
            editor = AcpClient.on(host, host.lampPath())
            var hello = editor.request('initialize', HELLO).result
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            var answer = editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'What is here?']]])
            var updates = editor.updates(session)

        then: 'the agent speaks ACP 1, and says that the turn ended'
            hello.protocolVersion == 1
            hello.agentInfo.name == 'oillamp'
            answer.result == [stopReason: 'end_turn']

        and: 'the thinking, the tool call from its start to its result, and the answer were reported before that'
            updates.findAll { it.sessionUpdate == 'agent_thought_chunk' }.first().content.text == 'A look at the files first.'
            updates.findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text.join() == 'There is one file, `README.md`.'
            var ofTheCall = updates.findAll { it.sessionUpdate in ['tool_call', 'tool_call_update'] }
            ofTheCall*.toolCallId.toSet().size() == 1
            ofTheCall*.status == ['pending', 'in_progress', 'completed']
            ofTheCall.first().sessionUpdate == 'tool_call'
            ofTheCall[1].title == 'ls'
            ofTheCall[1].kind == 'execute'
            ofTheCall.last().content.first().content.text == '```\nREADME.md\n```'

        and: 'the conversation has the session\'s id as its key, and the editor\'s name'
            var conversation = lamp.conversationWithKey(new LampId.ConversationKey(session)).orElseThrow()
            conversation.transcript().messages().first().text() == 'What is here?'
            conversation.tags().get('client') == Optional.of('zed')

        and: 'every line on standard output is a JSON-RPC message, since the editor could read nothing else'
            editor.lines.every { new groovy.json.JsonSlurper().parseText(it).jsonrpc == '2.0' }
    }

    def 'While subagents work, their tool call says how far each of them is'() {
        reportInfo """
            With its tool `spawn_agents`, the agent hands parts of a task to subagents. That can take
            minutes, in which the editor would show one running tool call and nothing else. So the
            call's content has a line for each subagent, which changes as they go on. The reports of
            the subagents replace the lines in the end.
        """
        given: 'an agent that hands work to two subagents, of which one waits first, and fails'
            host.machine { it.agentAtWork { String prompt, pi ->
                pi.spawnAgents('{"tasks":[{"name":"tests","task":"Run them."},{"name":"docs","task":"Read them."}]}', [
                        '[{"name":"tests","state":"running","lastTool":"bash","turns":1,"tokens":100},{"name":"docs","state":"waiting","lastTool":"","turns":0,"tokens":0}]',
                        '[{"name":"tests","state":"done","lastTool":"bash","turns":2,"tokens":300},{"name":"docs","state":"failed","lastTool":"read","turns":1,"tokens":80,"error":"429 rate limited"}]',
                ], { }, '1 of 2 subagents finished; 1 did not.')
                'Done.'
            } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the person has it check everything'
            editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Check everything']]])
            var withContent = editor.updates(session).findAll { it.sessionUpdate == 'tool_call_update' && it.content }

        then: 'the one call had a line for each subagent, then how they ended, and last their reports'
            withContent*.toolCallId.toSet().size() == 1
            withContent*.status == ['in_progress', 'in_progress', 'completed']
            withContent*.content*.first()*.content*.text == [
                    '```\ntests: running, 1 turn, last used bash\ndocs: waiting for a free place\n```',
                    '```\ntests: done, 2 turns\ndocs: failed, 1 turn (429 rate limited)\n```',
                    '```\n1 of 2 subagents finished; 1 did not.\n```']
    }

    def 'A second message in the same session goes on in the same conversation'() {
        reportInfo """
            The conversation begins with the first message of a session. The agent is given the
            earlier messages with the next one, so the person can refer to them.
        """
        given: 'an agent that says how many messages came before, and a session in the editor'
            host.machine { it.agentAtWork { String prompt, pi -> "${pi.priorMessages().size()} before" as String } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the person sends two messages, one after the other'
            editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'One']]])
            editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Two']]])

        then: 'the second one had the first and its answer before it, in the lamp\'s one conversation'
            editor.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text.join('') == '0 before2 before'
            lamp.conversations().size() == 1
    }

    def 'Stopping the agent in the editor ends the turn with `cancelled`, and the session goes on'() {
        reportInfo """
            `session/cancel` is a notification, which has no answer of its own. ACP wants the
            stopped `session/prompt` answered with the stop reason `cancelled`, not with an error,
            which the editor would show the person as a failure.
        """
        given: 'an agent that works until it is stopped, when asked to wait'
            var working = new CountDownLatch(1)
            host.machine { it.agentAtWork { String prompt, pi ->
                if (prompt.contains('wait')) { working.countDown(); Thread.sleep(60_000) }
                'Done.'
            } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the person stops the agent while it works, and then asks something else'
            var waiting = editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Please wait']]])
            assert working.await(30, TimeUnit.SECONDS)
            editor.tell('session/cancel', [sessionId: session])
            var stopped = editor.answerTo(waiting)
            var next = editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Go on']]])

        then: 'the first turn was cancelled, and the second one ended as usual'
            stopped.result == [stopReason: 'cancelled']
            next.result == [stopReason: 'end_turn']
    }

    def 'A turn that is stopped before the lamp took it is `cancelled` too'() {
        reportInfo """
            A person can press stop right after sending. The two messages then reach
            `oillamp acp` together, before the lamp's session has given the run an id.
        """
        given: 'an agent that would work for a minute, and a session in the editor'
            host.machine { it.agentAtWork { String prompt, pi -> Thread.sleep(60_000); 'Done.' } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the editor sends the prompt and at once the cancellation'
            var id = editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Wait']]])
            editor.tell('session/cancel', [sessionId: session])

        then: 'the turn is answered as cancelled, long before the agent would be done'
            editor.answerTo(id).result == [stopReason: 'cancelled']
    }

    def 'An editor that quits stops the runs it started, and leaves the lamp running'() {
        reportInfo """
            Nobody would see what the agent answers after its editor is gone, and the person
            could not stop it from there any more. So when the editor closes standard input,
            `oillamp acp` stops the editor's runs and exits. The lamp's session is not the
            editor's, and goes on.
        """
        given: 'an agent that works on the editor\'s prompt'
            var working = new CountDownLatch(1)
            var interrupted = new CountDownLatch(1)
            host.machine { it.agentAtWork { String prompt, pi ->
                working.countDown()
                try { Thread.sleep(60_000) } catch (InterruptedException stopped) { interrupted.countDown(); throw stopped }
                'Done.'
            } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Work']]])
            assert working.await(30, TimeUnit.SECONDS)

        when: 'the editor quits'
            editor.close()
            var outcome = editor.ended.get(30, TimeUnit.SECONDS)

        then: 'the agent was stopped, `oillamp acp` ended without an error, and the lamp still runs'
            interrupted.await(10, TimeUnit.SECONDS)
            outcome.status() == LampExitStatus.SUCCESS
            host.client.isRunning(host.lampPath())
    }

    def 'A lamp that is not running is refused with how to start it, and works once it is started'() {
        reportInfo """
            Editors start their agents when they like, such as with the editor itself. So
            `oillamp acp` starts without the lamp, and a request that needs the lamp says what the
            person has to do. The editor need not restart it afterwards.
        """
        given: 'a lamp that was set up, and does not run'
            host.machine { it.agent { String prompt -> 'Hello.' } }
            assert host.oillamp.run('at', host.lampPath().toString()).succeeded()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)

        when: 'the editor begins a session before the lamp runs, and again after'
            var before = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []])
            startLamp()
            var after = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []])

        then: 'the first is refused with the command that starts the lamp, and the second is a session'
            before.error.code == -32603
            before.error.message.contains("oillamp at ${host.lampPath()}")
            after.result.sessionId
    }

    def 'An agent that fails is reported as an error, with its reason'() {
        reportInfo """
            ACP has no stop reason for a turn that failed. An error in answer to `session/prompt`
            is what an editor shows the person.
        """
        given: 'an agent whose model service refuses it'
            host.machine { it.agentAtWork { String prompt, pi -> throw new IllegalStateException('529 overloaded') } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the person asks something'
            var answer = editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Hello']]])

        then: 'the answer is an error that says what went wrong'
            answer.error.code == -32603
            answer.error.message.contains('529 overloaded')
    }

    def 'With `--model`, every prompt of the editor is answered by that model, whatever model the lamp was given meanwhile'() {
        reportInfo """
            An editor's settings name the command it starts, so `oillamp acp <dir> --model <id>` there
            chooses the model. Two such entries with different models are two agents to choose from in
            the editor. The lamp has one model for everything, so the command gives it the model again
            before each prompt.
        """
        given: 'an editor whose settings name a model'
            host.machine { it.agent { String prompt -> 'Hello.' } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath(), '--model', 'azure/gpt-6.1-sol')
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the person sends a prompt, changes the lamp\'s model at a terminal, and sends another'
            var first = editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'One']]])
            assert host.oillamp.run('agent', host.lampPath().toString(), 'model', 'deepseek/deepseek-chat').succeeded()
            var second = editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Two']]])

        then: 'the model of the editor\'s settings answered both'
            [first, second]*.result == [[stopReason: 'end_turn']] * 2
            lamp.conversations().first().transcript().messages().findAll { it instanceof LampMessage.FromAgent }*.model() ==
                    [Optional.of('azure/gpt-6.1-sol')] * 2
    }

    def 'While the agent works in a session, another prompt for it is refused'() {
        reportInfo """
            ACP sends the next prompt of a session after the last one was answered. Two at once
            could not be told apart in the session's updates.
        """
        given: 'an agent that works until the scenario lets it go on'
            var working = new CountDownLatch(1)
            var goOn = new CountDownLatch(1)
            host.machine { it.agentAtWork { String prompt, pi -> working.countDown(); goOn.await(); 'Done.' } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            var first = editor.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'One']]])
            assert working.await(30, TimeUnit.SECONDS)

        when: 'the editor sends a second prompt meanwhile'
            var second = editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Two']]])
            goOn.countDown()

        then: 'the second is refused, and the first ends as usual'
            second.error.code == -32600
            editor.answerTo(first).result == [stopReason: 'end_turn']

        cleanup:
            goOn.countDown()
    }

    def 'A message #what is answered with the error #code'() {
        reportInfo """
            An editor with a mistake, or with needs this agent does not meet, learns so from the
            error, and the connection goes on: a proper request after it is answered.
        """
        given: 'a running lamp and an editor that has not introduced itself'
            host.machine { it.agent { String prompt -> 'Hello.' } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            if (introduced) editor.request('initialize', HELLO)

        when: 'the editor writes the message'
            editor.write(line)
            var refused = editor.answerTo(line.contains('"id":"q"') ? 'q' : 'none')

        then: 'it gets the error, and `initialize` still works'
            refused.error.code == code
            refused.error.message.contains(why)
            editor.request('initialize', HELLO).result.protocolVersion == 1

        where:
            what                               | introduced | line                                                                                                                                  || code   | why
            'that is not JSON'                 | true       | '{"jsonrpc":'                                                                                                                         || -32700 | 'JSON'
            'that is a list'                   | true       | '[]'                                                                                                                                  || -32600 | 'neither'
            'before `initialize`'              | false      | '{"jsonrpc":"2.0","id":"q","method":"session/list","params":{}}'                                                                      || -32600 | 'initialize'
            'with an unknown method'           | true       | '{"jsonrpc":"2.0","id":"q","method":"session/fly","params":{}}'                                                                       || -32601 | 'session/fly'
            'for an unknown session'           | true       | '{"jsonrpc":"2.0","id":"q","method":"session/prompt","params":{"sessionId":"nope","prompt":[]}}'                                      || -32002 | 'no such session'
            'without a directory'              | true       | '{"jsonrpc":"2.0","id":"q","method":"session/new","params":{"mcpServers":[]}}'                                                        || -32602 | 'cwd'
            'with a relative directory'        | true       | '{"jsonrpc":"2.0","id":"q","method":"session/new","params":{"cwd":"project","mcpServers":[]}}'                                        || -32602 | 'absolute'
    }

    def 'A prompt #what is refused, and the agent receives nothing'() {
        reportInfo """
            The agent would answer a prompt with a part missing as if the person had not sent that
            part. An error tells them instead.
        """
        given: 'a session in the editor, and the prompts the agent receives'
            var prompts = new LinkedBlockingQueue<String>()
            host.machine { it.agent { String prompt -> prompts << prompt; 'Hello.' } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the editor sends the prompt'
            var answer = editor.request('session/prompt', [sessionId: session, prompt: blocks])

        then: 'it is refused as wrong parameters, with the reason'
            answer.error.code == -32602
            answer.error.message.contains(why)
            prompts.isEmpty()

        where:
            what                                     | blocks                                                      || why
            'that is empty'                          | []                                                          || 'says nothing'
            'with sound, which the agent cannot hear' | [[type: 'audio', mimeType: 'audio/wav', data: 'AAAA']]     || 'audio'
            'with a picture that is not Base64'      | [[type: 'image', mimeType: 'image/png', data: '*']]         || 'Base64'
            'with a picture of no media type'        | [[type: 'image', mimeType: '', data: 'AAAA']]               || 'media type'
    }

    def 'A picture in the prompt reaches the agent'() {
        reportInfo """
            An editor sends a picture that was pasted into the prompt as Base64 text with its media
            type. The agent gets it as a picture, and not as text.
        """
        given: 'an agent that says which pictures it was given'
            host.machine { it.agentAtWork { String prompt, pi -> pi.picturesGiven().join(',') } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            var png = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=='

        when: 'the person sends a picture with a question'
            editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'What is this?'],
                                                                          [type: 'image', mimeType: 'image/png', data: png]]])

        then: 'the agent was given a PNG picture'
            editor.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text.join() == 'image/png'
    }

    def 'A file the editor sends whole reaches the agent with its contents'() {
        reportInfo """
            An editor can put a file or a selection into the prompt (ACP's `resource`), as it is in
            the editor, saved or not. The agent gets a link where the editor put the file, and the
            contents after the person's words. A file that is not text goes with the message, as a
            file sent from a chat app does.
        """
        given: 'an agent that keeps the prompt it was given'
            var prompts = new LinkedBlockingQueue<String>()
            host.machine { it.agent { String prompt -> prompts << prompt; 'I see.' } }
            startLamp()
            editor = AcpClient.on(host, host.lampPath())
            var hello = editor.request('initialize', HELLO).result
            var session = editor.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the person asks about lines they selected, and adds a PDF'
            var answer = editor.request('session/prompt', [sessionId: session, prompt: [
                    [type: 'text', text: 'Is '],
                    [type: 'resource', resource: [uri: workspace().resolve('My App.java').toUri().toString() + '#L3:4', mimeType: 'text/x-java', text: 'int a;\nint b;']],
                    [type: 'text', text: ' right?'],
                    [type: 'resource', resource: [uri: 'file:///home/me/plan.pdf', mimeType: 'application/pdf', blob: 'JVBERi0=']]]])

        then: 'the editor was told that it may, and the agent got the link and the lines'
            hello.agentCapabilities.promptCapabilities.embeddedContext
            answer.result == [stopReason: 'end_turn']
            prompts.poll().startsWith('''Is [My App.java](/home/agent/workspace/My App.java#L3:4) right? [plan.pdf](file:///home/me/plan.pdf)

[My App.java](/home/agent/workspace/My App.java#L3:4), as the editor has it:

```
int a;
int b;
```''')

        and: 'the PDF is a file of the message'
            lamp.conversations().first().transcript().messages().first().files()*.name() == ['plan.pdf']
    }

    // ─── paths ─────────────────────────────────────────────────────────────────────────────

    def 'The agent is given the paths of its sandbox, and the editor the paths of the person\'s computer'() {
        reportInfo """
            The lamp has the project's directory as its workspace, mounted with
            `--mount-workspace-to`, and the editor has a folder in it open. Three kinds of paths
            cross the border:

            - a file the person links to in the prompt becomes its path in the sandbox;
            - the files of the agent's tool calls, and the changes it makes to them, become paths on
              the person's computer, which the editor can open;
            - for paths in plain text, which nobody can translate reliably, the agent is told which
              directory of the person's computer its workspace is.

            The agent is also told that the message comes over ACP. The ACP server runs outside its
            sandbox, so an agent that looks for one there would say that it does not speak ACP.
        """
        given: 'a lamp with the directory `project` as its workspace, and an agent that edits a file in its folder `backend`'
            var project = Files.createDirectories(host.home.resolve('project'))
            var backend = Files.createDirectories(project.resolve('backend'))
            var prompts = new LinkedBlockingQueue<String>()
            var told = new LinkedBlockingQueue<String>()
            host.machine { it.agentAtWork { String prompt, pi ->
                prompts << prompt
                told << pi.context()*.value().join('\n')
                pi.callTool('edit', '{"path":"/home/agent/workspace/backend/App.java","edits":[{"oldText":"int a;","newText":"int b;"}]}', 'Edited.')
                pi.callTool('read', '{"path":"backend/App.java","offset":12}', 'int b;')
                pi.callTool('read', '{"path":"/etc/hosts"}', 'localhost')
                'Renamed it.'
            } }
            startLamp('--mount-workspace-to', project.toString())

        when: 'the person, with `backend` open, asks to rename a variable and links to the file and to one elsewhere'
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: backend.toString(), mcpServers: []]).result.sessionId
            editor.request('session/prompt', [sessionId: session, prompt: [
                    [type: 'text', text: 'Rename a in '],
                    [type: 'resource_link', name: 'App.java', uri: backend.resolve('App.java').toUri().toString() + '#L12'],
                    [type: 'text', text: ', see '],
                    [type: 'resource_link', name: 'the guide', uri: 'https://example.com/guide']]])
            var calls = editor.updates(session).findAll { it.status == 'in_progress' }

        then: 'the agent got the file\'s path in the sandbox, and the web link as it was'
            prompts.poll() == 'Rename a in [App.java](/home/agent/workspace/backend/App.java#L12), see [the guide](https://example.com/guide)'

        and: 'it was told that the message comes over ACP, which directory its workspace is, and which folder is open'
            var note = told.poll()
            note.contains('with the Agent Client Protocol (ACP). oillamp speaks it for you')
            note.contains("/home/agent/workspace is the directory ${project} there")
            note.contains('The editor is open in the folder /home/agent/workspace/backend.')

        and: 'the editor got the edit as a change to the file on the person\'s computer'
            calls[0].title == 'edit backend/App.java'
            calls[0].kind == 'edit'
            calls[0].locations == [[path: backend.resolve('App.java').toString()]]
            calls[0].content == [[type: 'diff', path: backend.resolve('App.java').toString(), oldText: 'int a;', newText: 'int b;']]

        and: 'a relative path is the workspace\'s, with the line; and a file only the sandbox has is no location'
            calls[1].locations == [[path: backend.resolve('App.java').toString(), line: 12]]
            !calls[2].containsKey('locations')
            calls[2].title == 'read /etc/hosts'
    }

    def 'An editor that has another directory open is refused, with the directory the agent works in'() {
        reportInfo """
            The agent cannot see any directory but its workspace. Were the session to begin all
            the same, the agent would work on other files than the person sees. A directory
            whose name only begins like the workspace's is another directory too.
        """
        given: 'a lamp with the directory `project` as its workspace, and other directories beside it'
            var project = Files.createDirectories(host.home.resolve('project'))
            Files.createDirectories(host.home.resolve('project-two'))
            host.machine { it.agent { String prompt -> 'Hello.' } }
            startLamp('--mount-workspace-to', project.toString())
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)

        when: 'the editor begins a session in #other'
            var answer = editor.request('session/new', [cwd: host.home.resolve(other).normalize().toString(), mcpServers: []])

        then: 'it is refused, with the workspace and how to change it'
            answer.error.code == -32602
            answer.error.message.contains("works in ${project}")
            answer.error.message.contains('--mount-workspace-to')

        where:
            other << ['project-two', '.', 'not-there']
    }

    def 'An editor that reaches the workspace through a symbolic link sees its own spelling of the paths'() {
        reportInfo """
            The lamp saves its workspace with symbolic links resolved. An editor opened through a
            link knows its files by the link's path, and would open a file reported under the
            other path as one outside the project.
        """
        given: 'a workspace that the person opens through the symbolic link `work`'
            var project = Files.createDirectories(host.home.resolve('disk/project'))
            var link = Files.createSymbolicLink(host.home.resolve('work'), project)
            host.machine { it.agentAtWork { String prompt, pi -> pi.callTool('read', '{"path":"a.txt"}', 'a'); 'Read.' } }
            startLamp('--mount-workspace-to', project.toString())

        when: 'the agent reads a file in a session begun at the link'
            editor = AcpClient.on(host, host.lampPath())
            editor.request('initialize', HELLO)
            var session = editor.request('session/new', [cwd: link.toString(), mcpServers: []]).result.sessionId
            editor.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Read a.txt']]])

        then: 'the file\'s path begins with the link'
            editor.updates(session).find { it.status == 'in_progress' }.locations == [[path: link.resolve('a.txt').toString()]]
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** Sets the lamp up with one session that ends at once, unless it exists, and starts the one the scenario uses. */
    private void startLamp(String... options) {
        if (options || !Files.exists(host.lampPath())) assert host.oillamp.run(*(['at', host.lampPath().toString()] + options.toList())).succeeded()
        lamp = host.client.at(CliCommand.At.of(host.lampPath()))
        assert lamp.awaitRunning(Duration.ofSeconds(30))
    }

    /** The workspace in the agent's home, for a lamp without a mounted one. */
    private Path workspace() { Lamp.agentHome(host.lampPath()).orElseThrow().resolve('workspace') }
}
