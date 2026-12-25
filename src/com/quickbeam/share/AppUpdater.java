package com.quickbeam.share;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * In-app online updater backed by GitHub (releases/version.json CDN + GitHub Releases API fallback).
 * Fixes the double-tap/re-download bug permanently:
 *  - Verifies cached APK by size & SHA-256 and never re-downloads if already ready.
 *  - Returns LaunchResult (LAUNCHED / NEED_PERMISSION / FAILED) so Activity automatically
 *    launches the installer inside onResume()/onActivityResult() right after the user grants
 *    "Allow from this source".
 */
public final class AppUpdater {

    public static final String GITHUB_OWNER = "prancw2015";
    public static final String GITHUB_REPO = "quickbeam";
    public static final String VERSION_JSON_URL =
            "https://raw.githubusercontent.com/" + GITHUB_OWNER + "/" + GITHUB_REPO + "/releases/version.json";
    public static final String LATEST_RELEASE_API =
            "https://api.github.com/repos/" + GITHUB_OWNER + "/" + GITHUB_REPO + "/releases/latest";

    public static final int REQ_UNKNOWN_SOURCES = 409;

    public enum LaunchResult { LAUNCHED, NEED_PERMISSION, FAILED }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean cancelRequested = false;

    private AppUpdater() {}

    public static final class UpdateInfo {
        public final String versionName;
        public final int versionCode;
        public final String releaseTitle;
        public final String releaseNotes;
        public final String downloadUrl;
        public final String assetName;
        public final long assetSizeBytes;
        public final String sha256;
        public final String htmlUrl;

        public UpdateInfo(String versionName, int versionCode, String releaseTitle, String releaseNotes,
                          String downloadUrl, String assetName, long assetSizeBytes, String sha256, String htmlUrl) {
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.releaseTitle = releaseTitle;
            this.releaseNotes = releaseNotes;
            this.downloadUrl = downloadUrl;
            this.assetName = assetName;
            this.assetSizeBytes = assetSizeBytes;
            this.sha256 = sha256;
            this.htmlUrl = htmlUrl;
        }
    }

    public interface CheckCallback {
        void onUpdateAvailable(UpdateInfo info);
        void onUpToDate();
        void onError(String message);
    }

    public interface DownloadCallback {
        void onProgress(int percent, String detail);
        void onReadyToInstall(File apkFile, LaunchResult result);
        void onError(String message);
    }

    public static void cancelDownload() {
        cancelRequested = true;
    }

