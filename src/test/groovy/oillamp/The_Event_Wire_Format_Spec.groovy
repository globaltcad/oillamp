package oillamp

import dev.cli.LampAcpConversations
import dev.cli.LampConfig;
import dev.cli.LampNetworkDecision;
import dev.cli.LampAguiServing;
import dev.cli.LampAguiClient;
import dev.cli.LampAguiToken;
import dev.cli.LampAguiServer;
import dev.cli.LampJobAuthor
import dev.cli.LampId
import dev.cli.LampEvent
import dev.cli.LampMessage
import dev.cli.LampStartupPhase
import dev.cli.LampSave
import dev.cli.LampToolCall
import dev.cli.LampBranch
import dev.cli.LampSaveOnBranches
import dev.cli.LampSandbox
import dev.cli.LampSaveKind
import dev.cli.LampJob
import dev.cli.LampProblem
import dev.cli.LampStep
import dev.cli.LampSessionStatus
import dev.lamp.Lamp
import dev.cli.LampWebPort
import dev.cli.LampWebPublishing
import dev.cli.LampRun
import dev.cli.LampTask
import dev.cli.LampRunOutcome
import dev.cli.LampAgentProgress
import dev.cli.LampHostAccess
import dev.cli.LampHostAccessGuards
import dev.cli.LampHostRisk
import dev.cli.LampHostVerdict
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Title
import sprouts.Tuple

import java.net.URI
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

@Title('The event wire format')
@Narrative('''
How events get from an embedded oillamp to the program that started it: one line of JSON each.

A program built on oillamp, such as a desktop app, starts the engine as a separate process with
`oillamp at <dir> --embedded`, through `dev.lamp.Lamp`. The engine writes each event it reports to
that process's standard output as one line of JSON, with `LampEvent.toJson`, and the program turns
each line back into an event with `LampEvent.fromJson`. The engine writes them in one process and
the program reads them in another. If the two ever disagreed, the program would show its user
nonsense, or nothing at all, so every kind of event is written and read back here.
''')
@Subject(LampEvent)
class The_Event_Wire_Format_Spec extends Specification {

    static final LampProblem PROBLEM = new LampProblem(
            new LampProblem.Code('OIL-SANDBOX-002'), LampProblem.Severity.ERROR,
            'The sandbox stopped while starting up',
            'the container exited with code 70',
            'there is no sandbox to work in',
            Tuple.of(LampProblem.Evidence,
                    new LampProblem.Evidence.Command(Tuple.of(String, 'podman', 'run'), 70,
                                                 'entrypoint: missing setting', Duration.ofMillis(1234)),
                    new LampProblem.Evidence.File(Path.of('/tmp/lamp/oillamp.toml'), 'the configuration'),
                    new LampProblem.Evidence.Value('podman', '4.9.3'),
                    new LampProblem.Evidence.Excerpt('container log', 'line one\nline "two"\t\\'),
                    new LampProblem.Evidence.Config(Path.of('/tmp/lamp/oillamp.toml'),
                                                'network.rules[0].cidrs', '"10/8"', 'an address range')),
            Tuple.of(LampProblem.Fix, LampProblem.Fix.of('look at the log'),
                                  LampProblem.Fix.run('stop it', 'oillamp stop /tmp/lamp')),
            Optional.of(Path.of('/tmp/lamp/.oillamp/logs/x.log')))

    static final LampStep STEP = new LampStep('WriteFile', 'write a file', 'because')

    /** A snapshot with every part present, a message with a line break in it among them. */
    static final LampSave SNAPSHOT = new LampSave(
            new LampId.Save.Full('3f2a9c1d00000000000000000000000000000000'), Instant.parse('2026-09-29T18:14:03Z'),
            LampSaveKind.BEFORE_RESTORE, 'before the upgrade\nand the "migration"',
            Optional.of('20260929-181200'), Optional.of(new LampId.Run('run-12')), Optional.of(new LampId.Job('job-3')),
            Optional.of(LampRunOutcome.TIMED_OUT), Optional.of(new LampId.Conversation.Full('0199a3f0-7c1e-7d2b-9a41-5c3e2f1d0b9a')))

