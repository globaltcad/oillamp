package dev.oillamp;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import dev.cli.LampWebPublishing;

import com.fasterxml.jackson.databind.node.ArrayNode;

import sprouts.Tuple;

/// Writes `~/AGENTS.md`, the guide that tells the agent what kind of machine it is on.
///
/// An agent that does not know it is in a sandbox wastes time: it tries `sudo apt install`,
/// wonders why DNS does not work, and reports "the network is broken" when a policy rule refused one
/// host. The guide is rewritten every session from the current configuration and says what
/// persists, how to use the desktop, how the network works and why a request may be refused.
///
/// It is open about the sandbox's limits, so the agent can work within them and report
/// accurately when it hits one.
final class AgentGuideUtil {

    private AgentGuideUtil() {}

    static String render(LampTomlConfig config, boolean mountedWorkspace) {
        StringBuilder out = new StringBuilder();
        out.append("""
            # This machine

            You are working inside a sandbox created by oillamp. It is a container with its own
            Linux user, its own graphical desktop, and no direct network access.

            """);
        // Recording is off unless the user turned it on, so the guide says which is the case.
        out.append(config.recording().enabled()
                ? "A human can watch this desktop live, and everything on screen is being "
                + "recorded\nto a file they keep. You cannot stop, read or alter that recording.\n"
                : "A human can watch this desktop live. Nothing is being recorded — this lamp "
                + "has\nrecording switched off.\n");
        out.append("""

            ## What persists

            Only your home directory, `/home/agent`, survives between sessions. Everything else —
            installed system packages, files in `/tmp`, anything under `/usr` — is discarded when
            the session ends, because the root filesystem comes from a read-only image.

            """);
        out.append(mountedWorkspace
                ? "- `~/workspace` — a directory shared from the host. Your shell starts here. Changes are\n"
                + "  made directly in the host directory, outside lamp history.\n"
                : "- `~/workspace` — put repositories here. Your shell starts in it.\n");
        out.append("""
            - `~/libs` — native libraries. Already on `LD_LIBRARY_PATH` and `java.library.path`,
              so `System.loadLibrary` finds them with no extra flags.
            - `~/screenshots` — where `lamp screenshot` writes by default.
            - `~/.genie` — your own place, for what you keep for yourself — see below.

            Language-level dependencies (Maven, npm, pip, venvs) install into your home and so
            persist, as does anything you install with SDKMAN — see below. System packages do
            not: there is no `sudo` and no `apt` here. If you need one, say so — the human adds
            it to `image.extra_apt_packages`, or a setup script to `image.extra_setup_script`
            for what Debian does not package, and the next session builds a new image.

            ## Your own place: `~/.genie`

            `~/workspace` is shared with the human: keep it to repositories and finished work
            they should see. Everything you keep for yourself goes in `~/.genie` instead:

            - `~/.genie/HANDOVER.md` — quick notes for whoever works here next, which will be
              you without your memory: what you are doing, what you found out, what is left.
              It is also the root index of your knowledge base: link the files there that are
              worth reading. Read it when you start; keep it short and current, rewriting what
              is out of date rather than adding to it.
            - `~/.genie/knowledge/` — your knowledge base: Markdown files in directories by
              topic, such as how a project builds, what a tool expects, what went wrong before
              and why. Build it up and keep it true; delete what turns out to be wrong.
            - `~/.genie/skills/` — skills you write for yourself, one directory each with a
              `SKILL.md`, for work you do again and again. pi and opencode load them.
            - `~/.genie/worktrees/` — git worktrees of the repositories in `~/workspace`, for
              work in progress: `git worktree add ~/.genie/worktrees/<name> -b <branch>`.

            Scratch files, logs and caches go in `~/.genie` too, or in `/tmp`, never in
            `~/workspace`.

            ## The desktop

            """);
        out.append("You have a real graphical desktop at ")
           .append(config.display().size())
           .append(", running a Wayland compositor with Xwayland available, so Swing and other\n")
           .append("X11 applications work. Launch GUI applications from your shell as you would\n")
           .append("anywhere else; they appear on that desktop and the human sees them.\n\n");
        // How windows behave decides how the agent gets at a window that is covered or too small.
        out.append(config.display().windows() == WindowLayout.FLOATING
                ? "Windows float, as on most desktops: each opens at the size its application asks\n"
                + "for and may cover others. Move one by dragging its title bar, and resize it by\n"
                + "dragging its edge, with `lamp drag` (below). Take a screenshot first to find them.\n\n"
                : "Windows are tiled: they share the screen side by side and never cover each\n"
                + "other, and a single window fills the whole screen. They cannot be moved or\n"
                + "resized by dragging.\n\n");
        out.append("""
            Both kinds of application are already set up, with nothing to configure:

            - Wayland applications use `WAYLAND_DISPLAY=/run/lamp/wayland-1`.
            - X11 applications, including Java Swing and AWT, use `DISPLAY=:0`, served by
              Xwayland. Run them normally, without `-Djava.awt.headless=true`.

            `xdpyinfo | head -2` checks the X11 display. If it fails, or an application reports
            "Can't connect to X11 window server" or "Authorization required", the sandbox is at
            fault, not your program. Do not start your own X server (`Xwayland`, `Xvfb`): it
            would not appear on the human's desktop in a usable way. Report the exact error to
            the human instead; restarting the session with `oillamp at` usually fixes it.

            """);
        out.append("""
            The `lamp` command drives it:

            ```
            lamp screenshot                 # PNG of the whole screen; prints the path
            lamp screenshot --region X,Y,W,H
            lamp click X Y                  # click at screen pixels X,Y (as in a screenshot)
            lamp click X Y double           # double click
            lamp click X Y right            # right (or middle) button
            lamp move X Y                   # move the pointer to X,Y
            lamp drag X1 Y1 X2 Y2
            lamp scroll X Y 3               # scroll down 3 steps at X,Y; negative scrolls up
            lamp type "some text"
            lamp key ctrl+shift+t
            lamp wait-stable                # block until the screen stops changing
            lamp info                       # size now, renderer, output name
            lamp show "the chart"           # ask the human to look at your desktop
            ```

            This works the same for Wayland and X11 applications, including Java Swing. Click a
            text field before typing into it, so it has the keyboard focus.

            `lamp click` and `lamp type` report no result. After any action, `lamp wait-stable`
            then `lamp screenshot` is the reliable way to see what actually happened. After
            launching an application, the same shows whether it appeared.

            `lamp` is a shell script and a convenience, not a gate. It is a thin wrapper over
            tools that are installed here and that you may call directly whenever it does not
            do what you need:

            | Tool | For |
            |---|---|
            | `grim` | capture the screen or a region to PNG |
            | `slurp` | pick a region interactively |
            | `wtype -s 150` | type text, press key combinations (keep the `-s 150` pause: without it X11 applications lose the first key) |
            | `/usr/local/lib/oillamp/lamp-pointer` | move, click, drag and scroll at screen positions |
            | `wlrctl toplevel` | list windows, wait for one, focus, maximize, fullscreen, minimize or close it, by `app_id:` or `title:` |

            `wlrctl toplevel waitfor title:Calculator` blocks until such a window exists, so after
            launching an application you can wait for its window instead of taking screenshots.
            Put a timeout around it: it waits forever. `wlrctl toplevel list` shows only windows
            that have an `app_id`; an X11 window without a `WM_CLASS` has none, but `title:`
            still finds it.

            Do not use `wlrctl pointer` to click: it moves the pointer by an offset, not to a
            position, and its clicks do not reach any window.

            Read the script with `cat $(command -v lamp)` if you want to see exactly what it
            runs. If you find something it should do and does not, say so; it is one file.

            ### Showing the human something

            To show the human a page, a chart or a program you made, open it on your desktop and
            run `lamp show "what it is"`. The human's app is asked to show them your desktop;
            whether they look is up to them. Fullscreen shows it best: `firefox --kiosk <url>`,
            or the application's own fullscreen.

            `lamp show` is about your desktop only: it puts nothing into the conversation. To
            give the human a file, use the tool `send_file`, if you have it: it puts a copy into
            the conversation, and opens nothing on your desktop. You have it when the human's
            app can receive files.

            ### Buttons on the dock

            The bar at the bottom of the desktop is the dock. Its own buttons open a terminal
            and Firefox. You can add buttons the human clicks to start something you made:

            ```
            lamp dock add "Report" "firefox ~/report.html" --icon firefox-esr
            lamp dock add "firefox ~/report.html" --icon firefox-esr  # icon only
            lamp dock remove "Report"
            lamp dock                       # list your buttons
            ```

            A click runs the command as you, in a login shell, from your home directory.
            Hovering over a button shows its command, and a command that ends with an error
            marks its button. Leave out the label and supply `--icon` for an icon-only button,
            like the dock's own buttons. Remove it by its command. Adding a label (or an icon-only
            command) that is already there replaces that button. If a label and an icon-only command
            have the same text, removal takes the labelled button first. Your
            buttons are kept in `~/.config/lamp/dock.json` and stay there across sessions until
            you remove them. Windows cover the dock; it never covers them.

            The human can press Ctrl+Super+F to make the window with the keyboard fullscreen
            and back, Ctrl+Super+Q to close it and Ctrl+Super+M to minimize it. Ctrl+Super+N
            brings every minimized window back. Tell them so when you show them something
            fullscreen.

            """);
        // A recorded desktop keeps its size: the recorder does not survive a change of size.
        out.append(config.recording().enabled()
                ? "Your desktop is recorded, so it keeps its size.\n\n"
                : "The human's app may give your desktop the size of the panel they watch it in, and\n"
                + "its own size back afterwards. "
                + (config.display().windows() == WindowLayout.FLOATING
                        ? "A fullscreen window follows by itself; a window that\n"
                        + "would leave the screen is moved, and made smaller if it must, and goes back when\n"
                        + "it can. "
                        : "Tiled and fullscreen windows follow by themselves.\n")
                + "After the size changed, positions from an older screenshot are wrong:\n"
                + "`lamp info` says the size now, and a new screenshot shows where things are.\n\n");
        out.append("""
            ## Network

            """);
        boolean denyByDefault = config.network().defaultDecision() == Decision.DENY;
        boolean webBlocked = denyByDefault && config.network().rules().none(rule -> rule.action() == Decision.ALLOW);
        if (webBlocked) {
            out.append("**Outbound web access is blocked for this session.** `lamp search`, `lamp fetch`,\n")
               .append("and any other search or fetch tool that needs outbound web access from this\n")
               .append("sandbox will not work. Package downloads through the proxy are also blocked.\n\n");
        } else if (denyByDefault) {
            out.append("**Outbound web access is denied by default.** Only destinations permitted by\n")
               .append("explicit allow rules are reachable. Assume `lamp search` is unavailable unless\n")
               .append("the policy explicitly permits the search engines it uses. Use `lamp fetch` and\n")
               .append("download packages only from permitted destinations.\n\n");
        } else {
            out.append("**Outbound web access is allowed by default.** Use `lamp search` for web\n")
               .append("searches. It normally works with this policy when SearXNG is installed in the\n")
               .append("image and the network rules allow its search engines.\n\n");
        }
        if (denyByDefault && !config.mcpServers().isEmpty())
            out.append("Use the configured MCP servers listed below for the resources they provide.\n")
               .append("Their host-side relay is separate from ordinary web access.\n\n");

        if (!config.network().rules().isEmpty()) {
            out.append("Configured network rules, in order (first match wins for each resolved address):\n\n");
            for (Rule rule : config.network().rules()) {
                out.append("- ").append(rule.action() == Decision.ALLOW ? "Allow: " : "Deny: ")
                   .append(rule.label());
                if (!rule.hosts().isEmpty())
                    out.append("; hosts: ").append(rule.hosts().mapTo(String.class, HostPattern::text).join(", "));
                if (!rule.ports().isEmpty())
                    out.append("; ports: ").append(rule.ports().join(", "));
                if (!rule.cidrs().isEmpty())
                    out.append("; address ranges: ").append(rule.cidrs().join(", "));
                if (rule.hosts().isEmpty() && rule.ports().isEmpty() && rule.cidrs().isEmpty())
                    out.append("; all destinations");
                out.append('\n');
            }
            out.append('\n');
        }
        out.append("""
            There is no direct network and **no DNS**. Outbound HTTP and HTTPS go through
            Oillamp's policy proxy. The proxy variables are already set for `npm`, `pip`,
            `curl`, Git over HTTPS, and the JVM.

            This policy also applies to outbound connections made from the sandbox by built-in
            web tools in your agent harness and by any other installed search or fetch tools.

            If Oillamp's proxy returns `403`, report its denial message rather than retrying.
            A message naming `(default)` means no rule matched and the default policy denied
            the request.

            `pip` installs into `~/.local` (`PIP_USER` is set), which survives the session.
            If you make a virtualenv, `unset PIP_USER` first: pip refuses a `--user` install
            inside one. The root filesystem is read-only, so `apt` cannot install system packages.

            """);
        if (!webBlocked) out.append("""
            ### Searching and reading the web

            These tools use the same proxy and cannot open destinations the policy blocks.

            `lamp search "what to search for"` searches the web and prints the top five results,
            each with its title, its link and a line or two from the page; `-n 10` prints ten.
            When available, use it rather than visiting a search engine's page with `curl` or
            Firefox, which can trigger captchas. It asks a few search engines through SearXNG,
            which your first search starts, and its requests go through the proxy like any other.

            Search in bursts, dozens of times a minute, and the engines refuse to answer for a
            while. When that leaves no results, `lamp search` fails and names the engines that
            failed, rather than reporting that nothing was found. If it reports rate limiting, wait
            a few minutes before retrying. A connection error can mean the proxy denied access;
            ask the human to check the lamp's network log if a rule may be blocking search.

            `lamp fetch <url>` prints what a page says, as Markdown under its title and URL: its
            article, or all its visible text when it has none. A PDF prints as its text, and plain
            text, JSON and XML as they are. It loads the page in a Firefox of its own, without a
            window, so pages that need JavaScript work too. It prints at most 20000 characters;
            when it cuts a page, it says how to print the next part. Read pages with it rather
            than with `curl`, which gives you raw HTML.

            """);

        appendLampsOwnTools(out, config);

        out.append("## JVM toolchains\n\n")
           .append("One JDK is installed system-wide (`")
           .append(config.image().jdkPackage())
           .append("`). For any other version, or for\n")
           .append("Groovy, Gradle, Maven, Kotlin, Scala or sbt, use SDKMAN. It is already here and\n")
           .append("`sdk` is defined in your shell:\n\n")
           .append("""
            ```
            sdk list java                  # the identifiers, e.g. 21.0.8-tem
            sdk install java <identifier>  # into ~/.sdkman, so it outlasts this session
            sdk use java <identifier>      # this shell only
            sdk default java <identifier>  # every shell from now on
            sdk install groovy             # latest of any candidate; same for gradle, maven, sbt
            ```

            `sdk use` and `sdk default` set `JAVA_HOME` and `PATH` for you. For a project that
            pins its own, `sdk env init` writes a `.sdkmanrc` and `sdk env install` installs what
            it names. New downloads require the proxy policy to allow the download servers.
            SDKMAN is configured not to prompt.

            """);

        if (!config.agentTools().install().isEmpty()) {
            out.append("## Harnesses already installed\n\n")
               .append("These were installed when the image was built, so they are here the moment\n")
               .append("you log in:\n\n");
            for (String tool : config.agentTools().install())
                out.append("- `").append(tool).append("`\n");
            out.append("\n`pi` and `opencode` use Eden AI as their model provider, through oillamp:\n")
               .append("they send their requests to `http://127.0.0.1:3129/v3`, and oillamp, outside\n")
               .append("this sandbox, adds the key and sends them on. You do not have the key, and you\n")
               .append("do not need it: `EDENAI_API_KEY` here is a placeholder. If a request is\n")
               .append("answered with 401, the human has not given oillamp a key; tell them.\n\n");
            if (config.model().euOnly())
                out.append("Only models served in the EU are offered. `EDENAI_BASE_URL` and\n")
                   .append("`EDENAI_EU_ONLY` are set for that; do not change them.")
                   .append(refusesEdenAiOutsideTheEu(config)
                           ? " The global endpoint,\n`api.edenai.run`, is refused by the network policy."
                           : "")
                   .append(" If a model you were asked\nto use is not offered, say so rather than looking ")
                   .append("for a way around this.\n\n");
            else
                out.append("The human chose the model service for this sandbox, and it is not Eden AI:\n")
                   .append("`pi --provider edenai` offers the models that service lists. `opencode`'s list\n")
                   .append("of models is Eden AI's, from when the image was built, so use `pi`.\n")
                   .append("`EDENAI_BASE_URL` is set for this; do not change it.\n\n");
            if (config.agentTools().install().contains("pi"))
                out.append("- `pi` has the Eden AI provider extension already installed — it is listed in\n")
               .append("  `~/.pi/agent/settings.json` with its clone under `~/.pi/agent/git/`.\n")
                .append("  `pi install` needs the proxy to allow the package source. It writes to your home,\n")
               .append("  so it lasts beyond this session.\n");
            if (config.agentTools().install().contains("opencode"))
                out.append("- `opencode` reads its Eden AI settings from the file `OPENCODE_CONFIG` names.\n")
               .append("  Its list of Eden AI models is the one the EU endpoint offered when this\n")
               .append("  sandbox's image was built, under the provider `")
               .append(opencodeOne(config) ? "edenai" : "edenai-eu")
               .append("`, such as\n  `opencode run -m ")
               .append(opencodeOne(config) ? "edenai" : "edenai-eu")
               .append("/<model> ...`.\n");
            out.append('\n')
               .append("Each answer of the model is limited in length, thinking included. `pi` asks\n")
               .append("each model for the limit the model service's catalog gives it, read when the\n")
               .append("session starts; where the catalog gives none, 32768 for a reasoning model and\n")
               .append("8192 otherwise. If the human set `EDENAI_MAX_TOKENS` on their machine before\n")
               .append("starting the session (`echo $EDENAI_MAX_TOKENS` here says), it overrides every\n")
               .append("model, and `models.json` can override one. `opencode` asks each model for the\n")
               .append("limit Eden AI's catalog gave it when this sandbox's image was built, and 8192\n")
               .append("where the catalog gave none")
               .append(opencodeOne(config) ? ", and never more than\nits own cap of 32000" : "")
               .append(". A longer answer, such as a large file written in one go,\n")
               .append("is cut off: write large files in parts. If answers in `pi` keep being cut off,\n")
               .append("tell the human about `EDENAI_MAX_TOKENS`. Some models refuse a value above their\n")
               .append("own limit, then every request fails with 400, and the error names that limit;\n")
               .append("tell them that too.\n\n");
        }

        config.llmForward().ifPresent(forward -> out
                .append("## Language model\n\n")
                .append("An OpenAI-compatible endpoint is reachable at `")
                .append(forward.inContainerUrl(config.llm().map(LampTomlConfig.Llm::basePath).orElse("/v1")))
                .append("`.\n")
                .append("`OILLAMP_LLM_BASE_URL` already points at it, and `OILLAMP_LLM_MODELS` lists\n")
                .append("the model names to use. No API key is configured for you.\n\n"));

        if (!config.skills().isEmpty())
            out.append("## Skills from the human\n\n")
               .append("The human has skills pulled for you from their repositories at every start. They are\n")
               .append("in `").append(SkillPullUtil.IN_SANDBOX).append("`, and `pi` and `opencode` load them. You cannot change\n")
               .append("them there: if one is wrong or out of date, tell the human. Your own go in\n")
               .append("`~/.genie/skills`.\n\n");

        if (!config.mcpServers().isEmpty()) {
            out.append("## MCP servers\n\n")
               .append("The human set up these MCP servers for this lamp, and `pi` and `opencode` already\n")
               .append("have them: their tools are there without any setup. oillamp sends each request on\n")
               .append("to the server from outside the sandbox, with its credentials where it needs any;\n")
               .append("you do not have them, and do not need them. Other programs reach a server at\n")
               .append("its address here, which speaks MCP over HTTP:\n\n");
            for (McpServer server : config.mcpServers()) {
                out.append("- `").append(server.name()).append("` at `").append(server.inSandboxUrl()).append('`');
                if (!server.description().isEmpty()) out.append(": ").append(server.description());
                out.append('\n');
            }
            out.append("""

                In `pi` their tools are named `mcp__<server>__<tool>`, with each dash in the server's
                name written as an underscore; in `opencode`, `<server>_<tool>`. A server you set up
                yourself under the same name, in `~/.pi/agent/mcp.json` or an `opencode.json`, is
                used instead of the human's. Only the human changes this list; if a server you need
                is missing or does not answer, tell them.

                """);
        }

        if (!config.forwards().isEmpty()) {
            out.append("## Direct forwards\n\nThese endpoints bypass the proxy policy entirely:\n\n");
            for (Forward forward : config.forwards())
                out.append("- `http://127.0.0.1:").append(forward.port()).append("` → ")
                   .append(forward.name()).append('\n');
            out.append('\n');
        }

        out.append(webSection(config.web()));

        out.append(backgroundSection());
        if (config.agentTools().subagents()) out.append(subagentSection(config.agentTools().maxParallelSubagents()));
        if (config.schedule().enabled()) out.append(scheduleSection(config.schedule()));
        if (config.hostAccess().enabled()) out.append(hostAccessSection(config.hostAccess()));

        out.append("""
            ## What you cannot do

            You share this machine with a second user that runs the compositor, the screen
            recorder and the network bridges. You cannot signal those processes, read their
            control sockets, or alter the recording of your own screen. This is by design and
            not worth working around — the boundary is what allows you to be trusted with the
            rest.
            """);
        return out.toString();
    }

