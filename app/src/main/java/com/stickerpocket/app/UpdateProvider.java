package com.stickerpocket.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** Only finalized, verified APKs can be opened using an individual installer URI grant. */
public final class UpdateProvider extends ContentProvider {
    static final String MIME = "application/vnd.android.package-archive";

    static File directory(Context context) { return new File(context.getCacheDir(), "updates"); }

    static Uri uri(Context context, File apk) {
        return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".updates")
                .appendPath(apk.getName()).build();
    }

    private File file(Uri uri) {
        Context context = getContext();
        String name = uri.getLastPathSegment();
        if (context == null || !(context.getPackageName() + ".updates").equals(uri.getAuthority())
                || uri.getPathSegments().size() != 1 || name == null
                || !name.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}\\.apk")) {
            throw new IllegalArgumentException("无效的更新包地址。");
        }
        return new File(directory(context), name);
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { file(uri); return MIME; }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("更新包仅供读取。");
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Cursor query(Uri uri, String[] columns, String selection, String[] args, String sort) {
        File apk = file(uri);
        if (columns == null) columns = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor result = new MatrixCursor(columns);
        if (!apk.isFile()) return result;
        Object[] values = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) values[i] = "表情口袋.apk";
            if (OpenableColumns.SIZE.equals(columns[i])) values[i] = apk.length();
        }
        result.addRow(values);
        return result;
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
}
