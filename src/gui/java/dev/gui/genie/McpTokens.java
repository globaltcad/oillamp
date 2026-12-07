package dev.gui.genie;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/// The tokens the user pasted in Genies for the MCP servers of each genie's lamp, by the lamp's
/// directory and then by the server's name.
///
/// They are kept apart from the lamp, as the model key is: never in its `oillamp.toml`, which the
/// genie's agent may be shown, but in a file only this user can read. As a genie wakes, each goes
/// to its lamp's engine with `LampDirectory.mcpToken`, which hands it to the engine in its
/// environment, and oillamp's MCP relay adds it on this computer: it never enters the sandbox.
public interface McpTokens {

    /// None kept, and nothing kept: for lighters that are given no store, as in the scenarios
    /// that do not care about tokens.
    McpTokens NONE = new McpTokens() {
        @Override public Map<String, String> of(Path lamp) { return Map.of(); }
        @Override public void keep(Path lamp, Map<String, String> tokens) {}
    };

    /// The tokens kept for the lamp in `lamp`, by server name; none when there are none.
    Map<String, String> of(Path lamp);

    /// Keeps `tokens`, by server name, as the only ones of the lamp in `lamp`; none forgets them.
    void keep(Path lamp, Map<String, String> tokens) throws IOException;
}
