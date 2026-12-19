# [🪔 OiLLaMp](https://globaltcad.github.io/oillamp/)

**Give your AI coding agent its own Linux computer, with a desktop. It runs on your machine, but
it cannot reach your machine.**

🌐 **[Visit the website](https://globaltcad.github.io/oillamp/)** for an overview with pictures and a clickable drawing of how it works.

AI coding agents do their best work when they can act like a programmer: install packages, run the
program, open a browser, look at the screen and click on things. Doing that on your own computer
puts your files, your SSH keys and your other projects within the agent's reach. A virtual machine
keeps them out of reach, but it is slow to set up and heavy to run.

oillamp sits in between. You run one command, and a few seconds later two windows open:

- 🖥️ a **terminal** logged into a sandboxed Linux system, and
- 🪟 a **viewer** showing that system's graphical desktop.

The agent working in there can install things, start Firefox, run GUI applications (Java Swing
included), take screenshots of its own screen and click on its own windows. It can reach the
internet. It **cannot** see your home directory, your keys, your other projects or your local
network. When you are done, one command removes the whole thing.

```mermaid
flowchart LR
    you["🧑 you"] -->|oillamp at ~/lamps/first| oil["🪔 oillamp<br/>(your terminal)"]
    oil --> term["🖥️ shell window"]
    oil --> view["🪟 desktop viewer"]
    term --> box
    view --> box
    subgraph box["📦 the sandbox (a rootless container)"]
        agent["🤖 agent, shell, browser, apps"]
    end
    box -.->|"web traffic, checked by oillamp"| net["🌍 internet"]
    box -.-x|"✋ blocked"| home["🏠 your files, keys, local network"]
```

---

## 🚀 Quickstart

### What you need

- 🐧 **Linux** on a 64-bit Intel or AMD machine. Developed and tested on **Ubuntu 24.04**. oillamp
  also installs what it needs on Fedora, openSUSE and Arch, and the distributions built like them,
  but has not been tried there.
- 🪟 **A graphical desktop session** (Wayland or X11), because oillamp opens windows.
- That's it. You do **not** need Java, Docker or root. If `podman` (the program that runs the
  sandbox) is missing, oillamp installs it for you. It first says what it needs your password for,
  and prints the commands in case you would rather run them yourself.

### 1. Get the program

