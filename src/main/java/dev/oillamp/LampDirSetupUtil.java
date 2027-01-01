package dev.oillamp;

import dev.cli.CliCommand;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

import dev.cli.LampEvent;
import dev.cli.LampProblem;

import sprouts.Association;
import sprouts.Tuple;

/// The lamp phase: turns a directory into a lamp that is ready to run.
///
/// It does the reading the pure planners cannot: resolves the path, looks at what is there,
/// reads the configuration files and checks the filesystem can hold Unix sockets. The decisions are
/// made by [LampLocationUtil], [LampDirectoryUtil], [ConfigLoadingUtil], [DesktopRendererUtil] and
/// [LampPlanUtil]. Except during a dry run, the caller holds the lamp's lock during preparation.
final class LampDirSetupUtil {

    /// Filesystems that cannot hold Unix domain sockets, which every connection to the sandbox uses.
    private static final Tuple<String> UNUSABLE_FILESYSTEMS =
            Tuple.of(String.class, "nfs", "nfs4", "cifs", "smb3", "vfat", "exfat", "fuse.sshfs", "msdos");


    private LampDirSetupUtil() {}


    static LampLayout layoutFor(Machine machine, LampState state, HostFacts host) {
        AgentId agentId = switch (state) {
            case LampState.Existing existing -> existing.meta().agentId();
            default -> new AgentId(machine.randomToken(AgentId.LENGTH));
        };
        return new LampLayout(state.root(), agentId, host.runtimeDirectory());
    }

    /// `configured`, with each model setting that `override` gives in its place.
    private static LampTomlConfig.Model withOverride(CliCommand.ModelOverride override, LampTomlConfig.Model configured) {
        return new LampTomlConfig.Model(override.service().orElse(configured.service()),
                override.keyEnv().orElse(configured.keyEnv()));
    }

    static Result<LampDirStartupSnapshot> prepare(Machine machine, Context context, CliCommand.At start, LampState state, LampLayout layout,
                                                  HostFacts host, AppliedConfiguration applied, WorkspaceMount workspace) {
        Optional<LampProblem> replaced = aSocketDirectoryReplacedByALink(layout);
        if (replaced.isPresent()) return Result.err(replaced.get());

        // Model settings given on the command line replace the lamp's own, for this session, and
        // so does --enable-scheduling.
        LampTomlConfig tomlConfFromDisk = applied.config();
        // The checker instructions an application gave are read now, before anything changes, so
        // a missing variable stops the session instead of starting it without a gate.
        Result<LampTomlConfig.HostAccess> access = hostAccessInForce(machine, context, start, tomlConfFromDisk.hostAccess());
        if (access instanceof Result.Err<LampTomlConfig.HostAccess>(Tuple<LampProblem> problems))
            return Result.err(problems);

        LampTomlConfig config = tomlConfFromDisk
                .withModel(withOverride(start.model(), tomlConfFromDisk.model()))
                .withSchedule(
                    start.flags().contains(CliCommand.At.Flag.ENABLE_SCHEDULING)
                        ? tomlConfFromDisk.schedule().switchedOn()
                        : tomlConfFromDisk.schedule()
                )
                .withHostAccess(((Result.Ok<LampTomlConfig.HostAccess>) access).value())
                .withMcpServers(withApplicationTokens(context, start, tomlConfFromDisk.mcpServers()));

        describeConfiguration(context, config);

        DesktopRendererUtil.Decision gpu = DesktopRendererUtil.decide(config.display().gpu(), host.gpu(), host.user(), host.podman());
        if (gpu instanceof DesktopRendererUtil.Decision.Refused(LampProblem problem))
            return Result.err(problem);
        // The desktop size and renderer are the two things a user most wants confirmed at
        // startup, because they are what they will be looking at in the viewer window.
        context.sink().accept(
            new LampEvent.Ok("lamp", "desktop " + config.display().size()
                + (config.display().scale() == 1.0 ? "" : " at scale " + config.display().scale())
                + ", renderer " + gpu.renderer()
                + (gpu instanceof DesktopRendererUtil.Decision.Hardware ? " (hardware)" : " (software)")
            )
        );

        DesktopRendererUtil.noteLine(gpu).ifPresent(note -> context.sink().accept(new LampEvent.Info("lamp", note)));

        SessionId session = SessionId.at(machine.now());

        Optional<String> initialToml = applied.updatedToml().isPresent()
                                                ? Optional.empty()
                                                : Optional.of(TomlConfigFileWriterUtil.newLampFile());

        Result<Plan> skeleton = LampPlanUtil.planSkeleton(
                                                    new LampPlanUtil.Inputs(
                                                        state, layout, config, session, layout.agentId(), machine.now(), context.version(),
                                                        FilesystemUtil.listRecordings(layout.recordingsDir()), Optional.empty(),
                                                        FilesystemUtil.exists(layout.sessionMeta()),
                                                        start.flags().contains(CliCommand.At.Flag.INIT), initialToml
                                                    )
                                                );

        if (skeleton instanceof Result.Err<Plan>(Tuple<LampProblem> problems))
            return Result.err(problems);
        context.sink().acceptProblems(skeleton.warnings());

        Result<Plan> executed = StepRunnerUtil.run(machine, context, ((Result.Ok<Plan>) skeleton).value());
        if (executed instanceof Result.Err<Plan>(Tuple<LampProblem> problems))
            return Result.err(problems);

        Optional<Path> workspaceSource = workspace.externalSource();
        Result<Plan> sessionFiles = planSessionFiles(machine, context, layout, config, session, gpu, workspaceSource);
        if (sessionFiles instanceof Result.Err<Plan>(Tuple<LampProblem> problems))
            return Result.err(problems);

        Result<Plan> written = StepRunnerUtil.run(machine, context, ((Result.Ok<Plan>) sessionFiles).value());
        if (written instanceof Result.Err<Plan>(Tuple<LampProblem> problems))
            return Result.err(problems);

        SkillPullUtil.pull(machine, context, layout, host.user().home(), config.skills());

        if (applied.updatedToml().isPresent()) {
            if (context.dryRun()) {
                context.sink().accept(new LampEvent.Info("config", "would apply TOML to " + layout.config()));
            } else {
                try {
                    FilesystemUtil.writeFile(layout.config(), applied.updatedToml().get(), PosixMode.PRIVATE_FILE);
                } catch (IOException e) {
                    return Result.err(ProblemCatalogUtil.lampNotWritable(layout.config(), ProblemCatalogUtil.reason(e)));
                }
            }
        }

        workspaceSource.ifPresent(source ->
            context.sink().accept(
                new LampEvent.Info("lamp",
                    (context.dryRun() ? "would mount " : "mounting ") + source + " as ~/workspace"
                )
            )
        );

        return Result.ok(new LampDirStartupSnapshot(layout, config, session, gpu, state, workspaceSource),
                         executed.warnings().addAll(written.warnings()));
    }

