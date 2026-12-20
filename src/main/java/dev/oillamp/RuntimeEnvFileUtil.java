package dev.oillamp;

import sprouts.Association;
import sprouts.Pair;
import sprouts.Tuple;

/// Writes `.oillamp/session/runtime.env`, the settings file the container reads.
///
/// The entrypoint (a bash script running as container root) and every login shell of the agent
/// execute this file with `source`. A quoting mistake would therefore turn a configuration
/// value into a command, so the rules are strict:
///
/// - every value is wrapped in single quotes, inside which the shell expands nothing;
/// - a single quote inside a value is written as `'\''` (close, escaped quote, reopen);
/// - a value containing a line break is **refused**, because `source` would read the
///   rest as a separate command, and no real value needs one.
///
/// Keys are written in sorted order, so the file is the same for the same configuration.
final class RuntimeEnvFileUtil {

    private RuntimeEnvFileUtil() {}

    public static Result<String> render(Association<String, String> variables) {
        Tuple<String> lines = Tuple.of(String.class);
        for (Pair<String, String> entry : variables) {
            String key = entry.first();
            String value = entry.second();
            if (!key.matches("[A-Z][A-Z0-9_]*"))
                return Result.err(ProblemCatalogUtil.internal("runtime.env",
                        "'" + key + "' is not a shell-safe environment variable name"));
            if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
                return Result.err(ProblemCatalogUtil.internal("runtime.env",
                        "the value of " + key + " contains a line break, which would split the "
                      + "assignment when the entrypoint sources this file"));
            lines = lines.add(key + "=" + quote(value));
        }
        return Result.ok(String.join("\n", sorted(lines)) + "\n");
    }

    /// Environment variables copied from the host into the sandbox when they are set.
    ///
    /// The agent can read everything in `runtime.env`, and whatever it can read it can send
    /// anywhere. So this is a short, explicit list of harmless settings, never a secret: the model
    /// key in particular stays on the host, and oillamp adds it to each model request on the way
    /// out (see `Egress`). `EDENAI_BASE_URL`, `EDENAI_API_KEY` and `EDENAI_EU_ONLY` are set by the
    /// sandbox itself, to the model relay, a placeholder and EU only.
    public static final Tuple<String> INHERITED_FROM_HOST = Tuple.of(String.class,
            "EDENAI_MAX_TOKENS");

    /// The variables for this session.
    ///
    /// They are read by the entrypoint, which uses them to set up the display, the recorder and
    /// the network bridges, and by every login shell of the agent through
    /// `/etc/profile.d/oillamp.sh`, which turns them into the agent's environment.
    public static Association<String, String> variables(LampTomlConfig config,
                                                        LampLayout layout,
                                                        SessionId session,
                                                        String renderer,
                                                        Association<String, String> fromHost) {
        Association<String, String> env = Association.betweenSorted(String.class, String.class)
            .put("OILLAMP_SESSION",         session.value())
            .put("OILLAMP_AGENT_ID",        layout.agentId().value())
            .put("OILLAMP_LAMP_NAME",       layout.name())
            .put("OILLAMP_DISPLAY_WIDTH",   Integer.toString(config.display().width()))
            .put("OILLAMP_DISPLAY_HEIGHT",  Integer.toString(config.display().height()))
            .put("OILLAMP_DISPLAY_SCALE",   Double.toString(config.display().scale()))
            .put("OILLAMP_WINDOWS",         config.display().windows().configName())
            .put("OILLAMP_WALLPAPER",       config.display().wallpaper().configName())
            .put("OILLAMP_BACKGROUND",      config.display().backgroundShown())
            .put("OILLAMP_RENDERER",        renderer)
            .put("OILLAMP_VNC_MAX_FPS",     Integer.toString(config.viewer().maxFps()))
            .put("OILLAMP_RECORDING_ENABLED", Boolean.toString(config.recording().enabled()))
            .put("OILLAMP_RECORDING_CODEC", config.recording().codec())
            .put("OILLAMP_RECORDING_CRF",   Integer.toString(config.recording().crf()))
            .put("OILLAMP_RECORDING_MAX_FPS", Integer.toString(config.recording().maxFps()))
            .put("OILLAMP_PROXY_PORT",      Integer.toString(Forward.PROXY_PORT))
            .put("OILLAMP_MODEL_PORT",      Integer.toString(Forward.MODEL_PORT))
            .put("OILLAMP_MODEL_EU_ONLY",   config.model().euOnly() ? "1" : "0")
            .put("OILLAMP_FORWARDS",        forwardList(config))
            .put("OILLAMP_MCP_PORT",        config.mcpServers().isEmpty() ? "" : Integer.toString(Forward.MCP_PORT))
            .put("OILLAMP_WEB",             webList(config))
            // Read by the agent's shell profile, which puts each directory in front of PATH.
            .put("OILLAMP_PREPEND_TO_PATH", String.join(":", config.environment().prependToPath()));

        for (Pair<String, String> inherited : fromHost)
            env = env.put(inherited.first(), inherited.second());

        for (Forward forward : config.forwards())
            if (config.llm().isPresent() && config.llm().get().forward().equals(forward.name())) {
                LampTomlConfig.Llm llm = config.llm().get();
                env = env.put("OILLAMP_LLM_BASE_URL", forward.inContainerUrl(llm.basePath()))
                         .put("OILLAMP_LLM_MODELS",   String.join(",", llm.models()))
                         .put("OILLAMP_LLM_PROVIDER", llm.providerName());
            }
        return env;
    }

    /// The contents of `environment.env`: the lamp's `environment.variables`, one assignment a
    /// line, quoted like `runtime.env`.
    ///
    /// A file of its own, because `runtime.env` is also read by the container's first process,
    /// as root, and a variable such as `LD_PRELOAD` or `BASH_ENV` would change what that process
    /// runs. Only the agent's shell profile reads this one. [ConfigLoadingUtil] has already
    /// refused names that are not shell names, names the sandbox sets itself, and values with a
    /// line break.
    static String renderAgentEnvironment(LampTomlConfig.Environment environment) {
        StringBuilder out = new StringBuilder(
                "# environment.variables of this lamp's oillamp.toml, read by /etc/profile.d/oillamp.sh\n");
        for (Pair<String, String> variable : environment.variables())
            out.append(variable.first()).append('=').append(quote(variable.second())).append('\n');
        return out.toString();
    }

    /// `"name:port name:port"`, which the entrypoint splits to start one bridge per forward.
    private static String forwardList(LampTomlConfig config) {
        Tuple<String> entries = Tuple.of(String.class);
        for (Forward forward : config.forwards())
            entries = entries.add(forward.name() + ":" + forward.port());
        return String.join(" ", entries);
    }

    /// `"name:port name:port"`, which the entrypoint splits to serve one `web-<name>.sock` per
    /// published port. Empty when `web.publish` is `off`.
    private static String webList(LampTomlConfig config) {
        Tuple<String> entries = Tuple.of(String.class);
        for (LampTomlConfig.Web.Port port : config.web().published())
            entries = entries.add(port.name() + ":" + port.port());
        return String.join(" ", entries);
    }

    /// Wraps a value so that a POSIX shell reproduces it byte for byte.
    public static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static Tuple<String> sorted(Tuple<String> lines) {
        return lines.sort(String::compareTo);
    }
}
