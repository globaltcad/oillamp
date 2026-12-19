package dev.oillamp;

import dev.cli.LampPrompt;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.cli.LampProblem;
import dev.cli.LampSave;
import dev.cli.LampProblem.Code;
import dev.cli.LampProblem.Evidence;
import dev.cli.LampProblem.Fix;
import dev.cli.LampProblem.Severity;

import sprouts.Tuple;

/// Every problem oillamp can report, with its code and wording.
///
/// Each method builds one kind of problem with a fixed title and "why it matters", plus the
/// evidence and fixes for the case at hand. Keeping the wording here keeps the messages consistent
/// and easy to review. The codes must never change meaning, because users and scripts match on
/// them; the wording can be improved freely. The codes are also listed in
/// `docs/ARCHITECTURE.md`.
final class ProblemCatalogUtil {

    private ProblemCatalogUtil() {}

    // ─── codes ─────────────────────────────────────────────────────────────────────────────

    static final Code HOST_NOT_LINUX        = new Code("OIL-HOST-001");
    static final Code HOST_UNKNOWN_DISTRIBUTION = new Code("OIL-HOST-002");
    static final Code HOST_NO_GRAPHICS      = new Code("OIL-HOST-003");
    static final Code HOST_NO_SUBIDS        = new Code("OIL-HOST-010");
    static final Code PKG_MISSING           = new Code("OIL-PKG-001");
    static final Code PKG_NO_SUDO           = new Code("OIL-PKG-002");
    static final Code PKG_INSTALL_FAILED    = new Code("OIL-PKG-003");
    static final Code PKG_PKEXEC_REFUSED    = new Code("OIL-PKG-004");
    static final Code PKG_PODMAN_NOT_OFFERED_NEW_ENOUGH = new Code("OIL-PKG-005");
    static final Code PODMAN_TOO_OLD        = new Code("OIL-PODMAN-001");
    static final Code PODMAN_NOT_ROOTLESS   = new Code("OIL-PODMAN-002");
    static final Code PODMAN_USERNS_BROKEN  = new Code("OIL-PODMAN-003");
    static final Code PODMAN_APPARMOR       = new Code("OIL-PODMAN-004");
    static final Code PODMAN_UNUSABLE       = new Code("OIL-PODMAN-005");
    static final Code PODMAN_STORAGE_SLOW   = new Code("OIL-PODMAN-006");
    static final Code LAMP_INVALID_PATH     = new Code("OIL-LAMP-001");
    static final Code LAMP_NOT_EMPTY        = new Code("OIL-LAMP-002");
    static final Code LAMP_FORBIDDEN_PATH   = new Code("OIL-LAMP-003");
    static final Code LAMP_NEWER_SCHEMA     = new Code("OIL-LAMP-004");
    static final Code LAMP_BAD_FILESYSTEM   = new Code("OIL-LAMP-005");
    static final Code LAMP_NOT_WRITABLE     = new Code("OIL-LAMP-006");
    static final Code LAMP_STILL_RUNNING    = new Code("OIL-LAMP-007");
    static final Code LAMP_NOT_REMOVED      = new Code("OIL-LAMP-008");
    static final Code NO_SUCH_RECORDING     = new Code("OIL-LAMP-009");
    static final Code RECORDING_NOT_OPENED  = new Code("OIL-LAMP-010");
    static final Code LAMP_TAMPERED         = new Code("OIL-LAMP-011");
    static final Code AGENT_FILE_LINKED     = new Code("OIL-LAMP-012");
    static final Code AGENT_FILE_NOT_WRITTEN = new Code("OIL-LAMP-013");
    static final Code WORKSPACE_SOURCE     = new Code("OIL-LAMP-014");
    static final Code WORKSPACE_MOUNT_POINT = new Code("OIL-LAMP-015");
    static final Code NO_SUCH_SNAPSHOT      = new Code("OIL-HISTORY-001");
    static final Code HISTORY_DAMAGED       = new Code("OIL-HISTORY-002");
    static final Code SAVE_FAILED           = new Code("OIL-HISTORY-003");
    static final Code FILES_NOT_SAVED       = new Code("OIL-HISTORY-004");
    static final Code RESTORE_WHILE_RUNNING = new Code("OIL-HISTORY-005");
    static final Code RESTORE_FAILED        = new Code("OIL-HISTORY-006");
    static final Code HISTORY_BUSY          = new Code("OIL-HISTORY-007");
    static final Code NOT_ON_THIS_BRANCH    = new Code("OIL-HISTORY-008");
    static final Code NO_SUCH_BRANCH        = new Code("OIL-HISTORY-009");
    static final Code BRANCH_EXISTS         = new Code("OIL-HISTORY-010");
    static final Code BRANCH_IS_CURRENT     = new Code("OIL-HISTORY-011");
    static final Code SCHEDULE_REFUSED      = new Code("OIL-SCHEDULE-001");
    static final Code SCHEDULE_DAMAGED      = new Code("OIL-SCHEDULE-002");
    static final Code NO_SUCH_JOB           = new Code("OIL-SCHEDULE-003");
    static final Code SCHEDULE_OFF          = new Code("OIL-SCHEDULE-004");
    static final Code RUN_FAILED            = new Code("OIL-SCHEDULE-005");
    static final Code AGENT_RUNS_NOT_LISTED = new Code("OIL-SCHEDULE-006");
    static final Code MODEL_NAMED_OTHERWISE = new Code("OIL-MODEL-001");
    static final Code NO_SUCH_CONVERSATION  = new Code("OIL-CONVERSATION-001");
    static final Code CONVERSATION_MOVED_ON = new Code("OIL-CONVERSATION-002");
    static final Code MESSAGE_ID_TAKEN      = new Code("OIL-CONVERSATION-003");
    static final Code CONVERSATION_KEY_TAKEN = new Code("OIL-CONVERSATION-004");
    static final Code NO_TOOL_CALL_WAITING  = new Code("OIL-RUN-001");
    static final Code CLIENT_TOOL_NAME_TAKEN = new Code("OIL-RUN-002");
    static final Code FILE_NOT_TAKEN        = new Code("OIL-RUN-003");
    static final Code LOCK_BUSY             = new Code("OIL-LOCK-001");
    static final Code LOCK_RECOVERED        = new Code("OIL-LOCK-002");
    static final Code CONFIG_UNPARSEABLE    = new Code("OIL-CONFIG-001");
    static final Code CONFIG_UNKNOWN_KEY    = new Code("OIL-CONFIG-002");
    static final Code CONFIG_WRONG_TYPE     = new Code("OIL-CONFIG-003");
    static final Code CONFIG_INVALID_VALUE  = new Code("OIL-CONFIG-004");
    static final Code CONFIG_DEFAULT_LEFT_OUT = new Code("OIL-CONFIG-005");
    static final Code GPU_SOFTWARE          = new Code("OIL-GPU-001");
    static final Code SSH_KEYGEN_FAILED     = new Code("OIL-SSH-001");
    static final Code TERM_NONE_FOUND       = new Code("OIL-TERM-001");
    static final Code TERM_NO_CONNECT       = new Code("OIL-TERM-002");
    static final Code TERM_NOT_STARTED      = new Code("OIL-TERM-003");
    static final Code VIEWER_DIED           = new Code("OIL-VIEW-001");
    static final Code GENIES_NOT_STARTED    = new Code("OIL-GENIES-001");
    static final Code SSH_PRIMARY_TAKEN     = new Code("OIL-SSH-002");
    static final Code NET_SOCKET_PATH_LONG  = new Code("OIL-NET-001");
    static final Code NET_CANNOT_LISTEN     = new Code("OIL-NET-002");
    static final Code NET_FORWARD_UNREACHABLE = new Code("OIL-NET-010");
    static final Code NET_LOG_NOT_WRITTEN   = new Code("OIL-NET-011");
    static final Code NET_WEB_NOT_PUBLISHED = new Code("OIL-NET-012");
    static final Code NET_WEB_NOT_ANSWERING = new Code("OIL-NET-013");
    static final Code NET_WEB_TOO_MANY      = new Code("OIL-NET-014");
    static final Code NET_MCP_TOKEN_UNUSED  = new Code("OIL-NET-015");
    static final Code AGUI_NOT_STARTED      = new Code("OIL-AGUI-001");
    static final Code AGUI_KEY_UNUSABLE     = new Code("OIL-AGUI-002");
    static final Code ACP_NOT_STARTED       = new Code("OIL-ACP-001");
    static final Code OPENCODE_WEB_NOT_PUBLISHED = new Code("OIL-WEB-001");
    static final Code OPENCODE_WEB_NOT_STARTED = new Code("OIL-WEB-002");
    static final Code OPENCODE_BROWSER_NOT_OPENED = new Code("OIL-WEB-003");
    static final Code SESSION_NOT_RUNNING   = new Code("OIL-SESSION-001");
    static final Code SESSION_UNREACHABLE   = new Code("OIL-SESSION-002");
    static final Code SESSION_REFUSED       = new Code("OIL-SESSION-003");
    static final Code SKILLS_NOT_PULLED     = new Code("OIL-SKILLS-001");
    static final Code SKILLS_NOT_FOUND      = new Code("OIL-SKILLS-002");
    static final Code SKILLS_NOT_WRITTEN    = new Code("OIL-SKILLS-003");
    static final Code IMAGE_BUILD_FAILED    = new Code("OIL-IMAGE-001");
    static final Code IMAGE_OLD             = new Code("OIL-IMAGE-002");
    static final Code IMAGES_UNRECORDED     = new Code("OIL-IMAGE-003");
    static final Code IMAGE_RECORD_UNUSABLE = new Code("OIL-IMAGE-004");
    static final Code IMAGE_NOT_REMOVED     = new Code("OIL-IMAGE-005");
    static final Code IMAGE_LAMPS_NOT_FOUND = new Code("OIL-IMAGE-006");
    static final Code SANDBOX_START_FAILED  = new Code("OIL-SANDBOX-001");
    static final Code SANDBOX_DIED          = new Code("OIL-SANDBOX-002");
    static final Code SANDBOX_NOT_READY     = new Code("OIL-SANDBOX-003");
    static final Code SANDBOX_ENDPOINT_DEAD = new Code("OIL-SANDBOX-004");
    static final Code SANDBOX_NOT_REMOVED   = new Code("OIL-SANDBOX-005");
    static final Code SANDBOX_STATE_UNKNOWN = new Code("OIL-SANDBOX-006");
    static final Code EXEC_NOT_FOUND        = new Code("OIL-EXEC-001");
    static final Code INTERNAL              = new Code("OIL-INTERNAL-001");
    /// Reported not by the engine but by `dev.lamp`, for an engine that ended without a word.
    static final Code ENGINE_ENDED          = new Code("OIL-ENGINE-001");

    // ─── network ───────────────────────────────────────────────────────────────────────────

