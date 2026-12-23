package dev.oillamp;

import dev.cli.LampAcpConversations;
import dev.cli.CliCommand;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import dev.cli.LampAguiToken;
import dev.cli.LampConfig;
import dev.cli.LampHostAccess;
import dev.cli.LampHostAccessGuards;
import dev.cli.LampProblem;
import dev.cli.LampWallpaper;
import dev.cli.LampWebPublishing;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import sprouts.Association;
import sprouts.Pair;
import sprouts.Tuple;

/// Turns configuration files into a validated [LampTomlConfig].
///
/// Each file is parsed into a tree, the trees are merged ([ConfigTree]), and the merged
/// tree is read setting by setting ([ConfigSection]). Reading collects problems instead of
/// throwing; only at the end are they judged. It is given the files' text, not their paths, so it
/// can be tested without files.
///
/// Every setting and its default is listed in `docs/ARCHITECTURE.md`, "Configuration
/// reference".
final class ConfigLoadingUtil {

    private ConfigLoadingUtil() {}

    private static final TomlMapper TOML = TomlMapper.builder().build();

    /// Reads, merges and validates configuration.
    ///
    /// @param sources the files, global first and the lamp's last; built-in defaults apply beneath both
    static Result<LampTomlConfig> loadAndParseTomlFromDiskAndDefaults(Tuple<ConfigSource> sources) {
        Tuple<LampProblem> parseProblems = Tuple.of(LampProblem.class);
        Optional<ConfigTree> merged = Optional.empty();

        for (ConfigSource source : sources) {
            Result<JsonNode> tree = parseToml(source);
            if (tree instanceof Result.Err<JsonNode>(Tuple<LampProblem> problems)) {
                parseProblems = parseProblems.addAll(problems);
                continue;
            }
            JsonNode parsed = ((Result.Ok<JsonNode>) tree).value();
            // Retrofit, to be removed: keys of an older oillamp are read as those that replaced
            // them, so that an older lamp keeps starting.
            parsed = OldConfigUpgradeUtil.upgraded(parsed);
            if (source.kind() == ConfigSource.Kind.LAMP)
                parseProblems = parseProblems.addAll(checkSchemaVersion(source, parsed));
            merged = Optional.of(merged.isEmpty()
                    ? ConfigTree.of(parsed, source.origin())
                    : merged.get().mergedWith(parsed, source.origin()));
        }

        if (!parseProblems.isEmpty() && merged.isEmpty())
            return Result.err(parseProblems);

        ConfigSection root = merged.isEmpty()
                ? ConfigSection.root(ConfigTree.of(TOML.createObjectNode(), ConfigSource.BUILT_IN))
                : ConfigSection.root(merged.get());

        LampTomlConfig config = read(root);
        Tuple<LampProblem> problems = parseProblems.addAll(root.problems());
        Tuple<LampProblem> errors = problems.retainIf(LampProblem::isError);
        return errors.isEmpty() ? Result.ok(config, problems) : Result.err(problems);
    }

    private static Tuple<LampProblem> checkSchemaVersion(ConfigSource source, JsonNode parsed) {
        JsonNode version = parsed.get("schema_version");
        if (version == null || version.isNull())
            return Tuple.of(LampProblem.class, ProblemCatalogUtil.configInvalidValue(source.origin(), "schema_version",
                    "(missing)", "every lamp config declares schema_version = " + LampTomlConfig.SCHEMA_VERSION));
        if (!version.isIntegralNumber())
            return Tuple.of(LampProblem.class, ProblemCatalogUtil.configWrongType(source.origin(), "schema_version",
                    version.asText(), "a whole number"));
        if (version.asInt() > LampTomlConfig.SCHEMA_VERSION)
            return Tuple.of(LampProblem.class, ProblemCatalogUtil.configInvalidValue(source.origin(), "schema_version",
                    version.asText(), "this oillamp understands up to " + LampTomlConfig.SCHEMA_VERSION
                            + " — upgrade oillamp to read this lamp"));
        return Tuple.of(LampProblem.class);
    }

    // ─── the schema ────────────────────────────────────────────────────────────────────────

    private static LampTomlConfig read(ConfigSection root) {
        LampTomlConfig defaults = ConfigDefaultsUtil.lampConfig();
        root.allowOnly("schema_version", "display", "open_on_start", "viewer", "terminal", "recording",
                       "limits", "network", "llm", "model", "git", "agent_tools", "image", "environment", "host", "timeouts",
                        "schedule", "host_access", "autosave", "history", "web", "agui", "acp", "skills");

        LampTomlConfig.Display display   = readDisplay(root.table("display"), defaults.display());
        LampTomlConfig.OpenOnStart openOnStart = readOpenOnStart(root.table("open_on_start"), defaults.openOnStart());
        LampTomlConfig.Viewer viewer     = readViewer(root.table("viewer"), defaults.viewer());
        LampTomlConfig.Terminal terminal = readTerminal(root.table("terminal"), defaults.terminal());
        LampTomlConfig.Recording recording = readRecording(root.table("recording"), defaults.recording());
        LampTomlConfig.Limits limits     = readLimits(root.table("limits"), defaults.limits());

        ConfigSection networkSection = root.table("network");
        networkSection.allowOnly("default", "log_allowed", "console_denied", "rules", "forwards", "mcp");
        NetworkPolicy network        = readNetwork(networkSection, defaults.network());
        Tuple<Forward> forwards      = readForwards(networkSection);
        Tuple<McpServer> mcpServers  = readMcpServers(networkSection);

        Optional<LampTomlConfig.Llm> llm = readLlm(root.table("llm"), forwards);
        LampTomlConfig.Model model       = readModel(root.table("model"), defaults.model());
        LampTomlConfig.Git git           = readGit(root.table("git"), defaults.git());
        LampTomlConfig.AgentTools tools  = readAgentTools(root.table("agent_tools"), defaults.agentTools());
        LampTomlConfig.Image image       = readImage(root.table("image"), defaults.image());
        LampTomlConfig.Environment environment = readEnvironment(root.table("environment"), defaults.environment());
        LampTomlConfig.Host host         = readHost(root.table("host"), defaults.host());
        LampTomlConfig.Timeouts timeouts = readTimeouts(root.table("timeouts"), defaults.timeouts());
        LampTomlConfig.Schedule schedule = readSchedule(root.table("schedule"), defaults.schedule());
        LampTomlConfig.HostAccess hostAccess = readHostAccess(root.table("host_access"), defaults.hostAccess());
        LampTomlConfig.Autosave autosave = readAutosave(root.table("autosave"), defaults.autosave());
        ConfigSection historySection = root.table("history");
        historySection.allowOnly("max_growth_gb");
        double historyGb = historySection.number("max_growth_gb", defaults.history().maxGrowthGb());
        if (!Double.isFinite(historyGb) || historyGb < 0 || historyGb > 10_000) {
            historySection.invalid("max_growth_gb", Double.toString(historyGb), "a size in GB from 0 to 10000, 0 for unlimited");
            historyGb = defaults.history().maxGrowthGb();
        }

        LampTomlConfig.Web web = readWeb(root.table("web"), defaults.web(), forwards);
        LampTomlConfig.AgUi agui = readAgUi(root.table("agui"));
        LampConfig.Acp acp = readAcp(root.table("acp"), defaults.acp());

        return new LampTomlConfig(display, openOnStart, viewer, terminal, recording, limits,
                              network, forwards, mcpServers, readSkills(root), llm, model, git, tools, image, environment, host, timeouts, schedule,
                               hostAccess, autosave, new LampTomlConfig.History(historyGb), web, agui, acp);
    }

