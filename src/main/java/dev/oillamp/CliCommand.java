package dev.oillamp;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import dev.lamp.LampBranch;
import dev.lamp.LampEvent;
import dev.lamp.LampId;
import dev.lamp.LampJob;
import dev.lamp.LampRunHandle;
import dev.lamp.LampSandbox;
import dev.lamp.LampSave;
import dev.lamp.LampSaveOnBranches;

import sprouts.Association;
import sprouts.Tuple;
import sprouts.ValueSet;

/// Declares everything oillamp can be asked on the command line:
/// a full specification of its CLI API in the form of a record based sum type.
/// Each [CliCommand] is a record holding what it was asked: its arguments, its options with a
/// value, and its on/off switches as a set of its own `Flag`s. How the terminal shows things,
/// such as `--verbose`, is no command's business: [#parse] hands it back beside the command, in
/// [Parsed]. See [#parse], which reads a command line ([String] array) into one of
/// the [CliCommand] record or if it fails to do so return a [Result] which says
/// what is wrong with it; and the usage text.
sealed interface CliCommand {

    /// A command that the Lamp API sends as well, such as `history <dir> branches`: `R` is what
    /// the API's method for it returns. The others, such as `view` or `at`, are only typed.
    sealed interface Answered<R> extends CliCommand {}

    /// What a command answers that has nothing to return, once it is done.
    record Done() {}

    /// Only options, or nothing at all: oillamp shows how to use it, and fails.
    record NoCommand() implements CliCommand {}
    record Version() implements CliCommand {}
    record Help() implements CliCommand {}
    record About() implements CliCommand {}
    record Guide() implements CliCommand {}
    /// `completion bash`; bash is the only shell there is a script for.
    record Completion() implements CliCommand {}
    /// `image`: planned once and then dropped, since the image is rebuilt automatically whenever
    /// its inputs change. Still read, so that oillamp can say so and point to `update`, rather
    /// than answer that it knows no such command.
    record Image() implements CliCommand {}
    record Doctor(Optional<Path> lamp, ValueSet<Doctor.Flag> flags) implements CliCommand {
        enum Flag {
            /// `--dry-run`: a lamp file in an older oillamp's keys is not rewritten. The host is
            /// only ever checked.
            DRY_RUN,
            /// `--no-install`: taken, and changes nothing, since `doctor` never installs.
            NO_INSTALL
        }
    }
    /// `oillamp config <dir> <action>`; `check` when no action is given.
    sealed interface Config extends CliCommand {
        Path lamp();
        ValueSet<Config.Flag> flags();
        enum Flag {
            /// `--dry-run`: neither `apply` nor the rewriting of an older oillamp's keys writes
            /// the lamp's file.
            DRY_RUN,
            /// `--no-install`: taken, and changes nothing, since `config` never installs.
            NO_INSTALL
        }
        /// `check`: validate the lamp's settings.
        record Check(Path lamp, ValueSet<Config.Flag> flags) implements Config {}
        /// `show-effective`: print the settings the lamp has, every file and default merged.
        record ShowEffective(Path lamp, ValueSet<Config.Flag> flags) implements Config {}
        /// `path`: print where the lamp's `oillamp.toml` is.
        record ShowPath(Path lamp, ValueSet<Config.Flag> flags) implements Config {}
        /// `apply <file>` or `apply-toml <text>`: TOML merged into a sleeping lamp's
        /// `oillamp.toml`, as `oillamp at --apply-config` and `--apply-config-toml` merge it,
        /// without starting the lamp.
        record Apply(Path lamp, ConfigText toml, ValueSet<Config.Flag> flags) implements Config {}
    }

