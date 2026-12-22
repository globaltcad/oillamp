package dev.cli;

import java.math.BigDecimal;
import java.net.URI;
import java.util.Optional;

import sprouts.Tuple;

/// A lamp's configuration as an application reads and changes it: the tables of its `oillamp.toml`
/// that a settings page has, with the user-wide file and the defaults filled in, so that nothing
/// in it is optional. [dev.cli.CliCommand.Config.ShowEffective] and [dev.cli.CliCommand.Config.Apply]
/// answer with it.
///
/// An application changes the configuration with a [Patch], which has the same shape with every
/// table and value optional, and sends it as [dev.cli.CliCommand.ConfigText.Patch].
///
/// Only the tables listed here are part of it for now; the others, such as `[display]` and
/// `[viewer]`, stay in the file as they are.
///
/// @param model     where the sandbox's model requests go
/// @param hostAccess what the agent may do on the host
/// @param network   where the sandbox may connect to, and the MCP servers its harnesses use
/// @param web       which web servers inside the sandbox the host's browser may open
/// @param agui      whether the session serves its agent over AG-UI, and to whom
/// @param acp       what a program that connects over ACP, such as an editor, may do
/// @param history   how far the history may grow
/// @param autosave  when oillamp saves the lamp by itself
/// @param schedule  whether jobs may wake the agent, and the limits on the jobs the agent adds
public record LampConfig(Model model, HostAccess hostAccess, Network network, Web web, Agui agui,
                         Acp acp, History history, Autosave autosave, Schedule schedule) {

    /// The `[model]` table: where oillamp sends the sandbox's model requests, and where it finds
    /// the key. Both stay on the host.
    ///
    /// @param service the model service, such as `https://api.eu.edenai.run`, or a model server
    ///                on this machine with the path of its API, such as `http://127.0.0.1:11434/v1`
    /// @param keyEnv  the host environment variable that holds the key, read when a session starts
    public record Model(URI service, String keyEnv) {}

    /// The values in the `[host_access]` table of a lamp's `oillamp.toml` that a person decides
    /// on.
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

    /// Where the sandbox may connect to: the `[network]` table of a lamp's `oillamp.toml`, with
    /// the MCP servers of `[[network.mcp]]`.
    ///
    /// Every connection from the sandbox goes through oillamp's egress proxy, on the host, which
    /// checks the rules from top to bottom; the first rule that matches decides, and `byDefault`
    /// decides for a connection that no rule matches. A forward is a fixed way to one address,
    /// outside the rules. A lamp whose file has no rules has oillamp's shipped ones, which refuse
    /// Eden AI's global endpoint and private, internal and loopback networks.
    ///
    /// @param byDefault     `default`: what happens to a connection no rule matches
    /// @param logAllowed    `log_allowed`: whether the network log records allowed connections
    ///                      too, not only refused ones
    /// @param consoleDenied `console_denied`: whether a refused connection is reported as it
    ///                      happens, in the session's events
    /// @param rules         `[[network.rules]]`, in the order they are checked
    /// @param forwards      `[[network.forwards]]`
    /// @param mcp           `[[network.mcp]]` of the lamp's own file: the MCP servers only this
    ///                      lamp has
    /// @param userWideMcp   `[[network.mcp]]` of the user's own configuration file, which every
    ///                      lamp has: read-only here. A lamp's server of the same name replaces
    ///                      one of these
    public record Network(LampNetworkDecision byDefault, boolean logAllowed, boolean consoleDenied,
                          Tuple<Rule> rules, Tuple<Forward> forwards, Tuple<McpServer> mcp,
                          Tuple<McpServer> userWideMcp) {

        /// One entry of `[[network.rules]]`. Every criterion it lists must match a connection
        /// for the rule to match; an empty list is no criterion, and a rule without any matches
        /// every connection.
        ///
        /// The engine refuses a blank label, a host other than an exact name, `*.example.com`
        /// or `*`, a port other than a number from 1 to 65535 or a range such as `8000-8100`,
        /// and a network other than an address with a prefix length, such as `10.0.0.0/8`.
        ///
        /// @param label  what the network log and the refused program's `403` quote
        /// @param action what happens to a connection the rule matches
        /// @param hosts  the host names it matches, such as `nexus.corp.example.com` or
        ///               `*.example.com`
        /// @param ports  the ports it matches, such as `443` or `8000-8100`
        /// @param cidrs  the networks it matches, such as `10.0.0.0/8` or `fc00::/7`
        public record Rule(String label, LampNetworkDecision action, Tuple<String> hosts,
                           Tuple<String> ports, Tuple<String> cidrs) {}

        /// One entry of `[[network.forwards]]`: a fixed way from `127.0.0.1:<port>` inside the
        /// sandbox to one address the host can reach, such as a company's model server. The rules
        /// do not apply to it.
        ///
        /// The engine refuses a name other than lowercase letters, digits and dashes, a port
        /// outside 1024–65535 or one of oillamp's own in the sandbox (3128, 3129 and 3130), a
        /// target other than `host:port`, and a name or port that two forwards share.
        ///
        /// @param name   what the forward is called
        /// @param port   the port inside the sandbox
        /// @param target where it leads, as `host:port`
        public record Forward(String name, int port, String target) {}

        /// One entry of `[[network.mcp]]`: an MCP server on the network that the agent's
        /// harnesses use, reached through oillamp, which sends the bearer token on the host so
        /// that it never enters the sandbox.
        ///
        /// The engine refuses a name other than up to 32 lowercase letters, digits and dashes,
        /// or `oillamp`, an address other than an `http://` or `https://` one with a host and no
        /// user name or fragment, and a name listed twice.
        ///
        /// @param name           what the harnesses call the server
        /// @param url            where the server takes its requests
        /// @param bearerTokenEnv the host environment variable that holds the token; empty for a
        ///                       server without one. A token an application hands to the engine
        ///                       with [dev.cli.CliCommand.At#withMcpToken] wins over it, and is
        ///                       never written to the file
        /// @param description    what the server offers, in a sentence, for the agent; may be empty
        public record McpServer(String name, URI url, String bearerTokenEnv, String description) {}
    }

    /// Which web servers inside a lamp's sandbox the host's browser may open: the `[web]` table
    /// of its `oillamp.toml`.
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

    /// Whether the lamp's session serves its agent over AG-UI, the protocol through which chat
    /// clients talk to an agent, and who may use the server: the `[agui]` table. Whoever can use
    /// the server can do what the agent can do, host access included, so every request needs a
    /// token, and a web page also an origin that is allowed.
    ///
    /// The other values are kept while `serve` is [LampAguiServing#OFF], so that turning the
    /// server on again needs no new token. Serving needs a port and at least one token or login.
    ///
    /// @param serve             whether, and to whom
    /// @param port              the TCP port on this machine the server listens on
    /// @param tokensAsSha256    `tokens_as_sha256`: the SHA-256 of each random token a client may
    ///                          send, as 64 hexadecimal digits each. A token itself is never stored
    /// @param logins            [#LOGINS_KEY]: the logins, each a username and the SHA-256 of the
    ///                          token a client makes from that username and a password, in the
    ///                          file's order; see [LampAguiToken]. Neither the password nor the
    ///                          token is ever stored
    /// @param allowedWebOrigins `allowed_web_origins`: the web pages that may use the server, such
    ///                          as `https://chat.example.com`; apps and scripts send no origin and
    ///                          need none
    /// @param hosts             `hosts`: the names other than `localhost` that the server answers
    ///                          to with [LampAguiServing#OPEN], such as `agent.example.com`
    /// @param identity          with [LampAguiServing#ANYWHERE], the lamp's address for the person's
    ///                          own devices: the 32 bytes of the public key in
    ///                          `.oillamp/keys/agui_ed25519.pub` in lowercase base32 (RFC 4648, no
    ///                          padding), 52 characters. A device that scans
    ///                          `lamp:<identity>#token=<token>` finds the lamp by it from anywhere.
    ///                          [dev.cli.CliCommand.Config.Apply] makes the key when the change sets
    ///                          `serve = "anywhere"` and the lamp has none yet, and so does a session
    ///                          that starts with it; [dev.cli.CliCommand.Config.ShowEffective] only
    ///                          reads it. Empty with the other values of `serve`, and while there is no
    ///                          usable key. Not in the lamp's file, so not in a [Patch]
    public record Agui(LampAguiServing serve, int port, Tuple<String> tokensAsSha256, Tuple<LampAguiToken.Login> logins,
                       Tuple<String> allowedWebOrigins, Tuple<String> hosts, Optional<String> identity) {

        /// The key of `[agui]` that lists the logins: `logins_as_sha256`, a table with a key for
        /// each username, whose value is the SHA-256 of the login's token, such as
        /// `logins_as_sha256 = { alice = "55187a7b…" }`.
        public static final String LOGINS_KEY = "logins_as_sha256";
    }

    /// What a program that connects over the Agent Client Protocol with `oillamp acp`, such as an
    /// editor, may do: the `[acp]` table. A change holds from the program's next request on, also
    /// while the lamp runs.
    ///
    /// @param clientMayConnect           whether `oillamp acp` serves this lamp at all
    /// @param clientMaySeeConversations  the conversations it may see, open, rename and delete
    /// @param clientMaySendPictures      whether a prompt may have pictures
    /// @param clientMaySendFileContents  whether a prompt may have the contents of files, and not only links to them
    /// @param clientMayApproveHostAccess whether the person is asked there about the agent's requests
    ///                                   to the host. Otherwise they answer elsewhere, as at a terminal
    /// @param clientMayProvideMcpServers the names of the program's MCP servers the agent may use. They run
    ///                                   on the host, outside the sandbox and the checks of `[host_access]`
    public record Acp(boolean clientMayConnect, LampAcpConversations clientMaySeeConversations,
                      boolean clientMaySendPictures, boolean clientMaySendFileContents, boolean clientMayApproveHostAccess,
                      Tuple<String> clientMayProvideMcpServers) {}

    /// How far a lamp's history may grow beyond its first snapshot: `[history].max_growth_gb`.
    ///
    /// @param maxGrowthGb in GB of 1024³ bytes, on all branches together; past it each save
    ///                    deletes the snapshots saved longest ago, and 0 never deletes one
    public record History(double maxGrowthGb) {}

    /// When oillamp saves a lamp by itself, so that it can go back there: the `[autosave]` table
    /// of its `oillamp.toml`. A save someone asks for, with [dev.cli.CliCommand.History.Save],
    /// happens whatever these say.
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

    /// Whether jobs may wake the agent while a session runs, and the limits on the jobs the agent
    /// adds for itself: the `[schedule]` table. The person's own jobs have no limits besides the
    /// run time.
    ///
    /// @param enabled                 whether jobs wake the agent at all
    /// @param maxAgentJobs            how many jobs the agent may have on the schedule at once
    /// @param minAgentIntervalMinutes the shortest time between two runs of one of the agent's jobs
    /// @param maxAgentDays            how long one of the agent's jobs may stay on the schedule
    /// @param maxAgentRunsPerDay      how many of the agent's jobs may run in any 24 hours
    /// @param maxRunMinutes           how long any run may take before it is stopped
    /// @param notesMaxKb              how large the agent's notes may grow, in kilobytes
    /// @param maxDelayMinutes         how late a job's run may start; a run found later is missed,
    ///                                not made. 0 for no limit
    public record Schedule(boolean enabled, int maxAgentJobs, int minAgentIntervalMinutes, int maxAgentDays,
                           int maxAgentRunsPerDay, int maxRunMinutes, int notesMaxKb, int maxDelayMinutes) {}

    /// `[model]`.
    public record ModelPatch(Optional<URI> service, Optional<String> keyEnv) {}

    /// `[host_access]`.
    public record HostAccessPatch(Optional<LampHostAccess> may, Optional<LampHostAccessGuards> guards,
                             Optional<Tuple<String>> readAllowlist, Optional<Tuple<String>> changeAllowlist,
                             Optional<String> checkerInstructions) {}

    /// `[network]`, without the user-wide MCP servers, which are not the lamp's to change.
    public record NetworkPatch(Optional<LampNetworkDecision> byDefault, Optional<Boolean> logAllowed,
                          Optional<Boolean> consoleDenied, Optional<Tuple<Network.Rule>> rules,
                          Optional<Tuple<Network.Forward>> forwards,
                          Optional<Tuple<Network.McpServer>> mcp) {}

    /// `[web]`.
    public record WebPatch(Optional<LampWebPublishing> publish, Optional<Tuple<Web.ListedPort>> ports) {}

    /// `[agui]`.
    public record AguiPatch(Optional<LampAguiServing> serve, Optional<Integer> port,
                       Optional<Tuple<String>> tokensAsSha256, Optional<Tuple<LampAguiToken.Login>> logins,
                       Optional<Tuple<String>> allowedWebOrigins, Optional<Tuple<String>> hosts) {}

    /// `[acp]`.
    public record AcpPatch(Optional<Boolean> clientMayConnect, Optional<LampAcpConversations> clientMaySeeConversations,
                      Optional<Boolean> clientMaySendPictures, Optional<Boolean> clientMaySendFileContents,
                      Optional<Boolean> clientMayApproveHostAccess, Optional<Tuple<String>> clientMayProvideMcpServers) {}

    /// `[history]`.
    public record HistoryPatch(Optional<Double> maxGrowthGb) {}

    /// `[autosave]`.
    public record AutosavePatch(Optional<Boolean> startup, Optional<Boolean> shutdown, Optional<Boolean> beforeRun,
                           Optional<Boolean> afterRun, Optional<Integer> chatQuietMinutes) {}

    /// `[schedule]`.
    public record SchedulePatch(Optional<Boolean> enabled, Optional<Integer> maxAgentJobs,
                           Optional<Integer> minAgentIntervalMinutes, Optional<Integer> maxAgentDays,
                           Optional<Integer> maxAgentRunsPerDay, Optional<Integer> maxRunMinutes,
                           Optional<Integer> notesMaxKb, Optional<Integer> maxDelayMinutes) {}

    /// A change to a lamp's configuration: the same tables and values as [LampConfig], each of
    /// them optional. What is empty is left as it is.
    ///
    /// A list that is present replaces the lamp's list as a whole: the rules, forwards and MCP
    /// servers of [Network], the listed ports of [Web] and the allowlists and tokens. That is
    /// how an entry is removed. An empty list, present, empties it.
    ///
    /// [dev.cli.CliCommand.ConfigText.Patch] sends it, as the TOML [#toToml()] writes.
    ///
    /// @param model      `[model]`
    /// @param hostAccess `[host_access]`
    /// @param network    `[network]`, with the lamp's own `[[network.mcp]]`
    /// @param web        `[web]`
    /// @param agui       `[agui]`
    /// @param acp        `[acp]`
    /// @param history    `[history]`
    /// @param autosave   `[autosave]`
    /// @param schedule   `[schedule]`
    public record Patch(Optional<ModelPatch> model, Optional<HostAccessPatch> hostAccess, Optional<NetworkPatch> network,
                        Optional<WebPatch> web, Optional<AguiPatch> agui, Optional<AcpPatch> acp, Optional<HistoryPatch> history,
                        Optional<AutosavePatch> autosave, Optional<SchedulePatch> schedule) {

        /// The patch that changes nothing.
        public static Patch none() {
            return new Patch(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                             Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
        }

        /// This patch with `changed` for `[model]`.
        public Patch withModel(ModelPatch changed) {
            return new Patch(Optional.of(changed), hostAccess, network, web, agui, acp, history, autosave, schedule);
        }

        /// This patch with `changed` for `[host_access]`.
        public Patch withHostAccess(HostAccessPatch changed) {
            return new Patch(model, Optional.of(changed), network, web, agui, acp, history, autosave, schedule);
        }

        /// This patch with `changed` for `[network]`.
        public Patch withNetwork(NetworkPatch changed) {
            return new Patch(model, hostAccess, Optional.of(changed), web, agui, acp, history, autosave, schedule);
        }

        /// This patch with `changed` for `[web]`.
        public Patch withWeb(WebPatch changed) {
            return new Patch(model, hostAccess, network, Optional.of(changed), agui, acp, history, autosave, schedule);
        }

        /// This patch with `changed` for `[agui]`.
        public Patch withAgui(AguiPatch changed) {
            return new Patch(model, hostAccess, network, web, Optional.of(changed), acp, history, autosave, schedule);
        }

        /// This patch with `changed` for `[acp]`.
        public Patch withAcp(AcpPatch changed) {
            return new Patch(model, hostAccess, network, web, agui, Optional.of(changed), history, autosave, schedule);
        }

        /// This patch with `changed` for `[history]`.
        public Patch withHistory(HistoryPatch changed) {
            return new Patch(model, hostAccess, network, web, agui, acp, Optional.of(changed), autosave, schedule);
        }

        /// This patch with `changed` for `[autosave]`.
        public Patch withAutosave(AutosavePatch changed) {
            return new Patch(model, hostAccess, network, web, agui, acp, history, Optional.of(changed), schedule);
        }

        /// This patch with `changed` for `[schedule]`.
        public Patch withSchedule(SchedulePatch changed) {
            return new Patch(model, hostAccess, network, web, agui, acp, history, autosave, Optional.of(changed));
        }

        /// The patch as TOML, as `oillamp.toml` is written: a table for each part that is present,
        /// with the keys that are present. Text that never goes on a command line travels this way,
        /// on the engine's standard input.
        public String toToml() {
            StringBuilder toml = new StringBuilder();
            model.ifPresent(table -> table(toml, "model",
                    entry("service", table.service().map(URI::toString)),
                    entry("key_env", table.keyEnv())));
            hostAccess.ifPresent(table -> table(toml, "host_access",
                    entry("may", table.may().map(LampHostAccess::configName)),
                    entry("guards", table.guards().map(LampHostAccessGuards::configName)),
                    list("read_allowlist", table.readAllowlist()),
                    list("change_allowlist", table.changeAllowlist()),
                    entry("checker_instructions", table.checkerInstructions())));
            network.ifPresent(table -> network(toml, table));
            web.ifPresent(table -> table(toml, "web",
                    entry("publish", table.publish().map(LampWebPublishing::configName)),
                    table.ports().map(ports -> "ports = { " + String.join(", ", ports.stream()
                            .map(port -> quote(port.name()) + " = " + port.sandboxPort()).toList()) + " }")));
            agui.ifPresent(table -> table(toml, "agui",
                    entry("serve", table.serve().map(LampAguiServing::configName)),
                    number("port", table.port()),
                    list("tokens_as_sha256", table.tokensAsSha256()),
                    table.logins().map(logins -> Agui.LOGINS_KEY + " = { " + String.join(", ", logins.stream()
                            .map(login -> quote(login.username()) + " = " + quote(login.sha256())).toList()) + " }"),
                    list("allowed_web_origins", table.allowedWebOrigins()),
                    list("hosts", table.hosts())));
            acp.ifPresent(table -> table(toml, "acp",
                    number("client_may_connect", table.clientMayConnect()),
                    entry("client_may_see_conversations", table.clientMaySeeConversations().map(LampAcpConversations::configName)),
                    number("client_may_send_pictures", table.clientMaySendPictures()),
                    number("client_may_send_file_contents", table.clientMaySendFileContents()),
                    number("client_may_approve_host_access", table.clientMayApproveHostAccess()),
                    list("client_may_provide_mcp_servers", table.clientMayProvideMcpServers())));
            history.ifPresent(table -> table(toml, "history",
                    table.maxGrowthGb().map(gb -> "max_growth_gb = "
                            + BigDecimal.valueOf(gb).stripTrailingZeros().toPlainString())));
            autosave.ifPresent(table -> table(toml, "autosave",
                    number("startup", table.startup()), number("shutdown", table.shutdown()),
                    number("before_run", table.beforeRun()), number("after_run", table.afterRun()),
                    number("chat_quiet_minutes", table.chatQuietMinutes())));
            schedule.ifPresent(table -> table(toml, "schedule",
                    number("enabled", table.enabled()), number("max_agent_jobs", table.maxAgentJobs()),
                    number("min_agent_interval_minutes", table.minAgentIntervalMinutes()),
                    number("max_agent_days", table.maxAgentDays()),
                    number("max_agent_runs_per_day", table.maxAgentRunsPerDay()),
                    number("max_run_minutes", table.maxRunMinutes()), number("notes_max_kb", table.notesMaxKb()),
                    number("max_delay_minutes", table.maxDelayMinutes())));
            return toml.toString();
        }

        private static void network(StringBuilder toml, NetworkPatch table) {
            // An empty list is a key of the table; a list with entries is an array of tables,
            // which follows the table's own keys.
            table(toml, "network",
                    entry("default", table.byDefault().map(LampNetworkDecision::configName)),
                    number("log_allowed", table.logAllowed()), number("console_denied", table.consoleDenied()),
                    table.rules().filter(Tuple::isEmpty).map(_ -> "rules = []"),
                    table.forwards().filter(Tuple::isEmpty).map(_ -> "forwards = []"),
                    table.mcp().filter(Tuple::isEmpty).map(_ -> "mcp = []"));
            for (Network.Rule rule : table.rules().orElse(Tuple.of(Network.Rule.class))) {
                toml.append("[[network.rules]]\n")
                    .append("label = ").append(quote(rule.label())).append('\n')
                    .append("action = ").append(quote(rule.action().configName())).append('\n')
                    .append("hosts = ").append(array(rule.hosts())).append('\n')
                    .append("ports = ").append(array(rule.ports())).append('\n')
                    .append("cidrs = ").append(array(rule.cidrs())).append('\n');
            }
            for (Network.Forward forward : table.forwards().orElse(Tuple.of(Network.Forward.class))) {
                toml.append("[[network.forwards]]\n")
                    .append("name = ").append(quote(forward.name())).append('\n')
                    .append("port = ").append(forward.port()).append('\n')
                    .append("target = ").append(quote(forward.target())).append('\n');
            }
            for (Network.McpServer server : table.mcp().orElse(Tuple.of(Network.McpServer.class))) {
                toml.append("[[network.mcp]]\n")
                    .append("name = ").append(quote(server.name())).append('\n')
                    .append("url = ").append(quote(server.url().toString())).append('\n');
                if (!server.bearerTokenEnv().isEmpty())
                    toml.append("bearer_token_env = ").append(quote(server.bearerTokenEnv())).append('\n');
                if (!server.description().isEmpty())
                    toml.append("description = ").append(quote(server.description())).append('\n');
            }
        }

        @SafeVarargs
        private static void table(StringBuilder toml, String name, Optional<String>... lines) {
            boolean any = false;
            for (Optional<String> line : lines) {
                if (line.isEmpty()) continue;
                if (!any) toml.append('[').append(name).append("]\n");
                any = true;
                toml.append(line.get()).append('\n');
            }
        }

        private static Optional<String> entry(String key, Optional<String> text) {
            return text.map(value -> key + " = " + quote(value));
        }

        private static Optional<String> number(String key, Optional<?> value) {
            return value.map(given -> key + " = " + given);
        }

        private static Optional<String> list(String key, Optional<Tuple<String>> texts) {
            return texts.map(items -> key + " = " + array(items));
        }

        private static String array(Tuple<String> texts) {
            return "[" + String.join(", ", texts.stream().map(Patch::quote).toList()) + "]";
        }

        /// `text` as a TOML basic string, between double quotes, with whatever needs it escaped.
        private static String quote(String text) {
            StringBuilder escaped = new StringBuilder("\"");
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                switch (c) {
                    case '\\' -> escaped.append("\\\\");
                    case '"'  -> escaped.append("\\\"");
                    case '\n' -> escaped.append("\\n");
                    case '\t' -> escaped.append("\\t");
                    case '\r' -> escaped.append("\\r");
                    default   -> escaped.append(c < 0x20 || c == 0x7F ? String.format("\\u%04X", (int) c) : String.valueOf(c));
                }
            }
            return escaped.append('"').toString();
        }
    }
}
