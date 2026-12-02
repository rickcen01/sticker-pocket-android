package com.stickerpocket.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HexFormat;

/** Run with python tools/test_gif_frames.py and JDK 17+. All fixtures are generated in memory. */
public final class GifFrameProbeTest {
    // Logical 1×1 screen with black and white global palette. Each image draws one pixel.
    private static final byte[] SCREEN = hex("474946383961 01000100 800000 000000 ffffff");
    private static final byte[] BLACK = hex("2c 00000000 01000100 00 02 024401 00");
    private static final byte[] WHITE = hex("2c 00000000 01000100 00 02 024c01 00");
    private static final byte[] END = {0x3b};

    private static byte[] hex(String value) {
        return HexFormat.of().parseHex(value.replace(" ", ""));
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.writeBytes(part);
        return out.toByteArray();
    }

    private static GifFrameProbe open(byte[] fixture) {
        return new GifFrameProbe(new ByteArrayInputStream(fixture));
    }

    private static void expect(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void classify(String name, byte[] fixture, boolean animated) throws IOException {
        try (GifFrameProbe probe = open(fixture)) {
            while (!probe.complete()) {
                expect(!probe.animated(), name + " reported animation before a complete trailer");
                probe.step();
            }
            expect(probe.animated() == animated, name + " was misclassified");
        }
    }

    private static void reject(String name, byte[] fixture) throws IOException {
        try (GifFrameProbe probe = open(fixture)) {
            try {
                while (!probe.complete()) probe.step();
                throw new AssertionError(name + " was accepted");
            } catch (IOException expected) {
                expect(!probe.complete() && !probe.animated(), name + " was published after a parse failure");
            }
        }
    }

    private static void resumesAcrossPages() throws IOException {
        // 20,000 separate comment sub-blocks keep a real two-frame file pending across slices.
        ByteArrayOutputStream comment = new ByteArrayOutputStream();
        comment.write(0x21);
        comment.write(0xfe);
        for (int i = 0; i < 20_000; i++) {
            comment.write(1);
            comment.write(0x2c);
        }
        comment.write(0);
        byte[] fixture = concat(SCREEN, BLACK, comment.toByteArray(), WHITE, END);
        int stepsPerPage = 16_384;
        try (GifFrameProbe probe = open(fixture)) {
            for (int i = 0; i < stepsPerPage; i++) probe.step();
            expect(!probe.complete() && !probe.animated(), "partial page exposed a candidate");
            for (int i = 0; i < stepsPerPage && !probe.complete(); i++) probe.step();
            expect(probe.complete() && probe.animated(), "second page lost parser state");
        }
    }

    public static void main(String[] args) throws IOException {
        classify("one frame", concat(SCREEN, BLACK, END), false);
        byte[] animation = concat(SCREEN, BLACK, WHITE, END);
        classify("two frames", animation, true);
        byte[] fake = concat(hex("21 fe"), new byte[]{(byte) WHITE.length}, WHITE, new byte[]{0});
        classify("full image descriptor embedded in a comment", concat(SCREEN, BLACK, fake, END), false);
        reject("two frames without trailer", Arrays.copyOf(animation, animation.length - 1));
        reject("unknown trailer", concat(SCREEN, BLACK, WHITE, new byte[]{0x7f}));
        reject("truncated image data", concat(SCREEN, BLACK, Arrays.copyOf(WHITE, WHITE.length - 3)));
        resumesAcrossPages();
        System.out.println("PASS: single frame, two frames, fake frame, three malformed files, paged scan");
    }
}