    static LampProblem openCodeWebNotPublished(boolean typed) {
        return error(OPENCODE_WEB_NOT_PUBLISHED, "OpenCode's web port is not published",
                (typed ? "--spawn-opencode-web" : "opencode_web = true under [open_on_start]")
                        + " requires an 'opencode' entry in web.ports with web.publish enabled",
                "the browser needs a published port to reach OpenCode inside the lamp")
                .withFix(Fix.of("list the 'opencode' port, for example [web] with ports = { opencode = 4096 }, "
                        + "and set web.publish to 'listed', 'ask' or 'any'"))
                .withFix(Fix.of(typed ? "or start with --no-opencode-web in place of --spawn-opencode-web"
                        : "or start with --no-opencode-web, or set opencode_web = false under [open_on_start] "
                        + "in the lamp's oillamp.toml"));
    }

    static LampProblem openCodeWebNotStarted(String reason) {
        return warning(OPENCODE_WEB_NOT_STARTED, "Could not open OpenCode's web interface", reason,
                "the lamp is still running");
    }

    static LampProblem openCodeBrowserNotOpened() {
        return warning(OPENCODE_BROWSER_NOT_OPENED, "Could not open OpenCode in the default browser",
                "this host could not open the sign-in link automatically", "the lamp is still running")
                .withFix(Fix.of("open the printed sign-in link in a browser on this host within five minutes"));
    }

    /// A forward's target could not be reached. A warning, not an error: the service being down is
    /// no reason to stop the session, but inside the sandbox it only looks like a closed connection,
    /// so the user is told here.
    /// One port of `[web]` could not be published, because the session could not listen for it
    /// on this machine. The session goes on without it.
    static LampProblem webPortNotPublished(LampTomlConfig.Web.Port port, LampProblem cause) {
        return warning(NET_WEB_NOT_PUBLISHED, "A web server in the sandbox could not be published",
                "the session could not listen on this machine for '" + port.name() + "' (port "
              + port.port() + " in the sandbox): " + cause.whatHappened(),
                "there is no link to open it in your browser this session; everything else works")
            .withEvidence(new Evidence.Value("cause", cause.code() + " " + cause.title()))
            .withFix(Fix.of("start the session again; it picks a new port each time"));
    }

    /// The AG-UI server that `[agui]` turns on could not start, so the session does not start
    /// either: a client the user set up would otherwise find nothing there, and not know why.
    static LampProblem aguiNotStarted(int port, String why) {
        return error(AGUI_NOT_STARTED, "The AG-UI server could not be started",
                "the session could not serve the agent over AG-UI on port " + port + " of this machine: " + why,
                "`[agui]` in oillamp.toml asks for the server, and a session without it would leave its clients unanswered")
            .withFix(Fix.of("choose another `port` in `[agui]`, or stop the program that listens on " + port))
            .withFix(Fix.of("or set `serve = \"off\"` in `[agui]` to start the session without the server"));
    }

    /// `oillamp acp` could not start its server, or lost it. The editor sees its agent end; its log
    /// has this, since it goes to standard error.
    static LampProblem acpNotStarted(String why) {
        return error(ACP_NOT_STARTED, "The ACP server could not run",
                "oillamp could not serve the agent over ACP: " + why,
                "the editor that started `oillamp acp` cannot talk to the agent without it");
    }

    /// The lamp's AG-UI identity key, which `serve = "anywhere"` needs, cannot be used. The session
    /// does not start, and never makes a new key over one that exists: that would silently change
    /// the lamp's address, and every device would lose it.
    static LampProblem aguiKeyUnusable(Path key, Path publicKey, String why) {
        return error(AGUI_KEY_UNUSABLE, "The AG-UI identity key cannot be used",
                "the lamp's identity key for `serve = \"anywhere\"` in `[agui]`, " + key + " with " + publicKey.getFileName()
                        + ", cannot be used: " + why,
                "the key is the lamp's address for the person's other devices, so oillamp does not make a new one over a key that exists")
            .withFix(Fix.of("restore both files from a copy, if you have one"))
            .withFix(Fix.of("or delete both files, " + key.getFileName() + " and " + publicKey.getFileName()
                    + ", for a new key at the next start: the lamp then has a new address, and every device must scan its QR code again"))
            .withFix(Fix.of("or set `serve = \"local\"` in `[agui]` to start the session without it"));
    }

    /// An application gave a token for an MCP server that the lamp does not have.
    static LampProblem mcpTokenForNoServer(String server, Tuple<McpServer> servers) {
        return warning(NET_MCP_TOKEN_UNUSED, "A token for an MCP server the lamp does not have",
                "the application gave a token for the MCP server \"" + server + "\", but the lamp lists "
              + (servers.isEmpty() ? "no MCP servers" : "only " + String.join(", ", servers.mapTo(String.class, McpServer::name)))
              + "; the token is not used",
                "a token goes only to the server it was given for, so it is not sent anywhere else")
            .withFix(Fix.of("add the server to `[[network.mcp]]` in the lamp's oillamp.toml, or check its name"));
    }

    /// The session published as many ports during the session as it will, and publishes no more.
    static LampProblem tooManyWebPorts(int most) {
        return warning(NET_WEB_TOO_MANY, "No more web servers are published this session",
                "the agent opened more ports than the " + most + " a session publishes while it runs; "
              + "further ports are neither published nor asked about until the session ends",
                "each published port costs a port on this machine, a relay and a bridge in the sandbox, "
              + "and an agent that opens hundreds of ports, such as a test suite, must not get hundreds of each")
            .withFix(Fix.of("list a port you need in `web.ports` in the lamp's oillamp.toml; listed ports "
                    + "are published from the start of the next session, outside this limit"));
    }

    /// A connection to a published web server found nothing in the sandbox to take it.
    static LampProblem webServerNotAnswering(LampTomlConfig.Web.Port port, String reason) {
        return warning(NET_WEB_NOT_ANSWERING, "Nothing in the sandbox answered for '" + port.name() + "'",
                "a connection to the link for '" + port.name() + "' (port " + port.port()
              + " in the sandbox) found nothing to take it: " + reason,
                "the page stays empty in your browser until a server in the sandbox listens on port "
              + port.port() + "; this is reported once until a connection gets through again")
            .withEvidence(new Evidence.Value("port in the sandbox", Integer.toString(port.port())))
            .withFix(Fix.of(port.name().equals("opencode")
                    ? "start it in the sandbox's shell: `opencode serve --port " + port.port()
                      + "`, and sign in with the password it prints"
                    : "start the server in the sandbox, listening on 127.0.0.1:" + port.port()));
    }

    static LampProblem forwardUnreachable(Forward forward, String why) {
        return warning(NET_FORWARD_UNREACHABLE, "A forward target cannot be reached",
                "the forward '" + forward.name() + "' could not connect to " + forward.target(),
                "the sandbox sees this as a closed connection on 127.0.0.1:" + forward.port()
              + ", which says nothing about why")
            .withEvidence(new Evidence.Value("target", forward.target().toString()))
            .withEvidence(new Evidence.Value("reason", why))
            .withFix(Fix.of("check the target is up and reachable from this machine, "
                          + "including any VPN the sandbox cannot see for itself"));
    }

    /// The network log cannot be written. The session carries on; its connections are only not
    /// recorded.
    static LampProblem networkLogNotWritten(Path file, String why) {
        return warning(NET_LOG_NOT_WRITTEN, "The network log cannot be written",
                "oillamp could not write to " + file + ": " + why,
                "the session works as before, but what the sandbox connects to is not recorded "
              + "from now on")
            .withEvidence(new Evidence.Value("reason", why))
            .withFix(Fix.of("make room on the disk, or make " + file.getParent() + " writable for you"));
    }

    // ─── host ──────────────────────────────────────────────────────────────────────────────

    static LampProblem hostNotLinux(String osName) {
        return error(HOST_NOT_LINUX, "Unsupported operating system",
                "oillamp is running on " + osName + ", but the sandbox needs Linux",
                "the sandbox is a rootless Podman container using Linux user namespaces; "
              + "there is no equivalent on this platform")
            .withEvidence(new Evidence.Value("os.name", osName));
    }

    static LampProblem hostUnknownDistribution(String distroId, Tuple<String> requiredPackages) {
        return error(HOST_UNKNOWN_DISTRIBUTION, "Unsupported Linux distribution",
                "the distribution reports ID=" + distroId + ", whose package manager oillamp does not know",
                "oillamp installs host prerequisites with apt-get, dnf, zypper or pacman; on other "
              + "distributions you have to install them yourself")
            .withEvidence(new Evidence.File(Path.of("/etc/os-release"), "ID=" + distroId))
            .withEvidence(new Evidence.Value("packages oillamp needs (Debian's names)",
                                             String.join(" ", requiredPackages)))
            .withFix(Fix.of("install the listed packages with your distribution's package manager, "
                          + "then run oillamp again"))
            .withFix(Fix.run("skip the check once the packages are there", "oillamp doctor"));
    }

    static LampProblem hostNoGraphics(boolean needsShell) {
        return error(HOST_NO_GRAPHICS, "No graphical session found",
                "neither WAYLAND_DISPLAY nor DISPLAY is set in this environment",
                 needsShell ? "the startup shell window needs a graphical session; --no-viewer leaves out only the viewer"
                            : "the desktop viewer needs a graphical session; use --no-viewer to skip it")
            .withFix(Fix.of("run oillamp from a terminal inside your desktop session, not over a plain SSH login"))
            .withFix(Fix.run("or open no windows at all, and attach with `oillamp shell` and `oillamp view` "
                           + "(for example under tmux)", "oillamp at <dir> --no-windows"))
            .withFix(Fix.run("host checks that do not need a display still work", "oillamp doctor"));
    }

    static LampProblem hostNoSubIds(String user) {
        return error(HOST_NO_SUBIDS, "No subordinate UID/GID range for the user",
                "/etc/subuid and /etc/subgid contain no range of at least 65536 ids for " + user,
                "rootless Podman maps container users onto these ids; without them the sandbox "
              + "cannot start, and the infra user that guards monitoring cannot exist")
            .withEvidence(new Evidence.File(Path.of("/etc/subuid"), "no usable entry for " + user))
            .withFix(Fix.run("run `oillamp at <dir>`, which picks a free range and adds it; or add one "
                           + "yourself that does not overlap any other line in /etc/subuid, for example",
                             "sudo usermod --add-subuids 100000-165535 --add-subgids 100000-165535 " + user));
    }

    // ─── packages and sudo ─────────────────────────────────────────────────────────────────

