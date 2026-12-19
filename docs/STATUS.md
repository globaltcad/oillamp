# Status

Version 0.8.0, as of 23 December 2026.

This page says what works, what has been checked on a real machine, and where the code and the
configuration do not yet match. Keep it current: when you close a gap, remove it here; when you
find one, add it.

For how the system works, see [ARCHITECTURE.md](ARCHITECTURE.md). For why, see
[DECISIONS.md](DECISIONS.md). For how to run the tests, see [CONTRIBUTING.md](../CONTRIBUTING.md).

---

## Summary

Everything that was planned for the first version is implemented except three items: a proxy
setting for Firefox, configuring the agent harnesses for a company LLM, and a few configuration
keys that are read but not used (listed under [Known gaps](#known-gaps)).

`oillamp at <dir>` runs a complete session on Ubuntu 24.04: it installs missing host packages,
builds the image, starts the sandbox, opens a shell window and a desktop viewer, lets the agent
reach the internet through the policy proxy, optionally records the desktop, reports health in the
launching terminal, and removes the container when the session ends.

The fast test suite passes. The spikes pass on the development machine.

---

## Commands

| Command | State |
|---|---|
| `oillamp at <dir>` | Works. Runs a session in the foreground until it ends. |
| `oillamp at <dir> --dry-run` | Works. Prints every step, including the full `podman run` command with `--verbose`, and changes nothing. |
| `oillamp at <dir> --init` | Works. Accepts a non-empty directory as a new lamp. |
| `oillamp at <dir> --no-install` | Works. Reports missing packages instead of installing them. |
| `oillamp at <dir> --no-viewer` | Works. |
| `[open_on_start]`, `--spawn-shell`, `--spawn-viewer`, `--no-opencode-web` | Works in the simulated scenarios. Not yet tried in a real session. |
| `oillamp at <dir> --no-windows` | Works in the simulated scenarios. No window opens and no display is needed; the session ends as usual. Not yet tried under a real tmux. |
| `oillamp at <dir> --model <id>` | Works in the scenarios, against a stand-in pi that keeps track of its model as pi does; the harness's commands were checked against real pi 1.3.0 with a stand-in model service, and once in a real sandbox with Eden AI (see "Runs and the schedule"). Also `CliCommand.At.withModel`. |
| `oillamp at <dir> --embedded` | Works in the simulated scenarios, also driven through `dev.lamp.Lamp`. No window opens; the session ends when standard input closes, unless the application wrote `leave-running` first. Not yet tried with a real application. |
| `oillamp doctor [<dir>]` | Works. Checks the host (and the lamp's configuration if given) and changes nothing. Exits 0 or 3. |
| `oillamp view <dir> [--view-only]` | Works. |
| `oillamp at <dir> --instructions-env <name>` | Works in the scenarios, and once in a real sandbox with Eden AI (see "Runs and the schedule"). Also `CliCommand.At.withInstructions`. |
| `oillamp shell <dir> [--window]` | Works. An extra shell in the current terminal. With `--window`, in a new terminal window the session opens: in the simulated scenarios only. |
| `oillamp stop <dir>` | Works. Also cleans up after a supervisor that was killed. |
| `oillamp status <dir>` | Works. |
| `oillamp follow <dir> [--embedded] [--window]` | Works in the simulated scenarios: catches up on the run in progress and the runs waiting, then reports every event until the session ends. Embedded, it stops when standard input closes, and the session goes on. With `--window`, the session opens a new terminal window that follows. |
| `oillamp list` | Works. |
| `oillamp gui [--personal \| --technical]` | Works. Opens Oillamp - GUI from the single file, in the technical tone by default unless a tone is saved, and waits until its window is closed. |
| `oillamp update <dir> [--system]` | Works in the simulated scenarios. Not yet run against real npm, Eden AI and Debian mirrors. |
| `oillamp remove <dir> [--yes]` | Works. Without `--yes`, lists what would be deleted and exits 2. |
| `oillamp recordings <dir> [--open <session>] [--prune]` | Works. |
| `oillamp history <dir> [list] [--all]` | Works. Lists the current branch's snapshots; `--all` those of every branch, each with the branches it is on, which works in the scenarios only. |
| `oillamp history <dir> save [--message <text>]` | Works in the scenarios and on a lamp made by hand (see below). |
| `oillamp history <dir> restore <snapshot>` | Works in the scenarios and on a lamp made by hand. Refused while a session runs. Brings back the schedule too; that, and keeping the schedule when restoring a snapshot an older oillamp made without it, works in the scenarios only. |
| `oillamp history <dir> branches` | Works in the scenarios. Also `CliCommand.History.Branches`. Temporary ref files left by interrupted writes are ignored, whether empty, partial or complete. |
| `oillamp history <dir> branch <name> [<snapshot>]` | Works in the scenarios, also while a session runs. Also `CliCommand.History.Branch`. |
| `oillamp history <dir> branch --delete <name> [--yes]` | Works in the scenarios, also on branches git packed into `packed-refs`. Without `--yes`, says how many snapshots only that branch holds and exits 2. Also `CliCommand.History.Branch.Delete` and `Delete.Yes`. |
| `oillamp history <dir> switch <name>` | Works in the scenarios. Refused while a session runs. Saves the branch it leaves first, if anything changed. Also `CliCommand.History.Switch`. Not yet tried on a lamp with a large home. |
| `oillamp history <dir> reset <snapshot> [--yes]` | Works in the scenarios. Refused while a session runs or any part of the home cannot be read completely. An unreadable directory leaves the home and branch unchanged; after restoring access, a retry removes unsaved files. Without `--yes`, says what would be lost and exits 2. Also `CliCommand.History.Reset` and `Reset.Yes`. |
| `oillamp agent <dir> schedule [add \| remove \| enable \| disable \| pause \| resume]` | Works in the scenarios and in a real session (see "Runs and the schedule"). A run later than `schedule.max_delay_minutes` is missed and reported as `RunMissed`; that works in the scenarios, and has not been seen in a real session yet. |
| `oillamp agent <dir> prompt "<prompt>"` | Works in the scenarios and in a real session with pi. `--in`, `--after`, `--instead-of` and `--no-wait` work in the scenarios, against a stand-in pi that writes session files as pi does; not yet tried with the real pi. |
| `oillamp agent <dir> cancel [<run>]` | Works in the scenarios. |
| `oillamp agent <dir> model <id> [--model-key-env <name>]` | Works in the scenarios, against a stand-in pi; a new key reaches the model relay from its next request on. Also `CliCommand.Agent.Model`. Not yet tried in a real session; that real pi starts the next new conversation on a default changed while it runs was checked against real pi 1.3.0 (see "Runs and the schedule"). |
| `oillamp agent <dir> instructions --instructions-env <name>` | Works in the scenarios, against a stand-in pi. Also `CliCommand.Agent.Instructions`. Not yet tried in a real session; that real pi reads `APPEND_SYSTEM.md` again on `new_session` and `switch_session` was read from pi's source (`AgentSessionRuntime` rebuilds its resources), not tried. |
| `oillamp agent <dir> allow\|deny <question>` | Works in the scenarios: answers a question of a running session, a host request or a port to publish, by its id; an answer to a question that no longer waits is refused. Also `CliCommand.Agent.Allow` and `Deny`. |
| `oillamp agent <dir> conversations [<conversation>]` | Works in the scenarios, on session files written in pi's format. |
| `oillamp config <dir> check \| show-effective \| path` | Works. Reads the global file and the lamp's, as `at` does. |
| `oillamp config <dir> apply <file> \| apply-toml <text>` | Works in the scenarios: merges TOML into a sleeping lamp's `oillamp.toml` as `at --apply-config` does, keeping the comments, and refuses what `oillamp.toml` would refuse; `apply -` reads standard input. The settings pages of an application use it through `Config.ShowEffective` and `Config.Apply` for the host access, web, autosave and `historyMaxGrowthGb`. |
| `oillamp completion bash` | Works. |
| `oillamp version`, `oillamp help`, `oillamp guide`, `oillamp about` | Work. |
| `--verbose` | Works. |
| `--debug` | Accepted. Currently the same as `--verbose`. |
| `--no-color` | Works, as does the `NO_COLOR` environment variable. |
| `oillamp image` | Removed on purpose; see DECISIONS.md. Refused with a usage error. |

---

## Verified on real hardware

All on Ubuntu 24.04.5, GNOME on Wayland, podman 4.9.3, AMD Phoenix graphics.

### Host setup

- On a machine with none of the prerequisites, `doctor` named the missing packages and exited 3.
- `oillamp at` installed them with a single sudo password prompt, probed the host again, and
  continued.
- `--dry-run` printed about 35 steps and created nothing.

### Sessions

- A whole session: image, container, both windows, relays, control socket, shutdown.
- All three ways of ending it (Ctrl-C, closing the terminal `oillamp at` runs in, `oillamp stop`)
  removed the container and left no `session.json`, sockets or lock. Closing the shell window left
  the session running, and `oillamp shell` then opened a new shell into it (checked on 2026-09-23).
- `oillamp shell` opened a second shell as `agent` in `~/workspace`; closing it did not end the
  session.
- After the supervisor was killed with `kill -9`, `oillamp stop` found the orphaned container and
  removed it.
- A second Ctrl-C during shutdown no longer interrupts the cleanup.

### Runs and the schedule

Checked on 2026-09-29, in a real session started with `oillamp at <dir> --no-windows`, with
`schedule.enabled = true` and the sandbox's own pi:

| What | Result |
|---|---|
| `oillamp agent <dir> prompt` with pi's default model | pi started over ssh and took the prompt; the model service refused the model (403, the account's guardrail), and the run was reported as failed with that message and saved as a `run` snapshot |
| the same, with `defaultModel` set in the lamp's pi settings | pi, restarted for the next run, created the file asked for and answered in 4 seconds; the agent also wrote `~/workspace/NOTES.md` without being asked, as `AGENTS.md` tells it to |
| asking the agent to schedule a job for itself `in 1m` with `schedule_add` | the host accepted it, with an end 14 days out, and `oillamp agent <dir> schedule` listed it as the agent's |
| waiting | a minute later the job woke the agent in a new conversation; it did the work, the job came off the schedule, and the run was saved |
| `oillamp stop` | no run was in progress; the session ended as usual, with nothing left to save |

`oillamp history` then read as a log of the runs, and `git show --stat` of the last run's snapshot
listed its trailers, the agent's last message, the files it changed and pi's own record of the
conversation. Not tried for real: a run stopped by `schedule.max_run_minutes`, a run interrupted
by the session ending, and Ctrl-C during a run; the scenarios cover all three against a stand-in pi.

**The session's model, with real pi.** Checked on 2026-10-18 without a sandbox or a real model
service: real pi 1.3.0 in RPC mode, from the image's files, with the pi-edenai extension, pointed at
a stand-in OpenAI-compatible service on 127.0.0.1 that lists two models and streams each answer
with reasoning (`reasoning_content`) before its text, and logs every request. A script sent pi the
harness's commands, each run in a new pi process, as after a session restarts:

| Run | Commands | What pi sent, and what its file got |
|---|---|---|
| a new conversation, the session's model is pi's default (DeepSeek) | `new_session`, `get_state`, `prompt` | no `set_model`; pi itself wrote one `model_change` and the thinking level at the start |
| continue it, same model | `switch_session`, `get_state`, `prompt` | pi was already on DeepSeek, so no `set_model`; the request carried the first answer with its reasoning; no new `model_change` |
| continue it, the session's model is now GPT | `switch_session`, `get_state`, `set_model`, `prompt` | the request went to GPT, well-formed: the earlier answers as text only, without DeepSeek's reasoning; one new `model_change`; the thinking level stayed `medium` |
| continue it, GPT again | `switch_session`, `get_state`, `prompt` | pi reopened the conversation on GPT; no `set_model`; GPT's own earlier reasoning was sent back, DeepSeek's was not; no new `model_change` |
| `set_model` for a model the service does not list | `switch_session`, `set_model` | `success: false`, `Model not found: edenai/nobody/offers-this`; pi stayed on GPT and wrote nothing |
| a new conversation, the session's model is GPT, pi's default DeepSeek | `new_session`, `get_state`, `set_model`, `prompt` | GPT answered; the file holds pi's own `model_change` to DeepSeek, then the one to GPT |

**The session's model, in a real sandbox with Eden AI.** Checked on 2026-10-18, on a copy of a
genie's lamp whose only conversation had been answered by `tensorx/deepseek/deepseek-v4.1-flash`
at thinking level `medium`, which Eden AI had begun to refuse (400 `invalid_parameter`) on every
question, while pi's settings named `azure/gpt-6.1-sol`. The copy was given an agent id of its own,
so that it could run beside the original. Started with `--model azure/gpt-6.1-sol` and asked
`--in` that conversation, it answered in 4 seconds, from `azure/gpt-6.1-sol`, and the
conversation's file got exactly one new `model_change`. A second copy started without `--model`
failed the same question with the same 400, as before.

**pi's default model and instructions, written by the session, in a real sandbox with Eden AI.**
Checked on 2026-10-18 on a new scratch lamp, removed afterwards, started with `--model
azure/gpt-6.1-sol`, `--model-service https://api.eu.edenai.run` and three lines of instructions in
a variable named with `--instructions-env` (a name, and a secret word to give when asked). Once
the sandbox was up the session reported both files written; `settings.json` held the image's
`packages` (`git:github.com/edenai/pi-edenai`) with `defaultProvider` `edenai` and `defaultModel`
`azure/gpt-6.1-sol`, so the entrypoint's copy had happened first and was kept; `APPEND_SYSTEM.md`
held the text. One question, one model request: the answer, from `azure/gpt-6.1-sol` in 4 seconds,
gave the name and the secret word, and the new conversation's file held one `model_change`, pi's
own, so no `set_model` was needed.

**pi reads its settings again for each conversation.** pi 1.3.0's source makes a new settings
manager and resource loader whenever it starts or opens a conversation (`createRuntime` in
`main.js`, called by `newSession` and `switchSession`), and a check against real pi 1.3.0 in RPC
mode confirmed it: `defaultModel` changed in `settings.json` while pi ran, and the next
`new_session` started on the new model. So a model changed with `oillamp agent <dir> model` reaches the next
new conversation by way of the default, without restarting pi.

pi's source confirms why `set_model` is sent only when the model differs: `AgentSession.setModel`
always appends a `model_change`, and sets the thinking level again from the settings, and pi drops
an answer's reasoning when the model it is sent to differs in provider, API or id.

### The agent cannot reach the infrastructure

Tested as `agent` in a running sandbox:

| The agent tried | Result |
|---|---|
| `pkill -9 sway`, same for `swaybg` | Operation not permitted |
| `kill -9` on wf-recorder | Operation not permitted |
| `ls /run/lamp/` (sway's control socket) | Permission denied |
| overwrite, delete or create a file in `/oillamp/recordings` | refused |
| read a recording | works, as intended |

### Network

From inside a real sandbox, through the real proxy:

| Request | Result |
|---|---|
| `curl https://registry.npmjs.org/` | 200, via `CONNECT` |
| `curl http://deb.debian.org/debian/` | 200, plain HTTP |
| `npm install left-pad` | installed |
| `pip install requests` | installed into `~/.local` |
| `git clone https://github.com/…` | cloned |
| `curl http://192.168.1.1/` | denied, with the rule quoted, and printed in the supervisor's terminal |
| `apt-get update` | reaches its mirrors, then cannot write: the root filesystem is read-only |

### Web search

`lamp search` in a real session (checked by hand on 2026-11-20, not with a spike): oillamp built
from this tree, `oillamp at` on a new lamp whose network policy had one rule refusing
`search.yahoo.com`, and `podman exec --user agent … bash -lc 'lamp search …'`. Before that, the
same image with a container run as the sandbox is and a stand-in `CONNECT` proxy. See
[WEB-SEARCH.md](WEB-SEARCH.md).

| Check | Result |
|---|---|
| DNS in the sandbox | none |
| the first search, which starts SearXNG | five results in 2.1 s (2.2 to 2.8 s with the stand-in proxy) |
| a later search | five results in 0.8 to 1 s |
| engines that answered | `duckduckgo web`, Mojeek, and Yahoo where not refused; from this machine's address, Brave answered 429 and DuckDuckGo's HTML address a captcha on every search, which `lamp search` named on stderr |
| Yahoo, refused by the lamp's rule | `yahoo (HTTP connection error)`, with the line that a network rule of the lamp may refuse its site; the session's terminal printed `denied CONNECT search.yahoo.com:443 … by rule "no Yahoo search in this trial"` |
| hosts in the session's network log | the engines' only: `duckduckgo.com`, `html.duckduckgo.com`, `links.duckduckgo.com`, `search.brave.com`, `www.mojeek.com`, `search.yahoo.com` (denied) |
| a TCP port the agent listens on | none: SearXNG is on `/run/agent/searxng/searxng.sock` |
| the size of SearXNG's layer | 153 MB (its virtualenv 132 MB, of which curl_cffi 41 MB and babel 33 MB; its source 27 MB) |

`lamp fetch` the same way, in a real session whose network policy refused `example.com`
(2026-11-20; Firefox 153.6.0esr):

| Fetch | Result |
|---|---|
| `https://sqlite.org/wal.html`, an article | Markdown with headings, numbered lists and links; cut at 20000 of 34480 characters, with the command for the rest; 4.5 s |
| `https://react.dev/learn`, built with JavaScript | the article as Markdown, 13.7 kB; 3.3 s |
| `https://arxiv.org/pdf/1706.03762`, a PDF | its text through `pdftotext`, cut at 20000 of 39916 characters; 3.4 s |
| `https://example.com/` and `http://example.com/`, refused by the rule | exit 1 with the proxy's message, `… denied by rule "no example.com in this trial" in oillamp.toml`; 2 s |
| a missing page on sqlite.org | `answered HTTP 404: Not Found`, exit 1 |
| a host that does not resolve | `could not be loaded: oillamp: cannot resolve …`, exit 1 |
| Ctrl-C during a fetch; two fetches at once | exit 130, no Firefox left, profile deleted; the second waited for the first, both done in 8 s |
| hosts in the session's network log | the fetched sites and what their pages load (react.dev: Google Analytics, a sandbox bundler); none of Mozilla's |
| `poppler-utils`, for PDFs | about 11 MB with its libraries |
| files, in a second session: `robots.txt`, a JSON API answer, an Atom feed (XML) | printed as served, under `# robots.txt`, `# license`, `# master.atom`; 2.5 to 3.7 s |
| a `.zip` that Firefox downloads | noticed in the profile's `downloads`, fetched with curl, `is application/zip, 7307768 bytes, which lamp fetch does not read`, exit 1 in 3.3 s; no `~/Downloads` |
| a PDF served as `application/octet-stream` | its text through `pdftotext`; 4.5 s |
| a fetch killed with SIGKILL while loading | its Firefox and profile stayed; the next fetch stopped that Firefox, deleted the profile and printed the page, exit 0 in 4.5 s |

### Published web servers

`Verifying_Published_Web_Servers_Spec`, with podman 5.7.0 and the real image, a lamp with
`publish = "any"`:

| Check | Result |
|---|---|
| the session reports `opencode` published, port 4096 in the sandbox, linked at `<lamp id>.localhost` | yes |
| Python's `http.server`, started as the agent on 127.0.0.1:4096, answers a GET to 127.0.0.1:<host port> with `Host: <lamp id>.localhost:<host port>` | 200, through the relay and the infra user's socat on `web-opencode.sock` |
| `podman exec --user lamp <container> cat /proc/net/tcp /proc/net/tcp6` lists the agent's listener on 5173 | state `0A`, uid `1000`: the container's numbering |
| a server the agent starts on 5173 is found and published as `port-5173`, with its bridge started by `podman exec --detach --user lamp socat` | yes, within seconds |
| a GET to `port-5173`'s host port | 200 |

### The agent's shell

| Check | Result |
|---|---|
| `ssh <lamp> 'echo $HTTP_PROXY; type -t sdk'` | proxy set, `sdk` defined |
| `ssh <lamp> 'curl https://registry.npmjs.org/'` | 200 |
| `ssh <lamp> 'bash -l -c "echo \$PATH"'` | `~/.local/bin` still present |
| the profile read twice in one shell | no duplicate `PATH` entries |
| `sdk install java 21.0.12+1.1-tem`, then a new shell | Java 21 active, installed without prompting, still there after a restart |
| `sdk install groovy`, `sdk install gradle` | both work |

### The model key stays on the host

`Keeping_The_Model_Key_Out_Of_A_Real_Sandbox_Spec` (a spike) starts `oillamp at` with a real
`EDENAI_API_KEY` and a windowless terminal (checked on 2026-09-28):

| Check | Result |
|---|---|
| the lamp directory and oillamp's own output, during and after the session | the key is in none of it |
| every file the agent can read (home, session settings, sockets, `/tmp`, `/run`, `/etc`), and the environment and command line of every process it can see | the key is in none of it |
| `EDENAI_BASE_URL` and `EDENAI_API_KEY` in the sandbox; opencode's configuration | the relay, `http://127.0.0.1:3129/v3`, and the placeholder |
| the placeholder sent straight to `api.eu.edenai.run`; `api.edenai.run` | refused by Eden AI; refused by the network policy |
| a chat request through the relay, with the placeholder | answered by `mistral/mistral-small-latest` |
| `pi -p` and `opencode run`, holding only the placeholder | both get an answer from the model |
| the network log | records the model requests, never the key |

The bundled Java runtime of the single-file build completes a TLS 1.3 handshake with
`api.eu.edenai.run`, checking the certificate against the host name, with no modules beyond those
it already has.

`Using_A_Model_On_This_Machine_Spec` (a spike) starts a lamp through `dev.lamp.Lamp` with
`modelService("http://127.0.0.1:11434/v1")` and Ollama running `qwen2.5:0.5b` (checked on
2026-12-22):

| Check | Result |
|---|---|
| `EDENAI_BASE_URL` and `EDENAI_EU_ONLY` in the sandbox | the relay's address; EU only not set |
| `/v3/models` through the relay | Ollama's list, from `/v1/models` |
| a chat request through the relay | answered by the local model |
| `pi -p` | answers with the local model |

opencode's model list is Eden AI's, written when the image was built, so it does not offer a
local model's name.

`oillamp update <lamp>` installs opencode and pi again, at `latest` or the release pinned in
`agent_tools.versions`, and downloads opencode's model list again. The lamp switches to the new
image only if the build succeeds. `--system` builds the whole image again, from the newest base
image, and a start from an image older than 30 days warns. `Updating_The_Agent_Tools_Spec` checks
this with podman simulated,
and runs the installer script with stand-in npm, node and pi. No update has been run against a
real registry yet.

### An application holding a lamp

`Running_A_Lamp_For_An_Application_Spec` (a spike) runs one lamp through `dev.lamp.Lamp`, with the engine
started as a separate process from the test's own classpath, as an application would start it
(checked on 2026-09-28):

| Check | Result |
|---|---|
| a lamp created from nothing reports host, lamp, image and session, then `SessionOpened` | yes; no window opens |
| `Lamp.exec` runs as `agent` (uid 1000) in `/home/agent`, with the proxy and display set | yes |
| arguments with spaces, quotes and `$` arrive unchanged; exit code and error output are kept apart | yes |
| a program in the sandbox answers JSON messages one at a time while still running | yes |
| 8 MB of random bytes into the sandbox and back | identical, by SHA-256 |
| a file written by the agent is on the host, owned by the user | yes |
| `https://example.com` through the proxy; `http://192.168.1.1` | 200; 403 naming the rule, reported to the application and in the network log |
| a lookup or connection that ignores the proxy | fails: only `lo`, no name service |
| the user's home, the lamp directory, `oillamp.toml`, writing to `/usr` | none visible; not writable |
| `oillamp status` and `oillamp list` on the lamp | both see it |
| `close()` with `sleep 600` running | returns in seconds; container, `session.json` and lock gone |
| opening the lamp again | same agent id, its files still there |

`When_An_Application_Or_Its_Sandbox_Dies_Spec` (a spike) ends a lamp without asking:

| What happened | Result |
|---|---|
| the process holding the engine's standard input killed with `kill -9` | the engine shuts down within seconds, exits 0 and says the application let go; no container, `session.json` or lock left |
| the container killed with `podman kill` | the application is told within seconds, the engine exits 5, the container is removed, and `Lamp` refuses further commands |

`Two_Lamps_At_Once_Spec` (a spike) holds two lamps at once:

| Check | Result |
|---|---|
| two lamps started together | two agent ids, two containers, both running |
| each agent writes a file in its home | each reads only its own; neither finds the other's home or file |
| one lamp closed | it ends cleanly; the other keeps running and answering |
| the same lamp opened a second time | refused with `OIL-LOCK-001` and exit 4; the running one is unaffected |

### Genies, a chat app on lamps

`RunningARealGenieSpec` and `UsingGeniesForRealSpec` (spikes) run [Genies](GENIES.md) without its
window against real lamps, with a real Eden AI key (checked on 2026-09-28):

| Check | Result |
|---|---|
| a new genie wakes by itself: its lamp is lit through `dev.lamp`, pi starts in RPC mode | yes; the image was already built, so waking took seconds |
| its desktop over its own VNC client, against the real wayvnc | no password asked, full screen drawn |
| a file given to the genie | arrives in `~/inbox` |
| a message, answered through the model relay; a tool call writing `~/outbox/hello.txt` | the answer streams in; the file is announced and saved on the host where asked, unchanged |
| the genie put to sleep and woken again | the conversation comes back from pi |
| a conversation that forked, put into the genie's home; the genie sent to one branch, then the other (checked on 2026-09-29) | pi 0.87.1 starts with Genies' extension and moves; the chat shows the way to each branch, and the tree marks it. The image rebuilt itself with the extension in seconds |
| deleting the genie | its lamp is removed through the engine; nothing left |
| the key in the spikes' output | never |

The window was driven for real on 2026-09-28: a small program clicked its buttons, typed into it
and painted it into images, against a real lamp. A new genie woke from one click; a message typed
and sent with return was answered, and the file the genie wrote was announced with a Save button;
with Desktop pressed, the genie opened a terminal running `htop` on its desktop and the window showed
it live; Sleep and Delete left no container and no lamp. That run found three bugs the scenarios had
not, all fixed: rows in the list and the chat were not redrawn when their genie or answer changed; a
message sent right after typing could go out before the draft had the last keystroke; and a message
sent while pi was still starting was replaced by the conversation pi sent back late. The window has
not yet been used by a person.

The desktop at the size of its panel was checked the same way on 2026-10-02, against a real lamp
with Firefox in kiosk mode on its desktop: the page filled the panel exactly (it said 644 × 728,
the size the bar showed), a narrow window gave it 614 × 328, Fit and closing the panel gave the
desktop its own 1920 × 1080 back, and so did closing Genies with the genie kept running. On a
recorded lamp, the bar said the desktop keeps its size, the desktop was drawn fitted, and the
recorder logged no error.

### Desktop, recording, GPU

- `lamp info`, `screenshot`, `type`, `key` and `wait-stable` work against the real desktop.
  `lamp click`, `move`, `drag` and `scroll` work since pointer input goes through VNC (see the
  lessons table): a Swing button receives the click and fires its action, and an X11 program
  reports each press, release and scroll step at the requested position. `lamp type` delivers
  every character to a Swing text field, the first one included. The desktop spike checks this
  on every run: it clicks an X11 program and types into it using only `lamp`. A click can arrive
  one pixel short, because the compositor converts the position to a fraction of the screen and
  back.
- Windows float by default (`display.windows`). The desktop spike opens an X11 window, checks it
  opens at the size it asked for, moves it by its title bar and widens it by its right edge, all
  with `lamp drag` (checked on 2026-09-23). Before, the desktop tiled, and a single window filled
  the screen and could be neither moved nor resized. The `tiling` choice has no real-desktop check.
- GPU: after adding the user to the `render` group, sway held ten file descriptors on
  `/dev/dri/renderD128` with the AMD driver loaded and no software renderer. (The log line
  `amdgpu_cs_ctx_create2 failed (-13)` appears during start-up and is harmless: it is a probe of a
  different device.)
- Recording: `wf-recorder --framerate=10 -p crf=30` produced a 10 fps file (checked with
  `ffprobe`), and its duration matched the session within 1.6 s.
- `oillamp recordings`, `--open` (played in VLC) and `--prune` work on real infra-owned files.
- The desktop takes the size a viewer asks for. The desktop spike asks wayvnc for 640 × 400:
  `lamp info` says so, a fullscreen window has that size, and a floating window near the corner is
  moved onto the smaller screen at the size it had; asked for 1280 × 720 again, the floating window
  is back exactly where it was. On a recorded desktop wayvnc answers "not allowed", keeps serving
  the viewer, and the recorder logs nothing (checked on 2026-10-01).

### Packaging

| Measurement | Value |
|---|---|
| size of `build/dist/oillamp` | 49.2 MB |
| first run, including unpacking | 0.69 s |
| later runs | 0.14 s |
| with `PATH=/nonexistent` and an empty environment | runs |
| a truncated copy | refuses with an explanation, exit 70 |

### Assumptions about third-party tools

Checked by the spike tests (`./gradlew spikes`) and by hand. None of the fallbacks the original
design prepared was needed.

| Assumption | Result |
|---|---|
| Rootless podman works on Ubuntu 24.04 despite the AppArmor restriction on user namespaces | confirmed |
| `keep-id` maps your user to container uid 1000, and `podman unshare chown 1001:1001` gives a directory to the infra user | confirmed |
| A read-only container can still write to its bind mounts | confirmed |
| Unix sockets in a bind-mounted directory work in both directions across the user namespace | confirmed |
| Every package the image needs exists in Debian trixie, including `wlrctl` | confirmed |
| A non-root `sshd -i` works with trixie's OpenSSH | confirmed |
| Wayland clients accept an absolute path in `WAYLAND_DISPLAY` | confirmed |
| sway honours a custom headless screen size and applications render on it | confirmed |
| `vncviewer` connects to a Unix socket path directly | confirmed |
| A `.mkv` from wf-recorder is playable after the container stops | confirmed |
| Passing the GPU with `--device` and `--group-add keep-groups` works | confirmed (needs crun and the `render` group) |
| The npm package names for `pi` and `opencode`, and pi's extension install | confirmed: `@earendil-works/pi-coding-agent`, `@opencode/cli` (opencode 2; `opencode-ai` has 1.x only); the Eden AI extension installs only via `git:`, not `npm:` |
| pi and opencode reach Eden AI only through its EU endpoint | confirmed in a real sandbox, with the host pointing `EDENAI_BASE_URL` at the global endpoint: both answered through `api.eu.edenai.run`, offered its 270 models, and the proxy refused `api.edenai.run` |
| Terminal argument templates | confirmed only for the terminals on the development machine |
| wayvnc can set the viewer's window title | not checked; cosmetic |
| wayvnc 0.9.1 gives a headless screen the size a viewer asks for (RFB's ExtendedDesktopSize) | confirmed: it answers "passed on to the compositor", and reports the new size once sway has made it, while a viewer is connected |
| wf-recorder survives a change of the screen's size | **refuted**; see the lessons below |
| wayvnc reads a "set desktop size" message that arrives in pieces | **refuted**: it dropped the viewer ("uninterpretable qemu message"), and on a recorded desktop the whole desktop crashed. Genies sends it in one write |

---

## Supervised host access

The agent can reach the host only through the tools in [HOST-ACCESS.md](HOST-ACCESS.md), only in a
lamp whose `oillamp.toml` turns it on, and only for a request a separate model call allows. The
tools are an MCP server in the engine, which the sandbox's pi reaches through `socat`.

| What | Checked how |
|---|---|
| the gate: `may`, the read and change allowlists, the lamp's own files, the checker (or none, with `guards = "allowlists"`), the person, the log; `host_copy_in` byte for byte, not through links the agent planted, not past the allowlists or the checker; a folder the agent keeps swapping for a link leading no read or write outside the allowlists; the question naming the real path and quoting what is written | `Reaching_The_Host_Spec`, against the simulated machine and a stand-in checker |
| `host_edit_file` and `host_bash`: exit status and output, refusal, `may` without commands, `guards` with and without the person, commands with the allowlists as the only guard and its warning, the whole command shown to the checker, and to the person on the terminal, timeouts that stop what a command started, a call cancelled before it runs, the model key kept out of a command's environment | `Working_On_The_Host_Spec`, with `env` and `bash` really running on the test machine |
| MCP: `initialize` and version negotiation, `tools/list` with schemas, JSON-RPC errors, two calls on one connection, a closed connection withdrawing its calls, the socket gone when the session ends | `Serving_The_Host_Tools_Over_Mcp_Spec` |
| a real pi 1.4.0 (`pi mcp list --json`, with the same `socat` registration the extension makes) connecting to a session's socket and listing the tools | tried by hand on 2026-10-26, against a session in a scenario, outside a sandbox |
| the official MCP TypeScript SDK (`@modelcontextprotocol/sdk`) through `socat`: initialize, list, a `host_bash` call with a non-zero exit (`isError` false), a refusal (`isError` true), an unknown tool (`-32602`) | tried by hand on 2026-10-26, the same way |

Not tried yet: pi calling the tools inside a real sandbox with a real model, and the checker judging
real requirements on Eden AI.

## MCP servers for the harnesses

`[[network.mcp]]` gives pi and opencode MCP servers from the network, through a relay on the host
that holds their tokens.

| What | Checked how |
|---|---|
| the pi extension and the opencode plugin written at each start, rewritten when the list changes, removed when it is empty; `AGENTS.md`; pi's `mcp.json` and opencode's `opencode.json` left as they were; the relay's path, `Host`, token and dropped `Authorization`, 401 without the token, 404 for an unknown name; the merge by name; `config check`; adding and replacing a server with `--apply-config-toml` | `Giving_The_Harnesses_Mcp_Servers_Spec`, with a stand-in MCP server on this machine's loopback |
| real pi 1.5.2 loading an extension that registers an HTTP server with `pi.registerMcpServer`, and calling its tool in a conversation (`initialize`, `tools/list`, `tools/call`) | tried by hand on 2026-12-01, inside a sandbox, against a stand-in server; not through oillamp's relay |
| real opencode 2.3.0 loading a plugin from `~/.config/opencode/plugins` whose `ctx.mcp.transform` adds a remote server, keeping a server of the same name that `opencode.json` configures, and connecting to both (`GET /api/mcp` of `opencode serve`) | tried by hand on 2026-12-01, the same way |
| real opencode 1.19.6 refusing the opencode 2 plugin ("must default export an object with server()"), and loading `oillamp-mcp-opencode1.js`: connecting to the server it adds (`opencode mcp list`), and keeping a server of the same name that `opencode.json` configures | tried by hand on 2026-12-02, outside a sandbox, against a stand-in server |

Not tried yet: the whole way in a real sandbox (socat on 3130, the relay, a real MCP server), an
`https` server, a token, and a real MCP server answering with an event stream through the relay.
The relay's TLS for an `HTTPS://` address and its closing of an abandoned event stream are checked
against stand-in servers in `Giving_The_Harnesses_Mcp_Servers_Spec`.

## Known gaps

Places where the code does less than the configuration, the help text or the original design
suggests. Each is a decision for the team: implement it, or remove the option.

### Runs, messages and shared state for chat protocols

The `Lamp` API describes what a chat protocol such as AG-UI needs, in words of its own, so that a
server for such a protocol can be built on `dev.lamp` alone. These specs pin it down:

- `Submitting_A_Run_Spec`: `Lamp.prompt` with an observer bound to the run before it starts, a
  `LampRunHandle` whose `completion()` and `cancel()` concern that run only, the session's listeners
  still hearing it, context for one run (`withContext`), and a key the client gives a new
  conversation (`withConversationKey`, `Lamp.conversationWithKey`).
- `Keeping_Run_Messages_Spec`: message ids shared by the `MessageToAgent`, `MessageFromAgentStarted`,
  `MessageFromAgentText`, `ReasoningText` and `MessageFromAgentEnded` events and `LampConversation.transcript()`, ids a client gives its questions
  (`withMessageId`), tool calls with their arguments streamed and whole and their results as messages
  of their own, transcripts per branch, and importing a transcript, also one the client built.
- `Sharing_Conversation_State_Spec`: JSON state at each entry, `LampConversationHead` with a revision
  that survives a restart but not a restore, `continueFrom` that never overwrites (`CONFLICT`,
  `OIL-CONVERSATION-002`) and `forkFrom` that branches, absent state versus JSON `null`, and limits.
- `Calling_Client_Tools_Spec`: tools a client offers for one run, the agent waiting for any program
  of the session to answer (`answerToolCall`), a time limit, cancellation, and refused names.

The message events replaced `Said`, `Thought`, `Answered`, `ToolStarted` and `ToolFinished`, which are
gone: a run reports each message and tool call once, under its id.

Decisions, with what an AG-UI server does with them:

- **Heads stand at messages.** A `LampConversationHead` names a message id, the id a client sees in
  the events and in the transcript. An AG-UI server forks at "the message before the one the person
  edited or wants again" with `forkFrom`, and continues the newest message with `continueFrom`.
- **`continueFrom` never branches by itself; `forkFrom` does.** A stale head is refused
  (`OIL-CONVERSATION-002`) or the queued run ends as `CONFLICT`. The revision changes only when the
  lamp is restored, reset or switched to another history branch; "a message was added since" is
  checked on its own.
- **A client tool's call waits inside the run.** pi stores a tool's result as soon as the tool
  returns, so ending the run before the client answers would store a placeholder as the result. The
  run therefore stays in progress, `AgentStatus.Current.toolCallWaiting` names the call, and any program can
  answer it. An AG-UI server ends its own HTTP run at `ClientToolWaiting` (outcome success with the
  pending tool call, or an interrupt bound to it) and streams the rest of the same lamp run when the
  next request brings the tool message. The wait counts towards `schedule.max_run_minutes`; a
  late answer is refused with `OIL-RUN-001`.
- **Ids belong to a conversation**, on all its branches; imported messages keep theirs. AG-UI's
  thread id is a conversation key (`withConversationKey`). AG-UI run ids are the server's own,
  for one request each, so it keeps its own mapping to lamp runs while they last.
- **Kinds of message.** A `LampMessage` is a sealed `ToAgent`, `FromAgent` (with its reasoning, tool
  calls, model and failure) or `ToolResult`, each with only what that kind has. AG-UI's
  `system` and `developer` messages have no place in a conversation: the server gives them to the
  run with `withContext`. `activity` messages are the server's own and never reach Lamp. A failed
  answer keeps what the model wrote as its text and carries its failure apart (`MessageFromAgentEnded.failure`,
  `LampMessage.FromAgent.failure`). A run reports its question whole (`MessageToAgent`), since the
  client wrote it; only answers stream.

How it works: a program sends the whole question as JSON (`LampPrompt.toJson`) on the standard
input of `oillamp agent <dir> prompt --prompt-stdin`, which hands it to the session; the session checks it when it
takes it and again when its turn comes (`PromptCheckUtil`). Before each prompt the harness sends
`/oillamp-begin` to oillamp's pi extension (`oillamp-conversations.js`), which gives each message an
id that it saves as `oillampId`, saves the key and each state change as custom entries, puts the
state and the run's context into the system prompt, and offers the client's tools; the harness counts
the same ids from pi's events. A client tool's call reaches the session as an extension input
request, and `oillamp agent <dir> tool-result <call>` answers it. `Lamp.prompt` binds its observer before
the question leaves, and keeps the run's early events until the engine names the run. A restore, reset
or switch writes a new `.oillamp/history-version`, which the revisions are made from.

The extension was tried by hand against pi 0.86.1 with a stand-in model service: the ids, the custom
entries, the client tool's input request, the system prompt sections and an imported conversation
behave as the stand-in pi in the specs assumes. A spike that checks this against the pi in the image
is still to be written.

Not covered yet, and needed for AG-UI later:

- a run-bound id for `HostAccessAsked`, so that a protocol can present it as an interrupt and answer
  it by id, in the same way as a waiting client tool;
- token usage per message;
- runs that bring no new question: several new messages at once, a changed state alone, or a client
  tool's answer that came too late. `LampPrompt.appending(head, messages…)` would cover them; until
  then a server turns them into a question, or reports an error to its client.

The AG-UI server built on these contracts (`src/agui`, `docs/AGUI.md`,
`Serving_The_Agent_Over_AG_UI_Spec`) runs in the lamp's session when `[agui]` turns it on. Several
devices can share a thread: list the threads, open one while the agent answers, and stop its run
(`Continuing_A_Thread_On_Another_Device_Spec`). `serve = "anywhere"` keeps the lamp's identity key,
made when it is saved or at the session's start, and reports its address in `LampConfig.Agui`. Under
this address the person's devices reach the server from anywhere, through the library Hobnob
(`Reaching_A_Lamp_From_Anywhere_Spec`; `docs/AGUI.md`, "Reaching a lamp from anywhere").
This was tried by hand over the real internet on both ways, with the lamp and its guest on the same
computer and the pinned Tor bundle, and with oillamp's own client from before Hobnob on the fast
way. It has not been tried with Natter on a real phone since. The server's known limits are listed in `docs/AGUI.md`.

The ACP server (`src/acp`, `docs/ACP.md`) lets an editor use the agent of a running lamp with
`oillamp acp <dir>`. It is tested with a scripted client; chatting with the agent was also tried in IntelliJ IDEA.

### Settings that are accepted but have no effect

- `llm.api_key_env` and `llm.api_key_file` are never read. No API key reaches the sandbox.
- No `OPENAI_BASE_URL` or `OPENAI_API_KEY` is set, and no configuration files are written for
  opencode or pi. Only `OILLAMP_LLM_BASE_URL`, `OILLAMP_LLM_MODELS` and `OILLAMP_LLM_PROVIDER` are
  set when `llm.forward` names a forward.
- `--debug` does nothing beyond `--verbose`.

### Open questions

- `oillamp history <dir> restore` brings back the home, `oillamp.toml` and the schedule, but not the image an update chose:
  `.oillamp/image/tools-revision` is not in the snapshots. After a restore the lamp keeps its
  newest tools. Saving the revision in snapshots would not be enough, because the update after it
  removes the old image, so restoring would have to build that image again. That build installs
  whatever is `latest` on that day, not the tools the snapshot ran with, unless the versions were
  pinned. Undecided.

- The warning about an old image (`OIL-IMAGE-002`) goes by when the image was built. A plain
  `oillamp update` builds a new image, so the warning stops, although only the agent tools in
  it are new and Debian's packages are as old as before. Telling the two apart would mean
  reading the age of the cached apt layers (`podman history`), or remembering the last
  `--system` build per lamp. Undecided.

- Run numbers are counted from the `Oillamp-Run` trailers on every branch of the history and from
  the session's own count. With both `autosave.before_run` and `autosave.after_run` off, the
  history names no run, so the next session starts again at `run-1`, and pi's conversations can
  get the same name (`run-1 (job-2)`) in two sessions. After a reset or a deleted branch took the
  newest runs off every branch, their numbers are handed out again, and so are the names of pi's
  conversations for them, which stay in the homes of other branches only if those hold them.

### Host access, still missing

- The clipboard tools are refused with a "not built yet" answer: nothing on the host reads or
  writes the user's selection, because that needs a tool oillamp does not carry.
- Asking the user is covered against the simulated machine only: the question is an event, and
  the answer comes back with `oillamp agent <dir> allow` or `deny`, or `CliCommand.Agent.Allow` or `Deny`.
- An image built before host access became an MCP server has a pi that may not register MCP
  servers from extensions (pi 1.4.0 does). Such a lamp shows no host tools until `oillamp update`
  builds a new image.
- There are no long-running processes on the host: a command runs for at most 600 seconds, and
  its input is empty. No progress is reported while it runs.
- An application's `.checkerInstructions(...)` replaces the file's instructions, but the file still
  has to carry instructions of its own while `may` is not `"nothing"` and the guards include the
  checker, or it does not load.
- The checker has not been tried against Eden AI with real instructions, only against a stand-in
  answering fixed JSON.
- Converting an older lamp's `[host_access]` keys was tried on copies of two real Genies lamps
  (`oillamp config <dir> check`), not on the lamps themselves, and not yet with Genies running.

### Things that are described but do not exist

- No session log (`oillamp-<session>.log`) or container log (`container-<session>.log`) is
  written. `LampLayout` has paths for them, but nothing writes them.
  The only file in `.oillamp/logs/` is the network log. The container's own output is available
  with `podman logs oillamp-<id>` while the container exists; oillamp includes the last lines in
  the relevant problems.
- Firefox has no enterprise policy file, so it is not set to use the proxy. Whether it picks up the
  proxy environment variables on its own has not been checked.
- On a host with SELinux, the volume mounts would need `:Z`/`:z` labels. The host probe records
  whether SELinux is on, but nothing uses it. Only Ubuntu (AppArmor) has been tested.
- `catatonit` is a required host package, described as "the init process inside the container",
  but `podman run` is not given `--init`, so it is not used. The entrypoint is process 1.

### Disk space

- Follow-up retention review scenarios cover recovery from invalid configuration, abandoned
  temporary objects and dead-run pins, synchronous refresh callbacks, partial deletion failures,
  disabled maintenance and undoing a restore under budget pressure. A synthetic 10,000-file,
  1,000-snapshot shared-tree history prunes with a 256 MB heap after replacing per-snapshot
  descendant sets with incoming-edge counts. Power-loss durability barriers are implemented;
  physical power loss has not been tested.

- History now prunes after every new snapshot that takes the files in `history/objects` past the
  fixed initial snapshot size plus `[history].max_growth_gb` (default 2); within that, a save only
  adds up their sizes and reads no snapshot. Branch tips and active run bases survive; retained ids stay
  stable, even with disconnected branches. Scenarios cover real loose-object reclamation, Git
  integrity, previews, restore safety, saves during runs, run numbering and daily-limit accounting.
  `HistoryPruned` reports cleanup through the event API. Packed objects, additional refs and
  reflogs refuse pruning. Large-home performance and interruption during sweeping have not been
  tested on real hardware. There is still no way to exclude home paths such as `~/.cache`.

- Images built by an oillamp from before
  `~/.local/state/oillamp/which-lamps-use-which-sandbox-images.json` are not removed, only reported
  (`OIL-IMAGE-003`), and `podman image prune` for untagged leftovers is left to the user. Removing
  images is tested against the simulated podman; the exit codes of `podman image rm` and the JSON of
  `podman images` were checked by hand against podman 5.7.0.
- `podman image rm` also removes layers that only that image used. A build in another oillamp process
  that is just reusing them could fail; running it again works. This has not been seen, only reasoned.
- After building an image, a start or an update looks for the other lamps in the record. If such a
  lamp is on a network disk that hangs, the update hangs with it. A start does not, but it holds the
  lock on the record until its session ends, so other starts wait for it, up to 30 seconds.
- If a start waits in vain for the lock on the record, the process that holds it could remove the
  image just before the sandbox starts from it. The start then fails; the next one builds the image.
- If a lamp's path, or `XDG_STATE_HOME`, has characters that the locale cannot express, such as an
  umlaut under `LC_ALL=C`, the record may not be usable, or the start may fail.
- If `XDG_STATE_HOME` is set in some of the user's environments and not in others, there are two
  records, and each ignores the lamps in the other.
- The launcher unpacks every build of oillamp into its own directory under `~/.cache/oillamp/`, and
  nothing removes the old ones. On the development machine 50 of them took 4.1 GB.
- The output of a failed image build is only shown in the error (its last 40 lines). It is not
  saved to `.oillamp/logs/`.

### Inconsistencies

- `oillamp list` and `remove` recognise containers by the label `oillamp.lamp`; the archived
  specification calls it `oillamp.lamp-path`. The code is correct; the archive is not.

### Not yet tested

- `image.extra_setup_script` and `[environment]` in a real build and session: the build arguments,
  the order of the Containerfile's steps, the step's own failure handling (run with `sh`), the
  problem a failed script gives, and the profile reading `environment.env` and
  `OILLAMP_PREPEND_TO_PATH` are covered by `Adding_Tools_To_The_Sandbox_Spec`; no image with a
  setup script has been built with podman yet.

- `lamp fetch` in a real session with `[web] publish = "ask"` or `"any"`: that oillamp never
  offers Marionette's port 2828 is covered by a scenario with a simulated container
  (`Supervising_A_Session_Spec`), not yet seen in a real session.
- Published web servers with a real browser, and `opencode serve` behind a link. The data path
  itself is verified on real hardware (see "Published web servers" above), with Python's
  `http.server` and a plain HTTP request.
- `web.publish = "ask"` in a real session: the question and its answer are covered by scenarios
  with a simulated container; detection and the mid-session bridge, which `ask` shares with `any`,
  are verified for `any` only.
- A host without IPv6, where `/proc/net/tcp6` is missing: `cat` then fails but still prints
  `/proc/net/tcp`, whose text is read whatever the exit status.

- The startup and shutdown saves (off by default, `[autosave]`) in a real session with podman. Scenarios cover both with a
  simulated container, ending the session with `oillamp stop`. After Ctrl-C the same shutdown
  sequence runs, with the save in it; that was checked by reading the code, not by a test.
  `save`, `history` and `restore` were tried on a lamp directory made by hand, with a JDK
  (330 MB, 5,000 files) and a cloned git repository in the agent directory: the first save took 5
  seconds, a save with nothing changed 0.6 seconds, a restore 1.2 seconds. The JDK came back
  byte-identical and the cloned repository with a clean `git status`.
- Saving or restoring a home with hundreds of thousands of files, such as several `node_modules`.
- The Genies app has no buttons for the history yet; `dev.lamp.Lamp` offers `save`, `history`,
  `restore` and the branches.
- Genies now goes through the Lamp API only; that is tested against the engine on a simulated
  machine, with a stand-in pi. Not yet tried in the real app with a real lamp.
- Genies' schedule page was checked by drawing it offscreen at several window widths, and its
  reading and changing against the engine on a simulated machine; not yet used in the real app.
- The scheduling tools are pi's only. Another harness in the sandbox, such as opencode, has none.
- The session writes its model and instructions into pi's files without following links, through
  Java's `SecureDirectoryStream`. That is tested on Linux, the only system oillamp runs on; a
  system without it refuses to write those files, with a warning.
- A session started without `--model` leaves the model to pi: its default for a new
  conversation, and the conversation's own model for an old one. A lamp whose pi has no default
  model, or one the model service refuses, fails every run, and says so. With `--model`, every run
  is answered by that model; that is tested against a stand-in pi, against real pi, and once in a
  real sandbox with Eden AI (see "Runs and the schedule"). `oillamp agent <dir> model` and `Lamp.useModel` on a
  running session are tested against a stand-in pi only.
- Genies gives its lamps the settings' model and the genie's instructions through the Lamp API
  only, changes the model on awake genies with `Lamp.useModel`, and shows which model wrote an
  answer on hover. That is tested against the engine on a simulated machine, with a stand-in pi,
  not yet in the real app with a real lamp.

- Ubuntu 26.04, and any distribution other than Ubuntu 24.04.
- A Java Swing modal dialog on the sandbox desktop. (A Swing window works; see the lessons table.)
- Loading a native library from `~/libs` with `System.loadLibrary` in a real sandbox. (A fast
  scenario checks that the agent's shell puts `~/libs` and the system directories on Java's
  library path.)
- Firefox loading a website through the proxy.
- A forward to a real LLM service, and opencode or pi using it.
- An MCP server listed under `[[network.mcp]]`, reached by pi or opencode in a real sandbox.
- Skills pulled from a `[[skills]]` repository over ssh from a real server, and a whole session with
  them. (`Pulling_Skills_Into_A_Lamp_Spec` pulls with real git from local repositories. On
  2026-12-23, pi and opencode 2.6.7 of a real sandbox image each listed a skill from
  `/oillamp/session/skills`, attached read-only, with their settings written by hand.)
- A lamp copied with `cp -a`. The copy has the original's agent id, and the container name, runtime
  directory and ssh alias are all derived from it. Reading the code, starting the copy while the
  original runs would remove the original's container as "left over from an earlier session".
  Nothing checks that an agent id is unique. Undecided: refuse such a lamp, or give it a new id.
- A lamp path longer than 150 characters.
- Terminal emulators other than the ones on the development machine.

---

## Lessons from real hardware

Bugs that no simulation found, what caused them, and what changed. They explain several things in
the code that would otherwise look unnecessary.

| What happened | Cause | Change |
|---|---|---|
| The agent never answered on a local Ollama model: `Model not found: edenai/qwen2.5:0.5b. pi offers 13 models from edenai`. | pi-edenai now asks for `/models?view=models` and leaves out models without `endpoints`, which Ollama's list never has. It then offered its built-in Eden AI models. | For a service other than Eden AI, the model relay lists each model as its own endpoint when that view is asked for. |
| Adding an icon-only command could overwrite a labelled dock button with the same text. | Labels and icon-only commands shared one replacement and removal key. | Replacement distinguishes labels from commands; removal prefers a matching label and otherwise removes an icon-only command. Regression scenarios cover both insertion orders. |
| The dock's default buttons took too much horizontal space. | Every button rendered a label beside its icon, and custom items required a label. | Terminal and Firefox are icon-only with command tooltips. Custom buttons can omit the label with `lamp dock add COMMAND --icon ICON`, and are replaced or removed by command. |
| Starting a lamp appeared stuck while saving a large agent home. | Saving only reported its result, and did not start the CLI's activity line. | Startup, shutdown and manual saves show a temporary spinner with elapsed time on a terminal, replaced by the result when done. Redirected output gets a plain saving message. |
| The GPU was never used on a stock Ubuntu 24.04. | Ubuntu installs podman with runc, which cannot pass the render group into the container. | `crun` is a required package. |
| Building the image failed on a fresh machine. | Rootless podman on Ubuntu 24.04 has no network backend without `slirp4netns`. | `slirp4netns` is a required package. |
| `doctor` told users to "drop `--no-install`", a flag they never passed. | One boolean meant both "the user declined" and "this command never installs". | The `Installing` enum separates the two. |
| `--verbose` changed nothing. | The console renderer was copied, and the copy received the flag. | The renderer carries the flag itself. |
| `--dry-run` refused to run when sudo needed a password. | It planned as if it would execute. | A dry run no longer needs working sudo. |
| `oillamp list` failed on podman 4.9. | A `--format` template field that podman 4 does not have. | It reads `--format json`. |
| A session that failed to start exited with code 5 and said nothing. | The problem was stored in the shutdown reason and never printed. | Every start-up failure is printed before shutdown. |
| A second session on the same lamp had a working shell and a dead desktop. | The socket directory outlives the container, and wayvnc cannot bind a path that already exists. | The entrypoint and the host both delete the previous session's sockets and `ready.json`, the entrypoint checks that each server accepts a connection, and the host checks `ready.json` carries this session's id. |
| A second Ctrl-C during shutdown was reported as a bug in oillamp. | `podman stop` shares the terminal's process group, so it received the Ctrl-C. | Cleanup commands run under `setsid --wait`, and success is judged by whether the container is gone. |
| wayvnc said "Failed to load config. Permission denied". | `setpriv` keeps root's `HOME=/root`. | The entrypoint sets `HOME` and XDG directories per user. |
| Every session claimed it had fallen back from the GPU. | `${var:+…}` treats the string `false` as set. | Compared with `= true`. |
| GUI applications warned "'C' is not a UTF-8 locale". | sshd does not pass a locale, and the image's `ENV` does not reach a login shell. | The profile sets `LANG`. |
| `ssh <lamp> 'command'` had no proxy, display or `sdk`. | Only login shells read `/etc/profile`. | oillamp writes `~/.bashrc`, and the profile script can be read twice safely. |
| `~/AGENTS.md` did not exist, although the banner said to read it. | Nothing wrote it. | Written each session. |
| The agent guide said the screen was recorded when it was not. | Written before recording became opt-in. | It says which is the case. |
| `recording.crf` and `recording.max_fps` were ignored; recordings ran at 60 fps. | The entrypoint never passed them to wf-recorder. | Passed as `--framerate` and `-p crf=`/`-p qp=`. |
| Java Swing applications could not open a window: "Authorization required" / "Can't connect to X11 window server". | sway starts Xwayland as the infra user, and Xwayland only accepts its own user. The X11 socket directory was also `lamp`-only (sway runs with umask 077). No test had ever started an X11 application. | sway keeps Xwayland running (`xwayland force`), and the entrypoint creates `/tmp/.X11-unix` with mode 1777, opens the socket and runs `xhost +si:localuser:agent`. A spike and a static scenario check it; the agent guide says what to do if it ever fails again. |
| `lamp click` never clicked where it was told, and its clicks reached no window, in Swing or anywhere else. `lamp type` lost the first key in X11 applications. | `wlrctl pointer move` is relative, and each `wlrctl` call's virtual mouse disappears when it exits, taking pointer focus with it. Each `wtype` call sends a new keyboard layout, and Xwayland drops the key that comes with it. The earlier check only confirmed that `wlrctl` accepted the commands. | Pointer input goes through the desktop's VNC server (`lamp-pointer`), keyboard input waits 150 ms before the first key. A spike clicks and types into a real X11 application and checks what it received. |
| The new click-and-type spike failed on its first run although `lamp` worked. | The scenario before it leaves a terminal open, sway tiles the windows side by side, and the fixed click position was on the terminal. | The scenario asks X11 where the test window is and clicks its centre. |
| A 403 sometimes arrived without the sentence naming the rule. | Head and body were written separately; some clients read once. | One write. |
| After a viewer changed the desktop's size, the recording froze on its last picture, the recorder used four cores, and the file grew to 5,800 seconds of video in two minutes. The session reported itself healthy. | wf-recorder loses the screen at a change of size ("invalid buffer dimensions") and stays alive. wayvnc accepted size changes from any viewer, the agent included. | With recording on, wayvnc runs with `--disable-resizing`. A spike asks a recorded desktop for another size and checks that it says no. |
| A lamp could not be deleted. | Infra-owned files are a subordinate id on the host. | `oillamp remove`. |
| `oillamp remove` deleted a lamp whose container was still running, when `lamp.json` was already gone. | It looked for the container by a name derived from `lamp.json`. | It asks podman for a container labelled with the lamp's path. |
| The first real run failed with a 403: "Model(s) 'vertex/claude-sonnet-5-5' not allowed by your guardrail policy". | pi's default model, in a lamp whose pi had no model set, was one the account's Eden AI policy refuses. | Not a bug in oillamp: the run reported it, with the service's message. Set `defaultProvider` and `defaultModel` in the agent's `~/.pi/agent/settings.json`. |
| `pi` and `opencode` seemed to be missing. | Not a bug: the locally installed oillamp was older than the change. | Remember to run `./gradlew installDist` (or `singleFile`) after changing the image. |
