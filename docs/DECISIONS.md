# Design decisions

Each entry says what was decided, why, and what was given up. Read this before changing one of
these things. If you change one, update its entry instead of adding a contradicting one, and say
why in the commit message.

The original design specification numbered its decisions (`D-01` and so on). The old number is
given at the end of each entry, only so that old commit messages and the
[archived specification](archive/oillamp-design-spec.md) can be traced. Do not use the numbers in
new code or documents.

For how the resulting system works, see [ARCHITECTURE.md](ARCHITECTURE.md).

---

## Sandbox and security

### Rootless podman is the container engine

podman runs as your user, without a background service running as root. If something escapes the
container, it lands in your account, not in root's. podman can also use other container runtimes
later (gVisor, libkrun) for a stronger boundary. Docker was not chosen because its usual setup is a
root-owned daemon.

*Given up:* a container shares the host's kernel. A kernel bug reachable from inside is an escape
route. A virtual machine would be stronger and much slower to start. *(D-01)*

### The threat model is the host, not the web

oillamp protects your machine, your files, your keys, your other projects and your local network
from mistakes and overreach by an agent, including instructions it picks up from a web page. It
does not try to stop a compromised agent from talking to the internet, and it is not designed to
withstand a determined kernel exploit.

*Why:* an agent that cannot install packages or read documentation is of little use. The line is
drawn at the host. *(no number)*

### The container has no network interface at all

The container runs with `--network=none`. The internet is reached only through an HTTP proxy that
oillamp runs on the host, reached over a Unix socket.

*Why:* there is nothing to misconfigure. A firewall rule can be wrong and fail open; a missing
network interface cannot. Tools that ignore the proxy settings simply get no network. The proxy
can apply a policy by host name and address and log every connection, without root and without
nftables.

*Given up:* tools that do their own DNS lookups do not work in the sandbox. *(D-12)*

### The network policy is checked against resolved addresses, and allows the web by default

The shipped policy allows everything except private, loopback, link-local, carrier-grade NAT and
IPv6 local ranges, and the networks the host is on. Each host name is resolved on the host and every resulting address is checked.

*Why:* checking addresses means a public name that points at `127.0.0.1` or at the intranet is
refused by where it points, not trusted by what it is called. That is what makes "allow the web"
safe for the host. *(part of D-12)*

A name is looked up only when some address could make the policy allow the connection. A lookup
is a message to whoever owns the name, so one made for a connection that is refused anyway would be
a way out of a lamp without a network. *(added on 2026-12-22)*

*Given up:* a name refused this way is reported by the rule that refuses its host and port, or
`(default)`, also when its address would have matched a more telling rule, and a name that does not
exist is reported as denied rather than unresolved, also on the terminal.

### Forwards are an explicit exception to the policy

A forward connects one fixed port inside the sandbox to one target you configured, such as a
company LLM service, without going through the proxy policy.

*Why:* agent tools expect a plain base URL, and routing an internal service through a policy that
blocks internal addresses would need an exception anyway. Forwards are named in the config, listed
in the agent guide and logged. *(D-13)*

### MCP servers are reached through a relay on the host, which holds their tokens

A lamp lists MCP servers under `[[network.mcp]]` by their real address, and the harnesses reach
each one at `http://127.0.0.1:3130/<name>`, through oillamp on the host. The host sends the
request on, with TLS and the server's own host name for `https`, and with the token from the
variable `bearer_token_env` names, when there is one.

*Why:* a company's MCP servers are usually behind HTTPS and a host name, which a plain forward
cannot carry: the harness would speak plain HTTP to `127.0.0.1` and fail on the certificate. A
token in the sandbox could be read by the agent, and sent anywhere; so the token stays on the
host, as the model key does. One relay port for every server, with the name in the path, needs no
port per server to choose, collide or be refused. *Given up:* a server that is not HTTP, or that
needs a harness to sign in with OAuth, cannot be listed; the harnesses are told `oauth: false`.

### The harnesses get MCP servers from files oillamp owns, never from their own configuration

Each session writes a pi extension and an opencode plugin with the lamp's servers, and removes
both when there are none. It changes no `mcp.json` or `opencode.json`. pi lets a server of its own
`mcp.json` win over a registration of the same name, and oillamp's opencode plugin adds a server
only where opencode's configuration has none of that name.

*Why:* the agent, or the person in the sandbox, may set up MCP servers of their own, and oillamp
must not overwrite them, nor leave entries behind that nobody can tell from theirs. Files that
are wholly oillamp's can be rewritten and deleted every session, so a server taken out of
`oillamp.toml` is gone at the next start. `OPENCODE_CONFIG_CONTENT` was tried and rejected: it is
opencode's highest-precedence source, so oillamp's server would win over the person's.

### `[[network.mcp]]` merges by name across the configuration files

Unlike every other array, a lamp's `[[network.mcp]]` entries are added to the user-wide file's,
and an entry with the same `name` replaces the user's as a whole.

*Why:* a company lists its servers for every lamp in `~/.config/oillamp/config.toml`, and a lamp
adds a server of its own; replacing the array would make each lamp repeat the company's list.
Each entry has a name, so the merge is one anyone can reason about. Replacing an entry whole,
rather than key by key, keeps one server's token variable from sticking to another. *Given up:* a
lamp cannot take away a server that only the user's file lists.

### Skills are pulled on the host at each start, not built into the image

A lamp lists git repositories under `[[skills]]`, and `oillamp at` fetches them with the host's git
and attaches the skills read-only, in the session directory.

*Why:* the image is built again only when its inputs change, so skills in it would grow old without
anyone noticing, and a private repository would need the user's credentials in the build. Fetched
on the host, the user's ssh key works as it is and stays out of the sandbox. They are apart from
`~/.genie/skills`, because each start replaces them, and the agent must not rewrite its team's
skills. A failed pull is a warning, with the last copy used: a session without the VPN is still
worth having. Entries merge by `pull_from`, for the reason `[[network.mcp]]` merges by name: a
company's skills and a lamp's own belong together.

### Web servers in the sandbox are published to the browser at a level you choose

`[web]` decides which web servers inside the sandbox your browser may open. `publish` is a level,
not a switch: `off` publishes nothing, `listed` publishes the ports in `web.ports`, `ask` also each
port the agent starts listening on once you said yes, and `any` every such port unasked. A lamp
without `[web]` publishes `opencode = 4096`, opencode's web interface.

- **Levels, because the risk depends on who uses the lamp.** A page from the sandbox runs in your
  browser, where it can send requests to your other local web servers and to other lamps'
  published ports. For someone using a lamp as a personal assistant that is acceptable; a company
  that locks its lamps down wants `off`.
- **The default is `listed` with opencode.** Opening opencode's web interface is the main use, and
  it needs nothing else to work. You start it yourself, with `opencode serve --port 4096` in the
  sandbox's shell; oillamp starts it only when `open_on_start.opencode_web` or
  `--spawn-opencode-web` asks for it, so a published port answers only when you want it to.
- **A new loopback port per supervisor, picked by the kernel.** Each session binds port 0 on
  127.0.0.1 and tells you the port it got. No process is shared between lamps, there is no port to
  configure or to collide on, and nothing listens on another address.
- **The link is `http://<lamp id>.localhost:<port>/`, and the Host header is not checked.**
  Browsers send `*.localhost` to the loopback address, and a host name per lamp gives each lamp's
  pages their own cookies. Checking the header would keep out requests that name another host,
  but the port is on loopback only and the link is the one oillamp prints, so it was not worth
  refusing other names such as `127.0.0.1`.
- **A forward's port cannot be published**, because that would hand the forward's target to your
  browser. A lamp that lists such a port is refused; the default opencode port is left out with a
  warning instead, so a lamp made before `[web]` existed, with a forward on 4096, still starts.
- **A lamp's `web.ports` replaces the global file's** as a whole, as an array would, so a lamp can
  publish fewer ports than the global file lists, not only more.
- **What the agent listens on is read from `/proc/net/tcp`, filtered by the agent's uid.** The
  file needs no tool in the image and no cooperation from the agent, and the uid column tells the
  agent's sockets from the infra user's bridges without a list of exceptions. It is read every two
  seconds with the watcher's other checks, so a new server is offered within a few seconds.
- **The program on a port is looked up once, as the agent, with `ss -p`.** A port number alone
  does not tell the person what they would open. Only a process's owner may see which sockets it
  holds, so the lookup runs as uid 1000, once per new port rather than on every look. The command
  line is the agent's text, so it is shown on one line, without control characters, at most 120
  long. A listed port has none: nothing need listen as the session starts, and its name says what
  it is for; refreshing it during the session would mean a second poll for little gain.
- **`oillamp web` writes `[web]` as `oillamp host-access` writes `[host_access]`**: only its keys,
  the file read back with the loader's rules before it is written, and never while a session runs.
- **With `ask`, a no holds for the session.** The server stays there and is found on every look;
  asking again each time would leave yes as the only way to stop the questions. A question that
  could not be asked, because another one was waiting, is not a no.
- **At most 16 ports the agent opens are published per session.** Each costs a port on this
  machine, a relay and a bridge, and a test suite can open hundreds. The 17th is warned about once
  (`OIL-NET-014`); under `ask` only allowed ports count. A port that matters can be listed.
- **A port whose server stops stays published** until the session ends. Its link then opens
  nothing. Taking it down would need a second rule for when a port counts as gone, for little gain.
- **The bridges in the sandbox are not critical.** A web bridge that stops takes only its link
  with it; the proxy and model bridges still end the session when they stop.

*Given up:* the browser can be a bridge between lamps, and a page can reach local services. `off`
is the answer for anyone who does not accept that. *(no number)*

### Two users inside the container: the agent is you, the infrastructure is nobody

