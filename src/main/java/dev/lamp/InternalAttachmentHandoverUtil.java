package dev.lamp;

import dev.cli.CliCommand;
import dev.cli.LampAttachment;
import dev.cli.LampPrompt;
import sprouts.Tuple;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/// Hands the session the attachments whose content a program has in memory.
///
/// A prompt goes to the engine as one line of JSON, and from there over the session's control
/// socket. Both take 32 MiB at most, and one attachment may have twice that. So the content is
/// written into a directory of its own under the lamp's `.oillamp/handover`, which only this user can read
/// and the sandbox never sees, and the prompt names the files there. The session has copied them by the
/// time the engine answers, and they are deleted then, also when the prompt was refused.
///
/// What a program leaves when it dies in between is deleted with the next prompt that brings content, once
/// it is an hour old, and by the engine when a session starts.
final class InternalAttachmentHandoverUtil {

    private static final Duration SURELY_OVER = Duration.ofHours(1);

    private InternalAttachmentHandoverUtil() {}

    /// What runs a command.
    interface Running<T> {
        T run(CliCommand command) throws IOException, InterruptedException;
    }

    /// Runs `command`, in which every attachment is a file on this computer.
    ///
    /// @throws IOException when the content could not be written, or as `running` does
    static <T> T with(CliCommand command, Running<T> running) throws IOException, InterruptedException {
        Optional<LampPrompt> given = promptOf(command).filter(InternalAttachmentHandoverUtil::bringsContent);
        Path state = lampOf(command).resolve(".oillamp");
        // Where there is no lamp, the engine says so.
        if (given.isEmpty() || !Files.isDirectory(state, LinkOption.NOFOLLOW_LINKS)) return running.run(command);
        Path handover = Files.createDirectories(state.resolve("handover"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        deleteAbandoned(handover);
        Path directory = Files.createTempDirectory(handover, "prompt-");
        try {
            return running.run(with(command, onDisk(given.get(), directory)));
        } catch (UncheckedIOException notWritten) {
            throw notWritten.getCause();
        } finally {
            delete(directory);
        }
    }

    private static Path lampOf(CliCommand command) {
        return switch (command) {
            case CliCommand.Agent.Prompt prompt -> prompt.lamp();
            case CliCommand.Agent.Prompt.NoWait prompt -> prompt.lamp();
            default -> Path.of("");
        };
    }

    private static Optional<LampPrompt> promptOf(CliCommand command) {
        return switch (command) {
            case CliCommand.Agent.Prompt(var _, CliCommand.Agent.Prompt.Source.FromStandardInput input) -> input.prompt();
            case CliCommand.Agent.Prompt.NoWait(var _, CliCommand.Agent.Prompt.Source.FromStandardInput input) -> input.prompt();
            default -> Optional.empty();
        };
    }

    private static CliCommand with(CliCommand command, LampPrompt prompt) {
        var source = new CliCommand.Agent.Prompt.Source.FromStandardInput(prompt);
        return command instanceof CliCommand.Agent.Prompt.NoWait noWait
                ? new CliCommand.Agent.Prompt.NoWait(noWait.lamp(), source) : new CliCommand.Agent.Prompt(lampOf(command), source);
    }

    private static boolean bringsContent(LampPrompt prompt) {
        return prompt.attachments().any(attached -> attached instanceof LampAttachment attachment && attachment.source() instanceof LampAttachment.Content)
                || prompt.historyFiles().any(attachment -> attachment.source() instanceof LampAttachment.Content);
    }

    private static LampPrompt onDisk(LampPrompt prompt, Path directory) {
        Tuple<LampPrompt.Attached> attachments = prompt.attachments().map(attached ->
                attached instanceof LampAttachment attachment ? onDisk(attachment, directory) : attached);
        return new LampPrompt(prompt.text(), prompt.placement(), prompt.state(), prompt.messageId(), prompt.context(), prompt.clientTools(),
                attachments, prompt.historyFiles().map(attachment -> onDisk(attachment, directory)), prompt.acceptsFiles(), prompt.whileWorking());
    }

    private static LampAttachment onDisk(LampAttachment attachment, Path directory) {
        return switch (attachment.source()) {
            case LampAttachment.OnDisk _ -> attachment;
            case LampAttachment.Content content -> {
                try (InputStream in = content.open()) {
                    Path file = Files.createTempFile(directory, "file-", "");
                    try (var out = Files.newOutputStream(file, StandardOpenOption.WRITE)) {
                        in.transferTo(out);
                    }
                    yield new LampAttachment(attachment.name(), attachment.mediaType(), file);
                } catch (IOException failed) {
                    throw new UncheckedIOException(failed);
                }
            }
        };
    }

    private static void deleteAbandoned(Path handover) throws IOException {
        Instant over = Instant.now().minus(SURELY_OVER);
        for (Path directory : listed(handover))
            try {
                if (Files.getLastModifiedTime(directory, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(over)) delete(directory);
            } catch (IOException gone) {
                // Another prompt was handed over, and its directory deleted, in between.
            }
    }

    private static void delete(Path directory) {
        try {
            for (Path file : listed(directory)) Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        } catch (IOException left) {
            // It is deleted with a later prompt, or when the next session starts.
        }
    }

    private static List<Path> listed(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            return entries.toList();
        }
    }
}
