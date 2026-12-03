package com.stickerpocket.app;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.CRC32;

/** APNG control/data ordering and checksums. Each step reads at most 16 KiB, including inside one large chunk. */
final class PngFrameProbe implements FrameProbe {
    private static final int IHDR = 0x49484452, IDAT = 0x49444154, IEND = 0x49454e44;
    private static final int ACTL = 0x6163544c, FCTL = 0x6663544c, FDAT = 0x66644154;
    private final DataInputStream in;
    private final long size;
    private final byte[] buffer = new byte[16 * 1024], prefix = new byte[26];
    private final CRC32 crc = new CRC32();
    private long offset, length, read, width, height, declared, frames, sequence;
    private int tag, chunks;
    private boolean payload, idat, idatEnded, defaultHasBytes, frameUsesIdat, frameHasBytes, complete;

    PngFrameProbe(InputStream input, long size) {
        in = new DataInputStream(new BufferedInputStream(input));
        this.size = size;
    }

    @Override public boolean complete() { return complete; }
    @Override public boolean animated() { return complete && frames > 1; }

    @Override public void step() throws IOException {
        if (complete) return;
        if (offset == 0) {
            if (in.readLong() != 0x89504e470d0a1a0aL) throw new IOException();
            offset = 8;
        }
        if (!payload) {
            if (++chunks > 100_000 || size - offset < 12) throw new IOException();
            length = Integer.toUnsignedLong(in.readInt());
            tag = in.readInt();
            if (length > size - offset - 12 || (chunks == 1) != (tag == IHDR)) throw new IOException();
            if (tag == IDAT && declared == 0) {
                // acTL is required before the first IDAT. The PNG's default image passed the Android decoder.
                complete = true;
                return;
            }
            offset += 8;
            read = 0;
            crc.reset();
            for (int shift = 24; shift >= 0; shift -= 8) crc.update(tag >>> shift);
            payload = true;
        }
        int n = (int) Math.min(buffer.length, length - read);
        if (n > 0) {
            in.readFully(buffer, 0, n);
            if (read < prefix.length) {
                System.arraycopy(buffer, 0, prefix, (int) read, (int) Math.min(n, prefix.length - read));
            }
            read += n;
            offset += n;
            crc.update(buffer, 0, n);
            if (read < length) return;
        }
        if (Integer.toUnsignedLong(in.readInt()) != crc.getValue()) throw new IOException();
        offset += 4;
        payload = false;
        if (idat && tag != IDAT) idatEnded = true;
        switch (tag) {
            case IHDR:
                if (length != 13) throw new IOException();
                width = word(0); height = word(4);
                if (width == 0 || height == 0 || width > 16_384 || height > 16_384 || width * height > 40_000_000L) {
                    throw new IOException();
                }
                break;
            case ACTL:
                if (length != 8 || declared != 0 || idat) throw new IOException();
                declared = word(0);
                if (declared == 0 || declared > Integer.MAX_VALUE) throw new IOException();
                break;
            case FCTL:
                if (length != 26 || declared == 0 || frames >= declared || frames > 0 && !frameHasBytes
                        || word(0) != sequence++) throw new IOException();
                long w = word(4), h = word(8), x = word(12), y = word(16);
                if (w == 0 || h == 0 || w + x > width || h + y > height
                        || (prefix[24] & 255) > 2 || (prefix[25] & 255) > 1) throw new IOException();
                frameUsesIdat = !idat;
                if (frameUsesIdat && (w != width || h != height || x != 0 || y != 0)) throw new IOException();
                frames++;
                frameHasBytes = false;
                break;
            case IDAT:
                if (idatEnded) throw new IOException();
                idat = true;
                defaultHasBytes |= length > 0;
                if (frameUsesIdat) frameHasBytes |= length > 0;
                break;
            case FDAT:
                if (!defaultHasBytes || frames == 0 || frameUsesIdat || length < 4 || word(0) != sequence++) throw new IOException();
                frameHasBytes |= length > 4;
                break;
            case IEND:
                if (length != 0 || offset != size || !defaultHasBytes || !frameHasBytes || frames != declared) throw new IOException();
                complete = true;
                break;
            default:
                break;
        }
    }

    private long word(int i) {
        return ((prefix[i] & 255L) << 24) | ((prefix[i + 1] & 255L) << 16)
                | ((prefix[i + 2] & 255L) << 8) | (prefix[i + 3] & 255L);
    }

    @Override public void close() throws IOException { in.close(); }
}
