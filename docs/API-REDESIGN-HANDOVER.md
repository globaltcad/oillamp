# Handover: finishing the Lamp API redesign (2026-12-08)

This is for an agent that picks the work up without the conversation behind it. Read
[API-REDESIGN.md](API-REDESIGN.md) first, all of it: its principles and decisions are binding, and were made with the user.
Ask the user about anything they do not settle; do not invent new public API shapes on your own.

## Where things are

- **`main`** has steps 1 to 6c. The public API is now:
  - `dev.cli`: every value. That is `CliCommand` and all its records, `LampId`, `LampEvent`, and the
    values events and answers hold (`LampSave`, `LampBranch`, `LampJob`, `LampRun`, `LampPrompt`,
    `LampSettings`, …). `dev.cli` uses nothing but `java.*`, `sprouts.*` and itself;
    `The_Shape_Of_The_Code_Spec` enforces that.
  - `dev.lamp`: only behaviour, in five public types. `LampClient` (`local()`, `launchedBy(..)`,
    `onEvent(..)`, `run(..)`, `at(..)`, `join(..)`, `isRunning(..)`), `Lamp` (a running session),
    `LampLauncher`, `LampRunHandle` and `LampFailedException`.
  - The engine (`dev.oillamp`) parses a command line into a `CliCommand` in
    `CliCommandParserUtil`. `Parsed` and `Presentation` (verbose, debug, embedded) stay internal.
- **The Genies branch, `1-add-gui-support-for-better-usability`,** is rebased onto `main`. One
  commit at its tip adapts Genies (`src/gui`, the `gui.*` specs) to the API above. Its older commits
  do not compile on their own; the user accepted that. Backups of every earlier state are on
  branches `backup/genies-before-*`.
- **Parked branches** (see "Parked work" in API-REDESIGN.md): `lamp-config-api` and `genies-config-tabs`. They
  are built on the old API. Do not merge them; take ideas and UI code from them.

## Step 8: the config patch model

**Goal:** an application reads and changes every part of a lamp's `oillamp.toml` through values,
with no per-table methods. Today `Config.ShowEffective` and `Config.Apply` answer `LampSettings`,
which covers only host access, web publishing, autosave and the history budget.

1. **`LampConfig`, in `dev.cli`:** a record that mirrors the whole TOML file, table by table, as
   the engine's `LampTomlConfig` reads it: `[model]`, `[host_access]`, `[network]` (default, rules,
   forwards, logging), `[web]`, `[mcp]` (servers), `[agui]`, `[history]`, `[autosave]`,
   `[schedule]`, and so on. Nothing in it is optional; it is the effective configuration, defaults
   filled in.
   - Read `LampTomlConfig` and the lamp-file writer in the engine first. Do not duplicate
     defaults: the engine fills them in and reports the whole record in an event.
2. **`LampConfig.Patch`:** the same shape, with every table and field `Optional`. An empty one
   means "leave it". A list that is present (rules, MCP servers, forwards) replaces the whole list,
   so removing an entry needs no extra option.
3. **Commands:**
   - `Config.ShowEffective` answers `LampConfig`.
   - `Config.Apply` gains a third source beside the TOML string and the file: a
     `ConfigText.Patch(LampConfig.Patch)`. It travels as TOML on standard input (`apply -`), written
     by the patch itself, in `dev.cli`, without engine code. It answers `LampConfig`.
   - The engine writes the lamp file keeping the user's comments, as it already does for
     `config apply`.
4. **Retire `LampSettings`** and everything that only it used, since `LampConfig` replaces it.
5. **Bring back what the parked `lamp-config-api` branch did,** on this model:
   - MCP servers, own and user-wide. The user-wide ones are read-only and come from the user's own
     configuration, so `LampConfig` keeps them apart from the lamp's own.
   - An MCP server's token handed to the engine through its environment, as a `Secret` in
     `CliCommand.At`. It must never be written to `oillamp.toml`.
   - `[agui]` keeps its values when `serve = "off"`.
6. **Specs:**
   - scenarios that read, patch and read back each table;
   - a scenario that removes an MCP server by patching its list;
   - the round-trip spec extended to the patch source.

   Follow the `clear-scenarios` skill.

## Step 9: Genies' configuration tabs

The requirements are in API-REDESIGN.md, under "Requirements for Genies' configuration tabs". Build them on
`LampConfig` and `LampConfig.Patch`: each tab edits a draft `Patch` and saves it with `Config.Apply`.
- **The parked `genies-config-tabs` branch** has a working UI for all four tabs on the old API. Port
  its views and view models, not its API calls.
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