    static LampProblem packagesMissing(Tuple<String> missing, String installCommand,
                                          Installing installing) {
        LampProblem problem = error(PKG_MISSING, "Required host packages missing",
                "these packages are not installed: " + String.join(" ", missing),
                "oillamp drives podman, connects SSH through a Unix socket with socat, and opens "
              + "the desktop with a VNC viewer; each missing package disables one of those")
            .withFix(Fix.run("install them", installCommand));
        // The second fix depends on why oillamp is not installing them itself. Where it was
        // allowed to, it tried, or could not become root, which `OIL-PKG-002` or the installer's
        // own output explains; a flag to drop would point at one nobody passed.
        return switch (installing) {
            case ALLOWED -> problem;
            case DECLINED -> problem.withFix(Fix.of(
                    "or let oillamp install them by running without --no-install"));
            case DECLINED_IN_CONFIG -> problem.withFix(Fix.of(
                    "or let oillamp install them: set `auto_install = true` under [host] in "
                  + "oillamp.toml or ~/.config/oillamp/config.toml"));
            case NEVER -> problem.withFix(Fix.of(
                    "or run `oillamp at <dir>`, which installs them for you after one sudo prompt "
                  + "(this command only ever looks)"));
        };
    }

    static LampProblem noSudo(String detail) {
        return error(PKG_NO_SUDO, "Cannot become root",
                detail,
                "host packages and the subordinate id range can only be set up with root rights")
            .withFix(Fix.of("run oillamp from an interactive terminal, where sudo can ask for your password"))
            .withFix(Fix.of("or, in a desktop session, install pkexec, which asks for it in a window"))
            .withFix(Fix.of("or install the prerequisites yourself; oillamp then needs no root rights"));
    }

    static LampProblem installFailed(PackageManager manager, Evidence.Command command) {
        return error(PKG_INSTALL_FAILED, "Package installation failed",
                manager.executable() + " exited with code " + command.exitCode(),
                "without the prerequisites oillamp cannot start a sandbox")
            .withEvidence(command)
            .withFix(Fix.run("update the package lists and try again", manager.refreshCommand()))
            .withFix(Fix.of(manager.executable() + "'s output above shows the underlying error"));
    }

    /// pkexec ran nothing: it exits with 126 when the person closed its password window, and
    /// with 127 when it could not get permission at all, because no desktop component is
    /// running that shows the window, or the password was refused.
    static LampProblem pkexecRefused(Evidence.Command command) {
        String whatHappened = command.exitCode() == 126
                ? "the password window was closed without the password being entered"
                : "pkexec could not get permission: no password window could be shown in this "
                + "desktop session, or the password was not accepted";
        return error(PKG_PKEXEC_REFUSED, "No permission to change the machine",
                whatHappened,
                "host packages and the subordinate id range can only be set up with root rights, "
              + "which pkexec grants after the password is entered in its window")
            .withEvidence(command)
            .withFix(Fix.of("start again and enter your password when the window asks for it"))
            .withFix(Fix.of("or run `oillamp at <dir>` in a terminal, where sudo asks for the password"));
    }

    /// Podman is not installed, and the repositories only offer a version older than oillamp
    /// needs, so installing it would only lead to `OIL-PODMAN-001` afterwards, with the
    /// distribution's other packages changed for nothing.
    static LampProblem offeredPodmanTooOld(String distribution, String offered, String required) {
        return error(PKG_PODMAN_NOT_OFFERED_NEW_ENOUGH, "The distribution's podman is too old",
                distribution + " offers podman " + offered + ", but oillamp needs " + required + " or newer",
                "older versions lack the rootless user-namespace and keep-id mapping options "
              + "the sandbox relies on, so installing it would not make oillamp work")
            .withEvidence(new Evidence.Value("podman offered by the repositories", offered))
            .withFix(Fix.of("upgrade the distribution to a release that has podman " + required
                          + " or newer, such as Ubuntu 24.04 or newer, or Debian 13 or newer"))
            .withFix(Fix.of("or install a newer podman by other means, and run oillamp again"));
    }

    // ─── podman ────────────────────────────────────────────────────────────────────────────

    /// The package is installed but the program did not answer — a broken or shadowed install.
    /// @param asked the command podman gave no usable answer to, and what came of it
    static LampProblem podmanUnusable(Optional<Evidence.Command> asked) {
        String command = asked.map(it -> String.join(" ", it.argv())).orElse("podman version --format json");
        LampProblem problem = error(PODMAN_UNUSABLE, "Podman is installed but did not respond",
                "`" + command + "` did not produce a usable answer"
              + asked.flatMap(it -> theError(it.stderrTail())).map(it -> ": " + it).orElse(""),
                "oillamp asks podman for its version and configuration before using it; a podman "
              + "that cannot answer cannot run the sandbox either")
            .withFix(Fix.run("see what it says; if it only takes long, the computer may be busy, so try again in a moment",
                             command))
            .withFix(Fix.of("check that the podman on PATH is the distribution's, not a stale "
                          + "binary in ~/.local/bin or /usr/local/bin"));
        return asked.map(problem::withEvidence).orElse(problem);
    }

    /// The line of `stderr` that says what went wrong: podman's `Error:` line, or else the first
    /// that is not one of the warnings podman logs before it, which are often harmless.
    private static Optional<String> theError(String stderr) {
        return stderr.lines().filter(line -> line.startsWith("Error:")).findFirst()
            .or(() -> stderr.lines().filter(line -> !line.isBlank() && !line.contains("level=warning")).findFirst());
    }

    static LampProblem podmanTooOld(String found, String required) {
        return error(PODMAN_TOO_OLD, "Podman too old",
                "found podman " + found + ", but oillamp needs at least " + required,
                "older versions lack the rootless user-namespace and keep-id mapping options "
              + "the sandbox relies on")
            .withEvidence(new Evidence.Value("podman version", found))
            .withFix(Fix.run("install a newer podman", "sudo apt-get install -y podman"));
    }

    static LampProblem podmanNotRootless(String detail) {
        return error(PODMAN_NOT_ROOTLESS, "Podman is not running rootless",
                detail,
                "oillamp deliberately never runs a container as real root; a rootful podman would "
              + "give the agent far more of the host than the sandbox is meant to allow")
            .withFix(Fix.of("run oillamp as your normal user, not with sudo"))
            .withFix(Fix.run("check what podman reports", "podman info --format json"));
    }

    static LampProblem podmanStorageSlow() {
        return warning(PODMAN_STORAGE_SLOW, "Podman uses its slow storage driver, vfs",
                "podman stores images with the `vfs` driver, which keeps a full copy of the "
              + "filesystem for every image layer",
                "oillamp works, but building the sandbox image takes much longer and can need around "
              + "40 GB of disk space instead of 5. Most machines can use the `overlay` driver, but podman "
              + "stays on `vfs` once its storage was created with it, even after an upgrade")
            .withEvidence(new Evidence.Value("podman storage driver", "vfs"))
            .withFix(Fix.run("stop every lamp, then let podman start over with empty storage. This deletes "
                           + "ALL your podman containers, images and volumes, not only oillamp's; your lamp "
                           + "directories stay, and oillamp builds its image again",
                             "podman system reset"))
            .withFix(Fix.run("check that this now prints `overlay`; if it still prints `vfs`, install "
                           + "fuse-overlayfs and reset again",
                             "podman info --format '{{.Store.GraphDriverName}}'"));
    }

    static LampProblem usernsBroken(Evidence.Command evidence) {
        return error(PODMAN_USERNS_BROKEN, "Rootless user namespaces do not work",
                "the functional check `podman unshare true` failed",
                "every part of the sandbox — the read-only image, the two container users, the "
              + "mapping of your host user onto the agent — is built on user namespaces")
            .withEvidence(evidence)
            .withFix(Fix.run("re-initialise podman's storage after an id-range change", "podman system migrate"))
            .withFix(Fix.run("look for the underlying error", "podman unshare true"));
    }

    static LampProblem apparmorBlocked(Evidence.Command evidence) {
        return error(PODMAN_APPARMOR, "Blocked by Ubuntu's AppArmor user-namespace restriction",
                "kernel.apparmor_restrict_unprivileged_userns is 1 and `podman unshare true` fails",
                "Ubuntu 23.10 and newer only let programs with a matching AppArmor profile create "
              + "unprivileged user namespaces, which rootless Podman needs")
            .withEvidence(evidence)
            .withEvidence(new Evidence.Value("kernel.apparmor_restrict_unprivileged_userns", "1"))
            .withFix(Fix.of("use the Ubuntu-packaged podman — a binary installed elsewhere does not "
                          + "match the shipped AppArmor profile"))
            .withFix(Fix.run("reload the profiles", "sudo systemctl reload apparmor"))
            .withFix(Fix.run("last resort, and only if you accept that this weakens a system-wide "
                           + "hardening measure for every program, not just oillamp",
                             "sudo sysctl kernel.apparmor_restrict_unprivileged_userns=0"));
    }

    // ─── lamp ──────────────────────────────────────────────────────────────────────────────

    static LampProblem lampForbiddenPath(Path requested, String why) {
        return error(LAMP_FORBIDDEN_PATH, "Refusing to use a system or home directory as a lamp",
                requested + " " + why,
                "a lamp owns the directory it lives in: oillamp writes its state into it, gives part "
              + "of it to the sandbox's infra user, and mounts another part into the sandbox as the "
              + "agent's home; a system directory, or your home directory itself, holds far more "
              + "than one lamp and is no place for that")
            .withEvidence(new Evidence.Value("requested path", requested.toString()))
            .withFix(Fix.of("choose a dedicated directory, for example ~/lamps/my-feature"));
    }

    /// A path podman cannot mount. `--volume` separates the host path, the container path and
    /// the options with colons, so a colon inside the host path would be read as one of them.
    static LampProblem lampInvalidPath(Path requested, String why) {
        return error(LAMP_INVALID_PATH, "This directory cannot hold a lamp",
                requested + " " + why,
                "parts of the lamp are mounted into the sandbox with `podman run --volume "
              + "HOST:CONTAINER`, which separates its parts with colons")
            .withEvidence(new Evidence.Value("requested path", requested.toString()))
            .withFix(Fix.of("choose a directory whose path has no colon in it"));
    }

    static LampProblem lampNotEmpty(Path root, Tuple<String> sampleEntries) {
        return error(LAMP_NOT_EMPTY, "Directory is not empty and not a lamp",
                root + " already contains files, but no .oillamp/lamp.json",
                "oillamp will not scatter lamp state over a directory you are using for something else")
            .withEvidence(new Evidence.Value("found", String.join(", ", sampleEntries)))
            .withFix(Fix.of("pick an empty or non-existent directory"))
            .withFix(Fix.run("or initialise this one anyway, if you are sure",
                             "oillamp at " + root + " --init"));
    }

    static LampProblem lampNewerSchema(Path root, int found, int supported) {
        return error(LAMP_NEWER_SCHEMA, "Lamp created by a newer oillamp",
                "the lamp declares schema version " + found + ", this build understands " + supported,
                "a newer layout may hold state this version would misread or destroy")
            .withEvidence(new Evidence.File(root.resolve(".oillamp/lamp.json"), "schemaVersion=" + found))
            .withFix(Fix.of("upgrade oillamp to a version that understands this lamp"));
    }