oillamp is a single file of about 100 MB, with its own Java runtime inside. Download it from the
[latest release](https://github.com/globaltcad/oillamp/releases/latest), make it executable and put
it on your `PATH` as `oillamp`:

```sh
mkdir -p ~/bin
install -m 755 ~/Downloads/oillamp-*-linux-x86_64 ~/bin/oillamp      # or anywhere on your PATH
```

If `~/bin` is new, log out and in again: most distributions put it on the `PATH` as you log in.

Or build it yourself, which does need a JDK 27:

```sh
./gradlew singleFile
cp build/dist/oillamp ~/bin/
```

You can copy that file to any other Linux machine and run it there. Nothing gets installed.

### 2. Check your machine

```sh
oillamp doctor
```

This changes nothing. It lists **everything** that would stop a sandbox from starting (all at
once) and gives the exact command that fixes each one.

```
🪔 oillamp 0.8.0
[host]    ✓ Ubuntu 24.04.5 LTS, Wayland (ubuntu:GNOME)
[host]    ✓ podman 4.9.3, rootless, crun
[host]    ✓ this machine can run oillamp sandboxes
```

### 3. Start a sandbox 🔥

```sh
export EDENAI_API_KEY=...          # optional: the model key; oillamp keeps it, the sandbox never sees it
oillamp at ~/lamps/first
```

`~/lamps/first` is a directory you pick. oillamp creates it and keeps **everything** about this
sandbox inside it. oillamp calls such a directory a **lamp**.

⏳ The first start builds the sandbox image (about 2.8 GB: Debian, a JDK, Node.js, Python,
Firefox, a desktop and two agent harnesses) and takes several minutes. After that, starting takes
a few seconds, because the image is reused: by later sessions, and by any lamp with the same
settings. Its agent tools do not update by themselves; see
[Updating the agent tools](#-updating-the-agent-tools).

Then the two windows open. The terminal you typed in stays where it is and shows the sandbox's
health until the session ends:

```
🪔 oillamp 0.8.0 — /home/you/lamps/first
[host]    ✓ Ubuntu 24.04.5 LTS, Wayland (ubuntu:GNOME)
[host]    ✓ podman 4.9.3, rootless, crun
[lamp]    ✓ config valid — network: default allow, 2 rules, no forwards
[lamp]    ✓ desktop 1920x1080, renderer gles2 (hardware)
[image]   ✓ sandbox image ready — localhost/oillamp/sandbox:0a6f7ffa4c89ca64
[session] ✓ sandbox running — container oillamp-v4elchzj
[session] ✓ desktop and shell both answering
[session] ✓ opened the desktop viewer
[session] ✓ opened your shell, in a new terminal window
```

### 4. Bring in a project and start the agent 🤖

The sandbox cannot see your files, and that is the point. In the sandbox shell, clone what you
want to work on and start a harness:

```sh
cd ~/workspace
git clone https://github.com/you/your-project.git
cd your-project
pi                     # or: opencode
```

The agent finds `~/AGENTS.md`, which explains the sandbox to it: what lasts between sessions, how
to drive the desktop, and why a request might be refused. It drives the desktop with a small
helper:

```sh
lamp screenshot                    # capture the screen, print the file's path
lamp click 960 540                 # click where a screenshot shows something
lamp type "hello"                  # type text
lamp key ctrl+shift+t              # press a key combination
lamp wait-stable                   # wait until the screen stops changing
```

### 5. Stop, and come back later 💤

Press **Ctrl-C** in the terminal you started from, close that terminal, or run
`oillamp stop ~/lamps/first` from anywhere.

Closing the shell window or the viewer does **not** end the session. Open new ones with
`oillamp shell ~/lamps/first` and `oillamp view ~/lamps/first` whenever you like.

The files stay on disk. `oillamp at ~/lamps/first` brings everything back, including what the
agent put in its home directory.

### 6. Go back in time ⏪

Save the agent's home, the lamp's `oillamp.toml` and its jobs whenever you like, even while the session runs.
oillamp can also save by itself as each session starts and ends, if anything changed: switch that on
with `oillamp config ~/lamps/first apply-toml 'autosave = { startup = true, shutdown = true }'`, or under
`[autosave]` in `oillamp.toml`.

```sh
oillamp history ~/lamps/first save -m "before the big refactor"
oillamp history ~/lamps/first
```

```
on the branch main

SNAPSHOT  SAVED (UTC)          KIND                          MESSAGE
5e6f7a8b  2026-09-29 18:40:12  running save                  before the big refactor
3f2a9c1d  2026-09-29 18:14:03  startup save                  session 20260929-181400
```

If the agent wrecks something, stop the session and go back:

```sh
oillamp stop ~/lamps/first
oillamp history ~/lamps/first restore 3f2a9c1d
```

Everything comes back as it was, including projects the agent cloned (with their own git history),
file permissions and links, and the jobs on the schedule. Whatever the agent made after the
snapshot is removed, jobs included. Before it changes anything, `restore` saves the lamp once more
and prints how to undo the restore. The agent cannot see or change these snapshots.

The history cannot grow forever. The lamp's first snapshot is its baseline: whatever the lamp held
when it was first saved, such as a large repository the user put there, is not held against it.
`max_growth_gb` says how far the history may grow beyond that, on all branches together:

```toml
[history]
max_growth_gb = 2 # default; 0 never deletes a snapshot
```

When a save takes the history past that, oillamp deletes the snapshots saved longest ago, on
whichever branch they are, until it fits again. The baseline is measured once, as the size of the
first snapshot on disk, and stays the same after that snapshot itself is deleted. GB means 1024³
bytes. Each branch's newest state is protected even if those states exceed the target.
Old snapshots and branch forks may disappear, but retained ids and contents stay unchanged.
`max_growth_gb` under `[history]` sets that target: `oillamp config <dir> apply-toml 'history.max_growth_gb = 0.5'`
writes a new size, with the session stopped, and the next save prunes to it.
`oillamp history <dir> prune` previews cleanup; `prune --yes` applies it with the session stopped.
Applications receive `LampEvent.HistoryPruned` with removed snapshots and branches, retained
boundaries, reclaimed bytes, remaining bytes and the target. `CliCommand.History.Prune`
and `Prune.Yes`, sent with `LampClient.run`, expose manual cleanup, and `LampDirectory.historyMaxGrowthGb` reads and writes
the size.

A lamp can also keep several states side by side, as **branches**: let the agent try a Rust
rewrite on one, keep the original on `main`, and go back and forth. Each branch has its own home,
`oillamp.toml` and jobs, the lamp is on one at a time, and every save goes to that one:

```sh
oillamp history ~/lamps/first branch rust-rewrite      # starts it at the newest snapshot; you stay on main
oillamp history ~/lamps/first switch rust-rewrite      # the session must be stopped
oillamp history ~/lamps/first branches                 # every branch, * marks the one you are on
oillamp history ~/lamps/first list --all               # every branch's snapshots
oillamp history ~/lamps/first switch main
```

`switch` saves what changed on the branch you leave first, so nothing is lost. `branch <name>
<snapshot>` starts a branch at any snapshot, also one of another branch: `restore` only goes back
along the branch you are on. `reset <snapshot>` moves the branch back to an older snapshot of its
own and throws away what came after, as `git reset --hard` does; `branch --delete <name>` deletes a
branch. Both say what you would lose and change nothing until you add `--yes`.

### 7. Let the agent work on a schedule ⏰

While a session runs, oillamp can wake the agent at set times with a task. It is off by default,
because every run costs model tokens. Turn it on for one session:

```sh
oillamp at ~/lamps/first --enable-scheduling
```

or for every session, in the lamp's `oillamp.toml`:

```toml
[schedule]
enabled = true
```

Then add jobs:

```sh
oillamp agent ~/lamps/first schedule add --cron "0 9 * * 1-5" "Check the nightly build and fix what broke"
oillamp agent ~/lamps/first schedule add --at "in 2h" "Write up what you found today"
oillamp agent ~/lamps/first schedule                         # list the jobs, and when each runs next
oillamp agent ~/lamps/first prompt "What are you working on?" # wake it now, and print its answer
```

The agent is pi, which the session starts and keeps. It works on one thing at a time; anything that
comes while it is busy waits its turn. Each run starts a fresh pi conversation, so the agent
keeps notes for itself in `~/.genie/HANDOVER.md`, and oillamp puts those notes, what the last few
runs changed, and the last run's final message into the prompt.

pi answers with the default model in its settings in the sandbox, and in an old conversation with
the model that conversation was on. To have every run answered by one model, old conversations
included, give it to the session, as the service names it:

```sh
oillamp at ~/lamps/first --model azure/gpt-6.1-sol
```

The session also writes it as pi's default, in `~/.pi/agent/settings.json` in the sandbox, so a
new conversation starts on it. The earlier answers keep the model that gave them. A model the
service does not offer fails the run, and says so. A running session takes another model with
`oillamp agent ~/lamps/first model <id>`, from its next run on; the sandbox keeps running.

To tell the agent something for the whole session, in addition to pi's own instructions, put it
in a variable and name the variable:

```sh
INSTRUCTIONS="$(cat ~/notes/about-the-project.md)" oillamp at ~/lamps/first --instructions-env INSTRUCTIONS
```

The session writes the text to `~/.pi/agent/APPEND_SYSTEM.md` in the sandbox, which pi adds to its
system prompt in every conversation. A session started without it leaves that file as it is.

Every job's run is saved just before and just after, so `oillamp history <dir>` reads as a log of
what the agent did, and `oillamp history <dir> restore` undoes any run. The questions you ask are
saved together instead, once you have asked nothing for ten minutes (`chat_quiet_minutes` under
`[autosave]`, such as `oillamp config <dir> apply-toml 'autosave.chat_quiet_minutes = 30'`; 0 saves
around each question too), before a job's run begins, and as the session ends.
`before_run = false` and `after_run = false` under `[autosave]` switch the saves around runs off;
the agent's next prompt then says nothing about its earlier runs:

```
SNAPSHOT  SAVED (UTC)          KIND                          MESSAGE
0c1c81ec  2026-09-29 09:00:27  run                           run-4 (job job-1) finished
04b875f4  2026-09-29 09:00:01  save before a run             before run-4
```

The agent can add jobs for itself with its `schedule_add` tool. oillamp decides whether to accept
them: the agent may have only a few jobs, which run at most every 15 minutes and expire after 14
days, and it cannot touch yours. Jobs only run while the session runs: nothing wakes a lamp that
is not lit. A run the session finds more than 30 minutes late (`max_delay_minutes` under
`[schedule]`, 0 for no limit) is missed rather than made late: an hourly job on a lamp started after
a weekend runs at its next full hour. `oillamp agent <dir> schedule pause` stops all runs without stopping
the session; after `resume`, each repeating job runs at its next time from then.

### 8. Delete it when you are done 🧹

```sh
oillamp remove ~/lamps/first           # shows what would be deleted, deletes nothing
oillamp remove ~/lamps/first --yes     # deletes it
```

Use this instead of `rm -rf`. Some files in a lamp belong to the sandbox's own internal user, and
your account is not allowed to delete them directly. `oillamp remove` knows how.

---

## 🧰 All the commands

```sh
oillamp at <dir>                 # start (or resume) a sandbox in <dir>
oillamp update <dir>             # newer opencode and pi, and a fresh model list
oillamp update <dir> --system    # the whole image again, with Debian's updates
oillamp at <dir> --dry-run       # print every step it would take, and do nothing
oillamp at <dir> --mount-workspace-to <host-dir>  # share a host directory as ~/workspace on every start
oillamp at <dir> --spawn-opencode-web  # start OpenCode 2 and open it in your default browser
oillamp at <dir> --no-shell --no-viewer  # leave the shell window and the desktop viewer closed
oillamp at <dir> --apply-config-toml 'display.wallpaper = "waves-light"'  # save the light waves and start
oillamp at <dir> --apply-config-toml 'display = { wallpaper = "waves", background = "#1b2a44" }'
oillamp at <dir> --model <id>    # answer every run with this model, old conversations too
oillamp at <dir> --instructions-env <name>  # tell the agent what this variable holds
oillamp doctor [<dir>]           # check this machine (and a lamp's config), change nothing
oillamp view <dir>               # open another desktop viewer
oillamp shell <dir>              # open another shell, in this terminal
oillamp status <dir>             # what a running session is doing
oillamp stop <dir>               # end a session from anywhere
oillamp acp <dir> [--model <id>] # for an editor that speaks ACP, which starts this itself
oillamp list                     # every oillamp sandbox running on this machine
oillamp gui                      # open Oillamp - GUI, the desktop app (technical tone by default)
oillamp remove <dir>... [--yes]  # delete one or more lamps
oillamp history <dir> [--all]    # list the snapshots of the branch you are on, or of every branch
oillamp history <dir> save [-m <text>]    # take a snapshot of the lamp, even while it runs
oillamp history <dir> restore <snapshot>  # go back to a snapshot (stop the session first)
oillamp history <dir> branches            # the lamp's branches: states of it kept side by side
oillamp history <dir> branch <name> [<snapshot>]     # start a branch; you stay where you are
oillamp history <dir> switch <name>       # go to a branch (stop the session first)
oillamp history <dir> reset <snapshot> [--yes]       # move the branch back, dropping what came after
oillamp history <dir> branch --delete <name> [--yes] # delete a branch
oillamp history <dir> prune [--yes]       # delete old snapshots to fit max_growth_gb (stop first)
oillamp agent <dir> prompt "<prompt>"    # wake the agent in a running session, print its answer
oillamp agent <dir> cancel [<run>]       # stop the agent's run
oillamp agent <dir> conversations [<id>] # list the agent's conversations, or show one
oillamp agent <dir> model <id>           # answer with this model from the next run on, without restarting
oillamp agent <dir> model <id> --model-key-env <name>  # ... and send the key in <name> from now on
oillamp agent <dir> instructions --instructions-env <name> # follow new instructions from the next run on
oillamp agent <dir> allow <question>     # say yes to the session's question, by its id; deny says no
oillamp agent <dir> schedule [add ...]   # list or change the jobs that wake the agent
oillamp recordings <dir>         # list screen recordings (if recording is on)
oillamp config <dir> check       # validate the lamp's oillamp.toml
oillamp config <dir> show-effective  # the settings a session would use, every file merged
oillamp config <dir> apply-toml '<toml>'  # change settings while the lamp sleeps; apply <file> reads a file
oillamp guide                    # a first session, step by step, in your terminal
oillamp about                    # why oillamp exists and what it is built from
```

`--spawn-opencode-web` starts OpenCode 2 in `~/workspace` on the published `opencode` port
(`web.ports.opencode`, 4096 by default). It prints a one-time sign-in link in the starting
terminal and opens it in your default browser. The link expires after five minutes. Use
`--no-windows` to print the link without opening a browser, shell or viewer window.
To open only the browser, run `oillamp at <dir> --spawn-opencode-web --no-shell --no-viewer`.

To have a plain `oillamp at <dir>` do that every time, say so in the lamp's `oillamp.toml`, or in
`~/.config/oillamp/config.toml` for all your lamps:

```toml
[open_on_start]
shell        = false          # default: true
viewer       = false          # default: true
opencode_web = true           # default: false
```

An option you type wins over the setting for that session: `--spawn-shell` or `--no-shell`,
`--spawn-viewer` or `--no-viewer`, `--spawn-opencode-web` or `--no-opencode-web`. With the settings
above, `oillamp at <dir> --spawn-shell` opens the browser and the shell window.

`--mount-workspace-to` shares an existing directory with the agent as `~/workspace`, using its
existing permissions. A plain `oillamp at <dir>` reuses the saved directory. To switch away from a
lamp-local workspace, first move everything out of it, including hidden files. You can switch
between host directories without moving their files. Changes to the mounted directory are made
directly on the host; lamp history does not save or restore those files.

Add `--verbose` to any command to see every step as it happens. For tab completion:

```sh
eval "$(oillamp completion bash)"                        # this shell only
echo 'eval "$(oillamp completion bash)"' >> ~/.bashrc    # every future shell
```

---

## 🔄 Updating the agent tools

The image comes with opencode, pi, and opencode's list of Eden AI models. All three are
downloaded once, when the image is built. After that the image is reused, by later sessions and
by every lamp with the same settings, even a new one. Starting a lamp never checks for newer
releases.

To get newer tools, run this **on the host**:

```sh
oillamp stop ~/lamps/first        # update refuses a lamp that is running
oillamp update ~/lamps/first      # add --dry-run to see the plan first
oillamp at ~/lamps/first
```

`update` builds a new image for this lamp only. It installs the latest opencode and pi (or the
versions you pinned, see below) and downloads opencode's model list again. The next session
starts from that image. Other lamps keep the image they have. On the second and later updates,
the image of the previous update is removed, as no other lamp uses it.

- **The agent's home is not touched.** The workspace, settings, extensions and everything else
  in `/home/agent` stay as they are.
- **A failed update changes nothing.** If an install or the model list download fails, the lamp
  keeps its previous image.
- **Only the agent tools are refreshed.** Debian packages, the JDK and Node.js come from the
  earlier, cached part of the image. For those, see the next section.
- **`restore` does not undo an update.** Snapshots hold the home, `oillamp.toml` and the jobs, not the
  image. After a restore, the lamp still runs the updated tools.

To pin a version, edit the lamp's `oillamp.toml`. Each value is `latest` or an exact release:

```toml
[agent_tools]
versions = { opencode = "latest", pi = "1.2.0" }
```

### Updating Debian and everything else in the image

Debian, Firefox, openssh, the graphics libraries (Mesa), the JDK and Node.js are also fixed on
the day the image was built. A plain `update` keeps them, so it is quick. To update them as well:

```sh
oillamp update ~/lamps/first --system
```

This builds the whole image again: podman fetches the newest `debian:trixie` and runs every step
of the build, so `apt-get` installs each package's latest updates. It takes as long as a first
build. The same rules apply as for a plain update: the lamp must be stopped, the home is not
touched, and a failed build changes nothing.

When a session starts from an image built more than 30 days ago, oillamp warns and names this
command. Run it every few weeks, and after a security fix you care about, such as one for Firefox
or openssh.

### Old images are removed when no lamp needs them

Each image takes about 2.8 GB, and more with packages you add. A new one is made by every update, and by the next start after a
change to the image's settings or to oillamp itself. Lamps with the same settings share an image, so
oillamp records which lamps use which, in
`~/.local/state/oillamp/which-lamps-use-which-sandbox-images.json`. After every start and every
update that succeeds, it removes the recorded images no lamp needs:

- A lamp keeps its image however long you leave it, also when you move its directory. The image goes
  only when all its lamps have moved on to other images or were deleted with `oillamp remove`.
- If you delete a lamp's directory by hand instead, oillamp cannot know that it was not moved, or
  is not on a disk that is detached. It keeps the image, and after the next build tells you how to
  remove it. The same goes for the old image of a lamp you moved to another disk.
- The newest image always stays, so that a new lamp starts quickly. That includes the image of
  your last lamp after `oillamp remove`, which prints the command that removes it.
- Images from before oillamp kept this record, or from before you deleted it, are not removed by
  oillamp, because lamps it does not know of may use them. After each build it names those that no
  lamp it knows of uses, with the command to remove them. The only exception is an image that
  `oillamp update` made for one lamp: it goes when that lamp moves on.

These commands help you do it yourself:

```sh
podman system df                              # how much space images take
podman images localhost/oillamp/sandbox       # oillamp's images, newest first
podman rmi <image>                            # remove one; refused while a container uses it
podman image prune                            # remove untagged layers from earlier builds
```

Removing an image never touches a lamp's files. A lamp whose image is gone builds it again at its
next start, with the versions of opencode, pi and Debian's packages that are current then.

### A copy in the agent's home wins

Inside the sandbox, `~/.local/bin` comes before `/usr/bin` on `PATH`. If you or the agent
installed opencode or pi into the home, that copy runs, and `update` does not change it. `update`
warns when it finds one. To see which copy runs, **inside the sandbox**:

```sh
command -v opencode pi           # /usr/bin/... is the image's copy
/usr/bin/pi --version            # the image's copy, whatever PATH says
```

To go back to the image's copy, remove the one in the home:

```sh
npm uninstall -g --prefix "$HOME/.local" @earendil-works/pi-coding-agent   # or @opencode/cli
hash -r                          # make bash forget the old location
```

### Updating from inside the sandbox instead

You can also install a newer version into the home, from inside the sandbox, without stopping the
lamp:

```sh
npm install -g --prefix "$HOME/.local" @earendil-works/pi-coding-agent@latest   # or @opencode/cli@latest
hash -r
```

This is quicker, but it has two drawbacks:

- ⚠️ **The agent can change that copy.** The agent runs as `agent`, the user that owns the home.
  The copy in the image is read-only.
- **opencode's model list stays the same.** The list is part of the image
  (`/usr/local/share/oillamp/opencode/opencode.json`), so only `update` refreshes it.

pi's extensions live in the home, and `pi update --extensions` updates them from inside the
sandbox.

---

## ⚙️ Configuring a lamp

Every lamp has an `oillamp.toml` that the agent cannot see or change. It names every setting
with a comment that explains it. A setting the lamp does not set is commented out with its
default, `# width  = 1920`: the lamp then takes it from `~/.config/oillamp/config.toml`, or else
the default. Remove the `# ` and change the value to set it for this lamp. To save specific settings on the first start or
update them later, use `oillamp at <dir> --apply-config-toml <text>`. A few settings you can change:

```toml
[display]
width  = 1920
height = 1080
gpu    = "auto"              # use your graphics card if possible, fall back if not
wallpaper = "waves-dark"     # dark oil waves; also "waves-light", "waves" or "lamp" (the old banner)
background = ""              # the wallpaper's own colour (#15121c for waves-dark), or a custom
                             # colour such as "#1b2a44"

[recording]
enabled = false              # true records the whole desktop session to a video file

# Adding Go, Rust, uv and other tools: docs/CUSTOMIZING-THE-SANDBOX.md
[image]                      # what the sandbox image is built from; a change builds a new image
extra_apt_packages = []      # Debian packages, such as "golang-go"
extra_setup_script = ""      # a bash script, run as root while the image is built

[environment]                # what the agent's shells find set; applied at each start
prepend_to_path = []         # directories put in front of PATH, such as "/usr/local/go/bin"
                             # environment variables; yours, such as GOTOOLCHAIN = "local", add to this
                             # one, which hides opencode's own free models ("0" offers them again)
variables       = { OPENCODE_DISABLE_FREE_MODELS = "1" }

[schedule]
enabled = false              # true lets jobs wake the agent while a session runs

[network]
default = "allow"            # what happens when no rule matches

[[network.rules]]            # rules are checked top to bottom, first match wins
label  = "company artifact mirror"
action = "allow"
hosts  = ["nexus.corp.example.com"]

[web]
publish = "listed"            # "off": nothing to your browser; "ask": these, and each web server
                              # the agent starts, once you say yes; "any": every one, unasked
ports   = { opencode = 4096 } # web servers in the sandbox you can open in your browser
```

When the session starts, it prints a link for each published port, such as
`http://k3v7x2ab.localhost:41237/`. Run `opencode serve --port 4096` in the sandbox's shell, and
the `opencode` link opens opencode's web interface; sign in with the password it prints. A page you open there runs in your browser, so
it can send requests to your other local web servers and to other lamps' published ports; set
`publish = "off"` if you do not want that. With `"ask"` or `"any"`, a port the agent opens gets a
link named `port-<number>`, and oillamp names the program that listens there, such as
`python3 -m http.server 8000`, in the question and beside the link. `oillamp config <dir> show-effective`
says what `[web]` means, and `oillamp config <dir> apply-toml 'web = { publish = "ask", ports = { opencode = 4096, site = 8080 } }'`
writes it, with the session stopped; applications use `LampDirectory.web`.

`[agui]` lets chat clients talk to your agent over [AG-UI](https://docs.ag-ui.com), such as a chat
page in your browser or an app on your phone, while the session runs:

```toml
[agui]
serve = "local"               # "off"; "local": this machine only; "anywhere": also your own devices,
                              # from anywhere, by the lamp's address; "open": also other machines,
                              # such as a reverse proxy that serves it over HTTPS
port = 7700
tokens_as_sha256 = ["…"]      # token=$(openssl rand -hex 32); printf %s "$token" | sha256sum
logins_as_sha256 = { alice = "…" }   # or a token a chat app makes from a username and a password
allowed_web_origins = ["https://chat.example.com"]   # web pages that may use it
```

Every request carries `Authorization: Bearer <token>`. Whoever has a token can do what the agent
can do; `docs/AGUI.md` says more, also how a chat app makes a token from a username and a password,
which a person can type on a phone. Genies writes such logins for you. With `serve = "anywhere"`,
the lamp keeps its identity, an Ed25519 key, in `.oillamp/keys/agui_ed25519` (made when it is
missing, by `oillamp config <dir> apply` or by the session, never replaced), and reports its public
half, 52 characters of base32, as the lamp's address in its configuration (`LampConfig.Agui.identity()`).

The shipped rules block your local network and this machine's loopback, and send Eden AI traffic
only to its EU endpoint. Your local network is blocked also where its addresses are public, as IPv6
addresses at home usually are: oillamp adds the networks this machine is on to the rule. When the agent hits a blocked address, it gets a clear refusal naming the
rule, and you see the refusal in your terminal.

Edit, check with `oillamp config <dir> check`, and restart the session to apply. An optional
`~/.config/oillamp/config.toml` sets defaults for all your lamps.

### Your editor 📝

An editor that speaks the [Agent Client Protocol](https://agentclientprotocol.com) can work with the
agent of a running lamp. Start the lamp with your project as its workspace (`oillamp at <dir>
--mount-workspace-to <project>`), and give the editor `oillamp acp <dir>` as an agent's command. The
agent works in the sandbox, and the editor shows its answers, its tool calls and its changes with
your own paths. `[acp]` in `oillamp.toml` restricts what an editor may do, and names the
MCP servers of the editor the agent may use: none, unless you add one. `docs/ACP.md` explains every setting,
and how to set up IntelliJ IDEA and make a list of models to choose from.

### MCP servers for the agent 🧰

MCP servers give an agent tools it does not have built in, such as a search in your company's
documentation. List one in the lamp's `oillamp.toml`, and pi and opencode in the sandbox have it
at the next start, with nothing to set up inside:

```toml
[[network.mcp]]
name             = "my-knowledge-mcp"
url              = "https://mcp.example.com/mcp"
bearer_token_env = ""          # or the name of a variable that holds a token
description      = "My agent manuals"
```

or, from a script, `oillamp at ~/lamps/first --apply-config-toml '[[network.mcp]] …'`, which saves the
table into the lamp's `oillamp.toml`; a table of the same name replaces the saved one. To take a
server away, delete its table from `oillamp.toml`. The harnesses get the servers as the lamp starts.
oillamp sends the harnesses' requests on to the server from your machine, so your VPN applies,
and adds the token from `bearer_token_env`, a variable of the environment you start oillamp from:
the token never enters the sandbox. Servers in `~/.config/oillamp/config.toml` are added to every
lamp's; a lamp's own server replaces one of the same name. A server the agent sets up itself in
pi or opencode under the same name is the one that harness uses.

### Skills from your own repositories 📚

A skill is a directory with a `SKILL.md` that pi and opencode offer to the model. If your team
keeps its skills in a git repository, list it in the lamp's `oillamp.toml`, or in
`~/.config/oillamp/config.toml` for all your lamps, and every start pulls them anew:

```toml
[[skills]]
pull_from = "git@gitlab.example.com:tools/lampskills.git"
ref       = "main"                 # a branch, a tag or a full commit id; optional
include   = ["java-*", "review"]   # skills by name; optional, every skill without it
```

Your machine's git pulls them, with your own ssh key, which never enters the sandbox. git may not ask
for a passphrase during a start, so load such a key with `ssh-add`. If a repository cannot be
reached, or takes longer than 30 seconds to pull, oillamp warns and uses what it pulled last. The agent reads the skills in
`/oillamp/session/skills` and cannot change them; its own are in `~/.genie/skills`.

`pull_from` can also be a folder on your machine, such as `"~/lampskills"`, if you would rather
update it yourself. Every start copies its skills as they are on disk, committed or not, so there is
no `ref`. What you change there reaches the lamp at its next start. The folder
cannot be your whole home directory, or one that holds the lamp or is in it.

A lamp gets the skills of both files; its own entry replaces the user-wide one with the same
`pull_from`. When two repositories have a skill of the same name, the later entry's is used. A
symbolic link in a repository arrives as a text file, and submodules and LFS files are not fetched.
Skills are instructions to your agent: whoever can push to the repository, or to that `ref`, can
steer it. A commit id as `ref` pins what you have read.

### Answers cut off ✂️

Each answer of a model is limited in length, thinking included. That is a limit on each answer,
not on the conversation, which may grow as long as the model's context allows. A longer answer
stops in the middle, often while the agent writes a large file.

- **opencode** asks each model for the limit Eden AI's catalog gives it (`max_output_tokens`),
  read when the image is built, and for **8192 tokens** where the catalog gives none. (opencode
  1, if a lamp pins it, never asks for more than 32000.) `oillamp update` brings in new limits.
- **pi** asks each model for the limit the catalog gives it (`max_output_tokens`), read when the
  session starts. Where the catalog gives none, it asks a reasoning model for **32 768 tokens**
  and any other model for **8192**.

To override the limit for pi, set `EDENAI_MAX_TOKENS` when you start the session. oillamp passes
the variable into the sandbox:

```sh
EDENAI_MAX_TOKENS=32000 oillamp at ~/lamps/first
```

⚠️ It applies to every model of the session, and some models do not lower a value above their own
limit, but refuse it: then **every** request fails with 400, and the error names the limit, such
as "max_completion_tokens is limited to 16384". Start the session again with that value or below.
32000 is accepted by many models. opencode does not read the variable.

---

## 🛡️ Security: a sandbox with configurable access

By default, the agent has no access to **your files** or your local network. It can use the internet,
because most work requires packages and documentation. You can block that too with one line in
`oillamp.toml`, and then allow only the hosts it needs.

✅ **Protected by default:**
- Your home directory, SSH keys and other projects: the sandbox cannot see them.
- Your local network and the services on your machine: the sandbox has no network of its own,
  every connection goes through a policy check in oillamp, and the shipped rules refuse these.
- The model key and the tokens of MCP servers: they are not in the sandbox. oillamp adds them to
  requests on their way out.
- The rules: the agent can neither read nor change its `oillamp.toml`.
- The desktop, the screen recording and the network connections: they run as a separate user
  the agent cannot touch.
- Your system: nothing in the sandbox runs as root on your machine.

🔒 **Completely offline:** with these settings, the agent has no internet access and uses a model on
your own computer. Nothing it reads can leave your machine, not even through DNS lookups:

```toml
[network]
default = "deny"

[model]
service = "http://127.0.0.1:11434/v1"    # such as Ollama
```

You can then allow what a task needs: a host with an `allow` rule, an MCP server, or a folder with
[host access](docs/HOST-ACCESS.md). These work even with `default = "deny"`.

ℹ️ **Known limits:**
- **A sandbox is a container and shares your kernel.** The agent runs as you inside it, and what
  keeps it away from your files is what the container can see. An agent that exploits a flaw in
  the kernel could get out, with your rights (never root's).
- **The agent can change a mounted workspace directly.** With `--mount-workspace-to`, the agent can
  change files that other programs then run on your computer: `build.gradle`, `package.json` scripts,
  Git hooks, your IDE's run configurations. Look at its changes before you build, commit, or let an
  IDE import the project.
- **With internet access, the agent can send out anything it can read.** For confidential projects,
  block the internet or allow only the hosts a task needs.
- **Disk space is not limited.** An agent could fill your disk.

---

## 📚 Learn more

| I want to… | Read |
|---|---|
| see how the parts fit together, in a drawing you can click through | [the website](https://globaltcad.github.io/oillamp/#map) |
| understand the tools oillamp is built from (containers, podman, uid maps, Wayland, VNC, Java…) | [docs/TECH-STACK.md](docs/TECH-STACK.md) |
| understand how oillamp works inside: startup order, moving parts, where state lives | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| know why it was built this way | [docs/DECISIONS.md](docs/DECISIONS.md) |
| know what is verified, and what is still missing | [docs/STATUS.md](docs/STATUS.md) |
| build, test and change oillamp | [CONTRIBUTING.md](CONTRIBUTING.md) |
| add Go, Rust, uv or other tools to the sandbox, and start new lamps set up for one kind of project | [docs/CUSTOMIZING-THE-SANDBOX.md](docs/CUSTOMIZING-THE-SANDBOX.md) |
| chat with agents that each live in a lamp, in a desktop app (`oillamp gui`) | [docs/GENIES.md](docs/GENIES.md) |
| let the agent reach the host, read and edit files and run commands there, every call held to folders you list and judged by a model against your own instructions | [docs/HOST-ACCESS.md](docs/HOST-ACCESS.md) |
| know how the agent searches and reads the web with `lamp search` and `lamp fetch`, through SearXNG and a headless Firefox inside the sandbox | [docs/WEB-SEARCH.md](docs/WEB-SEARCH.md) |

## ⚖️ License

oillamp and Genies are MIT licensed: see [LICENSE](LICENSE).

---

*Version 0.8.0, oillamp and Genies alike. Everything planned for the first version works on
Ubuntu 24.04, apart from a proxy setting for Firefox and configuring the agent harnesses for a
company LLM. See [docs/STATUS.md](docs/STATUS.md) for details.*
