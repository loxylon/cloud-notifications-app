package ru.loxylon.mlwatch.smoke;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import android.widget.EditText;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;

public final class AndroidSmoke extends Instrumentation {
    private int assertions;
    private final String testProject = "Android-smoke-" + Long.toHexString(System.nanoTime());
    private void step(String label) { Bundle status = new Bundle(); status.putString("step", label); sendStatus(1, status); }
    private void check(boolean value) {
        assertions++;
        if (!value) throw new AssertionError("Platform assertion " + assertions);
    }
    private Method method(Class<?> type, String name, Class<?>... args) throws Exception {
        Method method = type.getDeclaredMethod(name, args); method.setAccessible(true); return method;
    }
    private void collect(View root, List<View> result) {
        result.add(root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), result);
        }
    }
    private List<View> views() {
        List<View> result = new ArrayList<>();
        runOnMainSync(() -> {
            for (View root : WindowInspector.getGlobalWindowViews()) collect(root, result);
        });
        return result;
    }
    private View text(String value) throws Exception {
        for (int attempt = 0; attempt < 120; attempt++) {
            for (View node : views()) {
                if (node instanceof TextView && value.contentEquals(((TextView) node).getText())) return node;
            }
            SystemClock.sleep(500);
        }
        throw new AssertionError("Missing test UI control");
    }
    private void click(View view) {
        boolean[] clicked = {false};
        runOnMainSync(() -> clicked[0] = view.performClick());
        check(clicked[0]);
    }
    private void projectForm(Context c, Class<?> store) throws Exception {
        startActivitySync(new Intent(Intent.ACTION_MAIN).setClassName(c.getPackageName(), "ru.loxylon.mlwatch.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        click(text("+ Добавить проект"));
        text("Проект MLSpace");
        List<EditText> edits = new ArrayList<>();
        for (View node : views()) if (node instanceof EditText) edits.add((EditText) node);
        check(edits.size() >= 5);
        String[] values = {testProject, "fixture-workspace", "fixture-key", "fixture-client", "fixture-secret"};
        runOnMainSync(() -> {
            for (int i = 0; i < values.length; i++) edits.get(i).setText(values[i]);
        });
        click(text("Сохранить"));
        JSONObject created = null;
        for (int wait = 0; wait < 120 && created == null; wait++) {
            JSONObject data = (JSONObject) method(store, "read", Context.class).invoke(null, c);
            JSONArray projects = data.getJSONArray("projects");
            for (int i = 0; i < projects.length(); i++) {
                JSONObject p = projects.getJSONObject(i);
                if (p.optString("name").equals(values[0])) created = p;
            }
            if (created == null) SystemClock.sleep(500);
        }
        check(created != null);
        check(created.getString("workspaceId").equals(values[1]) && created.getString("apiKey").equals(values[2]));
        check(created.getString("clientId").equals(values[3]) && created.getString("clientSecret").equals(values[4]));
    }
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context c = getTargetContext();
            ClassLoader loader = c.getClassLoader();
            Class<?> monitor = loader.loadClass("ru.loxylon.mlwatch.Monitor");
            Class<?> store = loader.loadClass("ru.loxylon.mlwatch.Store");
            step("Opening MLSpace form");
            if (Build.VERSION.SDK_INT >= 29) projectForm(c, store);
            step("Project form saved");
            Field lock = monitor.getDeclaredField("LOCK"); lock.setAccessible(true);
            synchronized (lock.get(null)) {
                JSONObject data = (JSONObject) method(store, "read", Context.class).invoke(null, c);
                NotificationManager manager = c.getSystemService(NotificationManager.class);
                check(manager.areNotificationsEnabled());
                String[] statuses = {"running", "completed", "failed"};
                String[] labels = {"Выполняется", "Завершена", "Ошибка"};
                int[] colors = {0xFF89B6FF, 0xFFA3E2C4, 0xFFFF8B95};
                int first = data.optInt("sequence") + 1;
                try {
                    step("Checking native notifications");
                    for (int i = 0; i < statuses.length; i++) {
                        int id = first + i;
                        data.put("sequence", id);
                        data.getJSONArray("outbox").put(new JSONObject().put("sequence", id)
                                .put("project", "Android smoke").put("projectId", "android-smoke")
                                .put("name", "Smoke job").put("jobId", "fixture-job")
                                .put("status", statuses[i]).put("created", System.currentTimeMillis()));
                        method(monitor, "deliver", Context.class, JSONObject.class).invoke(null, c, data);
                        Notification posted = null;
                        for (int wait = 0; wait < 60 && posted == null; wait++) {
                            for (StatusBarNotification item : manager.getActiveNotifications()) {
                                if (item.getId() == id) posted = item.getNotification();
                            }
                            if (posted == null) SystemClock.sleep(500);
                        }
                        check(posted != null);
                        check(posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains(labels[i]));
                        check(posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("fixture-job"));
                        check(posted.color == colors[i]);
                        check(posted.getChannelId().equals(statuses[i]));
                        check(data.getJSONArray("outbox").length() == 0);
                    }
                    Field cached = store.getDeclaredField("state"); cached.setAccessible(true); cached.set(null, null);
                    JSONObject reloaded = (JSONObject) method(store, "read", Context.class).invoke(null, c);
                    check(reloaded.getInt("sequence") == first + 2);
                    byte[] encrypted = Files.readAllBytes(new File(c.getNoBackupFilesDir(), "projects.enc").toPath());
                    check(encrypted.length > 28);
                    check(!new String(encrypted, StandardCharsets.ISO_8859_1).contains("fixture-key"));
                } finally { for (int i = 0; i < statuses.length; i++) manager.cancel(first + i); }

                step("Notifications and Keystore passed");
                Class<?> crypto = loader.loadClass("ru.loxylon.mlwatch.Crypto");
                byte[] fixture = new JSONObject().put("projects", new JSONArray().put(new JSONObject()
                        .put("apiKey", "fixture-key").put("clientSecret", "fixture-secret")))
                        .toString().getBytes(StandardCharsets.UTF_8);
                char[] password = "android-smoke-password".toCharArray();
                byte[] backup = (byte[]) method(crypto, "exportData", byte[].class, char[].class).invoke(null, fixture, password);
                byte[] plain = (byte[]) method(crypto, "importData", byte[].class, char[].class).invoke(null, backup, password);
                check(Arrays.equals(fixture, plain));
                boolean rejected = false;
                try { method(crypto, "importData", byte[].class, char[].class).invoke(null, backup, "incorrect-password".toCharArray()); }
                catch (java.lang.reflect.InvocationTargetException expected) { rejected = true; }
                check(rejected);
                Arrays.fill(password, '\0');
                JSONObject clean = (JSONObject) method(store, "read", Context.class).invoke(null, c);
                JSONArray projects = clean.getJSONArray("projects");
                for (int i = projects.length() - 1; i >= 0; i--) {
                    if (projects.getJSONObject(i).optString("name").equals(testProject)) projects.remove(i);
                }
                method(store, "write", Context.class, JSONObject.class).invoke(null, c, clean);
            }
            result.putString("MLWATCH_SMOKE", "PASS · " + assertions + " platform assertions");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable e) {
            result.putString("MLWATCH_SMOKE", "FAIL · " + e.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
