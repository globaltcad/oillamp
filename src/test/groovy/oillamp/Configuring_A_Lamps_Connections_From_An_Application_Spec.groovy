package oillamp

import com.fasterxml.jackson.dataformat.toml.TomlMapper
import dev.lamp.Lamp
import dev.lamp.LampAguiServing
import dev.lamp.LampDirectory
import dev.lamp.LampEvent
import dev.lamp.LampExitStatus
import dev.lamp.LampFailedException
import dev.lamp.LampNetworkDecision
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Title
import sprouts.Tuple

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

@Title('Configuring a lamp\'s connections from an application')
@Narrative('''
An application built on oillamp, such as the desktop app Genies, gives a person settings pages for
what a lamp's sandbox may reach and what may reach it: the network policy in `[network]`, the MCP
servers in `[[network.mcp]]`, and the AG-UI server in `[agui]` of the lamp's `oillamp.toml`.

The application reads these settings with `LampDirectory`, which runs
`oillamp config <dir> show-effective` and gets each group of settings as an event of its own. It
writes them with `LampDirectory` too, which passes them as TOML on the standard input of
`oillamp config <dir> apply -`. That command merges the TOML into the file as
`oillamp at --apply-config` does, keeps the person's comments, writes the file only when the
result is a valid configuration, and refuses with `LAMP_BUSY` while a session runs the lamp,
because a session reads the file only as it starts. Each write returns the values as the file then
has them.
''')
@Subject([LampDirectory, OilLamp])
class Configuring_A_Lamps_Connections_From_An_Application_Spec extends Specification {

    @TempDir Path tmp

    // ─── the network policy ────────────────────────────────────────────────────────────────

    def 'An application reads oillamp\'s shipped network rules for a lamp whose `oillamp.toml` lists none, and writes a policy of its own, which it reads back as written'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` has no `[network]` table, as oillamp writes
            it for a new lamp. `LampDirectory.network()` reads what a session of the lamp would
            use: connections that no rule matches are allowed, both logging switches are on, and
            the rules are oillamp's two shipped ones, which refuse Eden AI's global endpoint
            `api.edenai.run` and the private, internal and loopback networks. There are no
            forwards.

            The person then switches the lamp to allow-list mode: `LampDirectory.network(Lamp.Network)`
            writes `default = "deny"`, no logging of allowed connections, one rule that allows the
            package registries on port 443 and on the ports 8000 to 8100, and a forward "llm" from
            port 8000 in the sandbox to `llm.corp.example.com:8000`. It returns these values as
            the file now has them, and `LampDirectory.network()` reads the same.
        """
        given: 'a lamp that has run once, with the `oillamp.toml` oillamp wrote for it'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var settings = Lamp.at(lamp).launchedBy(host.launcher)

        when: 'the application reads the network policy'
            var shipped = settings.network()

        then: 'connections no rule matches are allowed, both logging switches are on, and there are no forwards'
            shipped.byDefault() == LampNetworkDecision.ALLOW
            shipped.logAllowed()
            shipped.consoleDenied()
            shipped.forwards().isEmpty()

        and: 'the rules are the two shipped ones, each denying'
            shipped.rules().toList()*.label() == ['Eden AI only through its EU endpoint', 'block private, internal and loopback ranges']
            shipped.rules().toList()*.action() == [LampNetworkDecision.DENY, LampNetworkDecision.DENY]
            shipped.rules().first().hosts().toList() == ['api.edenai.run']
            shipped.rules().last().cidrs().toList().containsAll(['10.0.0.0/8', '192.168.0.0/16', '127.0.0.0/8'])

        when: 'the application writes `DENY` by default, no logging of allowed connections, one rule for the package registries and the forward "llm"'
            var wanted = new Lamp.Network(LampNetworkDecision.DENY, false, true,
                    Tuple.of(Lamp.Network.Rule, new Lamp.Network.Rule('package registries', LampNetworkDecision.ALLOW,
                            Tuple.of(String, 'registry.npmjs.org', '*.pythonhosted.org'),
                            Tuple.of(String, '443', '8000-8100'), Tuple.of(String))),
                    Tuple.of(Lamp.Network.Forward, new Lamp.Network.Forward('llm', 8000, 'llm.corp.example.com:8000')))
            var written = settings.network(wanted)

        then: 'it gets back the values it wrote, and reading again gives the same'
            written == wanted
            settings.network() == wanted

        and: 'the file sets `default`, `log_allowed` and `console_denied`, and lists that one rule and that one forward'
            var saved = new TomlMapper().readTree(Files.readString(lamp.resolve('oillamp.toml')))
            saved.at('/network/default').asText() == 'deny'
            !saved.at('/network/log_allowed').asBoolean()
            saved.at('/network/console_denied').asBoolean()
            saved.at('/network/rules').size() == 1
            saved.at('/network/rules/0/ports').collect { it.asText() } == ['443', '8000-8100']
            saved.at('/network/forwards').size() == 1
            saved.at('/network/forwards/0/target').asText() == 'llm.corp.example.com:8000'
    }

    def 'Writing a network policy replaces the rules and forwards of `oillamp.toml` as a whole, so a rule or forward the application leaves out is gone, and the person\'s comments stay'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` lists two rules of the person's own,
            "build mirror" and "no office", and a forward "llm". The person wrote a comment above
            the `[network]` table and one beside `default`.

