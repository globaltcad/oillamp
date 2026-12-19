package dev.oillamp;

import dev.cli.LampPrompt;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import dev.cli.CliCommand;
import dev.cli.CliCommand.About;
import dev.cli.CliCommand.At;
import dev.cli.CliCommand.Completion;
import dev.cli.CliCommand.Config;
import dev.cli.CliCommand.ConfigInput;
import dev.cli.CliCommand.ConfigText;
import dev.cli.CliCommand.Doctor;
import dev.cli.CliCommand.Acp;
import dev.cli.CliCommand.Follow;
import dev.cli.CliCommand.Guide;
import dev.cli.CliCommand.Help;
import dev.cli.CliCommand.Image;
import dev.cli.CliCommand.ModelOverride;
import dev.cli.CliCommand.NoCommand;
import dev.cli.CliCommand.Recordings;
import dev.cli.CliCommand.Remove;
import dev.cli.CliCommand.Shell;
import dev.cli.CliCommand.Status;
import dev.cli.CliCommand.Stop;
import dev.cli.CliCommand.Update;
import dev.cli.CliCommand.Version;
import dev.cli.CliCommand.View;
import dev.cli.LampConfig;
import dev.cli.LampId;

import sprouts.Association;
import sprouts.Tuple;
import sprouts.ValueSet;

/// Reads a command line into a [CliCommand], and says how to use oillamp: the engine's half of
/// the command line. The commands themselves, which an application may send as well, are
/// [CliCommand]; what turns one back into a command line is [CliCommand#arguments()], and
/// `Reading_A_Command_Line_Spec` keeps the two in step.
final class CliCommandParserUtil {

    private CliCommandParserUtil() {}