    /// Where the TOML that `oillamp config <dir> apply` merges comes from.
    sealed interface ConfigText {
        /// A file, as `apply <file>` names it.
        record File(Path path) implements ConfigText {}
        /// Standard input, as `apply -` asks for it: how an application passes the TOML, so that
        /// what it holds, such as the checker's instructions, never shows among the machine's processes.
        record StandardInput() implements ConfigText {}
        /// The text itself, as `apply-toml <text>` gives it.
        record Inline(String text) implements ConfigText {}
    }
    /// `oillamp at <dir>`: set up the lamp if it needs it, and run a session.
    ///
    /// @param model           `--model-service`, `--model-key-env` and `--model`: where model
    ///                        requests go, which variable holds the key, in place of the lamp's
    ///                        `[model]` settings, and which model the agent answers with;
    ///                        [ModelOverride#NONE] without them
    /// @param instructionsEnv `--instructions-env`: the environment variable that holds what the
    ///                        agent is told in addition to pi's own instructions, for this session
    /// @param hostAccess      `--checker-instructions-env`
    record At(Path lamp, Optional<ConfigInput> configInput, Optional<Path> workspaceSource, ModelOverride model,
              Optional<String> instructionsEnv, Optional<At.HostAccessGrant> hostAccess, ValueSet<At.Flag> flags)
            implements CliCommand {
        enum Flag {
            /// `--init`: accept a non-empty directory as a new lamp.
            INIT,
            /// `--dry-run`: print the complete plan and change nothing.
            DRY_RUN,
            /// `--no-install`: report missing host packages instead of installing them.
            NO_INSTALL,
            /// `--no-viewer`: open no viewer.
            NO_VIEWER,
            /// `--no-shell`: open no shell window.
            NO_SHELL,
            /// `--no-windows`: neither the shell window nor the viewer opens, so no display is
            /// needed; the user attaches with `oillamp shell` and `oillamp view`, or forwards the
            /// desktop's socket over ssh.
            NO_WINDOWS,
            /// `--enable-scheduling`: `schedule.enabled` is true for this session, whatever
            /// oillamp.toml says.
            ENABLE_SCHEDULING,
            /// `--spawn-opencode-web`: start OpenCode's web interface and print a sign-in link.
            SPAWN_OPENCODE_WEB
        }

        /// What an application asked for through the `Lamp` API, in front of the lamp's file: the
        /// name of the variable that holds the checker instructions. The text itself reaches the
        /// engine in its environment, never on its command line, because it is long and it is
        /// nobody else's business.
        record HostAccessGrant(String checkerInstructionsEnv) {}
    }

