package dev.oillamp;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;

import dev.cli.LampProblem;

import sprouts.Tuple;

/// Plans the lamp phase: turning a directory into a working lamp. Also plans `oillamp remove`
/// and `oillamp recordings --prune`.
///
/// The lamp is planned in two passes, because the second needs the result of the first: the SSH
/// keys must exist before `authorized_keys` and `known_hosts` can contain them.
/// [LampDirSetupUtil] runs [#planSkeleton], reads the new public keys, then runs
/// [#planSession]. The alternative, a step that computes its content while running, would
/// mean a dry run could not show that content.
///
/// The ownership of the lamp's directories is decided here. The recordings directory and the
/// infra socket directory are given to container uid 1001, so the agent (uid 1000) can read its
/// recordings but cannot change them.
final class LampPlanUtil {

    private LampPlanUtil() {}

    /// The container's infra user, which owns everything the agent must not be able to change.
    static final int INFRA_UID = 1001;
    static final int INFRA_GID = 1001;
    /// The container's agent user: the host user, mapped to this uid by `--userns=keep-id`.
    static final int AGENT_UID = 1000;

    /// Everything the lamp phase needs to know, gathered by [LampDirSetupUtil].
    ///
    /// @param state              what is at the lamp path
    /// @param newAgentId         a freshly generated id, used only if the lamp does not exist yet
    /// @param initRequested      the user passed `--init`, accepting a non-empty directory
    /// @param leftoverContainer  a container left by a previous session that crashed
    /// @param sessionMetaExists  a stale `session.json` from a crashed session
    /// @param initialToml        the text to write if `oillamp.toml` does not exist, or empty when
    ///                          the command writes it after acquiring the lamp lock
    record Inputs(
        LampState state,
        LampLayout layout,
        LampTomlConfig config,
        SessionId session,
        AgentId newAgentId,
        Instant now,
        String oillampVersion,
        Tuple<RecordingFile> recordings,
        Optional<ContainerName> leftoverContainer,
        boolean sessionMetaExists,
        boolean initRequested,
        Optional<String> initialToml
    ) {}

    static Optional<LampProblem> setupProblem(LampState state, boolean initRequested) {
        return switch (state) {
            case LampState.Foreign foreign -> initRequested
                    ? Optional.<LampProblem>empty()
                    : Optional.of(ProblemCatalogUtil.lampNotEmpty(foreign.root(), foreign.sampleEntries()));
            case LampState.Unreadable unreadable ->
                    Optional.of(ProblemCatalogUtil.lampNotWritable(unreadable.root(), unreadable.reason()));
            case LampState.Existing existing ->
                    existing.meta().schemaVersion() > LampMeta.CURRENT_SCHEMA_VERSION
                        ? Optional.of(ProblemCatalogUtil.lampNewerSchema(existing.root(),
                                existing.meta().schemaVersion(), LampMeta.CURRENT_SCHEMA_VERSION))
                        : Optional.<LampProblem>empty();
            case LampState.Missing ignored -> Optional.<LampProblem>empty();
            case LampState.Empty ignored   -> Optional.<LampProblem>empty();
        };
    }

