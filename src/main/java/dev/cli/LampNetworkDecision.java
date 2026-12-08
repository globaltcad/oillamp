package dev.cli;

import java.util.Locale;
import java.util.Optional;

/// What a network rule, or the network's default, does with a connection from the sandbox: allow
/// it or deny it.
public enum LampNetworkDecision {
    /// The connection is made.
    ALLOW,
    /// The connection is refused, and the program that asked is told why.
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
