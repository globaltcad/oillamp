package oillamp

import dev.cli.CliCommand
import dev.cli.LampAguiClient
import dev.cli.LampAguiServer
import dev.cli.LampAguiServing
import dev.cli.LampAguiToken
import dev.cli.LampEvent
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@Title('Seeing who uses the AG-UI server')
@Narrative('''
A person who sets up a chat app for their agent needs to know whether the app reached the lamp's
AG-UI server, and if it did not, why. The chat app often cannot say: it sees a refused connection,
or a status code. So the lamp's session says it, in the status it reports to the applications that
follow it, each `SessionStateChanged` event: `LampSessionStatus.agui()` is the AG-UI server the
session runs, with the address where it listens, the `[agui]` settings the session started it
with, and what programs did with it lately.

Each `LampAguiClient` there is the requests of one program, as their `User-Agent` header names
it, that the server answered the same way: served with a token, which it names by the first 8
hexadecimal digits of the token's SHA-256, or refused, for one reason. The server keeps the 16
most recent in memory, as long as it runs, and keeps nothing of a token it refused.

The scenarios run the lamp on a simulated machine, with a stand-in for the agent, and talk to the
server over real HTTP on this machine. The lamp accepts one token, `first-client-token`, whose
SHA-256 begins with `e907add8`.
''')
@Subject([LampAguiServer, LampAguiClient])
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Seeing_Who_Uses_The_AG_UI_Server_Spec extends Specification {

    static final String TOKEN_SHA256 = 'e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b'

    @TempDir Path tmp

    def 'The session reports where its AG-UI server listens and which settings it started it with, until the session ends'() {
        reportInfo '''
            A session reads the lamp's `oillamp.toml` as it starts, so the `[agui]` settings that a
            settings page reads from the file may differ from those of the server that runs. So the
            session reports the server it runs: its address on this machine, always plain `http`,
            and the `[agui]` settings it started the server with. Once the session has stopped, its
            status has no AG-UI server any more.
        '''
        given: 'a lamp whose `[agui]` sets `serve = "local"`, a free port, and one token'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Hello.' } }
            var port = new ServerSocket(0).withCloseable { it.localPort }
            host.givenConfig(host.lampPath(), """
                schema_version = 1

                [agui]
                serve = "local"
                port = ${port}
                tokens_as_sha256 = ["${TOKEN_SHA256}"]
            """.stripIndent())
            var reported = new CopyOnWriteArrayList<LampEvent>()

        when: 'an application starts the lamp and follows its session'
            var lamp = host.client.onEvent { reported << it }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        then: 'the session\'s status names the server\'s address, `http://127.0.0.1:<port>/`'
            var server = waitFor(reported) { it.agui().isPresent() }.agui().get()
            server.address() == URI.create("http://127.0.0.1:${port}/")

        and: 'the settings it started the server with: `serve` local, the port, and the token\'s SHA-256'
            server.settings().serve() == LampAguiServing.LOCAL
            server.settings().port() == port
            server.settings().tokensAsSha256().toList() == [TOKEN_SHA256]

        and: 'no program has used the server yet'
            server.clients().isEmpty()

        when: 'the application stops the lamp'
            lamp.stop()

        then: 'the last status, `stopped`, has no AG-UI server'
            var last = reported.findAll { it instanceof LampEvent.SessionStateChanged }.last() as LampEvent.SessionStateChanged
            last.status().state() == 'stopped'
            last.status().agui().isEmpty()

        cleanup:
            lamp?.close()
    }

    def 'The session of a lamp without `[agui]` reports no AG-UI server'() {
        given: 'a lamp without `[agui]`'
            var host = new ScenarioHost(tmp)
            host.machine { it.reallyRuns('ssh-keygen') }
            host.givenConfig(host.lampPath(), 'schema_version = 1\n')
            var reported = new CopyOnWriteArrayList<LampEvent>()

        when: 'an application starts the lamp and follows its session'
            var lamp = host.client.onEvent { reported << it }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        then: 'the `running` status has no AG-UI server'
            waitFor(reported) { it.state() == 'running' }.agui().isEmpty()

        cleanup:
            lamp?.close()
    }

    def 'The session reports a program the server served, with its `User-Agent` and which token it uses'() {
        reportInfo '''
            Let's consider a chat app that names itself `ChatApp/1.2 (Linux)` in its `User-Agent`
            header, and lists the agent's threads twice with the token `first-client-token`. The
            session reports one client: that program, served with the token whose SHA-256 begins
            with `e907add8`, two requests, and when the last came. The person can tell from the
            first digits which of their tokens the app uses, as the lamp's file lists each by its
            whole SHA-256.
        '''
        given: 'a running lamp that serves AG-UI on this machine, followed by an application'
            var running = runningLampWithAgui()

        when: 'the chat app lists the threads twice, `GET /threads`, with the token and its `User-Agent`'
            var before = java.time.Instant.now()
            2.times {
                assert running.client.request('GET', '/threads', ['Authorization': 'Bearer first-client-token', 'User-Agent': 'ChatApp/1.2 (Linux)']).status == 200
            }

        then: 'the session reports the program as served with the token `e907add8`, twice, the last time just now'
            var clients = waitFor(running.reported) { it.agui().map { it.clients().any { it.requests() == 2 } }.orElse(false) }.agui().get().clients()
            clients.size() == 1
            clients.first().program() == 'ChatApp/1.2 (Linux)'
            clients.first().answer() == new LampAguiClient.Answer.Served('e907add8', '')
            clients.first().requests() == 2
            !clients.first().last().isBefore(before.minusSeconds(1))

        cleanup:
            running?.lamp?.close()
    }

    def 'The session reports a chat app that signs in with a login by the login\'s username'() {
        reportInfo '''
            Let's consider a person who set up two ways into the lamp: the random token
            `first-client-token`, and the login of `alice` from the test vectors of
            `docs/AGUI.md`, listed in `logins_as_sha256` as the username and the SHA-256 of the
            token a chat app makes from `alice` and `correct horse battery staple`. A chat app on a
            phone, `Natter/0.3`, made that token and lists the agent's threads with it. The server
            compares the token's SHA-256 with every hash it has, and the session reports the chat
            app as served with the token whose SHA-256 begins with `55187a7b`, signed in as `alice`.
        '''
        given: 'a running lamp that serves AG-UI on this machine to `first-client-token` and to the login of `alice`'
            var running = runningLampWithAgui('{ alice = "55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037" }')

        when: 'the chat app lists the threads with the token made from `alice` and `correct horse battery staple`'
            var token = LampAguiToken.loginToken('alice', 'correct horse battery staple')
            var answer = running.client.request('GET', '/threads', ['Authorization': 'Bearer ' + token, 'User-Agent': 'Natter/0.3'])

        then: 'the server serves it'
            answer.status == 200

        and: 'the session reports `Natter/0.3` as served with the token `55187a7b` of the login `alice`'
            var clients = waitFor(running.reported) { it.agui().map { !it.clients().isEmpty() }.orElse(false) }.agui().get().clients()
            clients*.program() == ['Natter/0.3']
            clients*.answer() == [new LampAguiClient.Answer.Served('55187a7b', 'alice')]

        and: 'the session reports the login among the settings the server started with'
            waitFor(running.reported) { it.agui().isPresent() }.agui().get().settings().logins().toList() ==
                    [new LampAguiToken.Login('alice', '55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037')]

        cleanup:
            running?.lamp?.close()
    }

    def 'The session reports a request the server refused #how as `#answer.class.simpleName`, and keeps nothing of a refused token'() {
        reportInfo '''
            A chat app that is set up wrongly is refused before the agent sees anything, and the
            app may show no more than a status code. The session reports why the server refused
            it: no token, a token the lamp does not list, a web page whose origin
            `allowed_web_origins` does not list, or an address with a host name the server does not
            answer to. For a web page it names the page's origin, and for a host name the `Host`
            header, which the person may want to add to the lamp's settings.

            A token the server refused may be a mistyped password, so the server keeps nothing of
            it: neither the token nor its SHA-256 appears in the session's events.
        '''
        given: 'a running lamp that serves AG-UI on this machine, followed by an application'
            var running = runningLampWithAgui()

        when: 'a client sends a request #how'
            send(running.client)

        then: 'the session reports one client: the program the request named, with the refusal the table gives'
            var clients = waitFor(running.reported) { it.agui().map { !it.clients().isEmpty() }.orElse(false) }.agui().get().clients()
            clients*.answer() == [answer]
            clients*.program() == [program]

        and: 'no event of the session holds the refused token `second-client-token`, nor the first digits of its SHA-256, `953fd0e9`'
            running.reported.every { !it.toJson().contains('second-client-token') && !it.toJson().contains('953fd0e9') }

        cleanup:
            running?.lamp?.close()

        where:
            how                                                    | send                                                                                                                                         || answer                                                                  | program
            'without a token'                                      | { AgUiClient it -> it.request('GET', '/threads', ['User-Agent': 'ChatApp/1.2']) }                                                            || new LampAguiClient.Answer.NoToken()                                     | 'ChatApp/1.2'
            'with a token the lamp does not list'                  | { AgUiClient it -> it.request('GET', '/threads', ['Authorization': 'Bearer second-client-token', 'User-Agent': 'ChatApp/1.2']) }             || new LampAguiClient.Answer.UnknownToken()                                | 'ChatApp/1.2'
            'from the web page https://elsewhere.example'          | { AgUiClient it -> it.request('GET', '/threads', ['Authorization': 'Bearer first-client-token', 'Origin': 'https://elsewhere.example', 'User-Agent': 'Mozilla/5.0']) } || new LampAguiClient.Answer.OriginNotAllowed('https://elsewhere.example') | 'Mozilla/5.0'
            'addressed to `attacker.example`, without a User-Agent' | { AgUiClient it -> it.statusLineAddressedTo('attacker.example') }                                                                            || new LampAguiClient.Answer.HostNotServed('attacker.example')             | ''
    }

    def 'The session reports a `User-Agent` longer than 120 characters cut to 120, ending in `…`'() {
        reportInfo '''
            The `User-Agent` header is the client's own text, and can be long: some programs name
            every library they are built with. The session reports at most
            `LampAguiClient.LONGEST`, 120 characters, of it as the program, so that an application
            can show it on one line, and ends a text it cut with `…`, so that the person can tell
            that something is missing.
        '''
        given: 'a running lamp that serves AG-UI on this machine, followed by an application'
            var running = runningLampWithAgui()
            var userAgent = 'ChatApp/1.2 ' + (1..40).collect { "lib${it}" }.join(' ')
            assert userAgent.length() > 200

        when: 'a chat app lists the threads with the token and a `User-Agent` of more than 200 characters'
            assert running.client.request('GET', '/threads', ['Authorization': 'Bearer first-client-token', 'User-Agent': userAgent]).status == 200

        then: 'the session reports as the program the first 119 characters of the `User-Agent` and `…`'
            var clients = waitFor(running.reported) { it.agui().map { !it.clients().isEmpty() }.orElse(false) }.agui().get().clients()
            clients*.program() == [userAgent.substring(0, 119) + '…']
            clients.first().program().length() == 120

        cleanup:
            running?.lamp?.close()
    }

    def 'The server keeps the 16 programs that used it most recently'() {
        reportInfo '''
            The server keeps what programs did with it in memory, so it keeps only the 16 most
            recent `LampAguiClient`s: when a 17th program comes, the one whose last request is
            the oldest is no longer reported. The latest is reported first.
        '''
        given: 'a running lamp that serves AG-UI on this machine, followed by an application'
            var running = runningLampWithAgui()

        when: '17 programs, `ChatApp/1` to `ChatApp/17`, list the threads one after the other'
            (1..17).each {
                assert running.client.request('GET', '/threads', ['Authorization': 'Bearer first-client-token', 'User-Agent': "ChatApp/${it}".toString()]).status == 200
                Thread.sleep(5)
            }

        then: 'the session reports `ChatApp/17` to `ChatApp/2`, the latest first, and not `ChatApp/1`'
            var clients = waitFor(running.reported) { it.agui().map { it.clients().any { it.program() == 'ChatApp/17' } }.orElse(false) }.agui().get().clients()
            clients*.program() == (17..2).collect { "ChatApp/${it}".toString() }

        cleanup:
            running?.lamp?.close()
    }

    /**
     * A lamp that serves AG-UI on this machine to `first-client-token`, and to the logins in
     * `logins`, a TOML table, started by an application that follows it. `machine` adds to the
     * simulated machine, such as a clock that runs faster.
     */
    private Map runningLampWithAgui(String logins = '{}', Closure machine = { it }) {
        var host = new ScenarioHost(tmp)
        host.machine { machine(it.reallyRuns('ssh-keygen').agent { String prompt -> 'Hello.' }) }
        var port = new ServerSocket(0).withCloseable { it.localPort }
        host.givenConfig(host.lampPath(), """
            schema_version = 1

            [agui]
            serve = "local"
            port = ${port}
            tokens_as_sha256 = ["${TOKEN_SHA256}"]
            logins_as_sha256 = ${logins}
        """.stripIndent())
        var reported = new CopyOnWriteArrayList<LampEvent>()
        var lamp = host.client.onEvent { reported << it }.at(CliCommand.At.of(host.lampPath()))
        assert lamp.awaitRunning(Duration.ofSeconds(30))
        [lamp: lamp, reported: reported, client: new AgUiClient(port, 'first-client-token')]
    }

    /** The first session status in `reported` that `condition` holds for, waiting up to 30 seconds for it. */
    private static dev.cli.LampSessionStatus waitFor(List<LampEvent> reported, Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            var found = reported.find { it instanceof LampEvent.SessionStateChanged && condition(it.status()) }
            if (found != null) return (found as LampEvent.SessionStateChanged).status()
            Thread.sleep(50)
        }
        throw new AssertionError("the session never reported such a status: ${condition}" as Object)
    }
}
