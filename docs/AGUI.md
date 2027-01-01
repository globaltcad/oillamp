# The AG-UI server

Agreed design (2026-12-06), built: the `[agui]` section, the server in `src/agui`, and the session
starting and stopping it. `Serving_The_Agent_Over_AG_UI_Spec` describes what it does; "As built"
below says what the design left open. Since 2026-12-13 also: several devices in one conversation
(`Continuing_A_Thread_On_Another_Device_Spec`), and any AG-UI client
(`Working_With_Any_AG_UI_Client_Spec`). Since 2026-12-14: renaming and deleting threads
(`Renaming_And_Deleting_Threads_Spec`), and exchanging files (`Exchanging_Files_Over_AG_UI_Spec`).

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
                       # "anywhere": own devices reach it by identity (Iroh, Tor fallback)
                       #         (the server still listens on 127.0.0.1 only)
                       # "open": reachable from other machines too, such as a reverse proxy
                       #         that serves it over HTTPS under your own domain
port = 7700            # required unless serve = "off"; no default, so two lamps never collide
tokens_as_sha256 = [   # the SHA-256 of each token, as hex
  "…",                 # make one:  token=$(openssl rand -hex 32)
]                      #            printf %s "$token" | sha256sum
logins_as_sha256 = { alice = "…" }   # username = the SHA-256 of the token a client makes
                       # from it and a password (below); serving needs a token or a login
allowed_web_origins = []  # web pages from these origins may use the server, such as
                          # "https://chat.example.com"; apps and scripts do not need this
hosts = []             # serve = "open": the host names the server answers to besides
                       # localhost, such as "agent.example.com"
