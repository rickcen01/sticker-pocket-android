package com.stickerpocket.app;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** GIF89a, one composited canvas at a time. Index zero is transparent on every frame. */
final class GifWriter {
    private final OutputStream out;
    private final int width, height;
    private final Palette palette = new Palette();
    private final int[] keys = new int[8192], codes = new int[8192];

    GifWriter(OutputStream out, int width, int height, long plays) throws IOException {
        this.out = out;
        this.width = width;
        this.height = height;
        out.write("GIF89a".getBytes(StandardCharsets.US_ASCII));
        word(width); word(height);
        out.write(new byte[]{(byte) 0xf0, 0, 0, 0, 0, 0, 0, 0, 0});
        if (plays != 1) {
            out.write(new byte[]{0x21, (byte) 0xff, 11});
            out.write("NETSCAPE2.0".getBytes(StandardCharsets.US_ASCII));
            out.write(3); out.write(1); word(plays == 0 ? 0 : (int) Math.min(65535, plays - 1)); out.write(0);
        }
    }

    void frame(int[] argb, int delayCentis) throws IOException {
        byte[] indexed = palette.index(argb);
        int depth = 1;
        while ((1 << depth) < palette.used) depth++;
        do {
            int duration = Math.min(65535, delayCentis);
            out.write(new byte[]{0x21, (byte) 0xf9, 4, 9});
            word(duration); out.write(0); out.write(0);
            out.write(0x2c); word(0); word(0); word(width); word(height);
            out.write(0x80 | (depth - 1));
            for (int i = 0; i < (1 << depth); i++) {
                int rgb = i < palette.used ? palette.colors[i] : 0;
                out.write(rgb >>> 16); out.write(rgb >>> 8); out.write(rgb);
            }
            compress(indexed, Math.max(2, depth));
            delayCentis -= duration;
        } while (delayCentis > 0);
    }

    void finish() throws IOException { out.write(0x3b); }

    private void word(int n) throws IOException { out.write(n); out.write(n >>> 8); }

    private void compress(byte[] pixels, int minimum) throws IOException {
        out.write(minimum);
        Bits bits = new Bits(out);
        int clear = 1 << minimum, end = clear + 1, next = end + 1, width = minimum + 1;
        Arrays.fill(keys, 0);
        bits.code(clear, width);
        int prefix = pixels[0] & 255;
        for (int i = 1; i < pixels.length; i++) {
            int suffix = pixels[i] & 255;
            int key = ((prefix << 8) | suffix) + 1;
            int slot = (key * 0x9e3779b9) >>> 19;
            while (keys[slot] != 0 && keys[slot] != key) slot = (slot + 1) & 8191;
            if (keys[slot] == key) { prefix = codes[slot]; continue; }
            bits.code(prefix, width);
            // The decoder adds its dictionary entry after reading the following code.
            if (next == (1 << width) && width < 12) width++;
            if (next < 4096) {
                keys[slot] = key;
                codes[slot] = next++;
            } else {
                bits.code(clear, width);
                Arrays.fill(keys, 0);
                next = end + 1;
                width = minimum + 1;
            }
            prefix = suffix;
        }
        bits.code(prefix, width);
        if (next == (1 << width) && width < 12) width++;
        bits.code(end, width);
        bits.finish();
    }

    private static final class Bits {
        final OutputStream out;
        final byte[] block = new byte[255];
        int count, pending, bitCount;
        Bits(OutputStream out) { this.out = out; }
        void code(int value, int width) throws IOException {
            pending |= value << bitCount;
            bitCount += width;
            while (bitCount >= 8) {
                push(pending);
                pending >>>= 8;
                bitCount -= 8;
            }
        }
        void push(int value) throws IOException {
            block[count++] = (byte) value;
            if (count == block.length) flushBlock();
        }
        void flushBlock() throws IOException {
            if (count > 0) { out.write(count); out.write(block, 0, count); count = 0; }
        }
        void finish() throws IOException {
            if (bitCount > 0) push(pending);
            flushBlock();
            out.write(0);
        }
    }

    /** Weighted median cut over a five-bit histogram, using original eight-bit values for the palette. */
    private static final class Palette {
        final int[] count = new int[32768], red = new int[32768], green = new int[32768], blue = new int[32768];
        final int[] bins = new int[32768], colors = new int[256];
        final byte[] mapping = new byte[32768];
        int used;

        static int bin(int color) {
            return ((color >>> 9) & 0x7c00) | ((color >>> 6) & 0x03e0) | ((color >>> 3) & 31);
        }

        byte[] index(int[] pixels) {
            int size = 0;
            for (int c : pixels) {
                if ((c >>> 24) < 128) continue;
                int b = bin(c);
                if (count[b]++ == 0) {
                    bins[size++] = b;
                    red[b] = green[b] = blue[b] = 0;
                }
                red[b] += (c >>> 16) & 255;
                green[b] += (c >>> 8) & 255;
                blue[b] += c & 255;
            }
            used = 1;
            if (size <= 255) {
                for (int i = 0; i < size; i++) color(i, i + 1);
            } else {
                List<Box> boxes = new ArrayList<>();
                boxes.add(new Box(0, size));
                while (boxes.size() < 255) {
                    Box best = null;
                    for (Box box : boxes) if (box.score > 0 && (best == null || box.score > best.score)) best = box;
                    if (best == null) break;
                    boxes.remove(best);
                    int cut = best.split();
                    boxes.add(new Box(best.start, cut));
                    boxes.add(new Box(cut, best.end));
                }
                for (Box box : boxes) color(box.start, box.end);
            }
            byte[] result = new byte[pixels.length];
            for (int i = 0; i < pixels.length; i++) if ((pixels[i] >>> 24) >= 128) result[i] = mapping[bin(pixels[i])];
            for (int i = 0; i < size; i++) count[bins[i]] = 0;
            return result;
        }

        void color(int start, int end) {
            int r = 0, g = 0, b = 0, total = 0;
            for (int i = start; i < end; i++) {
                int bin = bins[i];
                mapping[bin] = (byte) used;
                r += red[bin]; g += green[bin]; b += blue[bin]; total += count[bin];
            }
            colors[used++] = (r / total << 16) | (g / total << 8) | b / total;
        }

        final class Box {
            final int start, end;
            int shift, total;
            long score;
            Box(int start, int end) {
                this.start = start; this.end = end;
                int[] lo = {31,31,31}, hi = {0,0,0};
                for (int i = start; i < end; i++) {
                    int b = bins[i];
                    total += count[b];
                    for (int c = 0; c < 3; c++) {
                        int v = (b >>> (c * 5)) & 31;
                        lo[c] = Math.min(lo[c], v); hi[c] = Math.max(hi[c], v);
                    }
                }
                for (int c = 0; c < 3; c++) {
                    long range = hi[c] - lo[c], weight = range * range * total;
                    if (weight > score) { score = weight; shift = c * 5; }
                }
            }
            int split() {
                int[] weights = new int[32];
                for (int i = start; i < end; i++) weights[(bins[i] >>> shift) & 31] += count[bins[i]];
                int limit = 31;
                while (weights[limit] == 0) limit--;
                int cut = 0, sum = weights[0];
                while (cut < limit - 1 && sum * 2 < total) sum += weights[++cut];
                int left = start;
                for (int i = start; i < end; i++) if (((bins[i] >>> shift) & 31) <= cut) {
                    int temp = bins[left]; bins[left++] = bins[i]; bins[i] = temp;
                }
                return left;
            }
        }
    }
}