    /// Whether the lamp pins an opencode 1 release (or older), whose configuration names its Eden
    /// AI provider `edenai` and whose answers have a cap of their own.
    private static boolean opencodeOne(LampTomlConfig config) {
        String version = config.agentTools().versions().get("opencode").orElse("latest");
        return version.startsWith("0.") || version.startsWith("1.");
    }

    /// Which web servers in the sandbox the human can open in their browser, and how opencode's
    /// web interface gets there. The only server oillamp starts itself is
    /// opencode's, when `open_on_start.opencode_web` or `--spawn-opencode-web` asks for it.
    private static String webSection(LampTomlConfig.Web web) {
        Tuple<LampTomlConfig.Web.Port> ports = web.published();
        StringBuilder out = new StringBuilder("## Web servers the human can open\n\n");
        String later = switch (web.publish()) {
            case OFF -> {
                out.append("Nothing in this sandbox is published to the human's browser: this lamp has\n")
                   .append("`[web]` publishing switched off. A web server you start here is for you alone;\n")
                   .append("to open it in their browser, the human would have to enable `[web]` in the\n")
                   .append("lamp's settings and start the session again.\n\n");
                yield "";
            }
            case LISTED -> "";
            case ANY -> "\nA web server you start yourself, on `127.0.0.1` or all addresses and on any port\n"
                      + "from 1024 up, becomes openable for the human by itself, within a few seconds:\n"
                      + "oillamp shows them a link to it, named `port-<number>`, such as `port-5173`.\n";
            case ASK -> "\nWhen you start a web server yourself, on `127.0.0.1` or all addresses and on a\n"
                      + "port from 1024 up, oillamp asks the human whether to publish that port to their\n"
                      + "browser. Only if they say yes do they get a link to it, named `port-<number>`.\n"
                      + "They may say no, and are not asked about that port again this session.\n";
        };
        if (web.publish() == LampWebPublishing.OFF) return out.toString();
        if (ports.isEmpty()) {
            out.append(later.isEmpty()
                    ? "No port of this sandbox is published to the human's browser: the lamp's\n"
                    + "`[web]` settings list none. To open a server you start here, the human would\n"
                    + "have to list its port there and start the session again.\n"
                    : "No port of this sandbox is published from the start: the lamp's `[web]`\n"
                    + "settings list none.\n" + later);
            return out.append('\n').toString();
        }
        out.append("The human can open these ports in their own browser, through oillamp, which\n")
           .append("shows them a link for each when the session starts:\n\n");
        for (LampTomlConfig.Web.Port port : ports)
            out.append("- `").append(port.port()).append("` → ").append(port.name()).append('\n');
        out.append("\nA server must listen on `127.0.0.1` (or all addresses) on that port; until one\n")
           .append("does, the link opens nothing.")
           .append(later.isEmpty() ? " Other ports are not reachable from their browser.\n" : "\n");
        for (LampTomlConfig.Web.Port opencode : ports.retainIf(port -> port.name().equals("opencode")))
            out.append("\nopencode's web interface is reached by running `opencode serve --port ")
               .append(opencode.port())
               .append("`\nin the shell. The human starts it themselves when they want it, and it prints a\n")
               .append("password, which the web interface asks for. Or they have oillamp start it with the\n")
               .append("session; then a server listens on that port already.\n");
        return out.append(later).append('\n').toString();
    }