    /// Creates or repairs the lamp's directories, identity, keys and runtime directory.
    ///
    /// Every file the user or the agent may have edited is written with
    /// [Step.WritePolicy#IF_ABSENT], so running `oillamp at` again never overwrites an
    /// edited `oillamp.toml` or anything in the agent's home.
    static Result<Plan> planSkeleton(Inputs inputs) {
        LampLayout layout = inputs.layout();
        Optional<LampProblem> refusal = setupProblem(inputs.state(), inputs.initRequested());
        if (refusal.isPresent()) return Result.err(refusal.get());

        Tuple<LampProblem> warnings = Tuple.of(LampProblem.class);
        Tuple<Step> steps = Tuple.of(Step.class);

        // ── clean up after a session that crashed without shutting down ────────────────────
        if (inputs.leftoverContainer().isPresent()) {
            steps = steps.add(new Step.RemoveContainer(inputs.leftoverContainer().get(),
                    "left over from a session that did not shut down"));
            warnings = warnings.add(ProblemCatalogUtil.lockRecovered(layout.root(),
                    "the container " + inputs.leftoverContainer().get() + " was still running"));
        }
        if (inputs.sessionMetaExists()) {
            steps = steps.add(new Step.RemovePath(layout.sessionMeta(), "stale session state"));
            if (inputs.leftoverContainer().isEmpty())
                warnings = warnings.add(ProblemCatalogUtil.lockRecovered(layout.root(),
                        "a session.json was left behind by a previous run"));
        }

        // ── the user's layer ───────────────────────────────────────────────────────────────
        steps = steps.add(new Step.CreateDirectory(layout.root(), PosixMode.PUBLIC_DIR));
        if (inputs.initialToml().isPresent())
            steps = steps.add(new Step.WriteFile(layout.config(), inputs.initialToml().get(),
                     PosixMode.PRIVATE_FILE, Step.WritePolicy.IF_ABSENT));
        steps = steps.add(new Step.WriteFile(layout.readme(), GeneratedFileTextUtil.readme(layout),
                PosixMode.PUBLIC_FILE, Step.WritePolicy.IF_ABSENT));

        // ── the state layer, mode 0700 so no other host user reaches the sockets inside ────
        steps = steps.add(new Step.CreateDirectory(layout.stateDir(), PosixMode.PRIVATE_DIR));
        LampMeta fresh = LampMeta.createdNow(inputs.newAgentId(), inputs.now(), inputs.oillampVersion());
        LampMeta meta = switch (inputs.state()) {
            case LampState.Existing existing  -> existing.meta().usedAt(inputs.now());
            case LampState.Missing ignored    -> fresh;
            case LampState.Empty ignored      -> fresh;
            case LampState.Foreign ignored    -> fresh;
            case LampState.Unreadable ignored -> fresh;
        };
        steps = steps.add(new Step.WriteLampMeta(layout.lampMeta(), meta));

        steps = steps.add(new Step.CreateDirectory(layout.keysDir(), PosixMode.PRIVATE_DIR));
        steps = steps.add(new Step.GenerateSshKey(layout.clientKey(),
                "oillamp-" + layout.agentId().value() + "-client"));
        steps = steps.add(new Step.GenerateSshKey(layout.hostKey(),
                "oillamp-" + layout.agentId().value() + "-host"));

        steps = steps.add(new Step.CreateDirectory(layout.sessionDir(), PosixMode.PUBLIC_DIR));
        steps = steps.add(new Step.CreateDirectory(layout.imageDir(), PosixMode.PUBLIC_DIR));
        steps = steps.add(new Step.CreateDirectory(layout.logsDir(), PosixMode.PUBLIC_DIR));

        // ── sockets: host/ and agent/ belong to the user, infra/ to the infra user ─────────
        steps = steps.add(new Step.CreateDirectory(layout.socketsDir(), PosixMode.PUBLIC_DIR));
        steps = steps.add(new Step.CreateDirectory(layout.hostSocketsDir(), PosixMode.PUBLIC_DIR));
        steps = steps.add(new Step.CreateDirectory(layout.agentSocketsDir(), PosixMode.PUBLIC_DIR));
        steps = steps.add(new Step.CreateDirectory(layout.infraSocketsDir(), PosixMode.PUBLIC_DIR));
        // wayvnc runs as the container's infra user and creates vnc.sock here.
        steps = steps.add(new Step.ChownForContainer(layout.infraSocketsDir(),
                INFRA_UID, INFRA_GID, PosixMode.PUBLIC_DIR));

        // ── recordings: writable only by the infra user, so the agent cannot change them ───
        steps = steps.add(new Step.CreateDirectory(layout.recordingsDir(), PosixMode.PUBLIC_DIR));
        steps = steps.add(new Step.ChownForContainer(layout.recordingsDir(),
                INFRA_UID, INFRA_GID, PosixMode.PUBLIC_DIR));

        Tuple<RecordingFile> doomed = RecordingRetentionUtil.select(inputs.recordings(),
                inputs.config().recording(), inputs.now());
        if (!doomed.isEmpty()) {
            Tuple<Path> paths = Tuple.of(Path.class);
            for (RecordingFile file : doomed) paths = paths.add(file.path());
            steps = steps.add(new Step.DeleteContainerOwnedFiles(paths,
                    "beyond the configured retention of " + inputs.config().recording().maxAgeDays()
                  + " days / " + inputs.config().recording().maxTotalGb() + " GB"));
        }

        // ── the agent directory: created once, never overwritten afterwards ────────────────
        steps = steps.add(new Step.CreateDirectory(layout.agentDir(), PosixMode.PUBLIC_DIR));
        steps = steps.add(new Step.CreateDirectory(layout.workspace(), PosixMode.PUBLIC_DIR));
        steps = steps.add(new Step.CreateDirectory(layout.libs(), PosixMode.PUBLIC_DIR));
        steps = steps.add(new Step.CreateDirectory(layout.screenshots(), PosixMode.PUBLIC_DIR));
        // The agent's own place, `~/.genie`, made in a lamp from before it existed too, on its next
        // start. The agent has had its home to itself by then, so never through a link.
        steps = steps.add(new Step.CreateDirectoryInAgentHome(layout.agentDir(), layout.genieKnowledge(),
                "the agent has no ~/.genie/knowledge for its knowledge base until it makes one"));
        steps = steps.add(new Step.CreateDirectoryInAgentHome(layout.agentDir(), layout.genieSkills(),
                "the agent has no ~/.genie/skills for its skills until it makes one"));
        steps = steps.add(new Step.CreateDirectoryInAgentHome(layout.agentDir(), layout.genieWorktrees(),
                "the agent has no ~/.genie/worktrees for its worktrees until it makes one"));
        // Written once and then left to the agent. Without it, `ssh <lamp> 'some command'` runs in
        // a shell that has read no profile, so it has no proxy settings, display or `sdk`.
        steps = steps.add(new Step.WriteFile(layout.agentBashrc(), GeneratedFileTextUtil.agentBashrc(),
                PosixMode.PUBLIC_FILE, Step.WritePolicy.IF_ABSENT));

        // ── the short runtime directory, so socket paths stay under the 107-byte limit ─────
        steps = steps.add(new Step.CreateDirectory(layout.runtimeDir(), PosixMode.PRIVATE_DIR));
        steps = steps.add(new Step.CreateDirectory(layout.runDir(), PosixMode.PRIVATE_DIR));
        steps = steps.add(new Step.CreateSymlink(layout.shortSockets(), layout.socketsDir()));

        return Result.ok(Plan.of(steps), warnings);
    }

