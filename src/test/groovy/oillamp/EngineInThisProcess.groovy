package oillamp

import dev.oillamp.Machine
import dev.oillamp.OilLamp

import java.nio.channels.Channels
import java.nio.channels.Pipe
import java.nio.charset.StandardCharsets
import java.util.concurrent.LinkedBlockingQueue

/**
 * oillamp's engine, run on a thread of this JVM against a simulated machine, but looking to a
 * {@link dev.lamp.Lamp} exactly like the separate process it normally starts.
 *
 * <p>The two pipes are real: the lamp writes to the engine's standard input and reads JSON lines
 * from its standard output, and closing the input ends the session. Only where the engine runs is
 * different. A real child process would run against the real machine, and would need podman.
 *
 * <p>The engine's events are written to the pipe by a thread of their own, not by the thread
 * that reports them. A real engine prints them to its standard output, which an interrupt does
 * not close; a pipe's channel, written by an interrupted thread, would be closed.
 */
class EngineInThisProcess extends Process {

    /** The application writes here; the engine reads it as its standard input. */
    private final Pipe toEngine = Pipe.open()
    /** The engine writes its events here; the application reads them as its standard output. */
    private final Pipe fromEngine = Pipe.open()
    private final OutputStream applicationWrites = Channels.newOutputStream(toEngine.sink())
    private final InputStream applicationReads = Channels.newInputStream(fromEngine.source())
    private final Thread runner
    private volatile int exit = -1

    /** The command line the lamp asked for, such as {@code at <dir> --embedded}. */
    final List<String> arguments

    /** What the lamp added to the engine's environment, such as a model key. */
    final Map<String, String> environment

    EngineInThisProcess(Machine.SimulationBuilder simulation, List<String> arguments, sprouts.Association<String, String> variables) {
        this.arguments = List.copyOf(arguments)
        Map<String, String> environment = [:]
        variables.each { environment[it.first()] = it.second() }
        this.environment = Map.copyOf(environment)
        OutputStream engineWrites = Channels.newOutputStream(fromEngine.sink())
        // One builder serves every engine of a scenario, and an application may start two at
        // once, such as one following a session while another lists the sandboxes. Set and
        // built in one step, each machine gets its own engine's standard input; otherwise the
        // follower could be built with the lister's, and stop following when the lister ends.
        Machine machine
        synchronized (simulation) {
            environment.each { name, value -> simulation.environmentVariable(name, value) }
            machine = simulation.standardInput(Channels.newInputStream(toEngine.source())).build()
        }
        // Each line in order, and then an empty one for the end of the output.
        var lines = new LinkedBlockingQueue<String>()
        Thread.start('engine-in-this-process-output') {
            try {
                String line
                while (!(line = lines.take()).isEmpty()) {
                    engineWrites.write((line + '\n').getBytes(StandardCharsets.UTF_8))
                    engineWrites.flush()
                }
            } finally {
                engineWrites.close()
            }
        }
        runner = Thread.start('engine-in-this-process') {
            try {
                var outcome = OilLamp.on(machine).observedBy { event -> lines.offer(event.toJson()) }
                                     .run(arguments as String[])
                exit = outcome.status().code()
            } finally {
                lines.offer('')
            }
        }
    }

    @Override OutputStream getOutputStream() { applicationWrites }
    @Override InputStream getInputStream() { applicationReads }
    @Override InputStream getErrorStream() { InputStream.nullInputStream() }
    @Override int waitFor() { runner.join(); exit }
    @Override int exitValue() {
        if (runner.alive) throw new IllegalThreadStateException('the engine is still running')
        exit
    }
    @Override void destroy() { applicationWrites.close() }
}
