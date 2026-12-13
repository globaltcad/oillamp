# The AG-UI server

Agreed design (2026-12-06), built: the `[agui]` section, the server in `src/agui`, and the session
starting and stopping it. `Serving_The_Agent_Over_AG_UI_Spec` describes what it does; "As built"
below says what the design left open. Since 2026-12-13 also: several devices in one conversation
(`Continuing_A_Thread_On_Another_Device_Spec`), and any AG-UI client
(`Working_With_Any_AG_UI_Client_Spec`).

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

- **Classes.** `AgUiServer` (public: `start`, `close`) binds the JDK HTTP server; `Endpoint` serves
  the requests. The session's summary names the server's address (`agui` line). The decisions are
  pure: `Access` (host, origin, token), `RunInput` (the request), `RunPlan` (what the request asks:
  answer the waiting calls, a message and where it goes, or a refusal), `Translation` (a value: what
  is open of a lamp run, and the step from a `LampEvent` to AG-UI events). `Threads` has the run of
  each thread that has one. `RunFeed` is that run: it takes in the lamp's events whether or not a
  client is connected, and sends them to each of its followers, the client that sent the run and
  those that opened the thread. Its phase is sealed: `Working`, `AwaitingClient` or `Over`.
  `RunMessages` has the run's finished messages and the events of the unfinished one, for clients
  that open the thread. `LampConnection` joins the session when the first request needs it.
- **In one process.** The session starts the server by name (`AgUiServerStartUtil`), with a
  `LampClient` whose launcher, `InProcessLauncher`, runs each engine command (`follow`,
  `prompt`, …) on a thread of the session's own process, against its `Machine`, behind pipes.
  Such a command prints nothing: the session's own standard output stays its own.
- **Refusals before the stream** are HTTP errors with a line of text: `401` (no accepted token, with
  `WWW-Authenticate: Bearer`), `403` (origin), `421` (host), `400` (the input), `409` (a history the
  conversation does not have, a thread the agent works in already, the agent waiting for a tool's result,
  or a conflict the lamp reports), `503` (the session is not running).
- **The reason for a `409`** is in the header `Oillamp-Refusal`, for programs: `busy`, `outdated`,
  `waiting-for-tool`, `already-answered` or `different-history` (`Refusal`). The text is for people.
- **The client's history** is mapped to the conversation by message id; a client's `tool` message
  for a call of its own tools is found by its `toolCallId`, since the conversation keeps the result
  under an id of its own. The agent's messages in the history must be on the conversation's line to
  the last one both have; "Any AG-UI client" below says what happens to the person's.
- **Client tools** wait up to 10 minutes (`RunPlan.ANSWER_WITHIN`). The AG-UI run ends with
  `RUN_FINISHED` and `outcome.pendingToolCallIds`; the next run's `tool` messages answer the calls,
  and its stream continues the same lamp run without a `TOOL_CALL_RESULT` for them. pi carries out
  the calls of one message one after the other, so the server keeps the client's results
  (`Translation.resultsInHand`) and gives each to the agent when it waits for that call. Results
  that come after the agent stopped waiting: when its run has ended, they reach it as a new message
  that says so; while it still works, they are refused with `409`, and the client opens the thread to
  see what it does.
- **The end of a run.** A thread is free before any client is sent the run's last event, so that a
  client's next message is always taken. When the server stops following the session, each run
  ends as `INTERRUPTED` (`RUN_ERROR`).
- **Reasoning** is a message of its own in AG-UI, with the id `<message id>-reasoning`.
- **State.** A run's `state` is given to the agent (`withState`), except an empty object, which
  clients send when they do not use the state. A change the agent makes comes back whole as
  `STATE_SNAPSHOT`.
- **Stop.** A client that closes the connection of the run it sent cancels the lamp run, unless the
  run has `keepRunning`; a comment line every 10 seconds of quiet keeps proxies from closing the
  stream and finds a client that has gone. So a stop by closing the connection can take until the
  agent's next event, or 10 seconds, to be noticed, and a message sent meanwhile is refused with
  `409`. `POST …/threads/<threadId>/stop` stops the run at once.

