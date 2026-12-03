package dev.oillamp;

import java.nio.file.Path;
import java.util.Optional;

/// Everything the later phases need from a prepared lamp.
record LampDirStartupSnapshot(
    LampLayout layout,
    LampTomlConfig config,
    SessionId session,
    DesktopRendererUtil.Decision gpu,
    LampState state,
    Optional<Path> workspaceSource
) {
}
