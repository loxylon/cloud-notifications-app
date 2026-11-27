package ru.loxylon.mlwatch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import javax.net.ssl.HttpsURLConnection;
import java.security.Principal;
import java.security.cert.Certificate;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class Contracts {
    static int count;
    static void check(boolean value, String message) {
        count++;
        if (!value) throw new AssertionError(message);
    }
    interface Attempt { void run() throws Exception; }
    static void rejects(Attempt attempt, String message) throws Exception {
        boolean failed = false;
        try { attempt.run(); } catch (Exception e) { failed = true; }
        check(failed, message);
    }
    static JSONArray row(String id, String status) throws Exception {
        return new JSONArray().put(new JSONObject().put("id", id).put("name", "training-" + id).put("status", status));
    }
    static String response, nextResponse;
    static String logResponse = "epoch=1 loss=0.2\n{\"epoch\":2}\nОбучение завершено\n";
    static int code = 200, requests;
    static int authCalls, cloudCalls, cloudCode = 200, unauthorizedCount;
    static boolean rejectAuth, cloudError, shortToken;
    static final List<Connection> cloudRequests = new ArrayList<>();
    static JSONArray cloudPage = new JSONArray(), cloudNext = new JSONArray();
    static class Connection extends HttpsURLConnection {
        Connection(URL url) { super(url); }
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        public ByteArrayOutputStream getOutputStream() { return body; }
        public void connect() {}
        public void disconnect() {}
        public boolean usingProxy() { return false; }
        public String getCipherSuite() { return "TLS_AES_128_GCM_SHA256"; }
        public Certificate[] getLocalCertificates() { return null; }
        public Certificate[] getServerCertificates() { return null; }
        public Principal getPeerPrincipal() { return null; }
        public Principal getLocalPrincipal() { return null; }
        public int getResponseCode() {
            if (url.getHost().equals("api.ai.cloud.ru")) {
                if (url.getPath().endsWith("service_auth")) { authCalls++; return rejectAuth ? 401 : 200; }
                cloudCalls++; cloudRequests.add(this);
                if (unauthorizedCount > 0) { unauthorizedCount--; return 401; }
                return cloudCode;
            }
            requests++; return code;
        }
        public String getHeaderField(String name) { return name.equals("Retry-After") ? "120" : null; }
        public ByteArrayInputStream getInputStream() {
            if (url.getHost().equals("api.ai.cloud.ru")) {
                if (url.getPath().endsWith("/logs")) return new ByteArrayInputStream(logResponse.getBytes(StandardCharsets.UTF_8));
                String json;
                if (url.getPath().endsWith("service_auth")) {
                    try {
                        JSONObject payload = new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
                        check(payload.getString("client_id").startsWith("fixture-client"), "documented client_id POST body");
                        check(payload.getString("client_secret").equals("fixture-secret"), "documented client_secret POST body");
                        check(getRequestMethod().equals("POST"), "service_auth uses POST");
                        check(getRequestProperty("x-api-key") == null, "workspace key only sent to job endpoint");
                    } catch (Exception e) { throw new AssertionError(e); }
                    json = "{\"status\":\"ok\",\"token\":{\"access_token\":\"fixture-session-" + authCalls + "\",\"expires_in\":" + (shortToken ? "1" : "3600") + "}}";
                } else {
                    JSONArray page = url.getQuery().contains("offset=0&") ? cloudPage : cloudNext;
                    json = "{\"count\":1,\"error_code\":" + (cloudError ? "7" : "0") + ",\"jobs\":" + page.toString() + "}";
                }
                return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
            }
            return new ByteArrayInputStream((url.getPath().equals("/next") ? nextResponse : response).getBytes(StandardCharsets.UTF_8));
        }
    }
    public static void main(String[] args) throws Exception {
        check(!Status.alert(null, "completed"), "old completed job silent");
        check(!Status.alert(null, "failed"), "old failed job silent");
        check(Status.alert("queued", "running"), "queue to run");
        check(Status.alert("queued", "completed"), "completion between polls");
        check(Status.alert("running", "failed"), "failure");
        check(!Status.alert("failed", "failed"), "terminal duplicate silent");
        check(!Status.alert("running", "cancelled"), "cancel does not send requested events");
        check(Status.normalize("SUCCEEDED").equals("completed"), "case handling");
        JSONObject data = new JSONObject().put("outbox", new JSONArray());
        JSONObject project = new JSONObject().put("id", "project-a").put("name", "Project A");
        Monitor.reconcile(data, project, row("1", "queued"), 1);
        Monitor.reconcile(data, project, row("2", "completed"), 2);
        check(data.getJSONArray("outbox").length() == 0, "initial and unseen terminal jobs silent");
        Monitor.reconcile(data, project, row("1", "running"), 3);
        Monitor.reconcile(data, project, row("1", "running"), 4);
        check(data.getJSONArray("outbox").length() == 1, "exactly one start event");
        Monitor.reconcile(data, project, row("1", "unknown"), 5);
        Monitor.reconcile(data, project, row("1", "failed"), 6);
        check(data.getJSONArray("outbox").length() == 2, "unknown state preserves known transition");
        Monitor.reconcile(data, project, row("1", "failed"), 7);
        check(data.getJSONArray("outbox").length() == 2, "no terminal repeats");
        check(project.getJSONObject("jobs").length() == 2, "history persists missing jobs");
        JSONObject timed = new JSONObject().put("id", "timed-project").put("name", "Timed");
        JSONObject timedData = new JSONObject().put("outbox", new JSONArray());
        Monitor.reconcile(timedData, timed, row("historic", "completed"), 1000);
        JSONArray recent = row("fast", "failed"); recent.getJSONObject(0).put("changedAt", 1500);
        Monitor.reconcile(timedData, timed, recent, 2000);
        check(timedData.getJSONArray("outbox").length() == 1, "new short-lived failed job between polls alerts");
        Monitor.reconcile(timedData, timed, recent, 3000);
        check(timedData.getJSONArray("outbox").length() == 1, "short-lived terminal job does not repeat");
        JSONArray historical = row("old-arrival", "completed"); historical.getJSONObject(0).put("changedAt", 500);
        Monitor.reconcile(timedData, timed, historical, 4000);
        check(timedData.getJSONArray("outbox").length() == 1, "historical terminal job arriving later is silent");
        JSONArray newRun = row("new-run", "running"); newRun.getJSONObject(0).put("changedAt", 4500);
        Monitor.reconcile(timedData, timed, newRun, 5000);
        check(timedData.getJSONArray("outbox").length() == 2, "new running job after baseline alerts");
        Monitor.reconcile(timedData, timed, row("no-clock", "failed"), 6000);
        check(timedData.getJSONArray("outbox").length() == 2, "unseen terminal with no timestamp stays silent");
        check(CloudJobs.changedAt(new JSONObject().put("status_updated_at", "2026-11-26T21:00:00+03:00"))
                == CloudJobs.changedAt(new JSONObject().put("updated_dt", "2026-11-26T18:00:00Z")), "timestamp timezone normalization");
        check(CloudJobs.changedAt(new JSONObject().put("status_updated_at", "invalid")) == 0, "invalid timestamp stays unknown");

        JSONObject projectB = new JSONObject().put("id", "project-b").put("name", "Project B");
        Monitor.reconcile(data, projectB, row("1", "queued"), 8);
        Monitor.reconcile(data, projectB, row("1", "completed"), 9);
        check(data.getJSONArray("outbox").getJSONObject(2).getString("projectId").equals("project-b"), "same job IDs isolated by project");
        check(data.getJSONArray("outbox").getJSONObject(2).getInt("sequence") == 3, "stable distinct notification IDs");

        char[] password = "long-password-for-test".toCharArray();
        byte[] plain = "{\"projects\":[{\"headers\":\"private-access\"}]}".getBytes(StandardCharsets.UTF_8);
        byte[] backup = Crypto.exportData(plain, password);
        check(Arrays.equals(plain, Crypto.importData(backup, password)), "portable encrypted round trip");
        check(!Arrays.equals(backup, Crypto.exportData(plain, password)), "random salt and nonce");
        rejects(() -> Crypto.importData(backup, "wrong-password".toCharArray()), "wrong password rejected");
        byte[] damaged = backup.clone(); damaged[damaged.length - 1] ^= 1;
        rejects(() -> Crypto.importData(damaged, password), "tamper rejected");
        rejects(() -> Crypto.importData(new byte[10], password), "truncated backup rejected");
        backup[3] = 2;
        rejects(() -> Crypto.importData(backup, password), "unknown version rejected");

        URL.setURLStreamHandlerFactory(protocol -> protocol.equals("https") ? new URLStreamHandler() {
            protected URLConnection openConnection(URL u) { return new Connection(u); }
        } : null);
        JSONObject config = new JSONObject().put("name", "Contract").put("url", "https://example.test/jobs")
                .put("interval", 15).put("headers", "{\"Authorization\":\"Bearer fixture\"}")
                .put("itemsPath", "items").put("idPath", "metadata.id").put("namePath", "name")
                .put("statusPath", "phase").put("nextPath", "next").put("statusMap", "{\"TRAINING\":\"running\"}");
        response = "{\"items\":[{\"metadata\":{\"id\":\"a\"},\"name\":\"Train A\",\"phase\":\"TRAINING\"}],\"next\":\"/next\"}";
        nextResponse = "{\"items\":[{\"metadata\":{\"id\":\"b\"},\"name\":\"Train B\",\"phase\":\"FAILED\"}],\"next\":null}";
        JSONArray jobs = Api.jobs(config);
        check(jobs.length() == 2 && requests == 2, "pagination includes history");
        check(jobs.getJSONObject(0).getString("status").equals("running"), "provider state mapping");
        check(jobs.getJSONObject(1).getString("status").equals("failed"), "default status mapping");
        nextResponse = "{\"items\":[],\"next\":\"https://other.test/steal\"}";
        rejects(() -> Api.jobs(config), "cross-origin pagination rejected");
        nextResponse = "{\"items\":[],\"next\":\"/next\"}";
        rejects(() -> Api.jobs(config), "pagination cycle rejected");
        code = 401;
        rejects(() -> Api.jobs(config), "auth error rejected");
        code = 429;
        try { Api.jobs(config); throw new AssertionError(); }
        catch (Api.Failure e) { check(e.retryAfter == 120000, "retry after honored"); }
        rejects(() -> Api.endpoint("http://example.test/jobs"), "cleartext rejected");
        rejects(() -> Api.endpoint("https://token@example.test/jobs"), "embedded credentials rejected");
        config.put("interval", 1);
        rejects(() -> Api.validate(config), "too frequent polling rejected");
        cloudContracts();
        refreshContracts();
        System.out.println("PASS · " + count + " contract assertions");
    }
    static JSONObject cloudRow(String id, String status) throws Exception {
        return new JSONObject().put("uid", id).put("job_name", "lm-job-" + id)
                .put("job_desc", "Experiment " + id).put("status", status);
    }
    static void cloudContracts() throws Exception {
        JSONObject p = new JSONObject().put("id", "cloud-project").put("provider", "mlspace")
                .put("name", "Cloud contract").put("apiKey", "fixture-key").put("workspaceId", "fixture-workspace")
                .put("clientId", "fixture-client").put("clientSecret", "fixture-secret")
                .put("region", "SR003").put("author", "researcher+training@example.test").put("interval", 15);
        byte[] encryptedConfig = Crypto.exportData(p.toString().getBytes(StandardCharsets.UTF_8), "backup-passphrase".toCharArray());
        JSONObject restored = new JSONObject(new String(Crypto.importData(encryptedConfig, "backup-passphrase".toCharArray()), StandardCharsets.UTF_8));
        Api.validate(restored);
        check(restored.getString("apiKey").equals(p.getString("apiKey"))
                && restored.getString("clientSecret").equals(p.getString("clientSecret"))
                && restored.getString("workspaceId").equals(p.getString("workspaceId")), "MLSpace access survives portable encrypted backup");
        cloudPage.put(cloudRow("1", "Pending")).put(cloudRow("2", "Failed"));
        JSONArray jobs = Api.jobs(p);
        check(jobs.length() == 2 && authCalls == 1 && cloudCalls == 1, "native MLSpace adapter routing");
        check(jobs.getJSONObject(0).getString("id").equals("1"), "documented uid field");
        check(jobs.getJSONObject(0).getString("name").equals("Experiment 1"), "job description provides short name");
        check(jobs.getJSONObject(0).getString("serverName").equals("lm-job-1"), "full server job name retained");
        check(jobs.getJSONObject(0).getString("status").equals("queued"), "Pending maps to queue");
        Connection request = cloudRequests.get(0);
        check(request.getRequestProperty("x-api-key").equals("fixture-key"), "x-api-key sent");
        check(request.getRequestProperty("x-workspace-id").equals("fixture-workspace"), "workspace header sent");
        check(request.getRequestProperty("Authorization").equals("Bearer fixture-session-1"), "Bearer token sent");
        check(request.getURL().getQuery().contains("region=SR003&offset=0&limit=1000"), "region and offset pagination");
        check(request.getURL().getQuery().contains("job_author=researcher%2Btraining%40example.test"), "author filter safely encoded");
        check(!request.getInstanceFollowRedirects(), "credentials cannot follow redirects");
        Api.jobs(p);
        check(authCalls == 1, "cached token reused");
        unauthorizedCount = 1;
        Api.jobs(p);
        check(authCalls == 2, "expired token refreshed once");
        unauthorizedCount = 3;
        rejects(() -> Api.jobs(p), "repeated unauthorized fails without loop");
        check(authCalls == 3, "bounded refresh on authentication error");
        unauthorizedCount = 0;
        p.put("clientId", "fixture-client-changed");
        Api.jobs(p);
        check(authCalls == 4, "changed credentials invalidate cached session");
        cloudPage = new JSONArray();
        for (int i = 0; i < CloudJobs.PAGE_SIZE; i++) cloudPage.put(cloudRow("page-" + i, "Running"));
        cloudNext = new JSONArray().put(cloudRow("last", "Succeeded"));
        jobs = Api.jobs(p);
        check(jobs.length() == 1001, "offset pagination ignores ambiguous count and loads all rows");
        check(cloudRequests.get(cloudRequests.size() - 1).getURL().getQuery().contains("offset=1000"), "second page offset");
        cloudNext = cloudPage;
        rejects(() -> Api.jobs(p), "server repeating a full page fails");
        cloudError = true;
        rejects(() -> Api.jobs(p), "application error inside HTTP 200 rejected");
        cloudError = false; cloudCode = 429;
        try { Api.jobs(p); throw new AssertionError(); }
        catch (Api.Failure e) { check(e.retryAfter == 120000 && e.statusCode == 429, "Cloud rate limit preserves backoff"); }
        cloudCode = 200; rejectAuth = true; p.put("id", "new-project");
        rejects(() -> Api.jobs(p), "invalid service credentials rejected");
        rejectAuth = false;
        p.put("region", "unknown");
        rejects(() -> Api.validate(p), "unsupported MLSpace region rejected");
        p.put("region", "SR003").put("id", "short-session");
        cloudPage = new JSONArray(); cloudNext = new JSONArray(); shortToken = true;
        int beforeExpiry = authCalls;
        Api.jobs(p); Api.jobs(p);
        check(authCalls == beforeExpiry + 2, "near-expiry token is renewed before next poll");
        shortToken = false;
        String[] inputs = {"Pending", "Running", "Completing", "Completed", "Succeeded", "Failed", "Restarting", "Terminated", "Terminating", "Deleted", "Stopped"};
        String[] outputs = {"queued", "running", "running", "completed", "completed", "failed", "queued", "cancelled", "cancelled", "cancelled", "cancelled"};
        for (int i = 0; i < inputs.length; i++) check(Status.normalize(inputs[i]).equals(outputs[i]), "MLSpace status " + inputs[i]);
    }

    static void refreshContracts() throws Exception {
        JSONObject p = new JSONObject().put("id", "logs-project").put("provider", "mlspace")
                .put("name", "Logs").put("apiKey", "fixture-key").put("workspaceId", "fixture-workspace")
                .put("clientId", "fixture-client").put("clientSecret", "fixture-secret")
                .put("region", "SR003").put("interval", 5);
        Api.validate(p);
        check(p.getInt("interval") == 5, "five-minute interval accepted");
        p.put("interval", 4);
        rejects(() -> Api.validate(p), "sub-five-minute interval rejected");
        p.put("interval", 5).put("next", 10000);
        check(!Monitor.due(p, 5000, false), "automatic poll respects configured interval");
        check(Monitor.due(p, 5000, true), "manual pull bypasses interval");
        p.put("enabled", false);
        check(!Monitor.due(p, 20000, false), "paused project stays paused automatically");
        check(Monitor.due(p, 5000, true), "manual poll supports paused projects");
        p.put("retryAfter", 15000);
        check(!Monitor.due(p, 5000, true), "forced poll respects server Retry-After");
        check(Monitor.due(p, 15001, true), "manual poll resumes after server delay");
        JSONObject profiles = new JSONObject().put("projects", new JSONArray().put(p));
        check(PollService.cadence(profiles) == 900000, "paused fast profile does not increase background cadence");
        p.put("enabled", true);
        check(PollService.cadence(profiles) == 300000, "background cadence supports five minutes");
        p.put("interval", 30);
        check(PollService.cadence(profiles) == 900000, "ordinary profiles retain fifteen-minute background cadence");
        p.put("interval", 5);
        String boundary = new String(new char[32767]).replace('\0', 'x') + "😀" + "next";
        check((LogsActivity.pageText(boundary, 0) + LogsActivity.pageText(boundary, 1)).equals(boundary), "log paging preserves surrogate pairs");
        check(LogsActivity.pageText("", 0).isEmpty(), "empty log page supported");
        String log = CloudJobs.logs(p, "job /?name", 500);
        check(log.equals(logResponse), "plain UTF-8 logs preserve lines and JSON-looking text");
        Connection request = cloudRequests.get(cloudRequests.size() - 1);
        check(request.getURL().getPath().endsWith("/job%20%2F%3Fname/logs"), "job name safely encoded as path segment");
        check(request.getURL().getQuery().equals("region=SR003&tail=500&verbose=true"), "documented log query parameters");
        check(request.getRequestProperty("Accept").equals("text/plain"), "plain text accepted for log endpoint");
        check(request.getRequestProperty("x-workspace-id").equals("fixture-workspace"), "log endpoint receives workspace header");
        int cachedAuth = authCalls;
        CloudJobs.logs(p, "job-name", 0);
        check(authCalls == cachedAuth, "logs reuse cached Bearer token");
        unauthorizedCount = 1;
        check(CloudJobs.logs(p, "job-name", 100).equals(logResponse), "logs refresh expired session once");
        check(authCalls == cachedAuth + 1, "single log token refresh");
        unauthorizedCount = 3;
        rejects(() -> CloudJobs.logs(p, "job-name", 100), "log authentication failure remains bounded");
        unauthorizedCount = 0; cloudCode = 429;
        try { CloudJobs.logs(p, "job-name", 100); throw new AssertionError(); }
        catch (Api.Failure e) { check(e.retryAfter == 120000, "log rate limit reaches caller"); }
        cloudCode = 200;
        rejects(() -> CloudJobs.logs(p, "", 100), "missing log job name rejected");
        rejects(() -> CloudJobs.logs(p, "job", -1), "negative log tail rejected");
        rejects(() -> Api.readLimited(new ByteArrayInputStream(new byte[Api.MAX_BYTES + 1])), "oversized log response rejected");
    }

}
