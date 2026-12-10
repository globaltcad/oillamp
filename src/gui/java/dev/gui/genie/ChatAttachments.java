package dev.gui.genie;

import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.cli.LampConversation;
import dev.gui.model.ChatAttachment;
import dev.lamp.Lamp;
import sprouts.Tuple;

/// Files of one conversation live together in its lamp's home, beside loose inbox files.
/// The home is mutable and untrusted: reads and cleanup never follow links inside it.
public final class ChatAttachments {
    private static final Logger LOG = LoggerFactory.getLogger(ChatAttachments.class);
    public static final int MAX_COUNT = 8;
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final long MAX_PIXELS = 16_000_000;
    private static final int PREVIEW = 88;
    private static final LinkOption NO_LINKS = LinkOption.NOFOLLOW_LINKS;
    private static final Path INBOX = Path.of("inbox");
    private static final Path CONVERSATIONS = Path.of("conversations");

    private ChatAttachments() {}

    public static ChatAttachment.Draft prepare(Image image) throws IOException {
        int width = image.getWidth(null), height = image.getHeight(null);
        checkSize(width, height);
        var copy = scaled(image, width, height);
        byte[] bytes = png(copy);
        if (bytes.length > MAX_BYTES) throw new IOException("image exceeds 16 MiB");
        return new ChatAttachment.Draft(UUID.randomUUID(), new ChatAttachment.Image("image.png", Tuple.of(preview(copy))), Tuple.of(bytes), true);
    }

    /// A local file keeps its original bytes. Its optional raster preview is not the payload.
    public static ChatAttachment.Draft prepare(Path file) throws IOException {
        String name = file.getFileName() == null ? "" : file.getFileName().toString();
        segment(name);
        if (!Files.isRegularFile(file) || Files.size(file) > MAX_BYTES) throw new IOException("not a regular file of at most 16 MiB");
        byte[] bytes;
        try (var stream = Files.newInputStream(file)) { bytes = stream.readNBytes(MAX_BYTES + 1); }
        if (bytes.length > MAX_BYTES) throw new IOException("file exceeds 16 MiB");
        return new ChatAttachment.Draft(UUID.randomUUID(), attachment(name, previewOrNone(name, bytes)), Tuple.of(bytes), false);
    }

    private static ChatAttachment attachment(String name, byte[] preview) {
        return preview.length == 0 ? new ChatAttachment.OtherFile(name) : new ChatAttachment.Image(name, Tuple.of(preview));
    }

    private static byte[] previewOrNone(String name, byte[] bytes) {
        try { return previewOf(bytes); }
        catch (IOException | RuntimeException unreadableImage) {
            LOG.debug("Could not decode the preview for chat attachment {}", name, unreadableImage);
            return new byte[0];
        }
    }

    private static void checkSize(int width, int height) throws IOException {
        if (width < 1 || height < 1 || (long) width * height > MAX_PIXELS)
            throw new IOException("image dimensions are unavailable or exceed 16 megapixels");
    }