Container uid 1000 (`agent`) is mapped to your host user with `--userns=keep-id:uid=1000,gid=1000`.
Container uid 1001 (`lamp`) is mapped to a subordinate id that owns nothing on the host, and runs
the compositor, VNC server, recorder and network bridges.

*Why:* files the agent writes in its home belong to you, so you can read, edit and commit them
without changing ownership. The infrastructure runs as a different user, so the agent cannot
signal it, reach its control sockets or alter the recording.

*Given up:* the agent has your uid. Its isolation comes from what the container can see, not from
file permissions. A mistake that mounts the wrong directory gives the agent your rights to it.
*(D-14)*

### The lamp has two layers

`<lamp>/` holds the configuration and oillamp's state. `<lamp>/agent-lamp-<id>/` is mounted into
the container as `/home/agent`, and it is the only part of the lamp the agent can change freely. Of
the state directory, only the session files (read-only), the three socket directories and the
recordings are mounted, each on its own. The configuration, keys and logs never are.

*Why:* the network policy, keys, logs and recordings are outside everything the agent can reach, so
the agent cannot rewrite the rules that restrict it. The agent id in the directory name means a
copied agent directory is never mistaken for a lamp. *(D-10)*

### The image's filesystem is read-only; only the agent's home persists

The container runs with `--read-only`. Anything the agent installs system-wide is gone at the end
of the session. Anything in `/home/agent` stays.

*Why:* the environment is reproducible and the agent cannot permanently change system tools. Extra
system packages are added through `image.extra_apt_packages`, which rebuilds the image. Language
package managers (npm, pip with `--user`, SDKMAN, Maven) install into the home and persist.
*(D-11)*

### Some lamp files belong to the infrastructure user, so deleting a lamp needs a command

The infra sockets and recordings are owned by the infra user, which is a subordinate id on the
host. `rm -rf` cannot delete them. `oillamp remove` deletes them through `podman unshare`.

*Why:* this ownership is what stops the agent tampering with its recording. The inconvenience is
the price, and a command removes it. `remove` needs `--yes`, because it deletes the agent's work
and a script may be driving it. It refuses while a sandbox for the lamp is running, and it works on
a lamp someone already half-deleted by hand. *(added during implementation)*

### Paths that are too long for Unix sockets go through a short runtime directory

Host-side socket paths are addressed through `$XDG_RUNTIME_DIR/oillamp/<agent id>/`, which holds a
symlink to the lamp's socket directory and the host-only sockets.

*Why:* Linux limits socket paths to 107 bytes, and lamp paths can be longer. *(D-25)*

---

## Desktop

### A headless Wayland compositor inside the container, watched over VNC

The sandbox runs its own compositor with a virtual screen. You watch it through a VNC viewer.

*Why:* nesting the agent's compositor as a window in your desktop would make it a client of your
session, with access to your clipboard and more. A VNC connection is a narrow, well-understood
boundary, and it allows several viewers and recording. *(D-02)*

### sway is the compositor

*Why:* it runs headless, is small, and has the best automation tools: `wayvnc`, `grim`,
`wf-recorder`, `wtype`, `wlrctl`. The desktop does not need to look like GNOME. *(D-03, D-06)*

### wayvnc on a Unix socket; TigerVNC as the viewer

*Why:* no TCP port is needed for the desktop. Access is controlled by file permissions. TigerVNC's
`vncviewer` connects to a socket path directly (verified). A built-in Swing viewer is a possible
later replacement. *(D-04, D-05)*

### Xwayland is included, and the agent is allowed on it

*Why:* Java Swing applications still draw through X11. Testing Swing applications is a primary use.
sway starts Xwayland as the infra user, so the entrypoint explicitly allows the agent user to
connect (`xhost +si:localuser:agent`). An X11 client can see and send input to other X11 windows
on the same display, but those are all the agent's own windows; it cannot use this to control sway
or reach the infrastructure's processes. *(D-07, extended during implementation)*

### The desktop helper `lamp` is a shell script

`lamp screenshot`, `click`, `type` and so on wrap `grim`, `wtype` and a small Python helper,
`lamp-pointer`, that sends mouse input through the desktop's VNC server.

*Why:* the original plan was a Java VNC client. It would have needed a protocol implementation,
PNG encoding and a build step that puts a jar into the image, for nothing the standard tools do not
already do. A script can be read and fixed by the agent itself, and the agent can call the tools
directly when the script does not do what it needs. *(D-27)*

The mouse was first driven with `wlrctl`, which turned out not to work: its moves are relative, and
each call's virtual mouse disappears when the call ends, taking the window's pointer focus with it,
so clicks reached nothing. Sending pointer events over a VNC connection gives absolute positions
and a device that stays for the whole move-and-click, and it is the same path the human's viewer
uses. The helper implements only the few messages needed to send pointer events. *(changed during
implementation)*

### Recording is off by default

*Why:* a continuous screen recording is an audit trail a user should switch on deliberately, not
find already running. The original plan had it on. *(changed during implementation)*

### The GPU is used when possible and never blocks a session

With `display.gpu = "auto"`, the render node is passed into the container only if everything lines
up. Otherwise the desktop uses software rendering and says why. The entrypoint also falls back to
software if the compositor cannot start with the GPU. oillamp prints the `usermod` command for a
missing group membership but does not run it, because it changes your account and only takes effect
after you log in again. *(D-24)*

### Clipboard flows into the sandbox only, by default

*Why:* pasting into the sandbox is useful. Copying out of it is how agent-produced content could
leak onto your clipboard unnoticed. *(D-23)*

---

### A turn can be steered, and long work runs in background tasks

The session still owns one pi and runs one run at a time, but a message sent while a run works in
the same conversation becomes pi's `steer` (or `follow_up`) and joins that run instead of waiting.
`LampPrompt.withWhileWorking` chooses this; the default remains `QUEUE`. A long command or GUI app
is started with the background tools, detached with its output in `~/.genie/tasks/`, so the turn can
end while it runs; when it ends, the session tells the agent in its conversation: in the run in
progress there, or in a run of its own. ACP, AG-UI and Genies use steering for messages sent
mid-turn.

*Why:* pi already queues steering messages at tool boundaries and allows extensions to send
messages; the engine only had to pass them through in the loop that already carries client tool
answers. Background tasks make the kind of waiting that blocked chat (a long shell command or an
open application) asynchronous. The session, not an extension in the sandbox, runs them, as it runs
pi: it knows of each task at first hand, reports it to every client as `TaskChanged` and in
`AgentStatus`, and decides how the agent hears of its end. The extension only forwards the agent's
calls, as the schedule tools do. A run for a task's end is not limited like the agent's jobs: it is
the end of work a run began, not work the agent gave itself.

*Given up:* a steered message belongs to the run it joined, so its `RunFinished` is that run's end,
not a separate one; clients opt in with `withWhileWorking`. A background task outlives its run and a
restart of pi, but not the session: stopping the lamp stops it, and a task that was stopped does not
wake the agent. An extension that kept tasks in files and woke the agent over the socket was tried
first; the session never knew of its tasks, so no client could show them. *(added on 2026-12-31,
changed on 2027-01-02)*

## Sessions

### Your shell is SSH over a Unix socket

Each lamp has its own ed25519 key pair and a pinned host key.

*Why:* SSH gives the agent tools a standard login environment, works with `--network=none`, and
would still work across a future virtual-machine boundary. Your own SSH keys are never offered to
the sandbox and you are never asked to accept a host key. *(D-08)*

### A session ends in the terminal it was started from, not in the shell window

The session ends on Ctrl-C in the terminal `oillamp at` was started from, on closing that terminal,
or on `oillamp stop`. Closing the shell window or the viewer ends nothing; the user opens new ones
with `oillamp shell` and `oillamp view`.

The supervisor still relays the shell window's SSH connection itself, rather than watching the
terminal program: the session counts as up once that connection arrives, and `oillamp status`
reports when it has closed.

*Why:* the first design ended the session when the shell window closed. In use, that was wrong: a
user whose program hung in the shell closed the window to get a fresh shell, and lost the whole
sandbox instead. The terminal oillamp was started from is where the session reports what it is
doing, so it is the natural place to end it. Many terminal emulators (GNOME Terminal, Ptyxis) hand
the new window to a server process and exit immediately, so watching the terminal program would
say nothing about the window. *(D-09, changed on 2026-09-23)*

### Two new windows; the launching terminal is never taken over

`oillamp at` opens a new terminal window with the shell and a new viewer window. The terminal you
typed the command in stays in the foreground and keeps reporting the sandbox's health until the
session ends.

*Why:* that running report is where you look when something goes wrong. Replacing it with the shell
would hide it. Ctrl-C there is an obvious way to stop everything. *(D-16, refined during
implementation)*

### The terminal emulator is chosen from a table

oillamp knows nine terminal emulators and prefers your desktop's own. `terminal.profile` or
`terminal.command` override it.

*Why:* terminal emulators disagree on how to set a title and run a command. Keeping the differences
as data means adding one is a new table row. *(D-22)*

### A lamp keeps a history, and goes back to it

A lamp can be saved (`oillamp history <dir> save`), listed (`oillamp history <dir>`) and brought
back to an earlier snapshot (`oillamp history <dir> restore`). oillamp can also save by itself as each session starts and as it
ends, when anything changed. A snapshot holds the agent directory, `oillamp.toml` and
`.oillamp/schedule.json`, never the rest of `.oillamp/`.

*Why:* the sandbox keeps an agent away from the host, but inside its home an agent can still
delete a project or break its tools, and that work is lost. Nobody remembers to save before the
mistake, so oillamp can save by itself. *(added on 2026-09-29)*

### When oillamp saves by itself is the user's choice