    /// How the agent hands out work to subagents, for a lamp whose pi has `spawn_agents`.
    private static String subagentSection(int maxParallel) {
        return """
            ## Working with subagents

            `pi` here has the tool `spawn_agents`. It starts subagents, each a `pi` of its own in
            this sandbox with a fresh context, on your model, and returns when all of them have
            finished, with each one's final report. At most %d run at once; further tasks wait for
            a free place. Use it for work that splits into independent parts: reading several
            parts of a codebase, fixing unrelated bugs, trying out alternatives.

            - A subagent sees only its task, not your conversation. Write each task so that it
              stands alone: what to do, where, and what to report at the end.
            - Give subagents that change files places of their own, such as one git worktree each
              under `~/.genie/worktrees/`, made before you start them, and merge their work after.
            - Subagents share this desktop, the network and the model's rate limits with you. Keep
              the desktop for yourself; give them work in the shell.
            - Subagents have no tools to start subagents of their own, to start background tasks,
              to add jobs to the schedule or to reach the user's computer, and they leave `~/.genie` to you: what
              they found worth keeping is in their reports.
            - Each subagent is a `pi` process of its own, which takes memory: many at once can
              reach this sandbox's memory limit.

            """.formatted(maxParallel);
    }

        /// How the agent runs long work in the background, and how it is told when it ends.
    private static String backgroundSection() {
        return """
            ## Long-running work and background tasks

            A tool call blocks your turn until it returns. To run something that takes long, such as
            a build, a test suite, a server or a GUI application, use the background tools instead
            of waiting inside a turn:

            | Tool | What it does |
            |---|---|
            | `background_start` | start a shell command detached from this turn; returns its id at once |
            | `background_output` | read the tail of its output, and whether it is running or how it ended |
            | `background_stop` | stop it, with its process group |
            | `background_list` | list this sandbox's background tasks |

            A background task keeps running after you finish your turn, so the user can keep
            chatting with you meanwhile. oillamp runs it, and its output goes to
            `~/.genie/tasks/<id>.log`. When it ends, you are told in the same conversation: if
            you are still working there, the notice joins your current turn; if you have
            finished, oillamp wakes you in a new run with the notice and a tail of its output.
            Check `background_output` for the rest. Tasks last until the session ends. Use the
            foreground `bash` tool only for short commands that end on their own.

            """;
    }

