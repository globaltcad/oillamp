package dev.lamp;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Finds the files the engine runs from: this process's own Java runtime and classpath, or a copy
/// of them where they would not outlast the application.
///
/// The engine is a Java process of its own, which [Lamp] starts with the Java runtime and the jars
/// of the application that lights the lamp, such as the Oillamp GUI / Genies. That way the two are
/// always the same version of oillamp, and the user needs no Java. But a lamp can be left running,
/// and its engine then needs these files for longer than the application does. Java reads a class
/// only when it is first used, so an engine whose jars disappear does not stop at once. It fails
/// later, at whatever it does for the first time then. How the application came onto the computer
/// decides whether its files can disappear:
///
/// - **An AppImage** is a single file: a small program with a compressed file system (squashfs)
///   attached. When it is run, that program mounts the file system in a temporary folder such as
///   `/tmp/.mount_GeniesXyz`, names the folder in the variable `APPDIR` and the AppImage's own file
///   in `APPIMAGE`, and starts the application inside. When the application ends, the folder is
///   unmounted, and everything in it is gone, also for a process that still uses it. So the engine
///   runs from a copy in the user's cache, `~/.cache/oillamp/appimage-…`. Only `lib` and
///   `libexec` are copied. From an AppImage that keeps its Java or its jars elsewhere, the engine runs
///   without a copy, and only for as long as the application is open. The `oillamp` command is a
///   single file too, and unpacks itself into the same cache folder.
/// - **A package**, such as a `.deb`, has its files in a folder that stays, so nothing is copied.
///   An upgrade deletes the old version's files, though, even while they are in use. Linux keeps the
///   contents of a deleted file for as long as a process has it open, which is why an open
///   application, and an engine that already runs, usually go on working: they have most of their
///   jars open already. An engine started afterwards cannot open the deleted jar any more, and Java
///   would only say that it cannot find the main class. So that case is noticed here first, and
///   explained.
/// - **An application that uses oillamp as a library** has a classpath of its own making. It may name
///   jars that do not exist, which Java ignores. A missing jar is therefore no sign of an upgrade,
///   unless it is the one that oillamp's own classes were loaded from.
///
/// A copy takes about 100 MB, so all engines of one version share one, and the copies of earlier
/// versions are deleted when a new version makes its own, unless an engine runs from them or was
/// started from them within the last day.
final class InternalEngineFilesUtil {

    private static final Logger LOG = LoggerFactory.getLogger(InternalEngineFilesUtil.class);

    /// How old an unused copy is at least before it is deleted, so that one another application
    /// has just made, and has not started its engine from yet, stays.
    private static final Duration UNUSED = Duration.ofDays(1);

    /// The folders of an AppImage that are copied: all an engine needs, as the Oillamp GUI / Genies
    /// is packed. `lib` has the Java runtime and the jars, and `libexec` the Tor program.
    private static final List<String> PARTS = List.of("lib", "libexec");

    /// How the folder of a whole copy begins, and of one that is being copied or deleted.
    private static final String COPY = "appimage-";
    private static final String UNFINISHED = "incoming-";

    private InternalEngineFilesUtil() {}

    /// The `java` to start the engine with, and its classpath.
    record EngineFiles(Path java, String classpath) {}

    /// The files to run the engine from; for an AppImage, those of its copy, made now if there is none yet.
    ///
    /// @throws IOException when oillamp's files are gone, when this Java runtime has no `java`, or
    ///                     when the files cannot be copied
    static EngineFiles find() throws IOException {
        Optional<Path> oillamp = whereOillampIs();
        // First, since the package that took the jar away may have taken the Java runtime too.
        if (oillamp.isPresent() && !Files.exists(oillamp.get()))
            throw new IOException("This program was updated or removed while it was open. Close it and open it again. ("
                                  + oillamp.get() + " is gone.)");
        Path home = Path.of(System.getProperty("java.home"));
        String classpath = System.getProperty("java.class.path");
        Optional<Path> named = environment("APPIMAGE").flatMap(_ -> environment("APPDIR"))
                                          .filter(it -> !it.isBlank()).map(Path::of);
        Optional<Path> mounted = named.flatMap(InternalEngineFilesUtil::realPath).filter(home::startsWith);
        if (named.isPresent() && mounted.isPresent()) {
            // Java gives its own folder by the real path, but the classpath as it was written.
            List<Path> names = List.of(named.get(), mounted.get());
            List<String> entries = List.of(classpath.split(File.pathSeparator, -1));
            if (isCopied(mounted.get().relativize(home))
                && entries.stream().flatMap(it -> inside(names, it).stream())
                          // Java ignores what does not exist, so it is not missed in the copy either.
                          .filter(it -> Files.exists(mounted.get().resolve(it))).allMatch(InternalEngineFilesUtil::isCopied)) {
                Path copy = copyOf(mounted.get(), cache());
                home = copy.resolve(mounted.get().relativize(home));
                classpath = entries.stream().map(it -> inside(names, it).map(file -> copy.resolve(file).toString()).orElse(it))
                                   .collect(Collectors.joining(File.pathSeparator));
            } else {
                LOG.warn("The engine runs from {}, and cannot go on when this program ends: not all its files are in {}",
                         mounted.get(), PARTS);
            }
        }
        Path java = home.resolve("bin").resolve("java");
        if (!Files.isExecutable(java))
            throw new IOException("cannot start oillamp's engine: this Java runtime has no " + java);
        return new EngineFiles(java, classpath);
    }

