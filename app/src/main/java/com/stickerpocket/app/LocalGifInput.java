package com.stickerpocket.app;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Reads a provider stream in bounded slices, including streams without a known length. */
final class LocalGifInput implements Closeable {
    static final long MAX_BYTES = 40L * 1024 * 1024;
    private final Counted input;
    private final BufferedInputStream buffered;
    private final boolean moving;
    private final long statSize;
    private GifFrameProbe probe;
    private final byte[] chunk = new byte[8192];
    private boolean started, complete, match, header;

    LocalGifInput(InputStream raw, long statSize, boolean moving) {
        this.statSize = statSize;
        this.moving = moving;
        input = new Counted(raw);
        buffered = new BufferedInputStream(input);
    }

    void step() throws IOException {
        if (!started) {
            started = true;
            if (statSize > MAX_BYTES) throw new IOException();
            buffered.mark(6);
            header = readHeader(buffered);
            if (!header) { complete = true; return; }
            buffered.reset();
            if (moving) probe = new GifFrameProbe(buffered);
        }
        if (probe != null) {
            probe.step();
            if (!probe.complete()) return;
            if (!probe.animated()) { complete = true; return; }
            // Bytes read ahead by the parser have already contributed to input.count.
            probe = null;
        }
        if (statSize >= 0 || buffered.read(chunk) == -1) {
            match = true;
            complete = true;
        }
    }

    boolean complete() { return complete; }
    boolean matches() { return complete && match; }
    boolean hasGifHeader() { return header; }
    long size() { return statSize >= 0 ? statSize : input.count; }

    static boolean readHeader(InputStream stream) throws IOException {
        if (stream.read() != 'G' || stream.read() != 'I' || stream.read() != 'F' || stream.read() != '8') return false;
        int version = stream.read();
        return (version == '7' || version == '9') && stream.read() == 'a';
    }

    @Override public void close() throws IOException { buffered.close(); }

    private static final class Counted extends FilterInputStream {
        long count;
        Counted(InputStream input) { super(input); }
        private void add(long n) throws IOException {
            if (n > 0) count += n;
            if (count > MAX_BYTES) throw new IOException("文件超过 40 MiB。");
        }
        @Override public int read() throws IOException {
            int b = in.read();
            if (b >= 0) add(1);
            return b;
        }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int n = in.read(bytes, offset, length);
            add(n);
            return n;
        }
        @Override public long skip(long n) throws IOException {
            long skipped = in.skip(n);
            add(skipped);
            return skipped;
        }
    }
}
