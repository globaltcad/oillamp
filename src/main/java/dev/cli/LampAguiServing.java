package dev.cli;

import java.util.Locale;
import java.util.Optional;

/// Whether a lamp's session serves its agent over AG-UI, and to whom: `agui.serve` in the lamp's
/// `oillamp.toml`.
public enum LampAguiServing {
    /// No server. The other `[agui]` settings are kept for when it is turned on.
    OFF,
    /// Programs on this machine only.
    LOCAL,
    /// Other machines too, such as a reverse proxy that serves the agent over HTTPS under the
    /// person's own domain.
    OPEN,
    /// Programs on this machine, and the person's own devices from anywhere through a meeting
    /// point, under the address that [LampConfig.Agui#identity()] gives. The server itself listens
    /// on this machine only.
    ANYWHERE;

    /// The value as `oillamp.toml` writes it, such as `local`.
    public String configName() { return name().toLowerCase(Locale.ROOT); }

    /// The value written as [#configName()] names it, or empty for any other text.
    public static Optional<LampAguiServing> named(String text) {
        for (LampAguiServing serving : values())
            if (serving.configName().equals(text)) return Optional.of(serving);
        return Optional.empty();
    }
}
