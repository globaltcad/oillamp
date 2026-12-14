package dev.agui;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/// A request's body, read up to a limit, so that no client can fill this program's memory.
final class LimitedBody extends FilterInputStream {

    /// The body is longer than the limit.
    static final class TooLarge extends IOException {
        private static final long serialVersionUID = 1L;
        TooLarge() { super("the request body is too large"); }
    }

    private long left;

    LimitedBody(InputStream body, long largest) {
        super(body);
        this.left = largest;
    }

    @Override public int read() throws IOException {
        int read = in.read();
        if (read >= 0) count(1);
        return read;
    }

    @Override public int read(byte[] into, int from, int length) throws IOException {
        int read = in.read(into, from, length);
        if (read > 0) count(read);
        return read;
    }

    private void count(int read) throws TooLarge {
        left -= read;
        if (left < 0) throw new TooLarge();
    }

    /// Reads what is left of the body, at most `most` bytes of it, and keeps none of it.
    void throwAway(long most) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long thrown = 0;
        for (int read; thrown < most && (read = in.read(buffer)) >= 0; ) thrown += read;
    }

    /// Leaves the body open: the JSON reader closes what it reads, and the rest may still have to be
    /// [thrown away][#throwAway]. The server closes the body with the request.
    @Override public void close() {}

    @Override public boolean markSupported() { return false; }
}