    record AppliedConfiguration(LampTomlConfig config, Optional<String> updatedToml) {}

    /// @param init `--init`: a directory that is not empty may become a new lamp
    static Result<LampState> checkSetup(Path root, HostFacts host, boolean init) {
        if (UNUSABLE_FILESYSTEMS.contains(host.fileSystemTypeOfLamp()))
            return Result.err(ProblemCatalogUtil.lampBadFilesystem(root, host.fileSystemTypeOfLamp()));
        Path stateDir = LampLayout.stateDirOf(root);
        if (Files.isSymbolicLink(stateDir) || Files.isSymbolicLink(LampLayout.lockFileOf(root)))
            return Result.err(ProblemCatalogUtil.lampNotWritable(root, "the lamp state directory or lock is a symbolic link"));
        DirListing listing = FilesystemUtil.list(root);
        // A lock can exist before a first start has written the lamp identity.
        DirListing stateEntries = FilesystemUtil.list(stateDir);
        if (stateEntries.readable() && stateEntries.exists()
                && stateEntries.entries().removeIf("lock"::equals).isEmpty())
            listing = new DirListing(listing.exists(), listing.readable(), listing.entries().removeIf(".oillamp"::equals));
        LampState state = LampDirectoryUtil.classify(root, listing, FilesystemUtil.readString(stateDir.resolve("lamp.json")));
        return LampPlanUtil.setupProblem(state, init)
                .<Result<LampState>>map(Result::err).orElseGet(() -> Result.ok(state));
    }

