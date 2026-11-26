package ru.loxylon.mlwatch;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import java.util.concurrent.Future;

public final class PollService extends JobService {
    private Future<?> task;
    private volatile boolean stopped;
    static void schedule(Context c) {
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(77) != null) return;
        scheduler.schedule(new JobInfo.Builder(77, new ComponentName(c, PollService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60000L).setPersisted(true).build());
    }
    @Override public boolean onStartJob(JobParameters params) {
        stopped = false;
        task = Monitor.IO.submit(() -> {
            boolean retry = false;
            try { Monitor.poll(getApplicationContext()); }
            catch (Exception e) { retry = true; }
            final boolean needsRetry = retry;
            getMainExecutor().execute(() -> { if (!stopped) jobFinished(params, needsRetry); });
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) {
        stopped = true;
        if (task != null) task.cancel(true);
        return true;
    }
}
