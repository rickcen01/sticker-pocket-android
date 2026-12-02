package com.stickerpocket.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.Arrays;
import java.util.HexFormat;

/** Exercises provider streams in ordinary Java, including unknown size and interrupted traversal. */
public final class LocalGifInputTest {
    private static void expect(boolean value, String message) { if (!value) throw new AssertionError(message); }

    private static byte[] gif(boolean secondFrame) {
        HexFormat hex = HexFormat.of();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(hex.parseHex("47494638396101000100800000000000ffffff"));
        out.writeBytes(hex.parseHex("2c0000000001000100000202440100"));
        if (secondFrame) out.writeBytes(hex.parseHex("2c00000000010001000002024c0100"));
        out.write(0x3b);
        return out.toByteArray();
    }

    private static void finish(LocalGifInput input) throws IOException {
        while (!input.complete()) input.step();
    }

    private static InputStream zeros(long size) {
        return new InputStream() {
            long remaining = size;
            @Override public int read() { if (remaining == 0) return -1; remaining--; return 0; }
            @Override public int read(byte[] buffer, int off, int len) {
                if (remaining == 0) return -1;
                int n = (int) Math.min(remaining, len);
                Arrays.fill(buffer, off, off + n, (byte) 0); remaining -= n; return n;
            }
        };
    }

    public static void main(String[] args) throws Exception {
        byte[] animation = gif(true);
        for (long size : new long[]{-1, animation.length}) {
            try (LocalGifInput input = new LocalGifInput(new ByteArrayInputStream(animation), size, true)) {
                finish(input);
                expect(input.matches() && input.size() == animation.length, "true GIF or original length was lost");
            }
        }
        try (LocalGifInput input = new LocalGifInput(new ByteArrayInputStream(gif(false)), -1, true)) {
            finish(input); expect(!input.matches(), "static GIF returned by animated filter");
        }
        try (LocalGifInput input = new LocalGifInput(new ByteArrayInputStream(new byte[]{(byte) 0x89, 80, 78, 71}), -1, false)) {
            finish(input); expect(!input.matches(), "non-GIF signature accepted");
        }
        for (boolean moving : new boolean[]{false, true}) {
            // Some document providers report unknown length and append data after the GIF trailer.
            try (LocalGifInput input = new LocalGifInput(new SequenceInputStream(
                    new ByteArrayInputStream(animation), zeros(27_000)), -1, moving)) {
                finish(input);
                expect(input.matches() && input.size() == animation.length + 27_000, "stream read-ahead lost trailing bytes");
            }
            try (LocalGifInput input = new LocalGifInput(new SequenceInputStream(
                    new ByteArrayInputStream(animation), zeros(LocalGifInput.MAX_BYTES)), -1, moving)) {
                try { finish(input); throw new AssertionError("oversized stream was accepted"); }
                catch (IOException expected) { expect(!input.matches(), "oversized file entered results"); }
            }
        }
        boolean[] closed = {false};
        InputStream tracked = new ByteArrayInputStream(animation) {
            @Override public void close() { closed[0] = true; }
        };
        try (LocalGifInput pending = new LocalGifInput(tracked, -1, true)) {
            pending.step(); expect(!pending.complete(), "candidate completed before the trailer");
        }
        expect(closed[0], "cancelling the pending candidate left the provider stream open");
        expect(!LocalDocumentScope.restricted("primary:Android/data/chat", true, false), "older system tree grant rejected");
        expect(LocalDocumentScope.restricted("primary:Android/data/chat", true, true), "scoped directory accepted");
        expect(LocalDocumentScope.restricted("primary:/ANDROID//./Obb", true, true), "normalized scoped directory accepted");
        expect(!LocalDocumentScope.restricted("primary:Pictures/Android/data", true, true), "ordinary subdirectory rejected");
        expect(!LocalDocumentScope.restricted("volume:Android/database", true, true), "unrelated directory rejected");
        for (boolean scoped : new boolean[]{true, false}) for (boolean external : new boolean[]{true, false}) {
            expect(LocalDocumentScope.restricted("volume:../outside", external, scoped), "parent traversal accepted");
        }
        System.out.println("PASS: provider GIF signatures, animation, unknown length, hard size cap, cancellation and platform directory rules");
    }
}
