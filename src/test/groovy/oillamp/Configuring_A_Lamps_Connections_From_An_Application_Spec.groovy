package oillamp

import com.fasterxml.jackson.dataformat.toml.TomlMapper
import dev.lamp.Lamp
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
}