    static Result<AppliedConfiguration> startupConfiguration(
            Context context,
            Path home,
            Path lampConfig,
            Optional<ConfigSource> overlay
    ) {
        if (overlay.isEmpty()) {
            if (!context.dryRun()) rewriteOldKeys(lampConfig);
            return ConfigLoadingUtil.loadAndParseTomlFromDiskAndDefaults(configurationFiles(home, lampConfig))
                    .map(config -> new AppliedConfiguration(config, Optional.empty()));
        }
        try {
            if (Files.isSymbolicLink(lampConfig))
                return Result.err(ProblemCatalogUtil.lampNotWritable(lampConfig, "is a symbolic link; edit its target directly"));

            boolean missing = Files.notExists(lampConfig);
            String base = missing ? TomlConfigFileWriterUtil.newLampFile() : Files.readString(lampConfig);
            Result<String> merged = ConfigLoadingUtil.mergeLampToml(ConfigSource.lamp(lampConfig, base), overlay.get());

            Tuple<ConfigSource> sources = configurationFiles(home, lampConfig)
                                                .retainIf(source -> source.kind() == ConfigSource.Kind.USER_GLOBAL);
            return merged
                    .flatMap(text ->
                        ConfigLoadingUtil.loadAndParseTomlFromDiskAndDefaults(sources.add(ConfigSource.lamp(lampConfig, text)))
                            .map(config ->
                                new AppliedConfiguration(
                                    config,
                                    missing || !base.equals(text)
                                            ? Optional.of(text)
                                            : Optional.empty()
                                )
                            )
                    );
        } catch (IOException e) {
            return Result.err(ProblemCatalogUtil.configUnparseable(lampConfig, ProblemCatalogUtil.reason(e)));
        }
    }

    /// The host environment variables passed to the agent's tools: only the names in
    /// [RuntimeEnvFileUtil#INHERITED_FROM_HOST]. A user who set `EDENAI_API_KEY` on the host
    /// does not have to set it again in the sandbox. The console says which were found, never their
    /// values.
    private static Association<String, String> inheritedFromHost(Machine machine, Context context) {
        Association<String, String> found = Association.between(String.class, String.class);
        Tuple<String> names = Tuple.of(String.class);
        for (String name : RuntimeEnvFileUtil.INHERITED_FROM_HOST) {
            Optional<String> value = machine.environmentVariable(name);
            if (value.isEmpty()) continue;
            found = found.put(name, value.get());
            names = names.add(name);
        }
        if (!names.isEmpty())
            context.sink().accept(
                    new LampEvent.Info("lamp", "the agent's tools will see " + String.join(", ", names)
                    + " from your environment (the value is never logged)")
            );
        return found;
    }

    /// The `[host_access]` settings in force. Checker instructions an application gave win over
    /// the file's, as `--model` does over `[model]`: it is the user picking in the application's
    /// own settings screen. A lamp that did not turn the feature on stays off, whatever an
    /// application puts in its environment.
    ///
    /// The model that judges is the file's `checker_model`, or else the one the agent answers
    /// with, which the session must then have been given: a gate with no model to ask stays shut.
    /// A lamp whose guards have no checker needs no model.
    private static Result<LampTomlConfig.HostAccess> hostAccessInForce(
            Machine machine, Context context, CliCommand.At start,
            LampTomlConfig.HostAccess configured
    ) {
        if (configured.checks() && configured.checkerModel().isBlank() && start.model().id().isEmpty())
            return Result.err(HostAccessProblems.noModelToJudgeWith());

        Optional<CliCommand.At.HostAccessGrant> given = start.hostAccess();
        if (given.isEmpty()) return Result.ok(configured);
        if (!configured.enabled()) {
            // Said, so that an application that gave instructions knows they guard nothing.
            context.sink().accept(new LampEvent.Warning(HostAccessProblems.grantIgnored()));
            return Result.ok(configured);
        }
        String variable = given.get().checkerInstructionsEnv();
        Optional<String> text = machine.environmentVariable(variable);
        if (text.isEmpty() || text.get().isBlank())
            return Result.err(ProblemCatalogUtil.usage(
                        "--checker-instructions-env " + variable + ": the variable is not set, or empty",
                        CliCommandParserUtil.usageOf("at")
                    ));

        if (text.get().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > PiSetupUtil.LONGEST_INSTRUCTIONS)
            return Result.err(ProblemCatalogUtil.usage(
                        "--checker-instructions-env " + variable + ": more than " +
                        PiSetupUtil.LONGEST_INSTRUCTIONS / 1024 + " KiB, far more than any useful instructions",
                        CliCommandParserUtil.usageOf("at")
                    ));

        return Result.ok(configured.withCheckerInstructions(text.get()));
    }