Known limits:

- After pi retries a request mid-answer, the text streamed before the retry is not taken back (no
  `MESSAGES_SNAPSHOT`).
- A run whose history ends with tool results for a thread the agent waits for nothing in, and
  whose conversation has no result for those calls (such as after the session stopped mid-wait),
  is refused with `409`.

## Several devices in one conversation

Built (2026-12-13). `Continuing_A_Thread_On_Another_Device_Spec` describes it.

A person talks to one agent from a laptop and a phone. AG-UI 1.0 has no request that lists threads,
none that fetches a thread's messages, and no way to resume a broken stream; it leaves them to the
application. So the server gets three requests of its own, which answer with AG-UI's events wherever
they carry a conversation. The access checks (`Access`) are the same as for a run, and a reverse
proxy may put its prefix before each path.

| Request | Answer |
|---|---|
| `GET …/threads` | `{"threads": [{"threadId", "title", "updatedAt", "running"}]}`, the thread written to last first |
| `GET …/threads/<threadId>` | the thread's messages and state, and the run the agent works on, as Server-Sent Events |
| `POST …/threads/<threadId>/stop` | `204`; stops the thread's run, if there is one |

A `POST` to any other path is a run, as before. A `threadId` the agent has no conversation for is
answered with `404`.

**Thread ids.** A conversation's `threadId` is its key when it has one, and otherwise its whole
conversation id, so that conversations begun in another application, or by a job, can be opened and
continued too. A run's `threadId` is looked up the same way: as a key first, then as a whole
conversation id, never as the beginning of one. In a path, a client writes it percent-encoded, as one
segment.

**Opening a thread.** The stream is one run:

1. `RUN_STARTED`, with the `runId` of the run the agent works on, or a new one the server makes up
   when the agent does nothing in this thread;
2. `MESSAGES_SNAPSHOT` with every finished message of the conversation's line, also those of the
   current run, and `STATE_SNAPSHOT` with the state as it is now, when the thread has one;
3. the events of the messages that are not finished, each from its beginning, and then every new
   event as it happens;
4. the current run's own last event, or `RUN_FINISHED` right after the snapshots when there is none.

A message of the agent's is finished when it has ended and each tool it calls has its result. AG-UI
has history restated as a snapshot, and only new material streamed, so a message is in one or the
other, never in both. A client that lost its connection in the middle of a message drops its partial
text, because the snapshot does not have that message, and receives it again whole. Reasoning needs
more: AG-UI clients keep reasoning messages a snapshot does not mention, and would append the whole
text to their partial copy. So when reasoning is still open, the snapshot ends with that reasoning
message, with an empty text, which replaces the partial copy. A client also takes the reasoning
messages of a snapshot to be all there are, so every snapshot has the reasoning of the finished
messages. Changes of the state before the
snapshot are not sent again; they would take the state back for a moment.

While the agent waits for a client to carry out a tool, the message that calls it is not finished.
Opening the thread then streams that call, and ends with `RUN_FINISHED` and the call in
`pendingToolCallIds`, so that this device can answer it too. The list says `running` for such a
thread, and stopping it works. The first answer counts: a second client's answer to the same call is
refused with `409`.

Any number of clients can have a thread open; closing one of these streams never stops the run.

**Two choices a run can make.** Both are in the run's `forwardedProps`, under `oillamp`, and both are
`false` unless the client sets them, so that other AG-UI clients see no difference:

- `keepRunning`: the run goes on when the connection that started it closes. AG-UI clients stop a run
  by closing the connection, so without it a closed connection cancels the run, as before. A client
  that sets it stops the run with `POST …/threads/<threadId>/stop`: the official clients' own stop,
  such as `abortRun()`, only closes the connection.