    static LampProblem lampBadFilesystem(Path root, String fsType) {
        return error(LAMP_BAD_FILESYSTEM, "Lamp is on a filesystem without Unix socket support",
                root + " is on a " + fsType + " filesystem",
                "the sandbox talks to the host only through Unix domain sockets inside the lamp; "
              + "network and FAT-style filesystems cannot host them")
            .withEvidence(new Evidence.Value("filesystem type", fsType))
            .withFix(Fix.of("put the lamp on a local filesystem, for example under your home directory"));
    }

    static LampProblem lampNotWritable(Path root, String reason) {
        return error(LAMP_NOT_WRITABLE, "Cannot write to the lamp directory",
                reason,
                "oillamp stores the lamp's identity, keys, logs and recordings there")
            .withEvidence(new Evidence.File(root, reason));
    }

    static LampProblem workspaceSource(Path source, String reason) {
        return error(WORKSPACE_SOURCE, "Cannot mount the host workspace",
                source + ": " + reason, "the host directory will be shared with the sandbox as ~/workspace")
            .withFix(Fix.of("choose an existing, accessible host directory with --mount-workspace-to"));
    }

    static LampProblem workspaceMountPoint(Path local, String reason) {
        return error(WORKSPACE_MOUNT_POINT, "Cannot mount over the lamp's local workspace",
                local + ": " + reason, "the workspace mount would hide what is at this path")
            .withFix(Fix.of("move the contents out of " + local + " before retrying"));
    }

    static LampProblem lampSocketDirReplaced(Path directory, String pointsTo) {
        return error(LAMP_TAMPERED, "A socket directory of this lamp was replaced by a link",
                directory + " should be a directory oillamp made, but it is a symbolic link to "
              + pointsTo,
                "this directory is attached to the sandbox and handed to its infrastructure user; "
              + "following the link would do both to " + pointsTo + ". oillamp never makes this "
              + "link, so it was most likely made from inside the sandbox by an older version "
              + "of oillamp that let the agent rearrange these directories")
            .withEvidence(new Evidence.File(directory, "symbolic link to " + pointsTo))
            .withFix(Fix.run("remove the link (this removes only the link, not what it points to), "
                           + "then run oillamp again, which recreates the directory",
                             "rm " + directory))
            .withFix(Fix.of("check " + pointsTo + " is as you expect, and look at what the agent "
                          + "in this lamp was doing"));
    }

    /// A file the session writes in the agent's home, or a directory on the way to it, is a
    /// symbolic link. A warning: the session goes on without the file.
    ///
    /// @param consequence what the session does without the file
    static LampProblem agentFileBehindALink(Path file, Path link, String consequence) {
        return warning(AGENT_FILE_LINKED, "A file in the agent's home was not written, because of a link",
                "oillamp did not write " + file + ": " + link + " is a symbolic link. " + consequence,
                "the agent can change anything in its home, and runs as you on this machine. Had "
              + "oillamp followed the link, the agent could have had it write wherever the link "
              + "points, outside the sandbox. oillamp never makes this link, so the agent, or "
              + "something it ran, most likely did")
            .withEvidence(new Evidence.File(link, "symbolic link"))
            .withFix(Fix.run("remove the link (this removes only the link, not what it points to); "
                           + "the next session writes the file again", "rm " + link))
            .withFix(Fix.of("look at what the agent in this lamp was doing"));
    }

    /// A file the session writes in the agent's home could not be written, or its old content
    /// could not be kept. A warning: the session goes on without it.
    ///
    /// @param consequence what the session does without the file
    static LampProblem agentFileNotWritten(Path file, String why, String consequence) {
        return warning(AGENT_FILE_NOT_WRITTEN, "A file in the agent's home was not written",
                "oillamp did not write " + file + ": " + why + ". " + consequence,
                "the file is the agent's, so oillamp leaves it as it is rather than replace what "
              + "someone wrote there")
            .withEvidence(new Evidence.Value("reason", why))
            .withFix(Fix.of("correct or remove " + file + "; the next session writes it again"));
    }

    /// A `[[skills]]` repository could not be pulled. A warning: the session goes on.
    ///
    /// @param keptCommit the commit of the copy pulled earlier, which is used instead, or `""`
    static LampProblem skillsNotPulled(SkillSource source, String keptCommit, Evidence evidence) {
        return warning(SKILLS_NOT_PULLED, "The skills of a repository were not pulled",
                "git could not pull " + (source.ref().isEmpty() ? "" : "'" + source.ref() + "' from ") + source.pullFrom()
              + (keptCommit.isEmpty() ? "; the session has no skills from it"
                 : "; the session uses the skills pulled earlier, at commit " + keptCommit),
                "a session is worth having without the newest skills, and git is never let ask for a "
              + "password or passphrase while a session starts")
            .withEvidence(evidence)
            .withFix(Fix.run("see whether you can reach the repository", "git ls-remote " + source.pullFrom()))
            .withFix(Fix.of("if your ssh key has a passphrase, load it with `ssh-add` first"));
    }

    /// The folder a `[[skills]]` entry names could not be read. A warning: the session goes on.
    static LampProblem skillsFolderNotRead(Path folder, String why) {
        return warning(SKILLS_NOT_PULLED, "The skills of a folder were not copied",
                "oillamp could not read " + folder + ": " + why + "; the session may lack skills from it",
                "a session is worth having without them")
            .withEvidence(new Evidence.Value("reason", why))
            .withFix(Fix.of("correct `pull_from` under `[[skills]]`, or make the folder readable"));
    }

    /// An `include` of a `[[skills]]` entry chose nothing.
    static LampProblem skillsNotFound(SkillSource source, Tuple<String> patterns, Tuple<String> found) {
        return warning(SKILLS_NOT_FOUND, "There is no such skill",
                source.pullFrom() + " has no skill that matches " + String.join(", ", patterns) + "; it has "
              + (found.isEmpty() ? "no skills at all" : String.join(", ", found)),
                "a skill is a directory with a SKILL.md, and goes by the directory's name")
            .withFix(Fix.of("correct `include` under `[[skills]]` in oillamp.toml"));
    }

    static LampProblem skillsNotWritten(Path directory, String why) {
        return warning(SKILLS_NOT_WRITTEN, "Pulled skills could not be stored",
                "oillamp could not write " + directory + ": " + why + "; the session may lack skills",
                "the pulled skills are kept in the lamp, where the sandbox reads them")
            .withEvidence(new Evidence.Value("reason", why));
    }

    static LampProblem lockBusy(Path root, long supervisorPid, String startedAt) {
        return new LampProblem(LOCK_BUSY, Severity.ERROR, "Lamp is already running",
                "a session started at " + startedAt + " holds " + root + " (supervisor pid " + supervisorPid + ")",
                "one lamp runs at most one sandbox, so two sessions cannot fight over the same agent "
              + "home, the same container name and the same sockets",
                Tuple.of(Evidence.class,
                        new Evidence.Value("supervisor pid", Long.toString(supervisorPid)),
                        new Evidence.Value("session started", startedAt)),
                Tuple.of(Fix.class,
                        Fix.run("watch that session's desktop", "oillamp view " + root),
                        Fix.run("open another shell in it", "oillamp shell " + root),
                        Fix.run("shut it down", "oillamp stop " + root)),
                Optional.empty());
    }

    /// The lamp's lock is held, but no session says that it holds it: it is a session that has
    /// not opened yet, or one that has closed and is saving the lamp, or another oillamp command
    /// that changes the lamp, such as `oillamp save`. Each lets go of the lamp once it is done.
    /// Unlike [#lockBusy], there is no session here to watch, join or stop.
    ///
    /// @param sessionMeta the lamp's `session.json`, which is not there, or could not be read
    static LampProblem lockBusyWithoutSession(Path root, Path sessionMeta) {
        return new LampProblem(LOCK_BUSY, Severity.ERROR, "Lamp is busy",
                "something else is using " + root + " right now: a session that is starting or ending "
              + "there, or another oillamp command, such as a save",
                "one lamp runs at most one sandbox, and the lamp may not change underneath whatever "
              + "is using it",
                Tuple.of(Evidence.class, new Evidence.File(sessionMeta, "not there, or unreadable, so no session can be named")),
                Tuple.of(Fix.class, Fix.of("wait until it is done, then try again; a first start that builds "
                                         + "the sandbox image can take many minutes")),
                Optional.empty());
    }

    /// `oillamp remove` asked to delete a lamp that is in use.
    ///
    /// Deleting the agent's home under a running container would leave the session using
    /// directories that no longer exist, and a container with no lamp left to stop it with.
    static LampProblem lampStillRunning(Path root, String what) {
        return new LampProblem(LAMP_STILL_RUNNING, Severity.ERROR, "That lamp is in use",
                what,
                "removing a lamp deletes the agent's home, and doing that under a running "
              + "container would leave the session working in directories that no longer exist",
                Tuple.of(Evidence.class, new Evidence.File(root, "the lamp being removed")),
                Tuple.of(Fix.class,
                        Fix.run("shut the session down first", "oillamp stop " + root),
                        Fix.run("then remove it", "oillamp remove " + root + " --yes")),
                Optional.empty());
    }

    /// Part of a lamp survived `oillamp remove`.
    ///
    /// The infra sockets and recordings belong to the infra user, which this user can only delete
    /// through podman's user namespace. `remove` does that, so reaching this means podman was
    /// missing or refused.
    static LampProblem lampNotRemoved(Path path, String why) {
        return error(LAMP_NOT_REMOVED, "Part of the lamp could not be removed",
                path + " is still there: " + why,
                "some of a lamp is owned by the sandbox's own users, which is what stops the "
              + "agent tampering with its recording — and what stops a plain `rm -rf` here")
            .withEvidence(new Evidence.File(path, "could not be deleted"))
            .withFix(Fix.run("delete it from inside podman's user namespace",
                    "podman unshare rm -rf " + path));
    }

    /// `oillamp recordings --open` named a session with no recording.
    ///
    /// Lists the sessions that do have recordings, since the usual cause is a mistyped id.
    static LampProblem noSuchRecording(String session, Path lamp, Path directory,
                                          Tuple<RecordingFile> existing) {
        Tuple<String> ids = Tuple.of(String.class);
        for (RecordingFile file : existing)
            if (file.session().isPresent()) ids = ids.add(file.session().get().value());
        return error(NO_SUCH_RECORDING, "No recording of that session",
                "there is no recording of session '" + session + "' in " + directory,
                ids.isEmpty()
                        ? "this lamp has no recordings at all — recording is off unless "
                        + "`recording.enabled = true` is set in oillamp.toml"
                        : "the sessions that were recorded are: " + String.join(", ", ids))
            .withFix(Fix.run("see the ones that are there", "oillamp recordings " + lamp));
    }

    /// The desktop would not open a recording.
    ///
    /// oillamp hands the file to `xdg-open`, so this usually means no program is set up to
    /// open `.mkv` files, or there is no desktop.
    static LampProblem recordingNotOpened(Path file, String why) {
        return error(RECORDING_NOT_OPENED, "That recording could not be opened",
                why,
                "oillamp asks the desktop to open the file rather than choosing a video player "
              + "for you, so this is the desktop saying it has nothing for a .mkv")
            .withEvidence(new Evidence.File(file, "the recording"))
            .withFix(Fix.run("play it with whatever you have", "ffplay " + file))
            .withFix(Fix.of("or open " + file + " from your file manager"));
    }

