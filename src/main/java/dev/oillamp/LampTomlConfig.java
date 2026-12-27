package dev.oillamp;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

import dev.cli.LampConfig;
import dev.cli.CliCommand;
import dev.cli.LampAguiToken;
import dev.cli.LampHostAccess;
import dev.cli.LampHostAccessGuards;
import dev.cli.LampWallpaper;
import dev.cli.LampWebPublishing;

import sprouts.Association;
import sprouts.Tuple;
import sprouts.ValueSet;

/// A lamp's complete, validated configuration.
///
/// The fields follow the TOML configuration format. The values combine built-in defaults,
/// the user-wide `~/.config/oillamp/config.toml`, and the lamp's own `oillamp.toml`.
/// At startup, some values can also be overridden for that session by command-line options.
///
/// [ConfigLoadingUtil] checks every value before building this: the display size is in range,
/// the address ranges parse, no two forwards share a name or a port, and `llm.forward` names a
/// forward that exists. Code that reads it does not need to validate again, and every configuration
/// mistake is reported in one place, with its file and key path.
///
/// Some settings are read and validated but not yet used; see "Configuration reference" in
/// `docs/ARCHITECTURE.md`.
record LampTomlConfig(
    Display display,
    OpenOnStart openOnStart,
    Viewer viewer,
    Terminal terminal,
    Recording recording,
    Limits limits,
    NetworkPolicy network,
    Tuple<Forward> forwards,
    Tuple<McpServer> mcpServers,
    Tuple<SkillSource> skills,
    Optional<Llm> llm,
    Model model,
    Git git,
    AgentTools agentTools,
    Image image,
    Environment environment,
    Host host,
    Timeouts timeouts,
    Schedule schedule,
    HostAccess hostAccess,
    Autosave autosave,
    History history,
    Web web,
    AgUi agui,
    LampConfig.Acp acp
) {
    LampTomlConfig {
        // A published forward port would give the host's browser the forward's target, which the
        // user chose for the sandbox only.
        for (Web.Port port : web.ports()) {
            Optional<String> forward = Web.Port.forwardProblem(port.port(), forwards);
            if (forward.isPresent()) throw new IllegalArgumentException(forward.get());
        }
    }

    /// The same configuration with other `[model]` settings, such as those an application gave
    /// on the command line for one session.
    LampTomlConfig withModel(Model changed) {
        return new LampTomlConfig(display, openOnStart, viewer, terminal, recording, limits, network, forwards, mcpServers, skills, llm,
                              changed, git, agentTools, image, environment, host, timeouts, schedule, hostAccess, autosave, history, web, agui, acp);
    }

    /// The same configuration with other `[schedule]` settings.
    LampTomlConfig withSchedule(Schedule changed) {
        return new LampTomlConfig(display, openOnStart, viewer, terminal, recording, limits, network, forwards, mcpServers, skills, llm,
                              model, git, agentTools, image, environment, host, timeouts, changed, hostAccess, autosave, history, web, agui, acp);
    }

    /// The same configuration with other `[host_access]` settings, such as the requirements an
    /// application gave for one session.
    LampTomlConfig withHostAccess(HostAccess changed) {
        return new LampTomlConfig(display, openOnStart, viewer, terminal, recording, limits, network, forwards, mcpServers, skills, llm,
                              model, git, agentTools, image, environment, host, timeouts, schedule, changed, autosave, history, web, agui, acp);
    }

    /// The same configuration with other `[autosave]` settings.
    LampTomlConfig withAutosave(Autosave changed) {
        return new LampTomlConfig(display, openOnStart, viewer, terminal, recording, limits, network, forwards, mcpServers, skills, llm,
                              model, git, agentTools, image, environment, host, timeouts, schedule, hostAccess, changed, history, web, agui, acp);
    }

    /// The same configuration with other `[web]` settings.
    LampTomlConfig withWeb(Web changed) {
        return new LampTomlConfig(display, openOnStart, viewer, terminal, recording, limits, network, forwards, mcpServers, skills, llm,
                              model, git, agentTools, image, environment, host, timeouts, schedule, hostAccess, autosave, history, changed, agui, acp);
    }

    /// The same configuration with other `[[network.mcp]]` servers.
    LampTomlConfig withMcpServers(Tuple<McpServer> changed) {
        return new LampTomlConfig(display, openOnStart, viewer, terminal, recording, limits, network, forwards, changed, skills, llm,
                              model, git, agentTools, image, environment, host, timeouts, schedule, hostAccess, autosave, history, web, agui, acp);
    }

    /// The same configuration with another `[history]` setting.
    LampTomlConfig withHistory(History changed) {
        return new LampTomlConfig(display, openOnStart, viewer, terminal, recording, limits, network, forwards, mcpServers, skills, llm,
                              model, git, agentTools, image, environment, host, timeouts, schedule, hostAccess, autosave, changed, web, agui, acp);
    }

    /// `[web]`: which web servers inside the sandbox the host's browser may open.
    ///
    /// Each published port is reached from the host on a loopback TCP port the session picks. A
    /// page from it runs in the user's browser, where it can send requests to the user's other
    /// local web servers and to other lamps' published ports. That is why publishing has levels,
    /// and why `off` exists.
    ///
    /// @param publish which ports are published
    /// @param ports   the ports published from the start with `listed`, `any` and `ask`, each with
    ///                a name; sorted by name
    record Web(LampWebPublishing publish, Tuple<Port> ports) {

        Web {
            for (int i = 0; i < ports.size(); i++) {
                Optional<String> clash = Port.clash(ports.get(i), ports.sliceFirst(i));
                if (clash.isPresent()) throw new IllegalArgumentException(clash.get());
            }
        }

        /// The ports a session publishes as it opens: none with `off`, the listed ones otherwise.
        /// With `ask` and `any`, more may follow during the session.
        Tuple<Port> published() {
            return switch (publish) {
                case OFF -> Tuple.of(Port.class);
                case LISTED, ASK, ANY -> ports;
            };
        }

        /// One entry of `web.ports`: a name, and the port inside the sandbox a server listens on.
        ///
        /// What makes a name or a port wrong is said here once, by [#nameProblem], [#portProblem],
        /// [#forwardProblem] and [#clash], for the loader and for the constructors
        /// alike.
        record Port(String name, int port) {
            /// The longest name, so that the host's path to `web-<name>.sock` stays well inside the
            /// kernel's 107-byte limit on socket paths.
            static final int LONGEST_NAME = 32;

            Port {
                Optional<String> wrong = nameProblem(name).or(() -> portProblem(port));
                if (wrong.isPresent()) throw new IllegalArgumentException("web port " + name + " = " + port + ": " + wrong.get());
            }

            /// `web-<name>.sock` in the infra socket directory, where the sandbox serves this port.
            String socketFileName() { return "web-" + name + ".sock"; }

            /// Why `name` cannot name a web port, or empty if it can.
            static Optional<String> nameProblem(String name) {
                return name.matches("[a-z0-9-]+") && name.length() <= LONGEST_NAME ? Optional.empty()
                        : Optional.of("expected a name of up to " + LONGEST_NAME + " lowercase letters, digits and dashes");
            }

            /// Why `port` can never be published, whatever else the lamp has, or empty if it can:
            /// below 1024, or one of oillamp's own ports inside the sandbox.
            static Optional<String> portProblem(int port) {
                if (port < 1024 || port > 65535)
                    return Optional.of("expected a port between 1024 and 65535");
                if (port == Forward.PROXY_PORT)
                    return Optional.of("port " + port + " is the sandbox's egress proxy — it cannot be published");
                if (port == Forward.MODEL_PORT)
                    return Optional.of("port " + port + " is where the sandbox reaches the model service "
                            + "through oillamp — it cannot be published");
                if (port == Forward.MCP_PORT)
                    return Optional.of("port " + port + " is where the sandbox reaches the lamp's MCP servers "
                            + "through oillamp — it cannot be published");
                if (port == Forward.MARIONETTE_PORT)
                    return Optional.of("port " + port + " is where `lamp fetch` drives its headless Firefox "
                            + "— it cannot be published");
                return Optional.empty();
            }

            /// Why `port` cannot be published beside the lamp's `forwards`, or empty if it can:
            /// publishing a forward's port would give the browser the forward's target.
            static Optional<String> forwardProblem(int port, Tuple<Forward> forwards) {
                for (Forward forward : forwards)
                    if (forward.port() == port)
                        return Optional.of("port " + port + " is the forward \"" + forward.name() + "\"; publishing it would "
                                + "give your browser the forward's target, which you chose for the sandbox only");
                return Optional.empty();
            }

            /// Why `candidate` cannot be listed beside `before`, or empty if it can: each name and
            /// each port is listed once.
            static Optional<String> clash(Port candidate, Tuple<Port> before) {
                for (Port other : before) {
                    if (other.name().equals(candidate.name()))
                        return Optional.of("web port names must be unique — \"" + candidate.name() + "\" is listed twice");
                    if (other.port() == candidate.port())
                        return Optional.of("web ports must be unique — port " + candidate.port()
                                + " is already listed as \"" + other.name() + "\"");
                }
                return Optional.empty();
            }
        }
    }

    /// `[agui]`: whether the lamp's session serves its agent over AG-UI, the protocol through which
    /// chat clients, such as a web page or an app, talk to an agent, and who may use the server.
    /// `docs/AGUI.md` has the design.
    ///
    /// Whoever can use the server can do what the agent can do, host access included. So every
    /// request needs a token, and a web page also an origin the user allowed.
    sealed interface AgUi {
        /// The port the template writes, which a server turned off keeps where the file has none.
        int DEFAULT_PORT = 7700;

        /// `serve = "off"`: no server, as if oillamp had none. The other keys are not checked, and
        /// are kept only for an application that shows them, for when the server is turned on: a
        /// value that would not be valid is left out, and the port is [#DEFAULT_PORT] where the
        /// file has none.
        ///
        /// @param port       `port`, whatever number it is
        /// @param tokens     the valid hashes of `tokens_as_sha256`
        /// @param logins     the valid logins of `logins_as_sha256`, each username once
        /// @param webOrigins the valid origins of `allowed_web_origins`
        /// @param hosts      the valid host names of `hosts`
        record Off(int port, Tuple<TokenSha256> tokens, Tuple<LampAguiToken.Login> logins, Tuple<WebOrigin> webOrigins,
                   Tuple<String> hosts) implements AgUi {
            /// No server, and nothing kept for one.
            static Off nothing() {
                return new Off(DEFAULT_PORT, Tuple.of(TokenSha256.class), Tuple.of(LampAguiToken.Login.class),
                        Tuple.of(WebOrigin.class), Tuple.of(String.class));
            }
        }

        /// `serve = "local"`, `"anywhere"` or `"open"`: the session serves the agent on `port` of this machine.
        ///
        /// @param reach      who can connect
        /// @param port       the TCP port on this machine the server listens on
        /// @param tokens     the SHA-256 of each random token a client may send
        /// @param logins     the logins, each with the SHA-256 of the token a client makes from its
        ///                   username and a password; at least one of these or of `tokens`
        /// @param webOrigins `allowed_web_origins`: the web pages that may use the server. A
        ///                   request from any other page is refused, whatever token it carries;
        ///                   apps and scripts send no origin and need none
        record Serving(Reach reach, int port, Tuple<TokenSha256> tokens, Tuple<LampAguiToken.Login> logins,
                       Tuple<WebOrigin> webOrigins) implements AgUi {
            public Serving {
                Optional<String> wrong = portProblem(port);
                if (wrong.isPresent()) throw new IllegalArgumentException("agui.port = " + port + ": " + wrong.get());
                if (tokens.isEmpty() && logins.isEmpty())
                    throw new IllegalArgumentException("agui needs at least one token or login");
            }
        }

        /// Who can connect to the server.
        sealed interface Reach {
            /// `serve = "local"`: programs on this machine only. The server listens on 127.0.0.1
            /// and answers requests addressed to `localhost`, `127.0.0.1` or `[::1]`.
            record Local() implements Reach {}

            /// `serve = "anywhere"`: programs on this machine, and the person's own devices from
            /// anywhere through a meeting point. The server listens on 127.0.0.1 exactly as with
            /// `local`; the lamp's identity key, `.oillamp/keys/agui_ed25519`, gives the address.
            record Anywhere() implements Reach {}

            /// `serve = "open"`: other machines too, such as a reverse proxy that serves it over
            /// HTTPS under the user's own domain. The server listens on every address and answers
            /// requests addressed to `hosts` as well.
            record Open(Tuple<String> hosts) implements Reach {
                public Open {
                    for (String host : hosts)
                        hostProblem(host).ifPresent(wrong -> { throw new IllegalArgumentException("agui.hosts: " + host + ": " + wrong); });
                }
            }
        }

        /// The SHA-256 of a token, as 64 hexadecimal digits, in lowercase.
        record TokenSha256(String hex) {
            public TokenSha256 {
                if (!hex.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("agui.tokens_as_sha256: " + hex);
            }

            /// The hash as `tokens_as_sha256` may write it, in either case, or empty for text that
            /// is not 64 hexadecimal digits.
            static Optional<TokenSha256> read(String text) {
                String hex = text.strip().toLowerCase(Locale.ROOT);
                return hex.matches("[0-9a-f]{64}") ? Optional.of(new TokenSha256(hex)) : Optional.empty();
            }
        }

        /// A web page's origin, as a browser sends it in the `Origin` header: `https://` or
        /// `http://`, a host and maybe a port, such as `https://chat.example.com`, and nothing
        /// after it.
        record WebOrigin(String value) {
            public WebOrigin {
                if (!isOrigin(value)) throw new IllegalArgumentException("agui.allowed_web_origins: " + value);
            }

            static boolean isOrigin(String text) {
                return text.matches("https?://[a-z0-9.-]+(:\\d{1,5})?") || text.matches("https?://\\[[0-9a-f:]+](:\\d{1,5})?");
            }
        }

        /// Why `port` cannot be the server's, or empty if it can.
        static Optional<String> portProblem(int port) {
            return port >= 1024 && port <= 65535 ? Optional.empty() : Optional.of("expected a port between 1024 and 65535");
        }

        /// Why `host` cannot be one of `hosts`, or empty if it can: a host name in lowercase,
        /// such as `agent.example.com`, without a scheme or a port.
        static Optional<String> hostProblem(String host) {
            return host.matches("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*") ? Optional.empty()
                    : Optional.of("expected a host name such as \"agent.example.com\", in lowercase, without a scheme or a port");
        }
    }

    /// How far a lamp's history may grow beyond its first snapshot, the baseline, on all branches
    /// together: `[history].max_growth_gb`. Past it, each save deletes the snapshots saved longest
    /// ago. Zero never deletes a snapshot. Like recording retention, a GB here is 1024 cubed bytes.
    record History(double maxGrowthGb) {
        /// The largest `max_growth_gb` a lamp can have.
        static final double MOST_GB = 10_000;

        History {
            if (!Double.isFinite(maxGrowthGb) || maxGrowthGb < 0 || maxGrowthGb > MOST_GB)
                throw new IllegalArgumentException("history.max_growth_gb must be between 0 and 10000");
        }
        long allowanceBytes() { return (long) (maxGrowthGb * 1024L * 1024L * 1024L); }
    }

    /// The version of the config schema this build writes and understands.
    static final int SCHEMA_VERSION = 1;

    /// @param background the colour the wallpaper is drawn on, as `#rrggbb`, or empty for the
    ///                   wallpaper's own, see [LampWallpaper#background()]
    record Display(int width, int height, double scale, GpuMode gpu, WindowLayout windows,
                   LampWallpaper wallpaper, String background) {
        Display {
            if (width  < 640 || width  > 7680) throw new IllegalArgumentException("display.width out of range: " + width);
            if (height < 480 || height > 4320) throw new IllegalArgumentException("display.height out of range: " + height);
            if (scale  < 0.5 || scale  > 4.0)  throw new IllegalArgumentException("display.scale out of range: " + scale);
            if (!background.isEmpty() && !LampWallpaper.isColour(background))
                throw new IllegalArgumentException("display.background is not a colour such as \"#15121c\": " + background);
        }
        String size() { return width + "x" + height; }
        /// The colour the desktop's wallpaper is drawn on: [#background] or, where that is empty,
        /// the wallpaper's own.
        String backgroundShown() { return background.isEmpty() ? wallpaper.background() : background; }
    }

    /// `[open_on_start]`: what `oillamp at` opens once the sandbox is up.
    ///
    /// @param shell       the shell window
    /// @param viewer      the viewer onto the sandbox's desktop
    /// @param opencodeWeb OpenCode's web interface, in the user's browser
    record OpenOnStart(boolean shell, boolean viewer, boolean opencodeWeb) {

        /// What one session opens: these settings, with what `flags` say in their place.
        ///
        /// An `embedded` session opens nothing, because its application shows it. With
        /// `NO_WINDOWS`, `opencodeWeb` stays as it is: OpenCode is started and its link printed,
        /// and only the browser is left closed.
        OpenOnStart forSession(ValueSet<CliCommand.At.Flag> flags, boolean embedded) {
            if (embedded) return new OpenOnStart(false, false, false);
            boolean windows = !flags.contains(CliCommand.At.Flag.NO_WINDOWS);
            return new OpenOnStart(
                    windows && chosen(flags, CliCommand.At.Flag.SPAWN_SHELL, CliCommand.At.Flag.NO_SHELL, shell),
                    windows && chosen(flags, CliCommand.At.Flag.SPAWN_VIEWER, CliCommand.At.Flag.NO_VIEWER, viewer),
                    chosen(flags, CliCommand.At.Flag.SPAWN_OPENCODE_WEB, CliCommand.At.Flag.NO_OPENCODE_WEB, opencodeWeb));
        }

        private static boolean chosen(ValueSet<CliCommand.At.Flag> flags, CliCommand.At.Flag on,
                                      CliCommand.At.Flag off, boolean setting) {
            return flags.contains(on) || (setting && !flags.contains(off));
        }
    }

    record Viewer(ClipboardMode clipboard, boolean viewOnly, int maxFps) {
        Viewer {
            if (maxFps < 1 || maxFps > 120) throw new IllegalArgumentException("viewer.max_fps out of range: " + maxFps);
        }
    }

    /// Which terminal emulator opens the sandbox shell.
    sealed interface Terminal {
        /// Detect it: the desktop's own terminal first, then the first installed one from the table.
        record Auto() implements Terminal {}
        record Profile(TerminalProfileId id) implements Terminal {}
        /// A user-supplied argv template containing `{cmd}` and optionally `{title}`.
        record Custom(Tuple<String> template) implements Terminal {}
    }

    record Recording(boolean enabled, String codec, int crf, int maxFps,
                     int maxAgeDays, int maxTotalGb) {
        Recording {
            if (crf < 0 || crf > 51)   throw new IllegalArgumentException("recording.crf out of range: " + crf);
            if (maxFps < 1)            throw new IllegalArgumentException("recording.max_fps must be positive");
            if (maxAgeDays < 0)        throw new IllegalArgumentException("recording.max_age_days cannot be negative");
            if (maxTotalGb < 0)        throw new IllegalArgumentException("recording.max_total_gb cannot be negative");
        }
    }

    record Limits(String memory, int cpus, int pids) {
        Limits {
            if (!memory.matches("\\d+[kmgKMG]?")) throw new IllegalArgumentException("limits.memory: " + memory);
            if (cpus < 0)  throw new IllegalArgumentException("limits.cpus cannot be negative");
            if (pids < 64) throw new IllegalArgumentException("limits.pids is far too low: " + pids);
        }
        /// `cpus = 0` means all host CPUs but one, so the host's own desktop stays responsive.
        int resolveCpus(int hostCpuCount) { return cpus > 0 ? cpus : Math.max(1, hostCpuCount - 1); }
    }

    /// `[llm]`. `apiKeyEnv` and `apiKeyFile` are not used yet.
    record Llm(String forward, String basePath, String apiKeyEnv, String apiKeyFile,
               Tuple<String> models, String providerName) {}

    /// `[model]`: where oillamp sends the sandbox's model requests, and where it finds the key.
    ///
    /// Both stay on the host. Inside the sandbox the harnesses always see the same local address
    /// and a placeholder key, whatever is set here.
    ///
    /// @param service the model service, such as `https://api.eu.edenai.run`, or a model server
    ///                on this machine with the path of its API, such as
    ///                `http://127.0.0.1:11434/v1`. Plain `http` only for a service on this
    ///                machine's loopback, so the key never crosses a network unencrypted
    /// @param keyEnv  the host environment variable holding the key, read when a session starts
    record Model(URI service, String keyEnv) {
        Model {
            if (!keyEnv.matches("[A-Za-z_][A-Za-z0-9_]*"))
                throw new IllegalArgumentException("model.key_env is not a variable name: " + keyEnv);
        }

        /// Whether the harnesses offer only models served in the EU. True for Eden AI, whose
        /// model list says where each model is served. Any other service is the user's own
        /// choice, and its model list says nothing about regions, so filtering it by region
        /// would leave no model at all.
        boolean euOnly() {
            String host = Optional.ofNullable(service.getHost()).orElse("");
            return host.equals("edenai.run") || host.endsWith(".edenai.run");
        }

        /// Whether the service is on this machine, such as Ollama. Its models then run on this
        /// machine too, which can take minutes to begin an answer.
        boolean onThisMachine() {
            String host = Optional.ofNullable(service.getHost()).orElse("");
            return host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]");
        }
    }

    /// `[git]`: the name and email on the commits the agent makes.
    ///
    /// Without one, git in the sandbox refuses to commit, and an agent then tends to set one
    /// itself inside the repository, where it stays and is used by the user's own tools too.
    ///
    /// @param name  used only with [GitIdentity#CUSTOM]
    /// @param email used only with [GitIdentity#CUSTOM]
    record Git(GitIdentity identity, String name, String email) {
        Git {
            if (name.matches("(?s).*[\\r\\n].*") || email.matches("(?s).*[\\r\\n].*"))
                throw new IllegalArgumentException("git.name and git.email are one line each");
        }
    }

    /// `[agent_tools]`. Versions of the friendly names `opencode` and `pi`, latest by default.
    ///
    /// @param maxParallelSubagents how many subagents pi's `spawn_agents` tool runs at once; 0
    ///                             leaves pi without the tool
    record AgentTools(Tuple<String> install, Association<String, String> versions, int maxParallelSubagents) {
        AgentTools {
            if (maxParallelSubagents < 0) throw new IllegalArgumentException("agent_tools.max_parallel_subagents cannot be negative");
        }
        /// Whether pi gets the `spawn_agents` tool in this lamp.
        boolean subagents() { return maxParallelSubagents > 0 && install.contains("pi"); }
    }

    /// `[image]`: what goes into the sandbox image. Every value is a build argument, and so part of
    /// the image's hash: changing one builds a new image at the next start.
    ///
    /// @param extraAptPackages   Debian packages installed with the toolchain
    /// @param extraSetupScript   a bash script, run as root in a layer of its own after the
    ///                           harnesses are installed and before oillamp creates the two users,
    ///                           copies its own files and removes every setuid bit; empty for none
    record Image(String base, String nodeVersion, String jdkPackage, Tuple<String> extraAptPackages,
                 String extraSetupScript) {}

    /// `[environment]`: what the agent's shells find set, applied at each session start, without
    /// building a new image.
    ///
    /// Both are written into `/oillamp/session/environment.env`, which only the agent's shell
    /// profile `/etc/profile.d/oillamp.sh` reads. The container's first process, which runs as
    /// root, reads `runtime.env` and never this file.
    ///
    /// @param variables     environment variables, by name; never one in [#isReserved]
    /// @param prependToPath absolute directories put in front of `PATH`, the first one first,
    ///                      behind only the agent's own `~/.local/bin` and SDKMAN's candidates
    record Environment(Association<String, String> variables, Tuple<String> prependToPath) {

        /// What a variable name must look like to be written into a file the shell sources.
        static final String NAME_PATTERN = "[A-Za-z_][A-Za-z0-9_]*";

        /// What a directory in `prepend_to_path` must look like: absolute, and without `:`, which
        /// separates `PATH`'s entries, spaces or the characters a shell expands.
        static final String DIRECTORY_PATTERN = "/[A-Za-z0-9._@+=,/-]*";

        /// Variables that the sandbox sets itself, or that the shell sets for every user, and that
        /// `[environment]` may therefore not set: the proxy, the display, the model relay, the
        /// home and the paths the profile builds. `PATH` is extended with `prepend_to_path`.
        private static final Tuple<String> RESERVED = Tuple.of(String.class,
                "PATH", "LD_LIBRARY_PATH", "HOME", "USER", "LOGNAME", "SHELL", "PWD",
                "LANG", "LC_ALL", "DISPLAY", "WAYLAND_DISPLAY", "GDK_BACKEND", "QT_QPA_PLATFORM",
                "MOZ_ENABLE_WAYLAND", "_JAVA_AWT_WM_NONREPARENTING", "DBUS_SESSION_BUS_ADDRESS",
                "NODE_USE_ENV_PROXY", "JAVA_TOOL_OPTIONS", "OPENCODE_CONFIG",
                "PIP_USER", "PIP_BREAK_SYSTEM_PACKAGES", "SDKMAN_DIR",
                // bash's own: read-only ones, which would make reading the file fail, and ones
                // that change how every shell parses, prompts, starts or times out
                "UID", "EUID", "PPID", "GROUPS", "SHELLOPTS", "BASHOPTS", "IFS", "TMOUT", "ENV",
                "PS1", "PS2", "PS3", "PS4", "PROMPT_COMMAND", "CDPATH");

        /// Prefixes of the same: oillamp's own settings, the model relay's and the desktop's.
        private static final Tuple<String> RESERVED_PREFIXES = Tuple.of(String.class,
                "OILLAMP_", "EDENAI_", "XDG_", "BASH_");

        /// The proxy variables, which tools read in either case.
        private static final Tuple<String> RESERVED_IN_EITHER_CASE = Tuple.of(String.class,
                "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY", "ALL_PROXY");

        /// Whether `[environment]` may not set this variable, because the sandbox sets it.
        static boolean isReserved(String name) {
            if (RESERVED.contains(name)) return true;
            if (RESERVED_IN_EITHER_CASE.contains(name.toUpperCase(Locale.ROOT))) return true;
            for (String prefix : RESERVED_PREFIXES)
                if (name.startsWith(prefix)) return true;
            return false;
        }
    }

    /// `[host]`. `autoInstall = false` has the same effect as `--no-install`: missing host packages are reported, not installed.
    record Host(boolean autoInstall) {}

    /// `[timeouts]`. The wait for readiness is doubled straight after an image build.
    record Timeouts(int containerReadySeconds, int terminalConnectSeconds, int stopSeconds) {
        Timeouts {
            if (containerReadySeconds  < 1) throw new IllegalArgumentException("timeouts.container_ready_seconds");
            if (terminalConnectSeconds < 1) throw new IllegalArgumentException("timeouts.terminal_connect_seconds");
            if (stopSeconds            < 1) throw new IllegalArgumentException("timeouts.stop_seconds");
        }
        Duration containerReady()  { return Duration.ofSeconds(containerReadySeconds); }
        Duration terminalConnect() { return Duration.ofSeconds(terminalConnectSeconds); }
        Duration stop()            { return Duration.ofSeconds(stopSeconds); }
    }

    /// `[schedule]`: whether jobs may wake the agent while a session runs, and the limits on the
    /// jobs the agent adds for itself. The user's own jobs have no limits besides the run time.
    ///
    /// @param maxAgentJobs            how many jobs the agent may have on the schedule at once
    /// @param minAgentIntervalMinutes the shortest time between two runs of one of the agent's jobs
    /// @param maxAgentDays            how long one of the agent's jobs may stay on the schedule
    /// @param maxAgentRunsPerDay      how many of the agent's jobs may run in any 24 hours
    /// @param maxRunMinutes           how long any run may take before it is stopped
    /// @param notesMaxKb              how large the agent's notes may grow, in kilobytes
    /// @param maxDelayMinutes         how late a job's run may start; a run found later than this
    ///                                is missed, not made. 0 for no limit
    record Schedule(boolean enabled, int maxAgentJobs, int minAgentIntervalMinutes,
                    int maxAgentDays, int maxAgentRunsPerDay, int maxRunMinutes,
                    int notesMaxKb, int maxDelayMinutes) {
        Schedule {
            if (maxAgentJobs < 0)            throw new IllegalArgumentException("schedule.max_agent_jobs cannot be negative");
            if (minAgentIntervalMinutes < 1) throw new IllegalArgumentException("schedule.min_agent_interval_minutes");
            if (maxAgentDays < 1)            throw new IllegalArgumentException("schedule.max_agent_days");
            if (maxAgentRunsPerDay < 0)      throw new IllegalArgumentException("schedule.max_agent_runs_per_day cannot be negative");
            if (maxRunMinutes < 1)           throw new IllegalArgumentException("schedule.max_run_minutes");
            if (notesMaxKb < 1)              throw new IllegalArgumentException("schedule.notes_max_kb");
            if (maxDelayMinutes < 0)         throw new IllegalArgumentException("schedule.max_delay_minutes cannot be negative");
        }
        Schedule switchedOn() {
            return new Schedule(true, maxAgentJobs, minAgentIntervalMinutes, maxAgentDays,
                                maxAgentRunsPerDay, maxRunMinutes, notesMaxKb, maxDelayMinutes);
        }
        Duration minAgentInterval() { return Duration.ofMinutes(minAgentIntervalMinutes); }
        Duration maxAgentLife()     { return Duration.ofDays(maxAgentDays); }
        Duration maxRun()           { return Duration.ofMinutes(maxRunMinutes); }
        /// How late a run may start, or empty when there is no limit.
        Optional<Duration> maxDelay() {
            return maxDelayMinutes == 0 ? Optional.empty() : Optional.of(Duration.ofMinutes(maxDelayMinutes));
        }
    }

    /// `[autosave]`: the moments oillamp saves the lamp by itself. `oillamp history <dir> save`
    /// and the save before a restore happen whatever these say.
    ///
    /// @param startup   as a session starts, before the sandbox runs
    /// @param shutdown  as a session ends, after the sandbox has stopped
    /// @param beforeRun just before a run wakes the agent, so that what the user changed and what
    ///                  the run changed are separate snapshots
    /// @param afterRun  as a run ends. The next job's prompt tells the agent what its last runs
    ///                  said and changed from these snapshots, so without them it is told nothing
    /// @param chatQuietMinutes how long a chat must have been quiet before it is saved, once for
    ///                  all its questions. `beforeRun` and `afterRun` then apply to jobs' runs
    ///                  only. 0 saves around each question as around a job's run
    record Autosave(boolean startup, boolean shutdown, boolean beforeRun, boolean afterRun, int chatQuietMinutes) {
        /// The longest a chat can be left unsaved: a day.
        static final int MOST_QUIET_MINUTES = 24 * 60;

        Autosave {
            if (chatQuietMinutes < 0 || chatQuietMinutes > MOST_QUIET_MINUTES)
                throw new IllegalArgumentException("autosave.chat_quiet_minutes must be between 0 and " + MOST_QUIET_MINUTES);
        }

        /// Whether a question's run is saved by itself, as a job's is, rather than with the rest
        /// of its chat once it is quiet.
        boolean savesEachQuestion() { return chatQuietMinutes == 0; }
    }

    Optional<Forward> forwardNamed(String name) {
        for (Forward forward : forwards)
            if (forward.name().equals(name)) return Optional.of(forward);
        return Optional.empty();
    }

    /// The forward that `llm.forward` names, if both are configured.
    Optional<Forward> llmForward() {
        return llm.flatMap(config -> forwardNamed(config.forward()));
    }

    /// `[host_access]`: whether the agent may reach the host through oillamp, what it may do
    /// there, and what each request passes through first.
    ///
    /// Off unless `may` is other than `nothing`. The checker instructions are the user's own
    /// words; they are the only authority the checker has, and the agent never sees them.
    ///
    /// @param may                 what the agent may do on the host; `nothing` serves no tools
    /// @param guards              what each request passes through before it happens
    /// @param readAllowlist       the folders the agent may read, each as `~`, `~/…` or an
    ///                            absolute path
    /// @param changeAllowlist     the folders the agent may read and change, and run commands
    ///                            in, written the same way
    /// @param checkerInstructions the user's text, given to the checker with every request
    /// @param checkerModel        the model that judges, as the service names it; empty to judge
    ///                            with the model the agent answers with
    /// @param maxReadBytes        how much of one file the agent may be handed
    record HostAccess(LampHostAccess may, LampHostAccessGuards guards, Tuple<String> readAllowlist,
                      Tuple<String> changeAllowlist, String checkerInstructions,
                      String checkerModel, int maxReadBytes) {
        HostAccess {
            if (maxReadBytes < 1) throw new IllegalArgumentException("host_access.max_read_bytes");
            for (String folder : readAllowlist.addAll(changeAllowlist))
                if (!isAllowlistFolder(folder))
                    throw new IllegalArgumentException("host_access allowlist entries must be ~, start with ~/, "
                            + "or be absolute paths: " + folder);
        }

        /// Whether a session serves the host tools at all.
        boolean enabled() { return may != LampHostAccess.NOTHING; }

        /// Whether a model judges each request, before it happens.
        boolean checks() { return enabled() && guards.checks(); }

        /// Whether commands run with nothing but the allowlists in their way: no checker, and
        /// nobody asked. Allowed, and warned about loudly.
        boolean runsCommandsUnchecked() {
            return may == LampHostAccess.MAY_READ_CHANGE_RUN && !guards.checks();
        }

        HostAccess withCheckerInstructions(String changed) {
            return new HostAccess(may, guards, readAllowlist, changeAllowlist, changed, checkerModel, maxReadBytes);
        }

        /// Whether `folder` can be an allowlist entry: `~`, a path starting with `~/`, or an
        /// absolute path.
        static boolean isAllowlistFolder(String folder) {
            return folder.equals("~") || folder.startsWith("~/") || folder.startsWith("/");
        }
    }
}
