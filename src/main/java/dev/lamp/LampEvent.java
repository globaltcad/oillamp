package dev.lamp;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import sprouts.Tuple;

/// Everything oillamp reports, as values.
///
/// The engine never writes to the console directly. It emits these events: the command line
/// prints them, tests inspect them, and an application receives them through the listeners it
/// gives [LampDirectory#onEvent], after they crossed from the engine's process as one line of
/// JSON each ([#toJson], [#fromJson]).
///
/// Most events report progress. Some are the answer to a command, such as [History] for
/// [LampDirectory#history] or [Schedule] for [LampDirectory#schedule]; the methods that wait for
/// such an answer return what it carries.
public sealed interface LampEvent {

    /// This event as one line of JSON, the form in which an embedded oillamp reports it to the
    /// application that started it. [#fromJson] reads it back into an equal value.
    default String toJson() { return InternalEventJsonUtil.write(this); }

    /// Reads a line written by [#toJson].
    ///
    /// Empty for a line that is not an event this version of oillamp knows, such as one from a
    /// newer version, so that a reader can skip it rather than fail.
    static Optional<LampEvent> fromJson(String line) { return InternalEventJsonUtil.read(line); }

    record PhaseStarted(LampStartupPhase phase)         implements LampEvent {}
    record PhaseFinished(LampStartupPhase phase, Duration took) implements LampEvent {}

    /// A check that passed, e.g. `[host] ✓ podman 5.4.2, rootless, crun`.
    record Ok(String area, String text)                 implements LampEvent {}
    /// A neutral remark, e.g. why the session fell back to software rendering.
    record Info(String area, String text)               implements LampEvent {}

    /// Emitted instead of performing a step when `--dry-run` is given.
    record StepPlanned(LampStep step)                   implements LampEvent {}
    record StepStarted(LampStep step)                   implements LampEvent {}
    record StepSucceeded(LampStep step, Duration took)  implements LampEvent {}
    record StepSkipped(LampStep step, String why)       implements LampEvent {}

    /// A line of output from a subprocess, tagged with its source (e.g. `"image"`, `"sway"`).
    record Output(String sourceTag, String line)        implements LampEvent {}

    /// What the user asked to see: the effective configuration, the version, the usage text.
    ///
    /// Unlike [Output], which is a subprocess's output and hidden unless `--verbose`,
    /// an answer is always shown.
    record Answer(String text)                          implements LampEvent {}

    /// The sandboxes podman is running for lamps on this machine. What `oillamp list` answers.
    record Sandboxes(Tuple<LampSandbox> sandboxes)      implements LampEvent {}

    record SessionStateChanged(LampSessionStatus status) implements LampEvent {}

    /// The session is running, and this is how to run a command in its sandbox.
    ///
    /// Reported once per session. An application reads the command from here rather than working
    /// out socket paths itself, because the engine is the one that knows them.
    ///
    /// @param session the session id, such as `20260928-120000`
    /// @param command an `ssh` command line. Append a command, as ssh expects it, and it runs in
    ///                the sandbox as the agent user, with the same environment as the agent's
    ///                shell, and with no terminal. It counts as an extra shell while it runs
    /// @param desktop the Unix socket of the sandbox's desktop. It speaks VNC (RFB 3.8) with no
    ///                password, because only this user can open it
    /// @param desktopWidth  the desktop's own width in pixels, `display.width`. A viewer may give
    ///                the desktop another size for a while, such as the size of a panel it shows
    ///                it in; this is the size to give it back
    /// @param desktopHeight the desktop's own height in pixels, `display.height`
    record SessionOpened(String session, Tuple<String> command, Path desktop, int desktopWidth, int desktopHeight)
            implements LampEvent {}

    /// A port inside the sandbox can be reached from this machine's browser, at `port.link()`.
    /// Reported once per published port: for the ports `web.ports` lists, when the session is up;
    /// for a port the agent opened later (`web.publish = "any"` or `"ask"`), when it is published.
    /// [SessionStateChanged] lists them too.
    ///
    /// Only the opening is published: whether a server answers there is up to the sandbox. A
    /// listed port is open from the start, whether or not anything in the sandbox ever listens
    /// on it.
    ///
    /// @param port             the port, and the link that reaches it
    /// @param openedByTheAgent whether the agent opened it during the session, rather than
    ///                         `web.ports` listing it
    record WebPublished(LampWebPort port, boolean openedByTheAgent) implements LampEvent {}