    sealed interface ConfigInput {
        record File(Path path) implements ConfigInput {}
        record Inline(String text) implements ConfigInput {}
    }
    /// `oillamp update <dir>`: build the lamp's image again.
    record Update(Path lamp, ValueSet<Update.Flag> flags) implements CliCommand {
        enum Flag {
            /// `--system`: build the whole image again, from a freshly pulled base image, not
            /// only the agent tools.
            SYSTEM,
            /// `--dry-run`: show the build and change nothing.
            DRY_RUN,
            /// `--no-install`: report missing host packages instead of installing them.
            NO_INSTALL
        }
    }
    record View(Path lamp, boolean viewOnly) implements CliCommand {}
    /// `oillamp shell <dir>`.
    ///
    /// @param window in a new terminal window, which the session opens, instead of this terminal
    record Shell(Path lamp, boolean window) implements CliCommand {}
    record Stop(Path lamp) implements Answered<Done> {}
    record Status(Path lamp) implements Answered<LampEvent.AgentStatus> {}
    /// `oillamp follow <dir>`.
    ///
    /// @param window in a new terminal window, which the session opens, instead of this terminal
    record Follow(Path lamp, boolean window) implements CliCommand {}
    record List() implements Answered<Tuple<LampSandbox>> {}
    /// `remove <dir>...`: only says what would be deleted.
    record Remove(Tuple<Path> lamps) implements CliCommand {
        /// `remove <dir>... --yes`: the answer to the one question `remove` asks before it deletes
        /// the agent's home, not a general "assume yes".
        record Yes(Tuple<Path> lamps) implements Answered<Done> {}
        /// `remove <dir>... --dry-run`, with or without `--yes`: say what would be deleted, and
        /// show each step of deleting it, but delete nothing.
        record DryRun(Tuple<Path> lamps) implements CliCommand {}
    }
    /// `oillamp recordings <dir>`; `open` is `--open <session>`.
    record Recordings(Path lamp, Optional<String> open, ValueSet<Recordings.Flag> flags) implements CliCommand {
        enum Flag {
            /// `--prune`: apply the configured retention now.
            PRUNE,
            /// `--dry-run`: say what pruning would delete, and delete nothing.
            DRY_RUN
        }
    }
    /// `oillamp history <dir> <action>`; `list` when no action is given.
    sealed interface History<R> extends Answered<R> {
        Path lamp();
        /// The snapshots of the branch the lamp is on.
        record List(Path lamp) implements History<Tuple<LampSave>> {
            /// `list --all`: the snapshots of every branch, not only the current one's.
            record All(Path lamp) implements History<Tuple<LampSaveOnBranches>> {}
        }
        record Save(Path lamp, String message) implements History<Optional<LampSave>> {}
        record Restore(Path lamp, LampId.Save snapshot) implements History<LampSave> {}
        record Branches(Path lamp) implements History<Tuple<LampBranch>> {}
        /// `snapshot` is where the branch starts; without one, at the current branch's newest.
        record Branch(Path lamp, LampId.Branch name, Optional<LampId.Save> snapshot) implements History<LampBranch> {
            /// `branch --delete <name>`: only says what would be deleted.
            record Delete(Path lamp, LampId.Branch name) implements History<LampEvent.BranchDeletePlanned> {
                /// `branch --delete <name> --yes`.
                record Yes(Path lamp, LampId.Branch name) implements History<LampEvent.BranchDeleted> {}
            }
        }
        record Switch(Path lamp, LampId.Branch branch) implements History<LampBranch> {}
        /// `reset <snapshot>`: only says what would be lost.
        record Reset(Path lamp, LampId.Save snapshot) implements History<LampEvent.ResetPlanned> {
            /// `reset <snapshot> --yes`.
            record Yes(Path lamp, LampId.Save snapshot) implements History<LampEvent.ResetDone> {}
        }
        /// `prune`: only says which snapshots would be deleted.
        record Prune(Path lamp) implements History<Optional<LampEvent.HistoryPrunePlanned>> {
            /// `prune --yes`.
            record Yes(Path lamp) implements History<Optional<LampEvent.HistoryPruned>> {}
        }
    }
    /// `oillamp agent <dir> <action>`: what is asked of the lamp's agent, or of the schedule that
    /// wakes it.
    sealed interface Agent extends CliCommand {
        Path lamp();
        /// `prompt`: wake the agent with a message, and wait for its answer.
        record Prompt(Path lamp, Source source) implements Agent, Answered<LampEvent.RunFinished> {
            /// `prompt --no-wait`: say which run answers it, and return at once.
            record NoWait(Path lamp, Source source) implements Agent, Answered<LampRunHandle> {}
            /// Where the prompt comes from.
            sealed interface Source {
                /// The message, as the command line gives it, and where `--in`, `--after` and
                /// `--instead-of` put it. A conversation stays as it was typed, a
                /// [LampId.Conversation.Partial], which only the lamp's files resolve.
                record Given(String message, Placement placement) implements Source {}
                /// `--prompt-stdin`: the whole prompt, as [dev.lamp.LampPrompt#toJson] writes
                /// it, comes on standard input. What a program built on oillamp sends.
                record FromStandardInput() implements Source {}
            }
            /// Where a message given on the command line goes.
            sealed interface Placement {
                /// Without `--in`: in a new conversation.
                record Fresh() implements Placement {}
                /// `--in <conversation>`: at the end of that conversation, named by its id or the
                /// start of it.
                record In(LampId.Conversation conversation) implements Placement {}
                /// `--in <conversation> --after <message>`: after that message of the agent's.
                record After(LampId.Conversation conversation, String message) implements Placement {}
                /// `--in <conversation> --instead-of <message>`: instead of that message to the agent.
                record InsteadOf(LampId.Conversation conversation, String message) implements Placement {}
            }
        }
        /// `cancel [<run>]`: the run named, or the one in progress.
        record Cancel(Path lamp, Optional<LampId.Run> run) implements Agent, Answered<Done> {}
        /// `conversations [<conversation>]`: all of them, or the one named by its id or the start of it.
        record Conversations(Path lamp, Optional<LampId.Conversation> conversation) implements Agent {}
        /// `model <id>`: the model the running session's agent answers with from its next run
        /// on, as the service names it.
        record Model(Path lamp, String model) implements Agent, Answered<Done> {}
        /// `instructions --instructions-env <name>`: `variable` holds the new instructions.
        record Instructions(Path lamp, String variable) implements Agent, Answered<Done> {}
        /// `allow <question>`: yes to a question a running session asks, named by the id the
        /// event gave it.
        record Allow(Path lamp, LampId.Question question) implements Agent, Answered<Done> {}
        /// `deny <question>`: no to such a question.
        record Deny(Path lamp, LampId.Question question) implements Agent, Answered<Done> {}
        /// `tool-result <call>`: the answer to a client tool's call that the run in progress
        /// waits for; the answer itself comes on standard input. `failed` is `--failed`; `run`,
        /// from `--run`, limits it to the call of that run.
        record ToolResult(Path lamp, LampId.ToolCall call, boolean failed, Optional<LampId.Run> run)
                implements Agent, Answered<Done> {}
        /// `schedule [<action>]`: the jobs that wake the agent; `list` when no action is given.
        sealed interface Schedule<R> extends Agent, Answered<R> {
            /// When a job runs: `--cron` or `--at`, exactly one of them.
            sealed interface When {
                /// `--cron <expression>`: repeatedly, as cron would. The expression is read as the
                /// job is added, where cron's own mistakes are reported.
                record Repeat(String cron) implements When {}
                /// `--at <time>`: once.
                record Once(Instant at) implements When {}
            }
            record List(Path lamp) implements Agent.Schedule<LampEvent.Schedule> {}
            /// `add (--cron <expression> | --at <time>) [--expires <time>] <prompt>`.
            record Add(Path lamp, String prompt, When when, Optional<Instant> expires)
                    implements Agent.Schedule<LampJob> {}
            record Remove(Path lamp, LampId.Job job) implements Agent.Schedule<Done> {}
            record Enable(Path lamp, LampId.Job job) implements Agent.Schedule<Done> {}
            record Disable(Path lamp, LampId.Job job) implements Agent.Schedule<Done> {}
            record Pause(Path lamp) implements Agent.Schedule<Done> {}
            record Resume(Path lamp) implements Agent.Schedule<Done> {}
        }
    }


