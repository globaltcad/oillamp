# Redesigning the Lamp API around `CliCommand`

The decisions and requirements gathered while redesigning oillamp's API, and the plan, so that
work can go on from here in any session. Written 2026-12-08. Keep it current: mark steps done,
and rewrite decisions that change.

## The goal

The Lamp API (`dev.lamp`) has to converge with the command line, be future-proof, and be smaller.
Today it models everything a second or third time:
- `LampDirectory` rebuilds every command's arguments by hand and parses the answer back.
- `Lamp.Web`, `Lamp.Autosave`, `Lamp.HostAccess` and others copy the engine's `LampTomlConfig`.

From now on, the command line has **one typed model**, `CliCommand`. The engine runs it, and the API
sends it.
- **The CLI is generated from the model,** not the other way around.
- **Refactors shrink code.** No bloat, no layer that only translates.

## Design principles

- **Values are the best interfaces.** The inputs and outputs of the system are public, immutable values in
  `dev.cli`: the commands, the ids, the events and the answers, and what they hold. `dev.cli` depends on
  nothing but the JDK and sprouts (and itself), so even an event's JSON is written and read there, by hand.
- **Behaviour is as thin as it can be, and lives only in `dev.lamp`:** starting the engine, sending a
  command, a session that follows runs. `dev.lamp` has five public types.
- **The CLI is generated from the model:** a `CliCommand` writes its own arguments, and the engine reads
  them back into the same value.

## Decisions

### `CliCommand`, the typed model of the command line

- **Package:** it lives in its own public package, **`dev.cli`**. Package naming (a reversed
  domain, an `api.*` root) is deliberately set aside for now.
- **Naming:** records are named after the words people type (`oillamp history <dir> save` →
  `CliCommand.History.Save`).
- **Scopes:** `agent`, `history` and `config` are **sealed sub-interfaces**, not wrapper records.
  Each command record carries its own lamp `Path`:

  ```java
  sealed interface History<R> extends Answered<R> { Path lamp(); }
  record Save(Path lamp, String message) implements History<Optional<LampSave>> {}
  ```
- **Answers:** a command's answer type sits on `sealed interface Answered<R> extends CliCommand`, not
  on the root. The scopes pass it up (`History<R> extends Answered<R>`).
  - A command with nothing to answer answers `Done`, never `Void` or `null`.
  - Lists in answers are `Tuple`, not `java.util.List`.
- **Commands that cannot be sent:** commands that only make sense in a terminal (`view`, `shell`,
  `follow`, `help`, `version`, `about`, `guide`, `completion`, `genies`, `image`) implement only
  `CliCommand`, so the API cannot send them. `at` starts a session and has its own entry point.
- **A flag that changes the answer** splits the record. The variant is nested and named after the
  terminal:
  - `History.Reset` (the preview) and `History.Reset.Yes`;
  - `History.Prune` and `History.Prune.Yes`;
  - `History.Branch.Delete` and `History.Branch.Delete.Yes`;
  - `Remove` and `Remove.Yes`;
  - `History.List` and `History.List.All`;
  - `Agent.Prompt` and `Agent.Prompt.NoWait`.
- **Domain types, not strings:**
  - `LampId` is reused everywhere.
  - `LampId.Save` and `LampId.Conversation` are sealed, with **`Full`** (the whole id) and
    **`Partial`** (a beginning, as people type it).
    - Everything the engine reports is typed `Full`.
    - What goes in is typed `LampId.Save` / `LampId.Conversation`, so either kind works.
    - The engine resolves a `Partial`, and refuses one that matches none or several with an error
      event, as the terminal always has.
    - A prompt's `Partial` conversation is resolved once, when the prompt is taken.
  - `LampId.Branch` names a branch, with the engine's naming rules.
  - Times are `Instant`, read when the command line is read, against a `Clock`.
- **What a command record holds** (this rule decides how the API grows and shrinks):
  1. its **arguments**, as fields;
  2. its **options with a value**, as `Optional` fields, or with a default where the terminal has
     one;
  3. its **on/off switches**, as `ValueSet<Command.Flag>`, an enum nested in the command (for
     example, `At.Flag.ENABLE_SCHEDULING`). Constants say what is typed, such as `NO_VIEWER` for a
     default-on switch, so that an empty set means the defaults.

  A switch that later needs a value moves from (3) to (2). An option that becomes a plain switch
  moves the other way. Nothing else changes shape.

  Options with a value are not put in a set of sum-type values: a set cannot keep two of one kind
  out (`Model("a")` and `Model("b")`), and reading one would mean looking it up by class.

  `--dry-run` is inlined into each command that takes it: a nested record if it changes the
  answer, otherwise one of that command's flags.