    /// The agent listens on a new port in the sandbox, and the user is asked whether to publish it
    /// to this machine's browser (`web.publish = "ask"`). [Lamp#decidePermission] with `question`
    /// answers, as does `oillamp agent <dir> allow|deny <question>`. A yes publishes it, and
    /// [WebPublished] follows; a no, or no answer within a minute, keeps it unpublished, and the
    /// session does not ask about that port again.
    ///
    /// @param question    the question's id, which the answer names
    /// @param sandboxPort the port inside the sandbox, such as `5173`
    /// @param what        the question, in words, to show the person. It names the program too,
    ///                    when it is known
    /// @param program     the command line of the program that listens on the port, such as
    ///                    `python3 -m http.server 5173`, as [LampWebPort#program()] says it; empty
    ///                    when it is not known
    record WebPortAsked(LampId.Question question, int sandboxPort, String what, String program) implements LampEvent {}

    /// The agent asks the user to look at its desktop, because it shows them something there.
    /// An application that shows the desktop can open it now.
    ///
    /// @param what what the agent shows, in its own words, such as "the chart you asked for".
    ///             Control characters are removed, and it is at most 200 characters long. Empty
    ///             when the agent did not say
    record LookAtDesktop(String what)                   implements LampEvent {}

    /// A window oillamp opened on the user's desktop: the terminal or a viewer.
    ///
    /// It carries the full command line, because when a window opens and closes again, the first
    /// question is what exactly was run.
    record WindowOpened(String what, Tuple<String> argv) implements LampEvent {}

    /// A block of lines with a title, such as the briefing when a session starts or the summary when it ends.
    record Summary(String title, Tuple<String> lines)   implements LampEvent {}

    /// A save made a snapshot. A save that finds nothing changed makes none, and reports an
    /// [Info] instead.
    ///
    /// @param files how many files the snapshot holds; 0 where that was not counted
    record Saved(LampSave snapshot, int files)          implements LampEvent {}

    /// The snapshots on a lamp's current branch, newest first. What `oillamp history <dir>`
    /// answers.
    ///
    /// @param branch the branch the lamp is on, such as `main`
    record History(String branch, Tuple<LampSave> snapshots) implements LampEvent {}

    /// The snapshots on every branch of a lamp, newest first, each once, with the branches it is
    /// on. What `oillamp history <dir> list --all` answers.
    ///
    /// @param current the branch the lamp is on
    record HistoryOfAllBranches(String current, Tuple<LampSaveOnBranches> snapshots) implements LampEvent {}

    /// Old snapshots were pruned after a save, or by `history prune --yes`. Every branch's newest
    /// state and every retained snapshot id are preserved. Boundaries are the retained snapshots
    /// at which earlier history is no longer available. Bytes count compressed object files once,
    /// including garbage reclaimed from resets and deleted branches. The limit includes the fixed
    /// allowance for the first snapshot; protected states can exceed it.
    record HistoryPruned(Tuple<LampSaveOnBranches> removed, Tuple<LampId.Save> boundaries,
                         long bytesFreed, long remainingBytes, long limitBytes) implements LampEvent {}

    /// What `history prune` would remove; no history was changed. See [HistoryPruned].
    record HistoryPrunePlanned(Tuple<LampSaveOnBranches> removed, Tuple<LampId.Save> boundaries,
                              long bytesFreed, long remainingBytes, long limitBytes) implements LampEvent {}

    /// The lamp was brought back to `target`, and `result` is the snapshot that records it.
    /// When the lamp already was as `target` holds it, nothing changed and `result` is `target`.
    record Restored(LampSave target, LampSave result)   implements LampEvent {}

    // ─── branches ──────────────────────────────────────────────────────────────────────────

    /// A lamp's branches, in alphabetical order. What `oillamp history <dir> branches` answers.
    record Branches(Tuple<LampBranch> branches)         implements LampEvent {}

    /// A branch was started at its newest snapshot. The lamp stays on the branch it was on.
    record BranchCreated(LampBranch branch)             implements LampEvent {}