    static final LampJob JOB = new LampJob(new LampId.Job('job-3'), '0 9 * * 1-5',
            Optional.of(Instant.parse('2026-09-30T07:00:00Z')), 'Check the build\nand say "why"',
            LampJobAuthor.AGENT, Instant.parse('2026-09-29T18:14:03Z'),
            Optional.of(Instant.parse('2026-10-13T18:14:03Z')), true,
            Tuple.of(Instant, Instant.parse('2026-09-30T07:00:00Z'), Instant.parse('2026-10-01T07:00:00Z')))

    static final dev.cli.LampConversation CONVERSATION = new dev.cli.LampConversation(
            new LampId.Conversation.Full('01a0ec69-de1c-7234-914c-b970a862c13e'), 'run-12 (job-3)', '.pi/agent/sessions/--home-agent--/x.jsonl',
            Instant.parse('2026-09-29T18:14:03Z'), Instant.parse('2026-09-29T18:15:00Z'), Optional.of(new LampId.ConversationKey('chat-7')),
            Tuple.of(dev.cli.LampConversation.Entry,
                new dev.cli.LampConversation.Entry(new LampMessage.ToAgent(new LampId.Message('q1'), 'What "now"?\nTell me.'),
                        Optional.empty(), Instant.parse('2026-09-29T18:14:03Z'), Optional.of('{"plan":null}')),
                new dev.cli.LampConversation.Entry(new LampMessage.FromAgent(new LampId.Message('a1'), '', 'thinking…',
                        Tuple.of(LampToolCall, new LampToolCall(new LampId.ToolCall('c1'), 'bash', '{"command":"ls"}')),
                        Optional.of('azure/gpt-6.1-sol'), Optional.of('529 overloaded')),
                        Optional.of(new LampId.Message('q1')), Instant.parse('2026-09-29T18:15:00Z'), Optional.empty()),
                new dev.cli.LampConversation.Entry(new LampMessage.ToolResult(new LampId.Message('t1'), new LampId.ToolCall('c1'), 'a\nb', true),
                        Optional.of(new LampId.Message('a1')), Instant.parse('2026-09-29T18:15:01Z'), Optional.empty())))

    static final LampWebPort WEB_PORT = new LampWebPort('opencode', 4096, 41237,
            URI.create('http://k3v7x2ab.localhost:41237/'), '')

    static final LampWebPort AGENTS_WEB_PORT = new LampWebPort('port-8000', 8000, 41238,
            URI.create('http://k3v7x2ab.localhost:41238/'), 'python3 -m http.server 8000')

    static final LampWebPort LEGACY_WEB_PORT = new LampWebPort('opencode', 4096, 46457,
            URI.create('http://5vjhpyiq.localhost:46457/'), '')

    static final LampTask TASK = new LampTask(new LampId.Task('task-3'), new LampId.Conversation.Full('01a0ec69-de1c'),
            new LampId.Run('run-13'), new LampId.ToolCall('call-7'), 'npm test', 'tests', new LampTask.State.Running())
    static final LampRun RUN = new LampRun(new LampId.Run('run-12'), Optional.of(new LampId.Job('job-3')), 'Check the build', Optional.empty())

