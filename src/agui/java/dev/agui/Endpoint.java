package dev.agui;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import org.jspecify.annotations.Nullable;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import dev.lamp.Lamp;
import dev.cli.LampConversation;
import dev.lamp.LampFailedException;
import dev.lamp.LampFileContent;
import dev.cli.LampAguiClient;
import dev.cli.LampAguiToken;
import dev.cli.LampAttachment;
import dev.cli.LampEvent;
import dev.cli.LampFile;
import dev.cli.LampId;
import dev.cli.LampMessage;
import dev.cli.LampPrompt;

/// What the server answers, and how.
///
/// `POST` with a `RunAgentInput` is a run, answered with the run's events as Server-Sent Events, as
/// AG-UI's HTTP binding has it. Any path will do, so that a reverse proxy can serve it under a path
/// of its own, such as `/agent/`, and pass that path on. After any such prefix come the requests of
/// oillamp's own ([Request]): the list of threads, opening one, stopping its run, renaming it and
/// deleting it, and the files of conversations.
///
/// A request that cannot be served is answered with an HTTP error and a line of text that says why,
/// before any event. Once a run is accepted, the answer is `200` and the events: first
/// `RUN_STARTED`, at once, even when the run waits behind others; then what the agent does; last
/// `RUN_FINISHED` or `RUN_ERROR`. While nothing happens, a comment line every few seconds keeps
/// proxies from closing the connection, and tells the server when the client has gone. A client
/// that goes away, as a chat's stop button does, stops the run it sent, unless it asked the server
/// to keep it running. A client that only opened the thread never stops it.
final class Endpoint implements HttpHandler {

    /// The largest request body taken. Files come in it as base64, a third longer than they are, so
    /// some 45 MB of them fit, besides a long chat's whole history.
    private static final int LARGEST_BODY = 64 * 1024 * 1024;
    /// How much more of a body that is too large is read, and thrown away: a client that is still
    /// sending would not see the answer.
    private static final long MOST_THROWN_AWAY = 256L * 1024 * 1024;
    /// The largest body taken of a request that renames a thread.
    private static final int LARGEST_RENAMING = 64 * 1024;
    /// What clients can do here, as the list of threads says: rename and delete threads, and watch
    /// the desktop at any time, with `GET /desktop`.
    private static final List<String> ABILITIES = List.of("rename", "delete", "desktop");
    /// How long the stream may be quiet before the server writes a comment line.
    private static final Duration QUIET = Duration.ofSeconds(10);

    private final Access access;
    private final RefusedTokens refusedTokens;
    private final LampConnection connection;
    private final Clients clients;
    private final Threads threads;
    private final Desktop desktop;

    /// What a request asks, by its method and path.
    private sealed interface Request {
        record ListThreads() implements Request {}
        record OpenThread(String threadId) implements Request {}
        record StopThread(String threadId) implements Request {}
        record RenameThread(String threadId) implements Request {}
        record DeleteThread(String threadId) implements Request {}
        /// @param file empty when the path names no file there could be
        record GetFile(Optional<LampId.File> file) implements Request {}
        record WatchDesktop() implements Request {}
        record Run() implements Request {}
        record Unknown() implements Request {}

        /// @param rawPath the path as the client sent it, with a thread's id percent-encoded
        static Request of(String method, String rawPath) {
            List<String> parts = List.of(rawPath.split("/"));
            int last = parts.size() - 1;
            Optional<String> thread = last >= 1 && parts.get(last - 1).equals("threads") ? Optional.of(decoded(parts.get(last))) : Optional.empty();
            return switch (method) {
                case "GET" -> last >= 2 && parts.get(last - 2).equals("files") ? new GetFile(ServedAt.fileAt(rawPath)) : thread.<Request>map(OpenThread::new)
                        .orElseGet(() -> last >= 0 && parts.get(last).equals("threads") ? new ListThreads()
                                : last >= 0 && parts.get(last).equals("desktop") ? new WatchDesktop() : new Unknown());
                case "PATCH" -> thread.<Request>map(RenameThread::new).orElseGet(Unknown::new);
                case "DELETE" -> thread.<Request>map(DeleteThread::new).orElseGet(Unknown::new);
                case "POST" -> last >= 2 && parts.get(last).equals("stop") && parts.get(last - 2).equals("threads")
                        ? new StopThread(decoded(parts.get(last - 1))) : new Run();
                default -> new Unknown();
            };
        }

        /// The part of `rawPath` before this server's own, which a reverse proxy put there.
        static String prefix(Request request, String rawPath) {
            return switch (request) {
                case ListThreads _ -> before(rawPath, "/threads");
                case OpenThread _, RenameThread _, DeleteThread _, StopThread _ -> before(rawPath, "/threads/");
                case GetFile _ -> before(rawPath, "/files/");
                case WatchDesktop _ -> before(rawPath, "/desktop");
                case Run _, Unknown _ -> rawPath;
            };
        }

