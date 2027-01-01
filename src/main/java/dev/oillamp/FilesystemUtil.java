package dev.oillamp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import sprouts.Tuple;

/// File operations on the lamp directory.
///
/// These use the real filesystem even in tests, unlike the rest of oillamp's effects, which go
/// through [Machine]. The lamp's isolation depends on real permission bits, ownership and
/// symlinks, and a simulated filesystem could hide bugs in exactly those.
///
/// Files are written atomically: to a temporary file in the same directory, then renamed. An
/// interrupted run cannot leave a half-written `lamp.json` or `runtime.env` behind.
///
/// Files inside the agent's home are a case of their own, read and written with
/// [#readInAgentHome] and [#writeInAgentHome]. The agent can change anything in its home,
/// while the sandbox runs and between sessions, and it runs as the same user as oillamp on the
/// host. A directory it replaced by a symbolic link would otherwise lead oillamp's writes to
/// wherever the link points, such as the user's own `~/.bashrc`.
final class FilesystemUtil {

    private static final Logger LOG = LoggerFactory.getLogger(FilesystemUtil.class);

    private FilesystemUtil() {}

    /// The largest file [#readInAgentHome] reads. The files oillamp reads there are a few
    /// kilobytes; anything much larger was not written by pi.
    static final int LARGEST_AGENT_FILE = 1024 * 1024;

    /// A symbolic link where oillamp was about to read or write a file in the agent's home: at
    /// the file itself, or at a directory on the way to it. Nothing was read or written.
    static final class LinkInAgentHome extends IOException {

        private static final long serialVersionUID = 1L;

        private final transient Path link;

        LinkInAgentHome(Path link) {
            super(link + " is a symbolic link, and oillamp does not follow links in the agent's home");
            this.link = link;
        }

        /// The link, as a path on the host.
        Path link() { return link; }
    }

