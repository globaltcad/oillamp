package dev.cli;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;


import sprouts.Association;
import sprouts.Tuple;
import sprouts.ValueSet;

/// Everything oillamp can be asked on the command line: a full specification of its command
/// line in the form of a record based sum type.
///
/// Each [CliCommand] is a record holding what it was asked: its arguments, its options with a
/// value, and its on/off switches as a set of its own `Flag`s. How a terminal shows things, such
/// as `--verbose`, is no command's business and is not here.
///
/// [#arguments()] writes a command as `oillamp` is called with it. The engine reads a command
/// line back into a command, and what the two do is each other's inverse, apart from the text
/// that never goes on a command line: [#standardInput()] and [#environment()] say how that
/// travels.
///
/// A command that an application may send is an [Answered] one; `dev.lamp.LampClient#run` sends
/// it and returns what it answers. The others only make sense in a terminal.
public sealed interface CliCommand {

    /// The command as `oillamp` is called with it, without the leading `oillamp`: the words a
    /// shell would pass, such as `history`, the lamp's directory and `save`.
    ///
    /// What never goes on a command line is not in the command either: the command holds what
    /// the line holds, such as `-` for the TOML of `config apply -`, `--prompt-stdin`, or the
    /// name of the environment variable that holds a secret. The engine's reading of these
    /// words gives back an equal command, except that an id given whole comes back as the
    /// partial id the engine always reads from text.
    default Tuple<String> arguments() {
        return switch (this) {
            case NoCommand _  -> line();
            case Version _    -> line("version");
            case Help _       -> line("help");
            case About _      -> line("about");
            case Guide _      -> line("guide");
            case Completion _ -> line("completion", "bash");
            case Image _      -> line("image");
            case Doctor doctor ->
                line("doctor").addAll(doctor.lamp().map(Path::toString).stream().toList())
                              .addAll(switches(doctor.flags()));
            case Config.Check config         -> configLine(config, "check");
            case Config.ShowEffective config -> configLine(config, "show-effective");
            case Config.ShowPath config      -> configLine(config, "path");
            case Config.Apply config -> switch (config.toml()) {
                case ConfigText.File file       -> configLine(config, "apply", file.path().toString());
                case ConfigText.StandardInput _ -> configLine(config, "apply", "-");
                case ConfigText.Patch _         -> configLine(config, "apply", "-", "--patch");
                // After `--`, so that TOML that starts with a dash is not taken for an option.
                case ConfigText.Inline inline   -> configLine(config, "apply-toml").addAll("--", inline.text());
            };
            case At at ->
                line("at", at.lamp().toString())
                    .addAll(switches(at.flags()))
                    .addAll(option("--model-service", at.model().service().map(URI::toString)))
                    .addAll(option("--model-key-env", at.model().key().isPresent()
                            ? Optional.of(ModelOverride.KEY_VARIABLE) : at.model().keyEnv()))
                    .addAll(option("--model", at.model().id()))
                    .addAll(option("--instructions-env", at.instructions().isPresent()
                            ? Optional.of(At.INSTRUCTIONS_VARIABLE) : at.instructionsEnv()))
                    .addAll(option("--checker-instructions-env", at.hostAccess().map(grant -> grant.checkerInstructionsEnv())))
                    .addAll(option("--mcp-token-env", mcpTokenPairs(at)))
                    .addAll(switch (at.configInput().orElse(null)) {
                        case null                      -> line();
                        case ConfigInput.File file     -> line("--apply-config", file.path().toString());
                        case ConfigInput.Inline inline -> line("--apply-config-toml", inline.text());
                        case ConfigInput.FirstStart first -> line("--apply-config-toml", first.text());
                    })
                    .addAll(option("--mount-workspace-to", at.workspaceSource().map(Path::toString)));
            case Update update -> line("update", update.lamp().toString()).addAll(switches(update.flags()));
            case View view     -> line("view", view.lamp().toString()).addAll(switches(view.flags()));
            case Shell shell   -> line("shell", shell.lamp().toString()).addAll(switches(shell.flags()));
            case Stop stop     -> line("stop", stop.lamp().toString());
            case Status status -> line("status", status.lamp().toString());
            case Follow follow -> line("follow", follow.lamp().toString()).addAll(switches(follow.flags()));
            case Acp acp       -> line("acp", acp.lamp().toString()).addAll(option("--model", acp.model()));
            case List _        -> line("list");
            case Gui gui       -> line("gui").addAll(switches(gui.flags()));
            case Remove remove        -> line("remove").addAll(paths(remove.lamps()));
            case Remove.Yes remove    -> line("remove").addAll(paths(remove.lamps())).addAll("--yes");
            case Remove.DryRun remove -> line("remove").addAll(paths(remove.lamps())).addAll("--dry-run");
            case Recordings recordings ->
                line("recordings", recordings.lamp().toString())
                    .addAll(option("--open", recordings.open()))
                    .addAll(switches(recordings.flags()));
            case History.List list    -> historyLine(list, "list");
            case History.List.All all -> historyLine(all, "list", "--all");
            case History.Save save    -> historyLine(save, "save")
                    .addAll(option("--message", Optional.of(save.message()).filter(text -> !text.isEmpty())));
            case History.Restore restore   -> historyLine(restore, "restore", restore.snapshot().value());
            case History.Branches branches -> historyLine(branches, "branches");
            case History.Branch branch ->
                historyLine(branch, "branch", branch.name().value())
                    .addAll(branch.snapshot().map(snapshot -> snapshot.value()).stream().toList());
            case History.Branch.Delete delete     -> historyLine(delete, "branch", "--delete", delete.name().value());
            case History.Branch.Delete.Yes delete -> historyLine(delete, "branch", "--delete", delete.name().value(), "--yes");
            case History.Switch switched          -> historyLine(switched, "switch", switched.branch().value());
            case History.Reset reset              -> historyLine(reset, "reset", reset.snapshot().value());
            case History.Reset.Yes reset          -> historyLine(reset, "reset", reset.snapshot().value(), "--yes");
            case History.Prune prune              -> historyLine(prune, "prune");
            case History.Prune.Yes prune          -> historyLine(prune, "prune", "--yes");
            case Agent.Prompt prompt        -> promptLine(prompt, prompt.source(), false);
            case Agent.Prompt.NoWait prompt -> promptLine(prompt, prompt.source(), true);
            case Agent.Cancel cancel ->
                agentLine(cancel, "cancel").addAll(cancel.run().map(run -> run.value()).stream().toList());
            case Agent.Conversations conversations ->
                agentLine(conversations, "conversations")
                    .addAll(conversations.conversation().map(conversation -> conversation.value()).stream().toList());
            case Agent.Model model ->
                agentLine(model, "model", model.model()).addAll(option("--model-key-env", model.keyEnv()));
            case Agent.Instructions instructions ->
                agentLine(instructions, "instructions", "--instructions-env", instructions.variable());
            case Agent.Allow allow -> agentLine(allow, "allow", allow.question().value());
            case Agent.Deny deny   -> agentLine(deny, "deny", deny.question().value());
            case Agent.ToolResult result ->
                agentLine(result, "tool-result")
                    .addAll(switches(result.flags()))
                    .addAll(option("--run", result.run().map(run -> run.value())))
                    .addAll(result.call().value());
            case Agent.Schedule.List list -> scheduleLine(list, "list");
            case Agent.Schedule.Add add ->
                scheduleLine(add, "add")
                    .addAll(switch (add.when()) {
                        case Agent.Schedule.When.Repeat repeat -> line("--cron", repeat.cron());
                        case Agent.Schedule.When.Once once     -> line("--at", once.at().toString());
                    })
                    .addAll(option("--expires", add.expires().map(Instant::toString)))
                    // After `--`, so that a prompt that starts with a dash is not taken for an option.
                    .addAll("--", add.prompt());
            case Agent.Schedule.Remove remove   -> scheduleLine(remove, "remove", remove.job().value());
            case Agent.Schedule.Enable enable   -> scheduleLine(enable, "enable", enable.job().value());
            case Agent.Schedule.Disable disable -> scheduleLine(disable, "disable", disable.job().value());
            case Agent.Schedule.Pause pause     -> scheduleLine(pause, "pause");
            case Agent.Schedule.Resume resume   -> scheduleLine(resume, "resume");
        };
    }