Four switches under `[autosave]` say whether oillamp saves as a session starts, as it ends, just
before a run and as a run ends. The first two are off and the last two on unless the lamp says
otherwise. `oillamp history <dir> autosave` and `Config.ShowEffective` and `Config.Apply` read and write them, and
nothing else in the file, only while the lamp sleeps. `oillamp history <dir> save` and the save
before a restore happen whatever they say.

*Why:* saving a large home at every start and stop costs time and disk, and most sessions are not
worth going back to; a person saves by hand before the moments that matter. The saves around runs
are different: no person is watching a job run, and they are what the next run's prompt is made
of. An application can still turn them off.

*Given up:* with `after_run` off the agent is told nothing of its earlier runs but its notes.
`schedule.max_agent_runs_per_day` still counts every run, from `.oillamp/agent-runs`, which lists
each run of the agent's jobs as it begins, whether a snapshot follows or not. *(added on
2026-10-20; the count changed on 2026-11-09)*

### A chat is saved once it is quiet, not around every question

A job's run is saved just before and as it ends. The questions a person asks are saved together
instead, in one `chat` snapshot, once no run has begun for `autosave.chat_quiet_minutes` (10), or
as the session ends, whatever `autosave.shutdown` says. The snapshot names the last question's run
in `Oillamp-Run`, so run numbers stay unique beyond the session. 0 saves around each question, as
before. A job that begins while the chat is not yet quiet saves it first, so that the questions
keep their own snapshot and conversation, and do not count as what the job changed *(added on
2026-10-30)*.

*Why:* a save reads the whole agent directory. On a lamp of 36 GB that took close to a minute, and
a chat waited for it twice with every question, with no word of why. The history is for going back
between sessions and around the work the agent does alone; a person in a chat sees what happens,
and a quiet chat is the moment worth keeping.

*Given up:* a single question can no longer be undone by itself, only the chat it was part of; the
agent's look back at its earlier runs, and the next job's prompt, name only jobs' runs, since only
those have `run` snapshots. *(added on 2026-10-28)*

### The history is a git repository that oillamp writes itself

The history is a bare git repository in `.oillamp/history/`, never mounted into the container.
oillamp writes git's objects directly, in Java, and never runs `git`.

*Why:* git's format gives content-addressed storage that keeps each version of a file once, and a
repository anyone can read with `git log`. But git's own commands cannot do the job: `git add`
stores a directory with its own `.git` as a pointer and drops its files, and `git checkout` refuses
to write a path through `.git`. Agents clone projects into their home, so those would be lost on a
restore. Writing the objects directly also means the host needs no `git`, and the history is part
of the lamp like every other file oillamp reads and writes itself.

*Given up:* git packs objects to save space and delta-compresses similar files; oillamp writes one
compressed file per object and reads only those, so the history is larger than git's would be, and
running `git gc` on it by hand would make it unreadable to oillamp. File times, owners and hard
links are not kept; exact permissions are, in a list of their own. *(added on 2026-09-29)*

### A restore needs the session stopped; a save does not

`oillamp history <dir> restore` refuses while a session runs (`OIL-HISTORY-005`), and so do
`switch` and `reset`, which rewrite the home as well.
`oillamp history <dir> save` works either way, and a save made while a session runs is marked as a running save. A restore always saves
first, and records itself as a new snapshot, so a restore removes nothing from the history and can
always be undone. Starting a branch works while a session runs: it only writes a file in the
history.

*Why:* rewriting the agent's home under running programs would leave them working in files that
changed beneath them. Saving while the session runs is the case that matters most, just before
letting the agent try something risky, and the worst it can do is catch a file half written, which
the mark warns about. *(added on 2026-09-29)*

### The history commands are actions of `oillamp history <dir>`

Saving, listing, restoring, the autosave settings and the branches are one command group:
`oillamp history <dir>` lists the snapshots, and `save`, `restore`, `autosave`, `branches`,
`branch`, `switch`, `reset`, `prune` and `max-growth` after the lamp do the rest. There are no top-level `save`, `restore` or `autosave` commands, and no aliases for them.

*Why:* the four act on the same history, and oillamp already groups commands by what they act on,
with the lamp before the action: `oillamp schedule <dir> add`, `oillamp config <dir> check`. One
group keeps the list of commands short and leaves room for more history actions. No aliases,
because nothing depends on the old names yet: oillamp is not in use outside its own development,
and a second spelling would have to be documented, completed and kept working.

*Given up:* `oillamp save <dir>` was shorter to type. *(added on 2026-10-23)*

### History retention cuts ancestry without changing retained snapshot ids

Every new snapshot prunes automatically. `[history].max_growth_gb`, default 2 and zero for
unlimited, is the extra allowance beyond the first snapshot's compressed object size. That size
is measured once and stays fixed. All branches share it; their newest snapshots are protected
even when those alone exceed it. The snapshots saved longest ago are removed first, whichever branch they are on. Git shallow boundaries cut ancestry
without rewriting commits, so retained ids stay stable and branches may lose their common fork.
Oillamp sweeps unreachable loose objects itself; `git gc` would pack them into an unreadable form.
`oillamp history <dir> max-growth` and `Config.ShowEffective` and `Config.Apply` read and write the
setting, and nothing else in the file, only while the lamp sleeps, as for `[autosave]`: a session
prunes with the size it read as it started.

*Why:* a large initial home should not immediately exhaust the allowance: the first snapshot is
what the user put in the lamp, its baseline. The setting is called `max_growth_gb`, not
`max_total_gb` as for recordings, because it is not a total. A snapshot already
contains a whole state, so keeping old changes does not require keeping their old commits. Stable
ids matter to applications and run references. Retaining a branch state matters more than keeping
its ancient common ancestor. Readers and active run bases must be coordinated with deletion.
Accounting for automatically discarded runs is outside restored snapshots, so pruning cannot
reuse their numbers or bypass the daily agent limit. Events describe the cleanup to applications.

*Given up:* this is a retention target, not a hard disk quota; protected states and active runs can
exceed it, and saves need temporary space before cleanup. Metadata and filesystem block overhead
are not counted. Pruning is irreversible. *(added on 2026-10-24)*

### A lamp keeps alternative states as branches of its history

A lamp's history can have several branches, as git has: each a line of snapshots, each snapshot
holding the home, `oillamp.toml` and the jobs, so each branch is a whole state of the lamp. The
first branch is `main`, and a lamp saved before there were branches is exactly that branch. The
lamp is on one branch at a time, and every save, by hand or by oillamp, goes to it.
`oillamp history <dir> branch <name> [<snapshot>]` starts a branch and nothing more; `switch <name>`
goes there, after a safety save on the branch it leaves if anything changed, and makes no snapshot
on the branch it goes to. `branches` lists them, `list --all` lists every branch's snapshots, and
`branch --delete <name>` deletes one other than the current one, only with `--yes`. Branch names
are lowercase letters, digits, `-`, `_` and `.`, begin with a letter or a digit, and are at most 64
characters long.

*Why:* a user wants to let the agent try something big, such as a rewrite in another language,
without losing the original, and to go back and forth between the two. One lamp runs one sandbox
at a time and has one home, so the states take turns in it; the history already holds whole states,
and git's branches are the familiar way to keep several lines of them. Starting a branch does not
switch to it, because the two are different decisions: a branch made while the agent works marks
a moment to come back to, and a switch rewrites the home, which needs the session stopped. The
safety save before a switch means nothing unsaved is lost by switching, as with a restore. Names are
lowercase so that two branches never differ by case alone on a file system that cannot tell them
apart, and limited to what git accepts, so that git reads every branch oillamp makes.

*Given up:* there is no merging: what the agent did on one branch reaches another only by hand.
The home is rewritten on every switch, which for a large home takes a moment, though unchanged
directories are skipped whole. *(added on 2026-10-23)*

### A restore stays on its branch; a reset moves the branch back

`restore <snapshot>` accepts only a snapshot on the current branch. One that only other branches
hold is refused (`OIL-HISTORY-008`) with how to reach it: start a branch at it, and switch to that.
`reset <snapshot>` is a hard reset, as `git reset --hard` is: it brings the lamp back to a snapshot
on the current branch and moves the branch back to it, so the snapshots after it leave the branch,
and changes not yet saved are thrown away. It saves nothing first. Without `--yes` it says how many
snapshots would leave the branch and whether there are unsaved changes, changes nothing, and exits
2, as `remove` does.

Both the preview and confirmed reset refuse if the current home cannot be read completely,
naming the skipped paths. The user can restore access and retry. A skipped directory does not
mean an empty directory: extra files inside it would otherwise survive the reset while oillamp
reported that unsaved changes were gone.

*Why:* a restore that put another branch's state on top of this one would mix two states into one
line, and the history would no longer say which state each snapshot belongs to. Starting a branch
at that snapshot says exactly that. A restore keeps everything and only grows the history; that is
what makes it safe, and also what makes a line long when the user wants to abandon what came after.
A reset is for that: it shortens the line instead. Because it throws work away, it asks first.

*Given up:* a reset cannot be undone with oillamp: the snapshots it takes off the branch stay as
files in the history, but no command can name them, unless another branch holds them. Starting a
branch before a reset keeps them. The same holds for a deleted branch. *(added on 2026-10-23)*

### Runs are numbered and limited across all branches, and remembered per branch

A new run's number is one above the highest `Oillamp-Run` on any branch and the highest the
session gave out. `schedule.max_agent_runs_per_day` counts the agent's runs on every branch, and
those no branch holds any more, from `.oillamp/agent-runs`, which is outside the snapshots. The
wake prompt's recent runs and the agent's `run_history` tool look only at the current branch.

*Why:* a run's name must name one run of the lamp, whichever branch it was on, so that the history
read across branches never mixes up two runs. Every run costs model tokens, whichever branch it
was on, so the daily limit counts them all. But what the agent is told is about the state it is in:
a run on another branch did not happen in this home, and its changes are not here.

