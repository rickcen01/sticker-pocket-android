package com.stickerpocket.app;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Walk RIFF chunk boundaries, including each ANMF's image subchunks. Never hunt tags inside compressed data. */
final class WebpFrameProbe implements FrameProbe {
    private static final int RIFF = 0x52494646, WEBP = 0x57454250, VP8X = 0x56503858;
    private static final int ANIM = 0x414e494d, ANMF = 0x414e4d46, ALPH = 0x414c5048;
    private static final int VP8 = 0x56503820, VP8L = 0x5650384c;
    private final DataInputStream in;
    private final long size;
    private long offset, frameEnd;
    private int canvasW, canvasH, frameW, frameH, frames, steps;
    private boolean animHeader, alpha, image, complete;

    WebpFrameProbe(InputStream stream, long size) {
        this.in = new DataInputStream(new BufferedInputStream(stream, 16 * 1024));
        this.size = size;
    }

    @Override public boolean complete() { return complete; }
    @Override public boolean animated() { return complete && frames >= 2; }

    @Override public void step() throws IOException {
        if (complete) return;
        if (++steps > 100_000) throw new IOException();
        if (steps == 1) {
            if (size < 20 || in.readInt() != RIFF || u32() + 8 != size || in.readInt() != WEBP) throw new IOException();
            offset = 12;
            return;
        }
        if (frameEnd != 0 && offset == frameEnd) {
            if (!image) throw new IOException();
            frames++;
            frameEnd = 0;
        }
        if (offset == size) {
            if (frameEnd != 0 || !animHeader || frames == 0) throw new IOException();
            complete = true;
            return;
        }
        long limit = frameEnd == 0 ? size : frameEnd;
        if (offset + 8 > limit) throw new IOException();
        int tag = in.readInt();
        long length = u32();
        long padded = length + (length & 1);
        long end = offset + 8 + padded;
        if (end > limit) throw new IOException();
        if (offset == 12) {
            if (tag == VP8 || tag == VP8L) {
                complete = true; // Simple still WebP; sampled decoding checks the image itself.
                return;
            }
            if (tag != VP8X || length != 10) throw new IOException();
            int flags = in.readUnsignedByte();
            if ((flags & 0xc1) != 0 || u24() != 0) throw new IOException();
            canvasW = u24() + 1;
            canvasH = u24() + 1;
            if ((flags & 2) == 0) complete = true; // Extended still. No WebP animation flag.
        } else if (frameEnd != 0) {
            int consumed = 0;
            if (tag == ALPH) {
                if (alpha || image || length < 1) throw new IOException();
                alpha = true;
            } else if (tag == VP8 || tag == VP8L) {
                if (image || tag == VP8L && alpha) throw new IOException();
                consumed = checkFrameImage(tag, length);
                image = true;
            } else if (tag == ANIM || tag == ANMF || tag == VP8X) throw new IOException();
            skip(padded - consumed);
        } else if (tag == ANIM) {
            if (animHeader || length != 6) throw new IOException();
            animHeader = true;
            skip(padded);
        } else if (tag == ANMF) {
            if (!animHeader || length < 24 || (length & 1) != 0) throw new IOException();
            long x = 2L * u24(), y = 2L * u24();
            frameW = u24() + 1;
            frameH = u24() + 1;
            u24(); // Frame duration.
            if (x + frameW > canvasW || y + frameH > canvasH || (in.readUnsignedByte() & 0xfc) != 0) throw new IOException();
            offset += 24;
            frameEnd = end;
            alpha = image = false;
            return;
        } else {
            if (tag == VP8X || tag == VP8 || tag == VP8L || tag == ALPH) throw new IOException();
            skip(padded);
        }
        offset = end;
    }

    private int checkFrameImage(int tag, long length) throws IOException {
        if (tag == VP8L) {
            if (length <= 5 || in.readUnsignedByte() != 0x2f) throw new IOException();
            long bits = u32();
            if ((bits >>> 29) != 0 || (bits & 0x3fff) + 1 != frameW || ((bits >>> 14) & 0x3fff) + 1 != frameH) throw new IOException();
            return 5;
        }
        if (length <= 10) throw new IOException();
        int frameTag = u24();
        if ((frameTag & 1) != 0 || u24() != 0x2a019d) throw new IOException();
        int w = Short.toUnsignedInt(Short.reverseBytes(in.readShort()));
        int h = Short.toUnsignedInt(Short.reverseBytes(in.readShort()));
        if ((w & 0x3fff) != frameW || (h & 0x3fff) != frameH || (frameTag >>> 5) > length - 10) throw new IOException();
        return 10;
    }

    private int u24() throws IOException {
        return in.readUnsignedByte() | in.readUnsignedByte() << 8 | in.readUnsignedByte() << 16;
    }
    private long u32() throws IOException { return Integer.toUnsignedLong(Integer.reverseBytes(in.readInt())); }
    private void skip(long n) throws IOException {
        if (n < 0 || n > Integer.MAX_VALUE || in.skipBytes((int) n) != n) throw new IOException();
    }
    @Override public void close() throws IOException { in.close(); }
}
