package com.stickerpocket.app;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** A record appears in the library only after its original file and metadata are both ready. */
public final class StickerStore {
    private static final long MAX_BYTES = 40L * 1024 * 1024;
    private static final int MAX_SIDE = 16_384;
    private static final long MAX_PIXELS = 40_000_000L;
    private static final Pattern ID = Pattern.compile("[0-9a-f]{64}");
    private static final String STAGING = ".pending-";
    private static final String WECHAT_HEART = "wechat-heart";
    private static final Object LOCK = new Object();
    private static File initializedRoot;

    private StickerStore() {}

    public static final class Item {
        public final String id, name, mimeType;
        public final File file;
        public final long size, addedAt;
        public final int width, height, gifFrames;
        public final boolean duplicate, wechatHeart;
        public final List<String> chatSources;

        private Item(String id, String name, String mimeType, File file, long size, long addedAt,
                     int width, int height, int gifFrames, boolean duplicate) {
            this.id = id;
            this.name = name;
            this.mimeType = mimeType;
            this.file = file;
            this.size = size;
            this.addedAt = addedAt;
            this.width = width;
            this.height = height;
            this.gifFrames = gifFrames;
            this.duplicate = duplicate;
            this.wechatHeart = new File(file.getParentFile(), WECHAT_HEART).isFile();
            List<String> labels;
            try { labels = ChatSources.read(file.getParentFile()); }
            catch (IOException unreadable) { labels = Collections.emptyList(); }
            this.chatSources = labels;
        }
    }

    public static Item addUri(Context context, Uri uri) throws IOException {
        return addUri(context, uri, false);
    }

    public static Item addUri(Context context, Uri uri, boolean gifOnly) throws IOException {
        return addUri(context, uri, gifOnly, false);
    }

    static Item addUri(Context context, Uri uri, boolean gifOnly, boolean wechatHeart) throws IOException {
        return addUri(context, uri, gifOnly, wechatHeart, "");
    }

