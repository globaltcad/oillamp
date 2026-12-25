package oillamp

import groovy.json.JsonOutput
import groovy.json.JsonSlurper

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/**
 * An AG-UI client, as a scenario needs one: it sends a run to a lamp's AG-UI server on this
 * machine, `POST /` with a `RunAgentInput`, and reads the Server-Sent Events the server streams
 * back, as a chat app would. It also lists, opens, stops, renames and deletes threads, and gets
 * their files, with the requests oillamp's server adds to AG-UI.
 */
class AgUiClient {

    /** The server's answer to one request. */
    static class Answer {
        /** The HTTP status. */
        int status
        /** The response's headers, by lowercase name. */
        Map<String, List<String>> headers
        /** The body of an answer that is not a stream of events, such as a refusal's reason. */
        String text = ''
        /** Every event the server sent, each as the JSON object it wrote, in order. */
        List<Map> events = []

        List<String> types() { events*.type }
        /** The events of one type. */
        List<Map> all(String type) { events.findAll { it.type == type } }
        Map first(String type) { events.find { it.type == type } }
        /** The agent's text, all its `TEXT_MESSAGE_CONTENT` pieces joined. */
        String text() { all('TEXT_MESSAGE_CONTENT')*.delta.join() }
    }

    /** What every address of the server begins with, such as {@code http://127.0.0.1:7710/}. */
    final URI base
    final int port
    final String token
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    AgUiClient(int port, String token) { this(URI.create("http://127.0.0.1:${port}/"), token) }

    /** A client of a server that it reaches through another address, as a phone does that is elsewhere. */
    AgUiClient(URI base, String token) {
        this.base = base
        this.port = base.port
        this.token = token
    }

    /** The server's address for `path`, such as `/threads`. */
    private URI at(String path) { URI.create(base.toString() + path.substring(1)) }

    /** Sends a run with the client's token, and reads the whole answer. */
    Answer run(Map input) { send(input, ['Authorization': 'Bearer ' + token]) { true } }

    /**
     * Sends a run with `headers` (and no token unless they hold one), and hands each event to
     * `goOn` as it arrives, until the stream ends or `goOn` returns false; then the client closes
     * the connection, as a chat app does when the person presses stop.
     */
    Answer send(Map input, Map<String, String> headers, Closure<Boolean> goOn) {
        var request = HttpRequest.newBuilder(at('/'))
                .timeout(Duration.ofSeconds(60))
                .header('Content-Type', 'application/json')
                .header('Accept', 'text/event-stream')
        headers.each { name, value -> request.header(name, value) }
        exchange(request.POST(HttpRequest.BodyPublishers.ofString(JsonOutput.toJson(input))).build(), goOn)
    }

    /**
     * Sends a run whose body is `body`, as it is, with the client's token: for a body that is not
     * the JSON of a map, as a client with a bug may send.
     */
    Answer post(String body) {
        exchange(HttpRequest.newBuilder(at('/'))
                .timeout(Duration.ofSeconds(60))
                .header('Authorization', 'Bearer ' + token).header('Content-Type', 'application/json')
                .POST(HttpRequest.BodyPublishers.ofString(body)).build()) { true }
    }

    /**
     * Opens a thread with the client's token, `GET /threads/<threadId>`, and hands each event to
     * `goOn` as it arrives, until the stream ends or `goOn` returns false; then the client closes
     * the connection.
     */
    Answer open(String threadId, Closure<Boolean> goOn = { true }) { request('GET', "/threads/${threadId}", withToken(), goOn) }

    /** The threads the server lists, `GET /threads`, each as the JSON object it wrote, in order. */
    List<Map> threads() { threadList().threads as List<Map> }

    /** The whole answer to `GET /threads`: the threads, and what a client can do with them. */
    Map threadList() {
        var answer = listThreads()
        assert answer.status == 200 : answer.text
        new JsonSlurper().parseText(answer.text) as Map
    }

