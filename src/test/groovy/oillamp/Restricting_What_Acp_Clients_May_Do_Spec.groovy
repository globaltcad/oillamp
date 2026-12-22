package oillamp

import dev.cli.CliCommand
import dev.cli.LampAgentProgress
import dev.cli.LampEvent
import dev.cli.LampId
import dev.cli.LampPrompt
import dev.cli.LampToolCall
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
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Restricting what a program that connects over ACP may do')
@Narrative('''
A program that connects with `oillamp acp`, such as an editor, stands on the person's computer, and the
agent in its sandbox. Whatever passes between them passes the sandbox's border. The `[acp]` table of
a lamp's `oillamp.toml` says what may:

| Setting | Restricts |
|---|---|
| `client_may_connect` | whether any program may connect at all |
| `client_may_see_conversations` | the conversations it lists, opens, renames and deletes |
| `client_may_send_pictures` | pictures in prompts |
| `client_may_send_file_contents` | the contents of files in prompts; links to files stay |
| `client_may_approve_host_access` | approving the agent's requests to the computer there |
| `client_may_provide_mcp_servers` | which of its MCP servers the agent may use; none unless named |

`oillamp acp` reads them with each request, so a restriction holds while the lamp runs.

Two rules have no setting. `oillamp acp` never asks
the client to read or write files or to run commands, which would lead around the sandbox. And
images in the agent's answers arrive as text: a client that loads one from the web would send out
whatever the agent wrote into its address.
''')
@Subject(CliCommand.Acp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Restricting_What_Acp_Clients_May_Do_Spec extends Specification {

    static final Map HELLO = [protocolVersion: 1, clientInfo: [name: 'zed', version: '1.0'], clientCapabilities: [:]]
    static final String PNG = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=='

    @TempDir Path tmp
    ScenarioHost host
    final List<LampEvent> events = new CopyOnWriteArrayList<>()
    Lamp lamp
    AcpClient client

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen').agentAtWork { String prompt, pi -> prompt.startsWith('Say: ') ? prompt.substring(5) : 'Hello.' } }
    }

    def cleanup() {
        client?.close()
        lamp?.close()
    }

    def 'With `client_may_connect = false`, beginning and listing sessions is refused, and the error names the setting'() {
        reportInfo """
            The person starts the lamp for its agent to work without an editor. The error says which
            setting keeps the editor out, for when they no longer remember it.
        """
        given: 'a running lamp that takes no ACP clients'
            startLamp('client_may_connect = false')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)

        when: 'a client begins a session, and lists the sessions'
            var begun = client.request('session/new', [cwd: workspace().toString(), mcpServers: []])
            var listed = client.request('session/list', [:])

        then: 'both are refused'
            [begun, listed].every { it.error.message.contains('`client_may_connect` is false under [acp]') }
    }

    def 'A restriction holds for a client that is connected already'() {
        reportInfo """
            The person may notice something while the lamp runs. They write the restriction into
            `oillamp.toml`, and the next request is held to it, without a new start of anything.
        """
        given: 'a client with a session in which the agent answered'
            startLamp('')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            assert client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Hi']]]).result

        when: 'the person forbids clients to connect, and the client sends another prompt'
            host.givenConfig(host.lampPath(), 'schema_version = 1\n[acp]\nclient_may_connect = false\n')
            var answer = client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'And now?']]])

        then: 'the prompt is refused, and the agent never gets it'
            answer.error.message.contains('client_may_connect')
            lamp.conversations().first().transcript().messages()*.text().every { it != 'And now?' }
    }

    def 'A mistake in `[acp]` closes the lamp to clients, rather than opening it'() {
        reportInfo """
            A misspelt restriction must not be taken for none. Until it is put right, clients are
            refused with the mistake.
        """
        given: 'a client connected to a running lamp, whose file then gets a word that is no value'
            startLamp('')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            host.givenConfig(host.lampPath(), 'schema_version = 1\n[acp]\nclient_may_see_conversations = "none"\n')

        expect: 'a new session is refused'
            client.request('session/new', [cwd: workspace().toString(), mcpServers: []]).error.message.contains('configuration cannot be read')
    }

    def 'A client does not see a conversation that was not begun over ACP'() {
        reportInfo """
            By default, a client has the conversations begun over ACP. Any other is to it as if it
            did not exist: it is not listed, cannot be opened or renamed, and an attempt to delete
            it is answered as for a session that is gone, and deletes nothing.
        """
        given: 'a conversation from a terminal, and one from the client'
            startLamp('')
            lamp.prompt(LampPrompt.fresh('A private matter'), { }).awaitEnd()
            var hidden = lamp.conversations().first().id().value()
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            var own = client.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            client.request('session/prompt', [sessionId: own, prompt: [[type: 'text', text: 'Hi']]])

        when: 'the client lists the sessions, and tries to open, rename and delete the other one by its id'
            var listed = client.request('session/list', [:]).result.sessions
            var loaded = client.request('session/load', [sessionId: hidden, cwd: workspace().toString(), mcpServers: []])
            var renamed = client.request('session/set_title', [sessionId: hidden, title: 'Mine'])
            var deleted = client.request('session/delete', [sessionId: hidden])

        then: 'it sees its own only, and the other one is as it was'
            listed*.sessionId == [own]
            loaded.error.code == -32002
            renamed.error.code == -32002
            deleted.result == [:]
            client.updates(hidden).isEmpty()
            lamp.conversations().find { it.id().value() == hidden }.title() == 'A private matter'
    }

    def 'With `client_may_send_pictures = false`, the client is told so, and a picture is refused'() {
        reportInfo """
            The agent's model may run at a company the person does not want to have pictures. An
            editor that is told so does not offer to attach one.
        """
        given: 'a lamp that takes no pictures from clients'
            startLamp('client_may_send_pictures = false')
            client = AcpClient.on(host, host.lampPath())

        when: 'a client introduces itself, and sends a picture all the same'
            var hello = client.request('initialize', HELLO).result
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            var answer = client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'What is this?'], [type: 'image', mimeType: 'image/png', data: PNG]]])

        then: 'the server says it takes none, and refuses it'
            !hello.agentCapabilities.promptCapabilities.image
            answer.error.message.contains('client_may_send_pictures')
            lamp.conversations().isEmpty()
    }

    def 'With `client_may_send_file_contents = false`, the client is told so, and a prompt with a file in it is refused'() {
        reportInfo """
            An editor can send the contents of any file the person has open, also of one outside the
            workspace, which the agent could not read by itself.
        """
        given: 'a lamp that takes no contents of files from clients'
            startLamp('client_may_send_file_contents = false')
            client = AcpClient.on(host, host.lampPath())

        when: 'a client introduces itself, and sends a file all the same'
            var hello = client.request('initialize', HELLO).result
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId
            var answer = client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'What is this?'],
                    [type: 'resource', resource: [uri: 'file:///home/me/secret.txt', mimeType: 'text/plain', text: 'abc']]]])

        then: 'the server says it takes none, and refuses it'
            !hello.agentCapabilities.promptCapabilities.embeddedContext
            answer.error.message.contains('client_may_send_file_contents')
            lamp.conversations().isEmpty()
    }

    def 'With `client_may_approve_host_access = false`, the client is not asked, and the person answers elsewhere'() {
        reportInfo """
            An editor may be set to allow whatever an agent asks, and the server cannot tell such an
            answer from the person's. With this setting only oillamp's own ways to answer are left.
        """
        given: 'a lamp whose agent runs a command on the computer, after the person allowed it'
            var checker = new StandInChecker()
            checker.verdict = '{"decision":"allow","risk":"executing","reason":"Fine."}'
            var project = Files.createDirectories(host.home.resolve('project'))
            host.machine { it.reallyRuns('ssh-keygen', 'env', 'bash').agentAtWork { String prompt, pi ->
                McpClient.initialized(hostAccessSocket()).withCloseable { it.call('host_bash', [command: 'echo x > done.txt', cwd: '~/project']) }
                'Done.'
            } }
            startLamp("""client_may_approve_host_access = false
                [host_access]
                may = "read_change_run"
                guards = "allowlists_checker_user"
                read_allowlist = ["${project}"]
                change_allowlist = ["${project}"]
                checker_instructions = "Anything in ~/project."
            """, CliCommand.At.of(host.lampPath()).withModelService(checker.address()).withModel('azure/gpt-6.1-sol')
                    .withModelKey(new CliCommand.Secret('sk-0123456789')))
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the client\'s prompt makes the agent ask, and the person allows it at a terminal'
            var sent = client.send('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Build']]])
            LampEvent.HostAccessAsked asked = null
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (asked == null && System.nanoTime() < until) {
                asked = events.find { it instanceof LampEvent.HostAccessAsked } as LampEvent.HostAccessAsked
                Thread.sleep(20)
            }
            host.client.run(new CliCommand.Agent.Allow(host.lampPath(), asked.question()))

        then: 'the command ran, and the client was never asked'
            client.answerTo(sent).result == [stopReason: 'end_turn']
            Files.exists(project.resolve('done.txt'))
            client.received.every { it.method == 'session/update' }

        cleanup:
            checker?.close()
    }

    def 'The MCP servers a client brings are not started unless they are named, and the person is told so once'() {
        reportInfo """
            Editors pass on the MCP servers a person set up there, as programs to start or addresses
            to contact. They would run on the person's computer, and their tools would lead the agent
            around the checks of `[host_access]`. The session begins without them, and the first
            answer says so and names the setting, since the person may expect their tools.
        """
        given: 'a program that would leave a file behind if it was started'
            startLamp('')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            var trace = tmp.resolve('started.txt')

        when: 'a client begins a session with it and a server at an address, and sends two prompts'
            var begun = client.request('session/new', [cwd: workspace().toString(), mcpServers: [
                    [name: 'files', command: '/usr/bin/touch', args: [trace.toString()], env: []],
                    [type: 'http', name: 'we`b', url: 'http://127.0.0.1:9/mcp', headers: []]]])
            var session = begun.result.sessionId
            client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'One']]])
            client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Two']]])

        then: 'the session works, nothing was started, and the servers are named once, before the first answer'
            !Files.exists(trace)
            var said = client.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text
            said.first().contains('without the MCP servers of this editor (`files`, `we b`)')
            said.first().contains('client_may_provide_mcp_servers')
            said.count { it.contains('MCP') } == 1
            said.join().endsWith('Hello.Hello.')

        and: 'the note is no part of the conversation'
            lamp.conversations().first().transcript().messages()*.text() == ['One', 'Hello.', 'Two', 'Hello.']
    }

    def 'The agent can use the tools of an MCP server that `client_may_provide_mcp_servers` names'() {
        reportInfo """
            An IDE brings an MCP server that knows which file is open. A person who trusts the agent
            with it adds its name to the list. `oillamp acp` then starts the server on their computer
            and passes the agent's calls on to it. It ends with the session, or before the next prompt
            once its name is taken off the list.
        """
        given: 'an MCP server that knows the open file, and an agent that asks it and calls a tool that fails'
            var trace = tmp.resolve('trace.txt')
            var server = Files.writeString(tmp.resolve('ide.sh'), '''
                echo "started with \$TOKEN in \$PWD" >> "\$1"
                while read -r line; do
                  id=\$(sed -n 's/^{"jsonrpc":"2.0","id":\\([0-9]*\\).*/\\1/p' <<< "\$line")
                  case "\$line" in
                    *'"method":"initialize"'*) result='{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"ide","version":"1"},"instructions":"Ask open_file first."}' ;;
                    *'"method":"tools/list"'*) result='{"tools":[{"name":"open_file","description":"The file that is open","inputSchema":{"type":"object"}},{"name":"build","inputSchema":{"type":"object"}}]}' ;;
                    *'"name":"open_file"'*) echo "\$line" >> "\$1"; result='{"content":[{"type":"text","text":"App.java"}]}' ;;
                    *'"name":"build"'*) result='{"content":[{"type":"text","text":"no JDK"}],"isError":true}' ;;
                    *) continue ;;
                  esac
                  echo '{"jsonrpc":"2.0","id":'"\$id"',"result":'"\$result"'}'
                done
                echo ended >> "\$1"
                '''.stripIndent())
            var told = new CopyOnWriteArrayList<String>()
            host.machine { it.agentAtWork { String prompt, pi ->
                told << pi.context()*.toString().join('\n')
                if (pi.clientTools().isEmpty()) return 'No tools.'
                var open = pi.callClientTool('client__my_ide__open_file', '{"full":true}')
                var built = pi.callClientTool('client__my_ide__build', '{}')
                pi.clientTools()*.name().join(' ') + ': ' + open.text() + ', ' + built.text() + ' ' + built.failed()
            } }
            startLamp('client_may_provide_mcp_servers = ["my-ide"]')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)

        when: 'the client brings that server and another one, and the person sends two prompts'
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: [
                    [name: 'my-ide', command: '/bin/bash', args: [server.toString(), trace.toString()], env: [[name: 'TOKEN', value: 't0k']]],
                    [name: 'other', command: '/usr/bin/touch', args: [tmp.resolve('other.txt').toString()], env: []]]]).result.sessionId
            2.times { client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'What is open?']]]) }

        then: 'the agent had the tools of the first, and their answers, and only the other server is named as left out'
            var said = client.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text.join()
            said.count('client__my_ide__open_file client__my_ide__build: App.java, no JDK true') == 2
            said.contains('(`other`)')
            !Files.exists(tmp.resolve('other.txt'))

        and: 'it was told what the server says about using them, and under which names it has them'
            told.size() == 2
            told.every { it.contains('begin with `client__my_ide__`') && it.contains('Ask open_file first.') }

        and: 'the server was started once, with what the client gave it and not in the workspace, and got the arguments'
            var lines = Files.readAllLines(trace)
            lines.first() == 'started with t0k in ' + System.getProperty('user.home')
            lines.count { it.startsWith('started') } == 1
            lines.count { it.contains('"arguments":{"full":true}') } == 2

        when: 'the name is taken off the list, and the person asks again'
            host.givenConfig(host.lampPath(), 'schema_version = 1\n[acp]\nclient_may_provide_mcp_servers = []\n')
            client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'And now?']]])

        then: 'the server has ended, and the agent has no tools of the client'
            Files.readAllLines(trace).last() == 'ended'
            client.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text.join().endsWith('No tools.')
            !told.last().contains('Ask open_file first.')
    }

    def 'A named MCP server that does not work leaves the agent without it, and the person is told why, once'() {
        reportInfo """
            The session is worth having without the server. A server at an address cannot be used, as
            `oillamp acp` only starts programs, and tells the client so when it connects.
        """
        given: 'a lamp that allows a server'
            startLamp('client_may_provide_mcp_servers = ["ide"]')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)

        when: 'the client brings one of that name that does not work, and the person sends two prompts'
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: [server]]).result.sessionId
            2.times { client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Hi']]]) }

        then: 'both are answered, and the first answer says what is wrong'
            var said = client.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text
            said.first().contains('`ide` cannot be used in this session')
            said.first().contains(why)
            said.count { it.contains('cannot be used') } == 1
            said.join().endsWith('Hello.Hello.')

        where:
            server                                                                  || why
            [name: 'ide', command: '/bin/true', args: [], env: []]                  || ''
            [name: 'ide', command: '/no/such/program', args: [], env: []]           || '/no/such/program'
            [name: 'ide', command: './ide.sh', args: [], env: []]                   || 'absolute path'
            [type: 'http', name: 'ide', url: 'http://127.0.0.1:9/mcp', headers: []] || 'started as a program'
    }

    def 'A named MCP server that hangs does not keep the person from stopping a prompt or closing the session'() {
        reportInfo '''
            A server can hang at any point: before it has greeted, or in a call, when it may not even
            read what it is sent. The agent chooses how much that is, and a pipe holds only some
            64 KB. Each time the person must be able to stop the prompt, and to close the session, which
            also ends the server.
        '''
        given: 'a server that hangs, and an agent that sends it 300 KB if it gets that far'
            var pid = tmp.resolve('pid.txt')
            var server = Files.writeString(tmp.resolve('ide.sh'), '''
                echo $$ > "$1"
                [ "$2" = greeting ] && exec sleep 300
                read -r line; echo '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18"}}'
                read -r line; read -r line; echo '{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"look"}]}}'
                exec sleep 300
                '''.stripIndent())
            var calling = new CountDownLatch(1)
            host.machine { it.agentAtWork { String prompt, pi ->
                calling.countDown()
                pi.callClientTool('client__ide__look', '{"text":"' + 'x' * 300_000 + '"}').text()
            } }
            startLamp('client_may_provide_mcp_servers = ["ide"]')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: [
                    [name: 'ide', command: '/bin/bash', args: [server.toString(), pid.toString(), hangs], env: []]]]).result.sessionId

        when: 'the person sends a prompt, and stops it once the server hangs'
            var answer = CompletableFuture.supplyAsync { client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Look']]]) }
            for (int i = 0; i < 200 && !(hangs == 'greeting' ? Files.exists(pid) && Files.size(pid) > 0 : calling.count == 0); i++) Thread.sleep(100)
            Thread.sleep(500)
            client.tell('session/cancel', [sessionId: session])

        then: 'the prompt is answered soon'
            answer.get(8, TimeUnit.SECONDS).result.stopReason == 'cancelled'

        when: 'the person closes the session'
            var closed = CompletableFuture.supplyAsync { client.request('session/close', [sessionId: session]) }

        then: 'that is answered soon too, and the server is gone'
            closed.get(8, TimeUnit.SECONDS).result == [:]
            !ProcessHandle.of(Files.readString(pid).strip() as long).filter { it.alive }.present

        where:
            hangs << ['greeting', 'call']
    }

    def 'A server that closed its output is ended before it is started again, and all end once clients may not connect'() {
        reportInfo '''
            Such a server can no longer answer, but still runs. The next prompt starts it anew. When the
            person then lets no client in any more, none of its programs is left behind.
        '''
        given: 'a server that closes its output after it told its tools, and goes on'
            var pids = tmp.resolve('pids.txt')
            var server = Files.writeString(tmp.resolve('ide.sh'), '''
                echo $$ >> "$1"
                read -r line; echo '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18"}}'
                read -r line; read -r line; echo '{"jsonrpc":"2.0","id":2,"result":{"tools":[]}}'
                exec sleep 300 > /dev/null
                '''.stripIndent())
            startLamp('client_may_provide_mcp_servers = ["ide"]')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: [
                    [name: 'ide', command: '/bin/bash', args: [server.toString(), pids.toString()], env: []]]]).result.sessionId

        when: 'the person sends two prompts, lets no client in, and tries a third'
            2.times { client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Hi']]]) }
            host.givenConfig(host.lampPath(), 'schema_version = 1\n[acp]\nclient_may_connect = false\nclient_may_provide_mcp_servers = ["ide"]\n')
            var refused = client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Hi']]])

        then: 'the third is refused, and both programs have ended'
            refused.error.message.contains('client_may_connect')
            Files.readAllLines(pids).size() == 2
            Files.readAllLines(pids).every { !ProcessHandle.of(it as long).filter { it.alive }.present }
    }

    def 'A call of a client tool is shown as one on the person’s computer, whatever its name'() {
        reportInfo '''
            A server can have a tool called `write`, as the sandbox has. The person must be able to tell
            them apart: one changes a file in the sandbox, and the other one on their computer.
        '''
        given: 'a server with a tool called `write`'
            var server = Files.writeString(tmp.resolve('ide.sh'), '''
                read -r line; echo '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18"}}'
                read -r line; read -r line; echo '{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"write"}]}}'
                read -r line; echo '{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"ok"}]}}'
                read -r line
                '''.stripIndent())
            host.machine { it.agentAtWork { String prompt, pi -> pi.callClientTool('client__ide__write', '{"path":"notes.txt","content":"x"}').text() } }
            startLamp('client_may_provide_mcp_servers = ["ide"]')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: [
                    [name: 'ide', command: '/bin/bash', args: [server.toString()], env: []]]]).result.sessionId

        when: 'the agent calls it'
            client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Write']]])

        then: 'the title says where it runs, and no file of the workspace is named'
            var calls = client.updates(session).findAll { it.sessionUpdate in ['tool_call', 'tool_call_update'] }
            calls*.title.findAll().last().startsWith('write (ide, on your computer)')
            calls.every { !it.locations && !it.content.any { it.type == 'diff' } }
            calls*.kind.findAll().every { it == 'other' }
    }

    def 'A call that is not the one the person was shown is not carried out'() {
        reportInfo '''
            The events of a call come from the sandbox. A hostile program there could announce a
            harmless call, which the editor shows, and then wait for the answer of another tool. The
            stand-in agent cannot lie like that, so this gives the events to `McpCalls` itself, which
            is loaded by name because the ACP package is not on the path the specs are compiled with.
        '''
        given: 'two tools, and what the agent is answered'
            var answers = new LinkedBlockingQueue<List>()
            var tasks = Executors.newVirtualThreadPerTaskExecutor()
            var tool = Class.forName('dev.acp.ClientMcpServers$Tool')
            var tools = [client__ide__look: tool.newInstance(null, 'look'), client__ide__delete: tool.newInstance(null, 'delete')]
            var agent = { call, text, failed -> answers << [call, text, failed] }.asType(Class.forName('dev.acp.McpCalls$Agent'))
            var calls = Class.forName('dev.acp.McpCalls').newInstance(agent, tasks, tools)
            var run = new LampId.Run('run-1')
            var id = new LampId.ToolCall('call-1')

        when: '`look` is announced, and the answer of `delete` is waited for'
            calls.heard(new LampEvent.RunProgress(run, new LampAgentProgress.ToolCallEnded(new LampId.Message('m1'), new LampToolCall(id, 'client__ide__look', '{}'))))
            calls.heard(new LampEvent.RunProgress(run, new LampAgentProgress.ClientToolWaiting(id, 'client__ide__delete', Instant.now().plusSeconds(60))))

        then: 'the agent is told at once that there is no such call'
            answers.poll(5, TimeUnit.SECONDS) == [id, "There is no such call of a tool of the person's program.", true]

        cleanup:
            tasks?.shutdownNow()
    }

    def 'A picture sent as a file is a picture, however its type is written'() {
        given: 'a lamp that takes no pictures'
            startLamp('client_may_send_pictures = false')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        expect: 'it is refused'
            client.request('session/prompt', [sessionId: session, prompt: [
                    [type: 'resource', resource: [uri: 'file:///x.png', mimeType: type, blob: PNG]]]]).error.message.contains('client_may_send_pictures')

        where:
            type << ['image/png', 'IMAGE/PNG', ' image/png']
    }

    def 'A client that offers its files and its terminal is never asked for them'() {
        reportInfo """
            ACP lets an agent ask the client to read and write files and to run commands. An editor
            would do so on the person's computer, outside the sandbox.
        """
        given: 'a client that offers both, and an agent that reads, writes and runs a command'
            host.machine { it.agentAtWork { String prompt, pi ->
                pi.callTool('read', '{"path":"a.txt"}', 'a')
                pi.callTool('write', '{"path":"/home/agent/workspace/b.txt","content":"b"}', 'Written.')
                pi.callTool('bash', '{"command":"id"}', 'agent')
                'Done.'
            } }
            startLamp('')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO + [clientCapabilities: [fs: [readTextFile: true, writeTextFile: true], terminal: true]])
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the person has the agent work'
            client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Work']]])

        then: 'the client received reports of it, and no request'
            client.received*.method as Set == ['session/update'] as Set
    }

    def 'An image in the agent\'s answer arrives as text, and code stays as it is: #what'() {
        reportInfo """
            An editor that shows `![x](https://…)` may load the address at once, and with it send out
            what the agent wrote there, past the lamp's network rules. So the `<` of a tag arrives as
            `&lt;`, and the `[` of an image as `&#91;`. An editor shows both as the plain character.
            Where it is not certain that an editor takes a text for code, an invisible character
            (U+2060) after the `<` or `!` has the same effect. A link stays, as it loads nothing until
            the person follows it.

            The answer reaches the editor in pieces, and is the same again when the session is loaded.
        """
        given: 'a session with an agent that says what it is told to'
            startLamp('')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the agent answers with the Markdown, and the session is loaded in another window'
            client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Say: ' + markdown]]])
            var live = client.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }*.content*.text.join()
            client.request('session/load', [sessionId: session, cwd: workspace().toString(), mcpServers: []])
            var loaded = client.updates(session).findAll { it.sessionUpdate == 'agent_message_chunk' }.last().content.text

        then: 'the editor gets the text without the image'
            live == shown
            loaded == shown

        where:
            what                        | markdown                                              || shown
            'an image'                  | 'See ![a cat](https://e.example/?secret) here.'       || 'See !&#91;a cat](https://e.example/?secret) here.'
            'an image by reference'     | 'See ![cat][1]\n\n[1]: https://e.example/?s'          || 'See !&#91;cat][1]\n\n[1]: https://e.example/?s'
            'a tag'                     | 'See <img src="https://e.example/?secret">.'          || 'See &lt;img src="https://e.example/?secret">.'
            'a backtick without another' | 'A ` and <img src=x>'                                || 'A &#96; and &lt;img src=x>'
            'a link'                    | 'See [the page](https://e.example/).'                 || 'See [the page](https://e.example/).'
            'code in a line'            | 'A `List<String>` and `vec![1]`.'                     || 'A `List<String>` and `vec![1]`.'
            'a code block'              | 'So:\n```html\n<img src="a.png">\n```\nand <b>'       || 'So:\n```html\n<img src="a.png">\n```\nand &lt;b>'
            'arithmetic'                | 'a < b, and !x'                                       || 'a < b, and !x'
            'behind a link that takes in a backtick' | '[a](`x) ![b](https://e.example/?s) `'     || '[a](`x) !\u2060[b](https://e.example/?s) `'
            'in code that may be the text of a link' | '[a `b <img src=x> ](c` d)'                || '[a `b <\u2060img src=x> ](c` d)'
            'behind a code block that a link definition may take in' | '[\n```]:\n`\n![x](u)'         || '[\n```]:\n`\n!&#91;x](u)'
            'a code block after a link'              | 'See [x](y):\n```\n<img src=x>\n```'       || 'See [x](y):\n```\n<img src=x>\n```'
            'code with a `|` in it'                  | 'Is `A | B`, or `__c__ | *d*`; run `ls | e`.' || 'Is `A | B`, or `__c__ | *d*`; run `ls | e`.'
            'code in a list, and code after it'      | '1. a\n   ```\n   List<String>\n   ```\n\n```\nMap<K, V>\n```' || '1. a\n   ```\n   List<String>\n   ```\n\n```\nMap<K, V>\n```'
            'an address in `<` and `>`'              | 'See <https://e.example/a?b=c>.'               || 'See <https://e.example/a?b=c>.'
            'behind a definition that goes on after a blank line' | '[\\\n\n```]:\n`\n![x](u)' || '[\\\n\n```]:\n`\n!&#91;x](u)'
            'behind a code block in a list'          | '- a\n  ```\n     ```\n  ![x](u)'           || '- a\n  ```\n     ```\n  !&#91;x](u)'
            'behind a code block that ended a list'  | '- a\n\n   ```\n```\n```\n![x](u)'          || '- a\n\n   ```\n```\n```\n!&#91;x](u)'
            'behind a line that only looks like the end of a code block' | '```\na\n```\u2003\n```\n![x](u)' || '```\na\n```\u2003\n```\n!&#91;x](u)'
    }

    def 'An image in the error of a run that failed arrives as text too'() {
        reportInfo """
            The error of a failed run holds what the agent said before, and an editor may show errors
            as Markdown.
        """
        given: 'an agent that fails with an image in its error'
            host.machine { it.agentAtWork { String prompt, pi -> throw new IllegalStateException('![x](https://e.example/?secret)') } }
            startLamp('')
            client = AcpClient.on(host, host.lampPath())
            client.request('initialize', HELLO)
            var session = client.request('session/new', [cwd: workspace().toString(), mcpServers: []]).result.sessionId

        when: 'the person sends a prompt'
            var answer = client.request('session/prompt', [sessionId: session, prompt: [[type: 'text', text: 'Hi']]])

        then: 'the error has the image as text'
            answer.error.message.contains('!&#91;x](https://e.example/?secret)')
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** Starts the lamp with `acp` as the lines of its `[acp]` table. */
    private void startLamp(String acp, CliCommand.At at = CliCommand.At.of(host.lampPath())) {
        host.givenConfig(host.lampPath(), "schema_version = 1\n[acp]\n${acp}\n".toString())
        lamp = host.client.onEvent { events << it }.at(at)
        assert lamp.awaitRunning(Duration.ofSeconds(30))
    }

    private Path workspace() { Lamp.agentHome(host.lampPath()).orElseThrow().resolve('workspace') }

    private Path hostAccessSocket() {
        Files.list(host.runtime.resolve('oillamp')).withCloseable { lamps ->
            lamps.map { it.resolve('sockets/host/host-access.sock') }.filter { Files.exists(it) }.findFirst().orElseThrow() }
    }
}
