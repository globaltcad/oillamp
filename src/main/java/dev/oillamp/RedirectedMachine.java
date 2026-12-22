package dev.oillamp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import sprouts.Tuple;

/// `machine`, as one engine command run on a thread of this process sees it: with a standard
/// input of its own, and with the environment variables its caller added. Everything else is
/// `machine`'s.
///
/// [InProcessLauncher] runs the commands of a program that uses the `dev.lamp` API inside the
/// session's own process, such as the AG-UI server. Each command, `follow` for one, watches its
/// own standard input, which the program closes when it is done, as it would close a separate
/// engine process's.
///
/// @param environment the variables the caller added, which come before `machine`'s own
record RedirectedMachine(Machine machine, InputStream standardInput, Map<String, String> environment) implements Machine {

    RedirectedMachine {
        environment = Map.copyOf(environment);
    }

    @Override public Instant now() { return machine.now(); }
    @Override public ZoneId zone() { return machine.zone(); }
    @Override public String operatingSystemName() { return machine.operatingSystemName(); }
    @Override public Optional<String> environmentVariable(String name) {
        return Optional.ofNullable(environment.get(name)).or(() -> machine.environmentVariable(name));
    }
    @Override public Tuple<String> localAddresses() { return machine.localAddresses(); }
    @Override public String randomToken(int length) { return machine.randomToken(length); }
    /// Never: no person types into a command that a program runs on a thread.
    @Override public boolean isInteractive() { return false; }
    /// Nowhere: the process's own standard output is not the command's to write to.
    @Override public OutputStream standardOutput() { return OutputStream.nullOutputStream(); }
    @Override public Outcome run(Command command) { return machine.run(command); }
    @Override public Outcome run(Command command, Consumer<String> eachLine) { return machine.run(command, eachLine); }
    @Override public Window launch(Command command, Window.Stdio stdio) { return machine.launch(command, stdio); }
    @Override public Conversation converse(Command command) { return machine.converse(command); }
    @Override public Process exec(Command command) throws IOException { return machine.exec(command); }
    @Override public Optional<String> readSystemFile(Path path) { return machine.readSystemFile(path); }
    @Override public Tuple<Path> listSystemDirectory(Path path) { return machine.listSystemDirectory(path); }
    @Override public Optional<Path> locateExecutable(String name) { return machine.locateExecutable(name); }
}