    /// Reads the command line into a [CliCommand], and how the terminal is to show what it does,
    /// or says what is wrong with it. A time such as `in 2h` is read on `clock`.
    static Result<Parsed> parse(Tuple<String> arguments, Clock clock) {
        ValueSet<Presentation> presentation = ValueSet.of(Presentation.class);
        // The options only one command reads. The on/off switches of a command's `Flag` are read
        // from commandOptions.
        boolean viewOnly = false;
        boolean window = false;
        boolean confirmed = false;
        boolean wait = true;
        boolean all = false;
        boolean delete = false;
        boolean promptFromInput = false;
        boolean failed = false;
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
                     "--spawn-opencode-web", "--enable-scheduling", "--system", "--prune" -> { }
                case "--view-only"     -> viewOnly = true;
                case "--window"        -> window = true;
                case "--yes"           -> confirmed = true;
                case "--no-wait"       -> wait = false;
                case "--all"           -> all = true;
                case "--delete"        -> delete = true;
                case "--prompt-stdin"  -> promptFromInput = true;
                case "--failed"        -> failed = true;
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
                    "--model needs a value, for example --model azure/gpt-6.1-sol", usageOf("at"));
            case "--instructions-env" -> ProblemCatalogUtil.usage(
                    "--instructions-env needs a value, for example --instructions-env MY_INSTRUCTIONS", usageOf("at"));
            case "--checker-instructions-env" -> ProblemCatalogUtil.usage(
                    "--checker-instructions-env needs a value, for example --checker-instructions-env MY_RULES",
                    usageOf(positional.isEmpty() ? "at" : positional.first()));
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
                        "--model \"" + model.get() + "\": " + wrong.get(), usageOf("at")));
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
                            ? Result.ok(new Config.Apply(lamp, rest.get(2).equals("-")
                                    ? new ConfigText.StandardInput() : new ConfigText.File(Path.of(rest.get(2))), flags))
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
                if (flags.contains(At.Flag.SPAWN_OPENCODE_WEB) && presentation.contains(Presentation.EMBEDDED))
                    yield Result.err(ProblemCatalogUtil.usage(
                            "--spawn-opencode-web needs a terminal start, without --embedded", usageOf("at")
                        ));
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
                    yield Result.ok(new At(Path.of(rest.first()), input, workspace, modelOverride,
                            instructionsEnv, hostAccess, flags));
                } catch (java.nio.file.InvalidPathException invalid) {
                    yield Result.err(ProblemCatalogUtil.usage("invalid path: " + invalid.getReason(), usageOf("at")));
                }
            }
            case "update" -> Result.ok(new Update(Path.of(rest.first()), switchesOf(Update.Flag.class, commandOptions)));
            case "view"   -> Result.ok(new View(Path.of(rest.first()), viewOnly));
            case "shell"  -> Result.ok(new Shell(Path.of(rest.first()), window));
            case "stop"   -> Result.ok(new Stop(Path.of(rest.first())));
            case "status" -> Result.ok(new Status(Path.of(rest.first())));
            case "follow" -> Result.ok(new Follow(Path.of(rest.first()), window));
            case "list"   -> Result.ok(new List());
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
                    yield Result.ok(all ? new History.List.All(lamp) : new History.List(lamp));
                String usage = usageOf("history <dir> " + action.get());
                String written = "`oillamp history <dir> " + action.get() + (delete ? " --delete" : "") + "`";
                yield switch (action.get()) {
                    case "list", "save", "branches", "prune" -> {
                        if (!after.isEmpty())
                            yield Result.err(ProblemCatalogUtil.usage(written + " takes nothing more, but was given '"
                                    + after.first() + "'", action.get().equals("list") ? usageOf("history <dir> [list]") : usage));
                        yield Result.ok(switch (action.get()) {
                            case "list" -> all ? new History.List.All(lamp) : new History.List(lamp);
                            case "save" -> new History.Save(lamp, message.orElse(""));
                            case "prune" -> confirmed ? new History.Prune.Yes(lamp) : new History.Prune(lamp);
                            default     -> new History.Branches(lamp);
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
                                    .<CliCommand>map(branch -> new History.Switch(lamp, branch));
                        yield snapshotNamed(after.first(), "history <dir> " + action.get()).<CliCommand>map(snapshot ->
                                switch (action.get()) {
                                    case "restore" -> new History.Restore(lamp, snapshot);
                                    default        -> yes ? new History.Reset.Yes(lamp, snapshot)
                                                           : new History.Reset(lamp, snapshot);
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
                            yield name.<CliCommand>map(branch -> yes ? new History.Branch.Delete.Yes(lamp, branch)
                                                                     : new History.Branch.Delete(lamp, branch));
                        Result<Optional<LampId.Save>> start = after.size() > 1
                                ? snapshotNamed(after.get(1), "history <dir> branch").map(Optional::of) : Result.ok(Optional.empty());
                        yield Result.combine(name, start, (branch, at) -> new History.Branch(lamp, branch, at));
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
                            .<CliCommand>map(end -> new Agent.Schedule.Add(lamp, prompt, when, end))), asWritten);
                }
                if (ValueSet.of("remove", "enable", "disable").contains(action))
                    // Stripped, as the schedule finds a job by its id.
                    yield idOf(argument.get().strip(), LampId.Job::new, asWritten).<CliCommand>map(job ->
                            switch (action) {
                                case "remove" -> new Agent.Schedule.Remove(lamp, job);
                                case "enable" -> new Agent.Schedule.Enable(lamp, job);
                                default       -> new Agent.Schedule.Disable(lamp, job);
                            });
                yield Result.ok(switch (action) {
                    case "pause"  -> new Agent.Schedule.Pause(lamp);
                    case "resume" -> new Agent.Schedule.Resume(lamp);
                    default       -> new Agent.Schedule.List(lamp);
                });
            }
            case "agent conversations" -> {
                Path lamp = Path.of(rest.first());
                if (rest.size() < 2)
                    yield Result.ok(new Agent.Conversations(lamp, Optional.empty()));
                yield conversationNamed(rest.get(1), asWritten)
                        .<CliCommand>map(conversation -> new Agent.Conversations(lamp, Optional.of(conversation)));
            }
            case "agent prompt" -> {
                Optional<String> in = values.get("--in");
                Optional<String> after = values.get("--after");
                Optional<String> insteadOf = values.get("--instead-of");
                if (promptFromInput) {
                    if (rest.size() > 1 || in.isPresent() || after.isPresent() || insteadOf.isPresent())
                        yield Result.err(ProblemCatalogUtil.usage(
                                "with --prompt-stdin, the whole prompt comes on standard input, and nothing else is given",
                                usageOf(asWritten)));
                    yield Result.ok(prompted(Path.of(rest.first()), new Agent.Prompt.Source.FromStandardInput(), wait));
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
                Path lamp = Path.of(rest.first());
                String message = rest.get(1);
                boolean waitForAnswer = wait;
                if (in.isEmpty())
                    yield Result.ok(prompted(lamp, new Agent.Prompt.Source.Given(message, new Agent.Prompt.Placement.Fresh()), wait));
                yield conversationNamed(in.get(), asWritten).<CliCommand>map(conversation -> {
                    Agent.Prompt.Placement placement =
                            after.isPresent()     ? new Agent.Prompt.Placement.After(conversation, after.get())
                          : insteadOf.isPresent() ? new Agent.Prompt.Placement.InsteadOf(conversation, insteadOf.get())
                          :                         new Agent.Prompt.Placement.In(conversation);
                    return prompted(lamp, new Agent.Prompt.Source.Given(message, placement), waitForAnswer);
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
                yield Result.ok(new Agent.Model(Path.of(rest.first()), rest.get(1)));
            }
            case "agent instructions" -> {
                if (instructionsEnv.isEmpty())
                    yield Result.err(ProblemCatalogUtil.usage(
                            "`oillamp agent <dir> instructions` needs the variable that holds them, such as --instructions-env MY_INSTRUCTIONS",
                            usageOf(asWritten)));
                yield Result.ok(new Agent.Instructions(Path.of(rest.first()), instructionsEnv.get()));
            }
            case "agent cancel" -> {
                Path lamp = Path.of(rest.first());
                if (rest.size() < 2)
                    yield Result.ok(new Agent.Cancel(lamp, Optional.empty()));
                yield idOf(rest.get(1), LampId.Run::new, asWritten)
                        .<CliCommand>map(run -> new Agent.Cancel(lamp, Optional.of(run)));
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
                        ? new Agent.Allow(lamp, question) : new Agent.Deny(lamp, question));
            }
            case "agent tool-result" -> {
                if (rest.size() < 2)
                    yield Result.err(ProblemCatalogUtil.usage(
                            "`oillamp agent <dir> tool-result` needs the id of the tool call it answers", usageOf(asWritten)));
                Result<LampId.ToolCall> call = idOf(rest.get(1), LampId.ToolCall::new, asWritten);
                Result<Optional<LampId.Run>> run = values.get("--run").isEmpty() ? Result.ok(Optional.empty())
                        : idOf(values.get("--run").get(), LampId.Run::new, asWritten).map(Optional::of);
                Path lamp = Path.of(rest.first());
                boolean asFailure = failed;
                yield Result.combine(call, run,
                        (answered, of) -> new Agent.ToolResult(lamp, answered, asFailure, of));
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
    Association<String, ValueSet<String>> OPTIONS_OF =
            Association.between(String.class, ValueSet.classTyped(String.class))
                .put("at",         ValueSet.of("--init", "--dry-run", "--no-install", "--no-viewer", "--no-shell", "--no-windows",
                                               "--embedded", "--model-service", "--model-key-env",
                                               "--model", "--instructions-env", "--enable-scheduling",
                                                "--checker-instructions-env", "--apply-config", "--apply-config-toml",
                                                "--mount-workspace-to", "--spawn-opencode-web"))
                .put("view",       ValueSet.of("--view-only", "--embedded"))
                .put("update",     ValueSet.of("--system", "--dry-run", "--no-install"))
                .put("remove",     ValueSet.of("--yes", "--dry-run", "--embedded"))
                .put("recordings", ValueSet.of("--open", "--prune", "--dry-run"))
                .put("doctor",     ValueSet.of("--dry-run", "--no-install"))
                .put("config",     ValueSet.of("--dry-run", "--no-install", "--embedded"))
                .put("history",    ValueSet.of("--message", "--all", "--delete", "--yes", "--embedded"))
                // `agent <dir>` with no action: every option of an action, so that what is missing
                // is the action, not the option.
                .put("agent",      ValueSet.of("--cron", "--at", "--expires", "--in", "--after", "--instead-of",
                                               "--no-wait", "--prompt-stdin", "--instructions-env", "--failed",
                                               "--run", "--embedded"))
                .put("agent schedule", ValueSet.of("--cron", "--at", "--expires", "--embedded"))
                .put("agent prompt",   ValueSet.of("--in", "--after", "--instead-of", "--no-wait", "--prompt-stdin", "--embedded"))
                .put("agent cancel",   ValueSet.of("--embedded"))
                .put("agent model",    ValueSet.of("--embedded"))
                .put("agent instructions", ValueSet.of("--instructions-env", "--embedded"))
                .put("agent allow",    ValueSet.of("--embedded"))
                .put("agent deny",     ValueSet.of("--embedded"))
                .put("agent tool-result", ValueSet.of("--failed", "--run", "--embedded"))
                .put("agent conversations", ValueSet.of("--embedded"))
                .put("shell",      ValueSet.of("--window", "--embedded"))
                .put("stop",       ValueSet.of("--embedded"))
                .put("status",     ValueSet.of("--embedded"))
                .put("follow",     ValueSet.of("--embedded", "--window"))
                .put("list",       ValueSet.of("--embedded"))
                .put("completion", ValueSet.of(String.class))
                .put("version",    ValueSet.of(String.class))
                .put("help",       ValueSet.of(String.class))
                .put("about",      ValueSet.of(String.class))
                .put("guide",      ValueSet.of(String.class));

    /// The options that take a value.
    ValueSet<String> VALUE_OPTIONS = ValueSet.of(
            "--open", "--model-service", "--model-key-env", "--model", "--instructions-env", "--message", "--cron", "--at", "--expires",
            "--checker-instructions-env", "--in", "--after", "--instead-of",
            "--apply-config", "--apply-config-toml", "--mount-workspace-to", "--run");

    /// What `oillamp history <dir>` does besides listing the snapshots.
    ValueSet<String> HISTORY_ACTIONS = ValueSet.of("list", "save", "restore",
                                                   "branches", "branch", "switch", "reset", "prune");

    /// What `oillamp agent <dir>` does: each action talks to the lamp's agent, or to the schedule
    /// that wakes it.
    ValueSet<String> AGENT_ACTIONS = ValueSet.of("prompt", "cancel", "conversations", "model",
                                                 "instructions", "allow", "deny", "tool-result", "schedule");

    /// [#AGENT_ACTIONS] as a usage error lists them.
    String AGENT_ACTIONS_IN_WORDS = "prompt, cancel, conversations, model, instructions, allow, deny, "
                                  + "tool-result and schedule";

    /// The commands that take a lamp directory and cannot do without it.
    ValueSet<String> NEEDS_A_LAMP = ValueSet.of(
            "at", "view", "shell", "stop", "status", "follow", "recordings", "config", "remove",
            "history", "agent", "update");

    /// The commands that work on one lamp. `remove` takes several.
    ValueSet<String> ONE_LAMP_ONLY = ValueSet.of(
            "at", "view", "shell", "stop", "status", "follow", "recordings", "doctor", "update");

    /// How many arguments may follow the other commands.
    Association<String, Integer> MOST_ARGUMENTS =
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
                .put("list", 0).put("version", 0).put("help", 0).put("about", 0).put("guide", 0);

    /// `agent <dir> prompt`, or with `--no-wait` when `waitForAnswer` is false.
    private static Agent prompted(Path lamp, Agent.Prompt.Source source, boolean waitForAnswer) {
        return waitForAnswer ? new Agent.Prompt(lamp, source) : new Agent.Prompt.NoWait(lamp, source);
    }

    /// `read`, with each of its problems given as a usage error of `command`, in the same words.
    private static <T> Result<T> asUsageError(Result<T> read, String command) {
        if (!(read instanceof Result.Err<T>(Tuple<dev.lamp.LampProblem> problems))) return read;
        return Result.err(problems.mapTo(dev.lamp.LampProblem.class,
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

              at <dir> [--init] [--dry-run] [--no-install] [--no-viewer] [--no-shell] [--no-windows]
                       [--embedded] [--model-service <url>] [--model-key-env <name>]
                       [--model <id>] [--instructions-env <name>] [--enable-scheduling]
                       [--checker-instructions-env <name>] [--apply-config <file> | --apply-config-toml <text>]
                       [--mount-workspace-to <host-dir>] [--spawn-opencode-web]
                    Set up (if needed) and run a session. Opens a shell window and a viewer
                    onto the sandbox's desktop, and stays in the foreground until the session
                    ends: Ctrl-C here, closing this terminal, or `oillamp stop <dir>`.
                      --init          accept a directory that is not empty as a new lamp
                      --dry-run       show every step and change nothing; with --verbose, also
                                      the full podman command
                      --no-install    report missing host packages instead of installing them
                      --no-viewer     do not open the viewer
                      --no-shell      do not open the shell window; attach later with `shell`
                      --no-windows    open no windows at all, so no display is needed (under
                                      tmux, or over ssh); get in with `shell` and `view`
                      --spawn-opencode-web
                                      start OpenCode 2 at the published `opencode` port, print
                                      a one-time sign-in link, and open it in the default browser.
                                      With --no-windows, print the link without opening it.
                                      Cannot be combined with --embedded.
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
              list
                    Every oillamp sandbox running on this host.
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
              agent <dir> prompt [--in <conversation> [--after <message> | --instead-of <message>]] [--no-wait] "<message>"
                    Wake the agent in a running session with a message, and print its answer.
                    If it is busy, the message waits its turn.
                      --in            continue that conversation where it stands, instead of
                                      starting a new one; `agent <dir> conversations` lists them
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
              agent <dir> model <id>
                    Have a running session's agent answer with this model from its next run
                    on, as `at --model` would have: in new conversations and in old ones, and
                    as pi's default. A run in progress finishes on the model it started with.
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
              guide
                    A first session, step by step.
              about
                    Why oillamp exists, and what it is built from.
              version
              help
            """;
    }
}