```

- `serve` follows the staged settings elsewhere in the TOML (`[web] publish`). `"off"` means off.
- Every request carries `Authorization: Bearer <token>`. The server hashes it with SHA-256 and
  compares the hash with each of `tokens_as_sha256` and `logins_as_sha256`, in constant time. Only hashes are kept, so a
  shared `oillamp.toml` gives nobody access. A slow password hash is not needed: a token is 32
  random bytes. oillamp cannot tell a weak token from its hash; the TOML comment says so.
- `"anywhere"` gives the lamp a stable identity so the person's own devices can reach it, with Iroh first and Tor as fallback. The HTTP server itself still listens on loopback only; see "Reaching a lamp from anywhere". `hosts` must be empty with it, as with `"local"`.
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

## Tokens from a username and a password

A random token is easy to copy by QR code or clipboard and nearly impossible to type. So a client
may also make the token from a username and a password, which a person can type on a phone. The
server does not know the difference: it still gets `Authorization: Bearer <token>` and still compares
the token's SHA-256 with **every** hash of `tokens_as_sha256` and `logins_as_sha256`. This section is a contract between
oillamp, Genies and every client; changing any part of it is a new version (`v2`), never an edit.

**The token** is 64 lowercase hexadecimal digits, like a random token, made as follows:

1. `username`: the text as typed, stripped of leading and trailing white space as Java's
   `String.strip()` strips it, then Unicode NFC. It is 1 to 64 characters, counted as Unicode
   code points after NFC, with no `|` and no control characters, those for which Java's
   `Character.isISOControl` is true. Case counts: `Alice` is not `alice`.
2. `password`: the text as typed, not stripped (spaces count), then Unicode NFC. It is never empty.
3. `token = hex(PBKDF2-HMAC-SHA256(password, salt, 600000 iterations, 32 bytes))`, where the
   password and the salt are their UTF-8 bytes and `salt = "agui-login-v1|" + username`.

The salt names no client, so the same login works in any client. The username in the salt keeps
two people with the same password apart, and makes swapping the two fields give another token.
600000 iterations make each guess at a password cost about half a second on a laptop, so a leaked
`oillamp.toml` does not give away a password quickly; a client makes the token once, when a person
connects, and keeps the token, never the password. In Java: `SecretKeyFactory`
`"PBKDF2WithHmacSHA256"` with a `PBEKeySpec(password.toCharArray(), salt, 600000, 256)`; it encodes
the characters as UTF-8, as the vectors below show.

**The entry** is a key and its value in `[agui]`'s table `logins_as_sha256`: the username, in the
form step 1 makes it, as the key (quoted where TOML needs it), and the SHA-256 of the token's text,
as 64 hexadecimal digits, as the value, as `tokens_as_sha256` holds a random token's:

```toml
[agui]
logins_as_sha256 = { alice = "55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037", "Zoë" = "40e5…" }
```

The username is there so a person, and Genies, can tell the logins apart; the server ignores it
when it compares. `tokens_as_sha256` stays as it is, the hashes of random tokens alone. Two keys may
not name the same username, not even two that differ only before stripping and NFC; a key that
breaks the rules of step 1 is refused. Serving needs at least one hash in the two together.

**Test vectors.** Every implementation checks these in its specs:

| username as typed | password as typed | token | username in the entry | SHA-256 of the token in the entry |
|---|---|---|---|---|
| `alice` | `correct horse battery staple` | `7edcc033edaddf433e3f754cf20ede7de0032e61f70d97667c25741f778988aa` | `alice` | `55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037` |
| `bob` | `bob` | `269d9a78857f5dc50a7daa1ae5c1d9e198125cb05aad70465a90fc72f41141d7` | `bob` | `0f1c07e5f066a89fa4566660217238512ea64506583d922638b31638ed358026` |
| `Zoe` + U+0308 (decomposed) | `pa` + U+0301 + `ssword with spaces  ` (two trailing spaces) | `9bde5b35aaaadb27b541487bc3e3b5cfe62e92fb303ff51a5b341ed25409f222` | `Zoë` | `40e5a792566e8ac52ad5a9cff06af1d75dff2d07dfbfccdf3fe4d1dde5f86635` |
| ` carol ` (spaces around) | `Tr0ub4dor&3 extra` | `650411b9ed8cdb764dd90bfe52ba30a16aa262999e1a98c64a8b1c6f6b213533` | `carol` | `d91ff122e409a1e3da371126eb6df30e60b1f883fc9cfb052350e0a252ffc4a2` |

**Passwords.** Genies, which writes the entry, asks for a password of at least 12 characters; the
`bob` vector is only for checking the arithmetic. A client cannot know the rule and asks only for a
password that is not empty.

**Guessing.** A weak password can be guessed over the network too. So the server answers `429 Too
Many Requests`, with `Retry-After`, to an address that sent 10 refused tokens within the last minute,
until that minute has passed; accepted tokens are never slowed down and never counted. While it
holds an address back, it answers `429` to every request from there that carries a token, right or
wrong, without looking at the token: otherwise a right guess would still be told apart from a wrong
one, at full speed. A request without a token is answered `401` as always. It keeps only the address and
the times, never anything made from the token. Behind a reverse proxy every request comes from the
proxy's address, so someone guessing also slows the owner down for that minute; this is accepted.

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
  `StateChanged`, `state` in the input → `withState`; `RUN_FINISHED` / `RUN_ERROR`. A
  `spawn_agents` call's `SubagentsChanged` is not sent yet; its result has each subagent's report.
- Client tools (frontend tools): AG-UI ends a run when the agent calls one, and the client sends
  the result in a new run; the lamp run instead waits. Bridge: the server ends the AG-UI run while
  the lamp run keeps waiting; a new run whose messages carry the result for the waiting call
  answers it (`LampRunHandle.answerToolCall`) and streams the rest of the same lamp run. Edge
  cases, each with a scenario: the client never returns (the deadline, `answerWithin`, tells the
  agent there was no answer); it returns after the deadline or after the lamp restarted (treated as
  a new message); another client wrote into the conversation meanwhile (the history comparison).

## As built

- **Classes.** `AgUiServer` (public: `start`, `close`) binds the JDK HTTP server; `Endpoint` serves
  the requests. The session's summary names the server's address (`agui` line), and its status
  the server, with who used it lately ("Who uses the server" below). The decisions are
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
| `GET …/threads` | `{"threads": [{"threadId", "title", "updatedAt", "running", "tags"}], "can": ["rename", "delete", "desktop"]}`, the thread written to last first; `can` and `tags` are described below |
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

**Choices a run can make.** They are in the run's `forwardedProps`, under `oillamp`, and are `false`
unless the client sets them, so that other AG-UI clients see no difference. (Two more are
`acceptsFiles`, in "Files" below, and `notify`, in "Telling a person whose chat app is not running".)

- `keepRunning`: the run goes on when the connection that started it closes. AG-UI clients stop a run
  by closing the connection, so without it a closed connection cancels the run, as before. A client
  that sets it stops the run with `POST …/threads/<threadId>/stop`: the official clients' own stop,
  such as `abortRun()`, only closes the connection.
- `refuseOutdated`: the run is refused with `409` when its history does not reach the conversation's
  last message. A history that ends earlier otherwise means that the person went back, and starts a
  second line there. A device that has not seen another device's messages sends the same history, so
  only the client can tell the two apart: it sets this for a new message at the end of the chat, and
  leaves it out when the person edits an earlier one.
- `refuseBusy`: a new message sent while the agent works in the same thread is refused with `409`.
  Without it, the message **steers** into the run in progress: it is delivered at the next tool
  boundary, its HTTP request joins the running feed as a run of its own, and both streams follow the
  same agent run to the end.

**One run at a time.** The agent still runs one lamp run per thread, also when no client is connected.
While it works, a new message joins that run instead of starting a second one, unless the client
sets `refuseBusy`.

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

## Telling a person whose chat app is not running

`Telling_A_Person_Whose_Chat_App_Is_Not_Running_Spec` describes it.

In AG-UI, a client learns of an answer only over the connection of its own request, or when it opens the
thread again. AG-UI has no way for a server to reach a client that is not connected.

An agent may work for minutes or hours, and the client is often not running by then: a phone freezes or ends
apps that are not in front, a browser tab is closed, a laptop sleeps. Then nothing on the person's side
can notice the answer. The only program that is running and knows of it is the AG-UI server.

Phones have push services for this, each with a format and keys of its own. The client knows its service,
and the server need not: the client says in advance what to post and where, in the `forwardedProps` of the
run, under `oillamp`. The server posts it when the run is over or asks the person something.

```json
"notify": {"url": "https://push.example.com/notify", "body": {"to": "device-token", "text": "New message"}}
```

- `body` is any JSON object of at most 4096 characters. It is posted as `application/json`, and the server adds
  nothing to it. The service can read it, so the client decides what the service learns.
- It belongs to the run: a run without `notify` posts nothing, also in a thread where an earlier one had
  it. A run the person stopped posts nothing either.
- It is posted also while the client is connected, as a frozen app still looks connected.
- **Only to `https` addresses on the public internet.** The server runs on the person's computer, outside the
  sandbox. Without this rule, a client could make it send requests into the home network. So every address the
  host's name leads to has to be public, and redirects are not followed. The check and the connection
  look the name up separately; HTTPS covers that gap, because a machine in the home network has no
  certificate for the name.
- The client is not told what the service answered. A notice that is refused, or that could not be posted in three
  tries, leaves a line in oillamp's log, and the answer is in the thread all the same.

## Renaming and deleting threads

Built (2026-12-14). `Renaming_And_Deleting_Threads_Spec` describes it. Two more requests of the
server's own, with the same access checks as a run. `can` in the list of threads names what clients
can do, so that a chat app offers it only where it works.

| Request | Answer |
|---|---|
| `PATCH …/threads/<threadId>` with `{"title": "…"}` | `204`; `400` for a title that is blank, missing, not text or longer than 200 characters |
| `DELETE …/threads/<threadId>` | `204`; `409` with `Oillamp-Refusal: busy` while the thread has a run |

Both answer `404` for a thread the agent has no conversation for.

**Renaming** works at any time, also while the agent works in the thread. It is
`Lamp.renameConversation`, which adds a `session_info` entry to pi's file, as pi itself would. pi may
have the file open, so:

- The entry is added in one write, and names the last entry before it as its parent. pi goes on from
  the last entry when it opens the file, and would lose what was said before otherwise. When pi added
  an entry at the same moment, the name is written once more.
- The running pi does not hear of the name. Its next entry follows the one before the name, which
  leaves the name as a branch of its own with no message on it. Reading the conversation passes over it.
- `LampConversation.job()` comes from the name the conversation began with, so a job's conversation
  still belongs to the job, and a name someone gives cannot make a conversation a job's.
- A new name does not change `updatedAt`.

**Deleting** is refused while the thread has a run: one the agent works on, one that waits for a
client's tool, or one that waits for its turn. The server knows the runs of other programs and of jobs
from the session's events. A run another program sends at the very moment of deleting can still find
its conversation gone, and then ends with the outcome `CONFLICT`. The files of the conversation are
deleted with it, except those another conversation has too. Snapshots of the lamp keep a deleted
conversation and its files, and restoring one brings them back.

## Telling threads apart: tags

Built (2026-12-15). `Telling_Conversations_Apart_By_Their_Tags_Spec` describes it.

An agent's threads are not all a person's chats. A schedule starts runs, and gateways to WhatsApp, Signal
or Discord will bring in conversations of their own. A chat app that lists them all buries the person's
own. AG-UI (1.0 and the 1.1 draft) has no metadata on a thread, and leaves listing threads to the
application, so this is the server's own, in the way other agent APIs do it: Agent Protocol and
LangGraph keep a free `metadata` object on each thread and search by it, OpenAI's Conversations have
up to 16 key–value pairs, and conventions name the few keys everyone relies on, as OpenTelemetry's do.

**Tags.** A thread has tags: pairs of a key and a value, both text, that whoever starts the thread gives
it, and that it keeps for its life. At most 16; a key is 1 to 64 characters of `a`–`z`, `0`–`9`, `.`, `_`
and `-`, beginning with a letter; a value is 1 to 256 characters without control characters.

**Tags every client knows.** Their values are the categories a client sorts threads into:

| Key | What it says | Values known to every client (others may be used) |
|---|---|---|
| `source` | what kind of conversation it is | `chat`: a person writes with the agent in a chat app. `gateway`: a gateway brings it in from another messaging service. `schedule`: the agent began it by itself, at a set time |
| `client` | the program that started it, under a short name of its own | such as `natter`, `genies`, `signal-gateway` |
| `channel` | for `source` `gateway`: the service it comes from | such as `whatsapp`, `signal`, `discord`, `email` |

Every other key is the client's own, and is kept and listed as these are. A client takes a `source` it
does not know for "something else", never for an error. A thread without a `source`, such as one from
before tags existed, is best shown as a chat.

**Giving tags.** A run that starts a thread brings them in `forwardedProps.oillamp.tags`, an object of
texts, such as `{"source": "chat", "client": "natter"}`. An empty object is no tags. A later run in the
thread cannot change them: its tags are passed over. Tags that break the rules are refused with `400`
and the reason, on every run, and a run refused like that starts no thread. In the Lamp API they are
`LampPrompt.withConversationTags` and `LampConversation.tags()`, kept as a `custom` entry
`oillamp-tags` in pi's file, as the key is.

**Schedules.** A job's conversation has `source` `schedule`, also one from before tags existed, as it is
told by the job it belongs to.

**Listing by tag.** Each thread in `GET …/threads` has `"tags"`, an object, empty when the thread has
none. `GET …/threads?tag.<key>=<value>` lists only threads that have that tag; several such parameters
must all match, and of one key named twice the last counts. A key or a value that no thread can have
matches none. A chat app asks for `?tag.source=chat`, or lists all and sorts them itself, so that
threads without a `source` stay with the chats.

## Files

Built (2026-12-14). `Exchanging_Files_Over_AG_UI_Spec` describes what goes over the wire, and
`Exchanging_Files_With_The_Agent_Spec` the `Lamp` API below it. The server has no file access of its
own to the agent's home: it attaches files with `LampPrompt.withAttachments` and reads them with
`Lamp.openFile`.

**From the person.** A part of a `user` message whose `type` is `image`, `audio`, `video` or `document`:

```json
{"type": "document", "source": {"type": "data", "value": "<base64>", "mimeType": "text/plain"},
 "metadata": {"filename": "plan.txt"}}
