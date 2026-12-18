package dev.agui;

import computer.iroh.Accepting;
import computer.iroh.BiStream;
import computer.iroh.Connection;
import computer.iroh.Endpoint;
import computer.iroh.EndpointAddr;
import computer.iroh.EndpointBuilder;
import computer.iroh.EndpointId;
import computer.iroh.Incoming;
import computer.iroh.IrohException;
import computer.iroh.RecvStream;
import computer.iroh.SendStream;
import kotlin.ResultKt;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.ContinuationInterceptor;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.coroutines.intrinsics.IntrinsicsKt;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.interfaces.EdECPrivateKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/// Iroh is the preferred way into an AG-UI server. It carries opaque TCP bytes on authenticated
/// QUIC streams; HTTP and its bearer-token checks remain in [AgUiServer].
final class IrohTransport implements MeetingPoint {
    private static final byte[] ALPN = "lamp-agui/1".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_CONNECTIONS = 16;
    private static final int MAX_STREAMS = 32;
    private static final long DIAL_MILLIS = 3_000;
    private static final Logger LOG = LoggerFactory.getLogger(IrohTransport.class);

    interface Way extends AutoCloseable { java.net.URI base(); }

    @Override public AutoCloseable open(KeyPair identity, InetSocketAddress local) {
        if (local.getAddress() == null || !local.getAddress().isLoopbackAddress() || local.getPort() == 0)
            throw new IllegalArgumentException("Iroh forwards only to a bound loopback listener");
        var supervisor = new Supervisor(identity, local);
        supervisor.start();
        return supervisor;
    }

    /// Binds off the session's startup path and retries, so offline networks never delay local AG-UI.
    private static final class Supervisor implements AutoCloseable {
        private final KeyPair identity;
        private final InetSocketAddress local;
        private final Object lock = new Object();
        private final PeerAddresses peerAddresses = new PeerAddresses();
        private @Nullable Server running;
        private @Nullable Thread worker;
        private volatile boolean closed;

        Supervisor(KeyPair identity, InetSocketAddress local) {
            this.identity = identity;
            this.local = local;
        }

        void start() {
            worker = Thread.ofVirtual().name("oillamp-iroh").start(this::run);
        }

        private void run() {
            while (!closed) {
                Server server = null;
                try {
                    var endpoint = serverEndpoint(identity);
                    if (closed) { shutdown(endpoint); break; }
                    server = new Server(endpoint, local, peerAddresses);
                    synchronized (lock) {
                        if (closed) { server.close(); break; }
                        running = server;
                        server.start();
                        while (!closed && server.isAlive()) lock.wait(1_000);
                        running = null;
                    }
                    if (!closed) LOG.warn("Anywhere Iroh stopped accepting; restarting while local AG-UI keeps running");
                } catch (InterruptedException closing) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception | LinkageError failed) {
                    if (closed) break;
                    LOG.warn("Anywhere Iroh could not start; retrying while local AG-UI keeps running: {}", message(failed));
                } finally {
                    if (server != null) server.close();
                }
                try { Thread.sleep(5_000); }
                catch (InterruptedException closing) { Thread.currentThread().interrupt(); break; }
            }
        }