    static LampProblem lockRecovered(Path root, String what) {
        return new LampProblem(LOCK_RECOVERED, Severity.WARNING, "Cleaned up after a previous crashed session",
                what,
                "a supervisor died without running its shutdown sequence; oillamp removed the "
              + "leftovers so this run can start cleanly",
                Tuple.of(Evidence.class, new Evidence.File(root, "stale session state")),
                Tuple.of(Fix.class),
                Optional.empty());
    }

    // ─── history ───────────────────────────────────────────────────────────────────────────

    /// `oillamp history <dir> restore` named a snapshot that is not there, or not only one.
    static LampProblem noSuchSnapshot(String given, Path lamp, String why) {
        return error(NO_SUCH_SNAPSHOT, "No such snapshot",
                "'" + given + "' does not name one snapshot of " + lamp + ": " + why,
                "a restore replaces the agent's home, so oillamp only does it for a snapshot "
              + "it is sure you meant")
            .withFix(Fix.run("see this lamp's snapshots", "oillamp history " + lamp));
    }

    /// The history could not be read: a file in it is missing or not what oillamp wrote.
    static LampProblem historyDamaged(Path history, String detail) {
        return error(HISTORY_DAMAGED, "The lamp's history cannot be read",
                detail,
                "without it oillamp cannot list or restore snapshots; the agent's home itself "
              + "is untouched")
            .withEvidence(new Evidence.File(history, "the history, a git repository"))
            .withFix(Fix.run("ask git what is wrong with it", "git --git-dir=" + history + " fsck"))
            .withFix(Fix.of("oillamp reads only the files it writes itself, one per object. "
                          + "`git gc` or `git repack` packs them into one file, which oillamp "
                          + "cannot read; never run either on this repository"));
    }

    /// A save stopped part of the way. Nothing it wrote counts until the last step, so the
    /// history is as it was before.
    static LampProblem saveFailed(Path lamp, String reason) {
        return error(SAVE_FAILED, "The lamp could not be saved",
                reason,
                "no snapshot was made, so the lamp's state right now cannot be restored later; "
              + "the history holds what it held before")
            .withEvidence(new Evidence.File(lamp, "the lamp"))
            .withFix(Fix.run("try again once the cause is fixed", "oillamp history " + lamp + " save"));
    }

    /// Maintenance can fail after a successful save or after publishing a history boundary.
    static LampProblem historyPruningFailed(Path lamp, String reason) {
        return asWarning(error(SAVE_FAILED, "History cleanup did not finish", reason,
                "saved states remain available within the published history boundaries; unused objects may still occupy disk space")
                .withFix(Fix.run("retry cleanup once the cause is fixed", "oillamp history " + lamp + " prune --yes")));
    }