    /** One of every kind of event, with every optional part both present and absent somewhere. */
    static final LampConfig CONFIG = new LampConfig(
            new LampConfig.Model(URI.create('http://127.0.0.1:11434/v1'), 'MY_MODEL_KEY'),
            new LampConfig.HostAccess(LampHostAccess.MAY_READ_CHANGE_RUN, LampHostAccessGuards.ALLOWLISTS_CHECKER_USER,
                    Tuple.of(String, '~', '/srv/data'), Tuple.of(String, '~/Documents'),
                    '{"may_read": ["~/Documents"]}\nAnd nothing private.'),
            new LampConfig.Network(LampNetworkDecision.ALLOW, true, false,
                    Tuple.of(LampConfig.Network.Rule, new LampConfig.Network.Rule('nexus', LampNetworkDecision.ALLOW,
                            Tuple.of(String, 'nexus.corp.example.com', '*.example.com'), Tuple.of(String, '443', '8000-8100'),
                            Tuple.of(String, '10.0.0.0/8'))),
                    Tuple.of(LampConfig.Network.Forward, new LampConfig.Network.Forward('llm', 8000, 'llm.corp.example.com:8000')),
                    Tuple.of(LampConfig.Network.McpServer, new LampConfig.Network.McpServer('wiki',
                            URI.create('https://wiki.corp.example.com/mcp'), 'WIKI_TOKEN', 'The wiki.')),
                    Tuple.of(LampConfig.Network.McpServer, new LampConfig.Network.McpServer('tickets',
                            URI.create('https://tickets.corp.example.com/mcp'), '', ''))),
            new LampConfig.Web(LampWebPublishing.ASK, Tuple.of(LampConfig.Web.ListedPort,
                    new LampConfig.Web.ListedPort('opencode', 4096), new LampConfig.Web.ListedPort('site', 8080))),
            new LampConfig.Agui(LampAguiServing.OPEN, 7700, Tuple.of(String, 'a' * 64),
                    Tuple.of(LampAguiToken.Login, new LampAguiToken.Login('Zo\u00eb', 'b' * 64)),
                    Tuple.of(String, 'https://chat.example.com'), Tuple.of(String, 'agent.example.com'), Optional.empty()),
            new LampConfig.Acp(true, LampAcpConversations.ALL, false, true, true, Tuple.of('ide')),
            new LampConfig.History(2),
            new LampConfig.Autosave(false, true, true, false, 10),
            new LampConfig.Schedule(true, 10, 15, 14, 48, 30, 8, 30))