            In a settings page, the person deletes the rule "no office" and the forward. The
            application writes the policy with `LampDirectory.network(Lamp.Network)`, holding only
            the rule "build mirror" and no forward. Rules and forwards are lists that replace each
            other as a whole, so the file then lists exactly that one rule and no forward, rather
            than a mix of old and new. The person's two comments stay where they were written.
        """
        given: 'a lamp whose `oillamp.toml` has two rules, a forward, and two comments of the person\'s own'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''\
                schema_version = 1

                # Only what the build needs.
                [network]
                default = "deny"   # nothing else, please

                [[network.rules]]
                label  = "build mirror"
                action = "allow"
                hosts  = ["mirror.build.example.com"]

                [[network.rules]]
                label  = "no office"
                action = "deny"
                cidrs  = ["10.0.0.0/8"]

                [[network.forwards]]
                name   = "llm"
                port   = 8000
                target = "llm.corp.example.com:8000"
                '''.stripIndent())
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var settings = Lamp.at(lamp).launchedBy(host.launcher)

        when: 'the application writes the policy it read, without the rule "no office" and without the forward'
            var read = settings.network()
            var written = settings.network(new Lamp.Network(read.byDefault(), read.logAllowed(), read.consoleDenied(),
                    read.rules().removeIf { it.label() == 'no office' }, Tuple.of(Lamp.Network.Forward)))

        then: 'it gets back one rule, "build mirror", and no forward'
            written.rules().toList()*.label() == ['build mirror']
            written.forwards().isEmpty()

        and: 'the file lists that one rule and no forward'
            var text = Files.readString(lamp.resolve('oillamp.toml'))
            var saved = new TomlMapper().readTree(text)
            saved.at('/network/rules').collect { it.get('label').asText() } == ['build mirror']
            saved.at('/network/forwards').isMissingNode() || saved.at('/network/forwards').isEmpty()

        and: 'the person\'s comment is still directly above `[network]`, and the one beside `default` still beside it'
            var lines = text.readLines()
            lines[lines.indexOf('[network]') - 1] == '# Only what the build needs.'
            lines.find { it.startsWith('default') } ==~ /default\s+= "deny"\s+# nothing else, please/
    }

    def '`LampDirectory.network` refuses #what, and leaves `oillamp.toml` as it was'() {
        reportInfo """
            What `LampDirectory.network(Lamp.Network)` writes must be a `[network]` table that the
            lamp's next session accepts, so the engine checks it by the same rules as the file
            itself: every rule has a label, which the refused program's `403` quotes; a network is
            an address with a prefix length; a forward's port is from 1024 to 65535; and so on.