    private static LampTomlConfig.Display readDisplay(ConfigSection s, LampTomlConfig.Display fallback) {
        s.allowOnly("width", "height", "scale", "gpu", "windows", "wallpaper", "background");
        int width   = bounded(s, "width",  fallback.width(),  640, 7680, "a width between 640 and 7680");
        int height  = bounded(s, "height", fallback.height(), 480, 4320, "a height between 480 and 4320");
        double scale = s.number("scale", fallback.scale());
        if (scale < 0.5 || scale > 4.0) {
            s.invalid("scale", Double.toString(scale), "a scale between 0.5 and 4.0");
            scale = fallback.scale();
        }
        GpuMode gpu = s.oneOf("gpu", fallback.gpu(), ConfigLoadingUtil::parseGpuMode, "\"auto\", \"on\" or \"off\"");
        WindowLayout windows = s.oneOf("windows", fallback.windows(), ConfigLoadingUtil::parseWindowLayout,
                                       "\"floating\" or \"tiling\"");
        LampWallpaper wallpaper = s.oneOf("wallpaper", fallback.wallpaper(), LampWallpaper::named, LampWallpaper.names());
        String background = s.string("background", fallback.background()).strip();
        if (!background.isEmpty() && !LampWallpaper.isColour(background)) {
            s.invalid("background", background, "a colour such as \"#15121c\", or \"\" for the wallpaper's own");
            background = fallback.background();
        }
        return new LampTomlConfig.Display(width, height, scale, gpu, windows, wallpaper, background);
    }

    private static LampTomlConfig.OpenOnStart readOpenOnStart(ConfigSection s, LampTomlConfig.OpenOnStart fallback) {
        s.allowOnly("shell", "viewer", "opencode_web");
        return new LampTomlConfig.OpenOnStart(
                s.bool("shell", fallback.shell()),
                s.bool("viewer", fallback.viewer()),
                s.bool("opencode_web", fallback.opencodeWeb()));
    }

    private static LampTomlConfig.Viewer readViewer(ConfigSection s, LampTomlConfig.Viewer fallback) {
        // Retrofit, to be removed with OldConfigUpgradeUtil, which takes this key out of every file
        // it can convert. It is left when the file has the new key too, or a value that is no boolean.
        if (s.has("open_on_start"))
            s.invalid("open_on_start", "(an old key)", "this setting is now `viewer` under [open_on_start], "
                    + "as true or false; remove open_on_start from [viewer]");
        s.allowOnly("open_on_start", "clipboard", "view_only", "max_fps");
        return new LampTomlConfig.Viewer(
                s.oneOf("clipboard", fallback.clipboard(), ConfigLoadingUtil::parseClipboard,
                        "\"to-agent\", \"both\" or \"none\""),
                s.bool("view_only", fallback.viewOnly()),
                bounded(s, "max_fps", fallback.maxFps(), 1, 120, "a frame rate between 1 and 120"));
    }

    private static LampTomlConfig.Terminal readTerminal(ConfigSection s, LampTomlConfig.Terminal fallback) {
        s.allowOnly("profile", "command");
        Tuple<String> command = s.strings("command", Tuple.of(String.class));
        if (!command.isEmpty()) {
            // A custom command replaces the profile entirely, so it must contain {cmd}.
            if (!command.any(token -> token.contains(TerminalEmulatorUtil.COMMAND_PLACEHOLDER)))
                s.invalid("command", String.join(" ", command),
                          "the template must contain {cmd}, which expands to the ssh command line");
            return new LampTomlConfig.Terminal.Custom(command);
        }
        String profile = s.string("profile", "auto");
        if (profile.equals("auto")) return fallback;
        for (TerminalProfileId id : TerminalProfileId.values())
            if (id.configName().equals(profile)) return new LampTomlConfig.Terminal.Profile(id);
        s.invalid("profile", "\"" + profile + "\"",
                  "expected \"auto\" or one of: "
                  + String.join(", ", TerminalEmulatorUtil.supportedNames()));
        return fallback;
    }

    private static LampTomlConfig.Recording readRecording(ConfigSection s, LampTomlConfig.Recording fallback) {
        s.allowOnly("enabled", "codec", "crf", "max_fps", "max_age_days", "max_total_gb");
        return new LampTomlConfig.Recording(
                s.bool("enabled", fallback.enabled()),
                s.string("codec", fallback.codec()),
                bounded(s, "crf", fallback.crf(), 0, 51, "an x264 CRF between 0 and 51"),
                bounded(s, "max_fps", fallback.maxFps(), 1, 60, "a frame rate between 1 and 60"),
                bounded(s, "max_age_days", fallback.maxAgeDays(), 0, 3650, "a number of days, 0 for no age limit"),
                bounded(s, "max_total_gb", fallback.maxTotalGb(), 0, 10_000, "a size in GB, 0 for no size limit"));
    }

    private static LampTomlConfig.Limits readLimits(ConfigSection s, LampTomlConfig.Limits fallback) {
        s.allowOnly("memory", "cpus", "pids");
        String memory = s.string("memory", fallback.memory());
        if (!memory.matches("\\d+[kmgKMG]?")) {
            s.invalid("memory", "\"" + memory + "\"", "a size such as \"16g\", \"512m\" or \"2048\"");
            memory = fallback.memory();
        }
        return new LampTomlConfig.Limits(memory,
                bounded(s, "cpus", fallback.cpus(), 0, 1024, "a CPU count, 0 for \"all but one\""),
                bounded(s, "pids", fallback.pids(), 64, 1_000_000, "a process limit of at least 64"));
    }

    private static NetworkPolicy readNetwork(ConfigSection s, NetworkPolicy fallback) {
        Decision fallbackDecision = fallback.defaultDecision();
        Decision defaultDecision = s.oneOf("default", fallbackDecision,
                ConfigLoadingUtil::parseDecision, "\"allow\" or \"deny\"");
        boolean logAllowed    = s.bool("log_allowed", fallback.logAllowed());
        boolean consoleDenied = s.bool("console_denied", fallback.consoleDenied());

        Tuple<ConfigSection> ruleSections = s.tableArray("rules");
        if (ruleSections.isEmpty() && !s.has("rules"))
            return new NetworkPolicy(defaultDecision, fallback.rules(), logAllowed, consoleDenied);

        Tuple<Rule> rules = Tuple.of(Rule.class);
        for (ConfigSection section : ruleSections) {
            Optional<Rule> rule = readRule(section);
            if (rule.isPresent()) rules = rules.add(rule.get());
        }
        return new NetworkPolicy(defaultDecision, rules, logAllowed, consoleDenied);
    }