```

The agent is told the name, the media type and the path of each file. PNG, JPEG, GIF and WebP
pictures are also shown to the model. The `user` messages of a history that begins a new thread keep
their files too, and so do its `tool` messages.

The `source` may also be a `url` that names a file the lamp has, as a snapshot gives it. So a device
that has a file only by its address can change the message and send it again, or begin a new thread
with the messages. The server looks at the end of the address's path, `/files/<hash>/<name>`, and takes
the file when a conversation has it (`Lamp.openFile`). What comes before does not matter, as each device
may reach the server by another host and prefix.

Nothing is ever fetched from an address, because the server could reach what the client cannot. A
part with any other `url`, and one that is not valid base64, is left out, and the agent is told so. The
result of a client's tool reaches the waiting agent as text only, so files in it are left out too.

**From the agent.** With `forwardedProps.oillamp.acceptsFiles: true` the agent has the tool
`send_file` in this run, which puts a copy of a file into the conversation. The `content` of its
`TOOL_CALL_RESULT` is a list then: a text part, and the file, whose `metadata` has
`"audience": ["user"]`. A call that fails has a plain text. This has nothing to do with `lamp show`, with
which the agent asks the person to look at its desktop; see "The agent's desktop" below.

**In a snapshot**, a `user` or `tool` message with files has a list of parts as its `content`. Each
file has a `source` of the type `url`. A message without files has a plain text.

| Request | Answer |
|---|---|
| `GET …/files/<hash>/<name>` | the file, with `ETag` and `Accept-Ranges: bytes`; `404` unless a conversation has it, or a run that has not ended |
| … with `Range: bytes=500-`, `500-999` or `-500` | `206` with that part and its `Content-Range`; `416` with `Content-Range: bytes */<size>` when the file ends before it |
| … with `If-None-Match: <ETag>` | `304` without content when the file has that `ETag` |

It needs the token, like every request, so a web page cannot use the address in an `<img>`: it
fetches the file with the header. The files are the agent's work or a stranger's, so each comes with
`Content-Disposition: attachment`, `X-Content-Type-Options: nosniff` and a `Content-Security-Policy` that
allows nothing, and with `application/octet-stream` in place of any media type a browser might run,
such as HTML or SVG. The part's `mimeType` still has the type the sender gave.

**Going on with a download** that broke off: the client sends `Range: bytes=<what it has>-`, and the `ETag`
of the first answer in `If-Range`. It gets the rest with `206`, or, when the content is not the same any more,
the whole file with `200`. A range that is not well formed, or several at once, also get the whole file.

The agent can write into the files, and their address stays the same then. So the `ETag` is not made
from the address, nor from the file's times, which the agent can set: the server reads the whole file
for each request, and the `ETag` is its SHA-256. While it sends, it compares each MiB with what it read
before. When the agent changes the file in between, the answer breaks off rather than go on with other
content, and the client's next request gets the new content whole. Reading a file of 64 MiB twice is little
next to sending it over a network. Web pages of `allowed_web_origins` may send these headers, and read
`Accept-Ranges`, `Content-Range` and `ETag`.

The address is made for each client, from its request's `Host`, the path before `/threads` or, for a
run, the whole path it was posted to, and `https` when `X-Forwarded-Proto` says so. So:

- A reverse proxy has to pass on the `Host` the client used, and `X-Forwarded-Proto`.
- A proxy that removes its prefix from the path, rather than pass it on, makes the addresses wrong. The
  client then has to put the prefix back.

Limits:

- A request may have 64 MiB, which is some 45 MB of files. A larger one is answered with `413`. The
  request is read into memory.
- A file the agent sends may have 64 MiB.
- The agent can write in the directory its files are in. It cannot make the server return a file from
  elsewhere, but it can change what one of them contains. One it makes larger than 64 MiB is answered with `404`.

## The agent's desktop

Built (2026-12-20). `Watching_The_Agents_Desktop_Over_AG_UI_Spec` describes it. AG-UI has no way to
stream a desktop, so this is oillamp's own, and other clients never see it.

**Asking.** A run with `forwardedProps.oillamp.watchesDesktop: true` tells the agent that `lamp show`
shows the person its desktop. When the agent runs `lamp show "what it is"` during the run
(`LampEvent.LookAtDesktop`), the run's stream gets an activity, which AG-UI has clients pass over when
they do not know its type:

```json
{"type": "ACTIVITY_SNAPSHOT", "messageId": "<uuid>-desktop", "activityType": "oillamp.desktop",
 "content": {"what": "what it is", "url": "https://agent.example.com/agent/desktop"}}