    /// A save made its snapshot, but had to leave some files out.
    static LampProblem filesNotSaved(Path lamp, Tuple<String> skipped) {
        int shown = Math.min(skipped.size(), 10);
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < shown; i++) list.append(i == 0 ? "" : "\n").append(skipped.get(i));
        if (skipped.size() > shown) list.append("\n… and ").append(skipped.size() - shown).append(" more");
        return warning(FILES_NOT_SAVED, "Some files were left out of the snapshot",
                skipped.size() + " file(s) in " + lamp + " could not be read, or kept changing "
              + "while they were read",
                "restoring this snapshot will bring back everything else, but not these")
            .withEvidence(new Evidence.Excerpt("left out", list.toString()))
            .withFix(Fix.of("a file the agent made unreadable (`chmod 000`) can be made readable "
                          + "again with `chmod u+r`; a file that kept changing is usually a log or "
                          + "a database of a program that was running"));
    }

    /// `oillamp history <dir> restore`, `switch` or `reset` on a lamp whose session is running.
    ///
    /// @param action what was refused, as a person would say it: `restore`, `switch` or `reset`
    static LampProblem restoreWhileRunning(Path lamp, String action) {
        return error(RESTORE_WHILE_RUNNING, "Stop the session before you " + action,
                "a session is running on " + lamp,
                "a " + action + " rewrites the agent's home, and programs in the sandbox would go on "
              + "working in files that were replaced under them")
            .withFix(Fix.run("shut the session down", "oillamp stop " + lamp))
            .withFix(Fix.of("then run the " + action + " again"));
    }

    /// A switch to another branch stopped part of the way. The lamp is still on `branch`, whose
    /// newest snapshot, the safety save, holds it as it was.
    static LampProblem switchFailed(Path lamp, String reason, String branch, String safetySnapshot) {
        return error(RESTORE_FAILED, "The switch did not finish",
                reason,
                "the agent's home is now partly switched, and the lamp is still on the branch " + branch
              + "; oillamp saved it there just before, as snapshot " + safetySnapshot)
            .withEvidence(new Evidence.File(lamp, "the lamp"))
            .withFix(Fix.run("put it back as it was before the switch",
                    "oillamp history " + lamp + " restore " + safetySnapshot));
    }

    /// A reset stopped part of the way. The branch was not moved yet, so it still ends at the
    /// snapshot it ended at; what had not been saved may be lost.
    static LampProblem resetFailed(Path lamp, String reason, String branch, String newestSnapshot) {
        return error(RESTORE_FAILED, "The reset did not finish",
                reason,
                "the agent's home is now partly reset, and the branch " + branch + " still ends at "
              + newestSnapshot + ", where it ended before")
            .withEvidence(new Evidence.File(lamp, "the lamp"))
            .withFix(Fix.run("put the lamp back as that snapshot holds it",
                    "oillamp history " + lamp + " reset " + newestSnapshot + " --yes"));
    }

    /// `restore` or `reset` named a snapshot that only other branches hold. Both stay on the
    /// current branch; the way to another branch's past is a branch of its own.
    ///
    /// @param holders the branches the snapshot is on
    static LampProblem notOnThisBranch(LampSave snapshot, String current, Tuple<String> holders,
                                       Path lamp, String action) {
        return error(NOT_ON_THIS_BRANCH, "The snapshot is on another branch",
                "the snapshot " + snapshot.shortId() + " is on " + (holders.size() == 1 ? "the branch " : "the branches ")
              + holders.join(", ")
              + ", not on " + current + ", the branch the lamp is on",
                "a " + action + " goes back only along the branch the lamp is on, so that it never "
              + "puts another branch's state on top of this one's")
            .withFix(Fix.run("start a branch at that snapshot",
                    "oillamp history " + lamp + " branch <name> " + snapshot.shortId()))
            .withFix(Fix.run("and switch the lamp to it", "oillamp history " + lamp + " switch <name>"));
    }

    /// `switch` or `branch --delete` named a branch the history does not have.
    static LampProblem noSuchBranch(String name, Path lamp, Tuple<String> branches) {
        return error(NO_SUCH_BRANCH, "No such branch",
                "the history of " + lamp + " has no branch called '" + name + "'"
              + (branches.isEmpty() ? "" : "; it has " + branches.join(", ")),
                "oillamp only switches to, or deletes, a branch that is there")
            .withFix(Fix.run("see this lamp's branches", "oillamp history " + lamp + " branches"));
    }

    /// `branch <name>` named a branch that is there already.
    static LampProblem branchExists(String name, Path lamp) {
        return error(BRANCH_EXISTS, "That branch is there already",
                "the history of " + lamp + " already has a branch called '" + name + "'",
                "starting it again would move it, and its snapshots would no longer be on it")
            .withFix(Fix.of("give the new branch another name"))
            .withFix(Fix.run("or switch to the one there is", "oillamp history " + lamp + " switch " + name));
    }

    /// `branch --delete` named the branch the lamp is on.
    static LampProblem branchIsCurrent(String name, Path lamp) {
        return error(BRANCH_IS_CURRENT, "The lamp is on that branch",
                "'" + name + "' is the branch the lamp is on, so it cannot be deleted",
                "every save goes to the branch the lamp is on, so the lamp always needs that one")
            .withFix(Fix.run("switch the lamp to another branch first", "oillamp history " + lamp + " switch <name>"));
    }

    /// `branch <name>` without a snapshot, in a lamp that has never been saved.
    static LampProblem nothingToBranchFrom(String name, String current, Path lamp) {
        return error(NO_SUCH_SNAPSHOT, "No snapshot to start the branch at",
                "the branch " + current + " of " + lamp + " has no snapshot yet, so the branch '" + name
              + "' has nowhere to start",
                "a branch starts at a snapshot, and the lamp has never been saved")
            .withFix(Fix.run("save the lamp first", "oillamp history " + lamp + " save"));
    }

    /// A restore stopped part of the way. The safety save before it holds the lamp as it was.
    static LampProblem restoreFailed(Path lamp, String reason, String safetySnapshot) {
        return error(RESTORE_FAILED, "The restore did not finish",
                reason,
                "the agent's home is now partly restored; oillamp saved it just before it began, "
              + "as snapshot " + safetySnapshot)
            .withEvidence(new Evidence.File(lamp, "the lamp"))
            .withFix(Fix.run("put it back as it was before the restore",
                    "oillamp history " + lamp + " restore " + safetySnapshot));
    }

    /// Another save or restore held the history for longer than oillamp waited.
    static LampProblem historyBusy(Path lamp, Duration waited) {
        return error(HISTORY_BUSY, "Another save is still running",
                "another oillamp process has been saving or restoring " + lamp + " for over "
              + waited.toSeconds() + " seconds",
                "two saves writing the history at once could each lose what the other wrote, "
              + "so oillamp waits for the first to finish")
            .withFix(Fix.of("wait for it and try again; the first save of a large home can take "
                          + "several minutes"));
    }

    // ─── the schedule and its runs ─────────────────────────────────────────────────────────

    /// A job was not added or changed: its time could not be read, or it breaks one of the
    /// rules, such as the agent's limit on jobs. Said the same way to the user and to the agent.
    static LampProblem scheduleRefused(String why) {
        return error(SCHEDULE_REFUSED, "The schedule was not changed",
                why,
                "the schedule is as it was before");
    }

    /// The file that holds a lamp's schedule could not be read or written.
    static LampProblem scheduleDamaged(Path file, String reason) {
        return error(SCHEDULE_DAMAGED, "The schedule cannot be read",
                reason,
                "no job can run or be changed until oillamp can read the schedule again")
            .withEvidence(new Evidence.File(file, "the schedule"))
            .withFix(Fix.of("if the file was edited by hand, undo that edit; if it is beyond repair, "
                          + "move it aside, and oillamp starts an empty schedule"));
    }

    static LampProblem noSuchJob(String id, Path lamp) {
        return error(NO_SUCH_JOB, "There is no such job",
                "the schedule of " + lamp + " has no job called '" + id + "'",
                "nothing was changed")
            .withFix(Fix.run("see the jobs there are", "oillamp agent " + lamp + " schedule"));
    }

    /// Jobs are on the schedule, but `schedule.enabled` is off and no session started with
    /// `--enable-scheduling` runs, so none of them will run.
    static LampProblem scheduleOff(Path config) {
        return warning(SCHEDULE_OFF, "The schedule is switched off",
                "`schedule.enabled` is not true in " + config,
                "jobs stay on the schedule, but none of them runs")
            .withEvidence(new Evidence.File(config, "the lamp's configuration"))
            .withFix(Fix.of("start the session with `oillamp at " + config.getParent() + " --enable-scheduling`, or set "
                          + "`enabled = true` under [schedule] in " + config));
    }

    /// pi does not offer the model the session was given under that name, but offers the same
    /// model under another, which the session uses from now on: Eden AI names a model by its
    /// endpoint, such as `mistral/mistral-small-latest`, and by the name provider routing takes,
    /// such as `mistral-small-latest`, and pi and the program that chose the model may use either.
    static LampProblem modelNamedOtherwise(String wanted, String piName, Path lamp) {
        return warning(MODEL_NAMED_OTHERWISE, "pi knows the model " + wanted + " as " + piName,
                "pi does not offer a model named " + wanted + ", but offers the same model as " + piName
              + "; the model service names each model in more than one way, and pi uses another than the one chosen",
                "every run of this session is answered by " + piName
              + (piName.contains("/") ? "" : ", and the service routes that name to any provider that serves the model"))
            .withFix(Fix.of("choose " + piName + " as the model, such as in Genies' settings, so that this is not needed"))
            .withFix(Fix.run("or on the command line", "oillamp agent " + lamp + " model " + piName));
    }

    /// The agent could not be woken for a run, or stopped answering in the middle of one.
    static LampProblem runFailed(String run, String reason) {
        return warning(RUN_FAILED, "The agent could not do " + run,
                reason,
                "the run ended without the agent finishing it; the next run starts the agent again")
            .withFix(Fix.of("check that pi works in the sandbox: run `pi` in the lamp's shell"));
    }

    /// The file that lists the runs of the agent's own jobs could not be written, so a run that
    /// leaves no snapshot does not count against `schedule.max_agent_runs_per_day`.
    static LampProblem agentRunsNotListed(Path file, String why) {
        return warning(AGENT_RUNS_NOT_LISTED, "The agent's runs cannot be counted",
                "oillamp could not write to " + file + ": " + why,
                "a run of the agent's own jobs counts against `schedule.max_agent_runs_per_day` only "
              + "where a snapshot of the lamp was saved after it")
            .withEvidence(new Evidence.Value("reason", why))
            .withFix(Fix.of("make room on the disk, or make " + file.getParent() + " writable for you"));
    }

    // ─── conversations ─────────────────────────────────────────────────────────────────────

    /// A conversation, or an entry in one, that is not there, or a name that fits several.
    /// A question was given a conversation head that no longer describes its conversation.
    ///
    /// @param why what changed since the head was read
    static LampProblem conversationMovedOn(String conversation, String why) {
        return error(CONVERSATION_MOVED_ON, "The conversation is no longer where the question expected it",
                "the question was to continue conversation " + conversation + " from a head that is out of date: " + why,
                "the question was not asked, so that nothing another client added is overwritten")
            .withFix(Fix.of("read the conversation's head again with `Lamp.conversationHead`, and decide what to ask "
                    + "from there, or start a branch at the old head with `LampPrompt.forkFrom`"));
    }

    static LampProblem messageIdTaken(String conversation, dev.cli.LampId.Message messageId) {
        return error(MESSAGE_ID_TAKEN, "The conversation already has a message with that id",
                "conversation " + conversation + " already has a message with the id '" + messageId + "', on one of its branches",
                "the question was not asked, as two messages with one id could not be told apart")
            .withFix(Fix.of("give the question an id that is new to the conversation, or none, and Lamp chooses one"));
    }

    static LampProblem conversationKeyTaken(String key, String conversation) {
        return error(CONVERSATION_KEY_TAKEN, "Another conversation has that key",
                "the key '" + key + "' already names conversation " + conversation,
                "the question was not asked, as one key names one conversation")
            .withFix(Fix.of("continue that conversation, which `Lamp.conversationWithKey` finds, or choose another key"));
    }

    static LampProblem noToolCallWaiting(dev.cli.LampId.ToolCall toolCallId, String why) {
        return error(NO_TOOL_CALL_WAITING, "No tool call waits for that answer",
                "the agent does not wait for an answer to the tool call '" + toolCallId + "': " + why,
                "the answer was not given to the agent")
            .withFix(Fix.of("`Lamp.agentStatus().current()` names the call the agent waits for, if any"));
    }

    static LampProblem clientToolNameTaken(String name) {
        return error(CLIENT_TOOL_NAME_TAKEN, "The agent has a tool of that name already",
                "the client offered a tool called '" + name + "', which is the name of one of the agent's own tools",
                "the question was not asked, as the agent could not tell the two tools apart")
            .withFix(Fix.of("give the client's tool another name"));
    }

    static LampProblem fileNotTaken(String name, String why) {
        return error(FILE_NOT_TAKEN, "A file could not be given to the agent",
                "the file '" + name + "' that goes with the message could not be copied into the agent's home: " + why,
                "the question was not asked, as the agent would miss the file")
            .withFix(Fix.of("attach a plain file of at most 64 MiB that you can read, or ask without it"));
    }

    static LampProblem historyVersionNotWritten(Path file, String reason) {
        return new LampProblem(CONVERSATION_MOVED_ON, Severity.WARNING, "A conversation head read before this change may still be taken",
                file + " could not be written: " + reason,
                "a program holding a conversation head from before this change is not told that it is out of date",
                Tuple.of(Evidence.class), Tuple.of(Fix.class), Optional.empty());
    }

    static LampProblem noSuchConversation(String which, Path lamp) {
        return error(NO_SUCH_CONVERSATION, "There is no such conversation",
                "the agent in " + lamp + " has no conversation, or no entry, that '" + which + "' names on its own",
                "nothing was asked or changed")
            .withFix(Fix.run("see the conversations, and name one by at least the start of its id",
                    "oillamp agent " + lamp + " conversations"));
    }

    // ─── configuration ─────────────────────────────────────────────────────────────────────

    static LampProblem configUnparseable(Path file, String detail) {
        return error(CONFIG_UNPARSEABLE, "Config file cannot be parsed (TOML syntax)",
                detail,
                "oillamp cannot tell what policy you intended, and guessing would be worse than stopping")
            .withEvidence(new Evidence.File(file, detail));
    }

    static LampProblem configUnknownKey(Path file, String keyPath, String didYouMean) {
        return error(CONFIG_UNKNOWN_KEY, "Unknown config key",
                "'" + keyPath + "' is not a key oillamp knows",
                "a typo in a key name would otherwise be silently ignored — and a silently ignored "
              + "network rule is a hole in the sandbox")
            .withEvidence(new Evidence.Config(file, keyPath, "", didYouMean));
    }

    static LampProblem configWrongType(Path file, String keyPath, String value, String expected) {
        return error(CONFIG_WRONG_TYPE, "Wrong config value type",
                "'" + keyPath + "' is " + value + ", which is not " + expected,
                "oillamp binds configuration to typed values so the rest of the program cannot "
              + "misinterpret it later")
            .withEvidence(new Evidence.Config(file, keyPath, value, expected));
    }

    /// A built-in default port of `web.ports` is not published, because a forward of the lamp
    /// uses that port. The lamp did not ask for it, so this is a warning, and the lamp starts.
    static LampProblem webDefaultLeftOut(LampTomlConfig.Web.Port port, Forward forward) {
        return warning(CONFIG_DEFAULT_LEFT_OUT, "A built-in web port is not published",
                "'" + port.name() + "' on port " + port.port() + " is published by default, but the forward '"
              + forward.name() + "' uses port " + port.port() + ", so it is left out",
                "publishing a forward's port would hand its target to your browser; this lamp's file does "
              + "not list web ports, so oillamp leaves the default out rather than refuse to start")
            .withEvidence(new Evidence.Value("forward", forward.name() + " on port " + forward.port()))
            .withFix(Fix.of("to publish it on another port, add `[web]` with `ports = { " + port.name()
                    + " = <port> }`, and start it there; or set `publish = \"off\"` to say you want none"));
    }

    static LampProblem configInvalidValue(Path file, String keyPath, String value, String expected) {
        return error(CONFIG_INVALID_VALUE, "Invalid config value",
                "'" + keyPath + "' is " + value + ", but " + expected,
                "the value parses but cannot work; catching it now beats a confusing failure "
              + "halfway through starting a session")
            .withEvidence(new Evidence.Config(file, keyPath, value, expected));
    }

    // ─── misc ──────────────────────────────────────────────────────────────────────────────

    static LampProblem noTerminal(Tuple<String> supported) {
        return error(TERM_NONE_FOUND, "No supported terminal emulator found",
                "none of the known terminal emulators is on PATH",
                "oillamp opens your shell into the sandbox in a terminal window; without one there "
              + "is nowhere to put it")
            .withEvidence(new Evidence.Value("looked for", String.join(", ", supported)))
            .withFix(Fix.run("install one", "sudo apt-get install -y ptyxis"))
            .withFix(Fix.of("or point oillamp at yours with terminal.command in oillamp.toml"));
    }

    static LampProblem socketPathTooLong(Path path, int limit) {
        return error(NET_SOCKET_PATH_LONG, "Socket path too long",
                path + " is " + path.toString().getBytes(StandardCharsets.UTF_8).length
                        + " bytes, the kernel limit is " + limit,
                "Unix socket paths are capped by the kernel; oillamp routes them through a short "
              + "directory under XDG_RUNTIME_DIR for exactly this reason")
            .withFix(Fix.of("make sure XDG_RUNTIME_DIR is set to a short path such as /run/user/1000"));
    }

    static LampProblem cannotListen(Path socket, String reason) {
        return error(NET_CANNOT_LISTEN, "Cannot listen on a socket",
                "oillamp could not bind " + socket + ": " + reason,
                "the terminal and the viewer reach the sandbox through these sockets; without "
              + "them there is no way into the session")
            .withEvidence(new Evidence.File(socket, reason))
            .withFix(Fix.of("check that $XDG_RUNTIME_DIR exists and belongs to you"))
            .withFix(Fix.run("clear anything a crashed session left behind", "rm -f " + socket));
    }

    /// A relay could not bind its TCP port on 127.0.0.1.
    static LampProblem cannotListenOnLoopback(int port, String label, String reason) {
        String address = "127.0.0.1:" + port;
        return error(NET_CANNOT_LISTEN, "Cannot listen on a port",
                "oillamp could not bind " + address + ": " + reason,
                "this port is how you reach " + label + "; without it there is no way to it")
            .withEvidence(new Evidence.Value("address", address))
            .withFix(Fix.of(port == 0
                    ? "check that nothing on this machine forbids listening on 127.0.0.1"
                    : "choose another port, or stop whatever already listens on " + address));
    }

    // ─── the windows of a session ──────────────────────────────────────────────────────────

    /// The terminal window was started but never connected.
    ///
    /// Without a timeout, the session would wait for a shell that is never coming. The cause is
    /// usually the terminal's arguments, so the fix suggests running the command by hand.
    static LampProblem terminalDidNotConnect(Duration waited) {
        return error(TERM_NO_CONNECT, "The terminal window did not connect",
                "the terminal was started but no shell reached the sandbox within "
                        + waited.toSeconds() + "s",
                "the session did not start the way it should, and would not in the next one "
              + "either; oillamp ends it rather than leave a sandbox running you have no shell in")
            .withFix(Fix.of("run the ssh command above by hand — its output says what ssh could not do"))
            .withFix(Fix.of("or name a terminal you know works with terminal.profile in oillamp.toml"));
    }

    /// The terminal emulator itself would not start, as opposed to starting and never connecting.
    static LampProblem terminalNotStarted(Tuple<String> argv, String reason, String output) {
        LampProblem problem = error(TERM_NOT_STARTED, "The terminal window could not be opened",
                "starting " + argv.first() + " failed: " + reason,
                "the terminal setting is most likely wrong, and would be wrong in every session, "
              + "so oillamp stops here and says so")
            .withEvidence(new Evidence.Command(argv, 127, output, Duration.ZERO))
            .withFix(Fix.of("check that " + argv.first() + " starts from this terminal"))
            .withFix(Fix.of("or name another one with terminal.profile in oillamp.toml"));
        return output.isBlank() ? problem : problem.withEvidence(
                new Evidence.Excerpt("what it printed", output));
    }

    /// Oillamp - GUI, the desktop app, would not start: the Java runtime oillamp runs on could not
    /// be started again.
    static LampProblem guiNotStarted(Tuple<String> argv, String reason) {
        return error(GENIES_NOT_STARTED, "Oillamp - GUI could not be started",
                "starting " + argv.first() + " failed: " + reason,
                "Oillamp - GUI runs on the same Java runtime as oillamp, which is running right now, so "
              + "most likely the runtime was moved or deleted while oillamp ran")
            .withEvidence(new Evidence.Command(argv, 127, "", Duration.ZERO))
            .withFix(Fix.of("run `oillamp gui` again"));
    }

    /// The viewer window closed straight after opening. A warning, not an error: the session still
    /// works, and the user can open another viewer with `oillamp view`.
    static LampProblem viewerDiedImmediately(Tuple<String> argv, int exitCode, String output) {
        return warning(VIEWER_DIED, "The viewer window closed immediately",
                argv.first() + " exited with code " + exitCode + " a moment after it was started",
                "the session is running and you can still reach it; you simply cannot see the "
              + "desktop until a viewer stays open")
            .withEvidence(new Evidence.Command(argv, exitCode, output, Duration.ZERO))
            .withFix(Fix.of("run the command above by hand to see what the viewer objects to"))
            .withFix(Fix.of("open another one with `oillamp view <dir>` once it is fixed"));
    }

    /// A second connection to the primary SSH socket, which belongs to the terminal window only.
    static LampProblem extraPrimaryRejected(Path socket) {
        return warning(SSH_PRIMARY_TAKEN, "A second connection to the session's own socket was refused",
                socket + " accepts one connection per session, and it is already in use",
                "that socket is kept for the shell window oillamp opens; "
              + "use `oillamp shell <dir>` for more shells")
            .withEvidence(new Evidence.File(socket, "the primary SSH relay"))
            .withFix(Fix.of("open extra shells with `oillamp shell <dir>`"));
    }

    // ─── reaching a running session ────────────────────────────────────────────────────────

    static LampProblem noSessionRunning(Path lamp, String command) {
        return error(SESSION_NOT_RUNNING, "No session is running for this lamp",
                "there is no supervisor listening for " + lamp,
                "`oillamp " + command + "` talks to a running session; there is nothing to talk to yet")
            .withFix(Fix.run("start one", "oillamp at " + lamp));
    }

    static LampProblem supervisorUnreachable(Path socket, String reason) {
        return error(SESSION_UNREACHABLE, "The running session did not answer",
                "its control socket " + socket + " is there but did not respond: " + reason,
                "the supervisor may have been killed without tidying up, which leaves the socket "
              + "file behind")
            .withFix(Fix.of("`oillamp stop <dir>` cleans up after a session that died this way"));
    }

    /// The session answered, but said no. It is alive, so nothing needs cleaning up.
    /// What the session says when it will not take or stop a run. The session answers with
    /// what happened only; the command that asked says it was refused.
    static LampProblem runRefused(String reason) {
        return error(SESSION_REFUSED, "The running session refused", reason, "nothing was asked or stopped");
    }

    static LampProblem sessionRefused(Path lamp, String command, String reason) {
        return error(SESSION_REFUSED, "The running session refused",
                "`oillamp " + command + "` was refused by the session on " + lamp + ": " + reason,
                "the session is running and answered, so there is nothing to clean up")
            .withFix(Fix.run("start a new session once this one has ended", "oillamp at " + lamp));
    }

    /// podman did not answer whether the sandbox is running. A warning: the session goes on, and
    /// the user is told once, not at every try.
    static LampProblem sandboxStateUnknown(String container, String reason) {
        return warning(SANDBOX_STATE_UNKNOWN, "podman did not say whether the sandbox is running",
                "`podman wait " + container + "` failed: " + reason,
                "oillamp waits with it for the sandbox to end, and tries again every two seconds; "
              + "until podman answers again, a sandbox that stops would not be noticed. The session carries on")
            .withFix(Fix.of("this is usually a busy podman, for example during an image build, and "
                          + "passes; if it does not, check `podman ps` in another terminal"));
    }

    static LampProblem sshKeygenFailed(Evidence.Command command) {
        return error(SSH_KEYGEN_FAILED, "Key generation failed",
                "ssh-keygen exited with code " + command.exitCode(),
                "the lamp needs its own key pair; oillamp never reuses your personal SSH keys for "
              + "the sandbox")
            .withEvidence(command);
    }

    // ─── the image and the sandbox ─────────────────────────────────────────────────────────

    /// The line the Containerfile prints, on a line of its own, when the lamp's
    /// `image.extra_setup_script` fails. Matched as a whole line: podman also repeats the `RUN`
    /// step's text in its output, which holds the two halves of this line but never the line.
    private static final Pattern SETUP_SCRIPT_FAILED =
            Pattern.compile("^oillamp: image\\.extra_setup_script failed with exit code (\\d+)$", Pattern.MULTILINE);

    static LampProblem podmanFailed(String what, int exitCode, String output) {
        Code code = what.contains("build") ? IMAGE_BUILD_FAILED : SANDBOX_START_FAILED;
        Matcher setupScript = SETUP_SCRIPT_FAILED.matcher(output);
        if (what.contains("build") && setupScript.find())
            return error(code, "The lamp's setup script failed while the image was built",
                    "`image.extra_setup_script` in the lamp's settings failed with exit code "
                        + setupScript.group(1),
                    "the image is built with the tools the lamp asks for, or not at all; "
                  + "the lamp's previous image, if it had one, is unchanged")
                .withEvidence(new Evidence.Value("last lines of its output", output))
                .withFix(Fix.of("the output above shows each command of the script as bash ran it, the "
                              + "failing one last; fix it, or remove it, in `image.extra_setup_script`"))
                .withFix(Fix.of("the script runs as root on Debian, without the package lists: "
                              + "run `apt-get update` before `apt-get install`"));
        return error(code,
                what.contains("build") ? "Could not build the sandbox image" : "Could not start the sandbox",
                what + " exited with code " + exitCode
                    + podmansOwnError(output).map(error -> ": " + error).orElse(""),
                what.contains("build")
                    ? "the sandbox runs from an image oillamp builds; without it there is nothing to start"
                    : "the sandbox is the container; if it will not start there is no session")
            .withEvidence(new Evidence.Value("last lines of its output", output))
            .withFix(Fix.of("the output above is podman's own — it usually names the cause exactly"))
            .withFix(Fix.run("check the machine is still able to run containers", "oillamp doctor"));
    }

    /// `what`, such as `podman run`, was still at work after `waited`, or was stopped before it was done.
    static LampProblem podmanTimedOut(String what, Duration waited) {
        boolean build = what.contains("build");
        return error(build ? IMAGE_BUILD_FAILED : SANDBOX_START_FAILED,
                build ? "Could not build the sandbox image" : "Could not start the sandbox",
                what + " was stopped after " + (waited.toMinutes() > 0 ? waited.toMinutes() + " min" : waited.toSeconds() + " s")
                    + ", before it was done",
                build
                    ? "the sandbox runs from an image oillamp builds; without it there is nothing to start"
                    : "the first start from a new image can first copy all of its files, which takes long on a slow or busy disk")
            .withFix(Fix.of(build ? "try again: podman keeps the steps it finished"
                                  : "try again when the computer is less busy"))
            .withFix(Fix.run("check the machine is still able to run containers", "oillamp doctor"));
    }

    /// The last line in which podman states its own error, such as `could not find pasta, the
    /// network namespace can't be configured`, so that the one line a program that starts oillamp
    /// shows of a problem says why. A build names the step it failed at first, as
    /// `building at STEP "RUN …": `, with the whole `RUN` command in it; that is left out, as the
    /// output shows the step above, in its last `STEP 7/22: RUN …` line.
    static Optional<String> podmansOwnError(String output) {
        Optional<String> step = lastLineAfter(output, Pattern.compile("^STEP \\d+/\\d+: "));
        return lastLineAfter(output, Pattern.compile("^Error: "))
                .map(error -> step.map(s -> "building at STEP \"" + s + "\": ")
                        .filter(error::startsWith)
                        .map(named -> error.substring(named.length()))
                        .orElse(error))
                .map(String::strip)
                .filter(error -> !error.isEmpty());
    }

    /// What follows `start` in the last line of `text` that begins with it.
    private static Optional<String> lastLineAfter(String text, Pattern start) {
        return text.lines()
                .map(start::matcher)
                .filter(Matcher::lookingAt)
                .reduce((earlier, later) -> later)
                .map(matcher -> matcher.replaceFirst(""));
    }

    /// The image a session starts from was built long ago. A warning: the image still works,
    /// but nothing in it, Firefox and openssh included, has had an update since.
    static LampProblem imageOld(Path lamp, String image, long days) {
        return warning(IMAGE_OLD, "The sandbox image is " + days + " days old",
                image + " was built " + days + " days ago, and nothing in it has been updated since",
                "Debian's security fixes, for Firefox and openssh among others, reach the sandbox "
              + "only when its image is built again")
            .withFix(Fix.run("build it again, from the newest Debian (takes as long as a first build)",
                    "oillamp update " + lamp + " --system"));
    }

    /// A new image was built, and podman has images of oillamp's that lamps may use without being in
    /// its record of which lamps use which, see [ImageBook]. A warning after every build until they
    /// are gone, since only the user knows which lamps still need them.
    static LampProblem imagesUnrecorded(Tuple<ImageTag> images) {
        String names = images.mapTo(String.class, ImageTag::value).join(" ");
        return warning(IMAGES_UNRECORDED, "Old sandbox images stay on disk",
                "oillamp does not know all the lamps that use " + images.size() + " of its images, so it does not "
              + "remove them: " + names,
                "each takes several GB. They were there before oillamp recorded which lamps use them: an older "
              + "oillamp built them, or the record was deleted")
            .withFix(Fix.run("see how much space images take", "podman system df"))
            .withFix(Fix.run("remove them (podman refuses an image a container still uses, and a lamp whose "
                    + "image is gone builds it again at its next start)", "podman rmi " + names))
            .withFix(Fix.of("or first start all the lamps you still use: after the next build, this lists only "
                    + "images that none of them uses"));
    }

    /// None of the lamps recorded for an image is where it was, see [ImageBook]. A warning after
    /// every build until that is settled. oillamp does not remove the image, since a lamp that was
    /// moved still needs it.
    ///
    /// @param notFound      the directories that have nothing of the lamp in them, or are gone
    /// @param deletedInPart the directories that have only remains of a lamp in them
    static LampProblem imageLampsNotFound(ImageTag image, Tuple<Path> notFound, Tuple<Path> deletedInPart) {
        LampProblem problem = warning(IMAGE_LAMPS_NOT_FOUND, "The lamps of a sandbox image are not found",
                "only the lamps that were in these directories used " + image + ", and they are not there now: "
              + notFound.addAll(deletedInPart).mapTo(String.class, Path::toString).join(", "),
                "oillamp cannot tell whether they still need the image, so it keeps it; it takes several GB");
        if (!deletedInPart.isEmpty())
            problem = problem.withFix(Fix.run("some files of a lamp are left; see what they are, and how to remove them",
                    "oillamp remove " + deletedInPart.mapTo(String.class, Path::toString).join(" ")));
        if (notFound.isEmpty()) return problem;
        return problem
            .withFix(Fix.of("if their disk is not attached, there is nothing to do"))
            .withFix(Fix.of("if you moved them, start them once where they are now: that corrects the record"))
            .withFix(Fix.run("if you deleted them, or moved them to another disk and have started them there "
                    + "since, remove the image", "podman rmi " + image));
    }

    /// podman failed to remove an image no lamp needs, for another reason than a container using it.
    static LampProblem imageNotRemoved(String image, int exitCode, String podmanSaid) {
        return warning(IMAGE_NOT_REMOVED, "An unused sandbox image could not be removed",
                "podman image rm " + image + " ended with exit code " + exitCode,
                "the image stays on disk; lamps work as usual, and the next start or update tries again")
            .withEvidence(new Evidence.Value("podman said", podmanSaid))
            .withFix(Fix.run("if it keeps failing, try it yourself", "podman rmi " + image));
    }

    /// The record of which lamps use which image cannot be read or written, see [ImageBook].
    static LampProblem imageRecordUnusable(Path file, String reason) {
        return imageRecordNotUsed(file, reason)
            .withFix(Fix.of("if a newer oillamp wrote it, use that one; if it is damaged, delete it: oillamp then "
                    + "starts a new one, and leaves it to you to remove the images there are now"));
    }

    /// Another process kept the record of which lamps use which image locked, see [ImageBook].
    static LampProblem imageRecordBusy(Path file, Path lockFile) {
        return imageRecordNotUsed(file, "another process kept " + lockFile + " locked; it may be an oillamp that "
                + "is removing images")
            .withFix(Fix.of("nothing to do: the next start or update tries again"));
    }

    private static LampProblem imageRecordNotUsed(Path file, String reason) {
        return warning(IMAGE_RECORD_UNUSABLE, "Unused sandbox images are not removed",
                "the record of which lamps use which image cannot be used: " + reason,
                "without it oillamp cannot tell which images are still needed, so it removes none now; "
              + "lamps work as usual")
            .withEvidence(new Evidence.File(file, "the record"));
    }

    /// The container exited while oillamp was waiting for it to become ready.
    ///
    /// Includes the last lines of the container's log, the only place the entrypoint explains
    /// why it stopped.
    static LampProblem sandboxDied(String container, String log) {
        return error(SANDBOX_DIED, "The sandbox stopped while starting up",
                "container " + container + " exited before it reported itself ready",
                "the desktop, the VNC server and the ssh listener all have to come up; the "
              + "entrypoint stops the sandbox rather than leave a half-working one")
            .withEvidence(new Evidence.Value("last lines of the sandbox log", log))
            .withFix(Fix.of("the log above is from inside the sandbox and names which part failed"));
    }

    /// Neither `podman stop` nor `podman rm -f` worked, so the container is still there.
    /// Not an internal error: it is a problem with podman or the machine, and the fix is a command.
    static LampProblem containerNotRemoved(String container, String stopError, String removeError) {
        return error(SANDBOX_NOT_REMOVED, "The sandbox container is still there",
                "neither stopping nor removing container " + container + " worked",
                "a container left behind keeps its memory and CPU reservations, and the next "
              + "session on this lamp will find the name taken")
            .withEvidence(new Evidence.Value("podman stop",
                    stopError.isBlank() ? "(no output)" : stopError))
            .withEvidence(new Evidence.Value("podman rm -f",
                    removeError.isBlank() ? "(no output)" : removeError))
            .withFix(Fix.run("remove it by hand", "podman rm -f " + container))
            .withFix(Fix.run("if that fails, podman itself may be wedged",
                             "podman system migrate"));
    }

    static LampProblem sandboxNotReady(String container, Duration waited, String log) {
        return error(SANDBOX_NOT_READY, "The sandbox did not become ready in time",
                "container " + container + " was still starting after " + waited.toSeconds() + "s",
                "oillamp waits for the sandbox to say it is ready rather than guessing, so that a "
              + "session never starts against a desktop that is not there yet")
            .withEvidence(new Evidence.Value("last lines of the sandbox log", log))
            .withFix(Fix.of("if the log shows it was still working, the machine may just be slow; "
                          + "run oillamp again, since a second start is usually faster"))
            .withFix(Fix.run("stop the container that is still running", "podman rm -f " + container));
    }

    /// The sandbox said it was ready, but one of its sockets refuses connections.
    ///
    /// A server can die after `ready.json` is written, or fail to start and leave the
    /// previous session's socket file in place. Either way the sandbox looks healthy until
    /// something connects, which is why oillamp connects before saying the session is ready.
    static LampProblem sandboxEndpointDead(String what, Path socket,
                                              String container, String log) {
        return error(SANDBOX_ENDPOINT_DEAD, "The sandbox is not answering on " + what,
                socket + " refused the connection, although the sandbox reported itself ready",
                "oillamp connects to every socket it is about to hand you, so that a session it "
              + "calls ready is one you can actually reach")
            .withEvidence(new Evidence.Value("socket", socket.toString()))
            .withEvidence(new Evidence.Value("last lines of the sandbox log", log))
            // Only point at the log when it has something in it.
            .withFix(hasContent(log)
                    ? Fix.of("the log above is from inside the sandbox and names the process that failed")
                    : Fix.of("the sandbox logged nothing, so it stopped before it could report a "
                           + "reason — an image that no longer matches its tag is the usual cause"))
            .withFix(Fix.of("starting the session again clears anything an earlier one left behind"))
            .withFix(Fix.run("stop the container that is still running", "podman rm -f " + container));
    }

    /// Whether a captured log holds anything a reader could act on.
    private static boolean hasContent(String log) {
        return !log.isBlank() && !log.startsWith("(");
    }

    static LampProblem commandNotFound(String executable) {
        return error(EXEC_NOT_FOUND, "Command not found",
                executable + " is not on PATH",
                "oillamp shells out to a small, fixed set of tools and cannot continue without this one")
            .withEvidence(new Evidence.Value("executable", executable));
    }

    /// The user typed something oillamp does not understand. Exit code 2.
    static LampProblem usage(String whatHappened, String usage) {
        return error(new Code("OIL-USAGE-001"), "Invalid command line",
                whatHappened,
                "oillamp stopped before doing anything, so nothing on your machine changed")
            .withEvidence(new Evidence.Excerpt("usage", usage));
    }

    static LampProblem internal(String where, String detail) {
        return error(INTERNAL, "Unexpected internal error (please report)",
                detail,
                "this is a bug in oillamp, not something you did wrong")
            .withEvidence(new Evidence.Value("where", where))
            .withFix(Fix.of("re-run with --verbose and include the whole output in a bug report"));
    }

    static LampProblem gpuSoftware(String reason, Tuple<Fix> remedy) {
        return new LampProblem(GPU_SOFTWARE, Severity.INFO, "GPU not used",
                reason,
                "the desktop falls back to software rendering, which is slower but always works",
                Tuple.of(Evidence.class),
                remedy.add(Fix.of("or set display.gpu = \"off\" in oillamp.toml to silence this")),
                Optional.empty());
    }

    // ─── helpers ───────────────────────────────────────────────────────────────────────────

    /// An unexpected failure, rendered as a problem rather than dumped as a stack trace.
    static LampProblem crash(Throwable failure) {
        StringBuilder trace = new StringBuilder(failure.toString());
        StackTraceElement[] frames = failure.getStackTrace();
        for (int i = 0; i < Math.min(frames.length, 8); i++)
            trace.append("\n  at ").append(frames[i]);
        return internal(topFrameOf(failure), reason(failure))
                .withEvidence(new Evidence.Excerpt("stack trace", trace.toString()));
    }

    private static String topFrameOf(Throwable failure) {
        StackTraceElement[] frames = failure.getStackTrace();
        return frames.length == 0 ? "unknown" : frames[0].getClassName() + "." + frames[0].getMethodName();
    }

    /// A readable reason from an exception: its message, or its class name if it has none.
    static String reason(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank()
                ? failure.getClass().getSimpleName()
                : message;
    }

    /// The same problem, reported as a warning: for a session that carries on after it, such as
    /// a save that failed at the start of a run.
    static LampProblem asWarning(LampProblem problem) {
        return new LampProblem(problem.code(), Severity.WARNING, problem.title(), problem.whatHappened(),
                problem.whyItMatters(), problem.evidence(), problem.fixes(), problem.logFile());
    }

    private static LampProblem warning(Code code, String title, String whatHappened, String whyItMatters) {
        return new LampProblem(code, Severity.WARNING, title, whatHappened, whyItMatters,
                Tuple.of(Evidence.class), Tuple.of(Fix.class), Optional.empty());
    }

    private static LampProblem error(Code code, String title, String whatHappened, String whyItMatters) {
        return new LampProblem(code, Severity.ERROR, title, whatHappened, whyItMatters,
                Tuple.of(Evidence.class), Tuple.of(Fix.class), Optional.empty());
    }
}
