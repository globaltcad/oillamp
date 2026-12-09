# Handover: finishing the Lamp API redesign (2026-12-08)

This is for an agent that picks the work up without the conversation behind it. Read
[API-REDESIGN.md](API-REDESIGN.md) first, all of it: its principles and decisions are binding, and were made with the user.
Ask the user about anything they do not settle; do not invent new public API shapes on your own.

## Where things are

- **`main`** has steps 1 to 6c. The public API is now:
  - `dev.cli`: every value. That is `CliCommand` and all its records, `LampId`, `LampEvent`, and the
    values events and answers hold (`LampSave`, `LampBranch`, `LampJob`, `LampRun`, `LampPrompt`,
    `LampConfig`, …). `dev.cli` uses nothing but `java.*`, `sprouts.*` and itself;
    `The_Shape_Of_The_Code_Spec` enforces that.
  - `dev.lamp`: only behaviour, in five public types. `LampClient` (`local()`, `launchedBy(..)`,
    `onEvent(..)`, `run(..)`, `at(..)`, `join(..)`, `isRunning(..)`), `Lamp` (a running session),
    `LampLauncher`, `LampRunHandle` and `LampFailedException`.
  - The engine (`dev.oillamp`) parses a command line into a `CliCommand` in
    `CliCommandParserUtil`. `Parsed` and `Presentation` (verbose, debug, embedded) stay internal.
- **The Genies branch, `1-add-gui-support-for-better-usability`, is already rebased onto `main`
  with steps 1 to 8, and already adapted. Do not rebase it, and do not redo its compilation fixes.**
  - One `GUI:` commit at its tip moves Genies (`src/gui`, the `gui.*` specs) to `LampClient`,
    `dev.cli` and `LampConfig.Patch`. Genies' `LampSettingsPage` reads with `Config.ShowEffective`
    and writes with `Config.Apply` and `ConfigText.Patch`.
  - It compiles, its 343 specs pass, and Genies starts and shows its genies as before.
  - Its older commits do not compile on their own; the user accepted that.
  - Backups of every earlier state are on branches `backup/genies-before-*`.
- **Parked branches** (see "Parked work" in API-REDESIGN.md): `lamp-config-api` and `genies-config-tabs`. They
  are built on the old API. Do not merge them; take ideas and UI code from them.

## Step 8: the config patch model (done on branch `cli-command`, 2026-12-08)

- **`dev.cli.LampConfig`** is the effective configuration, answered by `Config.ShowEffective` and
  `Config.Apply` (as one `LampEvent.ConfigReported`). It has `model`, `hostAccess`, `network`
  (default, logging, rules, forwards, the lamp's own `mcp` and the read-only `userWideMcp`), `web`,
  `agui`, `history`, `autosave` and `schedule`. The tables not listed (`display`, `viewer`,
  `recording`, `limits`, `llm`, `git`, `image`, ...) are not in it yet and stay in the file; adding
  one means a record in `LampConfig`, a `...Patch` record, a line in `Patch.toToml()` and a line in
  `CommandExecutionUtil.configOf`. `LampConfig.HostAccess` has only the five values a person
  decides, not `checker_model` or `max_read_bytes`.
- **`LampConfig.Patch`** has the same tables as `...Patch` records with `Optional` values
  (`LampConfig.AutosavePatch`, ...), `Patch.none()` and a `withX(..)` for each table, and writes
  itself as TOML with `toToml()`. `CliCommand.ConfigText.Patch` sends it: `config <dir> apply -
  --patch`, TOML on standard input. The engine merges it like any TOML, except that the MCP servers
  of the patch replace the file's (`ConfigTree.mergedWith(.., listsReplaced)`); every other list
  replaced already.
- **`LampSettings` is gone**, with the events `HostAccessSettings`, `WebSettings`,
  `AutosaveSettings` and `HistoryGrowthLimit`.
- **MCP token:** `CliCommand.At.withMcpToken(server, Secret)`, in `mcpTokens` (`McpToken` holds the
  variable and, for an application, the secret); the engine reads `--mcp-token-env`, and warns
  with `OIL-NET-015` for a server the lamp lacks.
- **`[agui]`** keeps its valid values while `serve = "off"` (`LampTomlConfig.AgUi.Off`).
- **Specs:** `Changing_A_Lamps_Configuration_With_A_Patch_Spec` (new), `SettingsPage` (the scenarios'
  settings page, now on patches), the round-trip scenarios of `Reading_A_Command_Line_Spec`.

## Step 9: Genies' configuration tabs (implemented on `genies-config-patch`)

Review `genies-config-patch`. It builds on `1-add-gui-support-for-better-usability` already
adapted to the new Lamp API (see "Where things are"); no rebase or compilation fix is needed.

The requirements are in API-REDESIGN.md, under "Requirements for Genies' configuration tabs".
The review branch ports the parked SwingTree views and uses one `LampConfig.Patch` per save.
Host, Web, MCP and AG-UI have independent drafts. MCP secrets stay in the private shelf and
are checked against the lamp's own server name and URL before starting; AG-UI saves only hashes.
See `GENIES.md` for the user-facing settings. Host is the initial tab; the shared toolbar
switch goes from text and icons to icons only, then moves above the title as the page narrows.
The parked `genies-config-tabs` branch was a reference, not merged.
- **Genies' conventions** (they matter, the user cares about them):
  - all texts in `Lang`, in every language Genies has;
  - layouts from the page width in `GeniesState`, never from a component's own `onResize`;
  - SwingTree sizes are in scaled units already: never wrap them in `UI.scale()`;
  - no FlatLaf-only styling;
  - compact segmented switches like the header buttons, explaining only the selected option;
  - animations end gently, nothing pops in;
  - no tests of Swing view code, only of view models and the API.
- **Review:** screenshots at several widths and in at least two languages, several rounds, before
  showing the user.

## Small things left over

- **Settings no caller can reach yet:** `--no-install` on `doctor` and `config`, and `--dry-run` on
  `config path`, are accepted and change nothing. They are kept as documented flags.
- **The internal dry-run flag:** the engine's internal `Context` still carries a dry-run boolean,
  filled from the command, because deep set-up code reads it. Threading the command through
  instead would be a cleanup, not a behaviour change.
- **Following a queued run:** `Agent.Prompt.NoWait` answers a `LampRun`, and `LampClient` does not
  follow it. Following a run is what `Lamp`, the session, does. If an application needs to follow a
  run it started with `NoWait` without holding the session, that needs a design with the user.
- **Old scratch branches** (`genies-agui-rebase`, `genies-on-new-api`, `backup/*`) can be deleted
  once the user agrees.