    /// The text the engine reads from its standard input, such as the TOML of `config apply -`, if
    /// the command has any. The engine is given it, and its standard input is closed. A command
    /// that has none leaves the engine's standard input empty.
    ///
    /// The command line says that there is such text, with `-` or `--prompt-stdin`, and the
    /// command holds the text itself. A command that was read from a command line holds none,
    /// since the person who typed it has the text where they pipe it from.
    default Optional<String> standardInput() {
        return switch (this) {
            case Config.Apply apply -> switch (apply.toml()) {
                case ConfigText.StandardInput input -> input.toml();
                case ConfigText.Patch patch         -> patch.patch().map(LampConfig.Patch::toToml);
                case ConfigText.File _              -> Optional.empty();
                case ConfigText.Inline _            -> Optional.empty();
            };
            case Agent.Prompt prompt        -> promptInput(prompt.source());
            case Agent.Prompt.NoWait prompt -> promptInput(prompt.source());
            case Agent.ToolResult result    -> result.answer();
            case NoCommand _, Version _, Help _, About _, Guide _, Completion _, Image _, Gui _, Doctor _,
                 Config.Check _, Config.ShowEffective _, Config.ShowPath _, At _, Update _, View _, Shell _, Stop _,
                 Status _, Follow _, Acp _, List _, Remove _, Remove.Yes _, Remove.DryRun _, Recordings _,
                 History.List _, History.List.All _, History.Save _, History.Restore _, History.Branches _,
                 History.Branch _, History.Branch.Delete _, History.Branch.Delete.Yes _, History.Switch _,
                 History.Reset _, History.Reset.Yes _, History.Prune _, History.Prune.Yes _,
                 Agent.Cancel _, Agent.Conversations _, Agent.Model _, Agent.Instructions _, Agent.Allow _,
                 Agent.Deny _, Agent.Schedule.List _, Agent.Schedule.Add _, Agent.Schedule.Remove _,
                 Agent.Schedule.Enable _, Agent.Schedule.Disable _, Agent.Schedule.Pause _,
                 Agent.Schedule.Resume _ -> Optional.empty();
        };
    }

    /// The variables the engine is started with, in addition to those it inherits, such as the
    /// one that holds the model's key of [At]. The names are the command's own choice, such as
    /// `OILLAMP_MODEL_KEY`, and the command line names them, as `--model-key-env` does.
    ///
    /// These are the texts themselves, as the engine reads them: pass them on to the engine's
    /// process and nowhere else, since they are what a [Secret] keeps out of sight.
    default Association<String, String> environment() {
        Map<String, String> variables = new LinkedHashMap<>();
        switch (this) {
            case At at -> {
                at.model().key().ifPresent(key -> variables.put(ModelOverride.KEY_VARIABLE, key.value()));
                at.instructions().ifPresent(text -> variables.put(At.INSTRUCTIONS_VARIABLE, text.value()));
                at.hostAccess().flatMap(grant -> grant.instructions())
                        .ifPresent(text -> variables.put(At.HostAccessGrant.VARIABLE, text.value()));
                for (var server : at.mcpTokens())
                    server.second().token().ifPresent(token -> variables.put(server.second().variable(), token.value()));
                // Whether the overlay also changes a lamp that has its file: explicit TOML does, which
                // overrides what the engine's own environment may say.
                switch (at.configInput().orElse(null)) {
                    case ConfigInput.Inline _     -> variables.put(At.IF_ABSENT_VARIABLE, "0");
                    case ConfigInput.FirstStart _ -> variables.put(At.IF_ABSENT_VARIABLE, "1");
                    case ConfigInput.File _       -> {}
                    case null                     -> {}
                }
            }
            case Agent.Instructions instructions ->
                instructions.text().ifPresent(text -> variables.put(instructions.variable(), text.value()));
            case Agent.Model model ->
                model.key().ifPresent(key -> variables.put(ModelOverride.KEY_VARIABLE, key.value()));
            case Gui gui -> variables.put(Gui.TONE_VARIABLE, gui.defaultTone());
            case NoCommand _, Version _, Help _, About _, Guide _, Completion _, Image _, Doctor _,
                 Config _, Update _, View _, Shell _, Stop _,
                 Status _, Follow _, Acp _, List _, Remove _, Remove.Yes _, Remove.DryRun _, Recordings _,
                 History<?> _, Agent.Prompt _, Agent.Prompt.NoWait _, Agent.Cancel _, Agent.Conversations _,
                 Agent.Allow _, Agent.Deny _, Agent.ToolResult _, Agent.Schedule<?> _ -> {}
        }
        return Association.betweenLinked(String.class, String.class).putAll(variables);
    }