    /// Renders the per-session files. Separate from the skeleton because it needs the keys that
    /// the skeleton generated; see [LampPlanUtil#planSession].
    private static Result<Plan> planSessionFiles(
            Machine machine,
            Context context,
            LampLayout layout,
            LampTomlConfig config,
            SessionId session,
            DesktopRendererUtil.Decision gpu,
            Optional<Path> workspaceSource
    ) {
        if (context.dryRun())
            return LampPlanUtil.planSession(layout, "(generated client key)", "(generated host key)",
                    "(rendered per session)", "(rendered per session)", "(rendered per session)",
                    "(rendered per session)", "(the background task tools)",
                    config.schedule().enabled() ? Optional.of("(the scheduling tools)") : Optional.empty(),
                    config.hostAccess().enabled() ? Optional.of("(the host tools)") : Optional.empty(),
                    config.agentTools().subagents() ? Optional.of("(the subagent tool)") : Optional.empty(),
                    mcpFiles(config, true));

        Optional<String> clientKey = FilesystemUtil.readString(layout.clientKeyPub());
        Optional<String> hostKey = FilesystemUtil.readString(layout.hostKeyPub());
        if (clientKey.isEmpty() || hostKey.isEmpty())
            return Result.err(ProblemCatalogUtil.sshKeygenFailed(new LampProblem.Evidence.Command(
                    Tuple.of(String.class, "ssh-keygen"), 0,
                    "the generated public key could not be read back from " + layout.keysDir(),
                    Duration.ZERO
                )));

        Result<String> environment = RuntimeEnvFileUtil.render(
                RuntimeEnvFileUtil.variables(
                        config, layout, session,
                        gpu.renderer(), inheritedFromHost(machine, context)
                )
        );
        if (environment instanceof Result.Err<String>(Tuple<LampProblem> problems))
            return Result.err(problems);

        return LampPlanUtil.planSession(
                layout, clientKey.get(), hostKey.get(),
                ((Result.Ok<String>) environment).value(),
                RuntimeEnvFileUtil.renderAgentEnvironment(config.environment()),
                AgentGuideUtil.render(config, workspaceSource.isPresent()),
                AgentGitConfigUtil.render(gitAuthor(machine, context, config.git(), layout)),
                AgentGuideUtil.backgroundTools(),
                config.schedule().enabled()
                        ? Optional.of(AgentGuideUtil.scheduleTools())
                        : Optional.empty(),
                config.hostAccess().enabled()
                        ? Optional.of(AgentGuideUtil.hostAccessTools())
                        : Optional.empty(),
                config.agentTools().subagents()
                        ? Optional.of(AgentGuideUtil.subagentTools(config.agentTools().maxParallelSubagents()))
                        : Optional.empty(),
                mcpFiles(config, false)
        );
    }

    /// The pi extension and the opencode plugin for the lamp's MCP servers, or empty when it lists
    /// none; placeholders for a dry run.
    private static Optional<LampPlanUtil.McpFiles> mcpFiles(LampTomlConfig config, boolean dryRun) {
        if (config.mcpServers().isEmpty()) return Optional.empty();
        if (dryRun) return Optional.of(new LampPlanUtil.McpFiles("(the MCP servers for pi)", "(the MCP servers for opencode)"));
        return Optional.of(new LampPlanUtil.McpFiles(AgentGuideUtil.mcpServersForPi(config.mcpServers()),
                AgentGuideUtil.mcpServersForOpencode(config)));
    }

    /// The name and email the agent's commits carry, as `[git]` chooses, said on the console
    /// either way. Without one, git in the sandbox refuses to commit, so that is said too.
    private static Optional<AgentGitConfigUtil.Author> gitAuthor(
            Machine machine, Context context,
            LampTomlConfig.Git git, LampLayout layout
    ) {
        Optional<AgentGitConfigUtil.Author> author = switch (git.identity()) {
            case GENIE  -> Optional.of(AgentGitConfigUtil.genie(layout.agentId()));
            case CUSTOM -> Optional.of(new AgentGitConfigUtil.Author(git.name(), git.email()));
            case NONE   -> Optional.empty();
            case HOST   -> hostGitValue(machine, "user.name").flatMap(name ->
                           hostGitValue(machine, "user.email").map(email -> new AgentGitConfigUtil.Author(name, email)));
        };
        if (author.isPresent())
            context.sink().accept(new LampEvent.Info("lamp", "the agent's commits will carry " + author.get().name()
                    + " <" + author.get().email() + ">"
                    + (git.identity() == GitIdentity.HOST ? ", from your git configuration" : "")));
        else if (git.identity() == GitIdentity.HOST)
            context.sink().accept(new LampEvent.Info("lamp",
                    "your git configuration has no user.name and user.email, so the agent "
                    + "cannot commit; set them with `git config --global`, or set [git] in oillamp.toml"));
        else
            context.sink().accept(new LampEvent.Info("lamp",
                    "the agent has no git identity, as [git] in oillamp.toml says"));
        return author;
    }