    private static Optional<Rule> readRule(ConfigSection s) {
        s.allowOnly("label", "action", "hosts", "ports", "cidrs");
        String label = s.string("label", "");
        if (label.isBlank()) {
            s.invalid("label", "(missing)",
                      "every rule needs a label — it is quoted in the log and in the 403 the agent sees");
            return Optional.empty();
        }
        Optional<Decision> action = s.requiredOneOf("action", ConfigLoadingUtil::parseDecision,
                                                    "\"allow\" or \"deny\"");
        if (action.isEmpty()) return Optional.empty();

        Tuple<HostPattern> hosts = Tuple.of(HostPattern.class);
        for (String pattern : s.strings("hosts", Tuple.of(String.class))) {
            if (pattern.isBlank() || pattern.chars().filter(c -> c == '*').count() > 1
                    || (pattern.contains("*") && !pattern.equals("*") && !pattern.startsWith("*."))) {
                s.invalid("hosts", "\"" + pattern + "\"",
                          "expected an exact host, \"*.example.com\", or \"*\"");
                continue;
            }
            hosts = hosts.add(HostPattern.parse(pattern));
        }

        Tuple<PortRange> ports = Tuple.of(PortRange.class);
        for (String port : s.scalarsAsText("ports")) {
            Optional<PortRange> range = PortRange.parse(port);
            if (range.isEmpty()) {
                s.invalid("ports", "\"" + port + "\"", "expected a port such as 443, or a range such as \"8000-8100\"");
                continue;
            }
            ports = ports.add(range.get());
        }

        Tuple<Cidr> cidrs = Tuple.of(Cidr.class);
        for (String text : s.strings("cidrs", Tuple.of(String.class))) {
            Optional<Cidr> cidr = Cidr.parse(text);
            if (cidr.isEmpty()) {
                s.invalid("cidrs", "\"" + text + "\"",
                          "expected a network such as \"10.0.0.0/8\" or \"fc00::/7\"");
                continue;
            }
            cidrs = cidrs.add(cidr.get());
        }
        return Optional.of(new Rule(label, action.get(), hosts, ports, cidrs));
    }

    private static Tuple<Forward> readForwards(ConfigSection network) {
        Tuple<Forward> forwards = Tuple.of(Forward.class);
        for (ConfigSection s : network.tableArray("forwards")) {
            s.allowOnly("name", "port", "target");
            String name = s.string("name", "");
            if (!name.matches("[a-z0-9-]+")) {
                s.invalid("name", "\"" + name + "\"", "expected lowercase letters, digits and dashes");
                continue;
            }
            int port = s.integer("port", 0);
            if (port < 1024 || port > 65535) {
                s.invalid("port", Integer.toString(port), "expected a port between 1024 and 65535");
                continue;
            }
            if (port == Forward.PROXY_PORT) {
                s.invalid("port", Integer.toString(port),
                          "port " + Forward.PROXY_PORT + " is the sandbox's egress proxy — pick another");
                continue;
            }
            if (port == Forward.MODEL_PORT) {
                s.invalid("port", Integer.toString(port),
                          "port " + Forward.MODEL_PORT + " is where the sandbox reaches the model service "
                        + "through oillamp — pick another");
                continue;
            }
            if (port == Forward.MCP_PORT) {
                s.invalid("port", Integer.toString(port),
                          "port " + Forward.MCP_PORT + " is where the sandbox reaches the lamp's MCP servers "
                        + "through oillamp — pick another");
                continue;
            }
            String target = s.string("target", "");
            HostAndPort endpoint;
            try {
                endpoint = HostAndPort.parse(target);
            } catch (IllegalArgumentException e) {
                s.invalid("target", "\"" + target + "\"", "expected host:port, e.g. \"llm.corp.example.com:8000\"");
                continue;
            }
            Forward forward = new Forward(name, port, endpoint);
            String clash = firstClashWith(forwards, forward);
            if (!clash.isEmpty()) {
                s.invalidHere("\"" + name + "\" on port " + port, clash);
                continue;
            }
            forwards = forwards.add(forward);
        }
        return forwards;
    }

    /// `[[network.mcp]]`: the MCP servers the harnesses use through oillamp. The user-wide
    /// file's entries and the lamp's are merged by name before this reads them; see
    /// [ConfigTree#KEYED_ARRAYS]. What makes an entry wrong is [McpServer]'s to say.
    private static Tuple<McpServer> readMcpServers(ConfigSection network) {
        Tuple<McpServer> servers = Tuple.of(McpServer.class);
        for (ConfigSection s : network.tableArray("mcp")) {
            s.allowOnly("name", "url", "bearer_token_env", "description");
            if (!s.has("name")) {
                s.invalid("name", "(missing)", "every MCP server needs a name, such as \"my-knowledge-mcp \"");
                continue;
            }
            String name = s.string("name", "");
            Optional<String> badName = McpServer.nameProblem(name);
            if (badName.isPresent()) {
                s.invalid("name", "\"" + name + "\"", badName.get());
                continue;
            }
            String url = s.string("url", "");
            Optional<String> badUrl = McpServer.urlProblem(url);
            if (badUrl.isPresent()) {
                s.invalid("url", url.isEmpty() ? "(missing)" : "\"" + url + "\"", badUrl.get());
                continue;
            }
            String tokenEnv = s.string("bearer_token_env", "");
            Optional<String> badToken = McpServer.tokenEnvProblem(tokenEnv);
            if (badToken.isPresent()) {
                s.invalid("bearer_token_env", "\"" + tokenEnv + "\"", badToken.get());
                continue;
            }
            String description = s.string("description", "");
            Optional<String> badDescription = McpServer.descriptionProblem(description);
            if (badDescription.isPresent()) {
                s.invalid("description", "\"" + description + "\"", badDescription.get());
                continue;
            }
            McpServer server = new McpServer(name, URI.create(url), tokenEnv, description);
            Optional<String> clash = McpServer.clash(server, servers);
            if (clash.isPresent()) {
                s.invalid("name", "\"" + name + "\"", clash.get());
                continue;
            }
            servers = servers.add(server);
        }
        return servers;
    }

