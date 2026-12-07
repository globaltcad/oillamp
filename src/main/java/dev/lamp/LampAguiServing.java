package dev.lamp;

import java.util.Locale;
import java.util.Optional;

/// Whether a lamp's session serves its agent over AG-UI, and to whom: `agui.serve` in a lamp's
/// `oillamp.toml`. AG-UI is the protocol through which chat clients, such as a web page or an app,
/// talk to an agent. Whoever can use the server can do what the agent can do, so every request
/// needs one of the lamp's tokens.
public enum LampAguiServing {
    /// No server.
    OFF,
    /// A server that only programs on this machine can reach: it listens on 127.0.0.1.
    LOCAL,
    /// A server that other machines can reach too, such as a reverse proxy that serves it over
    /// HTTPS under the person's domain. It listens on every address.
    OPEN;

    /// The value as `oillamp.toml` writes it, such as `local`.
    public String configName() { return name().toLowerCase(Locale.ROOT); }

    /// The value written as [#configName()] names it, or empty for any other text.
    public static Optional<LampAguiServing> named(String text) {
        for (LampAguiServing serving : values())
            if (serving.configName().equals(text)) return Optional.of(serving);
        return Optional.empty();
    }
}