- **`CliOptions` disappears:**
  - **Intent** goes into the commands that read it, mostly `At`.
  - **Presentation** (`--verbose`, `--debug`, `--embedded`) stays internal to the engine. Its
    `parse(..)` returns `record Parsed(CliCommand command, ValueSet<Presentation> presentation)`.
    Nothing about presentation is public.

### `LampClient`, which sends commands

- **Configured once** with how the engine starts (`launchedBy`: its own process, or in-process for
  tests) and who hears the events (`onEvent`).
- **`<R> R run(CliCommand.Answered<R> command)`** runs any command that has an answer and returns
  that answer, typed. Inside, the engine still reports events, and each command's answer is read
  from them in one place.
- **`at(At)`** starts a session and returns it.
- **Objects for things that live, data for requests.** A running session (a process, a connection,
  events) stays an object. Everything else is a `CliCommand`. Settings for starting a session, such
  as the model key and instructions, are intent, so they belong to `At`.

### What a command holds that is not on the command line (decided 2026-12-08)

Some commands need text that never goes on a command line, where every user of the machine can read
it in the process list: TOML for `config apply -`, a prompt, a tool's answer, the model key, the
agent's instructions. **The record holds all of it.** Three methods of `CliCommand` say how it
travels, so that `LampClient.run` sends a command and nothing beside it:

- `arguments()`: the command line, with `-`, `--prompt-stdin` or `--instructions-env <name>` where
  the text would be;
- `standardInput()`: the text the engine reads from its standard input, if any;
- `environment()`: the variables the engine is started with, if any. The names are chosen by the
  command (for example `OILLAMP_MODEL_KEY`), not by the caller.

- **Secrets** (the model key, instructions, checker instructions) are a small `Secret` value:
  `toString` prints `***secret***`, `equals` compares the value, so that logs, events and test
  failures never show one.
- **Round trip:** `parse(arguments(c))` equals `c` apart from what travelled in `standardInput()`
  and `environment()`; the round-trip spec checks that, and the two methods on their own.
- **`config apply`** has three sources, all as commands: a TOML string, a file path, and (step 8) a
  patch model. A string and a patch travel on standard input (`apply -`, a patch as `apply - --patch`), never as
  `apply-toml` on the command line. `Config.Apply` is `Answered` (it answers the `LampConfig` the file now has).
- **`at`** starts a session and so returns an object, not a value: `LampClient.at(At)` is its own
  entry point and follows the same rules for its secrets.

### Configuration: a patch model (step 8, done)

- **Patches:** `LampConfig.Patch` represents a whole `oillamp.toml`, or part of one. Tables and
  fields are `Optional`, and empty means "leave it as it is".
- **Lists:** a list that is present replaces the lamp's list as a whole. That is how an MCP server
  is removed, without a `--replace` option.
- **Reading:** `config show-effective` answers with the complete `LampConfig`, in which nothing is
  optional.
- **Retiring the old methods:** this replaces `hostAccess()`, `web()`, `autosave()` and
  `historyMaxGrowthGb()`, and gives network, MCP and AG-UI settings their home.

## How we work

- **Commits:**
  - one line each: `Oillamp: …` for the engine and API, `GUI: …` for Genies;
  - no body, and never any Claude/AI attribution;
  - not one commit for every small thing: fold fixes into the unpushed commit they belong to.
- **Tests:**
  - compile after every commit;
  - run the specs a change touches while working;
  - run the **full suite once, at the end** of a step, not after every commit.
- **Branches:** the user reviews on their local `main` and pushes themselves. Before moving a
  branch, look where it is checked out. If the user has it, move it there with
  `git merge --ff-only`, or with `git reset --keep` after an amend, so that `.idea/vcs.xml` and
  `src/promo/` stay as they are.
