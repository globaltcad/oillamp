package dev.oillamp;

import dev.cli.LampConfig;
import dev.cli.LampHostAccess;
import dev.cli.LampHostAccessGuards;

import sprouts.Association;
import sprouts.Tuple;

/// The text of files oillamp generates: the commented `oillamp.toml`, the lamp's
/// `README.txt`, the agent's `.bashrc` and the bash completion script.
///
/// They are Java text blocks rather than resource files, so no file needs to be read to produce
/// them.
final class GeneratedFileTextUtil {

    private GeneratedFileTextUtil() {}

    /// The documentation of a lamp's `oillamp.toml`: every setting with its default value and its
    /// comment, in the order the file has them. [TomlConfigFileWriterUtil] lays out every lamp's file
    /// after it: a setting the lamp sets becomes an active line, and every other one is commented
    /// out with `# `, so that the file shows the default without setting it.
    ///
    /// Every value here must match [ConfigDefaultsUtil#lampConfig()]. A scenario in
    /// `Writing_The_Lamp_File_Spec` checks this, because many users read the file as the
    /// documentation of the settings. An example that is not a default is a comment indented
    /// further, `#   key = …`, so that it is never taken for a commented-out default.
    static String defaultConfig() {
        LampTomlConfig.HostAccess defaults = ConfigDefaultsUtil.lampConfig().hostAccess();
        return """
            # oillamp lamp configuration. Edited by you, never visible to the agent.
            # Changes take effect at the next `oillamp at`. A setting commented out with `# ` shows its
            # default: this lamp then takes it from ~/.config/oillamp/config.toml, or else the default.
            # Arrays, and web.ports, replace (not merge with) values from that file, except [[network.mcp]]
            # and [[skills]], which add to it.
            schema_version = 1

            [display]
            width  = 1920
            height = 1080
            scale  = 1.0              # 1.0, 1.25, 1.5, 2.0 …
            gpu    = "auto"           # "auto" | "on" | "off"
            windows = "floating"      # "floating": move by the title bar, resize by the edges
                                      # "tiling": windows share the screen and never overlap
            wallpaper = "waves-dark"  # "lamp": the lamp on a panel
                                      # "waves": inside the lamp, its name carved into the wall
                                      # above three rows of waves, in light and shadow only, so
                                      # it takes on the background colour
                                      # "waves-light", "waves-dark": the same on a light colour
                                      # and on a dark one
            background = ""           # the colour the wallpaper is drawn on, such as "#15121c";
                                      # "": the wallpaper's own

            # What `oillamp at` opens when the session starts. A flag decides otherwise for one session:
            # --spawn-shell or --no-shell, --spawn-viewer or --no-viewer, --spawn-opencode-web or
            # --no-opencode-web.
            [open_on_start]
            shell        = true       # a terminal window with a shell in the sandbox
            viewer       = true       # a window that shows the sandbox's desktop
            opencode_web = false      # opencode's web interface, in your browser; needs
                                      # `opencode` in web.ports

            [viewer]
            clipboard     = "to-agent" # "to-agent" | "both" | "none"
            view_only     = false
            max_fps       = 30

            [terminal]
            profile = "auto"          # "auto" | "ptyxis" | "gnome-terminal" | "kgx" | "konsole" | "kitty" | "foot" | "alacritty" | "wezterm" | "xterm"
            # A terminal of your own, which overrides profile:
            #   command = ["myterm", "--title", "{title}", "--", "{cmd}"]

            # Records the sandbox desktop to .oillamp/recordings/<session>.mkv, so you can watch
            # what an agent did. Off by default: it is a continuous recording of the screen, which
            # should be switched on deliberately. The recording runs at max_fps frames per second.
            # The agent can read the recording but cannot stop, change or delete it: it is written
            # by the sandbox's `lamp` user, outside the agent's home.
            # `oillamp recordings <lamp>` lists them.
            [recording]
            enabled        = false    # true to record the desktop for the whole session
            codec          = "libx264" # wf-recorder codec; "h264_vaapi" when a GPU is in use
            crf            = 30       # quality, lower is better and bigger (x264 CRF)
            max_fps        = 10       # frame cap; screen content rarely needs more
            max_age_days   = 14       # retention: delete recordings older than this
            max_total_gb   = 20       # retention: delete oldest until the total fits

            # The lamp's first snapshot is its baseline: what it held when it was first saved. The
            # history may grow this far beyond it, on all branches together; past that, each save
            # deletes the snapshots saved longest ago. Every branch's newest snapshot is kept.
            [history]
            max_growth_gb  = 2        # GB beyond the first snapshot; 0 = never delete snapshots

            [limits]
            memory = "16g"
            cpus   = 0                # 0 = host CPUs minus one
            pids   = 8192

            [network]
            default        = "allow"  # applies when no rule matches
            log_allowed    = true
            console_denied = true

            # Rules are evaluated top to bottom; the first match wins. Put allow-exceptions ABOVE the deny rules.
            #   [[network.rules]]
            #   label  = "internal maven mirror"
            #   action = "allow"
            #   hosts  = ["nexus.corp.example.com"]
            #   ports  = [443]

            # Eden AI is only used through its EU endpoint, api.eu.edenai.run. Remove this rule to allow the global one.
            [[network.rules]]
            label  = "Eden AI only through its EU endpoint"
            action = "deny"
            hosts  = ["api.edenai.run"]

            [[network.rules]]
            label  = "block private, internal and loopback ranges"
            action = "deny"
            cidrs  = ["10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10",
                      "127.0.0.0/8", "169.254.0.0/16", "0.0.0.0/8",
                      "::1/128", "::/128", "fc00::/7", "fe80::/10"]

            # Example: allow-list mode — set default = "deny" above and list what is allowed:
            #   [[network.rules]]
            #   label  = "package registries"
            #   action = "allow"
            #   hosts  = ["registry.npmjs.org", "repo1.maven.org", "*.pythonhosted.org", "pypi.org"]

            # Forwards expose one fixed target at 127.0.0.1:<port> inside the sandbox (not subject to rules).
            #   [[network.forwards]]
            #   name   = "llm"
            #   port   = 8000
            #   target = "llm.corp.example.com:8000"

            # MCP servers that pi and opencode in the sandbox get, with their tools, at every start
            # (not subject to rules). oillamp sends each request on to `url` from this machine,
            # and adds the token from `bearer_token_env` (a variable of the environment oillamp is
            # started from) when one is named; the token never enters the sandbox. Entries in
            # ~/.config/oillamp/config.toml are added to these; one here with the same name replaces it.
            #   [[network.mcp]]
            #   name             = "my-knowledge-mcp"
            #   url              = "https://mc.example.com/mcp"
            #   bearer_token_env = ""       # "" = the server needs no token
            #   description      = "My agent manuals"

            # Web servers inside the sandbox that you can open in your browser. Each listed port gets a
            # link such as http://<lamp id>.localhost:41237/ when the session starts; the port on
            # this machine is picked anew each time. A page you open there runs in your browser, so
            # it can send requests to your other local web servers and to other lamps' published
            # ports.
            [web]
            publish = "listed"            # "listed": the ports below; a link answers once a server
                                          # in the sandbox listens on its port
                                          # "ask": these, and each port the agent opens, once you
                                          # said yes to it
                                          # "any": these, and every port the agent opens, unasked
                                          # "off": nothing, whatever the ports say
            ports   = { opencode = 4096 } # name = port inside the sandbox; `opencode serve --port 4096`
                                          # in the sandbox's shell starts opencode's web interface

            # A server through which chat clients talk to the agent over AG-UI (https://docs.ag-ui.com),
            # such as a web page, an app on your phone or a script. It runs while the session runs.
            # Whoever can use it can do what the agent can do, host access included, so every request
            # must carry one of your tokens. oillamp keeps only each token's SHA-256, so sharing this
            # file shares no way in. Make a token, and its SHA-256 to list here, with:
            #   token=$(openssl rand -hex 32); echo "$token"; printf %%s "$token" | sha256sum
            # oillamp cannot see the token itself, so it cannot tell a guessable one: make it random.
            # A chat app can also make its token from a username and a password, which a person can
            # type on a phone; such a login goes in %2$s (docs/AGUI.md says how).
            [agui]
            serve = "off"                 # "off": no server
                                          # "local": only programs on this machine can reach it
                                          # "anywhere": also your own devices, from anywhere, at an
                                          # address made from a key in .oillamp/keys; the server still
                                          # listens on this machine only (docs/AGUI.md)
                                          # "open": other machines can reach it too, such as a reverse
                                          # proxy (Caddy, nginx, a tunnel) serving it over HTTPS under
                                          # your domain. oillamp speaks plain HTTP: without HTTPS in
                                          # front, the tokens cross the network readable
            port = 7700                   # the port on this machine; needed unless "off"
            tokens_as_sha256 = []         # the SHA-256 of each token, as 64 hex digits
            %2$s = {}         # username = the SHA-256 of the token made from it and a
                                          # password, such as { alice = "55187a7b…" }; Genies
                                          # writes these. At least one token or login
            allowed_web_origins = []      # web pages that may use the server, such as
                                          # "https://chat.example.com"; apps and scripts need no entry
            hosts = []                    # with "open": the names it answers to besides localhost,
                                          # such as "agent.example.com"

            # What a program that talks to the agent over ACP with `oillamp acp`, such as an editor, may
            # do. A change holds from its next request on. docs/ACP.md explains each setting.
            [acp]
            client_may_connect             = true   # false: `oillamp acp` refuses every program
            client_may_see_conversations   = "begun_over_acp"   # and open, rename and delete them; or
                                                    # "all": also those of the terminal and chat apps
            client_may_send_pictures       = true   # they go to the agent's model service
            client_may_send_file_contents  = true   # with a prompt, also of files outside the workspace
            client_may_approve_host_access = true   # false: you are asked elsewhere, as in the terminal
                                                    # of `oillamp at`, about the agent's requests to
                                                    # this machine
            client_may_provide_mcp_servers = []     # names of the program's own MCP servers the agent may
                                                    # use, such as "jetbrains_air_ide". Their tools run on
                                                    # this machine, outside the sandbox and the checks of
                                                    # [host_access]: list only what you trust the agent with

            [llm]
            forward       = ""        # e.g. "llm" — enables preconfiguration of the agent tools
            base_path     = "/v1"
            api_key_env   = "OILLAMP_LLM_API_KEY"
            api_key_file  = ""
            models        = []
            provider_name = "company"

            # The model service the agent's harnesses use. The key and the address stay here, on your
            # machine: inside the sandbox the harnesses only ever see http://127.0.0.1:3129 and a
            # placeholder key, and oillamp adds the real key to each request on its way out.
            [model]
            service = "https://api.eu.edenai.run"   # https://, or http:// only on this machine, such as
                                                    # "http://127.0.0.1:11434/v1" for Ollama
            key_env = "EDENAI_API_KEY"              # the variable holding the key, where oillamp starts

            # The name and email on the agent's commits. Without one, git in the sandbox refuses to
            # commit, and an agent then sets one itself inside your repository, where your own tools
            # pick it up too. The agent can still set its own in ~/.gitconfig or in a repository.
            # Commits you make on the host are not affected: they use your own git configuration.
            [git]
            identity = "genie"        # "genie": genie agent <genie@<lamp id>>
                                      # "host": your own user.name and user.email, read at each start
                                      # "custom": the name and email below
                                      # "none": no identity, so git in the sandbox cannot commit
            name     = ""
            email    = ""

            [agent_tools]
            install  = ["opencode", "pi"]
            # latest or an exact version; `oillamp update <dir>` refreshes the bundled tools.
            versions = { opencode = "latest", pi = "latest" }
            # How many subagents pi's spawn_agents tool runs at once; 0 leaves pi without the tool.
            # A model server on this computer, such as Ollama, answers them one by one unless it is
            # set to answer several at once (OLLAMA_NUM_PARALLEL).
            max_parallel_subagents = 4

            # Skills for pi and opencode, pulled from git repositories at every start. This machine's git
            # pulls them, with your own ssh key, which never enters the sandbox. A skill is any directory
            # with a SKILL.md; the agent can read the pulled ones, not change them. A repository that
            # cannot be reached is a warning, and what was pulled last is used. Whoever can push there
            # instructs your agent. Entries in ~/.config/oillamp/config.toml are added to these; one here
            # with the same pull_from replaces it. pull_from can also be a folder on this machine, such as
            # "~/lampskills", which you keep up to date: its skills are copied as they are, without a ref.
            #   [[skills]]
            #   pull_from = "git@gitlab.example.com:tools/lampskills.git"
            #   ref       = "main"               # a branch, a tag or a full commit id; "": the default branch
            #   include   = ["java-*", "review"] # which skills, by name; left out: every skill

            # What the sandbox image is built from. Any change here builds a new image at the next start.
            [image]
            base               = "docker.io/library/debian:trixie"
            node_version       = "24"          # major LTS line; exact version resolved at build
            jdk_package        = "temurin-25-jdk"
            extra_apt_packages = []            # Debian packages, such as "golang-go" or "rustc"
            # A bash script, run as root while the image is built, for tools Debian does not package
            # or has only in older versions. Install outside /home/agent, which is hidden when the
            # sandbox runs; run `apt-get update` before `apt-get install`. A failing script fails the build.
            # The script is kept in the image's history and printed in the build's output: no secrets.
            extra_setup_script = ""
            #   extra_setup_script = '''
            #   curl -fsSL https://go.dev/dl/go1.25.5.linux-amd64.tar.gz | tar -C /usr/local -xz
            #   '''

            # What the agent's shells find set. Applied at each start, without building a new image.
            [environment]
            # Directories put in front of PATH, the first one first, so that the agent finds the tools
            # the setup script installed there.
            prepend_to_path = []
            #   prepend_to_path = ["/usr/local/go/bin"]
            # Environment variables. Those the sandbox sets itself, such as PATH and the proxy, are refused.
            # Values are taken as they are: "$HOME/go" stays that text, so write /home/agent/go.
            # Yours add to the default one, which hides opencode's own free models: they send what the agent
            # reads to opencode.ai, not to the service under [model]. "0" offers them again.
            variables = { OPENCODE_DISABLE_FREE_MODELS = "1" }
            #   variables = { GOTOOLCHAIN = "local" }

            [host]
            auto_install = true       # install missing host packages as root, through sudo, or through
                                      # pkexec where there is no terminal (logged)

            [timeouts]
            container_ready_seconds  = 60
            terminal_connect_seconds = 60
            stop_seconds             = 15

            # Jobs that wake the agent at set times, while a session runs: `oillamp agent <dir> schedule`
            # adds and lists them, and the agent can add its own. Off unless you turn it on, because
            # every run costs model tokens. The limits apply only to the jobs the agent adds for itself.
            [schedule]
            enabled                    = false
            max_agent_jobs             = 10   # how many jobs the agent may have at once
            min_agent_interval_minutes = 15   # the shortest time between two runs of one agent job
            max_agent_days             = 14   # an agent job is removed this many days after it was added
            max_agent_runs_per_day     = 48   # agent jobs due beyond this, in any 24 hours, are skipped
            max_run_minutes            = 30   # any run that takes longer is stopped, yours included
            notes_max_kb               = 8    # how large the agent's ~/.genie/HANDOVER.md may grow
            max_delay_minutes          = 30   # a run found later than this is missed, not made; 0 = no limit

            # When oillamp saves the lamp by itself, so that `oillamp history <dir> restore` can go
            # back there. `oillamp history <dir> save` works whatever these say. The next job's
            # prompt tells the agent what its last runs said and changed, from the saves after them.
            [autosave]
            startup    = false   # as a session starts, before the sandbox runs
            shutdown   = false   # as a session ends, after the sandbox has stopped
            before_run = true    # just before a run wakes the agent
            after_run  = true    # as a run ends, with the agent's last message
            # Your questions are saved together instead, once the chat has been quiet this long,
            # and as the session ends; before_run and after_run then apply to jobs. 0 saves around
            # each question too.
            chat_quiet_minutes = 10

            # Let the agent reach this machine - read a document, edit a file, open a page, run a
            # command if you let it - always through oillamp. Every request passes the guards first:
            # the allowlists below, which oillamp checks itself, then a checker model, then you if
            # you want. The checker sees your checker_instructions, the request, and what the agent
            # was asked to do and did just before; it does not see the agent's own conversation.
            # A checker means your model service sees your instructions, the agent's instruction,
            # and the names and contents of the files it touches. Off unless you set may.
            [host_access]
            %s
            # Your own words. This is the only thing the checker judges by, and the agent never
            # sees it. Say what must not happen. Use triple single quotes for paths and regular
            # expressions, so that a backslash is a backslash.
            checker_instructions = '''
            '''
            checker_model        = ""                          # the model that judges; empty: the one
                                                               # the agent answers with
            max_read_bytes       = 65536                       # how much of one file the agent may be
                                                               # handed
            """.formatted(hostAccessSwitches(defaults.may(), defaults.guards(),
                                             defaults.readAllowlist(), defaults.changeAllowlist()),
                          LampConfig.Agui.LOGINS_KEY);
    }