    /// `server=variable` for each MCP token of `at`, separated by commas, or nothing without one.
    private static Optional<String> mcpTokenPairs(At at) {
        java.util.List<String> pairs = new java.util.ArrayList<>();
        for (var server : at.mcpTokens()) pairs.add(server.first() + "=" + server.second().variable());
        return pairs.isEmpty() ? Optional.empty() : Optional.of(String.join(",", pairs));
    }

    private static Optional<String> promptInput(Agent.Prompt.Source source) {
        return switch (source) {
            case Agent.Prompt.Source.FromStandardInput input -> input.prompt().map(LampPrompt::toJson);
            case Agent.Prompt.Source.Given _                 -> Optional.empty();
        };
    }

    /// Instructions are told to an agent in whole, and the engine refuses these: none, or more
    /// than 64 KiB, far more than any useful instructions.
    private static void checkInstructions(Secret text) {
        if (text.value().isBlank()) throw new IllegalArgumentException("instructions cannot be blank");
        if (text.value().getBytes(StandardCharsets.UTF_8).length > 64 * 1024)
            throw new IllegalArgumentException("instructions cannot be longer than 64 KiB");
    }

    private static Tuple<String> line(String... words) {
        return Tuple.of(String.class, words);
    }

    /// `name value`, or nothing when there is no value.
    private static Tuple<String> option(String name, Optional<String> value) {
        return value.map(given -> line(name, given)).orElseGet(() -> line());
    }

    /// The switches in `flags`, each as it is typed: `--` and the constant's name in lower case,
    /// with a dash for each underscore, such as `--no-viewer` for `NO_VIEWER`, in the order the
    /// constants are declared.
    private static <F extends Enum<F>> Tuple<String> switches(ValueSet<F> flags) {
        return Tuple.of(String.class, flags.stream()
                .sorted(Comparator.comparingInt(Enum::ordinal))
                .map(flag -> "--" + flag.name().toLowerCase(Locale.ROOT).replace('_', '-'))
                .toList());
    }

    private static Tuple<String> paths(Tuple<Path> paths) {
        return Tuple.of(String.class, paths.stream().map(Path::toString).toList());
    }

    private static Tuple<String> configLine(Config config, String action, String... more) {
        return line("config", config.lamp().toString(), action).addAll(more).addAll(switches(config.flags()));
    }

    private static Tuple<String> historyLine(History<?> history, String... action) {
        return line("history", history.lamp().toString()).addAll(action);
    }

    private static Tuple<String> agentLine(Agent agent, String... action) {
        return line("agent", agent.lamp().toString()).addAll(action);
    }

    private static Tuple<String> scheduleLine(Agent.Schedule<?> schedule, String... action) {
        return agentLine(schedule, "schedule").addAll(action);
    }

    private static Tuple<String> promptLine(Agent agent, Agent.Prompt.Source source, boolean noWait) {
        Tuple<String> line = agentLine(agent, "prompt");
        Tuple<String> waiting = noWait ? line("--no-wait") : line();
        return switch (source) {
            case Agent.Prompt.Source.FromStandardInput _ -> line.addAll("--prompt-stdin").addAll(waiting);
            case Agent.Prompt.Source.Given given -> line
                .addAll(switch (given.placement()) {
                    case Agent.Prompt.Placement.Fresh _ -> line();
                    case Agent.Prompt.Placement.In in   -> line("--in", in.conversation().value());
                    case Agent.Prompt.Placement.After after ->
                        line("--in", after.conversation().value(), "--after", after.message());
                    case Agent.Prompt.Placement.InsteadOf insteadOf ->
                        line("--in", insteadOf.conversation().value(), "--instead-of", insteadOf.message());
                })
                .addAll(given.whileWorking() == LampPrompt.WhileWorking.QUEUE ? line() : line("--steer"))
                .addAll(waiting)
                // After `--`, so that a message that starts with a dash is not taken for an option.
                .addAll("--", given.message());
        };
    }

    /// A text that is nobody's business but the engine's, such as a model's key: it travels to
    /// the engine in its environment and never on a command line, where every user of the machine
    /// can read it in the process list. It prints as `***secret***`, so that a log, an event or a
    /// failed comparison in a test never shows it; [#value()] is the one way to read it.
    ///
    /// Two secrets are equal when their texts are.
    ///
    /// @param value the text itself
    record Secret(String value) {

        /// @throws NullPointerException for no text
        public Secret {
            java.util.Objects.requireNonNull(value, "a secret needs a text");
        }

        /// Never the text.
        @Override public String toString() {
            return "***secret***";
        }
    }

    /// The model settings given on the command line. Each one that is present replaces the
    /// lamp's own, for this session only. The key itself is never on the command line, which
    /// other users of the machine can read: only the name of the variable that holds it.
    ///
    /// @param service the model service's address
    /// @param keyEnv  the name of the environment variable that holds the key, which the engine
    ///                reads as it starts. What a command line says
    /// @param key     the key itself, for an application that has it: [#environment()] puts it in
    ///                the variable [#KEY_VARIABLE], which the command line then names, so
    ///                `keyEnv` is empty. A command read from a command line holds none
    /// @param id the model the agent answers with in every run of this session, as the service
    ///           names it, such as `azure/gpt-6.1-sol`. It applies to new conversations and to old
    ///           ones alike. Without one, pi decides as it always does: its default for a new
    ///           conversation, and the model a conversation was last on for an old one
    record ModelOverride(Optional<URI> service, Optional<String> keyEnv, Optional<String> id, Optional<Secret> key) {

        /// The variable that holds a `key`, in the environment of the engine.
        public static final String KEY_VARIABLE = "OILLAMP_MODEL_KEY";

        /// No setting given: the lamp's own settings apply.
        public static final ModelOverride NONE = new ModelOverride(Optional.empty(), Optional.empty(), Optional.empty());

        /// A setting that names the variable that holds the key, or none: what a command line says.
        public ModelOverride(Optional<URI> service, Optional<String> keyEnv, Optional<String> id) {
            this(service, keyEnv, id, Optional.empty());
        }

        /// Checks the `id` and the `key`.
        ///
        /// @throws IllegalArgumentException for an `id` that no service names a model by, a blank
        ///         `key`, or both a `key` and the name of the variable that holds one
        public ModelOverride {
            Optional<String> wrong = id.flatMap(ModelOverride::idProblem);
            if (wrong.isPresent()) throw new IllegalArgumentException("model \"" + id.get() + "\": " + wrong.get());
            if (key.isPresent() && key.get().value().isBlank())
                throw new IllegalArgumentException("a model key cannot be blank");
            // A key pasted from a page or a file often has a line break after it.
            key = key.map(given -> new Secret(given.value().strip()));
            if (key.isPresent() && keyEnv.isPresent())
                throw new IllegalArgumentException("give the model key or the name of the variable that holds it, not both");
        }