    static Item addUri(Context context, Uri uri, boolean gifOnly, boolean wechatHeart, String chatSource) throws IOException {
        String authority = uri == null ? null : uri.getAuthority();
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                || authority == null || authority.isEmpty()
                || authority.substring(authority.lastIndexOf('@') + 1)
                        .equalsIgnoreCase(context.getPackageName() + ".stickers")) {
            throw new IOException("请选择来自相册、文件或聊天应用的图片。");
        }
        ContentResolver resolver = context.getContentResolver();
        String name = null;
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) name = cursor.getString(column);
            }
        } catch (RuntimeException ignored) {
            // Some senders grant access to the bytes but omit display metadata.
        }
        try (InputStream stream = resolver.openInputStream(uri)) {
            if (stream == null) throw new IOException("来源应用未提供图片文件。");
            return add(context, stream, name, gifOnly, wechatHeart, chatSource);
        } catch (java.io.FileNotFoundException | SecurityException e) {
            throw new IOException("无法读取原图，请在来源应用重新分享或先保存到相册。", e);
        } catch (RuntimeException e) {
            throw new IOException("来源应用未能提供可读取的图片。", e);
        }
    }

    /** The caller owns the input stream. Original bytes are never re-encoded. */
    public static Item add(Context context, InputStream stream, String suggestedName) throws IOException {
        return add(context, stream, suggestedName, false, false, "");
    }

    public static Item add(Context context, InputStream stream, String suggestedName, String chatSource) throws IOException {
        return add(context, stream, suggestedName, false, false, chatSource);
    }

    public static Item addGif(Context context, InputStream stream, String suggestedName) throws IOException {
        return add(context, stream, suggestedName, true, false, "");
    }

    public static Item addGif(Context context, InputStream stream, String suggestedName, String chatSource) throws IOException {
        return add(context, stream, suggestedName, true, false, chatSource);
    }

    private static Item add(Context context, InputStream stream, String suggestedName, boolean gifOnly, boolean wechatHeart,
                            String chatSource)
            throws IOException {
        if (stream == null) throw new IOException("未收到图片。");
        String label = ChatSources.clean(chatSource);
        File root = library(context);
        File stage = Files.createTempDirectory(root.toPath(), STAGING).toFile();
        try {
            File original = new File(stage, "original");
            MessageDigest hash = sha256();
            long size = 0;
            byte[] buffer = new byte[64 * 1024];
            try (FileOutputStream out = new FileOutputStream(original)) {
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    size += read;
                    if (size > MAX_BYTES) throw new IOException("图片超过单张 40 MiB 的上限。");
                    out.write(buffer, 0, read);
                    hash.update(buffer, 0, read);
                }
                out.getFD().sync();
            }
            BitmapFactory.Options image = imageBounds(original);
            String extension = extension(image.outMimeType);
            boolean isGif = "image/gif".equals(image.outMimeType);
            if (gifOnly && !isGif) {
                throw new IOException("来源提供的是 " + formatName(image.outMimeType) + "，没有收到 GIF 原文件。");
            }
            int gifFrames = isGif ? countGifFrames(original) : 0;
            validateFirstFrame(original, image);
            String name = displayName(suggestedName, extension);
            String id = hex(hash.digest());
            File finalOriginal = new File(stage, "original." + extension);
            if (!original.renameTo(finalOriginal)) throw new IOException("写入原图失败，请重试。");
            long addedAt = System.currentTimeMillis();
            try (FileOutputStream out = new FileOutputStream(new File(stage, "metadata"));
                 DataOutputStream data = new DataOutputStream(out)) {
                data.writeInt(2);
                data.writeUTF(name);
                data.writeUTF(image.outMimeType);
                data.writeLong(size);
                data.writeLong(addedAt);
                data.writeInt(image.outWidth);
                data.writeInt(image.outHeight);
                data.writeInt(gifFrames);
                data.flush();
                out.getFD().sync();
            }
            File target = new File(root, id);
            Item stored;
            synchronized (LOCK) {
                Item existing = target.exists() ? readItem(target, true) : null;
                if (existing != null) {
                    boolean addHeart = wechatHeart && !existing.wechatHeart;
                    boolean addLabel = !label.isEmpty() && !existing.chatSources.contains(label);
                    if (!addHeart && !addLabel) return existing;
                    if (addHeart) markHeart(target);
                    try {
                        if (addLabel) ChatSources.edit(target, Collections.emptyList(), Collections.singletonList(label));
                    } catch (IOException failed) {
                        if (addHeart) Files.deleteIfExists(new File(target, WECHAT_HEART).toPath());
                        throw failed;
                    }
                    stored = readItem(target, true);
                    if (stored == null) throw new IOException("读取收藏记录失败。");
                } else {
                    if (target.exists()) retire(target);
                    if (wechatHeart) markHeart(stage);
                    if (!label.isEmpty()) ChatSources.edit(stage, Collections.emptyList(), Collections.singletonList(label));
                    if (!stage.renameTo(target)) throw new IOException("收藏失败，请检查可用空间后重试。");
                    stored = new Item(id, name, image.outMimeType, new File(target, finalOriginal.getName()),
                            size, addedAt, image.outWidth, image.outHeight, gifFrames, false);
                }
            }
            notifyLibrary(context);
            return stored;
        } finally {
            removeDirectory(stage);
        }
    }

    private static void markHeart(File dir) throws IOException {
        File marker = new File(dir, WECHAT_HEART);
        if (!marker.createNewFile() && !marker.isFile()) throw new IOException("未能加入微信爱心分区。");
    }

    static Item updateChatSources(Context context, Item item, List<String> labels) throws IOException {
        Item updated;
        synchronized (LOCK) {
            if (item == null || !ID.matcher(item.id).matches()) throw new IOException("这张收藏已不存在。");
            File dir = new File(library(context), item.id);
            Item current = readItem(dir, false);
            if (current == null || item.addedAt != current.addedAt) throw new IOException("这张收藏已变更，请重新打开。");
            ChatSources.edit(dir, item.chatSources, labels);
            updated = readItem(dir, false);
            if (updated == null) throw new IOException("读取收藏记录失败。");
        }
        notifyLibrary(context);
        return updated;
    }

    static boolean removeHeart(Context context, Item item) {
        synchronized (LOCK) {
            if (item == null || !ID.matcher(item.id).matches()) return false;
            File dir = new File(new File(context.getFilesDir(), "stickers"), item.id);
            if (!new File(dir, WECHAT_HEART).delete()) return false;
        }
        notifyLibrary(context);
        return true;
    }

    public static List<Item> list(Context context) {
        List<Item> items = new ArrayList<>();
        synchronized (LOCK) {
            File[] dirs;
            try {
                dirs = library(context).listFiles();
            } catch (IOException e) {
                return items;
            }
            if (dirs != null) {
                for (File dir : dirs) {
                    if (!ID.matcher(dir.getName()).matches()) continue;
                    Item item = readItem(dir, false);
                    if (item != null) items.add(item);
                }
            }
        }
        items.sort(Comparator.comparingLong((Item item) -> item.addedAt).reversed()
                .thenComparing(item -> item.id));
        return items;
    }

    public static boolean delete(Context context, Item item) {
        synchronized (LOCK) {
            if (item == null || !ID.matcher(item.id).matches()) return false;
            File entry = new File(new File(context.getFilesDir(), "stickers"), item.id);
            if (!entry.isDirectory()) return false;
            try {
                retire(entry);
            } catch (IOException e) {
                return false;
            }
            try {
                context.revokeUriPermission(uri(context, item), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (RuntimeException ignored) {
                // The deleted file is already unavailable to readers opening this URI.
            }
        }
        notifyLibrary(context);
        return true;
    }

    public static Uri uri(Context context, Item item) {
        return new Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT)
                .authority(context.getPackageName() + ".stickers")
                .appendPath("items").appendPath(item.id).appendPath(item.name).build();
    }

    private static void notifyLibrary(Context context) {
        Uri collection = new Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT)
                .authority(context.getPackageName() + ".stickers").build();
        try {
            context.getContentResolver().notifyChange(collection, null, 0);
        } catch (RuntimeException ignored) {
            // Observers are a convenience; the disk commit already succeeded.
        }
    }

    static Item find(Context context, Uri uri) {
        List<String> parts = uri.getPathSegments();
        if (parts.size() != 3 || !"items".equals(parts.get(0))) return null;
        Item item = findById(context, parts.get(1));
        return item != null && item.name.equals(parts.get(2)) ? item : null;
    }

    static Item findById(Context context, String id) {
        if (id == null || !ID.matcher(id).matches()) return null;
        synchronized (LOCK) {
            return readItem(new File(new File(context.getFilesDir(), "stickers"), id), false);
        }
    }

    private static File library(Context context) throws IOException {
        File root = new File(context.getFilesDir(), "stickers");
        synchronized (LOCK) {
            if (!root.isDirectory() && !root.mkdir()) throw new IOException("无法创建本地表情库。");
            if (!root.equals(initializedRoot)) {
                // All components run in this process. These directories survived an earlier exit.
                File[] abandoned = root.listFiles((parent, name) -> name.startsWith(STAGING));
                if (abandoned != null) for (File pending : abandoned) removeDirectory(pending);
                initializedRoot = root;
            }
        }
        return root;
    }

    private static Item readItem(File dir, boolean duplicate) {
        try (DataInputStream data = new DataInputStream(new BufferedInputStream(
                new FileInputStream(new File(dir, "metadata"))))) {
            int version = data.readInt();
            if (version != 1 && version != 2) return null;
            String name = data.readUTF();
            String type = data.readUTF();
            File file = new File(dir, "original." + extension(type));
            long size = data.readLong();
            if (!file.isFile() || size <= 0 || file.length() != size) return null;
            long addedAt = data.readLong();
            int width = data.readInt();
            int height = data.readInt();
            int frames = version >= 2 ? data.readInt() : ("image/gif".equals(type) ? countGifFrames(file) : 0);
            return new Item(dir.getName(), name, type, file, size, addedAt, width, height, frames, duplicate);
        } catch (IOException e) {
            return null;
        }
    }

    private static void retire(File dir) throws IOException {
        File retired = new File(dir.getParentFile(), STAGING + UUID.randomUUID());
        if (!dir.renameTo(retired)) throw new IOException("无法更新本地表情库。");
        removeDirectory(retired);
    }

    private static void removeDirectory(File dir) {
        File[] children = dir.listFiles();
        if (children != null) for (File file : children) file.delete();
        dir.delete();
    }

    private static BitmapFactory.Options imageBounds(File original) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(original.getPath(), bounds);
        extension(bounds.outMimeType);
        if (OriginalImage.isHeifFamily(bounds.outMimeType)) {
            byte[] prefix = new byte[(int) Math.min(original.length(), OriginalImage.PREFIX_BYTES)];
            try (DataInputStream header = new DataInputStream(new FileInputStream(original))) {
                header.readFully(prefix);
            }
            String mime = OriginalImage.mime(prefix, prefix.length);
            if (OriginalImage.AVIF.equals(mime)) bounds.outMimeType = mime;
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("图片文件不完整。");
        if (bounds.outWidth > MAX_SIDE || bounds.outHeight > MAX_SIDE
                || (long) bounds.outWidth * bounds.outHeight > MAX_PIXELS) {
            throw new IOException("图片过大，长边上限为 16,384 像素，总像素上限为 4,000 万。");
        }
        return bounds;
    }

    private static void validateFirstFrame(File original, BitmapFactory.Options bounds) throws IOException {
        BitmapFactory.Options preview = new BitmapFactory.Options();
        preview.inSampleSize = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / preview.inSampleSize > 256) {
            preview.inSampleSize *= 2;
        }
        Bitmap first = BitmapFactory.decodeFile(original.getPath(), preview);
        if (first == null) throw new IOException("无法读取图片内容，文件可能已损坏。");
        first.recycle();
    }

    /** Walk GIF89a / GIF87a blocks. Counting raw 0x2c bytes would also count compressed pixels. */
    private static int countGifFrames(File original) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(original)))) {
            skip(in, 10); // Signature, version, logical canvas width and height.
            int packed = in.readUnsignedByte();
            skip(in, 2);
            skipColorTable(in, packed);
            int frames = 0;
            while (true) {
                int block = in.readUnsignedByte();
                if (block == 0x3b && frames > 0) return frames;
                if (block == 0) continue; // Padding used by some encoders.
                if (block == 0x21) {
                    in.readUnsignedByte(); // Extension label.
                } else if (block == 0x2c) {
                    skip(in, 4); // Frame offset within the canvas.
                    int width = in.readUnsignedByte() | (in.readUnsignedByte() << 8);
                    int height = in.readUnsignedByte() | (in.readUnsignedByte() << 8);
                    if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE
                            || (long) width * height > MAX_PIXELS) {
                        throw new IOException("GIF 含有无效或过大的画面。");
                    }
                    skipColorTable(in, in.readUnsignedByte());
                    in.readUnsignedByte(); // LZW minimum code size.
                    frames++;
                } else {
                    throw new IOException("GIF 文件结构不完整，请重新获取原文件。");
                }
                int length;
                while ((length = in.readUnsignedByte()) > 0) skip(in, length);
            }
        } catch (EOFException e) {
            throw new IOException("GIF 文件不完整，请重新获取原文件。", e);
        }
    }

    private static void skipColorTable(DataInputStream in, int packed) throws IOException {
        if ((packed & 0x80) != 0) skip(in, 3 << ((packed & 7) + 1));
    }

    private static void skip(DataInputStream in, int count) throws IOException {
        if (in.skipBytes(count) != count) throw new EOFException();
    }

    public static String formatName(String mime) {
        if ("image/jpeg".equals(mime)) return "JPEG";
        if ("image/webp".equals(mime)) return "WebP";
        if ("image/x-ms-bmp".equals(mime)) return "BMP";
        return mime.substring(mime.lastIndexOf('/') + 1).toUpperCase(Locale.ROOT);
    }

    private static String extension(String mime) throws IOException {
        switch (mime == null ? "" : mime.toLowerCase(Locale.ROOT)) {
            case "image/jpeg": return "jpg";
            case "image/png": return "png";
            case "image/gif": return "gif";
            case "image/webp": return "webp";
            case "image/bmp":
            case "image/x-ms-bmp": return "bmp";
            case "image/heif": return "heif";
            case "image/heic": return "heic";
            case "image/avif": return "avif";
            default: throw new IOException("这份内容不是本机支持的图片，请分享原图或 GIF 文件。");
        }
    }

    private static String displayName(String suggested, String extension) {
        String base = suggested == null ? "" : suggested;
        base = base.substring(Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\')) + 1);
        base = base.replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
        int dot = base.lastIndexOf('.');
        if (dot > 0 && base.length() - dot <= 9) base = base.substring(0, dot).trim();
        if (base.isEmpty() || base.matches("[. ]+")) base = "表情";
        if (base.codePointCount(0, base.length()) > 64) {
            base = base.substring(0, base.offsetByCodePoints(0, 64));
        }
        return base + "." + extension;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            result[i * 2] = digits[(bytes[i] & 0xff) >>> 4];
            result[i * 2 + 1] = digits[bytes[i] & 0x0f];
        }
        return new String(result);
    }
}
