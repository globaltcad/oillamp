package oillamp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.cli.LampExitStatus
import dev.cli.LampEvent
import dev.oillamp.OilLamp
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Title('Keeping the model key on the host')
@Narrative('''
The model key stays on the host. The harness in the sandbox sends its model requests to oillamp's
model relay with a placeholder key, and the relay, on the host, sends them on to the model service
with the real key.

An agent can read everything in its sandbox, and whatever it can read it can send anywhere; a web
page with the right instructions is enough to make it try. So the key is never in the sandbox, and
these scenarios check the one place it is used: the model relay on the host.

The session is real, apart from the container. A stand-in model service runs on this machine's
loopback, set as `model.service`, and the scenarios send requests into the model relay's socket
exactly as the relay inside the container does.
''')
@Subject(OilLamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Keeping_The_Model_Key_On_The_Host_Spec extends Specification {

    static final String KEY = 'sk-the-real-key-0123456789'

    @TempDir Path tmp
    ScenarioHost host
    HttpServer service
    /** What the stand-in model service received, one map per request. */
    final List<Map> received = new CopyOnWriteArrayList<>()
    final List<LampEvent> reported = new CopyOnWriteArrayList<>()
    Thread session
    OilLamp.Outcome sessionOutcome

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(60)) }
        service = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
        service.createContext('/') { HttpExchange exchange ->
            received << [method: exchange.requestMethod, path: exchange.requestURI.toString(),
                         authorization: exchange.requestHeaders.getFirst('Authorization'),
                         host: exchange.requestHeaders.getFirst('Host'),
                         contentType: exchange.requestHeaders.getFirst('Content-Type'),
                         body: new String(exchange.requestBody.readAllBytes(), StandardCharsets.UTF_8)]
            answer(exchange)
        }
        service.start()
    }

    def cleanup() {
        if (session?.alive) {
            host.oillamp.run('stop', host.lampPath().toString())
            session.join(20_000)
        }
        service?.stop(0)
    }

    /** How the stand-in answers. A scenario replaces it to answer differently. */
    Closure answer = { HttpExchange exchange ->
        byte[] body = '{"choices":[{"message":{"content":"ok"}}]}'.getBytes(StandardCharsets.UTF_8)
        exchange.responseHeaders.add('Content-Type', 'application/json')
        exchange.sendResponseHeaders(200, body.length)
        exchange.responseBody.withCloseable { it.write(body) }
    }

    def 'The model relay sends each request on with the host\'s key, never with the key the sandbox sent'() {
        reportInfo """
            Inside the sandbox the harness holds only a placeholder key, and sends its model
            requests to oillamp's model relay, a socket oillamp serves on the host. Oillamp takes
            each request, removes whatever key and host the sandbox put in it, adds the real key
            from the environment oillamp was started in, and sends it to the configured service.
            The path, the body and the other headers arrive unchanged, and the answer comes back
            to the sandbox as the service gave it.
        """
        given: 'a key in the environment oillamp starts from, and a session'
            host.machine { it.environmentVariable('EDENAI_API_KEY', KEY) }
            startASession()

        when: 'the sandbox sends a chat request with its placeholder'
            var answer = ask(request('POST', '/v3/chat/completions', '{"model":"m","messages":[]}',
                                     'Authorization: Bearer placeholder-in-the-sandbox'))

        then: 'the service received the real key, for its own host, and the request otherwise untouched'
            received.size() == 1
            var arrived = received.first()
            arrived.method == 'POST'
            arrived.path == '/v3/chat/completions'
            arrived.authorization == "Bearer ${KEY}".toString()
            arrived.host == "127.0.0.1:${service.address.port}".toString() || arrived.host == '127.0.0.1'
            arrived.contentType == 'application/json'
            arrived.body == '{"model":"m","messages":[]}'

        and: 'the sandbox got the service\'s answer'
            answer.startsWith('HTTP/1.1 200')
            answer.endsWith('{"choices":[{"message":{"content":"ok"}}]}')
    }

    def 'The key is nowhere the sandbox can see: not in its settings, not in its home, not in its sockets'() {
        reportInfo """
            Everything the container is given comes from four places in the lamp: the session's
            settings in `.oillamp/session`, among them `runtime.env`; the agent's home, with
            `AGENTS.md`; the socket directories in `.oillamp/sockets`; and the recordings in
            `.oillamp/recordings`. None of their files may hold the key. The session here really
            starts with a key in its environment, and really writes all of them, so the scenario
            checks the files the container would be given, not a description of them.
        """
        given: 'the key `EDENAI_API_KEY` in the environment, and a session'
            host.machine { it.environmentVariable('EDENAI_API_KEY', KEY) }
            startASession()

        when: 'every file the container is given is read'
            var lamp = host.lampPath()
            var agentHome = Files.list(lamp).filter { it.fileName.toString().startsWith('agent-lamp-') }
                                            .findFirst().orElseThrow()
            var given = [lamp.resolve('.oillamp/session'), agentHome, lamp.resolve('.oillamp/sockets'),
                         lamp.resolve('.oillamp/recordings')]
            var files = given.findAll { Files.exists(it) }.collectMany { place ->
                Files.walk(place).filter { Files.isRegularFile(it) }.toList() }

        then: 'among them are `runtime.env` and `AGENTS.md`'
            files.any { it.fileName.toString() == 'runtime.env' }
            files.any { it.fileName.toString() == 'AGENTS.md' }

        and: 'none of them holds the key'
            files.findAll { Files.readString(it, java.nio.charset.StandardCharsets.ISO_8859_1).contains(KEY) }.isEmpty()

        and: '`runtime.env` does not even name `EDENAI_API_KEY`'
            !Files.readString(lamp.resolve('.oillamp/session/runtime.env')).contains('EDENAI_API_KEY')
    }

    def '`model.service` and `model.key_env` choose the service and the variable that holds its key'() {
        reportInfo """
            The model service and its key are the user's choice, made on the host: a company's own
            model gateway, say, or a second account for one project. `model.service` and
            `model.key_env` in the lamp's `oillamp.toml` say where requests go and which
            environment variable holds the key. The agent can see neither setting.
        """
        given: 'the key `sk-campaign` in `CAMPAIGN_KEY`, and a lamp with `key_env = "CAMPAIGN_KEY"`'
            host.machine { it.environmentVariable('CAMPAIGN_KEY', 'sk-campaign').environmentVariable('EDENAI_API_KEY', KEY) }
            host.givenConfig(host.lampPath(), """
                schema_version = 1
                [model]
                service = "http://127.0.0.1:${service.address.port}"
                key_env = "CAMPAIGN_KEY"
            """.stripIndent())
            startASession(false)

        when: 'the sandbox sends `GET /v3/models`'
            ask(request('GET', '/v3/models', '', 'Authorization: Bearer placeholder'))

        then: 'the service received the key from `CAMPAIGN_KEY`'
            received.first().authorization == 'Bearer sk-campaign'
    }

    def '`oillamp at --model-service` and `--model-key-env` name another service and key variable for one session'() {
        reportInfo """
            A program built on oillamp that starts the engine for its own users has its own
            settings screen: its user types a service and a key there, not into the lamp's
            `oillamp.toml`. So `oillamp at` takes `--model-service` and `--model-key-env`, which
            replace the lamp's `[model]` settings for this session, and leave the file alone. The
            key itself is never an argument, because every user of the machine can read a
            process's arguments: the option names the variable that holds it.
        """
        given: 'a lamp configured for one service and key, and another key in the environment'
            host.machine { it.environmentVariable('APP_MODEL_KEY', 'sk-from-the-app').environmentVariable('EDENAI_API_KEY', KEY) }
            host.givenConfig(host.lampPath(), '''
                schema_version = 1
                [model]
                service = "https://api.eu.edenai.run"
            '''.stripIndent())

        when: 'a session is started with `--model-service` and `--model-key-env=APP_MODEL_KEY`, and the sandbox sends `GET /v3/models`'
            startASession(false, '--model-service', "http://127.0.0.1:${service.address.port}".toString(),
                          '--model-key-env=APP_MODEL_KEY')
            ask(request('GET', '/v3/models', '', 'Authorization: Bearer placeholder'))

        then: 'the request went to the service from the command line, with the key it named'
            received.size() == 1
            received.first().authorization == 'Bearer sk-from-the-app'

        and: '`oillamp.toml` still names its own service'
            Files.readString(host.lampPath().resolve('oillamp.toml')).contains('https://api.eu.edenai.run')
    }

    def '`oillamp agent <dir> model --model-key-env` gives a running session a new key, which the relay sends from its next request on'() {
        reportInfo """
            Someone pastes a new key into the settings of a program built on oillamp while a
            session runs, perhaps because the old one ran out of credit. Starting the sandbox
            again would end whatever runs on its desktop. So `oillamp agent <dir> model` takes
            `--model-key-env`, as `oillamp at` does: the variable holds the new key, which the
            running session keeps on the host and sends to the same service from then on. A
            program sends it with `Agent.Model` and a `Secret`; the key never is an argument.
        """
        given: 'a session that started with one key, and the sandbox asked once'
            host.machine { it.environmentVariable('EDENAI_API_KEY', KEY).environmentVariable('NEW_KEY', 'sk-the-new-key') }
            startASession()
            ask(request('GET', '/v3/models', '', 'Authorization: Bearer placeholder'))

        when: 'the session is given the new key, and the sandbox asks again'
            var changed = host.oillamp.run('agent', host.lampPath().toString(), 'model', 'azure/gpt-6.1-sol', '--model-key-env', 'NEW_KEY')
            ask(request('GET', '/v3/models', '', 'Authorization: Bearer placeholder'))

        then: 'the first request went with the old key, the second with the new one'
            changed.succeeded()
            received*.authorization == ["Bearer ${KEY}".toString(), 'Bearer sk-the-new-key']

        when: 'a variable that is not set is named'
            var refused = host.oillamp.run('agent', host.lampPath().toString(), 'model', 'azure/gpt-6.1-sol', '--model-key-env', 'NOT_SET')
            ask(request('GET', '/v3/models', '', 'Authorization: Bearer placeholder'))

        then: 'it is refused, and the session keeps the new key'
            refused.status() == LampExitStatus.USAGE
            refused.console().contains('--model-key-env NOT_SET')
            received.last().authorization == 'Bearer sk-the-new-key'
    }

    def 'Oillamp checks `--model-service` and `--model-key-env` by the same rules as the `[model]` settings'() {
        reportInfo """
            The options follow the same rules as `model.service` and `model.key_env` in
            `oillamp.toml`: the key is sent to the service, so the service must be https unless it
            runs on this machine, and the variable must be a name, not a key. Oillamp reports a
            mistake as a usage error before anything starts, and makes no lamp.
        """
        when: '`oillamp at` is run with the option the row gives'
            var outcome = host.oillamp.run(['at', host.lampPath().toString(), *given] as String[])

        then: 'it exits with `USAGE`, says what is wrong, and makes no lamp'
            outcome.status() == LampExitStatus.USAGE
            outcome.console().contains(complaint)
            !Files.exists(host.lampPath())

        where:
            given                                                || complaint
            ['--model-service', 'http://api.eu.edenai.run']      || 'must be https://'
            ['--model-service=https://api.eu.edenai.run?key=x']  || 'expected a scheme, a host'
            ['--model-key-env', 'sk-a-key-by-mistake']           || 'expected the name of an environment variable'
            ['--model-service']                                  || '--model-service needs a value'
    }

    def 'The model relay sends requests to a model server on this machine under the path of that server\'s API'() {
        reportInfo """
            Local model servers such as Ollama, LM Studio or llama.cpp's server answer
            OpenAI-style requests under `/v1`, while the address inside the sandbox is always
            `http://127.0.0.1:3129/v3`, the same in every sandbox. So `model.service` can be given
            with a path, `http://127.0.0.1:11434/v1` for Ollama, and the relay puts that path in
            place of `/v3`. A request outside `/v3` has no place on such a service, and the relay
            itself answers it with 404.
        """
        given: 'a lamp whose service is the stand-in, under `/v1`'
            host.machine { it.environmentVariable('EDENAI_API_KEY', 'local') }
            host.givenConfig(host.lampPath(), """
                schema_version = 1
                [model]
                service = "http://127.0.0.1:${service.address.port}/v1"
            """.stripIndent())
            startASession(false)

        when: 'the sandbox sends `POST /v3/chat/completions`, `GET /v3/models` and `GET /metrics`'
            ask(request('POST', '/v3/chat/completions', '{}', 'Authorization: Bearer placeholder'))
            ask(request('GET', '/v3/models', ''))
            var elsewhere = ask(request('GET', '/metrics', ''))

        then: 'the first two arrived under `/v1`; the relay answered the third with 404, saying requests go under `/v3`'
            received*.path == ['/v1/chat/completions', '/v1/models']
            elsewhere.startsWith('HTTP/1.1 404')
            elsewhere.contains('under /v3')
    }

    def 'Oillamp has the harness filter only Eden AI\'s models by region, not those of a service of the user\'s own'() {
        reportInfo """
            Oillamp uses Eden AI only for models served in the EU, and Eden AI's model list says
            where each model is served, so the harness in the sandbox filters it. A model server of
            the user's own, such as one on this machine, lists no regions, and filtering its list
            would leave nothing. So oillamp decides on the host, from `model.service`, and tells
            the sandbox in `OILLAMP_MODEL_EU_ONLY`. The agent's guide, `AGENTS.md`, says what that
            means.
        """
        given: 'a lamp whose service is Eden AI, or a model server on this machine, as the row says'
            if (local) host.givenConfig(host.lampPath(), """
                schema_version = 1
                [model]
                service = "http://127.0.0.1:11434/v1"
            """.stripIndent())

        when: 'a session starts, which writes `runtime.env` and `AGENTS.md`'
            startASession(false)
            var settings = Files.readString(host.lampPath().resolve('.oillamp/session/runtime.env'))
            var agentHome = Files.list(host.lampPath()).filter { it.fileName.toString().startsWith('agent-lamp-') }.findFirst().orElseThrow()
            var guide = Files.readString(agentHome.resolve('AGENTS.md'))

        then: '`OILLAMP_MODEL_EU_ONLY` is 1 for Eden AI and 0 for the local server, and `AGENTS.md` says the same in words'
            settings.contains("OILLAMP_MODEL_EU_ONLY='${euOnly}'")
            guide.contains(local ? 'it is not Eden AI' : 'Only models served in the EU are offered')

        and: 'either way, the guide says why a long answer stops, that pi asks for each model\'s own limit, and what the human can do about it'
            guide.contains('Each answer of the model is limited in length')
            guide.contains("the limit the model service's catalog gives it")
            guide.contains('EDENAI_MAX_TOKENS')

        where:
            local || euOnly
            false || '1'
            true  || '0'
    }

    def 'Without a model key, the model relay answers 401 with what to do, and sends nothing to the service'() {
        reportInfo """
            A session started without the key in its environment still starts: the agent can do
            everything except use the model. When its harness tries, the model relay answers 401,
            and says exactly what to do, so that the user does not go looking for a network
            problem. The session also reports, in the terminal oillamp runs in, that there is no
            model key.
        """
        given: 'no key anywhere'
            startASession()

        when: 'the sandbox sends a chat request'
            var answer = ask(request('POST', '/v3/chat/completions', '{}', 'Authorization: Bearer placeholder'))

        then: 'the relay answered 401, saying to set `EDENAI_API_KEY` in the environment oillamp is started from'
            answer.startsWith('HTTP/1.1 401')
            answer.contains('set EDENAI_API_KEY in the environment oillamp is started from')

        and: 'nothing was sent to the service'
            received.isEmpty()

        and: 'the session reports that there is no model key'
            waitUntil { reported.any { it instanceof LampEvent.Info && it.area() == 'network'
                                       && it.text().contains('no model key') } }
    }

    def 'The model relay passes the answer back to the sandbox as it is produced, not when it is complete'() {
        reportInfo """
            Harnesses show a model's answer as it is written, word by word, and a long answer can
            take a minute. A relay that waited for the whole answer before passing it on would
            leave the harness showing nothing for that minute. Here the service sends the first
            part of its answer and then waits until the sandbox has received it before sending the
            rest, which only works if nothing in between holds the first part back.
        """
        given: 'a service that answers in two parts, the second only after the first arrived'
            var firstArrived = new CountDownLatch(1)
            answer = { HttpExchange exchange ->
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.write('data: first\n\n'.bytes)
                exchange.responseBody.flush()
                firstArrived.await(20, TimeUnit.SECONDS)
                exchange.responseBody.write('data: second\n\n'.bytes)
                exchange.responseBody.close()
            }
            host.machine { it.environmentVariable('EDENAI_API_KEY', KEY) }
            startASession()

        when: 'the sandbox sends a streaming chat request, and reads until the first part arrives'
            var channel = SocketChannel.open(UnixDomainSocketAddress.of(modelSocket()))
            channel.write(ByteBuffer.wrap(request('POST', '/v3/chat/completions', '{"stream":true}',
                                                  'Authorization: Bearer placeholder').getBytes(StandardCharsets.UTF_8)))
            var input = Channels.newInputStream(channel)
            var soFar = new StringBuilder()
            while (!soFar.toString().contains('data: first')) soFar.append((char) input.read())
            firstArrived.countDown()
            soFar.append(new String(input.readAllBytes(), StandardCharsets.ISO_8859_1))
            channel.close()

        then: 'the first part arrived on its own, and the second followed'
            soFar.toString().contains('data: second')
    }

    def 'The model relay refuses a request that names a host of its own, so that the key cannot be sent anywhere else'() {
        reportInfo """
            Oillamp's model relay, on the host, decides where a model request goes. A request that
            names a host of its own, as a request to a proxy does, or asks for a tunnel with
            `CONNECT`, could otherwise have the relay send the key to that host. The relay answers
            such requests, and one with a malformed header, with 400, before it sends anything to
            the service.
        """
        given: 'a key and a session'
            host.machine { it.environmentVariable('EDENAI_API_KEY', KEY) }
            startASession()

        when: 'the sandbox sends the request the row gives'
            var answer = ask(line)

        then: 'the relay answered 400, and sent nothing to the service'
            answer.startsWith('HTTP/1.1 400')
            received.isEmpty()

        where:
            line << ['CONNECT evil.example.com:443 HTTP/1.1\r\nHost: evil.example.com\r\n\r\n',
                     'GET http://evil.example.com/steal HTTP/1.1\r\nHost: evil.example.com\r\n\r\n',
                     'GET https://evil.example.com/steal HTTP/1.1\r\n\r\n',
                     'GET /v3/models HTTP/1.1\r\nno header name here\r\n\r\n']
    }

    def 'Every model request is in the network log, and the key is not'() {
        reportInfo """
            The network log, in the lamp's `.oillamp/logs`, is how a user sees what the agent did.
            Model requests belong in it: when, which path, how much went each way. The key does
            not: a log is read, copied and attached to bug reports.
        """
        given:
            host.machine { it.environmentVariable('EDENAI_API_KEY', KEY) }
            startASession()

        when: 'the sandbox sends a chat request, and `oillamp stop` ends the session'
            ask(request('POST', '/v3/chat/completions', '{}', 'Authorization: Bearer placeholder'))
            host.oillamp.run('stop', host.lampPath().toString())
            session.join(20_000)

        then: 'the logs hold a `model` entry, and not the key'
            var logs = Files.list(host.lampPath().resolve('.oillamp/logs')).toList()
            var text = logs.collect { Files.readString(it) }.join('\n')
            text.contains('"channel":"model"')
            !text.contains(KEY)
    }

    def 'When the model service cannot be reached, the model relay answers 502, and the network log has the request'() {
        reportInfo """
            The model service can be down, or the host offline. The model relay then answers the
            harness with 502, saying that it cannot reach the model service, which the harness can
            show the user, rather than a connection cut off without a word. A request carries the
            whole conversation, often more than the socket holds at once, so the relay reads it to
            the end before it closes: closing with part of it unread would reset the connection,
            and the answer could be lost.
        """
        given: 'a service that is no longer there, and a key'
            host.machine { it.environmentVariable('EDENAI_API_KEY', KEY) }
            startASession()
            service.stop(0)

        when: 'the sandbox sends a request of a megabyte, and `oillamp stop` ends the session'
            var answer = ask(request('POST', '/v3/chat/completions', 'x' * 1_000_000))
            host.oillamp.run('stop', host.lampPath().toString())
            session.join(20_000)

        then: 'the relay answered 502: it cannot reach the model service'
            answer.startsWith('HTTP/1.1 502')
            answer.contains('cannot reach the model service')

        and: 'the network log has the request'
            var logs = Files.list(host.lampPath().resolve('.oillamp/logs')).toList()
            logs.collect { Files.readString(it) }.join('\n').contains('"channel":"model"')
    }

    def 'Oillamp warns once when it cannot write the network log, and the session goes on'() {
        reportInfo """
            The network log, in the lamp's `.oillamp/logs`, is how the user sees what the agent
            reached. A full disk, or a directory made read-only, stops oillamp from writing it.
            Oillamp does not end the session for that, but warns the user once, with
            `OIL-NET-011`, so they do not later trust a log with a gap in it.
        """
        given: 'a session whose logs can no longer be written'
            startASession()
            var logs = host.lampPath().resolve('.oillamp/logs')
            Files.createDirectories(logs)
            Files.list(logs).withCloseable { files ->
                files.each { Files.setPosixFilePermissions(it, PosixFilePermissions.fromString('r--------')) }
            }
            Files.setPosixFilePermissions(logs, PosixFilePermissions.fromString('r-x------'))

        when: 'the sandbox sends two requests, each of which oillamp logs'
            ask(request('POST', '/v3/chat/completions', '{}'))
            ask(request('POST', '/v3/chat/completions', '{}'))
            waitUntil { reported.any { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-NET-011' } }

        then: 'oillamp warned with `OIL-NET-011` once, and the session still runs'
            reported.count { it instanceof LampEvent.Warning && it.problem().code().value() == 'OIL-NET-011' } == 1
            session.alive

        cleanup:
            Files.setPosixFilePermissions(logs, PosixFilePermissions.fromString('rwx------'))
    }

    def '`oillamp config check` refuses a model service that is not https, unless it runs on this machine'() {
        reportInfo """
            The key goes with every request to the model service. Over plain http, anyone on the
            network path could read it. So oillamp refuses an http:// service unless it is on this
            machine's own loopback, where there is no network path. A path is allowed, for a model
            server whose API is under one; a user, query or fragment is not. Oillamp reports a
            refused `model.service` as `OIL-CONFIG-004`.
        """
        given: 'a lamp whose `model.service` is the row\'s address'
            host.givenConfig(host.lampPath(), """
                schema_version = 1
                [model]
                service = "${address}"
            """.stripIndent())

        when: '`oillamp config check` is run'
            var outcome = host.oillamp.run('config', host.lampPath().toString(), 'check')

        then: 'it reports `OIL-CONFIG-004` for exactly the addresses it refuses'
            outcome.reported('OIL-CONFIG-004') != accepted

        where:
            address                                  || accepted
            'https://api.eu.edenai.run'               || true
            'https://llm.corp.example.com:8443'       || true
            'http://127.0.0.1:8080'                   || true
            'http://localhost:8080'                   || true
            'http://api.eu.edenai.run'                || false
            'http://192.168.1.20:8080'                || false
            'https://api.eu.edenai.run/v3'            || true
            'http://127.0.0.1:11434/v1'               || true
            'https://api.eu.edenai.run/v3 x'          || false
            'https://me@api.eu.edenai.run'            || false
            'https://api.eu.edenai.run?key=x'         || false
            'ftp://api.eu.edenai.run'                 || false
            'not an address'                          || false
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** Starts a session, with the stand-in as its model service unless the lamp configures one. */
    private void startASession(boolean configureService = true, String... options) {
        if (configureService)
            host.givenConfig(host.lampPath(), """
                schema_version = 1
                [model]
                service = "http://127.0.0.1:${service.address.port}"
            """.stripIndent())
        var oillamp = host.oillamp.observedBy { reported.add(it) }
        session = Thread.start { sessionOutcome = oillamp.run(['at', host.lampPath().toString(), *options] as String[]) }
        waitUntil { reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' } }
    }

    /** The relay's socket, reached the way the host reaches it: through the short runtime path. */
    private Path modelSocket() {
        try (var lamps = Files.list(host.runtime.resolve('oillamp'))) {
            lamps.findFirst().orElseThrow().resolve('sockets/host/model.sock')
        }
    }

    private static String request(String method, String path, String body, String... headers) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8)
        "${method} ${path} HTTP/1.1\r\nHost: 127.0.0.1:3129\r\nContent-Type: application/json\r\n" +
        headers.collect { it + '\r\n' }.join('') +
        "Content-Length: ${bytes.length}\r\n\r\n${body}"
    }

    /** Sends one request as the sandbox would, and returns everything that comes back. */
    private String ask(String request) {
        var channel = SocketChannel.open(StandardProtocolFamily.UNIX)
        channel.connect(UnixDomainSocketAddress.of(modelSocket()))
        channel.write(ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8)))
        var answer = new String(Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8)
        channel.close()
        answer
    }

    private static void waitUntil(Closure<Boolean> condition) {
        var deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        throw new AssertionError("never happened: ${condition}" as Object)
    }
}
