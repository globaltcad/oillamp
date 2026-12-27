package gui

import com.sun.net.httpserver.HttpServer
import dev.gui.genie.OllamaKeeper
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Title

import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@Title('Getting a model ready in Ollama')
@Narrative('''
Genies downloads a model by sending `POST /api/pull` to the Ollama on this computer. Ollama
downloads the model, and until it is done it writes one line of JSON after another into its answer:
how many bytes of the model have arrived, and at the end `{"status":"success"}`.

Once the model is there, Genies tries it with a first question, which makes Ollama load it.

The scenarios use a small web server in place of Ollama.
''')
@Subject(OllamaKeeper)
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class Getting_A_Model_Ready_Spec extends Specification {

    @TempDir Path tmp
    HttpServer ollama

    def cleanup() { ollama?.stop(0) }

    def 'A model whose download takes longer than Ollama has for a short question arrives in full'() {
        reportInfo """
            Genies gives Ollama five seconds to answer a short question, such as which version it
            is. A model has several gigabytes, so its download takes minutes, and Ollama's answer
            to `POST /api/pull` lasts just as long. In this scenario it lasts seven seconds: long
            enough to tell that the five seconds do not apply to it.
        """
        given: 'an Ollama that reports another 100 MB of a 700 MB model every second'
            ollama = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
            ollama.createContext('/api/pull') { exchange ->
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.withCloseable { answer ->
                    (1..7).each { second ->
                        sleep 1000
                        answer << """{"status":"pulling","digest":"sha256:1","total":700000000,"completed":${second * 100_000_000}}\n"""
                        answer.flush()
                    }
                    answer << '{"status":"success"}\n'
                }
            }
            ollama.start()
            var keeper = new OllamaKeeper(tmp, URI.create("http://127.0.0.1:${ollama.address.port}"), "")

        when: 'Genies downloads the model `qwen3:8b`'
            var arrived = []
            keeper.pull('qwen3:8b', { done, total -> arrived << [done, total] })

        then: 'the download ends without an error, and Genies was told of every 100 MB up to the last'
            noExceptionThrown()
            arrived == (1..7).collect { [it * 100_000_000L, 700_000_000L] }
    }

    def 'Before Genies tries a new model, it has Ollama unload the models that genies used until now'() {
        reportInfo """
            Ollama keeps a model in memory for some minutes after its last answer. A user who
            switches from `qwen3:8b` to `qwen3:1.7b` would have both in memory for that time, which
            took 15.6 GB in a test. So Genies asks `GET /api/ps` which models are loaded, and
            unloads its own with `POST /api/generate` and `"keep_alive":0`, before it asks the new
            model its first question. A model that another program loaded, here `llava:7b`, is not
            Genies' to unload.
        """
        given: 'an Ollama that has a model of Genies\' and one of another program in memory'
            var asked = new CopyOnWriteArrayList<String>()
            ollama = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
            ollama.createContext('/api/') { exchange ->
                asked << exchange.requestURI.path + ' ' + exchange.requestBody.text
                var answer = (exchange.requestURI.path == '/api/ps' ? '{"models":[{"name":"genies/qwen3:8b"},{"name":"llava:7b"}]}' : '{}').bytes
                exchange.sendResponseHeaders(200, answer.length)
                exchange.responseBody.withCloseable { it.write(answer) }
            }
            ollama.start()
            var keeper = new OllamaKeeper(tmp, URI.create("http://127.0.0.1:${ollama.address.port}"), '')

        when: 'Genies tries `genies/qwen3:1.7b`'
            keeper.tryOut('genies/qwen3:1.7b')

        then: 'it unloaded only its own other model, and then asked the new one'
            asked.size() == 3
            asked[0].startsWith('/api/ps')
            asked[1] == '/api/generate {"model":"genies/qwen3:8b","keep_alive":0}'
            asked[2].startsWith('/api/chat {"model":"genies/qwen3:1.7b"')
    }

    def 'A model that Ollama does not unload does not keep Genies from trying the new one'() {
        reportInfo """
            On a busy computer, Ollama can fail to unload a model, or take too long to. That is no
            reason to call the setup failed, after a download of several gigabytes: Ollama unloads
            the model by itself some minutes later, and the new one may fit beside it.
        """
        given: 'an Ollama that refuses to unload `genies/qwen3:8b`'
            var asked = new CopyOnWriteArrayList<String>()
            ollama = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
            ollama.createContext('/api/') { exchange ->
                var path = exchange.requestURI.path
                asked << path
                var answer = (path == '/api/ps' ? '{"models":[{"name":"genies/qwen3:8b"}]}' : path == '/api/generate' ? '{"error":"busy"}' : '{}').bytes
                exchange.sendResponseHeaders(path == '/api/generate' ? 500 : 200, answer.length)
                exchange.responseBody.withCloseable { it.write(answer) }
            }
            ollama.start()
            var keeper = new OllamaKeeper(tmp, URI.create("http://127.0.0.1:${ollama.address.port}"), '')

        when: 'Genies tries `genies/qwen3:1.7b`'
            keeper.tryOut('genies/qwen3:1.7b')

        then: 'it asked the new model all the same'
            noExceptionThrown()
            asked == ['/api/ps', '/api/generate', '/api/chat']
    }
}