    /// How the agent works on a schedule, for a lamp that has one: the tools, the rules the host
    /// holds it to, and its notes, which are its only memory from one run to the next.
    private static String scheduleSection(LampTomlConfig.Schedule schedule) {
        return """
            ## Working on a schedule

            This sandbox has a schedule. While the user's session runs, oillamp can wake you at set
            times with a task, each time in a new pi conversation. The user adds jobs with
            `oillamp agent <dir> schedule` on their machine. You can add your own with these tools, which pi
            has here:

            | Tool | What it does |
            |---|---|
            | `schedule_add` | add a job: `cron` for one that repeats (`0 9 * * 1-5`), or `at` for one that runs once (`in 2h`), and the `prompt` you will be woken with |
            | `schedule_list` | list every job, yours and the user's, with when each runs next |
            | `schedule_remove` | remove one of your own jobs |
            | `run_history` | list earlier runs, or show what one changed and what you said at its end |

            oillamp holds your jobs to these limits, and the tools say so when a request breaks
            one: at most %d jobs at once, each running at most every %d minutes, each removed
            after %d days at the latest, and at most %d runs of your jobs in any 24 hours. Every
            run is stopped after %d minutes. The user's jobs are theirs: you can see them, but not
            change or remove them.

            ### Your notes

            You remember nothing from one run to the next except what you write down. Keep your
            notes in `~/.genie/HANDOVER.md`:

            - When oillamp wakes you, the prompt contains your notes, what the last runs changed,
              and what you said at the end of the last one. Read them before you start.
            - If the file does not exist yet, create it.
            - Before you finish every run, rewrite it: what you did, what you found out, and what
              is left to do. Keep it under %d KB. Replace what is out of date rather than adding
              to it: it is not a log. The lamp's history already is one, and `run_history`
              reads it.

            oillamp saves your home just before and just after every run of a job, so the user
            can see what each of those runs changed, and undo it.

            """.formatted(schedule.maxAgentJobs(), schedule.minAgentIntervalMinutes(), schedule.maxAgentDays(),
                          schedule.maxAgentRunsPerDay(), schedule.maxRunMinutes(), schedule.notesMaxKb());
    }

