package ru.loxylon.mlwatch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** MLSpace public API 3.2.6, service_auth and training jobs V2. */
final class CloudJobs {
    static final String BASE = "https://api.ai.cloud.ru/public/v2";
    static final String[] REGIONS = {"DGX2-MT", "A100-MT", "SR003", "SR004", "SR005", "SR006", "SR008", "SR009"};
    static final int PAGE_SIZE = 1000;
    private static final Map<String, Session> SESSIONS = new HashMap<>();
    private static final class Session {
        String fingerprint, token;
        long expires;
    }
    static void validate(JSONObject p) throws Exception {
        for (String field : new String[]{"id", "name", "apiKey", "workspaceId", "clientId", "clientSecret", "region"}) {
            String value = p.getString(field).trim();
            if (value.isEmpty() || value.contains("\r") || value.contains("\n"))
                throw new IllegalArgumentException("Заполните поля подключения MLSpace");
        }
        if (!Arrays.asList(REGIONS).contains(p.getString("region")))
            throw new IllegalArgumentException("Выберите регион MLSpace");
        int interval = p.getInt("interval");
        if (interval < 5 || interval > 1440) throw new IllegalArgumentException("Интервал от 5 до 1440 минут");
    }
    private static String fingerprint(JSONObject p) throws Exception {
        JSONArray identity = new JSONArray().put(p.getString("clientId")).put(p.getString("clientSecret"));
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(identity.toString().getBytes(StandardCharsets.UTF_8));
        return Arrays.toString(digest);
    }
    private static void successful(JSONObject response) throws Exception {
        if (response.optInt("error_code", 0) != 0 || !response.optString("status", "ok").equalsIgnoreCase("ok"))
            throw new Api.Failure("MLSpace вернул ошибку · проверьте права и параметры проекта", 0);
    }
    private static Session session(JSONObject p, boolean refresh) throws Exception {
        String id = p.getString("id");
        String fingerprint = fingerprint(p);
        Session cached = SESSIONS.get(id);
        long now = System.currentTimeMillis();
        if (!refresh && cached != null && cached.fingerprint.equals(fingerprint) && cached.expires > now) return cached;
        JSONObject payload = new JSONObject().put("client_id", p.getString("clientId"))
                .put("client_secret", p.getString("clientSecret"));
        JSONObject response = (JSONObject) Api.request(new URL(BASE + "/service_auth"), new JSONObject(), payload);
        successful(response);
        JSONObject token = response.getJSONObject("token");
        Session next = new Session();
        next.fingerprint = fingerprint;
        next.token = token.getString("access_token");
        if (next.token.isEmpty() || next.token.contains("\r") || next.token.contains("\n"))
            throw new Api.Failure("MLSpace вернул некорректный токен", 0);
        long seconds = Math.max(0, Math.min(86400, token.getLong("expires_in")));
        next.expires = now + Math.max(0, seconds - 60) * 1000L;
        SESSIONS.put(id, next);
        return next;
    }
    private static JSONObject headers(JSONObject p, Session session) throws Exception {
        return new JSONObject().put("x-api-key", p.getString("apiKey"))
                .put("x-workspace-id", p.getString("workspaceId"))
                .put("Authorization", "Bearer " + session.token);
    }
    static synchronized JSONArray jobs(JSONObject p) throws Exception {
        validate(p);
        JSONArray result = new JSONArray();
        Set<String> seen = new HashSet<>();
        Session session = session(p, false);
        boolean refreshed = false;
        for (int page = 0; page < 100; page++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            URL url = new URL(BASE + "/jobs?region=" + encode(p.getString("region"))
                    + "&offset=" + page * PAGE_SIZE + "&limit=" + PAGE_SIZE
                    + (p.optString("author").isEmpty() ? "" : "&job_author=" + encode(p.getString("author"))));
            JSONObject response;
            try { response = (JSONObject) Api.request(url, headers(p, session)); }
            catch (Api.Failure e) {
                if (e.statusCode != 401 || refreshed) throw e;
                session = session(p, true);
                refreshed = true;
                response = (JSONObject) Api.request(url, headers(p, session));
            }
            successful(response);
            JSONArray rows = response.getJSONArray("jobs");
            int added = 0;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject source = rows.getJSONObject(i);
                String id = source.getString("uid");
                if (id.isEmpty()) throw new Api.Failure("В ответе MLSpace отсутствует UID джобы", 0);
                if (!seen.add(id)) continue;
                String name = source.getString("job_name");
                String description = source.isNull("job_desc") ? "" : source.optString("job_desc").trim();
                String raw = source.getString("status");
                result.put(new JSONObject().put("id", id).put("serverName", name)
                        .put("name", description.isEmpty() ? name : description.split("\\R", 2)[0])
                        .put("status", Status.normalize(raw)).put("raw", raw)
                        .put("changedAt", changedAt(source)));
                added++;
            }
            // The schema does not define count as total versus page size. Exhaust the offset pages.
            if (rows.length() < PAGE_SIZE) return result;
            if (added == 0) throw new Api.Failure("MLSpace повторяет страницу списка джоб", 0);
        }
        throw new Api.Failure("Список превышает 100 страниц · уточните фильтр автора", 0);
    }
    static synchronized String logs(JSONObject p, String jobName, int tail) throws Exception {
        validate(p);
        if (jobName.isEmpty() || tail < 0 || tail > 5000) throw new IllegalArgumentException("Неверные параметры лога");
        URL url = new URL(BASE + "/jobs/" + encode(jobName).replace("+", "%20")
                + "/logs?region=" + encode(p.getString("region")) + "&tail=" + tail + "&verbose=true");
        Session session = session(p, false);
        try { return Api.text(url, headers(p, session)); }
        catch (Api.Failure e) {
            if (e.statusCode != 401) throw e;
            return Api.text(url, headers(p, session(p, true)));
        }
    }
    static long changedAt(JSONObject source) {
        for (String field : new String[]{"status_updated_at", "updated_dt", "completed_dt", "created_dt"}) {
            if (source.isNull(field)) continue;
            try { return java.time.OffsetDateTime.parse(source.getString(field)).toInstant().toEpochMilli(); }
            catch (Exception ignored) { /* A missing or malformed timestamp cannot establish a new event. */ }
        }
        return 0;
    }
    private static String encode(String value) throws Exception { return URLEncoder.encode(value, "UTF-8"); }
}
