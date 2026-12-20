package dev.agui;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/// The lamp's desktop as one client watches it: a VNC client that only looks, speaking RFB 3.8
/// over the desktop's Unix socket ([dev.lamp.Lamp#desktop()]), which asks for no password.
///
/// It asks for pixels as plain 32-bit colour ("raw"): over a local socket compression gains
/// nothing. Its own thread reads what the desktop sends into one picture; [#jpeg] makes a JPEG of
/// it for a client. It can ask the desktop to take a size, with the ExtendedDesktopSize extension
/// of RFC 6143, which wayvnc speaks.
final class DesktopView implements AutoCloseable {

    private static final int SECURITY_NONE = 1;
    private static final int ENCODING_RAW = 0, ENCODING_COPY_RECT = 1, ENCODING_DESKTOP_SIZE = -223,
                             ENCODING_EXTENDED_DESKTOP_SIZE = -308;
    /// An extended-desktop-size rectangle whose x says this viewer asked for the size; its y then
    /// says how that went: done, passed on to the compositor, or refused (anything else).
    private static final int ASKED_BY_THIS_VIEWER = 1, SIZE_DONE = 0, SIZE_PASSED_ON = 4;
    private static final float JPEG_QUALITY = 0.7f;

    private final SocketChannel channel;
    private final DataInputStream in;
    private final DataOutputStream out;
    /// The desktop as last received, written only under the lock of this view.
    private BufferedImage screen;
    /// Counts the changes to [#screen], so that a client is sent a picture only after one.
    private long changes;
    /// The value of [#changes] when the desktop last took another size: until it is larger, the
    /// picture is blank.
    private long resizedAt = -1;
    /// The desktop refused the size this view asked for.
    private boolean keptItsSize;
    private int screenId;
    private boolean ended;

