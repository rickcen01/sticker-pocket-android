package com.stickerpocket.app;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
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
    static void corrupt(byte[] data) throws IOException {
        try { moving(data); throw new AssertionError("Accepted malformed animation"); }
        catch (IOException expected) { }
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
        corrupt(bytes(head,settings,control(0),idat,control(2),frame2,end));
        corrupt(bytes(head,settings,control(0),idat,control(1),end));
        byte[] badCrc=full.clone(); badCrc[badCrc.length-1]^=1; corrupt(badCrc);
        corrupt(bytes(full,new byte[]{0}));
        System.out.println("PASS: APNG default inclusion/exclusion, single frame, misleading text, CRC, frame gaps, truncated payload and chunk budgets");
    }
}
