package com.quickbeam.share;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

/**
 * Zero-dependency read-only ContentProvider that exposes:
 *   1. content://com.quickbeam.share.installedapk/pkg/<packageName>/<displayName.apk>
 *      -> streams that installed app's base APK directly from PackageManager (no path traversal!)
 *   2. content://com.quickbeam.share.installedapk/bundle/<safeFileName.apks>
 *      -> streams a bundled .apks ZIP generated inside cacheDir/split_apks/
 */
public class InstalledApkProvider extends ContentProvider {

    public static final String AUTHORITY = "com.quickbeam.share.installedapk";
    public static final String APK_MIME = "application/vnd.android.package-archive";
    public static final String APKS_BUNDLE_MIME = "application/octet-stream";

    public static Uri uriForPackage(String packageName, String displayName) {
        return Uri.parse("content://" + AUTHORITY + "/pkg/" + Uri.encode(packageName) + "/" + Uri.encode(displayName));
    }

    public static Uri uriForBundle(String fileName) {
        return Uri.parse("content://" + AUTHORITY + "/bundle/" + Uri.encode(fileName));
    }

    private File resolveTarget(Uri uri) {
        if (getContext() == null || uri == null) return null;
        List<String> segs = uri.getPathSegments();
        if (segs == null || segs.size() < 2) return null;
        String kind = segs.get(0);
        if ("pkg".equals(kind)) {
            String pkg = segs.get(1);
            if (pkg == null || pkg.isEmpty() || pkg.contains("/") || pkg.contains("..")) return null;
            try {
                ApplicationInfo ai = getContext().getPackageManager().getApplicationInfo(pkg, 0);
                if (ai.sourceDir == null || ai.sourceDir.isEmpty()) return null;
                File f = new File(ai.sourceDir);
                return f.exists() ? f : null;
            } catch (PackageManager.NameNotFoundException e) {
                return null;
            }
        } else if ("bundle".equals(kind)) {
            String name = segs.get(1);
            if (name == null || name.isEmpty() || name.contains("..") || name.contains("/") || name.contains("\\")) {
                return null;
            }
            try {
                File dir = new File(getContext().getCacheDir(), "split_apks").getCanonicalFile();
                File f = new File(dir, name).getCanonicalFile();
                if (!f.getPath().startsWith(dir.getPath() + File.separator)) return null;
                return f.exists() ? f : null;
            } catch (IOException e) {
                return null;
            }
        }
        return null;
    }

    private String resolveDisplayName(Uri uri, File file) {
        List<String> segs = uri.getPathSegments();
        if (segs != null && segs.size() >= 3 && "pkg".equals(segs.get(0))) {
            return segs.get(2);
        }
        return file.getName();
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public String getType(Uri uri) {
        String last = uri.getLastPathSegment();
        if (last != null && last.toLowerCase().endsWith(".apks")) return APKS_BUNDLE_MIME;
        return APK_MIME;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f = resolveTarget(uri);
        if (f == null) return null;
        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor mc = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        String displayName = resolveDisplayName(uri, f);
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = displayName;
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
            else row[i] = null;
        }
        mc.addRow(row);
        return mc;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolveTarget(uri);
        if (f == null || !f.exists()) {
            throw new FileNotFoundException("APK file not found");
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
