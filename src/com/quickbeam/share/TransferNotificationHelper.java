package com.quickbeam.share;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

/**
 * Shows a clean persistent progress notification while sending or receiving files
 * so the user can monitor transfer progress even when switching apps.
 */
public final class TransferNotificationHelper {

    private static final String CHANNEL_ID = "quickbeam_transfer";
    private static final int NOTIF_ID = 4501;

    private TransferNotificationHelper() {}

    private static NotificationManager manager(Context ctx) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "حالة نقل الملفات", NotificationManager.IMPORTANCE_LOW);
                ch.setSound(null, null);
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
            }
        }
        return nm;
    }

    public static void updateProgress(Context ctx, boolean outgoing, String fileName,
                                      int index, int totalCount, int percent, String speedText) {
        try {
            NotificationManager nm = manager(ctx);
            if (nm == null) return;
            String title = (outgoing ? "جارٍ إرسال " : "جارٍ استقبال ") + "(" + index + "/" + totalCount + ")";
            String text = fileName + (speedText.isEmpty() ? "" : (" • " + speedText));
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_send)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setProgress(100, Math.max(0, Math.min(100, percent)), percent <= 0);
            nm.notify(NOTIF_ID, b.build());
        } catch (Exception ignored) {}
    }

    public static void showDone(Context ctx, String title, String text) {
        try {
            NotificationManager nm = manager(ctx);
            if (nm == null) return;
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_check)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setOngoing(false)
                    .setAutoCancel(true);
            nm.notify(NOTIF_ID, b.build());
        } catch (Exception ignored) {}
    }

    public static void cancel(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Exception ignored) {}
    }
}