```

The address is made as those of files are. The activity is not kept: a client that opens the thread
later does not see it. Without `watchesDesktop` and with `acceptsFiles`, the agent is told to send a
screenshot from `lamp screenshot` instead.

**Watching.** The person may watch the desktop at any time, also before the agent runs `lamp show`,
as in Genies: `can` in the list of threads names `desktop`, so that a client offers it only where the
server has one. `GET …/desktop?width=<w>&height=<h>` with the token streams the desktop as
`multipart/x-mixed-replace; boundary=oillamp-desktop`, each part a JPEG with `Content-Length`. The
size is that of the panel the client shows the desktop in, in the desktop's pixels, from 200 by 200
up to 3840 by 2160. The server asks the desktop to take it, as Genies does with its panel, and waits
up to two seconds for the first picture at that size. A recorded desktop keeps its own size; its
pictures are then made smaller to fit. A picture goes out after each change, at most five a second,
and the same one again after two quiet seconds, by which the server learns that the client has gone.
Then it asks the desktop to take its own size again (`display.width` and `display.height`).

**One at a time.** The desktop has one size, so one client watches it. Another client's
`GET /desktop` is refused meanwhile with `409` and `Oillamp-Refusal: desktop-taken`. A client may name
itself with the parameter `watcher`, up to 128 characters of its own choosing. A `GET /desktop` under
the `watcher` that watches now ends that client's stream and is served at once, such as when its panel
changed its size: the server would learn that the old connection is gone only when a write to it
fails, seconds later. A program on the
lamp's machine that opens the desktop itself, such as Genies, is not counted: it and a client may ask
for different sizes, and the last request wins.

The server reads the desktop through `Lamp.desktop()`, the VNC socket, and only looks: it sends no
pointer or keys.

## Any AG-UI client

Built (2026-12-13). `Working_With_Any_AG_UI_Client_Spec` describes it. A review of
the server against AG-UI 1.0 and its TypeScript, Kotlin and Dart clients found where it is stricter
than the protocol, or departs from it.

- **Version.** `RUN_STARTED` has `protocolVersion: "1.0"`. The client's own version is not checked,
  except that a run may be refused for another major version.
- **Where a message comes from.** The agent is told, as context of each run, that the message comes from an
  AG-UI client and not from the app of whoever opened the lamp, that the person sees neither its desktop nor its
  files there, and whether `send_file` works. Where it does, the agent is told to show its screen with a screenshot
  from `lamp screenshot`, since `lamp show` does not reach the client.
- **A cut-off answer.** A history may end with a user message whose answer the client never got. The new
  message then goes after what the agent said until it was stopped, or, if it said nothing, both go in one.
- **What the agent cannot use.** A message part that is neither text nor a file the server takes ("Files"
  above), and a message with an unknown role, do not fail the run. The agent is told in the part's
  place in the text that it was left out, so that a message with only such a part still says something. A tool or context entry without a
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

## Who uses the server

Built (2026-12-15). `Seeing_Who_Uses_The_AG_UI_Server_Spec` describes it.

A person setting up a chat app needs to know whether it reached the server, and if not, why; the app
often shows no more than a refused connection or a status code. So the session reports its server in
the status it gives every application that follows it: `LampSessionStatus.agui()`, a `LampAguiServer`,
from when the server listens until the session begins to shut down, and empty while there is none.

- `address`: where a program on this machine reaches it, `http://127.0.0.1:<port>/`. Always `http`.
- `settings`: the `[agui]` table the session started the server with, as `LampConfig.Agui`. The file is
  read as a session starts, so a settings page compares this with the file to tell the person that a
  saved change takes effect at the next start.
