package dev.oillamp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import dev.cli.LampAttachment;
import dev.cli.LampFile;
import dev.cli.LampId;
import dev.cli.LampMessage;
import dev.cli.LampPrompt;
import dev.cli.LampTranscript;
import sprouts.Tuple;

/// The files that go with a prompt: copied into the agent's home when the session takes the prompt,
/// and what the agent is told about them.
///
/// Each is at `~/.oillamp/files/<hash>/<name>`, [LampFile#pathInAgentHome()]. The hash is of the
/// content, so the same file sent twice is there once, and two files of one name do not meet.
final class AttachmentUtil {

    /// Pictures larger than this are not shown to the model, and the agent has only their path. pi
    /// makes every picture small enough for the model service, but has to decode it first.
    private static final int LARGEST_PICTURE = 20 * 1024 * 1024;

    private AttachmentUtil() {}

    /// A prompt whose files are in the agent's home.
    ///
    /// @param prompt the prompt. The messages of a history it imports have only files that are there
    /// @param files  the files of its own message
    record Stored(LampPrompt prompt, Tuple<LampFile> files) {}

    /// Copies the files of `prompt` into the agent's home, except those the lamp keeps already.
    ///
    /// @return an error when one of them cannot be read, or is too large. Files copied before it stay,
    ///         and belong to no conversation
    static Result<Stored> stored(LampLayout layout, LampPrompt prompt) {
        Path home = layout.agentDir();
        Set<LampId.File> brought = new HashSet<>();
        for (LampAttachment attachment : prompt.historyFiles()) {
            Result<LampFile> copied = copied(home, attachment);
            if (!(copied instanceof Result.Ok<LampFile>(LampFile file, var _))) return Result.err(copied.problems());
            brought.add(file.id());
        }
        Tuple<LampFile> files = Tuple.of(LampFile.class);
        for (LampPrompt.Attached attached : prompt.attachments()) {
            Result<LampFile> there = switch (attached) {
                case LampAttachment attachment -> copied(home, attachment);
                case LampFile kept -> FilesystemUtil.isPlainFileInAgentHome(home, kept.pathInAgentHome()) ? Result.ok(kept)
                        : Result.err(ProblemCatalogUtil.fileNotTaken(kept.name(), "the lamp no longer has it"));
            };
            if (!(there instanceof Result.Ok<LampFile>(LampFile file, var _))) return Result.err(there.problems());
            files = files.add(file);
        }
        if (!(prompt.placement() instanceof LampPrompt.Placement.Importing(LampTranscript history, var key, var tags)))
            return Result.ok(new Stored(prompt, files));
        LampTranscript complete = new LampTranscript(history.messages().map(message -> withoutMissing(home, message, brought)));
        return Result.ok(new Stored(new LampPrompt(prompt.text(), new LampPrompt.Placement.Importing(complete, key, tags), prompt.state(),
                prompt.messageId(), prompt.context(), prompt.clientTools(), prompt.attachments(), prompt.historyFiles(), prompt.acceptsFiles(), prompt.whileWorking()), files));
    }

    private static Result<LampFile> copied(Path home, LampAttachment attachment) {
        try {
            byte[] content = switch (attachment.source()) {
                case LampAttachment.OnDisk(Path file) -> FilesystemUtil.readGivenFile(home, file, LampAttachment.LARGEST);
                // At most 32 MiB, as it came in the prompt.
                case LampAttachment.Content given -> given.open().readAllBytes();
            };
            LampFile file = LampFile.of(attachment.name(), attachment.mediaType(), content);
            // Not writable, so that the agent makes a copy rather than changing what the conversation shows.
            FilesystemUtil.replaceInAgentHome(home, Path.of(file.pathInAgentHome()), content, PosixMode.of(0444));
            return Result.ok(file);
        } catch (IOException | InvalidPathException failed) {
            return Result.err(ProblemCatalogUtil.fileNotTaken(attachment.name(), ProblemCatalogUtil.reason(failed)));
        }
    }

