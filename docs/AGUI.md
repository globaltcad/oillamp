# The AG-UI server

Agreed design (2026-12-06), built: the `[agui]` section, the server in `src/agui`, and the session
starting and stopping it. `Serving_The_Agent_Over_AG_UI_Spec` describes what it does; "As built"
below says what the design left open.

A lamp can serve its agent over [AG-UI](https://docs.ag-ui.com), so that a chat client anywhere,
a web page, a phone app, a script, can talk to the agent. The server is part of the lamp's session:
when `[agui]` in `oillamp.toml` turns it on, the session starts it and stops it with the lamp.
There is no CLI command for it; the TOML, and the commands that edit the TOML, are its only
interface.

One lamp has one agent, so it has at most one AG-UI server. That agent has many conversations: an
AG-UI thread is one of them.

## Configuration

```toml
[agui]
serve = "off"          # "off": no server, as if the feature did not exist (the default)
                       # "local": only programs on this computer can reach it (127.0.0.1)
                       # "open": reachable from other machines too, such as a reverse proxy
                       #         that serves it over HTTPS under your own domain
port = 7700            # required unless serve = "off"; no default, so two lamps never collide
tokens_as_sha256 = [   # required unless serve = "off": the SHA-256 of each token, as hex
  "…",                 # make one:  token=$(openssl rand -hex 32)
]                      #            printf %s "$token" | sha256sum
allowed_web_origins = []  # web pages from these origins may use the server, such as
                          # "https://chat.example.com"; apps and scripts do not need this
hosts = []             # serve = "open": the host names the server answers to besides
                       # localhost, such as "agent.example.com"
```

- `serve` follows the staged settings elsewhere in the TOML (`[web] publish`). `"off"` means off.
  With `"off"` the other keys are not checked, but kept: `show-effective` reports the valid ones,
  so that an application's settings page (`LampDirectory.agui()` and `agui(Lamp.Agui)`) can turn
  the server off and on again without a new token.
- Every request carries `Authorization: Bearer <token>`. The server hashes it with SHA-256 and
  compares the hash with each of `tokens_as_sha256`, in constant time. Only hashes are kept, so a
  shared `oillamp.toml` gives nobody access. A slow password hash is not needed: a token is 32
  random bytes. oillamp cannot tell a weak token from its hash; the TOML comment says so.
- A token is required in `"local"` too: web pages in a browser run on the same computer.
- `allowed_web_origins`: a request with an `Origin` header (sent by browsers, not by apps or
  scripts) is refused unless the origin is listed, even with a valid token. The server answers
  CORS preflight requests (`OPTIONS`) for listed origins only.
- `Host` check, against DNS rebinding: `"local"` answers `localhost`, `127.0.0.1` and `[::1]`
  only; `"open"` also the names in `hosts`.
- HTTPS is the reverse proxy's job (Caddy, nginx, a Cloudflare tunnel); oillamp speaks plain HTTP.
  The TOML comment says that `"open"` without HTTPS in front exposes the tokens.
- A missing port or token, a malformed hash, or a taken port stops the session from starting with
  an `OIL-…` problem that says how to fix it. Changes take effect at the next session start.

## Structure

- Its own source set, `src/agui`, one package, `dev.agui`, beside `src/main` and `src/gui`.
- It depends on the public `dev.lamp` API only, never on `dev.oillamp`. A spec pins this, for
  `dev.agui` and for Genies' `dev.gui` alike.
- One public class, which the session process loads by name (never imports) and starts with JDK
  types only, such as `start(Path lamp, …config…) -> AutoCloseable`; closing it stops the server.
  Everything else is package-private.
- HTTP with the JDK's `com.sun.net.httpserver`, SSE for the event stream, Jackson for JSON. No new
  dependency.
- Data-oriented: records and sealed types for the protocol and for each thread's state (the
  simple-state skill: no ambiguous combinations of fields), pure functions from input to events.

## Protocol mapping

- `POST` a `RunAgentInput`, on any path, so that a reverse proxy may pass its own prefix on → an
  SSE stream of AG-UI events.
- `threadId` → the conversation with that key (`LampId.ConversationKey`, `withConversationKey`,
  `Lamp.conversationWithKey`).
- The client sends the whole history each time. The server compares it with the conversation, by
  message id: an unknown thread → `Placement.Importing`; the known messages plus one new → 
  `ContinueFrom`; a history that differs partway → `ForkFrom` / `InsteadOf`.
- `RUN_STARTED` is sent straight away when the lamp accepts the run; the stream stays quiet while
  the run waits for its turn behind other runs (a Genies chat, a job).
