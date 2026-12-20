package dev.agui;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import com.sun.net.httpserver.HttpServer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.cli.LampAguiClient;
import dev.cli.LampAguiToken;
import dev.lamp.LampClient;

/// A server through which chat clients talk to a lamp's agent over AG-UI (`docs/AGUI.md`).
///
/// A lamp's session runs one when `[agui]` in its `oillamp.toml` turns it on, from when it starts
/// until it ends. The session loads this class by name and calls [#start]; it never compiles
/// against it, and this package uses nothing of the engine but the public `dev.lamp` API. So
/// this class is the package's only public one, and takes only JDK types and those of the public
/// Lamp API (`dev.lamp`, `dev.cli`).
///
/// Each thread of a client is a conversation of the agent's, found by the thread's id as the
/// conversation's key. A run's messages go to the agent through [dev.lamp.Lamp#prompt], and the
/// run's events come back as AG-UI events.
public final class AgUiServer implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(AgUiServer.class);

    private final HttpServer server;
    private final @Nullable HttpServer torServer;
    private final ExecutorService requests;
    private final LampConnection connection;
    private final Clients clients;
    private final AutoCloseable meetingPoint;
    private final AutoCloseable onion;

    private AgUiServer(HttpServer server, @Nullable HttpServer torServer, ExecutorService requests, LampConnection connection,
                       Clients clients, AutoCloseable meetingPoint, AutoCloseable onion) {
        this.server = server;
        this.torServer = torServer;
        this.requests = requests;
        this.connection = connection;
        this.clients = clients;
        this.meetingPoint = meetingPoint;
        this.onion = onion;
    }

    /// Starts serving the agent of `lamp` on `address`, and returns once the server listens.
    ///
    /// @param client            the client, with the launcher its session's engine commands run with
    /// @param lamp              the lamp's directory
    /// @param address           where to listen: the loopback address, so that only programs on
    ///                          this machine can connect, or every address
    /// @param tokenSha256s      the SHA-256 of each random token a request may carry, as 64 hex digits
    /// @param loginSha256s      the logins, each username with the SHA-256 of the token a client
    ///                          makes from it and a password, as 64 hex digits ([LampAguiToken])
    /// @param allowedWebOrigins the origins of the web pages that may use the server, such as
    ///                          `https://chat.example.com`
    /// @param hosts             the host names the server answers to besides `localhost`,
    ///                          `127.0.0.1` and `[::1]`, such as `agent.example.com`
    /// @param clock             the clock that times the unknown tokens an address sends, which
    ///                          hold it back when there are too many within a minute
    /// @param clients           hears what programs did with the server lately, the latest first,
    ///                          from a thread of the server's, at most every few seconds and only
    ///                          when it changed: [LampAguiClient]
    /// @param identity          the lamp's key pair with `serve = "anywhere"`, empty otherwise: the
    ///                          server then opens a [MeetingPoint] under it, and closes it with itself
    /// @throws IOException when the server cannot listen there, such as on a port that is taken
    public static AgUiServer start(LampClient client, Path lamp, InetSocketAddress address, List<String> tokenSha256s,
                                   Map<String, String> loginSha256s, List<String> allowedWebOrigins, List<String> hosts,
                                   Clock clock, Consumer<List<LampAguiClient>> clients,
                                   Optional<KeyPair> identity) throws IOException {
        return start(client, lamp, address, tokenSha256s, loginSha256s, allowedWebOrigins, hosts, clock, clients,
                identity, null, TorDaemon.configured());
    }

    static AgUiServer start(LampClient client, Path lamp, InetSocketAddress address, List<String> tokenSha256s,
                            Map<String, String> loginSha256s, List<String> allowedWebOrigins, List<String> hosts,
                            Clock clock, Consumer<List<LampAguiClient>> clients, Optional<KeyPair> identity,
                            @Nullable MeetingPoint transport, Optional<MeetingPoint> tor) throws IOException {
        List<LampAguiToken> tokens = new ArrayList<>();
        for (String hash : tokenSha256s) tokens.add(new LampAguiToken.Random(hash.toLowerCase(Locale.ROOT)));
        loginSha256s.forEach((username, hash) -> tokens.add(new LampAguiToken.Login(username, hash.toLowerCase(Locale.ROOT))));
        Access access = new Access(Set.copyOf(hosts.stream().map(host -> host.toLowerCase(Locale.ROOT)).toList()),
                Set.copyOf(allowedWebOrigins), tokens);
        Threads threads = new Threads();
        Desktop desktop = new Desktop();
        LampConnection connection = new LampConnection(client, lamp, threads::showDesktop);
        HttpServer server = HttpServer.create(address, 0);
        ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
        Clients heard = new Clients(clients);
        serve(server, access, clock, connection, heard, requests, false, threads, desktop);
        AutoCloseable meetingPoint = () -> {};
        if (identity.isPresent()) {
            try {
                MeetingPoint chosen = transport == null ? new IrohTransport() : transport;
                meetingPoint = chosen.open(identity.get(), server.getAddress());
            } catch (RuntimeException | LinkageError failed) {
                // A missing native library or offline network must not stop local AG-UI.
                LOG.warn("Anywhere Iroh could not start; local AG-UI keeps running", failed);
            }
        }
        HttpServer torServer = null;
        AutoCloseable onion = () -> {};
        if (identity.isPresent() && tor.isPresent()) {
            try {
                torServer = HttpServer.create(new InetSocketAddress(java.net.InetAddress.ofLiteral("127.0.0.1"), 0), 0);
                serve(torServer, access, clock, connection, heard, requests, true, threads, desktop);
                onion = tor.get().open(identity.get(), torServer.getAddress());
            } catch (IOException | RuntimeException failed) {
                if (torServer != null) torServer.stop(0);
                torServer = null;
                TorDaemon.unavailable("could not start its loopback listener");
            }
        }
        return new AgUiServer(server, torServer, requests, connection, heard, meetingPoint, onion);
    }

    private static void serve(HttpServer server, Access access, Clock clock, LampConnection connection, Clients heard,
                              ExecutorService requests, boolean torIngress, Threads threads, Desktop desktop) {
        server.setExecutor(requests);
        server.createContext("/", new Endpoint(access, new RefusedTokens(clock), connection, heard, torIngress, threads, desktop));
        server.start();
    }

    /// Where the server listens.
    public InetSocketAddress address() { return server.getAddress(); }

    /// Stops serving: drops every connection, and stops following the session, which goes on.
    /// A run a client started goes on as well, and ends as the session ends.
    @Override
    public void close() {
        // Stop ingress before releasing either loopback port, so no tunnel can reach a reused port.
        try {
            onion.close();
        } catch (Exception failed) {
            TorDaemon.unavailable("could not stop its controller");
        }
        try {
            meetingPoint.close();
        } catch (Exception failed) {
            // The way in from outside ends with the server; there is nothing more to do for it.
        }
        if (torServer != null) torServer.stop(0);
        server.stop(0);
        requests.shutdownNow();
        clients.close();
        connection.close();
    }
}
