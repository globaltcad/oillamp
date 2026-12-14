package dev.agui;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/// What a file's content is, so that a client can put it together from several answers.
///
/// The agent can write into the files of a conversation, so a file's id does not say what is in it now.
/// So the file is read once for its [#etag()], and what is sent of it is compared, block by block before it
/// goes out, with what was read. Bytes sent under an `ETag` are then always those of that
/// content, whatever the agent does meanwhile, and only one block at a time is in memory.
///
/// @param size   how many bytes it has
/// @param etag   the strong `ETag`, made from all of the content
/// @param blocks the hashes of its blocks of [#BLOCK] bytes, the last one shorter
record CheckedContent(long size, String etag, List<String> blocks) {

    private static final int BLOCK = 1024 * 1024;

    static CheckedContent of(InputStream content) throws IOException {
        MessageDigest all = sha256();
        List<String> blocks = new ArrayList<>();
        long size = 0;
        byte[] block;
        while ((block = content.readNBytes(BLOCK)).length > 0) {
            all.update(block);
            blocks.add(hashOf(block));
            size += block.length;
        }
        return new CheckedContent(size, "\"" + HexFormat.of().formatHex(all.digest()) + "\"", List.copyOf(blocks));
    }

    /// Writes `length` bytes from the one at `from` on to `out`.
    ///
    /// @param content the file, opened again
    /// @throws IOException also when the file is not as it was, before any byte that differs is written
    void write(InputStream content, long from, long length, OutputStream out) throws IOException {
        int first = (int) (from / BLOCK);
        content.skipNBytes((long) first * BLOCK);
        long end = from + length;
        for (int i = first; (long) i * BLOCK < end; i++) {
            long start = (long) i * BLOCK;
            byte[] block = content.readNBytes((int) Math.min(BLOCK, size - start));
            if (!hashOf(block).equals(blocks.get(i))) throw new IOException("the file was changed while it was sent");
            int skipped = (int) Math.max(0, from - start);
            out.write(block, skipped, (int) Math.min(block.length, end - start) - skipped);
        }
    }

    private static String hashOf(byte[] block) { return HexFormat.of().formatHex(sha256().digest(block)); }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("every Java runtime has SHA-256", impossible);
        }
    }
}
