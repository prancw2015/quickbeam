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

/**
 * Lightweight zero-dependency ContentProvider that exposes ONLY this app's own
 * installed base APK (read-only) so it can be shared safely via Android's
 * ACTION_SEND sheet (Bluetooth, WhatsApp, Telegram, Quick Share, etc.) without
 * triggering FileUriExposedException on Android 7+.
 */
public class SelfApkProvider extends ContentProvider {

    public static final String AUTHORITY = "com.quickbeam.share.selfapk";
    public static final String APK_MIME = "application/vnd.android.package-archive";

    public static String selfApkFileName() {
        return "AbuHaibaSender-v1.6.0.apk";
    }

    public static Uri selfApkUri() {
        return Uri.parse("content://" + AUTHORITY + "/app/" + selfApkFileName());
    }

    private File getBaseApkFile() {
        if (getContext() == null) return null;
        String src = getContext().getApplicationInfo().sourceDir;
        return (src != null && !src.isEmpty()) ? new File(src) : null;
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
        File apk = getBaseApkFile();
        if (apk == null || !apk.exists()) return null;
        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor mc = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = selfApkFileName();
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
        File apk = getBaseApkFile();
        if (apk == null || !apk.exists()) {
            throw new FileNotFoundException("Installed APK not found");
        }
        return ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
