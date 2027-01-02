package dev.gui.genie;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import dev.gui.model.Conversation;
import dev.gui.model.History;
import dev.gui.model.HostAccess;
import dev.gui.model.Recurrence;
import dev.gui.model.Schedule;
import dev.gui.pi.PiEvent;
import dev.lamp.Lamp;
import dev.cli.LampEvent;
import dev.cli.LampAcpConversations;
import dev.cli.LampConfig;
import dev.cli.LampAguiClient;
import dev.cli.LampAguiServer;
import dev.cli.LampAguiServing;
import dev.cli.LampNetworkDecision;
import dev.cli.LampAgentProgress;
import dev.cli.LampBranch;
import dev.cli.LampConversation;
import dev.cli.LampHostAccess;
import dev.cli.LampHostAccessGuards;
import dev.cli.LampId;
import dev.cli.LampJob;
import dev.cli.LampJobAuthor;
import dev.cli.LampMessage;
import dev.cli.LampRunOutcome;
import dev.cli.LampSave;
import dev.cli.LampSaveKind;
import dev.cli.LampSaveOnBranches;
import dev.cli.LampWebPort;
import dev.cli.LampWebPublishing;

import sprouts.Association;
import sprouts.Tuple;

/// Turns what the Lamp API reports into the values the chat and the tree are drawn from.
final class LampApiConversionUtil {

    private LampApiConversionUtil() {}

    /// A conversation as the tree of conversations shows it: only which entries are questions.
    static Conversation conversation(LampConversation conversation) {
        Tuple<Conversation.Step> steps = Tuple.of(Conversation.Step.class);
        for (LampConversation.Entry entry : conversation.entries()) {
            boolean asked = entry.message() instanceof LampMessage.ToAgent;
            steps = steps.add(new Conversation.Step(entry.id().value(), entry.parent().map(LampId.Message::value).orElse(""), asked,
                    asked ? entry.message().text() : ""));
        }
        return new Conversation(conversation.id().value(), conversation.file(), conversation.name(),
                conversation.modified().toString(), steps, conversation.job().map(LampId.Job::value).orElse(""));
    }

    /// The questions and answers from the start of `conversation` to `leaf`, as the chat shows them.
    /// A failed answer becomes two lines: what the genie said before it failed, if anything, and
    /// the error.
    static PiEvent.History history(LampConversation conversation, String leaf) {
        return history(conversation, leaf, _ -> Tuple.of(dev.gui.model.ChatAttachment.class));
    }

    static PiEvent.History history(java.nio.file.Path lamp, LampConversation conversation, String leaf) {
        return history(conversation, leaf, id -> ChatAttachments.read(lamp, conversation, id));
    }

    private static PiEvent.History history(LampConversation conversation, String leaf,
                                           java.util.function.Function<String, Tuple<dev.gui.model.ChatAttachment>> attachments) {
        Tuple<PiEvent.History.Line> lines = Tuple.of(PiEvent.History.Line.class);
        Tuple<LampConversation.Entry> line = entryNamed(conversation, leaf).map(entry -> conversation.lineTo(entry.id()))
                .orElse(Tuple.of(LampConversation.Entry.class));
        for (LampConversation.Entry entry : line) {
            String id = entry.id().value();
            switch (entry.message()) {
                case LampMessage.ToAgent toAgent ->
                    lines = lines.add(new PiEvent.History.Line(true, toAgent.text(), id, false, false, "", attachments.apply(id)));
                case LampMessage.FromAgent fromAgent -> {
                    String model = fromAgent.model().orElse("");
                    if (!fromAgent.text().isBlank())
                        lines = lines.add(new PiEvent.History.Line(false, fromAgent.text(), id, !fromAgent.toolCalls().isEmpty(), false, model));
                    String error = fromAgent.failure().orElse("");
                    if (!error.isBlank())
                        lines = lines.add(new PiEvent.History.Line(false, error, id, false, true, model));
                }
                case LampMessage.ToolResult _ -> { }
            }
        }
        return new PiEvent.History(lines, leaf);
    }

    /// The entry of `conversation` whose message has the id `id`, as Genies keeps it, as text.
    static Optional<LampConversation.Entry> entryNamed(LampConversation conversation, String id) {
        return conversation.entries().stream().filter(entry -> entry.id().value().equals(id)).findFirst();
    }