    /// What `oillamp remove` found in a lamp directory.
    ///
    /// This is what is actually on disk, not derived from the lamp's identity, because the most
    /// common reason to run `remove` is that `rm -rf` already deleted `lamp.json`
    /// before failing. `agentDirs` is usually one directory, sometimes none, and more than one
    /// if a lamp directory was copied.
    ///
    /// @param agentId    empty when the lamp's identity is gone
    /// @param runtimeDir empty when the lamp's identity is gone, since the runtime directory is
    ///                   named after it
    record Removal(Path root, Tuple<Path> agentDirs, Optional<AgentId> agentId, Optional<Path> runtimeDir) {}

    /// The plan for `oillamp recordings --prune`: delete the recordings [RecordingRetentionUtil]
    /// selected. It is the same decision the next session start would make, done now.
    static Plan planPrune(Tuple<RecordingFile> doomed, LampTomlConfig.Recording policy) {
        if (doomed.isEmpty()) return Plan.of(Tuple.of(Step.class));
        Tuple<Path> paths = Tuple.of(Path.class);
        for (RecordingFile file : doomed) paths = paths.add(file.path());
        return Plan.of(Tuple.of(Step.class,
                new Step.DeleteContainerOwnedFiles(paths,
                        "beyond the configured retention of " + policy.maxAgeDays()
                      + " days / " + policy.maxTotalGb() + " GB")));
    }

