package dev.oillamp;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import dev.lamp.LampWebPort;
import sprouts.Association;
import sprouts.Tuple;

/// Starts a standalone OpenCode server inside the session's container and pairs with that server.
final class OpenCodeWebUtil {

    private static final Pattern VERSION = Pattern.compile("(?m)^(?:opencode +)?v?2\\.\\d+\\.\\d+\\S* *$");
    private static final Pattern PAIRING_CODE = Pattern.compile("[A-Za-z0-9_-]{1,256}");

    private OpenCodeWebUtil() {}

    static Result<URI> startServerAndCreateSignInLink(Machine machine, ContainerName container, LampWebPort port)
            throws InterruptedException {
        // Podman passes the variable through by name, so the password isn't in the command line.
        var credentials = Association.between(String.class, String.class)
                .put("OPENCODE_PASSWORD", machine.randomToken(40));
        Machine.Outcome version = machine.run(command(container, false, "--version").withEnvironment(credentials));
        if (!version.succeeded() || !VERSION.matcher(version.output().strip()).find())
            return failed("--spawn-opencode-web needs OpenCode 2 installed inside the lamp");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();

        String sandboxPort = Integer.toString(port.sandboxPort());
        Machine.Outcome started = machine.run(command(container, true, "serve", "--hostname", "127.0.0.1", "--port", sandboxPort)
                .withEnvironment(credentials));
        if (!started.succeeded()) return failed("could not start the OpenCode server inside the lamp");

        // The authenticated request succeeds only once the standalone server is ready. It runs
        // inside the sandbox so the server password never needs to go through the web relay.
        Machine.Command pair = command(container, false, "api", "--server", "http://127.0.0.1:" + sandboxPort, "POST", "/api/pair")
                .withEnvironment(credentials).withTimeout(Duration.ofSeconds(3));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            Machine.Outcome outcome = machine.run(pair);
            if (outcome.succeeded()) {
                Optional<String> code = JsonUtil.parse(outcome.output()).map(json -> json.path("code").textValue())
                        .filter(value -> PAIRING_CODE.matcher(value).matches());
                if (code.isEmpty()) return failed("OpenCode did not return a valid sign-in code");
                return Result.ok(port.link().resolve("/auth/connect/" + code.get()));
            }
            Thread.sleep(Duration.ofMillis(200));
        } while (System.nanoTime() < deadline);
        return failed("OpenCode did not answer the pairing request on port " + sandboxPort
                + "; check that the port is free and your OpenCode 2 version supports pairing");
    }

    private static Result<URI> failed(String reason) {
        return Result.err(ProblemCatalogUtil.openCodeWebNotStarted(reason));
    }

    private static Machine.Command command(ContainerName container, boolean detach, String... opencodeArgs) {
        Tuple<String> argv = Tuple.of(String.class, "podman", "exec");
        if (detach) argv = argv.add("--detach");
        return Machine.Command.of(argv.addAll(Tuple.of(String.class,
                "--user", "agent", "--workdir", WorkspaceMount.DESTINATION,
                "--env", "HOME=/home/agent", "--env", "OPENCODE_PASSWORD", container.value(),
                "bash", "-c", ". /etc/profile.d/oillamp.sh; exec opencode \"$@\"", "opencode"))
                .addAll(Tuple.of(String.class, opencodeArgs)))
                .withTimeout(Duration.ofSeconds(10)).labelled("OpenCode web");
    }
}
