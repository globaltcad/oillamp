package dev.oillamp;

import java.nio.file.Path;

/// Every path belonging to a lamp, computed from the lamp's root directory, its [AgentId] and
/// the host's runtime directory (`$XDG_RUNTIME_DIR`). The layout is described in
/// `docs/ARCHITECTURE.md`, "The lamp directory on disk".
///
/// Build lamp paths with these methods rather than by joining strings. Keeping them in one place
/// keeps the two layers apart: the agent's world is [#agentDir()], and the keys, logs,
/// recordings and the network policy are beside it, out of the agent's reach.
///
/// The paths fall into two places with different lifetimes:
///
/// - **The lamp**, under [#root()]: on disk until `oillamp remove`. [#agentDir()] is mounted as
///   `/home/agent`; of the state directory, only [#sessionDir()], the three socket directories
///   and [#recordingsDir()] are mounted, each on its own.
/// - **The runtime directory**, [#runtimeDir()], `$XDG_RUNTIME_DIR/oillamp/<agent id>/`,
///   usually under `/run/user/<uid>`: in memory, emptied at reboot and made again by the lamp
///   phase at every start. It holds [#runDir()], with the host-only sockets
///   ([#controlSocket()] and the two SSH relay sockets), which are outside the lamp so that
///   nothing mounted into the container can reach them. And it holds [#shortSockets()], a symlink
///   to [#socketsDir()] in the lamp.
///
/// The host addresses every socket through the runtime directory, never through the lamp,
/// because Unix socket paths are limited to 107 bytes and lamp paths can be longer. That is why
/// [#vncSocket()], [#agentSshSocket()] and [#proxySocket()] start with [#shortSockets()], although
/// the files are in the lamp.
record LampLayout(Path root, AgentId agentId, Path xdgRuntimeDir) {

    LampLayout {
        if (!root.isAbsolute())
            throw new IllegalArgumentException("A lamp layout needs an absolute root, got: " + root);
        if (!xdgRuntimeDir.isAbsolute())
            throw new IllegalArgumentException("XDG_RUNTIME_DIR must be absolute, got: " + xdgRuntimeDir);
    }

    /// Paths that do not depend on the agent id, so they can be found from the root alone.
    ///
    /// `oillamp remove` needs them for a lamp someone already tried to delete with
    /// `rm -rf`: that removes `lamp.json`, so the agent id is lost, and then stops at the
    /// files it has no permission to delete.
    static Path stateDirOf(Path root) { return root.resolve(".oillamp"); }
    static Path configOf(Path root)   { return root.resolve("oillamp.toml"); }
    /// The lock a session holds while it runs, and a command while it changes the lamp.
    static Path lockFileOf(Path root) { return stateDirOf(root).resolve("lock"); }
    static Path readmeOf(Path root)   { return root.resolve("README.txt"); }
    /// The prefix of every agent directory's name, so it can be found in a lamp without `lamp.json`.
    static final String AGENT_DIR_PREFIX = "agent-lamp-";

    /// The lamp's human name — the directory name the user thinks in.
    String name() {
        Path fileName = root.getFileName();
        return fileName == null ? root.toString() : fileName.toString();
    }

    // ─── the user's layer ──────────────────────────────────────────────────────────────────

    /// The configuration file. It is outside the agent directory so the agent cannot change its own policy.
    Path config()        { return configOf(root); }
    Path readme()        { return readmeOf(root); }

    // ─── the state directory (mode 0700; only some parts are mounted into the container) ──

    Path stateDir()      { return stateDirOf(root); }
    Path lampMeta()      { return stateDir().resolve("lamp.json"); }
    Path lockFile()      { return lockFileOf(root); }
    Path sessionMeta()   { return stateDir().resolve("session.json"); }
    Path workspaceSourceFile() { return stateDir().resolve("workspace-source"); }
    /// When each run of the agent's own jobs began, over the last day, for
    /// `schedule.max_agent_runs_per_day`. Not in the snapshots: a run costs model tokens whatever
    /// the lamp is brought back to, and whether a snapshot was saved after it or not.
    Path agentRuns()     { return stateDir().resolve("agent-runs"); }
    /// The jobs that run once and have, one per line. Outside the snapshots, so that a restore,
    /// which can bring such a job back, does not make it run a second time.
    Path oneTimeRuns()   { return stateDir().resolve("one-time-runs"); }