    /// Where the classpath's `entry` is inside the mounted folder, which can be reached by each of the
    /// paths in `names`; empty when it is elsewhere.
    private static Optional<Path> inside(List<Path> names, String entry) {
        // Without any `..`, which could lead out of the folder although the entry begins with its name.
        Path file = Path.of(entry).toAbsolutePath().normalize();
        return names.stream().map(Path::normalize).filter(file::startsWith).findFirst().map(name -> name.relativize(file));
    }

    /// Whether `file`, relative to the mounted folder, is in one of the [#PARTS] that are copied.
    private static boolean isCopied(Path file) {
        return PARTS.contains(file.getName(0).toString());
    }

    /// Empty when there is no such folder, as when `APPDIR` is left over from another program.
    private static Optional<Path> realPath(Path folder) {
        try {
            return Optional.of(folder.toRealPath());
        } catch (IOException notThere) {
            return Optional.empty();
        }
    }

    /// The jar that oillamp's own classes, the engine's among them, were loaded from, or their
    /// folder when oillamp runs from its build. Empty when that is not known, as when an
    /// application loads its classes in a way of its own.
    private static Optional<Path> whereOillampIs() {
        try {
            return Optional.ofNullable(InternalEngineFilesUtil.class.getProtectionDomain().getCodeSource())
                           .map(CodeSource::getLocation)
                           .filter(location -> location.getProtocol().equals("file"))
                           .map(location -> Path.of(URI.create(location.toString())));
        } catch (IllegalArgumentException notAPath) {
            LOG.debug("Could not tell where oillamp's classes are", notAPath);
            return Optional.empty();
        }
    }

    private static Optional<String> environment(String variable) {
        return Optional.ofNullable(System.getenv(variable));
    }

    private static Path cache() {
        return environment("XDG_CACHE_HOME").filter(it -> !it.isBlank()).map(Path::of)
                .orElseGet(() -> Path.of(System.getProperty("user.home"), ".cache"))
                .resolve("oillamp");
    }

    /// The copy in `cache` of the program that is mounted at `mounted`, made now if there is none yet.
    ///
    /// It is named after what is mounted, not after the AppImage's file: that file may be another
    /// version by now, put in its place while this one is open.
    private static synchronized Path copyOf(Path mounted, Path cache) throws IOException {
        // Resolved, as Linux names a process's program by its real path, by which a copy in use is known.
        Path real = Files.createDirectories(cache.toAbsolutePath()).toRealPath();
        Path copy = real.resolve(COPY + fingerprint(mounted));
        if (Files.isDirectory(copy)) {
            usedNow(copy);
            return copy;
        }
        // Copied beside its place and then renamed, so that no engine starts from half a copy.
        Path incoming = Files.createTempDirectory(real, UNFINISHED);
        try {
            for (String part : PARTS)
                if (Files.isDirectory(mounted.resolve(part))) copyTree(mounted.resolve(part), incoming.resolve(part));
            try {
                Files.move(incoming, copy, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException another) {
                // Another application made the same copy in the meantime.
                if (!Files.isDirectory(copy)) throw another;
            }
        } finally {
            if (Files.exists(incoming)) deleteTree(incoming);
        }
        usedNow(copy);
        deleteUnused(real, copy);
        return copy;
    }

    /// Notes at `copy` that an engine is about to start from it, for [#deleteUnused].
    private static void usedNow(Path copy) {
        try {
            Files.setLastModifiedTime(copy, FileTime.from(Instant.now()));
        } catch (IOException notNoted) {
            LOG.debug("Could not note the use of {}", copy, notNoted);
        }
    }

    /// The same for the same files, and another for another version's: made from the path, the size
    /// and the time of each file that is copied.
    private static String fingerprint(Path mounted) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible); // Every Java has it.
        }
        for (String part : PARTS) {
            if (!Files.isDirectory(mounted.resolve(part))) continue;
            try (Stream<Path> files = Files.walk(mounted.resolve(part))) {
                for (Path file : files.sorted().toList()) {
                    BasicFileAttributes made = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (made.isDirectory()) continue;
                    digest.update((mounted.relativize(file) + "\0" + made.size() + "\0" + made.lastModifiedTime().toMillis() + "\n")
                                          .getBytes(StandardCharsets.UTF_8));
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest(), 0, 12);
    }

    /// Deletes the copies of other versions that no engine runs from, and what a copying or a
    /// deletion that was broken off left behind.
    private static void deleteUnused(Path cache, Path used) {
        try (Stream<Path> copies = Files.list(cache)) {
            for (Path copy : copies.filter(it -> !it.equals(used)).toList()) {
                boolean finished = copy.getFileName().toString().startsWith(COPY);
                if (!finished && !copy.getFileName().toString().startsWith(UNFINISHED)) continue;
                boolean old = Files.getLastModifiedTime(copy).toInstant().isBefore(Instant.now().minus(UNUSED));
                boolean runs = ProcessHandle.allProcesses().flatMap(it -> it.info().command().stream())
                                            .anyMatch(command -> Path.of(command).startsWith(copy));
                if (!old || runs) continue;
                // Renamed first: a deletion that is broken off must not leave half a copy that looks whole.
                deleteTree(finished ? Files.move(copy, cache.resolve(UNFINISHED + copy.getFileName()), StandardCopyOption.ATOMIC_MOVE) : copy);
            }
        } catch (IOException | RuntimeException notDeleted) {
            LOG.warn("Could not delete the engine copies of earlier versions in {}", cache, notDeleted);
        }
    }

    private static void copyTree(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(directory)));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.copy(file, to.resolve(from.relativize(file)), StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteTree(Path directory) throws IOException {
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path visited, java.io.@org.jspecify.annotations.Nullable IOException failed) throws IOException {
                if (failed != null) throw failed;
                Files.delete(visited);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
