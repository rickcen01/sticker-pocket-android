package com.stickerpocket.app;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/** Resumable GIF container parser. Compressed pixels and extension payloads are never scanned for tags. */
final class GifFrameProbe implements FrameProbe {
    private final DataInputStream input;
    private int screenWidth, screenHeight, frames, blocks;
    private boolean inData, imageData, hasPayload, complete;

    GifFrameProbe(InputStream input) {
        this.input = new DataInputStream(new BufferedInputStream(input, 16 * 1024));
    }

    @Override public boolean complete() { return complete; }
    @Override public boolean animated() { return complete && frames > 1; }

    @Override public void step() throws IOException {
        // A typical 40 MiB GIF uses about 165,000 full data sub-blocks.
        if (++blocks > 500_000) throw new IOException();
        if (blocks == 1) {
            if (input.readInt() != 0x47494638) throw new IOException();
            int version = input.readUnsignedShort();
            if (version != 0x3761 && version != 0x3961) throw new IOException();
            screenWidth = word();
            screenHeight = word();
            if (screenWidth == 0 || screenHeight == 0) throw new IOException();
            int packed = input.readUnsignedByte();
            skip(2);
            colorTable(packed);
        } else if (inData) {
            int length = input.readUnsignedByte();
            if (length > 0) {
                skip(length);
                hasPayload = true;
            } else {
                if (imageData) {
                    if (!hasPayload) throw new IOException();
                    frames++;
                }
                inData = false;
            }
        } else {
            int tag = input.readUnsignedByte();
            if (tag == 0x3b && frames > 0) {
                complete = true;
            } else if (tag == 0x2c) {
                int x = word(), y = word(), width = word(), height = word();
                if (width == 0 || height == 0 || x + width > screenWidth || y + height > screenHeight) {
                    throw new IOException();
                }
                colorTable(input.readUnsignedByte());
                int codeSize = input.readUnsignedByte();
                if (codeSize < 2 || codeSize > 8) throw new IOException();
                startData(true);
            } else if (tag == 0x21) {
                int label = input.readUnsignedByte();
                if (label == 0xf9) {
                    if (input.readUnsignedByte() != 4) throw new IOException();
                    skip(4);
                    if (input.readUnsignedByte() != 0) throw new IOException();
                } else {
                    if (label == 0xff || label == 0x01) {
                        int size = input.readUnsignedByte();
                        if (size != (label == 0xff ? 11 : 12)) throw new IOException();
                        skip(size);
                    }
                    startData(false);
                }
            } else if (tag != 0) { // Tolerate the same inter-block zero padding as the library importer.
                throw new IOException();
            }
        }
    }

    private void startData(boolean image) {
        inData = true;
        imageData = image;
        hasPayload = false;
    }

    private int word() throws IOException {
        return input.readUnsignedByte() | (input.readUnsignedByte() << 8);
    }

    private void colorTable(int packed) throws IOException {
        if ((packed & 0x80) != 0) skip(3 << ((packed & 7) + 1));
    }

    private void skip(int count) throws IOException {
        if (input.skipBytes(count) != count) throw new EOFException();
    }

    @Override public void close() throws IOException { input.close(); }
}