    /// What `oillamp history <dir> branch --delete` without `--yes` would do. Nothing changed.
    ///
    /// @param snapshots how many snapshots are on that branch and on no other, and would be on
    ///                  no branch once it is deleted
    record BranchDeletePlanned(String branch, int snapshots) implements LampEvent {}

    /// A branch was deleted.
    ///
    /// @param snapshots how many snapshots were on that branch and on no other. They stay in the
    ///                  history's files, but no branch leads to them
    record BranchDeleted(String branch, int snapshots)  implements LampEvent {}

    /// The lamp was switched to the branch `to`: the agent's home, `oillamp.toml` and the schedule
    /// are as its newest snapshot holds them, and every save goes to it from now on. When `from`
    /// is `to`'s name, the lamp already was on it, and nothing changed.
    ///
    /// @param from the branch the lamp was on
    record Switched(String from, LampBranch to)         implements LampEvent {}

    /// What `oillamp history <dir> reset` without `--yes` would throw away. Nothing changed.
    ///
    /// @param target    the snapshot the current branch would go back to
    /// @param snapshots how many snapshots made after `target` would no longer be on the branch
    /// @param unsaved   whether the lamp has changes no snapshot holds, which would be lost
    record ResetPlanned(LampSave target, int snapshots, boolean unsaved) implements LampEvent {}

    /// The lamp and its current branch went back to `target`. The snapshots after it are no longer
    /// on the branch, and changes that had not been saved are gone.
    ///
    /// @param snapshots how many snapshots made after `target` are no longer on the branch
    /// @param unsaved   whether changes no snapshot held were thrown away
    record ResetDone(LampSave target, int snapshots, boolean unsaved) implements LampEvent {}

    // ─── the schedule, and the runs that wake the agent ───────────────────────────────────

    /// A lamp's schedule. What `oillamp agent <dir> schedule` answers.
    ///
    /// @param enabled whether `schedule.enabled` is on in `oillamp.toml`. When it is off, no job runs
    /// @param paused  whether the user paused the schedule with `oillamp agent <dir> schedule pause`
    /// @param zone    the time zone the jobs' times are read in, such as `Europe/Berlin`
    record Schedule(boolean enabled, boolean paused, String zone, Tuple<LampJob> jobs)
            implements LampEvent {}

    /// A job was added to the schedule, by the user or by the agent.
    record JobAdded(LampJob job)                        implements LampEvent {}
    /// A job was taken off the schedule.
    ///
    /// @param why for example "removed by the user", "expired" or "ran once, as it was meant to"
    record JobRemoved(LampJob job, String why)          implements LampEvent {}
    /// A job was switched on or off, or the whole schedule paused or resumed.
    record ScheduleChanged(String what)                 implements LampEvent {}
    /// A job's run was missed: the session found it later than `schedule.max_delay_minutes`
    /// allows, and did not wake the agent for it. oillamp does not catch up on it; an application
    /// that wants the job's prompt answered all the same can ask it itself, as `oillamp agent <dir> prompt` does.
    ///
    /// @param job  the job as it is now: a repeating one with its next time after now, a job that
    ///             runs once with none, because it is off the schedule ([JobRemoved] follows)
    /// @param due  when the run was due
    /// @param late how long after `due` the session found it
    record RunMissed(LampJob job, Instant due, Duration late) implements LampEvent {}

    /// A run waits, because the agent is busy.
    ///
    /// @param ahead runs waiting before this one, not counting the one in progress
    record RunQueued(LampRun run, int ahead)            implements LampEvent {}
    record RunStarted(LampRun run)                      implements LampEvent {}
    /// A run ended.
    ///
    /// @param answer       the agent's last message; for a failed run, the error
    /// @param snapshot     the snapshot taken as the run ended; empty when the run is not saved by
    ///                     itself (a question, unless `autosave.chat_quiet_minutes` is 0), when
    ///                     `autosave.after_run` is off, or when the save failed
    /// @param took         from [RunStarted] to this event
    /// @param conversation the conversation the run happened in; empty when pi failed before it
    ///                     opened one
    record RunFinished(LampRun run, LampRunOutcome outcome, String answer,
                       Optional<LampSave> snapshot, Duration took,
                       Optional<LampId.Conversation> conversation) implements LampEvent {}