    /// Everything `oillamp remove` deletes, in the order it deletes it.
    ///
    /// Only what oillamp created is removed. The user may keep their own files beside
    /// `oillamp.toml`, so the lamp directory itself is only removed if it ends up empty
    /// (`CommandExecutionUtil.remove` does that).
    ///
    /// The agent's home goes last. If the state directory cannot be fully deleted, for example
    /// because podman is missing, the run stops there, with the agent's work still intact.
    static Plan planRemoval(Removal found) {
        Tuple<Step> steps = Tuple.of(Step.class);
        if (found.runtimeDir().isPresent())
            steps = steps.add(new Step.RemoveTree(found.runtimeDir().get(),
                    "the session's sockets and the symlink into the lamp"));
        steps = steps.add(new Step.RemoveTree(LampLayout.stateDirOf(found.root()),
                "oillamp's own state: identity, keys, logs, recordings and sockets"));
        steps = steps.add(new Step.RemovePath(LampLayout.configOf(found.root()),
                "the lamp's configuration"));
        steps = steps.add(new Step.RemovePath(LampLayout.readmeOf(found.root()),
                "the note describing this directory"));
        for (Path agentDir : found.agentDirs())
            steps = steps.add(new Step.RemoveTree(agentDir,
                    "the agent's home, and everything it did here"));
        return Plan.of(steps);
    }

    /// What gives the harnesses the lamp's MCP servers: the text of the pi extension and of the
    /// opencode plugin.
    record McpFiles(String pi, String opencode) {}

