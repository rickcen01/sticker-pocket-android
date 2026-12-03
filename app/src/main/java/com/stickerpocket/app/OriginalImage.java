package com.stickerpocket.app;

/** A bounded signature check before decoding. All offsets refer to the original file bytes. */
final class OriginalImage {
    static final String GIF = "image/gif", JPEG = "image/jpeg", PNG = "image/png", WEBP = "image/webp";
    private static final byte[] PNG_SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    enum Search {
        GIF_ONLY, PUBLIC_ORIGINALS, WECHAT_ANIMATIONS;

        boolean accepts(String mime, boolean moving) {
            if (GIF.equals(mime)) return true;
            if (WEBP.equals(mime) || PNG.equals(mime)) return this != GIF_ONLY;
            return this == PUBLIC_ORIGINALS && !moving && JPEG.equals(mime);
        }

        boolean needsFrameStructure(String mime, boolean moving) {
            if (GIF.equals(mime)) return moving || this != GIF_ONLY;
            return WEBP.equals(mime) || PNG.equals(mime) && (moving || this == WECHAT_ANIMATIONS);
        }

        boolean requiresMultipleFrames(String mime, boolean moving) {
            return moving || this == WECHAT_ANIMATIONS && (WEBP.equals(mime) || PNG.equals(mime));
        }
    }

    static String mime(byte[] prefix, int length) {
        if (length >= 6 && (ascii(prefix, 0, "GIF87a") || ascii(prefix, 0, "GIF89a"))) return GIF;
        if (length >= 3 && prefix[0] == (byte) 255 && prefix[1] == (byte) 216 && prefix[2] == (byte) 255) return JPEG;
        if (length >= 8) {
            boolean png = true;
            for (int i = 0; i < PNG_SIGNATURE.length; i++) png &= prefix[i] == PNG_SIGNATURE[i];
            if (png) return PNG;
        }
        if (length >= 12 && ascii(prefix, 0, "RIFF") && ascii(prefix, 8, "WEBP")) return WEBP;
        return null;
    }

    private static boolean ascii(byte[] buf, int offset, String signature) {
        for (int i = 0; i < signature.length(); i++) if (buf[offset + i] != signature.charAt(i)) return false;
        return true;
    }
}