        @Override public void close() {
            Server server;
            Thread runningWorker;
            synchronized (lock) {
                closed = true;
                server = running;
                runningWorker = worker;
                lock.notifyAll();
            }
            if (server != null) server.close();
            if (runningWorker != null) {
                runningWorker.interrupt();
                boolean interrupted = Thread.interrupted();
                try { runningWorker.join(5_000); }
                catch (InterruptedException closing) { interrupted = true; }
                finally { if (interrupted) Thread.currentThread().interrupt(); }
            }
        }
    }

    static Endpoint serverEndpoint(KeyPair identity) throws Exception {
        return serverEndpoint(identity, false);
    }

    static Endpoint serverEndpoint(KeyPair identity, boolean loopback) throws Exception {
        if (!(identity.getPrivate() instanceof EdECPrivateKey privateKey) || privateKey.getBytes().isEmpty())
            throw new IllegalArgumentException("Iroh requires an Ed25519 private key");
        byte[] seed = privateKey.getBytes().orElseThrow();
        try (var builder = new EndpointBuilder()) {
            if (loopback) {
                builder.applyMinimal();
                builder.bindAddr("127.0.0.1:0");
                builder.bindAddr("[::1]:0");
            } else builder.applyN0();
            builder.alpns(List.of(ALPN));
            try { builder.secretKey(seed); }
            finally { Arrays.fill(seed, (byte) 0); }
            return await(cont -> builder.bind(cont), DIAL_MILLIS);
        }
    }

    /// Local-only endpoint used by transport probes; production uses discovery and relays.
    static Server testServer(KeyPair identity, InetSocketAddress local) throws Exception {
        var server = new Server(serverEndpoint(identity, true), local);
        server.start();
        return server;
    }

    static Endpoint clientEndpoint() throws Exception {
        try (var builder = new EndpointBuilder()) {
            builder.applyN0();
            return await(cont -> builder.bind(cont), DIAL_MILLIS);
        }
    }

    static Way dial(String identity, @Nullable List<String> direct) throws IOException, InterruptedException {
        byte[] key = decodeIdentity(identity);
        try {
            return dial(key, direct == null ? clientEndpoint() : testEndpoint(), direct);
        } catch (Exception failed) {
            if (failed instanceof InterruptedException interrupted) throw interrupted;
            if (failed instanceof IOException io) throw io;
            throw new IOException("Iroh dial failed: " + message(failed), failed);
        }
    }

    /// A direct-address dial with an isolated loopback endpoint, for the local transport probe.
    static Way dial(byte[] publicKey, List<String> direct) throws Exception {
        return dial(publicKey, testEndpoint(), direct);
    }

    private static Way dial(byte[] publicKey, Endpoint endpoint, @Nullable List<String> direct) throws Exception {
        EndpointId id = null;
        EndpointAddr address = null;
        Connection connection = null;
        boolean keepEndpoint = false;
        try {
            id = EndpointId.Companion.fromBytes(publicKey);
            address = new EndpointAddr(id, null, direct == null ? List.of() : direct);
            Endpoint finalEndpoint = endpoint;
            EndpointAddr finalAddress = address;
            connection = await(cont -> finalEndpoint.connect(finalAddress, ALPN, cont), DIAL_MILLIS);
            try (EndpointId remote = connection.remoteId()) {
                if (!id.equals(remote)) throw new IOException("Iroh connected to an unexpected lamp identity");
            }
            var way = new ClientWay(endpoint, connection);
            keepEndpoint = true;
            return way;
        } catch (TimeoutException timedOut) {
            throw new IOException("Iroh dial timed out", timedOut);
        } finally {
            if (!keepEndpoint) {
                closeQuietly(connection);
                shutdown(endpoint);
            }
            closeQuietly(address);
            closeQuietly(id);
        }
    }

    private static Endpoint testEndpoint() throws Exception {
        try (var builder = new EndpointBuilder()) {
            builder.applyMinimal();
            builder.bindAddr("127.0.0.1:0");
            builder.bindAddr("[::1]:0");
            return await(cont -> builder.bind(cont), DIAL_MILLIS);
        }
    }

    private static final class PeerAddresses {
        private final java.util.Map<String, InetAddress> assigned = new java.util.HashMap<>();
        private int next = 1;

        synchronized InetAddress of(byte[] peer) {
            String key = java.util.Base64.getEncoder().encodeToString(peer);
            InetAddress known = assigned.get(key);
            if (known != null) return known;
            if (assigned.size() >= 4096) {
                var oldest = assigned.keySet().iterator();
                oldest.next();
                oldest.remove();
            }
            int number = next++;
            if (next > 65535) next = 1;
            InetAddress address = InetAddress.ofLiteral("127.1." + (number >>> 8) + "." + (number & 255));
            assigned.put(key, address);
            return address;
        }
    }

    static final class Server implements AutoCloseable {
        private final Endpoint endpoint;
        private final InetSocketAddress upstream;
        private final Semaphore connections = new Semaphore(MAX_CONNECTIONS);
        private final Semaphore streams = new Semaphore(MAX_STREAMS);
        private final Set<AutoCloseable> live = ConcurrentHashMap.newKeySet();
        private final AtomicBoolean closed = new AtomicBoolean();
        private final PeerAddresses peerAddresses;
        private volatile boolean accepting;

        Server(Endpoint endpoint, InetSocketAddress upstream) {
            this(endpoint, upstream, new PeerAddresses());
        }

        Server(Endpoint endpoint, InetSocketAddress upstream, PeerAddresses peerAddresses) {
            this.endpoint = endpoint;
            this.upstream = upstream;
            this.peerAddresses = peerAddresses;
        }

        void start() {
            accepting = true;
            Thread.ofVirtual().name("oillamp-iroh-accept").start(this::accept);
        }

        boolean isAlive() { return accepting && !closed.get(); }

        List<String> directAddresses() {
            return endpoint.boundSockets().stream()
                    .filter(a -> a.startsWith("127.0.0.1:") || a.startsWith("[::1]:"))
                    .toList();
        }

        private void accept() {
            try {
                while (!closed.get()) {
                    Incoming incoming;
                    try { incoming = await(cont -> endpoint.acceptNext(cont), -1); }
                    catch (Exception ended) { break; }
                    if (incoming == null) break;
                    if (!connections.tryAcquire()) {
                        closeQuietly(incoming);
                        continue;
                    }
                    Thread.ofVirtual().name("oillamp-iroh-connection").start(() -> serve(incoming));
                }
            } finally { accepting = false; }
        }

        private void serve(Incoming incoming) {
            Accepting accepting = null;
            Connection connection = null;
            try (incoming) {
                accepting = await(cont -> incoming.accept(cont), 5_000);
                if (accepting == null) return;
                Accepting accepted = accepting;
                connection = await(cont -> accepted.connect(cont), 5_000);
                if (connection == null) return;
                Connection connected = connection;
                EndpointId peer;
                try (var remote = connection.remoteId()) { peer = remote; }
                track(connection);
                byte[] peerKey;
                try (EndpointId remote = connection.remoteId()) { peerKey = remote.toBytes(); }
                InetAddress source = peerAddresses.of(peerKey);
                boolean first = true;
                while (!closed.get()) {
                    BiStream stream;
                    try { stream = await(cont -> connected.acceptBi(cont), first ? 30_000 : 600_000); }
                    catch (Exception ended) { break; }
                    first = false;
                    if (stream == null) break;
                    if (!streams.tryAcquire()) { closeQuietly(stream); continue; }
                    Thread.ofVirtual().name("oillamp-iroh-stream").start(() -> bridge(stream, source));
                }
            } catch (Exception ended) {
                // Shutdown or a failed incoming connection ends only this connection.
            } finally {
                if (connection != null) live.remove(connection);
                closeQuietly(connection);
                closeQuietly(accepting);
                connections.release();
            }
        }

        private void track(AutoCloseable resource) {
            live.add(resource);
            if (closed.get() && live.remove(resource)) closeQuietly(resource);
        }

        private void bridge(BiStream stream, InetAddress source) {
            try (stream) {
                Socket tcp = new Socket();
                try {
                    track(tcp);
                    if (closed.get()) return;
                    tcp.bind(new InetSocketAddress(source, 0));
                    tcp.connect(upstream, 3_000);
                    copyBoth(tcp, stream);
                } finally {
                    live.remove(tcp);
                    closeQuietly(tcp);
                }
            } catch (Exception failed) {
                // The peer sees this stream end; it never triggers a retry of its request.
            } finally {
                streams.release();
            }
        }




        @Override public void close() {
            if (!closed.compareAndSet(false, true)) return;
            shutdown(endpoint);
            for (var resource : live) closeQuietly(resource);
            live.clear();
        }
    }

    private static final class ClientWay implements Way {
        private final Endpoint endpoint;
        private final Connection connection;
        private final ServerSocket listener;
        private final Set<AutoCloseable> live = ConcurrentHashMap.newKeySet();
        private final Semaphore streams = new Semaphore(32);
        private final AtomicBoolean closed = new AtomicBoolean();

        ClientWay(Endpoint endpoint, Connection connection) throws IOException {
            this.endpoint = endpoint;
            this.connection = connection;
            this.listener = new ServerSocket(0, 16, InetAddress.ofLiteral("127.0.0.1"));
            Thread.ofVirtual().name("oillamp-iroh-client-accept").start(this::accept);
        }

        @Override public java.net.URI base() {
            return java.net.URI.create("http://127.0.0.1:" + listener.getLocalPort() + "/");
        }

        private void accept() {
            while (!closed.get()) {
                Socket tcp;
                try { tcp = listener.accept(); }
                catch (IOException ended) { break; }
                if (!streams.tryAcquire()) { closeQuietly(tcp); continue; }
                Thread.ofVirtual().name("oillamp-iroh-client-stream").start(() -> forward(tcp));
            }
        }

        private void forward(Socket tcp) {
            try (tcp) {
                live.add(tcp);
                if (closed.get()) return;
                BiStream stream = await(cont -> connection.openBi(cont), 3_000);
                if (stream == null) return;
                try (stream) {
                    live.add(stream);
                    copyBoth(tcp, stream);
                } finally {
                    live.remove(stream);
                }
            } catch (Exception failed) {
                // The local HTTP client sees its stream end; it decides whether to try again.
            } finally {
                live.remove(tcp);
                streams.release();
            }
        }

        @Override public void close() {
            if (!closed.compareAndSet(false, true)) return;
            closeQuietly(listener);
            for (var resource : live) closeQuietly(resource);
            live.clear();
            closeQuietly(connection);
            shutdown(endpoint);
        }
    }

    /// Copies one opaque TCP connection to one bidirectional QUIC stream, preserving both EOFs.
    private static void copyBoth(Socket tcp, BiStream stream) throws Exception {
        try (RecvStream receive = stream.recv(); SendStream send = stream.send()) {
            var upload = CompletableFuture.runAsync(() -> {
                try {
                    var input = tcp.getInputStream();
                    byte[] buffer = new byte[16 * 1024];
                    for (int n; (n = input.read(buffer)) >= 0; ) {
                        if (n > 0) {
                            byte[] chunk = Arrays.copyOf(buffer, n);
                            await(cont -> send.writeAll(chunk, cont), -1);
                        }
                    }
                    await(cont -> send.finish(cont), -1);
                } catch (Exception failed) {
                    // The peer may have stopped receiving while its response still flows.
                    try { tcp.shutdownInput(); }
                    catch (IOException ignored) { closeQuietly(tcp); }
                }
            }, runnable -> Thread.ofVirtual().name("oillamp-iroh-upload").start(runnable));
            try {
                var output = tcp.getOutputStream();
                while (true) {
                    byte[] bytes = read(receive, 16 * 1024);
                    if (bytes.length == 0) break;
                    output.write(bytes);
                }
                tcp.shutdownOutput();
            } catch (Exception failed) {
                closeQuietly(tcp);
                closeQuietly(stream);
                throw failed;
            }
            upload.get();
        }
    }

    /// Resumes Iroh's UniFFI continuations on ordinary Java virtual threads.
    private static final CoroutineContext JAVA_CONTEXT = new ContinuationInterceptor() {
        @Override public <T> Continuation<T> interceptContinuation(Continuation<? super T> continuation) {
            return new Continuation<>() {
                @Override public CoroutineContext getContext() { return continuation.getContext(); }
                @Override public void resumeWith(Object result) {
                    Thread.ofVirtual().name("oillamp-iroh-callback").start(() -> continuation.resumeWith(result));
                }
            };
        }
        @Override public void releaseInterceptedContinuation(Continuation<?> continuation) { }
        @SuppressWarnings("unchecked")
        @Nullable @Override public <E extends CoroutineContext.Element> E get(CoroutineContext.Key<E> key) {
            return key == ContinuationInterceptor.Key ? (E) this : null;
        }
        @Override public CoroutineContext minusKey(CoroutineContext.Key<?> key) {
            return key == ContinuationInterceptor.Key ? EmptyCoroutineContext.INSTANCE : this;
        }
        @Override public <R> R fold(R initial, kotlin.jvm.functions.Function2<? super R, ? super CoroutineContext.Element, ? extends R> operation) {
            return operation.invoke(initial, this);
        }
        @Override public CoroutineContext plus(CoroutineContext context) {
            return context == EmptyCoroutineContext.INSTANCE ? this : context.plus(this);
        }
        @Override public CoroutineContext.Key<?> getKey() { return ContinuationInterceptor.Key; }
    };

    private static final Method READ;
    static {
        try { READ = RecvStream.class.getMethod("read-qim9Vi0", int.class, Continuation.class); }
        catch (NoSuchMethodException missing) { throw new ExceptionInInitializerError(missing); }
    }

    private static byte[] read(RecvStream stream, int limit) throws Exception {
        return await(cont -> {
            try { return READ.invoke(stream, limit, cont); }
            catch (InvocationTargetException failed) {
                Throwable cause = failed.getCause();
                if (cause instanceof Exception exception) throw exception;
                if (cause instanceof Error error) throw error;
                throw new RuntimeException(cause);
            }
            catch (ReflectiveOperationException failed) { throw new RuntimeException(failed); }
        }, -1);
    }

    @FunctionalInterface interface Suspend<T> { Object start(Continuation<T> continuation) throws Exception; }

    @SuppressWarnings("unchecked")
    static <T> T await(Suspend<T> call, long timeoutMillis) throws Exception {
        var result = new CompletableFuture<T>();
        var handoff = new Object();
        var delivered = new boolean[]{false};
        var abandoned = new boolean[]{false};
        Continuation<T> continuation = new Continuation<>() {
            @Override public CoroutineContext getContext() { return JAVA_CONTEXT; }
            @Override public void resumeWith(Object outcome) {
                try {
                    ResultKt.throwOnFailure(outcome);
                    T value = (T) outcome;
                    boolean discard;
                    synchronized (handoff) {
                        discard = abandoned[0];
                        if (!discard) { delivered[0] = true; result.complete(value); }
                    }
                    if (discard) closeQuietly(value instanceof AutoCloseable resource ? resource : null);
                } catch (Throwable failed) {
                    synchronized (handoff) { if (!abandoned[0]) { delivered[0] = true; result.completeExceptionally(failed); } }
                }
            }
        };
        Object immediate = call.start(continuation);
        if (immediate != IntrinsicsKt.getCOROUTINE_SUSPENDED()) return (T) immediate;
        try {
            return timeoutMillis < 0 ? result.get() : result.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException timedOut) {
            boolean gaveUp;
            synchronized (handoff) { gaveUp = !delivered[0]; if (gaveUp) abandoned[0] = true; }
            if (gaveUp) throw timedOut;
            return result.join();
        } catch (InterruptedException interrupted) {
            boolean gaveUp;
            synchronized (handoff) { gaveUp = !delivered[0]; if (gaveUp) abandoned[0] = true; }
            if (gaveUp) throw interrupted;
            T value = result.join();
            Thread.currentThread().interrupt();
            return value;
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof Exception exception) throw exception;
            if (cause instanceof Error error) throw error;
            throw new RuntimeException(cause);
        }
    }

    private static void shutdown(Endpoint endpoint) {
        boolean interrupted = Thread.interrupted();
        try { await(cont -> endpoint.shutdown(cont), 1_000); }
        catch (InterruptedException closing) { interrupted = true; }
        catch (Exception ignored) { /* Closing the endpoint below releases it even when offline. */ }
        finally {
            closeQuietly(endpoint);
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static byte[] decodeIdentity(String identity) throws IOException {
        if (identity.length() != 52) throw new IOException("Not a lamp identity");
        byte[] out = new byte[32];
        int bits = 0, buffer = 0, index = 0;
        for (int i = 0; i < identity.length(); i++) {
            int value = "abcdefghijklmnopqrstuvwxyz234567".indexOf(identity.charAt(i));
            if (value < 0) throw new IOException("Not a lamp identity");
            buffer = (buffer << 5) | value;
            bits += 5;
            if (bits >= 8) { bits -= 8; out[index++] = (byte) (buffer >>> bits); }
        }
        if (index != 32) throw new IOException("Not a lamp identity");
        return out;
    }

    private static InetAddress sourceAddress(byte[] peer) throws IOException {
        byte[] hash;
        try { hash = MessageDigest.getInstance("SHA-256").digest(peer); }
        catch (java.security.NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
        int a = 1 + (hash[0] & 0x7f);
        int b = hash[1] & 0xff;
        int c = hash[2] & 0xff;
        return InetAddress.ofLiteral("127." + a + "." + b + "." + c);
    }

    private static String message(Throwable failed) {
        return failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage();
    }

    private static void closeQuietly(@Nullable AutoCloseable resource) {
        if (resource == null) return;
        try { resource.close(); }
        catch (Exception ignored) { /* Best-effort cleanup after a failed connection. */ }
    }
}
