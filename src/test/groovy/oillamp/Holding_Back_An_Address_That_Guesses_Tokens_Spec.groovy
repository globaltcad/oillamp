package oillamp

import dev.cli.CliCommand
import dev.cli.LampAguiClient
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

@Title('Holding back an address that guesses tokens')
@Narrative('''
A login's token is made from a username and a password (`docs/AGUI.md`, "Tokens from a username
and a password"), and a person may choose a weak password. Each guess costs the guesser half a
second of PBKDF2 on their own machine, but the lamp's AG-UI server would check as many guesses as
they send. So the server counts, for each remote address, the tokens it refused as unknown: after
10 within one minute, it answers every request from that address that carries a token with
`429 Too Many Requests` and a `Retry-After` header, without looking at the token, until the oldest
of those 10 is a minute old. A right token from that address is held back too: otherwise a right
guess would still stand out at full speed. Tokens the server accepts are never counted.

The server keeps only the addresses and the times of the refusals. Behind a reverse proxy every
client comes from the proxy's address, so a guesser holds back the owner too, for that minute.

The scenarios run a lamp on a simulated machine whose AG-UI server accepts the random token
`first-client-token` and the login of `alice` from the contract's test vectors, and send it
requests over real HTTP from this machine, so from `127.0.0.1`.
''')
@Subject([LampAguiClient])
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Holding_Back_An_Address_That_Guesses_Tokens_Spec extends Specification {

    static final String TOKEN_SHA256 = 'e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b'
    static final String ALICE_SHA256 = '55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037'

    @TempDir Path tmp

    def 'After 10 unknown tokens from one address, the server answers its next requests with a token with `429` and `Retry-After`, the right token too'() {
        reportInfo '''
            Let's consider someone who guesses the password of `alice`: they send 10 requests, each
            with a token made from another password, and the server refuses each with `401`. The
            simulated machine's clock stands still, so the 10 refusals happened at the same moment,
            and the address is held back for a whole minute from then. The 11th request carries the
            right token of `alice`, and gets `429` with `Retry-After: 60` all the same. A request
            without a token guesses nothing, and still gets `401`. The session reports the guesser's
            requests as refused for too many unknown tokens, and none of its events holds a guessed
            token.
        '''
        given: 'a running lamp that serves AG-UI on this machine, followed by an application'
            var running = runningLampWithAgui()
            var guesses = (1..10).collect { LampAguiToken.loginToken('alice', "guess number ${it}") }

        when: 'a program, `Guesser/1.0`, lists the threads with 10 tokens made from wrong passwords'
            var refused = guesses.collect { running.client.request('GET', '/threads', bearer(it)).status }

        then: 'the server refuses each with `401`'
            refused == [401] * 10

        when: 'the program sends the right token of `alice`'
            var held = running.client.request('GET', '/threads', bearer(LampAguiToken.loginToken('alice', 'correct horse battery staple')))

        then: 'the server answers `429`, with `Retry-After: 60`, as the minute began with the first refusal'
            held.status == 429
            held.headers['retry-after'] == ['60']

        when: 'the program lists the threads without a token'
            var tokenless = running.client.request('GET', '/threads', ['User-Agent': 'Guesser/1.0'])

        then: 'the server answers `401`, as it does to any request without a token'
            tokenless.status == 401

        and: 'the session reports `Guesser/1.0` as refused for too many unknown tokens, beside its refusals for unknown tokens and for no token'
            var clients = waitFor(running.reported) { it.agui().map { it.clients().any { it.answer() instanceof LampAguiClient.Answer.TooManyUnknownTokens } }.orElse(false) }.agui().get().clients()
            clients.find { it.answer() instanceof LampAguiClient.Answer.TooManyUnknownTokens }.program() == 'Guesser/1.0'
            clients.find { it.answer() instanceof LampAguiClient.Answer.UnknownToken }.requests() == 10

        and: 'no event of the session holds one of the guessed tokens'
            running.reported.every { event -> guesses.every { !event.toJson().contains(it) } }

        cleanup:
            running?.lamp?.close()
    }

    def 'Accepted tokens never count: after 20 accepted tokens and 9 unknown ones, the address is not held back, and after a 10th unknown one it is'() {
        reportInfo '''
            A chat app in daily use sends the right token with every request, and must never be
            slowed down by them. Let's consider a chat app that lists the threads 20 times with
            `first-client-token`, then 9 times with a token that was taken out of the lamp's file.
            It is not held back: its next request with the right token is served. One more unknown
            token makes 10 within the minute, and then the right token gets `429`.
        '''
        given: 'a running lamp that serves AG-UI on this machine, followed by an application'
            var running = runningLampWithAgui()

        when: 'a chat app lists the threads 20 times with `first-client-token`, then 9 times with the removed token `old-client-token`'
            var accepted = (1..20).collect { running.client.request('GET', '/threads', bearer('first-client-token')).status }
            var refused = (1..9).collect { running.client.request('GET', '/threads', bearer('old-client-token')).status }

        then: 'the server serves the first 20 and refuses the 9 with `401`'
            accepted == [200] * 20
            refused == [401] * 9

        and: 'it still serves `first-client-token`'
            running.client.request('GET', '/threads', bearer('first-client-token')).status == 200

        when: 'the chat app sends `old-client-token` a 10th time, then `first-client-token`'
            var tenth = running.client.request('GET', '/threads', bearer('old-client-token')).status
            var next = running.client.request('GET', '/threads', bearer('first-client-token')).status

        then: 'the server refuses the 10th with `401`, and holds back the right token with `429`'
            tenth == 401
            next == 429

        cleanup:
            running?.lamp?.close()
    }

    def 'Once the minute of the 10 unknown tokens has passed, the server serves the address again'() {
        reportInfo '''
            The server holds an address back until the oldest of its 10 latest unknown tokens is a
            minute old, so that a person who mistyped and then fixed their password waits a minute
            at most. The simulated machine's clock runs 10 times as fast as a real one here, so the
            minute passes in 6 real seconds. The requests the server answered with `429` do not
            count as unknown tokens, so they do not make the wait longer.
        '''
        given: 'a running lamp that serves AG-UI on this machine, on a machine whose clock runs 10 times as fast, followed by an application'
            var running = runningLampWithAgui { it.clockRunsFaster(10) }

        when: 'a chat app lists the threads 10 times with the unknown token `old-client-token`'
            10.times { assert running.client.request('GET', '/threads', bearer('old-client-token')).status == 401 }

        then: 'its next request, with `first-client-token`, gets `429`'
            running.client.request('GET', '/threads', bearer('first-client-token')).status == 429

        when: 'the chat app sends `first-client-token` every half second of real time, for up to 20 real seconds'
            var statuses = []
            var deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline && (statuses.isEmpty() || statuses.last() != 200)) {
                Thread.sleep(500)
                statuses << running.client.request('GET', '/threads', bearer('first-client-token')).status
            }

        then: 'the server answers `429` until the minute has passed, then serves it'
            statuses.last() == 200
            statuses.findAll { it != 200 }.every { it == 429 }

        cleanup:
            running?.lamp?.close()
    }

    private static Map<String, String> bearer(String token) {
        ['Authorization': 'Bearer ' + token, 'User-Agent': 'Guesser/1.0']
    }

    /**
     * A lamp that serves AG-UI on this machine to `first-client-token` and to the login of
     * `alice`, started by an application that follows it. `machine` adds to the simulated
     * machine, such as a clock that runs faster.
     */
    private Map runningLampWithAgui(Closure machine = { it }) {
        var host = new ScenarioHost(tmp)
        host.machine { machine(it.reallyRuns('ssh-keygen').agent { String prompt -> 'Hello.' }) }
        var port = new ServerSocket(0).withCloseable { it.localPort }
        host.givenConfig(host.lampPath(), """
            schema_version = 1

            [agui]
            serve = "local"
            port = ${port}
            tokens_as_sha256 = ["${TOKEN_SHA256}"]
            logins_as_sha256 = { alice = "${ALICE_SHA256}" }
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
