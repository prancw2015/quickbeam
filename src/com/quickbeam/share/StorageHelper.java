package com.quickbeam.share;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Resolves metadata for outgoing files and writes incoming files safely into
 * Downloads/QuickBeam/ using scoped MediaStore.Downloads on Android 10+.
 */
public final class StorageHelper {

    public static final class SavedTarget {
        public final Uri uri;
        public final OutputStream stream;
        public final String displayPath;
        public final File legacyFile;

        public SavedTarget(Uri uri, OutputStream stream, String displayPath, File legacyFile) {
            this.uri = uri;
            this.stream = stream;
            this.displayPath = displayPath;
            this.legacyFile = legacyFile;
        }
    }

    private StorageHelper() {}

    public static TransferFile resolveUri(Context ctx, Uri uri) {
        ContentResolver cr = ctx.getContentResolver();
        String name = null;
        long size = 0;
        String mime = cr.getType(uri);

        try (Cursor c = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sIdx = c.getColumnIndex(OpenableColumns.SIZE);
                if (nIdx >= 0) name = c.getString(nIdx);
                if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx);
            }
        } catch (Exception ignored) {
        }

        if (size <= 0) {
            try (android.content.res.AssetFileDescriptor afd = cr.openAssetFileDescriptor(uri, "r")) {
                if (afd != null && afd.getLength() > 0) size = afd.getLength();
            } catch (Exception ignored) {
            }
        }

        if (name == null || name.isEmpty()) {
            String last = uri.getLastPathSegment();
            if (last != null) {
                int slash = last.lastIndexOf('/');
                name = slash >= 0 ? last.substring(slash + 1) : last;
            }
        }
        return new TransferFile(uri, TransferProtocol.sanitizeFileName(name), size, mime);
    }

    public static SavedTarget openDownloadSink(Context ctx, String rawName, String mimeType) throws IOException {
        String safeName = TransferProtocol.sanitizeFileName(rawName);
        String mime = (mimeType != null && !mimeType.isEmpty()) ? mimeType : "application/octet-stream";

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
            cv.put(MediaStore.Downloads.MIME_TYPE, mime);
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/QuickBeam");
            cv.put(MediaStore.Downloads.IS_PENDING, 1);

            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IOException("تعذر إنشاء ملف الاستقبال في Downloads/QuickBeam");
            OutputStream os = cr.openOutputStream(uri);
            if (os == null) {
                cr.delete(uri, null, null);
                throw new IOException("تعذر فتح الملف للكتابة");
            }
            return new SavedTarget(uri, os, "Downloads/QuickBeam/" + safeName, null);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "QuickBeam");
            if (!dir.exists() && !dir.mkdirs()) {
                dir = new File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "QuickBeam");
                if (!dir.exists()) dir.mkdirs();
            }
            File outFile = uniqueFile(dir, safeName);
            OutputStream os = new FileOutputStream(outFile);
            return new SavedTarget(Uri.fromFile(outFile), os, outFile.getAbsolutePath(), outFile);
        }
    }

    public static void finalizeTarget(Context ctx, SavedTarget target, boolean success) {
        if (target == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && target.uri != null) {
            try {
                if (success) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.IS_PENDING, 0);
                    ctx.getContentResolver().update(target.uri, cv, null, null);
                } else {
                    ctx.getContentResolver().delete(target.uri, null, null);
                }
            } catch (Exception ignored) {
            }
        } else if (!success && target.legacyFile != null && target.legacyFile.exists()) {
            target.legacyFile.delete();
        }
    }

    private static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String base = name;
        String ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        int i = 1;
        while (f.exists() && i < 1000) {
            f = new File(dir, base + " (" + i + ")" + ext);
            i++;
        }
        return f;
    }
}