        /// These settings with the model service's address `service`.
        public ModelOverride withService(URI service) {
            return new ModelOverride(Optional.of(service), keyEnv, id, key);
        }

        /// These settings with `key` for the model requests, in place of a variable that holds one.
        public ModelOverride withKey(Secret key) {
            return new ModelOverride(service, Optional.empty(), id, Optional.of(key));
        }

        /// These settings with the model `id`, as the service names it, such as `azure/gpt-6.1-sol`.
        public ModelOverride withId(String id) {
            return new ModelOverride(service, keyEnv, Optional.of(id), key);
        }

        /// Why `id` cannot be a model's id, or empty if it can. Services name their models with
        /// letters, digits and punctuation, such as `azure/gpt-6.1-sol` or `llama3.2:3b`, never
        /// with spaces. One that begins with `-` is an option in the place of a forgotten id.
        public static Optional<String> idProblem(String id) {
            if (id.matches("(?!-)[\\x21-\\x7E]{1,200}")) return Optional.empty();
            return Optional.of("expected a model as the service names it, such as azure/gpt-6.1-sol, "
                    + "without spaces");
        }
    }


    /// A command that the Lamp API sends as well, such as `history <dir> branches`: `R` is what
    /// the API's method for it returns. The others, such as `view` or `at`, are only typed.
    sealed interface Answered<R> extends CliCommand {}

    /// What a command answers that has nothing to return, once it is done.
    record Done() {}

    /// Only options, or nothing at all: oillamp shows how to use it, and fails.
    record NoCommand() implements CliCommand {}
    /// `oillamp version`.
    record Version() implements CliCommand {}
    /// `oillamp help`.
    record Help() implements CliCommand {}
    /// `oillamp about`: why oillamp exists, and what it is built from.
    record About() implements CliCommand {}
    /// `oillamp guide`: a first session, step by step.
    record Guide() implements CliCommand {}
    /// `completion bash`; bash is the only shell there is a script for.
    record Completion() implements CliCommand {}
    /// `image`: planned once and then dropped, since the image is rebuilt automatically whenever
    /// its inputs change. Still read, so that oillamp can say so and point to `update`, rather
    /// than answer that it knows no such command.
    record Image() implements CliCommand {}
    /// `oillamp doctor [<dir>]`: check the host, and the lamp if one is given.
    record Doctor(Optional<Path> lamp, ValueSet<Doctor.Flag> flags) implements CliCommand {
        public enum Flag {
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
        public enum Flag {
            /// `--dry-run`: neither `apply` nor the rewriting of an older oillamp's keys writes
            /// the lamp's file.
            DRY_RUN,
            /// `--no-install`: taken, and changes nothing, since `config` never installs.
            NO_INSTALL
        }
        /// `check`: validate the lamp's settings.
        public record Check(Path lamp, ValueSet<Config.Flag> flags) implements Config {}
        /// `show-effective`: print the settings the lamp has, every file and default merged. An
        /// application is answered with them as [LampConfig].
        public record ShowEffective(Path lamp, ValueSet<Config.Flag> flags) implements Config, Answered<LampConfig> {}
        /// `path`: print where the lamp's `oillamp.toml` is.
        public record ShowPath(Path lamp, ValueSet<Config.Flag> flags) implements Config {}
        /// `apply <file>` or `apply-toml <text>`: TOML merged into a sleeping lamp's
        /// `oillamp.toml`, as `oillamp at --apply-config` and `--apply-config-toml` merge it,
        /// without starting the lamp. An application is answered with the settings the lamp has
        /// afterwards, as `show-effective` would answer.
        public record Apply(Path lamp, ConfigText toml, ValueSet<Config.Flag> flags) implements Config, Answered<LampConfig> {}
    }