    /// How the agent reaches the user's own machine, for a lamp whose host access is on: the tools
    /// it has, and that every request is judged first. Without this the tools are only names in
    /// pi's list, and an agent asked whether it can reach the host says no.
    private static String hostAccessSection(LampTomlConfig.HostAccess access) {
        StringBuilder out = new StringBuilder("""
            ## Reaching the user's computer

            The user let you reach their own computer, outside this sandbox, through these tools,
            which pi has here from oillamp's MCP server:

            | Tool | What it does |
            |---|---|
            """);
        for (HostToolKind kind : HostTool.offeredBy(access))
            out.append("| `").append(PI_TOOL_PREFIX).append(kind.toolName).append("` | ").append(kind.summary).append(" |\n");
        out.append("""

            They act on the user's computer. pi's own `read`, `write`, `edit` and `bash` act here,
            in the sandbox. Nothing else of the host is mounted or reachable here: not with `bash`,
            `curl` or a socket of your own. Only these tools reach it.

            oillamp, on the user's computer, judges every call before it happens: it checks the
            path%s. A refusal comes back as the tool's error, with the reason; tell the user what
            was refused and why, rather than trying another way. Paths are absolute or start with
            `~/`, the user's home there, not yours here, and never contain `.` or `..`.
            """.formatted(access.checks() ? ", then asks a model whether the user's rules allow it. You cannot see those rules" : ""));
        Tuple<String> readable = Tuple.of(String.class);
        for (String folder : HostPaths.Use.READ.allowedBy(access))
            if (!readable.contains(folder)) readable = readable.add(folder);
        out.append(access.guards().asksTheUser()
                ? "Paths under these folders can be reached; for any other, the user is asked:"
                : "Only paths under these folders can be reached:");
        if (readable.isEmpty()) out.append(" none");
        for (String folder : readable) out.append(" `").append(folder).append('`');
        out.append(".\n");
        if (HostTool.offeredBy(access).contains(HostToolKind.WRITE_FILE)) {
            out.append("Of those, only paths under these may be changed").append(
                    HostTool.offeredBy(access).contains(HostToolKind.BASH) ? ", or run a command in:" : ":");
            if (access.changeAllowlist().isEmpty()) out.append(" none");
            for (String folder : access.changeAllowlist()) out.append(" `").append(folder).append('`');
            out.append(".\n");
        }
        if (HostTool.offeredBy(access).contains(HostToolKind.BASH))
            out.append("""

                A command run with `%shost_bash` runs as the user, on their computer, in the
                directory you name%s. %s
                """.formatted(PI_TOOL_PREFIX,
                        access.checks() ? "; the model that judges it is shown the whole command" : "",
                        access.guards().asksTheUser()
                        ? "The user is asked before each one runs, so tell them what you are about to do and why."
                        : "Say what a command is for, in your own words, before you call it."));
        out.append("""
            What you change there is outside the lamp's history: it cannot be undone from here.

            """);
        return out.toString();
    }