    /// The session queued a prompt as `run`. What `oillamp agent <dir> prompt --no-wait` and [Lamp#prompt] report.
    record RunAccepted(LampRun run)                     implements LampEvent {}

    /// Something the agent did during a run, as pi reports it.
    ///
    /// @param run the run's id
    record RunProgress(LampId.Run run, LampAgentProgress progress) implements LampEvent {}

    /// What `oillamp status` and [Lamp#agentStatus] report about the agent.
    ///
    /// @param current the run in progress; empty when the agent is idle
    /// @param waiting the runs waiting, in the order they will run
    record AgentStatus(Optional<Current> current, Tuple<LampRun> waiting) implements LampEvent {
        public boolean busy() { return current.isPresent() || !waiting.isEmpty(); }

        /// The run in progress.
        ///
        /// @param toolCallWaiting the call of a [client tool][LampClientTool] that the run waits for
        ///                        a client to answer; empty when it waits for none
        public record Current(LampRun run, Optional<LampAgentProgress.ClientToolWaiting> toolCallWaiting) {}
    }

    // ─── conversations ─────────────────────────────────────────────────────────────────────

    /// The conversations the agent had in a lamp, the most recent first. What
    /// `oillamp agent <dir> conversations` answers.
    record Conversations(Tuple<LampConversation> conversations) implements LampEvent {}

    /// One conversation, in full. What `oillamp agent <dir> conversations <conversation>` answers.
    record ConversationShown(LampConversation conversation) implements LampEvent {}

    // ─── host access ───────────────────────────────────────────────────────────────────────

    /// The session has the host tools, and the agent can see them.
    ///
    /// @param tools   the tool names the agent is offered, such as `["host_read_file", …]`
    /// @param checker the model that judges requests as the session starts: the lamp's
    ///                `checker_model`, or else the model the agent answers with, which the
    ///                checker then follows when it changes. Empty when the lamp's `guards` are
    ///                `allowlists`, and no model judges anything
    record HostAccessEnabled(Tuple<String> tools, Optional<String> checker) implements LampEvent {}

    /// The agent asked the host for something, and the request passed the checks that need no
    /// model, the allowlists among them; the checker is asked next, in a lamp that has one.
    ///
    /// @param run  the run the request came from, such as `run-12`; empty when the agent asked
    ///             outside a run, such as from a shell
    ///
    /// @param tool the tool it named, such as `host_read_file`
    /// @param said the arguments as one line, with no secret in it (the tool decides what that is)
    record HostAccessRequested(Optional<LampId.Run> run, String tool, String said) implements LampEvent {}

    /// The checker answered, and the request was then done or refused.
    ///
    /// @param verdict what it decided, its risk tier and its reason in its own words
    /// @param took    from the request arriving to this event
    record HostAccessDecided(Optional<LampId.Run> run, String tool, LampHostVerdict verdict, Duration took) implements LampEvent {}

    /// A request was refused other than by the checker's own decision: before the checker was
    /// asked, because it broke a rule that needs no judgement (a path outside the lamp's allowlists, a
    /// closed tier, a tool it does not have); because the checker could not be asked or answered
    /// beyond the tool's tier; because the person said no; or because the host could not do it.
    record HostAccessRefused(Optional<LampId.Run> run, String tool, String why) implements LampEvent {}

    /// The user is being asked about a request the checker allowed, and needs to look. The answer
    /// names `question`: [Lamp#decidePermission] sends it, as does
    /// `oillamp agent <dir> allow|deny <question>`.
    ///
    /// @param question the question's id, which the answer names
    /// @param what     what is about to happen, in words, and where, to show the person
    record HostAccessAsked(LampId.Question question, Optional<LampId.Run> run, String tool, String what) implements LampEvent {}

    /// The values a person decides on in the `[host_access]` table of a lamp's `oillamp.toml`.
    /// Reported by `oillamp config <dir> show-effective` and `config apply` to an application, after
    /// reading them or after writing them.
    ///
    /// @param may                 the value of `may`: what the agent may do on the host
    /// @param guards              the value of `guards`: what each request passes through first
    /// @param readAllowlist       the value of `read_allowlist`: the folders the agent may read
    /// @param changeAllowlist     the value of `change_allowlist`: the folders the agent may
    ///                            read and change, and run commands in
    /// @param checkerInstructions the value of `checker_instructions`: the text the checker
    ///                            model judges every host request against
    record HostAccessSettings(LampHostAccess may, LampHostAccessGuards guards, Tuple<String> readAllowlist,
                              Tuple<String> changeAllowlist, String checkerInstructions) implements LampEvent {}