    static final List<LampEvent> EXAMPLES = [
            new LampEvent.PhaseStarted(LampStartupPhase.SANDBOX_LAUNCH),
            new LampEvent.PhaseFinished(LampStartupPhase.IMAGE_PREPARATION, Duration.ofSeconds(3)),
            new LampEvent.Ok('host', 'podman 4.9.3, rootless, crun'),
            new LampEvent.Info('network', 'denied 10.0.0.1:5432 — "block private"'),
            new LampEvent.StepPlanned(STEP),
            new LampEvent.StepStarted(STEP),
            new LampEvent.StepSucceeded(STEP, Duration.ofMillis(15)),
            new LampEvent.StepSkipped(STEP, 'already there'),
            new LampEvent.Output('sway', '[sway] 00:00:01 ✓ ünïcödé'),
            new LampEvent.Answer('multi\nline\nanswer'),
            new LampEvent.Sandboxes(Tuple.of(LampSandbox, new LampSandbox('oillamp-k3v7x2ab', 'running', Path.of('/home/me/lamps/north')))),
            new LampEvent.SessionStateChanged(new LampSessionStatus('running', 'up', Duration.ofMinutes(2), 1,
                    Tuple.of(LampWebPort, WEB_PORT))),
            new LampEvent.SessionStateChanged(new LampSessionStatus('starting', 'coming up', Duration.ZERO, 0,
                    Tuple.of(LampWebPort))),
            new LampEvent.SessionStateChanged(new LampSessionStatus('running', 'up', Duration.ofMinutes(5), 0,
                    Tuple.of(LampWebPort), Optional.of(new LampAguiServer(URI.create('http://127.0.0.1:7700/'), CONFIG.agui(), Tuple.of(LampAguiClient,
                            new LampAguiClient('ChatApp/1.2 (Linux)', new LampAguiClient.Answer.Served('aaaaaaaa', ''), 12, Instant.parse('2026-12-15T17:20:00Z')),
                            new LampAguiClient('Natter/0.3', new LampAguiClient.Answer.Served('bbbbbbbb', 'Zo\u00eb'), 4, Instant.parse('2026-12-15T17:19:30Z')),
                            new LampAguiClient('', new LampAguiClient.Answer.NoToken(), 1, Instant.parse('2026-12-15T17:19:00Z')),
                            new LampAguiClient('curl/8.5', new LampAguiClient.Answer.UnknownToken(), 2, Instant.parse('2026-12-15T17:18:00Z')),
                            new LampAguiClient('curl/8.5', new LampAguiClient.Answer.TooManyUnknownTokens(), 5, Instant.parse('2026-12-15T17:18:30Z')),
                            new LampAguiClient('Mozilla/5.0', new LampAguiClient.Answer.OriginNotAllowed('https://elsewhere.example'), 1, Instant.parse('2026-12-15T17:17:00Z')),
                            new LampAguiClient('', new LampAguiClient.Answer.HostNotServed('attacker.example:7700'), 3, Instant.parse('2026-12-15T17:16:00Z'))))))),
            new LampEvent.SessionStateChanged(new LampSessionStatus('running', 'up', Duration.ofMinutes(5), 0,
                    Tuple.of(LampWebPort), Optional.of(new LampAguiServer(URI.create('http://127.0.0.1:7700/'),
                            new LampConfig.Agui(LampAguiServing.ANYWHERE, 7700, Tuple.of(String, 'a' * 64), Tuple.of(LampAguiToken.Login),
                                    Tuple.of(String), Tuple.of(String), Optional.of('4r6oxuzktyyf3zq5dxh4rcdjfsjp3rj5ow7gyqmbrl4zyzhgutkq')),
                            Tuple.of(LampAguiClient))))),
            new LampEvent.WebPublished(WEB_PORT, false),
            new LampEvent.WebPublished(AGENTS_WEB_PORT, true),
            new LampEvent.WebPortAsked(new LampId.Question('question-1'), 5173, 'publish port 5173 (npm run dev) from the sandbox to this machine\'s browser',
                                       'npm run dev'),
            new LampEvent.WebPortAsked(new LampId.Question('question-2'), 5174, 'publish port 5174 from the sandbox to this machine\'s browser', ''),
            new LampEvent.SessionOpened('20260928-120000', Tuple.of(String, 'ssh', '-T', 'lamp-k3v7x2ab'),
                                        Path.of('/run/user/1000/oillamp/k3v7x2ab/sockets/infra/vnc.sock'), 1920, 1080),
            new LampEvent.SessionOpened('20260928-120000', Tuple.of(String, 'ssh'), Path.of('/run/x.sock'), 1920, 1080, Optional.of(Path.of('/home/dev/project'))),
            new LampEvent.LookAtDesktop('the chart you asked for'),
            new LampEvent.WindowOpened('the desktop viewer', Tuple.of(String, 'vncviewer', '/run/x.sock')),
            new LampEvent.Summary('session 20260928-120000', Tuple.of(String)),
            new LampEvent.Saved(SNAPSHOT, 1234),
            new LampEvent.History(new LampId.Branch('main'), Tuple.of(LampSave, SNAPSHOT,
                    new LampSave(new LampId.Save.Full('0123456789abcdef0123456789abcdef01234567'), Instant.EPOCH,
                                           LampSaveKind.IDLE, '', Optional.empty(), Optional.empty(),
                                           Optional.empty(), Optional.empty(), Optional.empty()))),
            new LampEvent.History(new LampId.Branch('rust-rewrite'), Tuple.of(LampSave)),
            new LampEvent.HistoryPruned(Tuple.of(LampSaveOnBranches,
                    new LampSaveOnBranches(SNAPSHOT, Tuple.of(LampId.Branch, new LampId.Branch('main'), new LampId.Branch('other')))),
                    Tuple.of(LampId.Save.Full, SNAPSHOT.id()), 4000000000L, 5000000000L, 6000000000L),
            new LampEvent.HistoryPrunePlanned(Tuple.of(LampSaveOnBranches), Tuple.of(LampId.Save.Full),
                    3000000000L, 4000000000L, 5000000000L),
            new LampEvent.HistoryOfAllBranches(new LampId.Branch('main'), Tuple.of(LampSaveOnBranches,
                    new LampSaveOnBranches(SNAPSHOT, Tuple.of(LampId.Branch, new LampId.Branch('main'), new LampId.Branch('rust-rewrite'))),
                    new LampSaveOnBranches(SNAPSHOT, Tuple.of(LampId.Branch)))),
            new LampEvent.Branches(Tuple.of(LampBranch, new LampBranch(new LampId.Branch('main'), true, Optional.of(SNAPSHOT)),
                    new LampBranch(new LampId.Branch('rust-rewrite'), false, Optional.empty()))),
            new LampEvent.BranchCreated(new LampBranch(new LampId.Branch('rust-rewrite'), false, Optional.of(SNAPSHOT))),
            new LampEvent.BranchDeletePlanned(new LampId.Branch('rust-rewrite'), 3),
            new LampEvent.BranchDeleted(new LampId.Branch('rust-rewrite'), 0),
            new LampEvent.Switched(new LampId.Branch('main'), new LampBranch(new LampId.Branch('rust-rewrite'), true, Optional.of(SNAPSHOT))),
            new LampEvent.ResetPlanned(SNAPSHOT, 2, true),
            new LampEvent.ResetDone(SNAPSHOT, 0, false),
            new LampEvent.Restored(SNAPSHOT, new LampSave(new LampId.Save.Full('fedcba9876543210fedcba9876543210fedcba98'),
                    Instant.parse('2026-09-29T19:00:00Z'), LampSaveKind.RESTORE, 'back to 3f2a9c1d',
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty())),
            new LampEvent.Schedule(true, false, 'Europe/Berlin', Tuple.of(LampJob, JOB,
                    new LampJob(new LampId.Job('job-4'), 'once at 2026-10-01 09:00', Optional.empty(), 'x',
                                      LampJobAuthor.USER, Instant.EPOCH, Optional.empty(), false, Tuple.of(Instant)))),
            new LampEvent.JobAdded(JOB),
            new LampEvent.JobRemoved(JOB, 'it expired'),
            new LampEvent.ScheduleChanged('the schedule is paused'),
            new LampEvent.RunMissed(JOB, Instant.parse('2026-09-30T07:00:00Z'), Duration.ofMinutes(31)),
            new LampEvent.RunMissed(new LampJob(new LampId.Job('job-4'), 'once at 2026-10-01 09:00', Optional.empty(), 'x',
                    LampJobAuthor.USER, Instant.EPOCH, Optional.empty(), true, Tuple.of(Instant)),
                    Instant.parse('2026-10-01T07:00:00Z'), Duration.ofDays(3)),
            new LampEvent.RunQueued(new LampRun(new LampId.Run('run-13'), Optional.empty(), 'what now?', Optional.of(new LampId.Conversation.Full('01a0ec69-de1c'))), 0),
            new LampEvent.RunStarted(RUN),
            new LampEvent.RunFinished(RUN, LampRunOutcome.FINISHED, 'All green.\n\nNothing to do.',
                    Optional.of(SNAPSHOT), Duration.ofSeconds(95), Optional.of(new LampId.Conversation.Full('01a0ec69-de1c'))),
            new LampEvent.RunFinished(RUN, LampRunOutcome.TIMED_OUT, '', Optional.empty(), Duration.ofMinutes(30), Optional.empty()),
            new LampEvent.RunFinished(RUN, LampRunOutcome.CONFLICT, 'the conversation went on since', Optional.empty(), Duration.ZERO, Optional.of(new LampId.Conversation.Full('01a0ec69-de1c'))),
            new LampEvent.RunAccepted(RUN),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.ConversationOpened(new LampId.Conversation.Full('01a0ec69-de1c'))),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.Retrying(2, 3, '529 overloaded')),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.MessageToAgent(new LampId.Message('m-6'), 'Say "hi"\nplease')),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.MessageFromAgentStarted(new LampId.Message('m-7'))),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.MessageFromAgentText(new LampId.Message('m-7'), 'Hel')),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.ReasoningText(new LampId.Message('m-7'), 'hmm\n"quoted"')),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.MessageFromAgentEnded(new LampId.Message('m-7'), Optional.empty(), Optional.of('azure/gpt-6.1-sol'))),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.MessageFromAgentEnded(new LampId.Message('m-9'), Optional.of('529 overloaded'), Optional.empty())),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.ToolCallStarted(new LampId.ToolCall('call-1'), 'pick_date', new LampId.Message('m-7'))),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.ToolCallArguments(new LampId.ToolCall('call-1'), '{"month":')),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.ToolCallEnded(new LampId.Message('m-7'), new LampToolCall(new LampId.ToolCall('call-1'), 'pick_date', '{"month":"June"}'))),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.ClientToolWaiting(new LampId.ToolCall('call-1'), 'pick_date', Instant.parse('2026-12-06T10:15:30Z'))),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.ToolResult(new LampId.Message('m-8'), new LampId.ToolCall('call-1'), '2026-06-14', false)),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.StateChanged('{"servings":6}')),
            new LampEvent.RunProgress(new LampId.Run('run-12'), new LampAgentProgress.SubagentsChanged(new LampId.ToolCall('call-2'), Tuple.of(dev.cli.LampSubagent,
                    new dev.cli.LampSubagent('tests', dev.cli.LampSubagent.State.RUNNING, 'bash', 1, 120L, Optional.empty()),
                    new dev.cli.LampSubagent('docs', dev.cli.LampSubagent.State.FAILED, '', 0, 0L, Optional.of('429 rate limited'))))),
            new LampEvent.AgentStatus(Optional.of(new LampEvent.AgentStatus.Current(RUN, Optional.empty())), Tuple.of(LampRun, RUN)),
            new LampEvent.AgentStatus(Optional.empty(), Tuple.of(LampRun)),
            new LampEvent.AgentStatus(Optional.empty(), Tuple.of(LampRun), Tuple.of(LampTask, TASK)),
            new LampEvent.TaskChanged(TASK),
            new LampEvent.TaskChanged(TASK.in(new LampTask.State.Exited(2))),
            new LampEvent.TaskChanged(TASK.in(new LampTask.State.Lost('the connection broke'))),
            new LampEvent.RunStarted(new LampRun(new LampId.Run('run-14'), new LampRun.Cause.TaskEnded(TASK.id()),
                    '[oillamp] Background task task-3 finished successfully.', Optional.of(TASK.conversation()), Tuple.of(dev.cli.LampFile))),
            new LampEvent.AgentStatus(Optional.of(new LampEvent.AgentStatus.Current(RUN, Optional.of(
                    new LampAgentProgress.ClientToolWaiting(new LampId.ToolCall('call-1'), 'pick_date', Instant.parse('2026-12-06T10:15:30Z'))))), Tuple.of(LampRun)),
            new LampEvent.Conversations(Tuple.of(dev.cli.LampConversation, CONVERSATION)),
            new LampEvent.ConversationShown(CONVERSATION),
            new LampEvent.HostAccessEnabled(Tuple.of(String, 'host_read_file', 'host_list_dir'),
                                             Optional.of('azure/gpt-6.1-sol')),
            new LampEvent.HostAccessEnabled(Tuple.of(String), Optional.empty()),
            new LampEvent.HostAccessRequested(Optional.of(new LampId.Run('run-12')), 'host_read_file', '~/Documents/a.md'),
            new LampEvent.HostAccessDecided(Optional.of(new LampId.Run('run-12')), 'host_read_file',
                    new LampHostVerdict(true, LampHostRisk.PASSIVE, 'The user asked about this document.'),
                    Duration.ofMillis(812)),
            new LampEvent.HostAccessDecided(Optional.of(new LampId.Run('run-12')), 'host_write_file',
                    new LampHostVerdict(false, LampHostRisk.ADDITIVE, 'Writes outside the allowed root.'),
                    Duration.ofSeconds(2)),
            new LampEvent.HostAccessRefused(Optional.of(new LampId.Run('run-12')), 'host_read_file', 'that path is outside the lamp\'s allowlists'),
            new LampEvent.HostAccessAsked(new LampId.Question('question-3'), Optional.of(new LampId.Run('run-12')), 'host_run', 'run `inkscape report.svg`, in ~/Documents'),
            new LampEvent.QuestionClosed(new LampId.Question('question-3')),
            new LampEvent.ConfigReported(CONFIG),
            new LampEvent.ConfigReported(new LampConfig(CONFIG.model(), CONFIG.hostAccess(),
                    new LampConfig.Network(LampNetworkDecision.DENY, false, false, Tuple.of(LampConfig.Network.Rule),
                            Tuple.of(LampConfig.Network.Forward), Tuple.of(LampConfig.Network.McpServer),
                            Tuple.of(LampConfig.Network.McpServer)),
                    new LampConfig.Web(LampWebPublishing.OFF, Tuple.of(LampConfig.Web.ListedPort)),
                    new LampConfig.Agui(LampAguiServing.OFF, 7700, Tuple.of(String), Tuple.of(LampAguiToken.Login), Tuple.of(String), Tuple.of(String), Optional.empty()),
                    new LampConfig.Acp(false, LampAcpConversations.BEGUN_OVER_ACP, true, false, false, Tuple.of(String)),
                    new LampConfig.History(0.00003), CONFIG.autosave(), CONFIG.schedule())),
            new LampEvent.Warning(PROBLEM.withFix(LampProblem.Fix.of('another'))),
            new LampEvent.Failure(new LampProblem(new LampProblem.Code('OIL-LOCK-001'), LampProblem.Severity.ERROR,
                    'busy', '', '', Tuple.of(LampProblem.Evidence), Tuple.of(LampProblem.Fix), Optional.empty())),
            new LampEvent.Failure(PROBLEM),
    ]

    def '`LampEvent.fromJson` reads every event back as the value `LampEvent.toJson` wrote it from'() {
        reportInfo """
            The engine writes each event as JSON with `LampEvent.toJson`, and a program built on
            oillamp reads it back with `LampEvent.fromJson`. Text with line breaks, quotes, tabs and
            backslashes, problems with every kind of evidence, and parts that are absent: all come
            back exactly as they went out.
        """
        expect: 'every example event, written and read back, equals itself'
            EXAMPLES.every { event -> LampEvent.fromJson(event.toJson()) == Optional.of(event) }
    }

    def 'A `SessionOpened` event from before `mountedWorkspace` existed is read as one without a mounted workspace'() {
        reportInfo """
            `SessionOpened` says which directory of the host is mounted as the workspace, in
            `mountedWorkspace`. An event written by an older engine does not have that field. A
            program with a newer API still reads it, and sees no mounted workspace.
        """
        given: 'the JSON of a `SessionOpened`, without the field `mountedWorkspace`'
            var opened = new LampEvent.SessionOpened('20260928-120000', Tuple.of(String, 'ssh'), Path.of('/run/x.sock'), 1920, 1080)
            var json = new groovy.json.JsonSlurper().parseText(opened.toJson()) as Map
            json.remove('mountedWorkspace')

        expect: '`LampEvent.fromJson` reads it as the same event'
            !json.containsKey('mountedWorkspace')
            LampEvent.fromJson(groovy.json.JsonOutput.toJson(json)) == Optional.of(opened)
    }

    def 'Each event is written as one line of JSON, so that a program can split the engine\'s output on line breaks'() {
        reportInfo """
            A program built on oillamp runs the engine with `oillamp at <dir> --embedded`, reads its
            standard output one line at a time, and treats each line as one event. Some events
            carry text with line breaks in it, such as a container log in a problem's evidence. If
            such a break reached the output as it is, one event would arrive as two broken halves,
            and neither could be read. So a line break inside an event is always written as an
            escape, and only the end of an event ends a line.
        """
        expect: 'no example event\'s JSON holds a line break'
            EXAMPLES.every { !it.toJson().contains('\n') }
    }

    def 'The spec\'s list of example events covers every kind of event there is'() {
        reportInfo """
            The scenarios of this spec write and read back the events in one list, `EXAMPLES`.
            This scenario checks that every kind of event `LampEvent` permits has at least one
            example in that list, so that a new kind of event cannot be added without being
            checked.
        """
        expect: 'every kind of event `LampEvent` permits has an example in `EXAMPLES`'
            LampEvent.permittedSubclasses
                     .findAll { !it.interface }
                     .every { kind -> EXAMPLES.any { kind.isInstance(it) } }
    }

    def '`LampEvent.fromJson` returns no event for a line it does not know, rather than failing'() {
        reportInfo """
            A program built on oillamp reads the engine's standard output one line of JSON at a
            time with `LampEvent.fromJson`. It may read from a newer oillamp than it was built
            with, or receive a line that was cut short. Either way `fromJson` returns an empty
            `Optional`, so that the program carries on with the next line.
        """
        expect: '`fromJson` returns an empty `Optional` for the line'
            LampEvent.fromJson(line).isEmpty()

        where:
            line << ['', 'not json', '{}', '{"type":"FromTheFuture","x":1}', '{"type":"Ok","area":"x"}',
                     '{"type":"Failure","problem":{"code":{"value":"nonsense"}}}']
    }

    def 'A session\'s state from an engine that did not yet publish web servers reads with none'() {
        reportInfo """
            Let's consider a program built on oillamp that joins a session an older oillamp
            started, and reads its events with `LampEvent.fromJson`. That engine's
            `SessionStateChanged` events have no `webPorts`, because it published no web servers.
            They read as a state with an empty list of web ports, rather than not at all: the
            program learns that the session runs, and that nothing is published.
        """
        expect: 'a `SessionStateChanged` without `webPorts` reads back with an empty list'
            LampEvent.fromJson('{"type":"SessionStateChanged","status":{"state":"running","detail":"up","uptime":"PT2M","extraShells":1}}') ==
                    Optional.of(new LampEvent.SessionStateChanged(
                            new LampSessionStatus('running', 'up', Duration.ofMinutes(2), 1, Tuple.of(LampWebPort))))
    }

    def 'A web port from a session that did not yet report the listening program still reaches the follower'() {
        reportInfo """
            A newer oillamp can follow a session that was already running when it was updated.
            The older supervisor's state and publishing events still carry the browser link, and
            its publishing questions can still be answered. Only the listening program is unknown.
        """
        expect: 'the older event reads with an empty program'
            LampEvent.fromJson(line) == Optional.of(event)

        where:
            line | event
            '{"type":"SessionStateChanged","status":{"state":"running","detail":"your shell is connected","uptime":"PT0.223431727S","extraShells":0,"webPorts":[{"name":"opencode","sandboxPort":4096,"hostPort":46457,"link":"http://5vjhpyiq.localhost:46457/"}]}}' |
                    new LampEvent.SessionStateChanged(new LampSessionStatus('running', 'your shell is connected',
                            Duration.parse('PT0.223431727S'), 0, Tuple.of(LampWebPort, LEGACY_WEB_PORT)))
            '{"type":"WebPublished","port":{"name":"opencode","sandboxPort":4096,"hostPort":46457,"link":"http://5vjhpyiq.localhost:46457/"},"openedByTheAgent":false}' |
                    new LampEvent.WebPublished(LEGACY_WEB_PORT, false)
            '{"type":"WebPortAsked","question":"question-1","sandboxPort":5173,"what":"Publish port 5173?"}' |
                    new LampEvent.WebPortAsked(new LampId.Question('question-1'), 5173, 'Publish port 5173?', '')
    }

}