    /// Where a program puts what it attaches to a prompt from memory, until the session has copied it
    /// (`InternalAttachmentHandoverUtil` in `dev.lamp`). Never mounted into the container.
    Path handoverDir()   { return stateDir().resolve("handover"); }

    Path keysDir()       { return stateDir().resolve("keys"); }
    Path clientKey()     { return keysDir().resolve("client_ed25519"); }
    Path clientKeyPub()  { return keysDir().resolve("client_ed25519.pub"); }
    Path hostKey()       { return keysDir().resolve("host_ed25519"); }
    Path hostKeyPub()    { return keysDir().resolve("host_ed25519.pub"); }
    /// The lamp's identity for AG-UI with `serve = "anywhere"`: PKCS#8, mode 0600.
    Path aguiKey()       { return keysDir().resolve("agui_ed25519"); }
    /// The public half of [#aguiKey()]: X.509.
    Path aguiKeyPub()    { return keysDir().resolve("agui_ed25519.pub"); }

    Path sshConfig()     { return stateDir().resolve("ssh_config"); }
    Path knownHosts()    { return stateDir().resolve("known_hosts"); }

    /// Rendered fresh each session and mounted read-only at `/oillamp/session`.
    Path sessionDir()       { return stateDir().resolve("session"); }
    Path runtimeEnvFile()   { return sessionDir().resolve("runtime.env"); }
    /// The lamp's `[environment]` variables, which only the agent's shells read.
    Path environmentFile()  { return sessionDir().resolve("environment.env"); }
    Path authorizedKeys()   { return sessionDir().resolve("authorized_keys"); }
    Path sshdHostKey()      { return sessionDir().resolve("ssh_host_ed25519_key"); }
    Path agentGuide()       { return sessionDir().resolve("agent-guide.md"); }
    Path gitConfig()        { return sessionDir().resolve("gitconfig"); }
    /// The skills pulled from the lamp's `[[skills]]` repositories, filled anew at each start. The
    /// harnesses read them at [SkillPullUtil#IN_SANDBOX].
    Path pulledSkills()     { return sessionDir().resolve("skills"); }
    /// The `[[skills]]` repositories as they were last pulled. Never attached to the sandbox.
    Path skillRepositories() { return stateDir().resolve("skill-repositories"); }

    Path imageDir()      { return stateDir().resolve("image"); }
    Path imageContext()  { return imageDir().resolve("context"); }
    /// Successful tool refresh revision; host-only, committed after the new image is built.
    Path toolRevision()  { return imageDir().resolve("tools-revision"); }

    /// `host/` and `agent/` belong to the user, `infra/` to the infra user. Each of the three is
    /// mounted on its own under `/oillamp/sockets`; this parent is never mounted, because the
    /// agent runs as the user who owns it and could rearrange what is inside.
    Path socketsDir()       { return stateDir().resolve("sockets"); }
    Path hostSocketsDir()   { return socketsDir().resolve("host"); }
    Path infraSocketsDir()  { return socketsDir().resolve("infra"); }
    Path agentSocketsDir()  { return socketsDir().resolve("agent"); }
    Path readyFile()        { return infraSocketsDir().resolve("ready.json"); }

    Path recordingsDir() { return stateDir().resolve("recordings"); }
    Path recording(SessionId session) { return recordingsDir().resolve(session.value() + ".mkv"); }

    /// The lamp's history: a git repository of snapshots of the agent directory and
    /// `oillamp.toml`. Never mounted into the container, so the agent cannot rewrite its past.
    Path historyDir()    { return stateDir().resolve("history"); }
    /// Held while a save or a restore runs, so that two never write the history at once.
    Path historyLock()   { return stateDir().resolve("history.lock"); }
    /// Held shared while the history is read, and alone only while a prune deletes what no
    /// snapshot kept needs, so that no read finds a file gone halfway through.
    Path historyReadLock() { return stateDir().resolve("history-read.lock"); }

