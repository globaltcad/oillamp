package dev.acp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/// The connection to the editor: JSON-RPC 2.0 messages, each on a line of its own. Any thread may
/// write; one thread reads.
final class Wire {

    private static final Logger LOG = LoggerFactory.getLogger(Wire.class);
    /// Jackson's own limit for one text is 20 million characters, which a picture in Base64 can exceed.
    /// This one lets through the largest file a prompt can have, 64 MiB.
    private static final int LONGEST_TEXT = 100_000_000;
    static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(LONGEST_TEXT).build()).build());

    /// Who the editor's messages go to, one at a time and in the order they came. It must not wait
    /// for anything the editor has yet to say.
    interface Receiver {
        void request(JsonNode id, String method, JsonNode params);
        void notification(String method, JsonNode params);
    }

    /// All that this server ever sends of its own accord. ACP also has requests to read and write the
    /// person's files and to run commands for them. Those would lead around the sandbox, so there is
    /// no way to send one.
    enum Outgoing {
        UPDATE("session/update"), REQUEST_PERMISSION("session/request_permission"), CANCEL_REQUEST("$/cancel_request");

        private final String method;

        Outgoing(String method) { this.method = method; }
    }

    /// A request the editor was sent.
    ///
    /// @param answer its result; fails when the editor answers with an error, or is gone
    record Asked(long id, CompletableFuture<JsonNode> answer) {}

    private final InputStream input;
    private final OutputStream output;
    private final Object writing = new Object();
    private final AtomicLong asked = new AtomicLong();
    private final ConcurrentHashMap<Long, Asked> unanswered = new ConcurrentHashMap<>();
    private volatile boolean ended;

    Wire(InputStream input, OutputStream output) {
        this.input = input;
        this.output = output;
    }

    /// Reads until the editor closes the connection, or it breaks.
    void readAll(Receiver receiver) {
        try {
            BufferedReader lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            for (String line = lines.readLine(); line != null; line = lines.readLine())
                if (!line.isBlank()) read(line, receiver);
        } catch (IOException gone) {
            LOG.debug("The connection to the editor broke", gone);
        } finally {
            end();
        }
    }

    private void read(String line, Receiver receiver) {
        JsonNode message;
        try {
            message = JSON.readTree(line);
        } catch (JsonProcessingException notJson) {
            fail(JSON.nullNode(), new Refused(Refused.PARSE_ERROR, "not JSON"));
            return;
        }
        JsonNode id = message.path("id");
        JsonNode method = message.path("method");
        if (method.isTextual()) {
            if (id.isTextual() || id.isIntegralNumber()) receiver.request(id, method.textValue(), message.path("params"));
            else if (id.isMissingNode()) receiver.notification(method.textValue(), message.path("params"));
            else fail(JSON.nullNode(), new Refused(Refused.INVALID_REQUEST, "a request's id is text or a whole number"));
        } else if (id.isIntegralNumber() && (message.has("result") || message.has("error"))) {
            Asked request = unanswered.remove(id.longValue());
            if (request == null) return;
            if (message.has("result")) request.answer().complete(message.path("result"));
            else request.answer().completeExceptionally(new IOException("the editor answered with an error: " + message.path("error")));
        } else {
            fail(JSON.nullNode(), new Refused(Refused.INVALID_REQUEST, "neither a request, a notification nor an answer"));
        }
    }

    /// Nothing more is read: the requests that wait for the editor's answer fail.
    void end() {
        ended = true;
        for (Asked request : unanswered.values()) request.answer().completeExceptionally(new IOException("the editor is gone"));
        unanswered.clear();
    }

    Asked ask(Outgoing what, ObjectNode params) {
        Asked request = new Asked(asked.incrementAndGet(), new CompletableFuture<>());
        unanswered.put(request.id(), request);
        write(message().put("id", request.id()).put("method", what.method).set("params", params));
        // Ended meanwhile, so that end() may have missed it.
        if (ended) end();
        return request;
    }

    /// Tells the editor that the answer to `request` is no longer needed.
    void takeBack(Asked request) {
        if (unanswered.containsKey(request.id())) tell(Outgoing.CANCEL_REQUEST, JSON.createObjectNode().put("requestId", request.id()));
    }

    private void tell(Outgoing what, ObjectNode params) { write(message().put("method", what.method).set("params", params)); }

    /// A `session/update` of the session `sessionId`.
    void update(String sessionId, ObjectNode update) {
        tell(Outgoing.UPDATE, JSON.createObjectNode().put("sessionId", sessionId).set("update", update));
    }

    void answer(JsonNode id, ObjectNode result) {
        ObjectNode message = message();
        message.set("id", id);
        write(message.set("result", result));
    }

    void fail(JsonNode id, Refused why) {
        ObjectNode error = JSON.createObjectNode().put("code", why.code()).put("message", why.why());
        why.sessionId().ifPresent(session -> error.putObject("data").put("sessionId", session));
        ObjectNode message = message();
        message.set("id", id);
        write(message.set("error", error));
    }

    private static ObjectNode message() { return JSON.createObjectNode().put("jsonrpc", "2.0"); }

    private void write(JsonNode message) {
        // Jackson escapes line breaks in text, so a message is one line.
        byte[] line = (message + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (writing) {
            try {
                output.write(line);
                output.flush();
            } catch (IOException gone) {
                // The editor stopped reading; its input ends too, and with it this server.
                LOG.debug("Could not write to the editor", gone);
            }
        }
    }
}
