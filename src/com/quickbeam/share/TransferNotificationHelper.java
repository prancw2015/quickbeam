package com.quickbeam.share;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;

/**
 * Handles notifications for «أبو هيبة سندر»:
 *  1. Silent persistent transfer progress notifications (channel: quickbeam_transfer)
 *  2. Audible/clickable new app update notifications (channel: quickbeam_updates)
 */
public final class TransferNotificationHelper {

    public static final String EXTRA_OPEN_UPDATE = "open_update_dialog";

    private static final String CHANNEL_TRANSFER = "quickbeam_transfer";
    private static final String CHANNEL_UPDATES = "quickbeam_updates";
    private static final int NOTIF_TRANSFER_ID = 4501;
    private static final int NOTIF_UPDATE_ID = 4502;

    private static final String PREFS = "quickbeam_prefs";
    private static final String KEY_LAST_NOTIFIED_VER = "last_notified_update_ver";

    private TransferNotificationHelper() {}

    private static NotificationManager transferManager(Context ctx) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(CHANNEL_TRANSFER) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_TRANSFER, "حالة نقل الملفات", NotificationManager.IMPORTANCE_LOW);
                ch.setSound(null, null);
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
            }
        }
        return nm;
    }

    private static NotificationManager updatesManager(Context ctx) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(CHANNEL_UPDATES) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_UPDATES, "إشعارات التحديثات الجديدة", NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("تنبيه تلقائي عند توفر إصدار جديد من Abu Haiba Sender");
                ch.setShowBadge(true);
                ch.enableLights(true);
                ch.setLightColor(Color.parseColor("#0D9488"));
                nm.createNotificationChannel(ch);
            }
        }
        return nm;
    }

    public static void updateProgress(Context ctx, boolean outgoing, String fileName,
                                      int index, int totalCount, int percent, String speedText) {
        try {
            NotificationManager nm = transferManager(ctx);
            if (nm == null) return;
            String title = (outgoing ? "جارٍ إرسال " : "جارٍ استقبال ") + "(" + index + "/" + totalCount + ")";
            String text = fileName + (speedText.isEmpty() ? "" : (" • " + speedText));
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, CHANNEL_TRANSFER)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_send)
                    .setColor(Color.parseColor("#0D9488"))
                    .setContentTitle(title)
                    .setContentText(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setProgress(100, Math.max(0, Math.min(100, percent)), percent <= 0);
            nm.notify(NOTIF_TRANSFER_ID, b.build());
        } catch (Exception ignored) {}
    }

    public static void showDone(Context ctx, String title, String text) {
        try {
            NotificationManager nm = transferManager(ctx);
            if (nm == null) return;
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, CHANNEL_TRANSFER)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_check)
                    .setColor(Color.parseColor("#0D9488"))
                    .setContentTitle(title)
                    .setContentText(text)
                    .setOngoing(false)
                    .setAutoCancel(true);
            nm.notify(NOTIF_TRANSFER_ID, b.build());
        } catch (Exception ignored) {}
    }

    public static void cancel(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_TRANSFER_ID);
        } catch (Exception ignored) {}
    }

    /**
     * Shows a clickable notification announcing a new app version.
     * Deduplicates by versionName so the user is alerted once per new release.
     */
    public static void showUpdateAvailable(Context ctx, String versionName, String releaseTitle, String notes) {
        if (ctx == null || versionName == null || versionName.trim().isEmpty()) return;
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String lastNotified = prefs.getString(KEY_LAST_NOTIFIED_VER, "");
            if (versionName.equals(lastNotified)) return;

            NotificationManager nm = updatesManager(ctx);
            if (nm == null) return;

            Intent openIntent = new Intent(ctx, MainActivity.class);
            openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            openIntent.putExtra(EXTRA_OPEN_UPDATE, true);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                piFlags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getActivity(ctx, NOTIF_UPDATE_ID, openIntent, piFlags);

            String title = "تحديث جديد متاح — Abu Haiba Sender v" + versionName;
            String shortBody = (releaseTitle != null && !releaseTitle.trim().isEmpty())
                    ? (releaseTitle.trim() + " • اضغط للتنزيل والتثبيت")
                    : "إصدار جديد جاهز للتنزيل من داخل التطبيق. اضغط للتحديث.";
            String bigBody = (notes != null && !notes.trim().isEmpty())
                    ? (shortBody + "\n\n" + notes.trim())
                    : shortBody;

            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, CHANNEL_UPDATES)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_update)
                    .setColor(Color.parseColor("#0D9488"))
                    .setContentTitle(title)
                    .setContentText(shortBody)
                    .setStyle(new Notification.BigTextStyle().bigText(bigBody))
                    .setContentIntent(pi)
                    .setAutoCancel(true);

            nm.notify(NOTIF_UPDATE_ID, b.build());
            prefs.edit().putString(KEY_LAST_NOTIFIED_VER, versionName).apply();
        } catch (Exception ignored) {}
    }

    public static void clearUpdateNotification(Context ctx) {
        if (ctx == null) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_UPDATE_ID);
        } catch (Exception ignored) {}
    }

    public static void resetLastNotifiedUpdate(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove(KEY_LAST_NOTIFIED_VER).apply();
        } catch (Exception ignored) {}
    }
}
