package dev.agui;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import dev.lamp.Lamp;
import dev.lamp.LampConversation;
import dev.lamp.LampFailedException;
import dev.lamp.LampPrompt;
import dev.lamp.LampRunHandle;

/// The server's one endpoint: `POST` with a `RunAgentInput`, answered with the run's events as
/// Server-Sent Events, as AG-UI's HTTP binding has it. Any path will do, so that a reverse proxy
/// can serve it under a path of its own, such as `/agent/`, and pass that path on.
///
/// A request that cannot start a run is answered with an HTTP error and a line of text that says
/// why, before any event. Once the run is accepted, the answer is `200` and the events: first
/// `RUN_STARTED`, at once, even when the run waits behind others; then what the agent does; last
/// `RUN_FINISHED` or `RUN_ERROR`. While nothing happens, a comment line every few seconds keeps
/// proxies from closing the connection, and tells the server when the client has gone. A client
/// that goes away, as a chat's stop button does, stops the run.
final class RunEndpoint implements HttpHandler {

    /// The largest request body taken: a long chat's whole history fits many times.
    private static final int LARGEST_BODY = 32 * 1024 * 1024;
    /// How long the stream may be quiet before the server writes a comment line.
    private static final Duration QUIET = Duration.ofSeconds(10);

    private final Access access;
    private final LampConnection connection;
    private final Threads threads = new Threads();