    /// Where the TOML that `oillamp config <dir> apply` merges comes from.
    sealed interface ConfigText {
        /// A file, as `apply <file>` names it.
        public record File(Path path) implements ConfigText {}
        /// Standard input, as `apply -` asks for it: how an application passes TOML, so that
        /// what it holds, such as the checker's instructions, never shows among the machine's processes.
        ///
        /// @param toml the TOML the command writes to the engine's standard input. A command read
        ///             from a command line holds none: the person who typed it pipes it in
        public record StandardInput(Optional<String> toml) implements ConfigText {
            /// The TOML an application passes.
            public StandardInput(String toml) {
                this(Optional.of(toml));
            }
        }
        /// The text itself, as `apply-toml <text>` gives it. Only a person types this: an
        /// application passes its TOML as [StandardInput], which no process list shows.
        public record Inline(String text) implements ConfigText {}
        /// A [LampConfig.Patch], as `apply - --patch` asks for it: standard input holds the TOML
        /// the patch writes, and each list in it replaces the file's list as a whole, where other
        /// TOML merges the MCP servers of the two by name.
        ///
        /// @param patch the change; a command read from a command line holds none, as the person
        ///              who typed it pipes the TOML in
        public record Patch(Optional<LampConfig.Patch> patch) implements ConfigText {
            /// The change an application makes.
            public Patch(LampConfig.Patch patch) {
                this(Optional.of(patch));
            }
        }
    }
    /// `oillamp at <dir>`: set up the lamp if it needs it, and run a session.
    ///
    /// @param model           `--model-service`, `--model-key-env` and `--model`: where model
    ///                        requests go, which variable holds the key, in place of the lamp's
    ///                        `[model]` settings, and which model the agent answers with;
    ///                        [ModelOverride#NONE] without them
    /// @param instructionsEnv `--instructions-env`: the environment variable that holds what the
    ///                        agent is told in addition to pi's own instructions, for this session
    /// @param instructions    what the agent is told, for an application that has it: it travels in
    ///                        the variable [#INSTRUCTIONS_VARIABLE], which the command line then
    ///                        names, so `instructionsEnv` is empty. A command read from a command
    ///                        line holds none
    /// @param hostAccess      `--checker-instructions-env`
    /// @param mcpTokens       `--mcp-token-env`: for each MCP server, by its name, where the token
    ///                        comes from that oillamp sends it, in place of the variable the
    ///                        server's `bearer_token_env` names, for this session
    record At(Path lamp, Optional<ConfigInput> configInput, Optional<Path> workspaceSource, ModelOverride model,
              Optional<String> instructionsEnv, Optional<Secret> instructions, Optional<At.HostAccessGrant> hostAccess,
              Association<String, At.McpToken> mcpTokens, ValueSet<At.Flag> flags)
            implements CliCommand {

        /// The variable that holds `instructions`, in the environment of the engine.
        public static final String INSTRUCTIONS_VARIABLE = "OILLAMP_INSTRUCTIONS";
        /// The variable of the engine's environment that says whether an overlay given as TOML
        /// text may change a lamp that has its file: `0` when it may, `1` when it may not.
        static final String IF_ABSENT_VARIABLE = "OILLAMP_APPLY_CONFIG_TOML_IF_ABSENT";

        /// Checks the `instructions` and the `flags`.
        ///
        /// @throws IllegalArgumentException for instructions that are blank or longer than 64 KiB,
        ///         both `instructions` and the name of the variable that holds them, or flags that
        ///         contradict each other, as [Flag#contradictionIn] says
        public At {
            Flag.contradictionIn(flags).ifPresent(problem -> { throw new IllegalArgumentException(problem); });
            instructions.ifPresent(CliCommand::checkInstructions);
            if (instructions.isPresent() && instructionsEnv.isPresent())
                throw new IllegalArgumentException("give the instructions or the name of the variable that holds them, not both");
        }

        /// A session of the lamp in `lamp` with nothing but what the lamp's own settings say.
        public static At of(Path lamp) {
            return new At(lamp, Optional.empty(), Optional.empty(), ModelOverride.NONE, Optional.empty(),
                          Optional.empty(), Optional.empty(), Association.betweenSorted(String.class, McpToken.class),
                          ValueSet.of(At.Flag.class));
        }

        /// This command with the model service's address `service`, in place of the lamp's `model.service`.
        public At withModelService(URI service) {
            return new At(lamp, configInput, workspaceSource,
                    model.withService(service),
                    instructionsEnv, instructions, hostAccess, mcpTokens, flags);
        }

        /// This command with `key` for the model requests, in place of the one in the variable the
        /// lamp's `model.key_env` names. The sandbox never sees it.
        public At withModelKey(Secret key) {
            return new At(lamp, configInput, workspaceSource,
                    model.withKey(key),
                    instructionsEnv, instructions, hostAccess, mcpTokens, flags);
        }

        /// This command with the model `id`, as the service names it, such as `azure/gpt-6.1-sol`.
        public At withModel(String id) {
            return new At(lamp, configInput, workspaceSource,
                    model.withId(id),
                    instructionsEnv, instructions, hostAccess, mcpTokens, flags);
        }

        /// This command with `text` told to the agent in addition to pi's own instructions, for the
        /// whole session.
        public At withInstructions(Secret text) {
            return new At(lamp, configInput, workspaceSource, model, Optional.empty(), Optional.of(text), hostAccess, mcpTokens, flags);
        }

        /// This command with `text` as what the checker judges the agent's requests to the host
        /// against, in place of `checker_instructions` under `[host_access]` in the lamp's file.
        public At withCheckerInstructions(Secret text) {
            return new At(lamp, configInput, workspaceSource, model, instructionsEnv, instructions,
                    Optional.of(new HostAccessGrant(text)), mcpTokens, flags);
        }

        /// This command with TOML that is merged into the lamp's file before the session starts.
        public At withConfig(ConfigInput input) {
            return new At(lamp, Optional.of(input), workspaceSource, model, instructionsEnv, instructions, hostAccess, mcpTokens, flags);
        }

        /// This command with `token` for the MCP server `server`, sent to it as `Authorization:
        /// Bearer <token>`, in place of the token in the variable the server's `bearer_token_env`
        /// names. Like the model key, it goes to the engine in its environment, oillamp's MCP relay
        /// adds it on the host, and it never enters the sandbox or a file. A token for a server
        /// the lamp does not list is not used, and the session says so with the problem
        /// `OIL-NET-015`. Each server keeps the last token given for it.
        ///
        /// @param server the server's `name`, as `[[network.mcp]]` lists it, such as `my-wiki`
        /// @throws IllegalArgumentException when `server` is not a name an MCP server can have, or
        ///         `token` is blank
        public At withMcpToken(String server, Secret token) {
            return new At(lamp, configInput, workspaceSource, model, instructionsEnv, instructions, hostAccess,
                    mcpTokens.put(server, new McpToken(McpToken.variableOf(server), Optional.of(token))), flags);
        }

        /// This command with `flag` switched on.
        ///
        /// @throws IllegalArgumentException when `flag` contradicts one that is on already, as
        ///         [Flag#contradictionIn] says
        public At with(At.Flag flag) {
            return new At(lamp, configInput, workspaceSource, model, instructionsEnv, instructions, hostAccess, mcpTokens, flags.add(flag));
        }

        public enum Flag {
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
            /// `--spawn-viewer`: open the viewer, whatever `open_on_start.viewer` says.
            SPAWN_VIEWER,
            /// `--spawn-shell`: open the shell window, whatever `open_on_start.shell` says.
            SPAWN_SHELL,
            /// `--no-windows`: neither the shell window nor the viewer opens, so no display is
            /// needed; the user attaches with `oillamp shell` and `oillamp view`, or forwards the
            /// desktop's socket over ssh.
            NO_WINDOWS,
            /// `--enable-scheduling`: `schedule.enabled` is true for this session, whatever
            /// oillamp.toml says.
            ENABLE_SCHEDULING,
            /// `--spawn-opencode-web`: start OpenCode's web interface and print a sign-in link.
            SPAWN_OPENCODE_WEB,
            /// `--no-opencode-web`: leave OpenCode's web interface alone, whatever
            /// `open_on_start.opencode_web` says.
            NO_OPENCODE_WEB;

            /// What is wrong with giving all of `flags` at once, such as `--spawn-shell` with
            /// `--no-shell`, or empty when they go together. `--no-windows` goes with
            /// `--spawn-opencode-web`, which then prints its link without opening a browser.
            public static Optional<String> contradictionIn(ValueSet<Flag> flags) {
                if (flags.contains(SPAWN_SHELL) && flags.contains(NO_SHELL))
                    return Optional.of("choose either --spawn-shell or --no-shell");
                if (flags.contains(SPAWN_VIEWER) && flags.contains(NO_VIEWER))
                    return Optional.of("choose either --spawn-viewer or --no-viewer");
                if (flags.contains(SPAWN_OPENCODE_WEB) && flags.contains(NO_OPENCODE_WEB))
                    return Optional.of("choose either --spawn-opencode-web or --no-opencode-web");
                if (flags.contains(NO_WINDOWS) && flags.contains(SPAWN_SHELL))
                    return Optional.of("--no-windows opens no windows, so it does not go with --spawn-shell");
                if (flags.contains(NO_WINDOWS) && flags.contains(SPAWN_VIEWER))
                    return Optional.of("--no-windows opens no windows, so it does not go with --spawn-viewer");
                return Optional.empty();
            }
        }

        /// Where an MCP server's token comes from: the variable of the engine's environment that
        /// holds it.
        ///
        /// @param variable the variable that holds the token
        /// @param token    the token, for an application that has it: it travels in `variable`,
        ///                 which the command line names. A command read from a command line
        ///                 holds none
        public record McpToken(String variable, Optional<Secret> token) {
            /// The start of the variables that hold tokens an application gives; the server's
            /// name follows, in capitals, with `_` for `-`.
            public static final String VARIABLE_PREFIX = "OILLAMP_MCP_TOKEN_";

            /// Checks that the token is not blank.
            public McpToken {
                if (!variable.matches("[A-Za-z_][A-Za-z0-9_]*"))
                    throw new IllegalArgumentException("not the name of an environment variable: " + variable);
                token.ifPresent(secret -> {
                    if (secret.value().isBlank()) throw new IllegalArgumentException("a token for an MCP server cannot be blank");
                });
            }

            /// The variable that holds the token for `server`, such as `OILLAMP_MCP_TOKEN_MY_WIKI`
            /// for `my-wiki`.
            ///
            /// @throws IllegalArgumentException when `server` is not up to 32 lowercase letters,
            ///         digits and dashes, which no server's name is
            public static String variableOf(String server) {
                if (!server.matches("[a-z0-9][a-z0-9-]{0,31}"))
                    throw new IllegalArgumentException("not the name of an MCP server: \"" + server + "\"");
                return VARIABLE_PREFIX + server.toUpperCase(Locale.ROOT).replace('-', '_');
            }
        }

        /// What an application asked for through the `Lamp` API, in front of the lamp's file: the
        /// name of the variable that holds the checker instructions. The text itself reaches the
        /// engine in its environment, never on its command line, because it is long and it is
        /// nobody else's business.
        ///
        /// @param checkerInstructionsEnv the variable that holds the instructions
        /// @param instructions           the instructions, for an application that has them: they
        ///                               travel in the variable [#VARIABLE], which the command line
        ///                               then names. A command read from a command line holds none
        public record HostAccessGrant(String checkerInstructionsEnv, Optional<Secret> instructions) {

            /// The variable that holds `instructions`, in the environment of the engine.
            public static final String VARIABLE = "OILLAMP_CHECKER_INSTRUCTIONS";

            /// Checks the `instructions`.
            ///
            /// @throws IllegalArgumentException for instructions that are blank or longer than 64
            ///         KiB, or that do not travel in [#VARIABLE]
            public HostAccessGrant {
                instructions.ifPresent(CliCommand::checkInstructions);
                if (instructions.isPresent() && !checkerInstructionsEnv.equals(VARIABLE))
                    throw new IllegalArgumentException("the checker instructions travel in " + VARIABLE);
            }

            /// Instructions that the variable `checkerInstructionsEnv` holds, as a command line says.
            public HostAccessGrant(String checkerInstructionsEnv) {
                this(checkerInstructionsEnv, Optional.empty());
            }

            /// Instructions that an application has, and the engine is given in [#VARIABLE].
            public HostAccessGrant(Secret instructions) {
                this(VARIABLE, Optional.of(instructions));
            }
        }
    }

