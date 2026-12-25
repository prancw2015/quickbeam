package com.quickbeam.share;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Loads installed apps (user & system) with icons, version names, APK sizes,
 * split-APK detection, and optional .apks bundle creation for split Play Store apps.
 */
public final class InstalledAppsHelper {

    public static final int SORT_NAME = 0;
    public static final int SORT_SIZE = 1;
    public static final int SORT_RECENT = 2;

    public static final class AppEntry {
        public final String packageName;
        public final String label;
        public final String versionName;
        public final long sizeBytes;
        public final long totalSplitSizeBytes;
        public final long lastUpdateMs;
        public final boolean isSystem;
        public final boolean isSplit;
        public final String sourceDir;
        public final String[] splitDirs;

        public AppEntry(String packageName, String label, String versionName, long sizeBytes,
                        long totalSplitSizeBytes, long lastUpdateMs, boolean isSystem,
                        boolean isSplit, String sourceDir, String[] splitDirs) {
            this.packageName = packageName;
            this.label = label;
            this.versionName = versionName;
            this.sizeBytes = sizeBytes;
            this.totalSplitSizeBytes = totalSplitSizeBytes;
            this.lastUpdateMs = lastUpdateMs;
            this.isSystem = isSystem;
            this.isSplit = isSplit;
            this.sourceDir = sourceDir;
            this.splitDirs = splitDirs;
        }

        public String safeBaseApkName() {
            String ver = (versionName != null && !versionName.isEmpty()) ? ("-v" + versionName) : "";
            return TransferProtocol.sanitizeFileName(label + ver + ".apk");
        }

        public String safeBundleName() {
            String ver = (versionName != null && !versionName.isEmpty()) ? ("-v" + versionName) : "";
            return TransferProtocol.sanitizeFileName(label + ver + ".apks");
        }
    }

    private static List<AppEntry> cachedList = null;
    private static final Map<String, Drawable> iconCache = new HashMap<>();

    private InstalledAppsHelper() {}

    public static synchronized List<AppEntry> loadAll(Context ctx, boolean forceRefresh) {
        if (!forceRefresh && cachedList != null) {
            return new ArrayList<>(cachedList);
        }
        PackageManager pm = ctx.getPackageManager();
        List<ApplicationInfo> infos = pm.getInstalledApplications(0);
        List<AppEntry> out = new ArrayList<>(infos.size());

        for (ApplicationInfo ai : infos) {
            if (ai == null || ai.sourceDir == null || ai.sourceDir.isEmpty()) continue;
            File baseFile = new File(ai.sourceDir);
            if (!baseFile.exists()) continue;

            boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;

            String label = ai.packageName;
            try {
                CharSequence cs = pm.getApplicationLabel(ai);
                if (cs != null && cs.length() > 0) label = cs.toString().trim();
            } catch (Exception ignored) {}

            String versionName = "";
            long updatedMs = 0L;
            try {
                PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                if (pi.versionName != null) versionName = pi.versionName;
                updatedMs = pi.lastUpdateTime;
            } catch (Exception ignored) {}

            long baseSize = baseFile.length();
            long totalSize = baseSize;
            String[] splits = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) ? ai.splitSourceDirs : null;
            boolean isSplit = splits != null && splits.length > 0;
            if (isSplit) {
                for (String s : splits) {
                    if (s != null) {
                        File sf = new File(s);
                        if (sf.exists()) totalSize += sf.length();
                    }
                }
            }

            out.add(new AppEntry(ai.packageName, label, versionName, baseSize, totalSize, updatedMs, isSystem, isSplit, ai.sourceDir, splits));
        }
        Collections.sort(out, (a, b) -> a.label.compareToIgnoreCase(b.label));
        cachedList = out;
        return new ArrayList<>(out);
    }

    public static synchronized Drawable getIcon(Context ctx, String packageName) {
        if (iconCache.containsKey(packageName)) return iconCache.get(packageName);
        try {
            Drawable d = ctx.getPackageManager().getApplicationIcon(packageName);
            iconCache.put(packageName, d);
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    public static TransferFile toBaseTransferFile(AppEntry app) {
        String name = app.safeBaseApkName();
        Uri uri = InstalledApkProvider.uriForPackage(app.packageName, name);
        return new TransferFile(uri, name, app.sizeBytes, InstalledApkProvider.APK_MIME);
    }

    /**
     * Packages base.apk + all split APKs into a single .apks ZIP bundle inside cacheDir/split_apks/
     * so split Play Store apps can be installed cleanly on another phone via SAI / APK installer.
     */
    public static TransferFile buildSplitBundle(Context ctx, AppEntry app) throws IOException {
        File dir = new File(ctx.getCacheDir(), "split_apks");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("تعذر إنشاء مجلد مؤقت");
        String fileName = app.safeBundleName();
        File outFile = new File(dir, fileName);

        byte[] buf = new byte[128 * 1024];
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(outFile)))) {
            zos.setLevel(Deflater.NO_COMPRESSION); // APKs are already compressed -> blazing fast!
            addFileToZip(zos, new File(app.sourceDir), "base.apk", buf);
            if (app.splitDirs != null) {
                for (String s : app.splitDirs) {
                    if (s == null) continue;
                    File sf = new File(s);
                    if (sf.exists()) {
                        addFileToZip(zos, sf, sf.getName(), buf);
                    }
                }
            }
        }
        Uri uri = InstalledApkProvider.uriForBundle(fileName);
        return new TransferFile(uri, fileName, outFile.length(), InstalledApkProvider.APKS_BUNDLE_MIME);
    }

    private static void addFileToZip(ZipOutputStream zos, File f, String entryName, byte[] buf) throws IOException {
        ZipEntry ze = new ZipEntry(entryName);
        zos.putNextEntry(ze);
        try (FileInputStream fis = new FileInputStream(f)) {
            int n;
            while ((n = fis.read(buf)) != -1) {
                zos.write(buf, 0, n);
            }
        }
        zos.closeEntry();
    }
}
