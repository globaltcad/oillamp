package dev.lamp;

import java.util.Locale;
import java.util.Optional;

/// What a lamp's network policy does with a connection from the sandbox: `network.default` in a
/// lamp's `oillamp.toml`, for a connection no rule matches, and `action` of each of its
/// `[[network.rules]]`, for a connection that rule matches.
public enum LampNetworkDecision {
    /// The connection goes through.
    ALLOW,
    /// The connection is refused, and the program in the sandbox gets a `403` that quotes the
    /// rule's label.
    DENY;

    /// The value as `oillamp.toml` writes it, such as `allow`.
    public String configName() { return name().toLowerCase(Locale.ROOT); }

    /// The value written as [#configName()] names it, or empty for any other text.
    public static Optional<LampNetworkDecision> named(String text) {
        for (LampNetworkDecision decision : values())
            if (decision.configName().equals(text)) return Optional.of(decision);
        return Optional.empty();
    }
}
