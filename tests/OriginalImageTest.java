package com.stickerpocket.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

import static com.stickerpocket.app.PngFrameProbeTest.bytes;
import static com.stickerpocket.app.PngFrameProbeTest.chunk;
import static com.stickerpocket.app.PngFrameProbeTest.control;
import static com.stickerpocket.app.PngFrameProbeTest.n;

public final class OriginalImageTest {
    // Actual 4x4 red/green/blue frames, encoded both lossless and lossy from synthetic solid colors.
    private static final String LOSSLESS = "UklGRrQAAABXRUJQVlA4WAoAAAACAAAAAwAAAwAAQU5JTQYAAAAAAAAAAABBTk1GKAAAAAAAAAAAAAMAAAMAAGQAAAJWUDhMDwAAAC8DwAAABxD9j/4HIqL/AQBBTk1GKAAAAAAAAAAAAAMAAAMAAGQAAABWUDhMDwAAAC8DwAAAB1DAiP4HIqL/AQBBTk1GKAAAAAAAAAAAAAMAAAMAAGQAAABWUDhMDwAAAC8DwAAABxDR//4HIqL/AQA=";
    private static final String LOSSY = "UklGRhQBAABXRUJQVlA4WAoAAAACAAAAAwAAAwAAQU5JTQYAAAAAAAAAAABBTk1GSgAAAAAAAAAAAAMAAAMAAGQAAAJWUDggMgAAADABAJ0BKgQABAABQCYloAADcAD+8ut///mwP/bz/wR6Af//0uD//pcH//S4P/SkAAAAQU5NRkgAAAAAAAAAAAADAAADAABkAAAAVlA4IDAAAAA0AQCdASoEAAQAAAAmJaAAA3AA/vNpl//5sD/yD/5B9/v//00j/+mkf/00j5TQAABBTk1GRgAAAAAAAAAAAAMAAAMAAGQAAABWUDggLgAAADQBAJ0BKgQABAAAACYloAADcAD++1Xj//9Lg//6XB//0uD/0uD/+tXlV6yroAA=";
    private static final String STILL = "UklGRhwAAABXRUJQVlA4TA8AAAAvA8AAAAcQ/Y/+ByKi/wEA";

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }

    private static void write32(byte[] data, int at, int length) {
        for (int i = 0; i < 4; i++) data[at + i] = (byte) (length >>> (8 * i));
    }

    private static boolean animated(byte[] data) throws IOException {
        try (FrameProbe probe = new WebpFrameProbe(new ByteArrayInputStream(data), data.length)) {
            while (!probe.complete()) {
                probe.step(); // Stop and resume after every chunk, as on a Binder page boundary.
            }
            return probe.animated();
        }
    }

    private static void damaged(byte[] input) throws IOException {
        try {
            animated(input);
            throw new AssertionError("Accepted a broken WebP frame layout");
        } catch (IOException expected) { }
    }

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    private static boolean includesPng(OriginalImage.Search source, boolean onlyMoving, byte[] png) throws IOException {
        String mime = OriginalImage.mime(png, png.length);
        if (!source.accepts(mime, onlyMoving)) return false;
        if (!source.needsFrameStructure(mime, onlyMoving)) return true;
        boolean animated = PngFrameProbeTest.moving(png);
        return !source.requiresMultipleFrames(mime, onlyMoving) || animated;
    }

    private static void checkPngSources() throws IOException {
        byte[] head = bytes(new byte[]{-119,80,78,71,13,10,26,10}, chunk("IHDR", bytes(n(1), n(1), new byte[]{8,2,0,0,0})));
        byte[] pixels = Base64.getDecoder().decode("eJxj4BKRAwAAaAA9"); // One filtered RGB scanline.
        byte[] idat = chunk("IDAT", pixels), end = chunk("IEND", new byte[0]);
        byte[] still = bytes(head, idat, end);
        byte[] single = bytes(head, chunk("acTL", bytes(n(1), n(0))), control(0), idat, end);
        byte[] multiple = bytes(head, chunk("acTL", bytes(n(2), n(0))), control(0), idat,
                control(1), chunk("fdAT", bytes(n(2), pixels)), end);
        for (boolean onlyMoving : new boolean[]{false, true}) {
            OriginalImage.Search all = OriginalImage.Search.ALL_DOUYIN_IMAGES;
            check(includesPng(all, onlyMoving, multiple));
            check(includesPng(all, onlyMoving, still) == !onlyMoving && includesPng(all, onlyMoving, single) == !onlyMoving);
            check(all.accepts(OriginalImage.JPEG, onlyMoving) == !onlyMoving && all.accepts(OriginalImage.HEIF, onlyMoving) == !onlyMoving);
            OriginalImage.Search cache = OriginalImage.Search.CACHED_ANIMATIONS;
            check(includesPng(cache, onlyMoving, multiple));
            check(!includesPng(cache, onlyMoving, still) && !includesPng(cache, onlyMoving, single));
            check(!includesPng(OriginalImage.Search.GIF_ONLY, onlyMoving, multiple));
            check(includesPng(OriginalImage.Search.PUBLIC_ORIGINALS, onlyMoving, multiple));
            check(includesPng(OriginalImage.Search.PUBLIC_ORIGINALS, onlyMoving, still) == !onlyMoving);
            try {
                includesPng(cache, onlyMoving, Arrays.copyOf(multiple, multiple.length - 1));
                throw new AssertionError("Accepted a truncated APNG");
            } catch (IOException expected) { }
        }

        // A large static PNG is ruled out as soon as IDAT starts. Reading its pixels or
        // trailing ancillary chunks would waste the shared scan budget on a non-candidate.
        byte[] largeStill = bytes(head, idat, chunk("qaQA", new byte[256 * 1024]), end);
        ByteArrayInputStream input = new ByteArrayInputStream(largeStill);
        try (FrameProbe probe = new PngFrameProbe(input, largeStill.length)) {
            int steps = 0;
            while (!probe.complete()) { probe.step(); steps++; }
            check(!probe.animated() && steps <= 2 && largeStill.length - input.available() <= 16 * 1024);
        }
    }

    public static void main(String[] args) throws IOException {
        OriginalImage.Search old = OriginalImage.Search.GIF_ONLY, cache = OriginalImage.Search.CACHED_ANIMATIONS;
        OriginalImage.Search albums = OriginalImage.Search.PUBLIC_ORIGINALS;
        check(old.accepts(OriginalImage.GIF,false) && !old.needsFrameStructure(OriginalImage.GIF,false));
        check(!old.accepts(OriginalImage.WEBP,false) && !old.accepts(OriginalImage.PNG,true));
        check(cache.accepts(OriginalImage.GIF,false) && cache.needsFrameStructure(OriginalImage.GIF,false)
                && !cache.requiresMultipleFrames(OriginalImage.GIF,false) && cache.requiresMultipleFrames(OriginalImage.GIF,true));
        check(cache.accepts(OriginalImage.WEBP,false) && cache.needsFrameStructure(OriginalImage.WEBP,false)
                && cache.requiresMultipleFrames(OriginalImage.WEBP,false) && !cache.accepts(OriginalImage.JPEG,false)
                && !cache.accepts(null,false));
        checkPngSources();
        check(albums.accepts(OriginalImage.PNG,true) && albums.needsFrameStructure(OriginalImage.PNG,true)
                && !albums.requiresMultipleFrames(OriginalImage.WEBP,false) && !albums.accepts(OriginalImage.JPEG,true));
        check(OriginalImage.GIF.equals(OriginalImage.mime(ascii("GIF89a"), 6)));
        check(OriginalImage.JPEG.equals(OriginalImage.mime(new byte[]{-1,-40,-1}, 3)));
        check(OriginalImage.PNG.equals(OriginalImage.mime(new byte[]{-119,80,78,71,13,10,26,10}, 8)));
        check(OriginalImage.mime(ascii("RIFFABCDAVI "), 12) == null);
        check(OriginalImage.mime(ascii("PNG image.GIF"), 12) == null);
        check(OriginalImage.mime(ascii("GIF89a"), 5) == null);
        byte[] lossless = Base64.getDecoder().decode(LOSSLESS);
        check(OriginalImage.WEBP.equals(OriginalImage.mime(lossless, 12)));
        check(animated(lossless) && animated(Base64.getDecoder().decode(LOSSY)));
        check(!animated(Base64.getDecoder().decode(STILL)));
        byte[] one = Arrays.copyOf(lossless, 92); // End of the first complete ANMF.
        write32(one, 4, one.length - 8);
        check(!animated(one));
        byte[] bad = lossless.clone();
        write32(bad, 48, 400_000); // First frame is larger than its RIFF.
        damaged(bad);
        bad = lossless.clone();
        bad[76] = 0; // First VP8L frame has no valid signature.
        damaged(bad);
        bad = lossless.clone();
        bad[58] = 100; // Frame width exceeds the VP8X canvas.
        damaged(bad);
        bad = lossless.clone();
        bad[44] = 'X'; bad[92] = 'X'; bad[140] = 'X'; // ANMF-looking payload only within unknown top-level chunks.
        damaged(bad);
        damaged(Arrays.copyOf(lossless, lossless.length - 1));
        // ANMF words in a metadata payload must never appear to be extra animation frames.
        ByteArrayOutputStream meta = new ByteArrayOutputStream();
        meta.write(one);
        meta.write(ascii("XMP "));
        meta.write(new byte[]{8,0,0,0});
        meta.write(ascii("ANMFANMF"));
        byte[] withMetadata = meta.toByteArray();
        write32(withMetadata, 4, withMetadata.length - 8);
        check(!animated(withMetadata));
        byte[] heif = bytes(n(20), ascii("ftyp"), ascii("heic"), n(0), ascii("mif1"));
        byte[] avif = bytes(n(20), ascii("ftyp"), ascii("mif1"), n(0), ascii("avif"));
        byte[] movie = bytes(n(20), ascii("ftyp"), ascii("mp42"), ascii("avif"), ascii("isom"), ascii("avif"));
        check(OriginalImage.HEIF.equals(OriginalImage.mime(heif, heif.length)));
        check(OriginalImage.AVIF.equals(OriginalImage.mime(avif, avif.length)));
        check(OriginalImage.mime(movie, movie.length) == null);
        System.out.println("PASS: GIF, WebP, APNG, still images and HEIF/AVIF brands with video exclusions");
    }
}