    /// `[[skills]]`, whose entries the files merge by `pull_from`; see [ConfigTree#KEYED_ARRAYS].
    /// What makes an entry wrong is [SkillSource]'s to say.
    private static Tuple<SkillSource> readSkills(ConfigSection root) {
        Tuple<SkillSource> sources = Tuple.of(SkillSource.class);
        for (ConfigSection s : root.tableArray("skills")) {
            s.allowOnly("pull_from", "ref", "include");
            String pullFrom = s.string("pull_from", "");
            Optional<String> badAddress = SkillSource.pullFromProblem(pullFrom);
            if (badAddress.isPresent()) {
                s.invalid("pull_from", pullFrom.isEmpty() ? "(missing)" : "\"" + pullFrom + "\"", badAddress.get());
                continue;
            }
            String ref = s.string("ref", "");
            Optional<String> badRef = SkillSource.refProblem(pullFrom, ref);
            if (badRef.isPresent()) {
                s.invalid("ref", "\"" + ref + "\"", badRef.get());
                continue;
            }
            Tuple<String> include = s.strings("include", SkillSource.EVERYTHING);
            Optional<String> badInclude = SkillSource.includeProblem(include);
            if (badInclude.isPresent()) {
                s.invalid("include", "[" + String.join(", ", include) + "]", badInclude.get());
                continue;
            }
            if (sources.any(other -> other.pullFrom().equals(pullFrom))) {
                s.invalid("pull_from", "\"" + pullFrom + "\"", "each repository or folder can be listed once; "
                        + "name all the skills you want from it in one include");
                continue;
            }
            sources = sources.add(new SkillSource(pullFrom, ref, include));
        }
        return sources;
    }

    /// The MCP servers that one file lists itself, before any merging, such as the lamp's own
    /// beside those of the user-wide file. An entry that is not valid is left out, and so is
    /// everything of a file that is not TOML: [#loadAndParseTomlFromDiskAndDefaults] is what
    /// reports those.
    static Tuple<McpServer> mcpServersIn(ConfigSource source) {
        if (!(parseToml(source) instanceof Result.Ok<JsonNode>(JsonNode parsed, Tuple<LampProblem> _))) return Tuple.of(McpServer.class);
        return readMcpServers(ConfigSection.root(ConfigTree.of(parsed, source.origin())).table("network"));
    }

    /// Two forwards sharing a name or a port would make the sandbox's port map ambiguous.
    private static String firstClashWith(Tuple<Forward> existing, Forward candidate) {
        for (Forward other : existing) {
            if (other.name().equals(candidate.name()))
                return "forward names must be unique — \"" + candidate.name() + "\" is already used";
            if (other.port() == candidate.port())
                return "forward ports must be unique — port " + candidate.port()
                     + " is already used by \"" + other.name() + "\"";
        }
        return "";
    }

    /// `[web]`. A lamp without the table publishes what the built-in defaults say. `ports`, when
    /// given, replaces the default list as a whole, so `ports = {}` lists nothing.
    ///
    /// Anything other than `off`, `listed`, `ask` and `any` is refused, with the four that exist,
    /// so that a typo is not quietly read as some level. What makes a port wrong is
    /// [LampTomlConfig.Web.Port]'s to say.
    private static LampTomlConfig.Web readWeb(ConfigSection s, LampTomlConfig.Web fallback, Tuple<Forward> forwards) {
        s.allowOnly("publish", "ports");
        LampWebPublishing publish = s.oneOf("publish", fallback.publish(),
                LampWebPublishing::named, "\"off\", \"listed\", \"any\" or \"ask\"");
        if (!s.has("ports")) return new LampTomlConfig.Web(publish, defaultPortsBeside(s, fallback.ports(), forwards));

        Tuple<LampTomlConfig.Web.Port> ports = Tuple.of(LampTomlConfig.Web.Port.class);
        for (Pair<String, Integer> entry : s.integerTable("ports")) {
            String name = entry.first();
            int port = entry.second();
            String key = "ports." + name;
            Optional<String> badName = LampTomlConfig.Web.Port.nameProblem(name);
            if (badName.isPresent()) {
                s.invalid(key, "\"" + name + "\"", badName.get());
                continue;
            }
            Tuple<LampTomlConfig.Web.Port> before = ports;
            Optional<String> wrong = LampTomlConfig.Web.Port.portProblem(port)
                    .or(() -> LampTomlConfig.Web.Port.forwardProblem(port, forwards))
                    .or(() -> LampTomlConfig.Web.Port.clash(new LampTomlConfig.Web.Port(name, port), before));
            if (wrong.isPresent()) {
                s.invalid(key, Integer.toString(port), wrong.get());
                continue;
            }
            ports = ports.add(new LampTomlConfig.Web.Port(name, port));
        }
        return new LampTomlConfig.Web(publish, ports);
    }

    /// The built-in ports, without any that a forward uses. Those are left out with a warning
    /// rather than refused: a lamp made before `[web]` existed may have a forward on 4096, and must
    /// keep starting. A port the lamp's file lists itself is checked as an error instead.
    private static Tuple<LampTomlConfig.Web.Port> defaultPortsBeside(ConfigSection s, Tuple<LampTomlConfig.Web.Port> defaults,
                                                                     Tuple<Forward> forwards) {
        Tuple<LampTomlConfig.Web.Port> kept = Tuple.of(LampTomlConfig.Web.Port.class);
        for (LampTomlConfig.Web.Port port : defaults) {
            Optional<Forward> clash = Optional.empty();
            for (Forward forward : forwards) if (forward.port() == port.port()) clash = Optional.of(forward);
            if (clash.isPresent()) s.report(ProblemCatalogUtil.webDefaultLeftOut(port, clash.get()));
            else kept = kept.add(port);
        }
        return kept;
    }