Automatically pruned run numbers and recent agent usage remain in a small accounting file outside
restored snapshots. Automatic retention therefore does not reuse those numbers or forget the daily limit.

*Given up:* after a reset or a deleted branch takes runs not yet recorded by retention off every branch, their
numbers are handed out again. That is accepted rather than kept in a counter of its own: everything
in the lamp that named those runs, their snapshots and the home that held their conversations, went
with them. For the same reason the daily limit no longer counts those runs, so the agent may run
more that day. *(added on 2026-10-23)*

### The session holds the agent, and wakes it on a schedule only while it runs

A running session owns one harness: pi in RPC mode, which the supervisor starts over ssh and alone
prompts. Jobs on the lamp's schedule, and `oillamp prompt`, wake it; runs happen one at a time, and
the rest wait. Jobs run only while a session runs. Nothing wakes a lamp that is not running, so
only a person starts one. The schedule is off unless `schedule.enabled` is on, or the session was
started with `--enable-scheduling`.

*Why:* one owner is the only way to know whether the agent is busy, and the only way two runs
never write the same files at once. Tying the schedule to a running session keeps the system
small: there is no daemon, no second process that could start sandboxes behind the user's back,
and the terminal the session runs in shows everything that happens. Off by default, because every
run costs model tokens.

*Given up:* a schedule does nothing while the lamp is not running, and the terminal it was started
from has to stay open. A pi the user starts by hand in the sandbox's shell is not counted as busy;
running one alongside a run is the user's own risk. *(added on 2026-09-29)*

### The schedule travels with the history, and run numbers come from the history

Every snapshot holds `.oillamp/schedule.json`, and a restore brings it back: the jobs, the user's
and the agent's, each one's enabled flag and last run, whether the schedule is paused, and the
number the next job gets. A snapshot made before this holds no schedule; restoring it leaves the
schedule as it is. Runs are no longer numbered by a counter in that file. A new run gets the
number above the highest `Oillamp-Run` trailer in the history, on any branch, and the highest the
session has given out.

*Why:* a job belongs to the state of the lamp it was written for. Restoring the home but keeping
today's jobs could wake the agent for work that a restore undid, or that the agent planned for a
state that no longer exists. It also makes each branch of the history a state with its own jobs.
A counter in the schedule file would go back with every restore and hand out a run's number a
second time; a restore only adds to the history, so a number taken from it is new. A reset or a
deleted branch can take runs off every branch; see "Runs are numbered and limited across all
branches". The
session's own count covers the runs that are queued or working but not yet saved.

*Given up:* a job someone added after a snapshot is gone after restoring it, even one that had
nothing to do with what the restore undid; the safety save before the restore still holds it.
The number the next job gets goes back too, because the numbering belongs to the state like the
jobs it counts, so a job added after a restore can get an id that a job removed by the restore
had, and older `Oillamp-Job` trailers in the history then name two jobs.

One thing does not go back: that a job which runs once has run. The session notes it in
`.oillamp/one-time-runs`, outside the snapshots, and takes such a job off the schedule when a restore
brought it back. Whoever goes back undoes what the job did, and does not ask for it to be done
again at once. A repeating job does count from the snapshot's last run. *(added on 2026-12-23)*

With the saves around runs both off, the history names no run, and numbers start at `run-1` again
in the next session. *(added on 2026-10-23)*

### A run found too late is missed, and oillamp only says so

When a session finds a job whose time lies more than `schedule.max_delay_minutes` (30 by default,
0 for no limit) in the past, it does not wake the agent. It reports `RunMissed`, with when the run
was due and how late it was. A repeating job waits for its next time after now; a job that runs
once is removed. Switching a job back on, and resuming the paused schedule, count every repeating
job as if it had just run, so neither makes it miss anything: a job switched off or paused was not
meant to run. A job that runs once keeps its time through a pause, since it has no later time to
count from, and is missed when found later than the limit allows.

*Why:* a run hours or days late does what was meant for another moment, such as a morning report
in the evening, and costs model tokens for it. The same happens after a restore to an old
snapshot, whose jobs' times have long passed. Whether a missed run is still worth making depends
on the job, which oillamp cannot judge; an application built on top of it can, and can ask the
job's prompt itself. Keeping that out of oillamp keeps the schedule simple.

*Given up:* a lamp started after a break no longer catches up at once on an overdue job; a job
that matters whatever the delay needs `max_delay_minutes = 0`, or an application that catches up.
*(added on 2026-10-23)*

### Every run starts a fresh conversation, and the agent remembers through its notes

Each run is a new pi conversation. Its prompt carries what the agent needs from before: its own
notes in `~/.genie/HANDOVER.md` (in `~/workspace/NOTES.md` until 2026-11-09), which files the last three runs changed, and what the last run
said at its end. `AGENTS.md` tells the agent to keep the notes short and current. The lamp is saved
just before and just after every job's run, the run's snapshot always, with the agent's last message
in its commit message, unless `autosave.before_run` or `autosave.after_run` is off. Questions are
saved together once their chat is quiet (see "A chat is saved once it is quiet").

*Why:* a conversation that goes on across runs grows without end, costs more with every run, and
fills with detail that no longer matters. Notes the agent rewrites stay small, and they are in its
home, where the user can read and correct them. The two saves make the history a log of runs: what
the user changed and what each run changed are separate snapshots, and any run can be undone with
`oillamp history <dir> restore`.

*Given up:* the agent only knows what it chose to write down. *(added on 2026-09-29)*

### A session's model applies to every run, old conversations too, and pi is told only when it differs

A session can be given a model, as the service names it: `oillamp at --model <id>`, or
`CliCommand.At.withModel`. Every run of the session is then answered by that model, whether it
starts a conversation or continues one. Two things see to that. The session writes the model as
pi's default (`defaultProvider` `edenai` and `defaultModel` in pi's `settings.json`), once the
sandbox is up and before pi starts, so that a new conversation starts on it by itself; see "The
engine sets up pi's files". And after opening the conversation, and moving within it if the
question says so, the harness compares the model pi reports in `get_state` with the session's
model, and sends `set_model` (provider `edenai`, the only one pi in a lamp has) only when they
differ, which is when an old conversation was on another model. A `set_model` that pi refuses
fails the run, with pi's reason and the model's name; the question is not asked. Without a model,
nothing is written and nothing is sent, and pi decides as it always did.

*Why:* pi writes the model it is on into each conversation's file, and goes back to that model
whenever the conversation is opened again. A default model in pi's settings therefore only
reaches new conversations; an old one stays on the model it started with. The default is still
worth writing: without it, every new conversation would start on another model and need a switch,
with the cost below. A genie broke that way:
its old chat was on a model the service had started refusing, while its settings named one that
worked. A user who changes the model expects the next answer to come from the new model,
whichever chat they are in. The earlier answers keep the model that gave them; when the model
changes, pi does not send the earlier model's reasoning to the new one, only the text of its
answers.

pi is only told when the model differs, because telling it is not free even for the model it is
on: `set_model` always writes a `model_change` entry into the conversation's file, and sets the
thinking level again from pi's settings, which can differ from the level the conversation was on.
Sending it before every question would fill the file with entries and could change the thinking
level unasked. With the same model, nothing changes, and pi sends the model its own earlier
reasoning back with each question, as before. Both were checked against real pi 1.3.0, with a
stand-in model service.

Failing the run is better than going on with the old model: the old model may be the very one that
fails, and a run answered by another model than the user chose would be a surprise found much
later.

The model is a setting of the session, given on the command line or by the application, not of
oillamp.toml. pi already keeps a default model of its own, in its settings in the agent's home,
which a user at the sandbox's terminal changes with pi's `/model`; a second, lasting setting in
oillamp.toml could silently disagree with it, and would only reach the runs, not a pi started by
hand. An application such as Genies keeps the user's choice in its own settings and hands it over
each time it starts the lamp, the way it hands over the model service and the key.

A running session can be given another model, with `oillamp model <dir> <id>` or
`Lamp.useModel(id)`, which reach the session over its control socket like `oillamp cancel`. It
applies from the next run on, whatever kind of run, and becomes pi's default at once: pi reads its
settings each time it starts or opens a conversation, also when its process has been running for
a while, so the next new conversation starts on it. The run in progress keeps the model it started
with, so that one answer never mixes two models. The change lasts for the session only. An
application changes the model when its user does, without starting the lamp again, which would end
everything running on the agent's desktop. The service and the key cannot be changed this way: the
relay holds them from the start of the session, and changing them needs a new session.

pi records the model with every answer, so `LampConversation.Entry.model` says which model wrote
each answer, and `LampAgentProgress.MessageFromAgentEnded.model` says it as the answer ends.

*Given up:* a model that is not in the service's list fails every run until the session is given
another one. Only pi's runs are covered: opencode keeps its own model, and a pi started by hand in
the sandbox gets the session's model only as its default. *(added on 2026-10-18; changed on
2026-10-18: the session writes pi's default too, which Genies did before)*

### The engine sets up pi's files; applications give it the model and the instructions

What pi needs from a session goes into pi's own files in the agent's home, and the engine writes
them, never an application: the session's model as pi's default in `~/.pi/agent/settings.json`,
keeping every other key, and the session's instructions in `~/.pi/agent/APPEND_SYSTEM.md`, which
pi adds to its system prompt. An application gives both to the lamp, with `CliCommand.At.withModel`
and `CliCommand.At.withInstructions` (by hand: `--model` and `--instructions-env`), and `Lamp.useModel`
later. `Harness` writes the files once the sandbox is up, before the first run starts pi, and
again for the default whenever the model changes; `PiSetupUtil` decides what goes in them.

A session without instructions leaves `APPEND_SYSTEM.md` as it is, and one without a model leaves
`settings.json` as it is. Both are in the agent's home, where the user, the agent or pi itself may
have written them, so a session that has nothing to say keeps out, even when an earlier session
wrote the file. To take instructions away, delete the file, or give a session other instructions.