    /// What pi puts before the name of a tool of oillamp's MCP server, which the extension
    /// registers as `oillamp`.
    static final String PI_TOOL_PREFIX = "mcp__oillamp__";

    /// The pi extension that gives the agent its scheduling tools. They send requests to the
    /// session over a socket; see `src/main/resources/agent/oillamp-schedule.js`.
    static String scheduleTools() { return resource("oillamp-schedule.js"); }

    /// The pi extension that gives the agent its background task tools; see
    /// `src/main/resources/agent/oillamp-background.js`.
    static String backgroundTools() { return resource("oillamp-background.js"); }

    /// The pi extension that registers oillamp's MCP server for the host tools; see
    /// `src/main/resources/agent/oillamp-host-access.js`. Which tools it has, the server says;
    /// how long pi waits for one call is filled in here: the checker, then a person, then the
    /// longest command, and a minute to spare.
    static String hostAccessTools() {
        long seconds = HostAccessChecker.PATIENCE.plus(Question.PATIENCE).plus(HostTool.LONGEST_COMMAND)
                .plusMinutes(1).toSeconds();
        return resource("oillamp-host-access.js").replace("/* timeout */0", String.valueOf(seconds));
    }

    /// The pi extension that gives the agent its `spawn_agents` tool, which runs at most
    /// `maxParallel` subagents at once; see `src/main/resources/agent/oillamp-subagents.js`.
    static String subagentTools(int maxParallel) {
        return resource("oillamp-subagents.js").replace("/* max parallel */4", String.valueOf(maxParallel));
    }

