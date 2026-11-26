package ru.loxylon.mlwatch;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

final class Store {
    private static JSONObject state;
    static synchronized JSONObject read(Context c) throws Exception {
        if (state == null) {
            AtomicFile f = file(c);
            if (f.getBaseFile().exists()) {
                state = new JSONObject(new String(Crypto.open(f.readFully(), Crypto.deviceKey()), StandardCharsets.UTF_8));
            } else {
                state = new JSONObject().put("version", 1).put("theme", 0)
                        .put("projects", new JSONArray()).put("outbox", new JSONArray());
            }
        }
        return new JSONObject(state.toString());
    }
    static synchronized void write(Context c, JSONObject next) throws Exception {
        byte[] encrypted = Crypto.seal(next.toString().getBytes(StandardCharsets.UTF_8), Crypto.deviceKey());
        AtomicFile f = file(c);
        FileOutputStream stream = null;
        try {
            stream = f.startWrite();
            stream.write(encrypted);
            f.finishWrite(stream);
            state = new JSONObject(next.toString());
        } catch (Exception e) { f.failWrite(stream); throw e; }
    }
    private static AtomicFile file(Context c) {
        return new AtomicFile(new File(c.getNoBackupFilesDir(), "projects.enc"));
    }
    static JSONObject project(JSONObject data, String id) throws Exception {
        JSONArray all = data.getJSONArray("projects");
        for (int i = 0; i < all.length(); i++) {
            JSONObject p = all.getJSONObject(i);
            if (p.getString("id").equals(id)) return p;
        }
        return null;
    }
}
