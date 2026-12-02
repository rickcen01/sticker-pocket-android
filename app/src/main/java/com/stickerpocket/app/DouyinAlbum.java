package com.stickerpocket.app;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** A persistent, randomly named album for one original. Only this app's row is opened. */
public final class DouyinAlbum {
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final String BASE = Environment.DIRECTORY_PICTURES + "/";
    private static final String ID = MediaStore.Images.Media._ID;
    private static final String PATH = MediaStore.MediaColumns.RELATIVE_PATH;
    private static final String OWNER = MediaStore.MediaColumns.OWNER_PACKAGE_NAME;
    private static final String PENDING = MediaStore.MediaColumns.IS_PENDING;
    private static final String TRASHED = MediaStore.MediaColumns.IS_TRASHED;
    private static final String NAME = MediaStore.MediaColumns.DISPLAY_NAME;
    private static final String MIME = MediaStore.MediaColumns.MIME_TYPE;

    private DouyinAlbum() {}

    /** Returns the exact album display name or null on the main thread. */
    public static void prepare(Context context, StickerStore.Item item, Consumer<String> done) {
        Context app = context.getApplicationContext();
        if (Build.VERSION.SDK_INT < 33 || item == null) {
            MAIN.post(() -> done.accept(null));
            return;
        }
        WRITER.execute(() -> {
            String album;
            try { album = prepare(app, item); }
            catch (IOException | RuntimeException e) { album = null; }
            final String result = album;
            MAIN.post(() -> done.accept(result));
        });
    }

    private static String prepare(Context app, StickerStore.Item item) throws IOException {
        SharedPreferences prefs = app.getSharedPreferences("douyin_original_albums", Context.MODE_PRIVATE);
        ContentResolver resolver = app.getContentResolver();
        Uri images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String savedAlbum = prefs.getString(item.id + ".album", null);
        long savedId = prefs.getLong(item.id + ".row", -1);
        String filename = "original" + item.name.substring(item.name.lastIndexOf('.'));
        if (savedAlbum != null && savedAlbum.matches("SP-[A-Z2-9]{12}") && savedId >= 0) {
            Uri savedRow = ContentUris.withAppendedId(images, savedId);
            if (matches(app, savedRow, savedAlbum, filename, item)) return savedAlbum;
        }

        for (int attempt = 0; attempt < 4; attempt++) {
            String album = newAlbum();
            String directory = BASE + album + "/";
            if (!onlyVisibleRow(resolver, directory, -1)) continue;

            ContentValues values = new ContentValues();
            values.put(PATH, directory);
            values.put(NAME, filename);
            values.put(MIME, item.mimeType);
            values.put(PENDING, 1);
            Uri row = resolver.insert(images, values);
            if (row == null) throw new IOException();
            long rowId = ContentUris.parseId(row);
            try {
                GalleryOriginals.write(resolver, row, item);
                if (!hasOriginalBytes(resolver, row, item)) throw new IOException();
                // Persist before publication so a retry after process death finds a completed row.
                if (!prefs.edit().putString(item.id + ".album", album).putLong(item.id + ".row", rowId)
                        .commit()) throw new IOException();
                ContentValues publish = new ContentValues();
                publish.put(PENDING, 0);
                if (resolver.update(row, publish, null, null) != 1) throw new IOException();
                if (matches(app, row, album, filename, item)) return album;
            } catch (IOException | RuntimeException failure) {
                // Conditioned on the exact pending row. Published or subsequently edited files survive.
                try { resolver.delete(row, PENDING + "=1 AND " + OWNER + "=? AND " + PATH + "=?",
                        new String[]{app.getPackageName(), directory}); } catch (RuntimeException ignored) { }
                throw failure;
            }
            // A completed row may have changed. Never rewrite/delete it or touch its neighbours.
            return null;
        }
        return null;
    }

    private static String newAlbum() {
        StringBuilder name = new StringBuilder("SP-");
        for (int i = 0; i < 12; i++) name.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return name.toString();
    }

    private static boolean matches(Context app, Uri row, String album, String filename,
                                   StickerStore.Item item) throws IOException {
        ContentResolver resolver = app.getContentResolver();
        String directory = BASE + album + "/";
        String[] projection = {OWNER, PATH, NAME, PENDING, TRASHED};
        try (Cursor cursor = resolver.query(row, projection, null, null, null)) {
            if (cursor == null) throw new IOException();
            if (!cursor.moveToFirst() || !app.getPackageName().equals(cursor.getString(0))
                    || !directory.equals(cursor.getString(1)) || !filename.equals(cursor.getString(2))
                    || cursor.getInt(3) != 0 || cursor.getInt(4) != 0) return false;
        } catch (SecurityException inaccessible) {
            return false;
        }
        return onlyVisibleRow(resolver, directory, ContentUris.parseId(row)) && hasOriginalBytes(resolver, row, item);
    }

    /** Scoped storage can hide other apps' media. The picker must also confirm its own visible count. */
    private static boolean onlyVisibleRow(ContentResolver resolver, String directory, long expected)
            throws IOException {
        long seen = -1;
        Uri files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String selection = PATH + "=? AND " + PENDING + "=0 AND " + TRASHED + "=0 AND "
                + MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (?,?)";
        String[] args = {directory, Integer.toString(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE),
                Integer.toString(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)};
        try (Cursor cursor = resolver.query(files, new String[]{ID}, selection, args, null)) {
            if (cursor == null) throw new IOException();
            if (cursor.moveToFirst()) {
                seen = cursor.getLong(0);
                if (cursor.moveToNext()) return false;
            }
        }
        return seen == expected;
    }

    private static boolean hasOriginalBytes(ContentResolver resolver, Uri row, StickerStore.Item item)
            throws IOException {
        try (InputStream in = resolver.openInputStream(row)) {
            return in != null && GalleryOriginals.copyMatches(in, null, item);
        } catch (FileNotFoundException | SecurityException unavailable) {
            return false;
        }
    }
}
