package com.stickerpocket.app;

/** A bounded signature check before decoding. All offsets refer to the original file bytes. */
final class OriginalImage {
    static final String GIF = "image/gif", JPEG = "image/jpeg", PNG = "image/png", WEBP = "image/webp";
    static final String HEIF = "image/heif", AVIF = "image/avif", BMP = "image/bmp";
    static final int PREFIX_BYTES = 128;
    private static final byte[] PNG_SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    enum Search {
        GIF_ONLY, PUBLIC_ORIGINALS, CACHED_ANIMATIONS, ALL_DOUYIN_IMAGES;

        boolean readsCachePng() { return this == CACHED_ANIMATIONS || this == ALL_DOUYIN_IMAGES; }

        boolean accepts(String mime, boolean moving) {
            if (GIF.equals(mime)) return true;
            if (WEBP.equals(mime) || PNG.equals(mime)) return this != GIF_ONLY;
            if (this == ALL_DOUYIN_IMAGES && !moving && (HEIF.equals(mime) || AVIF.equals(mime) || BMP.equals(mime))) return true;
            return (this == PUBLIC_ORIGINALS || this == ALL_DOUYIN_IMAGES) && !moving && JPEG.equals(mime);
        }

        boolean needsFrameStructure(String mime, boolean moving) {
            if (GIF.equals(mime)) return moving || this != GIF_ONLY;
            return WEBP.equals(mime) || PNG.equals(mime) && (moving || readsCachePng());
        }

        boolean requiresMultipleFrames(String mime, boolean moving) {
            return moving || this == CACHED_ANIMATIONS && (WEBP.equals(mime) || PNG.equals(mime));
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
        if (length >= 14 && ascii(prefix, 0, "BM")) return BMP;
        if (length >= 16 && ascii(prefix, 4, "ftyp")) return imageBrand(prefix, length);
        return null;
    }

    private static String imageBrand(byte[] data, int length) {
        long size = unsignedInt(data, 0);
        int major = 8;
        if (size == 1) {
            if (length < 24 || unsignedInt(data, 8) != 0) return null;
            size = unsignedInt(data, 12);
            major = 16;
        }
        if (size < major + 8 || (size - major) % 4 != 0) return null;
        boolean heif = false;
        int end = (int) Math.min(size, length);
        for (int i = major; i + 4 <= end; i += 4) {
            if (i == major + 4) continue; // Minor version is not a compatible brand.
            String brand = new String(data, i, 4, java.nio.charset.StandardCharsets.US_ASCII);
            switch (brand) {
                case "avif": case "avis": return AVIF;
                case "mif1": case "msf1": case "heic": case "heix": case "heim": case "heis":
                case "hevc": case "hevx": case "hevm": case "hevs": heif = true; break;
                default: break;
            }
        }
        return heif ? HEIF : null;
    }

    private static long unsignedInt(byte[] data, int offset) {
        return (data[offset] & 255L) << 24 | (data[offset + 1] & 255L) << 16
                | (data[offset + 2] & 255L) << 8 | data[offset + 3] & 255L;
    }

    static boolean isHeifFamily(String mime) {
        return HEIF.equals(mime) || "image/heic".equals(mime) || AVIF.equals(mime);
    }

    static boolean matchesDecoder(String original, String decoded) {
        return original.equals(decoded) || isHeifFamily(original) && isHeifFamily(decoded)
                || BMP.equals(original) && "image/x-ms-bmp".equals(decoded);
    }

    private static boolean ascii(byte[] buf, int offset, String signature) {
        for (int i = 0; i < signature.length(); i++) if (buf[offset + i] != signature.charAt(i)) return false;
        return true;
    }
}