    /// The values under `[web]` in a lamp's `oillamp.toml`: which web servers inside the sandbox
    /// the host's browser may open. Reported by `oillamp config <dir> show-effective` and
    /// `config apply` to an application, after reading them or after writing them.
    ///
    /// @param publish the value of `publish`
    /// @param ports   the ports `ports` lists, sorted by name
    record WebSettings(LampWebPublishing publish, Tuple<Lamp.Web.ListedPort> ports) implements LampEvent {}

    /// The values under `[network]` in a lamp's `oillamp.toml`, apart from its MCP servers: where
    /// the sandbox may connect to. Reported by `oillamp config <dir> show-effective` and
    /// `config apply` to an application, after reading them or after writing them.
    ///
    /// @param byDefault     the value of `default`
    /// @param logAllowed    the value of `log_allowed`
    /// @param consoleDenied the value of `console_denied`
    /// @param rules         `[[network.rules]]`, in their order; oillamp's shipped rules when the
    ///                      files list none
    /// @param forwards      `[[network.forwards]]`
    record NetworkSettings(LampNetworkDecision byDefault, boolean logAllowed, boolean consoleDenied,
                           Tuple<Lamp.Network.Rule> rules, Tuple<Lamp.Network.Forward> forwards) implements LampEvent {}

    /// The MCP servers under `[[network.mcp]]` that a lamp's harnesses get, each file's apart.
    /// Reported by `oillamp config <dir> show-effective` and `config apply` to an application,
    /// after reading them or after writing them.
    ///
    /// @param own      the servers the lamp's `oillamp.toml` lists, in its order
    /// @param userWide the servers `~/.config/oillamp/config.toml` lists, in its order
    record McpSettings(Tuple<Lamp.McpServer> own, Tuple<Lamp.McpServer> userWide) implements LampEvent {}

    /// The values under `[agui]` in a lamp's `oillamp.toml`: whether its session serves the agent
    /// over AG-UI, and to whom. Reported by `oillamp config <dir> show-effective` and
    /// `config apply` to an application, after reading them or after writing them.
    ///
    /// @param serve             the value of `serve`
    /// @param port              the value of `port`, 7700 where the file has none
    /// @param tokensAsSha256    the values of `tokens_as_sha256`, in lowercase
    /// @param allowedWebOrigins the values of `allowed_web_origins`
    /// @param hosts             the values of `hosts`
    record AguiSettings(LampAguiServing serve, int port, Tuple<String> tokensAsSha256,
                        Tuple<String> allowedWebOrigins, Tuple<String> hosts) implements LampEvent {}

    /// The values under `[autosave]` in a lamp's `oillamp.toml`: when oillamp saves the lamp by
    /// itself. Reported by `oillamp config <dir> show-effective` and `config apply` to an
    /// application, after reading them or after writing them.
    ///
    /// @param startup   as a session starts
    /// @param shutdown  as a session ends
    /// @param beforeRun just before a run wakes the agent
    /// @param afterRun  as a run ends
    /// @param chatQuietMinutes how long a chat is quiet before it is saved; 0 saves around each
    ///                  question as around a job's run
    record AutosaveSettings(boolean startup, boolean shutdown, boolean beforeRun, boolean afterRun,
                            int chatQuietMinutes) implements LampEvent {}

    /// The value of `max_growth_gb` under `[history]` in a lamp's `oillamp.toml`: how far, in GB of
    /// 1024³ bytes, the history may grow beyond its first snapshot, on all branches together,
    /// before a save deletes the snapshots saved longest ago. Zero never deletes a snapshot.
    /// Reported by `oillamp config <dir> show-effective` and `config apply` to an application, after
    /// reading it or after writing it.
    record HistoryGrowthLimit(double maxGrowthGb)        implements LampEvent {}

    /// Something went wrong but oillamp carried on.
    record Warning(LampProblem problem)                 implements LampEvent {}
    /// Something went wrong and oillamp stopped.
    record Failure(LampProblem problem)                 implements LampEvent {}
}