    /// The pi extension that registers the lamp's MCP servers; see
    /// `src/main/resources/agent/oillamp-mcp-pi.js`.
    static String mcpServersForPi(Tuple<McpServer> servers) {
        return resource("oillamp-mcp-pi.js").replace("/* servers */[]", serversAsJson(servers));
    }

    /// The opencode plugin that adds the lamp's MCP servers where opencode's own configuration
    /// has none of the same name; see `src/main/resources/agent/oillamp-mcp-opencode.js`. opencode
    /// 1 has another plugin API, so a lamp that pins it gets `oillamp-mcp-opencode1.js`.
    static String mcpServersForOpencode(LampTomlConfig config) {
        String plugin = opencodeOne(config) ? "oillamp-mcp-opencode1.js" : "oillamp-mcp-opencode.js";
        return resource(plugin).replace("/* servers */[]", serversAsJson(config.mcpServers()));
    }

    /// The servers as the two files hold them: each with its name, its address inside the
    /// sandbox and its description. JSON is also valid JavaScript, and Jackson escapes whatever a
    /// description holds. Neither the server's real address nor its token variable is in it.
    private static String serversAsJson(Tuple<McpServer> servers) {
        ArrayNode list = JsonUtil.object().arrayNode();
        for (McpServer server : servers)
            list.add(JsonUtil.object().put("name", server.name()).put("url", server.inSandboxUrl())
                    .put("description", server.description()));
        return JsonUtil.readable(list).strip();
    }