- `refuseOutdated`: the run is refused with `409` when its history does not reach the conversation's
  last message. A history that ends earlier otherwise means that the person went back, and starts a
  second line there. A device that has not seen another device's messages sends the same history, so
  only the client can tell the two apart: it sets this for a new message at the end of the chat, and
  leaves it out when the person edits an earlier one.

**One run at a time.** While the agent works in a thread, another run in it is refused with `409`,
also when no client is connected to the first.

Limits of this design:

- A stream ends with its run. A client that has a thread open learns of a run another device starts
  later only by opening the thread again, or from the list.
- Runs that did not start over AG-UI, such as a job's, are in the messages once they have ended, but
  are not streamed while they go on.
- The events of a run's unfinished messages are kept in memory, for clients that open the thread.
- A client that sets neither option behaves as AG-UI says. When it started the run, closing it stops
  the run for every device. When it has not seen another device's messages, its next message starts a
  second line. Nothing is lost, but a thread opens on the line written to last.
- A client sends the thread's whole state with each run, and the agent takes it. So a device with an
  old state overwrites another device's change.

AG-UI 1.0 has no standard for any of these requests. CopilotKit's own runtime opens a thread with
`POST …/agent/<agent>/connect` and stops it with `POST …/agent/<agent>/stop/<threadId>`, but only
together with other requests of that runtime, so serving those two alone would let no more clients in.

## Any AG-UI client

Built (2026-12-13). `Working_With_Any_AG_UI_Client_Spec` describes it. A review of
the server against AG-UI 1.0 and its TypeScript, Kotlin and Dart clients found where it is stricter
than the protocol, or departs from it.

- **Version.** `RUN_STARTED` has `protocolVersion: "1.0"`. The client's own version is not checked,
  except that a run may be refused for another major version.
- **What the agent cannot use.** A message part that is not text, and a message with an unknown role,
  do not fail the run. The agent is told in the message's place in the text that a part was left out,
  so that a message with only an image still says something. A tool or context entry without a
  description is accepted.
- **History.** The server looks for the last message of the history that the conversation has, and
  puts the run after it. User messages after that one, which the conversation does not have, such as
  one refused with `409` while the agent worked, reach the agent together with the new message.
  Unknown user messages before it are ignored. A message of the agent's that the conversation does
  not have is still refused with `409`, because the client changed what the agent said.
- **The same message again.** A client whose connection dropped may send its newest message again
  under the same id, in a new run. The agent answers it again, on a new line. A conversation keeps
  each id once, so the message has a new id there.
- **Tool results before a message.** The results of a client's tools may be followed by a user
  message. The waiting agent receives the results, and then the message, and one stream carries both.
- **A run the server stops at its time limit** ends as `cancelled`, not as `RUN_ERROR`: AG-UI counts
  a limit the server enforces as a run that was stopped.

Without a scenario:

- When the time to answer a client's tool runs out (`RunPlan.ANSWER_WITHIN`), the agent is told so,
  but no `TOOL_CALL_RESULT` goes to clients: AG-UI leaves the result of such a call to the client.
  Ten minutes is not a setting, so a scenario cannot wait for it.
- When one message calls a client's tool and a tool of the agent's own, `pendingToolCallIds` lists
  every call without a result. The stand-in pi cannot call both in one message.

Tried on 2026-12-13 with the real pi in a sandbox, a stand-in for the model service, and the official
TypeScript client (`@ag-ui/client` 1.0.5): stopping an answer half-way and writing again, losing the
connection in the middle of an answer and opening the thread, answering a client's tool from another
device together with a message, and stopping from another device. pi keeps the part of an answer it
had written when it was stopped, so the client's next history agrees with the conversation.

## Left out for now

HTTPS inside oillamp, rate limiting, showing the server in Genies.

## Order of work

1. `[agui]` in the TOML: loading, template text, problems.
2. The session starts and stops the server by class name; the dependency-boundary spec.
3. The protocol, part by part, each with self-contained scenarios that drive the server over real
   HTTP with tokens, as a client would.