- Run events: text and reasoning streaming, tool calls and results, `STATE_SNAPSHOT` from
  `StateChanged`, `state` in the input → `withState`; `RUN_FINISHED` / `RUN_ERROR`.
- Client tools (frontend tools): AG-UI ends a run when the agent calls one, and the client sends
  the result in a new run; the lamp run instead waits. Bridge: the server ends the AG-UI run while
  the lamp run keeps waiting; a new run whose messages carry the result for the waiting call
  answers it (`LampRunHandle.answerToolCall`) and streams the rest of the same lamp run. Edge
  cases, each with a scenario: the client never returns (the deadline, `answerWithin`, tells the
  agent there was no answer); it returns after the deadline or after the lamp restarted (treated as
  a new message); another client wrote into the conversation meanwhile (the history comparison).

## As built

- **Classes.** `AgUiServer` (public: `start`, `close`) binds the JDK HTTP server; `RunEndpoint`
  serves `POST` on any path. The session's summary names the server's address (`agui` line). The decisions are pure: `Access` (host, origin, token), `RunInput` (the
  request), `RunPlan` (what the request asks: answer the waiting calls, a message and where it
  goes, or a refusal), `Translation` (a value: what is open of a lamp run, and the step from a
  `LampEvent` to AG-UI events). `Threads` keeps one sealed state per thread (`Streaming`,
  `AwaitingClient(feed)`); `RunFeed` queues one lamp run's events for whichever AG-UI run streams
  them; `LampConnection` joins the session when the first request needs it.
- **In one process.** The session starts the server by name (`AgUiServerStartUtil`), with a
  `LampDirectory` whose launcher, `InProcessLauncher`, runs each engine command (`follow`,
  `prompt`, …) on a thread of the session's own process, against its `Machine`, behind pipes.
  Such a command prints nothing: the session's own standard output stays its own.
- **Refusals before the stream** are HTTP errors with a line of text: `401` (no accepted token, with
  `WWW-Authenticate: Bearer`), `403` (origin), `421` (host), `400` (the input), `409` (a history the
  conversation does not have, a thread that streams already, the agent waiting for a tool's result,
  or a conflict the lamp reports), `503` (the session is not running).
- **The client's history** is mapped to the conversation by message id; a client's `tool` message
  for a call of its own tools is found by its `toolCallId`, since the conversation keeps the result
  under an id of its own. Every message of the history must be on the conversation's line to the
  last one. Only the newest message new: a user message, or tool results.
- **Client tools** wait up to 10 minutes (`RunPlan.ANSWER_WITHIN`). The AG-UI run ends with
  `RUN_FINISHED` and `outcome.pendingToolCallIds`; the next run's `tool` messages answer the calls,
  and its stream continues the same lamp run without a `TOOL_CALL_RESULT` for them. pi carries out
  the calls of one message one after the other, so the server keeps the client's results
  (`Translation.resultsInHand`) and gives each to the agent when it waits for that call. Results
  that come after the agent stopped waiting: when its run has ended, they reach it as a new message
  that says so; when it went on, the client's run streams what it did since, starting with its own
  failed result for the call.
- **Hand-over between AG-UI runs.** A thread records that the agent waits for the client before the
  lamp run's feed is left alone, so that a run ending in between is forgotten all the same. When the
  server stops following the session, each open run's feed ends it as `INTERRUPTED` (`RUN_ERROR`).
- **Reasoning** is a message of its own in AG-UI, with the id `<message id>-reasoning`.
- **State.** A run's `state` is given to the agent (`withState`), except an empty object, which
  clients send when they do not use the state. A change the agent makes comes back whole as
  `STATE_SNAPSHOT`.
- **Stop.** A client that closes its connection cancels the lamp run; a comment line every
  10 seconds of quiet keeps proxies from closing the stream and finds a client that has gone.

Known limits:

- Regenerating an answer by sending the same user message (same id) again is refused with `409`:
  a conversation keeps each message id once, on all its branches. A client sends the message with a
  new id instead.
- After pi retries a request mid-answer, the text streamed before the retry is not taken back (no
  `MESSAGES_SNAPSHOT`).
- A run whose history ends with tool results for a thread the agent waits for nothing in, and
  whose conversation has no result for those calls (such as after the session stopped mid-wait),
  is refused with `409`.

## Left out for now

HTTPS inside oillamp, rate limiting, showing the server in Genies.

## Order of work

1. `[agui]` in the TOML: loading, template text, problems.
2. The session starts and stops the server by class name; the dependency-boundary spec.
3. The protocol, part by part, each with self-contained scenarios that drive the server over real
   HTTP with tokens, as a client would.
