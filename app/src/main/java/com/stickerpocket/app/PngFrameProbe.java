package com.stickerpocket.app;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.StringJoiner;
import java.util.zip.CRC32;

/** APNG control/data ordering and checksums. Each step reads at most 16 KiB, including inside one large chunk. */
final class PngFrameProbe implements FrameProbe {
    enum Failure {
        CRC("CRC 校验失败"), LENGTH("文件截断或块长度异常"), ORDER("帧或数据块顺序异常"),
        FRAMES("声明帧数或帧数据不一致"), CONTROL("帧参数异常"), TRAILING("IEND 后有额外字节"),
        LIMIT("超过结构检查上限");

        final String label;
        Failure(String label) { this.label = label; }
    }

    static final class InvalidAnimation extends IOException {
        final Failure reason;
        InvalidAnimation(Failure reason) { this.reason = reason; }
    }

    static final class FailureCounts {
        private final EnumMap<Failure, Integer> counts = new EnumMap<>(Failure.class);

        void add(Failure reason) { counts.merge(reason, 1, Integer::sum); }

        String summary() {
            if (counts.isEmpty()) return "";
            StringJoiner details = new StringJoiner("，", " 其中含 APNG 动画声明的文件：", "。");
            counts.forEach((reason, count) -> details.add(reason.label + " " + count + " 个"));
            return details.toString();
        }
    }

    private static final int IHDR = 0x49484452, IDAT = 0x49444154, IEND = 0x49454e44;
    private static final int ACTL = 0x6163544c, FCTL = 0x6663544c, FDAT = 0x66644154;
    private final DataInputStream in;
    private final long size;
    private final boolean allowCacheTrailer;
    private final boolean includeStill;
    private final MessageDigest cacheDigest;
    private byte[] nativeDigest;
    private final byte[] buffer = new byte[16 * 1024], prefix = new byte[26];
    private final CRC32 crc = new CRC32();
    private long offset, length, read, width, height, declared, frames, sequence, nativeLength;
    private int tag, chunks;
    private boolean payload, idat, idatEnded, defaultHasBytes, frameUsesIdat, frameHasBytes, complete;

    PngFrameProbe(InputStream input, long size) {
        this(input, size, false);
    }

    PngFrameProbe(InputStream input, long size, boolean allowCacheTrailer) {
        this(input, size, allowCacheTrailer, false);
    }

    PngFrameProbe(InputStream input, long size, boolean allowCacheTrailer, boolean includeStill) {
        InputStream buffered = new BufferedInputStream(input);
        cacheDigest = allowCacheTrailer ? sha256() : null;
        // The digest covers only bytes consumed by this parser, even when the stream buffers ahead.
        in = new DataInputStream(cacheDigest == null ? buffered : new DigestInputStream(buffered, cacheDigest));
        this.size = size;
        this.allowCacheTrailer = allowCacheTrailer;
        this.includeStill = includeStill;
    }

    @Override public boolean complete() { return complete; }
    @Override public boolean animated() { return complete && frames > 1; }
    boolean singleFrameApng() { return complete && frames == 1 && declared == 1; }
    /** Length through the CRC of IEND for originals requested by this scan. */
    long nativeLength() { return nativeLength; }
    byte[] nativeDigest() { return nativeDigest == null ? null : nativeDigest.clone(); }

    static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }

    @Override public void step() throws IOException {
        try { readStep(); }
        catch (EOFException truncated) { throw invalid(Failure.LENGTH); }
    }

    private IOException invalid(Failure reason) {
        // Only attribute a failure to APNG after accepting the complete acTL, including its CRC.
        return declared > 0 ? new InvalidAnimation(reason) : new IOException();
    }

    private void readStep() throws IOException {
        if (complete) return;
        if (offset == 0) {
            if (in.readLong() != 0x89504e470d0a1a0aL) throw new IOException();
            offset = 8;
        }
        if (!payload) {
            if (++chunks > 100_000) throw invalid(Failure.LIMIT);
            if (size - offset < 12) throw invalid(Failure.LENGTH);
            length = Integer.toUnsignedLong(in.readInt());
            tag = in.readInt();
            if (length > size - offset - 12) throw invalid(Failure.LENGTH);
            if ((chunks == 1) != (tag == IHDR)) throw invalid(Failure.ORDER);
            if (tag == IDAT && declared == 0 && !includeStill) {
                // acTL must precede the first IDAT. Stop before reading a static image's pixel data.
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
        if (Integer.toUnsignedLong(in.readInt()) != crc.getValue()) throw invalid(Failure.CRC);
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
                if (length != 8) throw invalid(Failure.LENGTH);
                if (declared != 0 || idat) throw invalid(Failure.ORDER);
                long count = word(0);
                if (count == 0 || count > Integer.MAX_VALUE) throw invalid(Failure.FRAMES);
                declared = count;
                break;
            case FCTL:
                if (length != 26) throw invalid(Failure.LENGTH);
                if (declared == 0 || frames >= declared || frames > 0 && !frameHasBytes) throw invalid(Failure.FRAMES);
                if (word(0) != sequence++) throw invalid(Failure.ORDER);
                long w = word(4), h = word(8), x = word(12), y = word(16);
                if (w == 0 || h == 0 || w + x > width || h + y > height
                        || (prefix[24] & 255) > 2 || (prefix[25] & 255) > 1) throw invalid(Failure.CONTROL);
                frameUsesIdat = !idat;
                if (frameUsesIdat && (w != width || h != height || x != 0 || y != 0)) throw invalid(Failure.CONTROL);
                frames++;
                frameHasBytes = false;
                break;
            case IDAT:
                if (idatEnded) throw invalid(Failure.ORDER);
                idat = true;
                defaultHasBytes |= length > 0;
                if (frameUsesIdat) frameHasBytes |= length > 0;
                break;
            case FDAT:
                if (length < 4) throw invalid(Failure.LENGTH);
                if (!defaultHasBytes || frames == 0 || frameUsesIdat || word(0) != sequence++) throw invalid(Failure.ORDER);
                frameHasBytes |= length > 4;
                break;
            case IEND:
                if (length != 0) throw invalid(Failure.LENGTH);
                if (!defaultHasBytes || declared > 0 && !frameHasBytes || frames != declared) throw invalid(Failure.FRAMES);
                if (offset != size && !allowCacheTrailer) throw invalid(Failure.TRAILING);
                if (frames > 1 || includeStill) {
                    nativeLength = offset;
                    if (offset < size) nativeDigest = cacheDigest.digest();
                }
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