- `clients`: what programs did with it lately, the latest first, each a `LampAguiClient`: the requests
  of one program that the server answered the same way, how many, and when the last came.

**A program** is what its requests' `User-Agent` header says, such as `ChatApp/1.2 (Linux)`. The server
knows no client by name; a chat app that wants to be recognised says who it is there. **An answer** is
`Served`, with the first 8 hexadecimal digits of the accepted token's SHA-256, as `tokens_as_sha256`
or `logins_as_sha256` lists it, and a login's username, so the person can tell which of their tokens
the app uses; or a refusal: `NoToken`, `UnknownToken` (`401`), `TooManyUnknownTokens` (`429`, see
"Guessing"), `OriginNotAllowed` with the page's origin (`403`), `HostNotServed` with the
`Host` header (`421`). A browser's preflight for an allowed origin is not counted, as it carries no
token; the request after it is. Errors after the checks, such as `409`, count as served: the client
shows those itself.

**Kept:** in memory, by the server, while it runs, at most 16 (`LampAguiClient.MOST`); the one whose
last request is the oldest goes first. The texts that come from the client, the program, the origin
and the host, are one line without control characters, at most 120 characters. The server tells the
session at most every 2 seconds, and only when something changed; the session then reports its
status again.

**Never kept:** a token, and anything made from a token the server refused, which may be a mistyped
password. Nothing about clients is written to disk or to the log.

