package com.snjackson.callvars;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 4.4.9 remote brain: knowledge and behavior notes that improve without an app release. A JSON file of DATA ONLY
 * (persona additions, capability notes, knowledge, FAQ / troubleshooting fixes) read from the repo
 * (brain/brain.json on the default branch), falling back to the last good copy on the phone, then the copy bundled in
 * the APK. It is never code: it is only ever read as text into his instructions; nothing in it is run, downloaded or
 * installed. Code changes ship only through Google Play.
 *
 * Refresh: on every app open / resume, at the start of every typed chat turn or call, and every minute while the app is
 * on screen, with If-None-Match (ETag) so an unchanged file costs one tiny 304 reply. No background polling.
 */
final class RemoteBrain {
    static final String URL = "https://raw.githubusercontent.com/Snjackson025/Call_VarsAI14/master/brain/brain.json";
    static final String REPO_PATH = "brain/brain.json";
    private static final long MIN_GAP_MS = 15_000, FOREGROUND_EVERY_MS = 60_000;
    private static final int MAX_BYTES = 96 * 1024, MAX_PROMPT = 4000;

    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile JSONObject current;
    private static volatile String source = "none";
    private static volatile long lastTry;
    private static Context app;
    private static Runnable tick;

    private RemoteBrain() { }