            A value that breaks a rule is refused with a `LampFailedException` with the status
            `USAGE`, whose problem names the key, and the file is not written.
        """
        given: 'a lamp that has run once, with the `oillamp.toml` oillamp wrote for it'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var file = Files.readString(lamp.resolve('oillamp.toml'))

        when: 'the application writes a policy with #what'
            Lamp.at(lamp).launchedBy(host.launcher).network(new Lamp.Network(LampNetworkDecision.ALLOW, true, true,
                    Tuple.of(Lamp.Network.Rule, rules as Lamp.Network.Rule[]),
                    Tuple.of(Lamp.Network.Forward, forwards as Lamp.Network.Forward[])))

        then: 'it throws a `LampFailedException` with `USAGE`, whose problem names `#key`'
            var refused = thrown(LampFailedException)
            refused.status() == LampExitStatus.USAGE
            refused.problem().whatHappened().contains(key)

        and: 'the file is as it was'
            Files.readString(lamp.resolve('oillamp.toml')) == file

        where:
            what                         | rules                                                                                                                 | forwards                                                      || key
            'a rule with a blank label'  | [new Lamp.Network.Rule(' ', LampNetworkDecision.DENY, Tuple.of(String), Tuple.of(String), Tuple.of(String))]         | []                                                            || 'network.rules[0].label'
            'a network without a prefix' | [new Lamp.Network.Rule('office', LampNetworkDecision.DENY, Tuple.of(String), Tuple.of(String), Tuple.of(String, '10.0.0.0'))] | []                                                     || 'network.rules[0].cidrs'
            'a forward on port 80'       | []                                                                                                                    | [new Lamp.Network.Forward('llm', 80, 'llm.example.com:80')]   || 'network.forwards[0].port'
    }

    def '`LampDirectory.network` refuses to change `[network]` while a session runs, and the file stays as it was'() {
        reportInfo """
            A session reads `oillamp.toml` only as it starts, and its egress proxy checks every
            connection against the policy it read then. A change to `[network]` while it runs
            would not reach it, and the file would no longer say what the session does. So
            `LampDirectory.network(Lamp.Network)` throws a `LampFailedException` with the status
            `LAMP_BUSY` while a session runs the lamp, and writes nothing. Reading with
            `LampDirectory.network()` works all the same.
        """
        given: 'a lamp whose session runs'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var file = Files.readString(lamp.resolve('oillamp.toml'))
            host.machine { it.windowsStayOpenFor(Duration.ofSeconds(60)) }
            var reported = new CopyOnWriteArrayList<LampEvent>()
            var oillamp = host.oillamp.observedBy { reported.add(it) }
            var session = Thread.start { oillamp.run('at', lamp.toString()) }
            var deadline = System.currentTimeMillis() + 30_000
            while (!reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' }) {
                assert System.currentTimeMillis() < deadline : 'the session never came up'
                Thread.sleep(50)
            }
            var settings = Lamp.at(lamp).launchedBy(host.launcher)

        when: 'an application writes `DENY` by default with no rules'
            settings.network(new Lamp.Network(LampNetworkDecision.DENY, true, true, Tuple.of(Lamp.Network.Rule),
                    Tuple.of(Lamp.Network.Forward)))

        then: 'it throws a `LampFailedException` with `LAMP_BUSY`, and the file is as it was'
            var busy = thrown(LampFailedException)
            busy.status() == LampExitStatus.LAMP_BUSY
            Files.readString(lamp.resolve('oillamp.toml')) == file

        and: 'reading still works, and gives `ALLOW` by default'
            settings.network().byDefault() == LampNetworkDecision.ALLOW

        cleanup:
            host?.oillamp?.run('stop', lamp.toString())
            session?.join(20_000)
    }

    // ─── the MCP servers ───────────────────────────────────────────────────────────────────

    def 'An application reads a lamp\'s own MCP servers apart from those of `~/.config/oillamp/config.toml`, and removes one of the lamp\'s own, while the user-wide ones stay untouched'() {
        reportInfo """
            Let's consider a person whose `~/.config/oillamp/config.toml` lists the company's
            "my-knowledge-mcp" for every lamp, and a lamp whose `oillamp.toml` lists two servers of
            its own, "drawings" and "tickets", the latter with its token in `TICKETS_TOKEN`.