    /// Plans the per-session files under `.oillamp/session/`, which are mounted read-only
    /// into the container at `/oillamp/session`.
    ///
    /// @param clientPublicKey the generated client public key, so sshd will accept our connection
    /// @param hostPublicKey   the generated host public key, pinned so the user is never prompted
    /// @param runtimeEnv      the contents of `runtime.env`
    /// @param environment     the contents of `environment.env`, the lamp's `[environment]`
    ///                        variables, which only the agent's shells read
    /// @param agentGuide      the guide the agent reads as `~/AGENTS.md`
    /// @param gitConfig       the agent's git identity, see [AgentGitConfigUtil]
    /// @param backgroundTools the pi extension with the agent's background task tools
    /// @param scheduleTools   the pi extension with the agent's scheduling tools, or empty when
    ///                        the schedule is off and the agent should have none
    /// @param hostAccessTools the pi extension with the agent's host tools, or empty when host
    ///                        access is off and the agent should have none
    /// @param subagentTools   the pi extension with the agent's `spawn_agents` tool, or empty when
    ///                        `agent_tools.max_parallel_subagents` is 0 and the agent should have none
    /// @param mcpServers      the pi extension and the opencode plugin that give the harnesses the
    ///                        lamp's MCP servers, or empty when the lamp lists none
    static Result<Plan> planSession(LampLayout layout,
                                    String clientPublicKey,
                                    String hostPublicKey,
                                    String runtimeEnv,
                                    String environment,
                                    String agentGuide,
                                    String gitConfig,
                                    String backgroundTools,
                                    Optional<String> scheduleTools,
                                    Optional<String> hostAccessTools,
                                    Optional<String> subagentTools,
                                    Optional<McpFiles> mcpServers) {
        Tuple<Step> steps = Tuple.of(Step.class);
        steps = steps.add(new Step.WriteFile(layout.runtimeEnvFile(), runtimeEnv, PosixMode.PUBLIC_FILE, Step.WritePolicy.ALWAYS));
        // Always written, even empty, so that variables a lamp no longer sets are gone.
        steps = steps.add(new Step.WriteFile(layout.environmentFile(), environment,
                PosixMode.PUBLIC_FILE, Step.WritePolicy.ALWAYS));
        steps = steps.add(new Step.WriteFile(layout.authorizedKeys(), clientPublicKey.trim() + "\n",
                PosixMode.PUBLIC_FILE, Step.WritePolicy.ALWAYS));
        // sshd requires its host key to be private (0600). Container uid 1000 is this user, so it can read the copy.
        steps = steps.add(new Step.CopyFile(layout.hostKey(), layout.sshdHostKey(), PosixMode.PRIVATE_FILE));
        steps = steps.add(new Step.WriteFile(layout.agentGuide(), agentGuide,
                PosixMode.PUBLIC_FILE, Step.WritePolicy.ALWAYS));
        // The same text as ~/AGENTS.md, where the login banner says to look. A real file rather
        // than a symlink to /oillamp/session, which would be a broken link on the host. Rewritten
        // every session because it describes this session's configuration.
        steps = steps.add(new Step.WriteFile(layout.agentsMd(), agentGuide,
                PosixMode.PUBLIC_FILE, Step.WritePolicy.ALWAYS));

        steps = steps.add(new Step.WriteFile(layout.gitConfig(), gitConfig,
                PosixMode.PUBLIC_FILE, Step.WritePolicy.ALWAYS));
        // How the session moves within a conversation, for a question asked after an earlier
        // entry. Always there, since any lamp can be asked.
        steps = steps.add(new Step.WriteIntoAgentHome(layout.agentDir(), layout.conversationTools(),
                AgentGuideUtil.conversationTools(),
                "a question asked after an earlier entry of a conversation cannot be placed there"));
        // Always there: the agent needs a way to start work that outlives its turn.
        steps = steps.add(new Step.WriteIntoAgentHome(layout.agentDir(), layout.backgroundTools(), backgroundTools,
                "the agent cannot start background tasks in this session"));
        // Rewritten every session, like the guide, so that it always matches this oillamp. The
        // agent could change it, but it only asks the host, which decides.
        steps = steps.add(scheduleTools.<Step>map(tools -> new Step.WriteIntoAgentHome(layout.agentDir(),
                        layout.scheduleTools(), tools, "the agent has no scheduling tools in this session"))
                .orElseGet(() -> new Step.RemoveFromAgentHome(layout.agentDir(), layout.scheduleTools(),
                        "the schedule is off, so the agent has no scheduling tools")));
        // The host tools follow the same rule: the extension is there exactly when the way out
        // is, so an agent in a lamp without host access never sees a tool that would refuse it.
        steps = steps.add(hostAccessTools.<Step>map(tools -> new Step.WriteIntoAgentHome(layout.agentDir(),
                        layout.hostAccessTools(), tools, "the agent has no tools for reaching the host in this session"))
                .orElseGet(() -> new Step.RemoveFromAgentHome(layout.agentDir(), layout.hostAccessTools(),
                        "host access is off, so the agent has no tools for reaching the host")));
        // The subagents too: rewritten every session with this lamp's limit, removed when it is 0.
        steps = steps.add(subagentTools.<Step>map(tools -> new Step.WriteIntoAgentHome(layout.agentDir(),
                        layout.subagentTools(), tools, "the agent cannot start subagents in this session"))
                .orElseGet(() -> new Step.RemoveFromAgentHome(layout.agentDir(), layout.subagentTools(),
                        "agent_tools.max_parallel_subagents is 0, so the agent cannot start subagents")));

        // The lamp's MCP servers, for each harness in its own way: a pi extension and an opencode
        // plugin, both rewritten every session from oillamp.toml and removed when it lists none,
        // so a server taken out of the file is gone from both harnesses at the next start. Neither
        // file overrides a server of the same name that the user or the agent configured
        // themselves, and oillamp writes no other configuration file of either harness.
        steps = steps.add(mcpServers.<Step>map(files -> new Step.WriteIntoAgentHome(layout.agentDir(),
                        layout.piMcpServers(), files.pi(), "pi has no MCP servers from oillamp.toml in this session"))
                .orElseGet(() -> new Step.RemoveFromAgentHome(layout.agentDir(), layout.piMcpServers(),
                        "oillamp.toml lists no MCP servers, so pi gets none from oillamp")));
        steps = steps.add(mcpServers.<Step>map(files -> new Step.WriteIntoAgentHome(layout.agentDir(),
                        layout.opencodeMcpServers(), files.opencode(),
                        "opencode has no MCP servers from oillamp.toml in this session"))
                .orElseGet(() -> new Step.RemoveFromAgentHome(layout.agentDir(), layout.opencodeMcpServers(),
                        "oillamp.toml lists no MCP servers, so opencode gets none from oillamp")));

        steps = steps.add(new Step.WriteFile(layout.sshConfig(), SandboxSshUtil.renderClientConfig(layout),
                PosixMode.PRIVATE_FILE, Step.WritePolicy.ALWAYS));
        steps = steps.add(new Step.WriteFile(layout.knownHosts(), SandboxSshUtil.renderKnownHosts(layout, hostPublicKey),
                PosixMode.PUBLIC_FILE, Step.WritePolicy.ALWAYS));

        return Result.ok(Plan.of(steps));
    }
}