    /// TOML that `oillamp at` merges into the lamp's `oillamp.toml` before it starts, as
    /// `--apply-config` or `--apply-config-toml` gives it.
    sealed interface ConfigInput {
        /// `--apply-config <file>`.
        public record File(Path path) implements ConfigInput {}
        /// `--apply-config-toml <text>`: the merged settings are saved in the lamp's file, even if
        /// it exists already.
        public record Inline(String text) implements ConfigInput {}
        /// TOML for a lamp that is new, written as `--apply-config-toml <text>` that [#environment()]
        /// asks the engine to apply only if the lamp has no `oillamp.toml` yet, so that an
        /// application's first choice never quietly undoes what the user edited later.
        ///
        /// Read from a command line, it is an [Inline]: only the environment tells the two apart.
        public record FirstStart(String text) implements ConfigInput {

            /// The `[display]` table of a new lamp that `wallpaper` and `background` describe.
            ///
            /// @param wallpaper the picture behind the sandbox desktop's windows, if not the default
            /// @param background the colour it is drawn on, such as `#15121c`, if not the wallpaper's own
            /// @throws IllegalArgumentException when `background` is not `#` and six hexadecimal digits
            public static FirstStart display(Optional<LampWallpaper> wallpaper, Optional<String> background) {
                background.ifPresent(colour -> {
                    if (!LampWallpaper.isColour(colour))
                        throw new IllegalArgumentException("not a colour such as \"#15121c\": " + colour);
                });
                return new FirstStart("[display]\n"
                        + wallpaper.map(chosen -> "wallpaper = \"" + chosen.configName() + "\"\n").orElse("")
                        + background.map(colour -> "background = \"" + colour + "\"\n").orElse(""));
            }
        }
    }
    /// `oillamp update <dir>`: build the lamp's image again.
    record Update(Path lamp, ValueSet<Update.Flag> flags) implements CliCommand {
        public enum Flag {
            /// `--system`: build the whole image again, from a freshly pulled base image, not
            /// only the agent tools.
            SYSTEM,
            /// `--dry-run`: show the build and change nothing.
            DRY_RUN,
            /// `--no-install`: report missing host packages instead of installing them.
            NO_INSTALL
        }
    }
    /// `oillamp view <dir>`.
    record View(Path lamp, ValueSet<View.Flag> flags) implements CliCommand {
        public enum Flag {
            /// `--view-only`: watch without typing.
            VIEW_ONLY
        }
    }
    /// `oillamp shell <dir>`.
    record Shell(Path lamp, ValueSet<Shell.Flag> flags) implements CliCommand {
        public enum Flag {
            /// `--window`: in a new terminal window, which the session opens, instead of this terminal.
            WINDOW
        }
    }
    /// `oillamp stop <dir>`: ask a running session to shut down, or clean up after one that crashed.
    record Stop(Path lamp) implements Answered<Done> {}
    /// `oillamp status <dir>`: what a running session's agent is doing.
    record Status(Path lamp) implements Answered<LampEvent.AgentStatus> {}
    /// `oillamp follow <dir>`.
    record Follow(Path lamp, ValueSet<Follow.Flag> flags) implements CliCommand {
        public enum Flag {
            /// `--window`: in a new terminal window, which the session opens, instead of this terminal.
            WINDOW
        }
    }
    /// `oillamp list`: every oillamp sandbox running on this host.
    record List() implements Answered<Tuple<LampSandbox>> {}
    /// `oillamp acp <dir> [--model <id>]`: an ACP agent on standard input and output, for the editor that started
    /// it (`docs/ACP.md`), which talks to the agent of the running lamp.
    ///
    /// @param model `--model`: what [Agent.Model] gives the lamp before each prompt of the editor's.
    ///              Empty to leave the lamp's model as it is
    record Acp(Path lamp, Optional<String> model) implements CliCommand {
        /// Checks the model.
        ///
        /// @throws IllegalArgumentException for a `model` that no service names a model by
        public Acp {
            Optional<String> wrong = model.flatMap(ModelOverride::idProblem);
            if (wrong.isPresent()) throw new IllegalArgumentException("model \"" + model.get() + "\": " + wrong.get());
        }
    }
    /// `gui`: open Oillamp - GUI, the desktop app, which stays in the foreground until its window
    /// is closed. Without a tone flag it starts in the technical tone; `--personal` starts in the
    /// playful tone, and `--technical` names the default explicitly. A tone the user chose in the
    /// app wins over either default.
    record Gui(ValueSet<Flag> flags) implements CliCommand {
        public enum Flag {
            /// `--personal`: start in the playful, personal tone by default.
            PERSONAL,
            /// `--technical`: start in the technical tone by default.
            TECHNICAL
        }