    private static BufferedImage scaled(Image image, int width, int height) {
        var target = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    private static byte[] png(BufferedImage image) throws IOException {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }

    private static byte[] preview(BufferedImage image) throws IOException {
        double scale = Math.min(1, (double) PREVIEW / Math.max(image.getWidth(), image.getHeight()));
        return png(scaled(image, Math.max(1, (int) (image.getWidth() * scale)), Math.max(1, (int) (image.getHeight() * scale))));
    }

    static String group(LampConversation conversation) {
        return conversation.key().map(key -> "key_" + key.value()).orElseGet(() -> "id_" + conversation.id().value());
    }

    // SSH both for ownership in the sandbox and to keep all writes under its own permissions.
    private static final String ENTER = """
        set -eu
        cd "$HOME"
        enter() {
            [ ! -L "$1" ]
            mkdir -p -- "$1"
            cd -P -- "$1"
        }
        enter inbox
        enter conversations
        enter "$1"
        """;

    static Tuple<ChatAttachment> upload(LampLighter.Lit lamp, String group, String message,
                                        Tuple<ChatAttachment.Draft> drafts) throws IOException, InterruptedException {
        segment(group);
        segment(message);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        execute(lamp, deadline, ENTER + "mkdir -- \"$2\"", Tuple.of(Byte.class), group, message);
        Set<String> reserved = new HashSet<>();
        for (var draft : drafts) if (!draft.clipboardImage()) reserved.add(draft.attachment().name());
        Set<String> used = new HashSet<>();
        int imageNumber = 0;
        Tuple<ChatAttachment> uploaded = Tuple.of(ChatAttachment.class);
        for (ChatAttachment.Draft draft : drafts) {
            String name = draft.attachment().name();
            if (draft.clipboardImage()) {
                do { name = "image-" + ++imageNumber + ".png"; } while (reserved.contains(name));
            } else if (used.contains(name)) {
                name = unusedName(name, draft.id(), reserved, used);
            }
            used.add(name);
            execute(lamp, deadline, ENTER + "[ ! -L \"$2\" ]; cd -P -- \"$2\"; set -C; cat > \"$3\"", draft.bytes(), group, message, name);
            ChatAttachment stored = switch (draft.attachment()) {
                case ChatAttachment.Image image -> new ChatAttachment.Image(name, image.preview());
                case ChatAttachment.OtherFile _ -> new ChatAttachment.OtherFile(name);
            };
            uploaded = uploaded.add(stored);
        }
        return uploaded.sort((a, b) -> a.name().compareTo(b.name()));
    }

    private static String unusedName(String original, UUID id, Set<String> reserved, Set<String> used) {
        int dot = original.lastIndexOf('.');
        String stem = dot > 0 ? original.substring(0, dot) : original;
        String extension = dot > 0 ? original.substring(dot) : "";
        for (int suffix = 2; ; suffix++) {
            String name = stem + " (" + suffix + ")" + extension;
            if (name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 255)
                name = "attachment-" + id + "-" + suffix + (extension.length() < 16 ? extension : "");
            if (!reserved.contains(name) && !used.contains(name)) return name;
        }
    }

    private static void execute(LampLighter.Lit lamp, long deadline, String script, Tuple<Byte> input, String... args)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (System.nanoTime() - deadline >= 0) throw new IOException("chat attachment upload timed out");
        String[] command = new String[4 + args.length];
        command[0] = "sh"; command[1] = "-c"; command[2] = script; command[3] = "sh";
        System.arraycopy(args, 0, command, 4, args.length);
        Process process = lamp.exec(command);
        var writer = new java.util.concurrent.FutureTask<Void>(() -> {
            try (var into = process.getOutputStream()) {
                byte[] buffer = new byte[8192];
                int size = 0;
                for (byte next : input) {
                    buffer[size++] = next;
                    if (size == buffer.length) {
                        into.write(buffer);
                        size = 0;
                    }
                }
                if (size > 0) into.write(buffer, 0, size);
            }
            return null;
        });
        Thread.ofVirtual().name("write chat attachment").start(writer);
        try {
            if (!process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) throw new IOException("chat attachment upload timed out");
            GenieFileTransferUtil.finish(process, "could not transfer chat attachments");
            writer.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (java.util.concurrent.ExecutionException failed) {
            throw new IOException("could not write chat attachment", failed.getCause());
        } catch (java.util.concurrent.TimeoutException failed) {
            throw new IOException("chat attachment upload timed out", failed);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            writer.cancel(true);
        }
    }

    static Tuple<ChatAttachment> read(Path lamp, LampConversation conversation, String message) {
        try {
            Path bucket = segment(group(conversation));
            Path entryId = segment(message);
            return inInbox(lamp, inbox -> {
                try (var group = inbox.newDirectoryStream(bucket, NO_LINKS);
                     var files = group.newDirectoryStream(entryId, NO_LINKS)) {
                    var names = Tuple.of(String.class);
                    for (Path entry : files) {
                        String name = entry.getFileName().toString();
                        if (isAttachmentName(name)) names = names.add(name);
                    }
                    var attachments = Tuple.of(ChatAttachment.class);
                    for (String name : names.sort(String::compareTo)) {
                        Path file = Path.of(name);
                        try {
                            var attrs = files.getFileAttributeView(file, BasicFileAttributeView.class, NO_LINKS).readAttributes();
                            if (!attrs.isRegularFile()) continue;
                        } catch (NoSuchFileException gone) {
                            continue;
                        } catch (IOException unreadable) {
                            LOG.debug("Could not inspect attachment {} for message {}", name, message, unreadable);
                            continue;
                        }
                        byte[] preview;
                        try { preview = readPreview(files, file); }
                        catch (IOException unreadable) {
                            LOG.debug("Could not read attachment {} for the preview of message {}", name, message, unreadable);
                            preview = new byte[0];
                        }
                        attachments = attachments.add(attachment(name, preview));
                        if (attachments.size() == MAX_COUNT) break;
                    }
                    return attachments;
                }
            }).orElseGet(() -> Tuple.of(ChatAttachment.class));
        } catch (IOException | java.nio.file.DirectoryIteratorException unreadable) {
            LOG.debug("Could not list attachments for message {} in conversation {} of lamp {}",
                    message, conversation.id(), lamp.getFileName(), unreadable);
            return Tuple.of(ChatAttachment.class);
        }
    }

    private static byte[] readPreview(SecureDirectoryStream<Path> files, Path file) throws IOException {
        // On Linux a read/write open does not wait for a FIFO's peer if the entry was
        // replaced after the type check. A read-only attachment falls back to a file card.
        try (var channel = files.newByteChannel(file, Set.of(StandardOpenOption.READ, StandardOpenOption.WRITE, NO_LINKS))) {
            long size = channel.size();
            if (size <= 0 || size > MAX_BYTES) return new byte[0];
            return previewOrNone(file.toString(), Channels.newInputStream(channel).readNBytes((int) size));
        }
    }

    private static byte[] previewOf(byte[] bytes) throws IOException {
        try (var input = new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return new byte[0];
            var reader = readers.next();
            try {
                reader.setInput(input);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                checkSize(width, height);
                int step = Math.max(1, Math.max(width, height) / PREVIEW);
                var parameters = reader.getDefaultReadParam();
                parameters.setSourceSubsampling(step, step, 0, 0);
                return preview(reader.read(0, parameters));
            } finally {
                reader.dispose();
            }
        }
    }

    static void removeConversation(Path lamp, LampConversation conversation) throws IOException {
        inInbox(lamp, inbox -> { remove(inbox, segment(group(conversation))); return true; });
    }

    static void removeMessage(Path lamp, String group, String message) throws IOException {
        inInbox(lamp, inbox -> {
            Path bucket = segment(group);
            try (var files = inbox.newDirectoryStream(bucket, NO_LINKS)) {
                remove(files, segment(message));
            } catch (NoSuchFileException absent) {
                return false;
            }
            try { inbox.deleteDirectory(bucket); }
            catch (java.nio.file.DirectoryNotEmptyException | NoSuchFileException kept) { /* Other messages remain. */ }
            return true;
        });
    }

    private static void remove(SecureDirectoryStream<Path> parent, Path name) throws IOException {
        try {
            var attrs = parent.getFileAttributeView(name, BasicFileAttributeView.class, NO_LINKS).readAttributes();
            if (!attrs.isDirectory()) {
                parent.deleteFile(name);
                return;
            }
            try (var children = parent.newDirectoryStream(name, NO_LINKS)) {
                for (Path child : children) remove(children, child.getFileName());
            }
            parent.deleteDirectory(name);
        } catch (NoSuchFileException absent) {
            // Already gone.
        }
    }

    private interface Read<T> { T apply(SecureDirectoryStream<Path> inbox) throws IOException; }

    private static <T> Optional<T> inInbox(Path lamp, Read<T> read) throws IOException {
        Optional<Path> home = Lamp.agentHome(lamp);
        if (home.isEmpty()) return Optional.empty();
        try (DirectoryStream<Path> opened = Files.newDirectoryStream(lamp)) {
            if (!(opened instanceof SecureDirectoryStream<Path> root)) throw new IOException("cannot safely open the inbox");
            try (var agent = root.newDirectoryStream(home.get().getFileName(), NO_LINKS);
                 var inbox = agent.newDirectoryStream(INBOX, NO_LINKS);
                 var conversations = inbox.newDirectoryStream(CONVERSATIONS, NO_LINKS)) {
                return Optional.of(read.apply(conversations));
            }
        } catch (NoSuchFileException absent) {
            return Optional.empty();
        }
    }

    private static Path segment(String name) throws IOException {
        if (!isAttachmentName(name)) throw new IOException("not an inbox path segment");
        return Path.of(name);
    }

    private static boolean isAttachmentName(String name) {
        return GenieFileTransferUtil.isPlainName(name) && !name.contains("\\")
            && name.codePoints().noneMatch(c -> c == 0x2028 || c == 0x2029);
    }
}
