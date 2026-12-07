package oillamp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.fasterxml.jackson.dataformat.toml.TomlMapper
import dev.lamp.Lamp
import dev.lamp.LampEvent
import dev.lamp.LampExitStatus
import dev.oillamp.OilLamp
import groovy.json.JsonSlurper
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple

import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@Title('Giving the harnesses MCP servers')
@Narrative('''
MCP, the Model Context Protocol, is how an agent harness finds tools it does not have built in.
An MCP server that speaks it over HTTP has a single URL, to which the harness sends one JSON-RPC
message per `POST`: `tools/list` to learn the server's tools, `tools/call` to use one. A company
can host such servers, for its documentation for instance, for all its agents to use.

A lamp lists the MCP servers its agent should have under `[[network.mcp]]` in `oillamp.toml`, and
`~/.config/oillamp/config.toml` can list servers for every lamp. Each time the lamp starts,
oillamp gives every listed server to both harnesses in the sandbox, pi and opencode, and takes
away from them every server that the files no longer list.

```
 oillamp.toml                       host: the session                sandbox: /home/agent
 ────────────                       ─────────────────                ────────────────────
 [[network.mcp]]                    writes, at each start ─────────▶ ~/.pi/agent/extensions/oillamp-mcp.js
 name = "my-knowledge-mcp"                                           ~/.config/opencode/plugins/oillamp-mcp.js
 url  = "https://mcp.corp…/mcp"                                      both: my-knowledge-mcp is at
 bearer_token_env = "MY_TOKEN"                                       http://127.0.0.1:3130/my-knowledge-mcp 

                                    sockets/host/mcp.sock  ◀──────── socat on 127.0.0.1:3130
                                      │ the first segment of the
                                      │ path names the server
                                      ▼
                                    POST https://mcp.corp…/mcp
                                    Authorization: Bearer <MY_TOKEN from the host's environment>
```

**The server's address and its token stay on the host.** The harnesses know each server only
by its address under oillamp's MCP relay inside the sandbox. oillamp sends each request on from
the host, over TLS for an `https` server, and adds the token from the variable that
`bearer_token_env` names, in the environment oillamp was started from. A token in the sandbox
could be read by the agent, and whatever the agent reads it can send anywhere. Like a forward, a
listed server is reached without the network rules, since the person named it.

**oillamp writes two files of its own, and none of the harnesses' configuration files.** pi
loads every extension in `~/.pi/agent/extensions`, and opencode every plugin in
`~/.config/opencode/plugins`. A server that the agent or the person sets up under the same name,
in pi's `mcp.json` or in an `opencode.json`, is the one that harness uses.

**The two configuration files merge by name.** A lamp's servers are added to those of
`~/.config/oillamp/config.toml`, and a lamp's server replaces the user's server of the same name
as a whole, so that no key of one, such as its token variable, sticks to the other.

The session in these scenarios is real, apart from the container. A stand-in MCP server listens on
this machine's loopback, and the scenarios send requests into the relay's socket as socat inside
the container does.
''')
@Subject([OilLamp, Lamp])
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Giving_The_Harnesses_Mcp_Servers_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host
    Path lamp

    /** A stand-in MCP server, on this machine's loopback, and what it received, one map per request. */
    HttpServer server
    final List<Map> received = new CopyOnWriteArrayList<>()

    /** Stand-in servers that speak raw bytes instead of HTTP, from [#rawServer]. */
    final List<ServerSocket> rawServers = new CopyOnWriteArrayList<>()

    final List<LampEvent> reported = new CopyOnWriteArrayList<>()
    Thread session

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
        lamp = host.lampPath()
        server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
        server.createContext('/') { HttpExchange exchange ->
            received << [method       : exchange.requestMethod,
                         path         : exchange.requestURI.toString(),
                         host         : exchange.requestHeaders.getFirst('Host'),
                         authorization: exchange.requestHeaders.getFirst('Authorization'),
                         body         : new String(exchange.requestBody.readAllBytes(), StandardCharsets.UTF_8)]
            byte[] answer = '{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"search_knowledge"}]}}'
                    .getBytes(StandardCharsets.UTF_8)
            exchange.responseHeaders.add('Content-Type', 'application/json')
            exchange.sendResponseHeaders(200, answer.length)
            exchange.responseBody.withCloseable { it.write(answer) }
        }
        server.start()
    }

    def cleanup() {
        if (session?.alive) {
            host.oillamp.run('stop', lamp.toString())
            session.join(20_000)
        }
        server?.stop(0)
        rawServers.each { it.close() }
    }

    // ─── the harnesses ─────────────────────────────────────────────────────────────────────

    def 'A session gives an MCP server that `oillamp.toml` lists to pi and to opencode, at its address inside the sandbox'() {
        reportInfo """
            Let's consider a person who wants the agent in a lamp to use the company's knowledge
            server. They list it in the lamp's `oillamp.toml` as a `[[network.mcp]]` entry with
            `name = "my-knowledge-mcp"` and the server's `url`, and start the session with
            `oillamp at <dir>`. They configure nothing inside the sandbox.

            As the session starts, oillamp writes a pi extension, `~/.pi/agent/extensions/oillamp-mcp.js`,
            and an opencode plugin, `~/.config/opencode/plugins/oillamp-mcp.js`, into the agent's
            home. Each names the server and its address inside the sandbox,
            `http://127.0.0.1:3130/my-knowledge-mcp`, under oillamp's MCP relay. Neither holds the
            server's real address, which only the session on the host uses.
        """
        given: 'a lamp whose `oillamp.toml` lists the server "my-knowledge-mcp" at `https://my.corp.example.com:8090/mcp`'
            host.givenConfig(lamp, withServers('''
                [[network.mcp]]
                name = "my-knowledge-mcp"
                url  = "https://my.corp.example.com:8090/mcp"
            '''))

        when: '`oillamp at <dir>` starts the session'
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'pi\'s extension registers "my-knowledge-mcp" at `http://127.0.0.1:3130/my-knowledge-mcp`'
            serversIn(piExtension()) == [[name: 'my-knowledge-mcp', url: 'http://127.0.0.1:3130/my-knowledge-mcp', description: '']]
            Files.readString(piExtension()).contains('pi.registerMcpServer(server.name')

        and: 'opencode\'s plugin adds the same server under the same name and address'
            serversIn(opencodePlugin()) == [[name: 'my-knowledge-mcp', url: 'http://127.0.0.1:3130/my-knowledge-mcp', description: '']]
            Files.readString(opencodePlugin()).contains('editor.set(server.name')

        and: 'neither file holds the server\'s real address'
            !Files.readString(piExtension()).contains('my.corp.example.com')
            !Files.readString(opencodePlugin()).contains('my.corp.example.com')

        and: 'the sandbox is told to start its MCP relay on port 3130'
            Files.readString(lamp.resolve('.oillamp/session/runtime.env')).contains("OILLAMP_MCP_PORT='3130'")
    }

    def 'A server taken out of `oillamp.toml` is gone from both harnesses at the next start, and with no server left, oillamp deletes its pi extension and opencode plugin'() {
        reportInfo """
            Let's consider a lamp that had two MCP servers, "my-knowledge-mcp" and "tickets", in one
            session. The person takes "tickets" out of `oillamp.toml` and starts the lamp again: the
            agent should not keep a server the file no longer lists. Then they take out
            "my-knowledge-mcp" as well.

            oillamp writes its pi extension and its opencode plugin anew at every start, from the
            servers that the configuration files list at that moment. After the second start, both
            name only "my-knowledge-mcp". A start with no server listed deletes both, and
            `runtime.env` leaves `OILLAMP_MCP_PORT` empty, so the sandbox starts no MCP relay.
        """
        given: 'a lamp that ran once with the servers "my-knowledge-mcp" and "tickets"'
            host.givenConfig(lamp, withServers('''
                [[network.mcp]]
                name = "my-knowledge-mcp"
                url  = "http://my.corp.example.com:8090/mcp"

                [[network.mcp]]
                name = "tickets"
                url  = "https://tickets.corp.example.com/mcp"
            '''))
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            assert serversIn(piExtension())*.name == ['my-knowledge-mcp', 'tickets']

        when: '"tickets" is taken out of `oillamp.toml`, and the lamp starts again'
            host.givenConfig(lamp, withServers('''
                [[network.mcp]]
                name = "my-knowledge-mcp"
                url  = "http://my.corp.example.com:8090/mcp"
            '''))
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'pi\'s extension and opencode\'s plugin name only "my-knowledge-mcp"'
            serversIn(piExtension())*.name == ['my-knowledge-mcp']
            serversIn(opencodePlugin())*.name == ['my-knowledge-mcp']

        when: '"my-knowledge-mcp" is taken out too, and the lamp starts again'
            host.givenConfig(lamp, 'schema_version = 1\n')
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'both files are gone, and `OILLAMP_MCP_PORT` in `runtime.env` is empty'
            !Files.exists(piExtension())
            !Files.exists(opencodePlugin())
            Files.readString(lamp.resolve('.oillamp/session/runtime.env')).contains("OILLAMP_MCP_PORT=''")
    }

    def 'oillamp leaves pi\'s `mcp.json` and opencode\'s `opencode.json` as they were, and its opencode plugin adds a server only under a name that opencode\'s configuration does not use'() {
        reportInfo """
            Let's consider an agent that set up MCP servers of its own inside the sandbox: "github"
            in pi's `~/.pi/agent/mcp.json`, and "my-knowledge-mcp" in opencode's
            `~/.config/opencode/opencode.json`, pointing at a test instance on port 9000. The lamp's
            `oillamp.toml` lists "my-knowledge-mcp" too, at the company's server. The agent's own setup
            must keep working as the agent wrote it.

            oillamp writes only its own two files, and changes neither configuration file. Each
            harness then lets its own configuration win. pi uses a server of its `mcp.json` in place
            of one that an extension registers under the same name; pi's documentation says so. The
            opencode plugin calls `editor.set` for a server only when `editor.get` finds no server
            of that name in opencode's configuration. This scenario checks the files; that pi 1.5.2
            and opencode 2.3.0 act on them this way was tried by hand against a stand-in server, as
            `docs/STATUS.md` records.
        """
        given: 'a lamp that has run once, and a `mcp.json` for pi and an `opencode.json` for opencode, each with a server the agent set up'
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var piSettings = '{"mcpServers":{"github":{"url":"https://api.githubcopilot.com/mcp/"}}}\n'
            var opencodeSettings = '{"mcp":{"servers":{"my-knowledge-mcp":{"type":"remote","url":"http://localhost:9000/mcp"}}}}\n'
            Files.writeString(agentHome().resolve('.pi/agent/mcp.json'), piSettings)
            Files.createDirectories(agentHome().resolve('.config/opencode'))
            Files.writeString(agentHome().resolve('.config/opencode/opencode.json'), opencodeSettings)

        and: 'an `oillamp.toml` that lists "my-knowledge-mcp" too'
            host.givenConfig(lamp, withServers('''
                [[network.mcp]]
                name = "my-knowledge-mcp"
                url  = "http://my.corp.example.com:8090/mcp"
            '''))

        when: 'the lamp starts again'
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        then: 'both configuration files are byte for byte as they were'
            Files.readString(agentHome().resolve('.pi/agent/mcp.json')) == piSettings
            Files.readString(agentHome().resolve('.config/opencode/opencode.json')) == opencodeSettings

        and: 'oillamp\'s opencode plugin sets a server only when `editor.get` finds none of that name'
            Files.readString(opencodePlugin()).contains('''\
                if (editor.get(server.name) === undefined)
                    editor.set(server.name, { type: "remote", url: server.url, oauth: false });''')
    }

    def 'A lamp that pins opencode 1 gets an opencode plugin written for opencode 1\'s plugin API'() {
        reportInfo """
            A lamp can pin opencode 1 with `versions = { opencode = "1.19.6" }` under `[agent_tools]`.
            opencode 1 and opencode 2 load plugins from the same directory,
            `~/.config/opencode/plugins`, but by different APIs. opencode 2 calls the `setup`
            function of the plugin's default export, and the plugin adds servers with
            `ctx.mcp.transform`. opencode 1 refuses a plugin whose default export has no `server`
            function: "must default export an object with server()". So a lamp that pins opencode 1
            gets a plugin whose `server` function returns a `config` hook. That hook adds each
            server to opencode's `config.mcp`, only under a name that `config.mcp` does not have
            yet.

            This scenario checks the file. That opencode 1.19.6 loads it, connects to the server,
            and keeps a server of the same name from an `opencode.json` was tried by hand against
            a stand-in server.
        """
        given: 'a lamp that pins opencode 1.19.6, and lists the server "my-knowledge-mcp"'
            host.givenConfig(lamp, withServers('''
                [[network.mcp]]
                name = "my-knowledge-mcp"
                url  = "https://my.corp.example.com/mcp"
            ''') + '\n[agent_tools]\nversions = { opencode = "1.19.6" }\n')

        when: '`oillamp at <dir>` starts the session'
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var plugin = Files.readString(opencodePlugin())

        then: 'opencode\'s plugin names "my-knowledge-mcp" at its address inside the sandbox'
            serversIn(opencodePlugin()) == [[name: 'my-knowledge-mcp', url: 'http://127.0.0.1:3130/my-knowledge-mcp', description: '']]

        and: 'its default export has a `server` function with a `config` hook, which adds a server only under a name `config.mcp` does not have'
            plugin.contains('server: async () => ({')
            plugin.contains('''\
                if (config.mcp[server.name] === undefined)
                    config.mcp[server.name] = { type: "remote", url: server.url, oauth: false };''')
            !plugin.contains('async setup(ctx)')
    }

    def '`~/AGENTS.md` lists each MCP server with its address in the sandbox and its description, and never its real address or token variable'() {
        reportInfo """
            The agent should know which servers it has and what they are for, so that it uses them
            and tells the person when one is missing. Programs other than pi and opencode, such as a
            script the agent writes, reach a server at its address inside the sandbox. So the guide
            `~/AGENTS.md` lists each server with that address and its `description`.

            The guide also says that a server the agent sets up itself under the same name is used
            instead. It does not name the server's real address or the variable its token is in:
            the agent has no use for either.
        """
        given: 'a lamp with the server "tickets", described, whose token is in `TICKETS_TOKEN`'
            host.givenConfig(lamp, withServers('''
                [[network.mcp]]
                name             = "tickets"
                url              = "https://tickets.corp.example.com/mcp"
                bearer_token_env = "TICKETS_TOKEN"
                description      = "The team's tickets, open and closed"
            '''))

        when: '`oillamp at <dir>` starts the session'
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var guide = Files.readString(agentHome().resolve('AGENTS.md'))

        then: 'its section "MCP servers" lists "tickets" at its address in the sandbox, with its description'
            guide.contains('## MCP servers')
            guide.contains('- `tickets` at `http://127.0.0.1:3130/tickets`: The team\'s tickets, open and closed')

        and: 'it says that a server the agent sets up under the same name is used instead'
            guide.contains('A server you set up\nyourself under the same name')

        and: 'it names neither the real address nor the token variable'
            !guide.contains('tickets.corp.example.com')
            !guide.contains('TICKETS_TOKEN')
    }

    // ─── the relay ─────────────────────────────────────────────────────────────────────────

    def 'The MCP relay sends a request to the server that the first segment of its path names, at that server\'s path, with the server\'s `Host` and the token from the host\'s environment'() {
        reportInfo """
            A harness in the sandbox reaches "my-knowledge-mcp" at
            `http://127.0.0.1:3130/my-knowledge-mcp`, oillamp's MCP relay. The session on the host
            reads the first segment of a request's path, `my-knowledge-mcp`, as the server's name, and
            sends the request on to that server's `url`, here the stand-in server's `/mcp`. What
            follows the name in the request's path, here `/events?session=7`, is added to the
            server's own path.

            The server receives its own host and port in the `Host` header. It receives the token
            from `MY_TOKEN`, the variable that `bearer_token_env` names, read from the environment
            oillamp was started from, as `Authorization: Bearer <token>`. The `Authorization`
            header the harness sent, here with a made-up token, is dropped: the sandbox never
            chooses what credential a server gets. The JSON-RPC body reaches the server unchanged,
            and the server's answer comes back through the relay.
        """
        given: 'the token `tok-abc-0123` in `MY_TOKEN` on the host, and a session with "my-knowledge-mcp" at the stand-in server\'s `/mcp`'
            host.machine { it.environmentVariable('MY_TOKEN', 'tok-abc-0123') }
            startASession("""
                [[network.mcp]]
                name             = "my-knowledge-mcp"
                url              = "http://127.0.0.1:${server.address.port}/mcp"
                bearer_token_env = "MY_TOKEN"
            """)

        when: 'a `tools/list` request for `/my-knowledge-mcp /events?session=7` arrives at the relay, with an `Authorization` header from the sandbox'
            var answer = ask(request(
                                'POST', '/my-knowledge-mcp/events?session=7',
                                '{"jsonrpc":"2.0","id":1,"method":"tools/list"}',
                                     'Authorization: Bearer made-up-in-the-sandbox'
                                ))

        then: 'the server received `POST /mcp/events?session=7` with its own address in `Host`, the token from the host, and the body unchanged'
            received.size() == 1
            received[0].method == 'POST'
            received[0].path == '/mcp/events?session=7'
            received[0].host == "127.0.0.1:${server.address.port}".toString()
            received[0].authorization == 'Bearer tok-abc-0123'
            received[0].body == '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'

        and: 'the relay passed back the server\'s answer, status and body'
            answer.startsWith('HTTP/1.1 200')
            answer.endsWith('{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"search_knowledge"}]}}')
    }

    def 'A server whose `bearer_token_env` is empty gets no `Authorization` header, even when the harness sent one'() {
        reportInfo """
            The knowledge server needs no token, so its entry has `bearer_token_env = ""`,
            which means the same as leaving the key out. oillamp then sends no `Authorization`
            header to the server. An `Authorization` header from the sandbox is dropped all the
            same: what credential a server receives is decided on the host, never in the sandbox.
        """
        given: 'a session with "my-knowledge-mcp" at the stand-in server, with `bearer_token_env = ""`'
            startASession("""
                [[network.mcp]]
                name             = "my-knowledge-mcp"
                url              = "http://127.0.0.1:${server.address.port}/mcp"
                bearer_token_env = ""
            """)

        when: 'a request for `/my-knowledge-mcp` arrives at the relay, with an `Authorization` header from the sandbox'
            var answer = ask(request('POST', '/my-knowledge-mcp', '{}', 'Authorization: Bearer made-up-in-the-sandbox'))

        then: 'the server answered 200 to a request that had no `Authorization` header'
            answer.startsWith('HTTP/1.1 200')
            received.size() == 1
            received[0].authorization == null
    }

    def 'When the token\'s variable is not set on the host, the relay answers 401, names the variable, and sends the server nothing'() {
        reportInfo """
            Let's consider a person who listed a server with `bearer_token_env = "TICKETS_TOKEN"`,
            but started oillamp from a shell where that variable is not set. The server would refuse
            a request without the token, in its own words, which say nothing about oillamp. So the
            relay sends nothing, and answers 401 itself, with a body that names the variable and
            says where it must be set. The agent can pass that on to the person.
        """
        given: 'a session with "tickets" at the stand-in server, whose token variable `TICKETS_TOKEN` is not set'
            startASession("""
                [[network.mcp]]
                name             = "tickets"
                url              = "http://127.0.0.1:${server.address.port}/mcp"
                bearer_token_env = "TICKETS_TOKEN"
            """)

        when: 'a request for `/tickets` arrives at the relay'
            var answer = ask(request('POST', '/tickets', '{}'))

        then: 'the relay answers 401, naming `TICKETS_TOKEN` and the environment oillamp is started from'
            answer.startsWith('HTTP/1.1 401')
            answer.contains('set TICKETS_TOKEN in the environment oillamp is started from')

        and: 'the server received nothing'
            received.isEmpty()
    }

    def 'A request for a server that the lamp does not list is answered 404, with the names of the servers it does list'() {
        reportInfo """
            An agent may guess a server's name, or use a name from an earlier session after the
            person took that server out. The relay sends nothing anywhere for a name the lamp does
            not list. It answers 404, with the names the lamp does list and the address each is
            reached at.
        """
        given: 'a session with the one server "my-knowledge-mcp"'
            startASession("""
                [[network.mcp]]
                name = "my-knowledge-mcp"
                url  = "http://127.0.0.1:${server.address.port}/mcp"
            """)

        when: 'a request for `/tickets` arrives at the relay'
            var answer = ask(request('POST', '/tickets', '{}'))

        then: 'the relay answers 404, naming "my-knowledge-mcp" and `http://127.0.0.1:3130/<name>`'
            answer.startsWith('HTTP/1.1 404')
            answer.contains('no MCP server called "tickets"')
            answer.contains('my-knowledge-mcp, each at http://127.0.0.1:3130/<name>')

        and: 'the server received nothing'
            received.isEmpty()
    }

    def 'The MCP relay speaks TLS to a server whose `url` writes the scheme in capitals, as `HTTPS://`, and sends it no request in plain text'() {
        reportInfo """
            URL schemes are case-insensitive, and `oillamp config check` accepts
            `url = "HTTPS://…"` as an `https` address. oillamp must then treat the address as
            `https` when the MCP relay connects to the server, and open a TLS connection.
            Otherwise the relay sends the request, with the server's bearer token in its
            `Authorization` header, in plain text over the network.

            In this scenario the server's `url` is `HTTPS://127.0.0.1:<port>/mcp`. At that port is
            a stand-in server that keeps the first bytes it receives and then closes the
            connection. A TLS connection starts with a handshake record, whose first byte is
            `0x16`; a plain-text request starts with its method, `POST`. The stand-in server
            speaks no TLS, so the relay cannot complete a handshake with it and answers 502.
        """
        given: 'the token `tok-abc-0123` in `MY_TOKEN` on the host, and a session with "my-knowledge-mcp" at `HTTPS://127.0.0.1:<port>/mcp`, where a stand-in server keeps the first bytes it receives'
            host.machine { it.environmentVariable('MY_TOKEN', 'tok-abc-0123') }
            var firstBytes = new java.util.concurrent.CompletableFuture<byte[]>()
            var port = rawServer { Socket connection ->
                byte[] buffer = new byte[4096]
                int read = connection.inputStream.read(buffer)
                firstBytes.complete(Arrays.copyOf(buffer, Math.max(read, 0)))
            }
            startASession("""
                [[network.mcp]]
                name             = "my-knowledge-mcp"
                url              = "HTTPS://127.0.0.1:${port}/mcp"
                bearer_token_env = "MY_TOKEN"
            """)

        when: 'a `tools/list` request for `/my-knowledge-mcp` arrives at the relay'
            var answer = ask(request('POST', '/my-knowledge-mcp', '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'))
            var received = firstBytes.get(10, TimeUnit.SECONDS)

        then: 'the first byte the server received is `0x16`, the start of a TLS handshake, and nothing it received holds the token'
            received.length > 0
            received[0] == (byte) 0x16
            !new String(received, StandardCharsets.ISO_8859_1).contains('tok-abc-0123')

        and: 'the relay answers 502, as it cannot complete a TLS handshake with the stand-in server'
            answer.startsWith('HTTP/1.1 502')
    }

    def 'When a harness closes its connection to an MCP server\'s event stream, the relay closes its connection to the server too, even while the server sends nothing'() {
        reportInfo """
            An MCP server can answer a request with an event stream (`Content-Type:
            text/event-stream`) and keep the response open, sending an event only when it has one.
            A harness that opens such a stream, for the server's notifications for instance,
            closes its connection when it no longer wants them, such as when the harness exits.
            The MCP relay must then close its connection to the server as well. Otherwise every
            stream a harness gave up holds a connection open for as long as the server stays
            quiet, and the connections that oillamp's relays and egress proxy have open together
            are limited to 512.

            The relay writes each request to the session's network log,
            `.oillamp/logs/network-<session>.jsonl`, with the channel `mcp:<name>`, once it has
            closed both connections. In this scenario a stand-in server answers with one event and
            then sends nothing more, without closing. The scenario reads the event, closes the
            connection to the relay, and waits up to 10 seconds for the request's line in the
            network log.
        """
        given: 'a session with "events" at a stand-in server that answers with one event and then keeps the connection open without sending anything'
            var port = rawServer { Socket connection ->
                var head = new StringBuilder()
                while (!head.toString().endsWith('\r\n\r\n')) {
                    int next = connection.inputStream.read()
                    if (next < 0) return
                    head.append((char) next)
                }
                connection.outputStream.write(('HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n'
                        + 'Cache-Control: no-cache\r\n\r\n'
                        + 'data: {"jsonrpc":"2.0","method":"notifications/tools/list_changed"}\n\n')
                        .getBytes(StandardCharsets.UTF_8))
                connection.outputStream.flush()
                Thread.sleep(Long.MAX_VALUE)
            }
            startASession("""
                [[network.mcp]]
                name = "events"
                url  = "http://127.0.0.1:${port}/mcp"
            """)

        when: 'the scenario sends `GET /events` to the relay, reads the first event of the stream, and closes its connection to the relay'
            var channel = SocketChannel.open(StandardProtocolFamily.UNIX)
            channel.connect(UnixDomainSocketAddress.of(mcpSocket()))
            channel.write(ByteBuffer.wrap(('GET /events HTTP/1.1\r\nHost: 127.0.0.1:3130\r\n'
                    + 'Accept: text/event-stream\r\n\r\n').getBytes(StandardCharsets.UTF_8)))
            var stream = Channels.newInputStream(channel)
            var seen = new StringBuilder()
            while (!seen.toString().contains('list_changed')) seen.append((char) stream.read())
            channel.close()

        then: 'within 10 seconds, the network log has a line for the request on the channel `mcp:events`'
            var deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline && !networkLogHas('"channel":"mcp:events"')) Thread.sleep(100)
            networkLogHas('"channel":"mcp:events"')
    }

    // ─── the configuration files ───────────────────────────────────────────────────────────

    def 'The servers of `~/.config/oillamp/config.toml` and of the lamp\'s file are added together, and a lamp\'s server replaces the user\'s of the same name as a whole'() {
        reportInfo """
            Let's consider a company whose servers "my-knowledge-mcp" and "tickets" are listed in each
            person's `~/.config/oillamp/config.toml`, for every lamp; "tickets" has a token in
            `TICKETS_TOKEN`. One lamp adds a server of its own, "drawings", and points
            "tickets" at a test instance that needs no token.

            The two files' `[[network.mcp]]` entries merge by name. The lamp gets all three servers:
            first the user's "my-knowledge-mcp", then the lamp's own "drawings" and "tickets". The
            lamp's "tickets" replaces the user's as a whole, so the user's `bearer_token_env` does
            not stick to the test instance. `oillamp config <dir> show-effective` prints the merged
            list, in which a server with a token says `(token from <variable>)`.
        """
        given: 'a user-wide file with "my-knowledge-mcp", and "tickets" with a token in `TICKETS_TOKEN`'
            host.givenGlobalConfig('''
                [[network.mcp]]
                name = "my-knowledge-mcp"
                url  = "http://my.corp.example.com:8090/mcp"

                [[network.mcp]]
                name             = "tickets"
                url              = "https://tickets.corp.example.com/mcp"
                bearer_token_env = "TICKETS_TOKEN"
            '''.stripIndent())

        and: 'a lamp whose file adds "drawings", and lists "tickets" at a test instance without a token'
            host.givenConfig(lamp, withServers('''
                [[network.mcp]]
                name = "drawings"
                url  = "https://drawings.corp.example.com/mcp"

                [[network.mcp]]
                name = "tickets"
                url  = "https://tickets-test.corp.example.com/mcp"
            '''))

        when: 'the lamp runs once, and then `oillamp config <dir> show-effective` runs'
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var shown = host.oillamp.run('config', lamp.toString(), 'show-effective')

        then: 'it prints "my-knowledge-mcp", then "drawings", then "tickets" at the test instance, with no token for it'
            shown.console().contains('mcp          my-knowledge-mcp http://my.corp.example.com:8090/mcp, '
                    + 'drawings https://drawings.corp.example.com/mcp, tickets https://tickets-test.corp.example.com/mcp\n')
            !shown.console().contains('TICKETS_TOKEN')

        and: 'the harnesses get the three servers in that order'
            serversIn(piExtension())*.name == ['my-knowledge-mcp', 'drawings', 'tickets']
    }

    def 'A setup script gives a lamp an MCP server with `--apply-config-toml`, and later a new address for it the same way, and each start gives the harnesses the server as `oillamp.toml` then lists it'() {
        reportInfo """
            Let's consider a setup script that gives a new lamp the company's knowledge server.
            oillamp has no command of its own for MCP servers: they are settings like any other, in
            `[[network.mcp]]` of `oillamp.toml`, which the harnesses get as a session starts. So the
            script passes the server's table to `oillamp at <dir> --apply-config-toml`, which saves
            it into the lamp's `oillamp.toml` and starts the lamp.

            Later the server moves. The script passes a table with the same `name` and the new
            `url`. Applied MCP servers merge by `name`, so the new table replaces the saved one as a
            whole, and the lamp's file still lists one server. To take a server away, a person
            deletes its table from `oillamp.toml`.
        """
        given: 'a path where no lamp exists yet'
            var file = lamp.resolve('oillamp.toml')

        when: 'the script starts the new lamp with the knowledge server at its first address, as applied TOML'
            assert host.oillamp.run('at', lamp.toString(), '--apply-config-toml', '''
                [[network.mcp]]
                name = "my-knowledge-mcp"
                url  = "http://my.corp.example.com:8090/mcp"
            '''.stripIndent()).succeeded()

        then: '`oillamp.toml` lists the server, and pi\'s extension and opencode\'s plugin name it'
            new TomlMapper().readTree(Files.readString(file)).at('/network/mcp').size() == 1
            serversIn(piExtension())*.name == ['my-knowledge-mcp']
            serversIn(opencodePlugin())*.name == ['my-knowledge-mcp']

        when: 'the script starts the lamp again with a table of the same name at the new address'
            assert host.oillamp.run('at', lamp.toString(), '--apply-config-toml', '''
                [[network.mcp]]
                name = "my-knowledge-mcp"
                url  = "https://knowledge.corp.example.com/mcp"
            '''.stripIndent()).succeeded()

        then: '`oillamp.toml` still lists one server, now at the new address, and `show-effective` says the same'
            var saved = new TomlMapper().readTree(Files.readString(file)).at('/network/mcp')
            saved.size() == 1
            saved.get(0).get('url').asText() == 'https://knowledge.corp.example.com/mcp'
            host.oillamp.run('config', lamp.toString(), 'show-effective').console()
                    .contains('mcp          my-knowledge-mcp https://knowledge.corp.example.com/mcp\n')
    }

    def '`oillamp config check` refuses #what in a `[[network.mcp]]` entry, and names the key'() {
        reportInfo """
            A `[[network.mcp]]` entry is checked as the lamp loads, so that a mistake is reported
            with the file and the key it is in, instead of as a tool that does not work later in a
            session. `name` is up to 32 lowercase letters, digits and dashes, and not `oillamp`,
            the name of oillamp's own MCP server for the host tools. `url` is an `http://` or
            `https://` address with a host, and without a user name, a password or a fragment.
            `bearer_token_env` is the name of an environment variable, or empty. Each name is
            listed once in a file.
        """
        given: 'a lamp whose `[[network.mcp]]` entry has #what'
            host.givenConfig(lamp, withServers(entries))

        when: '`oillamp config <dir> check` runs'
            var checked = host.oillamp.run('config', lamp.toString(), 'check')

        then: 'it fails with `OIL-CONFIG-004`, naming `#key` and saying "#says"'
            !checked.succeeded()
            checked.reported('OIL-CONFIG-004')
            checked.console().contains(key)
            checked.console().contains(says)

        where:
            what                                 | entries                                                                             || key                                     | says
            'a name with capitals and a space'   | '[[network.mcp]]\nname = "ABC Docs"\nurl = "http://abc.example.com/mcp"\n'          || 'network.mcp[0].name'                   | 'lowercase letters, digits and dashes'
            'the name of oillamp\'s own server'  | '[[network.mcp]]\nname = "oillamp"\nurl = "http://abc.example.com/mcp"\n'           || 'network.mcp[0].name'                   | 'oillamp\'s own MCP server'
            'no `url`'                           | '[[network.mcp]]\nname = "abc"\n'                                                   || 'network.mcp[0].url'                    | 'an http:// or https:// address'
            'an `ftp://` address'                | '[[network.mcp]]\nname = "abc"\nurl = "ftp://abc.example.com/mcp"\n'                || 'network.mcp[0].url'                    | 'an http:// or https:// address'
            'a password in the address'          | '[[network.mcp]]\nname = "abc"\nurl = "https://me:secret@abc.example.com/mcp"\n'    || 'network.mcp[0].url'                    | 'would reach the sandbox'
            'a token variable with a dash'       | '[[network.mcp]]\nname = "abc"\nurl = "http://abc.example.com/mcp"\nbearer_token_env = "MY-TOKEN"\n' || 'network.mcp[0].bearer_token_env' | 'the name of an environment variable'
            'the same name twice'                | '[[network.mcp]]\nname = "abc"\nurl = "http://a.example.com/mcp"\n\n[[network.mcp]]\nname = "abc"\nurl = "http://b.example.com/mcp"\n' || 'network.mcp[1].name' | '"abc" is listed twice'
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** An `oillamp.toml` with `schema_version` and the given `[[network.mcp]]` tables. */
    private static String withServers(String tables) {
        var lines = tables.readLines()
        int indent = lines.findAll { it.strip() }.collect { it.length() - it.stripLeading().length() }.min() ?: 0
        'schema_version = 1\n\n' + lines.collect { it.strip() ? it.substring(indent) : '' }.join('\n').strip() + '\n'
    }

    private Path agentHome() { Lamp.agentHome(lamp).orElseThrow() }

    private Path piExtension() { agentHome().resolve('.pi/agent/extensions/oillamp-mcp.js') }

    private Path opencodePlugin() { agentHome().resolve('.config/opencode/plugins/oillamp-mcp.js') }

    /** The servers a harness file names: the array oillamp writes after `const SERVERS =`. */
    private static List<Map> serversIn(Path file) {
        String text = Files.readString(file)
        int start = text.indexOf('const SERVERS = ') + 'const SERVERS = '.length()
        int end = text.indexOf(';\n', start)
        new JsonSlurper().parseText(text.substring(start, end)) as List<Map>
    }

    /** Starts a session of the lamp, after writing these `[[network.mcp]]` tables into `oillamp.toml` when given, and returns once it is up. */
    private void startASession(String tables = null) {
        if (tables != null) host.givenConfig(lamp, withServers(tables))
        host.machine { it.windowsStayOpenFor(Duration.ofSeconds(60)) }
        var oillamp = host.oillamp.observedBy { reported.add(it) }
        session = Thread.start { oillamp.run('at', lamp.toString()) }
        var deadline = System.currentTimeMillis() + 30_000
        while (!reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' }) {
            assert System.currentTimeMillis() < deadline : 'the session never came up'
            Thread.sleep(50)
        }
    }

    /** The relay's socket, reached the way socat in the container reaches it: through the short runtime path. */
    private Path mcpSocket() {
        try (var lamps = Files.list(host.runtime.resolve('oillamp'))) {
            lamps.findFirst().orElseThrow().resolve('sockets/host/mcp.sock')
        }
    }

    private static String request(String method, String path, String body, String... headers) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8)
        "${method} ${path} HTTP/1.1\r\nHost: 127.0.0.1:3130\r\nContent-Type: application/json\r\n" +
        headers.collect { it + '\r\n' }.join('') +
        "Content-Length: ${bytes.length}\r\n\r\n${body}"
    }

    /** A stand-in server on this machine's loopback that hands each connection to `handle` and returns its port; closed after the scenario. */
    private int rawServer(Closure handle) {
        var listening = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        rawServers << listening
        Thread.startDaemon {
            while (!listening.closed) {
                Socket connection
                try {
                    connection = listening.accept()
                } catch (IOException ignored) {
                    return
                }
                Thread.startDaemon {
                    try {
                        handle(connection)
                    } catch (IOException | InterruptedException ignored) {
                    } finally {
                        connection.close()
                    }
                }
            }
        }
        listening.localPort
    }

    /** Whether a line of the session's network log, `.oillamp/logs/network-<session>.jsonl`, contains `text`. */
    private boolean networkLogHas(String text) {
        var logs = lamp.resolve('.oillamp/logs')
        if (!Files.isDirectory(logs)) return false
        Files.list(logs).withCloseable { files ->
            files.filter { it.fileName.toString().startsWith('network-') }
                 .anyMatch { Files.readAllLines(it).any { it.contains(text) } }
        }
    }

    /** Sends one request as socat in the container would, and returns everything that comes back. */
    private String ask(String request) {
        var channel = SocketChannel.open(StandardProtocolFamily.UNIX)
        channel.connect(UnixDomainSocketAddress.of(mcpSocket()))
        channel.write(ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8)))
        var answer = new String(Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8)
        channel.close()
        answer
    }
}