        /// The environment variable through which oillamp tells Genies which default tone to use.
        public static final String TONE_VARIABLE = "OILLAMP_GUI_TONE";

        /// The default tone this command asks for: "PLAYFUL" or "TECHNICAL".
        public String defaultTone() {
            return flags.contains(Flag.PERSONAL) ? "PLAYFUL" : "TECHNICAL";
        }
    }
    /// `remove <dir>...`: only says what would be deleted.
    record Remove(Tuple<Path> lamps) implements CliCommand {
        /// `remove <dir>... --yes`: the answer to the one question `remove` asks before it deletes
        /// the agent's home, not a general "assume yes".
        public record Yes(Tuple<Path> lamps) implements Answered<Done> {}
        /// `remove <dir>... --dry-run`, with or without `--yes`: say what would be deleted, and
        /// show each step of deleting it, but delete nothing.
        public record DryRun(Tuple<Path> lamps) implements CliCommand {}
    }
    /// `oillamp recordings <dir>`; `open` is `--open <session>`.
    record Recordings(Path lamp, Optional<String> open, ValueSet<Recordings.Flag> flags) implements CliCommand {
        public enum Flag {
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
        public record List(Path lamp) implements History<Tuple<LampSave>> {
            /// `list --all`: the snapshots of every branch, not only the current one's.
            public record All(Path lamp) implements History<Tuple<LampSaveOnBranches>> {}
        }
        /// `save [--message <text>]`: take a snapshot; empty when nothing changed since the last one.
        public record Save(Path lamp, String message) implements History<Optional<LampSave>> {}
        /// `restore <snapshot>`: bring the lamp back to a snapshot, whole or the beginning of its id.
        public record Restore(Path lamp, LampId.Save snapshot) implements History<LampSave> {}
        /// `branches`: the branches of the lamp's history.
        public record Branches(Path lamp) implements History<Tuple<LampBranch>> {}
        /// `snapshot` is where the branch starts; without one, at the current branch's newest.
        public record Branch(Path lamp, LampId.Branch name, Optional<LampId.Save> snapshot) implements History<LampBranch> {
            /// `branch --delete <name>`: only says what would be deleted.
            public record Delete(Path lamp, LampId.Branch name) implements History<LampEvent.BranchDeletePlanned> {
                /// `branch --delete <name> --yes`.
                public record Yes(Path lamp, LampId.Branch name) implements History<LampEvent.BranchDeleted> {}
            }
        }
        /// `switch <name>`: bring the lamp to another branch.
        public record Switch(Path lamp, LampId.Branch branch) implements History<LampBranch> {}
        /// `reset <snapshot>`: only says what would be lost.
        public record Reset(Path lamp, LampId.Save snapshot) implements History<LampEvent.ResetPlanned> {
            /// `reset <snapshot> --yes`.
            public record Yes(Path lamp, LampId.Save snapshot) implements History<LampEvent.ResetDone> {}
        }
        /// `prune`: only says which snapshots would be deleted.
        public record Prune(Path lamp) implements History<Optional<LampEvent.HistoryPrunePlanned>> {
            /// `prune --yes`.
            public record Yes(Path lamp) implements History<Optional<LampEvent.HistoryPruned>> {}
        }
    }
    /// `oillamp agent <dir> <action>`: what is asked of the lamp's agent, or of the schedule that
    /// wakes it.
    sealed interface Agent extends CliCommand {
        Path lamp();
        /// `prompt`: wake the agent with a message, and wait for its answer.
        public record Prompt(Path lamp, Source source) implements Agent, Answered<LampEvent.RunFinished> {
            /// `prompt --no-wait`: say which run answers it, and return at once.
            public record NoWait(Path lamp, Source source) implements Agent, Answered<LampRun> {}
            /// Where the prompt comes from.
            public sealed interface Source {
                /// The message, as the command line gives it, and where `--in`, `--after` and
                /// `--instead-of` put it. A conversation stays as it was typed, a
                /// [LampId.Conversation.Partial], which only the lamp's files resolve.
                ///
                /// @param whileWorking what happens when the agent already works in that
                ///                     conversation; `--steer` asks for [LampPrompt.WhileWorking#STEER]
                public record Given(String message, Placement placement, LampPrompt.WhileWorking whileWorking) implements Source {
                    public Given(String message, Placement placement) {
                        this(message, placement, LampPrompt.WhileWorking.QUEUE);
                    }
                }
                /// `--prompt-stdin`: the whole prompt, as [dev.cli.LampPrompt#toJson] writes
                /// it, comes on standard input. What a program built on oillamp sends.
                ///
                /// @param prompt the prompt the command writes to the engine's standard input. A
                ///               command read from a command line holds none
                public record FromStandardInput(Optional<LampPrompt> prompt) implements Source {
                    /// The prompt an application sends.
                    public FromStandardInput(LampPrompt prompt) {
                        this(Optional.of(prompt));
                    }
                }
            }
            /// Where a message given on the command line goes.
            public sealed interface Placement {
                /// Without `--in`: in a new conversation.
                public record Fresh() implements Placement {}
                /// `--in <conversation>`: at the end of that conversation, named by its id or the
                /// start of it.
                public record In(LampId.Conversation conversation) implements Placement {}
                /// `--in <conversation> --after <message>`: after that message of the agent's.
                public record After(LampId.Conversation conversation, String message) implements Placement {}
                /// `--in <conversation> --instead-of <message>`: instead of that message to the agent.
                public record InsteadOf(LampId.Conversation conversation, String message) implements Placement {}
            }
        }
        /// `cancel [<run>]`: the run named, or the one in progress.
        public record Cancel(Path lamp, Optional<LampId.Run> run) implements Agent, Answered<Done> {}
        /// `conversations [<conversation>]`: all of them, or the one named by its id or the start of it.
        public record Conversations(Path lamp, Optional<LampId.Conversation> conversation) implements Agent {}
        /// `model <id> [--model-key-env <name>]`: the model the running session's agent answers
        /// with from its next run on, as the service names it, and, with a key, the key the model
        /// relay and the host-access checker send to the service from now on, in place of the
        /// one the session started with. The service stays the one the session started with.
        ///
        /// @param keyEnv the environment variable that holds the new key, as a command line names
        ///               it; empty to keep the key
        /// @param key    the key, for an application that has it: it travels in
        ///               [ModelOverride#KEY_VARIABLE], which the command line then names. A command
        ///               read from a command line holds none
        public record Model(Path lamp, String model, Optional<String> keyEnv, Optional<Secret> key)
                implements Agent, Answered<Done> {

            /// Checks the key.
            ///
            /// @throws IllegalArgumentException for a blank key, or one that does not travel in
            ///         [ModelOverride#KEY_VARIABLE]
            public Model {
                if (key.isPresent() && key.get().value().isBlank())
                    throw new IllegalArgumentException("the model key cannot be blank");
                if (key.isPresent() && !keyEnv.equals(Optional.of(ModelOverride.KEY_VARIABLE)))
                    throw new IllegalArgumentException("the model key travels in " + ModelOverride.KEY_VARIABLE);
            }

            /// The model `model`, with the key the session has.
            public Model(Path lamp, String model) {
                this(lamp, model, Optional.empty(), Optional.empty());
            }

            /// The model `model`, with `key` from now on, which the engine is given in
            /// [ModelOverride#KEY_VARIABLE].
            public Model(Path lamp, String model, Secret key) {
                this(lamp, model, Optional.of(ModelOverride.KEY_VARIABLE), Optional.of(key));
            }
        }
        /// `instructions --instructions-env <name>`: `variable` holds the new instructions.
        ///
        /// @param variable the environment variable that holds the instructions, as a command
        ///                 line names it
        /// @param text     the instructions, for an application that has them: they travel in
        ///                 [#VARIABLE], which the command line then names. A command read from a
        ///                 command line holds none
        public record Instructions(Path lamp, String variable, Optional<Secret> text) implements Agent, Answered<Done> {