    /// The lamp's schedule: the jobs that wake the agent while a session runs. Never mounted
    /// into the container; the agent asks the session to change it.
    Path scheduleFile()  { return stateDir().resolve("schedule.json"); }
    /// Which version of the lamp's history its conversations are from: written anew whenever a
    /// restore, a reset or a switch brings back another state of them. Read by `dev.lamp` for the
    /// revision of a conversation head, which is why it is outside the snapshots.
    Path historyVersion() { return stateDir().resolve("history-version"); }
    /// Held for the moment a change to the schedule takes.
    Path scheduleLock()  { return stateDir().resolve("schedule.lock"); }

    Path logsDir()       { return stateDir().resolve("logs"); }
    Path sessionLog(SessionId s)   { return logsDir().resolve("oillamp-" + s.value() + ".log"); }
    Path containerLog(SessionId s) { return logsDir().resolve("container-" + s.value() + ".log"); }
    Path networkLog(SessionId s)   { return logsDir().resolve("network-" + s.value() + ".jsonl"); }

    // ─── the agent directory (mounted into the container as /home/agent) ───────────────────

    Path agentDir()   { return root.resolve(AGENT_DIR_PREFIX + agentId.value()); }
    Path workspace()  { return agentDir().resolve(WorkspaceMount.RELATIVE); }
    Path libs()       { return agentDir().resolve("libs"); }
    Path screenshots(){ return agentDir().resolve("screenshots"); }
    Path agentsMd()   { return agentDir().resolve("AGENTS.md"); }
    /// The agent's own place, `~/.genie`, for what it keeps for itself rather than for the user:
    /// its handover notes, its knowledge base, its skills and its git worktrees. It keeps
    /// `~/workspace` for the work it shares with the user.
    Path genieDir()   { return agentDir().resolve(".genie"); }
    /// The agent's notes for its next run, and the root index of its knowledge base.
    Path handover()   { return genieDir().resolve("HANDOVER.md"); }
    /// The agent's knowledge base: directories of Markdown files it writes and maintains.
    Path genieKnowledge() { return genieDir().resolve("knowledge"); }
    /// The skills the agent writes for itself, which pi loads.
    Path genieSkills()    { return genieDir().resolve("skills"); }
    /// Where the agent puts git worktrees of the repositories in `~/workspace` while it works.
    Path genieWorktrees() { return genieDir().resolve("worktrees"); }
    /// pi's agent directory, where it keeps its settings, its packages and its conversations.
    Path piDir()      { return agentDir().resolve(".pi").resolve("agent"); }
    /// pi's settings. The session writes its model here as pi's default, keeping the rest.
    Path piSettings() { return piDir().resolve("settings.json"); }
    /// What pi adds to its system prompt. The session writes the instructions it was given here.
    Path piInstructions() { return piDir().resolve("APPEND_SYSTEM.md"); }
    /// The pi extension with which the session moves within a conversation. pi loads every
    /// extension in this directory.
    Path conversationTools() {
        return piDir().resolve("extensions").resolve("oillamp-conversations.js");
    }
    /// The pi extension that gives the agent its scheduling tools. Written while
    /// `schedule.enabled` is on, removed while it is off.
    Path scheduleTools() {
        return piDir().resolve("extensions").resolve("oillamp-schedule.js");
    }
    /// The pi extension that gives the agent its `spawn_agents` tool. Written while
    /// `agent_tools.max_parallel_subagents` is above 0, removed while it is 0.
    Path subagentTools() {
        return piDir().resolve("extensions").resolve("oillamp-subagents.js");
    }
    /// The pi extension that gives the agent its background task tools.
    Path backgroundTools() {
        return piDir().resolve("extensions").resolve("oillamp-background.js");
    }
    /// The pi extension that gives the agent its host tools. Written while
    /// `host_access.may` is not `nothing`, removed while it is.
    Path hostAccessTools() {
        return piDir().resolve("extensions").resolve("oillamp-host-access.js");
    }

