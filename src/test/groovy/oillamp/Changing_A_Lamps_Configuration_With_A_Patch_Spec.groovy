package oillamp

import com.fasterxml.jackson.dataformat.toml.TomlMapper
import dev.cli.LampAcpConversations
import dev.cli.CliCommand
import dev.cli.LampAguiServing
import dev.cli.LampAguiToken
import dev.cli.LampConfig
import dev.cli.LampEvent
import dev.cli.LampHostAccess
import dev.cli.LampHostAccessGuards
import dev.cli.LampNetworkDecision
import dev.cli.LampWebPublishing
import dev.lamp.LampClient
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title
import sprouts.Tuple
import sprouts.ValueSet

import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@Title('Changing a lamp\'s configuration with a patch')
@Narrative('''
An application with settings pages reads a lamp's whole configuration as a `LampConfig`, which
`Config.ShowEffective` answers: the lamp's `oillamp.toml`, the user-wide file and the defaults,
merged, so that nothing in it is missing. It changes the configuration with a `LampConfig.Patch`,
which has the same tables and values, each of them optional. `Config.Apply` with a
`ConfigText.Patch` writes only what the patch has into the lamp's file, and answers with the
`LampConfig` the file then has. A list in a patch, such as the network rules or the MCP servers,
replaces the file's list as a whole, which is how an entry is removed.
''')
@Subject([LampConfig, CliCommand.ConfigText.Patch])
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class Changing_A_Lamps_Configuration_With_A_Patch_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen') }
    }

    def 'A patch writes only the tables and keys it has, as the TOML that `oillamp.toml` is written in'() {
        reportInfo """
            `LampConfig.Patch.toToml()` is what travels on the engine's standard input. A table
            that the patch does not have is not in it, nor is a key that the patch leaves empty.
            A list that is present is written whole, and an empty list as `[]`, so that it
            empties the file's list.
        """
        given: 'a patch that sets the autosave on startup, and empties the network rules and the MCP servers'
            var patch = LampConfig.Patch.none()
                    .withAutosave(new LampConfig.AutosavePatch(Optional.of(true), Optional.empty(), Optional.empty(),
                            Optional.empty(), Optional.empty()))
                    .withNetwork(new LampConfig.NetworkPatch(Optional.empty(), Optional.empty(), Optional.empty(),
                            Optional.of(Tuple.of(LampConfig.Network.Rule)), Optional.empty(),
                            Optional.of(Tuple.of(LampConfig.Network.McpServer))))

        expect: 'the TOML has `[autosave]` with `startup` alone, and the two empty lists under `[network]`'
            patch.toToml() == '[network]\nrules = []\nmcp = []\n[autosave]\nstartup = true\n'

        and: 'the patch that changes nothing writes nothing'
            LampConfig.Patch.none().toToml() == ''
    }

    def 'An application reads and changes what ACP clients may do, under `[acp]`'() {
        given: 'a lamp whose file only has its `schema_version`'
            var lamp = aLampThatHasRun('schema_version = 1\n')
            var read = new CliCommand.Config.ShowEffective(lamp, sprouts.ValueSet.of(CliCommand.Config.Flag))

        expect: 'clients may connect, and see only the conversations begun over ACP'
            host.client.run(read).acp() == new LampConfig.Acp(true, LampAcpConversations.BEGUN_OVER_ACP, true, true, true, Tuple.of(String))

        when: 'the application lets them see all, and takes away pictures, file contents and approving host access'
            var changed = host.client.run(new CliCommand.Config.Apply(lamp, new CliCommand.ConfigText.Patch(LampConfig.Patch.none()
                    .withAcp(new LampConfig.AcpPatch(Optional.empty(), Optional.of(LampAcpConversations.ALL), Optional.of(false), Optional.of(false), Optional.of(false), Optional.of(Tuple.of('ide'))))),
                    sprouts.ValueSet.of(CliCommand.Config.Flag)))

        then: 'the answer and the lamp have the change, and the value that was not in it is as before'
            changed.acp() == new LampConfig.Acp(true, LampAcpConversations.ALL, false, false, false, Tuple.of('ide'))
            host.client.run(read).acp() == changed.acp()
    }

    def 'An application reads the configuration of a lamp that has no settings of its own, with every default filled in'() {
        reportInfo """
            Let's consider a lamp that has run once, whose `oillamp.toml` sets nothing. The
            application sends `Config.ShowEffective` and is answered with the `LampConfig` the
            lamp's sessions would use: oillamp's shipped network rules, an AG-UI server that is
            off, and the other defaults.
        """
        given: 'a lamp that has run once, whose file only has its `schema_version`'
            var lamp = aLampThatHasRun('schema_version = 1\n')

        when: 'the application sends `Config.ShowEffective`'
            var config = host.settingsPage(lamp).config()

        then: 'the model service is Eden AI\'s EU endpoint, with the key in `EDENAI_API_KEY`'
            config.model() == new LampConfig.Model(URI.create('https://api.eu.edenai.run'), 'EDENAI_API_KEY')

        and: 'the network allows by default and has the two shipped rules, no forwards and no MCP servers'
            config.network().byDefault() == LampNetworkDecision.ALLOW
            config.network().rules()*.label() == ['Eden AI only through its EU endpoint',
                                                  'block private, internal and loopback ranges']
            config.network().rules()*.action().every { it == LampNetworkDecision.DENY }
            config.network().forwards().isEmpty()
            config.network().mcp().isEmpty()

        and: 'the AG-UI server is off, with the port 7700 and no token'
            config.agui() == new LampConfig.Agui(LampAguiServing.OFF, 7700, Tuple.of(String), Tuple.of(LampAguiToken.Login),
                                                 Tuple.of(String), Tuple.of(String), Optional.empty())

        and: 'the host is closed, the history may grow 2 GB and jobs do not wake the agent'
            config.hostAccess().may() == LampHostAccess.NOTHING
            config.history().maxGrowthGb() == 2d
            !config.schedule().enabled()
    }

    def 'A patch with a few values changes those values and leaves the rest of the configuration as it was'() {
        reportInfo """
            The application's settings page for the network changes the default, the logging
            of allowed connections and the model service, and nothing else. The patch has these
            three values. The answer, and a second read, have them changed and everything else
            as before, and the file gets no key that the patch did not have.
        """
        given: 'a lamp that has run once, and the configuration it has'
            var lamp = aLampThatHasRun('schema_version = 1\n')
            var settings = host.settingsPage(lamp)
            var before = settings.config()

        when: 'the application patches the network default to `DENY`, `log_allowed` to false and the model service'
            var after = settings.apply(LampConfig.Patch.none()
                    .withModel(new LampConfig.ModelPatch(Optional.of(URI.create('http://127.0.0.1:11434/v1')), Optional.empty()))
                    .withNetwork(new LampConfig.NetworkPatch(Optional.of(LampNetworkDecision.DENY), Optional.of(false),
                            Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty())))

        then: 'the answer has the three values changed, and a second read is the same'
            after.model().service() == URI.create('http://127.0.0.1:11434/v1')
            after.network().byDefault() == LampNetworkDecision.DENY
            !after.network().logAllowed()
            settings.config() == after

        and: 'everything else is as it was'
            after.model().keyEnv() == before.model().keyEnv()
            after.network().consoleDenied() == before.network().consoleDenied()
            after.network().rules() == before.network().rules()
            after.hostAccess() == before.hostAccess()
            after.web() == before.web()
            after.agui() == before.agui()
            after.schedule() == before.schedule()

        and: 'the file has `model.service`, `network.default` and `network.log_allowed`, and no other key'
            var saved = new TomlMapper().readTree(Files.readString(lamp.resolve('oillamp.toml')))
            saved.at('/model').properties()*.key == ['service']
            saved.at('/network').properties()*.key.toSet() == ['default', 'log_allowed'] as Set
    }

    def 'A patch that lists network rules and forwards replaces the lamp\'s lists, and an empty list empties them'() {
        reportInfo """
            A lamp without rules of its own has oillamp's two shipped ones. The application sends
            a patch with one rule that lets the company's package server through, and a forward to
            the company's model server. Those are now the lamp's rules and forwards: the shipped
            rules are not among them. Then it sends a patch with an empty list of forwards, which
            removes the forward, and leaves the rules.
        """
        given: 'a lamp that has run once'
            var lamp = aLampThatHasRun('schema_version = 1\n')
            var settings = host.settingsPage(lamp)
            var nexus = new LampConfig.Network.Rule('company packages', LampNetworkDecision.ALLOW,
                    Tuple.of(String, 'nexus.corp.example.com', '*.corp.example.com'), Tuple.of(String, '443', '8000-8100'),
                    Tuple.of(String, '10.0.0.0/8'))
            var llm = new LampConfig.Network.Forward('llm', 8000, 'llm.corp.example.com:8000')

        when: 'the application patches in the rule and the forward'
            var changed = settings.apply(LampConfig.Patch.none().withNetwork(networkPatch(Tuple.of(LampConfig.Network.Rule, nexus),
                    Tuple.of(LampConfig.Network.Forward, llm), Optional.empty())))

        then: 'the lamp\'s rules are exactly that rule, and its forwards exactly that forward'
            changed.network().rules() == Tuple.of(LampConfig.Network.Rule, nexus)
            changed.network().forwards() == Tuple.of(LampConfig.Network.Forward, llm)

        when: 'the application patches in an empty list of forwards'
            var emptied = settings.apply(LampConfig.Patch.none().withNetwork(new LampConfig.NetworkPatch(
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.of(Tuple.of(LampConfig.Network.Forward)), Optional.empty())))

        then: 'the lamp has no forward any more, and still has the rule'
            emptied.network().forwards().isEmpty()
            emptied.network().rules() == Tuple.of(LampConfig.Network.Rule, nexus)
    }

    def 'A patch removes an MCP server by listing the lamp\'s servers without it, and the user-wide servers are read apart and stay'() {
        reportInfo """
            Let's consider a user-wide configuration file that lists the company's "tickets" server
            for every lamp, and a lamp whose own file lists "wiki" and "drawings". `LampConfig.Network`
            keeps them apart: `mcp()` holds the lamp's own, `userWideMcp()` the user's, which
            the application shows but does not change. The application removes "drawings" with
            a patch whose `mcp` list has only "wiki". A patch with an empty list removes the
            last server too. The user-wide server is still there.
        """
        given: 'a user-wide file with "tickets", and a lamp that has run once and lists "wiki" and "drawings"'
            host.givenGlobalConfig('''
                schema_version = 1

                [[network.mcp]]
                name = "tickets"
                url  = "https://tickets.corp.example.com/mcp"
                bearer_token_env = "TICKETS_TOKEN"
                '''.stripIndent())
            var lamp = aLampThatHasRun('''
                schema_version = 1

                [[network.mcp]]
                name = "wiki"
                url  = "https://wiki.corp.example.com/mcp"
                description = "The company wiki."

                [[network.mcp]]
                name = "drawings"
                url  = "https://drawings.corp.example.com/mcp"
                '''.stripIndent())
            var settings = host.settingsPage(lamp)
            var wiki = new LampConfig.Network.McpServer('wiki', URI.create('https://wiki.corp.example.com/mcp'), '', 'The company wiki.')

        expect: 'the lamp\'s own servers are "wiki" and "drawings", and the user-wide one is "tickets"'
            settings.config().network().mcp()*.name() == ['wiki', 'drawings']
            settings.config().network().userWideMcp()*.name() == ['tickets']
            settings.config().network().userWideMcp()*.bearerTokenEnv() == ['TICKETS_TOKEN']

        when: 'the application patches in a list that has only "wiki"'
            var removed = settings.apply(LampConfig.Patch.none().withNetwork(new LampConfig.NetworkPatch(
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.of(Tuple.of(LampConfig.Network.McpServer, wiki)))))

        then: 'the lamp\'s own servers are "wiki" alone, as the application described it, and the file lists no "drawings"'
            removed.network().mcp() == Tuple.of(LampConfig.Network.McpServer, wiki)
            !Files.readString(lamp.resolve('oillamp.toml')).contains('drawings')

        when: 'the application patches in an empty list'
            var emptied = settings.apply(LampConfig.Patch.none().withNetwork(new LampConfig.NetworkPatch(
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.of(Tuple.of(LampConfig.Network.McpServer)))))

        then: 'the lamp has no server of its own, and the user-wide "tickets" is unchanged'
            emptied.network().mcp().isEmpty()
            emptied.network().userWideMcp()*.name() == ['tickets']
    }

    def 'A patch turns the AG-UI server off and on again, and the server keeps its port, its token hashes and its origins while it is off'() {
        reportInfo """
            Let's consider an application with a switch for the AG-UI server on a lamp's settings
            page. The application first serves on this machine, on port 7701, for one token, given
            as its SHA-256, and one web origin. Then it turns the server off, with a patch that has
            `serve` alone. The lamp's answer still holds the port, the token hash and the origin,
            so that a person who switches the server on again needs no new token. The patch
            that turns it on has `serve` alone too.
        """
        given: 'a lamp that has run once, and the SHA-256 of a token'
            var lamp = aLampThatHasRun('schema_version = 1\n')
            var settings = host.settingsPage(lamp)
            var tokenHash = 'ab' * 32

        when: 'the application patches `serve` to `LOCAL`, with a port, the hash and an origin'
            var serving = settings.apply(LampConfig.Patch.none().withAgui(new LampConfig.AguiPatch(
                    Optional.of(LampAguiServing.LOCAL), Optional.of(7701), Optional.of(Tuple.of(String, tokenHash)),
                    Optional.empty(), Optional.of(Tuple.of(String, 'https://chat.example.com')), Optional.empty())))

        then: 'the lamp serves locally with those values'
            serving.agui() == new LampConfig.Agui(LampAguiServing.LOCAL, 7701, Tuple.of(String, tokenHash),
                    Tuple.of(LampAguiToken.Login), Tuple.of(String, 'https://chat.example.com'), Tuple.of(String), Optional.empty())

        when: 'the application patches `serve` to `OFF`, with nothing else'
            var off = settings.apply(patchOfAgui(LampAguiServing.OFF))

        then: 'the server is off, and the port, the hash and the origin are as they were'
            off.agui() == new LampConfig.Agui(LampAguiServing.OFF, 7701, Tuple.of(String, tokenHash),
                    Tuple.of(LampAguiToken.Login), Tuple.of(String, 'https://chat.example.com'), Tuple.of(String), Optional.empty())

        when: 'the application patches `serve` to `LOCAL` again, with nothing else'
            var again = settings.apply(patchOfAgui(LampAguiServing.LOCAL))

        then: 'the server serves locally again, with the same port, hash and origin'
            again.agui() == serving.agui()
    }

    def 'A patch writes the AG-UI logins into `logins_as_sha256`, and a later patch without one of them removes it'() {
        reportInfo """
            Let's consider a settings page that adds logins for chat apps: each a username and the
            SHA-256 of the token a chat app makes from that username and a password. The page sends
            the whole list of logins in `AguiPatch.logins`, as it sends the whole list of token
            hashes. The lamp writes them as one TOML table, `logins_as_sha256`, with a key for each
            username, such as the precomposed `Zoë`, which TOML needs quoted. A later patch
            replaces the table as a whole, so a login the patch leaves out is gone from the file.
        """
        given: 'a lamp that has run once, and the logins of `alice` and `Zoë` from the contract\'s test vectors'
            var lamp = aLampThatHasRun('schema_version = 1\n')
            var settings = host.settingsPage(lamp)
            var alice = new LampAguiToken.Login('alice', '55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037')
            var zoe = new LampAguiToken.Login('Zo\u00eb', '40e5a792566e8ac52ad5a9cff06af1d75dff2d07dfbfccdf3fe4d1dde5f86635')

        when: 'the application patches `serve` to `LOCAL` on port 7701, with the two logins and no token hash'
            var both = settings.apply(LampConfig.Patch.none().withAgui(new LampConfig.AguiPatch(
                    Optional.of(LampAguiServing.LOCAL), Optional.of(7701), Optional.empty(),
                    Optional.of(Tuple.of(LampAguiToken.Login, alice, zoe)), Optional.empty(), Optional.empty())))

        then: 'the lamp serves with the two logins, in the order the patch had them'
            both.agui().serve() == LampAguiServing.LOCAL
            both.agui().logins().toList() == [alice, zoe]

        and: 'its `oillamp.toml` lists them in `logins_as_sha256`, `Zoë` quoted'
            Files.readString(lamp.resolve('oillamp.toml')).contains(
                    'logins_as_sha256 = { alice = "55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037", ' +
                    '"Zo\u00eb" = "40e5a792566e8ac52ad5a9cff06af1d75dff2d07dfbfccdf3fe4d1dde5f86635" }')

        when: 'the application patches the logins to `Zoë` alone'
            var one = settings.apply(LampConfig.Patch.none().withAgui(new LampConfig.AguiPatch(
                    Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.of(Tuple.of(LampAguiToken.Login, zoe)), Optional.empty(), Optional.empty())))

        then: 'the lamp has the login of `Zoë` alone: `alice` is gone'
            one.agui().logins().toList() == [zoe]
    }

    def 'A patch of the host access, the web servers, the history budget and the schedule is read back as it was written'() {
        reportInfo """
            Each table has its own patch type. The application sends one patch with four tables:
            the host access that lets the agent read and change files, with the checker and
            its instructions; the web servers, which are published on request; the history
            budget; and the schedule that wakes the agent for jobs. The answer has the
            values of each table as written, and the other tables, such as the autosave, as they were.
        """
        given: 'a lamp that has run once, and the autosave it has'
            var lamp = aLampThatHasRun('schema_version = 1\n')
            var settings = host.settingsPage(lamp)
            var autosave = settings.config().autosave()

        when: 'the application sends the patch'
            var written = settings.apply(LampConfig.Patch.none()
                    .withHostAccess(new LampConfig.HostAccessPatch(Optional.of(LampHostAccess.MAY_READ_CHANGE),
                            Optional.of(LampHostAccessGuards.ALLOWLISTS_CHECKER), Optional.of(Tuple.of(String, '~/Documents')),
                            Optional.of(Tuple.of(String, '~/Documents/notes')), Optional.of('Never touch ~/.ssh.')))
                    .withWeb(new LampConfig.WebPatch(Optional.of(LampWebPublishing.ASK),
                            Optional.of(Tuple.of(LampConfig.Web.ListedPort, new LampConfig.Web.ListedPort('site', 8080)))))
                    .withHistory(new LampConfig.HistoryPatch(Optional.of(0.5d)))
                    .withSchedule(new LampConfig.SchedulePatch(Optional.of(true), Optional.of(3), Optional.empty(),
                            Optional.empty(), Optional.empty(), Optional.of(45), Optional.empty(), Optional.empty())))

        then: 'each table has the values the patch gave'
            written.hostAccess() == new LampConfig.HostAccess(LampHostAccess.MAY_READ_CHANGE, LampHostAccessGuards.ALLOWLISTS_CHECKER,
                    Tuple.of(String, '~/Documents'), Tuple.of(String, '~/Documents/notes'), 'Never touch ~/.ssh.')
            written.web() == new LampConfig.Web(LampWebPublishing.ASK,
                    Tuple.of(LampConfig.Web.ListedPort, new LampConfig.Web.ListedPort('site', 8080)))
            written.history().maxGrowthGb() == 0.5d
            written.schedule().enabled()
            written.schedule().maxAgentJobs() == 3
            written.schedule().maxRunMinutes() == 45

        and: 'the schedule values the patch left empty are the defaults, and the autosave is as it was'
            written.schedule().minAgentIntervalMinutes() == 15
            written.autosave() == autosave

        and: 'reading the configuration again gives the same'
            settings.config() == written
    }

    def 'An application gives the token for an MCP server in the environment of the engine, where it wins over the server\'s `bearer_token_env`, and the token is in no file, no command line and not in the sandbox'() {
        reportInfo """
            Let's consider an application that keeps the token for the company's wiki server in
            its own secret store. It starts the lamp with `At.withMcpToken('wiki', token)`. The
            token goes to the engine in the variable `OILLAMP_MCP_TOKEN_WIKI`, and the command
            line only names that variable, with `--mcp-token-env wiki=OILLAMP_MCP_TOKEN_WIKI`,
            since every user of the machine can read a command line.

            The lamp's file lists "wiki" with `bearer_token_env = "WIKI_TOKEN"`, and that variable
            holds an old token on the host. The application's token wins: oillamp's MCP relay
            sends it to the server as `Authorization: Bearer <token>`. The harnesses in the
            sandbox reach the server only through the relay, so the token never enters the
            sandbox, and it is not written to `oillamp.toml` either.

            The application also gives a token for "drawings", which the lamp does not list. It
            is not used, and the session warns with `OIL-NET-015`.
        """
        given: 'a stand-in MCP server on this machine\'s loopback, which keeps the `Authorization` header of each request'
            var authorizations = new CopyOnWriteArrayList<String>()
            var server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
            server.createContext('/') { exchange ->
                authorizations << String.valueOf(exchange.requestHeaders.getFirst('Authorization'))
                exchange.requestBody.readAllBytes()
                byte[] body = '{"jsonrpc":"2.0","id":1,"result":{}}'.bytes
                exchange.sendResponseHeaders(200, body.length)
                exchange.responseBody.withCloseable { it.write(body) }
            }
            server.start()

        and: 'a lamp whose file lists "wiki" at the stand-in server, with its token in `WIKI_TOKEN`, which holds an old token'
            host.machine { it.environmentVariable('WIKI_TOKEN', 'old-token-from-the-environment') }
            var lamp = host.lampPath()
            host.givenConfig(lamp, """\
                schema_version = 1

                [[network.mcp]]
                name             = "wiki"
                url              = "http://127.0.0.1:${server.address.port}/mcp"
                bearer_token_env = "WIKI_TOKEN"
                """.stripIndent())

        when: 'the application starts the lamp with a token for "wiki" and one for "drawings"'
            var events = new CopyOnWriteArrayList<LampEvent>()
            var running = LampClient.launchedBy(host.launcher).onEvent { events << it }.at(CliCommand.At.of(lamp)
                    .withMcpToken('wiki', new CliCommand.Secret('tok-from-the-application-7f3a'))
                    .withMcpToken('drawings', new CliCommand.Secret('tok-for-a-server-the-lamp-lacks')))

        then: 'the session is running'
            running.awaitRunning(Duration.ofSeconds(30))

        and: 'the engine\'s command line names each server\'s variable but no token, and its environment holds the tokens'
            var engine = host.engines.first()
            engine.arguments.containsAll(['--mcp-token-env', 'drawings=OILLAMP_MCP_TOKEN_DRAWINGS,wiki=OILLAMP_MCP_TOKEN_WIKI'])
            !engine.arguments.any { it.contains('tok-') }
            engine.environment == [OILLAMP_MCP_TOKEN_WIKI: 'tok-from-the-application-7f3a',
                                   OILLAMP_MCP_TOKEN_DRAWINGS: 'tok-for-a-server-the-lamp-lacks']

        and: 'the session warned with `OIL-NET-015` about "drawings"'
            events.any { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-NET-015'
                         && it.problem().whatHappened().contains('"drawings"') }

        when: 'a request for "wiki" arrives at the MCP relay, as socat in the sandbox sends it'
            Path socket
            try (var lamps = Files.list(host.runtime.resolve('oillamp'))) {
                socket = lamps.findFirst().orElseThrow().resolve('sockets/host/mcp.sock')
            }
            var channel = SocketChannel.open(StandardProtocolFamily.UNIX)
            channel.connect(UnixDomainSocketAddress.of(socket))
            channel.write(java.nio.ByteBuffer.wrap(('POST /wiki HTTP/1.1\r\nHost: 127.0.0.1:3130\r\n'
                    + 'Content-Type: application/json\r\nContent-Length: 2\r\n\r\n{}').bytes))
            var answer = new String(Channels.newInputStream(channel).readAllBytes())
            channel.close()

        then: 'the server answered, and received the application\'s token, not the old one'
            answer.startsWith('HTTP/1.1 200')
            authorizations == ['Bearer tok-from-the-application-7f3a']

        and: 'neither the sandbox\'s `runtime.env`, nor pi\'s MCP extension in the agent\'s home, nor `oillamp.toml` holds the token'
            !Files.readString(lamp.resolve('.oillamp/session/runtime.env')).contains('tok-from-the-application')
            !Files.readString(dev.lamp.Lamp.agentHome(lamp).orElseThrow().resolve('.pi/agent/extensions/oillamp-mcp.js')).contains('tok-from-the-application')
            !Files.readString(lamp.resolve('oillamp.toml')).contains('tok-from-the-application')

        cleanup:
            running?.close()
            server?.stop(0)
    }

    private Path aLampThatHasRun(String toml) {
        var lamp = host.lampPath()
        host.givenConfig(lamp, toml)
        assert host.oillamp.run('at', lamp.toString()).succeeded()
        lamp
    }

    private static LampConfig.NetworkPatch networkPatch(Tuple<LampConfig.Network.Rule> rules,
                                                        Tuple<LampConfig.Network.Forward> forwards,
                                                        Optional<Tuple<LampConfig.Network.McpServer>> mcp) {
        new LampConfig.NetworkPatch(Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.of(rules), Optional.of(forwards), mcp)
    }

    private static LampConfig.Patch patchOfAgui(LampAguiServing serve) {
        LampConfig.Patch.none().withAgui(new LampConfig.AguiPatch(Optional.of(serve), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty()))
    }
}
