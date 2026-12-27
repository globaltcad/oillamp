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
import java.util.concurrent.TimeUnit

@Title('Downloading a model into Ollama')
@Narrative('''
Genies downloads a model by sending `POST /api/pull` to the Ollama on this computer. Ollama
downloads the model, and until it is done it writes one line of JSON after another into its answer:
how many bytes of the model have arrived, and at the end `{"status":"success"}`.

The scenarios use a small web server in place of Ollama, which writes such an answer.
''')
@Subject(OllamaKeeper)
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class Downloading_A_Model_Spec extends Specification {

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
}
