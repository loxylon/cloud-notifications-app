package ru.loxylon.mlwatch;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Typeface;
import android.view.WindowManager;
import android.widget.*;
import android.content.res.ColorStateList;
import org.json.JSONObject;
import java.text.DateFormat;
import java.util.Date;

public final class LogsActivity extends Activity {
    private static final int[] TAILS = {100, 500, 2000, 0};
    private static final int PAGE_CHARS = 32768;
    private Spinner lines;
    private String logText = "";
    private int pageIndex;
    private TextView pageLabel;
    private Button previous, next;
    private ScrollView logScroll;
    private LinearLayout navigation;
    private TextView status, body, title;
    private Button reload;
    private ProgressBar progress;
    private boolean loading;
    private long retryAfter;
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density); }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        int[] colors = Appearance.palette(getIntent().getIntExtra("theme", 0));
        getWindow().setStatusBarColor(colors[0]); getWindow().setNavigationBarColor(colors[0]);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(16), dp(20), dp(16)); root.setBackgroundColor(colors[0]);
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(dp(20) + insets.getSystemWindowInsetLeft(), dp(16) + insets.getSystemWindowInsetTop(),
                    dp(20) + insets.getSystemWindowInsetRight(), dp(16) + insets.getSystemWindowInsetBottom());
            return insets;
        });
        root.requestApplyInsets();
        Button back = new Button(this); back.setAllCaps(false); back.setText("‹ К джобам"); back.setTextColor(colors[2]);
        back.setOnClickListener(v -> finish()); root.addView(back);
        title = new TextView(this); title.setText("Логи джобы"); title.setTextColor(0xFFF0F3F1); title.setTextSize(22); root.addView(title);
        lines = new Spinner(this);
        lines.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Последние 100 строк", "Последние 500 строк", "Последние 2000 строк", "Все строки, до 8 МиБ"}));
        lines.setSelection(saved == null ? 1 : Math.max(0, Math.min(3, saved.getInt("lines", 1)))); root.addView(lines);
        reload = new Button(this); reload.setAllCaps(false); reload.setText("Обновить логи"); reload.setTextColor(colors[2]);
        reload.setOnClickListener(v -> load()); root.addView(reload);
        progress = new ProgressBar(this); progress.setIndeterminateTintList(ColorStateList.valueOf(colors[2]));
        root.addView(progress, new LinearLayout.LayoutParams(dp(30), dp(30)));
        status = new TextView(this); status.setTextColor(0xFFA7B1AC); status.setTextSize(13); root.addView(status);
        navigation = new LinearLayout(this); navigation.setOrientation(LinearLayout.HORIZONTAL);
        previous = new Button(this); previous.setText("‹ Ранее"); previous.setAllCaps(false); previous.setTextColor(colors[2]);
        next = new Button(this); next.setText("Далее ›"); next.setAllCaps(false); next.setTextColor(colors[2]);
        pageLabel = new TextView(this); pageLabel.setTextColor(0xFFA7B1AC); pageLabel.setGravity(android.view.Gravity.CENTER);
        navigation.addView(previous, new LinearLayout.LayoutParams(0, -2, 1));
        navigation.addView(pageLabel, new LinearLayout.LayoutParams(0, -1, 1));
        navigation.addView(next, new LinearLayout.LayoutParams(0, -2, 1)); root.addView(navigation);
        previous.setOnClickListener(v -> { pageIndex--; showPage(); });
        next.setOnClickListener(v -> { pageIndex++; showPage(); });
        navigation.setVisibility(android.view.View.GONE);
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); logScroll = scroll;
        body = new TextView(this); body.setTextColor(0xFFF0F3F1); body.setTextSize(13);
        body.setTypeface(Typeface.MONOSPACE); body.setTextIsSelectable(true); body.setPadding(0, dp(12), 0, dp(12));
        scroll.addView(body); root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        load();
    }
    @Override protected void onSaveInstanceState(Bundle saved) {
        super.onSaveInstanceState(saved); saved.putInt("lines", lines.getSelectedItemPosition());
    }
    private void load() {
        if (loading) return;
        if (System.currentTimeMillis() < retryAfter) {
            status.setText("Повторная загрузка после " + DateFormat.getTimeInstance().format(new Date(retryAfter))); return;
        }
        loading = true; reload.setEnabled(false); progress.setVisibility(android.view.View.VISIBLE);
        status.setText("Загрузка текущих логов…");
        int tail = TAILS[lines.getSelectedItemPosition()];
        Monitor.IO.submit(() -> {
            String result = "", error = null, jobName = "Логи джобы";
            synchronized (Monitor.LOCK) {
                JSONObject data = null, p = null;
                try {
                    data = Store.read(this); p = Store.project(data, getIntent().getStringExtra("projectId"));
                    if (p == null) throw new Api.Failure("Проект удалён или недоступен", 0);
                    JSONObject jobs = p.optJSONObject("jobs");
                    JSONObject job = jobs == null ? null : jobs.optJSONObject(getIntent().getStringExtra("jobId"));
                    if (job == null || job.optString("serverName").isEmpty())
                        throw new Api.Failure("Обновите список джоб перед чтением логов", 0);
                    jobName = job.getString("name");
                    retryAfter = p.optLong("retryAfter");
                    if (System.currentTimeMillis() < retryAfter) throw new Api.Failure("Сервер попросил отложить повторный запрос", 0);
                    result = CloudJobs.logs(p, job.getString("serverName"), tail);
                } catch (Exception e) {
                    error = e instanceof Api.Failure ? e.getMessage() : "Не удалось прочитать логи. Проверьте сеть и доступы проекта.";
                    if (e instanceof Api.Failure && ((Api.Failure) e).retryAfter > 0 && p != null) {
                        retryAfter = System.currentTimeMillis() + ((Api.Failure) e).retryAfter;
                        try { p.put("retryAfter", retryAfter); Store.write(this, data); } catch (Exception ignored) { }
                    }
                }
            }
            final String content = result, failure = error, name = jobName;
            runOnUiThread(() -> {
                loading = false;
                if (isDestroyed() || isFinishing()) return;
                title.setText(name); reload.setEnabled(true); progress.setVisibility(android.view.View.GONE);
                if (failure != null) { status.setText(failure); return; }
                logText = content; pageIndex = Math.max(0, (content.length() - 1) / PAGE_CHARS);
                showPage();
                logScroll.post(() -> logScroll.fullScroll(android.view.View.FOCUS_DOWN));
                status.setText("Получено " + DateFormat.getTimeInstance().format(new Date()) + " · автоматическая загрузка выключена");
            });
        });
    }
    static String pageText(String text, int page) {
        int start = Math.min(page * PAGE_CHARS, text.length());
        int end = Math.min((page + 1) * PAGE_CHARS, text.length());
        if (start > 0 && start < text.length() && Character.isLowSurrogate(text.charAt(start))) start--;
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end--;
        return text.substring(start, end);
    }
    private void showPage() {
        int pages = Math.max(1, (logText.length() + PAGE_CHARS - 1) / PAGE_CHARS);
        pageIndex = Math.max(0, Math.min(pages - 1, pageIndex));
        body.setText(logText.isEmpty() ? "Лог пока пуст." : pageText(logText, pageIndex));
        navigation.setVisibility(pages > 1 ? android.view.View.VISIBLE : android.view.View.GONE);
        pageLabel.setText((pageIndex + 1) + " / " + pages);
        previous.setEnabled(pageIndex > 0); next.setEnabled(pageIndex + 1 < pages);
        logScroll.post(() -> logScroll.scrollTo(0, 0));
    }

}