    /// How much of a tool's output the chat is given, as oillamp cut it before it reported it whole.
    private static final int TOOL_OUTPUT_SHOWN = 4_000;

    /// Empty for [LampAgentProgress.ConversationOpened], which the runner handles itself, and for
    /// the progress the chat does not show. `said` holds the text of each message of the agent's
    /// until it ends, which its [LampAgentProgress.MessageFromAgentEnded] reports as a whole; it is
    /// what [#saidAfter] made of the progress before this one.
    static Optional<PiEvent> chatEventFor(LampAgentProgress progress, Association<LampId.Message, Tuple<String>> said) {
        return switch (progress) {
            case LampAgentProgress.MessageFromAgentText text -> Optional.of(new PiEvent.Said(text.delta()));
            case LampAgentProgress.ReasoningText reasoning -> Optional.of(new PiEvent.Thinking(reasoning.delta()));
            case LampAgentProgress.MessageFromAgentEnded ended -> {
                Optional<Tuple<String>> text = said.get(ended.messageId());
                yield Optional.of(new PiEvent.Answered(ended.failure().isPresent() || text.isEmpty() ? "" : String.join("", text.get()),
                        ended.failure().orElse(""), 0, ended.model().orElse("")));
            }
            case LampAgentProgress.ToolCallEnded ended -> Optional.of(new PiEvent.ToolStarted(ended.call().id().value(),
                    ended.call().name(), ended.call().summary(), ended.call().input()));
            case LampAgentProgress.ToolResult result -> Optional.of(new PiEvent.ToolFinished(result.toolCallId().value(), result.failed(),
                    result.text().length() <= TOOL_OUTPUT_SHOWN ? result.text() : result.text().substring(0, TOOL_OUTPUT_SHOWN) + "\n[…]"));
            case LampAgentProgress.Retrying retrying -> Optional.of(new PiEvent.Retrying(retrying.attempt(), retrying.most(), retrying.why()));
            case LampAgentProgress.SubagentsChanged changed -> Optional.of(new PiEvent.Subagents(changed.toolCallId().value(),
                    changed.subagents().mapTo(PiEvent.Subagents.Subagent.class, subagent -> new PiEvent.Subagents.Subagent(
                            subagent.name(), PiEvent.Subagents.State.valueOf(subagent.state().name()),
                            subagent.lastTool(), subagent.error().orElse("")))));
            case LampAgentProgress.ConversationOpened _, LampAgentProgress.MessageToAgent _,
                 LampAgentProgress.MessageFromAgentStarted _, LampAgentProgress.ToolCallStarted _,
                 LampAgentProgress.ToolCallArguments _, LampAgentProgress.ClientToolWaiting _,
                 LampAgentProgress.StateChanged _ -> Optional.empty();
        };
    }

    /// Nothing said yet in any message of the agent's, for [#saidAfter] and [#chatEventFor].
    @SuppressWarnings("unchecked")
    static final Association<LampId.Message, Tuple<String>> NOTHING_SAID =
            Association.between(LampId.Message.class, (Class<Tuple<String>>) (Class<?>) Tuple.class);

    /// What the agent said so far in each of its messages being written, once it reported
    /// `progress`: a message's text grows with each piece of it, and is forgotten as it ends.
    static Association<LampId.Message, Tuple<String>> saidAfter(LampAgentProgress progress, Association<LampId.Message, Tuple<String>> said) {
        return switch (progress) {
            case LampAgentProgress.MessageFromAgentText text ->
                said.put(text.messageId(), said.get(text.messageId()).orElse(Tuple.of(String.class)).add(text.delta()));
            case LampAgentProgress.MessageFromAgentEnded ended -> said.remove(ended.messageId());
            default -> said;
        };
    }

    // ─── the schedule ──────────────────────────────────────────────────────────────────────

    /// How oillamp writes the time of a job that runs once, after `once at `, on the clock of
    /// the schedule's zone.
    private static final DateTimeFormatter ONCE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

    static Schedule.Job job(LampJob job, ZoneId zone) {
        boolean once = job.when().startsWith("once at ");
        Optional<Instant> at = Optional.empty();
        if (once) {
            try {
                at = Optional.of(LocalDateTime.parse(job.when().substring("once at ".length()), ONCE).atZone(zone).toInstant());
            } catch (DateTimeParseException unreadable) {
                at = job.next();
            }
        }
        return new Schedule.Job(job.id().value(), once ? Optional.empty() : Optional.of(Recurrence.of(job.when())), at,
                job.next(), job.upcoming(), job.prompt(), job.author() == LampJobAuthor.AGENT,
                job.expires(), job.enabled());
    }

