package dev.agui;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;

import dev.lamp.LampClient;

/// A server through which chat clients talk to a lamp's agent over AG-UI (`docs/AGUI.md`).
///
/// A lamp's session runs one when `[agui]` in its `oillamp.toml` turns it on, from when it starts
/// until it ends. The session loads this class by name and calls [#start]; it never compiles
/// against it, and this package uses nothing of the engine but the public `dev.lamp` API. So
/// this class is the package's only public one, and takes only JDK and `dev.lamp` types.
///
/// Each thread of a client is a conversation of the agent's, found by the thread's id as the
/// conversation's key. A run's messages go to the agent through [dev.lamp.Lamp#prompt], and the
/// run's events come back as AG-UI events.
public final class AgUiServer implements AutoCloseable {

    private final HttpServer server;
    private final ExecutorService requests;
    private final LampConnection connection;

    private AgUiServer(HttpServer server, ExecutorService requests, LampConnection connection) {
        this.server = server;
        this.requests = requests;
        this.connection = connection;
    }

    /// Starts serving the agent of `lamp` on `address`, and returns once the server listens.
    ///
    /// @param client            the client, with the launcher its session's engine commands run with
    /// @param lamp              the lamp's directory
    /// @param address           where to listen: the loopback address, so that only programs on
    ///                          this machine can connect, or every address
    /// @param tokenSha256s      the SHA-256 of each token a request may carry, as 64 hex digits
    /// @param allowedWebOrigins the origins of the web pages that may use the server, such as
    ///                          `https://chat.example.com`
    /// @param hosts             the host names the server answers to besides `localhost`,
    ///                          `127.0.0.1` and `[::1]`, such as `agent.example.com`
    /// @throws IOException when the server cannot listen there, such as on a port that is taken
    public static AgUiServer start(LampClient client, Path lamp, InetSocketAddress address, List<String> tokenSha256s,
                                   List<String> allowedWebOrigins, List<String> hosts) throws IOException {
        Access access = new Access(Set.copyOf(hosts.stream().map(host -> host.toLowerCase(Locale.ROOT)).toList()),
                Set.copyOf(allowedWebOrigins), Set.copyOf(tokenSha256s.stream().map(hash -> hash.toLowerCase(Locale.ROOT)).toList()));
        LampConnection connection = new LampConnection(client, lamp);
        HttpServer server = HttpServer.create(address, 0);
        ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(requests);
        server.createContext("/", new RunEndpoint(access, connection));
        server.start();
        return new AgUiServer(server, requests, connection);
    }

    /// Where the server listens.
    public InetSocketAddress address() { return server.getAddress(); }

    /// Stops serving: drops every connection, and stops following the session, which goes on.
    /// A run a client started goes on as well, and ends as the session ends.
    @Override
    public void close() {
        server.stop(0);
        requests.shutdownNow();
        connection.close();
    }
}