        private static String before(String path, String own) { return path.substring(0, Math.max(0, path.lastIndexOf(own))); }

        private static String decoded(String part) {
            try {
                // In a path, unlike in a form, a plus sign is a plus sign.
                return URLDecoder.decode(part.replace("+", "%2B"), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException malformed) {
                return part;
            }
        }
    }

    private final boolean torIngress;

    Endpoint(Access access, RefusedTokens refusedTokens, LampConnection connection, Clients clients,
             boolean torIngress, Threads threads, Desktop desktop) {
        this.access = access;
        this.refusedTokens = refusedTokens;
        this.connection = connection;
        this.clients = clients;
        this.torIngress = torIngress;
        this.threads = threads;
        this.desktop = desktop;
    }

    private Access.Verdict judge(HttpExchange exchange, Headers headers, InetAddress from) {
        synchronized (refusedTokens) {
            var verdict = access.judge(exchange.getRequestMethod(), header(headers, "Host"), header(headers, "Origin"),
                    header(headers, "Authorization"), refusedTokens.holdBack(from));
            if (verdict instanceof Access.Verdict.Refuse refuse && refuse.answer() instanceof LampAguiClient.Answer.UnknownToken)
                refusedTokens.refused(from);
            return verdict;
        }
    }

    private Access.Verdict judge(HttpExchange exchange, Headers headers) {
        // Tor does not forward a trustworthy caller address. All requests arriving on its dedicated
        // listener count together. No HTTP header picks the bucket.
        InetAddress from = torIngress ? exchange.getLocalAddress().getAddress() : exchange.getRemoteAddress().getAddress();
        return judge(exchange, headers, from);
    }

    @Override
    public void handle(HttpExchange exchange) {
        try (exchange) {
            try {
                serve(exchange);
            } catch (IOException failed) {
                // Before the stream began, the client is told; after, it went away, or the session
                // did, and there is no one to tell.
                if (exchange.getResponseCode() == -1) respond(exchange, 503, "the lamp's session could not be reached: " + failed.getMessage(), Optional.empty());
            }
        } catch (IOException clientGone) {
            // There is no one to tell.
        } catch (InterruptedException closing) {
            Thread.currentThread().interrupt();
        }
    }

