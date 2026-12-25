package com.quickbeam.share;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/**
 * Lightweight zero-dependency periodic background update checker using Android JobScheduler.
 * Checks GitHub releases/version.json roughly every 12 hours when connected to a network
 * and posts a clickable notification if a newer version is available.
 */
public class UpdateCheckJobService extends JobService {

    private static final int JOB_ID = 7701;
    private static final long PERIOD_MS = 12L * 60L * 60L * 1000L; // 12 hours

    public static void schedule(Context ctx) {
        if (ctx == null) return;
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            for (JobInfo existing : js.getAllPendingJobs()) {
                if (existing.getId() == JOB_ID) return; // Already scheduled
            }
            ComponentName cn = new ComponentName(ctx, UpdateCheckJobService.class);
            JobInfo info = new JobInfo.Builder(JOB_ID, cn)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(PERIOD_MS)
                    .setPersisted(true)
                    .build();
            js.schedule(info);
        } catch (Exception ignored) {}
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        AppUpdater.checkForUpdate(getApplicationContext(), new AppUpdater.CheckCallback() {
            @Override
            public void onUpdateAvailable(AppUpdater.UpdateInfo info) {
                TransferNotificationHelper.showUpdateAvailable(
                        getApplicationContext(), info.versionName, info.releaseTitle, info.releaseNotes);
                jobFinished(params, false);
            }

            @Override
            public void onUpToDate() {
                TransferNotificationHelper.clearUpdateNotification(getApplicationContext());
                TransferNotificationHelper.resetLastNotifiedUpdate(getApplicationContext());
                jobFinished(params, false);
            }

            @Override
            public void onError(String message) {
                // Retry on next scheduled window without spamming
                jobFinished(params, false);
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
