package dev.acp;

import java.net.URI;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;

import dev.cli.LampPrompt;

/// How the paths of one session differ between the person's computer and the sandbox: the same
/// directory is the lamp's workspace on the one, and `/home/agent/workspace` in the other.
///
/// It translates the paths ACP has fields for, and [#explainedTo] tells the agent about the others,
/// those people and the agent write in plain text.
///
/// @param workspace the workspace on the person's computer, spelled as the editor spells it, which
///                  may lead there through a symbolic link
/// @param home      the agent's home on the person's computer
/// @param folder    the folder of the workspace that is open in the editor, relative to the
///                  workspace; empty when it is the workspace itself
record PathMapping(Path workspace, Path home, String folder) {

    private static final Path SANDBOX_HOME = Path.of("/home/agent");
    private static final Path SANDBOX_WORKSPACE = SANDBOX_HOME.resolve("workspace");

    /// The mapping for an editor that has `asked` open.
    ///
    /// @param asked     the editor's directory, absolute
    /// @param real      the same, with its symbolic links resolved
    /// @param workspace the lamp's workspace on this computer, with its links resolved
    /// @return nothing when the directory is not in the workspace, so that the agent cannot see it
    static Optional<PathMapping> of(Path asked, Path real, Path workspace, Path home) {
        if (!real.startsWith(workspace)) return Optional.empty();
        Path folder = workspace.relativize(real);
        if (folder.toString().isEmpty()) return Optional.of(new PathMapping(asked, home, ""));
        Path spelled = workspace;
        if (asked.endsWith(folder)) {
            Path above = asked;
            for (int i = 0; i < folder.getNameCount() && above != null; i++) above = above.getParent();
            if (above != null) spelled = above;
        }
        return Optional.of(new PathMapping(spelled, home, folder.toString()));
    }

    /// The directory open in the editor.
    Path cwd() { return workspace.resolve(folder); }

    /// Where a path the agent used is on the person's computer. The agent's tools take a relative
    /// path from the workspace, where its shell starts, and `~` for its home.
    ///
    /// @return nothing for a path only the sandbox has, such as `/tmp/x`
    Optional<Path> onTheComputer(String path) {
        Path inSandbox;
        try {
            inSandbox = path.equals("~") ? SANDBOX_HOME
                    : path.startsWith("~/") ? SANDBOX_HOME.resolve(path.substring(2))
                    : SANDBOX_WORKSPACE.resolve(path);
        } catch (InvalidPathException notAPath) {
            return Optional.empty();
        }
        inSandbox = inSandbox.normalize();
        if (inSandbox.startsWith(SANDBOX_WORKSPACE)) return Optional.of(workspace.resolve(SANDBOX_WORKSPACE.relativize(inSandbox)));
        if (inSandbox.startsWith(SANDBOX_HOME)) return Optional.of(home.resolve(SANDBOX_HOME.relativize(inSandbox)));
        return Optional.empty();
    }

    /// Where a file on the person's computer is in the sandbox, if the agent can see it.
    Optional<String> inTheSandbox(Path path) {
        Path plain = path.normalize();
        if (plain.startsWith(workspace)) return Optional.of(SANDBOX_WORKSPACE.resolve(workspace.relativize(plain)).toString());
        if (plain.startsWith(home)) return Optional.of(SANDBOX_HOME.resolve(home.relativize(plain)).toString());
        return Optional.empty();
    }

    /// The link `uri` as the agent can use it: the path in the sandbox for a file it can see, with
    /// what the link says after the path, such as `#L10:20`. Any other link stays as it is.
    String linkInTheSandbox(String uri) {
        try {
            URI link = URI.create(uri);
            if (!"file".equalsIgnoreCase(link.getScheme()) || link.getPath() == null) return uri;
            String rest = (link.getQuery() == null ? "" : "?" + link.getQuery())
                    + (link.getFragment() == null ? "" : "#" + link.getFragment());
            return inTheSandbox(Path.of(link.getPath())).map(path -> path + rest).orElse(uri);
        } catch (IllegalArgumentException notALink) {
            return uri;
        }
    }

    /// The path as a person reads it in the title of a tool call: relative to the workspace, for a
    /// file in it.
    String shown(String path) {
        return onTheComputer(path).filter(file -> file.startsWith(workspace) && !file.equals(workspace))
                .map(file -> workspace.relativize(file).toString()).orElse(path);
    }

    /// `prompt`, with a note that tells the agent what paths in the person's text mean. It goes with
    /// every message, because it is true of the editor and not of the conversation, which may go on
    /// on a phone; and always in the same words, so that the model's cache of the prompt holds.
    LampPrompt explainedTo(LampPrompt prompt) {
        String note = "The person writes to you from an editor on their own computer. Your directory " + SANDBOX_WORKSPACE
                + " is the directory " + workspace + " there: the same files, under two paths. When they mention a path in "
                + workspace + ", they mean the matching path in " + SANDBOX_WORKSPACE + ", and you use that one. "
                + "Other paths of their computer do not exist here. In your answers, write the paths of files relative to "
                + SANDBOX_WORKSPACE + ", unless they ask for a full path; then give the one on their computer.";
        if (!folder.isEmpty())
            note += " The editor is open in the folder " + SANDBOX_WORKSPACE.resolve(folder)
                    + ". Work in that folder, and take relative paths in their messages from it.";
        return prompt.withContext("Paths on the person's computer", note);
    }
}