**Not reported:** a client that speaks HTTPS to the plain HTTP port. The JDK's HTTP server answers such
a connection itself, as a malformed request, before any handler sees it, and offers no hook for it;
noticing it would take a listener of oillamp's own in front of the server, which peeks at the first
byte. Left out; the chat app sees a failed TLS handshake and can say so.

## Reaching a lamp from anywhere

`serve = "anywhere"` gives a lamp a stable identity and lets the person's own devices reach its
AG-UI server over the internet, without a domain, a reverse proxy or an open port. Genies shows a
new token as a QR code containing `lamp:<identity>#token=<token>`; the phone scans it once.

**How connections arrive.** The HTTP server listens on `127.0.0.1` only, on the required `port`,
and `hosts` is refused. The way in from outside is a `MeetingPoint` (in `src/agui`), which hosts with
[Hobnob](TECH-STACK.md#hobnob-iroh-and-tor), a library that connects two devices with nothing but the
public key of one of them. The phone finds the lamp by its identity, on one of two ways, and each
connection that it opens comes out at an HTTP server on this machine:

- The **fast way** is Iroh. It leads straight from device to device when the networks allow it, and
  through a public relay of the Iroh project otherwise. It ends at the server on `port`. Each device
  has a loopback address of its own there, such as `127.1.0.1`, and gets the same one when it comes
  again, until the session ends. So AG-UI keeps a separate unknown-token budget for each device and for
  local callers.
- The **slow way** is Tor, for networks that block the fast one: an onion service, derived from the
  same key. It ends at a second HTTP server on `127.0.0.1`, on a port the system picks. Everybody
  there has the address `127.0.0.1`.

Natter tries the fast way first, and the slow one when it gets no answer within a few seconds. A
failed request is never sent again automatically. Both ways encrypt end to end to the lamp's key; a relay sees
ciphertext and who talks to whom. Random tokens and logins work through both.

What the two sides speak is HTTP under the protocol name `lamp-agui/1`
(`HobnobProtocol.http("lamp-agui/1")`). It goes through as it is, so versions of Natter from before
Hobnob get in too, with the links and QR codes they have.

**The Tor program** comes with oillamp's and Genies' packages, in `libexec/tor`, with the libraries it
needs. It is from the Tor Project's expert bundle, in the version that `src/packaging/tor-bundles.properties`
pins with its checksum. The programs for bridges and the tables of countries in that bundle are left out,
because Hobnob uses neither: the slow way does not work in a network that blocks Tor itself. The
environment variable `OILLAMP_ANYWHERE_TOR`, or the system property `oillamp.anywhere.tor`, names
another one by its absolute path. Where neither is, as with `installDist`, `/usr/bin/tor` is used if it
is there, and otherwise devices reach the lamp on the fast way only. The program runs as long as the
session, with an empty configuration and a temporary directory of its own.

**What the lockout does, and what it does not.** After ten unknown tokens within a minute, a caller
who sends a token gets `429`, even with the right one, until the oldest counted refusal is one minute old.
Request headers do not choose who is counted.

- On the fast way this holds back the one device that guesses. But a guesser who makes a new key for
  their device is a new device, with a new address and ten more guesses. So the lockout slows down
  somebody who guesses, and does not stop them. A random token is too long to be guessed all the same. **A
  login with a short password is not**: use a long one with `serve = "anywhere"`.
- On the slow way, nobody can be told apart, so ten unknown tokens hold back **everybody** there. A
  caller can keep the slow way closed for others by sending more guesses as the budget reopens. The
  budget is separate from that of the fast way and of local callers.

The person may remove the phone's token to revoke it without changing the lamp's address.

**The key.** The lamp's identity is an Ed25519 key pair, kept next to the SSH keys:
`.oillamp/keys/agui_ed25519` (private, PKCS#8, mode 0600) and `agui_ed25519.pub` (X.509). Nothing in
the TOML names it; the path is fixed. oillamp makes the pair with the JDK's own Ed25519 (no native
code) when both files are missing: `oillamp config <dir> apply` does when the configuration it saves
says `serve = "anywhere"`, and a session does when it starts with it (for a file edited by hand).
`config show-effective` only reads the key, and never makes one.
- It outlives mode changes: `"off"` and back to `"anywhere"` gives the same address. Snapshots in
  `.oillamp/history` do not contain the keys, so restoring one keeps the address.
- It is never replaced silently. A file that is missing while the other exists, one that cannot be read,
  or a pair that does not match (oillamp signs a few bytes and verifies them) stops the session, or
  refuses the `config apply` and leaves `oillamp.toml` as it was, with `OIL-AGUI-002`, which names both files. Deleting both makes a new address; every device must then scan again.
- To lose a phone, remove its token, as always. The address need not change.

**The identity** is the 32 raw bytes of the public key (the last 32 bytes of the X.509 encoding) in
RFC 4648 base32, lowercase, without padding: 52 characters. It is `LampConfig.Agui.identity()`, in the
configuration that `config apply` and `config show-effective` answer with, and in
`LampAguiServer.settings()` of a running session's `LampSessionStatus.agui()`. It is empty unless
`serve = "anywhere"`, and while the key does not exist yet. The format is a contract with the Natter
client. So Genies has the address as soon as `serve = "anywhere"` is saved, while the lamp sleeps.

**Failures.** An unusable key is reported as `OIL-AGUI-002`. Anything else that goes wrong never stops
local AG-UI, nor makes it wait: the server starts first, and Hobnob works in the background. While
the computer is offline, a relay is down or Tor ends, it tries again by itself every few seconds. What
keeps devices out is in the session's log, on its error output, once each time it changes: `Anywhere:
the fast way (Iroh) does not work now; retrying while local AG-UI keeps running: …`, or `cannot be
used on this machine` when trying again would not help, as when there is no Tor program. That a way
works again is logged at the level `info`, which is off by default (`simplelogger.properties`).

**Trials.** The system property `oillamp.anywhere.trial_network` names a directory in which the lamp and
its devices find each other, all on this machine and without the internet. The devices have to use the
same directory (`HobnobNetwork.onThisDevice`). `Reaching_A_Lamp_From_Anywhere_Spec` works this way.

## Left out for now

HTTPS inside oillamp; rate limiting beyond refused tokens.

## Order of work

1. `[agui]` in the TOML: loading, template text, problems.
2. The session starts and stops the server by class name; the dependency-boundary spec.
3. The protocol, part by part, each with self-contained scenarios that drive the server over real
   HTTP with tokens, as a client would.