            `LampDirectory.mcpServers()` reads the two files' servers apart: `own()` holds the
            lamp's, `userWide()` the user-wide file's, so that a settings page can show the
            user-wide ones without offering to change them.

            The person removes "drawings" in the settings page. The application writes the lamp's
            own list with `LampDirectory.mcpServers(Tuple)`, holding only "tickets". Applied TOML
            merges MCP servers by name, which could never remove one, so the method runs
            `oillamp config <dir> apply - --replace network.mcp`, whose list replaces the file's
            as a whole. The lamp's file then lists only "tickets", with its token variable, and
            `~/.config/oillamp/config.toml` is byte for byte as it was.
        """
        given: 'a user-wide file with "my-knowledge-mcp"'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var userWideText = '''\
                [[network.mcp]]
                name = "my-knowledge-mcp"
                url  = "https://knowledge.corp.example.com/mcp"
                '''.stripIndent()
            host.givenGlobalConfig(userWideText)

        and: 'a lamp that has run once, whose file lists "drawings" and "tickets" with a token variable'
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''\
                schema_version = 1

                [[network.mcp]]
                name        = "drawings"
                url         = "https://drawings.corp.example.com/mcp"
                description = "The plant's technical drawings"

                [[network.mcp]]
                name             = "tickets"
                url              = "https://tickets.corp.example.com/mcp"
                bearer_token_env = "TICKETS_TOKEN"
                '''.stripIndent())
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var settings = Lamp.at(lamp).launchedBy(host.launcher)

        when: 'the application reads the MCP servers'
            var read = settings.mcpServers()

        then: '`own()` holds the lamp\'s two servers, as its file lists them, and `userWide()` the user\'s one'
            read.own() == Tuple.of(Lamp.McpServer,
                    new Lamp.McpServer('drawings', URI.create('https://drawings.corp.example.com/mcp'), '', 'The plant\'s technical drawings'),
                    new Lamp.McpServer('tickets', URI.create('https://tickets.corp.example.com/mcp'), 'TICKETS_TOKEN', ''))
            read.userWide() == Tuple.of(Lamp.McpServer,
                    new Lamp.McpServer('my-knowledge-mcp', URI.create('https://knowledge.corp.example.com/mcp'), '', ''))

        when: 'the application writes the lamp\'s own list without "drawings"'
            var written = settings.mcpServers(read.own().removeIf { it.name() == 'drawings' })

        then: 'it gets back "tickets" as the lamp\'s only server, and the user\'s server as before'
            written.own().toList()*.name() == ['tickets']
            written.userWide() == read.userWide()

        and: 'the lamp\'s file lists only "tickets", with its token variable'
            var saved = new TomlMapper().readTree(Files.readString(lamp.resolve('oillamp.toml')))
            saved.at('/network/mcp').collect { it.get('name').asText() } == ['tickets']
            saved.at('/network/mcp/0/bearer_token_env').asText() == 'TICKETS_TOKEN'

        and: 'the user-wide file is as it was'
            Files.readString(host.home.resolve('.config/oillamp/config.toml')) == userWideText

        when: 'the application writes an empty list'
            var none = settings.mcpServers(Tuple.of(Lamp.McpServer))

        then: 'the lamp has no servers of its own, the file lists none, and the user\'s server is still read'
            none.own().isEmpty()
            new TomlMapper().readTree(Files.readString(lamp.resolve('oillamp.toml'))).at('/network/mcp').isMissingNode()
            none.userWide().toList()*.name() == ['my-knowledge-mcp']
    }

    def 'Writing a lamp\'s MCP servers keeps the person\'s comment above the table of a server that stays'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` lists "wiki" and "tickets", each with a
            comment of the person's own directly above its `[[network.mcp]]` table. An application
            writes the lamp's own servers with `LampDirectory.mcpServers(Tuple)`, holding only
            "wiki", unchanged.

            `oillamp config <dir> apply` writes the whole file anew, and gives each comment of the
            person to the table it was written above. So the comment above "wiki" stays directly
            above its table, while "tickets" and its table are gone.
        """
        given: 'a lamp whose file lists "wiki" and "tickets", each below a comment of the person\'s own'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''\
                schema_version = 1

