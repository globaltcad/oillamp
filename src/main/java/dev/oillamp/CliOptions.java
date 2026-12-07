package dev.oillamp;

import java.util.Optional;

import sprouts.Association;

/// The cliOptions from the command line.
///
/// @param debug            `--debug`; currently has no effect beyond turning on `verbose`
/// @param dryRun           `--dry-run`: print the complete plan and change nothing
/// @param autoInstall      whether oillamp may install host packages; `--no-install` turns it off
/// @param init             `--init`: accept a non-empty directory as a new lamp
/// @param openViewer       false with `--no-viewer`
/// @param openWindows      false with `--no-windows`: neither the shell window nor the viewer
///                    opens, so no display is needed; the user attaches with `oillamp shell`
///                    and `oillamp view`, or forwards the desktop's socket over ssh
/// @param embedded         `--embedded`: an application started oillamp and owns the session. No
///                    windows open, events go to standard output as JSON lines, and the
///                    session ends when standard input closes
/// @param model            `--model-service`, `--model-key-env` and `--model`: where model requests
///                    go, which variable holds the key, in place of the lamp's `[model]`
///                    settings, and which model the agent answers with
/// @param enableScheduling `--enable-scheduling`: `schedule.enabled` is true for this session,
///                    whatever oillamp.toml says
/// @param instructionsEnv  `--instructions-env`: the environment variable that holds what the
///                    agent is told in addition to pi's own instructions, for this session
/// @param mcpTokenEnvs     `--mcp-token-env`: for each MCP server, by name, the environment variable
///                    that holds the token an application gave for it, in place of the variable
///                    its `bearer_token_env` names, for this session
record CliOptions(
        boolean verbose,
        boolean debug,
        boolean dryRun,
        boolean autoInstall,
        boolean init,
        boolean openViewer,
        boolean openWindows,
        boolean embedded,
        ModelOverride model,
        boolean enableScheduling,
        Optional<String> instructionsEnv,
        Optional<HostAccessGrant> hostAccess,
        Association<String, String> mcpTokenEnvs
) {

    /// What an application asked for through the `Lamp` API, in front of the lamp's file: the
    /// name of the variable that holds the checker instructions. The text itself reaches the
    /// engine in its environment, never on its command line, because it is long and it is
    /// nobody else's business.
    public record HostAccessGrant(String checkerInstructionsEnv) {
    }

    public static CliOptions defaults() {
        return new CliOptions(false, false, false, true, false, true, true, false, ModelOverride.NONE, false,
                Optional.empty(), Optional.empty(), Association.betweenSorted(String.class, String.class));
    }

    public CliOptions withInstructionsEnv(Optional<String> instructionsEnv) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withModel(ModelOverride model) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withDryRun(boolean dryRun) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withAutoInstall(boolean autoInstall) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withInit(boolean init) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withVerbose(boolean verbose) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withDebug(boolean debug) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withViewer(boolean openViewer) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withWindows(boolean openWindows) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withEmbedded(boolean embedded) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withHostAccess(Optional<HostAccessGrant> hostAccess) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withMcpTokenEnvs(Association<String, String> mcpTokenEnvs) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }

    public CliOptions withScheduling(boolean enableScheduling) {
        return new CliOptions(verbose, debug, dryRun, autoInstall, init, openViewer, openWindows, embedded, model, enableScheduling, instructionsEnv, hostAccess, mcpTokenEnvs);
    }
}
