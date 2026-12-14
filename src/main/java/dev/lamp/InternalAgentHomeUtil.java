package dev.lamp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Iterator;
import java.util.Set;

/// Opens, extends and deletes files in an agent's home, and never follows a symbolic link there.
///
/// The agent can change anything in its home at any moment, and an application reads it with the
/// user's rights. A path that was checked can have become a link to one of the user's own files
/// by the time it is used. So each directory on the way is opened in the one before it, refusing
/// links, and the file is opened in the last of them.
final class InternalAgentHomeUtil {

    private InternalAgentHomeUtil() {}

    /// What is done in the directory of a file.
    private interface InDirectory<T> {
        T apply(SecureDirectoryStream<Path> directory, Path name) throws IOException;
    }

    /// Opens the plain file `relative` in the agent's `home` for reading.
    ///
    /// @throws IOException when it is not there, is no plain file, or a link is on the way to it
    static SeekableByteChannel open(Path home, Path relative) throws IOException {
        return inDirectoryOf(home, relative, (directory, name) -> {
            requirePlainFile(directory, name, relative);
            return directory.newByteChannel(name, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
        });
    }

    /// What is made of a file's lines, one after another.
    interface FromLines<T> {
        T read(Iterator<String> lines) throws IOException;
    }

    /// Reads the plain text file `relative` in the agent's `home` line by line, as a conversation
    /// with pictures can be larger than what one would hold in memory.
    ///
    /// @throws IOException as [#open] does, and when it is larger than `largest` bytes
    static <T> T readLines(Path home, Path relative, long largest, FromLines<T> reading) throws IOException {
        try (SeekableByteChannel channel = open(home, relative);
             BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8))) {
            if (channel.size() > largest) throw new IOException(relative + " is larger than " + largest + " bytes");
            return reading.read(in.lines().iterator());
        } catch (UncheckedIOException unreadable) {
            throw unreadable.getCause();
        }
    }

    /// Whether the plain file `relative` in the agent's `home` ends with a line break, or is empty.
    ///
    /// @throws IOException as [#open] does
    static boolean endsWithALineBreak(Path home, Path relative) throws IOException {
        try (SeekableByteChannel channel = open(home, relative)) {
            if (channel.size() == 0) return true;
            ByteBuffer last = ByteBuffer.allocate(1);
            channel.position(channel.size() - 1);
            return channel.read(last) == 1 && last.get(0) == '\n';
        }
    }

    /// Adds `text` to the end of the plain file `relative` in the agent's `home`, in one write, so
    /// that it does not mix with what another program adds at the same time.
    ///
    /// @throws IOException as [#open] does
    static void append(Path home, Path relative, String text) throws IOException {
        inDirectoryOf(home, relative, (directory, name) -> {
            requirePlainFile(directory, name, relative);
            try (SeekableByteChannel out = directory.newByteChannel(name,
                    Set.of(StandardOpenOption.WRITE, StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS))) {
                ByteBuffer bytes = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
                while (bytes.hasRemaining()) out.write(bytes);
            }
            return true;
        });
    }

    /// Deletes the file `relative` in the agent's `home`. A link at the file itself is deleted, and
    /// not what it points to.
    ///
    /// @throws IOException when it is not there, or a link is on the way to it
    static void delete(Path home, Path relative) throws IOException {
        inDirectoryOf(home, relative, (directory, name) -> {
            directory.deleteFile(name);
            return true;
        });
    }

    /// Deletes the directory `relative` in the agent's `home` if it is empty.
    static void deleteEmptyDirectory(Path home, Path relative) throws IOException {
        inDirectoryOf(home, relative, (directory, name) -> {
            try {
                directory.deleteDirectory(name);
            } catch (DirectoryNotEmptyException stillNeeded) {
                // Something else is in it.
            }
            return true;
        });
    }

    private static void requirePlainFile(SecureDirectoryStream<Path> directory, Path name, Path relative) throws IOException {
        BasicFileAttributes found = directory.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).readAttributes();
        if (!found.isRegularFile()) throw new IOException(relative + " in the agent's home is not a plain file");
    }

    private static <T> T inDirectoryOf(Path home, Path relative, InDirectory<T> action) throws IOException {
        for (Path part : relative)
            if (relative.isAbsolute() || part.toString().isEmpty() || part.toString().equals(".") || part.toString().equals(".."))
                throw new IOException(relative + " is not a plain path in the agent's home");
        if (Files.isSymbolicLink(home)) throw new IOException(home + " is a symbolic link");
        try (DirectoryStream<Path> opened = Files.newDirectoryStream(home)) {
            if (!(opened instanceof SecureDirectoryStream<Path> secure))
                throw new IOException("this system cannot open " + home + " without following links");
            return walk(secure, relative, 0, action);
        }
    }

    private static <T> T walk(SecureDirectoryStream<Path> directory, Path relative, int depth, InDirectory<T> action) throws IOException {
        Path part = relative.getName(depth);
        if (depth == relative.getNameCount() - 1) return action.apply(directory, part);
        // Fails when `part` is a link.
        try (SecureDirectoryStream<Path> next = directory.newDirectoryStream(part, LinkOption.NOFOLLOW_LINKS)) {
            return walk(next, relative, depth + 1, action);
        }
    }
}