                # The team's wiki, read only.
                [[network.mcp]]
                name = "wiki"
                url  = "https://wiki.corp.example.com/mcp"

                # The ticket system.
                [[network.mcp]]
                name = "tickets"
                url  = "https://tickets.corp.example.com/mcp"
                '''.stripIndent())
            assert host.oillamp.run('at', lamp.toString()).succeeded()

        when: 'the application writes the lamp\'s own servers as only "wiki"'
            Lamp.at(lamp).launchedBy(host.launcher).mcpServers(Tuple.of(Lamp.McpServer,
                    new Lamp.McpServer('wiki', URI.create('https://wiki.corp.example.com/mcp'), '', '')))
            var lines = Files.readAllLines(lamp.resolve('oillamp.toml'))

        then: 'the comment about the wiki is still directly above the table of "wiki"'
            var wiki = lines.findIndexOf { it ==~ /name\s+= "wiki"/ }
            lines[wiki - 1] == '[[network.mcp]]'
            lines[wiki - 2] == '# The team\'s wiki, read only.'

        and: '"tickets" is gone'
            !lines.any { it.contains('tickets.corp.example.com') }
    }

    def '`oillamp config <dir> apply-toml --replace network.mcp` replaces the MCP servers of `oillamp.toml` as a whole, while `oillamp at --apply-config-toml` still merges them by name'() {
        reportInfo """
            Applied TOML merges `[[network.mcp]]` by each server's `name`: a server of the TOML
            replaces the file's server of the same name, and the file's other servers stay. That
            is how `oillamp at --apply-config-toml` and plain `oillamp config <dir> apply-toml`
            work, so a setup script can add one server without knowing the others.

            `--replace <key path>` on `oillamp config <dir> apply` and `apply-toml` makes the
            TOML's value at that key path replace the file's as a whole instead. Here a lamp lists
            "wiki" and "tickets". `oillamp at --apply-config-toml` with "drawings" adds it beside
            them. `oillamp config <dir> apply-toml --replace network.mcp` with "drawings" alone
            then leaves the file listing only "drawings".
        """
        given: 'a lamp that has run once, whose file lists "wiki" and "tickets"'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var lamp = host.lampPath()
            host.givenConfig(lamp, '''\
                schema_version = 1

                [[network.mcp]]
                name = "wiki"
                url  = "https://wiki.corp.example.com/mcp"

