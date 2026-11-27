package ru.loxylon.mlwatch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import static ru.loxylon.mlwatch.Appearance.THEMES;
import static ru.loxylon.mlwatch.Appearance.PALETTES;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.*;

public final class MainActivity extends Activity {
    private LinearLayout root;
    private JSONObject data;
    private String selected;
    private boolean history, management, settings;
    private boolean polling, forcePolling, forceQueued;
    private String queuedProject, renderedScreen;
    private RefreshScrollView contentScroll;
    private byte[] pendingExport;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private int bg, card, accent;
    private final int text = 0xFFF0F3F1, muted = 0xFFA7B1AC;
    private final Runnable refresh = new Runnable() {
        @Override public void run() { poll(); timer.postDelayed(this, 60000); }
    };
    interface Work { void run() throws Exception; }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        selected = getIntent().getStringExtra("projectId");
        history = getIntent().getBooleanExtra("history", false);
        if (state != null) {
            selected = state.getString("selected");
            history = state.getBoolean("history");
            management = state.getBoolean("management");
            settings = state.getBoolean("settings");
        }
        Monitor.createChannels(this);
        PollService.schedule(this);
        load();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("selected", selected);
        state.putBoolean("history", history);
        state.putBoolean("management", management);
        state.putBoolean("settings", settings);
    }
    @Override public void onResume() { super.onResume(); timer.postDelayed(refresh, 60000); if (data != null) poll(); }
    @Override public void onPause() { super.onPause(); timer.removeCallbacks(refresh); }
    private void async(Work work, Runnable done) {
        Monitor.IO.submit(() -> {
            try { work.run(); runOnUiThread(() -> { if (!isDestroyed()) done.run(); }); }
            catch (Exception e) { runOnUiThread(() -> { if (!isDestroyed()) message("Не удалось выполнить действие. Проверьте данные или пароль резервной копии."); }); }
        });
    }
    private void load() {
        async(() -> { data = Store.read(this); }, () -> { render(); poll(); });
    }
    private void poll() { update(false, null); }
    private void refreshNow() { update(true, selected); }
    private void update(boolean force, String projectId) {
        if (polling) {
            if (force && !forcePolling) { forceQueued = true; queuedProject = projectId; render(); }
            return;
        }
        polling = true; forcePolling = force;
        if (force) render();
        Monitor.IO.submit(() -> {
            boolean failed = false;
            try { Monitor.poll(this, projectId, force); data = Store.read(this); }
            catch (Exception e) { failed = true; }
            final boolean error = failed;
            runOnUiThread(() -> {
                polling = false; forcePolling = false;
                if (isDestroyed()) return;
                render();
                if (force) Toast.makeText(this, error ? "Не удалось обновить статусы" : "Проверка завершена", Toast.LENGTH_SHORT).show();
                if (forceQueued) {
                    String target = queuedProject; forceQueued = false;
                    update(true, target);
                }
            });
        });
    }
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density); }
    private TextView label(String value, int size, int color) {
        TextView v = new TextView(this); v.setText(value); v.setTextColor(color); v.setTextSize(size);
        v.setPadding(0, dp(5), 0, dp(5)); return v;
    }
    private void heading(LinearLayout box, String value, int size) {
        TextView title = label(value, size, text); title.setTypeface(null, Typeface.BOLD); box.addView(title);
    }
    private Button button(LinearLayout box, String value, Runnable action) {
        Button b = new Button(this); b.setText(value); b.setAllCaps(false); b.setTextColor(accent);
        b.setMinHeight(dp(48)); b.setOnClickListener(v -> action.run()); box.addView(b); return b;
    }
    private LinearLayout panel(LinearLayout parent) {
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(14));
        GradientDrawable shape = new GradientDrawable(); shape.setColor(card); shape.setCornerRadius(dp(18));
        box.setBackground(shape);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.setMargins(0, dp(10), 0, dp(6));
        parent.addView(box, params); return box;
    }
    private String time(long timestamp) {
        return timestamp == 0 ? "ещё не было" : DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(timestamp));
    }
    private void render() {
        if (data == null) return;
        int theme = Math.max(0, Math.min(3, data.optInt("theme")));
        bg = PALETTES[theme][0]; card = PALETTES[theme][1]; accent = PALETTES[theme][2];
        getWindow().setStatusBarColor(bg); getWindow().setNavigationBarColor(bg);
        String screen = selected + "/" + history + "/" + management + "/" + settings;
        int previousY = contentScroll != null && screen.equals(renderedScreen) ? contentScroll.getScrollY() : 0;
        renderedScreen = screen;
        RefreshScrollView scroll = new RefreshScrollView(this, accent, this::refreshNow);
        contentScroll = scroll;
        scroll.setRefreshEnabled(!management && !settings && !forcePolling && !forceQueued);
        scroll.setFillViewport(true); scroll.setBackgroundColor(bg);
        root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setPadding(dp(22), dp(20), dp(22), dp(32));
        scroll.addView(root); setContentView(scroll);
        // Android 15 draws edge-to-edge. Apply actual system bar insets on every SDK.
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom()); return insets;
        });
        scroll.requestApplyInsets();
        scroll.post(() -> scroll.scrollTo(0, previousY));
        if (forcePolling || forceQueued) {
            ProgressBar progress = new ProgressBar(this);
            root.addView(progress, new LinearLayout.LayoutParams(dp(32), dp(32)));
            root.addView(label("Обновление статусов…", 14, muted));
        }
        try {
            PollService.configure(this, data);
            if (settings) { settingsScreen(); return; }
            JSONObject p = selected == null ? null : Store.project(data, selected);
            if (p != null) { projectScreen(p); return; }
            selected = null;
            heading(root, "ML Watch", 30);
            root.addView(label("Проекты", 16, muted));
            if (!getSystemService(NotificationManager.class).areNotificationsEnabled()) {
                LinearLayout notice = panel(root);
                notice.addView(label("Уведомления отключены", 17, Status.color("failed")));
                button(notice, "Разрешить уведомления", this::notifications);
            }
            JSONArray projects = data.getJSONArray("projects");
            if (projects.length() == 0) {
                LinearLayout empty = panel(root);
                heading(empty, "Подключите ML-проект", 22);
                empty.addView(label("Добавьте ключи MLSpace, Workspace ID и регион. Доступы сохраняются зашифрованно на телефоне.", 16, muted));
            }
            for (int i = 0; i < projects.length(); i++) {
                JSONObject project = projects.getJSONObject(i);
                LinearLayout box = panel(root);
                heading(box, project.getString("name"), 22);
                box.addView(label(summary(project), 15, muted));
                if (!project.optString("error").isEmpty()) box.addView(label(project.getString("error"), 14, Status.color("failed")));
                button(box, "Открыть", () -> { selected = project.optString("id"); history = false; management = false; render(); });
            }
            button(root, "+ Добавить проект", () -> edit(null));
            button(root, "Обновить сейчас", this::refreshNow);
            root.addView(label("Потяните список сверху вниз для принудительного обновления. В фоне действует интервал проекта и ограничения Android.", 13, muted));
            button(root, "Настройки и доступы", () -> { settings = true; render(); });
        } catch (Exception e) { message("Не удалось прочитать проекты"); }
    }
    private void settingsScreen() {
        button(root, "‹ Проекты", () -> { settings = false; render(); });
        heading(root, "Настройки и доступы", 26);
        button(root, "Тема · " + THEMES[Math.max(0, Math.min(3, data.optInt("theme")))], this::chooseTheme);
        button(root, "Экспорт доступов", this::exportBackup);
        button(root, "Импорт доступов", () -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(intent, 11);
        });
        button(root, "Настройки энергосбережения", () -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()))));
    }
    private String summary(JSONObject p) {
        return (p.optBoolean("enabled", true) ? "Каждые " + p.optInt("interval") + " мин" : "Мониторинг на паузе")
                + "\nПоследняя проверка · " + time(p.optLong("last"))
                + (p.optLong("retryAfter") > System.currentTimeMillis() ? "\nСервер просит подождать до " + time(p.optLong("retryAfter")) : "");
    }
    private void projectScreen(JSONObject p) throws Exception {
        button(root, "‹ Проекты", () -> { selected = null; management = false; render(); });
        heading(root, p.getString("name"), 28);
        root.addView(label(summary(p), 15, muted));
        root.addView(label("Следующая проверка не раньше · " + time(p.optLong("next")), 13, muted));
        if (!p.optString("error").isEmpty()) root.addView(label(p.getString("error"), 15, Status.color("failed")));
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL); root.addView(tabs);
        tab(tabs, "Джобы", !management, () -> { management = false; render(); });
        tab(tabs, "Управление", management, () -> { management = true; render(); });
        if (management) { managementScreen(p); return; }
        button(root, history ? "Показать активные джобы" : "Все джобы и история", () -> { history = !history; render(); });
        heading(root, history ? "Все джобы" : "Активные джобы", 20);
        JSONObject jobs = p.optJSONObject("jobs");
        List<JSONObject> rows = new ArrayList<>();
        if (jobs != null) {
            Iterator<String> keys = jobs.keys();
            while (keys.hasNext()) {
                JSONObject row = jobs.getJSONObject(keys.next());
                String status = row.getString("status");
                if (history || status.equals("queued") || status.equals("running") || status.equals("unknown")) rows.add(row);
            }
        }
        Collections.sort(rows, (a, b) -> a.optString("name").compareToIgnoreCase(b.optString("name")));
        if (rows.isEmpty()) root.addView(label(p.optLong("last") == 0 ? "Джобы появятся после успешной проверки API." : "Джоб в этом списке нет.", 16, muted));
        for (JSONObject row : rows) {
            LinearLayout box = panel(root);
            heading(box, row.getString("name"), 18);
            box.addView(label("●  " + Status.label(row.getString("status")), 15, Status.color(row.getString("status"))));
            if (!row.optString("serverName").isEmpty()) box.addView(label(row.getString("serverName"), 13, muted));
            box.addView(label("ID · " + row.getString("id"), 12, muted));
            if (row.getString("status").equals("unknown")) box.addView(label("Ответ API · " + row.optString("raw"), 13, muted));
            if (p.optString("provider").equals("mlspace") && !row.optString("serverName").isEmpty()) {
                button(box, "Текущие логи", () -> startActivity(new Intent(this, LogsActivity.class)
                        .putExtra("projectId", p.optString("id")).putExtra("jobId", row.optString("id")).putExtra("theme", data.optInt("theme"))));
            }
        }
        root.addView(label("История содержит джобы, возвращённые API, и ранее сохранённые записи. Удалённые на сервере записи остаются в локальной истории.", 13, muted));
    }
    private void tab(LinearLayout box, String title, boolean active, Runnable action) {
        Button button = new Button(this); button.setText(title); button.setAllCaps(false);
        button.setTextColor(active ? accent : muted);
        button.setOnClickListener(v -> action.run());
        box.addView(button, new LinearLayout.LayoutParams(0, dp(50), 1));
    }
    private void managementScreen(JSONObject p) throws Exception {
        button(root, "Изменить подключение", () -> edit(p));
        if (!p.optString("provider").equals("mlspace")) button(root, "Подключить через MLSpace API", () -> editCloud(p));
        button(root, p.optBoolean("enabled", true) ? "Приостановить" : "Возобновить", () -> mutateProject(p.optString("id"), current -> current.put("enabled", !current.optBoolean("enabled", true))));
        button(root, "Удалить проект", () -> new AlertDialog.Builder(this).setTitle("Удалить проект и локальную историю?")
                .setMessage("Джобы на сервере сохранятся.").setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить", (d, w) -> async(() -> {
                    synchronized (Monitor.LOCK) {
                        JSONObject fresh = Store.read(this); JSONArray all = fresh.getJSONArray("projects");
                        for (int i = all.length() - 1; i >= 0; i--) if (all.getJSONObject(i).getString("id").equals(p.getString("id"))) all.remove(i);
                        JSONArray out = fresh.getJSONArray("outbox");
                        for (int i = out.length() - 1; i >= 0; i--) if (out.getJSONObject(i).getString("projectId").equals(p.getString("id"))) out.remove(i);
                        Store.write(this, fresh); data = fresh;
                    }
                }, () -> { selected = null; management = false; render(); })).show()).setTextColor(Status.color("failed"));
    }
    interface ProjectEdit { void apply(JSONObject p) throws Exception; }
    private void mutateProject(String id, ProjectEdit edit) {
        async(() -> { synchronized (Monitor.LOCK) {
            JSONObject fresh = Store.read(this); JSONObject p = Store.project(fresh, id);
            if (p != null) edit.apply(p);
            Store.write(this, fresh); data = fresh;
        } }, this::render);
    }
    private EditText input(LinearLayout box, String title, String value, boolean secret) {
        box.addView(label(title, 13, muted));
        EditText edit = new EditText(this); edit.setTextColor(text); edit.setTextSize(16);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        edit.setText(value); edit.setSelectAllOnFocus(false);
        edit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        box.addView(edit, new LinearLayout.LayoutParams(-1, -2)); return edit;
    }
    private void edit(JSONObject existing) {
        if (existing == null || existing.optString("provider").equals("mlspace")) editCloud(existing);
        else editGeneric(existing);
    }
    private void editCloud(JSONObject existing) {
        JSONObject p = existing == null ? new JSONObject() : existing;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(16));
        ScrollView scroll = new ScrollView(this); scroll.addView(form); scroll.setBackgroundColor(bg);
        EditText name = input(form, "Название проекта", p.optString("name"), false);
        EditText workspace = input(form, "Workspace ID", p.optString("workspaceId"), false);
        EditText apiKey = input(form, "API Key · ключ разработчика MLSpace", p.optString("apiKey"), true);
        EditText clientId = input(form, "Key ID · client_id", p.optString("clientId"), false);
        EditText secret = input(form, "Key Secret · client_secret", p.optString("clientSecret"), true);
        form.addView(label("API Key и Workspace ID — в ключах разработчика выбранного рабочего пространства. Key ID и Key Secret — в персональных ключах доступа Cloud.ru.", 13, muted));
        form.addView(label("Регион запуска джоб", 13, muted));
        Spinner region = new Spinner(this);
        region.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, CloudJobs.REGIONS));
        int index = Arrays.asList(CloudJobs.REGIONS).indexOf(p.optString("region", CloudJobs.REGIONS[0]));
        region.setSelection(Math.max(0, index)); form.addView(region);
        EditText author = input(form, "Автор джоб · email, необязательно", p.optString("author"), false);
        author.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        form.addView(label("Укажите email из профиля MLSpace, чтобы видеть свои джобы. Пустое поле показывает доступные джобы всего пространства в выбранном регионе.", 13, muted));
        EditText interval = input(form, "Интервал проверок, минуты · 5–1440", String.valueOf(p.optInt("interval", 15)), false);
        interval.setInputType(InputType.TYPE_CLASS_NUMBER);
        form.addView(label("Адрес API и поля ответа заполнены автоматически. Приложение обновляет Bearer-токен самостоятельно. Первое чтение проходит без уведомлений.", 13, muted));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Проект MLSpace")
                .setView(scroll).setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create();
        dialog.setOnShowListener(d -> {
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    JSONObject config = new JSONObject().put("provider", "mlspace")
                            .put("id", p.optString("id", UUID.randomUUID().toString()))
                            .put("name", name.getText().toString().trim())
                            .put("workspaceId", workspace.getText().toString().trim())
                            .put("apiKey", apiKey.getText().toString().trim())
                            .put("clientId", clientId.getText().toString().trim())
                            .put("clientSecret", secret.getText().toString().trim())
                            .put("region", region.getSelectedItem().toString())
                            .put("author", author.getText().toString().trim())
                            .put("interval", Integer.parseInt(interval.getText().toString()));
                    Api.validate(config);
                    dialog.dismiss();
                    saveCloud(config);
                } catch (Exception e) { message("Заполните Workspace ID, оба ключа доступа, API Key и интервал от 5 до 1440 минут."); }
            });
        });
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    private void saveCloud(JSONObject config) {
        async(() -> { synchronized (Monitor.LOCK) {
            JSONObject fresh = Store.read(this);
            JSONObject current = Store.project(fresh, config.getString("id"));
            if (current == null) {
                if (fresh.getJSONArray("projects").length() >= 100) throw new IllegalArgumentException();
                current = new JSONObject(); fresh.getJSONArray("projects").put(current);
            }
            boolean changed = false;
            for (String key : new String[]{"provider", "workspaceId", "apiKey", "clientId", "clientSecret", "region", "author"}) {
                changed |= !current.optString(key).equals(config.getString(key));
            }
            if (changed) {
                current.put("jobs", new JSONObject()).put("last", 0).put("failures", 0);
                JSONArray events = fresh.getJSONArray("outbox");
                for (int i = events.length() - 1; i >= 0; i--) {
                    if (events.getJSONObject(i).getString("projectId").equals(config.getString("id"))) events.remove(i);
                }
            }
            for (String key : new String[]{"url", "headers", "itemsPath", "idPath", "namePath", "statusPath", "nextPath", "statusMap"}) current.remove(key);
            Iterator<String> keys = config.keys();
            while (keys.hasNext()) { String key = keys.next(); current.put(key, config.get(key)); }
            current.put("error", "").put("next", current.optLong("last") + config.getInt("interval") * 60000L);
            Store.write(this, fresh); data = fresh;
        } }, () -> { render(); poll(); });
    }
    private void editGeneric(JSONObject existing) {
        JSONObject p = existing == null ? new JSONObject() : existing;
        LinearLayout form = new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(20), dp(8), dp(20), dp(16));
        ScrollView scroll = new ScrollView(this); scroll.addView(form); scroll.setBackgroundColor(bg);
        EditText name = input(form, "Название проекта", p.optString("name"), false);
        EditText url = input(form, "HTTPS URL запроса списка джоб", p.optString("url"), true);
        form.addView(label("Настройки JSON API из предыдущей версии. Переход на MLSpace доступен в карточке проекта.", 13, muted));
        EditText interval = input(form, "Интервал проверок, минуты · 5–1440", String.valueOf(p.optInt("interval", 15)), false);
        interval.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText headers = input(form, "Заголовки JSON · например Authorization", p.optString("headers", "{}"), true);
        form.addView(label("Пример структуры заголовков\n{\"Authorization\":\"Bearer ВАШ_ТОКЕН\"}\nИспользуйте способ авторизации из документации API. Токен вводится только на телефоне.", 13, muted));
        EditText items = input(form, "Путь к массиву джоб · пусто для корневого массива", p.optString("itemsPath"), false);
        EditText id = input(form, "Поле уникального ID", p.optString("idPath", "id"), false);
        EditText jobName = input(form, "Поле имени джобы", p.optString("namePath", "name"), false);
        EditText status = input(form, "Поле статуса", p.optString("statusPath", "status"), false);
        EditText next = input(form, "Поле URL следующей страницы · пусто без пагинации", p.optString("nextPath"), false);
        EditText mapping = input(form, "Соответствие статусов JSON · необязательно", p.optString("statusMap", "{}"), false);
        form.addView(label("Для вложенных полей используйте точку, например metadata.name. Значения таблицы статусов — queued, running, completed, failed, cancelled. Пример {\"TRAINING\":\"running\"}. Первое чтение джоб проходит без уведомлений.", 13, muted));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Совместимый JSON API")
                .setView(scroll).setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                JSONObject config = new JSONObject().put("id", p.optString("id", UUID.randomUUID().toString()))
                        .put("name", name.getText().toString().trim()).put("url", url.getText().toString().trim())
                        .put("interval", Integer.parseInt(interval.getText().toString()))
                        .put("headers", headers.getText().toString()).put("itemsPath", items.getText().toString().trim())
                        .put("idPath", id.getText().toString().trim()).put("namePath", jobName.getText().toString().trim())
                        .put("statusPath", status.getText().toString().trim()).put("nextPath", next.getText().toString().trim())
                        .put("statusMap", mapping.getText().toString());
                Api.validate(config);
                dialog.dismiss();
                async(() -> { synchronized (Monitor.LOCK) {
                    JSONObject fresh = Store.read(this); JSONObject current = Store.project(fresh, config.getString("id"));
                    if (current == null) {
                        if (fresh.getJSONArray("projects").length() >= 100) throw new IllegalArgumentException();
                        current = new JSONObject(); fresh.getJSONArray("projects").put(current);
                    }
                    boolean changed = !current.optString("url").equals(config.getString("url"))
                            || !current.optString("idPath").equals(config.getString("idPath"))
                            || !current.optString("statusMap").equals(config.getString("statusMap"))
                            || !current.optString("headers").equals(config.getString("headers"))
                            || !current.optString("statusPath").equals(config.getString("statusPath"))
                            || !current.optString("itemsPath").equals(config.getString("itemsPath"));
                    if (changed) {
                        current.put("jobs", new JSONObject()).put("last", 0);
                        JSONArray events = fresh.getJSONArray("outbox");
                        for (int i = events.length() - 1; i >= 0; i--) {
                            if (events.getJSONObject(i).getString("projectId").equals(config.getString("id"))) events.remove(i);
                        }
                    }
                    Iterator<String> keys = config.keys();
                    while (keys.hasNext()) { String key = keys.next(); current.put(key, config.get(key)); }
                    current.put("error", "").put("next", current.optLong("last") + config.getInt("interval") * 60000L);
                    Store.write(this, fresh); data = fresh;
                } }, () -> { render(); poll(); });
            } catch (Exception e) { message("Проверьте URL, JSON и интервал от 5 до 1440 минут."); }
        }));
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    private void chooseTheme() {
        new AlertDialog.Builder(this).setTitle("Тёмная тема").setSingleChoiceItems(THEMES, data.optInt("theme"), (dialog, index) -> {
            dialog.dismiss(); async(() -> { synchronized (Monitor.LOCK) {
                JSONObject fresh = Store.read(this); fresh.put("theme", index); Store.write(this, fresh); data = fresh;
            } }, this::render);
        }).setNegativeButton("Закрыть", null).show();
    }
    private void notifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 5);
        else startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results); poll();
    }
    interface PasswordAction { void accept(char[] password) throws Exception; }
    private void password(boolean exporting, PasswordAction action) {
        LinearLayout form = new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(20), 0, dp(20), 0);
        form.addView(label(exporting ? "Файл содержит доступы ко всем проектам. Сохраните пароль отдельно — он нужен для восстановления." : "Доступы из файла будут добавлены. Проекты с совпадающим ID будут заменены. Первое чтение после импорта проходит без уведомлений.", 15, muted));
        EditText pass = input(form, "Пароль · минимум 12 символов", "", true);
        EditText confirm = exporting ? input(form, "Повторите пароль", "", true) : null;
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(exporting ? "Защищённый экспорт" : "Импорт доступов")
                .setView(form).setNegativeButton("Отмена", null).setPositiveButton("Продолжить", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = pass.getText().toString();
            if (value.length() < 12 || (confirm != null && !value.equals(confirm.getText().toString()))) { pass.setError("Минимум 12 символов, пароли должны совпадать"); return; }
            char[] chars = value.toCharArray(); pass.setText(""); if (confirm != null) confirm.setText(""); dialog.dismiss();
            async(() -> { try { action.accept(chars); } finally { Arrays.fill(chars, '\0'); } }, () -> {});
        }));
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    private void exportBackup() {
        password(true, pass -> {
            JSONObject fresh = Store.read(this); JSONArray projects = fresh.getJSONArray("projects");
            JSONArray configs = new JSONArray();
            for (int i = 0; i < projects.length(); i++) {
                JSONObject p = new JSONObject(projects.getJSONObject(i).toString());
                for (String key : new String[]{"jobs", "next", "last", "error", "failures", "monitorSince", "retryAfter"}) p.remove(key);
                configs.put(p);
            }
            JSONObject backup = new JSONObject().put("version", 1).put("theme", fresh.optInt("theme")).put("projects", configs);
            pendingExport = Crypto.exportData(backup.toString().getBytes(StandardCharsets.UTF_8), pass);
            runOnUiThread(() -> startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_TITLE, "mlwatch-access.mlwatch"), 10));
        });
    }
    @Override protected void onActivityResult(int request, int result, Intent intent) {
        super.onActivityResult(request, result, intent);
        if (result != RESULT_OK || intent == null || intent.getData() == null) { pendingExport = null; return; }
        Uri uri = intent.getData();
        if (request == 10) {
            byte[] encrypted = pendingExport; pendingExport = null;
            if (encrypted == null) { message("Повторите экспорт после перезапуска приложения"); return; }
            async(() -> { try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IllegalArgumentException(); out.write(encrypted);
            } }, () -> message("Зашифрованная копия сохранена"));
        } else if (request == 11) password(false, pass -> {
            byte[] bytes;
            try (InputStream in = getContentResolver().openInputStream(uri)) { bytes = Api.readLimited(in); }
            JSONObject imported = new JSONObject(new String(Crypto.importData(bytes, pass), StandardCharsets.UTF_8));
            if (imported.getInt("version") != 1) throw new IllegalArgumentException();
            JSONArray configs = imported.getJSONArray("projects");
            if (configs.length() > 100) throw new IllegalArgumentException();
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < configs.length(); i++) {
                JSONObject p = configs.getJSONObject(i); Api.validate(p);
                UUID.fromString(p.getString("id"));
                if (!ids.add(p.getString("id"))) throw new IllegalArgumentException();
                p.put("jobs", new JSONObject()).put("last", 0).put("next", 0).put("failures", 0).put("retryAfter", 0).put("error", "");
            }
            synchronized (Monitor.LOCK) {
                JSONObject fresh = Store.read(this); JSONArray projects = fresh.getJSONArray("projects");
                for (int i = projects.length() - 1; i >= 0; i--) if (ids.contains(projects.getJSONObject(i).getString("id"))) projects.remove(i);
                if (projects.length() + configs.length() > 100) throw new IllegalArgumentException();
                for (int i = 0; i < configs.length(); i++) projects.put(configs.getJSONObject(i));
                JSONArray outbox = fresh.getJSONArray("outbox");
                for (int i = outbox.length() - 1; i >= 0; i--) if (ids.contains(outbox.getJSONObject(i).getString("projectId"))) outbox.remove(i);
                fresh.put("theme", Math.max(0, Math.min(3, imported.optInt("theme"))));
                Store.write(this, fresh); data = fresh;
            }
            runOnUiThread(() -> { render(); message("Доступы импортированы"); poll(); });
        });
    }
    private void message(String value) { new AlertDialog.Builder(this).setMessage(value).setPositiveButton("Понятно", null).show(); }
    @Override public void onBackPressed() {
        if (management) management = false;
        else if (selected != null) selected = null;
        else if (settings) settings = false;
        else { super.onBackPressed(); return; }
        render();
    }
}