    /// The column the comments of `[host_access]` start in, in the lamp template: the longest
    /// value, `"allowlists_checker_user"`, still leaves three spaces before its comment.
    private static final int HOST_ACCESS_COMMENT_COLUMN = 51;

    /// What the template says next to each of the keys that decide what the agent may do on the
    /// host. The converter of old lamp files writes the same, so a converted file reads like a
    /// new one.
    private static final Association<String, String> HOST_ACCESS_COMMENTS =
            Association.between(String.class, String.class)
                .put("may", """
                    what the agent may do here: "nothing",
                    "read", "read_change" (also write files,
                    copy them out, open pages, notify) or
                    "read_change_run" (also run commands)""")
                .put("guards", """
                    what each request passes first:
                    "allowlists", "allowlists_checker" (then
                    the checker model) or
                    "allowlists_checker_user" (then you too,
                    for every command, and for a folder
                    outside the allowlists, else refused)""")
                .put("read_allowlist", """
                    folders it may read: "~", "~/…" or
                    absolute paths. Each includes everything
                    below it, and links are followed, so a
                    link cannot lead out""")
                .put("change_allowlist", """
                    folders it may read and change, and run
                    commands in. Each includes everything
                    below it, and links are followed, so a
                    link cannot lead out""");

    /// The lines that set `may`, `guards`, `read_allowlist` and `change_allowlist` under
    /// `[host_access]`, each with the comment that explains it, as the lamp template has them.
    static String hostAccessSwitches(LampHostAccess may, LampHostAccessGuards guards,
                                     Tuple<String> readAllowlist, Tuple<String> changeAllowlist) {
        return String.join("\n",
                hostAccessLine("may", "\"" + may.configName() + "\""),
                hostAccessLine("guards", "\"" + guards.configName() + "\""),
                hostAccessLine("read_allowlist", TomlConfigFileTextUtil.list(readAllowlist)),
                hostAccessLine("change_allowlist", TomlConfigFileTextUtil.list(changeAllowlist)));
    }