    /// Reads the command line into a [CliCommand], and how the terminal is to show what it does,
    /// or says what is wrong with it. A time such as `in 2h` is read on `clock`.
    static Result<Parsed> parse(Tuple<String> arguments, Clock clock) {
        ValueSet<Presentation> presentation = ValueSet.of(Presentation.class);
        // The options only one command reads. The on/off switches of a command's `Flag` are read
        // from commandOptions.
        boolean confirmed = false;
        boolean wait = true;
        boolean all = false;
        boolean delete = false;
        boolean promptFromInput = false;
        boolean steer = false;
        // The value of each option in VALUE_OPTIONS that was given, given either as `--open=x` or
        // as the argument after it; pending is the option still waiting for its value.
        Association<String, String> values = Association.between(String.class, String.class);
        Optional<String> pending = Optional.empty();
        Tuple<String> positional = Tuple.of(String.class);
        // Every option other than the four that apply to all commands, as it is spelt in usage(),
        // so that a command given one it does not take can refuse it.
        Tuple<String> commandOptions = Tuple.of(String.class);
        // After `--`, everything is taken as it is written, so a prompt may start with a dash.
        boolean literal = false;
        for (String argument : arguments) {
            if (literal) {
                positional = positional.add(argument);
                continue;
            }
            if (pending.isPresent()) {
                if (pending.get().equals("--mount-workspace-to") && argument.startsWith("-"))
                    return Result.err(ProblemCatalogUtil.usage("--mount-workspace-to needs a host directory", usageOf("at")));
                values = values.put(pending.get(), argument);
                pending = Optional.empty();
                continue;
            }
            if (argument.equals("--")) {
                literal = true;
                continue;
            }
            String option = VALUE_OPTIONS.stream().filter(taking -> argument.startsWith(taking + "="))
                    .findFirst().orElse(argument.equals("-y") ? "--yes"
                                      : argument.equals("-m") ? "--message" : argument);
            if (OPTIONS_OF.values().any(taken -> taken.contains(option)))
                commandOptions = commandOptions.add(option);
            if (VALUE_OPTIONS.contains(option) && argument.startsWith(option + "=")) {
                values = values.put(option, argument.substring(option.length() + 1));
                continue;
            }
            switch (option) {
                case "--verbose", "-v" -> presentation = presentation.add(Presentation.VERBOSE);
                case "--debug"         -> presentation = presentation.add(Presentation.DEBUG).add(Presentation.VERBOSE);
                case "--no-color"      -> { }   // handled by execute, before anything was printed
                case "--embedded"      -> presentation = presentation.add(Presentation.EMBEDDED);
                // A command's `Flag`, read from commandOptions.
                case "--dry-run", "--no-install", "--init", "--no-viewer", "--no-windows", "--no-shell",
                     "--spawn-viewer", "--spawn-shell", "--spawn-opencode-web", "--no-opencode-web", "--enable-scheduling", "--system", "--prune",
                     "--view-only", "--window", "--failed", "--patch", "--personal", "--technical" -> { }
                case "--yes"           -> confirmed = true;
                case "--no-wait"       -> wait = false;
                case "--all"           -> all = true;
                case "--delete"        -> delete = true;
                case "--prompt-stdin"  -> promptFromInput = true;
                case "--steer"         -> steer = true;
                // The way most programs are asked, beside `oillamp help` and `oillamp version`.
                case "--help", "-h"    -> { return Result.ok(new Parsed(new Help(), presentation)); }
                case "--version"       -> { return Result.ok(new Parsed(new Version(), presentation)); }
                default -> {
                    if (VALUE_OPTIONS.contains(option))
                        pending = Optional.of(option);
                    // A lone `-` is no option: it names standard input, as in `config <dir> apply -`.
                    else if (argument.startsWith("-") && !argument.equals("-"))
                        return Result.err(ProblemCatalogUtil.usage(
                                "'" + argument + "' is not an option oillamp knows", usage()));
                    else
                        positional = positional.add(argument);
                }
            }
        }

        if (pending.isPresent()) return Result.err(switch (pending.get()) {
            case "--message" -> ProblemCatalogUtil.usage(
                    "--message needs the text to save with, for example --message \"before the upgrade\"",
                    usageOf("history <dir> save"));
            case "--in" -> ProblemCatalogUtil.usage(
                    "--in needs a conversation, as `oillamp agent <dir> conversations` lists them", usageOf("agent <dir> prompt"));
            case "--after", "--instead-of" -> ProblemCatalogUtil.usage(pending.get()
                    + " needs a message id, as `oillamp agent <dir> conversations <conversation>` shows them", usageOf("agent <dir> prompt"));
            case "--cron" -> ProblemCatalogUtil.usage(
                    "--cron needs a value, for example --cron \"0 9 * * 1-5\"", usageOf("agent <dir> schedule"));
            case "--at" -> ProblemCatalogUtil.usage(
                    "--at needs a value, for example --at \"2026-10-01 09:00\"", usageOf("agent <dir> schedule"));
            case "--expires" -> ProblemCatalogUtil.usage(
                    "--expires needs a value, for example --expires \"in 14d\"", usageOf("agent <dir> schedule"));
            case "--model-service" -> ProblemCatalogUtil.usage(
                    "--model-service needs a value, for example --model-service https://api.eu.edenai.run",
                    usageOf("at"));
            case "--model-key-env" -> ProblemCatalogUtil.usage(
                    "--model-key-env needs a value, for example --model-key-env MY_MODEL_KEY", usageOf("at"));
            case "--model" -> ProblemCatalogUtil.usage(
                    "--model needs a value, for example --model azure/gpt-6.1-sol",
                    usageOf(positional.isEmpty() ? "at" : positional.first()));
            case "--instructions-env" -> ProblemCatalogUtil.usage(
                    "--instructions-env needs a value, for example --instructions-env MY_INSTRUCTIONS", usageOf("at"));
            case "--checker-instructions-env" -> ProblemCatalogUtil.usage(
                    "--checker-instructions-env needs a value, for example --checker-instructions-env MY_RULES",
                    usageOf(positional.isEmpty() ? "at" : positional.first()));
            case "--mcp-token-env" -> ProblemCatalogUtil.usage(
                    "--mcp-token-env needs a value, for example --mcp-token-env wiki=WIKI_TOKEN", usageOf("at"));
            case "--apply-config" -> ProblemCatalogUtil.usage("--apply-config needs a file path", usageOf("at"));
            case "--apply-config-toml" -> ProblemCatalogUtil.usage("--apply-config-toml needs TOML text", usageOf("at"));
            case "--mount-workspace-to" -> ProblemCatalogUtil.usage("--mount-workspace-to needs a host directory", usageOf("at"));
            case "--run" -> ProblemCatalogUtil.usage(
                    "--run needs the run whose tool call this answers, for example --run run-3", usageOf("agent <dir> tool-result"));
            default -> ProblemCatalogUtil.usage(
                    "--open needs the session to play, for example --open 20260101-120000",
                    "oillamp recordings <dir> [--open <session>] [--prune]");
        });

        Optional<String> modelService = values.get("--model-service");
        Optional<String> modelKeyEnv = values.get("--model-key-env");
        Optional<String> model = values.get("--model");
        if (modelService.isPresent()) {
            Optional<String> wrong = ConfigLoadingUtil.serviceProblem(modelService.get());
            if (wrong.isPresent())
                return Result.err(ProblemCatalogUtil.usage(
                        "--model-service \"" + modelService.get() + "\": " + wrong.get(), usageOf("at")));
        }
        if (modelKeyEnv.isPresent() && !ConfigLoadingUtil.isVariableName(modelKeyEnv.get()))
            return Result.err(ProblemCatalogUtil.usage(
                    "--model-key-env \"" + modelKeyEnv.get() + "\": expected the name of an "
                  + "environment variable, such as EDENAI_API_KEY", usageOf("at")));
        if (model.isPresent()) {
            Optional<String> wrong = ModelOverride.idProblem(model.get());
            if (wrong.isPresent())
                return Result.err(ProblemCatalogUtil.usage(
                        "--model \"" + model.get() + "\": " + wrong.get(), usageOf(positional.isEmpty() ? "at" : positional.first())));
        }
        ModelOverride modelOverride = new ModelOverride(modelService.map(URI::create), modelKeyEnv, model);
        Optional<String> instructionsEnv = values.get("--instructions-env");
        if (instructionsEnv.isPresent() && !ConfigLoadingUtil.isVariableName(instructionsEnv.get()))
            return Result.err(ProblemCatalogUtil.usage(
                    "--instructions-env \"" + instructionsEnv.get() + "\": expected the name of an "
                  + "environment variable, such as MY_INSTRUCTIONS", usageOf("at")));

        // What an application asks for with the `Lamp` API, for `at`. The checker instructions are a long text, so the variable is named
        // and the text is read from the environment, like the instructions.
        Optional<String> instructionsForTheChecker = values.get("--checker-instructions-env");
        if (instructionsForTheChecker.isPresent() && !ConfigLoadingUtil.isVariableName(instructionsForTheChecker.get()))
            return Result.err(ProblemCatalogUtil.usage(
                    "--checker-instructions-env \"" + instructionsForTheChecker.get() + "\": expected the name of an "
                  + "environment variable, such as OILLAMP_CHECKER_INSTRUCTIONS", usageOf(positional.isEmpty() ? "at" : positional.first())));
        Optional<At.HostAccessGrant> hostAccess = instructionsForTheChecker.map(At.HostAccessGrant::new);

        ValueSet<Presentation> shown = presentation;
        if (positional.isEmpty()) return Result.ok(new Parsed(new NoCommand(), shown));

        String command = positional.first();
        Tuple<String> rest = positional.removeFirst();
        // `agent <dir> <action>` is read as the command `agent <action>` on <dir>, so that each
        // action has its own options, arguments and usage lines, as a command of its own has.
        // An action oillamp does not know is refused here, before anything else is checked.
        if (command.equals("agent") && rest.size() > 1) {
            String action = rest.get(1);
            if (!AGENT_ACTIONS.contains(action))
                return Result.err(ProblemCatalogUtil.usage("'" + action + "' is not something "
                        + "`oillamp agent <dir>` does; it does " + AGENT_ACTIONS_IN_WORDS, usageOf("agent")));
            command = "agent " + action;
            rest = rest.removeAt(1);
        }
        // How the command is written in what oillamp says about it, such as `agent <dir> prompt`.
        String asWritten = command.startsWith("agent ") ? "agent <dir> " + command.substring("agent ".length()) : command;

        Optional<ValueSet<String>> takes = OPTIONS_OF.get(command);
        if (takes.isPresent()) {
            Optional<String> misplaced = commandOptions.stream()
                    .filter(option -> !takes.get().contains(option)).findFirst();
            if (misplaced.isPresent())
                return Result.err(ProblemCatalogUtil.usage(
                        "`oillamp " + asWritten + "` does not take " + misplaced.get(), usageOf(asWritten)));
            if (NEEDS_A_LAMP.contains(command) && rest.isEmpty())
                return Result.err(ProblemCatalogUtil.usage(
                        "`oillamp " + command + "` needs the path of a lamp directory",
                        "oillamp " + command + " <dir>"));
            // Usually a shell pattern such as `test*` that expanded to more than one; acting on
            // the first and ignoring the rest would look as if it had done them all.
            if (ONE_LAMP_ONLY.contains(command) && rest.size() > 1)
                return Result.err(ProblemCatalogUtil.usage(
                        "`oillamp " + command + "` works on one lamp, but was given " + rest.size()
                      + " directories (" + rest.join(", ") + "); run it once for each",
                        "oillamp " + command + " <dir>"));
            int allowed = MOST_ARGUMENTS.get(command).orElse(Integer.MAX_VALUE);
            if (rest.size() > allowed && allowed == 0)
                return Result.err(ProblemCatalogUtil.usage(
                        "`oillamp " + asWritten + "` takes no arguments, but was given "
                      + rest.join(" "), usageOf(asWritten)));
            if (rest.size() > allowed)
                return Result.err(ProblemCatalogUtil.usage("`oillamp " + asWritten
                      + "` was given more than it takes, starting with '" + rest.get(allowed) + "'", usageOf(asWritten)));
        }

        Result<CliCommand> read = switch (command) {
            case "version" -> Result.ok(new Version());
            case "help"    -> Result.ok(new Help());
            case "about"   -> Result.ok(new About());
            case "guide"   -> Result.ok(new Guide());
            case "image"   -> Result.ok(new Image());
            case "completion" -> {
                String shell = rest.isEmpty() ? "bash" : rest.first();
                if (!shell.equals("bash"))
                    yield Result.err(ProblemCatalogUtil.usage(
                            "oillamp only ships a completion script for bash, not '" + shell + "'",
                            "oillamp completion bash"));
                yield Result.ok(new Completion());
            }
            case "doctor" -> Result.ok(new Doctor(
                    rest.isEmpty() ? Optional.empty() : Optional.of(Path.of(rest.first())), switchesOf(Doctor.Flag.class, commandOptions)));
            case "config" -> {
                String action = rest.size() > 1 ? rest.get(1) : "check";
                if (rest.size() > 2 && !action.equals("apply") && !action.equals("apply-toml"))
                    yield Result.err(ProblemCatalogUtil.usage("`oillamp config <dir> " + action + "` takes nothing "
                            + "after it, but was given '" + rest.get(2) + "'", usageOf("config")));
                Path lamp = Path.of(rest.first());
                ValueSet<Config.Flag> flags = switchesOf(Config.Flag.class, commandOptions);
                yield switch (action) {
                    case "check"          -> Result.ok(new Config.Check(lamp, flags));
                    case "show-effective" -> Result.ok(new Config.ShowEffective(lamp, flags));
                    case "path"           -> Result.ok(new Config.ShowPath(lamp, flags));
                    case "apply" -> rest.size() == 3
                            ? commandOptions.contains("--patch") && !rest.get(2).equals("-")
                                ? Result.err(ProblemCatalogUtil.usage("--patch goes with `oillamp config <dir> apply -`: "
                                        + "the patch is read from standard input", usageOf("config")))
                                : Result.ok(new Config.Apply(lamp, rest.get(2).equals("-")
                                    ? commandOptions.contains("--patch") ? new ConfigText.Patch(Optional.<LampConfig.Patch>empty())
                                                                          : new ConfigText.StandardInput(Optional.empty())
                                    : new ConfigText.File(Path.of(rest.get(2))), flags))
                            : Result.err(ProblemCatalogUtil.usage("`oillamp config <dir> apply` needs a TOML file, "
                                    + "or - to read the TOML from standard input", usageOf("config")));
                    case "apply-toml" -> rest.size() == 3
                            ? Result.ok(new Config.Apply(lamp, new ConfigText.Inline(rest.get(2)), flags))
                            : Result.err(ProblemCatalogUtil.usage("`oillamp config <dir> apply-toml` needs the TOML "
                                    + "text", usageOf("config")));
                    default -> Result.err(ProblemCatalogUtil.usage("'" + action + "' is not a config action",
                            usageOf("config")));
                };
            }
            case "at" -> {
                ValueSet<At.Flag> flags = switchesOf(At.Flag.class, commandOptions);
                Optional<String> contradiction = At.Flag.contradictionIn(flags);
                if (contradiction.isPresent())
                    yield Result.err(ProblemCatalogUtil.usage(contradiction.get(), usageOf("at")));
                if (presentation.contains(Presentation.EMBEDDED))
                    for (String spawning : Tuple.of(String.class, "--spawn-opencode-web", "--spawn-shell", "--spawn-viewer"))
                        if (commandOptions.contains(spawning))
                            yield Result.err(ProblemCatalogUtil.usage(
                                    spawning + " needs a terminal start, without --embedded", usageOf("at")));
                Optional<String> file = values.get("--apply-config");
                Optional<String> inline = values.get("--apply-config-toml");
                if (file.isPresent() && inline.isPresent())
                    yield Result.err(ProblemCatalogUtil.usage(
                            "choose either --apply-config or --apply-config-toml", usageOf("at")));
                try {
                    Optional<ConfigInput> input = file.<ConfigInput>map(path -> new ConfigInput.File(Path.of(path)))
                            .or(() -> inline.map(ConfigInput.Inline::new));
                    Optional<Path> workspace = values.get("--mount-workspace-to").map(Path::of);
                    if (workspace.filter(path -> path.toString().isEmpty()).isPresent())
                        yield Result.err(ProblemCatalogUtil.usage("--mount-workspace-to needs a host directory", usageOf("at")));
                    // The tokens an application gave for MCP servers: each server's name and the variable
                    // that holds its token, such as `wiki=OILLAMP_MCP_TOKEN_WIKI,tickets=OILLAMP_MCP_TOKEN_TICKETS`.
                    Association<String, At.McpToken> mcpTokens = Association.betweenSorted(String.class, At.McpToken.class);
                    for (String pair : values.get("--mcp-token-env").map(text -> text.split(",", -1)).orElse(new String[0])) {
                        int equals = pair.indexOf('=');
                        String server = equals < 0 ? "" : pair.substring(0, equals);
                        String variable = equals < 0 ? "" : pair.substring(equals + 1);
                        if (McpServer.nameProblem(server).isPresent() || !ConfigLoadingUtil.isVariableName(variable)
                                || mcpTokens.containsKey(server))
                            yield Result.err(ProblemCatalogUtil.usage("--mcp-token-env \"" + values.get("--mcp-token-env").get()
                                    + "\": expected <server>=<variable> pairs separated by commas, each server once, such as "
                                    + "wiki=OILLAMP_MCP_TOKEN_WIKI", usageOf("at")));
                        mcpTokens = mcpTokens.put(server, new At.McpToken(variable, Optional.empty()));
                    }
                    yield Result.ok(new At(Path.of(rest.first()), input, workspace, modelOverride,
                            instructionsEnv, Optional.empty(), hostAccess, mcpTokens, flags));
                } catch (java.nio.file.InvalidPathException invalid) {
                    yield Result.err(ProblemCatalogUtil.usage("invalid path: " + invalid.getReason(), usageOf("at")));
                }
            }
            case "update" -> Result.ok(new Update(Path.of(rest.first()), switchesOf(Update.Flag.class, commandOptions)));
            case "view"   -> Result.ok(new View(Path.of(rest.first()), switchesOf(View.Flag.class, commandOptions)));
            case "shell"  -> Result.ok(new Shell(Path.of(rest.first()), switchesOf(Shell.Flag.class, commandOptions)));
            case "stop"   -> Result.ok(new Stop(Path.of(rest.first())));
            case "status" -> Result.ok(new Status(Path.of(rest.first())));
            case "follow" -> Result.ok(new Follow(Path.of(rest.first()), switchesOf(Follow.Flag.class, commandOptions)));
            case "acp"    -> Result.ok(new Acp(Path.of(rest.first()), model));
            case "list"   -> Result.ok(new CliCommand.List());
            case "gui" -> {
                ValueSet<CliCommand.Gui.Flag> flags = switchesOf(CliCommand.Gui.Flag.class, commandOptions);
                if (flags.contains(CliCommand.Gui.Flag.PERSONAL) && flags.contains(CliCommand.Gui.Flag.TECHNICAL))
                    yield Result.err(ProblemCatalogUtil.usage(
                            "`oillamp gui` takes either --personal or --technical, not both",
                            "oillamp gui [--personal | --technical]"));
                yield Result.ok(new CliCommand.Gui(flags));
            }
            // The one command that takes several lamps, since a pattern like `test*` is the
            // natural way to clean up after experiments.
            case "remove" -> {
                Tuple<Path> lamps = rest.mapTo(Path.class, Path::of);
                // A dry run deletes nothing, with --yes or without it.
                yield Result.ok(commandOptions.contains("--dry-run") ? new Remove.DryRun(lamps)
                              : confirmed ? new Remove.Yes(lamps) : new Remove(lamps));
            }
            case "recordings" -> Result.ok(new Recordings(Path.of(rest.first()), values.get("--open"),
                    switchesOf(Recordings.Flag.class, commandOptions)));
            case "history" -> {
                Optional<String> action = rest.size() > 1 ? Optional.of(rest.get(1)) : Optional.empty();
                Tuple<String> after = rest.size() > 2 ? rest.removeFirst().removeFirst() : Tuple.of(String.class);
                Optional<String> message = values.get("--message");
                if (action.isPresent() && !HISTORY_ACTIONS.contains(action.get()))
                    yield Result.err(ProblemCatalogUtil.usage("'" + action.get() + "' is not something "
                            + "`oillamp history <dir>` does; it does list, save, restore, branches, "
                            + "branch, switch, reset and prune", usageOf("history")));
                if (message.isPresent() && !action.equals(Optional.of("save")))
                    yield Result.err(ProblemCatalogUtil.usage(
                            "--message only goes with `oillamp history <dir> save`", usageOf("history <dir> save")));
                if (all && !(action.isEmpty() || action.equals(Optional.of("list"))))
                    yield Result.err(ProblemCatalogUtil.usage(
                            "--all only goes with `oillamp history <dir> list`", usageOf("history <dir> [list]")));
                if (delete && !action.equals(Optional.of("branch")))
                    yield Result.err(ProblemCatalogUtil.usage(
                            "--delete only goes with `oillamp history <dir> branch`", usageOf("history <dir> branch")));
                if (confirmed && !(action.equals(Optional.of("reset")) || action.equals(Optional.of("prune")) || delete))
                    yield Result.err(ProblemCatalogUtil.usage("--yes only goes with `oillamp history <dir> reset`, `oillamp history <dir> prune` "
                            + "and `oillamp history <dir> branch --delete`", usageOf("history <dir> reset")
                            + "\n" + usageOf("history <dir> branch")));
                Path lamp = Path.of(rest.first());
                boolean yes = confirmed;
                if (action.isEmpty())
                    yield Result.ok(all ? new CliCommand.History.List.All(lamp) : new CliCommand.History.List(lamp));
                String usage = usageOf("history <dir> " + action.get());
                String written = "`oillamp history <dir> " + action.get() + (delete ? " --delete" : "") + "`";
                yield switch (action.get()) {
                    case "list", "save", "branches", "prune" -> {
                        if (!after.isEmpty())
                            yield Result.err(ProblemCatalogUtil.usage(written + " takes nothing more, but was given '"
                                    + after.first() + "'", action.get().equals("list") ? usageOf("history <dir> [list]") : usage));
                        yield Result.ok(switch (action.get()) {
                            case "list" -> all ? new CliCommand.History.List.All(lamp) : new CliCommand.History.List(lamp);
                            case "save" -> new CliCommand.History.Save(lamp, message.orElse(""));
                            case "prune" -> confirmed ? new CliCommand.History.Prune.Yes(lamp) : new CliCommand.History.Prune(lamp);
                            default     -> new CliCommand.History.Branches(lamp);
                        });
                    }
                    case "restore", "reset", "switch" -> {
                        String needed = action.get().equals("switch")
                                ? "the branch to switch to, as `oillamp history <dir> branches` lists them"
                                : "the snapshot to go back to, as `oillamp history <dir>` lists them";
                        if (after.isEmpty())
                            yield Result.err(ProblemCatalogUtil.usage(written + " needs " + needed, usage));
                        if (after.size() > 1)
                            yield Result.err(ProblemCatalogUtil.usage(written + " takes one "
                                    + (action.get().equals("switch") ? "branch" : "snapshot") + ", but was also given '"
                                    + after.get(1) + "'", usage));
                        if (action.get().equals("switch"))
                            yield branchNamed(after.first(), usage)
                                    .<CliCommand>map(branch -> new CliCommand.History.Switch(lamp, branch));
                        yield snapshotNamed(after.first(), "history <dir> " + action.get()).<CliCommand>map(snapshot ->
                                switch (action.get()) {
                                    case "restore" -> new CliCommand.History.Restore(lamp, snapshot);
                                    default        -> yes ? new CliCommand.History.Reset.Yes(lamp, snapshot)
                                                           : new CliCommand.History.Reset(lamp, snapshot);
                                });
                    }
                    case "branch" -> {
                        int most = delete ? 1 : 2;
                        if (after.isEmpty())
                            yield Result.err(ProblemCatalogUtil.usage(written + " needs the name of the branch"
                                    + (delete ? " to delete" : ", and may be given the snapshot it starts at"), usage));
                        if (after.size() > most)
                            yield Result.err(ProblemCatalogUtil.usage(written + " takes "
                                    + (delete ? "one branch" : "a name and a snapshot") + ", but was also given '"
                                    + after.get(most) + "'", usage));
                        Result<LampId.Branch> name = branchNamed(after.first(), usage);
                        if (delete)
                            yield name.<CliCommand>map(branch -> yes ? new CliCommand.History.Branch.Delete.Yes(lamp, branch)
                                                                     : new CliCommand.History.Branch.Delete(lamp, branch));
                        Result<Optional<LampId.Save>> start = after.size() > 1
                                ? snapshotNamed(after.get(1), "history <dir> branch").map(Optional::of) : Result.ok(Optional.empty());
                        yield Result.combine(name, start, (branch, at) -> new CliCommand.History.Branch(lamp, branch, at));
                    }
                    default -> Result.err(ProblemCatalogUtil.usage("'" + action.get() + "' is not something "
                            + "`oillamp history <dir>` does", usageOf("history")));
                };
            }
            // `oillamp agent <dir>` alone: the action was left out. One that oillamp does not know
            // was refused above.
            case "agent" -> Result.err(ProblemCatalogUtil.usage("`oillamp agent <dir>` needs what the agent is "
                    + "to do: " + AGENT_ACTIONS_IN_WORDS, usageOf("agent")));
            case "agent schedule" -> {
                String action = rest.size() > 1 ? rest.get(1) : "list";
                Optional<String> argument = rest.size() > 2 ? Optional.of(rest.get(2)) : Optional.empty();
                Optional<String> cron = values.get("--cron");
                Optional<String> at = values.get("--at");
                Optional<String> expires = values.get("--expires");
                boolean needsArgument = ValueSet.of("add", "remove", "enable", "disable").contains(action);
                if (needsArgument && argument.isEmpty())
                    yield Result.err(ProblemCatalogUtil.usage(action.equals("add")
                            ? "`oillamp agent <dir> schedule add` needs the prompt the agent is woken with, in quotes"
                            : "`oillamp agent <dir> schedule " + action + "` needs the job, such as job-3", usageOf(asWritten)));
                if (!needsArgument && argument.isPresent())
                    yield Result.err(ProblemCatalogUtil.usage("`oillamp agent <dir> schedule " + action
                            + "` takes nothing more, but was given '" + argument.get() + "'", usageOf(asWritten)));
                if (!action.equals("add") && (cron.isPresent() || at.isPresent() || expires.isPresent()))
                    yield Result.err(ProblemCatalogUtil.usage(
                            "--cron, --at and --expires only go with `oillamp agent <dir> schedule add`", usageOf(asWritten)));
                if (!ValueSet.of("list", "add", "remove", "enable", "disable", "pause", "resume").contains(action))
                    yield Result.err(ProblemCatalogUtil.usage(
                            "'" + action + "' is not something `oillamp agent <dir> schedule` does", usageOf(asWritten)));
                Path lamp = Path.of(rest.first());
                if (action.equals("add")) {
                    // Read now, with the schedule's own words for a time it cannot read.
                    String prompt = argument.get();
                    Instant now = clock.instant();
                    yield asUsageError(Schedule.readWhen(cron, at, now, clock.getZone())
                            .flatMap(when -> Schedule.readEnd(expires, now, clock.getZone())
                            .<CliCommand>map(end -> new CliCommand.Agent.Schedule.Add(lamp, prompt, when, end))), asWritten);
                }
                if (ValueSet.of("remove", "enable", "disable").contains(action))
                    // Stripped, as the schedule finds a job by its id.
                    yield idOf(argument.get().strip(), LampId.Job::new, asWritten).<CliCommand>map(job ->
                            switch (action) {
                                case "remove" -> new CliCommand.Agent.Schedule.Remove(lamp, job);
                                case "enable" -> new CliCommand.Agent.Schedule.Enable(lamp, job);
                                default       -> new CliCommand.Agent.Schedule.Disable(lamp, job);
                            });
                yield Result.ok(switch (action) {
                    case "pause"  -> new CliCommand.Agent.Schedule.Pause(lamp);
                    case "resume" -> new CliCommand.Agent.Schedule.Resume(lamp);
                    default       -> new CliCommand.Agent.Schedule.List(lamp);
                });
            }
            case "agent conversations" -> {
                Path lamp = Path.of(rest.first());
                if (rest.size() < 2)
                    yield Result.ok(new CliCommand.Agent.Conversations(lamp, Optional.empty()));
                yield conversationNamed(rest.get(1), asWritten)
                        .<CliCommand>map(conversation -> new CliCommand.Agent.Conversations(lamp, Optional.of(conversation)));
            }
            case "agent prompt" -> {
                Optional<String> in = values.get("--in");
                Optional<String> after = values.get("--after");
                Optional<String> insteadOf = values.get("--instead-of");
                if (promptFromInput) {
                    if (rest.size() > 1 || in.isPresent() || after.isPresent() || insteadOf.isPresent() || steer)
                        yield Result.err(ProblemCatalogUtil.usage(
                                "with --prompt-stdin, the whole prompt comes on standard input, and nothing else is given",
                                usageOf(asWritten)));
                    yield Result.ok(prompted(Path.of(rest.first()), new CliCommand.Agent.Prompt.Source.FromStandardInput(Optional.empty()), wait));
                }
                if (rest.size() < 2)
                    yield Result.err(ProblemCatalogUtil.usage(
                            "`oillamp agent <dir> prompt` needs a message for the agent, in quotes", usageOf(asWritten)));
                if ((after.isPresent() || insteadOf.isPresent()) && in.isEmpty())
                    yield Result.err(ProblemCatalogUtil.usage(
                            "--after and --instead-of name a message of the conversation that --in names", usageOf(asWritten)));
                if (after.isPresent() && insteadOf.isPresent())
                    yield Result.err(ProblemCatalogUtil.usage(
                            "a message goes either after the agent's or instead of a message to the agent, not both", usageOf(asWritten)));
                if (steer && (in.isEmpty() || after.isPresent() || insteadOf.isPresent()))
                    yield Result.err(ProblemCatalogUtil.usage(
                            "--steer joins the run in progress in the conversation --in names; it cannot be combined with --after or --instead-of",
                            usageOf(asWritten)));
                Path lamp = Path.of(rest.first());
                String message = rest.get(1);
                boolean waitForAnswer = wait;
                var how = steer ? dev.cli.LampPrompt.WhileWorking.STEER : dev.cli.LampPrompt.WhileWorking.QUEUE;
                if (in.isEmpty())
                    yield Result.ok(prompted(lamp, new CliCommand.Agent.Prompt.Source.Given(message,
                            new CliCommand.Agent.Prompt.Placement.Fresh(), how), wait));
                yield conversationNamed(in.get(), asWritten).<CliCommand>map(conversation -> {
                    CliCommand.Agent.Prompt.Placement placement =
                            after.isPresent()     ? new CliCommand.Agent.Prompt.Placement.After(conversation, after.get())
                          : insteadOf.isPresent() ? new CliCommand.Agent.Prompt.Placement.InsteadOf(conversation, insteadOf.get())
                          :                         new CliCommand.Agent.Prompt.Placement.In(conversation);
                    return prompted(lamp, new CliCommand.Agent.Prompt.Source.Given(message, placement, how), waitForAnswer);
                });
            }
            case "agent model" -> {
                if (rest.size() < 2)
                    yield Result.err(ProblemCatalogUtil.usage(
                            "`oillamp agent <dir> model` needs the model, as the service names it, such as azure/gpt-6.1-sol",
                            usageOf(asWritten)));
                Optional<String> wrong = ModelOverride.idProblem(rest.get(1));
                if (wrong.isPresent())
                    yield Result.err(ProblemCatalogUtil.usage(
                            "`oillamp agent <dir> model` \"" + rest.get(1) + "\": " + wrong.get(), usageOf(asWritten)));
                yield Result.ok(new CliCommand.Agent.Model(Path.of(rest.first()), rest.get(1), modelKeyEnv, Optional.empty()));
            }
            case "agent instructions" -> {
                if (instructionsEnv.isEmpty())
                    yield Result.err(ProblemCatalogUtil.usage(
                            "`oillamp agent <dir> instructions` needs the variable that holds them, such as --instructions-env MY_INSTRUCTIONS",
                            usageOf(asWritten)));
                yield Result.ok(new CliCommand.Agent.Instructions(Path.of(rest.first()), instructionsEnv.get()));
            }
            case "agent cancel" -> {
                Path lamp = Path.of(rest.first());
                if (rest.size() < 2)
                    yield Result.ok(new CliCommand.Agent.Cancel(lamp, Optional.empty()));
                yield idOf(rest.get(1), LampId.Run::new, asWritten)
                        .<CliCommand>map(run -> new CliCommand.Agent.Cancel(lamp, Optional.of(run)));
            }
            case "agent allow", "agent deny" -> {
                if (rest.size() < 2)
                    yield Result.err(ProblemCatalogUtil.usage(
                            "`oillamp " + asWritten + "` needs the id of the question, such as question-3, as the session gave it",
                            usageOf(asWritten)));
                if (!rest.get(1).matches("question-[1-9][0-9]*"))
                    yield Result.err(ProblemCatalogUtil.usage("`oillamp " + asWritten + "` \"" + rest.get(1)
                            + "\": expected the id of a question, such as question-3, as the session gave it", usageOf(asWritten)));
                LampId.Question question = new LampId.Question(rest.get(1));
                Path lamp = Path.of(rest.first());
                yield Result.ok(command.equals("agent allow")
                        ? new CliCommand.Agent.Allow(lamp, question) : new CliCommand.Agent.Deny(lamp, question));
            }
            case "agent tool-result" -> {
                if (rest.size() < 2)
                    yield Result.err(ProblemCatalogUtil.usage(
                            "`oillamp agent <dir> tool-result` needs the id of the tool call it answers", usageOf(asWritten)));
                Result<LampId.ToolCall> call = idOf(rest.get(1), LampId.ToolCall::new, asWritten);
                Result<Optional<LampId.Run>> run = values.get("--run").isEmpty() ? Result.ok(Optional.empty())
                        : idOf(values.get("--run").get(), LampId.Run::new, asWritten).map(Optional::of);
                Path lamp = Path.of(rest.first());
                ValueSet<CliCommand.Agent.ToolResult.Flag> flags = switchesOf(CliCommand.Agent.ToolResult.Flag.class, commandOptions);
                yield Result.combine(call, run,
                        (answered, of) -> new CliCommand.Agent.ToolResult(lamp, answered, flags, of, Optional.empty()));
            }
            default -> Result.err(ProblemCatalogUtil.usage("'" + command + "' is not an oillamp command", usage()));
        };
        return read.map(understood -> new Parsed(understood, shown));
    }

