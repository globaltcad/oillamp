package dev.cli;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/// A file in a conversation, which the lamp keeps: one a client [attached][LampAttachment] to a
/// message, in its [LampMessage.ToAgent], or one the agent sent, in the [LampMessage.ToolResult] of
/// its tool `send_file`.
///
/// This says which file it is. `Lamp#openFile` reads it, and [LampPrompt#withAttachments] sends it
/// again with another message.
///
/// @param id        the file's id, which its content and its name make
/// @param mediaType what kind of file it is, such as `image/jpeg`, as whoever sent it said. A
///                  program that opens the file should not rely on it
public record LampFile(LampId.File id, String mediaType) implements LampPrompt.Attached {

    public LampFile { mediaType = InternalFileNameUtil.mediaType(mediaType); }

    /// The file the lamp keeps when it is given `content` under `name`, so that a client knows it
    /// before the lamp has it.
    public static LampFile of(String name, String mediaType, byte[] content) {
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)).substring(0, LampId.File.HASH_LENGTH);
            return new LampFile(new LampId.File(hash + "/" + InternalFileNameUtil.safe(name)), mediaType);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("every Java has SHA-256", impossible);
        }
    }

    /// The file's name, such as `holiday.jpg`: a plain file name.
    public String name() { return id.name(); }

    /// Where the file is in the agent's home, relative to it.
    public String pathInAgentHome() { return ".oillamp/files/" + id.value(); }
}