    RunEndpoint(Access access, LampConnection connection) {
        this.access = access;
        this.connection = connection;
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
        switch (access.judge(exchange.getRequestMethod(), header(headers, "Host"), header(headers, "Origin"), header(headers, "Authorization"))) {
            case Access.Verdict.Refuse refuse -> {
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
            case Access.Verdict.Serve serve -> origin = serve.origin();
        }
        if (!exchange.getRequestMethod().equals("POST")) {
            exchange.getResponseHeaders().set("Allow", "POST");
            respond(exchange, 405, "send a run with POST", origin);
            return;
        }
        byte[] body = exchange.getRequestBody().readNBytes(LARGEST_BODY + 1);
        if (body.length > LARGEST_BODY) {
            respond(exchange, 413, "the request body is larger than " + LARGEST_BODY + " bytes", origin);
            return;
        }
        RunInput input;
        try {
            input = RunInput.read(new String(body, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException unusable) {
            respond(exchange, 400, String.valueOf(unusable.getMessage()), origin);
            return;
        }
        Optional<Lamp> lamp = connection.lamp();
        if (lamp.isEmpty()) {
            respond(exchange, 503, "the lamp's session is not running yet, or no longer", origin);
            return;
        }
        switch (threads.claim(input.threadId())) {
            case Threads.Claim.Busy _ -> respond(exchange, 409, "another request streams a run of this thread now", origin);
            case Threads.Claim.Claimed claimed -> {
                Optional<RunFeed> awaiting = claimed.awaiting();
                try {
                    awaiting = run(exchange, origin, input, lamp.get(), awaiting);
                } finally {
                    // The thread says that the agent waits before the feed is left alone, so that
                    // a run ending in between is forgotten all the same.
                    threads.release(input.threadId(), awaiting);
                    awaiting.ifPresent(RunFeed::detach);
                }
            }
        }
    }

    /// Runs what the request asks, and streams it.
    ///
    /// @param awaiting the lamp run in which the agent waits for this client, if any
    /// @return the lamp run in which the agent waits for this client now, if any
    private Optional<RunFeed> run(HttpExchange exchange, Optional<String> origin, RunInput input, Lamp lamp, Optional<RunFeed> awaiting)
            throws IOException, InterruptedException {
        Optional<LampConversation> conversation = lamp.conversationWithKey(input.threadId());
        RunPlan plan = RunPlan.of(input, conversation, awaiting.map(RunFeed::owedByClient).orElse(Set.of()));
        switch (plan) {
            case RunPlan.Refuse refuse -> {
                respond(exchange, refuse.status(), refuse.why(), origin);
                return awaiting;
            }
            case RunPlan.Answer answer -> {
                RunFeed feed = awaiting.orElseThrow();
                // A run that ended meanwhile no longer takes the results: they reach the agent as
                // a new message.
                if (feed.ended()) return run(exchange, origin, input, lamp, Optional.empty());
                Optional<RunInput.Message.ToolResult> now = feed.given(answer.results());
                if (now.isPresent()) {
                    try {
                        feed.answer(now.get());
                    } catch (LampFailedException noLongerWaiting) {
                        if (feed.ended()) return run(exchange, origin, input, lamp, Optional.empty());
                        // The agent stopped waiting and went on: this run shows the client what it
                        // did since, its result for the call first.
                    }
                }
                return stream(exchange, origin, input, feed);
            }
            case RunPlan.Prompt prompt -> {
                LampPrompt toAgent;
                try {
                    toAgent = RunPlan.prompt(prompt, input, message -> lamp.conversationHead(conversation.orElseThrow().id(), message));
                } catch (IllegalArgumentException unusable) {
                    respond(exchange, 400, String.valueOf(unusable.getMessage()), origin);
                    return Optional.empty();
                }
                RunFeed.Inbox inbox = new RunFeed.Inbox();
                LampRunHandle handle;
                try {
                    handle = lamp.prompt(toAgent, inbox::offer);
                } catch (LampFailedException refused) {
                    respond(exchange, statusFor(refused), refused.problem().whatHappened(), origin);
                    return Optional.empty();
                }
                RunFeed[] feed = new RunFeed[1];
                feed[0] = inbox.feed(handle, input.tools().stream().map(RunInput.Tool::name).collect(Collectors.toSet()),
                        () -> threads.forget(input.threadId(), feed[0]));
                return stream(exchange, origin, input, feed[0]);
            }
        }
    }

    /// Streams the lamp run's events as this AG-UI run, until it ends or the agent waits for the
    /// client.
    ///
    /// @return the feed, when the agent waits for the client
    private Optional<RunFeed> stream(HttpExchange exchange, Optional<String> origin, RunInput input, RunFeed feed)
            throws InterruptedException {
        String threadId = input.threadId().value();
        try {
            Headers response = exchange.getResponseHeaders();
            response.set("Content-Type", "text/event-stream");
            response.set("Cache-Control", "no-cache");
            // nginx would otherwise hold the events back, and send them in batches.
            response.set("X-Accel-Buffering", "no");
            allowOrigin(response, origin);
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            send(out, new AgUiEvent.RunStarted(threadId, input.runId()));
            feed.attach();
            while (true) {
                Optional<Translation.Step> step = feed.next(QUIET, threadId, input.runId());
                if (step.isEmpty()) {
                    out.write(": the agent is working\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    continue;
                }
                for (AgUiEvent event : step.get().events()) send(out, event);
                switch (step.get().then()) {
                    case Translation.Then.GoOn _ -> { }
                    case Translation.Then.Answer answer -> {
                        try {
                            feed.answer(answer.result());
                        } catch (LampFailedException noLongerWaiting) {
                            // The agent stopped waiting already; its own result for the call follows.
                        }
                    }
                    case Translation.Then.AwaitingClient _ -> { return Optional.of(feed); }
                    case Translation.Then.RunOver _ -> { return Optional.empty(); }
                }
            }
        } catch (IOException clientGone) {
            feed.cancel();
            return Optional.empty();
        }
    }

    private static void send(OutputStream out, AgUiEvent event) throws IOException {
        out.write(("data: " + event.json() + "\n\n").getBytes(StandardCharsets.UTF_8));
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

    private static void respond(HttpExchange exchange, int status, String why, Optional<String> origin) throws IOException {
        byte[] text = (why + "\n").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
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
