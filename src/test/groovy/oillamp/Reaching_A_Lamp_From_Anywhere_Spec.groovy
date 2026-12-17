package oillamp

import dev.cli.CliCommand
import dev.cli.LampAguiServing
import dev.cli.LampConfig
import dev.cli.LampEvent
import dev.cli.LampExitStatus
import spock.lang.Narrative
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyPairGenerator
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@Title('Reaching a lamp from anywhere')
@Narrative('''
`serve = "anywhere"` in `[agui]` of a lamp's `oillamp.toml` is for the person's own devices, such
as the phone of the person who owns the lamp, which reach the lamp's AG-UI server from anywhere,
also from mobile data on a holiday. The server itself listens on `127.0.0.1` only, exactly as with
`serve = "local"`; from outside, the only way in is the lamp's address.

The address is the lamp's identity: an Ed25519 key pair that the lamp keeps in
`.oillamp/keys/agui_ed25519` (private, PKCS#8, mode 0600) and `.oillamp/keys/agui_ed25519.pub`
(public, X.509), next to the SSH keys. The `oillamp.toml` names no key. The pair is made when both
files are missing, by `oillamp config <dir> apply` that sets `serve = "anywhere"`, or by a session
that starts with it, and never replaced once it exists: a new key is a new address, which every
device would have to learn again. The address is `LampConfig.Agui.identity()`: the 32 bytes of the
public key in lowercase base32 (RFC 4648, no padding), 52 characters. The configuration that
`config apply` and `config show-effective` answer with has it, and so do the settings in
`LampAguiServer.settings()`, which a running session reports in `LampSessionStatus.agui()`.

The scenarios run the lamp on a simulated machine, with a stand-in for the agent. The lamp
accepts one token, `first-client-token`.
''')
@Subject([LampAguiServing])
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Reaching_A_Lamp_From_Anywhere_Spec extends Specification {

    static final String TOKEN_SHA256 = 'e907add8a0b88e21b96b666d2636c2494041eca588d2931af211b6d8842c277b'

    @TempDir Path tmp

    def 'The first session with `serve = "anywhere"` makes the lamp\'s identity key, and reports its public key as 52 characters of base32'() {
        reportInfo '''
            Let's consider a lamp whose `[agui]` sets `serve = "anywhere"`, and that has never
            served anywhere: its `.oillamp/keys` directory holds no `agui_ed25519` yet. When its
            session starts, it makes the key pair. `agui_ed25519`, which can sign as the lamp, is
            readable by the person alone, mode 0600, in a directory that only the person can open,
            mode 0700.

            The session's status then reports `LampAguiServer.settings().identity()`: the public key's 32 raw
            bytes, which are the last 32 bytes of `agui_ed25519.pub`, as 52 lowercase base32
            characters. The server is on the same address as with `serve = "local"`,
            `http://127.0.0.1:<port>/`.
        '''
        given: 'a lamp whose `[agui]` sets `serve = "anywhere"`, and that has no `agui_ed25519`'
            var host = new ScenarioHost(tmp)
            var port = givenAnywhereLamp(host)
            assert !Files.exists(keyFile(host, 'agui_ed25519'))
            var reported = new CopyOnWriteArrayList<LampEvent>()

        when: 'an application starts the lamp and follows its session'
            var lamp = host.client.onEvent { reported << it }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var server = waitFor(reported).agui().get()

        then: '`agui_ed25519` exists, readable and writable by its owner only, in `.oillamp/keys`, which only its owner can open'
            PosixFilePermissions.toString(Files.getPosixFilePermissions(keyFile(host, 'agui_ed25519'))) == 'rw-------'
            PosixFilePermissions.toString(Files.getPosixFilePermissions(keyFile(host, 'agui_ed25519').parent)) == 'rwx------'

        and: 'the status\'s `identity` is the last 32 bytes of `agui_ed25519.pub` as 52 lowercase base32 characters'
            server.settings().identity().get() ==~ /[a-z2-7]{52}/
            server.settings().identity().get() == base32(Files.readAllBytes(keyFile(host, 'agui_ed25519.pub'))[-32..-1] as byte[])

        and: 'the server\'s address and `serve` are what the lamp\'s file says'
            server.address() == URI.create("http://127.0.0.1:${port}/")
            server.settings().serve() == LampAguiServing.ANYWHERE

        cleanup:
            lamp?.close()
    }

    def 'The lamp keeps its identity over a restart, and over turning `serve` off and back on'() {
        reportInfo '''
            Let's consider a lamp that has served with `serve = "anywhere"` and reported the
            identity `A`. The person stops the lamp and starts it again: its identity is `A`
            still, because the session finds `agui_ed25519` and uses it. The person then sets
            `serve = "off"`, starts the lamp, sets `serve = "anywhere"` and starts it once more:
            the identity is `A` again, because `serve = "off"` leaves the key where it is.
        '''
        given: 'a lamp with `serve = "anywhere"` that has run once and reported the identity `A`'
            var host = new ScenarioHost(tmp)
            var port = givenAnywhereLamp(host)
            var first = identityOfASession(host)

        when: 'the lamp is stopped and started again'
            var second = identityOfASession(host)

        then: 'it reports the same identity'
            second == first

        when: 'the file sets `serve = "off"` for one session, and `serve = "anywhere"` again after it'
            host.givenConfig(host.lampPath(), anywhereToml(port).replace('serve = "anywhere"', 'serve = "off"'))
            assert identityOfASession(host, false) == null
            host.givenConfig(host.lampPath(), anywhereToml(port))
            var third = identityOfASession(host)

        then: 'the identity is `A` still'
            third == first
    }

    def '`oillamp config <dir> apply-toml` with `serve = "anywhere"` makes the identity key at once, without a session, and the next session reports it'() {
        reportInfo '''
            Let's consider a lamp that has run once with `serve = "local"`, so it has no
            `agui_ed25519` yet, and an application that changes its file to `serve = "anywhere"`
            with `oillamp config <dir> apply-toml`, while the lamp sleeps. The application wants
            to show a QR code with the lamp's address right away, so the command makes the key
            pair then, as a session would: `agui_ed25519` with mode 0600, in `.oillamp/keys`
            with mode 0700. The next session finds the pair and reports its public key as
            `LampAguiServer.settings().identity()`, without making another.
        '''
        given: 'a lamp that has run once with `serve = "local"`, and has no `agui_ed25519`'
            var host = new ScenarioHost(tmp)
            givenAnywhereLamp(host, anywhereToml(0).replace('serve = "anywhere"', 'serve = "local"'))
            identityOfASession(host, false)
            assert !Files.exists(keyFile(host, 'agui_ed25519'))

        when: '`oillamp config <dir> apply-toml` sets `serve = "anywhere"`, with no session running'
            var outcome = host.oillamp.run('config', host.lampPath().toString(), 'apply-toml', '[agui]\nserve = "anywhere"\n')

        then: 'it succeeds, and both key files exist, the private one readable by its owner only, in a directory only its owner can open'
            outcome.succeeded()
            Files.exists(keyFile(host, 'agui_ed25519.pub'))
            PosixFilePermissions.toString(Files.getPosixFilePermissions(keyFile(host, 'agui_ed25519'))) == 'rw-------'
            PosixFilePermissions.toString(Files.getPosixFilePermissions(keyFile(host, 'agui_ed25519').parent)) == 'rwx------'

        when: 'the lamp starts'
            var publicKey = Files.readAllBytes(keyFile(host, 'agui_ed25519.pub'))
            var identity = identityOfASession(host)

        then: 'its identity is the public key that `apply-toml` made, and the file is unchanged'
            identity == base32(publicKey[-32..-1] as byte[])
            Files.readAllBytes(keyFile(host, 'agui_ed25519.pub')) == publicKey
    }

    def '`oillamp config <dir> apply-toml` with `serve = "anywhere"` refuses a broken key with `OIL-AGUI-002`, and changes neither the key nor `oillamp.toml`'() {
        reportInfo '''
            Let's consider a lamp that has run once with `serve = "local"`, whose
            `agui_ed25519` holds the text "not a key" and has no `agui_ed25519.pub`. Setting
            `serve = "anywhere"` with `oillamp config <dir> apply-toml` would need a key, and
            oillamp never makes a new one over a file that is there. So the command reports
            `OIL-AGUI-002` and leaves the key file and `oillamp.toml` as they were.
        '''
        given: 'a lamp that has run once with `serve = "local"`, and a broken `agui_ed25519`'
            var host = new ScenarioHost(tmp)
            givenAnywhereLamp(host, anywhereToml(0).replace('serve = "anywhere"', 'serve = "local"'))
            identityOfASession(host, false)
            Files.write(keyFile(host, 'agui_ed25519'), 'not a key'.bytes)
            var tomlBefore = Files.readString(host.lampPath().resolve('oillamp.toml'))

        when: '`oillamp config <dir> apply-toml` sets `serve = "anywhere"`'
            var outcome = host.oillamp.run('config', host.lampPath().toString(), 'apply-toml', '[agui]\nserve = "anywhere"\n')

        then: 'it fails with `OIL-AGUI-002`'
            !outcome.succeeded()
            outcome.reported('OIL-AGUI-002')

        and: 'the key file and `oillamp.toml` hold what they held, and there is no `agui_ed25519.pub`'
            new String(Files.readAllBytes(keyFile(host, 'agui_ed25519'))) == 'not a key'
            !Files.exists(keyFile(host, 'agui_ed25519.pub'))
            Files.readString(host.lampPath().resolve('oillamp.toml')) == tomlBefore
    }

    def 'An application that saves `serve = "anywhere"` gets the lamp\'s identity in the answer of `config apply`, and `show-effective` reads the same identity back'() {
        reportInfo '''
            Let's consider a settings page, such as Genies' AG-UI tab, that wants to show a QR code
            with the link `lamp:<identity>#token=<token>` as soon as the person saves
            `serve = "anywhere"`, while the lamp sleeps. The page sends a `LampConfig.Patch` with
            `serve = ANYWHERE` as `CliCommand.Config.Apply`. The lamp has no `agui_ed25519` yet,
            so `apply` makes the key pair, and its answer, a `LampConfig`, has the identity in
            `agui().identity()`: the last 32 bytes of `agui_ed25519.pub` as 52 lowercase base32
            characters.

            A later `CliCommand.Config.ShowEffective` answers with the same identity, and a second
            `apply`, here one that changes the port, keeps it: the key files are as they were.
        '''
        given: 'a lamp that has run once with `serve = "local"`, and has no `agui_ed25519`'
            var host = new ScenarioHost(tmp)
            givenAnywhereLamp(host, anywhereToml(0).replace('serve = "anywhere"', 'serve = "local"'))
            identityOfASession(host, false)
            var settings = host.settingsPage(host.lampPath())
            assert !Files.exists(keyFile(host, 'agui_ed25519'))

        when: 'the settings page applies a patch with `serve = ANYWHERE`'
            var saved = settings.apply(patchOfServe(LampAguiServing.ANYWHERE))

        then: 'the answer serves `ANYWHERE`, and its `identity` is the last 32 bytes of the new `agui_ed25519.pub` as 52 base32 characters'
            saved.agui().serve() == LampAguiServing.ANYWHERE
            var publicKey = Files.readAllBytes(keyFile(host, 'agui_ed25519.pub'))
            saved.agui().identity() == Optional.of(base32(publicKey[-32..-1] as byte[]))
            saved.agui().identity().get() ==~ /[a-z2-7]{52}/

        when: 'the settings page reads the configuration with `show-effective`, and then applies a patch that changes the port to 7711'
            var read = settings.config()
            var changed = settings.apply(LampConfig.Patch.none().withAgui(new LampConfig.AguiPatch(Optional.empty(), Optional.of(7711),
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty())))

        then: 'both answers have the same identity, and `agui_ed25519.pub` is unchanged'
            read.agui().identity() == saved.agui().identity()
            changed.agui().port() == 7711
            changed.agui().identity() == saved.agui().identity()
            Files.readAllBytes(keyFile(host, 'agui_ed25519.pub')) == publicKey
    }

    def '`show-effective` makes no identity key: a lamp whose file says `serve = "anywhere"` but that has no key answers with no identity'() {
        reportInfo '''
            `CliCommand.Config.ShowEffective` only reads. Let's consider a lamp whose
            `oillamp.toml` the person edited by hand to `serve = "anywhere"`, and that has never
            served with it, so `.oillamp/keys` holds no `agui_ed25519`. A settings page that reads
            the configuration gets `serve = ANYWHERE` with an empty `agui().identity()`, and the
            lamp still has no `agui_ed25519`: the key is made by `config apply` or by the next
            session, not by a read.
        '''
        given: 'a lamp that has run once with `serve = "local"`, whose file is then edited by hand to `serve = "anywhere"`'
            var host = new ScenarioHost(tmp)
            var port = givenAnywhereLamp(host, anywhereToml(0).replace('serve = "anywhere"', 'serve = "local"'))
            identityOfASession(host, false)
            host.givenConfig(host.lampPath(), anywhereToml(port))

        when: 'a settings page reads the configuration with `show-effective`'
            var read = host.settingsPage(host.lampPath()).config()

        then: 'it serves `ANYWHERE` with no identity, and there is still no `agui_ed25519`'
            read.agui().serve() == LampAguiServing.ANYWHERE
            read.agui().identity().isEmpty()
            !Files.exists(keyFile(host, 'agui_ed25519'))
    }

    def 'A settings page that saves `serve = "#serve"` gets no identity, and `config apply` makes no key'() {
        reportInfo '''
            The lamp's identity is for `serve = "anywhere"` alone. A `CliCommand.Config.Apply` with
            a patch that sets `serve` to `LOCAL` or `OPEN` makes no `.oillamp/keys/agui_ed25519`,
            and its answer has an empty `agui().identity()`.
        '''
        given: 'a lamp that has run once with `serve = "off"`'
            var host = new ScenarioHost(tmp)
            givenAnywhereLamp(host, anywhereToml(0).replace('serve = "anywhere"', 'serve = "off"'))
            identityOfASession(host, false)

        when: 'a settings page applies a patch with `serve = #serve`'
            var saved = host.settingsPage(host.lampPath()).apply(patchOfServe(LampAguiServing.valueOf(serve.toUpperCase())))

        then: 'the answer serves it with no identity, and there is no `agui_ed25519`'
            saved.agui().serve().configName() == serve
            saved.agui().identity().isEmpty()
            !Files.exists(keyFile(host, 'agui_ed25519'))

        where:
            serve << ['local', 'open']
    }

    def 'A session with `serve = "local"` or `"open"` reports no identity, and makes no key'() {
        reportInfo '''
            The lamp's identity is for `serve = "anywhere"` alone. With `serve = "local"` or
            `serve = "open"`, `LampAguiServer.settings().identity()` is empty, and the session does not make
            `.oillamp/keys/agui_ed25519`.
        '''
        given: 'a lamp whose `[agui]` sets `serve = "#serve"`'
            var host = new ScenarioHost(tmp)
            var port = givenAnywhereLamp(host, anywhereToml(0).replace('serve = "anywhere"', "serve = \"${serve}\""))

        when: 'an application starts the lamp and follows its session'
            var reported = new CopyOnWriteArrayList<LampEvent>()
            var lamp = host.client.onEvent { reported << it }.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            var server = waitFor(reported).agui().get()

        then: 'the status has no identity, and there is no `agui_ed25519`'
            server.settings().identity().isEmpty()
            !Files.exists(keyFile(host, 'agui_ed25519'))

        cleanup:
            lamp?.close()

        where:
            serve << ['local', 'open']
    }

    def 'A broken key file stops the session with `OIL-AGUI-002`, and the key files stay as they are'() {
        reportInfo '''
            Let's consider a lamp with `serve = "anywhere"` whose `agui_ed25519` holds the text
            "not a key", or whose `agui_ed25519.pub` is the public key of another pair. The
            session cannot know which address the person's devices hold, so it does not make a new
            key: it does not start, and reports `OIL-AGUI-002`, which names both files and says that
            deleting both makes a new address that every device must scan again. Both files are
            as they were.
        '''
        given: 'a lamp with `serve = "anywhere"` that has made its key, and a file that is broken: #broken'
            var host = new ScenarioHost(tmp)
            givenAnywhereLamp(host)
            identityOfASession(host)
            var other = KeyPairGenerator.getInstance('Ed25519').generateKeyPair()
            Files.write(keyFile(host, file), content(other))
            var privateBefore = Files.readAllBytes(keyFile(host, 'agui_ed25519'))
            var publicBefore = Files.readAllBytes(keyFile(host, 'agui_ed25519.pub'))

        when: '`oillamp at <dir>` starts the session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session does not start, and reports `OIL-AGUI-002`, which names both files and says to delete both for a new address'
            !outcome.succeeded()
            outcome.reported('OIL-AGUI-002')
            outcome.console().contains('.oillamp/keys/agui_ed25519')
            outcome.console().contains('agui_ed25519.pub')
            outcome.console().contains('delete both files')
            outcome.console().contains('every device must scan its QR code again')

        and: 'both files hold what they held'
            Files.readAllBytes(keyFile(host, 'agui_ed25519')) == privateBefore
            Files.readAllBytes(keyFile(host, 'agui_ed25519.pub')) == publicBefore

        where:
            broken                                        | file               | content
            'the private key is not a key'                | 'agui_ed25519'     | { 'not a key'.bytes }
            'the public key is another pair\'s'           | 'agui_ed25519.pub' | { it.public.encoded }
    }

    def 'A key file that is missing while the other exists stops the session with `OIL-AGUI-002`'() {
        reportInfo '''
            Let's consider a lamp with `serve = "anywhere"` whose `agui_ed25519.pub` was deleted
            after its first session, while `agui_ed25519` is still there. The session does not
            make a new pair over the private key that is left, which would give the lamp a new
            address: it does not start, and reports `OIL-AGUI-002`, which says which file is missing.
        '''
        given: 'a lamp with `serve = "anywhere"` whose `agui_ed25519.pub` was deleted after the first session'
            var host = new ScenarioHost(tmp)
            givenAnywhereLamp(host)
            identityOfASession(host)
            Files.delete(keyFile(host, 'agui_ed25519.pub'))
            var privateBefore = Files.readAllBytes(keyFile(host, 'agui_ed25519'))

        when: '`oillamp at <dir>` starts the session'
            var outcome = host.oillamp.run('at', host.lampPath().toString())

        then: 'the session does not start, and reports `OIL-AGUI-002`, which says that `agui_ed25519.pub` is missing'
            !outcome.succeeded()
            outcome.reported('OIL-AGUI-002')
            outcome.console().contains('agui_ed25519.pub is missing')

        and: '`agui_ed25519` holds what it held, and there is still no `agui_ed25519.pub`'
            Files.readAllBytes(keyFile(host, 'agui_ed25519')) == privateBefore
            !Files.exists(keyFile(host, 'agui_ed25519.pub'))
    }

    def 'oillamp refuses `hosts` with `serve = "anywhere"`'() {
        reportInfo '''
            `hosts` names the host names a reverse proxy reaches the server by, which only
            `serve = "open"` has. With `serve = "anywhere"` the server listens on `127.0.0.1`, and
            the person's devices come in through the lamp's address, so `hosts = ["agent.example.com"]`
            means the person expected something else. `oillamp config <dir> check` refuses it with
            `OIL-CONFIG-004`, names `agui.hosts`, and says that hosts are for `serve = "open"`.
        '''
        given: 'a lamp whose `[agui]` sets `serve = "anywhere"` and `hosts = ["agent.example.com"]`'
            var host = new ScenarioHost(tmp)
            givenAnywhereLamp(host, anywhereToml(0) + 'hosts = ["agent.example.com"]\n')

        when: '`oillamp config <dir> check` runs'
            var outcome = host.oillamp.run('config', host.lampPath().toString(), 'check')

        then: 'it reports `OIL-CONFIG-004` for `agui.hosts`, and says that hosts are for `serve = "open"`'
            outcome.status() == LampExitStatus.USAGE
            outcome.reported('OIL-CONFIG-004')
            outcome.console().contains('agui.hosts')
            outcome.console().contains('expected no hosts with serve = "anywhere"')
            outcome.console().contains('hosts are for serve = "open"')
    }

    @Requires({ nonLoopbackAddress() != null })
    def 'The server of `serve = "anywhere"` answers on the loopback address, and refuses a connection to the machine\'s other addresses'() {
        reportInfo '''
            Whoever is on the person's network must not reach the lamp's AG-UI server, only the
            meeting point does, from the same machine. So with `serve = "anywhere"` the server
            listens on `127.0.0.1` only: a request with the token `first-client-token` to
            `http://127.0.0.1:<port>/` is answered, while a connection to the same port on the
            machine's own network address is refused.
        '''
        given: 'a running lamp with `serve = "anywhere"`'
            var host = new ScenarioHost(tmp)
            var port = givenAnywhereLamp(host)
            var lamp = host.client.at(CliCommand.At.of(host.lampPath()))
            assert lamp.awaitRunning(Duration.ofSeconds(30))

        when: 'a client with the token sends a run to `http://127.0.0.1:<port>/`'
            var answer = new AgUiClient(port, 'first-client-token').run([threadId: 'thread-1', runId: 'run-1',
                    messages: [[id: 'user-1', role: 'user', content: 'Hi']]])

        then: 'the server answers `200`'
            answer.status == 200

        when: 'a program connects to the same port on the machine\'s network address'
            new Socket(nonLoopbackAddress(), port).close()

        then: 'the connection is refused'
            thrown(ConnectException)

        cleanup:
            lamp?.close()
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    static InetAddress nonLoopbackAddress() {
        NetworkInterface.networkInterfaces.toList()
                .findAll { it.up && !it.loopback }
                *.inetAddresses*.toList().flatten()
                .find { it instanceof Inet4Address } as InetAddress
    }

    private static String anywhereToml(int port) {
        """
            schema_version = 1

            [agui]
            serve = "anywhere"
            port = ${port}
            tokens_as_sha256 = ["${TOKEN_SHA256}"]
        """.stripIndent()
    }

    /** Writes the lamp's file with a free port, and returns the port. */
    private int givenAnywhereLamp(ScenarioHost host, String toml = null) {
        host.machine { it.reallyRuns('ssh-keygen').agent { String prompt -> 'Hello.' } }
        var port = new ServerSocket(0).withCloseable { it.localPort }
        host.givenConfig(host.lampPath(), (toml ?: anywhereToml(0)).replace('port = 0', "port = ${port}"))
        port
    }

    /** Starts a session, returns the identity it reports (null without a server), and stops it. */
    private String identityOfASession(ScenarioHost host, boolean serves = true) {
        var reported = new CopyOnWriteArrayList<LampEvent>()
        var lamp = host.client.onEvent { reported << it }.at(CliCommand.At.of(host.lampPath()))
        try {
            assert lamp.awaitRunning(Duration.ofSeconds(30))
            return serves ? waitFor(reported).agui().get().settings().identity().get() : null
        } finally {
            lamp.close()
        }
    }

    private static LampConfig.Patch patchOfServe(LampAguiServing serve) {
        LampConfig.Patch.none().withAgui(new LampConfig.AguiPatch(Optional.of(serve), Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty()))
    }

    private static Path keyFile(ScenarioHost host, String name) {
        host.lampPath().resolve('.oillamp/keys').resolve(name)
    }

    private static dev.cli.LampSessionStatus waitFor(List<LampEvent> reported) {
        var deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            var found = reported.find { it instanceof LampEvent.SessionStateChanged && it.status().agui().isPresent() }
            if (found != null) return (found as LampEvent.SessionStateChanged).status()
            Thread.sleep(50)
        }
        throw new AssertionError('the session never reported an AG-UI server' as Object)
    }

    private static String base32(byte[] bytes) {
        var alphabet = 'abcdefghijklmnopqrstuvwxyz234567'
        var bits = bytes.collect { String.format('%8s', Integer.toBinaryString(it & 0xff)).replace(' ', '0') }.join('')
        bits += '0' * ((5 - bits.length() % 5) % 5)
        (0..<bits.length().intdiv(5)).collect { alphabet[Integer.parseInt(bits.substring(it * 5, it * 5 + 5), 2)] }.join('')
    }
}