    /// `[agui]`. Off without the table, and with `serve = "off"`, whatever the other keys say: the
    /// valid ones are kept, see [LampTomlConfig.AgUi.Off].
    /// Otherwise `port` and at least one token or login are required, and a mistake in any value is
    /// refused rather than left out: a left-out origin or token would lock out a client the user
    /// meant to let in, and a misread `hosts` would answer names they did not mean.
    private static LampTomlConfig.AgUi readAgUi(ConfigSection s) {
        s.allowOnly("serve", "port", "tokens_as_sha256", LampConfig.Agui.LOGINS_KEY, "allowed_web_origins", "hosts");
        String serve = s.oneOf("serve", "off", text -> Optional.of(text).filter(Set.of("off", "local", "anywhere", "open")::contains),
                "\"off\", \"local\", \"anywhere\" or \"open\"");
        if (serve.equals("off")) return keptWhileOff(s);

        boolean usable = true;
        int port = s.integer("port", 0);
        Optional<String> badPort = LampTomlConfig.AgUi.portProblem(port);
        if (badPort.isPresent()) {
            s.invalid("port", s.has("port") ? Integer.toString(port) : "(missing)",
                    badPort.get() + " on this machine, for the server to listen on");
            usable = false;
        }

        Tuple<LampTomlConfig.AgUi.TokenSha256> tokens = Tuple.of(LampTomlConfig.AgUi.TokenSha256.class);
        for (String text : s.strings("tokens_as_sha256", Tuple.of(String.class))) {
            Optional<LampTomlConfig.AgUi.TokenSha256> hash = LampTomlConfig.AgUi.TokenSha256.read(text);
            if (hash.isPresent()) tokens = tokens.add(hash.get());
            else {
                s.invalid("tokens_as_sha256", "\"" + text + "\"", "expected the SHA-256 of a token as 64 hexadecimal digits, "
                        + "as `printf %s \"$token\" | sha256sum` prints it");
                usable = false;
            }
        }
        Optional<Tuple<LampAguiToken.Login>> logins = logins(s, true);
        if (logins.isEmpty()) usable = false;
        if (tokens.isEmpty() && logins.map(Tuple::isEmpty).orElse(false) && usable) {
            s.invalid("tokens_as_sha256", "(none)", "expected at least one token's SHA-256 with serve = \"" + serve
                    + "\", because every request must carry a token; make one with `openssl rand -hex 32`, "
                    + "or list a login in " + LampConfig.Agui.LOGINS_KEY);
            usable = false;
        }

        Tuple<LampTomlConfig.AgUi.WebOrigin> origins = Tuple.of(LampTomlConfig.AgUi.WebOrigin.class);
        for (String text : s.strings("allowed_web_origins", Tuple.of(String.class))) {
            if (LampTomlConfig.AgUi.WebOrigin.isOrigin(text)) origins = origins.add(new LampTomlConfig.AgUi.WebOrigin(text));
            else {
                s.invalid("allowed_web_origins", "\"" + text + "\"", "expected a web page's origin as a browser sends it, "
                        + "such as \"https://chat.example.com\": http:// or https://, a host in lowercase and maybe a port, "
                        + "and no path, not even a / at the end");
                usable = false;
            }
        }

        Tuple<String> hosts = s.strings("hosts", Tuple.of(String.class));
        if (!serve.equals("open") && !hosts.isEmpty()) {
            s.invalid("hosts", "[\"" + String.join("\", \"", hosts) + "\"]", "expected no hosts with serve = \"" + serve + "\", "
                    + (serve.equals("local") ? "which only programs on this machine can reach"
                                             : "which only programs on this machine and the lamp's meeting point reach")
                    + ": hosts are for serve = \"open\"");
            usable = false;
        }
        for (String host : hosts) {
            Optional<String> badHost = LampTomlConfig.AgUi.hostProblem(host);
            if (badHost.isPresent()) {
                s.invalid("hosts", "\"" + host + "\"", badHost.get());
                usable = false;
            }
        }

        if (!usable) return LampTomlConfig.AgUi.Off.nothing();
        LampTomlConfig.AgUi.Reach reach = switch (serve) {
            case "open" -> new LampTomlConfig.AgUi.Reach.Open(hosts);
            case "anywhere" -> new LampTomlConfig.AgUi.Reach.Anywhere();
            default -> new LampTomlConfig.AgUi.Reach.Local();
        };
        return new LampTomlConfig.AgUi.Serving(reach, port, tokens, logins.orElseThrow(), origins);
    }

    /// The values of `[agui]` with `serve = "off"`, read without a word about any of them: a value
    /// of the wrong type is read as none, and one that would not be valid is left out.
    private static LampTomlConfig.AgUi.Off keptWhileOff(ConfigSection s) {
        JsonNode port = s.raw("port").orElse(null);
        Tuple<LampTomlConfig.AgUi.TokenSha256> tokens = Tuple.of(LampTomlConfig.AgUi.TokenSha256.class);
        for (String text : texts(s.raw("tokens_as_sha256")))
            tokens = LampTomlConfig.AgUi.TokenSha256.read(text).map(tokens::add).orElse(tokens);
        Tuple<LampTomlConfig.AgUi.WebOrigin> origins = Tuple.of(LampTomlConfig.AgUi.WebOrigin.class);
        for (String text : texts(s.raw("allowed_web_origins")))
            if (LampTomlConfig.AgUi.WebOrigin.isOrigin(text)) origins = origins.add(new LampTomlConfig.AgUi.WebOrigin(text));
        return new LampTomlConfig.AgUi.Off(
                port != null && port.canConvertToInt() && port.isIntegralNumber() ? port.asInt() : LampTomlConfig.AgUi.DEFAULT_PORT,
                tokens, logins(s, false).orElseThrow(), origins,
                texts(s.raw("hosts")).retainIf(host -> LampTomlConfig.AgUi.hostProblem(host).isEmpty()));
    }

    /// The logins of `logins_as_sha256`, in the file's order: a username as each key, and the
    /// SHA-256 of its token as the value, in either case. With `checked`, each mistake is
    /// reported, and there are no logins when there was one; otherwise what is not valid is left
    /// out without a word, as is a username that came before. Each key is read as a login makes
    /// a username from what a person typed, without the spaces around it and in Unicode NFC, so
    /// two keys that differ only in that are the same username.
    private static Optional<Tuple<LampAguiToken.Login>> logins(ConfigSection s, boolean checked) {
        String key = LampConfig.Agui.LOGINS_KEY;
        Tuple<LampAguiToken.Login> logins = Tuple.of(LampAguiToken.Login.class);
        Optional<JsonNode> table = s.raw(key);
        if (table.isEmpty()) return Optional.of(logins);
        if (!(table.get() instanceof ObjectNode object)) {
            if (!checked) return Optional.of(logins);
            s.invalid(key, table.get().isTextual() ? "\"" + table.get().asText() + "\"" : table.get().toString(),
                    "expected a table with a username as each key and the SHA-256 of its login's token as the value, "
                    + "such as { alice = \"<64 hexadecimal digits>\" }");
            return Optional.empty();
        }
        boolean valid = true;
        java.util.Map<String, String> seen = new java.util.HashMap<>();
        for (var field : object.properties()) {
            String typed = field.getKey();
            String username = LampAguiToken.username(typed);
            JsonNode value = field.getValue();
            String hash = value.isTextual() ? value.asText().strip().toLowerCase(Locale.ROOT) : "";
            if (!LampAguiToken.usernameFits(typed)) {
                if (checked) s.invalid(key, "\"" + typed + "\"", "expected each key to be a login's username: "
                        + "1 to " + LampAguiToken.USERNAME_MOST + " characters once the spaces around it are left out, "
                        + "without | or control characters");
                valid = false;
            } else if (!LampAguiToken.isSha256(hash)) {
                if (checked) s.invalid(key + "." + typed, value.isTextual() ? "\"" + value.asText() + "\"" : value.toString(),
                        "expected the SHA-256 of the login's token as 64 hexadecimal digits");
                valid = false;
            } else if (seen.containsKey(username)) {
                if (checked) s.invalid(key, "\"" + typed + "\"", "expected each username once, so that the logins can be "
                        + "told apart: \"" + seen.get(username) + "\" is the same username");
                valid = false;
            } else {
                seen.put(username, typed);
                logins = logins.add(new LampAguiToken.Login(username, hash));
            }
        }
        return valid || !checked ? Optional.of(logins) : Optional.empty();
    }

