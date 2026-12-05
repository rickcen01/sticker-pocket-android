package com.stickerpocket.app;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;

public final class PngFrameProbeTest {
    private static final byte[] SIGNATURE = {-119,80,78,71,13,10,26,10};

    static byte[] bytes(byte[]... parts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p);
        return out.toByteArray();
    }
    static byte[] n(int i) { return ByteBuffer.allocate(4).putInt(i).array(); }
    static byte[] chunk(String type, byte[] data) throws IOException {
        byte[] body = bytes(type.getBytes(StandardCharsets.US_ASCII), data);
        CRC32 crc = new CRC32(); crc.update(body);
        return bytes(n(data.length), body, n((int) crc.getValue()));
    }
    static byte[] control(int sequence) throws IOException {
        return chunk("fcTL", bytes(n(sequence), n(1), n(1), n(0), n(0), new byte[]{0,1,0,10,0,0}));
    }
    static boolean moving(byte[] data) throws IOException {
        try (FrameProbe p = new PngFrameProbe(new ByteArrayInputStream(data), data.length)) {
            while (!p.complete()) p.step();
            return p.animated();
        }
    }
    static void corrupt(byte[] data, long size, PngFrameProbe.Failure expected) throws IOException {
        corrupt(data, size, false, expected);
    }
    static void corrupt(byte[] data, long size, boolean cache, PngFrameProbe.Failure expected) throws IOException {
        try (PngFrameProbe p = new PngFrameProbe(new ByteArrayInputStream(data), size, cache)) {
            while (!p.complete()) p.step();
            throw new AssertionError("Accepted malformed animation");
        } catch (PngFrameProbe.InvalidAnimation invalid) {
            if (invalid.reason != expected) throw new AssertionError("Expected " + expected + ", got " + invalid.reason);
        } catch (IOException generic) {
            if (expected != null) throw new AssertionError("Missing APNG failure category " + expected, generic);
        }
    }
    static void corrupt(byte[] data, PngFrameProbe.Failure expected) throws IOException {
        corrupt(data, data.length, expected);
    }
    static void checkCacheOriginal(byte[] nativeBytes, byte[] outer) throws IOException {
        try (PngFrameProbe p = new PngFrameProbe(new ByteArrayInputStream(outer), outer.length, true)) {
            while (!p.complete()) {
                if (p.nativeLength() != 0 || p.nativeDigest() != null) throw new AssertionError("Incomplete original");
                p.step();
            }
            if (!p.animated() || p.nativeLength() != nativeBytes.length
                    || !Arrays.equals(nativeBytes, Arrays.copyOf(outer, (int) p.nativeLength()))) {
                throw new AssertionError("Incorrect native APNG byte boundary");
            }
            if (outer.length == nativeBytes.length) {
                if (p.nativeDigest() != null) throw new AssertionError("Plain original took the bounded-copy path");
            } else if (!MessageDigest.isEqual(PngFrameProbe.sha256().digest(nativeBytes), p.nativeDigest())) {
                throw new AssertionError("Bounded-copy identity includes outer bytes");
            }
        }
    }
    public static void main(String[] args) throws IOException {
        byte[] head = bytes(SIGNATURE, chunk("IHDR", bytes(n(1), n(1), new byte[]{8,2,0,0,0})));
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (DeflaterOutputStream z = new DeflaterOutputStream(packed)) { z.write(new byte[]{0,10,20,30}); }
        byte[] pixels = packed.toByteArray();
        byte[] idat = chunk("IDAT", pixels), end = chunk("IEND", new byte[0]);
        byte[] settings = chunk("acTL", bytes(n(2), n(0)));
        byte[] frame2 = chunk("fdAT", bytes(n(2), pixels));
        byte[] full = bytes(head, settings, control(0), idat, control(1), frame2, end);
        byte[] outer = bytes(full, n(1234), end, full);
        checkCacheOriginal(full, full);
        checkCacheOriginal(full, outer);
        // Raw IEND-looking bytes inside a valid ancillary chunk cannot end the native datastream.
        byte[] embeddedIend = bytes(head, settings, control(0), idat, chunk("teST", end), control(1), frame2, end);
        checkCacheOriginal(embeddedIend, bytes(embeddedIend, new byte[65_536]));
        corrupt(outer, PngFrameProbe.Failure.TRAILING);
        if (!moving(full) || !moving(bytes(head,settings,idat,control(0),chunk("fdAT",bytes(n(1),pixels)),
                control(2),chunk("fdAT",bytes(n(3),pixels)),end))) throw new AssertionError();
        if (moving(bytes(head,chunk("acTL",bytes(n(1),n(0))),control(0),idat,end)) ||
                moving(bytes(head,chunk("tEXt","fcTLfdATacTL".getBytes(StandardCharsets.US_ASCII)),idat,end))) {
            throw new AssertionError("Static PNG reported as animated");
        }
        byte[] large = bytes(head,settings,control(0),idat,chunk("tEXt",new byte[96*1024]),control(1),frame2,end);
        try (FrameProbe p = new PngFrameProbe(new ByteArrayInputStream(large),large.length)) {
            int steps=0; while (!p.complete()) {p.step(); steps++;}
            if (!p.animated() || steps<13) throw new AssertionError("Large chunks must allow a paged pause");
        }
        corrupt(bytes(head,settings,control(0),idat,control(2),frame2,end), PngFrameProbe.Failure.ORDER);
        corrupt(bytes(head,settings,control(0),idat,control(1),end), PngFrameProbe.Failure.FRAMES);
        corrupt(bytes(head,settings,control(0),idat,end), PngFrameProbe.Failure.FRAMES);
        byte[] badCrc = full.clone();
        badCrc[badCrc.length-1] ^= 1;
        corrupt(badCrc, PngFrameProbe.Failure.CRC);
        byte[] wrappedBadCrc = bytes(badCrc, end, n(0));
        corrupt(wrappedBadCrc, wrappedBadCrc.length, true, PngFrameProbe.Failure.CRC);
        byte[] wrongSequence = bytes(head,settings,control(0),idat,control(4),frame2,end,n(0));
        corrupt(wrongSequence, wrongSequence.length, true, PngFrameProbe.Failure.ORDER);
        byte[] missingFrame = bytes(head,settings,control(0),idat,end,n(0));
        corrupt(missingFrame, missingFrame.length, true, PngFrameProbe.Failure.FRAMES);
        byte[] missingData = bytes(head,settings,control(0),idat,control(1),end,n(0));
        corrupt(missingData, missingData.length, true, PngFrameProbe.Failure.FRAMES);
        byte[] oneFrame = bytes(head,chunk("acTL",bytes(n(1),n(0))),control(0),idat,end);
        byte[] wrappedOneFrame = bytes(oneFrame,n(0));
        for (byte[] sample : new byte[][]{oneFrame, wrappedOneFrame}) {
            try (PngFrameProbe p = new PngFrameProbe(new ByteArrayInputStream(sample), sample.length, true)) {
                while (!p.complete()) {
                    if (p.singleFrameApng()) throw new AssertionError("Counted a single frame before IEND");
                    p.step();
                }
                if (!p.singleFrameApng() || p.animated() || p.nativeLength() != 0 || p.nativeDigest() != null) {
                    throw new AssertionError("Verified single-frame APNG must remain a count only");
                }
            }
        }
        corrupt(wrappedOneFrame, PngFrameProbe.Failure.TRAILING);
        byte[] damagedOneFrame = wrappedOneFrame.clone();
        damagedOneFrame[oneFrame.length-1] ^= 1;
        corrupt(damagedOneFrame, damagedOneFrame.length, true, PngFrameProbe.Failure.CRC);
        byte[] plain = bytes(head,idat,end,n(0));
        for (byte[] original : new byte[][]{bytes(head,idat,end), oneFrame, full}) {
            byte[] wrapper = bytes(original, n(0));
            try (PngFrameProbe p = new PngFrameProbe(new ByteArrayInputStream(wrapper), wrapper.length, true, true)) {
                while (!p.complete()) p.step();
                if (p.nativeLength() != original.length || p.animated() != (original == full)
                        || !java.util.Arrays.equals(p.nativeDigest(), PngFrameProbe.sha256().digest(original)))
                    throw new AssertionError("All-images mode must preserve just the validated static or animated original");
            }
        }
        try (PngFrameProbe p = new PngFrameProbe(new ByteArrayInputStream(plain), plain.length, true)) {
            while (!p.complete()) p.step();
            if (p.animated() || p.singleFrameApng() || p.nativeLength() != 0) throw new AssertionError("Plain PNG counted as APNG");
        }
        corrupt(bytes(full,new byte[]{0}), PngFrameProbe.Failure.TRAILING);
        byte[] truncated = java.util.Arrays.copyOf(full, full.length-1);
        corrupt(truncated, PngFrameProbe.Failure.LENGTH);
        corrupt(truncated, full.length, PngFrameProbe.Failure.LENGTH);
        corrupt(bytes(head,settings,chunk("fcTL",new byte[25]),end), PngFrameProbe.Failure.LENGTH);
        byte[] outside = chunk("fcTL", bytes(n(0),n(2),n(1),n(0),n(0),new byte[]{0,1,0,10,0,0}));
        corrupt(bytes(head,settings,outside,idat,end), PngFrameProbe.Failure.CONTROL);

        byte[] damagedDeclaration = settings.clone();
        damagedDeclaration[damagedDeclaration.length-1] ^= 1;
        corrupt(bytes(head,damagedDeclaration,control(0),idat,end), null);
        corrupt(bytes(head,chunk("acTL",bytes(n(0),n(0))),idat,end), null);
        corrupt(bytes(head,control(0),idat,end), null);
        ByteArrayOutputStream many = new ByteArrayOutputStream();
        many.write(head); many.write(settings);
        byte[] ancillary = chunk("teST", new byte[0]);
        for (int i = 0; i < 100_000; i++) many.write(ancillary);
        corrupt(many.toByteArray(), PngFrameProbe.Failure.LIMIT);

        PngFrameProbe.FailureCounts counts = new PngFrameProbe.FailureCounts();
        if (!counts.summary().isEmpty()) throw new AssertionError("Empty failure summary shown");
        counts.add(PngFrameProbe.Failure.TRAILING);
        counts.add(PngFrameProbe.Failure.CRC);
        counts.add(PngFrameProbe.Failure.CRC);
        if (!counts.summary().equals(" 其中含 APNG 动画声明的文件：CRC 校验失败 2 个，IEND 后有额外字节 1 个。")) {
            throw new AssertionError("Unexpected anonymous failure summary: " + counts.summary());
        }
        System.out.println("PASS: APNG frame structure, paging, anonymous reasons, cache-only native length/digest and malformed wrapped files");
    }
}