The files are written without following a symbolic link anywhere in the agent's home: each
directory is opened through the previous one without following links, and the file is created
and renamed there. A link is a warning (`OIL-LAMP-012`), and the file stays unwritten. The same
now goes for oillamp's pi extensions in `~/.pi/agent/extensions`, which followed links before.
Settings that are not a JSON object are left alone, with a warning (`OIL-LAMP-013`).

The instructions reach the engine in its environment, in a variable the command line names:
`CliCommand.At.withInstructions` puts them in `OILLAMP_INSTRUCTIONS` and passes
`--instructions-env OILLAMP_INSTRUCTIONS`. `at` reads the variable before anything else and
refuses one that is not set, empty or longer than 64 KiB.

*Why the engine:* which agent runs in a lamp, and how it keeps its settings, belongs behind
`dev.lamp`. An application that wrote these files itself would have to know pi's directory, its
file names and the keys of its settings, and to be careful with links on its own, and every change
in pi's layout would reach every application. With the files the engine's, an application uses a
small, stable API, and can be tested against it: by what it hands the lamp, on the engine's
command line and in its environment, not by which files appear in the agent's home.

*Why after the sandbox is up:* the sandbox's first start copies pi's settings from the image
into the agent's home, but only where the home has no such file yet. Those settings list pi's
packages, among them the pi-edenai extension that gives pi its one provider. A `settings.json`
written before that copy would keep it from happening.

*Why the environment for the instructions:* they can run over many lines and a few kilobytes.
On the command line they would be visible to every user of the machine in `ps`, and Linux limits
one argument to 128 KiB. The engine's standard input already has a job: the session lasts while
it is open, and `leave-running` arrives on it; mixing text into it would need framing, and would
work only for an embedded engine. A file would have to be written by the application, kept until
the engine has read it, and removed afterwards, also when the application crashes. The key
already travels in the environment, which only this user can read; the instructions go the same
way, in a variable of their own, and nothing is left behind. By hand that is one shell line:
`GENIE="$(cat about.md)" oillamp at <dir> --instructions-env GENIE`.

*Given up:* someone running `oillamp at` by hand puts the instructions in a variable rather than
naming a file. A file in the agent's home that the agent replaced by a link is not written until
someone removes the link. *(added on 2026-10-18)*

### The agent schedules its own jobs by asking the host, which applies the rules

The agent's tools (`schedule_add`, `schedule_list`, `schedule_remove`, `run_history`) are a small pi
extension that sends requests over a socket to the session, never touching the schedule file,
which is outside the sandbox. The session applies the same rules to the agent as to the user, plus
limits from `[schedule]`: how many jobs, how often each may run, how far ahead, when they end, and
how many runs a day. The agent cannot change or remove the user's jobs. Its jobs always end.

*Why:* the agent must not be able to give itself unlimited work, which costs the user money, or
undo what the user set up. Keeping the rules on the host means the extension can be as simple as
possible, and changing it in the sandbox gains the agent nothing. The limits are in `oillamp.toml`,
which the agent cannot see.

*Given up:* the tools are pi's only; another harness in the sandbox gets none, although it could
speak the socket's protocol itself. *(added on 2026-09-29)*

### Applications read conversations from pi's files, and ask through the session

`Lamp.conversations` parses pi's session files in the lamp directly. Asking, continuing a
conversation, moving within it, following a run and stopping it all go through the session's one
pi (`Lamp.prompt`, `Lamp.ask`, `Lamp.cancel`).

*Why:* reading files needs no running session and no process start, so an application can list
conversations of a lamp that is not running, and read them again after every change. Everything
that makes the agent act goes through the session, so that one pi does one run at a time, and
every run is saved before and after.

*Given up:* the reader depends on pi's session file format (version 3). A change to it in a new pi
needs a change in `InternalPiSessionFileUtil`. *(added on 2026-09-30)*

A conversation's name is the one thing `Lamp` writes into these files (`Lamp.renameConversation`),
so that a conversation can be renamed without a session, and while the agent works in it. The name is
added as an entry of pi's own kind, `session_info`. pi's command for it, `set_session_name`, only
names the conversation pi has open, and pi is not to be moved to another one in the middle of a run.
*(added on 2026-12-14)*

### Files in a conversation are kept in the agent's home, and named by their content

A file a person attaches, and one the agent sends, is copied to `~/.oillamp/files/<hash>/<name>` in
the agent's home. The conversation has only its id and media type. What a program attaches
(`LampAttachment`, a path on this computer or content in memory) and what it reads back (`LampFile`, an id) are two types.

*Why:* the agent can work with the file, the lamp's snapshots and branches have it together with the
conversation, and a file sent twice takes its room once. A program never has a path of the agent's to
open: `Lamp.openFile` checks that a conversation has the file and follows no link, in one place for every
program. Two types, because one path that is sometimes the user's and sometimes the agent's would
sooner or later be opened without those checks.

*Given up:* the agent can change or delete the files, as anything in its home. A changed file no longer
matches its hash. The AG-UI server, whose clients put a file together from parts, therefore makes its
`ETag` from the content and not from the id. Files of a run that was accepted and never began stay until
someone deletes them.

The agent has two ways to bring something to a person, and they are kept apart: `send_file` puts
a file into the conversation, and `lamp show` asks the person to look at the desktop. The agent has `send_file`
only when the program that asked can take files, as it would otherwise believe the person has a file that
nobody saw. *(added on 2026-12-14)*

### Host access is judged on the host by a model with its own prompt

See [HOST-ACCESS.md](HOST-ACCESS.md). The agent gets typed tools whose implementation is on the
host. Each request is judged by a separate model call that sees the user's checker instructions,
the lamp's settings, the request and the run's activity, but never the agent's conversation. The tools are in tiers,
deterministic checks enforce the outermost one, and the feature is off by default with no
command-line switch.

*Why:* permission dialogues are for people who enjoy permission dialogues. A judgement call made
per request, bounded by checks that do not depend on the model, and off unless asked for, is the
smallest thing that can work. The threat is a prompt injection, so the judge must not share the
poisoned context, and the judge may only ever tighten what the checks allow. *(added on
2026-10-18)*

### oillamp tells the checker the lamp's settings, and the checker is the first filter when the person decides after it

Every checker call carries `lamp_settings`, written by oillamp from the lamp's `[host_access]`:
`may` and what it means, the guards in order, both allowlists, a note that oillamp checked the
paths against them, and `person_decides_after_you` for this one request. The fixed system prompt
says that when the person decides after it, the checker is the first filter: it denies only a
request that clearly breaks the person's rules, and lets every other one through to the person.
Otherwise it is the last guard, and denies what it cannot place.

*Why:* the checker instructions are the person's own words, and a person does not describe the
setup in them; an application that wrote the facts there for them only made them look like
rules, and every application would have to. The settings are oillamp's to know, and only
oillamp knows, per request, whether the person is asked next. A checker that does not know it
judges as the last guard, and in front of the person it then refuses every borderline command,
which the person never gets to see.

*Given up:* in front of the person, the checker allows more than it would alone, so the person
sees more questions. That is what asking the person is for. *(added on 2026-11-20)*

### The host tools are an MCP server in the engine, and the sandbox only registers it

The session serves the host tools as an MCP server on `sockets/host/host-access.sock`. The pi
extension registers it with `pi.registerMcpServer`, as a `socat` that copies pi's standard input
and output to the socket. The engine is the one catalogue of the tools: their names,
descriptions, argument schemas and tiers are in `HostToolKind`, and every call is held to the same
schema it was listed with. The earlier protocol, one JSON line per connection with every argument
a string, is gone rather than kept beside it. The MCP server is written by hand and speaks only
`initialize`, `ping`, `tools/list`, `tools/call` and the two notifications it needs; there is no
MCP SDK.

*Why:* MCP is how harnesses find tools they do not have built in, so the host tools work in pi as
any MCP server does, with no tool description in JavaScript to keep in step with the Java, and
another harness that speaks MCP could be pointed at the same socket. One protocol means one set
of checks to get right. The part of MCP host access needs is small, and a library would bring
more of the protocol, such as resources, than oillamp wants to serve: a resource read would be a
second way to the host's files, past the checker.

*Given up:* the host tools need a pi that registers MCP servers from extensions (1.4.0 does; an
image built with an older pi needs `oillamp update`). pi names them `mcp__oillamp__host_…`, which
is longer than before. *(added on 2026-10-26)*

### Commands on the host are one tool, `host_bash`, and the user says who allows each

`host_bash` runs a command with `bash -c` in a directory the agent names. It replaced `host_run`
and its allowlist, `host_access.executables`. It exists only with `host_access.may =
"read_change_run"`, and `host_access.guards` says who allows each command: the checker
(`"allowlists_checker"`), the checker and then the person (`"allowlists_checker_user"`), or
nobody (`"allowlists"`). A lamp whose file still says `executables`, from an older template, is
converted as it is read; see "One ladder and one chain".

*(changed on 2026-11-19: `may` and `guards` replaced `host_access.commands`)*

*Why:* the agent should be able to work on the user's machine as it would if pi ran there, and
the work of a coding agent is commands: builds, tests, git. An allowlist of program names did not
bound that: a build tool runs whatever the build says, and a list long enough to be useful is a
list of interpreters. So the bound is stated as what it is, a judgement of the whole command at
the moment it is asked for, and the user chooses whether a person confirms each one. Without that
choice, asking the person stays the safer of the ways to run commands; with the checker last, a
command needs no person, which is what makes long work on the host possible at all.

*Given up:* a command is authorised as a whole. Once it runs, what it touches is not checked again
file by file: the allowlists bound its working directory, not its effects, and a script it runs is
judged by its name and the run's recent tool calls, not its content. The checker is shown the
whole command, and a command longer than 16 KiB is refused rather than shown in part.
*(added on 2026-10-26)*