    static Tuple<Schedule.Job> jobs(LampEvent.Schedule schedule) {
        ZoneId zone = ZoneId.of(schedule.zone());
        return schedule.jobs().mapTo(Schedule.Job.class, job -> job(job, zone));
    }

    /// The runs jobs had, from the lamp's snapshots, the most recent last. A run's last snapshot
    /// says which job it was, how it ended, and holds what the genie said last below its first line.
    static Tuple<Schedule.Run> runs(Tuple<LampSave> snapshots) {
        Tuple<Schedule.Run> runs = Tuple.of(Schedule.Run.class);
        for (LampSave snapshot : snapshots.reversed()) {
            if (snapshot.kind() != LampSaveKind.RUN || snapshot.job().isEmpty() || snapshot.run().isEmpty()) continue;
            int body = snapshot.message().indexOf("\n\n");
            String said = body < 0 ? "" : snapshot.message().substring(body + 2).strip();
            runs = runs.add(new Schedule.Run(snapshot.run().get().value(), snapshot.job().get().value(), snapshot.at(),
                    snapshot.outcome().map(LampApiConversionUtil::outcome).orElse(Schedule.Outcome.FAILED), said,
                    snapshot.conversation().map(LampId.Conversation::value)));
        }
        return runs;
    }

    static Schedule.Outcome outcome(LampRunOutcome outcome) {
        return switch (outcome) {
            case FINISHED -> Schedule.Outcome.FINISHED;
            case FAILED, CONFLICT -> Schedule.Outcome.FAILED;
            case TIMED_OUT -> Schedule.Outcome.TIMED_OUT;
            case INTERRUPTED, CANCELLED -> Schedule.Outcome.STOPPED;
        };
    }

    // ─── the history ───────────────────────────────────────────────────────────────────────

    /// The lamp's snapshots on every branch as the history page shows them, newest first, as
    /// oillamp lists them, each with the branches it is on.
    static Tuple<History.Moment> moments(Tuple<LampSaveOnBranches> snapshots) {
        Tuple<History.Moment> moments = Tuple.of(History.Moment.class);
        for (LampSaveOnBranches listed : snapshots) {
            LampSave snapshot = listed.snapshot();
            History.Kind kind = switch (snapshot.kind()) {
                case STARTUP -> History.Kind.WOKE;
                case SHUTDOWN -> History.Kind.SLEPT;
                case RUNNING, IDLE -> History.Kind.SAVED;
                case BEFORE_RUN -> History.Kind.BEFORE_RUN;
                case RUN -> History.Kind.RAN;
                case CHAT -> History.Kind.CHATTED;
                case BEFORE_RESTORE -> History.Kind.BEFORE_GOING_BACK;
                case BEFORE_SWITCH -> History.Kind.BEFORE_SWITCHING;
                case RESTORE -> History.Kind.WENT_BACK;
            };
            moments = moments.add(new History.Moment(snapshot.id().value(), snapshot.at(), kind, snapshot.message(),
                    snapshot.run().map(LampId.Run::value).orElse(""), snapshot.job().map(LampId.Job::value).orElse(""),
                    snapshot.outcome().map(LampApiConversionUtil::outcome), snapshot.conversation().map(LampId.Conversation.Full::value).orElse(""),
                    listed.branches().mapTo(String.class, LampId.Branch::value)));
        }
        return moments;
    }

    /// The lamp's branches as the history page shows them.
    static Tuple<History.Branch> branches(Tuple<LampBranch> branches) {
        Tuple<History.Branch> shown = Tuple.of(History.Branch.class);
        for (LampBranch branch : branches)
            shown = shown.add(new History.Branch(branch.name().value(), branch.current(), branch.newest().map(save -> save.id().value()).orElse("")));
        return shown;
    }

    /// What oillamp deleted to keep a history within its size, as the history page tells it.
    static History.Pruned pruned(LampEvent.HistoryPruned pruned) {
        return new History.Pruned(pruned.removed().size(), pruned.bytesFreed(), pruned.remainingBytes(), pruned.limitBytes());
    }