    /// One value from the user's own git configuration, the one `git commit` uses outside any
    /// repository. `--global` so that a repository oillamp happens to be started from cannot
    /// lend its identity, and `--includes` because many people keep theirs in an included file.
    private static Optional<String> hostGitValue(Machine machine, String key) {
        Machine.Outcome outcome = machine.run(Machine.Command.of(
                "git", "config", "--global", "--includes", "--get", key));
        if (!outcome.succeeded()) return Optional.empty();
        String value = outcome.output().strip();
        return value.isEmpty() || value.contains("\n") ? Optional.empty() : Optional.of(value);
    }

    // ─── configuration ─────────────────────────────────────────────────────────────────────

    /// Retrofit, to be removed together with [OldConfigUpgradeUtil]: rewrites a lamp's
    /// `oillamp.toml` that still has keys an older oillamp wrote, such as `host_access.enabled` and
    /// `viewer.open_on_start`, in the keys that replaced them, and changes nothing else in it; see [OldConfigUpgradeUtil#upgradedText]. Silent, because the lamp
    /// does what it did before. A file that cannot be written is left as it is: it is converted
    /// as it is read, every time. Only the lamp's own file is rewritten, never the user's global
    /// `~/.config/oillamp/config.toml`, which other programs and the user's own notes may share.
    ///
    /// The file is read, converted and written only while this holds the lamp's lock, as every
    /// other change to the file is made. A late write of the old settings, converted, would
    /// otherwise undo a change `oillamp config <dir> apply` made in between, and a running session holds
    /// the lock anyway. When someone else holds it, the file is left for the next time. A
    /// directory with no `.oillamp` yet has no lock to take, and nothing that changes the file.
    ///
    /// A file with nothing to convert, as almost every one is, is left without taking the lock.
    /// Every command that reads the lamp's configuration comes here, such as `oillamp history`
    /// and `oillamp config <dir> show-effective`, and an application runs them while it starts the lamp: holding the
    /// lock for them, however briefly, refused that start as a busy lamp.
    static void upgradeLampFile(Path lampConfig) {
        Path root = lampConfig.toAbsolutePath().getParent();
        if (root == null) return;
        if (FilesystemUtil.readString(lampConfig).flatMap(OldConfigUpgradeUtil::upgradedText).isEmpty()) return;
        Optional<LampLock> lock = Optional.empty();
        try {
            if (FilesystemUtil.exists(LampLayout.stateDirOf(root))) {
                lock = LampLock.tryAcquire(LampLayout.lockFileOf(root));
                if (lock.isEmpty()) return;
            }
            rewriteOldKeys(lampConfig);
        } catch (IOException unwritable) {
            // Converted as it is read instead; see ConfigLoadingUtil.load.
        } finally {
            if (lock.isPresent()) {
                try {
                    lock.get().close();
                } catch (IOException ignored) {
                    // The kernel releases it when this process ends.
                }
            }
        }
    }

    /// Leaves a symbolic link alone: writing would replace the link with a file of the lamp's own,
    /// and later changes to the file it points to would no longer reach the lamp.
    private static void rewriteOldKeys(Path lampConfig) {
        if (Files.isSymbolicLink(lampConfig)) return;
        try {
            Optional<String> upgraded = FilesystemUtil.readString(lampConfig).flatMap(OldConfigUpgradeUtil::upgradedText);
            if (upgraded.isPresent())
                FilesystemUtil.writeFile(lampConfig, upgraded.get(), PosixMode.PRIVATE_FILE);
        } catch (IOException unwritable) {
            // Converted as it is read instead.
        }
    }

    /// The configuration files that apply to a lamp, in the order they are merged: the user's
    /// global `~/.config/oillamp/config.toml`, then the lamp's own `oillamp.toml`. Files that do
    /// not exist are left out. Every command that reads a lamp's configuration uses this, so
    /// that `config check` judges the same configuration `at` uses.
    static Tuple<ConfigSource> configurationFiles(Path home, Path lampConfig) {
        Tuple<ConfigSource> sources = Tuple.of(ConfigSource.class);
        Path global = home.resolve(".config").resolve("oillamp").resolve("config.toml");
        Optional<String> globalText = FilesystemUtil.readString(global);
        if (globalText.isPresent())
            sources = sources.add(ConfigSource.userGlobal(global, globalText.get()));
        Optional<String> lampText = FilesystemUtil.readString(lampConfig);
        if (lampText.isPresent())
            sources = sources.add(ConfigSource.lamp(lampConfig, lampText.get()));
        return sources;
    }