    /// One of the keys of [#hostAccessSwitches] set to `value`, already written as TOML, with its
    /// comment in the template's column. A value too long for the column pushes the first line of
    /// the comment along.
    static String hostAccessLine(String key, String value) {
        String set = String.format("%-20s = %s", key, value);
        String padding = " ".repeat(HOST_ACCESS_COMMENT_COLUMN);
        StringBuilder out = new StringBuilder(set);
        boolean first = true;
        for (String line : HOST_ACCESS_COMMENTS.get(key).orElse("").lines().toList()) {
            out.append(first ? " ".repeat(Math.max(1, HOST_ACCESS_COMMENT_COLUMN - set.length())) : "\n" + padding)
               .append("# ").append(line);
            first = false;
        }
        return out.toString();
    }

    /// The bash completion script, printed by `oillamp completion bash`.
    ///
    /// Printed rather than installed, because oillamp itself is never installed anywhere. The user
    /// decides whether to evaluate it in one shell or add it to their startup file.
    ///
    /// After the command name it completes directories, because every command that takes a
    /// directory argument takes a lamp directory. Options are offered only to the commands that
    /// take them, the same ones [CliCommandParserUtil#parse] accepts.
    static String bashCompletion() {
        return """
            # oillamp bash completion.
            #
            # For this shell only:      eval "$(oillamp completion bash)"
            # For every future shell:   echo 'eval "$(oillamp completion bash)"' >> ~/.bashrc
            _oillamp() {
                local commands='at update view shell stop status follow acp list gui remove history agent recordings doctor config completion guide about version help'
                local current="${COMP_WORDS[COMP_CWORD]}"
                local before=""
                [ "$COMP_CWORD" -ge 2 ] && before="${COMP_WORDS[COMP_CWORD-2]}"

                if [ "${COMP_WORDS[COMP_CWORD-1]}" = --apply-config ]; then
                    COMPREPLY=($(compgen -f -- "$current"))
                    return
                fi
                if [ "${COMP_WORDS[COMP_CWORD-1]}" = --mount-workspace-to ]; then
                    COMPREPLY=($(compgen -d -- "$current"))
                    return
                fi
                if [ "${COMP_WORDS[COMP_CWORD-1]}" = --apply-config-toml ]; then
                    COMPREPLY=()
                    return
                fi
                # `oillamp config <dir> check`: the lamp comes first, then what to do with it.
                if [ "$before" = config ]; then
                    COMPREPLY=($(compgen -W 'check show-effective path apply apply-toml' -- "$current"))
                    return
                fi
                # `oillamp history <dir> save`: the same.
                if [ "$before" = history ]; then
                    COMPREPLY=($(compgen -W 'list save restore branches branch switch reset prune' -- "$current"))
                    return
                fi

                # The first word that is a command is the command; the words after it are lamps.
                local command="" word at=0 i
                for ((i = 1; i < COMP_CWORD; i++)); do
                    word="${COMP_WORDS[i]}"
                    case " $commands " in *" $word "*) command=$word; at=$i; break ;; esac
                done

                # Only the options this command takes, as `oillamp help` lists them.
                case "$current" in
                    -*)
                        local options='--verbose --debug --no-color'
                        case "$command" in
                            at)            options="$options --init --dry-run --no-install --spawn-shell --no-shell --spawn-viewer --no-viewer --no-windows --model-service --model-key-env --model --instructions-env --enable-scheduling --apply-config --apply-config-toml --mount-workspace-to --spawn-opencode-web --no-opencode-web" ;;
                            view)          options="$options --view-only" ;;
                            acp)           options="$options --model" ;;
                            shell|follow)  options="$options --window" ;;
                            remove)        options="$options --yes --dry-run" ;;
                            history)       options="$options --message --all --delete --yes" ;;
                            # `oillamp agent <dir> prompt --in`: the options of the action after the lamp.
                            agent)
                                case "${COMP_WORDS[at+2]}" in
                                    prompt)       options="$options --in --after --instead-of --no-wait --prompt-stdin" ;;
                                    schedule)     options="$options --cron --at --expires" ;;
                                    instructions) options="$options --instructions-env" ;;
                                    model)        options="$options --model-key-env" ;;
                                    tool-result)  options="$options --failed --run" ;;
                                esac ;;
                            recordings)    options="$options --open --prune --dry-run" ;;
                            gui)           options="$options --personal --technical" ;;
                            doctor|config) options="$options --dry-run --no-install" ;;
                            update)        options="$options --system --dry-run --no-install" ;;
                        esac
                        COMPREPLY=($(compgen -W "$options" -- "$current"))
                        return ;;
                esac

                # `oillamp history <dir> switch main`: the branches the lamp's history has, each a
                # file in it. A branch git packed into one file is not offered, but can be typed.
                if [ "$command" = history ] && [ "$COMP_CWORD" -eq $((at + 3)) ] && [ "${COMP_WORDS[at+2]}" = switch ]; then
                    local heads="${COMP_WORDS[at+1]}/.oillamp/history/refs/heads"
                    COMPREPLY=($(compgen -W "$(ls "$heads" 2>/dev/null)" -- "$current"))
                    return
                fi

                # `oillamp agent <dir> prompt`: the lamp comes first, then what the agent is to do;
                # `oillamp agent <dir> schedule add`: then what to do with the schedule.
                if [ "$command" = agent ] && [ "$COMP_CWORD" -eq $((at + 2)) ]; then
                    COMPREPLY=($(compgen -W 'prompt cancel conversations model instructions allow deny tool-result schedule' -- "$current"))
                    return
                fi
                if [ "$command" = agent ] && [ "$COMP_CWORD" -eq $((at + 3)) ] && [ "${COMP_WORDS[at+2]}" = schedule ]; then
                    COMPREPLY=($(compgen -W 'add remove enable disable pause resume' -- "$current"))
                    return
                fi

                case "$command" in
                    "")                                   COMPREPLY=($(compgen -W "$commands" -- "$current")) ;;
                    completion)                           COMPREPLY=($(compgen -W bash -- "$current")) ;;
                    list|gui|version|help|about|guide) COMPREPLY=() ;;
                    *)                                    COMPREPLY=($(compgen -d -- "$current")) ;;
                esac
            }
            complete -F _oillamp oillamp
            """;
    }