    /// What deleting the snapshots saved longest ago would delete, as the history page asks the user.
    static History.Plan.Prune pruning(LampEvent.HistoryPrunePlanned planned) {
        Tuple<String> branches = Tuple.of(String.class);
        for (LampSaveOnBranches removed : planned.removed()) branches = branches.addAll(removed.branches().mapTo(String.class, LampId.Branch::value));
        return new History.Plan.Prune(planned.removed().size(), branches.makeDistinct().sort(String::compareTo), planned.bytesFreed());
    }

    /// A lamp's host access as its page shows it, with `web`: the same values, each allowlist
    /// one folder per line.
    static HostAccess.Rules rules(LampConfig.HostAccess access, HostAccess.Web web) {
        return HostAccess.Rules.of(may(access.may()), guards(access.guards()), access.readAllowlist(), access.changeAllowlist(),
                                   access.checkerInstructions(), web);
    }

    /// The rules the page shows, as the lamp's file keeps them under `[host_access]`.
    static LampConfig.HostAccess hostAccess(HostAccess.Rules rules) {
        return new LampConfig.HostAccess(may(rules.may()), guards(rules.guards()), rules.readFolders(), rules.changeFolders(),
                                   rules.checkerInstructions());
    }

    /// Which web servers the lamp's file lets this computer's browser open, as the page shows it.
    static HostAccess.Web web(LampConfig.Web web) {
        return new HostAccess.Web(publish(web.publish()),
                web.ports().mapTo(HostAccess.ListedPort.class, port -> new HostAccess.ListedPort(port.name(), port.sandboxPort())));
    }

    /// The web servers the page shows, as the lamp's file keeps them under `[web]`.
    static LampConfig.Web web(HostAccess.Web web) {
        return new LampConfig.Web(publish(web.publish()),
                web.ports().mapTo(LampConfig.Web.ListedPort.class, port -> new LampConfig.Web.ListedPort(port.name(), port.sandboxPort())));
    }

    /// The access page's drafts use text for lists and addresses so the user can edit them.
    static HostAccess.Rules rules(LampConfig config, Map<String, McpTokens.Credential> pasted) {
        var network = config.network();
        var agui = config.agui();
        return rules(config.hostAccess(), web(config.web()))
            .withNetwork(new HostAccess.Network(HostAccess.Decision.valueOf(network.byDefault().name()),
                network.logAllowed(), network.consoleDenied(),
                network.rules().mapTo(HostAccess.Rule.class, rule -> new HostAccess.Rule(rule.label(),
                    HostAccess.Decision.valueOf(rule.action().name()), HostAccess.lines(rule.hosts()),
                    HostAccess.lines(rule.ports()), HostAccess.lines(rule.cidrs()))),
                network.forwards().mapTo(HostAccess.Forward.class, forward ->
                    new HostAccess.Forward(forward.name(), forward.port(), forward.target()))))
            .withMcpServers(mcpServers(network.mcp(), pasted))
            .withAgui(agui(agui))
            .withAcp(acp(config.acp()));
    }

    /// An `[acp]` table, as the page shows it.
    private static HostAccess.Acp acp(LampConfig.Acp acp) {
        return new HostAccess.Acp(acp.clientMayConnect(), HostAccess.AcpConversations.valueOf(acp.clientMaySeeConversations().name()),
            acp.clientMaySendPictures(), acp.clientMaySendFileContents(), acp.clientMayApproveHostAccess(),
            HostAccess.lines(acp.clientMayProvideMcpServers()));
    }

    /// An `[agui]` table, as the page shows it.
    static HostAccess.Agui agui(LampConfig.Agui agui) {
        return new HostAccess.Agui(HostAccess.Serving.valueOf(agui.serve().name()),
            String.valueOf(agui.port()), agui.tokensAsSha256(), agui.logins(), HostAccess.lines(agui.allowedWebOrigins()),
            HostAccess.lines(agui.hosts()));
    }

    /// The AG-UI server a lamp's session runs, as the page shows it.
    static Optional<HostAccess.AguiServer> aguiServer(Optional<LampAguiServer> server) {
        return server.map(it -> new HostAccess.AguiServer(it.address().toString(), agui(it.settings()),
            it.clients().mapTo(HostAccess.AguiClient.class, client ->
                new HostAccess.AguiClient(client.program(), answer(client.answer()), client.requests(), client.last()))));
    }