    /// The switches of `type` among the options `typed`: each constant is its option as it is
    /// typed, such as `NO_VIEWER` for `--no-viewer`.
    private static <F extends Enum<F>> ValueSet<F> switchesOf(Class<F> type, Tuple<String> typed) {
        ValueSet<F> switches = ValueSet.of(type);
        for (F flag : type.getEnumConstants())
            if (typed.contains("--" + flag.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-')))
                switches = switches.add(flag);
        return switches;
    }

    /// The options each command takes, besides `--verbose`, `--debug` and `--no-color`, which
    /// every command takes. `doctor` and `config` change nothing anyway, so they accept the two
    /// options that promise that.
    private static final Association<String, ValueSet<String>> OPTIONS_OF =
            Association.between(String.class, ValueSet.classTyped(String.class))
                .put("at",         ValueSet.of("--init", "--dry-run", "--no-install", "--no-viewer", "--no-shell", "--no-windows",
                                               "--embedded", "--model-service", "--model-key-env",
                                               "--model", "--instructions-env", "--enable-scheduling",
                                                "--checker-instructions-env", "--mcp-token-env", "--apply-config", "--apply-config-toml",
                                                "--mount-workspace-to", "--spawn-viewer", "--spawn-shell",
                                                "--spawn-opencode-web", "--no-opencode-web"))
                .put("view",       ValueSet.of("--view-only", "--embedded"))
                .put("update",     ValueSet.of("--system", "--dry-run", "--no-install"))
                .put("remove",     ValueSet.of("--yes", "--dry-run", "--embedded"))
                .put("recordings", ValueSet.of("--open", "--prune", "--dry-run"))
                .put("doctor",     ValueSet.of("--dry-run", "--no-install"))
                .put("config",     ValueSet.of("--dry-run", "--no-install", "--embedded", "--patch"))
                .put("history",    ValueSet.of("--message", "--all", "--delete", "--yes", "--embedded"))
                // `agent <dir>` with no action: every option of an action, so that what is missing
                // is the action, not the option.
                .put("agent",      ValueSet.of("--cron", "--at", "--expires", "--in", "--after", "--instead-of",
                                               "--no-wait", "--prompt-stdin", "--steer", "--instructions-env", "--failed",
                                               "--run", "--model-key-env", "--embedded"))
                .put("agent schedule", ValueSet.of("--cron", "--at", "--expires", "--embedded"))
                .put("agent prompt",   ValueSet.of("--in", "--after", "--instead-of", "--no-wait", "--prompt-stdin", "--steer", "--embedded"))
                .put("agent cancel",   ValueSet.of("--embedded"))
                .put("agent model",    ValueSet.of("--model-key-env", "--embedded"))
                .put("agent instructions", ValueSet.of("--instructions-env", "--embedded"))
                .put("agent allow",    ValueSet.of("--embedded"))
                .put("agent deny",     ValueSet.of("--embedded"))
                .put("agent tool-result", ValueSet.of("--failed", "--run", "--embedded"))
                .put("agent conversations", ValueSet.of("--embedded"))
                .put("shell",      ValueSet.of("--window", "--embedded"))
                .put("stop",       ValueSet.of("--embedded"))
                .put("status",     ValueSet.of("--embedded"))
                .put("follow",     ValueSet.of("--embedded", "--window"))
                .put("acp",        ValueSet.of("--model"))
                .put("list",       ValueSet.of("--embedded"))
                .put("gui",        ValueSet.of("--personal", "--technical"))
                .put("completion", ValueSet.of(String.class))
                .put("version",    ValueSet.of(String.class))
                .put("help",       ValueSet.of(String.class))
                .put("about",      ValueSet.of(String.class))
                .put("guide",      ValueSet.of(String.class));

    /// The options that take a value.
    private static final ValueSet<String> VALUE_OPTIONS = ValueSet.of(
            "--open", "--model-service", "--model-key-env", "--model", "--instructions-env", "--message", "--cron", "--at", "--expires",
            "--checker-instructions-env", "--in", "--after", "--instead-of", "--mcp-token-env",
            "--apply-config", "--apply-config-toml", "--mount-workspace-to", "--run");

    /// What `oillamp history <dir>` does besides listing the snapshots.
    private static final ValueSet<String> HISTORY_ACTIONS = ValueSet.of("list", "save", "restore",
                                                   "branches", "branch", "switch", "reset", "prune");

    /// What `oillamp agent <dir>` does: each action talks to the lamp's agent, or to the schedule
    /// that wakes it.
    private static final ValueSet<String> AGENT_ACTIONS = ValueSet.of("prompt", "cancel", "conversations", "model",
                                                 "instructions", "allow", "deny", "tool-result", "schedule");

    /// [#AGENT_ACTIONS] as a usage error lists them.
    private static final String AGENT_ACTIONS_IN_WORDS = "prompt, cancel, conversations, model, instructions, allow, deny, "
                                  + "tool-result and schedule";

    /// The commands that take a lamp directory and cannot do without it.
    private static final ValueSet<String> NEEDS_A_LAMP = ValueSet.of(
            "at", "view", "shell", "stop", "status", "follow", "acp", "recordings", "config", "remove",
            "history", "agent", "update");

    /// The commands that work on one lamp. `remove` takes several.
    private static final ValueSet<String> ONE_LAMP_ONLY = ValueSet.of(
            "at", "view", "shell", "stop", "status", "follow", "acp", "recordings", "doctor", "update");

    /// How many arguments may follow the other commands.
    private static final Association<String, Integer> MOST_ARGUMENTS =
            Association.between(String.class, Integer.class)
                .put("config", 3).put("completion", 1)
                // The lamp, and what follows the action: `agent <dir> schedule remove job-1` gives
                // `schedule` the lamp, `remove` and the job.
                .put("agent schedule", 3).put("agent prompt", 2).put("agent conversations", 2)
                .put("agent cancel", 2).put("agent model", 2).put("agent instructions", 1)
                .put("agent allow", 2).put("agent deny", 2).put("agent tool-result", 2)
                // The lamp, `branch`, the branch's name and the snapshot it starts at, and one more,
                // so that `branch` itself says what it was given too many of.
                .put("history", 5)
                .put("list", 0).put("gui", 0).put("version", 0).put("help", 0).put("about", 0).put("guide", 0);

    /// `agent <dir> prompt`, or with `--no-wait` when `waitForAnswer` is false.
    private static CliCommand.Agent prompted(Path lamp, CliCommand.Agent.Prompt.Source source, boolean waitForAnswer) {
        return waitForAnswer ? new CliCommand.Agent.Prompt(lamp, source) : new CliCommand.Agent.Prompt.NoWait(lamp, source);
    }

    /// `read`, with each of its problems given as a usage error of `command`, in the same words.
    private static <T> Result<T> asUsageError(Result<T> read, String command) {
        if (!(read instanceof Result.Err<T>(Tuple<dev.cli.LampProblem> problems))) return read;
        return Result.err(problems.mapTo(dev.cli.LampProblem.class,
                problem -> ProblemCatalogUtil.usage(problem.whatHappened(), usageOf(command))));
    }

    /// The snapshot `typed` names, a [LampId.Save.Partial] that the lamp's history resolves, or a
    /// usage error of `command`. Stripped, as the history finds a snapshot by the start of its id.
    private static Result<LampId.Save> snapshotNamed(String typed, String command) {
        return idOf(typed.strip(), LampId.Save.Partial::new, command);
    }

    /// The conversation `typed` names, a [LampId.Conversation.Partial] that the lamp's files
    /// resolve, or a usage error of `command`. Stripped, as the lamp finds a conversation by the
    /// start of its id.
    private static Result<LampId.Conversation> conversationNamed(String typed, String command) {
        return idOf(typed.strip(), LampId.Conversation.Partial::new, command);
    }

    /// The branch `typed` names, or a usage error, with `usage`, that says what a branch's name is.
    private static Result<LampId.Branch> branchNamed(String typed, String usage) {
        try {
            return Result.ok(new LampId.Branch(typed));
        } catch (IllegalArgumentException notAName) {
            return Result.err(ProblemCatalogUtil.usage(String.valueOf(notAName.getMessage()), usage));
        }
    }

    /// `id` made into a [LampId] by `make`, or a usage error of `command` with what the id's own
    /// check says is wrong with it.
    private static <I extends LampId> Result<I> idOf(String id, java.util.function.Function<String, I> make, String command) {
        try {
            return Result.ok(make.apply(id));
        } catch (IllegalArgumentException notAnId) {
            return Result.err(ProblemCatalogUtil.usage("`oillamp " + command + "` " + notAnId.getMessage(), usageOf(command)));
        }
    }

    /// The lines of [#usage] that describe `command`, such as `oillamp stop <dir>`, or the four
    /// of `oillamp history`. Only the lines indented by two spaces name a command; the lines
    /// below them describe it.
    static String usageOf(String command) {
        java.util.List<String> lines = usage().lines()
                .filter(line -> line.startsWith("  ") && !line.startsWith("   ")).map(String::strip)
                .filter(line -> line.equals(command) || line.startsWith(command + " "))
                .map(line -> "oillamp " + line).toList();
        return lines.isEmpty() ? usage() : String.join("\n", lines);
    }

    static String usage() {
        return """
            oillamp [--verbose] [--debug] [--no-color] <command>

            After `--`, every argument is taken as written, so a prompt may start with a dash.

            New here? `oillamp guide` walks through a first session; `oillamp about` says what
            oillamp is for and what it is built from.

              at <dir> [--init] [--dry-run] [--no-install] [--no-windows]
                       [--spawn-shell | --no-shell] [--spawn-viewer | --no-viewer]
                       [--spawn-opencode-web | --no-opencode-web]
                       [--embedded] [--model-service <url>] [--model-key-env <name>]
                       [--model <id>] [--instructions-env <name>] [--enable-scheduling]
                       [--checker-instructions-env <name>] [--mcp-token-env <server>=<name>[,...]]
                       [--apply-config <file> | --apply-config-toml <text>]
                       [--mount-workspace-to <host-dir>]
                    Set up (if needed) and run a session. Opens a shell window and a viewer
                    onto the sandbox's desktop, and stays in the foreground until the session
                    ends: Ctrl-C here, closing this terminal, or `oillamp stop <dir>`.
                    What opens is set under [open_on_start] in oillamp.toml; the --spawn-...
                    and --no-... options below decide otherwise for this session.
                      --init          accept a directory that is not empty as a new lamp
                      --dry-run       show every step and change nothing; with --verbose, also
                                      the full podman command
                      --no-install    report missing host packages instead of installing them
                      --spawn-shell, --no-shell
                                      open the shell window, or do not; attach later with `shell`
                      --spawn-viewer, --no-viewer
                                      open the viewer, or do not; open one later with `view`
                      --no-windows    open no windows at all, so no display is needed (under
                                      tmux, or over ssh); get in with `shell` and `view`
                      --spawn-opencode-web
                                      start OpenCode 2 at the published `opencode` port, print
                                      a one-time sign-in link, and open it in the default browser.
                                      With --no-windows, print the link without opening it.
                                      Cannot be combined with --embedded.
                      --no-opencode-web
                                      do not start OpenCode's web interface
                      --embedded      for applications that start oillamp themselves: no
                                      windows, events as JSON lines, ends when stdin closes
                      --model-service <url>, --model-key-env <name>
                                      use this model service, and the key in this variable,
                                      instead of the lamp's [model] settings, for this session
                      --model <id>    answer every run with this model, as the service names
                                      it, such as azure/gpt-6.1-sol: new conversations, and old
                                      ones that were on another model; it also becomes pi's
                                      default. Without it, a new conversation gets pi's default,
                                      and an old one keeps its own
                      --instructions-env <name>
                                      tell the agent what this variable holds, in addition to
                                      pi's own instructions: written to the agent's
                                      ~/.pi/agent/APPEND_SYSTEM.md. Without it, that file stays
                                      as it is
                      --enable-scheduling
                                      let jobs on the schedule wake the agent in this session,
                                      as `enabled = true` under [schedule] would
                      --checker-instructions-env <name>
                                      for an application that decided this itself: judge the
                                      agent's requests to the host against what this variable
                                      holds, in place of checker_instructions under [host_access].
                                      The feature must be on in the lamp's file; the model that
                                      judges is the file's checker_model, or else the agent's
                      --mcp-token-env <server>=<name>[,<server>=<name>...]
                                      for an application that keeps the person's tokens itself:
                                      send what each variable holds to the MCP server of that
                                      name as its bearer token, in place of the variable its
                                      bearer_token_env names. The token stays on the host and
                                      is never written to a file.
                      --apply-config <file>, --apply-config-toml <text>
                                      merge a TOML file or inline TOML into the lamp's
                                      oillamp.toml, then start with the result. Uses the usual
                                      merge rules: MCP servers merge by name; network rules
                                      are replaced when supplied. A changed file is rewritten
                                      as TOML, so its formatting and comments may be lost.
                                      --dry-run validates and previews without writing.
                      --mount-workspace-to <host-dir>
                                      mount an existing host directory as ~/workspace and remember
                                      it for this lamp. Move any contents out of a local workspace
                                      before switching. Lamp history does not save the host files.
              view <dir> [--view-only]
                    Open another viewer onto a running session's desktop. Needs a display.
                    --view-only lets you watch without typing.
              update <dir> [--system] [--dry-run] [--no-install]
                    Install opencode and pi again, and download opencode's model list again,
                    into a new image for this lamp. The lamp must be stopped. The home is not
                    touched, and the lamp switches to the new image only if the build succeeds.
                    Versions come from agent_tools.versions (latest by default).
                      --system  build the whole image again, from the newest Debian, with
                                every package's updates. Takes as long as a first build.
              shell <dir> [--window]
                    Open an extra shell in this terminal. Needs no display. Closing it does
                    not end the session.
                    --window opens it in a new terminal window instead, which needs one.
              stop <dir>
                    Ask a running session to shut down, or clean up after one that crashed.
              status <dir>
                    What a running session is doing.
              follow <dir> [--embedded] [--window]
                    Report what a running session reports, as it happens, until it ends:
                    first what it is doing now, then everything after. Ctrl-C stops
                    following, not the session.
                    --window follows in a new terminal window instead of this one.
              acp <dir> [--model <id>]
                    For an editor that speaks the Agent Client Protocol (ACP), which starts this
                    command itself: lets it talk to the agent of a running session, over standard
                    input and output. The editor's project must be the lamp's workspace, as `at
                    --mount-workspace-to` sets it, or a folder in it.
                    --model gives the session this model before each prompt from the editor, as
                    `agent <dir> model` does. It stays the session's model for everything else.
              list
                    Every oillamp sandbox running on this host.
              gui [--personal | --technical]
                    Open Oillamp - GUI, the desktop app for creating and configuring sandboxes
                    with an out-of-the-box agent setup. It stays in the foreground until its
                    window is closed. Without a tone flag it starts in the technical tone;
                    --personal starts in the playful personal tone, and --technical names the
                    default explicitly. A tone the user chose in the app wins over the default.
              remove <dir>... --yes
                    Delete one or more lamps: the agent's home, the state, the config. Without
                    --yes it only says what would go. Every lamp is checked first; if any cannot
                    be removed, none is. Needed because parts of a lamp belong to the sandbox's
                    own users and `rm -rf` cannot remove them.
              history <dir> [list] [--all]
                    List the snapshots on the branch the lamp is on, newest first. --all lists
                    those of every branch, each marked with the branches it is on.
              history <dir> save [--message <text>]
                    Take a snapshot of the lamp: the agent's home, oillamp.toml and the
                    schedule. Works while a session runs. oillamp also saves by itself around
                    each run, and as each session starts and ends if `[autosave]` in
                    oillamp.toml switches that on.
              history <dir> restore <snapshot>
                    Bring the lamp back to a snapshot, named by the start of its id: the
                    home, oillamp.toml and the jobs. The snapshot must be on the branch the lamp
                    is on. The session must be stopped. The lamp is saved first, so this can be
                    undone.
              history <dir> branches
                    List the branches: alternative states of the lamp, each a line of snapshots
                    with its own home, oillamp.toml and jobs. The lamp is on one at a time, and
                    every save goes to it. The first is main.
              history <dir> branch <name> [<snapshot>]
                    Start a branch at a snapshot of any branch, or at the newest snapshot of the
                    branch the lamp is on. The lamp stays where it is; switch to the branch to
                    use it. Works while a session runs. A name is lowercase letters, digits,
                    -, _ and ., begins with a letter or a digit, and is at most 64 long.
              history <dir> branch --delete <name> [--yes]
                    Delete a branch other than the one the lamp is on. Without --yes it only
                    says how many snapshots are on that branch alone.
              history <dir> switch <name>
                    Bring the lamp to that branch's newest snapshot, and save to that branch
                    from now on. What changed since the last snapshot is saved first, on the
                    branch the lamp leaves. The session must be stopped.
              history <dir> reset <snapshot> [--yes]
                    Bring the lamp and its branch back to a snapshot on that branch, as
                    `git reset --hard` does: the snapshots after it leave the branch, and
                    changes not yet saved are thrown away. Nothing is saved first. Without
                    --yes it only says what would be lost. The session must be stopped.
              history <dir> prune [--yes]
                    Say which snapshots would be deleted to keep the history within
                    [history].max_growth_gb, or delete them with --yes. Every save also does
                    this by itself. The setting is how far the history may grow beyond its
                    first snapshot, on all branches together. The snapshots saved longest ago
                    go first; every branch's newest snapshot is kept.
              agent <dir> prompt [--in <conversation> [--steer] [--after <message> | --instead-of <message>]] [--no-wait] "<message>"
                    Wake the agent in a running session with a message, and print its answer.
                    If it is busy, the message waits its turn, unless --steer joins the run.
                      --in            continue that conversation where it stands, instead of
                                      starting a new one; `agent <dir> conversations` lists them
                      --steer         join the run in progress in that conversation, instead of
                                      waiting for it to end
                      --after         continue after that message of the agent's, such as an
                                      earlier answer
                      --instead-of    send this instead of that message to the agent, leaving
                                      the old one and its answers as a branch of their own
                      --no-wait       say which run answers it, and return at once
                      --prompt-stdin  read the whole prompt from standard input, as a program
                                      built on oillamp writes it (LampPrompt.toJson)
              agent <dir> cancel [<run>]
                    Stop the run the agent is working on, or a run that is still waiting.
              agent <dir> conversations [<conversation>]
                    List the agent's conversations, or show one, with the ids of its entries.
              agent <dir> model <id> [--model-key-env <name>]
                    Have a running session's agent answer with this model from its next run
                    on, as `at --model` would have: in new conversations and in old ones, and
                    as pi's default. A run in progress finishes on the model it started with.
                      --model-key-env  send the key this variable holds to the model service
                                       from now on, in place of the one the session
                                       started with; the service stays the same
              agent <dir> instructions --instructions-env <name>
                    Have a running session's agent follow the instructions this variable
                    holds from its next run on, in place of the ones it had, as `at
                    --instructions-env` would have: in new conversations and in old ones.
              agent <dir> allow <question>
                    Answer yes to a question a running session asks: a host request, or a
                    port to publish. <question> is the id the session gave it, such as
                    question-3.
              agent <dir> deny <question>
                    Answer no to such a question, by its id.
              agent <dir> tool-result <call> [--failed] [--run <run>]
                    Answer the call of a tool a client provides, which the agent waits for,
                    with the text on standard input. --failed gives it as the tool's error;
                    --run answers only a call of that run.
              agent <dir> schedule [add | remove <job> | enable <job> | disable <job> | pause | resume]
                    List the jobs that wake the agent while a session runs, or change them.
                    Jobs run only in a session started with --enable-scheduling, or with
                    `enabled = true` under [schedule] in oillamp.toml.
                      add (--cron "<expression>" | --at <time>) [--expires <time>] "<prompt>"
                                      --cron "0 9 * * 1-5" repeats, as cron would; --at runs once,
                                      at "2026-10-01 09:00" on this machine's clock or "in 2h"
              recordings <dir> [--open <session>] [--prune]
                    List this lamp's screen recordings. --open plays one, --prune
                    applies the configured retention now instead of at the next start.
              completion bash
                    Print a bash completion script. Use it with:
                        eval "$(oillamp completion bash)"
              doctor [<dir>]
                    Check the host, and the lamp if one is given. Changes nothing.
              config <dir> (check | show-effective | path)
                    Validate the configuration, print it, or print its path.
              config <dir> (apply <file> | apply-toml <text>)
                    Merge TOML into a sleeping lamp's oillamp.toml, as at --apply-config and
                    --apply-config-toml do, without starting it; `apply -` reads the TOML from
                    standard input. Refused while a session runs; the next start reads it.
              config <dir> apply - --patch
                    The same for a patch: each list in the TOML, such as the MCP servers, replaces
                    the file's list as a whole, so a server it leaves out is removed.
              guide
                    A first session, step by step.
              about
                    Why oillamp exists, and what it is built from.
              version
              help
            """;
    }
}