    /// The agent's `~/.bashrc`.
    ///
    /// `/etc/profile` is read only by login shells. The terminal oillamp opens gets one;
    /// `ssh <lamp> 'some command'` does not, so without this file a scripted command would run
    /// with no proxy settings, no display and no `sdk`. Written only if absent, because after
    /// that it belongs to the agent.
    static String agentBashrc() {
        return """
            # Written by oillamp when this lamp was created, and never again: from here on it is
            # yours. Add what you like.
            #
            # /etc/profile — where the proxy variables, the desktop and `sdk` come from — is read
            # by *login* shells only. `ssh <lamp> 'some command'` does not get one. Bash does read
            # this file in that case, which is what makes a scripted command see the same
            # environment as the terminal oillamp opens for you. Sourcing it twice is harmless.
            [ -r /etc/profile.d/oillamp.sh ] && . /etc/profile.d/oillamp.sh
            """;
    }

    /// The lamp's `README.txt`, so that someone who finds the directory later knows what it is.
    static String readme(LampLayout layout) {
        return """
            This directory is an oillamp lamp: one sandboxed Linux machine with its own desktop,
            for an AI coding agent to work in.

              oillamp at %s

            starts it, opens a terminal already logged into the sandbox, and opens a window showing
            the agent's desktop. Ctrl-C in the terminal you ran it from shuts the sandbox down
            again. Closing the shell or desktop window does not; `oillamp shell` and `oillamp view`
            open new ones.

            What is here
              oillamp.toml            Your settings: display size, recording, and the network policy.
                                      The agent cannot see or change this file — that is the point.
              agent-lamp-%s/   The agent's whole world. It is mounted as /home/agent inside
                                      the sandbox and persists between sessions. Put repositories in
                                      its workspace/ and native libraries in its libs/.
              .oillamp/               oillamp's own state: identity, SSH keys, logs, screen
                                      recordings and sockets. Not visible to the agent.

            Everything outside agent-lamp-%s/ is invisible to the agent, including this file.

            Deleting this lamp
              Use `oillamp remove %s`, not `rm -rf`.

              Some of .oillamp/ is deliberately not yours. The sandbox runs a second user that
              owns the compositor, the screen recorder and their sockets, and that user is what
              stops the agent tampering with the recording of its own screen. Inside the container
              it is uid 1001; out here it is a subordinate id you have no permission over, so
              `rm -rf` deletes most of the lamp and then stops with "Permission denied" on a
              socket you have never heard of.

              `oillamp remove` deletes it from inside podman's user namespace, where those files
              can be reached. It takes the agent's home with it, so it asks first: without --yes
              it only prints what would go. It works on a lamp you already tried to delete by
              hand, and it refuses while a sandbox is still running.
            """.formatted(layout.root(), layout.agentId().value(), layout.agentId().value(),
                          layout.root());
    }
}
