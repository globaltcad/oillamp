package oillamp

import dev.oillamp.Machine
import dev.oillamp.OilLamp
import groovy.json.JsonOutput
import groovy.json.JsonSlurper

import java.nio.channels.Channels
import java.nio.channels.Pipe
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * An editor that speaks the Agent Client Protocol, as a scenario needs one: it starts
 * {@code oillamp acp <dir>} on a scenario's machine, in this JVM, writes JSON-RPC messages to its
 * standard input, one on a line, and reads the ones it writes to its standard output.
 */
class AcpClient implements AutoCloseable {

    /** Every line the command wrote to its standard output, in order. */
    final List<String> lines = new CopyOnWriteArrayList<>()
    /** Every message that is no answer: updates, and requests to the editor, in order. */
    final List<Map> received = new CopyOnWriteArrayList<>()
    /** How the command ended, once it did. */
    final CompletableFuture<OilLamp.Outcome> ended = new CompletableFuture<>()

    private final Pipe toAgent = Pipe.open()
    private final Pipe fromAgent = Pipe.open()
    private final OutputStream writes = Channels.newOutputStream(toAgent.sink())
    private final Map<Object, CompletableFuture<Map>> answers = new ConcurrentHashMap<>()
    private int requests = 0

    /** Starts {@code oillamp acp} for the lamp at {@code lamp}, with {@code options} such as {@code --model}. */
    static AcpClient on(ScenarioHost host, Path lamp, String... options) {
        AcpClient client = null
        host.machine { simulation -> client = new AcpClient(simulation, lamp, options); simulation }
        client
    }

    private AcpClient(Machine.SimulationBuilder simulation, Path lamp, String... options) {
        var agentWrites = Channels.newOutputStream(fromAgent.sink())
        Machine machine
        // One builder serves every engine of a scenario; see EngineInThisProcess.
        synchronized (simulation) {
            machine = simulation.standardInput(Channels.newInputStream(toAgent.source())).standardOutput(agentWrites).build()
        }
        Thread.startDaemon('acp-client-reads') {
            Channels.newInputStream(fromAgent.source()).eachLine('UTF-8') { String line ->
                lines << line
                var message = new JsonSlurper().parseText(line) as Map
                if (message.containsKey('method')) received << message
                else answers.computeIfAbsent(message.id ?: 'none') { new CompletableFuture<Map>() }.complete(message)
            }
        }
        Thread.startDaemon('acp-client-agent') {
            try {
                ended.complete(OilLamp.on(machine).run(*(['acp', lamp.toString()] + options.toList())))
            } catch (Throwable failed) {
                ended.completeExceptionally(failed)
            } finally {
                agentWrites.close()
            }
        }
    }

    /** Writes one line as it is, such as one that is not JSON. */
    synchronized void write(String line) {
        writes.write((line + '\n').getBytes(StandardCharsets.UTF_8))
        writes.flush()
    }

    /** Sends a request and returns its id, without waiting for the answer. */
    int send(String method, Map params) {
        int id = ++requests
        write(JsonOutput.toJson([jsonrpc: '2.0', id: id, method: method, params: params]))
        id
    }

    /** The answer to the request {@code id}, or to a message without a readable id: the whole message, with its {@code result} or {@code error}. */
    Map answerTo(Object id) {
        answers.computeIfAbsent(id) { new CompletableFuture<Map>() }.get(40, TimeUnit.SECONDS)
    }

    /** Sends a request and waits for its answer. */
    Map request(String method, Map params) { answerTo(send(method, params)) }

    /** Sends a notification. */
    void tell(String method, Map params) { write(JsonOutput.toJson([jsonrpc: '2.0', method: method, params: params])) }

    /** Answers a request the agent sent. */
    void answer(Map request, Map result) { write(JsonOutput.toJson([jsonrpc: '2.0', id: request.id, result: result])) }

    /** The updates of {@code session}, in order, each as its {@code update} object. */
    List<Map> updates(String session) {
        received.findAll { it.method == 'session/update' && it.params.sessionId == session }*.params*.update
    }

    /** The first message received for which {@code which} is true, waiting for it. */
    Map awaitReceived(Closure<Boolean> which) {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < until) {
            var found = received.find(which)
            if (found != null) return found
            Thread.sleep(20)
        }
        throw new AssertionError("no such message within 30 seconds; received ${received}")
    }

    /** Closes the command's standard input, as an editor that quits does. */
    @Override void close() { writes.close() }
}
