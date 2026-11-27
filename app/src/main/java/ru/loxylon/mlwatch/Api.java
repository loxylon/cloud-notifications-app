package ru.loxylon.mlwatch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** HTTPS transport and compatibility adapter for existing JSON projects. */
final class Api {
    static final int MAX_BYTES = 8 * 1024 * 1024;
    static final class Failure extends Exception {
        final long retryAfter;
        final int statusCode;
        Failure(String message, long retryAfter) { this(message, retryAfter, 0); }
        Failure(String message, long retryAfter, int statusCode) {
            super(message); this.retryAfter = retryAfter; this.statusCode = statusCode;
        }
    }
    static Object path(Object value, String path) throws Exception {
        if (path.isEmpty()) return value;
        for (String key : path.split("\\.")) {
            if (!(value instanceof JSONObject)) throw new IllegalArgumentException("Проверьте пути полей JSON");
            value = ((JSONObject) value).get(key);
        }
        return value;
    }
    static URL endpoint(String raw) throws Exception {
        URL url = new URL(raw);
        if (!url.getProtocol().equals("https") || url.getHost().isEmpty() || url.getUserInfo() != null
                || url.getRef() != null) throw new IllegalArgumentException("Нужен HTTPS URL без пароля и фрагмента");
        return url;
    }
    static void validate(JSONObject p) throws Exception {
        if (p.optString("provider").equals("mlspace")) { CloudJobs.validate(p); return; }
        if (p.getString("name").trim().isEmpty()) throw new IllegalArgumentException("Введите название проекта");
        endpoint(p.getString("url"));
        int interval = p.getInt("interval");
        if (interval < 5 || interval > 1440) throw new IllegalArgumentException("Интервал от 5 до 1440 минут");
        for (String field : new String[]{"idPath", "namePath", "statusPath"}) {
            if (p.getString(field).isEmpty()) throw new IllegalArgumentException("Укажите пути ID, имени и статуса");
        }
        JSONObject headers = new JSONObject(p.getString("headers"));
        Iterator<String> keys = headers.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            if (!k.matches("[A-Za-z0-9-]+") || k.equalsIgnoreCase("Host")
                    || k.equalsIgnoreCase("Content-Length") || k.equalsIgnoreCase("Connection"))
                throw new IllegalArgumentException("Недопустимый заголовок");
            String v = headers.getString(k);
            if (v.contains("\n") || v.contains("\r")) throw new IllegalArgumentException("Перенос строки в заголовке");
        }
        JSONObject map = new JSONObject(p.getString("statusMap"));
        Iterator<String> statuses = map.keys();
        while (statuses.hasNext()) {
            String mapped = map.getString(statuses.next());
            if (!java.util.Arrays.asList("queued", "running", "completed", "failed", "cancelled").contains(mapped))
                throw new IllegalArgumentException("Неверный статус в таблице соответствий");
        }
    }
    static JSONArray jobs(JSONObject p) throws Exception {
        validate(p);
        if (p.optString("provider").equals("mlspace")) return CloudJobs.jobs(p);
        URL first = endpoint(p.getString("url"));
        URL url = first;
        JSONObject headers = new JSONObject(p.getString("headers"));
        JSONObject mapping = new JSONObject(p.getString("statusMap"));
        JSONArray result = new JSONArray();
        Set<String> pages = new HashSet<>();
        Set<String> ids = new HashSet<>();
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (pages.size() >= 100 || !pages.add(url.toString()))
                throw new Failure("Зацикленная пагинация или более 100 страниц", 0);
            Object response = request(url, headers);
            Object items = path(response, p.getString("itemsPath"));
            if (!(items instanceof JSONArray)) throw new Failure("По пути списка ожидается JSON-массив", 0);
            JSONArray rows = (JSONArray) items;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String id = String.valueOf(path(row, p.getString("idPath")));
                if (id.isEmpty() || id.equals("null")) throw new Failure("У джобы отсутствует ID", 0);
                if (!ids.add(id)) continue;
                String name = String.valueOf(path(row, p.getString("namePath")));
                String raw = String.valueOf(path(row, p.getString("statusPath")));
                String status = mapping.optString(raw, Status.normalize(raw));
                result.put(new JSONObject().put("id", id).put("name", name).put("status", status).put("raw", raw));
            }
            String nextPath = p.getString("nextPath");
            if (nextPath.isEmpty()) break;
            Object next = path(response, nextPath);
            if (next == JSONObject.NULL || next.toString().isEmpty()) break;
            URL target = endpoint(new URL(url, next.toString()).toString());
            if (!target.getHost().equalsIgnoreCase(first.getHost()) || target.getPort() != first.getPort())
                throw new Failure("Следующая страница должна быть на том же HTTPS-сервере", 0);
            url = target;
        }
        return result;
    }
    static Object request(URL url, JSONObject headers) throws Exception {
        return request(url, headers, null);
    }
    static Object request(URL url, JSONObject headers, JSONObject body) throws Exception {
        return new org.json.JSONTokener(new String(exchange(url, headers, body, "application/json"), StandardCharsets.UTF_8)).nextValue();
    }
    static String text(URL url, JSONObject headers) throws Exception {
        return new String(exchange(url, headers, null, "text/plain"), StandardCharsets.UTF_8);
    }
    private static byte[] exchange(URL url, JSONObject headers, JSONObject body, String accept) throws Exception {
        HttpsURLConnection c = (HttpsURLConnection) url.openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Accept", accept);
        Iterator<String> names = headers.keys();
        while (names.hasNext()) { String k = names.next(); c.setRequestProperty(k, headers.getString(k)); }
        try {
            if (body != null) {
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(payload.length);
                try (java.io.OutputStream out = c.getOutputStream()) { out.write(payload); }
            }
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                long retry = 0;
                try { retry = Long.parseLong(c.getHeaderField("Retry-After")) * 1000L; }
                catch (Exception ignored) {
                    long date = c.getHeaderFieldDate("Retry-After", 0);
                    if (date > 0) retry = date - System.currentTimeMillis();
                }
                throw new Failure("HTTP " + code + (code == 401 || code == 403 ? " · проверьте доступы" : ""),
                        Math.max(0, Math.min(retry, 86400000L)), code);
            }
            byte[] bytes;
            try (InputStream in = c.getInputStream()) { bytes = readLimited(in); }
            return bytes;
        } finally { c.disconnect(); }
    }
    static byte[] readLimited(InputStream in) throws Exception {
        if (in == null) throw new IllegalArgumentException("Файл недоступен");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (out.size() + n > MAX_BYTES) throw new Failure("Размер превышает 8 МиБ", 0);
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
