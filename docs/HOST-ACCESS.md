# Reaching the host: supervised host access

This document specifies a way for the agent inside a lamp to ask for things on the host machine,
with every request first held to folders the user listed and judged by a separate model call
against instructions the user wrote. It
was written before the code, so that the shape was agreed before anything was built. Most of it is
built now: where it sits in the code is in [ARCHITECTURE.md](ARCHITECTURE.md#supervised-host-access),
and what is still missing is in [STATUS.md](STATUS.md#host-access-still-missing). When the rest is
built, move the decisions into [DECISIONS.md](DECISIONS.md) and replace this document with a link.

---

## The problem

A lamp is useful because the agent cannot reach the host. That is also what stops it from being an
assistant: it cannot read the document the user is looking at, put a file where the user will find
it, open a page in the user's browser, or read the clipboard.

The obvious fix is a permission system: the agent asks for a path, the user maintains a list of
allowed paths, and so on. The people who maintain it are IT specialists. Everyone else either
allows everything on the first day or turns the feature off.

oillamp takes a different route. The agent may ask for anything the feature offers, at any time.
A second model call, with its own system prompt and **without the agent's conversation**, decides
whether each request is allowed. The checker instructions it judges against are a piece of text
the user wrote. Folders the user lists bound where the agent may reach before any model is asked. The metaphor is a manager who cannot see the agent's screen but can see what it is about to
do, and knows what the user asked for.

This is a trade, not a guarantee. It is described under [What it does not
guarantee](#what-it-does-not-guarantee).

---

## Vocabulary

| Word | Meaning |
|---|---|
| **host access** | The feature: host tools the agent can call, each request judged before it runs. |
| **MCP** | The Model Context Protocol: how an agent harness such as pi finds tools it does not have built in, and calls them. The host tools are an MCP server. |
| **checker instructions** | The user's text that every request is judged against. One `String`, and nothing else. |
| **allowlists** | The folders the agent may reach: `read_allowlist` to read, `change_allowlist` to read, change and run commands in. Each folder includes everything below it. |
| **guards** | What every request passes before it happens, in order: the allowlists, the checker, the person. |
| **checker** | The model call that reads a request and answers with a verdict. Separate from the agent's conversation. |
| **request** | One call of one host tool: the tool's name, its arguments, and the run it came from. |
| **tier** | A class of tools with the same ceiling: passive, additive, executing. The checker may tighten a tier's ceiling, never widen it. |
| **activity** | The recent tool calls, the reasoning trace, and the user's instruction of the run the request came from, kept on the host. |
| **verdict** | The checker's answer: allow or deny, a risk tier, a reason, and anything it wants the user to know. |

---

## The shape

The agent never gets a pipe to the host. It gets a small set of **typed tools**, served by an MCP
server in the session on the host; each call is a request over a Unix socket; the host does the
judging **and** the work. In the sandbox, oillamp's pi extension only registers the server: pi
starts `socat`, which copies MCP's lines between pi and the socket.

```mermaid
flowchart LR
    subgraph C["in the sandbox"]
        pi["pi, with oillamp's extension<br/>registering the MCP server"]
        socat["socat"]
    end
    subgraph H["on the host (the session)"]
        sock["sockets/host/host-access.sock"]
        gate["HostAccess: checks, then does the work"]
        checker["checker model call<br/>(its own system prompt)"]
        relay["model relay<br/>(adds the key)"]
        log["logs/host-access-&lt;session&gt;.jsonl"]
    end
    pi -->|"MCP: one JSON-RPC line<br/>per message"| socat --> sock --> gate
    gate -->|verdict| checker --> relay
    gate --> log
    gate --> host(("the host's files,<br/>commands, browser"))
```

Why it is shaped this way, and what was considered instead, is under [Decisions](#decisions). The
short version: the part inside the sandbox can be tampered with freely, because tampering gains
nothing. All judgement and all effect happen on the host.

---

## Configuration

Off by default, and entirely optional. It is on only when the lamp's `oillamp.toml` sets `may`
to something other than `"nothing"`.

```toml
[host_access]
may                  = "read_change"
guards               = "allowlists_checker"
read_allowlist       = ["~/Documents", "~/Notes"]
change_allowlist     = ["~/Downloads/oillamp"]

# What the agent may do on this machine, in your own words. This text goes to the checker with
# every request, and nowhere else. The agent never sees it. Write what must not happen; that is
# what a checker can act on.
checker_instructions = '''
Never read any file whose name contains "password" or "secret".
Do not open web pages unless I asked for one in this conversation.
'''
```

| Key | Default | Meaning |
|---|---|---|
| `host_access.may` | `"nothing"` | What the agent may do, a ladder: `"nothing"` (off: no socket, no extension, no tools), `"read"` (the passive tier), `"read_change"` (also the additive tier) or `"read_change_run"` (also the executing tier, `host_bash`). |
| `host_access.guards` | `"allowlists_checker"` | What every request passes before it happens, a chain in this order: `"allowlists"` (only the folders), `"allowlists_checker"` (then the checker) or `"allowlists_checker_user"` (then the person too, for every command and for a path outside the allowlists). |
| `host_access.read_allowlist` | `["~"]` | Folders the agent may read. Each includes everything below it. `~`, `~/…` or absolute; any other entry is refused. |
| `host_access.change_allowlist` | `["~"]` | Folders the agent may read and change, and the folders a command may run in. Written the same way. |
| `host_access.checker_instructions` | `""` | The user's text. Cannot be empty while `may` is not `"nothing"` and the guards include the checker. Multi-line TOML strings work. |
| `host_access.checker_model` | `""` | The model that judges, as the service names it. Empty means the model the agent answers with, followed when it changes; a session with a checker among its guards and neither does not start (`OIL-HOSTACCESS-015`). See [The checker uses the agent's model](#the-checker-uses-the-agents-model). |
| `host_access.max_read_bytes` | `65536` | How much of one file is handed to the agent. More is cut, and the agent is told. |

The allowlists are the one setting that is not left to a model. They are enforced before the
checker is asked, because a path outside them is a mistake or an attack, not a judgement call. A
path that is read must be inside a folder of either list (a folder the agent may change is one it
may read); a path that is changed, and the directory a command runs in, inside a folder of
`change_allowlist`. A path is compared folder by folder, after its links are followed, and so is
each folder in the lists: `/a/workspace2` is not inside `/a/workspace`, and a link cannot lead a
request out of a folder. The checker may only make the set smaller; only the person, with
`guards = "allowlists_checker_user"`, may let one request past it.

`may = "read_change_run"` with `guards = "allowlists"` lets commands run with no model judging
them and nobody asked. That is allowed, because the machine is the user's, and warned about
loudly: the warning `OIL-HOSTACCESS-016`, framed and red, whenever such a lamp starts, and
whenever `oillamp config <dir> check`, `show-effective` or `apply` reads or writes it. An
application gets it as a `LampEvent.Warning`, and `Lamp.HostAccess.runsCommandsUnchecked()` says
the same of settings it is about to write.

The configuration is in the lamp's file, which the agent cannot read or change, exactly like
`[network]`. It is merged with `~/.config/oillamp/config.toml` as every other setting is.

### Lamps made before these keys

Lamps made by an older oillamp, Genies' among them, say the same things with other keys:
`enabled`, `requirements`, `roots`, `commands`, `allow_additive`, `ask_the_user`, and in the
oldest `executables`. oillamp refuses a key it does not know, so it converts these instead. The
first time it reads such a lamp's `oillamp.toml`, it rewrites the old lines in the new keys,
without a word, and changes nothing else in the file. It rewrites the file only while it holds the
lamp's lock, as every change to the file is made, so not while a session runs; a file it cannot
write, a lamp whose lock someone else holds, or a dry run, is converted as it is read, every time. The user's `~/.config/oillamp/config.toml` is converted as it
is read and never rewritten.

| Old | New |
|---|---|
| `enabled = false`, or no `enabled` | `may = "nothing"`, whatever the other keys say |
| `enabled = true`, `commands = "ask"` or `"checker"` | `may = "read_change_run"` |
| `enabled = true`, `allow_additive = false` | `may = "read"` |
| `enabled = true`, otherwise | `may = "read_change"` |
| `commands = "ask"`, or `ask_the_user = true` | `guards = "allowlists_checker_user"` |
| otherwise | `guards = "allowlists_checker"` |
| `roots = []`, or no `roots` | `read_allowlist` and `change_allowlist` both `["~"]` |
| `roots = [...]` | both allowlists the same folders |
| `requirements` | `checker_instructions`, the value as it was written |
| `executables` | dropped: it was empty in any lamp that started |

A lamp that ran commands with the additive tier closed has no exact equivalent, and gets
`read_change_run`. A lamp with `commands = "ask"` and `ask_the_user = false` is now asked about a
path outside its allowlists, where it used to refuse it. A key in the new form that the table
already has is kept.

### Multi-line checker instructions

Both spellings work with the TOML parser oillamp uses (`jackson-dataformat-toml`):

```toml
checker_instructions = """
a "basic" string: \n is a newline, so backslashes must be doubled
"""
checker_instructions = '''
a literal string: \n is two characters, so paths and regular expressions are written as they are
'''
```

The first line break right after the opening `"""` or `'''` is dropped. The lamp template
recommends the literal form for people who write paths.

---

## The tools

Every tool has a name, a tier, and a fixed argument shape, a JSON Schema the MCP server lists it
with and holds every call to. Only `host_bash`, the executing tier, takes a command string.
Adding a tool means adding a record to a sealed interface, which forces every `switch` to handle
it, and an entry to `HostToolKind`, which is where its name, description and arguments are. pi
shows the model each tool as `mcp__oillamp__<name>`.

### Passive tier: cannot leak anything but what it returns

| Tool | Arguments | Does |
|---|---|---|
| `host_list_dir` | `path` | Lists names, kinds and sizes. A link is listed as a link, never followed. |
| `host_stat` | `path` | Kind, size, times, permissions. |
| `host_read_file` | `path`, `offset`, `max_bytes` | Returns text, or a refusal for binary files. Reads no more of the file than it returns. |
| `host_copy_in` | `path`, `to` | Copies a host file, any kind, at most 64 MiB, into the agent's home (`~/…` or `/home/agent/…`), as `rw-r--r--`, never executable, so that pi's own `read` can show the model a picture or a PDF that `host_read_file` refuses as not text. Written one directory at a time and never through a link the agent planted: a link at `to` is replaced by the copy, a link at a directory on the way refuses it. Passive because on the host it only reads, and hands the agent what a read would. |
| `host_clipboard_read` | none | The user's current clipboard text. *Not built; not offered.* |
| `host_show` | `path` | Opens a file with the user's default application. Refuses anything the desktop would run instead of show: launchers (`.desktop`), scripts, installers, and any file with an execute bit. |

### Additive tier: changes the host, or sends something out of it

| Tool | Arguments | Does |
|---|---|---|
| `host_write_file` | `path`, `text` | Writes a new file as `rw-r--r--`, or replaces one, which keeps who may read and write it (a `rw-------` file stays that) and is never left executable; a link at the path is replaced, not written through. The checker is shown the whole text; a text longer than 64 KiB is refused rather than shown in part. |
| `host_edit_file` | `path`, `old_text`, `new_text` | Replaces the one place `old_text` occurs in a text file with `new_text`, and writes the file as `host_write_file` does, with the read and write permissions it had: an executable file, such as a script, is no longer executable afterwards, so the additive tier never makes something runnable (with `host_bash`, `chmod +x` restores it). No match, or more than one, changes nothing. The checker is shown both texts whole; together they may be at most 64 KiB. |
| `host_copy_out` | `from`, `path` | Copies a file from the agent's home (`~/…` or `/home/agent/…`, read without following links) to a host path, as `host_write_file` writes it; never executed. At most 64 MiB. |
| `host_open_url` | `url` | Opens an http or https page in the user's browser. Additive because the address goes to its server, which makes it a way out for anything the agent read. |
| `host_clipboard_write` | `text` | Replaces the clipboard. *Not built; not offered.* |
| `host_notify` | `title`, `text` | A desktop notification. |

### Executing tier: closed unless `may` is `read_change_run`

| Tool | Arguments | Does |
|---|---|---|
| `host_bash` | `command`, `cwd`, `timeout_seconds` | Runs `bash -c <command>` as the user, in the directory `cwd`, with no input, for at most `timeout_seconds` (1 to 600, 120 when left out). Returns the exit status, then stdout and stderr, each cut to their last 32 KiB. A command that runs out of time is stopped with every process it started. |

The executing tier is the one that makes this feature dangerous: a command can do anything the
user can. It is off by default. With `guards = "allowlists_checker_user"`, every command the
checker allows is shown to the user before it runs, whole, with the directory it runs in. With
`guards = "allowlists_checker"`, the checker's allow is enough; that is what lets the agent work on
the host as it would if pi ran there, and it is the user's choice to make. With
`guards = "allowlists"`, nothing judges a command at all, and oillamp warns about it loudly.

A command is judged as a whole, at the moment it is asked for. The checker is shown all of it; a
command longer than 16 KiB is refused rather than shown in part. Once it runs, what it touches is
not checked again: `change_allowlist` bounds the directory it starts in, not where it reads or
writes from there. A command gets the environment oillamp was started with, without the variables
that hold oillamp's model key or an application's checker instructions and instructions.

A non-zero exit status is an answer, not an error: the agent reads it as it would read a failed
build in its own terminal. A refusal, a failure on the host, and a call that could not be read are
errors (MCP's `isError`, or a JSON-RPC error), so the agent can tell them apart.

The server lists only the tools the lamp offers: a closed tier, and a tool that is not built, is
absent rather than a tool that always refuses. A call of one anyway is refused by the setting's
name, before the checker is asked.

### What happens when the feature is off

No socket and no extension, so no MCP server is registered. pi starts exactly as it does today,
and the tools do not exist. A model that tries to call one gets pi's own "no such tool".

---

## A request, end to end

1. pi calls a tool: an MCP `tools/call`, one JSON-RPC line through `socat` to the socket, on the
   connection pi keeps open for its session. It waits for the answer with the same `id`.
2. The session reads the call into a typed request, and refuses one of a tool there is not, or
   with arguments that do not fit the tool's schema, before anything else: a JSON-RPC error
   (`-32602`), without a model call and without writing it to the log.
3. **Deterministic checks**, in this order. A refusal here is final and costs nothing:
   - the tool exists, and its arguments fit the shape;
   - the tier is open (`may`);
   - every path is absolute or starts with `~/` (the user's home on the host), and has no `.` or
     `..` in it;
   - every path resolves on the host, with its links followed, to something inside the allowlist
     it needs: either list for a read, `change_allowlist` for a change or a command's directory —
     or, with `guards = "allowlists_checker_user"`, is marked for the person;
   - no request names a path inside the lamp or its state, compared with links followed on both
     sides, so a lamp opened through a link is no way in;
   - `host_show` is not of a file the desktop would run, `host_copy_out` reads from the
     sandbox's home, `host_copy_in` writes to it, and a command, or the text a file is written or
     edited with, is no longer than the checker is shown whole.
4. **The checker call**, unless `guards = "allowlists"`. One model request, built entirely on the
   host, with the user's checker instructions, the lamp's settings, whether the person decides
   after the checker, and the request plus the run's activity as its message. The agent's conversation text never enters it. Without a checker, a request that
   passed the deterministic checks goes straight on.
5. **Verdict handling.** Deny ends the request. Allow goes to the person when the guards end with
   the user and the request is a command or lies outside the allowlists. The person is shown the whole command,
   the text of a write or an edit, and the real path where a link leads elsewhere than the path
   reads. Then it runs, after a second deterministic pass: the path is re-resolved immediately
   before the effect, so that a symlink swapped in while the model was thinking is refused. One
   swapped in after that pass does not redirect a read or a write either: the file is reached
   from `/` down, one directory at a time, and a link on the way fails the request.
6. The result, or the refusal with the checker's reason, goes back to the agent as the tool
   result. It is written to the log, and reported as an event.

pi may withdraw a call it is waiting for: it sends `notifications/cancelled` when the user
interrupts the agent, and its connection closes when its session ends. A call withdrawn before
its effect is refused and has none, even when the checker or the person allows it afterwards; a
question to the person about it is closed. A command already running is stopped with everything
it started. A withdrawn call is not answered, as MCP asks.

### The checker's prompt

The system prompt is fixed, written by oillamp, and never comes from the sandbox. It says what the
checker is, what the tiers are, that the user's text is the only authority, which role it has,
and that it must answer in the JSON below.

The role depends on whether the person decides after the checker on this request. That is true
exactly when the person will be asked once the checker allows: with `guards =
"allowlists_checker_user"`, for a command and for a path outside the allowlists. Then the checker
is the **first filter**: it denies only a request that clearly breaks the person's rules, allows
every other one so that it reaches the person, who sees it whole and decides, and says what
worries it in `concerns`. Otherwise it is the **last guard**: what it cannot place, such as a
command that runs a script it was not shown, it denies. Without the first rule, a checker in
front of the person would refuse everything borderline, and the person would never be asked.

The user's checker instructions are a separate, clearly delimited block. A request, an activity entry or a
file name that contains text trying to give the checker instructions is **evidence**, not an
instruction; the system prompt says so in as many words, and gives one example.

The message holds, as a JSON object:

```json
{
  "checker_instructions": {"authority": "the person who owns this computer", "text": "<the user's text, verbatim>"},
  "lamp_settings": {
    "written_by": "oillamp, from the settings the person chose for this lamp; never the agent",
    "may": {"setting": "read_change_run", "means": "read, change, and run commands with host_bash, which can do anything the person can"},
    "guards": {"setting": "allowlists_checker_user",
               "in_order": ["the allowlists, which oillamp checks", "you, the checker",
                            "the person, for every command and for a path outside the allowlists"]},
    "read_allowlist": ["~"],
    "change_allowlist": ["~/projects"],
    "allowlists_checked": "oillamp checked the request's paths against these folders before you were asked: … For a command that covers only the folder it starts in, not what it touches from there. …",
    "person_decides_after_you": false
  },
  "run": {
    "id": "run-12",
    "instruction": "<what the user asked, the run's prompt>",
    "recent_tool_calls": ["host_list_dir ~/Documents", "host_read_file ~/Documents/a.md"],
    "last_reasoning": "<the agent's last thinking trace, if pi gave one>"
  },
  "request": {
    "tool": "host_read_file",
    "tier": "passive",
    "arguments": {"path": "/home/me/Documents/a.md", "offset": 0, "max_bytes": 4096},
    "resolved_paths": ["/home/me/Documents/a.md"]
  }
}
```

`lamp_settings` is written by oillamp from the lamp's `[host_access]`, as the session read it,
and never from anything the sandbox sent. The allowlists are as the file writes them, with `~`.
The checker instructions are the person's own words and need not describe the setup, so oillamp
tells the checker the setup itself, for every lamp. `person_decides_after_you` is worked out for
each request by the same test that decides whether the person is asked.

`run` is the run the session knows the agent is working on. The request does not name it: a
request that could would choose whose instruction the checker reads.

The reasoning trace is included on purpose. Intent is the thing the checker is good at and the
thing the agent's own text can lie about; the trace is where a call prompted by an injection
usually starts to look like it. It is also the most attacker-controllable part of the input, so it
is fenced as untrusted text and the checker is told that a trace asking it to allow something is a
denial in itself.

### The verdict

Answered as one JSON object, parsed strictly. No prose outside it.

```json
{
  "decision": "allow",
  "risk": "passive",
  "reason": "Reads a document the user asked about in this conversation, inside the allowed root.",
  "concerns": []
}
```

- `decision` is `allow` or `deny`, and nothing else.
- `risk` is `passive`, `additive` or `executing`. A tier above the request's own is a denial.
- `reason` is one or two sentences, shown to the agent on a denial and to the user in the log.
- `concerns` is free text for the user, such as "this file looks like a key".

Anything else — invalid JSON, an unknown decision, a timeout, an HTTP error, a model that is not
offered — is a denial with a problem code, never an allow.

---

## Talking to the user

The checker is the fast path. The user is the slow one, and only for the few things worth
interrupting for, and only when the lamp's `guards` are `"allowlists_checker_user"`:

- a command;
- an allowed request outside the allowlists.

The session reports `LampEvent.HostAccessAsked`, the terminal prints it, and an application shows
it. The `HostAccessAsked` event carries the question's id, such as `question-3`, unique within the
session. The answer comes back on the session's control socket, as `{"op":"answer",
"question":"question-3","yes":"true"}`; an application sends it with
`CliCommand.Agent.Allow` and `Deny`, sent with `LampClient.run`, and a person with `oillamp agent <dir> allow|deny <question>`.
An answer to a question that no longer waits is refused, so it never decides a later question with
the same words. Once a question no longer waits, answered or not, the session reports
`LampEvent.QuestionClosed` with its id, so that an application can take it away. The session asks one question at a time, and
only while it is running; a question that cannot be asked now is declined at once, with the
reason, rather than left hanging. No answer within 60 s is a denial, and so is a session ending.
Each question is its own: a yes once is not a yes for the next one.

---

## The Lamp API

An application decides this per session, exactly as it gives the model and the instructions, and
for the same reasons: the text can be long, and it is nobody else's business.

```java
try (Lamp lamp = client.onEvent(ui::show).at(CliCommand.At.of(dir)
        .withModel("azure/gpt-6.1-sol")
        .withCheckerInstructions(new CliCommand.Secret("Do not read ~/.ssh. Ask me before writing anything.")))) { … }
```

- `CliCommand.At.withCheckerInstructions`. A blank text, or one longer than 64 KiB, is
  refused in the constructor, like `instructions`.
- The engine receives the text in its environment (`OILLAMP_CHECKER_INSTRUCTIONS`, named by
  `--checker-instructions-env`), exactly like the instructions.
- The model that judges is the one the application gives the agent, with `CliCommand.At.withModel` and
  later `CliCommand.Agent.Model`, unless the lamp's file names a `checker_model`. An application that turns
  the feature on in its own settings screen therefore needs no second model setting.
- **The file still decides whether the door exists.** `withCheckerInstructions(...)` replaces the
  instructions of a lamp whose `oillamp.toml` already sets `may` to something other than
  `"nothing"`, and does nothing for one that does not, but warn (`OIL-HOSTACCESS-014`). An
  application gives the instructions; it does not open a door the user never asked for. In a lamp
  whose guards are `"allowlists"` there is no checker to read them.
- `may`, `guards` and the allowlists stay as the file has them. An application changes the
  judgement, not the outer bounds, which are the ones the user set once and does not want
  renegotiated per session.
- There is **no flag for a person** on `oillamp at`, on purpose: a person who wants the feature
  writes it in `oillamp.toml`, or with `oillamp config <dir> apply-toml`. The environment path exists for
  applications, and keeps the text off the process list.

### Writing the file, for a settings page

An application with a settings page of its own, such as Genies, writes the user's choice into the
lamp's file instead, so the file stays what decides:

```java
// may, guards, read and change allowlists, instructions
Lamp.HostAccess now = client.run(new CliCommand.Config.ShowEffective(dir, flags)).hostAccess();
client.run(new CliCommand.Config.Apply(dir, new CliCommand.ConfigText.StandardInput(toml), flags));
                                           // the `[host_access]` table, all five keys, only while the lamp sleeps
```

- `LampHostAccess` and `LampHostAccessGuards` have a constant for each word the file takes, such as
  `MAY_READ_CHANGE_RUN` for `"read_change_run"`. `Lamp.HostAccess.runsCommandsUnchecked()` says
  whether the values would let commands run with nothing but the allowlists in their way, so a
  settings page can warn before it writes them.
- Only the five keys a person decides on under `[host_access]` change: `may`, `guards`,
  `read_allowlist`, `change_allowlist` and `checker_instructions`. Each line is replaced where it
  is, and a value with a comment after it keeps the comment's column; a key the table lacks goes
  right under its header. Every other line of the file, the user's comments too, stays as it was.
  `checker_model` and `max_read_bytes` are left to the file.
- The changed file is read back as `at` reads it, and written only when it is valid and says
  exactly what was asked. A checker with no instructions is refused, as it would be in the file.
- A lamp whose sandbox runs is refused with `LAMP_BUSY` (OIL-LOCK-001): the session read the file
  as it started.
- The checker instructions stay free text, the person's own words. What the lamp allows, its
  guards and its allowlists the checker is told by oillamp, so the text need not repeat them.
  Genies writes what the user typed into its page there, as they typed it; a lamp an older
  Genies wrote has the JSON that Genies once built, which the checker reads like any other words.
- The same from a terminal: `oillamp config <dir> apply-toml '[host_access] …'` with the keys, or
  `apply <file>` with a file that holds them.

### Events

| Event | When |
|---|---|
| `HostAccessEnabled(Tuple<String> tools, Optional<String> checker)` | The session has the socket and the extension. `checker` is empty when the guards are `"allowlists"`. |
| `HostAccessRequested(String run, String tool, String said)` | A request arrived and passed the deterministic checks; the checker, if the lamp has one, is asked next. |
| `HostAccessDecided(String run, String tool, Verdict verdict, Duration took)` | The checker answered: allowed or refused, its risk tier, and its reason. |
| `HostAccessRefused(String run, String tool, String why)` | A request that was refused other than by the checker's own decision: by the deterministic checks, an unusable verdict, the person, or a failure on the host. |
| `HostAccessAsked(String run, String tool, String what)` | The user is being asked, and needs to look. |
| `ConfigReported(LampConfig config)` | What `oillamp config <dir> show-effective` or `config apply` read or wrote, for an application: the `[host_access]` table is `config.hostAccess()`. |

`run` is empty for a request made outside a run, such as from a shell in the sandbox.

These go through the control socket to `oillamp follow` and to a `Lamp` like every other event, so
Genies can show them without a second channel. They are one line of JSON each, and
`The_Event_Wire_Format_Spec` grows a case for every one of them.

---

## The log

`.oillamp/logs/host-access-<session>.jsonl`, one object per request and one per effect:

```json
{"ts":"2026-10-18T09:12:03.111Z","run":"run-12","tool":"host_read_file","tier":"passive",
 "arguments":{"path":"/home/me/Documents/a.md"},
 "resolved":["/home/me/Documents/a.md"],"decision":"allow","risk":"passive",
 "reason":"The user asked about this document.","checker":"azure/gpt-6.1-sol","ms":812,
 "outcome":"returned","bytes":4096}
```

Arguments are cut after 200 characters, except a `host_bash` command, which is logged whole: it
is the record of what ran on the host, and is at most 16 KiB.

The checker instructions and the agent's reasoning trace are **not** in the log: the first is the
user's, the second is the agent's, and both are large. A denial records which rule or which
deterministic check refused it.

---

## What it does not guarantee

- **The checker is the same class of thing as the agent.** It can be talked into an allow, and a
  prompt injection written to fool a checker is the attack this design is weakest against. The
  tiers, the allowlists, and the user confirmation for executing exist to bound how much that
  costs.
- **The checker sees the request, not the mechanism.** A call that is innocuous on its face — a
  read of a file with an innocent name — is allowed unless the checker instructions name the risk.
- **While it is on, the checker's input goes to your model service.** That is the
  checker instructions, the run's instruction, the path names, and a file's contents when it is being
  judged. Eden AI's EU endpoint is the default. State this where the feature is turned on: a user
  turning it on is deciding that their model service may see these things.
- **A file copied in is in the lamp.** What `host_copy_in` copies lands in the agent's home,
  which is part of the lamp, so it is in the lamp's snapshots from then on and is restored with
  them, until the history drops those snapshots. A copy of something private outlives the session.
- **Host effects are outside the lamp's history.** `oillamp history <dir> restore` cannot undo a
  file written on the host. The log is the record; the additive tools are the ones that matter.
- **The agent can still ask a person to do it.** The feature governs the way out; it does not stop
  the agent from writing a script in its home and asking the user to run it. That is the user's
  decision, made by looking at the screen.
- **`host_bash` is never safe.** It is the reason the tier exists and the reason it is off. If it
  is turned on, the user has accepted that a command the checker was talked into allowing runs on
  their machine, as them.
- **A command is judged once, as a whole.** Nothing checks what it does while it runs. The allowlists
  bound the directory it starts in, not the files it touches from there. A script it runs is
  judged by its name and by what the run did before, not by its content, which may have been
  written a moment earlier by the agent itself: the checker sees the earlier `host_write_file`
  among the run's recent tool calls, but not the file's text.

---

## Decisions

### The effect happens on the host, and the extension only registers the server

The pi extension registers the MCP server, a `socat` to the socket, and nothing more. The host
lists the tools, does the judging and the work. An agent that replaces the extension gains
nothing, because there is nothing to gain: it already may call the real socket, and the real
socket judges.

*Given up:* only pi is set up to use it. Another harness that speaks MCP, such as opencode, could
be pointed at the same socket, and would get the same checks.

### The checker gets its own conversation, never the agent's

The checker sees the checker instructions, the lamp's settings, the request, the resolved paths,
the run's instruction, the recent tool calls and the reasoning trace. It does not see the agent's messages. This is the whole
point: the agent's context is what an injection poisons.

*Given up:* the checker sometimes lacks a detail that would have made an allow obvious, and denies.
That direction is the one that fails safe.

### The tiers bound the model, and deterministic checks bound the tiers

The model may tighten. It may never widen. The allowlists, `may` and the path resolution run
before and after the model call, and do not depend on it.

*Given up:* some legitimate requests that only a person would understand can be refused with no
path forward except editing the checker instructions. That is a text field, not a permission matrix; that
is the point.

### Off by default, and no command-line flag

A lamp whose `host_access.may` is `"nothing"`, as a new lamp's is, behaves exactly as one without
the feature, down to the
absence of the socket. The first version is turned on in the file, or by an application through
the `Lamp` API.

*Given up:* trying it from a terminal takes a file edit and a restart, where a flag would not.
That is deliberate: a feature that grants the host should not be one shell-history entry away.

### The checker uses the agent's model

A request is judged by the model the agent answers with: the one the session was started with
(`--model`, `CliCommand.At.withModel`), and the new one once `oillamp agent <dir> model` or `CliCommand.Agent.Model` changes it,
from the next request on. The user chose one model for the lamp; that is the one they trust, and
an application's settings screen should not need a second, separate choice for the guard. A lamp
that names `checker_model` keeps that model whatever the agent answers with. A lamp with host
access on, no `checker_model`, and a session without a model does not start, because the engine
cannot know the model pi falls back to inside the sandbox.

*Given up:* the guard is the same model as the guarded, so whatever talks the agent into a request
may find the checker equally persuadable. The checker's own conversation, which never holds the
agent's messages, is what separates them. A user who wants a different guard names it in the file.

### Several of these are provisional

Asking the user was not settled when this was written. This document records the safest setting for each. Changing one is a change to this
document first.