    /** Asks for the threads with the client's token, `GET /threads`, and takes a refusal as an answer too. */
    Answer listThreads() { request('GET', '/threads', withToken()) }

    /**
     * The threads that have every tag in `tags`, `GET /threads?tag.<key>=<value>&…`, each as the
     * JSON object the server wrote, in order.
     */
    List<Map> threadsTagged(Map<String, String> tags) {
        var query = tags.collect { key, value -> 'tag.' + key + '=' + URLEncoder.encode(value, StandardCharsets.UTF_8) }.join('&')
        var answer = request('GET', '/threads?' + query, withToken())
        assert answer.status == 200 : answer.text
        (new JsonSlurper().parseText(answer.text) as Map).threads as List<Map>
    }

    /** Renames a thread, `PATCH /threads/<threadId>` with `body` as JSON, such as `[title: 'Garden']`. */
    Answer rename(String threadId, Map body) {
        exchange(HttpRequest.newBuilder(at("/threads/${threadId}"))
                .timeout(Duration.ofSeconds(60))
                .header('Authorization', 'Bearer ' + token).header('Content-Type', 'application/json')
                .method('PATCH', HttpRequest.BodyPublishers.ofString(JsonOutput.toJson(body))).build()) { true }
    }

    /** Deletes a thread, `DELETE /threads/<threadId>`. */
    Answer delete(String threadId) { request('DELETE', "/threads/${threadId}", withToken()) }

    /** Stops the run of a thread, `POST /threads/<threadId>/stop`. */
    Answer stop(String threadId) { request('POST', "/threads/${threadId}/stop", withToken()) }

    /** Gets a file from the address the server gave for it, with the client's token and `headers`. */
    HttpResponse<byte[]> download(String address, Map<String, String> headers = [:]) {
        http.send(downloadOf(address, headers), HttpResponse.BodyHandlers.ofByteArray())
    }

    /** Begins to get a file, and hands over the answer with its content still to be read. */
    HttpResponse<InputStream> beginDownload(String address) {
        http.send(downloadOf(address, [:]), HttpResponse.BodyHandlers.ofInputStream())
    }

    private HttpRequest downloadOf(String address, Map<String, String> headers) {
        var request = HttpRequest.newBuilder(URI.create(address)).timeout(Duration.ofSeconds(60)).header('Authorization', 'Bearer ' + token)
        headers.each { name, value -> request.header(name, value) }
        request.build()
    }

    /** A request without a body, with `headers`, and no token unless they hold one. */
    Answer request(String method, String path, Map<String, String> headers, Closure<Boolean> goOn = { true }) {
        var request = HttpRequest.newBuilder(at(path))
                .timeout(Duration.ofSeconds(60))
                .method(method, HttpRequest.BodyPublishers.noBody())
        headers.each { name, value -> request.header(name, value) }
        exchange(request.build(), goOn)
    }

    private Map<String, String> withToken() { ['Authorization': 'Bearer ' + token] }

