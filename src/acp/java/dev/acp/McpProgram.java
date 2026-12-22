package dev.acp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import sprouts.Tuple;

/// A running MCP server of the client's: a program on the person's computer that this talks to over
/// its standard input and output, one JSON-RPC message on a line. Its standard error goes to ours,
/// which editors keep in a log.
final class McpProgram implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(McpProgram.class);

    private static final String PROTOCOL_VERSION = "2025-06-18";
    /// An IDE's server can be a Java program of its own, which takes a while to start.
    private static final Duration STARTING = Duration.ofSeconds(30);
    private static final Duration LISTING = Duration.ofSeconds(10);
    /// The most pages of tools asked for, so that a server that always names a next one is not asked forever.
    private static final int MOST_PAGES = 50;
    /// The longest message taken, so that a server that never ends its line does not fill the memory.
    private static final int LONGEST_LINE = 32 * 1024 * 1024;

    private final Process process;
    /// What is still to be written; an empty one closes the server's input.
    private final LinkedBlockingQueue<Optional<byte[]>> unwritten = new LinkedBlockingQueue<>();
    private final AtomicLong asked = new AtomicLong();
    private final ConcurrentHashMap<Long, CompletableFuture<JsonNode>> unanswered = new ConcurrentHashMap<>();
    private volatile boolean ended;
    private volatile String instructions = "";

    private McpProgram(Process process) { this.process = process; }

    /// Starts `program`. [#introduce] has to come before anything is asked of it.
    static McpProgram start(OfferedMcpServer.Program program) throws IOException {
        Tuple<String> command = program.command();
        // A path from the current directory would depend on where this server runs.
        if (command.first().contains("/") && !Path.of(command.first()).isAbsolute())
            throw new IOException("its command must be an absolute path, or a name on the PATH");
        ProcessBuilder builder = new ProcessBuilder(command.toList());
        // Not in the workspace, which the agent can write to: `npx` and `python -m`, for example, run
        // what they find in the directory they are started in.
        builder.directory(Path.of(System.getProperty("user.home")).toFile());
        builder.redirectError(ProcessBuilder.Redirect.INHERIT);
        try {
            program.environment().forEach(variable -> builder.environment().put(variable.first(), variable.second()));
        } catch (IllegalArgumentException notAVariable) {
            throw new IOException("its environment has a variable with an impossible name or value");
        }
        McpProgram started = new McpProgram(builder.start());
        Thread.ofPlatform().daemon().name("acp-mcp-reader").start(started::readAll);
        Thread.ofPlatform().daemon().name("acp-mcp-writer").start(started::writeAll);
        return started;
    }

    /// Greets the server, as MCP wants it before anything else.
    void introduce() throws IOException, InterruptedException {
        ObjectNode hello = Wire.JSON.createObjectNode().put("protocolVersion", PROTOCOL_VERSION);
        // Nothing a server could ask of a client is offered.
        hello.putObject("capabilities");
        hello.putObject("clientInfo").put("name", "oillamp").put("version", "1");
        instructions = ask("initialize", hello, STARTING).path("instructions").asText().strip();
        write(message("notifications/initialized"));
    }

    /// What the server said about using its tools when it was greeted; empty when it said nothing.
    String instructions() { return instructions; }

    boolean isAlive() { return !ended && process.isAlive(); }

    /// The tools the server has now, as MCP describes them.
    Tuple<JsonNode> tools() throws IOException, InterruptedException {
        Tuple<JsonNode> tools = Tuple.of(JsonNode.class);
        ObjectNode page = Wire.JSON.createObjectNode();
        for (int i = 0; i < MOST_PAGES; i++) {
            JsonNode listed = ask("tools/list", page, LISTING);
            for (JsonNode tool : listed.path("tools")) tools = tools.add(tool);
            if (!listed.path("nextCursor").isTextual()) break;
            page = Wire.JSON.createObjectNode().put("cursor", listed.path("nextCursor").textValue());
        }
        return tools;
    }

    /// Has the server carry out a call, and waits for its result. Interrupting the thread takes the call back.
    JsonNode call(String tool, JsonNode arguments, Duration within) throws IOException, InterruptedException {
        ObjectNode params = Wire.JSON.createObjectNode().put("name", tool);
        params.set("arguments", arguments);
        return ask("tools/call", params, within);
    }

    private JsonNode ask(String method, ObjectNode params, Duration within) throws IOException, InterruptedException {
        long id = asked.incrementAndGet();
        CompletableFuture<JsonNode> answer = new CompletableFuture<>();
        unanswered.put(id, answer);
        try {
            ObjectNode request = Wire.JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", method);
            write(request.set("params", params));
            // Ended meanwhile, so that the reader may have missed it.
            if (ended) throw new IOException("the server ended");
            return answer.get(within.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException failed) {
            throw failed.getCause() instanceof IOException why ? why : new IOException(failed.getCause());
        } catch (TimeoutException tooLong) {
            takeBack(id);
            throw new IOException("the server did not answer `" + method + "` within " + within.toSeconds() + " seconds");
        } catch (InterruptedException stopped) {
            takeBack(id);
            throw stopped;
        } finally {
            unanswered.remove(id);
        }
    }

    private void takeBack(long id) {
        ObjectNode message = message("notifications/cancelled");
        message.putObject("params").put("requestId", id);
        write(message);
    }

    private void readAll() {
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder line = new StringBuilder();
            for (int next = lines.read(); next >= 0; next = lines.read()) {
                if (next != '\n') {
                    if (line.length() == LONGEST_LINE) throw new IOException("a message of more than " + LONGEST_LINE + " characters");
                    line.append((char) next);
                    continue;
                }
                if (!line.toString().isBlank()) read(line.toString());
                line.setLength(0);
            }
        } catch (IOException gone) {
            LOG.debug("The connection to an MCP server broke", gone);
        } finally {
            nothingMoreComes();
        }
    }

    private void read(String line) {
        JsonNode message;
        try {
            message = Wire.JSON.readTree(line);
        } catch (JsonProcessingException notJson) {
            // Some programs also print what they do. MCP forbids it, and it does no harm.
            return;
        }
        JsonNode id = message.path("id");
        if (message.path("method").isTextual()) {
            if (id.isTextual() || id.isIntegralNumber()) answer(id, message.path("method").textValue());
            return;
        }
        CompletableFuture<JsonNode> answer = id.isIntegralNumber() ? unanswered.get(id.longValue()) : null;
        if (answer == null) return;
        if (message.has("error")) answer.completeExceptionally(new IOException(message.path("error").path("message").asText("the server refused the request")));
        else answer.complete(message.path("result"));
    }

    /// Answers a request of the server's: it may ask whether we are there, and nothing else.
    private void answer(JsonNode id, String method) {
        ObjectNode answer = Wire.JSON.createObjectNode().put("jsonrpc", "2.0");
        answer.set("id", id);
        if (method.equals("ping")) answer.putObject("result");
        else answer.putObject("error").put("code", Refused.METHOD_NOT_FOUND).put("message", "this client has no method " + method);
        write(answer);
    }

    private static ObjectNode message(String method) { return Wire.JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method); }

    /// Hands the message to the writer. Never waits, although the server may have stopped reading.
    private void write(JsonNode message) { unwritten.add(Optional.of((message + "\n").getBytes(StandardCharsets.UTF_8))); }

    /// Writes what [#write] was given, until told to close the server's input. On a thread of its own,
    /// since a write to a program that does not read ends only when the program does.
    private void writeAll() {
        try (OutputStream input = process.getOutputStream()) {
            for (Optional<byte[]> next = unwritten.take(); next.isPresent(); next = unwritten.take()) {
                input.write(next.get());
                input.flush();
            }
        } catch (IOException gone) {
            LOG.debug("An MCP server no longer takes messages", gone);
        } catch (InterruptedException impossible) {
            Thread.currentThread().interrupt();
        }
    }

    private void nothingMoreComes() {
        ended = true;
        for (CompletableFuture<JsonNode> answer : unanswered.values()) answer.completeExceptionally(new IOException("the server ended"));
    }

    /// Ends the server: by closing its input, as MCP wants it, and by force when it does not go within
    /// a second.
    @Override public void close() {
        // Found first, since they are nobody's children once the program is gone.
        Set<ProcessHandle> all = new HashSet<>(process.descendants().toList());
        nothingMoreComes();
        unwritten.add(Optional.empty());
        try {
            process.waitFor(1, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        all.addAll(process.descendants().toList());
        all.add(process.toHandle());
        for (ProcessHandle each : all) each.destroyForcibly();
    }
}
