package com.stickerpocket.app;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.provider.MediaStore;

import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Saves the chosen original byte-for-byte. All gallery checks and writes are serialized off the UI thread. */
public final class GalleryOriginals {
    private static final String ALBUM = Environment.DIRECTORY_PICTURES + "/表情口袋/";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String ID = MediaStore.Images.Media._ID;
    private static final String NAME = MediaStore.MediaColumns.DISPLAY_NAME;
    private static final String SIZE = MediaStore.MediaColumns.SIZE;
    private static final String PATH = MediaStore.MediaColumns.RELATIVE_PATH;
    private static final String PENDING = MediaStore.MediaColumns.IS_PENDING;
    static final String PICK_DESTINATION = "com.stickerpocket.app.PICK_GALLERY_DESTINATION";
    static final String SOURCE = "original";
    static final String CALLBACK = "exportResult";

    private GalleryOriginals() {}

    public static void save(Context context, StickerStore.Item item, Consumer<Boolean> callback) {
        Context app = context.getApplicationContext();
        if (item == null) {
            MAIN.post(() -> callback.accept(false));
        } else if (Build.VERSION.SDK_INT >= 29) {
            run(() -> saveMedia(app, item), callback);
        } else {
            MAIN.post(() -> {
                ResultReceiver receiver = new ResultReceiver(MAIN) {
                    @Override protected void onReceiveResult(int resultCode, Bundle data) {
                        callback.accept(resultCode == android.app.Activity.RESULT_OK);
                    }
                };
                Intent intent = new Intent(app, KeyboardSetupActivity.class).setAction(PICK_DESTINATION)
                        .putExtra(SOURCE, StickerStore.uri(app, item)).putExtra(CALLBACK, receiver)
                        .putExtra(Intent.EXTRA_TITLE, item.name).setType(item.mimeType)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { app.startActivity(intent); }
                catch (RuntimeException e) { callback.accept(false); }
            });
        }
    }

    static void saveDocument(Context context, Uri source, Uri destination, Consumer<Boolean> callback) {
        Context app = context.getApplicationContext();
        run(() -> {
            if (source == null || destination == null || !ContentResolver.SCHEME_CONTENT.equals(destination.getScheme())
                    || !(app.getPackageName() + ".stickers").equals(source.getAuthority())
                    || source.getAuthority().equals(destination.getAuthority())) throw new IOException();
            StickerStore.Item item = StickerStore.find(app, source);
            if (item == null) throw new IOException();
            write(app.getContentResolver(), destination, item);
        }, callback);
    }

    private interface WriteTask { void perform() throws IOException; }

    private static void run(WriteTask task, Consumer<Boolean> callback) {
        IO.execute(() -> {
            boolean success;
            try { task.perform(); success = true; }
            catch (IOException | RuntimeException e) { success = false; }
            final boolean result = success;
            MAIN.post(() -> callback.accept(result));
        });
    }

    private static void saveMedia(Context app, StickerStore.Item item) throws IOException {
        Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        ContentResolver resolver = app.getContentResolver();
        SharedPreferences saved = app.getSharedPreferences("gallery_originals", Context.MODE_PRIVATE);
        long remembered = saved.getLong(item.id, -1);
        if (remembered >= 0 && publishedCopy(resolver, ContentUris.withAppendedId(collection, remembered), item)) {
            return;
        }
        // Recover an existing visible copy if internal preferences were lost or a row ID changed.
        String filter = PATH + "=? AND " + NAME + "=? AND " + SIZE + "=? AND " + PENDING + "=0";
        String[] args = {ALBUM, item.name, String.valueOf(item.size)};
        try (Cursor cursor = resolver.query(collection, new String[]{ID}, filter, args, null)) {
            if (cursor != null) while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                if (publishedCopy(resolver, ContentUris.withAppendedId(collection, id), item)) {
                    saved.edit().putLong(item.id, id).apply();
                    return;
                }
            }
        }
        ContentValues initial = new ContentValues();
        initial.put(NAME, item.name);
        initial.put(PATH, ALBUM);
        initial.put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType);
        initial.put(PENDING, 1);
        Uri row = resolver.insert(collection, initial);
        if (row == null) throw new IOException();
        try {
            // Record the row before publishing. An interrupted write stays invisible and expires
            // through MediaStore. A crash just after publication still leaves a valid lookup.
            if (!saved.edit().putLong(item.id, ContentUris.parseId(row)).commit()) throw new IOException();
            write(resolver, row, item);
            ContentValues publish = new ContentValues();
            publish.put(PENDING, 0);
            if (resolver.update(row, publish, null, null) != 1) throw new IOException();
        } catch (IOException | RuntimeException failure) {
            // Never remove a published copy if the provider committed but its reply was lost.
            try { resolver.delete(row, PENDING + "=1", null); } catch (RuntimeException ignored) { }
            throw failure;
        }
    }

    private static boolean publishedCopy(ContentResolver resolver, Uri row, StickerStore.Item item)
            throws IOException {
        String[] projection = Build.VERSION.SDK_INT >= 30
                ? new String[]{PATH, PENDING, MediaStore.MediaColumns.IS_TRASHED}
                : new String[]{PATH, PENDING};
        try (Cursor cursor = resolver.query(row, projection, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst() || !ALBUM.equals(cursor.getString(0))
                    || cursor.getInt(1) != 0 || (projection.length > 2 && cursor.getInt(2) != 0)) return false;
        } catch (SecurityException e) {
            return false;
        }
        try (InputStream in = resolver.openInputStream(row)) {
            return in != null && copyMatches(in, null, item);
        } catch (FileNotFoundException | SecurityException e) {
            return false;
        }
    }

    static void write(ContentResolver resolver, Uri row, StickerStore.Item item) throws IOException {
        try (InputStream in = new FileInputStream(item.file);
             OutputStream out = resolver.openOutputStream(row, "wt")) {
            if (out == null || !copyMatches(in, out, item)) throw new IOException();
        }
    }

    static boolean copyMatches(InputStream in, OutputStream out, StickerStore.Item item) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        int count;
        while ((count = in.read(buffer)) != -1) {
            total += count;
            if (total > item.size) return false;
            digest.update(buffer, 0, count);
            if (out != null) out.write(buffer, 0, count);
        }
        byte[] actual = digest.digest();
        for (int i = 0; i < actual.length; i++) {
            int expected = Character.digit(item.id.charAt(i * 2), 16) * 16
                    + Character.digit(item.id.charAt(i * 2 + 1), 16);
            if ((actual[i] & 0xff) != expected) return false;
        }
        return total == item.size;
    }
}