### A command on the host gets oillamp's environment, without oillamp's secrets

A command runs with the environment oillamp was started with, as one typed into the user's
terminal would, minus the variables that hold the model key, the tokens of the lamp's MCP
servers, and the text an application handed over for the checker's instructions and the agent's
instructions. `env -u` removes them before bash starts.

*Why:* a command without `PATH`, `HOME` and the user's toolchain settings could not build
anything. An MCP server's token is added by the relay on the host so that the agent never holds
it. The key is the checker's, and the checker instructions are what the checker judges by;
the agent is not the checker and must not read either.

*Given up:* anything else the user keeps in their environment, a command gets, as it would in
their terminal. The checker instructions are where to say which of those it must not print or
send. *(added on 2026-10-26)*

### One ladder and one chain: `may`, `guards` and two allowlists

What the agent may do on the host is one word, `host_access.may`: `"nothing"`, `"read"`,
`"read_change"` or `"read_change_run"`, each step allowing what the one before it does. What a
request passes first is another, `host_access.guards`, a chain always in the same order: the
allowlists, then the checker, then the person (`"allowlists"`, `"allowlists_checker"`,
`"allowlists_checker_user"`). The folders the agent may reach are two lists:
`read_allowlist`, and `change_allowlist`, whose folders it may also change and run commands in.
The text the checker judges by is `checker_instructions`. These replaced `enabled`,
`allow_additive`, `commands`, `roots`, `ask_the_user` and `requirements`.

The allowlists are checked by oillamp, before the checker, as `roots` were. With the person last
among the guards, a request outside them is asked about instead of refused, and so is every
command. `may = "read_change_run"` with `guards = "allowlists"` runs commands that nobody judges;
it is allowed, and warned about loudly (`OIL-HOSTACCESS-016`) whenever the settings are read for a
session, checked or written.