                [[network.mcp]]
                name = "tickets"
                url  = "https://tickets.corp.example.com/mcp"
                '''.stripIndent())
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var drawings = '[[network.mcp]]\nname = "drawings"\nurl = "https://drawings.corp.example.com/mcp"\n'

        when: '`oillamp at <dir> --apply-config-toml` runs with "drawings"'
            assert host.oillamp.run('at', lamp.toString(), '--apply-config-toml', drawings).succeeded()

        then: 'the file lists "wiki", "tickets" and "drawings"'
            new TomlMapper().readTree(Files.readString(lamp.resolve('oillamp.toml'))).at('/network/mcp')
                    .collect { it.get('name').asText() } == ['wiki', 'tickets', 'drawings']

        when: '`oillamp config <dir> apply-toml --replace network.mcp` runs with "drawings" alone'
            var replaced = host.oillamp.run('config', lamp.toString(), 'apply-toml', drawings, '--replace', 'network.mcp')

        then: 'it succeeds, and the file lists only "drawings"'
            replaced.succeeded()
            new TomlMapper().readTree(Files.readString(lamp.resolve('oillamp.toml'))).at('/network/mcp')
                    .collect { it.get('name').asText() } == ['drawings']
    }

    def '`LampDirectory.mcpServers` refuses to change the MCP servers while a session runs, and the file stays as it was'() {
        reportInfo """
            A session gives the harnesses the MCP servers as it starts, and its MCP relay sends
            requests only to the servers it read then. So `LampDirectory.mcpServers(Tuple)` throws
            a `LampFailedException` with the status `LAMP_BUSY` while a session runs the lamp, and
            writes nothing. Reading with `LampDirectory.mcpServers()` works all the same.
        """
        given: 'a lamp whose file lists "wiki", and whose session runs'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n\n[[network.mcp]]\nname = "wiki"\nurl = "https://wiki.corp.example.com/mcp"\n')
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var file = Files.readString(lamp.resolve('oillamp.toml'))
            host.machine { it.windowsStayOpenFor(Duration.ofSeconds(60)) }
            var reported = new CopyOnWriteArrayList<LampEvent>()
            var oillamp = host.oillamp.observedBy { reported.add(it) }
            var session = Thread.start { oillamp.run('at', lamp.toString()) }
            var deadline = System.currentTimeMillis() + 30_000
            while (!reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' }) {
                assert System.currentTimeMillis() < deadline : 'the session never came up'
                Thread.sleep(50)
            }
            var settings = Lamp.at(lamp).launchedBy(host.launcher)

        when: 'an application writes an empty list'
            settings.mcpServers(Tuple.of(Lamp.McpServer))

        then: 'it throws a `LampFailedException` with `LAMP_BUSY`, and the file is as it was'
            var busy = thrown(LampFailedException)
            busy.status() == LampExitStatus.LAMP_BUSY
            Files.readString(lamp.resolve('oillamp.toml')) == file

        and: 'reading still works, and gives "wiki"'
            settings.mcpServers().own().toList()*.name() == ['wiki']

        cleanup:
            host?.oillamp?.run('stop', lamp.toString())
            session?.join(20_000)
    }

    // ─── a token for an MCP server, kept by the application ───────────────────────────────

    def 'An application gives the token for an MCP server with `LampDirectory.mcpToken`, and the server receives it, while neither the sandbox, the engine\'s command line nor `oillamp.toml` holds it'() {
        reportInfo """
            Let's consider an application that keeps the token for the company's wiki server in
            its own secret store, rather than in an environment variable the lamp's
            `bearer_token_env` could name. It gives the token to `LampDirectory.mcpToken(String,
            String)` before `start()`. Like the model key, the token goes to the engine in its
            environment, as `OILLAMP_MCP_TOKEN_WIKI`, and only that variable's name goes on its
            command line, with `--mcp-token-env wiki=OILLAMP_MCP_TOKEN_WIKI`, since every user of
            the machine can read a process's command line.

            The lamp's file lists "wiki" with `bearer_token_env = "WIKI_TOKEN"`, and that variable
            holds an old token on the host. The application's token wins: oillamp's MCP relay sends
            it to the server as `Authorization: Bearer <token>`. The harnesses in the sandbox reach
            the server only through the relay, so the token never enters the sandbox: neither
            the sandbox's `runtime.env` nor pi's MCP extension holds it, and neither does
            `oillamp.toml`.

            The application also gives a token for "drawings", which the lamp does not list. That
            token is not used, and the session warns with `OIL-NET-015`.
        """
        given: 'a stand-in MCP server on this machine\'s loopback, which keeps the `Authorization` header of each request'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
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
            var running = Lamp.at(lamp).onEvent { events << it }
                    .mcpToken('wiki', 'tok-from-the-application-7f3a')
                    .mcpToken('drawings', 'tok-for-a-server-the-lamp-lacks')
                    .launchedBy(host.launcher).start()

        then: 'the session is running'
            running.awaitRunning(Duration.ofSeconds(30))

        and: 'the engine\'s command line names each server\'s variable, but no token, and its environment holds the tokens'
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
            var channel = java.nio.channels.SocketChannel.open(StandardProtocolFamily.UNIX)
            channel.connect(UnixDomainSocketAddress.of(socket))
            channel.write(java.nio.ByteBuffer.wrap(('POST /wiki HTTP/1.1\r\nHost: 127.0.0.1:3130\r\n'
                    + 'Content-Type: application/json\r\nContent-Length: 2\r\n\r\n{}').bytes))
            var answer = new String(java.nio.channels.Channels.newInputStream(channel).readAllBytes())
            channel.close()

        then: 'the server answered, and received the application\'s token, not the old one'
            answer.startsWith('HTTP/1.1 200')
            authorizations == ['Bearer tok-from-the-application-7f3a']

        and: 'neither the sandbox\'s `runtime.env`, nor pi\'s MCP extension in the agent\'s home, nor `oillamp.toml` holds the token'
            !Files.readString(lamp.resolve('.oillamp/session/runtime.env')).contains('tok-from-the-application')
            !Files.readString(Lamp.agentHome(lamp).orElseThrow().resolve('.pi/agent/extensions/oillamp-mcp.js')).contains('tok-from-the-application')
            !Files.readString(lamp.resolve('oillamp.toml')).contains('tok-from-the-application')

        cleanup:
            running?.close()
            server?.stop(0)
    }

    // ─── the AG-UI server ──────────────────────────────────────────────────────────────────

    def 'An application reads the AG-UI server of a lamp without `[agui]` as off, turns it on with a token, and turns it off again, keeping the token and the port'() {
        reportInfo """
            Let's consider a lamp whose `oillamp.toml` has no `[agui]` table, as every lamp made
            before the table existed. `LampDirectory.agui()` reads `LampAguiServing.OFF`, on the
            template's port 7700, with no token hashes, web origins or hosts.

            The person turns the server on for programs on this machine, with one token, whose
            SHA-256 the application writes in `tokens_as_sha256`, and a chat page at
            `https://chat.example.com`. `LampDirectory.agui(Lamp.Agui)` writes the five keys of
            `[agui]` and returns them as the file now has them.

            Later the person turns the server off. With `serve = "off"` oillamp does not check the
            other keys, but keeps them in the file and reads them back, so that a settings page
            can turn the server on again without the person making a new token.
        """
        given: 'a lamp that has run once, whose `oillamp.toml` has no `[agui]` table'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var lamp = host.lampPath()
            host.givenConfig(lamp, 'schema_version = 1\n')
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var settings = Lamp.at(lamp).launchedBy(host.launcher)
            var hash = 'e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b'

        expect: '`LampDirectory.agui()` reads `OFF` on port 7700, with nothing else'
            settings.agui() == new Lamp.Agui(LampAguiServing.OFF, 7700, Tuple.of(String), Tuple.of(String), Tuple.of(String))

        when: 'the application writes `LOCAL` on port 7701, with one token hash and the chat page as a web origin'
            var on = new Lamp.Agui(LampAguiServing.LOCAL, 7701, Tuple.of(String, hash),
                    Tuple.of(String, 'https://chat.example.com'), Tuple.of(String))
            var written = settings.agui(on)

        then: 'it gets back what it wrote, and reading again gives the same'
            written == on
            settings.agui() == on

        and: 'the file\'s `[agui]` table holds the five keys'
            var saved = new TomlMapper().readTree(Files.readString(lamp.resolve('oillamp.toml')))
            saved.at('/agui/serve').asText() == 'local'
            saved.at('/agui/port').asInt() == 7701
            saved.at('/agui/tokens_as_sha256').collect { it.asText() } == [hash]
            saved.at('/agui/allowed_web_origins').collect { it.asText() } == ['https://chat.example.com']
            saved.at('/agui/hosts').isEmpty()

        when: 'the application writes the same values with `OFF`'
            var off = new Lamp.Agui(LampAguiServing.OFF, 7701, on.tokensAsSha256(), on.allowedWebOrigins(), on.hosts())
            var writtenOff = settings.agui(off)

        then: 'it gets back `OFF` with the port, the token hash and the web origin it had'
            writtenOff == off
            settings.agui() == off
    }

    def '`LampDirectory.agui` refuses #what, and leaves `oillamp.toml` as it was'() {
        reportInfo """
            Whoever can use the AG-UI server can do what the agent can do, so when `serve` turns
            it on, the engine checks `[agui]` strictly, as the lamp's next session would: a port
            from 1024 to 65535, at least one token hash of 64 hexadecimal digits, web origins
            without a path, and host names only with `serve = "open"`.

            A value that breaks a rule is refused with a `LampFailedException` with the status
            `USAGE`, whose problem names the key, and the file is not written.
        """
        given: 'a lamp that has run once, with the `oillamp.toml` oillamp wrote for it'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var file = Files.readString(lamp.resolve('oillamp.toml'))

        when: 'the application writes `LOCAL` with #what'
            Lamp.at(lamp).launchedBy(host.launcher).agui(new Lamp.Agui(LampAguiServing.LOCAL, port,
                    Tuple.of(String, tokens as String[]), Tuple.of(String), Tuple.of(String, hosts as String[])))

        then: 'it throws a `LampFailedException` with `USAGE`, whose problem names `agui.#key`'
            var refused = thrown(LampFailedException)
            refused.status() == LampExitStatus.USAGE
            refused.problem().whatHappened().contains('agui.' + key)

        and: 'the file is as it was'
            Files.readString(lamp.resolve('oillamp.toml')) == file

        where:
            what                               | port | tokens                 | hosts                   || key
            'port 80'                          | 80   | ['a' * 64]             | []                      || 'port'
            'no token hash'                    | 7700 | []                     | []                      || 'tokens_as_sha256'
            'a token instead of its hash'      | 7700 | ['first-client-token'] | []                      || 'tokens_as_sha256'
            'a host name'                      | 7700 | ['a' * 64]             | ['agent.example.com']   || 'hosts'
    }

    def '`LampDirectory.agui` refuses to change `[agui]` while a session runs, and the file stays as it was'() {
        reportInfo """
            A session starts the AG-UI server as it starts, with what `[agui]` said then. A change
            while it runs would not reach it, and the file would no longer say what the session
            serves. So `LampDirectory.agui(Lamp.Agui)` throws a `LampFailedException` with the
            status `LAMP_BUSY` while a session runs the lamp, and writes nothing. Reading with
            `LampDirectory.agui()` works all the same.
        """
        given: 'a lamp whose session runs'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            var lamp = host.lampPath()
            assert host.oillamp.run('at', lamp.toString()).succeeded()
            var file = Files.readString(lamp.resolve('oillamp.toml'))
            host.machine { it.windowsStayOpenFor(Duration.ofSeconds(60)) }
            var reported = new CopyOnWriteArrayList<LampEvent>()
            var oillamp = host.oillamp.observedBy { reported.add(it) }
            var session = Thread.start { oillamp.run('at', lamp.toString()) }
            var deadline = System.currentTimeMillis() + 30_000
            while (!reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' }) {
                assert System.currentTimeMillis() < deadline : 'the session never came up'
                Thread.sleep(50)
            }
            var settings = Lamp.at(lamp).launchedBy(host.launcher)

        when: 'an application writes `LOCAL` with a token hash'
            settings.agui(new Lamp.Agui(LampAguiServing.LOCAL, 7700, Tuple.of(String, 'a' * 64), Tuple.of(String), Tuple.of(String)))

        then: 'it throws a `LampFailedException` with `LAMP_BUSY`, and the file is as it was'
            var busy = thrown(LampFailedException)
            busy.status() == LampExitStatus.LAMP_BUSY
            Files.readString(lamp.resolve('oillamp.toml')) == file

        and: 'reading still works, and gives `OFF`'
            settings.agui().serve() == LampAguiServing.OFF

        cleanup:
            host?.oillamp?.run('stop', lamp.toString())
            session?.join(20_000)
    }
}