    /// `message` without the files the lamp does not have. A message that is nothing without them
    /// says that something is missing, as the agent cannot be given an empty one.
    private static LampMessage withoutMissing(Path home, LampMessage message, Set<LampId.File> brought) {
        return switch (message) {
            case LampMessage.ToAgent toAgent -> {
                Tuple<LampFile> there = there(home, toAgent.files(), brought);
                yield new LampMessage.ToAgent(toAgent.id(), toAgent.text().isBlank() && there.isEmpty()
                        ? "[A message with files that are no longer there.]" : toAgent.text(), there);
            }
            case LampMessage.ToolResult result -> new LampMessage.ToolResult(result.id(), result.toolCallId(), result.text(), result.failed(),
                    there(home, result.files(), brought));
            case LampMessage.FromAgent fromAgent -> fromAgent;
        };
    }

    private static Tuple<LampFile> there(Path home, Tuple<LampFile> files, Set<LampId.File> brought) {
        return files.retainIf(file -> brought.contains(file.id()) || FilesystemUtil.isPlainFileInAgentHome(home, file.pathInAgentHome()));
    }

    /// What the agent reads: what the person wrote, and then which files came with it. It is part of
    /// the message in pi's conversation, so the agent knows it in later runs too.
    static String withFiles(String text, Tuple<LampFile> files) {
        if (files.isEmpty()) return text;
        StringBuilder all = new StringBuilder(text);
        if (!text.isBlank()) all.append("\n\n");
        all.append(files.size() == 1 ? "[A file came with this message:" : "[Files came with this message:");
        for (LampFile file : files)
            all.append("\n- ").append(file.name()).append(" (").append(file.mediaType()).append("): /home/agent/").append(file.pathInAgentHome());
        return all.append(']').toString();
    }

    /// `files` as a reply of the session carries them, whose values are text: one line each, the media
    /// type and then the id. Neither holds a line break, and a media type has no spaces.
    static String filesAsText(Tuple<LampFile> files) { return files.mapTo(String.class, file -> file.mediaType() + " " + file.id().value()).join("\n"); }

    /// The files [#filesAsText] wrote.
    static Tuple<LampFile> filesFromText(String text) {
        Tuple<LampFile> files = Tuple.of(LampFile.class);
        for (String line : text.lines().toList())
            files = files.add(new LampFile(new LampId.File(line.substring(line.indexOf(' ') + 1)), line.substring(0, line.indexOf(' '))));
        return files;
    }

    /// A picture for the model, its content as base64, as pi takes it.
    record Picture(String mediaType, String base64) {}

    /// The content of `file` if it is a picture a model can be shown. One the agent has deleted or
    /// changed meanwhile, or that is very large, is none: the run goes on without it.
    static Optional<Picture> picture(LampLayout layout, LampFile file) {
        if (!file.mediaType().startsWith("image/") && !file.mediaType().equals("application/octet-stream")) return Optional.empty();
        try {
            return FilesystemUtil.readBytesInAgentHome(layout.agentDir(), Path.of(file.pathInAgentHome()), LARGEST_PICTURE)
                    .flatMap(content -> pictureType(content).map(type -> new Picture(type, Base64.getEncoder().encodeToString(content))));
        } catch (IOException | InvalidPathException unreadable) {
            return Optional.empty();
        }
    }

    /// The media type of a PNG, JPEG, GIF or WebP picture, by how its content begins. What the sender
    /// said is not relied on: the model service refuses a request whose picture is something else.
    private static Optional<String> pictureType(byte[] content) {
        String start = new String(content, 0, Math.min(content.length, 12), StandardCharsets.ISO_8859_1);
        if (start.startsWith("\u0089PNG\r\n\032\n")) return Optional.of("image/png");
        if (start.startsWith("ÿØÿ")) return Optional.of("image/jpeg");
        if (start.startsWith("GIF87a") || start.startsWith("GIF89a")) return Optional.of("image/gif");
        if (start.startsWith("RIFF") && start.startsWith("WEBP", 8)) return Optional.of("image/webp");
        return Optional.empty();
    }
}