    /// Reads the text file `relative` in the agent's `home`, without following a symbolic link
    /// anywhere below `home`.
    ///
    /// @return the file's text; empty when the file, or a directory on the way to it, is not there
    /// @throws LinkInAgentHome when the file or a directory on the way is a link
    /// @throws IOException     when it is not a regular file, is larger than [#LARGEST_AGENT_FILE],
    ///                         or could not be read
    static Optional<String> readInAgentHome(Path home, Path relative) throws IOException {
        Optional<Optional<String>> read = inDirectoryOf(home, relative, false, (directory, name, where) -> {
            Optional<BasicFileAttributes> found = attributesOf(directory, name);
            if (found.isEmpty()) return Optional.<String>empty();
            if (found.get().isSymbolicLink()) throw new LinkInAgentHome(where);
            if (!found.get().isRegularFile()) throw new IOException(where + " is not a regular file");
            try (SeekableByteChannel channel = directory.newByteChannel(name,
                         Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                 InputStream in = Channels.newInputStream(channel)) {
                byte[] bytes = in.readNBytes(LARGEST_AGENT_FILE + 1);
                if (bytes.length > LARGEST_AGENT_FILE)
                    throw new IOException(where + " is larger than " + LARGEST_AGENT_FILE / 1024 + " KiB");
                return Optional.of(new String(bytes, StandardCharsets.UTF_8));
            }
        });
        return read.flatMap(text -> text);
    }

    /// Reads the file `relative` in the agent's `home` as bytes, without following a symbolic
    /// link anywhere below `home`, as [#readInAgentHome] reads text.
    ///
    /// @param largest the most bytes the file may have
    /// @return the file's bytes; empty when the file, or a directory on the way to it, is not there
    /// @throws LinkInAgentHome when the file or a directory on the way is a link
    /// @throws IOException     when it is not a regular file, is larger than `largest`, or could
    ///                         not be read
    static Optional<byte[]> readBytesInAgentHome(Path home, Path relative, int largest) throws IOException {
        Optional<Optional<byte[]>> read = inDirectoryOf(home, relative, false, (directory, name, where) -> {
            Optional<BasicFileAttributes> found = attributesOf(directory, name);
            if (found.isEmpty()) return Optional.<byte[]>empty();
            if (found.get().isSymbolicLink()) throw new LinkInAgentHome(where);
            if (!found.get().isRegularFile()) throw new IOException(where + " is not a regular file");
            try (SeekableByteChannel channel = directory.newByteChannel(name,
                         Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                 InputStream in = Channels.newInputStream(channel)) {
                byte[] bytes = in.readNBytes(largest + 1);
                if (bytes.length > largest)
                    throw new IOException(where + " is larger than " + largest / (1024 * 1024) + " MiB");
                return Optional.of(bytes);
            }
        });
        return read.flatMap(bytes -> bytes);
    }

    /// Reads the last `most` bytes of the file `relative` in the agent's `home`, without following a
    /// symbolic link anywhere below `home`, as [#readBytesInAgentHome] reads a whole file: for a log
    /// that can grow without bound.
    ///
    /// @return the end of the file, as text; empty when the file, or a directory on the way to it,
    ///         is not there
    /// @throws LinkInAgentHome when the file or a directory on the way is a link
    /// @throws IOException     when it is not a regular file, or could not be read
    static Optional<String> readEndInAgentHome(Path home, Path relative, int most) throws IOException {
        Optional<Optional<String>> read = inDirectoryOf(home, relative, false, (directory, name, where) -> {
            Optional<BasicFileAttributes> found = attributesOf(directory, name);
            if (found.isEmpty()) return Optional.<String>empty();
            if (found.get().isSymbolicLink()) throw new LinkInAgentHome(where);
            if (!found.get().isRegularFile()) throw new IOException(where + " is not a regular file");
            try (SeekableByteChannel channel = directory.newByteChannel(name,
                         Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                long size = channel.size();
                channel.position(Math.max(0, size - most));
                ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(most, size));
                while (buffer.hasRemaining() && channel.read(buffer) > 0) { }
                return Optional.of(new String(buffer.array(), 0, buffer.position(), StandardCharsets.UTF_8));
            }
        });
        return read.flatMap(text -> text);
    }

    /// Reads a file a client of the session gave with a prompt, from anywhere on this computer. One in
    /// the agent's `home` is read without following a link, which the agent may have put there and
    /// which could lead to any file of the user's.
    ///
    /// @param largest the most bytes the file may have
    /// @throws IOException when it is not there, is no plain file, is larger, or could not be read
    static byte[] readGivenFile(Path home, Path file, int largest) throws IOException {
        Path plain = file.normalize();
        Path agents = home.toAbsolutePath().normalize();
        // Also when a link outside the agent's home leads into it.
        Path real = plain.toRealPath();
        if (plain.startsWith(agents) || real.startsWith(agents.toRealPath())) {
            Path relative = plain.startsWith(agents) ? agents.relativize(plain) : agents.toRealPath().relativize(real);
            return readBytesInAgentHome(home, relative, largest)
                    .orElseThrow(() -> new IOException(file + " is not there"));
        }
        if (!Files.isRegularFile(plain)) throw new IOException(file + " is not a plain file");
        try (InputStream in = Files.newInputStream(plain)) {
            byte[] content = in.readNBytes(largest + 1);
            if (content.length > largest) throw new IOException(file + " is larger than " + largest / (1024 * 1024) + " MiB");
            return content;
        }
    }

    /// Whether `relative` in the agent's `home` is a plain file, with no link on the way to it.
    static boolean isPlainFileInAgentHome(Path home, String relative) {
        try {
            return inDirectoryOf(home, Path.of(relative), false, (directory, name, where) ->
                    attributesOf(directory, name).filter(BasicFileAttributes::isRegularFile).isPresent()).orElse(false);
        } catch (IOException | java.nio.file.InvalidPathException notThere) {
            return false;
        }
    }

    /// Writes `content` to the file `relative` in the agent's `home`, without following a
    /// symbolic link anywhere below `home`, and makes the directories on the way that are not
    /// there yet.
    ///
    /// The file is written atomically, as [#writeFile] writes, but each step goes through an open
    /// handle on the directory that refuses links: the directories are opened one by one, the
    /// temporary file is created in the last one, and renamed there. A link the agent plants
    /// while this runs makes the write fail; it never moves the write elsewhere. The one thing
    /// done by path is making a directory that is missing, which oillamp does before the first
    /// sandbox of a lamp starts. Should the agent swap a directory on the way for a link at that
    /// very moment, an empty directory could appear where the link points, and nothing more:
    /// the file is still written only through the handles.
    ///
    /// @throws LinkInAgentHome when the file or a directory on the way is a link
    /// @throws IOException     when the file could not be written
    static void writeInAgentHome(Path home, Path relative, String content, PosixMode mode) throws IOException {
        writeInAgentHome(home, relative, content.getBytes(StandardCharsets.UTF_8), mode, false);
    }

    /// Writes `content` as the file `relative` in the agent's `home`, as [#writeInAgentHome]
    /// does, except that a link at the file itself is replaced by the file rather than refused:
    /// for a file the agent asked for, at a name of its choosing. A link at a directory on the
    /// way is still refused, and nothing is ever written through one.
    ///
    /// @throws LinkInAgentHome when a directory on the way is a link
    /// @throws IOException     when the file could not be written
    static void replaceInAgentHome(Path home, Path relative, byte[] content, PosixMode mode) throws IOException {
        writeInAgentHome(home, relative, content, mode, true);
    }

    private static void writeInAgentHome(Path home, Path relative, byte[] bytes, PosixMode mode, boolean replaceLink)
            throws IOException {
        inDirectoryOf(home, relative, true, (directory, name, where) -> {
            Optional<BasicFileAttributes> found = attributesOf(directory, name);
            if (found.isPresent() && found.get().isSymbolicLink() && !replaceLink) throw new LinkInAgentHome(where);
            if (found.isPresent() && found.get().isDirectory()) throw new IOException(where + " is a directory");
            Path temporary = Path.of(".oillamp-" + UUID.randomUUID() + ".tmp");
            try {
                try (SeekableByteChannel out = directory.newByteChannel(temporary,
                        Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                        PosixFilePermissions.asFileAttribute(mode.permissions()))) {
                    ByteBuffer buffer = ByteBuffer.wrap(bytes);
                    while (buffer.hasRemaining()) out.write(buffer);
                }
                // The creation applies the user's umask, which can take bits away from the mode.
                directory.getFileAttributeView(temporary, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                         .setPermissions(mode.permissions());
                // A rename replaces whatever has the name, a link too, and never follows it.
                directory.move(temporary, directory, name);
            } finally {
                try {
                    directory.deleteFile(temporary);
                } catch (NoSuchFileException renamed) {
                    // The usual case: the temporary file has its final name now.
                }
            }
            return true;
        });
    }

    /// Creates the directory `relative` in the agent's `home`, and each missing directory on the
    /// way, with mode [PosixMode#PUBLIC_DIR]; one that is there already is left as it is. Never
    /// follows a symbolic link, with the same one exception as [#writeInAgentHome]: should the
    /// agent swap a directory on the way for a link at the very moment it is made, an empty
    /// directory could appear where the link points.
    ///
    /// @throws LinkInAgentHome when the directory or one on the way is a link
    /// @throws IOException     when it could not be created, or a file has its name
    static void createDirectoryInAgentHome(Path home, Path relative) throws IOException {
        inDirectoryOf(home, relative, true, (directory, name, where) -> {
            Optional<BasicFileAttributes> found = attributesOf(directory, name);
            if (found.isPresent() && found.get().isSymbolicLink()) throw new LinkInAgentHome(where);
            if (found.isPresent() && !found.get().isDirectory()) throw new IOException(where + " is not a directory");
            if (found.isPresent()) return true;
            Files.createDirectory(where, PosixFilePermissions.asFileAttribute(PosixMode.PUBLIC_DIR.permissions()));
            // The creation applies the user's umask, which can take bits away from the mode.
            directory.getFileAttributeView(name, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                     .setPermissions(PosixMode.PUBLIC_DIR.permissions());
            return true;
        });
    }

    /// Deletes the file `relative` in the agent's `home`, if it is there, without following a
    /// symbolic link to a directory on the way. A link at the file itself is deleted, not what it
    /// points to.
    ///
    /// @throws LinkInAgentHome when a directory on the way is a link
    /// @throws IOException     when the file could not be deleted
    static void deleteInAgentHome(Path home, Path relative) throws IOException {
        inDirectoryOf(home, relative, false, (directory, name, where) -> {
            try {
                directory.deleteFile(name);
            } catch (NoSuchFileException absent) {
                // Nothing to delete.
            }
            return true;
        });
    }

    /// What [#inDirectoryOf] does in the directory it opened.
    @FunctionalInterface
    private interface InDirectory<T> {
        /// @param directory the file's directory, opened without following links
        /// @param name      the file's name in it
        /// @param where     the file's path on the host, for messages
        T apply(SecureDirectoryStream<Path> directory, Path name, Path where) throws IOException;
    }

    /// Opens the directory of `relative` in `home`, one directory at a time and never through a
    /// link, and does `action` there.
    ///
    /// @param create whether to make directories that are missing; otherwise a missing one ends
    ///               the walk
    /// @return what `action` returned; empty when a directory was missing and not made
    private static <T> Optional<T> inDirectoryOf(Path home, Path relative, boolean create, InDirectory<T> action)
            throws IOException {
        Path name = relative.getFileName();
        if (relative.isAbsolute() || name == null || name.toString().isEmpty())
            throw new IllegalArgumentException("not a plain path inside the agent's home: " + relative);
        for (Path part : relative)
            if (part.toString().equals("..") || part.toString().equals("."))
                throw new IllegalArgumentException("not a plain path inside the agent's home: " + relative);
        // The home itself is the agent directory in the lamp, which the agent cannot replace: its
        // parent, the lamp directory, is not in the sandbox.
        if (Files.isSymbolicLink(home)) throw new LinkInAgentHome(home);
        try (DirectoryStream<Path> opened = Files.newDirectoryStream(home)) {
            if (!(opened instanceof SecureDirectoryStream<Path> secure))
                throw new IOException("this system cannot open " + home + " without following links");
            return walk(secure, home, relative, 0, create, action, home.resolve(relative));
        }
    }

    /// [#inDirectoryOf], from the directory `directory`, at `where`, which is `depth` names into
    /// `relative`.
    private static <T> Optional<T> walk(SecureDirectoryStream<Path> directory, Path where, Path relative, int depth,
                                        boolean create, InDirectory<T> action, Path file) throws IOException {
        Path part = relative.getName(depth);
        if (depth == relative.getNameCount() - 1) return Optional.of(action.apply(directory, part, file));
        Path inner = where.resolve(part);
        Optional<SecureDirectoryStream<Path>> opened = directoryIn(directory, part, inner);
        if (opened.isEmpty()) {
            if (!create) return Optional.empty();
            Files.createDirectory(inner, PosixFilePermissions.asFileAttribute(PosixMode.PUBLIC_DIR.permissions()));
            // The creation applies the user's umask, which can take bits away from the mode.
            directory.getFileAttributeView(part, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                     .setPermissions(PosixMode.PUBLIC_DIR.permissions());
            opened = directoryIn(directory, part, inner);
            if (opened.isEmpty()) throw new IOException(inner + " went away as it was made");
        }
        try (SecureDirectoryStream<Path> next = opened.get()) {
            return walk(next, inner, relative, depth + 1, create, action, file);
        }
    }

    /// The directory `name` in `parent`, opened without following a link; empty when it is not
    /// there.
    ///
    /// @throws LinkInAgentHome when it is a link
    private static Optional<SecureDirectoryStream<Path>> directoryIn(SecureDirectoryStream<Path> parent, Path name,
                                                                     Path where) throws IOException {
        Optional<BasicFileAttributes> found = attributesOf(parent, name);
        if (found.isEmpty()) return Optional.empty();
        if (found.get().isSymbolicLink()) throw new LinkInAgentHome(where);
        if (!found.get().isDirectory()) throw new IOException(where + " is not a directory");
        // Opened with O_NOFOLLOW: had it become a link since the look above, this fails.
        return Optional.of(parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS));
    }

    /// The attributes of `name` in `directory` itself, a link's own if it is one; empty when
    /// nothing has that name.
    static Optional<BasicFileAttributes> attributesOf(SecureDirectoryStream<Path> directory, Path name)
            throws IOException {
        try {
            return Optional.of(directory.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                                        .readAttributes());
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        }
    }

    // ─── folders the agent may be changing at this moment ───────────────────────────────────

    /// A directory on the way to a file turned out to be a symbolic link, after its path had been
    /// resolved and had none. Somebody swapped it, and nothing was read or written.
    static final class DirectorySwapped extends IOException {

        private static final long serialVersionUID = 1L;

        DirectorySwapped(Path where) {
            super(where + " is a link that leads nowhere, or was swapped for a link after the path was checked");
        }
    }

    /// Opens the directory at `real`, a path whose links were already followed, so that it is
    /// certainly the directory that was checked: a symbolic link on the way, put there since, is
    /// refused and never followed. What is then done through the returned handle happens in that
    /// directory, whatever is renamed or linked meanwhile.
    ///
    /// The agent may change folders the user mounted into its sandbox, and it does so as the
    /// user. So every directory whose parent the user can change is opened from the handle of its
    /// parent, refusing links. The ones above, such as `/` and `/home`, are passed by path: the
    /// user, and so the agent, cannot replace anything in them, and they need not be readable.
    ///
    /// @param create whether to make directories that are missing. A directory is made by path,
    ///               as Java has no other way. Should the agent swap its parent for a link at that very
    ///               moment, an empty directory could appear where the link points, and nothing more
    /// @return the open directory, which the caller closes; empty when one was missing and not made
    /// @throws DirectorySwapped      when a directory on the way is a link by now, or one that leads nowhere
    /// @throws NotDirectoryException when a part of the path is something else than a directory
    static Optional<SecureDirectoryStream<Path>> openCheckedDirectory(Path real, boolean create) throws IOException {
        int depth = namesNobodyCanSwap(real);
        Path where = depth == 0 ? real.getRoot() : real.getRoot().resolve(real.subpath(0, depth));
        SecureDirectoryStream<Path> directory;
        try {
            directory = secure(Files.newDirectoryStream(where), where);
        } catch (NoSuchFileException missing) {
            // Its parent is not this user's to change, so it could not be made either.
            if (create) throw missing;
            return Optional.empty();
        }
        try {
            for (; depth < real.getNameCount(); depth++) {
                Path name = real.getName(depth);
                where = where.resolve(name);
                Optional<BasicFileAttributes> found = attributesOf(directory, name);
                if (found.isEmpty()) {
                    if (!create) {
                        directory.close();
                        return Optional.empty();
                    }
                    try {
                        Files.createDirectory(where);
                    } catch (FileAlreadyExistsException madeMeanwhile) {
                        // By another request for the same folder, usually. Whatever it is, it is
                        // opened below as anything else on the way.
                        LOG.debug("{} was made by somebody else", where, madeMeanwhile);
                    }
                } else if (found.get().isSymbolicLink()) {
                    throw new DirectorySwapped(where);
                } else if (!found.get().isDirectory()) {
                    throw new NotDirectoryException(where.toString());
                }
                SecureDirectoryStream<Path> next;
                try {
                    // Opened with O_NOFOLLOW: had it become a link since the look above, this fails.
                    next = directory.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS);
                } catch (AccessDeniedException unreadable) {
                    throw unreadable;
                } catch (FileSystemException swapped) {
                    LOG.debug("Could not open {} without following links", where, swapped);
                    throw new DirectorySwapped(where);
                }
                directory.close();
                directory = next;
            }
            return Optional.of(directory);
        } catch (IOException | RuntimeException failed) {
            directory.close();
            throw failed;
        }
    }

    /// The attributes of the file, directory or link at `real` itself, found as
    /// [#openCheckedDirectory] finds a directory; empty when there is none.
    static Optional<PosixFileAttributes> attributesOfChecked(Path real) throws IOException {
        try {
            if (namesNobodyCanSwap(real) == real.getNameCount())
                return Optional.of(Files.readAttributes(real, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
            Path parent = java.util.Objects.requireNonNull(real.getParent());
            Path name = java.util.Objects.requireNonNull(real.getFileName());
            try (SecureDirectoryStream<Path> directory = openCheckedDirectory(parent, false).orElse(null)) {
                return directory == null ? Optional.empty() : Optional.of(directory.getFileAttributeView(name,
                        PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).readAttributes());
            }
        } catch (NoSuchFileException | NotDirectoryException missing) {
            return Optional.empty();
        }
    }

    /// How many names of `real`, from the root down, stand in directories this user cannot change.
    /// Nobody acting as this user can swap those for a link. It has to be found from the root down:
    /// of a directory further down, only its path is known, and that may lead elsewhere by now.
    private static int namesNobodyCanSwap(Path real) throws IOException {
        Path where = real.getRoot();
        int names = 0;
        while (names < real.getNameCount() && Files.isDirectory(where) && !changeableByThisUser(where))
            where = where.resolve(real.getName(names++));
        return names;
    }

    private static SecureDirectoryStream<Path> secure(DirectoryStream<Path> opened, Path where) throws IOException {
        if (opened instanceof SecureDirectoryStream<Path> secure) return secure;
        opened.close();
        throw new IOException("this system cannot open " + where + " without following links");
    }

    /// Whether this user could rename or replace something in `directory`: it may write there, or
    /// owns it and so could give itself that right. The agent acts as this user in what the user
    /// mounted for it.
    private static boolean changeableByThisUser(Path directory) throws IOException {
        return Files.isWritable(directory)
            || Files.getAttribute(directory, "unix:uid").equals(Files.getAttribute(Path.of("/proc/self"), "unix:uid"));
    }

    static void createDirectory(Path path, PosixMode mode) throws IOException {
        if (Files.isDirectory(path)) {
            setMode(path, mode);
            return;
        }
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.createDirectory(path, PosixFilePermissions.asFileAttribute(mode.permissions()));
        // The creation call applies the user's umask, which can take bits away from the mode.
        setMode(path, mode);
    }

    /// Writes atomically, then applies the mode — never leaves a partially written file.
    static void writeFile(Path path, String content, PosixMode mode) throws IOException {
        writeBytes(path, content.getBytes(StandardCharsets.UTF_8), mode);
    }

    /// The same for binary content, such as the wallpaper PNG in the image files. Writing it as text
    /// would corrupt it.
    static void writeBytes(Path path, byte[] content, PosixMode mode) throws IOException {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent == null ? path : parent, ".oillamp-", ".tmp");
        try {
            Files.write(temporary, content);
            setMode(temporary, mode);
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /// Creates a directory and every missing parent, applying the mode to those it creates.
    static void createDirectories(Path path, PosixMode mode) throws IOException {
        if (Files.isDirectory(path)) return;
        Path parent = path.getParent();
        if (parent != null) createDirectories(parent, mode);
        if (Files.isDirectory(path)) return;
        try {
            Files.createDirectory(path, PosixFilePermissions.asFileAttribute(mode.permissions()));
        } catch (FileAlreadyExistsException madeMeanwhile) {
            // Several lamps started at once share parent directories. Whoever made it set its mode.
            if (Files.isDirectory(path)) return;
            throw madeMeanwhile;
        }
        // The creation call applies the user's umask, which can take bits away from the mode.
        setMode(path, mode);
    }

    /// Copies atomically, like [#writeBytes]: a private key is never there with a wider mode.
    static void copyFile(Path from, Path to, PosixMode mode) throws IOException {
        writeBytes(to, Files.readAllBytes(from), mode);
    }

    /// Points `link` at `target`, replacing anything else at that path, such as a link
    /// left by a crashed session that points somewhere else.
    static void createSymlink(Path link, Path target) throws IOException {
        if (Files.isSymbolicLink(link)) {
            if (Files.readSymbolicLink(link).equals(target)) return;
            Files.delete(link);
        } else if (Files.exists(link, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(link);
        }
        Path parent = link.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.createSymbolicLink(link, target);
    }

    static void setMode(Path path, PosixMode mode) throws IOException {
        Files.setPosixFilePermissions(path, mode.permissions());
    }

    static boolean exists(Path path) { return Files.exists(path); }

    /// Whether there is certainly nothing at this path. False too when this user may not look, as
    /// in a directory they cannot enter; [#exists] is false then as well.
    static boolean isAbsent(Path path) { return Files.notExists(path); }

    /// What tells this directory from any other: its device and inode number. A rename keeps them,
    /// and a copy has others. Moving to another file system is copying, so it changes them too.
    ///
    /// @return empty if there is nothing at this path, or the file system has no such numbers
    static Optional<String> deviceAndInode(Path directory) {
        try {
            return Optional.ofNullable(Files.readAttributes(directory, BasicFileAttributes.class).fileKey())
                    .map(Object::toString);
        } catch (IOException unknown) {
            return Optional.empty();
        }
    }

    static Optional<String> readString(Path path) {
        try {
            return Files.isReadable(path) ? Optional.of(Files.readString(path)) : Optional.empty();
        } catch (IOException e) {
            LOG.debug("Could not read {}", path, e);
            return Optional.empty();
        }
    }

    /// A file's bytes exactly as they are; empty when there is no file.
    static Optional<byte[]> readBytes(Path path) throws IOException {
        try {
            return Optional.of(Files.readAllBytes(path));
        } catch (NoSuchFileException absent) {
            return Optional.empty();
        }
    }

    static void deleteIfPresent(Path path) throws IOException {
        Files.deleteIfExists(path);
    }

    /// Moves a directory to `target`, on the same file system, where nothing is yet.
    static void move(Path source, Path target) throws IOException {
        Files.move(source, target);
    }

    /// The real path of a directory, with every link on the way followed. Fails, saying why, when
    /// there is no directory, or this user cannot list it.
    static Path realDirectory(Path path) throws IOException {
        if (!Files.exists(path)) throw new IOException("there is no such folder, or you may not look into the one it is in");
        Path real = path.toRealPath();
        if (!Files.isDirectory(real)) throw new IOException("it is not a folder");
        if (!Files.isReadable(real)) throw new IOException("you may not read it");
        return real;
    }

    /// Copies a directory to `target`, where nothing is yet, without the `.git` in it. It follows no
    /// link: like git without `core.symlinks`, it writes one as a plain file with the link's target as
    /// text, so that a link in it cannot bring in a file from elsewhere. Sockets and the like stay out.
    static void copyTree(Path source, Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                if (directory.endsWith(".git") && !directory.equals(source)) return FileVisitResult.SKIP_SUBTREE;
                createDirectory(target.resolve(source.relativize(directory)), PosixMode.PUBLIC_DIR);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Path copy = target.resolve(source.relativize(file));
                if (attributes.isSymbolicLink()) Files.writeString(copy, Files.readSymbolicLink(file).toString());
                else if (attributes.isRegularFile() && !file.endsWith(".git"))
                    Files.copy(file, copy, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /// `root` and every directory below it that hold a plain file called `name`, sorted by path. It
    /// follows no link, and does not look below a directory it found, in a `.git`, or in a directory
    /// this user cannot read.
    static Tuple<Path> directoriesHolding(Path root, String name) throws IOException {
        List<Path> found = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFileFailed(Path file, IOException unreadable) {
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                if (directory.endsWith(".git") && !directory.equals(root)) return FileVisitResult.SKIP_SUBTREE;
                if (!Files.isRegularFile(directory.resolve(name), LinkOption.NOFOLLOW_LINKS))
                    return FileVisitResult.CONTINUE;
                found.add(directory);
                return FileVisitResult.SKIP_SUBTREE;
            }
        });
        found.sort(null);
        return Tuple.of(Path.class, found);
    }

    /// Deletes a tree as far as this user is allowed to, and reports what survived.
    ///
    /// It does not stop at the first refusal, so the caller can tell the user which paths could
    /// not be deleted (usually files owned by the infra user).
    ///
    /// Symlinks are deleted, never followed. The runtime directory holds a link into the lamp, and
    /// following it would delete the lamp's contents.
    static Tuple<Path> deleteTree(Path root) {
        Tuple<Path> survivors = Tuple.of(Path.class);
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return survivors;
        if (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> children = Files.list(root)) {
                for (Path child : children.toList()) survivors = survivors.addAll(deleteTree(child));
            } catch (IOException unreadable) {
                return survivors.add(root);
            }
        }
        try {
            Files.deleteIfExists(root);
        } catch (IOException refused) {
            survivors = survivors.add(root);
        }
        return survivors;
    }

    /// Every `.mkv` file in a recordings directory, sorted by name (which is by time).
    ///
    /// The file is created when recording starts and written until it stops, so its creation and
    /// modification times give its duration without opening it or needing `ffprobe`.
    ///
    /// @return the recordings; empty when the directory does not exist or cannot be read
    static Tuple<RecordingFile> listRecordings(Path directory) {
        Tuple<RecordingFile> found = Tuple.of(RecordingFile.class);
        if (!Files.isDirectory(directory)) return found;
        try (Stream<Path> entries = Files.list(directory)) {
            for (Path entry : entries.sorted().toList()) {
                if (!entry.toString().endsWith(".mkv")) continue;
                BasicFileAttributes attributes =
                        Files.readAttributes(entry, BasicFileAttributes.class);
                found = found.add(new RecordingFile(entry, startOf(entry, attributes),
                        attributes.lastModifiedTime().toInstant(), attributes.size()));
            }
        } catch (IOException e) {
            return found;
        }
        return found;
    }

    /// When the recording began, for a file named after the session it recorded: the file's
    /// creation time where the filesystem keeps one. Where it does not, Java returns the
    /// modification time instead, which would make every recording zero seconds long, so the
    /// session start in the file name is used. That is a few seconds early, because the sandbox
    /// starts before the recorder.
    ///
    /// Empty for any other file, such as `notes.mkv`: oillamp did not record it, so its times say
    /// nothing about how long a recording ran.
    private static Optional<Instant> startOf(Path file, BasicFileAttributes attributes) {
        Path name = file.getFileName();
        if (name == null) return Optional.empty();
        Optional<SessionId> session = SessionId.parse(name.toString().replaceFirst("\\.mkv$", ""));
        Instant created = attributes.creationTime().toInstant();
        if (session.isPresent() && created.isBefore(attributes.lastModifiedTime().toInstant()))
            return Optional.of(created);
        return session.map(SessionId::startedAt);
    }

    /// Lists a directory for [LampDirectoryUtil].
    static DirListing list(Path path) {
        if (!Files.exists(path)) return DirListing.missing();
        if (!Files.isDirectory(path) || !Files.isReadable(path))
            return new DirListing(true, false, Tuple.of(String.class));
        try (Stream<Path> entries = Files.list(path)) {
            Tuple<String> names = Tuple.of(String.class);
            for (Path entry : entries.sorted().toList()) {
                Path fileName = entry.getFileName();
                if (fileName != null) names = names.add(fileName.toString());
            }
            return new DirListing(true, true, names);
        } catch (IOException e) {
            return new DirListing(true, false, Tuple.of(String.class));
        }
    }
}
