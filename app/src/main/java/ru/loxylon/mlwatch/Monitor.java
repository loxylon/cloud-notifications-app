package ru.loxylon.mlwatch;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class Monitor {
    static final ExecutorService IO = Executors.newSingleThreadExecutor();
    static final Object LOCK = new Object();
    static void poll(Context c) throws Exception {
        poll(c, null, false);
    }
    static boolean due(JSONObject p, long now, boolean force) {
        return (force || p.optBoolean("enabled", true)) && now >= p.optLong("retryAfter")
                && (force || now >= p.optLong("next"));
    }
    static void poll(Context c, String projectId, boolean force) throws Exception {
        // The shared lock also serializes edits and imports against in-flight requests.
        synchronized (LOCK) {
            JSONObject data = Store.read(c);
            JSONArray projects = data.getJSONArray("projects");
            for (int i = 0; i < projects.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                JSONObject p = projects.getJSONObject(i);
                long now = System.currentTimeMillis();
                if (projectId != null && !projectId.equals(p.getString("id"))) continue;
                if (!due(p, now, force)) continue;
                // Persist the reservation before I/O to respect the interval across process death.
                long interval = p.getInt("interval") * 60000L;
                p.put("next", now + interval);
                Store.write(c, data);
                try {
                    JSONArray rows = Api.jobs(p);
                    reconcile(data, p, rows, now);
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    int failures = Math.min(10, p.optInt("failures") + 1);
                    long backoff = Math.min(21600000L, interval * (1L << Math.min(5, failures - 1)));
                    long retry = e instanceof Api.Failure ? ((Api.Failure) e).retryAfter : 0;
                    p.put("retryAfter", retry > 0 ? now + retry : 0);
                    p.put("failures", failures).put("next", now + Math.max(interval, Math.max(backoff, retry)));
                    // Avoid persisting server responses, URLs or exceptions containing credentials.
                    String message = e instanceof Api.Failure ? e.getMessage()
                            : e instanceof org.json.JSONException ? "Формат JSON не соответствует настройкам"
                            : "Нет соединения или неверные настройки API";
                    p.put("error", message);
                }
                Store.write(c, data);
            }
            deliver(c, data);
        }
    }
    static void reconcile(JSONObject data, JSONObject p, JSONArray rows, long now) throws Exception {
        boolean baseline = p.optLong("last") == 0;
        long monitorSince = p.optLong("monitorSince", p.optLong("last"));
        if (baseline) monitorSince = now;
        p.put("monitorSince", monitorSince);
        JSONObject cache = p.optJSONObject("jobs");
        if (cache == null) cache = new JSONObject();
        for (int j = 0; j < rows.length(); j++) {
            JSONObject row = rows.getJSONObject(j);
            String id = row.getString("id");
            JSONObject old = cache.optJSONObject(id);
            String previous = old == null ? null : old.optString("status");
            String status = row.getString("status");
            // Unknown intermediate provider states preserve the last understood state.
            String knownPrevious = old == null ? null : old.optString("known", previous);
            boolean newObservedEvent = !baseline && old == null && row.optLong("changedAt") > monitorSince
                    && (status.equals("running") || status.equals("completed") || status.equals("failed"));
            if (Status.alert(knownPrevious, status) || newObservedEvent) {
                int seq = data.optInt("sequence", 0) + 1;
                data.put("sequence", seq);
                data.getJSONArray("outbox").put(new JSONObject()
                        .put("sequence", seq).put("project", p.getString("name"))
                        .put("projectId", p.getString("id"))
                        .put("name", row.getString("name")).put("jobId", id).put("status", status)
                        .put("created", now));
            }
            row.put("known", status.equals("unknown") ? knownPrevious : status);
            row.put("seen", now);
            cache.put(id, row);
        }
        p.put("jobs", cache).put("last", now).put("failures", 0).put("retryAfter", 0).put("error", "");
    }
    static void createChannels(Context c) {
        NotificationManager manager = c.getSystemService(NotificationManager.class);
        for (String status : new String[]{"running", "completed", "failed"}) {
            NotificationChannel channel = new NotificationChannel(status, Status.label(status), NotificationManager.IMPORTANCE_DEFAULT);
            channel.enableLights(true);
            channel.setLightColor(Status.color(status));
            manager.createNotificationChannel(channel);
        }
    }
    static void deliver(Context c, JSONObject data) throws Exception {
        createChannels(c);
        NotificationManager manager = c.getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return;
        JSONArray pending = data.getJSONArray("outbox");
        while (pending.length() > 0) {
            JSONObject event = pending.getJSONObject(0);
            String status = event.getString("status");
            String name = event.getString("name");
            if (name.length() > 48) name = name.substring(0, 45) + "…";
            Intent intent = new Intent(c, MainActivity.class).putExtra("projectId", event.getString("projectId"))
                    .putExtra("history", !status.equals("running"));
            PendingIntent open = PendingIntent.getActivity(c, event.getInt("sequence"), intent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification notification = new Notification.Builder(c, status)
                    .setSmallIcon(R.drawable.ic_watch).setColor(Status.color(status))
                    .setContentTitle(name + " — " + Status.label(status))
                    .setContentText(event.getString("project") + " · " + event.optString("jobId")).setContentIntent(open)
                    .setWhen(event.getLong("created")).setAutoCancel(true).setOnlyAlertOnce(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).build();
            manager.notify(event.getInt("sequence"), notification);
            pending.remove(0);
            Store.write(c, data);
        }
    }
}
