package dev.oillamp;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.Optional;

import dev.cli.CliCommand;
import dev.lamp.LampClient;

/// Makes the ACP server (`docs/ACP.md`) that `oillamp acp` runs for an editor.
///
/// Like the AG-UI server, it lives in a source set of its own, `src/acp`, uses nothing of the engine
/// but the public Lamp API, and is loaded by name. It reaches the lamp's session through a
/// [LampClient], whose engine commands run on threads of this process ([InProcessLauncher]).
final class AcpServerStartUtil {

    private AcpServerStartUtil() {}

    /// The server's class, named and never imported.
    static final String SERVER = "dev.acp.AcpServer";

    /// A server for the editor.
    ///
    /// @param serving serves it, until it closes this process's standard input
    /// @param closing stops the runs the editor started, and the serving
    record Server(Runnable serving, AutoCloseable closing) {}

    /// The server for the lamp that `acp` names, on the machine's standard input and output, or the problem
    /// `OIL-ACP-001`.
    static Result<Server> on(Machine machine, CliCommand.Acp acp, String version) {
        try {
            Object server = Class.forName(SERVER)
                    .getMethod("on", LampClient.class, Path.class, Optional.class, InputStream.class, OutputStream.class, String.class)
                    .invoke(null, LampClient.launchedBy(new InProcessLauncher(machine)), acp.lamp(), acp.model(),
                            machine.standardInput(), machine.standardOutput(), version);
            return Result.ok(new Server((Runnable) server, (AutoCloseable) server));
        } catch (InvocationTargetException failed) {
            return Result.err(ProblemCatalogUtil.acpNotStarted(ProblemCatalogUtil.reason(failed.getCause() == null ? failed : failed.getCause())));
        } catch (ReflectiveOperationException | ClassCastException missing) {
            return Result.err(ProblemCatalogUtil.acpNotStarted(
                    "this oillamp was built without its ACP server (" + SERVER + " is missing: " + missing + ")"));
        }
    }
}