    /// The pi extension through which the session moves within a conversation, to ask a question
    /// after an earlier entry. See `src/main/resources/agent/oillamp-conversations.js`.
    static String conversationTools() { return resource("oillamp-conversations.js"); }

    private static String resource(String name) {
        try (InputStream in = AgentGuideUtil.class.getResourceAsStream("/agent/" + name)) {
            if (in == null) throw new IllegalStateException(name + " is missing from this build of oillamp");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// Whether the lamp's network policy refuses Eden AI's global endpoint. It does by default, but
    /// a lamp's own list of rules replaces the default one, so the guide only claims it when true.
    private static boolean refusesEdenAiOutsideTheEu(LampTomlConfig config) {
        for (Rule rule : config.network().rules())
            if (rule.action() == Decision.DENY && rule.cidrs().isEmpty() && rule.ports().isEmpty())
                for (HostPattern host : rule.hosts())
                    if (host.matches("api.edenai.run")) return true;
        return false;
    }

    /// What the human added to this lamp's sandbox: `[image]` packages and setup, and the
    /// `[environment]` the agent's shells get. Nothing when the lamp adds nothing.
    private static void appendLampsOwnTools(StringBuilder out, LampTomlConfig config) {
        LampTomlConfig.Image image = config.image();
        LampTomlConfig.Environment environment = config.environment();
        Tuple<String> variables = variablesOfTheHuman(environment);
        if (image.extraAptPackages().isEmpty() && image.extraSetupScript().isBlank()
                && variables.isEmpty() && environment.prependToPath().isEmpty())
            return;
        out.append("## Added for this lamp\n\n")
           .append("The human set this sandbox up for their own work, beyond what every lamp has:\n\n");
        if (!image.extraAptPackages().isEmpty())
            out.append("- Debian packages: `").append(String.join("`, `", image.extraAptPackages())).append("`.\n");
        if (!image.extraSetupScript().isBlank())
            out.append("- A setup script of theirs ran as root when the image was built, and installed\n")
               .append("  what it installs outside your home.\n");
        if (!environment.prependToPath().isEmpty())
            out.append("- On your `PATH`, in front of the system's directories: `")
               .append(String.join("`, `", environment.prependToPath())).append("`.\n");
        if (!variables.isEmpty())
            out.append("- Set in your shells: `").append(String.join("`, `", variables)).append("`.\n");
        out.append("\n");
    }

    /// The names of the variables the human set: all but those that have oillamp's default value.
    private static Tuple<String> variablesOfTheHuman(LampTomlConfig.Environment environment) {
        var defaults = ConfigDefaultsUtil.lampConfig().environment().variables();
        Tuple<String> names = Tuple.of(String.class);
        for (var variable : environment.variables())
            if (!defaults.get(variable.first()).equals(Optional.of(variable.second())))
                names = names.add(variable.first());
        return names;
    }
}