    private static HostAccess.AguiAnswer answer(LampAguiClient.Answer answer) {
        return switch (answer) {
            case LampAguiClient.Answer.Served served -> new HostAccess.AguiAnswer.Served(served.token(), served.username());
            case LampAguiClient.Answer.NoToken _ -> new HostAccess.AguiAnswer.NoToken();
            case LampAguiClient.Answer.UnknownToken _ -> new HostAccess.AguiAnswer.UnknownToken();
            case LampAguiClient.Answer.TooManyUnknownTokens _ -> new HostAccess.AguiAnswer.TooManyUnknownTokens();
            case LampAguiClient.Answer.OriginNotAllowed refused -> new HostAccess.AguiAnswer.OriginNotAllowed(refused.origin());
            case LampAguiClient.Answer.HostNotServed refused -> new HostAccess.AguiAnswer.HostNotServed(refused.host());
        };
    }

    static Tuple<HostAccess.McpServer> mcpServers(Tuple<LampConfig.Network.McpServer> servers, Map<String, McpTokens.Credential> pasted) {
        return servers.mapTo(HostAccess.McpServer.class, server -> new HostAccess.McpServer(server.name(), server.url().toString(),
                server.description(), server.bearerTokenEnv(), McpTokens.forServer(pasted, server.name(), server.url())
                    .map(dev.cli.CliCommand.Secret::value).orElse("")));
    }

    private static Tuple<LampConfig.Network.McpServer> mcpServers(Tuple<HostAccess.McpServer> servers) {
        return servers.mapTo(LampConfig.Network.McpServer.class, server -> new LampConfig.Network.McpServer(server.name().strip(),
                server.address().orElseThrow(), server.tokenEnv().strip(), server.description().strip()));
    }

    static Map<String, McpTokens.Credential> tokens(Tuple<HostAccess.McpServer> servers) {
        Map<String, McpTokens.Credential> tokens = new LinkedHashMap<>();
        for (HostAccess.McpServer server : servers)
            if (!server.token().isBlank()) tokens.put(server.name().strip(),
                new McpTokens.Credential(server.address().orElseThrow(), new dev.cli.CliCommand.Secret(server.token().strip())));
        return Map.copyOf(tokens);
    }

    /// Send only the edited values; in particular a Web edit never writes [[network.mcp]].
    static LampConfig.Patch accessPatch(HostAccess.Rules saved, HostAccess.Rules wanted) {
        var patch = LampConfig.Patch.none();
        var before = hostAccess(saved);
        var after = hostAccess(wanted);
        if (!before.equals(after)) patch = patch.withHostAccess(new LampConfig.HostAccessPatch(
                changed(before.may(), after.may()), changed(before.guards(), after.guards()),
                changed(before.readAllowlist(), after.readAllowlist()), changed(before.changeAllowlist(), after.changeAllowlist()),
                changed(before.checkerInstructions(), after.checkerInstructions())));
        if (!saved.web().equals(wanted.web())) {
            var old = web(saved.web());
            var next = web(wanted.web());
            patch = patch.withWeb(new LampConfig.WebPatch(changed(old.publish(), next.publish()), changed(old.ports(), next.ports())));
        }
        var old = saved.network();
        var next = wanted.network();
        var mcp = changed(saved.mcpServers(), wanted.mcpServers()).flatMap(servers ->
            changed(mcpServers(saved.mcpServers()), mcpServers(servers)));
        if (!old.equals(next) || mcp.isPresent())
            patch = patch.withNetwork(new LampConfig.NetworkPatch(
                changed(old.byDefault(), next.byDefault()).map(it -> LampNetworkDecision.valueOf(it.name())),
                changed(old.logAllowed(), next.logAllowed()), changed(old.consoleDenied(), next.consoleDenied()),
                changed(old.rules(), next.rules()).map(rules -> rules.mapTo(LampConfig.Network.Rule.class, rule ->
                    new LampConfig.Network.Rule(rule.label().strip(), LampNetworkDecision.valueOf(rule.action().name()),
                        rule.hostList(), rule.portList(), rule.cidrList()))),
                changed(old.forwards(), next.forwards()).map(forwards -> forwards.mapTo(LampConfig.Network.Forward.class, forward ->
                    new LampConfig.Network.Forward(forward.name(), forward.port(), forward.target()))), mcp));
        var priorAgui = saved.agui();
        var agui = wanted.agui();
        if (!priorAgui.equals(agui)) {
            var hosts = agui.serve() == HostAccess.Serving.OPEN || agui.serve() == HostAccess.Serving.OFF
                ? HostAccess.lines(agui.hosts()) : Tuple.of(String.class);
            patch = patch.withAgui(new LampConfig.AguiPatch(
                changed(priorAgui.serve(), agui.serve()).map(it -> LampAguiServing.valueOf(it.name())),
                priorAgui.serve() == HostAccess.Serving.OFF && agui.serve() != HostAccess.Serving.OFF
                    ? agui.portNumber() : changed(priorAgui.portNumber(), agui.portNumber()).flatMap(it -> it),
                changed(priorAgui.hashes(), agui.hashes()),
                changed(priorAgui.logins(), agui.logins()),
                changed(HostAccess.lines(priorAgui.origins()), HostAccess.lines(agui.origins())),
                changed(HostAccess.lines(priorAgui.hosts()), hosts)));
        }
        var priorAcp = saved.acp();
        var acp = wanted.acp();
        if (!priorAcp.equals(acp))
            patch = patch.withAcp(new LampConfig.AcpPatch(
                changed(priorAcp.connect(), acp.connect()),
                changed(priorAcp.conversations(), acp.conversations()).map(it -> LampAcpConversations.valueOf(it.name())),
                changed(priorAcp.pictures(), acp.pictures()), changed(priorAcp.fileContents(), acp.fileContents()),
                changed(priorAcp.approveHostAccess(), acp.approveHostAccess()),
                changed(HostAccess.lines(priorAcp.mcpServers()), HostAccess.lines(acp.mcpServers()))));
        return patch;
    }

