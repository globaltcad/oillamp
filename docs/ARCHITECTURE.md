# How oillamp works

This document describes the running application: its moving parts, where its state lives, what
happens in which order, and how each tool is configured. It is for the people who maintain
oillamp. For a shorter overview, see the [drawing on the website](https://globaltcad.github.io/oillamp/#map).

It assumes you know what the tools are: containers, rootless podman, uid maps, Unix sockets,
Wayland, VNC. If you don't, read [TECH-STACK.md](TECH-STACK.md) first. The reasons behind the
design are in [DECISIONS.md](DECISIONS.md), and what has been verified and what is missing is in
[STATUS.md](STATUS.md).

File names without a directory are in `src/main/java/dev/oillamp/`. Image files are under
`src/main/resources/image/`.

---

## Contents

1. [Vocabulary](#vocabulary)
2. [The moving parts](#the-moving-parts)
3. [Where state lives](#where-state-lives)
4. [How oillamp changes state](#how-oillamp-changes-state)
5. [What happens when you run `oillamp at`](#what-happens-when-you-run-oillamp-at)
6. [The container](#the-container)
7. [The running session](#the-running-session)
8. [The network](#the-network)
9. [Desktop, viewer, recording and GPU](#desktop-viewer-recording-and-gpu)
10. [How each tool is configured](#how-each-tool-is-configured)
11. [How the Java code is organised](#how-the-java-code-is-organised)
12. [Packaging](#packaging)
13. [Configuration reference](#configuration-reference)
14. [Problem codes and exit codes](#problem-codes-and-exit-codes)

---

## Vocabulary

These words have one meaning each, in the code and in the documents.

| Word | Meaning |
|---|---|
| **host** | The computer oillamp runs on: your laptop. |
| **sandbox** | The container oillamp starts for the agent. "Container" and "sandbox" mean the same thing here. |
| **lamp** | One directory on the host that holds everything about one sandbox: configuration, state and the agent's files. You pick the path. |
| **agent id** | Eight random characters from `a`–`z` and `2`–`7`, made when a lamp is created and never changed. The container name, hostname and some directory names come from it. Example: `v4elchzj`. |
| **agent directory** | `<lamp>/agent-lamp-<agent id>/`, attached to the container as `/home/agent`. The only part of the lamp the agent can change freely. |
| **state directory** | `<lamp>/.oillamp/`: oillamp's own files (identity, keys, sockets, recordings, logs). |
| **agent user** | The container user `agent`, uid 1000. It is *your* user on the host. Runs the shell and everything the agent starts. |
| **infra user** | The container user `lamp`, uid 1001. On the host it is a subordinate id that owns nothing. Runs the compositor, the VNC server, the recorder and the network bridges. |
| **session** | One run of `oillamp at`, from start to shutdown. Its **session id** is the UTC start time, such as `20260923-085055`. |
| **supervisor** | The `oillamp at` process while a session runs. It stays in the foreground of the terminal you started it in. |
| **primary shell** | The SSH connection from the terminal window oillamp opens. When it connects, the session is up. |
| **extra shell** | A shell opened with `oillamp shell <dir>`. |
| **relay** | A place on the host, a Unix socket or a port on 127.0.0.1, that forwards each connection into a Unix socket inside the sandbox. It admits either one connection or any number. Used for SSH and for published web servers. |
| **control socket** | A Unix socket the supervisor listens on, so that `oillamp stop`, `status`, `view`, `shell`, `follow` and the actions of `oillamp agent <dir>` can talk to a running session. |
| **egress proxy** | The HTTP proxy inside oillamp that is the sandbox's only way out. "Egress" means outbound. |
| **forward** | A fixed tunnel from a port inside the sandbox to one address you configured. Not subject to the proxy's rules. |
| **runtime directory** | `$XDG_RUNTIME_DIR/oillamp/<agent id>/`, usually `/run/user/<uid>/oillamp/<agent id>/`. Short socket paths, in memory. |
| **phase** | One stage of starting up: host, lamp, image and sandbox, session. |
| **plan**, **step** | A step describes one change oillamp intends to make, such as "create this directory with mode 0700". A plan is a list of steps. |
| **problem** | oillamp's structured error: a code, what happened, why it matters, evidence, and fixes. |
| **spike** | A test that runs real podman to confirm an assumption about a third-party tool. |
| **snapshot** | The agent directory, `oillamp.toml` and the schedule as they were at one moment, kept in the lamp's history. One git commit. |
| **history** | `<lamp>/.oillamp/history/`: a git repository holding a lamp's snapshots, on one or more branches. |
| **branch** | One alternative state of a lamp: a line of snapshots in its history, each naming the one before it, kept as a git branch. The first is `main`. The lamp is on one branch at a time, the **current branch**, named by the history's `HEAD`; every save goes to it. A branch's **newest snapshot** is the last one saved on it, the one a switch brings the lamp to. A snapshot is *on* a branch when it is that branch's newest snapshot or comes before it in its line, so the snapshots from before a branch was started are on both branches. |
| **harness** | The agent program a session holds and prompts: pi, in RPC mode, started over ssh by the supervisor. One per session. |
| **run** | One time the harness is woken with a prompt, by a job or by `oillamp agent <dir> prompt`. Named `run-<n>`, counted per lamp. |
| **job** | An entry on a lamp's schedule: a prompt, and a cron expression or a single time. Named `job-<n>`. Added by the user or by the agent. |
| **schedule** | `<lamp>/.oillamp/schedule.json`: a lamp's jobs. Jobs only run while a session runs, and only with `schedule.enabled` on or the session started with `--enable-scheduling`. |

---

## The moving parts

oillamp is a Java program, a handful of shell scripts, and about twenty third-party tools. This
table lists every part that runs, what it is written in, where it runs and as whom.

| Part | Kind | Runs where, as whom | Job |
|---|---|---|---|
| `oillamp` launcher (`src/packaging/launcher.sh`) | POSIX shell | host, you | Unpacks the bundled Java runtime once, then `exec`s it. |
| oillamp (`dev.oillamp`) | Java 27 | host, you | Checks the host, prepares the lamp, builds the image, starts the container, supervises the session, **is** the network proxy. |
| `podman`, `crun` | third-party | host, you | Build the image, run the container, `podman unshare` for infra-owned files. |
| `apt-get`, `dnf`, `zypper` or `pacman`, and `usermod`, via `sudo` (or `pkexec` without a terminal) | third-party | host, root | Install missing host packages and add subordinate ids. Only with your consent. |
| `ssh-keygen` | third-party | host, you | Makes the lamp's client and host keys. |
| your terminal emulator + `ssh` + `socat` | third-party | host, you | The shell window. `ssh` reaches the sandbox through `socat` and a Unix socket. |
| `vncviewer` (TigerVNC) | third-party | host, you | The desktop viewer window. |
| `entrypoint` (`rootfs/usr/local/lib/oillamp/`) | bash | container, root (pid 1) | Prepares the container, starts every process below with no capabilities, reports ready, watches them, stops them. |
| `sway` + `Xwayland` | third-party | container, infra user | The headless desktop, with X11 on display `:0`. |
| `swaybg` | third-party | container, infra user | Draws the wallpaper. |
| `wayvnc` | third-party | container, infra user | Serves the desktop over VNC on a Unix socket. |
| `wf-recorder` | third-party | container, infra user | Records the desktop, if recording is on. |
| `socat` bridges | third-party | container, infra user | `127.0.0.1:3128` → proxy socket, one per forward, and one per published web port. |
| `socat` + `sshd -i` | third-party | container, agent user | The SSH listener; one `sshd` per connection. |
| `dbus-daemon` | third-party | container, agent user | The session bus GUI applications expect. |
| `/etc/profile.d/oillamp.sh` | bash | container, agent user | The environment of every shell: proxy, display, library paths, SDKMAN, prompt, banner. |
| `lamp` (`rootfs/usr/local/bin/`) | bash | container, agent user | The desktop helper: screenshot, click, type, key, wait-stable, show, dock; and `lamp search`, `lamp fetch`. |
| SearXNG (`/opt/searxng`) | third-party, Python | container, agent user | The meta search engine behind `lamp search`, started by the first search, on a Unix socket. See [WEB-SEARCH.md](WEB-SEARCH.md). |
| `lamp-fetch` (`rootfs/usr/local/lib/oillamp/`) | Python 3, standard library | container, agent user | `lamp fetch`: starts a headless Firefox with a temporary profile for one page, drives it over Marionette, prints the page as Markdown. See [WEB-SEARCH.md](WEB-SEARCH.md). |
| `lamp-pointer` (`rootfs/usr/local/lib/oillamp/`) | Python 3, standard library | container, agent user | Sends mouse events through the VNC socket for `lamp click` and friends, and reads the desktop's size for `lamp info`. |
| `lamp-dock` (`rootfs/usr/local/lib/oillamp/`) | Python 3, GTK 3, gtk-layer-shell | container, agent user | The dock at the bottom of the desktop: a terminal, Firefox where installed, and the agent's buttons from `~/.config/lamp/dock.json`. |
| `keep-windows-on-screen` (`rootfs/usr/local/lib/oillamp/`) | Python 3, standard library | container, infra user | With floating windows, moves windows back onto the desktop when it gets smaller, and back where they were when it grows. |
| `install-*.sh`, `write-opencode-config.mjs` (`build/`) | bash, Node.js | container, root, **while the image is built** | Install Node.js, SDKMAN, SearXNG, pi, opencode, and write opencode's config. |
| pi, opencode, Firefox, the JDK, … | third-party | container, agent user | What the agent uses. oillamp starts only two of them itself: pi, to answer a prompt or a job, and opencode's web interface, when `open_on_start.opencode_web` or `--spawn-opencode-web` asks for it. |

And the whole picture, while a session runs:

```mermaid
flowchart LR
    subgraph HOST["Host (your desktop session)"]
        direction TB
        launch["launching terminal"]
        subgraph SUP["oillamp supervisor (Java)"]
            direction TB
            loop["event loop + SessionMachine"]
            relays["SSH relays<br/>run/ssh-primary.sock<br/>run/ssh.sock"]
            control["control socket<br/>run/control.sock"]
            egress["egress proxy<br/>sockets/host/proxy.sock<br/>sockets/host/fwd-*.sock"]
            watch["sandbox watcher"]
        end
        termwin["shell window<br/>ssh + socat"]
        viewer["viewer window<br/>vncviewer"]
        other["oillamp stop / status /<br/>view / shell"]
    end
    subgraph C["Container oillamp-(id) · no network · read-only"]
        direction TB
        ep["entrypoint (pid 1, root)"]
        subgraph INFRA["as infra user"]
            sway["sway + Xwayland"]
            wayvnc["wayvnc<br/>sockets/infra/vnc.sock"]
            rec["wf-recorder"]
            bridge["socat 127.0.0.1:3128"]
        end
        subgraph AGENT["as agent user"]
            sshd["socat sockets/agent/ssh.sock<br/>→ sshd -i → bash"]
            apps["harness, browser, GUI apps"]
        end
    end
    launch --- SUP
    termwin -->|ssh| relays -->|ssh.sock| sshd
    viewer -->|vnc.sock| wayvnc --> sway
    apps -->|Wayland / X11| sway
    apps -->|HTTP_PROXY| bridge -->|proxy.sock| egress --> internet(("internet"))
    other --> control
    watch -.->|podman inspect,<br/>connect to sockets| C
    ep -.->|starts, watches| INFRA
    ep -.->|starts| AGENT
```

Every arrow that crosses between host and container is a Unix domain socket in a bind-mounted
directory. There is no network interface in the container. The only TCP ports on the host are
those of published web servers (see "Published web servers"), on 127.0.0.1 only.

---

## Where state lives

oillamp decides with **values** (immutable records, persistent collections, no `null`) and keeps
its state in a small number of **places**. A value never changes; a place is somewhere whose
content changes over time: a file, a socket, a container, a field. Every place has one job and a
known lifetime:

| Place | Written by | Read by | Lifetime |
|---|---|---|---|
| `<lamp>/oillamp.toml` | you; written by `TomlConfigFileWriterUtil` if missing, with every setting documented | every command that reads configuration | until `oillamp remove` |
| `<lamp>/.oillamp/lamp.json` | `LampPlanUtil` (identity); `Supervisor` (`lastSessionAt`) | every command that names the lamp | until `oillamp remove` |
| `<lamp>/.oillamp/lock` | `LampLock`; the kernel holds the lock | `CommandExecutionUtil.at` | the lock ends with the process, however it ends |
| `<lamp>/.oillamp/session.json` | `Supervisor`, after its sockets are bound | `CommandExecutionUtil.at` on a busy lamp | deleted at shutdown; a killed supervisor leaves it |
| `<lamp>/.oillamp/keys/`, `ssh_config`, `known_hosts` | `LampPlanUtil` (keys once, the rest every start) | the shell window, `oillamp shell` | until `oillamp remove` |
| `<lamp>/.oillamp/session/` | `LampPlanUtil.planSession`, every start | the entrypoint, sshd, every shell | rewritten each session |
| `<lamp>/.oillamp/image/context/` | `SandboxImageFilesUtil`, before a build | `podman build` | overwritten at the next build |
| `<lamp>/.oillamp/sockets/*/` | the proxy (host); wayvnc and the ssh listener (container) | relays, viewer, socat | files outlive their servers; deleted before the next session |
| `<lamp>/.oillamp/recordings/` | wf-recorder | you, the agent (read only) | until retention deletes them |
| `<lamp>/.oillamp/logs/network-<session>.jsonl` | the egress proxy | you | until you delete them |
| `<lamp>/.oillamp/history/` | `History`: saves, branch operations and retention | history commands, the session and git by hand | bounded by the first snapshot's size plus `[history].max_growth_gb`; branch tips and active bases survive |
| `<lamp>/.oillamp/schedule.json` | `ScheduleBook`, for `oillamp agent <dir> schedule`, for the session as runs start or are missed, for the agent's requests, and for `oillamp history <dir>` `restore`, `switch` and `reset` | `oillamp agent <dir> schedule`, the session every 30 s, every save | until `oillamp remove`; every snapshot holds a copy |
| `<lamp>/.oillamp/agent-runs` | `AgentRunner`, as a run of the agent's own jobs begins | the session, when one of the agent's jobs comes due | until `oillamp remove`; holds the last 24 hours only; in no snapshot |
| `<lamp>/.oillamp/one-time-runs` | `AgentRunner`, as the run of a job that runs once begins | the session, when such a job comes due | until `oillamp remove`; holds the newest 1000; in no snapshot |
| `<lamp>/.oillamp/handover/` | a program using `dev.lamp`, with what it attaches from memory | the session, as it accepts the prompt | deleted when the engine has answered, and at the next session's start; in no snapshot |
| `<lamp>/.oillamp/schedule.lock` | `ScheduleBook`; held for the moment one change takes | every other change | the lock ends with the process |
| `<lamp>/.oillamp/history.lock` | `History`; the kernel holds the lock while one save, restore, switch, reset, or start or deletion of a branch runs | every other one of them, which waits for it | the lock ends with the process |
| `<lamp>/.oillamp/history-read.lock` | `History`; shared by every read of the history, held alone only while a prune deletes | a prune's sweep, which waits for reads in progress | the lock ends with the process |
| `<lamp>/agent-lamp-<id>/` | the agent; `LampPlanUtil` writes `AGENTS.md`, `.bashrc`, `.pi/agent/extensions/oillamp-conversations.js`, `.pi/agent/extensions/oillamp-background.js`, with the schedule on `.pi/agent/extensions/oillamp-schedule.js`, and with host access on,
`.pi/agent/extensions/oillamp-host-access.js`, and while `agent_tools.max_parallel_subagents` is above 0, `.pi/agent/extensions/oillamp-subagents.js`; once the sandbox is up, `Harness` writes the session's instructions to `.pi/agent/APPEND_SYSTEM.md` and its model into `.pi/agent/settings.json` | the agent, you | until `oillamp remove` |
| `$XDG_RUNTIME_DIR/oillamp/<id>/sockets` (a symlink) | `LampPlanUtil.planSkeleton`, every start | every host-side socket path | in memory: gone at reboot, made again next start |
| `$XDG_RUNTIME_DIR/oillamp/<id>/run/*.sock` | `Supervisor` (relays, control socket) | `oillamp stop/status/view/shell`, the shell window | deleted at shutdown; a killed supervisor leaves them |
| `~/.config/oillamp/config.toml` | you (optional) | every command that reads configuration | until you delete it |
| `~/.cache/oillamp/<version>-<fingerprint>/` | the launcher, on first run | the launcher | until you delete it |
| `~/.local/state/oillamp/which-lamps-use-which-sandbox-images.json`, `which-lamps-use-which-sandbox-images.lock` (`$XDG_STATE_HOME` instead of `~/.local/state` if set) | `ImageBook`, at every start, update and removal of a lamp | the same | until you delete it; oillamp then starts a new record |
| podman: image `localhost/oillamp/sandbox:<tag>` | `podman build` | `podman run` | until no lamp needs it (`ImageBook`), or removed by hand |
| podman: container `oillamp-<id>` and its labels | `podman run` | `list`, `remove`, `stop`, the sandbox watcher | removed at shutdown; a killed supervisor leaves it running |
| `/run`, `/tmp` in the container | the entrypoint and its processes | the container's processes | until the container stops |
| `Supervisor.state` (in memory) | the event loop only | the watcher, the control socket, the shutdown thread, the JVM hook | until the process exits |
| the launching terminal | `ConsoleRenderer` | you | the only record of a session; no session log is written |

Two things surprise people. Part of a lamp's state is **outside the lamp**, in the runtime
directory, so that nothing attached to the container can reach it. And the supervisor writes **no
session log**: what it reports exists only in the terminal it runs in, apart from the network log.

### The lamp directory on disk

```
<lamp>/
├── oillamp.toml                 your configuration                      you, 0600
├── README.txt                   a note to whoever finds this directory  you, 0644
├── .oillamp/                    oillamp's state                          you, 0700
│   ├── lamp.json                identity: schema version, agent id, dates
│   ├── lock                     locked by the supervisor while a session runs
│   ├── session.json             present while a session runs (informational)
│   ├── keys/                    client_ed25519(.pub), host_ed25519(.pub)  0700
│   ├── ssh_config               used by the shell window and `oillamp shell`
│   ├── known_hosts              pins the sandbox's host key
│   ├── session/                 rewritten each session; attached read-only at /oillamp/session
│   │   ├── runtime.env          settings the entrypoint and every shell read
│   │   ├── authorized_keys      the client public key
│   │   ├── ssh_host_ed25519_key a copy of the host key for sshd (0600)
│   │   ├── agent-guide.md       the same text as ~/AGENTS.md
│   │   ├── gitconfig            the name and email on the agent's commits
│   │   └── skills/              the skills pulled from the [[skills]] repositories, one directory each
│   ├── skill-repositories/      those repositories as last pulled, bare; never attached
│   ├── image/context/           the image build files, extracted from the jar before a build
│   ├── sockets/                 not attached itself; each directory below is, on its own
│   │   ├── host/                you;        proxy.sock, model.sock, fwd-*.sock, schedule.sock,
│   │   │                        background.sock, desktop.sock,
│   │   │                        host-access.sock (only while host access is on);
│   │   │                        read-only in the container
│   │   ├── infra/               infra user; vnc.sock, ready.json, web-*.sock
│   │   └── agent/               you;        ssh.sock
│   ├── recordings/              infra user; <session>.mkv; attached at /oillamp/recordings
│   ├── logs/                    network-<session>.jsonl, host-access-<session>.jsonl
│   ├── history/                 the lamp's snapshots, a bare git repository; never attached
│   │   ├── HEAD                 the current branch, as `ref: refs/heads/<name>`
│   │   ├── refs/heads/<name>    each branch's newest snapshot
│   │   └── objects/             every snapshot's files, trees and commits, one file each
│   ├── history.lock             locked while the history is written
│   ├── history-read.lock        shared while the history is read; alone while a prune deletes
│   ├── schedule.json            the jobs that wake the agent; never attached; in every snapshot
│   ├── agent-runs               when the agent's own jobs ran, over the last day; in no snapshot
│   ├── one-time-runs           the jobs that run once and have; in no snapshot
│   ├── handover/                what a program attaches from memory, until the session has copied it
│   └── schedule.lock            locked while the schedule is changed
└── agent-lamp-<agent id>/       attached read-write at /home/agent
    ├── AGENTS.md                rewritten each session
    ├── .bashrc                  written once, then left alone
    ├── .pi/agent/               pi's own directory; the sandbox's first start copies pi's
    │   │                        settings and packages in from the image, where missing
    │   ├── settings.json        pi's settings; with --model, the session writes its model as
    │   │                        defaultProvider and defaultModel, keeping the rest; each
    │   │                        session adds ~/.genie/skills and /oillamp/session/skills to
    │   │                        skills, where missing
    │   ├── APPEND_SYSTEM.md     added to pi's system prompt; with instructions, the session
    │   │                        writes them, replacing what was there
    │   └── extensions/
    │       ├── oillamp-conversations.js   moving within a conversation and steering message ids;
    │       │                              written each session
    │       ├── oillamp-background.js      the background task tools; written each session
    │       ├── oillamp-schedule.js        the scheduling tools; written each session while the
    │       │                              schedule is on
    │       ├── oillamp-subagents.js       the spawn_agents tool; written each session while
    │       │                              agent_tools.max_parallel_subagents is above 0
    │       └── oillamp-host-access.js     the host tools; written each session while host
    │                                      access is on
    ├── .genie/                  the agent's own place, for what it keeps for itself; made
    │   │                        each session where missing, never through a link
    │   ├── HANDOVER.md          its notes between runs, and the index of its knowledge base;
    │   │                        written by the agent. A lamp from before .genie may still
    │   │                        have them in workspace/NOTES.md, read while this is missing
    │   ├── knowledge/           its knowledge base, Markdown files it writes and maintains
    │   ├── skills/              skills it writes for itself, which pi's settings and the
    │   │                        image's opencode.json list
    │   └── worktrees/           git worktrees of the repositories in workspace/
    ├── workspace/
    ├── libs/                    on LD_LIBRARY_PATH, and so on java.library.path
    └── screenshots/
```

The paths come from `LampLayout`. Why it is laid out like this:

- **`oillamp.toml` is outside the agent directory.** It holds the network policy, and the agent
  must not be able to change the rules that restrict it. Keys and logs are outside for the same
  reason.
- **`.oillamp/` is mode 0700**, so no other user on the host can reach the sockets inside it. That
  lets the proxy socket itself be 0666, so the infra user's socat can connect.
- **`sockets/infra/` and `recordings/` belong to the infra user.** `LampPlanUtil` hands them over
  with `podman unshare chown 1001:1001`. The agent (uid 1000, no capabilities) cannot write,
  delete or replace anything there. It can *read* recordings, on purpose: you need to read them,
  and to the infra user you and the agent are the same kind of outsider.
- **A lamp cannot be deleted with `rm -rf`**, because those infra-owned files belong to a
  subordinate id. `oillamp remove` deletes them with `podman unshare rm -rf`.
- The name **`agent-lamp-<id>`** means a copied agent directory is never mistaken for a lamp.
- **oillamp never follows a link inside the agent directory.** The agent can change anything
  there, and on the host it runs as you, so a directory it replaced with a symbolic link could
  lead oillamp's writes anywhere you can write. The files oillamp writes under `.pi/` go through
  `FilesystemUtil.writeInAgentHome`, which opens each directory on the way without following a
  link (Java's `SecureDirectoryStream`, `openat` with `O_NOFOLLOW` underneath), creates the file
  in the last one and renames it into place there. A link is reported as a warning
  (`OIL-LAMP-012`) and the file is left unwritten; the session goes on. `AGENTS.md` and `.bashrc`
  sit directly in the agent directory, which the agent cannot replace, and are renamed into
  place, which replaces a link rather than follow it.

### The history

**Unchanged files are not read again.** A save writes `history/file-stats`: for each file it
stored, its size, time of modification, inode, device and the time its inode last changed
(`unix:ctime`), with the blob it became, as git's index does. The next save takes that blob for a
file whose five are the same, without reading the file, so a save of a large home costs a listing
and a stat per file, and reading only what changed. A file is remembered only if both its times
are more than `FileStats.SETTLED` (3 s) older than the save's start, which is read from the
filesystem's own clock by making a file in `history/objects`; a change in the same tick of a
coarse clock, or one that sets the time of modification back (`cp -p`, `tar`), still gives it
another `ctime`. A save that only compares (a reset without `--yes`) reads the stats but does not
write them, since the blobs it named are not stored. A prune's sweep has the stats forget the
blobs it is about to delete before it deletes any, so a blob the stats name is always there. A
missing or damaged file counts as empty: the save then reads everything.

**Retention.** Every new commit applies `[history].max_growth_gb` (default 2, zero disables it).
This is extra space beyond the compressed objects of the first snapshot, measured once in
`history/initial-bytes`; adopting an existing history measures its oldest root snapshot. The
allowance is fixed even if that snapshot is later removed. Sizes count unique compressed object
file lengths, not the home, filesystem allocation blocks, or metadata files. All branches share
one target. Every branch tip survives, even if their combined objects exceed the target.

The snapshots saved longest ago are removed first, on whichever branch they are, not those with
the fewest before them: a branch started at an old snapshot holds new work. A snapshot counts as
no older than its parent, so a clock set back cannot make a cut leave a retained snapshot that no
branch leads to. Git's `history/shallow` lists retained commits at
which traversal stops. Commit ids and trees stay unchanged; when the fork goes, branches become
disconnected but their homes still restore normally. Shared objects are counted once. Reachability
incoming-edge counts in the object graph determine what can go, without storing each snapshot's
full descendant set. Unreferenced loose objects and abandoned `incoming-*.tmp` writes are swept.
Additional git refs, reflogs and packed objects refuse pruning rather than risk their contents.

After a save, all of this happens only once the files in `history/objects` are together larger than
the limit. Until then the save adds up their sizes and reads no snapshot, since reading them all
takes longer than the save itself for a large home; what no snapshot holds is swept by the first
prune after that, or by `oillamp history <dir> prune --yes`.

Readers do not wait for the history lock, which a save of a large home holds for minutes: a save
only adds files and moves a branch last. They hold a share of `history-read.lock` instead, and
only a prune's sweep takes it alone, cutting ancestry and deleting objects once reads in progress
are done. A running agent pins its starting snapshot in `active-base`;
its path from the branch tip remains protected until the run finishes. Startup clears a pin left
by a dead session; stopped saves and explicit pruning ignore stale pins too. Restore and switch
protect snapshots used within their locked operation. Invalid current configuration does not
prevent recovery: restore and switch warn and skip retention when policy validation fails.
Pruning records discarded run numbers and the last day's agent runs in `pruned-runs`, outside
restored snapshots, before publishing boundaries. Objects, refs, accounting and boundaries are
forced to disk before deletion, including existing metadata when adopting an older history.
Boundary publication is atomic. Interruption leaves valid history and possibly excess garbage.
Failure of this maintenance reports a warning without undoing a successful save.
Partial sweep failures still report the cut and actual reclaimed bytes. Cleanup events are
delivered after releasing the history lock so listeners can refresh history synchronously.

`HistoryPruned` carries removed snapshots with their previous branch membership, retained boundary
ids, bytes reclaimed, bytes remaining and the target. Over-budget protected states are reported
with that event too. `history prune` previews without writing; `--yes` applies it while stopped.
`max_growth_gb` under `[history]` is a setting like any other: `config show-effective` reports it,
in the `LampConfig` it answers an application with, and `config apply` writes it, refused while a session runs.
Run change summaries whose starting snapshot is gone explicitly report that changes are unavailable.

A lamp keeps snapshots of itself in `.oillamp/history/`, a git repository. A snapshot is one
commit, and its tree mirrors the lamp:

```
agent-lamp-<agent id>/     the whole agent directory, nested .git directories included
oillamp.toml
.oillamp/schedule.json     the jobs, whether the schedule is paused, the next job's number
.oillamp-modes             the exact permissions git cannot hold
```

The container's root filesystem is read-only and made new each session, so the agent directory is
everything the sandbox keeps. Of `.oillamp/`, only `schedule.json` is saved. The rest holds keys,
sockets and logs, and some of it belongs to the infra user, which the host user cannot even read.

**What a snapshot holds** is the lamp as it was: the agent's home, the configuration, and the jobs.
The schedule is part of it because a job belongs to the state it was written for. A job the agent
added for work it later did, or that a restore undid, would otherwise wake it for work that no
longer exists. A lamp that has no schedule file is saved with an empty schedule's file, so every
snapshot made now holds one, and a snapshot without one was made by an older oillamp. The file is
read while `ScheduleBook` holds `.oillamp/schedule.lock`, so a save never stores a change half made.

**How it is written.** `History` writes git's objects itself; it does not run `git`. That is for
two reasons. `git add` stores a directory that contains its own `.git` as a bare pointer to a
commit and leaves out its files. `git checkout` and `git archive` refuse any path through `.git`.
The agent clones projects into its home, so with git's own commands a restore would lose exactly
the work it is for. The object format is simple, and `GitObjectUtil` holds all of it as pure functions:

- a **blob** is one file's content, and is compressed with zlib into
  `objects/<first 2 hex digits>/<other 38>`, named by the SHA-1 of its content;
- a **tree** is one directory: sorted names, each with a mode (file, executable, link or
  directory) and the name of a blob or tree;
- a **commit** names the top tree and the commit before it, and holds a message.

git itself still reads the result: `git --git-dir=<lamp>/.oillamp/history log` lists the snapshots,
`git branch` the branches.
git only knows "executable or not", so the other permissions, such as 0600 on a private key or 0555
on a read-only directory, go in `.oillamp-modes`: one `<octal> <path>` per path that differs from
git's defaults (0644, 0755 for executables and directories), each ended by a NUL byte, because a
name may contain a line break.

**Saving** walks the agent directory without following links, stores each file that is not stored
yet, adds `oillamp.toml` and the schedule, builds the trees, and compares the top tree with the
newest commit of the current branch. If they are equal, nothing changed and no commit is made; a
change to the schedule alone, such as a new job, is a change. Otherwise it writes a commit and moves
the current branch to it, last. Every object goes to a temporary file first and is renamed into place, so a save that
is cut short leaves the history as it was, plus some objects nothing refers to. Unreadable files
are left out and reported (`OIL-HISTORY-004`). So are files that keep changing while they are read.
Sockets, pipes and devices are skipped without a word.

**Restoring** takes the lamp's lock (so no session can run), finds the snapshot on the current
branch, saves first (a "safety save"), then
compares the target snapshot's trees with the safety save's, directory by directory. A directory
whose tree is the same in both is skipped whole, which is why restoring a large home takes about a
second. Everything else is deleted and rewritten, then the permissions from `.oillamp-modes` are
applied, directories last and deepest first. The schedule comes back whole, under the schedule's
lock: every job, the user's and the agent's, each one's enabled flag and last run, whether the
schedule is paused, and the number the next job gets. A job added after the target snapshot is
gone. A snapshot from before snapshots held the schedule says nothing about the jobs, so restoring
it leaves the schedule as it is. Finally a commit records the restore, with the target's tree, or,
for such an older target, the target's tree with the schedule the lamp kept. Its saves also apply
retention, protecting the target and safety snapshot during the operation. A snapshot that only other branches hold is refused (`OIL-HISTORY-008`),
with how to reach it: start a branch at it, and switch to that. A restore never puts another
branch's state on top of this one's.

**Branches.** A lamp keeps several alternative states as branches: the agent may try a Rust rewrite
on one while the original stays on another. Each branch has its own home, `oillamp.toml` and jobs,
because every snapshot holds all three. A branch is what git makes of it: a file
`refs/heads/<name>` naming the branch's newest commit, written to a temporary file and renamed,
like everything else. `HEAD` names the current branch, `ref: refs/heads/<name>`; a lamp saved
before branches existed has exactly `HEAD` and `refs/heads/main`, which is the branch `main`, so it
needs no change. `History` also reads a branch from `packed-refs`, where `git pack-refs` or `git gc`
moves them, and deletes a branch from there too. A name is lowercase letters, digits, `-`, `_` and
`.`, begins with a letter or a digit, is at most 64 characters, and neither holds `..` nor ends in
`.` or `.lock` (`LampId.Branch`, which checks it as it is made); lowercase only, so that no two
branches differ by case alone on a file system that cannot tell them apart. Names that break the
rule are refused as a usage error, before the lamp is looked at.

- **`branch <name> [<snapshot>]`** writes the new branch's file, naming the snapshot, which may be
  on any branch, or the current branch's newest. That is all, so it works while a session runs, and
  the lamp stays on its branch. A name the history has already is refused (`OIL-HISTORY-010`).
- **`switch <name>`** takes the lamp's lock, as a restore does, and saves first on the current
  branch, as a `before-switch` save, if anything changed since that branch's newest snapshot. It
  then brings the agent directory, `oillamp.toml` and the schedule to the target branch's newest
  snapshot with the restore's machinery, which skips every directory that is the same in both, and
  last points `HEAD` at the target. It makes no commit on the target. A target from before
  snapshots held the schedule keeps the schedule the lamp has, as a restore does. Switching to the
  current branch changes nothing. If the files cannot all be written, `HEAD` is not moved, and the
  safety save is the way back (`OIL-HISTORY-006`).
- **`reset <snapshot> [--yes]`** is `git reset --hard`: it takes the lamp's lock, finds the
  snapshot on the current branch (another branch's is refused, `OIL-HISTORY-008`), stores the lamp
  as it is to compare it with the newest snapshot, brings the files back to the target, and moves the
  branch back to it, with the same check as a save that nobody moved it meanwhile. Nothing is saved
  first. The snapshots after the target are no longer on the branch, and changes not yet saved are
  gone. Without `--yes` it only names the files' objects, writing nothing, and reports how many
  snapshots would leave the branch and whether there are unsaved changes (`ResetPlanned`), and
  exits with `USAGE`, as `remove` does; when nothing would be lost it exits with `SUCCESS`.
- **`branch --delete <name> [--yes]`** removes the branch's line from `packed-refs`, then its
  file. The current branch is refused (`OIL-HISTORY-011`). Without `--yes` it reports how many
  snapshots are on that branch and on no other (`BranchDeletePlanned`) and exits with `USAGE`.

**What is reachable.** `oillamp history <dir>`, a restore, the wake prompt and `run_history` follow
the current branch from its newest commit, parent by parent. `list --all` and `branches` follow every
branch. `list --all` lists each commit once, with the branches it is on, newest first; of two saved
in the same second, the one with more commits before it comes first, since a commit always comes
after its parent. `branch <name> <snapshot>` accepts any snapshot on any branch. Run numbers count
every branch's commits; `schedule.max_agent_runs_per_day` counts them too, and `.oillamp/agent-runs`.

**Unreachable objects.** Reset and branch deletion leave commits no branch reaches. Enabled
retention reclaims them on the next save or explicit cleanup. A snapshot can be named through
Oillamp only while some branch reaches it within the retained shallow boundaries.

**What made each snapshot** is in its commit message:

```
startup save

Oillamp-Save: startup
Oillamp-Session: 20260929-181200
```

| Kind | Made by |
|---|---|
| `startup` | `CommandExecutionUtil.at`, after taking the lock and before the sandbox starts, with `autosave.startup` on |
| `shutdown` | `Supervisor.shutDown`, after the container is removed, also after Ctrl-C, with `autosave.shutdown` on |
| `running` | `oillamp history <dir> save` while a session runs; a program may have been writing |
| `idle` | `oillamp history <dir> save` while no session runs |
| `before-restore` | `oillamp history <dir> restore`, just before it changes anything |
| `restore` | `oillamp history <dir> restore`, recording which snapshot it went back to |
| `before-switch` | `oillamp history <dir> switch`, on the branch it leaves, just before it changes anything, if anything changed |
| `before-run` | `AgentRunner`, just before the agent is woken for a job, if anything changed since the last snapshot, which is always so, because the job was just marked as run in the schedule. Before a question too, with `autosave.chat_quiet_minutes = 0` |
| `run` | `AgentRunner`, as a job's run ends, always, even when nothing changed: its message holds the agent's last message. As a question's run ends too, with `autosave.chat_quiet_minutes = 0` |
| `chat` | `AgentRunner`, for the questions answered since the last snapshot, together: on the `oillamp-runs` thread once no run has begun for `autosave.chat_quiet_minutes`, or just before a job's run begins, or as the session ends. Always, even when nothing changed, so that its `Oillamp-Run`, the last question's, is counted |

A run's snapshots carry more trailers: `Oillamp-Run` (`run-12`; what the next run's number is
counted from, see "Runs and the schedule"), and on the `run` snapshot
`Oillamp-Job`, `Oillamp-Author` (`user` or `agent`: who added the job), `Oillamp-Outcome`
(`finished`, `failed`, `timed out`, `interrupted`, `cancelled`), `Oillamp-Conversation` (the id of
the pi conversation the run had, when it got that far) and `Oillamp-Base` (the snapshot the lamp was
in as the run began, so that what the run changed can be listed). `LampSave` carries the
job, outcome and conversation, so an application can list past runs from `history`. What a run
changed is listed from the agent directory and `oillamp.toml` only; the schedule changes with every
run of a job, and is not a file of the agent's. Trailers are read only from a
message's last paragraph, and only when every line in it is one: the agent's own words are in the
message, and a line in them that looks like a trailer must not count.

oillamp reads only what it writes: one file per object. `git gc` would pack them into a single
file, which oillamp cannot read, so the repository's config sets `gc.auto = 0` to keep git from
doing that by itself.

### Why sockets have two paths

Linux limits a Unix socket path to 107 bytes, and a lamp can be anywhere. So every socket the host
binds or connects to is addressed through the short runtime directory:

```
$XDG_RUNTIME_DIR/oillamp/<agent id>/
├── sockets -> <lamp>/.oillamp/sockets    a symlink
└── run/                                  host-only sockets, never attached to the container
    ├── control.sock
    ├── ssh-primary.sock
    └── ssh.sock
```

The `run/` sockets are outside the lamp on purpose: the container cannot see them, so the agent
cannot take the primary SSH slot or send commands to the supervisor.

### `lamp.json`

```json
{
  "schemaVersion": 1,
  "agentId": "v4elchzj",
  "createdAt": "2026-09-22T14:15:03Z",
  "createdBy": "oillamp 0.8.0",
  "lastSessionAt": "2026-09-22T16:40:10Z"
}
```

A lamp with a higher `schemaVersion` than this build understands is refused (`OIL-LAMP-004`).
There is no migration code yet, because there has only been version 1.

---

## How oillamp changes state

There are exactly two ways oillamp changes a place, and both keep deciding apart from doing.

### While starting: probe, plan, run

Each startup phase reads places into a record of **facts**, turns the facts into a **plan** with a
pure function, and hands the plan to `StepRunnerUtil`, the only class that carries out steps.

```mermaid
flowchart LR
    P1[("places<br/>/etc/os-release, podman info,<br/>the lamp, oillamp.toml")] -->|probe| F["facts<br/>HostFacts, LampState, LampConfig"]
    F -->|"pure planner<br/>(no files, processes, clock)"| PL["plan<br/>CreateDirectory, WriteFile,<br/>InstallPackages, RunContainer, …"]
    PL -->|StepRunner| P2[("places<br/>the lamp, the runtime directory,<br/>podman, host packages")]
    PL -->|--dry-run| OUT["printed, nothing changed"]
```

Because a plan is data, `--dry-run` prints the real plan, not a separate preview that could drift
from what really happens. `StepRunnerUtil` skips a step that is already done (a file written "only if
absent" that exists, a key that exists) and reports it as skipped, and it stops at the first
failed step.

### While running: events, one state machine, one writer

During a session, everything that happens becomes an **event** value on one queue: a shell
connecting, the container stopping, Ctrl-C, `oillamp stop`, or a `Tick` every second. One thread
takes events one at a time and calls `SessionMachine.step(state, event, now)`, a pure function that
returns the next state and a list of **actions**. The supervisor stores the state in its one field
and performs the actions.

```mermaid
flowchart LR
    src["watcher · relays · control socket ·<br/>JVM hook · timer"] -->|SessionEvent| Q[["event queue"]]
    Q --> L["event loop (one thread)"]
    L -->|state, event, now| SM["SessionMachine.step<br/>(pure)"]
    SM -->|new state + actions| L
    L -->|stores| ST[("Supervisor.state")]
    L -->|performs| ACT["open window · report ·<br/>close shells · shut down"]
```

The one place that changes during a session has exactly one writer.

### Three rules that follow

- **Ask the place that knows.** oillamp does not keep copies of facts that live elsewhere:

  | Question | Answered by |
  |---|---|
  | Is a session running on this lamp? | the lock on `.oillamp/lock`, not `session.json` |
  | Which sandboxes are running? | podman, by container label; oillamp keeps no list |
  | Is the image up to date? | whether podman has the tag computed from today's inputs |
  | Is the desktop up? | connecting to its socket, not checking the file exists |
  | What is the session doing? | the supervisor, through its control socket |

- **Clean up at the next start, not only at the last stop.** A process can die without running
  its shutdown. So every start deletes stale socket files and `ready.json`, removes a leftover
  container with the lamp's name, and removes a stale `session.json`. `oillamp stop` does the same
  for a supervisor that died.
- **One id, many names.** The container name, runtime directory and ssh alias all come from the
  agent id, and nothing checks the id is unique. A lamp copied with `cp -a` has the same id as the
  original, so starting both at once would remove the original's container as "left over". This
  is an open question in STATUS.md.

---

## What happens when you run `oillamp at`

```mermaid
sequenceDiagram
    autonumber
    actor You
    participant O as oillamp (CommandExecutionUtil.at)
    participant H as Host checks
    participant L as LampDirSetupUtil
    participant S as SandboxPhase
    participant P as podman
    participant E as entrypoint (in container)
    participant V as Supervisor
    participant W as shell + viewer windows

    You->>O: oillamp at ~/lamps/first
    O->>H: probe host
    O->>O: validate lamp path and take .oillamp/lock (except dry run)
    O->>L: classify lamp and load effective configuration
    O->>H: plan and run permitted host fixes
    H-->>O: packages installed, host probed again
    O->>L: decide GPU and prepare the lamp
    L-->>O: skeleton + session files written
    Note over O: --dry-run stops here
    O->>O: startup save, if on and anything changed
    O->>S: image and container
    S->>P: podman build (only if tag missing)
    S->>P: podman rm -f leftover, podman run
    P->>E: start pid 1
    E->>E: sway, wayvnc, recorder, bridges, sshd
    E-->>S: ready.json (this session's id)
    S->>E: connect to vnc.sock and ssh.sock
    O->>V: run session
    V->>V: bind relays, control socket, proxy, then write session.json
    V->>W: open viewer, open shell window
    W->>V: primary SSH connection arrives
    Note over V: Running, until Ctrl-C, closed terminal or oillamp stop
    V->>P: podman stop, podman rm
    V->>V: shutdown save, if on and anything changed
    V-->>O: exit status
    O->>O: release lock
```

The same, step by step:

1. **`OilLamp.main`** builds a real `Machine` and calls `OilLamp.run(argv)`. `run` catches any
   unexpected exception and reports it as `OIL-INTERNAL-001`, so you never see a raw stack trace.
2. **`CommandExecutionUtil.execute`** has `CliCommandParserUtil.parse` read the command line by hand (no
   library) into a `CliCommand`, a sealed interface with one record per command, and calls the
   method for that command. `CliCommand` is public, in its own package `dev.cli`, with `LampId`;
   reading text into it, the usage text and the errors worded with `ProblemCatalogUtil` stay in
   the engine, in `CliCommandParserUtil`. `CliCommand.arguments()` is the way back, from a command
   to the words `oillamp` is called with, and `Reading_A_Command_Line_Spec` keeps the two each
   other's inverse. The commands of a scope, such as `agent`, `history` and `config`, are
   records of a sealed sub-interface that names the lamp, such as `CliCommand.History.Save`. A
   command the Lamp API sends too is a `CliCommand.Answered<R>`, `R` being what the API's method
   returns, or `CliCommand.Done` when it returns nothing. A flag that changes the answer, such as
   `--yes`, picks a record of its own, such as `CliCommand.History.Reset.Yes`. A command record
   holds what is asked: its arguments, its options with a value as `Optional` fields, and its
   on/off switches as a `ValueSet` of its own `Flag` enum, named as they are typed, such as
   `CliCommand.At.Flag.NO_VIEWER`. How the terminal shows things (`--verbose`, `--debug`,
   `--embedded`) is no command's business: `CliCommandParserUtil.parse` returns it beside the command, in
   `Parsed(command, presentation)`.
   Ids and times are read into their types here, such as `LampId.Run` and an `Instant` for
   `schedule add --at "in 2h"`, so that an id or a time oillamp cannot read is a usage mistake.
   A snapshot and a conversation are typed as people name them, by a beginning of the id, a
   `LampId.Save.Partial` or `LampId.Conversation.Partial`, which the lamp's history or files
   resolve; Lamp reports every id whole, as a `Full`, and takes either kind back.
   Every usage mistake exits with code 2.
3. **Host phase (`CommandExecutionUtil`).**
    - `HostProbeUtil.probe` collects `HostFacts`: the distribution, your user and groups, the graphical
     session, which required packages are installed, your subordinate id ranges, podman's version
     and runtime, whether `podman unshare true` works, terminal emulators on `PATH`, GPU render
     nodes, CPU count, how to run a command as root (`RootAccess`), and the filesystem type of the lamp path.
    - Before applying host fixes, oillamp validates the lamp location, takes `.oillamp/lock`
      (except in a dry run), and loads the settings that decide whether installation is allowed.
      A busy lamp returns `OIL-LOCK-001` and exit code 4. The OS releases the lock when the process dies.
    - `HostPlanUtil.plan` turns the facts into steps (install packages, add a subordinate id range,
     `podman system migrate`) or problems.
   - After running the steps, the host is **probed again** and planned again in strict mode. The
     first probe ran before podman existed, so its answers about podman meant nothing.
4. **Lamp phase (`LampDirSetupUtil`).**
   - Resolves the path (following symlinks) and refuses dangerous ones (`LampLocationUtil`): `/`, your
     home directory itself, system directories such as `/etc`.
   - Refuses network and FAT filesystems, which cannot hold Unix sockets.
   - `LampDirectoryUtil` decides what the directory is: missing, empty, an existing lamp, someone
     else's files, or damaged.
   - Loads the configuration (`ConfigLoadingUtil`), decides on the GPU (`DesktopRendererUtil.decide`) and prints a
     summary.
   - `LampPlanUtil.planSkeleton` plans the directory tree, identity file, SSH keys, ownership
     changes, recording retention and the runtime directory. `StepRunnerUtil` runs it.
   - `LampPlanUtil.planSession` then plans the per-session files: `runtime.env`, the agent guide,
     the agent's git identity (`AgentGitConfigUtil`), `authorized_keys`, `ssh_config`, `known_hosts`. It is a second plan because it needs the
     public keys the first one generated.
5. **`--dry-run` stops here**, after also planning the image and container steps, so the full
   `podman run` command is printed. A dry run takes no lock and changes nothing.
6. **Startup save.** With `autosave.startup` on, the lamp is saved if anything changed since its last
   snapshot (a startup save). A save that fails is a warning, and the session starts anyway.
7. **Image and sandbox phase (`SandboxPhase`).**
   - Computes the image tag. If podman does not have it, extracts the image files from the jar and
     runs `podman build`, showing its output on the activity line.
   - Removes a leftover container with the same name, deletes the previous session's socket files,
     runs `podman run`, waits for `ready.json` carrying **this** session's id, then connects to
     the VNC and SSH sockets to prove they answer.
8. **Supervisor (`Supervisor.run`)** binds the relays, the control socket and the egress proxy,
   writes `session.json`, opens the two windows, and waits until the session ends. On the way out
   it runs the shutdown sequence. `CommandExecutionUtil.at` then releases the lock.

Until the supervisor is up, `CommandExecutionUtil.at` holds a JVM shutdown hook of its own: a Ctrl-C while the
image builds, or a start that fails, removes the container this run started. The supervisor's hook
replaces it once the session is up.

The other commands reuse these parts. `doctor` runs the host phase as a dry run with installing
forbidden. `view`, `shell`, `stop`, `status` and `follow` send one request to the control socket. `remove`
and `recordings --prune` build a plan and run it with `StepRunnerUtil`. `list` asks podman for
containers labelled `oillamp.agent-id`. `save`, `history` and `restore` use `History` directly
and talk to no session; `save` and `restore` try the lamp's lock only to find out whether a
session is running.

---

## The container

### The image

Everything that goes into the image is under `src/main/resources/image/`:

| Path | Kind | Purpose |
|---|---|---|
| `Containerfile` | build recipe | Debian 13 "trixie", everyday shell tools, the desktop stack, developer tools (JDK, Node.js, Python, Firefox), the two users, then the files from `rootfs/`. |
| `build/install-node.sh` | bash | Installs Node.js from NodeSource (Debian's is too old for the harnesses). |
| `build/install-sdkman.sh` | bash | Installs SDKMAN into `/usr/local/share/oillamp/sdkman`, with its questions turned off. |
| `build/install-searxng.sh` | bash | Installs SearXNG, at the commit `SEARXNG_COMMIT` pins, into `/opt/searxng` with a virtualenv of its own, for `lamp search`. A failure leaves the image without search. |
| `build/install-agent-tools.sh` | bash | Installs bundled harnesses with npm and pi's initial extension into `/usr/local/share/oillamp/pi`. Ordinary builds tolerate failures; explicit updates require success. |
| `build/write-opencode-config.mjs` | Node.js | Writes `/usr/local/share/oillamp/opencode/opencode.json`: Eden AI through its EU endpoint, with the models that endpoint lists. |
| `rootfs/usr/local/lib/oillamp/entrypoint` | bash | The container's first process. |
| `rootfs/usr/local/lib/oillamp/lamp-pointer` | Python | Mouse input through VNC, for `lamp`. |
| `rootfs/usr/local/lib/oillamp/lamp-dock` | Python | The dock at the bottom of the desktop. |
| `rootfs/usr/local/bin/lamp` | bash | The agent's desktop helper. |
| `rootfs/etc/profile.d/oillamp.sh` | bash | The environment of every shell, including the harnesses' model address and placeholder key. |
| `rootfs/etc/oillamp/sshd_config` | config | sshd: key login only, every kind of forwarding off. |
| `rootfs/etc/oillamp/sway/config` | config | The compositor: includes, window frames, no key binding that runs a command. |
| `rootfs/etc/xdg/foot/foot.ini` | config | The in-sandbox terminal's font and colours. |
| `rootfs/etc/ssh/ssh_config.d/50-oillamp-proxy.conf` | config | Sends outbound SSH (`git@github.com:…`) through the egress proxy. |
| `rootfs/etc/searxng/settings.yml` | config | SearXNG for one local user: a Unix socket, JSON output, no limiter, no plugins, a short list of engines, every request through the egress proxy. |
| `rootfs/usr/local/lib/oillamp/lamp-fetch` | Python | `lamp fetch`: a page as Markdown, through a headless Firefox. |
| `rootfs/usr/local/lib/oillamp/lamp-fetch-prefs.js` | config | The `user.js` of `lamp fetch`'s Firefox: the proxy by hand, none of Firefox's own background requests, no images. |
| `rootfs/usr/share/oillamp/wallpaper.svg`, `.png` | image | The desktop background, `display.wallpaper = "lamp"`. After editing the SVG, render it with `inkscape wallpaper.svg --export-type=png --export-filename=wallpaper.png`. |
| `rootfs/usr/share/oillamp/wallpaper-waves.svg`, `.png` | image | The "waves" wallpaper, for `waves`, `waves-light` and `waves-dark` alike: light and shadow only, partly transparent, so it takes on the background colour. Rendered the same way; its lettering is Noto Serif Display Bold, which must be installed where it is rendered. Give inkscape absolute paths: the snap resolves relative ones from your home, and cannot write to `/tmp`. |

At build time Gradle writes a `MANIFEST` listing every file with its mode (`755` or `644`), so that
`SandboxImageFilesUtil` can find the files inside the jar and extract them with the right permissions. An
entrypoint extracted without its executable bit would make the container die at once.

**The image tag is a hash of its inputs.** `SandboxImageFilesUtil.hashOf` computes SHA-256 over every
image file (path, mode and contents) and every build argument (`BASE_IMAGE`, `JDK_PACKAGE`,
`NODE_MAJOR`, `EXTRA_APT_PACKAGES`, `EXTRA_SETUP_SCRIPT`, `AGENT_TOOLS`, and after an update `AGENT_TOOLS_REVISION`). The tag is `localhost/oillamp/sandbox:<first 16 hex digits>`. Lamps with
identical inputs share an image. An image is removed once no lamp needs it; see
"Removing old images" below.

**A lamp's own tools.** A lamp adds to the image with `image.extra_apt_packages` (Debian
packages, installed with the toolchain) and `image.extra_setup_script` (a bash script). The
script is a build argument, not lines of a Containerfile: the Containerfile runs it with `bash
-euxo pipefail` as root, in a `RUN` step of its own, declared after the harness step and before
the steps that create the two users, copy `rootfs/` and remove every setuid bit. So it cannot
change the base, the user later steps run as, or the entrypoint, and whatever it installs is
stripped of setuid bits like the rest. A failing script fails the build, and the step prints
`oillamp: image.extra_setup_script failed with exit code <n>`, which `ProblemCatalogUtil.podmanFailed`
turns into a problem that names the setting. The step runs again with every `oillamp update`,
because it comes after the harness step. The script cannot install into `/home/agent`, which the
bind mount hides at run time.

What the agent's shells find set comes from `[environment]`, at each start, without a new image:
`environment.variables` are written into `.oillamp/session/environment.env`, which only
`/etc/profile.d/oillamp.sh` sources, never the entrypoint (as root, it would otherwise run with a
lamp's `LD_PRELOAD` or `BASH_ENV`). The profile sources it before setting its own variables, and
`ConfigLoadingUtil` refuses the names the sandbox sets itself (`LampTomlConfig.Environment.isReserved`):
`PATH`, the proxy variables in either case, the display, `OILLAMP_…`, `EDENAI_…`, `XDG_…` and
more. `environment.prepend_to_path` travels as `OILLAMP_PREPEND_TO_PATH` in `runtime.env`; the
profile puts its directories in front of `PATH`, the first first, behind `~/.local/bin` and
SDKMAN's candidates. The directories may hold no character the shell would split or expand.

**Updating the agent tools.** `oillamp update <lamp>` (`CommandExecutionUtil.update`) builds an
image and starts nothing. In order:

1. It reads the lamp's configuration, and takes the lamp's lock, so it cannot run beside a
   session. A dry run takes no lock.
2. It makes a new revision: the lamp's id and the time in milliseconds, such as
   `k3v7x2ab-1790000000000`. The revision becomes the build argument `AGENT_TOOLS_REVISION`.
   That argument is declared just before the harness layer in the Containerfile, so podman runs
   that layer again and reuses the ones before it.
3. It also passes `AGENT_TOOLS_STRICT=true`, to this build only. In this mode
   `install-agent-tools.sh` and `write-opencode-config.mjs` fail the build when an install, a
   version check or the model list download fails. Without it they only warn. Strict mode is not
   part of the hash, so a later start computes the same tag without it. A start that must build
   the image again (because `image.extra_apt_packages` changed, say) therefore still only warns.
4. Only after the build succeeds does it write the revision to `.oillamp/image/tools-revision`.
   `SandboxPhase` reads that file at every start and passes it as the same build argument, so
   the start computes the updated image's tag and finds it.
5. It records that the lamp uses the new image, and removes the images no lamp needs any more; see
   below. An earlier update's image contains the lamp's id, so no other lamp uses it, and it is
   removed even if the oillamp that built it kept no record, as long as the settings and oillamp's
   image files are still those it was built with.

With `--system`, the build also gets `--pull=always --no-cache` (`Step.BuildImage.fromScratch`),
so podman fetches the newest base image and runs every layer again.

At every start from an existing image, `SandboxPhase` asks `podman image inspect` when the image
was built. Older than 30 days (`SandboxPhase.OLD_IMAGE`), it warns with `OIL-IMAGE-002` and names
`oillamp update <lamp> --system`. The session starts anyway.

**Removing old images.** `ImageBook` keeps
`~/.local/state/oillamp/which-lamps-use-which-sandbox-images.json`: each image, and the lamps that
use it, by directory and id. `ImageUses` holds the rules and is pure.

1. Before it looks for its image, a start or an update calls `ImageBook.reserve`, which records the
   lamp under that image. The image it used before stays recorded too, in case the start fails. If
   podman already has an image that is not recorded, lamps started by an older oillamp, or before
   the record was deleted, may use it as well. It is marked `otherLampsMayUseIt`, and never removed
   automatically. The image of an `oillamp update` is not marked, since it was made for one lamp.
2. Once the sandbox runs, or the update is built, it calls `ImageBook.settle`. The lamp now counts
   for this image only. What it recorded in another directory goes too if that was the same
   directory, by its device and inode number, so a moved lamp does not count twice. The lamp's id
   would not do, because a copy has the same one, and must not take the image from the original. A
   lamp moved to another file system gets new numbers, so its old entry stays, and is reported.
   Then `ImageUses.unneeded` names the images to remove: those no lamp is recorded for, except the
   newest image and the marked ones.
3. `podman image rm`, without `--force`, removes them. Podman refuses (exit code 2) while a
   container uses the image, which then stays recorded for a later try.

A start does this on a thread of its own beside the session, because removing an image or waiting for
the lock can take a while. When the session ends first, it waits up to 10 seconds for the thread. A
cleanup that is cut off is continued by the next start.

`oillamp remove` calls `ImageBook.forget`, which takes the lamp out and removes no image. Every
change and removal happens under the lock `which-lamps-use-which-sandbox-images.lock`, so an image
is not removed between another process's successful `reserve` and its `podman run`. A process waits
up to 30 seconds for the lock, once per command. Trouble with the file is a warning
(`OIL-IMAGE-004`): the lamp starts, and no image is removed.

If podman has oillamp images that are not recorded, or that are marked and have no recorded lamp left,
a start or an update that built an image warns with `OIL-IMAGE-003` and lists them. If none of the
lamps recorded for any other image is where it was, it warns with `OIL-IMAGE-006`, and keeps the image. A dry run records, removes and warns about nothing.

The agent's home is not read or changed, apart from a check for `~/.local/bin/opencode` and
`~/.local/bin/pi`. Copies there come first on `PATH`, so update warns about them.

The Containerfile has a `WITH_TOOLCHAIN` argument (default `true`). When `false`, the JDK, browser,
Node.js and agent tools are skipped. oillamp always builds with the default; the spikes use `false`
to build faster. At the end of the build, the setuid and setgid bits are removed from every file.

### The `podman run` command

`SandboxPhase.containerArgv` builds it; `oillamp at <dir> --dry-run --verbose` prints it.

```
podman run --detach --name oillamp-<id>
    --network=none                         no network interface except loopback
    --read-only                            the image's filesystem cannot be changed
    --user 0:0                             start as container root (the entrypoint needs it)
    --userns=keep-id:uid=1000,gid=1000     your user becomes container uid 1000
    --tmpfs /run:rw,mode=755               writable scratch space in memory
    --tmpfs /tmp:rw,mode=1777
    --memory 16g --cpus <n> --pids-limit 8192
    --label oillamp.agent-id=<id> --label oillamp.lamp=<lamp path> --label oillamp.session=<session>
    --volume <lamp>/.oillamp/session:/oillamp/session:ro
    --volume <lamp>/.oillamp/sockets/host:/oillamp/sockets/host:ro
    --volume <lamp>/.oillamp/sockets/agent:/oillamp/sockets/agent
    --volume <lamp>/.oillamp/sockets/infra:/oillamp/sockets/infra
    --volume <lamp>/.oillamp/recordings:/oillamp/recordings
    --volume <lamp>/agent-lamp-<id>:/home/agent
    [--device /dev/dri/renderD128 --group-add keep-groups]    only when the GPU is used
    localhost/oillamp/sandbox:<tag>
```

- **The three socket directories are attached one by one, never their parent.** The agent runs as
  your uid, and `sockets/` belongs to you. If the parent were attached, the agent could move the
  infra user's `infra/` aside and serve its own desktop to your viewer. A directory that is itself
  a mount point cannot be moved from inside. `oillamp at` also refuses a lamp in which one of
  these directories is a symbolic link. `host/` is read-only because the sandbox only connects to
  the sockets in it.
- **Capabilities are not dropped by a podman flag.** Container root keeps podman's default set, to
  create directories and switch users. The entrypoint starts every long-running process with
  `setpriv --inh-caps=-all --ambient-caps=-all --bounding-set=-all`.
- **There is no `--init` and no `no-new-privileges`.** The entrypoint is process 1. Instead of
  `no-new-privileges`, the image has no setuid programs.
- **The labels** let `list`, `stop` and `remove` find containers without a registry of their own.
  `oillamp.lamp` lets `remove` find a running container even when `lamp.json` is already gone.

### The entrypoint, step by step

`/usr/local/lib/oillamp/entrypoint` is a bash script running as container root:

1. Reads `/oillamp/session/runtime.env` and checks the required settings. A missing file stops the
   container with exit code 70, and a missing required setting with bash's own exit code 1; either
   way the reason is the last line of the container's log.
2. Deletes `vnc.sock`, `ready.json`, `ssh.sock` and every `web-*.sock` from the previous session.
   The socket directories outlive the container, and wayvnc cannot bind a path that already exists.
3. Creates `/run/lamp` (infra user, 0711), `/run/lamp/private` (0700), `/run/agent` (agent, 0700)
   and cache directories. Writes sway's screen size to `/run/lamp/output.conf` and the window
   layout to `/run/lamp/windows.conf`, and the wallpaper to `/run/lamp/wallpaper.conf`. Creates `/tmp/.X11-unix` as root with mode 1777.
4. Copies pi's configuration and SDKMAN from `/usr/local/share/oillamp/` into the agent's home, as
   the agent user, never over anything already there. Failure never stops the container.
5. Starts **sway** as the infra user and waits up to 20 s for `/run/lamp/wayland-1`. If the GPU
   renderer (`gles2`) fails, it retries once with `pixman` and records `gpu_fallback: true`.
6. Makes the Wayland socket connectable (0666) so the agent's applications can draw; sway's control
   socket stays 0700. Opens X11 display `:0` to the agent: makes `/tmp/.X11-unix/X0` connectable
   and runs `xhost +si:localuser:agent` as the infra user. A failure here is logged but does not
   stop the sandbox.
7. With floating windows, starts **keep-windows-on-screen** as the infra user. It is not watched:
   if it stops, only a desktop that gets smaller can leave a window out of reach. Then starts
   **wayvnc** as the infra user on `/oillamp/sockets/infra/vnc.sock`, with its control socket in
   `/run/lamp/private`, and with `--disable-resizing` when recording is on.
8. If recording is on, starts **wf-recorder** as the infra user, writing
   `/oillamp/recordings/<session>.mkv`.
9. Starts the **network bridges** as the infra user: socat on `127.0.0.1:3128` to the proxy
   socket, on `127.0.0.1:3129` to the model relay's socket, and one per forward. And the other way
   round, one per published web port: socat on `sockets/infra/web-<name>.sock` (0666) to
   `127.0.0.1:<port>`. The web bridges are not critical (see step 12).
10. Starts, as the agent user, a **D-Bus session bus**, the **SSH listener** (socat on
    `/oillamp/sockets/agent/ssh.sock`, running `sshd -i` per connection) and the **dock**. The
    dock runs as the agent because its buttons run commands the agent wrote. A loop starts it
    again 5 s after it stops, unless it exits with 78, which it does when its GTK packages or
    sway's layer for panels are missing.
11. Waits until the VNC and SSH sockets **accept a connection** (not just exist), then writes
    `ready.json` as the infra user:
    `{"renderer":"pixman","gpu_fallback":false,"width":1920,"height":1080,"session":"<id>"}`.
12. Supervises. If sway, wayvnc, the proxy or model bridge, a forward's bridge or the recorder
    exits, it stops everything and exits with code 70. D-Bus, the SSH listener, the dock,
    keep-windows-on-screen and the web bridges are not watched this way; a web bridge that stops
    leaves a line in the container's log, and the session goes on without that link.
13. On SIGTERM or SIGINT (from `podman stop`), sends SIGINT to wf-recorder so the `.mkv` is
    finished, waits up to 10 s, stops the rest, and exits 0.

Every process is started by the `drop` function. It uses `setpriv` to switch user and remove
capabilities, sets `HOME` and the XDG directories for that user (`setpriv` does not), sets the
umask, and prefixes each output line with a tag such as `[sway]`. In GPU mode it uses
`--keep-groups` instead of `--init-groups`, so the host's `render` group survives the switch.

### The two users inside

| | agent | lamp (infra user) |
|---|---|---|
| uid inside | 1000 | 1001 |
| uid on the host | yours | a subordinate id, such as 166536 |
| home | `/home/agent` (the agent directory) | `/var/lib/lamp` |
| runs | sshd per connection, the shell, D-Bus, the dock, everything the agent starts | sway, Xwayland, swaybg, wayvnc, wf-recorder, socat bridges, keep-windows-on-screen |
| can reach | the Wayland and X11 display sockets, the VNC socket, its home, `/tmp`, the proxy port | its own sockets and files |

The agent cannot signal the infra processes (different uid, no capabilities), cannot connect to
sway's or wayvnc's control sockets (0700, owned by `lamp`), and cannot write the recordings.
STATUS.md records these checks on real hardware.

---

## The running session

### The state machine

A session's rules live in `SessionMachine.step`, a pure function. `Supervisor` performs the actions
it returns and turns what happens into new events.

```mermaid
stateDiagram-v2
    [*] --> Starting
    Starting --> AwaitingTerminal: ContainerReady / open viewer and terminal
    Starting --> ShuttingDown: ContainerExited, Interrupted, StopRequested
    AwaitingTerminal --> Running: PrimaryConnected
    AwaitingTerminal --> ShuttingDown: Tick after terminal timeout (OIL-TERM-002)
    Running --> Running: Primary/Shell connected or disconnected
    AwaitingTerminal --> ShuttingDown: Interrupted, StopRequested, ContainerExited
    Running --> ShuttingDown: Interrupted, StopRequested, ContainerExited
    ShuttingDown --> Stopped: ShutdownCompleted
    Stopped --> [*]
```

| State | Meaning |
|---|---|
| `Starting` | The container has been started; its readiness has not been processed yet. |
| `AwaitingTerminal` | The sandbox answered on both sockets and the windows were asked to open. Nobody is connected yet. |
| `Running` | The primary shell has connected or no startup shell was requested. Counts extra shells. |
| `ShuttingDown` | The shutdown sequence is running. Events other than `ShutdownCompleted` are ignored. |
| `Stopped` | Final. Holds the exit code. |

| In state | Event | Goes to | Actions |
|---|---|---|---|
| Starting | `ContainerReady`, with a startup shell | AwaitingTerminal | announce, open viewer (unless disabled), open terminal |
| Starting | `ContainerReady`, without a startup shell | Running | announce, open viewer if requested |
| Starting | `ContainerExited` | ShuttingDown (startup failed) | report, shut down |
| AwaitingTerminal | `PrimaryConnected` | Running | announce |
| AwaitingTerminal | `Tick` after the terminal timeout | ShuttingDown (startup failed, `OIL-TERM-002`) | report, shut down |
| Running | `PrimaryDisconnected` | Running (shell window closed) | say how to open another shell |
| Running | `ShellConnected` / `ShellDisconnected` | Running (count ±1) | announce |
| any live state | `Interrupted` (Ctrl-C, SIGTERM, SIGHUP from closing the launching terminal) | ShuttingDown | close extra shells, shut down |
| any live state | `StopRequested` (`oillamp stop`) | ShuttingDown | close extra shells, shut down |
| AwaitingTerminal, Running | `ContainerExited` | ShuttingDown (container died) | close extra shells, shut down |
| any live state | `ActionFailed` for the terminal | ShuttingDown (startup failed) | report, shut down |
| any live state | `ActionFailed` for the viewer | unchanged | warning |
| ShuttingDown | `ShutdownCompleted` | Stopped | report cleanup problems, exit |

**An embedded session** (`oillamp at <dir> --embedded`) is one an application started, not a
person. It opens no windows and goes straight to `Running`, so the terminal timeout never applies.
Its standard output carries every event as one line of JSON (`LampEvent.toJson()`), and nothing
else: no banner, no colour, no activity line.
Its standard input is read from the start of `at` until it closes (`ApplicationWatch`): the
application closes it when it is done, and the operating system closes it when the application
dies. When it closes once the session runs, the supervisor posts `StopRequested`. While the
sandbox is still starting, the end of the input ends the start instead, as Ctrl-C does in a terminal: the thread
that starts it is interrupted, which stops an image build or any other command it waits for, the
container is removed if one came up, and `at` exits with `INTERRUPTED`. If a line `leave-running`
comes first, before the session runs or after, reading stops and nothing is posted: the session
then runs on its own, `status` says "running on its own", and it ends with `oillamp stop`.

**What opens at the start** is `[open_on_start]`, with the typed options in its place
(`LampTomlConfig.OpenOnStart.forSession`). `CommandExecutionUtil.startLamp` decides it once, after
the configuration is read, and hands it to the host check and the `Supervisor`. An embedded session
ignores the settings and opens nothing.

**A session without windows** (`oillamp at <dir> --no-windows`) is for a person who wants to attach
on their own terms, for example one who starts oillamp under tmux so that it outlives their
desktop. Like an embedded session it opens no windows, goes straight to `Running` and does not
need a display on the host. Otherwise it is an ordinary session: the launching terminal shows the
usual readable log, and the session ends with Ctrl-C, closing that terminal, or `oillamp stop`.
Instead of the windows, the briefing lists the ways in: `oillamp shell`, `oillamp view`, and,
`vncviewer <vnc.sock>` on the same machine, and, from another machine, forwarding the desktop's
socket with `ssh -N -L 5901:<vnc.sock> <you>@<this machine>`, run on that other machine, and
pointing a VNC viewer there at `localhost:5901`. The user and host stay placeholders: oillamp
cannot know how the other machine reaches this one. The desktop stays on a Unix socket even then: a
TCP port would let anyone on the network watch and type, while ssh only lets in who may log in.

**Closing a window never ends a session**: not the shell window, not a viewer, not an extra shell.
A session ends where it was started (Ctrl-C, or closing that terminal) or with `oillamp stop`.

A terminal that fails to open ends the session, because it almost always means the terminal
setting is wrong, which would be wrong every time. A viewer that fails does not, because
`oillamp view` can open another.

Exit codes by shutdown reason (`ShutdownReason.exitStatus`): `oillamp stop` → 0; interrupted while
`Running` → 0; interrupted before `Running` → 130; container died → 5; startup failed → 5.

### Threads

- **Event loop** (the thread that called `Supervisor.run`). Takes one event at a time, calls
  `SessionMachine.step`, stores the new state, performs the actions. With no event for a second it
  creates a `Tick`, which is how timeouts are noticed. Only this thread writes the state; the field
  is `volatile` because others read it.
- **Sandbox watcher.** Every 2 s connects to the VNC, SSH and proxy sockets. Reports a change at
  once and a health line every 30 s. With `web.publish` `any` or `ask`, it also reads what the
  agent listens on and offers new ports.
- **Sandbox end.** Runs one `podman wait`, which answers when the container ends, and reports its
  exit code. A podman that fails is warned about once and asked again every 2 s.
- **Relay threads.** One accept loop per relay, and two virtual threads per connection (one
  per direction).
- **Control socket threads.** One accept loop, one thread per connection. A connection that sends
  nothing for 5 s is closed.
- **Egress threads.** One accept loop per proxy or forward socket, one thread per connection, and a
  single writer thread for the network log.
- **Shutdown thread.** Runs the shutdown sequence so the event loop stays responsive.
- **JVM shutdown hook.** On Ctrl-C or SIGTERM it posts `Interrupted` and waits for `Stopped`, for up
  to `timeouts.stop_seconds` plus about twelve minutes: six for a run in progress to stop and be
  saved, five for the shutdown save. If the sequence never began, it runs it itself. If it
  began but has not finished, it does not start a second one, which would force-remove the
  container while the recording is being finished.

### Shutdown sequence

`Supervisor.shutDown` runs every step, even if an earlier one failed:

0. Close the schedule socket, the desktop socket and the host-access socket, tell pi to stop the
   run in progress, and wait for that run to be saved (at most six minutes); runs still waiting end
   as interrupted. The sandbox still runs here, so pi can wind down.
1. Close both SSH relays, the relays of published web servers, and all their connections.
2. `podman stop --time <timeouts.stop_seconds> oillamp-<id>`, shielded from Ctrl-C (it runs under
   `setsid --wait`). This lets the entrypoint finish the recording.
3. `podman rm -f oillamp-<id>`, also shielded. If stop failed but remove worked, that is reported as
   information. If both failed, `OIL-SANDBOX-005`.
4. Close the egress proxy, the control socket and the windows oillamp opened.
5. Delete `session.json` and update `lastSessionAt` in `lamp.json`.
6. With `autosave.shutdown` on, save the lamp, if anything changed (a shutdown save; see "The history").
7. Print the summary: why it ended, how long it ran, the session id, the recording path.

### Crash recovery

If the supervisor is killed (`kill -9`, power loss), the OS releases the lock, but `session.json`,
the `run/` sockets and the running container stay. On the next `oillamp at`, `SandboxPhase` removes
the container with the same name and `LampPlanUtil` removes the stale `session.json`. `oillamp stop`
on a lamp with no supervisor removes all three. A reboot empties the runtime directory and stops
the container, and the next start cleans up the rest.

### The control protocol

`Control.java`. One JSON object per line, one request per connection, over `run/control.sock`.

| Request | Reply |
|---|---|
| `{"op":"status"}` | `{"ok":true,"state":"running","detail":…,"lamp":…,"session":…,"container":…,"renderer":…,"desktop":…,"uptime":…,"shells":…,"viewer":…}` |
| `{"op":"stop"}` | `{"ok":true,"state":"shutting-down"}`, and the session begins to shut down |
| `{"op":"view","view_only":"true"}` | `{"ok":true}`, and another viewer opens |
| `{"op":"shell"}` | `{"ok":true,"argv":["ssh","-F",…]}`; the *asking* process runs that ssh in its own terminal |
| `{"op":"ask","prompt":…}` | answered once the run has ended: `{"ok":true,"run":"run-3","outcome":"FINISHED","answer":…,"seconds":…,"snapshot":…,"conversation":…}`; `oillamp agent <dir> prompt` waits up to a day for it. With `"conversation"` and `"file"` it continues that conversation, and with `"move_to"` it goes after that entry first. With `"no_wait":"true"` it is answered at once with the run's id |
| `{"op":"cancel","run":…}` | `{"ok":true,"run":…}`: the run is being stopped, or was taken off the queue; without `run`, the one in progress |
| `{"op":"model","model":…[,"key":…]}` | `{"ok":true,"model":…}`: every run from the next one on is answered by that model, as with `--model`; the run in progress keeps its own. With `key`, the model relay and the host-access checker send that key to the same service from their next request on (`AgentRunner.useKey`). `oillamp agent <dir> model [--model-key-env <name>]` and `CliCommand.Agent.Model` send it; the asking process reads the variable, so the key never is an argument |
| `{"op":"instructions","text":…}` | `{"ok":true}`: the text replaces the session's instructions in `APPEND_SYSTEM.md`, as with `--instructions-env`, and pi holds it from the next run on; the run in progress keeps its own. `oillamp agent <dir> instructions` and `CliCommand.Agent.Instructions` send it |
| `{"op":"schedule-changed"}` | `{"ok":true}`, and the session looks at the schedule now rather than at its next half minute |
| `{"op":"follow"}` | `{"ok":true}`, then every event of the session as a line of JSON, until the session ends and closes the connection. The first lines catch up: `SessionOpened`, the last `SessionStateChanged`, the run in progress from its `RunStarted` (with its text pieces joined), a `RunQueued` for each run waiting, and an `AgentStatus`, which names the background tasks that still run and ends the catch-up. `oillamp follow` prints them |

`status` also answers `"agent"`: `idle`, or which run the agent is working on and how many wait;
and `"agent_status"`, the same as an `AgentStatus` event in JSON.

A missing socket means no session is running (`OIL-SESSION-001`). A socket that refuses
connections, or accepts but answers nothing within 5 s, is `OIL-SESSION-002`. In the first case
the supervisor is dead and `oillamp stop` cleans up; in the second it is alive but stuck, and
`stop` removes nothing. A session that answers `{"ok":false,…}` is alive and has refused
(`OIL-SESSION-003`).

### Runs and the schedule

`AgentRunner` holds everything about waking the agent. Where the state is:

| Place | What it holds |
|---|---|
| `<lamp>/.oillamp/schedule.json` | the jobs, whether the schedule is paused, and the number the next job gets; saved with every snapshot, and brought back by a restore |
| `AgentRunner.queue`, `AgentRunner.current` (memory) | runs waiting, and the one in progress; lost when the session ends, which is fine: a job that did not run is still due next session |
| the pi process (`Harness`) | one per session, started with the first run, kept for the next |
| `<lamp>/.oillamp/history/` | every run's `before-run` and `run` snapshots, on the branch the lamp was on: the only lasting record of runs, and where run numbers are counted from |
| `AgentRunner.lastNumbered` (memory) | the highest run number this session gave out |
| `~/.genie/HANDOVER.md` (the agent's) | what the agent wants to remember from one run to the next |

**The harness.** `Harness` runs `ssh … lamp-<id> 'cd ~/workspace; exec pi --mode rpc'` through the
sandbox's SSH socket directly, not through a relay, so it is not counted as one of your shells. pi
speaks one JSON object per line (its documentation is in the sandbox, under
`/usr/lib/node_modules/@earendil-works/pi-coding-agent/docs/rpc.md`). Each run first opens its
conversation:

- a new one: `new_session`, and for a job's run `set_session_name` (`run-12 (job-3)`);
- an existing one: `switch_session`, then, to continue after an entry or instead of a question,
  `/oillamp-goto <entry>`. That is a command of oillamp's own pi extension,
  `~/.pi/agent/extensions/oillamp-conversations.js`, which `LampPlanUtil` writes every session,
  because pi's RPC mode can open a conversation but not move within one. It calls pi's
  `navigateTree`: moving to a question sets the leaf to the question's parent, so the next prompt
  is asked instead of it; moving to any other entry sets the leaf to that entry. The extension
  sends the notification `oillamp: moved`, or `oillamp: could not move: <why>`. Before sending the
  command, the harness checks with `get_commands` that pi has it; without the extension, pi would
  send `/oillamp-goto …` to the model as a prompt.

Then `get_state` says the conversation's id (reported as `RunProgress` `ConversationOpened`) and the model pi
is on. If the session was given a model (`--model`, `CliCommand.At.withModel`, or later `oillamp agent <dir> model`
and `CliCommand.Agent.Model`, which take effect at the next run) and pi is on another
one, the harness sends `set_model` with provider `edenai` and that model's id; if pi refuses, the
run fails with pi's reason, naming the model, and the question is not asked. pi is on another model
when an old conversation was last answered by another model: pi goes back to that model whenever
it opens the conversation, whatever its default says. A new conversation starts on the session's
model by itself, because the session writes it as pi's default (below); only when that file could
not be written does a new conversation need the switch too. Without a model given, nothing is
sent, and pi uses its default for a new conversation and the conversation's own model for an old
one. So the commands of a run are:

```
new_session [set_session_name] | switch_session [get_commands, prompt /oillamp-goto <entry>]
get_state
[set_model]          only when the session has a model and pi is on another one
[get_available_models, set_model]
                     only when pi refused the model: the same model under pi's name
prompt
```

Eden AI names each model in two ways: by its endpoints, `provider/model` (its plain `/v3/models`),
and by the name its provider routing takes (`/v3/models?view=models`), such as
`mistral/mistral-small-latest` and `mistral-small-latest`. Which of the two pi offers depends on
the version of pi-edenai in the image, and the program that chose the model may have listed the
other. So when pi refuses the session's model, the harness asks pi which models it offers, and
`ModelNameMatchUtil` looks for the same name among them: in other letter case, the model name an
endpoint ends in, or the first endpoint that ends in a model name. It never picks one provider's
endpoint in place of another's; a model name lets Eden AI's routing choose among the model's
providers, which the warning says. Names that only look alike, such as
`amazon/anthropic.claude-haiku-5-5` and `claude-haiku-5.5`, are only suggested. If it finds one, the session uses that name for every run from then on, writes it
as pi's default, and warns once (`OIL-MODEL-001`). If not, the run fails, and its answer names how
many models pi offers and the most alike. `Lamp.models` asks Eden AI for `?view=models`, the
names pi-edenai gives pi, and reads either shape of list.

`prompt` sends the question, and the harness reads events until `agent_settled`, which means pi
will not continue by itself (`agent_end` can be followed by retries). While a run is going on, a
`LampPrompt.WithWhileWorking.STEER` or `FOLLOW_UP` message for the same conversation is sent to pi
as its `steer` or `follow_up` command, through `Harness.steer`, and joins this run; each first tells
`oillamp-conversations.js` with `/oillamp-message-id` which id to save it under. `follow` sends them
itself, between two events, and only until pi settles: one that comes later is not taken, and the
prompt is queued as a run of its own. One pi was sent but settled before taking in, because it came
after pi's last look at its queue, is taken out of pi's queue with `clear_queue`, and the run goes on
with it through `/oillamp-continue`, so that it never lands in the next conversation pi opens. A
prompt that joined a run reports that run's id, and its observer hears none of the run's events;
whoever follows the run hears them already, the message among them. Along the way it reports
`RunProgress` events: each `text_delta` and `thinking_delta`, each tool as it starts and ends, each
complete message, and each retry. The last assistant message is the answer; its `stopReason` says
whether it failed. When it failed, the run does not end at once: up to three model requests in a row
may fail. After the first and the second, the harness reports `Retrying`, and, when the error says
the context was too long, sends `compact`; then it sends `/oillamp-recover` with the error, which
the extension turns into a hidden custom message that starts a turn. The third failure ends the run
as `FAILED`; any answer that did not fail resets the count. The extension also learns a model's image
limit from a refusal that states it, and before a later request to that model replaces older images
with a text note so that only the newest images within the limit remain. It never assumes a limit
the model has not stated. An extension's question
(`extension_ui_request` for `confirm`, `select`, `input`, `editor`) is answered with "cancelled", since no one is there to answer during a run.
When the time is up, someone cancels the run, or the session is ending, it sends `clear_queue`
before `abort` (so pi does not continue with steered messages), and waits
30 s for pi to settle;
then it ends pi, and the next run starts a new one. If pi dies, the run fails with pi's last error
lines (`OIL-SCHEDULE-005`), and the next run starts it again.

**pi's own files.** Before the first run, as the sandbox comes up (`AgentRunner.begin`),
`Harness.prepare` writes into pi's directory in the agent's home what the session was given:

| Given | File | What is written |
|---|---|---|
| a model (`--model`, `CliCommand.At.withModel`) | `~/.pi/agent/settings.json` | `defaultProvider` `edenai` and `defaultModel` the model; every other key stays, among them the `packages` that load pi-edenai |
| instructions (`--instructions-env`, `CliCommand.At.withInstructions`) | `~/.pi/agent/APPEND_SYSTEM.md` | the text, replacing what was there |

A session without a model, or without instructions, leaves that file as it is. `oillamp agent <dir> model`
and `CliCommand.Agent.Model` write the new model into `settings.json` at once, too, and `oillamp
instructions` and `CliCommand.Agent.Instructions` the new instructions into `APPEND_SYSTEM.md`. pi reads both files
each time it starts or opens a conversation (`new_session`, `switch_session`), also in a pi
process that has been running for a while, so a changed default applies to the next new
conversation. The files are written once the sandbox is up and not before, because the
entrypoint copies pi's settings from the image into the home only where the home has no such
file: a `settings.json` written before the first start would keep pi from loading pi-edenai.
Settings that are not a JSON object are left alone, with a warning (`OIL-LAMP-013`); a link is
refused (`OIL-LAMP-012`). What goes into the files is decided by `PiSetupUtil`.

The instructions reach the engine in its environment, in the variable `--instructions-env`
names: `CliCommand.At.withInstructions` puts them in `OILLAMP_INSTRUCTIONS`, as it puts the key in
`OILLAMP_MODEL_KEY`. `at` reads the variable before anything else, and refuses one that is not
set, empty, or longer than 64 KiB (`OIL-USAGE-001`).

**Run numbers.** A run is named as it is queued, by `oillamp agent <dir> prompt` or by the schedule: one above
the highest number the `Oillamp-Run` trailers on any branch name and the highest this session has
given out, whichever is higher. The history, because a restore adds a snapshot and removes none, so
a number taken from it is not handed out twice. Every branch, because each branch has runs of its
own, and a number names one run of the lamp. A reset or a deleted branch can leave the highest
numbers on no branch, and then they are handed out again; everything in the lamp that named those
runs went with them. A counter in `schedule.json`, as older
versions kept (`next_run`, now read past and no longer written), would go back with a restore, and
the next run would get a number an earlier run already has. The session's own count as well,
because a run's snapshots come later than its number: the `before-run` snapshot only if something
changed, the `run` snapshot as the run ends. Two runs queued before either is saved still get two
numbers. With both `autosave.before_run` and `autosave.after_run` off, nothing in the history names
a run, so numbers start at `run-1` again in the next session; there is then no record of runs that
two runs could be confused in, but conversation names such as `run-1 (job-2)` can repeat.

**A run**, on the `oillamp-runs` thread, one at a time:

0. For a job's run, the `chat` save of the questions not yet saved, if there are any, so that
   they keep their own snapshot, with their conversation, and the job's snapshots hold only what
   the job did.
1. A job's `last_run` is set to now (a `once` job is removed instead), so it is not due again.
2. `before-run` save, for a job's run, if anything changed and `autosave.before_run` is on. Off, and
   for a question, the run's `Oillamp-Base` is the newest snapshot there is.
3. The prompt. For a job's run, `WakePromptUtil` writes it: why the agent was woken (and,
   for its own job, that it wrote the task itself), the task, `~/.genie/HANDOVER.md`, or `~/workspace/NOTES.md` where an older lamp still has only that (cut at
   `schedule.notes_max_kb`), the last three runs on the current branch with the files each changed (diffing the `run`
   snapshot's tree against its `Oillamp-Base`), the last run's final message, and a reminder to
   rewrite the notes. With `autosave.after_run` off and no run in the history, it says that no
   record of runs is kept, rather than that this is the first. A question someone asked is sent as they wrote it, because it is what a
   chat shows as their message.
4. `Harness.run`, for at most `schedule.max_run_minutes`.
5. `run` save, for a job's run, always while `autosave.after_run` is on, with the answer (cut at
   16 KB) and the trailers above. A question's run is not saved by itself, unless
   `autosave.chat_quiet_minutes` is 0: it waits for the `chat` save, which the thread makes once
   no run has begun for that many minutes, or step 0 as a job's run begins, or `AgentRunner.stop`
   as the session ends. Only when the save of step 0 failed do a job's snapshots hold what the
   questions changed.
6. `RunFinished` is reported, with the conversation it happened in, and handed to `oillamp agent <dir> prompt`
   if it asked and waits.

`oillamp agent <dir> prompt --no-wait` (and `Lamp.prompt`) returns once the run is queued, with its id. The run's
events go to the process that holds the session: `oillamp at`'s terminal, or the listeners of the
`Lamp` that started it. `oillamp agent <dir> cancel [<run>]` (and `Lamp.cancel`) stops
the run in progress, which then ends as `CANCELLED` and is saved like any run, or takes a waiting
run off the queue before the agent sees it. `oillamp status` includes an `AgentStatus` event: the
run in progress, the runs waiting and the background tasks that still run.

**Conversations** are pi's session files in `~/.pi/agent/sessions/<folder>/`, one per
conversation: a header with its id, then one entry per line, each naming the one before it. So a
conversation is a tree, and it stands at the entry written last. `Lamp.conversations` reads them
straight from the lamp, whether or not it runs, into `LampConversation` values (entries with a
kind: question, answer, tool output, summary or other), with `InternalPiSessionFileUtil` doing the parsing.
The agent writes these files, so no link is followed on the way to them, files over 512 MiB are
left out, and lines that are not entries are passed over. A file that has not changed is not read
again by the same process (`InternalConversationCache`): its inode, size, modification time and
change time tell, and one that changed in the last three seconds is always read, as the file
system's clock may not tell two changes apart. What is kept is limited to 64 million characters. `oillamp agent <dir> conversations` shows them, and
`Lamp.deleteConversation` deletes one, and `Lamp.renameConversation` gives one another name.

**Files in a conversation** are in the agent's home at `~/.oillamp/files/<hash>/<name>`, where the hash
is the beginning of the content's SHA-256. There are two ways in:

- *With a question.* `LampPrompt.withAttachments` takes `LampAttachment`s, each a file on this computer or
  content in memory. `InternalAttachmentHandoverUtil` writes such content under the lamp's
  `.oillamp/handover` (mode 0700, not in the sandbox, not in snapshots) while the engine takes the prompt, as
  a prompt travels as JSON of at most 32 MiB, and deletes it when the engine has answered. The engine clears
  the directory when a session starts, in case a program died in between. The
  session copies the files as it accepts the prompt (`AttachmentUtil`), and refuses the prompt with
  `OIL-RUN-003` when one cannot be read. The text pi gets lists each file's name, media type and path, so
  that the agent knows them in later runs as well; pictures also go into the `images` of pi's `prompt`.
  A prompt can also name a file the lamp has already, as a `LampFile`, such as when a person changes an
  earlier message. It is not copied again.
- *From the agent.* In a run with `LampPrompt.acceptingFiles` the extension gives the agent the tool
  `send_file`, which copies a file there.

`oillamp-conversations.js` saves the list of files with the message in pi's session file, as
`oillampFiles`, and the question as the person wrote it as `oillampText`. `Lamp` reads both back, as
`LampMessage.ToAgent` and `LampMessage.ToolResult` with their `LampFile`s. `Lamp.openFile` opens
one: only a file that a conversation or an unfinished run has, and without following a link
at any level. `Lamp.deleteConversation` also deletes the files no other conversation has.

**The schedule** is read by the `oillamp-schedule` thread every 30 s, and at once after
`oillamp agent <dir> schedule` or the agent changed it. That thread only runs with `schedule.enabled` on, which
`--enable-scheduling` does for one session. It
removes jobs that expired or will never run again, and queues each job that is due and not
already queued. A repeating job is due when its cron expression names a moment after its
`last_run` (or its creation) that has passed. So a job missed while no session ran runs once when
one does, not once for every time it missed, and only when it is not too late: a job whose due
time lies more than `schedule.max_delay_minutes` (30; 0 for no limit) in the past is not queued.
The run is missed. The session reports `RunMissed`, with when the run was due and how late it
found it, and does not wake the agent. A repeating job's `last_run` is set to now, so it waits for
its next time after now; a job that runs once has no next time, and is removed, with `JobRemoved`.
oillamp does not catch up on a missed run. An application that wants the job's prompt answered
anyway can ask it itself, as `oillamp agent <dir> prompt` does. This is what happens to an hourly job on a lamp
started after a few days: it runs at its next full hour, not at once. A job switched back on with
`oillamp agent <dir> schedule enable` counts as if it had just run, so the times it was off are not missed.
`oillamp agent <dir> schedule resume` does the same for every repeating job, so a pause never makes one miss a
run. A job that runs once keeps its time through a pause, because it has no later time to wait
for: found more than `schedule.max_delay_minutes` after it, it is missed. A job of the agent's is skipped when the agent's jobs
already ran `schedule.max_agent_runs_per_day` times in the last 24 hours, since every run costs
tokens. The runs are counted from `.oillamp/agent-runs`, to which each run of the agent's jobs is
added as it begins, as `<run> <epoch second>`, whether a snapshot is saved after it or not, and
which keeps only the last 24 hours. The history on every branch counts as well, for runs from
before that file was kept. A job that runs once is noted in `.oillamp/one-time-runs` as its run
begins, as `<job> <when it was added>`. A restore, a switch or a reset can bring such a job back
with its schedule; the session then takes it off again instead of running it a second time.
Nothing runs while the schedule is paused. Cron expressions (`CronExpression`) have the usual five
fields, names for months and days, steps and ranges, and `@hourly`, `@daily`, `@weekly`; they and
`--at` times are read in the host's time zone (`Machine.zone`).

**The rules** are in `Schedule.add`, the same for everyone who asks: a prompt of at most 4000
characters, either `cron` or `at`, a time in the future. The agent's jobs also have to keep to
`[schedule]`: at most `max_agent_jobs`, no two runs of one job closer than
`min_agent_interval_minutes`, never more than `max_agent_days` ahead, and an end at most that far
off, which they get whether they asked for one or not. The agent may remove only its own jobs.

**The agent's side.** With the schedule on, the session serves `sockets/host/schedule.sock`,
which the sandbox sees as `/oillamp/sockets/host/schedule.sock`, with `Control.Server` and
`AgentRunner.answerAgent`: one JSON line in, one out. Requests are `list`, `add` (`cron`, `at`, `prompt`,
`expires`), `remove` (`id`) and `history` (`run`, or nothing for the recent runs, both on the
current branch only: the agent remembers the state it is in). Replies have a
`text` or an `error`, written for the agent to read. The extension
`src/main/resources/agent/oillamp-schedule.js`, which `LampPlanUtil` writes into pi's extension
directory each session, turns these into the tools `schedule_add`, `schedule_list`,
`schedule_remove` and `run_history`. It checks nothing itself: the host decides. `AGENTS.md` gets
a section on the tools, the limits and the notes.

**Background tasks.** The session runs the agent's background tasks; the sandbox only asks. Every
session writes `src/main/resources/agent/oillamp-background.js`, which gives pi the tools
`background_start`, `background_output`, `background_stop` and `background_list`. They keep no
state: each forwards its call over `sockets/host/background.sock` to `AgentRunner.answerBackground`,
as the schedule tools do. `BackgroundTasks` holds the session's tasks in memory, one sealed state
each (running, stopping, ended). It runs each in the sandbox through ssh, as it runs pi: a small
shell wrapper starts the command in a process group of its own, writes its output to
`~/.genie/tasks/task-<n>.log`, says `oillamp-exit <status>` when it ends, and stops the process group
when the session asks or its connection closes, so no task outlives the session. A task starts
only during a run, in that run's conversation. Each change is reported as
`LampEvent.TaskChanged`, and `AgentStatus` lists the tasks that still run, for a program that joins
later. When a task ends by itself, `AgentRunner.taskEnded` steers the notice into the run in
progress if that works in the task's conversation, or else queues a run there whose
`LampRun.cause` is `TaskEnded`. That run goes on with the work of the run that started the task, so
neither `schedule.max_agent_runs_per_day` nor the schedule's switch limits it. The host-access
checker is not shown the notice as the person's instruction: it holds the task's output, which the
sandbox wrote. A task the agent stopped does not wake it.

Everything the agent wrote that reaches your terminal, its answers and its jobs' prompts, is
printed with escape sequences and control characters removed.

### The windows

- **Terminal.** `TerminalEmulatorUtil.choose` picks the emulator: `terminal.command` if set, else
  `terminal.profile` if set, else the desktop's own (GNOME: Ptyxis, GNOME Terminal, Console; KDE:
  Konsole), else the first installed of `ptyxis`, `gnome-terminal`, `kgx`, `konsole`, `kitty`,
  `foot`, `alacritty`, `wezterm`, `xterm`. The command inside is
  `ssh -F <lamp>/.oillamp/ssh_config -o ProxyCommand="socat - UNIX-CONNECT:<run>/ssh-primary.sock" -t lamp-<id> "cd ~/workspace && exec bash -l"`.
- **Viewer.** TigerVNC's `vncviewer`, given the socket path directly:
  `vncviewer -Shared=1 -AcceptClipboard=0 -SendClipboard=1 -SendPrimary=0 -RemoteResize=0 -geometry 1920x1080 <socket>`.
  The clipboard flags follow `viewer.clipboard`.

oillamp watches the SSH **connection**, not the terminal **process**: many terminal emulators hand
the window to a server process and exit at once, so their process says nothing about the window. A
window program that exits with a non-zero code within 3 s is reported: a warning for the viewer
(`OIL-VIEW-001`), a failure that ends the session for the terminal (`OIL-TERM-003`).

---

## The network

The container has only a loopback interface: no route and no DNS. Every connection in or out is a
Unix socket. These are the five data paths:

```mermaid
flowchart LR
    subgraph Host
        T["shell window: ssh"] --> R1["run/ssh-primary.sock<br/>(supervisor relay)"]
        VW["vncviewer"]
        EG["egress proxy<br/>policy check"]
        FW["forward handler<br/>(no policy)"]
        BR["browser"] -->|"(id).localhost:port"| WR["127.0.0.1:port<br/>(supervisor relay)"]
    end
    subgraph Container
        SS["sockets/agent/ssh.sock<br/>socat → sshd -i"]
        VS["sockets/infra/vnc.sock<br/>wayvnc → sway"]
        P1["curl, npm, git…"] -->|HTTPS_PROXY| B1["socat 127.0.0.1:3128"]
        P2["harness"] -->|127.0.0.1:port| B2["socat 127.0.0.1:port"]
        WS["sockets/infra/web-name.sock<br/>socat → 127.0.0.1:port"] --> SRV["agent's web server"]
    end
    R1 --> SS
    VW --> VS
    B1 -->|sockets/host/proxy.sock| EG --> I(("internet"))
    B2 -->|sockets/host/fwd-name.sock| FW --> TG(("configured target"))
    WR --> WS
```

### The proxy (`Egress.java`)

The proxy listens on `sockets/host/proxy.sock` (mode 0666; the enclosing `.oillamp/` is 0700).
Inside the container, socat forwards `127.0.0.1:3128` to it. `/etc/profile.d/oillamp.sh` sets
`HTTP_PROXY`, `HTTPS_PROXY` (both spellings), `NO_PROXY`, `NODE_USE_ENV_PROXY` and
`JAVA_TOOL_OPTIONS` so that tools use it.

| Request | What happens |
|---|---|
| `CONNECT host:port` (HTTPS and most real traffic) | policy check → connect → `200 Connection Established` → copy bytes both ways without reading them |
| `GET http://host/path` (plain HTTP) | policy check → connect → forward the request with hop-by-hop headers removed and `Connection: close` → stream the answer back |
| `GET /path` | `400`, explaining that this is a proxy |
| `GET https://…` | `400`: HTTPS must use `CONNECT` |
| a method that is not a plain word, or a host that is not a name or an address | `400`, before anything is printed or logged, so the agent cannot put escape sequences on your screen or break a line of the log |
| denied | `403`, with a body such as `oillamp: connection to 10.0.0.1:5432 denied by rule "block private, internal and loopback ranges" in oillamp.toml` |
| name does not resolve | `502` |
| cannot connect in 10 s | `504` for `CONNECT`, `502` for plain HTTP |

Limits: request head at most 64 KiB; at most 512 open connections; name resolution times out after
5 s. TLS is never intercepted: oillamp sees the host name, port and resolved addresses, never the
content.

### The policy (`NetworkPolicyUtil.java`)

The policy is `[network]` in `oillamp.toml`: a default (`allow` or `deny`) and an ordered list of
rules. Each rule has a `label`, an `action` and up to three criteria:

- `hosts`: exact names, `*.example.com` (any subdomain, not `example.com` itself) or `*`;
  case-insensitive, trailing dot ignored.
- `ports`: numbers or ranges such as `"8000-8100"`.
- `cidrs`: address ranges such as `"10.0.0.0/8"` or `"fc00::/7"`.

A rule matches when every criterion it lists matches. A rule with no criteria matches everything.

How a connection is decided:

1. For a host name, the rules are first read with the host and port alone
   (`NetworkPolicyUtil.refusalWithoutLookup`). When no address could make the policy allow the
   connection, it is denied here, and the name is never looked up. A lookup tells the DNS server of
   whoever owns the name what was asked, so an agent could otherwise send data out in the names it
   asks for, even from a lamp with `default = "deny"`.
2. The host name is resolved **on the host** into addresses (or used as is, if it is an address).
3. For each address, in the resolver's order, the rules are checked top to bottom. The first
   matching rule decides; if none matches, the default decides.
4. The proxy connects to the first allowed address. If none is allowed, the connection is denied,
   and the reported rule is the one that decided the first address.

An `allow` rule with `cidrs` and no `hosts` could match any name, so every name is looked up in a
lamp that has one. So is one with `default = "allow"`, except for the names a rule denies by
`hosts`, or where a rule denies `0.0.0.0/0` and `::/0`. Allow by `hosts` where the agent must not be able to cause lookups of names it
makes up.

Deciding per address, not per name, is what makes "allow the web" safe: a public name that points
at `127.0.0.1` or a private address is refused because of where it points.

The shipped default is `default = "allow"` with two deny rules:

- *"Eden AI only through its EU endpoint"* denies the host `api.edenai.run`.
- *"block private, internal and loopback ranges"* denies `10.0.0.0/8`, `172.16.0.0/12`,
  `192.168.0.0/16`, `100.64.0.0/10` (carrier-grade NAT, often used by VPNs), `127.0.0.0/8`,
  `169.254.0.0/16`, `0.0.0.0/8`, `::1/128`, `::/128`, `fc00::/7` and `fe80::/10`. The proxy adds
  the networks this machine is on, read from its network interfaces at most every 30 seconds, such
  as `2001:db8:5:1::/64`: a network at home or in an office often has public IPv6 addresses, and a
  server may have a public IPv4 one, which no fixed range covers. A prefix shorter than `/8` for
  IPv4 or `/48` for IPv6 adds only the machine's own address.

To allow an internal service, add an `allow` rule above them.

Two things hold whatever the rules say. An IPv4 address written as IPv6, such as `::ffff:7f00:1`
(which is `127.0.0.1`), is judged as the IPv4 address it stands for. And `0.0.0.0` and `::`, which
Linux treats as "this machine", are always refused. The proxy then connects to exactly the address
it judged, never to a name or text form that could be read differently.

### Eden AI, only in the EU

Both harnesses send their model requests to oillamp's relay at `http://127.0.0.1:3129/v3` (see
the next section), and oillamp sends them on to `model.service`, which is Eden AI's EU endpoint,
`https://api.eu.edenai.run`, unless the user configures another service on the host. Inside the
sandbox:

- **pi.** Its Eden AI extension reads `EDENAI_BASE_URL`, `EDENAI_API_KEY` and `EDENAI_EU_ONLY`. The
  shell profile sets all three after reading `runtime.env`: the relay's address, a placeholder
  key, and EU only, so pi offers only the EU models. EU only is decided on the host and passed
  as `OILLAMP_MODEL_EU_ONLY`: on for Eden AI, off for any other service, whose model list names no
  regions. None of them is copied from the host.
- **opencode.** It knows only Eden AI's global endpoint, with a model list from its own catalogue.
  `build/write-opencode-config.mjs` writes `opencode.json` during the image build, setting the
  relay's address, the model list the EU endpoint gives (its catalogue needs no key), and
  permission to do everything, so it does not ask for approvals by default. opencode 2 adds its
  own catalogue to any provider ID it knows, so there the EU models are under `edenai-eu`, and a
  policy turns the built-in `edenai` off; for a lamp that pins opencode 1 the file has the 1.x
  shape, with `edenai` and a `whitelist`.
  `OPENCODE_CONFIG` points opencode at it. If the list could not be fetched during the build,
  opencode still uses the relay.
- **The network policy.** The shipped rule refuses `api.edenai.run` for any tool that tries it
  directly. It is an ordinary rule: a lamp can remove it. Such a tool would have no key anyway.

### The model relay

The harnesses in the sandbox never hold the model key. They send their requests in plain HTTP to
`127.0.0.1:3129`, where socat forwards them to `sockets/host/model.sock`. On the host, `Egress`
reads each request head, drops the sandbox's own `Authorization`, `Host` and connection headers,
adds `Authorization: Bearer <key>`, and sends the request to `model.service` (Eden AI's EU endpoint
by default) over TLS, checking the certificate belongs to that host. The answer streams back
unbuffered, so a harness shows it as it is written.

`model.service` may carry a path, for a model server whose API lives under one, such as Ollama's
`http://127.0.0.1:11434/v1`. The sandbox always asks under `/v3`, and the relay puts the service's
path in its place: `/v3/chat/completions` becomes `/v1/chat/completions`. A request outside `/v3`
is answered with 404 then. A service without a path gets the sandbox's path unchanged.

One answer is not passed on as it is: the list of models (`GET …/models`) of a service whose path ends in
`/v1`. pi gives a model pictures only when its entry has `"image"` in `capabilities.input_modalities`, which
Eden AI writes and Ollama does not. So the relay asks Ollama's own `POST /api/show` about each model whose
entry has no `capabilities`, and adds them for a model with `"vision"` (`ModelListUtil` decides,
`Egress` asks). It asks about the first model alone, and no further when the answer is not Ollama's; it
waits three seconds in all, sends no key with these questions, and follows no redirect. Whatever goes
wrong, the sandbox gets the list as the service wrote it. Each question is in the network log.

pi's Eden AI extension asks for `/models?view=models`, Eden AI's list of models with the `endpoints`
each can be sent to, and leaves out a model without any. Ollama and other servers ignore the `view`
and answer with a plain list, of which the extension would keep nothing and offer its built-in Eden AI
models instead. So when a service other than Eden AI is asked for that view and its answer has
`endpoints` in no entry, the relay lists each model as its own one endpoint.

The key is read from the variable `model.key_env` names, in the environment oillamp was started
from, when the session starts, and kept only in memory. Only a request for a path (`POST
/v3/chat/completions`) is accepted: a proxy-style request naming a host, or `CONNECT`, is
refused with 400, so nothing can send the key elsewhere. Without a key, requests get 401 with
an explanation, and the terminal is told. Each request is written to the network log with the
channel `model`, never with its key or content.

Both settings can be replaced for one session without editing the file:
`oillamp at <dir> --model-service <url> --model-key-env <name>`. The key itself is never an
argument, because any user of the machine can read a process's arguments. `--model <id>` chooses
the model every run of the session is answered by, as the harness under "Runs and the schedule"
describes. An application holding
a `Lamp` uses `LampClient.at(At.of(dir).withModelService(url).withModelKey(key).withModel(id))`: the lamp puts the key in
the engine's environment as `OILLAMP_MODEL_KEY` and passes `--model-key-env OILLAMP_MODEL_KEY`, and
the model as `--model <id>`.
`Lamp.models(url, key)` lists the models such a lamp's agent is offered, without an engine: it
asks the service on the host where the relay would, `<path>/models` or `/v3/models` for a service
without a path, with the key as a bearer token, and for Eden AI keeps the models served in the EU.

### Forwards

A forward exposes one target at a fixed port inside the sandbox:

```toml
[[network.forwards]]
name   = "llm"
port   = 8000
target = "llm.corp.example.com:8000"
```

The supervisor listens on `sockets/host/fwd-llm.sock`; socat in the container listens on
`127.0.0.1:8000`. Each connection is opened from the host, so your VPN and routing apply. Forwards
skip the policy on purpose: you chose the target. They are listed in the agent guide and logged. A
forward cannot use port 3128 or 3129, and names and ports must be unique.

### MCP servers

An MCP server is a tool server that the harnesses use over HTTP (the Model Context Protocol, one
JSON-RPC message per `POST`). A lamp lists the servers its agent gets under `[[network.mcp]]`:

```toml
[[network.mcp]]
name             = "my-knowledge-mcp"                 # what the harnesses call it
url              = "https://mcp.corp.example.com/mcp"
bearer_token_env = ""                              # a host variable with a token; "" for none
description      = "GTS manuals, templates and API documentation"
```

`~/.config/oillamp/config.toml` can list servers too. The two files' entries are **merged by
name** (`ConfigTree.KEYED_ARRAYS`): a lamp gets the user's servers and its own, and its own
entry replaces the user's of the same name as a whole. The name `oillamp` is reserved for the host
tools' server. `McpServer` says what makes an entry wrong, for the loader.

The sandbox reaches every server at `http://127.0.0.1:3130/<name>`. When the lamp lists any, the
entrypoint starts socat on that port, connected to `sockets/host/mcp.sock` (`OILLAMP_MCP_PORT` in
`runtime.env`). On the host, `Egress.handleMcp` reads the first segment of the path as the
server's name, adds the rest of the path and the query to the server's own path, and sends the
request to the server's `url`: over TLS, with the certificate checked against the host name, for
`https`, however its scheme is capitalised. It sets the server's own `Host`, drops the sandbox's `Authorization`, and adds
`Authorization: Bearer <token>` when `bearer_token_env` names a variable, read from the
supervisor's environment as each request arrives. The answer streams back, so a server that
answers with server-sent events works; once the harness ends its side of the connection, the
server has a second to finish before the relay closes its connection too, so a stream the harness
gave up does not hold a connection while the server stays quiet. A name the lamp does not list is answered 404; a token
variable that is not set, 401, with the variable's name; an unreachable server, 502. Like a
forward, this skips the network rules, since the user named each server; every request is logged
as `mcp:<name>`.

Each session writes two files into the agent's home with `Step.WriteIntoAgentHome`, from
`src/main/resources/agent/`, and removes both when the lamp lists no server:

| File | Harness | What it does |
|---|---|---|
| `~/.pi/agent/extensions/oillamp-mcp.js` | pi | `pi.registerMcpServer(name, {type: "http", url, description})` for each server. pi lets a server of its own `mcp.json` win over a registration of the same name. |
| `~/.config/opencode/plugins/oillamp-mcp.js` | opencode | a plugin whose `ctx.mcp.transform` sets each server, `{type: "remote", url, oauth: false}`, only where `editor.get(name)` finds none, so a server in an `opencode.json` of the same name wins. A lamp that pins opencode 1 gets `oillamp-mcp-opencode1.js` instead, whose `server()` returns a `config` hook that adds each server to `config.mcp` under a name it does not have yet: opencode 1 refuses a plugin without `server()`. |

oillamp writes no configuration file of either harness. `~/AGENTS.md` lists each server with its
address in the sandbox and its description, never its `url` or token variable.

There is no command of its own for MCP servers: they are settings like any other, read as a
session starts. `oillamp at <dir> --apply-config-toml '[[network.mcp]] …'` adds a server to the
lamp's file, or replaces the one of the same name, and a person removes one by deleting its table;
`oillamp config <dir> show-effective` lists the merged servers.

### Published web servers

A published web server is a forward the other way round: the host's browser opens a web server
that runs inside the sandbox, such as opencode's web interface, `opencode serve --port 4096`,
which you start in the sandbox's shell. The only one oillamp starts itself is opencode's, when
`open_on_start.opencode_web` or `--spawn-opencode-web` asks for it.

```toml
[web]
publish = "listed"            # "off", "listed", "ask" or "any"
ports   = { opencode = 4096 } # name = port inside the sandbox
```

The levels: `off` publishes nothing; `listed` the ports in `ports`; `ask` those, and each port the
agent starts listening on once the person said yes; `any` those, and every port the agent starts
listening on.

A lamp without `[web]` publishes `opencode = 4096`. `publish = "off"` publishes nothing,
whatever `ports` lists, and so does `ports = {}`. `web.ports` is replaced as a whole by a later
file, like an array, so a lamp's own list replaces the global file's rather than adding to it
(`ConfigTree.WHOLE_TABLES`). A default port that a forward uses is left out with the warning
`OIL-CONFIG-005`, so a lamp made before `[web]` existed with a forward on 4096 still starts; a port
the lamp lists itself that clashes is an error. Names are lowercase letters, digits and dashes,
at most 32 characters. A port must be 1024–65535, not 3128, 3129 or 2828, and not the port of a
forward, because publishing a forward would hand its target, which you chose for the sandbox only,
to your browser. `ConfigLoadingUtil.readWeb` refuses each of these with `OIL-CONFIG-004`; what makes
a name or a port wrong is said once, in `LampConfig.Web.Port` (`nameProblem`, `portProblem`,
`forwardProblem`, `clash`).

`oillamp config <dir> show-effective` reports the two values, in the `LampConfig` it answers an
application with, and `oillamp config <dir> apply` writes them, as any other setting: the merged file is
checked before it is written, and never while a session runs (`LAMP_BUSY`).
`Config.ShowEffective` and `Config.Apply` run it for an application.

The data path, for each published port:

1. `runtime.env` lists the ports in `OILLAMP_WEB`, such as `opencode:4096`; empty with `off`.
2. The entrypoint starts socat as the infra user on `sockets/infra/web-<name>.sock`, mode 0666, which
   connects each connection to `127.0.0.1:<port>`. The host user reaches it as it reaches `vnc.sock`
   in the same directory: to the infra user, the host user is an outsider, and `.oillamp/` (0700)
   keeps every other user of the machine out. The entrypoint removes old `web-*.sock` files first.
   Until a server listens on the port, socat accepts each connection and closes it at once.
3. The supervisor opens one `Relay` per port, listening on `127.0.0.1` on a port the kernel picks
   (it binds port 0), and copies each connection into `web-<name>.sock`. Each session gets new
   ports, and every supervisor has its own, so no process is shared between lamps. A port that
   cannot be bound is the warning `OIL-NET-012`, and the session runs without it. The bridge in
   the sandbox is not critical either: if it stops, the container logs it and the session goes on.
4. When the session is up, it reports `LampEvent.WebPublished` for each port, with
   `openedByTheAgent` false, and the terminal
   prints `opencode: http://<lamp id>.localhost:<port>/ → port 4096 in the sandbox`. The ports are
   also in `LampSessionStatus.webPorts` and in `oillamp status`.

Browsers send every `*.localhost` name to the loopback address. A host name per lamp gives each
lamp's pages their own cookies, rather than sharing them with everything else on `localhost`. The
relay does not check the `Host` header. Browsers open many connections, so none is reported on its
own. When nothing in the sandbox takes a connection, the warning `OIL-NET-013` says to start the
server, such as `opencode serve --port 4096`, once until a connection gets through again. (socat
in the sandbox accepts a connection even when nothing listens on the port and then closes it, so
the warning appears mostly when the bridge itself is gone.)

**Ports the agent opens (`any` and `ask`).** Every two seconds the sandbox watcher reads the
container's `/proc/net/tcp` and `/proc/net/tcp6` with `podman exec --user lamp … cat`, and
`ListeningPortsUtil.agentPorts`, a pure function, picks the ports whose socket is listening
(state `0A`), on the loopback or every address, and owned by the agent's uid inside the container
(1000, `LampPlanUtil.AGENT_UID`). The uid alone leaves out the infra user's bridges (3128, 3129,
the forwards, the web bridges). `ListeningPortsUtil.newPorts` then drops ports below 1024, 3128,
3129, 2828 (the agent's own, but `lamp fetch`'s Firefox listening for Marionette, not a web
server), the forwards' ports and every port already published or decided about.

For each new port, once, the supervisor looks up which program listens there
(`Supervisor.programListeningOn`): `podman exec --user 1000 … sh -c` runs `ss -Hltnp` for the port
and prints the process's `/proc/<pid>/cmdline`. It runs as the agent's user because only a
process's owner may see which sockets it holds; the infra user, which reads `/proc/net/tcp`, cannot.
The agent controls that text, so `UntrustedTextUtil.oneLine` (which also cleans every other text
of the agent's or a model's that oillamp shows) makes it one line without control or
format characters, at most 120 characters. It is `LampWebPort.program`, `LampEvent.WebPortAsked.program`
and part of the question's text, and `oillamp status` shows it after the link; empty when nothing
was found, and always for a listed port, where nothing need listen as the session starts.

A new port is published as `port-<n>`: `podman exec --detach --user lamp … socat` starts the same
bridge the entrypoint starts for a listed port, on `web-port-<n>.sock`; then the relay opens as for
a listed port, `LampEvent.WebPublished` is reported with `openedByTheAgent` true, and `SessionStateChanged` repeats the session's
state with the new port. A port whose server stops stays published for the rest of the session;
its link then opens nothing. Failing to publish a port is `OIL-NET-012`, and the port is not
offered again. At most 16 such ports are published per session (`Supervisor.MOST_LATER_PORTS`),
so that an agent opening hundreds of ports does not get hundreds of host ports, relays and bridges;
the first port beyond that is the warning `OIL-NET-014`, once, and from then on no port is
published or asked about. Under `ask` only the allowed ports count. A port listed in `web.ports`
is outside the limit.

With `ask`, a new port is first a `Question.PublishPort` (see "Asking the person"), shown as
`LampEvent.WebPortAsked(question, sandboxPort, what, program)` and answered like a host request,
by its id, with `oillamp agent <dir> allow|deny <question>` or `Lamp.decidePermission`. A yes publishes it. A no, or no
answer within the patience, is remembered for the session, and the port is not asked about again.
A question declined unasked, because another one waits or the session is not running, is no
answer: the port is offered again on a later look. The supervisor keeps all of this in one value,
`LaterPorts` (published, being asked, declined), replaced whole under a lock; the shutdown closes
its relays in step 1 with the others.

**The risk.** A page from a published port runs in your browser, not in the sandbox. From there it
can send requests to your other local web servers, and to other lamps' published ports: your
browser becomes a bridge between lamps that cannot otherwise reach each other. That is why the
setting has levels, why `off` exists, and why `listed` publishes only the ports you list. `any`
publishes whatever the agent starts, which is the most convenient and the most open level.

### The AG-UI server

`[agui]` turns on a server through which chat clients talk to the agent over AG-UI; the design,
and how it was built, are in `docs/AGUI.md`. The session starts it while it opens, after the web
ports and before `session.json`, by name (`AgUiServerStartUtil`, `dev.agui.AgUiServer`), and a port
it cannot listen on fails the start with `OIL-AGUI-001`; it closes it first of the ways in as it
ends. The server is a client of the session through `dev.lamp`, whose engine commands
`InProcessLauncher` runs on threads of the session's process. `serve` is `off` (the default, and without the
table), `local`, `anywhere` or `open`. With `off`, the other keys are not checked, and the valid ones are kept
(`LampTomlConfig.AgUi.Off`) for an application to show and for turning the server on again
without a new token. Otherwise
`ConfigLoadingUtil.readAgUi` requires a `port` (1024–65535) and at least one hash in
`tokens_as_sha256` or `logins_as_sha256`, and refuses a malformed hash, a login's username that
does not fit (`LampAguiToken.usernameFits`) or that comes twice once stripped and in NFC, a web
origin or host name, and `hosts` with `local` or `anywhere`, each with `OIL-CONFIG-004`: a value left out would lock out a client the user meant to
let in. `LampTomlConfig.AgUi` is `Off` or `Serving`, whose `Reach` is `Local`, `Anywhere` or `Open(hosts)`.
`show-effective` prints the reach, the port, how many tokens and logins and the web origins, never
a hash; the `LampConfig` an application gets holds the hashes, and the logins as
`LampAguiToken.Login`s. A patch replaces `logins_as_sha256` as a whole (`ConfigTree.WHOLE_TABLES`),
so a login it leaves out is removed. The key's name is `LampConfig.Agui.LOGINS_KEY`, in one place.
The server holds back an address that sent 10 unknown tokens within a minute
(`dev.agui.RefusedTokens`, timed by the machine's clock), answering `429` before it looks at a token.

With `anywhere`, `AgUiServerStartUtil` also gives the server the lamp's key pair
(`AgUiIdentityUtil`), and the server opens a `dev.agui.MeetingPoint`: a host of the library Hobnob,
which lets the person's devices in from outside and brings their connections to this machine's
loopback addresses. Those of the fast way (Iroh) come to the server itself, and those of the slow way (Tor) to a
second listener with the same handlers, which counts all its callers as one. Hobnob starts the Tor
program and ends it. The server closes the meeting point before it releases its ports, so that
nobody from outside reaches a program that gets one of them next.

### The ACP server

`oillamp acp <dir>` serves the agent of a running lamp to the editor that started it, over standard
input and output; the design is in `docs/ACP.md`. It is a process of the editor's, not part of the
session, and joins the session as any other program does. `AcpServerStartUtil` loads the server,
`dev.acp.AcpServer`, by name. The console prints to standard error meanwhile
(`ConsoleRenderer.printToStandardError`). When the editor closes standard input, or ends the process
with a signal it can handle, the server stops the runs the editor started.

### The network log

`.oillamp/logs/network-<session>.jsonl`, one JSON object per connection:

```json
{"ts":"2026-09-22T14:20:11.412Z","channel":"proxy","method":"CONNECT","host":"repo1.maven.org","port":443,"address":"151.101.12.209","decision":"allow","rule":"(default)","bytesUp":1830,"bytesDown":2203114,"ms":841}
```

`rule` is `(default)` when no rule matched, `unresolved` when the name did not resolve, and
`forward` for forwards. Allowed connections are logged only when `network.log_allowed = true` (the
default). Denials are also printed in your terminal when `network.console_denied = true` (the
default). A name that did not resolve is logged as a denial but not printed as one, because no rule
refused it.

### Outbound SSH and other tools

- `git@github.com:…` works because `50-oillamp-proxy.conf` sends every SSH connection except to
  `lamp-*` through the proxy with `CONNECT github.com:22`.
- pip installs into `~/.local` (`PIP_USER=1`, `PIP_BREAK_SYSTEM_PACKAGES=1`), because Debian
  refuses system-wide pip installs and the root filesystem is read-only anyway.
- Tools that do their own DNS lookups and ignore the proxy variables fail. There is no DNS.
- Firefox has no proxy policy file yet (see STATUS.md).

---

## Desktop, viewer, recording and GPU

### Desktop

sway runs headless with one virtual screen, `HEADLESS-1`, at `display.width` × `display.height`
and `display.scale`. It starts Xwayland at once and keeps it running (`xwayland force`). By default
sway stops Xwayland 10 s after the last X11 client exits, and a new Xwayland would forget that the
agent may connect.

Windows float by default (`display.windows = "floating"`): each opens at the size its application
asks for, moves by its title bar and resizes by its 4-pixel border. `"tiling"` makes sway split the
screen instead. The entrypoint turns the choice into `/run/lamp/windows.conf`, and accepts only
those two words, because that file is compositor configuration. Dialogs float either way.

The wallpaper (`display.wallpaper`) is chosen the same way, into `/run/lamp/wallpaper.conf`, from
four words, and drawn on the background colour (`display.background`). `"lamp"` is
the lamp on a panel, drawn `center`, because it is transparent around the panel. `"waves"` is the
inside of the lamp: its name carved into the wall above three rows of waves. It has no colour of
its own: every part of it is black or warm white, partly transparent, and all of it fades out
towards the edges, so it is dark on a dark colour and light on a light one, and ends in the colour
itself. `"waves-light"` and `"waves-dark"` are the same picture on the light and dark colours of
Genies' palettes. The engine defaults to `"waves-dark"` on `#15121c`. An empty
`display.background`, the default, leaves each wallpaper
on its own colour (`LampWallpaper.background()`); anything else must be `#` and six hexadecimal
digits, which `runtime.env` carries as `OILLAMP_BACKGROUND` and the entrypoint checks again,
because it is compositor configuration too. For example, `oillamp at <dir> --apply-config-toml
'display = { wallpaper = "waves", background = "#202833" }'` saves both settings in `oillamp.toml`
and uses them for the session. This also updates an existing lamp's settings. An application can
set the appearance of a new lamp with `LampClient.at(At.of(dir).withConfig(ConfigInput.FirstStart.display(...)))`.
The API passes those choices as `--apply-config-toml` with a private launch setting. The engine
checks under the startup lock and applies the choices only if `oillamp.toml` does not exist.

No key binding exits sway or runs a command, because the agent can type into the desktop and sway
runs as the infra user. `The_Sandbox_Image_Spec` checks the sway config for this.

**The size can change while the session runs.** A VNC viewer may ask for another size (RFB's
ExtendedDesktopSize: the message `SetDesktopSize`), and wayvnc then changes the size of
`HEADLESS-1`. Genies does this to show the desktop at the size of its panel, and gives the desktop
its own size back, `display.width` × `display.height`, when the panel closes; `SessionOpened` and
`Lamp.session()` say that size. What follows a change of size:

| What | How it follows |
|---|---|
| fullscreen and tiled windows | sway sizes them to the new screen |
| floating windows | `keep-windows-on-screen` listens to sway's output events. Once none came for 0.3 s, it moves each floating window that no longer fits, and makes it smaller only if it must. It remembers where the window was, and when the screen grows, puts it back there, as far as the screen allows. A window someone moved in the meantime, by more than 24 pixels, is left where they put it. The commands it sends sway are made of window ids and positions only, never of window titles, which the agent chooses |
| `lamp info` | asks the desktop for its size now, through `lamp-pointer`, and also says its own size when the two differ |
| the recording | does not follow: wf-recorder loses the screen at a change of size ("invalid buffer dimensions"), stays alive, and writes the last picture thousands of times a second. So with recording on, wayvnc runs with `--disable-resizing` and answers every request for another size with "not allowed" (status 1). The agent can reach the VNC socket too; this keeps it from spoiling the recording |

wayvnc 0.9.1 misreads a `SetDesktopSize` message that arrives in pieces. It drops the viewer
("uninterpretable qemu message"), and with `--disable-resizing` the whole desktop crashed, which
ends the session. A viewer must therefore send that message in one write; Genies does. The agent
can reach the VNC socket, so it can end its own session this way; it cannot reach the host by it.

**The agent asks the user to look** with `lamp show "what it shows"`. That sends
`{"op":"show","what":…}` to `/oillamp/sockets/host/desktop.sock`, which the session serves on the
host with `Control.Server` for as long as it runs. The session takes control characters out of
the text, cuts it to 200 characters, and reports `LampEvent.LookAtDesktop`: the terminal of
`oillamp at` prints it, and an application that shows the desktop can open it. Any other request
on that socket is refused. A session that could not open the socket starts anyway, with a warning;
`lamp show` then fails and says the user was not told. It is about the desktop only: a file for the
user goes into the conversation with `send_file` (see "Files in a conversation"), which reports no
`LookAtDesktop`.

The agent's environment points at the display with `WAYLAND_DISPLAY=/run/lamp/wayland-1` and
`DISPLAY=:0`. `_JAVA_AWT_WM_NONREPARENTING=1` stops Swing drawing a second set of decorations.

### The `lamp` helper

| Command | Runs |
|---|---|
| `lamp screenshot [--region X,Y,W,H] [--out FILE]` | `grim`; default output `~/screenshots/screenshot-<time>.png`; prints the path |
| `lamp click X Y [left\|right\|middle] [double]` | `lamp-pointer click`: move to X,Y, press, release |
| `lamp move X Y`, `lamp drag X1 Y1 X2 Y2`, `lamp scroll [X Y] AMOUNT [HORIZONTAL]` | `lamp-pointer …` |
| `lamp type "text"` | `wtype -s 150 -- "text"` |
| `lamp key ctrl+shift+t` | `wtype -s 150 -M ctrl -M shift -k t` |
| `lamp wait-stable [SECONDS]` | a screenshot every 0.5 s until two are identical (default limit 10 s) |
| `lamp info` | the size now (and the desktop's own size, when it differs), renderer, output name and screenshot directory |
| `lamp show "text"` | asks the user to look at the desktop, through the session (see Desktop, above) |
| `lamp dock [list]`, `lamp dock add [LABEL] COMMAND [--icon ICON]`, `lamp dock remove LABEL_OR_COMMAND` | reads and writes `~/.config/lamp/dock.json` (see The dock, below); says when the dock is not running |
| `lamp search [-n COUNT] "query"` | asks SearXNG on `/run/agent/searxng/searxng.sock`, starting it first if it does not answer; prints the top 5 results (or COUNT) as title, link and snippet; fails when there are none and engines failed ([WEB-SEARCH.md](WEB-SEARCH.md)) |
| `lamp fetch [--max N] [--start N] URL` | `lamp-fetch`: a headless Firefox with a profile in `/run/agent/lamp-fetch/`, over Marionette on 127.0.0.1:2828 (a port oillamp never offers under `web.publish`), one fetch at a time; prints the title, URL and the article as Markdown (or the visible text; a PDF through curl and `pdftotext`), at most 20000 characters ([WEB-SEARCH.md](WEB-SEARCH.md)) |

There is no window list: that would need sway's control socket, which the agent must not reach.

### Keys the desktop answers itself

sway answers these on any window. Each runs a sway command, never a program: the config has no
`exec`, `exit` or `reload` binding, and `The_Sandbox_Image_Spec` checks that. The Ctrl+Super keys
that act on one window name it with `[con_id=__focused__]`, so they do nothing while no window
has the keyboard: on the desktop itself, sway would close or minimize every window.

| Keys | sway command | Does |
|---|---|---|
| Super+arrow | `focus left` and so on | gives the keyboard to the window in that direction |
| Super+F, Ctrl+Super+F | `fullscreen toggle` | fullscreen on and off |
| Super+Space | `floating toggle` | floating on and off |
| Ctrl+Super+Q | `kill` | asks the window to close, as its close button would; no process is signalled |
| Ctrl+Super+M | `move container to workspace minimized` | minimizes the window: the workspace "minimized" is never shown, the desktop shows workspace 1 |
| Ctrl+Super+N | `[workspace="^minimized$"] move container to workspace 1, focus` | brings every minimized window back, where it was, with the keyboard; does nothing when none is minimized |

### The dock

`lamp-dock` is a bar centred at the bottom of the desktop, on sway's layer between the wallpaper
and the windows (a gtk-layer-shell window). It keeps no room for itself: every window may cover
it, and it never covers one. It never takes the keyboard.

| | |
|---|---|
| its own buttons | Icon-only Terminal (`foot`), and Firefox (`firefox`) when it is installed |
| the agent's buttons | `~/.config/lamp/dock.json`, a list of `{"label", "command", "icon"}`; `label` and `icon` are optional, but at least one is needed. An icon is a name from the icon themes or an image file. Omit the label for an icon-only button; unavailable icons fall back to a generic application icon. The file is in the agent's home, so it outlives the session |
| reading the file | checked every second; a change of time, size or inode reads it again. A broken file shows a warning on the dock, with the error on hover; items missing a command, or having neither a label nor an icon, are left out, and the warning says how many |
| a click | `bash -lc COMMAND` in the agent's home, in its own session, so the command finds the same environment as the agent's terminal |
| hovering | shows the command |
| a command that exits with a status other than 0 | its button gets an orange border; hovering shows the exit status and the last line it printed, until the next click |
| `/run/agent/lamp-dock.pid` | written once the dock is up; `lamp dock` checks it to tell the agent whether the user sees the buttons |

`lamp dock` writes the file to a temporary file in the same directory and renames it, so the dock
never reads half of it. It does not write over a file it cannot read.
An icon-only button is added with `lamp dock add COMMAND --icon ICON`, replaced by adding the
same command again, and removed with `lamp dock remove COMMAND`. Labelled buttons are named by
their label as before. Labels and icon-only commands identify separate buttons even when their
text is the same; removal takes the labelled button first in that case.

**Pointer input goes through VNC.** `lamp-pointer` connects to the desktop's VNC socket and sends
absolute pointer positions and button presses, the same way your viewer does. It remembers the last
position in `$XDG_RUNTIME_DIR`, so `lamp scroll AMOUNT` scrolls where the pointer last was.
Reaching the VNC socket gives the agent little new: it can already see the screen and send input.
It can also ask for another desktop size, as a viewer can; a recorded desktop refuses.
(`wlrctl` was tried first and failed: its moves are relative, and each call's virtual mouse
disappears when the call ends, taking pointer focus with it.)

**Keyboard input waits 150 ms before the first key** (`wtype -s 150`). Each `wtype` call sends a new
keyboard layout, and X11 applications drop the key that arrives with it.

### Viewer

`vncviewer` connects straight to the Unix socket. `-SendPrimary=0` keeps your X selection out of
the sandbox, `-RemoteResize=0` stops the viewer resizing the desktop, and the clipboard direction
follows `viewer.clipboard` (default `to-agent`: you can paste in, the sandbox cannot copy out).

### Recording

Off by default. With `recording.enabled = true`, the desktop keeps its size (see Desktop), and
wf-recorder writes `.oillamp/recordings/<session>.mkv` at `recording.max_fps` frames per second.
The quality option is called `crf` for software encoders and `qp` for hardware ones (`*vaapi*`, `*nvenc*`, `*qsv*`,
`*_v4l2m2m`). A Matroska file stays playable even if the recorder is killed.

Retention (`RecordingRetentionUtil.select`) runs at every session start and on `oillamp recordings --prune`. A
recording is deleted if it is older than `max_age_days` **or** falls outside the newest
`max_total_gb`. `0` disables either limit. Deletion goes through `podman unshare rm`.

`oillamp recordings <dir>` shows each recording's duration from the file's own timestamps (created
when recording started, last modified when it stopped), so no `ffmpeg` is needed on the host.

### GPU

`DesktopRendererUtil.decide` chooses between hardware (`gles2`) and software (`pixman`) rendering:

- `display.gpu = "off"`: always software.
- `"auto"` (default): hardware only if there is a `/dev/dri/renderD*` node, podman uses crun, the
  node's driver is one of `i915`, `xe`, `amdgpu`, `radeon`, `nouveau`, `virtio_gpu`, and you are in
  the group that owns the node (usually `render`). Otherwise software, with the reason printed. If
  you are not in the group, the exact `usermod` command is printed, not run: it changes your
  account and only takes effect after you log in again.
- `"on"`: like `auto`, but any unmet condition is an error (`OIL-GPU-003`).

Even with hardware chosen, the entrypoint falls back to software if sway cannot start with it.

---

## How each tool is configured

Nothing in the container reads the host directly. Everything a tool needs reaches it through one
of three routes: **baked into the image** (fixed until the image changes), **written by oillamp
each session** into `.oillamp/session/` (read-only in the container), or **passed on a command
line** by the entrypoint or the supervisor.

| Tool | Configured by | Written when, by whom |
|---|---|---|
| podman | the `podman run` arguments | every start, `SandboxPhase.containerArgv`, from `oillamp.toml` (`limits.*`, GPU decision) |
| the image contents | Containerfile build arguments | every build, `SandboxPhase`, from `image.*`, `agent_tools.*` and `.oillamp/image/tools-revision` |
| the entrypoint | `/oillamp/session/runtime.env` | every start, `RuntimeEnvFileUtil.render` |
| sway | `/etc/oillamp/sway/config`, which includes `/run/lamp/output.conf`, `/run/lamp/windows.conf` and `/run/lamp/wallpaper.conf` | the config is in the image; the three includes are written by the entrypoint from `runtime.env` |
| wayvnc | command-line flags, `--config=/dev/null` | every start, the entrypoint (`OILLAMP_VNC_MAX_FPS`) |
| wf-recorder | command-line flags | every start, the entrypoint (`OILLAMP_RECORDING_*`) |
| socat bridges | command-line arguments | every start, the entrypoint (`OILLAMP_PROXY_PORT`, `OILLAMP_FORWARDS`, `OILLAMP_WEB`) |
| sshd | `/etc/oillamp/sshd_config`; `HostKey` and `AuthorizedKeysFile` point into `/oillamp/session/` | config in the image; keys copied by `LampPlanUtil` every start |
| every shell | `/etc/profile.d/oillamp.sh`, reached from `/etc/profile` and from `~/.bashrc` | the script is in the image; it reads `runtime.env`; `.bashrc` is written once by `LampPlanUtil` |
| git | `/etc/gitconfig`, which includes `/oillamp/session/gitconfig` | the include is in the image; the file is written every start by `AgentGitConfigUtil`, from `git.*`; git on the host never reads it |
| outbound ssh | `/etc/ssh/ssh_config.d/50-oillamp-proxy.conf` | in the image |
| foot (in-sandbox terminal) | `/etc/xdg/foot/foot.ini` | in the image |
| pi | `~/.pi/agent/` plus `EDENAI_*` from the profile | installed in the image, copied into the home by the entrypoint once |
| opencode | `/usr/local/share/oillamp/opencode/opencode.json` via `OPENCODE_CONFIG` | written during the image build |
| SDKMAN | `~/.sdkman/etc/config` (questions off) | installed in the image, copied into the home by the entrypoint once |
| SearXNG | `/etc/searxng/settings.yml`; socket and secret key from `lamp search` | in the image; started by the first `lamp search` of a session |
| `lamp fetch`'s Firefox | `/usr/local/lib/oillamp/lamp-fetch-prefs.js`, plus proxy and Marionette port, as `user.js` of a temporary profile | in the image; a new profile for each fetch, deleted afterwards |
| the agent | `~/AGENTS.md` | every start, `AgentGuideUtil`, from the live configuration |
| ssh on the host | `.oillamp/ssh_config`, `.oillamp/known_hosts` | every start, `LampPlanUtil` |
| the terminal emulator | its argument template in `TerminalEmulatorUtil` | chosen each session from `terminal.*` |
| vncviewer | command-line flags | each time a viewer opens, `VncViewerUtil`, from `viewer.*` |
| the egress proxy | the `[network]` table | read at start into a `NetworkPolicy` value |

### `runtime.env`

`RuntimeEnvFileUtil.render` writes `.oillamp/session/runtime.env`, which the entrypoint and every shell
read. Every value is single-quoted, a single quote inside is escaped as `'\''`, and values
containing a line break are refused, because a root shell executes this file. Keys are sorted so
the file is stable.

Contents: `OILLAMP_SESSION`, `OILLAMP_AGENT_ID`, `OILLAMP_LAMP_NAME`,
`OILLAMP_DISPLAY_WIDTH/HEIGHT/SCALE`, `OILLAMP_WINDOWS`, `OILLAMP_WALLPAPER`, `OILLAMP_BACKGROUND`, `OILLAMP_RENDERER`, `OILLAMP_VNC_MAX_FPS`,
`OILLAMP_RECORDING_ENABLED/CODEC/CRF/MAX_FPS`, `OILLAMP_PROXY_PORT`, `OILLAMP_MODEL_PORT`, `OILLAMP_MODEL_EU_ONLY`, `OILLAMP_FORWARDS`
(`name:port name:port`), `OILLAMP_WEB` (the published web ports, `name:port name:port`, empty with `web.publish = "off"`), the LLM variables when configured, and `EDENAI_MAX_TOKENS` when it is set
on the host (`RuntimeEnvFileUtil.INHERITED_FROM_HOST`). The model key is never in it: it stays on the host,
and the relay adds it to each model request. `EDENAI_BASE_URL`, `EDENAI_API_KEY` and
`EDENAI_EU_ONLY` are set by the sandbox's profile, never copied from the host.

---

## How the Java code is organised

About 12,500 lines in three packages: the engine, `dev.oillamp`; `dev.cli`, the inputs and outputs of the
system as public immutable values (`CliCommand`, `LampId`, `LampEvent` and the values they hold); and `dev.lamp`,
the behaviour an application that embeds oillamp needs (`LampClient`, `Lamp`, `LampLauncher`, `LampRunHandle`).

### The public types

| Type | Package | Why it is public |
|---|---|---|
| `OilLamp` | `dev.oillamp` | The entry point. `OilLamp.on(machine).run(argv)` is the whole tool. |
| `Machine` | `dev.oillamp` | Everything oillamp does to the outside world goes through it, so a caller (a test, a future GUI) must be able to supply one. |
| `LampEvent` | `dev.cli` | The stream of things oillamp reports. An application renders these itself. |
| `LampProblem` | `dev.cli` | Structured errors, so a caller can inspect them rather than parse text. |
| `LampExitStatus` | `dev.cli` | The process exit codes, by name. |
| `Lamp` | `dev.lamp` | An application's handle on a lamp: starts the engine as `oillamp at <dir> --embedded` in a separate process, reads its events, runs commands in the sandbox (`exec`), names the desktop's VNC socket (`desktop()`), and ends the session on `close()`, unless it was left running (`leaveRunning()`). `LampClient.join(dir)` returns the same handle on a session that is already running, through `oillamp follow <dir> --embedded`; closing that one ends nothing, and `stop()` ends the session for either. |

`LampEvent`, `LampProblem` and `LampExitStatus` are in `dev.cli` because both the engine and an
application embedding it use them, and they are values. An event writes and reads its own JSON there, with a
small reader and writer of its own, since `dev.cli` imports nothing but the JDK, sprouts and itself;
`The_Shape_Of_The_Code_Spec` enforces that and lists the public types. `dev.lamp` never imports `dev.oillamp`.

`LampClient` (`dev.lamp`) sends a `CliCommand`: `LampClient.local().run(command)` runs
`command.arguments()` as a short-lived engine process and reads the answer `R` of a
`CliCommand.Answered<R>` from the events, in one `switch`. What never goes on a command line travels beside
it, as the command says: `standardInput()` is written to the engine's standard input (the TOML of
`config apply -`, a prompt as `LampPrompt.toJson`, a tool's answer) and `environment()` is the engine's
environment (the model's key, the agent's instructions and the checker's). The records hold that text, the
secrets as `CliCommand.Secret`, which prints as `***secret***`; the engine's reading of a command line gives a
command without the text, since it holds only `-`, `--prompt-stdin` or the name of the variable.
`Config.ShowEffective` and `Config.Apply` answer with the lamp's `LampConfig`, and a `ConfigText.Patch` changes it
(`LampConfig.Patch`, whose lists replace the file's).

`LampClient.at(At)` starts a session, as `oillamp at <dir> --embedded`, and returns the `Lamp` that holds it;
`At.of(dir)` and its `with...` methods build the command, `withMcpToken(server, token)` giving the token for an
MCP server in the engine's environment, `OILLAMP_MCP_TOKEN_<SERVER>`, where it wins over the server's
`bearer_token_env` and is written nowhere. `LampClient.join(dir)` joins one that runs, and
`LampClient.isRunning(dir)` says whether a lamp has one. `LampDirectory` and the per-command methods of
`Lamp` are gone (steps 6a and 6b of `docs/API-REDESIGN.md`). A `Lamp` that is held has `client()`, a
`LampClient` with its launcher and listeners, and keeps `stop()`, which also waits until the lamp has heard
its engine end.

Everything else is package-private, and the compiler enforces it. Sub-packages of the engine would
need public types to talk to each other, which is why the engine is one package. The tests live in
package `oillamp`, so they can only use the public types, like any other caller.

### Deciding versus doing

Most classes only **decide**: they take values and return values, with no file access, processes,
clock or randomness. A few classes **do**. `The_Shape_Of_The_Code_Spec` fails the build if any class
outside this list uses `java.nio.file.Files`, `ProcessBuilder`, `Process`, `SecureRandom`, `Thread`
or `System`:

`RealMachine`, `SimulatedMachine`, `Machine`, `FilesystemUtil`, `LampLock`, `HostProbeUtil`, `StepRunnerUtil`,
`HostPhase`, `LampPhase`, `CommandExecutionUtil`, `ConsoleRenderer`, `OilLamp`, `Supervisor`,
`Relay`, `Control`, `Egress`, and `Lamp` in `dev.lamp`.

By convention, time comes from `Machine.now()`, never `Instant.now()`; the check does not look for
it.

### The `Machine` interface

`Machine` is the only way the program runs commands, reads system files (`/etc/os-release`,
`/etc/subuid`, `/proc/…`), looks up executables, asks the time, makes random ids and opens windows.

- `RealMachine` does these things for real. Every command gets an argument list (never a shell
  string) and a timeout; on timeout, the process and its children are killed. Commands marked
  `shieldedFromSignals()` run under `setsid --wait`, so a second Ctrl-C cannot kill the cleanup.
- `SimulatedMachine` pretends to be a machine described in a test ("Ubuntu 24.04, no podman, sudo
  needs a password"), with realistic command output so the real parsers are tested. It simulates
  the container well enough for a whole session: on `podman run` it binds real Unix sockets and
  writes `ready.json`.

Files **inside the lamp** are not behind `Machine`. They go through `FilesystemUtil`, which touches the
real disk even in tests, because the lamp's security depends on real permission bits, ownership
and symlinks.

### Plans and steps

A `Step` (in `Step.java`) is a record describing one change: `CreateDirectory`, `WriteFile`,
`InstallPackages`, `ChownForContainer`, `RunContainer`, and so on. A `Plan` is an ordered list of
steps. A startup phase may run several plans or none, so `StartupPhaseUtil` reports the phase around
all of its work, not the plans. Each step describes itself in one line (`describe()`) and in detail (`detail()`).
Adding a kind of step fails to compile in `describe()`, `detail()` and `StepRunner.perform()` until
all three handle it; their `switch` statements have no `default` on purpose.

### Problems and results

Expected failures are values, not exceptions.

- `LampProblem` has a code (`OIL-AREA-NNN`), a severity (`INFO`, `WARNING`, `ERROR`), a title, what
  happened, why it matters, evidence (a command and its output, a file, a value, a config location)
  and fixes (a description and, optionally, a command to paste).
- `ProblemCatalogUtil.java` is the catalogue: one factory method per problem, with its fixed wording.
- `Result<T>` is either `Ok(value, warnings)` or `Err(problems)`. `Result.combine` and `Result.all`
  collect problems from independent checks, so a user with three mistakes sees all three at once.

### Events and the console

oillamp never prints directly. Everything it says is a `LampEvent` (`Ok`, `Info`, `StepPlanned`,
`Warning`, `Failure`, `Summary`, `Answer`, …). `OilLamp.run` sends each event to `ConsoleRenderer`,
to any listener registered with `observedBy`. `Context` carries the event sink, the presentation and whether it is a dry run through one run.

**The activity line.** While a step runs, `ConsoleRenderer` shows a spinner, the elapsed time, the
step and the latest line of its output on the terminal's last row, redrawn every 120 ms by a daemon
thread. It is only drawn when standard output is a terminal, and never during steps that may run
`sudo`, because redrawing would overwrite the password prompt. It must never wrap: the width comes
from `$COLUMNS` or `stty size`, long lines are shortened with "…", automatic wrapping is turned off
while drawing (`ESC[?7l`, back on with `ESC[?7h`), and control characters in the step's output are
removed.

Startup, shutdown and manual saves report `StepStarted` with kind `SaveLamp` before reading the
lamp's files, so the activity line also runs while saving state. On a terminal, the saving message
and elapsed time are temporary: the resulting `Saved`, unchanged-state `Info`, or save problem
clears the activity line. When output is redirected, the renderer prints a plain saving message
instead, explaining that it may take a while.

### Class map

| Area | Classes |
|---|---|
| Entry and commands | `OilLamp`, `CliCommand`, `CommandExecutionUtil`, `Context`, `ConsoleRenderer`, `IntroductionTextUtil` (the texts of `oillamp about` and `oillamp guide`) |
| The outside world | `Machine`, `RealMachine`, `SimulatedMachine`, `FilesystemUtil`, `LampLock` |
| Host phase | `HostPhase`, `HostProbeUtil`, `HostPlanUtil`, `HostFacts`, `HostRequirements`, `SubIdRangeUtil`, and fact records `OsRelease`, `UserInfo`, `GraphicalSession`, `PodmanFacts`, `UserNameSpaceFacts`, `SubIdFacts`, `SudoFacts`, `GpuFacts`, `TerminalCandidate`, `IdRange`, `DistroFamily`, `Installing` |
| Lamp phase | `LampPhase`, `LampPlanUtil`, `LampDirectoryUtil`, `LampState`, `LampLayout`, `LampLocationUtil`, `LampMeta`, `AgentId`, `SessionId`, `DirListing`, `RecordingRetentionUtil`, `RecordingFile` |
| History | `History` (reads the agent directory, writes and reads the repository), `GitObjectUtil` (git's object format and the commit messages, pure) |
| Schedule and runs | `AgentRunner` (the queue, the schedule watcher, the agent's requests), `Harness` (pi over ssh, and the session's model and instructions in pi's files), `PiSetupUtil` (what goes into those files, pure), `Schedule` and `ScheduledJob` (the jobs and their rules, pure), `ScheduleBook` (the file), `CronExpression`, `TimeNotationUtil` (times as people write them), `WakePromptUtil` (a run's prompt, pure); in `dev.lamp`, `InternalPiSessionFileUtil` (pi's session files as `LampConversation`, pure) |
| Configuration | `ConfigLoadingUtil`, `ConfigTree`, `ConfigSection`, `ConfigSource`, `ConfigDefaultsUtil`, `LampConfig`, `GeneratedFileTextUtil`, and value types `GpuMode`, `ClipboardMode`, `TerminalProfileId`, `WindowLayout` |
| Plans | `Plan`, `Step`, `StepRunnerUtil`, `PosixMode` |
| Errors and events | `LampProblem`, `ProblemCatalogUtil`, `Result`, `LampEvent`, `LampExitStatus` |
| Shared | `JsonUtil` (every JSON file, message and answer goes through it) |
| Image and container | `SandboxPhase`, `SandboxImageFilesUtil`, `ImageTag`, `ContainerName`, `RuntimeEnvFileUtil`, `ReadyInfo`, `AgentGuideUtil`, `DesktopRendererUtil` |
| Session | `Supervisor`, `SessionMachine`, `SessionState`, `SessionEvent`, `SessionAction`, `Relay`, `Control`, `SandboxSshUtil`, `TerminalEmulatorUtil`, `VncViewerUtil` |
| Network | `Egress`, `NetworkPolicyUtil`, `NetworkPolicy`, `Rule`, `Decision`, `HostPattern`, `Cidr`, `IpAddress`, `PortRange`, `HostAndPort`, `Forward` |
| Host access | `HostAccess` (the socket and the order of a request), `HostTool` (the tools, their tiers, and how a request and a verdict are read), `HostPaths` (resolving a path against the allowlists), `HostAccessChecker` (the model call), `HostAccessTools` (the effects on the host), `HostAccessProblems`, `OldConfigUpgradeUtil` (the keys of older lamp files; to be removed) |

---

## Supervised host access

Built as described in [HOST-ACCESS.md](HOST-ACCESS.md); this is where it sits in the running
session.

The session serves `sockets/host/host-access.sock` only while `host_access.may` is not `"nothing"`. It is an
MCP server (the Model Context Protocol, which agent harnesses use to find and call tools they do
not have built in). The pi extension `oillamp-host-access.js` only registers it with pi
(`pi.registerMcpServer("oillamp", …)`): pi starts `socat STDIO UNIX-CONNECT:/oillamp/sockets/host/host-access.sock`
and speaks MCP over its standard input and output, one JSON-RPC message per line. The socket is
`0600` and the agent's, so no bridge run by the sandbox's `lamp` user could reach it, and the
`socat` pi starts runs as the agent.

```
 pi ── stdin/stdout ── socat ── host-access.sock ──▶ HostMcp ──▶ HostAccess ──▶ HostAccessTools
                                                     (adapts)    (decides)      (does)
```

`HostMcp.Server` keeps one thread per connection, which reads lines, and one per `tools/call`,
which waits on the gate, so a call waiting for a person does not stop the connection from reading
the next call or a cancellation. What to do with one message is `HostMcp.decide`, a pure function
of the connection's stage (`Fresh` until `initialize`, then `Initialized`) and the message, read
into `HostMcp.Incoming`. It answers `initialize`, `ping`, `tools/list` and `tools/call`; anything
else is a JSON-RPC error. Which tools are listed, their descriptions and their argument schemas
come from `HostToolKind`, the one catalogue; `HostTool.read` holds every call to the same
parameters.

`HostAccess.answer(HostTool, withdrawn)` is the order in which a request becomes an effect, and it
returns an `Answer`: `Done`, `Refused` or `Failed`. `HostMcp` writes each as a tool result, with
`isError` for the last two.

1. `HostTool.read` turns the call's JSON arguments into a tool request, or the call is refused
   before anything else, as a JSON-RPC error. A call that is not a request is not logged.
2. `HostTool.closedBecause` refuses a request in a tier `host_access.may` closes: no commands, no
   writing, no pages opened.
3. `HostPaths.locate` resolves every path it names on the host (`~` is the probed user's home;
   `.` and `..` are refused), then anything inside the lamp or its state is refused, compared
   with links followed on both sides. `HostPaths.within` checks the allowlists, compared name by
   name with links followed on both sides: a path a request reads (`HostPaths.Use.READ`) must be in
   `read_allowlist` or `change_allowlist`, and one it changes (`CHANGE`) in `change_allowlist`.
   A path outside them is refused, or, when `host_access.guards` end with the user, marked for the
   person. For `host_bash` that path is the directory it runs in, and only that, and it counts as
   changed.
4. What the tool rules out by itself: `host_show` of a file the desktop would run
   (`HostAccessTools.whyNotShown`), `host_copy_out` from outside the sandbox's home,
   `host_copy_in` to outside it (`HostAccessTools.inAgentHome`), and a command
   longer than the checker is shown whole (`HostTool.LONGEST_COMMAND_TEXT`).
5. Unless `host_access.guards` is `"allowlists"`, `HostAccessChecker.check` asks the model, in a
   conversation of its own, and `HostTool.verdict` reads the answer; anything unreadable, untimed,
   or unreachable is a refusal. With `"allowlists"` no model is asked at all.
6. When the guards are `"allowlists_checker_user"`, a command, and an allowed request outside the
   allowlists, goes to the person as a `Question.HostRequest` (see "Asking the person" below).
7. `HostAccessTools.perform` does the work, after the paths are resolved once more. The agent can
   swap a folder in a mounted workspace for a link at any moment, also after that, so the tools
   that read or write a file on the host never open it by its path: `FilesystemUtil.openCheckedDirectory`
   opens the resolved path one directory at a time and refuses a link at each, and the file is
   read, or written and renamed, through the handle on its directory. Two things still go by path:
   making a missing directory (an empty one could appear elsewhere), and what another program is
   given, the file `host_show` opens and the directory `host_bash` starts in. Opening a directory
   this way needs permission to read it, so a file in one that may only be passed through (`--x`)
   is not reached.
   `host_copy_in` writes into the agent's home with `FilesystemUtil.replaceInAgentHome`, one
   directory at a time through handles that refuse links, as oillamp writes its own files
   there; a link at the file itself is replaced, not written through. A command runs
   as `env -u <secret> … bash -c <command>` in its directory, with oillamp's environment minus
   the variables `HostAccess.secretVariables` names (the model key, the `bearer_token_env` of
   each MCP server, and the variables an application named for its checker instructions and the
   agent's instructions).

A call is withdrawn when pi sends `notifications/cancelled` for it, or its connection closes:
`HostMcp` completes the call's `withdrawn` future. The gate looks at it after the checker, after
the person, and just before the effect, and a withdrawn call is refused there. A command already
running is stopped: it runs on a thread of its own, which the withdrawal interrupts, and
`Machine.run` stops a command with everything it started when its thread is interrupted. The
request's own thread is never interrupted, because an interrupt also closes the next channel that
thread writes to, such as the session's events.

The run a request is judged by is the one `AgentRunner` is working on; the request does not name
it. What each run was asked and did is a value in the session state (`SessionState.runs()`),
written by the event loop from `SessionEvent.RunBegan`, `RunToolCalled` and `RunThought`, which
the runner posts only while host access is on; the gate reads it, so the activity has one writer
like everything else in the session. Every request is written to
`.oillamp/logs/host-access-<session>.jsonl`.

The extension in the sandbox is written with how long pi should wait for one call
(`AgentGuideUtil.hostAccessTools`): the checker's patience, the person's, and the longest command,
with a minute to spare. pi's own default of 60 seconds would give up on calls the host is still
carrying out.

The checker reaches the model service as `Egress` does, with the same key read on the host, so the
sandbox holds neither. Its model is the lamp's `checker_model` when the file names one, and
otherwise the model the agent answers with, read from the session's runner for every request
(`HostAccessChecker.forSession`, `AgentRunner.model`), so it follows `oillamp agent <dir> model`. A session
with a checker among its guards and neither is refused as it starts (`LampPhase.hostAccessInForce`,
`OIL-HOSTACCESS-015`); one whose guards are `"allowlists"` needs no model.

A lamp whose `oillamp.toml` still has the `[host_access]` keys of an older oillamp (`enabled`,
`requirements`, `roots`, `commands`, `allow_additive`, `ask_the_user`, `executables`) is
converted as it is read: `OldConfigUpgradeUtil.upgraded` turns the parsed table of every
configuration file into the new keys inside `ConfigLoadingUtil.loadAndParseTomlFromDiskAndDefaults`, and
`LampDirSetupUtil.upgradeLampFile` rewrites the lamp's own file once with
`OldConfigUpgradeUtil.upgradedText`, which changes only those lines, except in a dry run, and
only while it holds the lamp's lock (`.oillamp/lock`): a rewrite of the old settings must not land
after a change `oillamp config <dir> apply` made, and a running session holds the lock anyway. A file
with nothing to convert is left without taking the lock, because every command that reads the
configuration comes there, and an application such as Genies runs those while it starts the lamp,
whose start the lock would then refuse as busy. The
user's `~/.config/oillamp/config.toml` is never rewritten. The mapping is in the class's comment
and in [HOST-ACCESS.md](HOST-ACCESS.md#configuration). The same class moves the old
`viewer.open_on_start` to `open_on_start.viewer`. All of it is a retrofit that a future version will
remove.

### Asking the person

Some decisions belong to the person at the session. Each is a `Question`, a sealed type with two
cases: `Question.HostRequest` (a host request the checker allowed) and `Question.PublishPort` (a
port the agent opened, with `web.publish = "ask"`). A question's `text()` is
what the person sees and answers by, and also its key while it waits. For a host request
it is all of what they would allow: the whole command, the text of a write or an edit, and the real
path where the one the agent wrote leads through a link. The terminal prints it whole, each line
behind a `│` and wrapped behind a `┆`, with invisible characters written as codes such as `\x1b`.

1. Whoever needs the answer calls `Supervisor.awaitAnswered(question)`, which keeps one future per
   question text and posts `SessionEvent.QuestionAsked`.
2. `SessionMachine` asks one question at a time, and only while the session runs: it records the
   question in `SessionState.Running.asked` and returns `SessionAction.AskTheUser`. Any other
   question is declined at once with `SessionAction.DeclineQuestion` and the reason ("the person is
   already being asked…", "the session is not running…"), so whoever asked hears why rather than
   waiting.
3. The supervisor turns `AskTheUser` into the public event for that kind of question, with an
   exhaustive switch: `LampEvent.HostAccessAsked` for a host request, `LampEvent.WebPortAsked`
   for a port.
4. The supervisor gives each waiting question an id, `question-<n>`, counted per session, which
   `HostAccessAsked` and `WebPortAsked` carry. The answer comes back on the control socket as the
   request `answer`, naming that id, from `oillamp agent <dir> allow|deny <question>` or
   `Lamp.decidePermission`. An id that no longer waits, answered or timed out, is refused, so a late
   answer never decides a later question with the same words; the text only keeps the same question
   from being asked twice at once. No answer within
   `Question.PATIENCE` (60 s) is a no, and so is the session ending.
5. However it ends, the future posts `SessionEvent.UserAnswered`; the state machine clears `asked`
   and announces the answer in the question's area (`host access` for a host request, `web` for a
   port). The control reply names the area too, so that `oillamp agent <dir> allow` and `deny` print it.

## Packaging

`./gradlew singleFile` produces `build/dist/oillamp`, one executable of about 40 MB:

1. `jlinkRuntime` builds a reduced Java runtime with `java.base`, `java.desktop` (used by Sprouts),
   `java.sql` (used by Jackson) and `jdk.charsets` (added by hand, because character sets are
   loaded by name).
2. The runtime and all jars are packed into a reproducible `tar.gz` (sorted names, fixed times and
   owners), so the same source gives the same file.
3. `src/packaging/launcher.sh` is put in front of the archive, with the version and a 16-digit
   fingerprint of the archive filled in.

When run, the launcher unpacks itself once into `~/.cache/oillamp/<version>-<fingerprint>/`
(through a temporary directory and a rename, so two starts at once cannot see a half-unpacked
copy), then `exec`s the bundled Java, so Ctrl-C reaches Java directly. Later starts take about
140 ms. `oillamp --where` prints the directory; deleting the file and that directory uninstalls
oillamp. To read just the script part of the built file:

```sh
sed -n '1,/^__OILLAMP_PAYLOAD_BELOW__$/p' build/dist/oillamp
```

`./gradlew installDist` produces a conventional `bin/` and `lib/` layout in `build/install/`, for
development. It needs a JDK 27 on the machine.

---

## Configuration reference

Configuration is TOML. Three layers are merged, later ones winning:

1. built-in defaults (`ConfigDefaultsUtil`),
2. `~/.config/oillamp/config.toml` (optional, for every lamp),
3. `<lamp>/oillamp.toml` (must contain `schema_version = 1`).

Tables merge key by key. **Arrays replace**: if a lamp lists `network.rules`, it gets exactly those
rules and none from the global file. So does the table `web.ports`, which is a list of ports by
name rather than a group of settings. Unknown keys are errors, with a suggestion for the nearest
known key. `ConfigLoadingUtil` reads the merged tree with `ConfigSection`, which records every problem
with its file, key path (such as `network.rules[0].cidrs`), value and expectation, and keeps going,
so all problems are reported together.

For provisioning, `oillamp at <dir> --apply-config <file>` or
`oillamp at <dir> --apply-config-toml 'network.default = "deny"'` merges supplied TOML into
the lamp's file before starting the sandbox. For example, a setup file can supply
`[[network.mcp]]` entries on the lamp's first start. MCP servers merge by name, with a
supplied entry replacing the entire entry of the same name, and `[[skills]]` entries the same way
by `pull_from`; `network.rules` is replaced
as a whole if supplied. User-wide values that the lamp inherits are not copied into its
file. Oillamp validates the effective settings before saving. `--dry-run` previews the
merged settings without saving them.

**How the file is written.** A lamp's `oillamp.toml` is also the documentation of the settings, so
oillamp writes every setting into it, laid out after the template in `GeneratedFileTextUtil`: a
setting the lamp sets is an active line with the template's comment beside it, and every other
one is commented out with its default, `# width  = 1920`, which shows it without setting it, so
that the user-wide file still reaches the lamp. `TomlConfigFileWriterUtil` writes the whole file
anew, for a new lamp and whenever applied TOML changes one; `TomlConfigFileLayout` reads the file it
replaces line by line and gives each comment to the part it belongs to: a comment directly above a
table's header, a setting or an array's table, a comment beside a value, or notes that stand
apart after an empty line. The file's comments win over the template's, so a user's comment stays
with its setting, and a comment whose part is gone, or a commented-out rule that is not a default,
stays as a note.

**One way to change settings.** Every change goes this way: `oillamp at --apply-config` and
`--apply-config-toml` as the lamp starts, and `oillamp config <dir> apply <file>` and
`apply-toml <text>` while it sleeps, which merge the same way and start nothing, refused while a
session runs. An application's settings pages use `Config.ShowEffective`, which answers with the
whole `LampConfig` as one `LampEvent.ConfigReported`, and `Config.Apply` with a
`ConfigText.Patch(LampConfig.Patch)`, which passes the patch as TOML on standard input to
`config <dir> apply - --patch`, so that no checker instructions show among the machine's processes.
A patch merges like any TOML, except that each list in it replaces the file's list as a whole,
the MCP servers too, which other TOML merges by name: that is how a server is removed.
`LampConfig` keeps the lamp's own MCP servers apart from the user-wide file's, which it only
shows.

"Used" says whether the code acts on the setting today. Settings marked "no" are accepted and
checked but have no effect yet; they are listed under "Known gaps" in STATUS.md.

| Key | Default | Meaning | Used |
|---|---|---|---|
| `display.width`, `display.height` | 1920, 1080 | desktop size (640–7680 × 480–4320) | yes |
| `display.scale` | 1.0 | output scale (0.5–4.0) | yes |
| `display.gpu` | `"auto"` | `auto`, `on`, `off` | yes |
| `display.windows` | `"floating"` | `floating` or `tiling` | yes |
| `display.wallpaper` | `"waves-dark"` | `lamp`, `waves`, `waves-light` or `waves-dark` | yes |
| `display.background` | `""` | the colour the wallpaper is drawn on, `#rrggbb`; empty for the wallpaper's own | yes |
| `open_on_start.shell` | true | open the shell window when the session starts; `--spawn-shell` and `--no-shell` win over it | yes |
| `open_on_start.viewer` | true | open the viewer when the session starts; `--spawn-viewer` and `--no-viewer` win over it | yes |
| `open_on_start.opencode_web` | false | start OpenCode's web interface and open it in the browser; `--spawn-opencode-web` and `--no-opencode-web` win over it | yes |
| `viewer.clipboard` | `"to-agent"` | `to-agent`, `both`, `none` | yes |
| `viewer.view_only` | false | the viewer shows but sends no input | yes |
| `viewer.max_fps` | 30 | wayvnc frame rate limit (1–120) | yes |
| `terminal.profile` | `"auto"` | a terminal from the table, or `auto` | yes |
| `terminal.command` | (unset) | custom argv with `{cmd}` and optional `{title}` | yes |
| `recording.enabled` | false | record the desktop | yes |
| `recording.codec` | `"libx264"` | wf-recorder codec | yes |
| `recording.crf` | 30 | quality, 0–51, lower is better | yes |
| `recording.max_fps` | 10 | recording frame rate (1–60) | yes |
| `recording.max_age_days` | 14 | delete older recordings; 0 = no limit | yes |
| `recording.max_total_gb` | 20 | keep the newest up to this size; 0 = no limit | yes |
| `limits.memory` | `"16g"` | `podman --memory` | yes |
| `limits.cpus` | 0 | `podman --cpus`; 0 means host CPUs minus one | yes |
| `limits.pids` | 8192 | `podman --pids-limit` | yes |
| `network.default` | `"allow"` | decision when no rule matches | yes |
| `network.log_allowed` | true | write allowed connections to the network log | yes |
| `network.console_denied` | true | print denials in your terminal | yes |
| `[[network.rules]]` | two deny rules | see "The policy" above | yes |
| `[[network.forwards]]` | none | see "Forwards" above | yes |
| `[[network.mcp]]` | none | MCP servers for pi and opencode: `name`, `url`, `bearer_token_env` (`""`), `description` (`""`); merged by name with the user's file. See "MCP servers" above | yes |
| `[[skills]]` | none | git repositories, or folders on the host, whose skills pi and opencode get at each start: `pull_from` (an address, or a path from `/` or `~/`, copied as it is), `ref` (`""`, the default branch), `include` (`["*"]`); merged by `pull_from` with the user's file. `SkillPullUtil` pulls them on the host | yes |
| `web.publish` | `"listed"` | `off`: none; `listed`: the ports in `web.ports`; `ask`: those, and each port the agent opens once you allow it; `any`: those, and every port the agent opens. See "Published web servers" above | yes |
| `web.ports` | `{ opencode = 4096 }` | name = port inside the sandbox, published to the host's browser; a later file replaces it as a whole, like an array | yes |
| `model.service` | `"https://api.eu.edenai.run"` | where oillamp sends the sandbox's model requests, with the key; `https://`, or `http://` only on this machine's loopback; a path, such as `/v1`, replaces the sandbox's `/v3`; harnesses keep only EU models when it is Eden AI | yes |
| `model.key_env` | `"EDENAI_API_KEY"` | the host environment variable holding the model key, read when a session starts | yes |
| `git.identity` | `"genie"` | the name and email on the agent's commits: `"genie"` is `genie agent <genie@<lamp id>>`, `"host"` copies your global `user.name` and `user.email` each start, `"custom"` uses `git.name` and `git.email`, `"none"` gives none, so git in the sandbox cannot commit; the agent's `~/.gitconfig` and a repository's own setting still override it | yes |
| `git.name`, `git.email` | `""` | the identity for `identity = "custom"`, which needs both | yes |
| `llm.forward` | `""` | name of a forward; sets `OILLAMP_LLM_BASE_URL`, `OILLAMP_LLM_MODELS`, `OILLAMP_LLM_PROVIDER` | yes |
| `llm.base_path` | `"/v1"` | appended to the forward's URL | yes |
| `llm.models` | `[]` | put into `OILLAMP_LLM_MODELS` | yes |
| `llm.provider_name` | `"company"` | put into `OILLAMP_LLM_PROVIDER` | yes |
| `llm.api_key_env`, `llm.api_key_file` | | where to read an API key on the host | **no** |
| `agent_tools.install` | `["opencode","pi"]` | harnesses installed into the image (part of the image hash) | yes |
| `agent_tools.versions` | `latest` for both | `latest` or an exact release for `opencode` and `pi`; becomes the npm package version, and part of the image hash | yes |
| `agent_tools.max_parallel_subagents` | `4` | how many subagents pi's `spawn_agents` tool runs at once, from 0 to 32; 0 leaves pi without the tool. Written into `~/.pi/agent/extensions/oillamp-subagents.js` each session, not into the image | yes |
| `image.base` | `"docker.io/library/debian:trixie"` | base image | yes |
| `image.node_version` | `"24"` | Node.js major version | yes |
| `image.jdk_package` | `"temurin-25-jdk"` | JDK apt package | yes |
| `image.extra_apt_packages` | `[]` | extra apt packages in the image | yes |
| `image.extra_setup_script` | `""` | a bash script run as root while the image is built, after the harnesses and before oillamp's last steps; part of the image hash; a failure fails the build. See "A lamp's own tools" above | yes |
| `environment.prepend_to_path` | `[]` | absolute directories put in front of the agent's `PATH`, the first first, behind `~/.local/bin`; applied at each start, not part of the image hash | yes |
| `environment.variables` | `{ OPENCODE_DISABLE_FREE_MODELS = "1" }` | environment variables of the agent's shells, merged by name with the user's file and the default, which hides opencode's own free models (`"0"` offers them again); names the sandbox sets itself are refused | yes |
| `host.auto_install` | true | allow installing host packages (`false` works like `--no-install`) | yes |
| `timeouts.container_ready_seconds` | 60 | wait for `ready.json`; twice as long straight after an image build | yes |
| `timeouts.terminal_connect_seconds` | 60 | wait for the terminal to connect | yes |
| `timeouts.stop_seconds` | 15 | `podman stop --time` | yes |
| `schedule.enabled` | false | jobs wake the agent while a session runs; the agent gets its scheduling tools. `oillamp at <dir> --enable-scheduling` turns it on for one session | yes |
| `schedule.max_agent_jobs` | 10 | how many jobs the agent may have at once (0–100) | yes |
| `schedule.min_agent_interval_minutes` | 15 | the shortest time between two runs of one of the agent's jobs | yes |
| `schedule.max_agent_days` | 14 | how far ahead the agent may schedule, and when its jobs end at the latest (1–366) | yes |
| `schedule.max_agent_runs_per_day` | 48 | runs of the agent's jobs in any 24 hours; more are skipped (0–1440) | yes |
| `schedule.max_run_minutes` | 30 | any run, yours too, is stopped after this (1–1440) | yes |
| `schedule.notes_max_kb` | 8 | how large the agent's `HANDOVER.md` may be; the prompt shows no more (1–1024) | yes |
| `schedule.max_delay_minutes` | 30 | a job's run found later than this after its time is missed, not made, and reported as `RunMissed`; 0 = no limit (0–10080) | yes |
| `host_access.may` | `"nothing"` | what the agent may do on the host through oillamp: `"nothing"` (off: no socket, no tools), `"read"`, `"read_change"` (also write files, copy them out, open pages, notify) or `"read_change_run"` (also run commands) ([HOST-ACCESS.md](HOST-ACCESS.md)) | yes |
| `host_access.guards` | `"allowlists_checker"` | what each request passes first, in order: `"allowlists"`, `"allowlists_checker"` (then the checker model) or `"allowlists_checker_user"` (then the user too, for every command and for a path outside the allowlists) | yes |
| `host_access.read_allowlist` | `["~"]` | folders the agent may read; each includes everything below it, links followed; `~`, `~/…` or absolute | yes |
| `host_access.change_allowlist` | `["~"]` | folders the agent may read and change, and run commands in; written the same way | yes |
| `host_access.checker_instructions` | `""` | the user's own words, the only thing the checker judges by; required when the guards include the checker and `may` is not `"nothing"` | yes |
| `host_access.checker_model` | `""` | the model that judges, as the service names it; empty means the model the agent answers with | yes |
| `host_access.max_read_bytes` | 65536 | how much of one host file the agent may be handed (1–16777216) | yes |
| `acp.client_may_connect` | true | whether `oillamp acp` serves this lamp; read with each request of a client, as the other `acp` keys are | yes |
| `acp.client_may_see_conversations` | `"begun_over_acp"` | the conversations a client lists, opens, renames and deletes; or `"all"` | yes |
| `acp.client_may_send_pictures` | true | whether a client's prompt may have pictures | yes |
| `acp.client_may_send_file_contents` | true | whether a client's prompt may have the contents of files, and not only links | yes |
| `acp.client_may_approve_host_access` | true | whether the person is asked about host access in the client, for the runs it started | yes |
| `acp.client_may_provide_mcp_servers` | `[]` | the names of the client's MCP servers the agent may use; they run on the host, outside the sandbox and `[host_access]` | yes |
| `autosave.startup` | false | save the lamp as a session starts, before the sandbox runs | yes |
| `autosave.shutdown` | false | save the lamp as a session ends, after the sandbox has stopped | yes |
| `autosave.before_run` | true | save the lamp just before a run wakes the agent | yes |
| `autosave.after_run` | true | save the lamp as a run ends; the next job's prompt reads the runs from these | yes |
| `autosave.chat_quiet_minutes` | 10 | save the questions asked together, once no run began for this long, as a job's run begins, and as the session ends; `before_run` and `after_run` then apply to jobs' runs. 0 saves around each question too (0–1440) | yes |
| `history.max_growth_gb` | 2 | how far the history may grow beyond its first snapshot, in GB, on all branches together; 0 never deletes a snapshot (0–10000) | yes |

`oillamp config <dir> check` validates, `show-effective` prints a summary of the merged result,
`path` prints the file's path. `check` and `show-effective` merge the global file and the lamp's,
as `oillamp at` does (`LampPhase.configurationFiles`).

---

## Problem codes and exit codes

### Exit codes (`LampExitStatus`)

| Code | Name | Meaning |
|---|---|---|
| 0 | `SUCCESS` | Success, or a session that ended normally. |
| 1 | `ERROR` | Any error not covered below. |
| 2 | `USAGE` | Bad command line or bad configuration. Also `remove`, `history <dir> reset` and `history <dir> branch --delete` without `--yes`, and a snapshot or branch that cannot be the one meant. |
| 3 | `PREREQUISITES_MISSING` | Host packages, subordinate ids or podman are not ready. |
| 4 | `LAMP_BUSY` | Another session holds this lamp, `remove` found it still in use, or `restore`, `switch` or `reset` found a session running. |
| 5 | `SESSION_FAILED` | The container or the session failed. |
| 130 | `INTERRUPTED` | Interrupted before the session was running. |

### Problem codes

| Code | Meaning |
|---|---|
| `OIL-HOST-001` | Not Linux. |
| `OIL-HOST-002` | A distribution whose package manager oillamp does not know (it knows apt-get, dnf, zypper and pacman); install the listed packages yourself. |
| `OIL-HOST-003` | No graphical session (`WAYLAND_DISPLAY` and `DISPLAY` unset). |
| `OIL-HOST-010` | No subordinate uid/gid range of at least 65536 ids. |
| `OIL-PKG-001` | Required host packages are missing. |
| `OIL-PKG-002` | oillamp cannot become root: sudo needs a password and there is neither a terminal nor pkexec in a desktop session, or sudo is not installed. |
| `OIL-PKG-003` | The package manager's install command failed. |
| `OIL-PKG-004` | pkexec ran nothing: its password window was closed, or it got no permission. |
| `OIL-PKG-005` | podman is not installed, and the distribution's repositories only offer a version older than oillamp needs; nothing is installed. |
| `OIL-PODMAN-001` | podman too old. |
| `OIL-PODMAN-002` | podman is not rootless. |
| `OIL-PODMAN-003` | `podman unshare true` fails. |
| `OIL-PODMAN-004` | Ubuntu's AppArmor restriction on user namespaces blocks podman. |
| `OIL-PODMAN-005` | podman is installed but gave no usable answer to `podman version` or `podman info`, or did not finish `podman unshare true`, within 30 seconds. |
| `OIL-PODMAN-006` | podman uses the `vfs` storage driver, which is slow and stores every image layer as a full copy (a warning; oillamp carries on). |
| `OIL-SKILLS-001` | Warning: a `[[skills]]` repository could not be pulled, and the skills pulled earlier are used, if any; or its folder could not be read. |
| `OIL-SKILLS-002` | Warning: a name in the `include` of a `[[skills]]` entry matches no skill of the repository. |
| `OIL-SKILLS-003` | Warning: the pulled skills could not be stored in the lamp. |
| `OIL-LAMP-001` | The lamp's path cannot be attached by podman (it contains a colon). |
| `OIL-LAMP-002` | Directory is not empty and not a lamp (use `--init` to proceed anyway). |
| `OIL-LAMP-003` | Refused path: `/`, your home directory, or a system directory. |
| `OIL-LAMP-004` | Lamp created by a newer oillamp. |
| `OIL-LAMP-005` | Lamp is on a filesystem without Unix sockets (NFS, SMB, FAT, sshfs). |
| `OIL-LAMP-006` | Cannot write the lamp, or it is not a lamp. |
| `OIL-LAMP-007` | `remove` refused: the lamp is in use. |
| `OIL-LAMP-008` | `remove` could not delete part of the lamp. |
| `OIL-LAMP-009` | `recordings --open` named a session with no recording. |
| `OIL-LAMP-010` | The desktop could not open a recording. |
| `OIL-LAMP-011` | A socket directory of the lamp was replaced by a link. |
| `OIL-LAMP-012` | Warning: a file in the agent's home was not written, because it or a directory on the way is a link. |
| `OIL-LAMP-013` | Warning: a file in the agent's home was not written, such as pi's settings that are not a JSON object. |
| `OIL-HISTORY-001` | `restore`, `reset` or `branch` named no snapshot, or more than one; or a branch was to start at the newest snapshot of a branch that has none. |
| `OIL-HISTORY-002` | The history cannot be read. |
| `OIL-HISTORY-003` | The lamp could not be saved. |
| `OIL-HISTORY-004` | Warning: some files were left out of a snapshot. |
| `OIL-HISTORY-005` | `restore`, `switch` or `reset` refused: a session is running. |
| `OIL-HISTORY-006` | A restore, switch or reset stopped part of the way; the safety save, or the branch's newest snapshot for a reset, holds the lamp as it was. |
| `OIL-HISTORY-007` | Another save or restore has held the history for over ten minutes. |
| `OIL-HISTORY-008` | `restore` or `reset` named a snapshot that only other branches hold. |
| `OIL-HISTORY-009` | `switch` or `branch --delete` named a branch the history does not have. |
| `OIL-HISTORY-010` | `branch` named a branch the history has already. |
| `OIL-HISTORY-011` | `branch --delete` named the current branch. |
| `OIL-SCHEDULE-001` | A job was refused: its time could not be read, has passed, or breaks one of the agent's limits. |
| `OIL-SCHEDULE-002` | The schedule file could not be read or written. |
| `OIL-SCHEDULE-003` | No job has that name. |
| `OIL-SCHEDULE-004` | Warning: the schedule is changed, but `schedule.enabled` is off, so no job runs. |
| `OIL-ACP-001` | The ACP server could not run. |
| `OIL-CONVERSATION-001` | No conversation, or no entry in one, has that name. |
| `OIL-CONVERSATION-002` | A question continues from a conversation head that is out of date: a message was added after it, or the lamp's history was restored, reset or switched since it was read. |
| `OIL-CONVERSATION-003` | A question's message id is already used in its conversation. |
| `OIL-CONVERSATION-004` | A new conversation's key already names another conversation. |
| `OIL-RUN-001` | No client tool call waits for that answer. |
| `OIL-RUN-002` | A client tool has the name of one of the agent's own tools. |
| `OIL-RUN-003` | A file that goes with a question could not be read, is not a plain file, is larger than 64 MiB, or is one the lamp no longer has. |
| `OIL-SCHEDULE-005` | Warning: the agent could not be woken for a run, or pi stopped in the middle of one. |
| `OIL-SCHEDULE-006` | Warning: the file listing the agent's runs, `.oillamp/agent-runs`, could not be written, so a run without a snapshot after it does not count against `schedule.max_agent_runs_per_day`. |
| `OIL-MODEL-001` | Warning: pi offers the session's model only under another name, such as `mistral-small-latest` for `mistral/mistral-small-latest`; every run uses pi's name. |
| `OIL-LOCK-001` | Lamp already running, or busy: a session starting or ending, or another command, holds it. |
| `OIL-LOCK-002` | Warning: cleaned up after a previous session that crashed. |
| `OIL-CONFIG-001` | TOML syntax error. |
| `OIL-CONFIG-002` | Unknown key. |
| `OIL-CONFIG-003` | Wrong type. |
| `OIL-CONFIG-004` | Invalid value. |
| `OIL-CONFIG-005` | Warning: a built-in default was left out because it clashes with the lamp's own settings, such as the default web port 4096 and a forward on 4096. |
| `OIL-GPU-001` | Information: GPU not used, and why. |
| `OIL-GPU-003` | `display.gpu = "on"` but the GPU cannot be used. |
| `OIL-SSH-001` | `ssh-keygen` failed. |
| `OIL-SSH-002` | Warning: a second connection to the primary SSH socket was refused. |
| `OIL-TERM-001` | No supported terminal emulator found. |
| `OIL-TERM-002` | The terminal window never connected. |
| `OIL-TERM-003` | The terminal emulator would not start. |
| `OIL-VIEW-001` | Warning: the viewer closed immediately. |
| `OIL-GENIES-001` | Oillamp - GUI, opened by `oillamp gui`, would not start. |
| `OIL-NET-001` | Socket path longer than 107 bytes. |
| `OIL-NET-002` | Cannot listen on a socket. |
| `OIL-NET-010` | Warning: a forward's target is unreachable. |
| `OIL-NET-011` | Warning: the network log cannot be written; the session carries on without it. |
| `OIL-NET-012` | Warning: a web server in the sandbox could not be published; the session carries on without its link. |
| `OIL-NET-013` | Warning: nothing in the sandbox took a connection to a published web server; start the server. |
| `OIL-NET-014` | Warning: the session published as many ports the agent opened as it will (16); further ones are neither published nor asked about. |
| `OIL-NET-015` | Warning: an application gave a token for an MCP server the lamp does not list; it is not used. |
| `OIL-SESSION-001` | No session is running for this lamp. |
| `OIL-SESSION-002` | The session's control socket does not answer. |
| `OIL-SESSION-003` | The running session refused the request (for example, it is shutting down). |
| `OIL-IMAGE-001` | `podman build` failed. |
| `OIL-IMAGE-002` | Warning: the sandbox image is more than 30 days old. |
| `OIL-IMAGE-003` | Warning, after a build: podman has oillamp images that lamps may use without oillamp knowing, because the images are older than its record of which lamps use which. oillamp does not remove them; it names them, with the podman command that does. |
| `OIL-IMAGE-004` | Warning: the record of which lamps use which image cannot be read, written or locked, so no image is removed this time. |
| `OIL-IMAGE-005` | Warning: podman failed to remove an image no lamp needs. The next start or update tries again. |
| `OIL-IMAGE-006` | Warning, after a build: none of the lamps recorded for an image is where it was. They were moved or deleted by hand, perhaps only in part, or their disk is not attached. oillamp keeps the image and says what to do in each case. |
| `OIL-SANDBOX-001` | `podman run` failed. |
| `OIL-SANDBOX-002` | The container exited while starting. |
| `OIL-SANDBOX-003` | The container did not report ready in time. |
| `OIL-SANDBOX-004` | A sandbox socket refuses connections. |
| `OIL-SANDBOX-005` | The container could not be stopped or removed. |
| `OIL-SANDBOX-006` | Warning: podman did not say whether the sandbox is running; the session carries on. |
| `OIL-EXEC-001` | A required command is not on `PATH`. |
| `OIL-USAGE-001` | Invalid command line. |
| `OIL-HOSTACCESS-001` | The agent asked for a host tool this lamp does not offer. |
| `OIL-HOSTACCESS-002` | A host tool was called without the arguments it reads. |
| `OIL-HOSTACCESS-003` | A host path is outside the lamp's `host_access.read_allowlist` and `change_allowlist`, or outside the one a change needs. |
| `OIL-HOSTACCESS-004` | The checker refused a host request. |
| `OIL-HOSTACCESS-005` | The checker's answer was not a verdict. |
| `OIL-HOSTACCESS-006` | The checker could not be asked. |
| `OIL-HOSTACCESS-007` | The checker did not answer in time. |
| `OIL-HOSTACCESS-008` | The user did not answer, so the request was refused. |
| `OIL-HOSTACCESS-009` | The user refused a host request. |
| `OIL-HOSTACCESS-010` | The host could not do what was allowed. |
| `OIL-HOSTACCESS-011` | The host tools socket received something that is not a request. |
| `OIL-HOSTACCESS-012` | Host access is on, but the checker has no key. |
| `OIL-HOSTACCESS-013` | A request needed the user, and the user could not be asked. |
| `OIL-HOSTACCESS-014` | An application gave checker instructions for a lamp whose file has host access off. |
| `OIL-HOSTACCESS-015` | Host access is on with a checker among its guards, but no model judges: no `checker_model`, and no model for the session. |
| `OIL-HOSTACCESS-016` | A warning: the agent may run commands on the host with the allowlists as the only guard (`may = "read_change_run"`, `guards = "allowlists"`). Framed, and red where the terminal shows colour. |
| `OIL-INTERNAL-001` | A bug in oillamp. |
| `OIL-ENGINE-001` | The engine's process ended without reporting a problem, such as a Java runtime that could not start; reported by `Lamp`, with the engine's exit code and the end of its error output. |
