package com.stickerpocket.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.FileNotFoundException;

/** Exposes one immutable original at a time through Android's URI permission mechanism. */
public final class StickerProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) {
        StickerStore.Item item = StickerStore.find(getContext(), uri);
        return item == null ? null : item.mimeType;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) {
        String[] columns = projection != null ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor result = new MatrixCursor(columns, 1);
        StickerStore.Item item = StickerStore.find(getContext(), uri);
        if (item == null) return result;
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = item.name;
            if (OpenableColumns.SIZE.equals(columns[i])) row[i] = item.size;
            if (MediaStore.MediaColumns.MIME_TYPE.equals(columns[i])) row[i] = item.mimeType;
        }
        result.addRow(row);
        return result;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("只允许读取表情原件。");
        StickerStore.Item item = StickerStore.find(getContext(), uri);
        if (item == null) throw new FileNotFoundException("表情已移除。");
        return ParcelFileDescriptor.open(item.file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
