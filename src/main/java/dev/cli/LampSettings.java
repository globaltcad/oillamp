package dev.cli;

import sprouts.Tuple;

/// The settings of a lamp that an application's settings pages read and write, as the lamp's
/// `oillamp.toml`, the user-wide file and the defaults give them together: what
/// [dev.cli.CliCommand.Config.ShowEffective] and [dev.cli.CliCommand.Config.Apply] answer with.
///
/// @param hostAccess          what the agent may do on the host
/// @param web                 which web servers inside the sandbox the host's browser may open
/// @param autosave            when oillamp saves the lamp by itself
/// @param historyMaxGrowthGb  how far the lamp's history may grow beyond its first snapshot, in GB of
///                            1024³ bytes, on all branches together; past it each save deletes
///                            the snapshots saved longest ago, and 0 never deletes one
public record LampSettings(HostAccess hostAccess, Web web, Autosave autosave, double historyMaxGrowthGb) {

    /// The values in the `[host_access]` table of a lamp's `oillamp.toml` that a person decides
    /// on, as [dev.cli.CliCommand.Config.ShowEffective] reads them and [dev.cli.CliCommand.Config.Apply]
    /// writes them.
    ///
    /// `may` says what the agent may do on the host at all. `guards` says what each request
    /// passes through first, in this order: the allowlists, which oillamp checks itself; then
    /// the checker, a model that judges the request against `checkerInstructions`; then the
    /// person, asked about every command and about a path outside the allowlists. A session
    /// tells a program about such a question with a [LampEvent.HostAccessAsked], and the program
    /// answers with [dev.cli.CliCommand.Agent.Allow] or [dev.cli.CliCommand.Agent.Deny].
    ///
    /// Each folder in an allowlist includes everything below it, and links are followed before
    /// a path is compared with it, so a link cannot lead out. A folder is `~`, starts with `~/`
    /// (the user's home on the host), or is absolute. Reading needs a path inside either list,
    /// changing one or running a command in it a path inside `changeAllowlist`.
    ///
    /// @param may                 what the agent may do on the host
    /// @param guards              what each request passes through before it happens
    /// @param readAllowlist       the folders the agent may read
    /// @param changeAllowlist     the folders the agent may read and change, and run commands in
    /// @param checkerInstructions the text the checker model judges every host request against;
    ///                            unused with [LampHostAccessGuards#ALLOWLISTS]
    public record HostAccess(LampHostAccess may, LampHostAccessGuards guards, Tuple<String> readAllowlist,
                             Tuple<String> changeAllowlist, String checkerInstructions) {
        public HostAccess {
            for (String folder : readAllowlist.addAll(changeAllowlist))
                if (folder.contains(":") || folder.contains("\n"))
                    throw new IllegalArgumentException("an allowlist folder cannot hold a colon or a line break: " + folder);
        }

        /// Whether commands would run with nothing but the allowlists in their way: no checker,
        /// and nobody asked. Allowed, because it is the user's machine; oillamp warns loudly
        /// whenever a lamp is set up so, with the problem `OIL-HOSTACCESS-016`.
        public boolean runsCommandsUnchecked() {
            return may == LampHostAccess.MAY_READ_CHANGE_RUN && !guards.checks();
        }
    }

    /// When oillamp saves a lamp by itself, so that it can go back there: the `[autosave]` table
    /// of its `oillamp.toml`, as [dev.cli.CliCommand.Config.ShowEffective] reads it and [dev.cli.CliCommand.Config.Apply]
    /// writes it. A save someone asks for, with [dev.cli.CliCommand.History.Save], happens whatever these say.
    ///
    /// @param startup   as a session starts, before the sandbox runs. Off unless switched on
    /// @param shutdown  as a session ends, after the sandbox has stopped. Off unless switched on
    /// @param beforeRun just before a job's run wakes the agent, so that what the person changed
    ///                  and what the run changed are separate snapshots. On unless switched off
    /// @param afterRun  as a job's run ends, with the agent's last message. A job's prompt tells
    ///                  the agent what its last runs said and changed from these, so without them
    ///                  it is told nothing about them. On unless switched off
    /// @param chatQuietMinutes how long a chat must have been quiet before its prompts' runs are
    ///                  saved, together. They are saved too as a job's run begins, and as the
    ///                  session ends, whatever `shutdown` says. 0 saves around each prompt's run as
    ///                  `beforeRun` and `afterRun` say for a job's run instead. 10 unless changed,
    ///                  and at most a day, 1440
    public record Autosave(boolean startup, boolean shutdown, boolean beforeRun, boolean afterRun, int chatQuietMinutes) {}

    /// Which web servers inside a lamp's sandbox the host's browser may open: the `[web]` table
    /// of its `oillamp.toml`, as [dev.cli.CliCommand.Config.ShowEffective] reads it and [dev.cli.CliCommand.Config.Apply]
    /// writes it.
    ///
    /// A session publishes the listed ports as it opens, unless `publish` is
    /// [LampWebPublishing#OFF], whether or not anything in the sandbox listens on them yet. With
    /// [LampWebPublishing#ASK] and [LampWebPublishing#ANY], ports the agent opens during the
    /// session may follow. Each published port reaches the host as a [LampWebPort], in
    /// [LampSessionStatus#webPorts()].
    ///
    /// @param publish which ports are published
    /// @param ports   the listed ports, sorted by name, as the file reads back
    public record Web(LampWebPublishing publish, Tuple<ListedPort> ports) {

        /// One entry of `web.ports`: a name, and the port inside the sandbox it names.
        ///
        /// The engine refuses a name other than up to 32 lowercase letters, digits and dashes, a
        /// port outside 1024–65535 or one of oillamp's own in the sandbox (3128, 3129 and 2828),
        /// a port of one of the lamp's `[[network.forwards]]`, and a name or port listed twice.
        ///
        /// @param name        what the port is for, such as `opencode`; a published port's
        ///                    [LampWebPort#name()]
        /// @param sandboxPort the port inside the sandbox, such as `4096`
        public record ListedPort(String name, int sandboxPort) {
            public ListedPort {
                if (name.contains(",") || name.contains("="))
                    throw new IllegalArgumentException("a listed port's name cannot hold a comma or an equals sign: " + name);
            }
        }
    }
}