    /** Sends a request, and reads its answer: a stream of events one by one, anything else whole. */
    private Answer exchange(HttpRequest request, Closure<Boolean> goOn) {
        var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
        var answer = new Answer(status: response.statusCode(), headers: response.headers().map())
        var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))
        try {
            if (answer.headers['content-type'] != ['text/event-stream']) {
                answer.text = reader.text
                return answer
            }
            String line
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith('data: ')) continue
                Map event = new JsonSlurper().parseText(line.substring(6)) as Map
                answer.events << event
                if (!goOn(event)) break
            }
            return answer
        } finally {
            reader.close()
        }
    }

    /**
     * The agent's desktop as a client watches it, `GET /desktop?width=…&height=…`: the server's
     * answer, and the pictures it streams, one JPEG at a time.
     */
    static class DesktopWatch implements Closeable {
        /** The HTTP status. */
        int status
        /** The response's headers, by lowercase name. */
        Map<String, List<String>> headers
        /** The body of an answer that is no stream of pictures, such as a refusal's reason. */
        String text = ''
        private InputStream body

        /** The next picture the server sends, decoded; fails when none comes within ten seconds. */
        java.awt.image.BufferedImage nextPicture() {
            var reading = java.util.concurrent.CompletableFuture.supplyAsync { readPart() }
            byte[] jpeg = reading.get(10, java.util.concurrent.TimeUnit.SECONDS)
            javax.imageio.ImageIO.read(new ByteArrayInputStream(jpeg))
        }

        /** The next picture that is not the colour `rgb` in its middle, as a stream sends again what it sent before. */
        java.awt.image.BufferedImage nextPictureOtherThan(int rgb) {
            var deadline = System.currentTimeMillis() + 10_000
            while (true) {
                var picture = nextPicture()
                if (!sameColour(colourAtTheMiddleOf(picture), rgb)) return picture
                assert System.currentTimeMillis() < deadline : 'no other picture came'
            }
        }

        /** One part of `multipart/x-mixed-replace`: its headers up to an empty line, then `Content-Length` bytes. */
        private byte[] readPart() {
            int length = -1
            String line
            while ((line = readLine()) != null) {
                if (line.isEmpty() && length >= 0) break
                if (line.toLowerCase().startsWith('content-length:')) length = line.substring(15).trim() as int
            }
            assert length >= 0 : 'the stream ended'
            body.readNBytes(length)
        }

        private String readLine() {
            var line = new ByteArrayOutputStream()
            int b
            while ((b = body.read()) >= 0 && b != 10) if (b != 13) line.write(b)
            b < 0 && line.size() == 0 ? null : line.toString(StandardCharsets.US_ASCII)
        }

        @Override void close() { body?.close() }
    }

    /** The colour at the middle of `picture`, as `0xRRGGBB`. */
    static int colourAtTheMiddleOf(java.awt.image.BufferedImage picture) { picture.getRGB(picture.width.intdiv(2), picture.height.intdiv(2)) & 0xffffff }

    /** Whether two colours are the same but for what JPEG changes of them. */
    static boolean sameColour(int one, int other) {
        [16, 8, 0].every { Math.abs(((one >> it) & 0xff) - ((other >> it) & 0xff)) <= 24 }
    }

    /** Begins to watch the agent's desktop at `width` by `height` pixels, with the client's token, as `watcher` if it is given. */
    DesktopWatch watchDesktop(int width, int height, String watcher = null) {
        var query = "width=${width}&height=${height}" + (watcher == null ? '' : "&watcher=${URLEncoder.encode(watcher, StandardCharsets.UTF_8)}")
        var response = http.send(HttpRequest.newBuilder(at("/desktop?${query}"))
                .header('Authorization', 'Bearer ' + token).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
        var watch = new DesktopWatch(status: response.statusCode(), headers: response.headers().map(), body: response.body())
        if (watch.status != 200) {
            watch.text = response.body().text
            watch.close()
        }
        watch
    }

    /** The browser's preflight for a web page from `origin`: `OPTIONS /`, without a token. */
    HttpResponse<String> preflight(String origin) {
        http.send(HttpRequest.newBuilder(at('/'))
                .method('OPTIONS', HttpRequest.BodyPublishers.noBody())
                .header('Origin', origin)
                .header('Access-Control-Request-Method', 'POST')
                .header('Access-Control-Request-Headers', 'authorization, content-type')
                .build(), HttpResponse.BodyHandlers.ofString())
    }

    /**
     * The status line of a request addressed to `host`, sent over a plain socket, because Java's
     * HTTP client always writes the address it connects to as the `Host` header.
     */
    String statusLineAddressedTo(String host) {
        new Socket('127.0.0.1', port).withCloseable { socket ->
            socket.outputStream.write(("POST / HTTP/1.1\r\nHost: ${host}\r\nAuthorization: Bearer ${token}\r\n"
                    + "Content-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}").getBytes(StandardCharsets.US_ASCII))
            socket.outputStream.flush()
            new BufferedReader(new InputStreamReader(socket.inputStream, StandardCharsets.US_ASCII)).readLine()
        }
    }
}
