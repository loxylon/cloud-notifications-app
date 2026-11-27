package ru.loxylon.mlwatch;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Future;

public final class PollService extends JobService {
    private static final int FIRST = 77, SECOND = 78;
    private final Map<Integer, Task> tasks = new HashMap<>();
    private static final class Task { Future<?> future; boolean continued; }
    static long cadence(JSONObject data) throws Exception {
        int minutes = 15;
        JSONArray projects = data.getJSONArray("projects");
        for (int i = 0; i < projects.length(); i++) {
            JSONObject p = projects.getJSONObject(i);
            if (p.optBoolean("enabled", true)) minutes = Math.min(minutes, p.getInt("interval"));
        }
        return Math.max(5, minutes) * 60000L;
    }
    static void configure(Context c, JSONObject data) throws Exception {
        long delay = cadence(data);
        android.content.SharedPreferences prefs = c.getSharedPreferences("polling", MODE_PRIVATE);
        if (prefs.getLong("cadence", 900000L) != delay) {
            prefs.edit().putLong("cadence", delay).apply();
            enqueue(c, FIRST);
        }
        schedule(c);
    }
    static void schedule(Context c) {
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        JobInfo first = scheduler.getPendingJob(FIRST);
        JobInfo second = scheduler.getPendingJob(SECOND);
        // Replace the periodic job retained from versions before 1.2.
        if (first != null && first.isPeriodic()) {
            scheduler.cancel(FIRST);
            first = null;
        }
        if (first == null && second == null) enqueue(c, FIRST);
    }
    private static boolean enqueue(Context c, int id) {
        long delay = c.getSharedPreferences("polling", MODE_PRIVATE).getLong("cadence", 900000L);
        return c.getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(id, new ComponentName(c, PollService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(delay).setPersisted(true).build()) == JobScheduler.RESULT_SUCCESS;
    }
    @Override public boolean onStartJob(JobParameters params) {
        // Persist the continuation before I/O. Alternating IDs preserve the running job.
        boolean continued = enqueue(this, params.getJobId() == FIRST ? SECOND : FIRST);
        JobInfo current = getSystemService(JobScheduler.class).getPendingJob(params.getJobId());
        if (current != null && current.isPeriodic()) {
            getSystemService(JobScheduler.class).cancel(params.getJobId());
            return false;
        }
        Task task = new Task();
        task.continued = continued;
        tasks.put(params.getJobId(), task);
        task.future = Monitor.IO.submit(() -> {
            try { Monitor.poll(getApplicationContext()); }
            catch (Exception ignored) { /* The persisted continuation retries the work. */ }
            getMainExecutor().execute(() -> {
                if (tasks.get(params.getJobId()) == task) {
                    tasks.remove(params.getJobId());
                    jobFinished(params, !task.continued);
                }
            });
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) {
        Task task = tasks.remove(params.getJobId());
        if (task != null) task.future.cancel(true);
        return task == null || !task.continued;
    }
    @Override public void onDestroy() {
        for (Task task : tasks.values()) task.future.cancel(true);
        tasks.clear();
        super.onDestroy();
    }
}