    /// The texts in an array of `value`; nothing for any other value.
    private static Tuple<String> texts(Optional<JsonNode> value) {
        Tuple<String> texts = Tuple.of(String.class);
        if (value.isPresent() && value.get().isArray())
            for (JsonNode item : value.get()) if (item.isTextual()) texts = texts.add(item.asText());
        return texts;
    }

    private static Optional<LampTomlConfig.Llm> readLlm(ConfigSection s, Tuple<Forward> forwards) {
        s.allowOnly("forward", "base_path", "api_key_env", "api_key_file", "models", "provider_name");
        String forward = s.string("forward", "");
        if (forward.isBlank()) return Optional.empty();          // no LLM configured
        boolean known = forwards.any(f -> f.name().equals(forward));
        if (!known) {
            s.invalid("forward", "\"" + forward + "\"",
                      forwards.isEmpty()
                          ? "no [[network.forwards]] are configured — add one before pointing llm.forward at it"
                          : "expected one of the configured forwards: " + names(forwards));
            return Optional.empty();
        }
        return Optional.of(new LampTomlConfig.Llm(
                forward,
                s.string("base_path", "/v1"),
                s.string("api_key_env", "OILLAMP_LLM_API_KEY"),
                s.string("api_key_file", ""),
                s.strings("models", Tuple.of(String.class)),
                s.string("provider_name", "company")));
    }

    private static LampTomlConfig.Model readModel(ConfigSection s, LampTomlConfig.Model fallback) {
        s.allowOnly("service", "key_env");
        URI service = fallback.service();
        String text = s.string("service", fallback.service().toString());
        Optional<String> wrong = serviceProblem(text);
        if (wrong.isPresent()) s.invalid("service", "\"" + text + "\"", wrong.get());
        else service = URI.create(text);
        String keyEnv = s.string("key_env", fallback.keyEnv());
        if (!isVariableName(keyEnv)) {
            s.invalid("key_env", "\"" + keyEnv + "\"", "expected the name of an environment variable, "
                    + "such as \"EDENAI_API_KEY\"");
            keyEnv = fallback.keyEnv();
        }
        return new LampTomlConfig.Model(service, keyEnv);
    }

    static boolean isVariableName(String text) { return text.matches("[A-Za-z_][A-Za-z0-9_]*"); }

