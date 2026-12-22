package oillamp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.cli.LampEvent
import dev.oillamp.OilLamp
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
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
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Title('Showing pictures to local models')
@Narrative('''
The harness pi gives a model pictures only when the service's list of models, `GET /models`, says that
the model takes them: the model's entry has `"image"` in `capabilities.input_modalities`. Eden AI's list
says so. Ollama's does not, and a model on this machine would never get a picture, although it may see
well.

Ollama does know. It answers `POST /api/show` for a model with that model's `capabilities`, such as
`"vision"`. So oillamp's model relay, which passes pi's requests on to the model service, asks Ollama that
for each model in the list, and completes the list before the sandbox gets it.

Each scenario has a stand-in for the model service on this machine, and asks the model relay for the list
through its socket, as the sandbox does.
''')
@Subject(OilLamp)
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class Showing_Pictures_To_Local_Models_Spec extends Specification {

    @TempDir Path tmp
    ScenarioHost host
    HttpServer service
    /** What the stand-in model service received, one map per request. */
    final List<Map> received = new CopyOnWriteArrayList<>()
    final List<LampEvent> reported = new CopyOnWriteArrayList<>()
    Thread session

    def setup() {
        host = new ScenarioHost(tmp)
        host.machine { it.reallyRuns('ssh-keygen').windowsStayOpenFor(Duration.ofSeconds(60)).environmentVariable('EDENAI_API_KEY', 'sk-the-real-key') }
        service = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
        service.executor = Executors.newVirtualThreadPerTaskExecutor()
    }

    def cleanup() {
        if (session?.alive) {
            host.oillamp.run('stop', host.lampPath().toString())
            session.join(20_000)
        }
        service?.stop(0)
    }

    def 'The sandbox gets Ollama\'s list of models with the note that a model takes pictures, where Ollama says so'() {
        reportInfo """
            Let's consider an Ollama with two models: `gemma3`, which sees pictures, and `qwen2.5`, which
            does not. The relay asks Ollama about both, and only the entry of `gemma3` is completed.

            An entry that has `capabilities` of its own is left as it is, and not asked about. Here that
            is `careful`, which a newer Ollama might describe itself.

            The model key is for the requests the sandbox makes. The relay's own questions go without it.
        """
        given: 'a stand-in for Ollama with the models `gemma3`, `qwen2.5` and `careful`'
            var careful = [id: 'careful', object: 'model', capabilities: [input_modalities: ['text']]]
            serve('/v1/models') { [200, JsonOutput.toJson([object: 'list', data: [
                    [id: 'gemma3', object: 'model'], [id: 'qwen2.5', object: 'model'], careful]])] }
            serve('/api/show') { Map request ->
                [200, JsonOutput.toJson([capabilities: request.body.contains('gemma3') ? ['completion', 'vision'] : ['completion', 'tools']])] }

        and: 'a session with its address, ending in `/v1`, as `model.service`'
            startASession('/v1')

        when: 'the sandbox asks for `GET /v3/models`'
            var models = new JsonSlurper().parseText(bodyOf(ask('/v3/models'))).data

        then: 'the entry of `gemma3` says that it takes text and images, and the other two are as Ollama wrote them'
            models == [[id: 'gemma3', object: 'model', capabilities: [input_modalities: ['text', 'image']]],
                       [id: 'qwen2.5', object: 'model'], careful]

        and: 'Ollama was asked about `gemma3` and `qwen2.5` at `/api/show`'
            var questions = received.findAll { it.path == '/api/show' }
            questions.collect { new JsonSlurper().parseText(it.body as String).model } as Set == ['gemma3', 'qwen2.5'] as Set
            questions.size() == 2

        and: 'only the request for the list had the model key'
            received.findAll { it.authorization == 'Bearer sk-the-real-key' }*.path == ['/v1/models']
            questions.every { it.authorization == null }
    }

    def 'When a service #answers at `/api/show`, the sandbox gets its list of models as the service wrote it'() {
        reportInfo """
            Many services have an address that ends in `/v1`, and most are not Ollama. The relay asks such
            a service about the first model only, and stops there when the answer is not Ollama's. It
            waits three seconds at most, as pi gives up on the list after 15.
        """
        given: 'a service with two models, which #answers at `/api/show`'
            var list = '{ "data": [ {"id": "first"},  {"id": "second", "owner": "José"} ] }'
            serve('/v1/models') { [200, list] }
            var end = new CountDownLatch(1)
            serve('/api/show') { if (status == 0) end.await(60, TimeUnit.SECONDS); [status ?: 200, body] }

        and: 'a session with its address as `model.service`'
            startASession('/v1')

        when: 'the sandbox asks for `GET /v3/models`'
            var started = System.nanoTime()
            var answer = ask('/v3/models')
            var seconds = (System.nanoTime() - started) / 1e9

        then: 'it gets the same text as the service sent, in well under 15 seconds'
            answer.startsWith('HTTP/1.1 200')
            bodyOf(answer) == list
            seconds < 8

        and: 'the service was asked about one model'
            received.count { it.path == '/api/show' } == 1

        cleanup:
            end?.countDown()

        where:
            answers                       | status | body
            'has nothing'                 | 404    | 'Not found'
            'answers with something else' | 200    | '{"models": "many"}'
            'answers with no JSON'        | 200    | '<html>'
            'does not answer in time'     | 0      | '{"capabilities": ["vision"]}'
    }

    def 'The relay asks nothing more of a service like Eden AI, and passes an error on as it is'() {
        reportInfo """
            Eden AI's address has no `/v1` at its end, so the relay never asks it about a model. And when a
            service with a `/v1` refuses the request for the list, there is nothing to complete: the
            sandbox gets the refusal, with its reason.
        """
        given: 'a service that has its list at #listed'
            serve(listed) { [status, body] }

        and: 'a session with the service\'s address, ending in "#path", as `model.service`'
            startASession(path)

        when: 'the sandbox asks for `GET /v3/models`'
            var answer = ask('/v3/models')

        then: 'it gets the status and the text of the service, which got this one request'
            answer.startsWith("HTTP/1.1 ${status}")
            bodyOf(answer) == body
            received*.path == [listed]

        where:
            path  | listed       | status | body
            ''    | '/v3/models' | 200    | '{"data": [ {"id": "openai/gpt-5"} ]}'
            '/v1' | '/v1/models' | 401    | '{"error": "wrong key"}'
    }

    def 'A harness that asks for the models with their endpoints gets each model of a service #kind as its own endpoint'() {
        reportInfo """
            pi's Eden AI extension asks for `GET /models?view=models`. Eden AI answers with its models and,
            in each, the `endpoints` it can send a request to. The extension leaves out a model without
            endpoints. Ollama and other servers ignore the `view` and answer with their plain list, so the
            extension would drop every model, offer a few of Eden AI's instead, and refuse the model the
            user chose.

            Such a server runs each model itself. So the relay lists each model as its own one endpoint.
        """
        given: 'a service that answers with a plain list, whatever the view'
            serve("${path}/models") { [200, JsonOutput.toJson([object: 'list', data: [[id: 'qwen2.5:0.5b', object: 'model'], [id: 'gemma3', object: 'model']]])] }
            serve('/v1/api/show') { [404, 'Not found'] }
            serve('/api/show') { Map request ->
                [200, JsonOutput.toJson([capabilities: request.body.contains('gemma3') ? ['completion', 'vision'] : ['completion']])] }

        and: 'a session with its address as `model.service`'
            startASession(path)

        when: 'the sandbox asks for the view, and for the plain list'
            var view = new JsonSlurper().parseText(bodyOf(ask('/v3/models?view=models'))).data
            var plain = new JsonSlurper().parseText(bodyOf(ask('/v3/models'))).data

        then: 'in the view, each model has itself as its endpoint'
            view*.id == ['qwen2.5:0.5b', 'gemma3']
            view*.endpoints == [[[id: 'qwen2.5:0.5b']], [[id: 'gemma3']]]

        and: 'the plain list has no endpoints, and both say which model takes pictures if the service told'
            plain.every { !it.containsKey('endpoints') }
            [view, plain].every { list -> list.collect { it.capabilities?.input_modalities } == [null, pictures] }

        where:
            kind                          | path      || pictures
            'such as Ollama'              | '/v1'     || ['text', 'image']
            'under a path of its own'     | '/openai' || null
    }

    def 'A list that has endpoints reaches the sandbox as the service wrote it, even where a model has none'() {
        reportInfo """
            Eden AI's own answer to `GET /models?view=models` says for each model which endpoints it has. A
            model without any is one Eden AI cannot route to just now, and pi is right to leave it out. So
            the relay adds nothing to a list in which the service speaks of endpoints itself.
        """
        given: 'a service that lists endpoints, and a model without them'
            var list = '{"data": [ {"id": "a", "endpoints": [{"id": "x/a"}]},  {"id": "b", "endpoints": []}, {"id": "c"} ]}'
            serve('/v3/models') { [200, list] }

        and: 'a session with its address as `model.service`'
            startASession('')

        expect: 'the sandbox gets the same text'
            bodyOf(ask('/v3/models?view=models')) == list
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /** Lets the stand-in answer requests for `path` with the status and the text `answer` gives. */
    private void serve(String path, Closure<List> answer) {
        service.createContext(path) { HttpExchange exchange ->
            var request = [path: exchange.requestURI.toString(), authorization: exchange.requestHeaders.getFirst('Authorization'),
                           body: new String(exchange.requestBody.readAllBytes(), StandardCharsets.UTF_8)]
            received << request
            var (status, text) = answer(request)
            byte[] body = (text as String).getBytes(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(status as int, body.length)
            exchange.responseBody.withCloseable { it.write(body) }
        }
    }

    private void startASession(String path) {
        service.start()
        host.givenConfig(host.lampPath(), """
            schema_version = 1
            [model]
            service = "http://127.0.0.1:${service.address.port}${path}"
        """.stripIndent())
        var oillamp = host.oillamp.observedBy { reported.add(it) }
        session = Thread.start { oillamp.run('at', host.lampPath().toString()) }
        var deadline = System.currentTimeMillis() + 30_000
        while (!reported.any { it instanceof LampEvent.Summary && it.title() == 'your session is up' }) {
            assert System.currentTimeMillis() < deadline
            Thread.sleep(50)
        }
    }

    /** Sends a `GET` request as the sandbox would, and returns everything that comes back. */
    private String ask(String path) {
        var socket = Files.list(host.runtime.resolve('oillamp')).withCloseable { it.findFirst().orElseThrow().resolve('sockets/host/model.sock') }
        SocketChannel.open(StandardProtocolFamily.UNIX).withCloseable { channel ->
            channel.connect(UnixDomainSocketAddress.of(socket))
            channel.write(ByteBuffer.wrap("GET ${path} HTTP/1.1\r\nHost: 127.0.0.1:3129\r\nAuthorization: Bearer placeholder\r\n\r\n".toString().getBytes(StandardCharsets.UTF_8)))
            new String(Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8)
        }
    }

    private static String bodyOf(String answer) { answer.substring(answer.indexOf('\r\n\r\n') + 4) }
}
