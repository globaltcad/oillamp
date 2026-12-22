package dev.cli;

import java.util.Locale;
import java.util.Optional;

/// Which of a lamp's conversations a program that connects over ACP, such as an editor, may see,
/// open, rename and delete: `acp.client_may_see_conversations` in a lamp's `oillamp.toml`.
public enum LampAcpConversations {
    /// Those begun over ACP, by whichever program.
    BEGUN_OVER_ACP,
    /// Also those begun at a terminal, in a chat app or by another program.
    ALL;

    /// The value as `oillamp.toml` writes it, such as `begun_over_acp`.
    public String configName() { return name().toLowerCase(Locale.ROOT); }

    /// The value written as [#configName()] names it, or empty for any other text.
    public static Optional<LampAcpConversations> named(String text) {
        for (LampAcpConversations which : values())
            if (which.configName().equals(text)) return Optional.of(which);
        return Optional.empty();
    }
}
