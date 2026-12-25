package com.quickbeam.share;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Zero-dependency read-only ContentProvider that exposes ONLY downloaded update APKs
 * inside app cacheDir/updates/ so Android's package installer can install them safely
 * without FileUriExposedException.
 */
public class UpdateApkProvider extends ContentProvider {

    public static final String AUTHORITY = "com.quickbeam.share.updateapk";
    public static final String APK_MIME = "application/vnd.android.package-archive";

    public static Uri uriForFile(String fileName) {
        return Uri.parse("content://" + AUTHORITY + "/updates/" + Uri.encode(fileName));
    }

    private File resolveSafeFile(Uri uri) {
        if (getContext() == null || uri == null) return null;
        String last = uri.getLastPathSegment();
        if (last == null || last.isEmpty() || last.contains("..") || last.contains("/") || last.contains("\\")) {
            return null;
        }
        try {
            File baseDir = new File(getContext().getCacheDir(), "updates").getCanonicalFile();
            File target = new File(baseDir, last).getCanonicalFile();
            if (!target.getPath().startsWith(baseDir.getPath() + File.separator)) {
                return null;
            }
            if (!target.getName().toLowerCase().endsWith(".apk")) {
                return null;
            }
            return target;
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return APK_MIME;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File apk = resolveSafeFile(uri);
        if (apk == null || !apk.exists()) return null;
        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor mc = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = apk.getName();
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = apk.length();
            } else {
                row[i] = null;
            }
        }
        mc.addRow(row);
        return mc;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File apk = resolveSafeFile(uri);
        if (apk == null || !apk.exists()) {
            throw new FileNotFoundException("Update APK not found");
        }
        return ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