    /// Why `text` cannot be the model service, or empty if it can. It is a scheme, a host, an
    /// optional port and an optional path, such as `/v1` for a model server whose API is there;
    /// no user, query or fragment. The key travels to it, so it must be `https`, except for a
    /// service on this machine's own loopback.
    static Optional<String> serviceProblem(String text) {
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException e) {
            return Optional.of("expected an address such as \"https://api.eu.edenai.run\"");
        }
        String host = Optional.ofNullable(uri.getHost()).orElse("");
        if (host.isEmpty() || !Optional.ofNullable(uri.getScheme()).orElse("").matches("https?")
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !Optional.ofNullable(uri.getRawPath()).orElse("").matches("(/[A-Za-z0-9._~-]+)*/?"))
            return Optional.of("expected a scheme, a host, and optionally a port and a path, "
                    + "such as \"https://api.eu.edenai.run\" or \"http://127.0.0.1:11434/v1\"");
        boolean loopback = host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]");
        if (uri.getScheme().equals("http") && !loopback)
            return Optional.of("the key is sent to this service, so it must be https:// "
                    + "(plain http:// only for a service on this machine, such as http://127.0.0.1:8080)");
        return Optional.empty();
    }

    private static LampTomlConfig.Git readGit(ConfigSection s, LampTomlConfig.Git fallback) {
        s.allowOnly("identity", "name", "email");
        GitIdentity identity = s.oneOf("identity", fallback.identity(), ConfigLoadingUtil::parseGitIdentity,
                                       "\"genie\", \"host\", \"custom\" or \"none\"");
        String name = oneLine(s, "name", fallback.name());
        String email = oneLine(s, "email", fallback.email());
        if (identity == GitIdentity.CUSTOM && (name.isBlank() || email.isBlank()))
            s.invalid("identity", "\"custom\"", "a custom identity needs both git.name and git.email");
        return new LampTomlConfig.Git(identity, name, email);
    }

    private static String oneLine(ConfigSection s, String key, String fallback) {
        String value = s.string(key, fallback);
        if (value.indexOf('\n') < 0 && value.indexOf('\r') < 0) return value;
        s.invalid(key, "(several lines)", "expected a single line");
        return fallback;
    }

    private static LampTomlConfig.AgentTools readAgentTools(ConfigSection s, LampTomlConfig.AgentTools fallback) {
        s.allowOnly("install", "versions", "max_parallel_subagents");
        Tuple<String> install = s.strings("install", fallback.install());
        var versions = s.has("versions") ? s.stringTable("versions") : fallback.versions();
        for (var entry : versions) {
            if (!entry.first().equals("opencode") && !entry.first().equals("pi"))
                s.invalid("versions." + entry.first(), entry.second(), "expected opencode or pi");
            if (!entry.second().equals("latest") && !entry.second().matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?"))
                s.invalid("versions." + entry.first(), entry.second(), "expected latest or an exact version such as 1.2.0");
        }
        return new LampTomlConfig.AgentTools(
                install,
                versions,
                bounded(s, "max_parallel_subagents", fallback.maxParallelSubagents(), 0, 32, "a number of subagents from 0 to 32")
            );
    }

    private static LampTomlConfig.Image readImage(ConfigSection s, LampTomlConfig.Image fallback) {
        s.allowOnly("base", "node_version", "jdk_package", "extra_apt_packages", "extra_setup_script");
        return new LampTomlConfig.Image(
                s.string("base", fallback.base()),
                s.string("node_version", fallback.nodeVersion()),
                s.string("jdk_package", fallback.jdkPackage()),
                s.strings("extra_apt_packages", fallback.extraAptPackages()),
                s.string("extra_setup_script", fallback.extraSetupScript()));
    }

    /// `[environment]`. A refused variable or directory is reported and left out, so that one
    /// check names every mistake. The files' variables add to the default ones, and win over a
    /// default of the same name.
    private static LampTomlConfig.Environment readEnvironment(ConfigSection s, LampTomlConfig.Environment fallback) {
        s.allowOnly("variables", "prepend_to_path");
        var variables = fallback.variables();
        if (s.has("variables")) for (var variable : s.stringTable("variables")) {
            String name = variable.first(), value = variable.second(), key = "variables." + name;
            if (!name.matches(LampTomlConfig.Environment.NAME_PATTERN))
                s.invalid(key, value, "expected a name of letters, digits and `_` that does not start with a digit");
            else if (LampTomlConfig.Environment.isReserved(name))
                s.invalid(key, "set", name + " is set by the sandbox or by bash itself"
                        + (name.equals("PATH") ? "; add directories to it with `environment.prepend_to_path`" : ""));
            else if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
                s.invalid(key, "(several lines)", "expected a single line");
            else
                variables = variables.put(name, value);
        }
        Tuple<String> directories = Tuple.of(String.class);
        for (String directory : s.strings("prepend_to_path", fallback.prependToPath())) {
            if (directory.matches(LampTomlConfig.Environment.DIRECTORY_PATTERN))
                directories = directories.add(directory);
            else
                s.invalid("prepend_to_path", directory, "expected an absolute directory, such as /usr/local/go/bin, "
                        + "of letters, digits and . _ @ + = , / - only");
        }
        return new LampTomlConfig.Environment(variables, directories);
    }

    private static LampTomlConfig.Host readHost(ConfigSection s, LampTomlConfig.Host fallback) {
        s.allowOnly("auto_install");
        return new LampTomlConfig.Host(s.bool("auto_install", fallback.autoInstall()));
    }

    private static LampTomlConfig.Timeouts readTimeouts(ConfigSection s, LampTomlConfig.Timeouts fallback) {
        s.allowOnly("container_ready_seconds", "terminal_connect_seconds", "stop_seconds");
        return new LampTomlConfig.Timeouts(
                bounded(s, "container_ready_seconds", fallback.containerReadySeconds(), 1, 3600, "a number of seconds"),
                bounded(s, "terminal_connect_seconds", fallback.terminalConnectSeconds(), 1, 3600, "a number of seconds"),
                bounded(s, "stop_seconds", fallback.stopSeconds(), 1, 600, "a number of seconds"));
    }

    private static LampTomlConfig.Schedule readSchedule(ConfigSection s, LampTomlConfig.Schedule fallback) {
        s.allowOnly("enabled", "max_agent_jobs", "min_agent_interval_minutes", "max_agent_days",
                    "max_agent_runs_per_day", "max_run_minutes", "notes_max_kb", "max_delay_minutes");
        return new LampTomlConfig.Schedule(
                s.bool("enabled", fallback.enabled()),
                bounded(s, "max_agent_jobs", fallback.maxAgentJobs(), 0, 100, "a number of jobs from 0 to 100"),
                bounded(s, "min_agent_interval_minutes", fallback.minAgentIntervalMinutes(), 1, 7 * 24 * 60,
                        "a number of minutes, at least 1"),
                bounded(s, "max_agent_days", fallback.maxAgentDays(), 1, 366, "a number of days from 1 to 366"),
                bounded(s, "max_agent_runs_per_day", fallback.maxAgentRunsPerDay(), 0, 1440,
                        "a number of runs from 0 to 1440"),
                bounded(s, "max_run_minutes", fallback.maxRunMinutes(), 1, 24 * 60,
                        "a number of minutes from 1 to 1440"),
                bounded(s, "notes_max_kb", fallback.notesMaxKb(), 1, 1024, "a size in kilobytes from 1 to 1024"),
                bounded(s, "max_delay_minutes", fallback.maxDelayMinutes(), 0, 7 * 24 * 60,
                        "a number of minutes from 0 to 10080, 0 for no limit"));
    }

    /// `[acp]`. A mistake is reported, and `oillamp acp` serves nobody until it is put right, so a
    /// misspelt restriction is never taken for none.
    private static LampConfig.Acp readAcp(ConfigSection s, LampConfig.Acp fallback) {
        s.allowOnly("client_may_connect", "client_may_see_conversations", "client_may_send_pictures",
                "client_may_send_file_contents", "client_may_approve_host_access", "client_may_provide_mcp_servers");
        return new LampConfig.Acp(
                s.bool("client_may_connect", fallback.clientMayConnect()),
                s.oneOf("client_may_see_conversations", fallback.clientMaySeeConversations(), LampAcpConversations::named,
                        "\"begun_over_acp\" or \"all\""),
                s.bool("client_may_send_pictures", fallback.clientMaySendPictures()),
                s.bool("client_may_send_file_contents", fallback.clientMaySendFileContents()),
                s.bool("client_may_approve_host_access", fallback.clientMayApproveHostAccess()),
                s.strings("client_may_provide_mcp_servers", fallback.clientMayProvideMcpServers()));
    }

    private static LampTomlConfig.Autosave readAutosave(ConfigSection s, LampTomlConfig.Autosave fallback) {
        s.allowOnly("startup", "shutdown", "before_run", "after_run", "chat_quiet_minutes");
        return new LampTomlConfig.Autosave(
                s.bool("startup", fallback.startup()),
                s.bool("shutdown", fallback.shutdown()),
                s.bool("before_run", fallback.beforeRun()),
                s.bool("after_run", fallback.afterRun()),
                bounded(s, "chat_quiet_minutes", fallback.chatQuietMinutes(), 0, LampTomlConfig.Autosave.MOST_QUIET_MINUTES,
                        "a number of minutes from 0 to 1440, 0 to save around each question"));
    }

    private static LampTomlConfig.HostAccess readHostAccess(ConfigSection s, LampTomlConfig.HostAccess fallback) {
        s.allowOnly("may", "guards", "read_allowlist", "change_allowlist", "checker_instructions",
                    "checker_model", "max_read_bytes");
        // A word that is not one of these is reported, and the lamp keeps the fallback, which for
        // a new lamp is `nothing`: a typo must not open the host, nor take a guard away.
        LampHostAccess may = s.oneOf("may", fallback.may(), LampHostAccess::named,
                "\"nothing\", \"read\", \"read_change\" or \"read_change_run\"");
        LampHostAccessGuards guards = s.oneOf("guards", fallback.guards(), LampHostAccessGuards::named,
                "\"allowlists\", \"allowlists_checker\" or \"allowlists_checker_user\"");
        Tuple<String> readAllowlist = allowlist(s, "read_allowlist", fallback.readAllowlist());
        Tuple<String> changeAllowlist = allowlist(s, "change_allowlist", fallback.changeAllowlist());
        String instructions = s.string("checker_instructions", fallback.checkerInstructions());
        // The checker is given the whole text with every request, so it is bounded as the
        // agent's own instructions are.
        if (instructions.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > PiSetupUtil.LONGEST_INSTRUCTIONS) {
            s.invalid("checker_instructions", "(" + instructions.length() + " characters)",
                    "no more than " + PiSetupUtil.LONGEST_INSTRUCTIONS / 1024 + " KiB; this is more than "
                  + PiSetupUtil.LONGEST_INSTRUCTIONS / 1024 + " KiB, far more than any useful instructions");
            instructions = fallback.checkerInstructions();
        }
        int maxReadBytes = bounded(s, "max_read_bytes", fallback.maxReadBytes(), 1, 16 * 1024 * 1024,
                "a number of bytes from 1 to 16777216");

        // A request judged against nothing would be allowed on the checker's own judgement, which
        // is exactly what this feature must not do. So a checker needs instructions. Every missing
        // piece is reported, not only the first: a user fixing the table should need one edit,
        // not three.
        boolean checks = may != LampHostAccess.NOTHING && guards.checks();
        if (checks && instructions.isBlank())
            s.invalid("checker_instructions", "(empty)",
                    "the instructions the checker judges against; a lamp whose guards include the checker must say "
                  + "in its own words what the agent may not do (or set guards = \"allowlists\", for no checker)");

        // The checker gets its own conversation, on the model the agent answers with unless the
        // lamp names another one here. Whether the session has a model at all is known only when
        // it starts; see LampPhase.
        String checkerModel = s.string("checker_model", fallback.checkerModel());
        if (!checkerModel.isBlank() && CliCommand.ModelOverride.idProblem(checkerModel).isPresent())
            s.invalid("checker_model", "\"" + checkerModel + "\"", "a model as the service names it, such as \"azure/gpt-6.1-sol\"");

        LampTomlConfig.HostAccess access = new LampTomlConfig.HostAccess(may, guards, readAllowlist, changeAllowlist,
                instructions, checkerModel, maxReadBytes);
        if (access.runsCommandsUnchecked()) s.report(HostAccessProblems.commandsUnchecked());
        return access;
    }

    /// `host_access.read_allowlist` or `change_allowlist`: folders, each `~`, under `~/`, or
    /// absolute. Any other is reported and left out, so the list never reaches further than the
    /// file says.
    private static Tuple<String> allowlist(ConfigSection s, String key, Tuple<String> fallback) {
        Tuple<String> folders = s.strings(key, fallback);
        for (String folder : folders)
            if (!LampTomlConfig.HostAccess.isAllowlistFolder(folder))
                s.invalid(key, "\"" + folder + "\"", "a folder written as \"~\", \"~/Documents\" or an absolute path "
                        + "such as \"/srv/data\"");
        return folders.retainIf(LampTomlConfig.HostAccess::isAllowlistFolder);
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    private static int bounded(ConfigSection s, String key, int fallback, int min, int max, String expected) {
        int value = s.integer(key, fallback);
        if (value < min || value > max) {
            s.invalid(key, Integer.toString(value), "expected " + expected);
            return fallback;
        }
        return value;
    }

    private static Optional<GpuMode> parseGpuMode(String text) {
        for (GpuMode mode : GpuMode.values())
            if (mode.configName().equals(text.toLowerCase(Locale.ROOT))) return Optional.of(mode);
        return Optional.empty();
    }

    private static Optional<WindowLayout> parseWindowLayout(String text) {
        for (WindowLayout layout : WindowLayout.values())
            if (layout.configName().equals(text.toLowerCase(Locale.ROOT))) return Optional.of(layout);
        return Optional.empty();
    }

    private static Optional<GitIdentity> parseGitIdentity(String text) {
        for (GitIdentity identity : GitIdentity.values())
            if (identity.configName().equals(text.toLowerCase(Locale.ROOT))) return Optional.of(identity);
        return Optional.empty();
    }

    private static Optional<ClipboardMode> parseClipboard(String text) {
        for (ClipboardMode mode : ClipboardMode.values())
            if (mode.configName().equals(text.toLowerCase(Locale.ROOT))) return Optional.of(mode);
        return Optional.empty();
    }

    private static Optional<Decision> parseDecision(String text) {
        for (Decision decision : Decision.values())
            if (decision.configName().equals(text.toLowerCase(Locale.ROOT))) return Optional.of(decision);
        return Optional.empty();
    }

    /// Merge only the lamp's own TOML with the supplied overlay. The caller validates the result
    /// against the user-wide file separately, so inherited values never get copied into the lamp.
    static Result<String> mergeLampToml(ConfigSource base, ConfigSource overlay) {
        return mergeLampToml(base, overlay, false);
    }

    /// [#mergeLampToml(ConfigSource, ConfigSource)], and with `listsReplaced` the overlay's
    /// MCP servers replace the file's as a whole, as every other list does, instead of merging
    /// by name: a patch's way, which removes a server by leaving it out.
    static Result<String> mergeLampToml(ConfigSource base, ConfigSource overlay, boolean listsReplaced) {
        return parseToml(base).flatMap(original -> {
            Tuple<LampProblem> problems = checkSchemaVersion(base, original);
            if (!problems.isEmpty()) return Result.err(problems);
            return parseToml(overlay).flatMap(supplied -> {
                if (supplied.has("schema_version")) {
                    Tuple<LampProblem> overlayProblems = checkSchemaVersion(overlay, supplied);
                    if (!overlayProblems.isEmpty()) return Result.err(overlayProblems);
                }
                JsonNode merged = ConfigTree.of(OldConfigUpgradeUtil.upgraded(original), base.origin())
                        .mergedWith(OldConfigUpgradeUtil.upgraded(supplied), overlay.origin(), listsReplaced).root();
                try {
                    if (merged.equals(original)) return Result.ok(base.text());
                    String text = TomlConfigFileWriterUtil.written(OldConfigUpgradeUtil.textToRewrite(base.text()), (ObjectNode) merged);
                    if (!withoutEmptyTables(TOML.readTree(text)).equals(withoutEmptyTables(merged)))
                        return Result.err(ProblemCatalogUtil.configUnparseable(overlay.origin(),
                                "the merged settings cannot be written back as equivalent TOML"));
                    return Result.ok(text);
                } catch (JacksonException e) {
                    return Result.err(ProblemCatalogUtil.configUnparseable(overlay.origin(), firstLineOf(e.getOriginalMessage())));
                }
            });
        });
    }

    private static Result<JsonNode> parseToml(ConfigSource source) {
        try {
            return Result.ok(TOML.readTree(source.text()));
        } catch (JacksonException e) {
            return Result.err(ProblemCatalogUtil.configUnparseable(source.origin(), firstLineOf(e.getOriginalMessage())));
        }
    }

    /// `settings` without the tables that set nothing, such as `[display]` with every setting
    /// commented out: a header alone sets nothing.
    private static JsonNode withoutEmptyTables(JsonNode settings) {
        if (!(settings instanceof ObjectNode object)) return settings;
        ObjectNode kept = object.deepCopy();
        for (var field : object.properties())
            if (field.getValue() instanceof ObjectNode table && table.isEmpty()) kept.remove(field.getKey());
        return kept;
    }

    private static String names(Tuple<Forward> forwards) {
        Tuple<String> out = Tuple.of(String.class);
        for (Forward forward : forwards) out = out.add("\"" + forward.name() + "\"");
        return String.join(", ", out);
    }

    private static String firstLineOf(String message) {
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }
}