    private DesktopView(SocketChannel channel) throws IOException {
        this.channel = channel;
        this.in = new DataInputStream(Channels.newInputStream(channel));
        this.out = new DataOutputStream(new OutputStream() {
            @Override public void write(int b) throws IOException { write(new byte[] {(byte) b}, 0, 1); }
            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                ByteBuffer buffer = ByteBuffer.wrap(bytes, offset, length);
                while (buffer.hasRemaining()) channel.write(buffer);
            }
        });
        handshake();
        int width = in.readUnsignedShort(), height = in.readUnsignedShort();
        in.skipNBytes(16);                               // the server's pixel format; ours follows
        in.skipNBytes(in.readInt());                     // the desktop's name
        screen = new BufferedImage(Math.max(1, width), Math.max(1, height), BufferedImage.TYPE_INT_RGB);
        askForOurPixels();
    }

    /// Connects to the desktop at `socket`, and starts reading it.
    ///
    /// @throws IOException when the socket cannot be reached, or does not speak RFB as expected
    static DesktopView open(Path socket) throws IOException {
        SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX);
        try {
            channel.connect(UnixDomainSocketAddress.of(socket));
            DesktopView view = new DesktopView(channel);
            Thread.ofVirtual().name("desktop for AG-UI").start(view::read);
            return view;
        } catch (IOException | RuntimeException failed) {
            channel.close();
            throw failed;
        }
    }

    /// Asks the desktop to take `width` by `height` pixels. The request goes out in one write:
    /// wayvnc misreads one that arrives in pieces.
    void askForSize(int width, int height) throws IOException {
        int w = Math.clamp(width, 1, 0xffff), h = Math.clamp(height, 1, 0xffff), id;
        synchronized (this) {
            keptItsSize = false;
            id = screenId;
        }
        send(new byte[] {(byte) 251, 0, (byte) (w >> 8), (byte) w, (byte) (h >> 8), (byte) h, 1, 0,
                         (byte) (id >> 24), (byte) (id >> 16), (byte) (id >> 8), (byte) id, 0, 0, 0, 0,
                         (byte) (w >> 8), (byte) w, (byte) (h >> 8), (byte) h, 0, 0, 0, 0});
    }

    /// Waits up to `limit` until the desktop has `width` by `height` pixels and was drawn at that
    /// size, or refused to take them, as a recorded desktop does, or the view ended.
    synchronized void awaitSize(int width, int height, Duration limit) throws InterruptedException {
        long until = System.nanoTime() + limit.toNanos();
        while (!ended && !keptItsSize && (screen.getWidth() != width || screen.getHeight() != height || changes <= resizedAt)) {
            long left = until - System.nanoTime();
            if (left <= 0) return;
            wait(Math.max(1, left / 1_000_000));
        }
    }

    /// The number of changes so far, after waiting up to `limit` for one after `seen`.
    ///
    /// @throws IOException once the desktop has gone
    synchronized long awaitChange(long seen, Duration limit) throws IOException, InterruptedException {
        long until = System.nanoTime() + limit.toNanos();
        while (!ended && changes == seen) {
            long left = until - System.nanoTime();
            if (left <= 0) break;
            wait(Math.max(1, left / 1_000_000));
        }
        if (ended) throw new IOException("the desktop closed the connection");
        return changes;
    }

    /// The desktop as a JPEG picture, made smaller if needed to fit `width` by `height`.
    byte[] jpeg(int width, int height) throws IOException {
        BufferedImage picture;
        synchronized (this) {
            double scale = Math.min(1, Math.min((double) width / screen.getWidth(), (double) height / screen.getHeight()));
            int w = Math.max(1, (int) Math.round(screen.getWidth() * scale)), h = Math.max(1, (int) Math.round(screen.getHeight() * scale));
            picture = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            var drawing = picture.createGraphics();
            drawing.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            drawing.drawImage(screen, 0, 0, w, h, null);
            drawing.dispose();
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(bytes)) {
            ImageWriteParam parameters = writer.getDefaultWriteParam();
            parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            parameters.setCompressionQuality(JPEG_QUALITY);
            writer.setOutput(stream);
            writer.write(null, new IIOImage(picture, null, null), parameters);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    @Override public void close() {
        try {
            channel.close();
        } catch (IOException alreadyClosed) {
            // Closing is all that was wanted.
        }
    }

    // ─── the protocol ──────────────────────────────────────────────────────────────────────

    private void handshake() throws IOException {
        String version = new String(in.readNBytes(12), StandardCharsets.US_ASCII);
        if (!version.startsWith("RFB 003."))
            throw new IOException("the desktop socket does not speak VNC (it said \"" + version.strip() + "\")");
        out.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
        int offered = in.readUnsignedByte();
        if (offered == 0) throw new IOException("the desktop refused the connection");
        boolean none = false;
        for (int i = 0; i < offered; i++) none |= in.readUnsignedByte() == SECURITY_NONE;
        if (!none) throw new IOException("the desktop asks for a password, which a lamp's desktop never does");
        out.writeByte(SECURITY_NONE);
        if (in.readInt() != 0) throw new IOException("the desktop refused the connection");
        out.writeByte(1);                                // shared: other viewers stay connected
    }

    /// 32 bits per pixel, little-endian, red in bits 16 to 23: the int layout of a `TYPE_INT_RGB`
    /// image, so raw pixels are copied without converting them.
    private void askForOurPixels() throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(message);
        data.write(new byte[] {0, 0, 0, 0, 32, 24, 0, 1, 0, (byte) 255, 0, (byte) 255, 0, (byte) 255, 16, 8, 0, 0, 0, 0});
        data.write(new byte[] {2, 0, 0, 4});
        data.writeInt(ENCODING_RAW);
        data.writeInt(ENCODING_COPY_RECT);
        data.writeInt(ENCODING_DESKTOP_SIZE);
        data.writeInt(ENCODING_EXTENDED_DESKTOP_SIZE);
        send(message.toByteArray());
        requestUpdate(false);
    }

    private void requestUpdate(boolean incremental) throws IOException {
        int width, height;
        synchronized (this) {
            width = screen.getWidth();
            height = screen.getHeight();
        }
        send(new byte[] {3, (byte) (incremental ? 1 : 0), 0, 0, 0, 0, (byte) (width >> 8), (byte) width, (byte) (height >> 8), (byte) height});
    }

    private void send(byte[] message) throws IOException {
        synchronized (out) {
            out.write(message);
        }
    }

    private void read() {
        try {
            while (true) {
                int type = in.readUnsignedByte();
                switch (type) {
                    case 0 -> {
                        boolean resized = update();
                        requestUpdate(!resized);
                    }
                    case 1 -> { in.skipNBytes(3); in.skipNBytes(6L * in.readUnsignedShort()); }
                    case 2 -> { }                        // the bell
                    case 3 -> { in.skipNBytes(3); in.skipNBytes(Integer.toUnsignedLong(in.readInt())); }
                    default -> throw new IOException("the desktop sent a message a viewer does not know (" + type + ")");
                }
            }
        } catch (IOException ended) {
            // The desktop went away, or the view was closed.
        } finally {
            close();
            synchronized (this) {
                ended = true;
                notifyAll();
            }
        }
    }

    /// Reads one update of the desktop.
    ///
    /// @return whether the desktop took another size, after which the whole of it is asked for
    private boolean update() throws IOException {
        in.skipNBytes(1);
        int rectangles = in.readUnsignedShort();
        boolean resized = false;
        for (int i = 0; i < rectangles; i++) {
            int x = in.readUnsignedShort(), y = in.readUnsignedShort();
            int width = in.readUnsignedShort(), height = in.readUnsignedShort();
            int encoding = in.readInt();
            switch (encoding) {
                case ENCODING_RAW -> raw(x, y, width, height);
                case ENCODING_COPY_RECT -> copy(in.readUnsignedShort(), in.readUnsignedShort(), x, y, width, height);
                case ENCODING_DESKTOP_SIZE -> resized |= resize(width, height);
                case ENCODING_EXTENDED_DESKTOP_SIZE -> {
                    int screens = in.readUnsignedByte();
                    in.skipNBytes(3);
                    for (int s = 0; s < screens; s++) {
                        int id = in.readInt();
                        in.skipNBytes(12);
                        if (s == 0) synchronized (this) { screenId = id; }
                    }
                    if (x == ASKED_BY_THIS_VIEWER && y != SIZE_DONE) {
                        if (y != SIZE_PASSED_ON) synchronized (this) { keptItsSize = true; notifyAll(); }
                    } else {
                        resized |= resize(width, height);
                    }
                }
                default -> throw new IOException("the desktop sent pixels in an encoding this viewer did not ask for (" + encoding + ")");
            }
        }
        synchronized (this) {
            changes++;
            notifyAll();
        }
        return resized;
    }

    private synchronized boolean resize(int width, int height) {
        if (width == screen.getWidth() && height == screen.getHeight()) return false;
        screen = new BufferedImage(Math.max(1, width), Math.max(1, height), BufferedImage.TYPE_INT_RGB);
        resizedAt = changes;
        return true;
    }

    private void raw(int x, int y, int width, int height) throws IOException {
        byte[] bytes = in.readNBytes(width * height * 4);
        if (bytes.length < width * height * 4) throw new EOFException();
        synchronized (this) {
            int[] pixels = ((DataBufferInt) screen.getRaster().getDataBuffer()).getData();
            int stride = screen.getWidth();
            for (int row = 0; row < height && y + row < screen.getHeight(); row++) {
                int from = row * width * 4;
                int to = (y + row) * stride + x;
                for (int column = 0; column < width && x + column < stride; column++, from += 4)
                    pixels[to + column] = (bytes[from] & 0xff) | (bytes[from + 1] & 0xff) << 8 | (bytes[from + 2] & 0xff) << 16;
            }
        }
    }

    private synchronized void copy(int fromX, int fromY, int x, int y, int width, int height) {
        screen.getRaster().setDataElements(x, y, screen.getRaster().getDataElements(fromX, fromY, width, height, null));
    }
}