    /// The pi extension that registers the lamp's MCP servers. Written while the lamp lists
    /// `[[network.mcp]]` servers, removed while it lists none.
    Path piMcpServers() {
        return piDir().resolve("extensions").resolve("oillamp-mcp.js");
    }
    /// The opencode plugin that adds the lamp's MCP servers. Written and removed as
    /// [#piMcpServers()] is. opencode loads every plugin in its global plugin directory.
    Path opencodeMcpServers() {
        return agentDir().resolve(".config").resolve("opencode").resolve("plugins").resolve("oillamp-mcp.js");
    }

    /// The agent's own `~/.bashrc`, written once and then left alone.
    ///
    /// It exists because `/etc/profile` is read by _login_ shells only. An agent
    /// that drives this sandbox with `ssh <lamp> 'some command'` gets a non-login shell,
    /// which would otherwise start with no proxy variables, no `DISPLAY` and no `sdk`.
    /// Bash reads this file in exactly that case, and in every interactive non-login shell.
    Path agentBashrc(){ return agentDir().resolve(".bashrc"); }

    // ─── the short runtime directory: host-only sockets, and a symlink to socketsDir ────────

    Path runtimeDir()        { return runtimeBase(xdgRuntimeDir).resolve(agentId.value()); }
    static Path runtimeBase(Path xdgRuntimeDir) { return xdgRuntimeDir.resolve("oillamp"); }
    /// Symlink to [#socketsDir()], so socket paths stay under the 107-byte limit.
    Path shortSockets()      { return runtimeDir().resolve("sockets"); }
    Path vncSocket()         { return shortSockets().resolve("infra").resolve("vnc.sock"); }
    Path agentSshSocket()    { return shortSockets().resolve("agent").resolve("ssh.sock"); }
    Path proxySocket()       { return shortSockets().resolve("host").resolve("proxy.sock"); }
    /// Where the sandbox's model requests arrive on the host, to be sent on with the key.
    Path modelSocket()       { return shortSockets().resolve("host").resolve("model.sock"); }
    /// Where the harnesses' requests to the lamp's MCP servers arrive on the host, to be sent on
    /// to the server each names. Served only while the lamp has `[[network.mcp]]` servers.
    Path mcpSocket()         { return shortSockets().resolve("host").resolve("mcp.sock"); }
    /// Where the agent reads and changes the lamp's schedule, through the session.
    Path scheduleSocket()    { return shortSockets().resolve("host").resolve("schedule.sock"); }
    /// Where the agent's background task tools ask the session, which runs the tasks.
    Path backgroundSocket()  { return shortSockets().resolve("host").resolve("background.sock"); }
    /// The agent's way to ask the host for something, served only while `host_access.may` is not `nothing`.
    Path hostAccessSocket()  { return shortSockets().resolve("host").resolve("host-access.sock"); }
    /// Where the agent asks the user to look at its desktop, through the session.
    Path desktopSocket()     { return shortSockets().resolve("host").resolve("desktop.sock"); }
    /// Where the sandbox serves one published web port, for the session's relay to connect to.
    Path webSocket(LampTomlConfig.Web.Port port) {
        return shortSockets().resolve("infra").resolve(port.socketFileName());
    }
    Path forwardSocket(String name) {
        return shortSockets().resolve("host").resolve("fwd-" + name + ".sock");
    }

    /// Host-only sockets. The container never sees this directory, so the agent cannot reach them.
    Path runDir()            { return runtimeDir().resolve("run"); }
    Path controlSocket()     { return runDir().resolve("control.sock"); }
    /// Accepts exactly one connection per session: the terminal window oillamp opened.
    Path primarySshSocket()  { return runDir().resolve("ssh-primary.sock"); }
    Path extraSshSocket()    { return runDir().resolve("ssh.sock"); }

    // ─── names derived from the agent id ───────────────────────────────────────────────────

    ContainerName containerName() { return ContainerName.of(agentId); }
    String containerHostname()    { return "lamp-" + agentId.value(); }
    /// The `Host` stanza in the generated ssh_config, and the pinned entry in known_hosts.
    String sshHostAlias()         { return "lamp-" + agentId.value(); }
}