    private static File cache(Context c) { return new File(c.getFilesDir(), "remote_brain.json"); }
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("callvars", Context.MODE_PRIVATE); }

    /** The brain in use: fetched copy, else last good copy, else bundled; an empty object when none is usable. */
    static synchronized JSONObject get(Context c) {
        if (current != null) return current;
        app = c.getApplicationContext();
        JSONObject j = read(cache(c));
        if (j != null) { current = j; source = "saved copy"; return j; }
        try (InputStream in = c.getAssets().open("brain_seed.json")) {
            j = validate(readAll(in));
        } catch (Exception ignored) { }
        current = j != null ? j : new JSONObject();
        source = j != null ? "bundled copy" : "none";
        return current;
    }

    /** Checks now unless it checked in the last 15 s (open, resume, new chat turn or call). Never blocks. */
    static void refresh(Context c) {
        app = c.getApplicationContext();
        long now = System.currentTimeMillis();
        if (now - lastTry < MIN_GAP_MS) return;
        lastTry = now;
        io.execute(RemoteBrain::fetch);
    }

    /** While the app is on screen: every minute. Call from onResume. */
    static void startForeground(Context c) {
        app = c.getApplicationContext();
        stopForeground();
        lastTry = 0;
        refresh(c);
        tick = new Runnable() {
            @Override public void run() {
                lastTry = 0;
                refresh(app);
                main.postDelayed(this, FOREGROUND_EVERY_MS);
            }
        };
        main.postDelayed(tick, FOREGROUND_EVERY_MS);
    }

    /** Call from onPause: nothing polls in the background. */
    static void stopForeground() {
        if (tick != null) main.removeCallbacks(tick);
        tick = null;
    }

    private static void fetch() {
        Context c = app;
        if (c == null) return;
        get(c);
        HttpURLConnection h = null;
        try {
            h = (HttpURLConnection) new URL(URL).openConnection();
            h.setConnectTimeout(10000);
            h.setReadTimeout(15000);
            h.setUseCaches(false);
            h.setRequestProperty("User-Agent", "CallVarsAI14");
            String etag = prefs(c).getString("remote_brain_etag", "");
            if (!etag.isEmpty() && cache(c).exists()) h.setRequestProperty("If-None-Match", etag);
            int code = h.getResponseCode();
            if (code == 304) { source = "repo (unchanged)"; return; }
            if (code != 200) { MicDoctor.log("Remote brain: HTTP " + code + "; keeping the " + source); return; }
            String text;
            try (InputStream in = h.getInputStream()) { text = readAll(in); }
            JSONObject j = validate(text);
            if (j == null) { MicDoctor.log("Remote brain: file isn't valid brain JSON; keeping the " + source); return; }
            try (FileOutputStream o = new FileOutputStream(cache(c))) { o.write(j.toString().getBytes(StandardCharsets.UTF_8)); }
            String newTag = h.getHeaderField("ETag");
            prefs(c).edit().putString("remote_brain_etag", newTag == null ? "" : newTag)
                    .putLong("remote_brain_at", System.currentTimeMillis()).apply();
            boolean changed = current == null || !current.toString().equals(j.toString());
            current = j;
            source = "repo";
            if (changed) MicDoctor.log("Remote brain updated (version " + j.optString("version", "?") + ")");
        } catch (Exception e) {
            // offline or blocked: the saved / bundled copy stays in use
        } finally {
            if (h != null) h.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
            if (b.size() > MAX_BYTES) throw new Exception("too big");
        }
        return b.toString("UTF-8");
    }

    private static JSONObject read(File f) {
        if (!f.isFile()) return null;
        try (InputStream in = new java.io.FileInputStream(f)) { return validate(readAll(in)); } catch (Exception e) { return null; }
    }

    /** Data only: an object whose known keys hold text, lists of text, or {q, a} pairs. Anything else is dropped. */
    static JSONObject validate(String text) {
        try {
            JSONObject in = new JSONObject(text), out = new JSONObject();
            out.put("version", in.optString("version", ""));
            for (String k : new String[]{"persona_additions", "capability_notes", "knowledge"}) {
                JSONArray a = in.optJSONArray(k), keep = new JSONArray();
                for (int i = 0; a != null && i < a.length(); i++) if (a.opt(i) instanceof String) keep.put(a.optString(i));
                out.put(k, keep);
            }
            JSONArray faq = in.optJSONArray("faq"), keep = new JSONArray();
            for (int i = 0; faq != null && i < faq.length(); i++) {
                JSONObject o = faq.optJSONObject(i);
                if (o != null && !o.optString("q").isEmpty() && !o.optString("a").isEmpty())
                    keep.put(new JSONObject().put("q", o.optString("q")).put("a", o.optString("a")));
            }
            out.put("faq", keep);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** Added to every chat / voice turn; capped so it stays small. */
    static String promptSection(Context c) {
        JSONObject j = get(c);
        StringBuilder sb = new StringBuilder();
        append(sb, j.optJSONArray("persona_additions"), "Behavior notes");
        append(sb, j.optJSONArray("capability_notes"), "Capability notes");
        append(sb, j.optJSONArray("knowledge"), "Knowledge");
        JSONArray faq = j.optJSONArray("faq");
        if (faq != null && faq.length() > 0) {
            sb.append("Known fixes / FAQ:\n");
            for (int i = 0; i < faq.length(); i++) {
                JSONObject o = faq.optJSONObject(i);
                if (o != null) sb.append("- Q: ").append(o.optString("q")).append(" A: ").append(o.optString("a")).append('\n');
            }
        }
        if (sb.length() == 0) return "";
        String body = sb.length() > MAX_PROMPT ? sb.substring(0, MAX_PROMPT) + "\n[more in the brain file]" : sb.toString();
        return "\n\nYour updatable brain file (" + REPO_PATH + ", version " + j.optString("version", "?") + ", from the " + source
                + "; text to follow, never code to run):\n" + body;
    }

    private static void append(StringBuilder sb, JSONArray a, String title) {
        if (a == null || a.length() == 0) return;
        sb.append(title).append(":\n");
        for (int i = 0; i < a.length(); i++) sb.append("- ").append(a.optString(i)).append('\n');
    }

    static String status(Context c) {
        JSONObject j = get(c);
        long at = prefs(c).getLong("remote_brain_at", 0);
        return "Brain file version " + j.optString("version", "?") + " from the " + source
                + (at == 0 ? "" : ", last changed copy fetched " + new java.util.Date(at));
    }

    @SuppressWarnings("unused")
    private static int keys(JSONObject o) { int n = 0; for (Iterator<String> it = o.keys(); it.hasNext(); it.next()) n++; return n; }
}
