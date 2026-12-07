package dev.gui.genie;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Optional;

import dev.gui.model.Conversation;
import dev.gui.model.History;
import dev.gui.model.HostAccess;
import dev.gui.model.Recurrence;
import dev.gui.model.Schedule;
import dev.gui.pi.PiEvent;
import dev.lamp.Lamp;
import dev.lamp.LampEvent;
import dev.lamp.LampAgentProgress;
import dev.lamp.LampBranch;
import dev.lamp.LampConversation;
import dev.lamp.LampHostAccess;
import dev.lamp.LampHostAccessGuards;
import dev.lamp.LampId;
import dev.lamp.LampJob;
import dev.lamp.LampJobAuthor;
import dev.lamp.LampMessage;
import dev.lamp.LampAguiServing;
import dev.lamp.LampNetworkDecision;
import dev.lamp.LampRunOutcome;
import dev.lamp.LampSave;
import dev.lamp.LampSaveKind;
import dev.lamp.LampSaveOnBranches;
import dev.lamp.LampWebPort;
import dev.lamp.LampWebPublishing;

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
        Tuple<PiEvent.History.Line> lines = Tuple.of(PiEvent.History.Line.class);
        Tuple<LampConversation.Entry> line = entryNamed(conversation, leaf).map(entry -> conversation.lineTo(entry.id()))
                .orElse(Tuple.of(LampConversation.Entry.class));
        for (LampConversation.Entry entry : line) {
            String id = entry.id().value();
            switch (entry.message()) {
                case LampMessage.ToAgent toAgent ->
                    lines = lines.add(new PiEvent.History.Line(true, toAgent.text(), id, false, false, ""));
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
    /// until it ends, which its [LampAgentProgress.MessageFromAgentEnded] reports as a whole.
    static Optional<PiEvent> chatEventFor(LampAgentProgress progress, Map<LampId.Message, StringBuilder> said) {
        return switch (progress) {
            case LampAgentProgress.MessageFromAgentText text -> {
                said.computeIfAbsent(text.messageId(), _ -> new StringBuilder()).append(text.delta());
                yield Optional.of(new PiEvent.Said(text.delta()));
            }
            case LampAgentProgress.ReasoningText reasoning -> Optional.of(new PiEvent.Thinking(reasoning.delta()));
            case LampAgentProgress.MessageFromAgentEnded ended -> {
                StringBuilder text = said.remove(ended.messageId());
                yield Optional.of(new PiEvent.Answered(ended.failure().isPresent() || text == null ? "" : text.toString(),
                        ended.failure().orElse(""), 0, ended.model().orElse("")));
            }
            case LampAgentProgress.ToolCallEnded ended -> Optional.of(new PiEvent.ToolStarted(ended.call().id().value(),
                    ended.call().name(), ended.call().summary(), ended.call().input()));
            case LampAgentProgress.ToolResult result -> Optional.of(new PiEvent.ToolFinished(result.toolCallId().value(), result.failed(),
                    result.text().length() <= TOOL_OUTPUT_SHOWN ? result.text() : result.text().substring(0, TOOL_OUTPUT_SHOWN) + "\n[…]"));
            case LampAgentProgress.Retrying retrying -> Optional.of(new PiEvent.Retrying(retrying.attempt(), retrying.most(), retrying.why()));
            case LampAgentProgress.ConversationOpened _, LampAgentProgress.MessageToAgent _,
                 LampAgentProgress.MessageFromAgentStarted _, LampAgentProgress.ToolCallStarted _,
                 LampAgentProgress.ToolCallArguments _, LampAgentProgress.ClientToolWaiting _,
                 LampAgentProgress.StateChanged _ -> Optional.empty();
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
    static Tuple<Schedule.Run> runs(List<LampSave> snapshots) {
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
    static Tuple<History.Moment> moments(List<LampSaveOnBranches> snapshots) {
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
                    snapshot.outcome().map(LampApiConversionUtil::outcome), snapshot.conversation().map(LampId.Conversation::value).orElse(""),
                    listed.branches()));
        }
        return moments;
    }

    /// The lamp's branches as the history page shows them.
    static Tuple<History.Branch> branches(List<LampBranch> branches) {
        Tuple<History.Branch> shown = Tuple.of(History.Branch.class);
        for (LampBranch branch : branches)
            shown = shown.add(new History.Branch(branch.name(), branch.current(), branch.newest().map(save -> save.id().value()).orElse("")));
        return shown;
    }

    /// What oillamp deleted to keep a history within its size, as the history page tells it.
    static History.Pruned pruned(LampEvent.HistoryPruned pruned) {
        return new History.Pruned(pruned.removed().size(), pruned.bytesFreed(), pruned.remainingBytes(), pruned.limitBytes());
    }

    /// What deleting the snapshots saved longest ago would delete, as the history page asks the user.
    static History.Plan.Prune pruning(LampEvent.HistoryPrunePlanned planned) {
        Tuple<String> branches = Tuple.of(String.class);
        for (LampSaveOnBranches removed : planned.removed()) branches = branches.addAll(removed.branches());
        return new History.Plan.Prune(planned.removed().size(), branches.makeDistinct().sort(String::compareTo), planned.bytesFreed());
    }

    /// A lamp's host access as its page shows it, with `web`: the same values, each allowlist
    /// one folder per line.
    static HostAccess.Rules rules(Lamp.HostAccess access, HostAccess.Web web) {
        return HostAccess.Rules.of(may(access.may()), guards(access.guards()), access.readAllowlist(), access.changeAllowlist(),
                                   access.checkerInstructions(), web);
    }

    /// The rules the page shows, as the lamp's file keeps them under `[host_access]`.
    static Lamp.HostAccess hostAccess(HostAccess.Rules rules) {
        return new Lamp.HostAccess(may(rules.may()), guards(rules.guards()), rules.readFolders(), rules.changeFolders(),
                                   rules.checkerInstructions());
    }

    /// Which web servers the lamp's file lets this computer's browser open, as the page shows it.
    static HostAccess.Web web(Lamp.Web web) {
        return new HostAccess.Web(publish(web.publish()),
                web.ports().mapTo(HostAccess.ListedPort.class, port -> new HostAccess.ListedPort(port.name(), port.sandboxPort())));
    }

    /// The web servers the page shows, as the lamp's file keeps them under `[web]`.
    static Lamp.Web web(HostAccess.Web web) {
        return new Lamp.Web(publish(web.publish()),
                web.ports().mapTo(Lamp.Web.ListedPort.class, port -> new Lamp.Web.ListedPort(port.name(), port.sandboxPort())));
    }

    /// Where a lamp's sandbox may connect to, as the page shows it: each list of a rule one item
    /// per line.
    static HostAccess.Network network(Lamp.Network network) {
        return new HostAccess.Network(decision(network.byDefault()), network.logAllowed(), network.consoleDenied(),
                network.rules().mapTo(HostAccess.Rule.class, rule -> new HostAccess.Rule(rule.label(), decision(rule.action()),
                        HostAccess.lines(rule.hosts()), HostAccess.lines(rule.ports()), HostAccess.lines(rule.cidrs()))),
                network.forwards().mapTo(HostAccess.Forward.class, forward -> new HostAccess.Forward(forward.name(), forward.port(), forward.target())));
    }

    /// The network policy the page shows, as the lamp's file keeps it under `[network]`.
    static Lamp.Network network(HostAccess.Network network) {
        return new Lamp.Network(decision(network.byDefault()), network.logAllowed(), network.consoleDenied(),
                network.rules().mapTo(Lamp.Network.Rule.class, rule -> new Lamp.Network.Rule(rule.label().strip(), decision(rule.action()),
                        rule.hostList(), rule.portList(), rule.cidrList())),
                network.forwards().mapTo(Lamp.Network.Forward.class, forward -> new Lamp.Network.Forward(forward.name(), forward.port(), forward.target())));
    }

    /// The MCP servers a lamp's files list, as the page shows them, each with the token pasted
    /// for it among `pasted`, by name, if any.
    static Tuple<HostAccess.McpServer> mcpServers(Tuple<Lamp.McpServer> servers, Map<String, String> pasted) {
        return servers.mapTo(HostAccess.McpServer.class, server -> new HostAccess.McpServer(server.name(), server.url().toString(),
                server.description(), server.bearerTokenEnv(), pasted.getOrDefault(server.name(), "")));
    }

    /// The MCP servers the page shows, as the lamp's file keeps them: without the tokens pasted
    /// for them, which never go there.
    static Tuple<Lamp.McpServer> mcpServers(Tuple<HostAccess.McpServer> servers) {
        return servers.mapTo(Lamp.McpServer.class, server -> new Lamp.McpServer(server.name().strip(),
                server.address().orElseThrow(), server.tokenEnv().strip(), server.description().strip()));
    }

    /// The tokens pasted for `servers`, by name; a server without one has none.
    static Map<String, String> tokens(Tuple<HostAccess.McpServer> servers) {
        Map<String, String> tokens = new LinkedHashMap<>();
        for (HostAccess.McpServer server : servers)
            if (!server.token().isBlank()) tokens.put(server.name().strip(), server.token().strip());
        return Map.copyOf(tokens);
    }

    /// Whether other chat apps may talk to a lamp's genie, as the page shows it: the lists of
    /// web pages and names one per line.
    static HostAccess.Agui agui(Lamp.Agui agui) {
        return new HostAccess.Agui(HostAccess.Serving.valueOf(agui.serve().name()), String.valueOf(agui.port()),
                agui.tokensAsSha256(), HostAccess.lines(agui.allowedWebOrigins()), HostAccess.lines(agui.hosts()));
    }

    /// The `[agui]` table the page shows, as the lamp's file keeps it. Its names are written
    /// only for a server open to other machines, as oillamp refuses them otherwise; a port
    /// that is not one, which only a server that is off can have, is written as the default.
    static Lamp.Agui agui(HostAccess.Agui agui) {
        return new Lamp.Agui(LampAguiServing.valueOf(agui.serve().name()), agui.portNumber().orElse(7700), agui.hashes(),
                HostAccess.lines(agui.origins()),
                agui.serve() == HostAccess.Serving.OPEN ? HostAccess.lines(agui.hosts()) : Tuple.of(String.class));
    }

    private static HostAccess.Decision decision(LampNetworkDecision decision) {
        return switch (decision) {
            case ALLOW -> HostAccess.Decision.ALLOW;
            case DENY -> HostAccess.Decision.DENY;
        };
    }

    private static LampNetworkDecision decision(HostAccess.Decision decision) {
        return switch (decision) {
            case ALLOW -> LampNetworkDecision.ALLOW;
            case DENY -> LampNetworkDecision.DENY;
        };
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