    private static <T> Optional<T> changed(T before, T after) {
        return before.equals(after) ? Optional.empty() : Optional.of(after);
    }

    /// The web servers a lamp's session published, as the page lists them.
    static Tuple<HostAccess.WebPort> webPorts(Tuple<LampWebPort> published) {
        return published.mapTo(HostAccess.WebPort.class, port -> new HostAccess.WebPort(port.name(), port.sandboxPort(), port.link(), port.program()));
    }

    private static HostAccess.Publish publish(LampWebPublishing publish) {
        return switch (publish) {
            case OFF -> HostAccess.Publish.OFF;
            case LISTED -> HostAccess.Publish.LISTED;
            case ASK -> HostAccess.Publish.ASK;
            case ANY -> HostAccess.Publish.ANY;
        };
    }

    private static LampWebPublishing publish(HostAccess.Publish publish) {
        return switch (publish) {
            case OFF -> LampWebPublishing.OFF;
            case LISTED -> LampWebPublishing.LISTED;
            case ASK -> LampWebPublishing.ASK;
            case ANY -> LampWebPublishing.ANY;
        };
    }

    private static HostAccess.May may(LampHostAccess may) {
        return switch (may) {
            case NOTHING -> HostAccess.May.NOTHING;
            case MAY_READ -> HostAccess.May.READ;
            case MAY_READ_CHANGE -> HostAccess.May.READ_CHANGE;
            case MAY_READ_CHANGE_RUN -> HostAccess.May.READ_CHANGE_RUN;
        };
    }

    private static LampHostAccess may(HostAccess.May may) {
        return switch (may) {
            case NOTHING -> LampHostAccess.NOTHING;
            case READ -> LampHostAccess.MAY_READ;
            case READ_CHANGE -> LampHostAccess.MAY_READ_CHANGE;
            case READ_CHANGE_RUN -> LampHostAccess.MAY_READ_CHANGE_RUN;
        };
    }

    private static HostAccess.Guards guards(LampHostAccessGuards guards) {
        return switch (guards) {
            case ALLOWLISTS -> HostAccess.Guards.ALLOWLISTS;
            case ALLOWLISTS_CHECKER -> HostAccess.Guards.ALLOWLISTS_CHECKER;
            case ALLOWLISTS_CHECKER_USER -> HostAccess.Guards.ALLOWLISTS_CHECKER_USER;
        };
    }

    private static LampHostAccessGuards guards(HostAccess.Guards guards) {
        return switch (guards) {
            case ALLOWLISTS -> LampHostAccessGuards.ALLOWLISTS;
            case ALLOWLISTS_CHECKER -> LampHostAccessGuards.ALLOWLISTS_CHECKER;
            case ALLOWLISTS_CHECKER_USER -> LampHostAccessGuards.ALLOWLISTS_CHECKER_USER;
        };
    }
}
