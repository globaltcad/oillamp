package dev.oillamp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.Pipe;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import sprouts.Association;
import sprouts.Pair;
import java.util.concurrent.LinkedBlockingQueue;

import dev.lamp.LampExitStatus;
import dev.lamp.LampLauncher;

/// Runs the engine commands of a program that uses the `dev.lamp` API inside a session's own
/// process, such as the AG-UI server: each on a thread of this process, against the session's
/// own [Machine], rather than in a Java process of its own.
///
/// To the program, each command looks like the separate process [LampLauncher] normally starts.
/// It writes to the command's standard input and reads JSON lines from its standard output,
/// through real pipes, and closing the input ends a command that watches it, such as `follow`.
/// Only where the command runs is different. So the program needs nothing but the public API, and
/// a scenario on a simulated machine reaches it as the real machine does.
///
/// A command prints nothing to this process's own output, which is the session's: for a session
/// an application started, that output carries the session's events to it.
record InProcessLauncher(Machine machine) implements LampLauncher {

    @Override
    public Process launch(List<String> arguments, Association<String, String> variables) throws IOException {
        Map<String, String> environment = new LinkedHashMap<>();
        for (Pair<String, String> variable : variables)
            environment.put(variable.first(), variable.second());
        return new CommandOnAThread(machine, arguments, environment);
    }

    /// One engine command, run on a thread, as a [Process].
    ///
    /// Its events go to the pipe through a thread of their own, not from the thread that reports
    /// them: a pipe's channel written by an interrupted thread would be closed, and the engine
    /// interrupts its own threads as a session ends.
    private static final class CommandOnAThread extends Process {
        private final Pipe toCommand = Pipe.open();
        private final Pipe fromCommand = Pipe.open();
        private final OutputStream programWrites = Channels.newOutputStream(toCommand.sink());
        private final InputStream programReads = Channels.newInputStream(fromCommand.source());
        private final Thread runner;
        /// An error until the command reports how it ended, in case it never can.
        private volatile int exit = LampExitStatus.ERROR.code();

        CommandOnAThread(Machine machine, List<String> arguments, Map<String, String> environment) throws IOException {
            InputStream commandReads = Channels.newInputStream(toCommand.source());
            Machine redirected = new RedirectedMachine(machine, commandReads, environment);
            OutputStream commandWrites = Channels.newOutputStream(fromCommand.sink());
            // Each line in order, and then an empty one for the end of the output.
            LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>();
            Thread.ofVirtual().name("oillamp-in-process-output").start(() -> {
                try (commandWrites) {
                    for (String line = lines.take(); !line.isEmpty(); line = lines.take()) {
                        commandWrites.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                        commandWrites.flush();
                    }
                } catch (IOException programGone) {
                    // The program stopped reading; the command runs on, as a process would.
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            String[] argv = arguments.toArray(String[]::new);
            runner = Thread.ofVirtual().name("oillamp-in-process-" + (argv.length == 0 ? "command" : argv[0])).start(() -> {
                try {
                    exit = OilLamp.printingNothingOn(redirected).observedBy(event -> lines.offer(event.toJson()))
                            .run(argv).status().code();
                } finally {
                    // As a process's standard input closes when it exits: a program still writing
                    // to it is told, rather than left waiting for a reader that is gone.
                    try {
                        commandReads.close();
                    } catch (IOException alreadyClosed) {
                        // Closed by the command itself.
                    }
                    lines.offer("");
                }
            });
        }

        @Override public OutputStream getOutputStream() { return programWrites; }
        @Override public InputStream getInputStream() { return programReads; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }

        @Override
        public int waitFor() throws InterruptedException {
            runner.join();
            return exit;
        }

        @Override
        public int exitValue() {
            if (runner.isAlive()) throw new IllegalThreadStateException("the command is still running");
            return exit;
        }

        @Override public boolean isAlive() { return runner.isAlive(); }

        /// Closes the command's standard input, which ends a command that watches it.
        @Override
        public void destroy() {
            try {
                programWrites.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