- **Genies:**
  - is rebased onto `main` after each API step, and adapted in one commit at its tip;
  - its older commits are not made to compile again this time (the user's decision, 2026-12-08);
  - Genies uses only `dev.lamp` (and later `dev.cli`), never engine internals.

## The plan

| # | Step | State |
|---|---|---|
| 1 | Rename `Command` → `CliCommand`; scopes and names after the terminal; `LampId.Run/Job/Question/ToolCall`; times as `Instant` | done, pushed |
| 2 | Scopes as sealed sub-interfaces, `Answered<R>`, `Done`, the nested flag records, `Tuple` answers | done, pushed |
| 3 | `LampId.Save/Conversation` → `Full`/`Partial`, `LampId.Branch`, typed fields; Genies adapted | done, pushed |
| 4 | Split up `CliOptions`: intent into the commands (flags as `ValueSet<…Flag>`, dry-run inlined), presentation internal (`Parsed`) | done |
| 5 | Move `CliCommand` (and `LampId`) to the public `dev.cli`; `CliCommand.arguments()`; `LampClient` with `run(..)` | done |
| 6a | Retire `LampDirectory`'s and `Lamp`'s methods that `LampClient.run` covers; move callers and specs over | done |
| 6b | Commands hold their stdin text and secrets (`Secret`, `standardInput()`, `environment()`, `Config.Apply` and `Config.ShowEffective` answering `LampSettings`); `LampClient.run` sends them; `LampClient.at`, `join` and `isRunning`; `LampDirectory` retired | done |
| 6c | `LampEvent` and the values in it move to `dev.cli`, which depends on nothing but the JDK and sprouts; `Agent.Prompt.NoWait` answers a `LampRun`; the `Lamp.HostAccess`, `Web` and `Autosave` settings are nested in `LampSettings` | done |
| 7 | Genies on `LampClient` and `LampConfig.Patch`: rebased onto step 8 and adapted | done (one `GUI:` commit at the tip of the Genies branch) |
| 8 | The config patch model (`LampConfig`, `LampConfig.Patch`, `ConfigText.Patch`, `At.withMcpToken`), answering `config show-effective` / `apply`; `LampSettings` retired. `LampConfig` has `[model]`, `[host_access]` (the five values a person decides), `[network]` with MCP servers, `[web]`, `[agui]`, `[history]`, `[autosave]` and `[schedule]`; the other tables stay in the file | done (full suite green, 1367 scenarios) |
| 9 | Genies' configuration tabs on the patch model (below) | implemented on `genies-config-patch`, ready for screenshot review |

How to continue, in full detail, is in [API-REDESIGN-HANDOVER.md](API-REDESIGN-HANDOVER.md).

## Parked work, to rebuild on the new API

- **Branch `lamp-config-api`:** four engine/API commits that read and write `[network]`, MCP servers
  (own and user-wide, with removal), a token handed to the engine for an MCP server, and `[agui]`.
  - The API shape there is superseded by step 8.
  - Its engine pieces are still needed: the MCP token through the engine's environment, and
    `[agui]` keeping its values when `serve = "off"`.
- **Branch `genies-config-tabs`** (built on `lamp-config-api`): the access page's tabs (Host, Web,
  MCP, AG-UI). The UI is largely reusable. Its last three commits have not been reviewed.

### Requirements for Genies' configuration tabs

- **Tabs:** a genie's access page becomes the page for configuring its lamp, with tabs **Host**,
  **Web**, **MCP** and **AG-UI**, as a row of buttons at its top right, styled like the genie's
  tool buttons.
- **Host is selected by default.** Its title and layout stay in place on a wide page. The tabs
  show icons and labels when there is room, then icons alone. The title moves below the tabs only
  when it no longer fits beside the icon-only switch.
- **Convergent (responsive) at every width and in every language,** checked with screenshots at many
  widths, over several review rounds. Compact, in Genies' design language: segmented switches, only
  the chosen option explained, `?` panels for more. No wasted space, no layout jitter, no tests of
  Swing views.
- **Saving:** each tab has its own Save/Undo. Drafts survive switching tabs, and a tab with unsaved
  changes shows a mark on its button.
- **Web:**
  - internet on/off (`network.default`) first;
  - a full rule editor (add, edit, remove, reorder; the first match wins);
  - forwards, which bypass the rules;
  - the logging switches;
  - the web servers (publish and ports).
- **MCP:**
  - what an MCP server is, in plain words;
  - the lamp's own servers (add, edit, remove);
  - the user-wide servers, read-only;
  - a token either pasted in Genies (kept like the model key, never in `oillamp.toml`, handed to
    the engine at start) or named by `bearer_token_env`, which is explained.
- **AG-UI:**
  - `serve` (off, this computer, open, with HTTPS in front explained), the port, web origins, and
    hosts (with open only);
  - token hashes, listed short and removable;
  - **a token generator:** 32 random bytes as hex, with show/hide, copy, and a **QR code of the
    token alone**, using `io.nayuki:qrcodegen`. Only the SHA-256 is stored; Genies says so, and
    that the token cannot be shown again.
- **Not now:** `[display]`, `[viewer]` and `[recording]`; their defaults are fine.
