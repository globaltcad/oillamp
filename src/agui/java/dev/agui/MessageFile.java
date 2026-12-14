package dev.agui;

import dev.cli.LampAttachment;
import dev.cli.LampFile;
import dev.cli.LampPrompt;

/// A file of a message a client sent.
sealed interface MessageFile {

    /// The file as the lamp keeps it, or will.
    LampFile file();

    /// The file as a prompt takes it.
    LampPrompt.Attached attached();

    /// Its content came with the message.
    record Sent(LampAttachment attached, LampFile file) implements MessageFile {
        static Sent of(String name, String mediaType, byte[] content) {
            return new Sent(LampAttachment.of(name, mediaType, content), LampFile.of(name, mediaType, content));
        }
    }

    /// The lamp keeps it already, and the message only named it, by an address of this server's.
    record Kept(LampFile file) implements MessageFile {
        @Override public LampPrompt.Attached attached() { return file; }
    }
}