    private void serve(HttpExchange exchange) throws IOException, InterruptedException {
        Headers headers = exchange.getRequestHeaders();
        Optional<String> origin;
        String program = header(headers, "User-Agent").orElse("");
        switch (judge(exchange, headers)) {
            case Access.Verdict.HoldBack held -> {
                clients.heard(program, new LampAguiClient.Answer.TooManyUnknownTokens(), Instant.now());
                long seconds = Math.max(1, (held.retryAfter().toMillis() + 999) / 1000);
                exchange.getResponseHeaders().set("Retry-After", Long.toString(seconds));
                // Without this, a browser hides the header from a page of another origin.
                exchange.getResponseHeaders().set("Access-Control-Expose-Headers", "Retry-After");
                String ingress = torIngress ? "through Tor" : "from this address";
                respond(exchange, 429, "too many unknown tokens came " + ingress + " within a minute; try again in "
                        + seconds + (seconds == 1 ? " second" : " seconds"), held.origin());
                return;
            }
            case Access.Verdict.Refuse refuse -> {
                clients.heard(program, refuse.answer(), Instant.now());
                if (refuse.status() == 401) exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                respond(exchange, refuse.status(), refuse.why(), refuse.origin());
                return;
            }
            case Access.Verdict.Preflight preflight -> {
                Headers response = exchange.getResponseHeaders();
                allowOrigin(response, Optional.of(preflight.origin()));
                response.set("Access-Control-Allow-Methods", String.join(", ", Access.ALLOWED_METHODS));
                response.set("Access-Control-Allow-Headers", String.join(", ", Access.ALLOWED_HEADERS));
                response.set("Access-Control-Max-Age", "600");
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            case Access.Verdict.Serve serve -> {
                origin = serve.origin();
                clients.heard(program, new LampAguiClient.Answer.Served(serve.token().sha256().substring(0, 8),
                        serve.token() instanceof LampAguiToken.Login login ? login.username() : ""), Instant.now());
            }
        }
        Request request = Request.of(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath());
        if (request instanceof Request.Unknown) {
            exchange.getResponseHeaders().set("Allow", "GET, POST, PATCH, DELETE");
            respond(exchange, 405, "send a run with POST, list the threads with GET /threads, get a file with GET /files/<hash>/<name>, "
                    + "watch the desktop with GET /desktop?width=<w>&height=<h>, or change a thread with PATCH or DELETE /threads/<threadId>", origin);
            return;
        }
        Optional<RunInput> input = Optional.empty();
        if (request instanceof Request.Run) {
            input = input(exchange, origin);
            if (input.isEmpty()) return;
        }
        Optional<Lamp> lamp = connection.lamp();
        if (lamp.isEmpty()) {
            respond(exchange, 503, "the lamp's session is not running yet, or no longer", origin);
            return;
        }
        ServedAt here = ServedAt.of(header(headers, "Host"), header(headers, "X-Forwarded-Proto"),
                Request.prefix(request, exchange.getRequestURI().getRawPath()));
        switch (request) {
            case Request.ListThreads _ -> list(exchange, origin, lamp.get());
            case Request.OpenThread open -> open(exchange, origin, open.threadId(), lamp.get(), here);
            case Request.StopThread stop -> stop(exchange, origin, stop.threadId(), lamp.get());
            case Request.RenameThread rename -> rename(exchange, origin, rename.threadId(), lamp.get());
            case Request.DeleteThread delete -> delete(exchange, origin, delete.threadId(), lamp.get());
            case Request.GetFile get -> file(exchange, origin, get.file(), lamp.get());
            case Request.WatchDesktop _ -> watchDesktop(exchange, origin, lamp.get());
            case Request.Run _ -> run(exchange, origin, input.orElseThrow(), lamp.get(), here);
            case Request.Unknown _ -> throw new IllegalStateException("answered above");
        }
    }

    /// The run a request's body asks for; empty when it was refused.
    private static Optional<RunInput> input(HttpExchange exchange, Optional<String> origin) throws IOException {
        LimitedBody body = new LimitedBody(exchange.getRequestBody(), LARGEST_BODY);
        try {
            return Optional.of(RunInput.read(body));
        } catch (LimitedBody.TooLarge tooLarge) {
            body.throwAway(MOST_THROWN_AWAY);
            respond(exchange, 413, "the request body is larger than " + LARGEST_BODY / (1024 * 1024) + " MiB; send fewer or smaller files", origin);
            return Optional.empty();
        } catch (IllegalArgumentException unusable) {
            respond(exchange, 400, String.valueOf(unusable.getMessage()), origin);
            return Optional.empty();
        }
    }

    // ─── the threads ──────────────────────────────────────────────────────────────────────

    /// The conversation of a thread: the one with the thread's id as its key, or, for one that began
    /// elsewhere and has no key, as its own whole id.
    private static Optional<LampConversation> conversation(Lamp lamp, LampId.ConversationKey thread) {
        return lamp.conversationWithKey(thread).or(() -> lamp.conversation(new LampId.Conversation.Full(thread.value())));
    }

    /// The id of a conversation's thread. A thread has one run at a time under this id, also when a
    /// client named a conversation that has a key by its own id.
    private static LampId.ConversationKey threadOf(LampConversation conversation) {
        return conversation.key().orElseGet(() -> new LampId.ConversationKey(conversation.id().value()));
    }

    private void list(HttpExchange exchange, Optional<String> origin, Lamp lamp) throws IOException {
        ObjectNode json = AgUiEvent.JSON.createObjectNode();
        ArrayNode list = json.putArray("threads");
        Map<String, String> wanted = wantedTags(exchange.getRequestURI().getRawQuery());
        for (LampConversation conversation : lamp.conversations()) {
            Map<String, String> tags = conversation.tags().asMap();
            if (!tags.entrySet().containsAll(wanted.entrySet())) continue;
            LampId.ConversationKey thread = threadOf(conversation);
            ObjectNode listed = list.addObject().put("threadId", thread.value()).put("title", conversation.title())
                    .put("updatedAt", conversation.modified().toString()).put("running", threads.run(thread).isPresent());
            tags.forEach(listed.putObject("tags")::put);
        }
        ArrayNode can = json.putArray("can");
        ABILITIES.forEach(can::add);
        respond(exchange, 200, "application/json", json.toString(), origin);
    }

    /// The tags a list of threads is to have, from the parameters `tag.<key>=<value>` of `rawQuery`.
    /// Other parameters are passed over.
    private static Map<String, String> wantedTags(@Nullable String rawQuery) {
        Map<String, String> wanted = new HashMap<>();
        if (rawQuery == null) return wanted;
        for (String parameter : rawQuery.split("&")) {
            int is = parameter.indexOf('=');
            String name = URLDecoder.decode(is < 0 ? parameter : parameter.substring(0, is), StandardCharsets.UTF_8);
            if (name.startsWith(TAG_PARAMETER) && name.length() > TAG_PARAMETER.length())
                wanted.put(name.substring(TAG_PARAMETER.length()), is < 0 ? "" : URLDecoder.decode(parameter.substring(is + 1), StandardCharsets.UTF_8));
        }
        return wanted;
    }

    private static final String TAG_PARAMETER = "tag.";

    /// Renames a thread. The agent may work in it meanwhile.
    private static void rename(HttpExchange exchange, Optional<String> origin, String threadId, Lamp lamp) throws IOException {
        byte[] body = exchange.getRequestBody().readNBytes(LARGEST_RENAMING + 1);
        if (body.length > LARGEST_RENAMING) {
            respond(exchange, 413, "the request body is larger than " + LARGEST_RENAMING + " bytes", origin);
            return;
        }
        Optional<String> title = title(body);
        if (title.isEmpty()) {
            respond(exchange, 400, "the request body has to be a JSON object with the thread's new \"title\" as text", origin);
            return;
        }
        Optional<LampConversation> conversation = thread(threadId).flatMap(thread -> conversation(lamp, thread));
        if (conversation.isEmpty()) {
            noSuchThread(exchange, origin, threadId);
            return;
        }
        try {
            lamp.renameConversation(conversation.get().id(), title.get());
        } catch (IllegalArgumentException notAName) {
            respond(exchange, 400, String.valueOf(notAName.getMessage()), origin);
            return;
        } catch (IOException failed) {
            respond(exchange, 500, "the thread could not be renamed: " + failed.getMessage(), origin);
            return;
        }
        done(exchange, origin);
    }

    private static Optional<String> title(byte[] body) {
        try {
            return Optional.ofNullable(AgUiEvent.JSON.readTree(body)).map(json -> json.path("title")).filter(JsonNode::isTextual).map(JsonNode::asText);
        } catch (IOException notJson) {
            return Optional.empty();
        }
    }

    /// Deletes a thread, unless it has a run: over AG-UI, of a job, or from another program.
    private void delete(HttpExchange exchange, Optional<String> origin, String threadId, Lamp lamp) throws IOException, InterruptedException {
        Optional<LampId.ConversationKey> asked = thread(threadId);
        Optional<LampConversation> conversation = asked.flatMap(thread -> conversation(lamp, thread));
        if (conversation.isEmpty()) {
            // Its first message waits behind other runs, and the agent has no conversation for it yet.
            if (asked.flatMap(threads::run).isPresent()) busyToDelete(exchange, origin);
            else noSuchThread(exchange, origin, threadId);
            return;
        }
        LampId.Conversation.Full id = conversation.get().id();
        boolean deleted;
        try {
            deleted = !connection.isBusy(id) && threads.whileFree(threadOf(conversation.get()), () -> lamp.deleteConversation(id));
        } catch (IOException failed) {
            if (lamp.conversation(id).isEmpty()) noSuchThread(exchange, origin, threadId);
            else respond(exchange, 500, "the thread could not be deleted: " + failed.getMessage(), origin);
            return;
        }
        if (deleted) done(exchange, origin);
        else busyToDelete(exchange, origin);
    }

    private static void busyToDelete(HttpExchange exchange, Optional<String> origin) throws IOException {
        refuse(exchange, Refusal.BUSY, "the agent is still working in this thread; stop it, or delete the thread when it is done", origin);
    }

    private static void noSuchThread(HttpExchange exchange, Optional<String> origin, String threadId) throws IOException {
        respond(exchange, 404, "the agent has no conversation for the thread " + threadId, origin);
    }

    /// The request was carried out, and there is nothing to say.
    private static void done(HttpExchange exchange, Optional<String> origin) throws IOException {
        allowOrigin(exchange.getResponseHeaders(), origin);
        exchange.sendResponseHeaders(204, -1);
    }

    private void open(HttpExchange exchange, Optional<String> origin, String threadId, Lamp lamp, ServedAt here) throws IOException, InterruptedException {
        Optional<LampId.ConversationKey> asked = thread(threadId);
        // The run first: once it is over, the conversation has all of it.
        Optional<RunFeed> run = asked.flatMap(threads::run);
        if (run.isPresent() && follow(exchange, origin, run.get(), here)) return;
        Optional<LampConversation> conversation = asked.flatMap(thread -> conversation(lamp, thread));
        if (conversation.isEmpty()) {
            noSuchThread(exchange, origin, threadId);
            return;
        }
        Optional<RunFeed> underItsKey = threads.run(threadOf(conversation.get()));
        if (underItsKey.isPresent() && follow(exchange, origin, underItsKey.get(), here)) return;

        String runId = RunFeed.newRunId();
        OutputStream out = beginStream(exchange, origin);
        send(out, new AgUiEvent.RunStarted(threadId, runId), here);
        send(out, new AgUiEvent.MessagesSnapshot(conversation.get().transcript().messages().toList(), Optional.empty()), here);
        Optional<String> state = conversation.get().leaf().flatMap(conversation.get()::entry).flatMap(LampConversation.Entry::state);
        Optional<AgUiEvent> stateEvent = RunFeed.stateEvent(state);
        if (stateEvent.isPresent()) send(out, stateEvent.get(), here);
        send(out, new AgUiEvent.RunFinished(threadId, runId, List.of()), here);
    }

    /// Streams a run to a client that opened its thread.
    ///
    /// @return false when the run is over, and nothing was sent
    private static boolean follow(HttpExchange exchange, Optional<String> origin, RunFeed run, ServedAt here) throws IOException, InterruptedException {
        Optional<RunFeed.Follower> follower = run.open();
        if (follower.isEmpty()) return false;
        try {
            stream(exchange, origin, follower.get(), here);
        } finally {
            run.leave(follower.get());
        }
        return true;
    }

    private void stop(HttpExchange exchange, Optional<String> origin, String threadId, Lamp lamp) throws IOException, InterruptedException {
        Optional<LampId.ConversationKey> asked = thread(threadId);
        Optional<RunFeed> run = asked.flatMap(threads::run);
        if (run.isEmpty()) {
            Optional<LampConversation> conversation = asked.flatMap(thread -> conversation(lamp, thread));
            if (conversation.isEmpty()) {
                noSuchThread(exchange, origin, threadId);
                return;
            }
            run = threads.run(threadOf(conversation.get()));
        }
        if (run.isPresent()) run.get().stop();
        done(exchange, origin);
    }

    private static Optional<LampId.ConversationKey> thread(String id) {
        try {
            return Optional.of(new LampId.ConversationKey(id));
        } catch (IllegalArgumentException notAnId) {
            return Optional.empty();
        }
    }

    // ─── files ────────────────────────────────────────────────────────────────────────────

    /// Answers with a file of a conversation, or the part of it the client asks for. Which files those
    /// are, and that no other file is read in its place, is [Lamp#openFile]'s to see to.
    private static void file(HttpExchange exchange, Optional<String> origin, Optional<LampId.File> id, Lamp lamp) throws IOException {
        Optional<LampFileContent> opened = id.flatMap(lamp::openFile);
        if (opened.isEmpty()) {
            respond(exchange, 404, "no conversation has this file", origin);
            return;
        }
        LampFile file;
        CheckedContent content;
        try (LampFileContent first = opened.get()) {
            file = first.file();
            if (first.size() > LampAttachment.LARGEST) {
                respond(exchange, 404, "the agent has made this file larger than a conversation's file can be", origin);
                return;
            }
            content = CheckedContent.of(first.content());
        }
        Headers response = exchange.getResponseHeaders();
        FileAnswer.headers(file).forEach(response::set);
        response.set("Accept-Ranges", "bytes");
        response.set("ETag", content.etag());
        response.set("Access-Control-Expose-Headers", "Accept-Ranges, Content-Range, ETag");
        allowOrigin(response, origin);
        Headers request = exchange.getRequestHeaders();
        FileRequest asked = new FileRequest(header(request, "Range"), header(request, "If-Range"),
                Optional.ofNullable(request.get("If-None-Match")).map(several -> String.join(",", several)));
        switch (asked.answer(content.size(), content.etag())) {
            case FileRequest.Answer.Whole _ -> send(exchange, 200, content, 0, content.size(), file.id(), lamp);
            case FileRequest.Answer.Part(long from, long length) -> {
                response.set("Content-Range", "bytes " + from + "-" + (from + length - 1) + "/" + content.size());
                send(exchange, 206, content, from, length, file.id(), lamp);
            }
            case FileRequest.Answer.NotModified _ -> exchange.sendResponseHeaders(304, -1);
            case FileRequest.Answer.Unsatisfiable _ -> {
                response.set("Content-Range", "bytes */" + content.size());
                exchange.sendResponseHeaders(416, -1);
            }
        }
    }

    /// Sends a part of a file. When the file is gone or changed by now, the answer breaks off, as with a
    /// connection that is lost, and the client's next request gets what there is then.
    private static void send(HttpExchange exchange, int status, CheckedContent content, long from, long length, LampId.File id, Lamp lamp) throws IOException {
        // The JDK's server takes a length of 0 for one that is not known.
        exchange.sendResponseHeaders(status, length == 0 ? -1 : length);
        if (length == 0) return;
        try (LampFileContent again = lamp.openFile(id).orElseThrow(() -> new IOException("the file is gone"));
             OutputStream out = exchange.getResponseBody()) {
            content.write(again.content(), from, length, out);
        }
    }

    /// The file `id`, if one of the lamp's conversations has it.
    private static Optional<LampFile> kept(Lamp lamp, LampId.File id) {
        return lamp.openFile(id).map(opened -> {
            try (LampFileContent file = opened) {
                return file.file();
            } catch (IOException notClosed) {
                throw new UncheckedIOException(notClosed);
            }
        });
    }

    // ─── the desktop ──────────────────────────────────────────────────────────────────────

    /// The smallest and the largest size a client may ask the desktop to take.
    private static final int LEAST_SIDE = 200, MOST_WIDTH = 3840, MOST_HEIGHT = 2160;
    /// How long the desktop has to take the size asked, before the first picture goes out anyway.
    private static final Duration RESIZING = Duration.ofSeconds(2);
    /// The least time between two pictures, and the most: an unchanged desktop is sent again so
    /// often, so that the server learns when the client has gone, and frees the desktop.
    private static final Duration LEAST_BETWEEN = Duration.ofMillis(200), MOST_BETWEEN = Duration.ofSeconds(2);
    private static final String BOUNDARY = "oillamp-desktop";
    /// The longest name a client may give itself as `watcher`.
    private static final int LONGEST_WATCHER = 128;

    /// Streams the desktop to one client, as JPEG pictures in `multipart/x-mixed-replace`, at the
    /// size the request's `width` and `height` ask for, which the desktop is asked to take. When
    /// the client goes, the desktop is asked to take its own size again. While one client watches,
    /// another is refused, unless it comes under the same `watcher` ([Desktop]).
    private void watchDesktop(HttpExchange exchange, Optional<String> origin, Lamp lamp) throws IOException, InterruptedException {
        Map<String, String> query = parameters(exchange.getRequestURI().getRawQuery());
        Optional<Integer> width = number(query.get("width")), height = number(query.get("height"));
        if (width.isEmpty() || height.isEmpty()) {
            respond(exchange, 400, "say the size of the panel the desktop is shown in, as GET /desktop?width=<w>&height=<h> in pixels", origin);
            return;
        }
        int w = Math.clamp(width.get(), LEAST_SIDE, MOST_WIDTH), h = Math.clamp(height.get(), LEAST_SIDE, MOST_HEIGHT);
        Optional<String> watcher = Optional.ofNullable(query.get("watcher")).filter(name -> !name.isBlank() && name.length() <= LONGEST_WATCHER);
        DesktopView view;
        try {
            view = DesktopView.open(lamp.desktop());
        } catch (IllegalStateException notRunning) {
            respond(exchange, 503, "the lamp's session is not running", origin);
            return;
        }
        Optional<Desktop.Watch> watch = desktop.take(watcher, view::close);
        if (watch.isEmpty()) {
            view.close();
            refuse(exchange, Refusal.DESKTOP_TAKEN, "another app watches the desktop now; it can be watched once that app stops", origin);
            return;
        }
        try (view) {
            view.askForSize(w, h);
            view.awaitSize(w, h, RESIZING);
            Headers response = exchange.getResponseHeaders();
            response.set("Content-Type", "multipart/x-mixed-replace; boundary=" + BOUNDARY);
            response.set("Cache-Control", "no-cache");
            response.set("X-Accel-Buffering", "no");
            allowOrigin(response, origin);
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            long seen = -1;
            while (true) {
                seen = view.awaitChange(seen, MOST_BETWEEN);
                byte[] picture = view.jpeg(w, h);
                out.write(("--" + BOUNDARY + "\r\nContent-Type: image/jpeg\r\nContent-Length: " + picture.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(picture);
                out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                Thread.sleep(LEAST_BETWEEN);
            }
        } finally {
            // A stream of the same watcher that took over has asked for its own size already.
            if (desktop.leave(watch.get())) giveBackItsSize(lamp);
        }
    }

    /// Asks the desktop to take its own size again, through a connection of its own, as the one of
    /// the stream may be closed.
    private static void giveBackItsSize(Lamp lamp) {
        try (DesktopView view = DesktopView.open(lamp.desktop())) {
            LampEvent.SessionOpened own = lamp.session();
            view.askForSize(own.desktopWidth(), own.desktopHeight());
        } catch (IOException | IllegalStateException gone) {
            // The session ended, and with it the desktop.
        }
    }

    private static Optional<Integer> number(@Nullable String text) {
        try {
            return text == null ? Optional.empty() : Optional.of(Integer.parseInt(text));
        } catch (NumberFormatException notOne) {
            return Optional.empty();
        }
    }

    /// The parameters of `rawQuery`, decoded; of one given twice, the last.
    private static Map<String, String> parameters(@Nullable String rawQuery) {
        Map<String, String> all = new HashMap<>();
        if (rawQuery == null) return all;
        for (String parameter : rawQuery.split("&")) {
            int is = parameter.indexOf('=');
            all.put(URLDecoder.decode(is < 0 ? parameter : parameter.substring(0, is), StandardCharsets.UTF_8),
                    is < 0 ? "" : URLDecoder.decode(parameter.substring(is + 1), StandardCharsets.UTF_8));
        }
        return all;
    }

    // ─── runs ─────────────────────────────────────────────────────────────────────────────

    /// Runs what the request asks, and streams it.
    private void run(HttpExchange exchange, Optional<String> origin, RunInput input, Lamp lamp, ServedAt here) throws IOException, InterruptedException {
        // The run first: one that ends in between has left its messages in the conversation.
        Optional<RunFeed> running = threads.run(input.threadId());
        Optional<LampConversation> conversation = conversation(lamp, input.threadId());
        LampId.ConversationKey thread = conversation.map(Endpoint::threadOf).orElse(input.threadId());
        if (running.isEmpty()) running = threads.run(thread);

        Set<String> owed = running.map(RunFeed::owedByClient).orElse(Set.of());
        if (running.isPresent() && owed.isEmpty()) {
            if (input.options().refuseBusy()) {
                busy(exchange, origin);
                return;
            }
            try {
                LampConversation threadConversation = conversation.or(() -> conversation(lamp, input.threadId()))
                        .orElseThrow(() -> new IllegalArgumentException("the thread's conversation has not begun yet; send the message again in a moment"));
                LampPrompt steering = RunPlan.steerPrompt(input, threadConversation, id -> kept(lamp, id));
                RunFeed.Follower follower = running.get().steer(input.runId(), observer -> lamp.prompt(steering, observer),
                        tellPerson(input), input.options().watchesDesktop()).orElse(null);
                if (follower == null) {
                    busy(exchange, origin);
                    return;
                }
                stream(exchange, origin, input, running.get(), follower, here);
            } catch (IllegalArgumentException unusable) {
                respond(exchange, 400, String.valueOf(unusable.getMessage()), origin);
            } catch (LampFailedException refused) {
                respond(exchange, statusFor(refused), refused.problem().whatHappened(), origin);
            }
            return;
        }
        switch (RunPlan.of(input, conversation, owed, id -> kept(lamp, id))) {
            case RunPlan.Unusable unusable -> respond(exchange, 400, unusable.why(), origin);
            case RunPlan.Conflict conflict -> refuse(exchange, conflict.reason(), conflict.why(), origin);
            case RunPlan.Answer answer -> {
                RunFeed feed = running.orElseThrow();
                Optional<RunFeed.Next> next = answer.next().map(said -> new RunFeed.Next(new LampMessage.ToAgent(new LampId.Message(said.messageId()), said.text(),
                        RunPlan.filesOf(said.files())), observer -> {
                    LampConversation now = conversation(lamp, input.threadId())
                            .orElseThrow(() -> new IllegalStateException("the thread's conversation is gone"));
                    return lamp.prompt(RunPlan.prompt(said, input, lamp.conversationHead(now.id())
                            .orElseThrow(() -> new IllegalStateException("the thread's conversation is empty"))), observer);
                }));
                Optional<RunFeed.Follower> follower = feed.resume(input.runId(), answer.results(), next, tellPerson(input), input.options().watchesDesktop());
                if (follower.isEmpty()) busy(exchange, origin);
                else stream(exchange, origin, input, feed, follower.get(), here);
            }
            case RunPlan.Prompt plan -> begin(exchange, origin, input, plan, conversation, thread, lamp, here);
        }
    }

    /// Starts the thread's run with a new message, and streams it.
    private void begin(HttpExchange exchange, Optional<String> origin, RunInput input, RunPlan.Prompt plan, Optional<LampConversation> conversation,
                       LampId.ConversationKey thread, Lamp lamp, ServedAt here) throws IOException, InterruptedException {
        RunFeed feed;
        RunFeed.Follower follower;
        try {
            LampPrompt prompt = RunPlan.prompt(plan, input, message -> lamp.conversationHead(conversation.orElseThrow().id(), message));
            feed = new RunFeed(input.threadId().value(), input.runId(), RunPlan.before(plan, conversation),
                    plan.messageId().map(id -> new LampMessage.ToAgent(new LampId.Message(id), plan.text(), RunPlan.filesOf(plan.files()))),
                    stateAt(plan, input, conversation),
                    input.tools().stream().map(RunInput.Tool::name).collect(Collectors.toSet()), tellPerson(input),
                    input.options().watchesDesktop(), over -> threads.end(thread, over));
            if (!threads.begin(thread, feed)) {
                busy(exchange, origin);
                return;
            }
            follower = feed.start(observer -> lamp.prompt(prompt, observer));
        } catch (IllegalArgumentException unusable) {
            respond(exchange, 400, String.valueOf(unusable.getMessage()), origin);
            return;
        } catch (LampFailedException refused) {
            respond(exchange, statusFor(refused), refused.problem().whatHappened(), origin);
            return;
        }
        stream(exchange, origin, input, feed, follower, here);
    }

    private static Runnable tellPerson(RunInput input) { return () -> input.options().notice().ifPresent(Notice::send); }

    private static void busy(HttpExchange exchange, Optional<String> origin) throws IOException {
        refuse(exchange, Refusal.BUSY, "the agent is still working in this thread; send the message again when it is done", origin);
    }

    /// The thread's shared state as the run begins: the client's, or else what the conversation has
    /// where the message goes.
    private static Optional<String> stateAt(RunPlan.Prompt plan, RunInput input, Optional<LampConversation> conversation) {
        if (input.state().isPresent()) return input.state();
        return plan.where() instanceof RunPlan.Where.After after
                ? conversation.orElseThrow().entry(after.message()).flatMap(LampConversation.Entry::state) : Optional.empty();
    }

    /// Streams a run to the client that sent it, which stops it by going away, unless it asked for
    /// the run to go on.
    private static void stream(HttpExchange exchange, Optional<String> origin, RunInput input, RunFeed feed, RunFeed.Follower follower, ServedAt here)
            throws IOException, InterruptedException {
        try {
            stream(exchange, origin, follower, here);
        } catch (IOException clientGone) {
            if (!input.options().keepRunning()) feed.stop();
            throw clientGone;
        } finally {
            feed.leave(follower);
        }
    }

    /// Sends a follower its events, to the last one of its AG-UI run.
    private static void stream(HttpExchange exchange, Optional<String> origin, RunFeed.Follower follower, ServedAt here) throws IOException, InterruptedException {
        OutputStream out = beginStream(exchange, origin);
        while (true) {
            Optional<AgUiEvent> event = follower.next(QUIET);
            if (event.isEmpty()) {
                out.write(": the agent is working\n\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
                continue;
            }
            send(out, event.get(), here);
            if (event.get().endsTheRun()) return;
        }
    }

    private static OutputStream beginStream(HttpExchange exchange, Optional<String> origin) throws IOException {
        Headers response = exchange.getResponseHeaders();
        response.set("Content-Type", "text/event-stream");
        response.set("Cache-Control", "no-cache");
        // nginx would otherwise hold the events back, and send them in batches.
        response.set("X-Accel-Buffering", "no");
        allowOrigin(response, origin);
        exchange.sendResponseHeaders(200, 0);
        return exchange.getResponseBody();
    }

    private static void send(OutputStream out, AgUiEvent event, ServedAt here) throws IOException {
        out.write(("data: " + event.json(here) + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /// The HTTP status for a run the lamp refused: the session is not there, the run disagrees
    /// with the conversation, or the run is one the agent cannot take.
    private static int statusFor(LampFailedException refused) {
        String code = refused.problem().code().value();
        if (code.startsWith("OIL-SESSION-")) return 503;
        if (code.startsWith("OIL-CONVERSATION-")) return 409;
        return 400;
    }

    private static void refuse(HttpExchange exchange, Refusal reason, String why, Optional<String> origin) throws IOException {
        exchange.getResponseHeaders().set(Refusal.HEADER, reason.code());
        // Without this, a browser hides the header from a page of another origin.
        exchange.getResponseHeaders().set("Access-Control-Expose-Headers", Refusal.HEADER);
        respond(exchange, 409, why, origin);
    }

    private static void respond(HttpExchange exchange, int status, String why, Optional<String> origin) throws IOException {
        respond(exchange, status, "text/plain; charset=utf-8", why + "\n", origin);
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body, Optional<String> origin) throws IOException {
        byte[] text = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        allowOrigin(exchange.getResponseHeaders(), origin);
        exchange.sendResponseHeaders(status, text.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(text);
        }
    }

    private static void allowOrigin(Headers response, Optional<String> origin) {
        origin.ifPresent(allowed -> {
            response.set("Access-Control-Allow-Origin", allowed);
            response.set("Vary", "Origin");
        });
    }

    private static Optional<String> header(Headers headers, String name) {
        return Optional.ofNullable(headers.getFirst(name));
    }
}