A lamp whose file still has the old keys is rewritten in the new ones the first time oillamp
reads it, without a word, keeping what it did; the user's global
`~/.config/oillamp/config.toml` is only ever converted as it is read. The mapping is in
[HOST-ACCESS.md](HOST-ACCESS.md#configuration).

*Why:* the old switches were one ladder said three ways, with the outer fence (`roots`) hidden
behind a vague name and two separate knobs for asking the person. People reading the file or a
settings page could not tell what a combination meant. One word for how far, one for who checks,
and two plainly named lists say the same with nothing to combine. Removing a key once refused
every lamp that still had it, so old files are converted rather than refused.

*Given up:* a lamp that ran commands but kept the additive tier closed has no exact equivalent; it
becomes `read_change_run`. An old lamp with `commands = "ask"` and `ask_the_user = false` is now
asked about paths outside its allowlists rather than refusing them. The user can run commands
unchecked if they insist. *(added on 2026-11-19)*

---

## Host setup

### oillamp installs its own prerequisites with apt

On a Debian or Ubuntu host, missing packages are installed with `sudo apt-get`, after showing the
list and the reason for each. `--no-install` turns this off. A missing subordinate id range is
added with `sudo usermod`. Before sudo (or pkexec) asks for a password, oillamp says what it is for
and prints the same commands for the user to run themselves.

*Why:* one command from a stock desktop to a working sandbox. Other distributions get the package
list to install themselves. *(D-17)*

### `crun` and `slirp4netns` are required host packages

*Why:* Ubuntu 24.04 installs podman with `runc`, which cannot pass the GPU render group into the
container (`--group-add keep-groups`); without `crun`, the GPU is silently never used. And rootless
podman on Ubuntu 24.04 has no network backend without `slirp4netns`, which building the image needs
even though the sandbox itself runs without a network. Both were found on the first real-hardware
run. *(added during implementation)*

---

## Code

### Java 25, one Gradle module, the engine in one package, few public types

The engine, `dev.oillamp`, exposes two types: `OilLamp` and `Machine`. The events, problems and
exit codes it speaks in are public too, in `dev.lamp`, where an application that embeds oillamp
finds them.

*Why:* the public API is the part that cannot change without breaking someone, so it is kept small.
A single package lets the compiler enforce it: package-private classes cannot be used from outside.
The tests sit in a different package and so can only use the public API. Eight Gradle modules were
planned and dropped: one ArchUnit test enforces the same rules with far less build machinery.
*(D-26)*

### Decide in pure functions, act in a few named classes

Planning is done by functions that take values and return values. Only an allowlist of classes
touches files, processes, the clock or randomness, and a test enforces it.

*Why:* the logic can be tested quickly without podman, and `--dry-run` shows exactly what a real run
would do, because both build the same plan. A future Swing interface can drive the same core.
*(programming model of the original spec)*

### Other applications embed oillamp through `dev.lamp`, with the engine in its own process

A Java application, such as the Tribalism game, uses oillamp through a second package, `dev.lamp`,
in the same jar. Its `Lamp` type starts the engine (`dev.oillamp`) as a separate Java process with
`oillamp at <dir> --embedded`, using the classpath it was itself loaded from, and talks to it:
events arrive as JSON lines on the engine's standard output, requests go to the control socket, and
commands in the sandbox run over the existing SSH relay. `dev.lamp` never imports `dev.oillamp`.

An embedded session opens no windows and waits for no terminal. It ends when the application closes
the engine's standard input, which the operating system also does when the application dies. An
application that writes `leave-running` on that input first (`Lamp.leaveRunning()`) leaves the
session running on its own, until `oillamp stop`; the engine runs under `setsid`, so the closing
of the terminal the application was started from does not end it either.

An application that opens again finds such a session with `LampClient.isRunning(dir)` and joins it
with `join()`, which runs `oillamp follow <dir> --embedded`: the same events arrive, starting with
what the session is doing now, so the application uses the lamp as if it had started it.

*Why `isRunning()` asks the control socket, not only `session.json`:* an engine that was killed
leaves its record behind, and its socket's file too. Only connecting tells a live session apart
from the files a dead one left; trusting the record had Genies fail to join such a lamp on every
Wake.

*Why leaving running is asked for, not assumed:* an application that crashes says nothing, so its
sandbox still ends with it. Only a deliberate choice, such as a user closing Genies with a genie
that should keep its schedule, leaves a sandbox running.

*Why:* the supervisor is the sandbox's proxy, relays and shutdown sequence. Inside the
application's own process, a crash of the application would cut the agent's network mid-task and
skip the cleanup. As a separate process it shuts down properly, and `oillamp status`, `shell` and
`view` work on a lamp an application started. Starting the engine from the same jar means the
application and the engine are always the same version, so nothing has to be installed.

*Given up:* a second process per lamp, and the control protocol is no longer only spoken between
two copies of the command-line tool. *(added on 2026-09-28)*

### Genies, a chat app, is built on `dev.lamp` to prove it

Genies (`src/gui`, package `dev.gui`, [GENIES.md](GENIES.md)) is a desktop chat app whose every
conversation partner is an agent in a lamp of its own. It is in this repository, as a Gradle source
set of its own, and uses oillamp only through `dev.lamp`, as any application must.

*Why:* an API that no real application uses is a guess. Building one found two gaps at once: an
application could neither show a lamp's desktop nor delete a lamp, so `Lamp.desktop()` and
`Lamp.at(dir).remove()` were added. A separate source set keeps SwingTree and FlatLaf out of the
oillamp single file.

*Given up:* the repository now holds a second program with its own dependencies.
*(added on 2026-09-28)*

### A genie's agent is the lamp's pi, reached only through the Lamp API

Genies does not run pi. It asks the lamp's session, which holds the one pi of the lamp, with
`Lamp.send`, follows the answer on the lamp's run events, stops it with `Lamp.cancel`, and reads
the conversations with `Lamp.conversations`. It gives the lamp the genie's instructions and the
model (`LampDirectory.instructions`, `LampDirectory.model`, `Lamp.useModel`), and the lamp's engine
puts them where pi reads them; Genies never writes into the genie's home itself. The
conversations are kept by pi, in the genie's home.

*Why:* a lamp has one agent, so a scheduled job and the chat can never run two pis in one home, and
every message is saved in the lamp's history like any run. Reading conversations from the lamp's
files shows them while the genie sleeps. Keeping them in the sandbox gives them one owner, and
deleting the genie deletes them.

*Given up:* each message starts a short-lived engine process, about a second before the run
begins. Only pi is supported. *(changed on 2026-09-30; before, Genies ran its own pi over ssh;
changed on 2026-10-18: before, Genies wrote pi's instructions and default model into the genie's
home itself)*

### Genies has one model, in its settings, for every genie and every conversation

The model in Genies' settings is given to every genie's lamp, which has every answer written by it,
in old conversations too. Changed while genies are awake, it reaches them when the settings are
left, through `Lamp.useModel`, without their lamps going out, but only those lit with the service
and key the settings now give. A changed place, address or key reaches an awake genie only at its
next wake, the model with it, and so does everything for a genie Genies joined when it opened,
whose service and key it cannot know. The settings say so in one line while genies are awake. The model of each answer shows only as a tooltip on the answer.

*Why:* a user who chooses a model expects their genies to answer with it, in the chat they are in.
Before, the model reached only pi's default, so an old conversation stayed on the model it began
with, even when the service had stopped accepting it. Re-lighting a lamp to apply new settings
would end whatever the genie had open on its desktop; a model can change without that, the service
and key cannot, so Genies applies the one and leaves the other for the next wake rather than
re-light a lamp by itself, even an idle one: a genie that is idle in the chat may still have a
program running on its desktop for the user. A new model is held back with a new service or key,
because the lamp's relay would send it to the old service, which may not know it, and the next
message would fail with an error that explains nothing. Which model wrote an answer matters when something
went wrong or the model changed, not while reading, so it is there on hover and nowhere else.

*Given up:* an awake genie keeps its old service and key until it sleeps and wakes. *(added on
2026-10-18)*

### Genies lights every lamp with its schedule on

Genies starts each lamp with `enableScheduling()`, so the jobs on a genie's schedule wake it while
it is awake. Its schedule page reads and changes the jobs through `LampDirectory`, awake or asleep.

*Why:* in Genies the schedule is a page of its own, and a user who adds a job there means it to run.
Asking them to also edit the lamp's `oillamp.toml` would be a step with no choice in it.

*Given up:* a genie's jobs cost model tokens whenever it is awake; a user who wants them held
pauses the schedule on its page. *(added on 2026-09-30)*

### Files pass between a genie and its user through `~/outbox` and `~/inbox`, over ssh

A genie hands over a file by putting it in `~/outbox`; the user saves it where they choose in a
file dialog. A file the user gives a genie is written to `~/inbox`. Both travel as a command's
output or input over the lamp's ssh command.

*Why:* no new mount, socket or host directory is shared with the sandbox, so the agent gains no way
to write to the host. The user decides every place a file of the agent's lands. Two plain
directories are something any agent understands from one sentence of instructions.

*Given up:* a file is copied, not shared; the user sees a change to it only by saving it again.
*(added on 2026-09-28)*

### Genies draws the desktop with a small VNC client of its own

`RfbConnection` speaks RFB 3.8 to wayvnc's Unix socket, asking for raw 32-bit pixels, and draws
them in a Swing component.

*Why:* the Java VNC libraries connect over TCP, and a TCP port on the host would expose the desktop
to every local user. Over a local socket, the raw encoding costs nothing, and without compression
the whole client is about 250 lines, tested byte by byte against a stand-in server.

*Given up:* no compressed encodings, so it is only suited to a local socket, which is the only way
it is used. *(added on 2026-09-28)*

### Libraries: Jackson 2 for TOML and JSON, Sprouts for collections, no CLI library

*Why:* Jackson 3 has no TOML module. Sprouts provides immutable collections that fit records.
picocli was dropped because the command line is small and hand-written parsing makes exit code 2
for every usage error easy to guarantee. There is no logging framework; oillamp reports through
events. *(D-19, D-20)*

### Configuration is TOML; arrays replace instead of merging

*Why:* TOML supports comments and has no YAML indentation traps. When a lamp lists network rules,
it gets exactly those rules, never a merge with the global file's rules, which nobody could reason
about. Unknown keys are errors, because a misspelled rule key would silently not apply. *(D-20)*
The exceptions are `[[skills]]`, whose entries merge by `pull_from`, and `[[network.mcp]]`, whose entries merge by name; see "`[[network.mcp]]` merges
by name across the configuration files".

### The configuration file is read by walking the parsed tree, not by binding it to classes

*Why:* walking the tree keeps the key path (`network.rules[0].cidrs`), so every error can say
exactly where it is. *(changed during implementation)*

---

## Distribution

### One self-extracting file instead of a `.deb`

`./gradlew singleFile` builds one executable: a shell script with an archive of a reduced Java
runtime and the program attached. It unpacks itself into your cache directory on first run.

*Why:* a `.deb` must be installed as root and only suits Debian-family systems. The goal was a file
you can copy to a colleague and run. The original reason for bundling a runtime, "no JDK needed on
the host", still holds. *(D-21, changed during implementation)*

### A lamp adds tools with a setup script, not with lines of a Containerfile

A lamp adds to the image with `image.extra_apt_packages` and `image.extra_setup_script`, a bash
script that runs as root in one fixed `RUN` step. What the agent's shells find set comes from
`[environment]`: `prepend_to_path` and `variables`, applied at each start without a new image.

*Why:* developers in one team use different languages, and the sandbox's root filesystem is
read-only, so the agent cannot install a toolchain itself. Raw Containerfile lines would let a
lamp change things oillamp relies on: `FROM` starts a new image, `USER` changes who later steps
run as, `ENTRYPOINT` replaces the entrypoint, and a line placed after the setuid step could make
the agent root. A script in a fixed place can do none of that, keeps working when oillamp changes
its Containerfile, and runs before the steps that make the image safe. `ENV` lines would not reach
the agent's shells anyway, because Debian's `/etc/profile` resets `PATH`; so the environment is
written into the session's files, which also means changing it needs no rebuild. `PATH` gets a
setting of its own, because replacing it would drop the sandbox's own directories, and names the
sandbox sets itself are refused rather than ignored. A failing script fails the build: a sandbox
without the tools its lamp asked for is not the sandbox that was asked for. *(added 2026-12-20)*

### Genies in oillamp's single file: `oillamp gui`

The single file holds Oillamp - GUI too, and `oillamp gui` opens it. Genies is built on oillamp's
embedding API, `dev.lamp`. The engine starts Genies by its class name, in a process of its own, on
its own Java runtime and classpath, the same way Genies starts the engine.

*Why:* both are small, and one file gives a colleague both the command and the app. The engine
still never depends on Genies' code, which `TheShapeOfTheCodeSpec` checks. The single file grew
from 42 MB to 52 MB. Genies' own packages, the AppImage, .deb, snap and flatpak, are unchanged.

### No `oillamp image` command

*Why:* the image tag is a hash of everything that goes into it, so a changed input always produces a
rebuild and an unchanged one never does. There is nothing left to manage by hand. *(changed during
implementation)*

---

## The agent's environment

### Everyday shell tools are in the base image

`ping`, `vim`, `htop`, `dig`, `tmux` and about thirty others are always installed.

*Why:* an agent that cannot inspect its own environment wastes its turns guessing. *(added during
implementation)*

### Agent harnesses are built into the image; an update must succeed or change nothing

`opencode`, `pi` (with pi's Eden AI extension) and SDKMAN are installed while the image is built.
The harnesses go into `/usr/bin`. SDKMAN and pi's settings go into `/usr/local/share/oillamp/`,
and the entrypoint copies them into the agent's home at session start.

*Why:* `/home/agent` is a bind mount, so anything the image put there would be hidden at run time,
and SDKMAN must be writable. In an ordinary build a failed install is only a warning: the desktop,
shell and SSH are the product, the harnesses are a convenience. *(added during implementation)*

`oillamp update <lamp>` is the one exception. It builds a new image for one lamp, with the tool
layer forced to run again, and every install, version check and model list download must succeed.
Only then does the lamp switch to the new image. A failure leaves the lamp on its old image.

*Why:* the user asked for new tools, so a build that quietly kept old or missing ones would be
lying. Updating the image, rather than the home, keeps the harness in the read-only image, where
the agent cannot change it. All requested tools are refreshed together, and the choice is one
revision file, rather than a lock file or a version resolver. *(added 2026-10-15)*

### Debian's updates arrive through `update --system`, not by themselves

Podman keeps an image's base and its cached layers, so without help nothing in the image ever
gets newer. `oillamp update <lamp> --system` builds the whole image again with `--pull=always
--no-cache`. A session started from an image older than 30 days warns and names that command.

*Why:* a full build takes many minutes, so oillamp never starts one without being asked. Doing
it at every start would make starting slow; doing it never would leave Firefox and openssh
without security fixes, with nobody told. A warning leaves the timing to the user. *(added
2026-10-15)*

### oillamp removes an image only when no lamp uses it

oillamp records which lamps use which image in
`~/.local/state/oillamp/which-lamps-use-which-sandbox-images.json`. After every start and update that
succeeds, it removes the recorded images whose lamps have all moved on to another image or were
deleted with `oillamp remove`. The newest always stays. An image that is not in the record
(`OIL-IMAGE-003`), or whose lamps are not where they were (`OIL-IMAGE-006`), is only reported.

*Why:* every new oillamp and every update leaves an image behind, and leaving them to the user
filled the disk of the development machine in two days. An image may be shared, so oillamp has to
know who uses it, and podman does not: a lamp has a container only while it runs.

*Why the lamps' names, not a count:* a count goes wrong with the first crash, and nothing shows that
it has. A name can be looked up, and corrected when the lamp starts elsewhere.

*Why no age limit:* a lamp and its image belong together. A lamp that was not used for months has to
start as it always did, also without a network. A rule that dropped images after 30 days was built
first, and rejected before release.

*Why a missing lamp keeps its image:* its directory may have been moved, or be on a disk that is not
attached. Deleting a lamp by hand rarely works anyway, since some files belong to the sandbox's own
users, so `oillamp remove` is the usual way, and a sure sign.

*Why a moved lamp is known by its device and inode number:* a copy has the same id. Going by the id,
starting or removing a backup copy took the image from an original that had been renamed. The price
is that a move to another disk is not recognised, so the old image stays until the user removes it.

*Why an image older than the record is not removed:* after an upgrade, or after the user deleted a
damaged record, only the lamps started since are known. Others may share the image.

*Why the cleanup runs beside the session:* it can take minutes, and until the supervisor answers,
`oillamp stop` takes a running sandbox for the remains of a crash and removes it.

*Why `oillamp remove` keeps the image:* people remove a lamp to start afresh, and the new lamp
would wait for a full build.

*Given up:* a lamp has one image. One that switches back and forth between two, because its settings
change or because two versions of oillamp start it, builds an image at every switch. An oillamp from
before the record, such as one inside another application, does not record its lamps. If such a lamp
shares an image with recorded lamps, the image may go while it still needs it. The same holds for a
copy of a lamp that has never been started, and for a lamp whose starts could not be recorded
(`OIL-IMAGE-004`). The next start then builds the image again, and `latest`
tools may be newer than before. No work is lost, only time.
*(added 2026-12-23, replacing the earlier decision to leave old images to the user)*

### The model key stays on the host; the sandbox reaches Eden AI through oillamp

The Eden AI key is never put into the sandbox: not into its environment, not into
`runtime.env`, not into any file the agent can read. Inside the sandbox, the harnesses send their
requests in plain HTTP to `http://127.0.0.1:3129/v3`, with a placeholder key. oillamp receives
each request on the host, replaces the placeholder with the real key, and sends it over HTTPS to
Eden AI's EU endpoint, `https://api.eu.edenai.run`, and nowhere else. The key comes from
`EDENAI_API_KEY` in the environment oillamp is started from, and stays in oillamp's memory.

*Why:* an agent can read everything in its sandbox, and whatever it can read, it can send
anywhere. Instructions picked up from a web page are enough to make it do so. With the key in the
sandbox, one such page could take the key away, to be used elsewhere for as long as it stays
valid. With the key on the host, the most a misled agent can do is use the model while its session
runs, through a channel oillamp sees. It also means the key, the endpoint and the model service
can change without rebuilding the image, and that every model request can be counted.

*Given up:* the harnesses speak plain HTTP inside the sandbox. That traffic never leaves the
container's loopback and the host's Unix socket, and the connection to Eden AI is HTTPS. *(added
on 2026-09-28, replacing the earlier design, in which the key was copied into the sandbox)*

### Eden AI is used only through its EU endpoint

oillamp forwards model requests to `https://api.eu.edenai.run` unless the user names another
service on the host (`model.service`, or `--model-service` and `Lamp.modelService` for one
session); nothing inside the sandbox can. With Eden AI, the harnesses offer only the models the EU
endpoint serves, and the shipped network policy refuses the global endpoint, `api.edenai.run`, for
anything in the sandbox that tries it directly (it would have no key anyway).

A service of the user's own, such as a model server on their machine, is not filtered by region:
its model list names no regions, so the filter would leave nothing, and where it runs is the
user's decision. oillamp tells the sandbox which applies, in `OILLAMP_MODEL_EU_ONLY`.

*Why:* the team requires its model traffic to stay in the EU. Holding the key on the host makes
this a property of oillamp rather than a setting inside the sandbox: a request can only be sent
with the key by oillamp, and oillamp only sends it to the EU. *(added on 2026-09-24, changed on
2026-09-28 when the key moved to the host, and again when services of the user's own were
allowed)*

### One environment for every kind of shell

oillamp writes `~/.bashrc` (once) that reads `/etc/profile.d/oillamp.sh`.

*Why:* `/etc/profile` is only read by login shells. Without the `.bashrc`, `ssh <lamp> 'command'`,
which is how scripts and agents drive the sandbox, got no proxy settings, no display and no `sdk`.
The profile script can be read more than once safely, because Debian's `/etc/profile` resets `PATH`
and a simple "already done" guard would lose entries. *(added during implementation)*

### The sandbox describes itself to the agent

`~/AGENTS.md` is rewritten each session from the live configuration. It says what persists, how to
use the desktop, that there is no DNS, what the proxy policy's default is, how a denial looks, and
what the agent cannot do.

*Why:* an agent that does not know where it is will try `sudo apt install`, conclude the network is
broken, or retry a denied request. A paragraph of accurate text prevents that. *(from the original
spec)*

## Settings change through TOML, not through a command each (2026-12-07)

`oillamp web`, `oillamp host-access`, `oillamp history <dir> autosave` and `max-growth`, and before
them `oillamp mcp`, each wrote a few keys of `oillamp.toml` with a line editor of their own. They are
gone. A setting changes the one way any setting does: `oillamp at --apply-config` or
`--apply-config-toml` as the lamp starts, or `oillamp config <dir> apply <file>` and
`apply-toml <text>` while it sleeps, which merge the same way through `TomlConfigFileWriterUtil` and
keep the user's comments. `oillamp config <dir> show-effective` reads them. An application's settings
pages send `CliCommand.Config.Apply`, which passes their keys as TOML on
standard input to `config <dir> apply -`, so that the checker's instructions never show among the
machine's processes. The earlier entries about these commands describe how they worked then.


## Agent interaction under `oillamp agent <dir>` (2026-12-07)

`prompt`, `cancel`, `conversations`, `model`, `instructions`, `schedule` and `answer` were commands
of their own, each with the lamp after it. They are now actions of `oillamp agent <dir>`, with the
lamp first and the action after it, as `oillamp history <dir>` and `oillamp config <dir>` already
were: `oillamp agent <dir> prompt "…"`, `agent <dir> schedule add`, and so on. `answer` is split
by what it answers: `agent <dir> allow "<question>"` and `deny "<question>"` for a host-access
question, and `agent <dir> tool-result <call>` for a client tool's call, whose result still comes
on standard input. The old words are refused as any unknown command, without aliases. A question
is still named by its text.

*Why:* everything that talks to the lamp's agent, or to the schedule that wakes it, is one group,
and oillamp groups commands by what they act on. The list of commands gets shorter, and each action
gets its own options and usage lines. `answer yes|no` and `answer tool` were two commands sharing a
word; `allow`, `deny` and `tool-result` say what each does. No aliases, for the reason the history
actions have none. The `Lamp` API is unchanged: it starts the engine with the new words. The
earlier entries name the commands as they were written then.

## A question is answered by its id (2026-12-07)

A question the session asks the person, a host request to allow or a port to publish, used to be
answered by its text. Two questions with the same words could not be told apart: a late answer to
one that had been answered or had timed out decided the next one with the same words, which the
person never saw. Now the supervisor gives each waiting question an id, `question-<n>` per session
(`LampId.Question`), which `HostAccessAsked` and `WebPortAsked` carry; `oillamp agent <dir> allow|deny
<question>` and `Lamp.decidePermission(LampId.Question, boolean)` name it, and an id that no longer
waits is refused. The text still keeps the same question from being asked twice at once.

## What a session opens is a setting, and an option wins over it (2026-12-22)

`[open_on_start]` says whether `oillamp at` opens the shell window, the viewer and OpenCode's web
interface. Each has a pair of options that decides otherwise for one session: `--spawn-shell` and
`--no-shell`, `--spawn-viewer` and `--no-viewer`, `--spawn-opencode-web` and `--no-opencode-web`.
Both options of a pair in one command are refused, and so is `--no-windows` with `--spawn-shell` or
`--spawn-viewer`. `--no-windows` with OpenCode starts it and prints the link without a browser. An
embedded session ignores the settings.

*Why:* a list of options in the file, such as `flags = ["--no-viewer"]`, would say a second time what
settings say, could hold options that make no sense there, such as `--dry-run`, and would replace the
user-wide list as a whole, as arrays do. Settings merge key by key. An option against a setting is no
contradiction, because the option wins; two options against each other are a mistake in one line.

`viewer.open_on_start` became `open_on_start.viewer`. `OldConfigUpgradeUtil` converts the old key, as
it does the old `[host_access]` keys. The class is a retrofit, and a future version will remove it.

## Editors reach the agent through `oillamp acp`, a program of their own (2026-12-22)

An editor starts its ACP agents itself, so the ACP server is a command, `oillamp acp <dir>`, and not a
part of the session as the AG-UI server is. It joins a session that runs already, and does not start
one. It uses only the public API, in a package of its own (`docs/ACP.md`).

Paths ACP has fields for are translated. For paths in plain text, the agent is told which directory
of the person's computer its workspace is.

*Why:* replacing paths in text would also change code, logs and quoted text that only look like
paths, and an agent that knows the difference can work out what the person means.

## What an ACP client may do is a few switches, and its MCP servers have to be named (2026-12-22)

`[acp]` restricts whether a program may connect over ACP, which conversations it sees, whether it may
send pictures and the contents of files, and whether host access may be approved there. MCP servers a client
brings are ignored, with a note to the person, unless `client_may_provide_mcp_servers` names them.
`oillamp acp` runs those itself and offers their tools through the public API's client tools.

*Why:* a filter for tool calls would come too late, since a client hears of a call after the agent made
it. The switches are where something crosses the sandbox's border. The client's MCP servers were first always
ignored, as they run on the person's computer, around the sandbox and `[host_access]`. But an IDE's own server is
how an agent learns what is open there, so a person who trusts one can say so. It is a list of names and not a
switch, so that allowing the IDE's server does not allow every other one set up in it, now or later.
They are not started in the workspace, where the agent could plant a file they load. The section says "client" as ACP does, because not only
editors speak it.

## A lamp is reached from anywhere through Hobnob, a library shared with Natter (2026-12-24)

`serve = "anywhere"` hosts with Hobnob, in one class of the AG-UI server (`MeetingPoint`), in place of
oillamp's own code around Iroh and Tor. It gives Hobnob the lamp's key, two listeners on this machine and the
path of the Tor program, and writes what Hobnob reports about its two ways to the log.

*Why:* the two ends of a connection have to agree in every detail, and oillamp and Natter each had their
own half of it, which had to be changed and tested together. Now there is one implementation with
specifications of its own, which also covers what neither half did, such as a Tor relay that does not
answer. What oillamp's specifications still describe is what a person sees of a lamp.

The protocol stayed the same, `lamp-agui/1` with plain HTTP inside, so the addresses, links and QR codes
people have go on working, and so do versions of Natter from before.

The server for the slow way has a listener of its own, as before. Hobnob could bring both ways to one, but then ten
unknown tokens from somebody on the slow way, where nobody can be told apart, would also hold back the
programs on this machine, which come from `127.0.0.1` too.

Hobnob comes from its releases on GitHub, which have a jar for each processor that oillamp runs on. The build knows
their checksums, and refuses any other file. They are not in this repository, as each version would add 16 MB to it for ever.
Iroh and JNA are inside, with native code for that processor only. The ordinary library of Iroh
carries it for four platforms, of which a computer needs one, and made every download that much larger. A build takes the jar for the processor it is made on, as it does with Tor.
