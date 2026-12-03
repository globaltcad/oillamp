package dev.oillamp;

/// Everything the later phases need from a prepared lamp.
public record LampDirStartupSnapshot(
    LampLayout layout,
    LampConfig config,
    SessionId session,
    DesktopRendererUtil.Decision gpu,
    LampState state
) {
}
