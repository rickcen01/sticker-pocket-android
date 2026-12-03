package com.stickerpocket.app;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.UriPermission;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;
import android.system.ErrnoException;
import android.system.Os;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** In-process backend. The ContentResolver opens only collection members and descendants of a granted tree. */
final class LocalStickerFiles extends IStickerFiles.Stub {
    private static final String EXTERNAL_DOCUMENTS = "com.android.externalstorage.documents";
    private static final String[] DOC_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};
    private static final int PAGE_ROWS = 192, PAGE_MATCHES = 32, PAGE_STEPS = 16_384;
    private static final int MAX_ROWS = 100_000, MAX_MATCHES = 1_000, MAX_DIRS = 4_096, MAX_STEPS = 8_000_000;
    private final Context context;
    private final ContentResolver resolver;
    private final Uri tree;
    private final Map<String, Scan> sessions = new ConcurrentHashMap<>();

    LocalStickerFiles(Context context, Uri tree) {
        this.context = context.getApplicationContext();
        resolver = this.context.getContentResolver();
        this.tree = tree;
    }

    static boolean hasMediaRead(Context context) {
        String permission = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                || (Build.VERSION.SDK_INT >= 34 && context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                == PackageManager.PERMISSION_GRANTED);
    }

    static boolean hasTreeRead(Context context, Uri tree) {
        if (tree == null || !"content".equals(tree.getScheme()) || !DocumentsContract.isTreeUri(tree)
                || tree.getPathSegments().size() != 2 || tree.getAuthority() == null) return false;
        try {
            if (restrictedDocument(tree, DocumentsContract.getTreeDocumentId(tree))) return false;
            for (UriPermission grant : context.getContentResolver().getPersistedUriPermissions()) {
                if (grant.isReadPermission() && tree.equals(grant.getUri())) return true;
            }
        } catch (RuntimeException invalid) { return false; }
        return false;
    }

    private static boolean restrictedDocument(Uri tree, String id) {
        return LocalDocumentScope.restricted(id, EXTERNAL_DOCUMENTS.equals(tree.getAuthority()), Build.VERSION.SDK_INT >= 30);
    }

    private void requireGrant() {
        if (tree == null && !hasMediaRead(context)) throw new IllegalStateException("未获得照片读取授权，可以重新授权或选择文件夹。");
        if (tree != null && !hasTreeRead(context, tree)) throw new IllegalStateException("文件夹授权已失效，请重新选择文件夹。");
    }

    @Override public String startScan(String source) { return startFilteredScan(source, false, 0); }

    @Override public synchronized String startFilteredScan(String source, boolean moving, long since) {
        if (!(tree == null ? "media" : "tree").equals(source) || since < 0) throw new IllegalArgumentException("请选择有效的查找来源和时间。");
        requireGrant();
        if (sessions.size() >= 3) throw new IllegalStateException("请先关闭之前的查找。");
        String key = UUID.randomUUID().toString();
        sessions.put(key, new Scan(moving, since));
        return key;
    }

    private Scan require(String token) {
        Scan scan = token == null ? null : sessions.get(token);
        if (scan == null || scan.cancel.isCanceled()) throw new IllegalStateException("查找已结束，请重新查找。");
        try { requireGrant(); }
        catch (IllegalStateException revoked) {
            closeScan(token);
            throw revoked;
        }
        return scan;
    }

    @Override public Bundle nextPage(String token) {
        Scan scan = require(token);
        synchronized (scan) {
            scan.cancel.throwIfCanceled();
            Page page = new Page();
            int endRow = scan.examined + PAGE_ROWS, endStep = scan.steps + PAGE_STEPS;
            long deadline = SystemClock.elapsedRealtime() + 300;
            while (!scan.done && page.ids.size() < PAGE_MATCHES && scan.examined < endRow
                    && scan.steps < endStep && SystemClock.elapsedRealtime() < deadline) {
                scan.cancel.throwIfCanceled();
                if (scan.reader == null) scan.nextRow();
                else scan.read(page);
                if ((scan.examined >= MAX_ROWS && scan.reader == null) || scan.found.size() >= MAX_MATCHES
                        || scan.steps >= MAX_STEPS) {
                    scan.limited = true;
                    scan.finish();
                }
            }
            return page.bundle(scan);
        }
    }

    @Override public ParcelFileDescriptor openOriginal(String token, String id) {
        return openGif(token, id); // Local document and shared-image scans currently list GIF only.
    }

    @Override public boolean copyOriginalTo(String token, String id, ParcelFileDescriptor destination) {
        if (android.os.Binder.getCallingPid() != android.os.Process.myPid()) close(destination);
        return false;
    }

    @Override public ParcelFileDescriptor openGif(String token, String id) {
        Scan scan = require(token);
        Entry entry;
        synchronized (scan) { entry = scan.found.get(id); }
        if (entry == null) return null;
        OpenRead op = new OpenRead();
        scan.openReads.add(op);
        ParcelFileDescriptor fd = null;
        try {
            scan.cancel.throwIfCanceled();
            String sizeColumn = tree == null ? MediaColumns.SIZE : Document.COLUMN_SIZE;
            String timeColumn = tree == null ? MediaColumns.DATE_MODIFIED : Document.COLUMN_LAST_MODIFIED;
            try (Cursor row = resolver.query(entry.uri, new String[]{sizeColumn, timeColumn}, null, null, null, op.signal)) {
                if (row == null || !row.moveToFirst()) return null;
                long size = number(row, 0, -1), modified = time(row, 1);
                if ((size >= 0 && size != entry.size) || modified != entry.modified) return null;
            }
            fd = resolver.openFileDescriptor(entry.uri, "r", op.signal);
            if (fd == null) return null;
            op.attach(fd);
            long size = fd.getStatSize();
            if (size >= 0) {
                if (size != entry.size || size > LocalGifInput.MAX_BYTES) return null;
                byte[] signature = new byte[6];
                if (Os.pread(fd.getFileDescriptor(), signature, 0, 6, 0) != 6
                        || !LocalGifInput.readHeader(new ByteArrayInputStream(signature))) return null;
                // Transfer ownership before closeScan can cancel this completed read.
                op.detach();
                ParcelFileDescriptor result = fd;
                fd = null;
                return result;
            }
            // Streaming document providers cannot rewind. Return a seekable anonymous copy at offset zero.
            return copyStream(fd, entry.size, op.signal);
        } catch (IOException | ErrnoException | RuntimeException unavailable) {
            return null;
        } finally { scan.openReads.remove(op); close(fd); }
    }

    /** Concurrent thumbnails each need an independently cancellable provider query and stream. */
    private static final class OpenRead {
        final CancellationSignal signal = new CancellationSignal();
        private ParcelFileDescriptor reading;
        synchronized void attach(ParcelFileDescriptor fd) { signal.throwIfCanceled(); reading = fd; }
        synchronized void detach() { signal.throwIfCanceled(); reading = null; }
        void cancel() {
            signal.cancel();
            synchronized (this) { close(reading); reading = null; }
        }
    }

    private ParcelFileDescriptor copyStream(ParcelFileDescriptor fd, long expected, CancellationSignal cancel) throws IOException {
        File temp = File.createTempFile("gif-stream-", ".tmp", context.getCacheDir());
        ParcelFileDescriptor result = null;
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(fd);
             FileOutputStream output = new FileOutputStream(temp)) {
            result = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY);
            if (!temp.delete()) throw new IOException();
            byte[] chunk = new byte[16 * 1024], header = new byte[6];
            long count = 0;
            int n;
            while ((n = in.read(chunk)) != -1) {
                cancel.throwIfCanceled();
                if (n > expected - count || n > LocalGifInput.MAX_BYTES - count) throw new IOException();
                if (count < 6) System.arraycopy(chunk, 0, header, (int) count, Math.min(n, (int) (6 - count)));
                output.write(chunk, 0, n);
                count += n;
            }
            if (count != expected || !LocalGifInput.readHeader(new ByteArrayInputStream(header))) throw new IOException();
            output.flush();
            ParcelFileDescriptor ready = result;
            result = null;
            return ready;
        } finally { close(result); temp.delete(); }
    }

    @Override public void closeScan(String token) {
        Scan scan = token == null ? null : sessions.remove(token);
        if (scan != null) {
            scan.cancel.cancel();
            for (OpenRead op : scan.openReads) op.cancel();
            close(scan.reader);
            synchronized (scan) { scan.finish(); scan.found.clear(); }
        }
    }

    @Override public void destroy() { for (String key : sessions.keySet()) closeScan(key); }

    private static void close(Closeable item) {
        if (item != null) try { item.close(); } catch (IOException ignored) { }
    }

    private static String label(String value, int max) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cc}\\p{Cf}]", "");
        return clean.length() <= max ? clean : "…" + clean.substring(clean.length() - max + 1);
    }

    private static long number(Cursor cursor, int index, long fallback) {
        return cursor.isNull(index) ? fallback : cursor.getLong(index);
    }

    private long time(Cursor cursor, int index) {
        long value = Math.max(0, number(cursor, index, 0));
        return tree == null ? value * 1000L : value;
    }

    private static final class Entry {
        final Uri uri;
        final String name, path;
        final long modified;
        long size;
        Entry(Uri uri, String name, String path, long size, long modified) {
            this.uri = uri; this.name = name; this.path = path; this.size = size; this.modified = modified;
        }
    }

    private static final class Directory {
        final String id, path;
        final int depth;
        Directory(String id, String path, int depth) { this.id = id; this.path = path; this.depth = depth; }
    }

    private final class Scan {
        final CancellationSignal cancel = new CancellationSignal();
        final java.util.Set<OpenRead> openReads = ConcurrentHashMap.newKeySet();
        final Map<String, Entry> found = new HashMap<>();
        final HashSet<Uri> emitted = new HashSet<>();
        final ArrayDeque<Directory> queue = new ArrayDeque<>();
        final HashSet<String> visited = new HashSet<>();
        final boolean moving;
        final long since;
        int examined, steps, skipped, unverified;
        boolean done, limited, queried;
        Cursor cursor;
        Directory directory;
        Entry pending;
        volatile LocalGifInput reader;

        Scan(boolean moving, long since) {
            this.moving = moving;
            this.since = since;
            if (tree != null) {
                String id = DocumentsContract.getTreeDocumentId(tree);
                queue.add(new Directory(id, "", 0));
                visited.add(id);
            }
        }

        void finish() {
            close(reader); reader = null; pending = null;
            close(cursor); cursor = null;
            queue.clear(); visited.clear();
            done = true;
        }

        void nextRow() {
            try {
                if (cursor == null) {
                    if (tree == null && !queried) cursor = media();
                    else if (!queue.isEmpty()) {
                        directory = queue.remove();
                        cursor = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, directory.id),
                                DOC_COLUMNS, null, null, null, cancel);
                    } else { finish(); return; }
                    queried = true;
                    if (cursor == null) { skipped++; return; }
                    Bundle extras = cursor.getExtras();
                    if (extras != null && (extras.getBoolean(DocumentsContract.EXTRA_LOADING)
                            || extras.containsKey(DocumentsContract.EXTRA_ERROR))) skipped++;
                }
                if (!cursor.moveToNext()) { close(cursor); cursor = null; return; }
                examined++;
                Entry entry = tree == null ? mediaEntry() : treeEntry();
                if (entry == null || emitted.contains(entry.uri) || (since > 0 && entry.modified < since)) return;
                if (entry.size > LocalGifInput.MAX_BYTES) { skipped++; return; }
                if (entry.size >= 0 && entry.size < 6) return;
                try {
                    ParcelFileDescriptor fd = resolver.openFileDescriptor(entry.uri, "r", cancel);
                    if (fd == null) { skipped++; return; }
                    reader = new LocalGifInput(new ParcelFileDescriptor.AutoCloseInputStream(fd), fd.getStatSize(), moving);
                    pending = entry;
                } catch (IOException | SecurityException unavailable) { skipped++; }
            } catch (OperationCanceledException cancelled) {
                throw cancelled;
            } catch (RuntimeException error) {
                close(cursor); cursor = null;
                if (tree == null || directory == null || directory.depth == 0) {
                    finish();
                    throw new IllegalStateException("无法查询此来源，请重新授权或选择其他文件夹。");
                }
                skipped++;
            }
        }

        private Cursor media() {
            String[] cols = Build.VERSION.SDK_INT >= 29 ? new String[]{MediaColumns._ID, MediaColumns.DISPLAY_NAME,
                    MediaColumns.SIZE, MediaColumns.DATE_MODIFIED, MediaColumns.RELATIVE_PATH, MediaColumns.VOLUME_NAME}
                    : new String[]{MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.SIZE, MediaColumns.DATE_MODIFIED,
                    MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME};
            String where = "(" + MediaColumns.MIME_TYPE + " = ? OR " + MediaColumns.DISPLAY_NAME + " LIKE ?)";
            return resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols, where, new String[]{"image/gif", "%.gif"},
                    MediaColumns.DATE_MODIFIED + " DESC, " + MediaColumns._ID + " DESC", cancel);
        }

        private Entry mediaEntry() {
            if (cursor.isNull(0)) return null;
            Uri base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            if (Build.VERSION.SDK_INT >= 29 && !cursor.isNull(5)) base = MediaStore.Images.Media.getContentUri(cursor.getString(5));
            String folder = label(cursor.getString(4), 180);
            String name = label(cursor.getString(1), 150);
            String path = folder.isEmpty() || folder.endsWith("/") ? folder + name : folder + "/" + name;
            return new Entry(ContentUris.withAppendedId(base, cursor.getLong(0)), name, label(path, 240),
                    number(cursor, 2, -1), time(cursor, 3));
        }

        private Entry treeEntry() {
            String id = cursor.getString(0);
            if (id == null || id.isEmpty() || id.length() > 4096 || restrictedDocument(tree, id)) return null;
            String name = label(cursor.getString(1), 150);
            String path = label(directory.path.isEmpty() ? name : directory.path + "/" + name, 240);
            if (Document.MIME_TYPE_DIR.equals(cursor.getString(2))) {
                if (visited.contains(id)) return null;
                if (directory.depth >= 32 || visited.size() >= MAX_DIRS) { skipped++; return null; }
                visited.add(id);
                queue.add(new Directory(id, path, directory.depth + 1));
                return null;
            }
            return new Entry(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, path,
                    number(cursor, 3, -1), time(cursor, 4));
        }

        void read(Page page) {
            try {
                for (int i = 0; i < 32 && !reader.complete() && steps < MAX_STEPS; i++) {
                    cancel.throwIfCanceled();
                    steps++;
                    reader.step();
                }
                if (!reader.complete()) return;
                if (reader.matches()) {
                    pending.size = reader.size();
                    String id = UUID.randomUUID().toString();
                    found.put(id, pending);
                    emitted.add(pending.uri);
                    page.add(id, pending);
                }
            } catch (IOException error) {
                if (moving && reader.hasGifHeader()) unverified++;
                else skipped++;
            } finally {
                if (cancel.isCanceled()) close(reader);
            }
            close(reader); reader = null; pending = null;
        }
    }

    private static final class Page {
        final ArrayList<String> ids = new ArrayList<>(), names = new ArrayList<>(), paths = new ArrayList<>();
        final long[] sizes = new long[PAGE_MATCHES], modified = new long[PAGE_MATCHES];
        void add(String id, Entry entry) {
            int i = ids.size();
            sizes[i] = entry.size;
            modified[i] = entry.modified;
            ids.add(id); names.add(entry.name); paths.add(entry.path);
        }
        Bundle bundle(Scan scan) {
            Bundle result = new Bundle();
            result.putStringArrayList("ids", ids);
            result.putStringArrayList("names", names);
            result.putStringArrayList("relativePaths", paths);
            result.putLongArray("sizes", Arrays.copyOf(sizes, ids.size()));
            result.putLongArray("modified", Arrays.copyOf(modified, ids.size()));
            result.putBoolean("done", scan.done);
            result.putInt("examined", scan.examined);
            result.putInt("skipped", scan.skipped);
            result.putInt("unverified", scan.unverified);
            String status = scan.limited ? "已达到本次查找上限，来源尚未查完。" : scan.done ? "已查完本次可见范围。" : "查找中。";
            if (scan.skipped > 0) status += " 已跳过 " + scan.skipped + " 个不可读取、未就绪或超限的条目。";
            if (scan.unverified > 0) status += " 有 " + scan.unverified + " 个 GIF 无法确认帧结构。";
            result.putString("status", status);
            return result;
        }
    }
}
