package dev.cli;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;

/// A file that a client gives the agent with a message, with [LampPrompt#withAttachments]: one on this
/// computer, or content the client has in memory, such as what it received over a network.
///
/// The lamp copies it as it accepts the run, so the client may change or delete its own file
/// afterwards. What the conversation then has is a [LampFile], which the lamp keeps.
///
/// @param name      the name the agent and people see, such as `holiday.jpg`. Made a plain file
///                  name: of a path the last part, without characters that are not shown
/// @param mediaType what kind of file it is, such as `image/jpeg`; `application/octet-stream` for
///                  text that is no media type
/// @param source    where its content is
public record LampAttachment(String name, String mediaType, Source source) implements LampPrompt.Attached {

    /// The largest file a message can have, in bytes: 64 MiB.
    public static final int LARGEST = 64 * 1024 * 1024;

    public LampAttachment {
        name = InternalFileNameUtil.safe(name);
        mediaType = InternalFileNameUtil.mediaType(mediaType);
    }

    /// The file at `file` on this computer, under another name or with another media type than [#of(Path)]
    /// gives it.
    public LampAttachment(String name, String mediaType, Path file) { this(name, mediaType, new OnDisk(file)); }

    /// `file` under its own name, with the media type files with such an ending usually have.
    public static LampAttachment of(Path file) {
        Path name = file.getFileName();
        String called = name == null ? "" : name.toString();
        return new LampAttachment(called, InternalFileNameUtil.mediaTypeOf(called), file);
    }

    /// A file with a copy of `content`, which needs no file on this computer.
    public static LampAttachment of(String name, String mediaType, byte[] content) {
        return new LampAttachment(name, mediaType, new Content(content.clone()));
    }

    /// Where the content of an attachment is. Both can be read again, so that a prompt can be sent again.
    public sealed interface Source {}

    /// In a file on this computer, read when the lamp accepts the run.
    ///
    /// @param file made absolute
    public record OnDisk(Path file) implements Source {
        public OnDisk { file = file.toAbsolutePath(); }
    }

    /// In memory. Equal to another one with the same bytes; as text it only says how many there are, so
    /// that nobody's file gets into a log.
    public static final class Content implements Source {
        private final byte[] bytes;

        /// @param bytes not changed by anyone from now on
        private Content(byte[] bytes) { this.bytes = bytes; }

        static Content ofBase64(String text) { return new Content(Base64.getDecoder().decode(text)); }

        String base64() { return Base64.getEncoder().encodeToString(bytes); }

        /// How many bytes it has.
        public int size() { return bytes.length; }

        /// The bytes, from the first, each time it is called. The stream holds nothing that has to be closed.
        public InputStream open() { return new ByteArrayInputStream(bytes); }

        @Override public boolean equals(Object other) { return other instanceof Content content && Arrays.equals(bytes, content.bytes); }

        @Override public int hashCode() { return Arrays.hashCode(bytes); }

        @Override public String toString() { return "Content[" + bytes.length + " bytes]"; }
    }
}
