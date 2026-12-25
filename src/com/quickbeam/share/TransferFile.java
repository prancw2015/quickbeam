package com.quickbeam.share;

import android.net.Uri;
import java.util.Locale;

public class TransferFile {
    public final Uri uri;
    public final String name;
    public final long sizeBytes;
    public final String mimeType;

    public TransferFile(Uri uri, String name, long sizeBytes, String mimeType) {
        this.uri = uri;
        this.name = (name != null && !name.isEmpty()) ? name : "file";
        this.sizeBytes = Math.max(0L, sizeBytes);
        this.mimeType = (mimeType != null && !mimeType.isEmpty()) ? mimeType : "application/octet-stream";
    }

    public static String formatBytes(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        } else if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        } else if (bytes >= 1024L) {
            return String.format(Locale.US, "%d KB", Math.round(bytes / 1024.0));
        }
        return bytes + " B";
    }
}