    /// `servers`, each with the variable that holds the token an application gave for it with
    /// `--mcp-token-env`, where it gave one, in place of the variable its `bearer_token_env` names.
    /// A token for a server the lamp does not have is warned about and not used.
    private static Tuple<McpServer> withApplicationTokens(Context context, CliCommand.At start, Tuple<McpServer> servers) {
        for (var token : start.mcpTokens())
            if (!servers.any(listed -> listed.name().equals(token.first())))
                context.sink().accept(new LampEvent.Warning(ProblemCatalogUtil.mcpTokenForNoServer(token.first(), servers)));
        return servers.mapTo(McpServer.class, server -> start.mcpTokens().get(server.name())
                .map(token -> new McpServer(server.name(), server.url(), token.variable(), server.description()))
                .orElse(server));
    }

    private static void describeConfiguration(Context context, LampTomlConfig config) {
        StringBuilder summary = new StringBuilder("config valid — network: default ")
                .append(config.network().defaultDecision() == Decision.ALLOW ? "allow" : "deny")
                .append(", ").append(config.network().rules().size())
                .append(config.network().rules().size() == 1 ? " rule" : " rules");
        if (config.forwards().isEmpty()) {
            summary.append(", no forwards");
        } else {
            summary.append(", ").append(config.forwards().size())
                   .append(config.forwards().size() == 1 ? " forward (" : " forwards (");
            boolean first = true;
            for (Forward forward : config.forwards()) {
                summary.append(first ? "" : ", ").append(forward.name()).append(" → ").append(forward.target());
                first = false;
            }
            summary.append(')');
        }
        context.sink().accept(new LampEvent.Ok("lamp", summary.toString()));
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /// The socket directories are attached to the container and one is handed to the infra user.
    /// Each must be a real directory: a link would carry both to wherever it points.
    ///
    /// Older versions attached their shared parent, which the agent owns, so the agent could
    /// replace one with a link to any directory of the user's. Such a lamp is refused.
    private static Optional<LampProblem> aSocketDirectoryReplacedByALink(LampLayout layout) {
        for (Path directory : Tuple.of(Path.class, layout.socketsDir(), layout.hostSocketsDir(),
                                                   layout.agentSocketsDir(), layout.infraSocketsDir())) {
            if (!Files.isSymbolicLink(directory)) continue;
            String target;
            try {
                target = Files.readSymbolicLink(directory).toString();
            } catch (IOException e) {
                target = "somewhere that cannot be read (" + ProblemCatalogUtil.reason(e) + ")";
            }
            return Optional.of(ProblemCatalogUtil.lampSocketDirReplaced(directory, target));
        }
        return Optional.empty();
    }

    /// Makes the path absolute and resolves symlinks _before_ validation, so a link
    /// pointing into a system directory cannot get past the refusal in [LampLocationUtil].
    ///
    /// Every command that names a lamp uses this, so a lamp reached through a link is the same
    /// lamp to all of them. `at` labels the container with this path, and `remove` looks for
    /// the container by that label.
    static Path resolve(Machine machine, Path requested) {
        Path absolute = (requested.isAbsolute()
                ? requested
                : machine.environmentVariable("PWD").map(Path::of).orElse(Path.of(""))
                        .resolve(requested)).toAbsolutePath();
        // A link whose target does not exist yet, as after `ln -s /mnt/big/x ~/lamps/x`: the user
        // means the lamp to be made where it points, so follow it by hand.
        for (int hops = 0; hops < 40 && Files.isSymbolicLink(absolute) && !Files.exists(absolute); hops++) {
            try {
                absolute = absolute.resolveSibling(Files.readSymbolicLink(absolute));
            } catch (IOException unreadable) {
                break;
            }
        }
        try {
            if (Files.exists(absolute))
                return absolute.toRealPath().normalize();
            // Not there yet: resolve what does exist, so a link further up the path counts too.
            Path parent = absolute.normalize().getParent();
            Path name = absolute.normalize().getFileName();
            if (parent != null && name != null && Files.exists(parent))
                return parent.toRealPath().resolve(name);
            return absolute.normalize();
        } catch (IOException e) {
            return absolute.normalize();
        }
    }

}
