package dev.oillamp;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;

/// The workspace for this start. The saved choice is host-only state, outside lamp history.
sealed interface WorkspaceMount {

    Path RELATIVE = Path.of("workspace");
    String DESTINATION = "/home/agent/workspace";

    record Local() implements WorkspaceMount {}
    record ReuseExternal(Path source) implements WorkspaceMount {}
    record SaveExternal(Path source) implements WorkspaceMount {}

    default Optional<Path> externalSource() {
        return switch (this) {
            case Local() -> Optional.empty();
            case ReuseExternal(Path source) -> Optional.of(source);
            case SaveExternal(Path source) -> Optional.of(source);
        };
    }

    /// Real starts hold the lamp lock here and until the prepared choice is saved. A dry run only
    /// reads the same inputs; it can show the plan without creating a lock file for a new lamp.
    static Result<WorkspaceMount> plan(Machine machine, LampLayout layout, Optional<Path> requested) {
        Optional<Path> saved;
        try {
            saved = readSetting(layout.workspaceSourceFile());
        } catch (IOException | IllegalArgumentException e) {
            return Result.err(ProblemCatalogUtil.workspaceSource(layout.workspaceSourceFile(), ProblemCatalogUtil.reason(e)));
        }
        Optional<Path> selected = requested.or(() -> saved);
        if (selected.isEmpty()) return Result.ok(new Local());

        Result<Path> resolved = validateSource(machine, layout.root(), layout.xdgRuntimeDir(), selected.get());
        if (resolved instanceof Result.Err<Path> failure) return Result.err(failure.problems());
        Path source = ((Result.Ok<Path>) resolved).value();

        Path local = layout.workspace();
        try {
            if (Files.isSymbolicLink(layout.agentDir()))
                return Result.err(ProblemCatalogUtil.workspaceMountPoint(local, "its parent is a symbolic link"));
            if (!Files.notExists(local, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(local, LinkOption.NOFOLLOW_LINKS))
                    return Result.err(ProblemCatalogUtil.workspaceMountPoint(local, "it is not a real directory"));
                if (saved.isEmpty()) {
                    try (var entries = Files.newDirectoryStream(local)) {
                        if (entries.iterator().hasNext())
                            return Result.err(ProblemCatalogUtil.workspaceMountPoint(local, "it still contains files or directories"));
                    }
                }
            }
        } catch (IOException | DirectoryIteratorException e) {
            return Result.err(ProblemCatalogUtil.workspaceMountPoint(local, ProblemCatalogUtil.reason(e)));
        }
        if (requested.isEmpty() || saved.filter(path -> sameResolvedPath(path, source)).isPresent())
            return Result.ok(new ReuseExternal(source));
        return Result.ok(new SaveExternal(source));
    }

    /// Also used as a read-only preflight before creating the startup lock for a missing lamp.
    static Result<Path> validateSource(Machine machine, Path lampRoot, Path xdgRuntimeDir, Path asked) {
        Path absolute = asked.isAbsolute() ? asked
                : machine.environmentVariable("PWD").map(Path::of).orElse(Path.of("")).resolve(asked).toAbsolutePath();
        Path source;
        try {
            source = absolute.toRealPath();
        } catch (IOException e) {
            return Result.err(ProblemCatalogUtil.workspaceSource(absolute, ProblemCatalogUtil.reason(e)));
        }
        if (!Files.isDirectory(source))
            return Result.err(ProblemCatalogUtil.workspaceSource(source, "it is not a directory"));
        if (!Files.isReadable(source) || !Files.isExecutable(source))
            return Result.err(ProblemCatalogUtil.workspaceSource(source, "the current user cannot read or enter it"));
        if (source.toString().contains(":"))
            return Result.err(ProblemCatalogUtil.workspaceSource(source, "Podman volume paths cannot contain a colon"));
        Path runtime = LampDirSetupUtil.resolve(machine, LampLayout.runtimeBase(xdgRuntimeDir));
        if (overlaps(source, lampRoot) || overlaps(source, runtime))
            return Result.err(ProblemCatalogUtil.workspaceSource(source, "it overlaps the lamp's directory or runtime state"));
        return Result.ok(source);
    }

    private static Optional<Path> readSetting(Path file) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        }
        if (!attributes.isRegularFile()) throw new IOException("the saved workspace setting is not a regular file");
        Path source = Path.of(Files.readString(file));
        if (!source.isAbsolute()) throw new IOException("the saved workspace setting must be an absolute path");
        return Optional.of(source);
    }

    private static boolean sameResolvedPath(Path saved, Path source) {
        try {
            return saved.toRealPath().equals(source);
        } catch (IOException unavailable) {
            // The previous host directory need not exist to replace it.
            return false;
        }
    }

    private static boolean overlaps(Path first, Path second) {
        return first.startsWith(second) || second.startsWith(first);
    }
}