            /// The variable that holds `text`, in the environment of the engine.
            public static final String VARIABLE = "OILLAMP_INSTRUCTIONS";

            /// Checks the `text`.
            ///
            /// @throws IllegalArgumentException for instructions that are blank or longer than 64
            ///         KiB, or that do not travel in [#VARIABLE]
            public Instructions {
                text.ifPresent(CliCommand::checkInstructions);
                if (text.isPresent() && !variable.equals(VARIABLE))
                    throw new IllegalArgumentException("the instructions travel in " + VARIABLE);
            }

            /// Instructions that the variable `variable` holds, as a command line says.
            public Instructions(Path lamp, String variable) {
                this(lamp, variable, Optional.empty());
            }

            /// Instructions that an application has, and the engine is given in [#VARIABLE].
            public Instructions(Path lamp, Secret text) {
                this(lamp, VARIABLE, Optional.of(text));
            }
        }
        /// `allow <question>`: yes to a question a running session asks, named by the id the
        /// event gave it.
        public record Allow(Path lamp, LampId.Question question) implements Agent, Answered<Done> {}
        /// `deny <question>`: no to such a question.
        public record Deny(Path lamp, LampId.Question question) implements Agent, Answered<Done> {}
        /// `tool-result <call>`: the answer to a client tool's call that the run in progress
        /// waits for; the answer itself comes on standard input. `run`, from `--run`, limits it to
        /// the call of that run.
        ///
        /// @param answer the tool's answer, which the command writes to the engine's standard
        ///               input. A command read from a command line holds none
        public record ToolResult(Path lamp, LampId.ToolCall call, ValueSet<ToolResult.Flag> flags, Optional<LampId.Run> run,
                                 Optional<String> answer)
                implements Agent, Answered<Done> {
            public enum Flag {
                /// `--failed`: the answer is the tool's error.
                FAILED
            }
        }
        /// `schedule [<action>]`: the jobs that wake the agent; `list` when no action is given.
        public sealed interface Schedule<R> extends Agent, Answered<R> {
            /// When a job runs: `--cron` or `--at`, exactly one of them.
            public sealed interface When {
                /// `--cron <expression>`: repeatedly, as cron would. The expression is read as the
                /// job is added, where cron's own mistakes are reported.
                public record Repeat(String cron) implements When {}
                /// `--at <time>`: once.
                public record Once(Instant at) implements When {}
            }
            /// `oillamp list`: every oillamp sandbox running on this host.
            public record List(Path lamp) implements Agent.Schedule<LampEvent.Schedule> {}
            /// `add (--cron <expression> | --at <time>) [--expires <time>] <prompt>`.
            public record Add(Path lamp, String prompt, When when, Optional<Instant> expires)
                    implements Agent.Schedule<LampJob> {}
            public record Remove(Path lamp, LampId.Job job) implements Agent.Schedule<Done> {}
            public record Enable(Path lamp, LampId.Job job) implements Agent.Schedule<Done> {}
            public record Disable(Path lamp, LampId.Job job) implements Agent.Schedule<Done> {}
            public record Pause(Path lamp) implements Agent.Schedule<Done> {}
            public record Resume(Path lamp) implements Agent.Schedule<Done> {}
        }
    }
}