    public static String getCurrentVersionName(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.6.0";
        }
    }

    public static int getCurrentVersionCode(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return (int) ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).getLongVersionCode();
            }
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 7;
        }
    }

    public static File safeTargetApkFile(Context ctx, UpdateInfo info) {
        File updatesDir = new File(ctx.getCacheDir(), "updates");
        String safeName = info.assetName != null && !info.assetName.isEmpty()
                ? info.assetName.replaceAll("[^a-zA-Z0-9._-]", "_")
                : ("QuickBeam-v" + info.versionName + ".apk");
        if (!safeName.toLowerCase(Locale.US).endsWith(".apk")) safeName += ".apk";
        return new File(updatesDir, safeName);
    }

    /**
     * Returns the already-downloaded APK if it exists and passes size + SHA-256 verification.
     * Prevents unnecessary re-downloads when returning from Android settings.
     */
    public static File getCachedVerifiedApk(Context ctx, UpdateInfo info) {
        if (info == null) return null;
        File f = safeTargetApkFile(ctx, info);
        if (!f.exists() || f.length() < 50_000L) return null;
        if (info.assetSizeBytes > 0L && f.length() != info.assetSizeBytes) return null;
        if (info.sha256 != null && !info.sha256.trim().isEmpty()) {
            try {
                if (!computeSha256(f).equalsIgnoreCase(info.sha256.trim())) return null;
            } catch (Exception e) {
                return null;
            }
        }
        return f;
    }

    public static void checkForUpdate(final Context ctx, final CheckCallback cb) {
        final String currentVer = getCurrentVersionName(ctx);
        final int currentCode = getCurrentVersionCode(ctx);
        new Thread(() -> {
            try {
                UpdateInfo info = fetchFromVersionJson(currentVer);
                if (info == null) {
                    info = fetchFromGitHubApi(currentVer);
                }
                if (info != null && isNewer(info.versionName, info.versionCode, currentVer, currentCode)) {
                    final UpdateInfo found = info;
                    MAIN.post(() -> cb.onUpdateAvailable(found));
                } else {
                    MAIN.post(cb::onUpToDate);
                }
            } catch (Exception e) {
                final String msg = e.getMessage() != null ? e.getMessage() : "تعذر الاتصال بخادم التحديثات";
                MAIN.post(() -> cb.onError(msg));
            }
        }, "quickbeam-update-check").start();
    }

    private static UpdateInfo fetchFromVersionJson(String currentVer) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(VERSION_JSON_URL + "?t=" + System.currentTimeMillis());
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(12000);
            conn.setUseCaches(false);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("Pragma", "no-cache");
            conn.setRequestProperty("User-Agent", "QuickBeam/" + currentVer);
            if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) return null;
            String body = readStream(conn.getInputStream());
            JSONObject json = new JSONObject(body);
            String remoteVer = cleanVersion(json.optString("versionName"));
            int remoteCode = json.optInt("versionCode", 0);
            if (remoteVer.isEmpty()) return null;
            JSONObject asset = selectBestApkAsset(json.optJSONArray("assets"));
            if (asset == null) return null;
            String dlUrl = asset.optString("url");
            if (dlUrl.isEmpty()) dlUrl = asset.optString("browser_download_url");
            if (dlUrl.isEmpty()) return null;
            return new UpdateInfo(
                    remoteVer,
                    remoteCode,
                    json.optString("releaseTitle", "الإصدار " + remoteVer),
                    json.optString("releaseNotes", "تحسينات عامة وإصلاحات للأخطاء."),
                    dlUrl,
                    asset.optString("name", "QuickBeam-v" + remoteVer + ".apk"),
                    asset.optLong("size", 0L),
                    asset.optString("sha256", ""),
                    json.optString("htmlUrl", "")
            );
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static UpdateInfo fetchFromGitHubApi(String currentVer) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(LATEST_RELEASE_API).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        conn.setUseCaches(false);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setRequestProperty("User-Agent", "QuickBeam/" + currentVer);
        try {
            int code = conn.getResponseCode();
            if (code == 404) return null;
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("تعذر الاتصال بخادم GitHub (HTTP " + code + ")");
            }
            String body = readStream(conn.getInputStream());
            JSONObject json = new JSONObject(body);
            String remoteVer = cleanVersion(json.optString("tag_name"));
            if (remoteVer.isEmpty()) return null;
            JSONObject asset = selectBestApkAsset(json.optJSONArray("assets"));
            if (asset == null) return null;
            String dlUrl = asset.optString("browser_download_url");
            if (dlUrl.isEmpty()) return null;
            return new UpdateInfo(
                    remoteVer,
                    0,
                    json.optString("name", "الإصدار " + remoteVer),
                    json.optString("body", "تحسينات عامة وإصلاحات للأخطاء."),
                    dlUrl,
                    asset.optString("name", "QuickBeam-v" + remoteVer + ".apk"),
                    asset.optLong("size", 0L),
                    "",
                    json.optString("html_url", "")
            );
        } finally {
            conn.disconnect();
        }
    }

    public static void downloadAndInstall(final Activity activity, final UpdateInfo info, final DownloadCallback cb) {
        cancelRequested = false;
        new Thread(() -> {
            // Fast path: already downloaded & verified? Jump straight to installer!
            File cached = getCachedVerifiedApk(activity, info);
            if (cached != null) {
                MAIN.post(() -> {
                    LaunchResult res = launchInstaller(activity, cached);
                    cb.onReadyToInstall(cached, res);
                });
                return;
            }

            HttpURLConnection conn = null;
            try {
                File updatesDir = new File(activity.getCacheDir(), "updates");
                if (updatesDir.exists()) {
                    File[] old = updatesDir.listFiles();
                    if (old != null) {
                        for (File f : old) { //noinspection ResultOfMethodCallIgnored
                            f.delete();
                        }
                    }
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    updatesDir.mkdirs();
                }

                final File apkFile = safeTargetApkFile(activity, info);
                conn = (HttpURLConnection) new URL(info.downloadUrl).openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(45000);
                conn.setUseCaches(false);
                conn.setRequestProperty("User-Agent", "QuickBeam/" + getCurrentVersionName(activity));

                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new IllegalStateException("فشل تنزيل التحديث (HTTP " + code + ")");
                }

                long total = conn.getContentLengthLong() > 0L ? conn.getContentLengthLong() : info.assetSizeBytes;
                long downloaded = 0L;
                byte[] buf = new byte[16 * 1024];
                long lastUiUpdate = 0L;

                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(apkFile)) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (cancelRequested) {
                            //noinspection ResultOfMethodCallIgnored
                            apkFile.delete();
                            throw new IllegalStateException("تم إلغاء تنزيل التحديث");
                        }
                        out.write(buf, 0, n);
                        downloaded += n;
                        long now = System.currentTimeMillis();
                        if (now - lastUiUpdate > 80 || (total > 0 && downloaded >= total)) {
                            lastUiUpdate = now;
                            final int pct = total > 0 ? (int) Math.min(100, (downloaded * 100L) / total) : 0;
                            final String detail = total > 0
                                    ? String.format(Locale.US, "%d%% • %s / %s", pct,
                                    TransferFile.formatBytes(downloaded), TransferFile.formatBytes(total))
                                    : TransferFile.formatBytes(downloaded);
                            MAIN.post(() -> cb.onProgress(pct, detail));
                        }
                    }
                }

                if (!apkFile.exists() || apkFile.length() < 50_000L) {
                    throw new IllegalStateException("ملف التحديث غير مكتمل، أعد المحاولة");
                }

                if (info.sha256 != null && !info.sha256.trim().isEmpty()) {
                    String actual = computeSha256(apkFile);
                    if (!actual.equalsIgnoreCase(info.sha256.trim())) {
                        //noinspection ResultOfMethodCallIgnored
                        apkFile.delete();
                        throw new IllegalStateException("فشل التحقق من سلامة ملف التحديث (SHA-256)");
                    }
                }

                MAIN.post(() -> {
                    LaunchResult res = launchInstaller(activity, apkFile);
                    cb.onReadyToInstall(apkFile, res);
                });
            } catch (Exception e) {
                final String msg = e.getMessage() != null ? e.getMessage() : "فشل تنزيل التحديث";
                MAIN.post(() -> cb.onError(msg));
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "quickbeam-update-dl").start();
    }

    public static boolean canInstallPackages(Context ctx) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.getPackageManager().canRequestPackageInstalls();
    }

    public static LaunchResult launchInstaller(Activity activity, File apkFile) {
        if (!canInstallPackages(activity)) {
            Toast.makeText(activity,
                    "فعّل «السماح من هذا المصدر» ثم ارجع للتطبيق — سيبدأ التثبيت تلقائيًا ✓",
                    Toast.LENGTH_LONG).show();
            try {
                Intent settingsIntent = new Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivityForResult(settingsIntent, REQ_UNKNOWN_SOURCES);
            } catch (Exception e) {
                Toast.makeText(activity, "تعذر فتح إعدادات التثبيت", Toast.LENGTH_SHORT).show();
                return LaunchResult.FAILED;
            }
            return LaunchResult.NEED_PERMISSION;
        }
        try {
            Uri uri = UpdateApkProvider.uriForFile(apkFile.getName());
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(uri, UpdateApkProvider.APK_MIME);
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(install);
            return LaunchResult.LAUNCHED;
        } catch (Exception e) {
            Toast.makeText(activity, "تعذر فتح مثبت التطبيقات: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return LaunchResult.FAILED;
        }
    }

    private static JSONObject selectBestApkAsset(JSONArray assets) {
        if (assets == null || assets.length() == 0) return null;
        JSONObject firstApk = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject obj = assets.optJSONObject(i);
            if (obj == null) continue;
            String name = obj.optString("name", "").toLowerCase(Locale.US);
            if (!name.endsWith(".apk")) continue;
            if (firstApk == null) firstApk = obj;
            if (name.contains("release") || name.contains("quickbeam")) return obj;
        }
        return firstApk;
    }

    private static String cleanVersion(String raw) {
        if (raw == null) return "";
        String v = raw.trim();
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1);
        return v.trim();
    }

    static boolean isNewer(String remoteVer, int remoteCode, String currentVer, int currentCode) {
        if (remoteCode > 0 && currentCode > 0) {
            if (remoteCode > currentCode) return true;
            if (remoteCode < currentCode) return false;
        }
        return compareVersions(remoteVer, currentVer) > 0;
    }

    private static int compareVersions(String a, String b) {
        String[] pa = a.split("[^0-9]+");
        String[] pb = b.split("[^0-9]+");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = (i < pa.length && !pa[i].isEmpty()) ? parseSafe(pa[i]) : 0;
            int vb = (i < pb.length && !pb[i].isEmpty()) ? parseSafe(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int parseSafe(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }

    private static String readStream(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    private static String computeSha256(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[16 * 1024];
        try (FileInputStream fis = new FileInputStream(file)) {
            int n;
            while ((n = fis.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        byte[] digest = md.digest();
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            hex.append(String.format(Locale.US, "%02x", b));
        }
        return hex.toString();
    }
}
