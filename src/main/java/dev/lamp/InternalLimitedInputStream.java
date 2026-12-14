package dev.lamp;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/// At most the first so many bytes of a stream: a file that grows while it is read ends where it
/// ended when it was opened.
final class InternalLimitedInputStream extends FilterInputStream {

    private long left;

    InternalLimitedInputStream(InputStream in, long most) {
        super(in);
        this.left = most;
    }

    @Override public int read() throws IOException {
        if (left <= 0) return -1;
        int read = super.read();
        if (read >= 0) left--;
        return read;
    }

    @Override public int read(byte[] into, int from, int length) throws IOException {
        if (length == 0) return 0;
        if (left <= 0) return -1;
        int read = super.read(into, from, (int) Math.min(length, left));
        if (read > 0) left -= read;
        return read;
    }

    @Override public long skip(long count) throws IOException {
        long skipped = super.skip(Math.min(count, left));
        left -= skipped;
        return skipped;
    }

    @Override public int available() throws IOException { return (int) Math.min(super.available(), left); }

    @Override public boolean markSupported() { return false; }
}
