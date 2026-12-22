package dev.acp;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Optional;

import dev.lamp.LampClient;

/// An ACP agent for one editor, which speaks the Agent Client Protocol with it over two streams and
/// passes what it asks on to the agent of a running lamp (`docs/ACP.md`).
///
/// `oillamp acp <dir>` loads this class by name and runs it on its standard input and output; the
/// engine never compiles against it, and this package uses nothing of the engine but the public
/// Lamp API (`dev.lamp`, `dev.cli`). So this class is the package's only public one.
///
/// Each ACP session is a conversation of the agent's, found by the session's id as the
/// conversation's key.
public final class AcpServer implements Runnable, AutoCloseable {

    private final Wire wire;
    private final Requests requests;

    private AcpServer(Wire wire, Requests requests) {
        this.wire = wire;
        this.requests = requests;
    }

    /// A server for the editor at the other end of `input` and `output`, which [#run] starts.
    ///
    /// @param client  the client, with the launcher its engine commands run with
    /// @param lamp    the lamp's directory. Its session need not run yet; a request that needs it
    ///                is refused until it does
    /// @param model   the model the lamp is given before each prompt; empty to leave it as it is
    /// @param version oillamp's version, which the editor is told
    public static AcpServer on(LampClient client, Path lamp, Optional<String> model, InputStream input, OutputStream output,
                               String version) {
        Wire wire = new Wire(input, output);
        return new AcpServer(wire, new Requests(wire, client, lamp.toAbsolutePath().normalize(), model, version));
    }

    /// Serves the editor until it closes the input, and then closes this server.
    @Override public void run() {
        try {
            wire.readAll(requests);
        } finally {
            close();
        }
    }

    /// Stops the runs the editor started, which it can no longer hear of, and stops following the
    /// lamp's session, which goes on. Returns when that is done. Closing twice does nothing more.
    @Override public void close() { requests.close(); }
}
