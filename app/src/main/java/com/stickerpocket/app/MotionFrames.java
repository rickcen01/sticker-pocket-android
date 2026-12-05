package com.stickerpocket.app;

import android.graphics.Bitmap;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.os.Build;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;

/** Decode individual image payloads with Android, composing the source format's frame rectangles and timing. */
final class MotionFrames {
    private static final int IHDR = 0x49484452, IDAT = 0x49444154, IEND = 0x49454e44;
    private static final int ACTL = 0x6163544c, FCTL = 0x6663544c, FDAT = 0x66644154;
    private static final int ANIM = 0x414e494d, ANMF = 0x414e4d46, ALPH = 0x414c5048;
    private final RandomAccessFile in;
    private final File part;
    private final GifConversion.Surface surface;
    private final byte[] buffer = new byte[16 * 1024];

    private MotionFrames(RandomAccessFile in, File part, GifConversion.Surface surface) {
        this.in = in;
        this.part = part;
        this.surface = surface;
    }

    static void write(StickerStore.Item item, GifConversion.Surface surface, File part) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(item.file, "r")) {
            MotionFrames frames = new MotionFrames(in, part, surface);
            if (OriginalImage.PNG.equals(item.mimeType)) frames.png();
            else frames.webp();
        }
    }

    private static final class Range {
        final long start;
        final int length;
        Range(long start, int length) { this.start = start; this.length = length; }
    }

    private void copy(DataOutputStream out, Range range, CRC32 crc) throws IOException {
        in.seek(range.start);
        int left = range.length;
        while (left > 0) {
            GifConversion.checkRunning();
            int size = Math.min(buffer.length, left);
            in.readFully(buffer, 0, size);
            out.write(buffer, 0, size);
            if (crc != null) crc.update(buffer, 0, size);
            left -= size;
        }
    }

    private static final class PngFrame {
        final int w, h, x, y, disposal;
        final double delay;
        final boolean blend;
        final List<Range> data = new ArrayList<>();
        PngFrame(RandomAccessFile in) throws IOException {
            in.readInt(); // Sequence already validated by PngFrameProbe.
            w = in.readInt(); h = in.readInt(); x = in.readInt(); y = in.readInt();
            int numerator = in.readUnsignedShort(), denominator = in.readUnsignedShort();
            delay = numerator * 1000.0 / (denominator == 0 ? 100 : denominator);
            disposal = in.readUnsignedByte();
            blend = in.readUnsignedByte() == 1;
        }
    }

    private void png() throws IOException {
        byte[] header = new byte[13];
        List<Range> colors = new ArrayList<>();
        PngFrame frame = null;
        for (long pos = 8, end = in.length(); pos < end;) {
            GifConversion.checkRunning();
            in.seek(pos);
            int len = in.readInt(), type = in.readInt();
            if (len < 0 || (long) len + 12 > end - pos) throw new IOException("PNG 数据块不完整。");
            switch (type) {
                case IHDR: in.readFully(header); break;
                case ACTL: in.readInt(); surface.start(Integer.toUnsignedLong(in.readInt()), 0); break;
                case FCTL:
                    if (frame != null) drawPng(frame, header, colors);
                    in.seek(pos + 8);
                    frame = new PngFrame(in);
                    break;
                case IDAT: if (frame != null) frame.data.add(new Range(pos + 8, len)); break;
                case FDAT: if (frame != null) frame.data.add(new Range(pos + 12, len - 4)); break;
                case IEND:
                    if (frame != null) drawPng(frame, header, colors);
                    return;
                case 0x504c5445: case 0x74524e53: case 0x73524742: case 0x67414d41:
                case 0x6348524d: case 0x69434350: case 0x73424954:
                    colors.add(new Range(pos, len + 12)); break;
                default: break;
            }
            pos += len + 12L;
        }
    }

    private static CRC32 chunk(DataOutputStream out, int len, int type) throws IOException {
        out.writeInt(len);
        out.writeInt(type);
        CRC32 crc = new CRC32();
        for (int shift = 24; shift >= 0; shift -= 8) crc.update(type >>> shift);
        return crc;
    }

    private void drawPng(PngFrame frame, byte[] header, List<Range> colors) throws IOException {
        try (DataOutputStream out = openFrame()) {
            out.writeLong(0x89504e470d0a1a0aL);
            ByteBuffer.wrap(header).putInt(frame.w).putInt(frame.h);
            CRC32 crc = chunk(out, header.length, IHDR);
            out.write(header); crc.update(header); out.writeInt((int) crc.getValue());
            for (Range color : colors) copy(out, color, null);
            for (Range range : frame.data) {
                crc = chunk(out, range.length, IDAT);
                copy(out, range, crc);
                out.writeInt((int) crc.getValue());
            }
            crc = chunk(out, 0, IEND);
            out.writeInt((int) crc.getValue());
        }
        draw(frame.x, frame.y, frame.w, frame.h, frame.blend, frame.disposal, frame.delay);
    }

    private DataOutputStream openFrame() throws IOException {
        return new DataOutputStream(new BufferedOutputStream(new FileOutputStream(part)));
    }

    private void draw(int x, int y, int w, int h, boolean blend, int disposal, double delay) throws IOException {
        Bitmap image = surface.decode(part);
        try { surface.frame(image, x, y, w, h, blend, disposal, delay); }
        finally { image.recycle(); }
    }

    private int le24() throws IOException {
        return in.readUnsignedByte() | in.readUnsignedByte() << 8 | in.readUnsignedByte() << 16;
    }

    private static void le24(DataOutputStream out, int value) throws IOException {
        out.write(value); out.write(value >>> 8); out.write(value >>> 16);
    }

    private void webp() throws IOException {
        for (long pos = 12, end = in.length(); pos < end;) {
            GifConversion.checkRunning();
            in.seek(pos);
            int type = in.readInt(), len = Integer.reverseBytes(in.readInt());
            if (len < 0 || len + 8L + (len & 1) > end - pos) throw new IOException("WebP 数据块不完整。");
            if (type == ANIM) {
                int bg = Integer.reverseBytes(in.readInt());
                surface.start(Short.toUnsignedInt(Short.reverseBytes(in.readShort())), bg);
            } else if (type == ANMF) {
                int x = 2 * le24(), y = 2 * le24(), w = le24() + 1, h = le24() + 1, delay = le24();
                int flags = in.readUnsignedByte();
                Range data = new Range(pos + 24, len - 16);
                boolean alpha = hasAlphaChunk(data);
                try (DataOutputStream out = openFrame()) {
                    out.writeBytes("RIFF");
                    out.writeInt(Integer.reverseBytes(4 + (alpha ? 18 : 0) + data.length));
                    out.writeBytes("WEBP");
                    if (alpha) {
                        out.writeBytes("VP8X"); out.writeInt(Integer.reverseBytes(10));
                        out.writeInt(0x10000000); le24(out, w - 1); le24(out, h - 1);
                    }
                    copy(out, data, null);
                }
                draw(x, y, w, h, (flags & 2) == 0, flags & 1, delay);
            }
            pos += 8L + len + (len & 1);
        }
    }

    private boolean hasAlphaChunk(Range data) throws IOException {
        for (long pos = data.start, end = pos + data.length; pos < end;) {
            in.seek(pos);
            if (in.readInt() == ALPH) return true;
            long len = Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));
            pos += 8 + len + (len & 1);
        }
        return false;
    }

    static boolean isTimedImage(File source) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(source, "r")) {
            long size = Integer.toUnsignedLong(in.readInt());
            if (in.readInt() != 0x66747970) return false; // ftyp
            if (size == 1) size = in.readLong();
            long start = in.getFilePointer(), end = size == 0 ? in.length() : Math.min(size, in.length());
            for (long pos = start; pos + 4 <= end; pos += 4) {
                int brand = in.readInt();
                if (pos == start + 4) continue; // Minor version is not a brand.
                switch (brand) {
                    case 0x61766973: case 0x6d736631: case 0x68657663: case 0x68657678:
                    case 0x6865766d: case 0x68657673: return true;
                    default: break;
                }
            }
            return false;
        }
    }

    static void writeTimedImage(StickerStore.Item item, GifConversion.Surface surface) throws IOException {
        String unavailable = "系统解码器未提供这张 HEIF / AVIF 的完整动画帧。";
        if (Build.VERSION.SDK_INT < 27) throw new IOException(unavailable);
        MediaExtractor extractor = new MediaExtractor();
        MediaMetadataRetriever decoder = new MediaMetadataRetriever();
        try {
            extractor.setDataSource(item.file.getPath());
            MediaFormat track = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat candidate = extractor.getTrackFormat(i);
                String mime = candidate.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) { track = candidate; extractor.selectTrack(i); break; }
            }
            if (track == null) throw new IOException(unavailable);
            List<Long> times = new ArrayList<>();
            while (extractor.getSampleTime() >= 0) {
                GifConversion.checkRunning();
                times.add(extractor.getSampleTime());
                if (times.size() > 100_000) throw new IOException("动画帧数超出处理范围。");
                if (!extractor.advance()) break;
            }
            if (times.size() < 2) throw new IOException(unavailable);
            Collections.sort(times);
            decoder.setDataSource(item.file.getPath());
            long end = track.containsKey(MediaFormat.KEY_DURATION) ? track.getLong(MediaFormat.KEY_DURATION) : 0;
            surface.start(0, 0);
            for (int i = 0; i < times.size(); i++) {
                GifConversion.checkRunning();
                long time = times.get(i), next = i + 1 < times.size() ? times.get(i + 1) : end;
                if (next <= time && i > 0) next = time + time - times.get(i - 1);
                Bitmap frame = decoder.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST,
                        surface.width, surface.height);
                if (frame == null) throw new IOException(unavailable);
                try { surface.frame(frame, 0, 0, item.width, item.height, false, 0, (next - time) / 1000.0); }
                finally { frame.recycle(); }
            }
        } catch (RuntimeException failure) {
            throw new IOException(unavailable, failure);
        } finally {
            try { decoder.release(); } finally { extractor.release(); }
        }
    }
}
