# The ACP server

`oillamp acp <dir>` lets an editor work with the agent of a running lamp, over version 1 of the
[Agent Client Protocol](https://agentclientprotocol.com) (ACP). The editor starts the command
itself, as it starts any ACP agent, and the two exchange JSON-RPC messages over standard input and
output, one on a line.

Built 2026-12-22, and tested with a scripted client on the simulated machine
(`Working_From_An_Editor_Spec`, `Reopening_An_Editors_Sessions_Spec`,
`Allowing_Host_Access_In_An_Editor_Spec`, `Restricting_What_Acp_Clients_May_Do_Spec`). Chatting with the
agent was also tried by hand in IntelliJ IDEA 2026.3. Not yet tried with a real editor: files it sends
with a prompt, and its MCP servers.

## Using it

Start the lamp with the project as its workspace, and leave it running:

```sh
oillamp at ~/lamps/project --mount-workspace-to ~/project
```

Then add `oillamp acp`, with the lamp's directory, to the editor as an agent. Use absolute paths: an
editor started from the desktop may not have the `PATH` of your shell, and does not know `~`.

**IntelliJ IDEA** and the other JetBrains IDEs, with the AI Assistant plugin (no JetBrains AI
subscription is needed):

1. Open the AI Chat tool window, and choose *Add Custom Agent* in the menu behind its three dots. The
   IDE opens `~/.jetbrains/acp.json`.
2. Add the lamp under `agent_servers`, beside any agents that are there:

   ```json
   {
     "agent_servers": {
       "oillamp": {
         "command": "/path/to/oillamp",
         "args": ["acp", "/home/me/lamps/project"]
       }
     }
   }
   ```

   `command` is the oillamp program itself, not the folder it is in. The path after `acp` is the
   lamp's directory, the one with `oillamp.toml` in it, and not the workspace.

   An oillamp built with `./gradlew installDist` has no Java of its own. It also needs
   `"env": { "JAVA_HOME": "/path/to/jdk-27" }`, or it runs with whichever `java` the IDE finds.
   To offer several models, see [A list of models](#a-list-of-models).
3. Choose *oillamp* in the chat's list of agents. If it is not there, restart the IDE.

The project open in the IDE must be the lamp's workspace, or a folder in it. The agent does not see which
file is open unless the IDE sends it. The IDE also brings an MCP server of its own, which can tell the agent
more; oillamp uses it only if you [allow it](#client_may_provide_mcp_servers). When something does not work, *Get ACP Logs* in the same menu has what the
agent wrote to its log. If the chat says that the sign-in options did not load, the IDE may not have been
able to start the program: check the paths. JetBrains describes all this in
[its documentation](https://www.jetbrains.com/help/ai-assistant/acp.html).

**Zed**, in its `settings.json`:

```json
{ "agent_servers": { "oillamp": { "type": "custom", "command": "/path/to/oillamp", "args": ["acp", "/home/me/lamps/project"], "env": {} } } }
```

The editor must have the workspace open, or a folder in it: the directory after
`--mount-workspace-to`, or without that option, `workspace` in the agent's home. Standard output carries ACP and nothing
else; problems and logs go to standard error, which editors keep in a log.

### A list of models

An editor has no menu for the lamp's models. Make your own: add the same lamp several times, name each
entry after a model, and give that model in its arguments with `--model`. The editor then lists them as
agents to choose from. In `~/.jetbrains/acp.json`, for example:

```json
{
  "agent_servers": {
    "oillamp (Deepseek)": {
      "command": "/path/to/oillamp",
      "args": ["acp", "/home/me/lamps/project", "--model", "<id of the Deepseek model>"]
    },
    "oillamp (Qwen)": {
      "command": "/path/to/oillamp",
      "args": ["acp", "/home/me/lamps/project", "--model", "<id of the Qwen model>"]
    },
    "oillamp": {
      "command": "/path/to/oillamp",
      "args": ["acp", "/home/me/lamps/project"]
    }
  }
}
```

- The names are yours to choose. The id is the one your model service uses, as in `oillamp agent <dir> model <id>`.
- An entry without `--model` uses whichever model the lamp has at that moment.
- All entries are the same agent, with the same files and conversations. Only the model differs.
- A lamp has one model at a time. Each prompt from an entry with `--model` sets it, and it stays set
  for scheduled jobs and other programs too. Do not have two entries work at the same moment: one prompt
  could be answered by the other's model. For that, use two lamps.

## Where it lives

The server is the package `dev.acp`, in a source set of its own (`src/acp`), as the AG-UI server is.
It uses only the public API (`dev.lamp`, `dev.cli`), and `AcpServer` is its one public class, which
the engine loads by name (`AcpServerStartUtil`). `The_Shape_Of_The_Code_Spec` checks both. The
engine commands behind the API run on threads of the same process (`InProcessLauncher`).

Outside the package, ACP needed: the command itself; `Machine.standardOutput()`;
`SessionOpened.mountedWorkspace`, the host directory that is the workspace; and the event
`QuestionClosed`, which says that a question to the person no longer waits.

## What each message does

| ACP | The lamp |
|---|---|
| `initialize` | Answers with version 1 and what the server can do, including `_meta.steering.supported`. Everything else is refused before it. |
| `session/new` | Checks `cwd`, and notes the client's MCP servers. The conversation begins with the first prompt, with the session's id as its key and the editor's name as its tag `client`. |
| `session/prompt` | A run, `Lamp.prompt`. The agent is told with each one that it comes over ACP, whose server it cannot see. Text, links to files, and pictures and the contents of files unless `[acp]` forbids them; no sound. |
| `_session/steering` | A message that joins the turn in progress, `LampPrompt.withWhileWorking(STEER)`. Answers `{"outcome":"injected"}` or `{"outcome":"startedNewTurn"}`. With `_meta.steering.idleBehavior = "promptRequired"` it answers `{"outcome":"promptRequired","reason":"noRunningTurn"}` when idle. |
| `session/cancel`, `$/cancel_request` | Stops the run. The prompt is answered `cancelled`. |
| `session/update` | Text, reasoning (`agent_thought_chunk`), tool calls and their results. While `spawn_agents` runs, its call says how far each subagent is. Updates of a run the editor did not start, such as the run for a background task's end (`LampRun.Cause.TaskEnded`), are sent to the session of its conversation outside a prompt turn. |
| `session/load`, `session/resume` | Opens a conversation again, with or without sending what was said. |
| `session/list` | The conversations the client may see, 100 at a time, without those the schedule began. With `cwd`, those of that folder. |
| `session/set_title`, `session/delete` | Renames or deletes the conversation. One the agent works in is not deleted. |
| `session/close` | Stops the session's run. |
| `session/request_permission` | Asks the person about a host request of a run this editor started. Only "Allow once" is a yes. When it is answered elsewhere, the request is cancelled. |

A session is found by its id as a conversation's key, and otherwise as a conversation's own id. So
conversations begun at a terminal or in a chat app can be opened in the editor too, if
`client_may_see_conversations` is `"all"`.

A run that fails, takes too long or loses its session answers the prompt with an error, since ACP
has no stop reason for them.

## Paths

The project is `/home/agent/workspace` in the sandbox, and some other directory on the person's
computer. `PathMapping` keeps the two apart:

- `cwd` must be the workspace or a folder in it. Any other directory is refused, because the agent
  would work on other files than the person sees.
- Links to files in a prompt become paths in the sandbox. Files of tool calls, and the changes to
  them, become paths on the computer. A file only the sandbox has, such as `/tmp/x`, gets none.
- Paths in plain text are not translated: a program cannot tell reliably what is a path. Instead the
  agent is told, with every prompt, which directory its workspace is on the computer, and which
  folder is open. The note is part of the run and not of the conversation, which may go on in a chat
  app.
- An editor that opens the workspace through a symbolic link gets paths that begin with the link.

## Decisions

- **The lamp must be running.** `oillamp acp` starts without it, and refuses sessions with the command
  that starts it. Once it runs, the editor can go on without restarting anything.
- **An editor that quits stops its runs.** Nobody would see their answers. The lamp goes on.
- **MCP servers of the client are used only when named.** ACP wants agents to take every server that runs
  as a program. These run on the person's computer, outside the sandbox and the checks of
  `[host_access]`, so a session begins without them, and a note before the first answer names them. See
  [`client_may_provide_mcp_servers`](#client_may_provide_mcp_servers).

## Security

The agent works in a sandbox, and the client, such as your editor, on your computer. What passes between them
passes the sandbox's border. The `[acp]` table of the lamp's `oillamp.toml` says what may. These are
the defaults:

```toml
[acp]
client_may_connect             = true
client_may_see_conversations   = "begun_over_acp"
client_may_send_pictures       = true
client_may_send_file_contents  = true
client_may_approve_host_access = true
client_may_provide_mcp_servers = [] # For example: ["jetbrains_air_ide"]
```

| Setting | What it risks | Turn it off when |
|---|---|---|
| `client_may_connect` | any program of yours can give the agent work | you do not use an editor with this lamp |
| `client_may_see_conversations` | the client reads, renames and deletes conversations | (the default is the strict one) |
| `client_may_send_pictures` | pictures reach the model service | they must not leave your computer |
| `client_may_send_file_contents` | contents of any file reach the agent and the model service | the agent may only know the workspace |
| `client_may_approve_host_access` | a wrong click in the editor lets the agent act on your computer | you want to decide in the terminal only |
| `client_may_provide_mcp_servers` | **the agent acts on your computer, outside the sandbox** | (off unless you name a server) |

In Genies, the ACP tab of a genie's Access page has the same settings. It can save them only while the
genie sleeps, as `oillamp config <dir> apply` refuses while a session runs.

The server reads the table with each request, so a change needs no restart. A prompt the agent works on
already is finished under the settings it began with. When the file has a mistake, clients are refused
until it is put right, so a misspelt restriction is never taken for none. `oillamp config <dir> check` finds mistakes.

These settings are about what the client may do. They protect the lamp's data and your computer from what
crosses between the two, and not from a hostile program on your computer: one that runs as you can
read the lamp's files and edit `oillamp.toml` without ACP.

### `client_may_connect`

With `false`, `oillamp acp` refuses every session, and says which setting is the reason. The lamp, its
terminal and its chat apps go on as before. ACP has no password: every program that runs as you can start
`oillamp acp`. It listens on no port, so nothing on the network can reach it.

### `client_may_see_conversations`

- `"begun_over_acp"`: the conversations begun over ACP, by whichever client.
- `"all"`: also those of the terminal and of chat apps. Choose it to go on in the editor with what you began elsewhere.

It covers listing, opening, going on with, renaming and deleting alike. A conversation the client may not see is
to it as if it did not exist.

### `client_may_send_pictures`

Whether a prompt may have pictures, such as screenshots. The agent gets them, and so does its model
service. With `false` the client is told so when it connects, and a prompt with a picture is refused. A picture
the client sends as a file of an unknown kind is not recognised; forbid file contents too to keep those out.

### `client_may_send_file_contents`

An editor can send a file in two ways:

- **as a link.** The agent then reads the file itself, which works only for files it can see: those in the
  workspace, as they are saved. Links are always allowed.
- **with its contents**, whole or the lines you selected, as they are in the editor, saved or not. The file can
  come from anywhere on your computer, also from outside the workspace.

This setting is about the second. The editor decides what it sends, and may add files on its own. The contents
reach the agent and its model service, and stay in the conversation. With `false` the client is told so when it
connects, and a prompt with contents is refused.

### `client_may_approve_host_access`

It matters only for a lamp with `[host_access]`, whose agent can ask to do something on your computer. With `true`, the
editor shows you these questions for the runs it started. Only its "Allow once" is a yes. With `false`, you answer
elsewhere, as at the terminal of `oillamp at`.

Turn it off if your editor answers such questions by itself, as some do in an "auto-approve" mode: oillamp
cannot tell that from your click.

### `client_may_provide_mcp_servers`

An editor can bring MCP servers: programs with tools for the agent. An IDE's own server may say which file is
open, search the code as the IDE understands it, rename a symbol, or run a build. By default the agent gets none
of them, and a note before the first answer names those that were left out. To allow one, add its name as the
note shows it:

```toml
client_may_provide_mcp_servers = ["jetbrains_air_ide"]   # IntelliJ's own
```

`oillamp acp` then starts that server on your computer when you send a prompt, offers its tools to the
agent as `client__<server>__<tool>`, and passes on calls and answers. It stops the server when the session is
closed, or at the next prompt once the name is off the list, `client_may_connect` is `false` or the file has a
mistake. To stop it at once, close the editor.

**This opens a way out of the sandbox.** Before you name a server, know that:

- Its tools run on your computer, with your rights. The sandbox, `[network]` and the checks of `[host_access]` do
  not apply to them, and nobody is asked before a call. The editor only shows it, with "on your computer" behind
  the tool's name.
- You allow all its tools, also those a later version adds. Look at what they are. With one that writes files anywhere
  or runs commands, builds or run configurations, the agent can do whatever you can, such as reading your keys or
  changing `oillamp.toml`.
- The agent need not be malicious. A web page or a file it reads can hold instructions that it follows.
- What the tools answer reaches the agent and its model service, such as code of other projects open in the IDE.
- The name is what the client says it is, and oillamp does not check which program is behind it. You trust the
  client with that.

If the server's own settings can switch off single tools, switch off those that write or run something. For a
server the agent needs whichever program you use, prefer `[[network.mcp]]`, which belongs to the lamp and
not to the editor.

**IntelliJ's server** is set up in *Settings | AI | MCP Server*:

- **Shell on your computer.** Its tool `execute_terminal_command` gives the agent one, outside the sandbox. The
  agent has a shell in the sandbox already, so clear *Enabled* for this tool under *Exposed Tools*. Decide the
  same for others that write or run something, such as `execute_run_configuration`, `build_project`,
  `apply_patch` and `create_new_file`.
- **Confirmation.** Under *Command execution*, leave "Run shell commands or run configurations without
  confirmation (brave mode)" off. JetBrains does not document
  for which tools the IDE then asks, so do not rely on it for the point above.
- **Tools behind a router.** The agent may see only one tool, `execute_tool`, and have to guess the names of the
  others. That is the IDE's "router-only" mode. Clear it for the tools the agent should see one by one, or choose
  with "Enable router-only mode for" which agents it applies to.
- **Paths.** The tools take paths of your computer, or relative to the project. The agent is told so.

Details: what a server says about using its tools (MCP's `instructions`) is given to the agent with each prompt. Only servers that are started as a program can be used, not those at an address. They are started in your
home directory and not in the workspace, where the agent could have put a file that they load. A server
that does not start is left out of the session, and the chat says why. An answer longer than 100,000 characters is cut,
and pictures in answers are not passed on.

### What holds without a setting

- The server never asks the client to read or write files or to run commands (`fs/…`, `terminal/…`).
  `Wire.Outgoing` lists all it can send.
- Images and HTML tags in the agent's text arrive as plain text (`SafeMarkdown`), because an editor
  that loads an image from the web sends out what the agent wrote into its address, past the lamp's
  network rules. Links stay. Where editors may disagree on what is
  code, code may show `&lt;` for `<` or hold an invisible character (U+2060): in a paragraph behind a
  link, and in a code block that is indented by more than three spaces, as in a nested list, or begins on
  the line of a list's or a quote's sign, and all code after such a block. The filter was tried with random texts against three Markdown
  parsers (commonmark, markdown-it, marked). An editor with another parser may read a text differently,
  so this is a second line of defence, and no proof. The titles of tool calls are not
  changed, since ACP has them as plain text.

### What no setting here restricts

**The agent's own tools.** By the time the client hears of a call, the agent has made
it; the sandbox, `[network]` and `[host_access]` are what holds it back.

**The mounted workspace is a way out of the sandbox.** The agent can change every file in it, and some
are run on the computer by other programs: `build.gradle` when an IDE imports the project, `.git/hooks`
when the person commits, the IDE's own run configurations and tasks, `package.json` scripts. No
setting here changes that. Look at what the agent changed before you build, commit or let the IDE
import the project, and leave the IDE's own protection for untrusted projects on.

## Known limits

- The agent sees files as saved, not the editor's unsaved changes, unless the editor sends the contents
  with the prompt. Which file is open it knows only if the editor, or an MCP server of its, says so.
- A diff of `write` shows the whole file as new, since the call does not say what was there before.
- The model is chosen with `oillamp acp --model`, not in the editor's own menu. A lamp has one model for
  everything: the option gives it the model before each prompt, and scheduled jobs and other programs
  get it from then on too. So does the checker of host access, unless `host_access.checker_model` names
  its model. Of two prompts with different models sent at the same moment, or while the
  agent still works on another one, one can be answered by the model of the other.
- No remote transport.
- Subagents are not sessions of their own, as ACP allows: the engine says how far each is, and not what
  it writes and which calls it makes.
- No ACP 2, which is not final yet.
- A session of an oillamp from before `mountedWorkspace` does not say that its workspace is mounted.
  Its editor is then refused; stopping and starting the lamp puts that right.
