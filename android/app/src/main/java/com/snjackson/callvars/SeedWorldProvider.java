package com.snjackson.callvars;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 4.4.28 World mode, Seed-World provider: ByteDance's Doubao Seed-World 1.0 Preview on Volcano Engine Ark (invite-only).
 *
 * Control (REST, SeedWorldApi): Create World -> poll Get World until succeeded -> Create Session (short-lived connection
 * token, 15 minutes, one entry) -> after exit, Get Session for the recording (720p mp4) and the interaction log. The Ark
 * API key comes from the encrypted store (SecureStore "seed_world_key", Settings > World) and is only used in these calls;
 * it is never logged, shown, or passed to the WebView.
 *
 * Live (assets/seedworld/world.html): a WebView hosts the official Web SDK, which plays the synchronized video and audio
 * and takes the inputs: WASD key holds (move), sendViewDelta (look), left-button pointer drags (guide an object), text
 * instructions (sendContent) and suggestions. Snapshots read the current video frame. A session lasts at most 60 s; when it
 * ends, Reset starts a new session on the same world (billed again, so CallVars asks first).
 */
final class SeedWorldProvider implements WorldProvider {
    static final String KEY = "seed_world_key";
    static final String PREF_BASE = "seed_world_base_url", PREF_MODEL = "seed_world_model", PREF_SDK = "seed_world_sdk_url";

    private final Activity a;
    private final SharedPreferences prefs;
    private volatile Sink sink;
    private volatile WebView web;
    private volatile boolean running, connected;
    private volatile String worldId = "", sessionId = "", lastState = "";
    private volatile boolean firstPerson = true;
    private final List<String> suggestions = new ArrayList<>();   // "id: label"
    private final List<String> events = new ArrayList<>();
    private volatile CountDownLatch snapLatch;
    private volatile String snapData = "";
    private volatile CountDownLatch connectLatch;
    private volatile String connectError = "";

    SeedWorldProvider(Activity a, SharedPreferences prefs) {
        this.a = a;
        this.prefs = prefs;
    }

    static boolean keySet(android.content.Context c) {
        try { return !SecureStore.get(c).getString(KEY, "").trim().isEmpty(); } catch (Exception e) { return false; }
    }

    private String key() { return SecureStore.get(a).getString(KEY, "").trim(); }

    private String base() { return SeedWorldApi.base(prefs.getString(PREF_BASE, SeedWorldApi.DEFAULT_BASE_URL)); }

    private String model() {
        String m = prefs.getString(PREF_MODEL, SeedWorldApi.DEFAULT_MODEL);
        return m == null || m.trim().isEmpty() ? SeedWorldApi.DEFAULT_MODEL : m.trim();
    }

    private String sdkUrl() {
        String u = prefs.getString(PREF_SDK, SeedWorldApi.DEFAULT_SDK_URL);
        return u == null || !u.trim().startsWith("https://") ? SeedWorldApi.DEFAULT_SDK_URL : u.trim();
    }

    @Override public String id() { return WorldAccess.SEED; }

    @Override public String label() { return "Seed-World 1.0"; }

    @Override public boolean paid() { return true; }

    @Override public boolean running() { return running; }

    // ---------- Start ----------

    @Override public void start(String prompt, String imageDataUrl, boolean firstPerson, Sink sink) throws Exception {
        exit();
        this.sink = sink;
        this.firstPerson = firstPerson;
        synchronized (suggestions) { suggestions.clear(); }
        status("Asking Seed-World to build the world\u2026");
        JSONObject made = new JSONObject(http("POST", SeedWorldApi.worldsUrl(base()),
                SeedWorldApi.createWorldBody(model(), prompt, imageDataUrl, firstPerson)));
        worldId = made.optString("world_id", "");
        if (worldId.isEmpty()) throw new Exception("Seed-World didn't return a world id");
        event("world " + worldId + " created; building");
        long deadline = System.currentTimeMillis() + SeedWorldApi.POLL_DEADLINE_MS;
        String st = "";
        for (int i = 0; i < SeedWorldApi.POLL_MAX && System.currentTimeMillis() < deadline; i++) {
            JSONObject w = new JSONObject(http("GET", SeedWorldApi.worldUrl(base(), worldId), null));
            st = w.optString("status", "");
            status(SeedWorldApi.worldStatusWords(st));
            if ("failed".equals(st)) {
                JSONObject e = w.optJSONObject("error");
                throw new Exception("Seed-World couldn't build the world" + (e == null ? "" : ": " + SeedWorldApi.redact(e.optString("message", e.optString("code", "")))));
            }
            if ("succeeded".equals(st)) break;
            Thread.sleep(SeedWorldApi.POLL_MS);
        }
        if (!"succeeded".equals(st)) throw new Exception("Seed-World took too long to build the world (30 minutes)");
        enterSession();
    }

    /** Creates a session on the current world and connects the Web SDK to it. */
    private void enterSession() throws Exception {
        status("Opening a live session\u2026");
        JSONObject s = new JSONObject(http("POST", SeedWorldApi.sessionsUrl(base()),
                SeedWorldApi.createSessionBody(worldId, SeedWorldApi.MAX_DURATION_S, false)));
        sessionId = s.optString("session_id", "");
        JSONObject tok = s.optJSONObject("connection_token");
        if (sessionId.isEmpty() || tok == null) throw new Exception("Seed-World didn't return a session");
        if (!SeedWorldApi.tokenUsable(tok.optLong("expires_at", 0), System.currentTimeMillis()))
            throw new Exception("Seed-World's session token had already expired (check the phone's clock)");
        JSONObject conn = new JSONObject().put("session_id", sessionId).put("connection_token", tok)
                .put("connection_config", s.optJSONObject("connection_config"));
        connectError = "";
        connected = false;
        connectLatch = new CountDownLatch(1);
        CountDownLatch pageReady = new CountDownLatch(1);
        a.runOnUiThread(() -> { ensureWeb(pageReady); });
        if (!pageReady.await(20, TimeUnit.SECONDS)) throw new Exception("The Seed-World screen didn't load");
        final String js = "cvStart(" + SeedWorldApi.quote(conn.toString()) + "," + SeedWorldApi.quote(sdkUrl()) + ")";
        a.runOnUiThread(() -> { WebView w = web; if (w != null) w.evaluateJavascript(js, null); });
        if (!connectLatch.await(45, TimeUnit.SECONDS)) throw new Exception("Seed-World's live connection didn't open in time");
        if (!connectError.isEmpty()) throw new Exception(connectError);
        running = true;
        status("In the world (Seed-World, up to 60 s per session)");
        event("session started");
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void ensureWeb(CountDownLatch pageReady) {
        if (web != null) {   // a new session in the same page: just reload it
            pageLatch = pageReady;
            web.reload();
            return;
        }
        pageLatch = pageReady;
        WebView w = new WebView(a);
        WebSettings ws = w.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        w.setBackgroundColor(0xFF000000);
        w.setWebChromeClient(new WebChromeClient());
        w.setWebViewClient(new WebViewClient());
        w.addJavascriptInterface(new Bridge(), "CallVarsWorld");
        web = w;
        status("Connecting to the live world\u2026");
        String html;
        try (InputStream in = a.getAssets().open("seedworld/world.html")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            html = out.toString("UTF-8");
        } catch (Exception e) {
            html = "<html><body style='background:#000;color:#fff'>World page missing</body></html>";
        }
        // An https origin so the SDK module can load from its CDN and WebTransport is allowed (secure context).
        w.loadDataWithBaseURL("https://world.callvars.app/", html, "text/html", "UTF-8", null);
    }

    private volatile CountDownLatch pageLatch;

    /** Calls from world.html (on a WebView thread). */
    private final class Bridge {
        @JavascriptInterface public void onEvent(String type, String json) {
            JSONObject o;
            try { o = new JSONObject(json == null ? "{}" : json); } catch (Exception e) { o = new JSONObject(); }
            switch (type) {
                case "page_ready": { CountDownLatch l = pageLatch; if (l != null) l.countDown(); break; }
                case "connected": connected = true; { CountDownLatch l = connectLatch; if (l != null) l.countDown(); } break;
                case "state_changed": lastState = o.optString("state", ""); break;
                case "first_frame_rendered": status("In the world"); event("first frame shown"); break;
                case "suggestions.created": {
                    JSONArray arr = o.optJSONArray("suggestions");
                    synchronized (suggestions) {
                        suggestions.clear();
                        if (arr != null) for (int i = 0; i < arr.length() && i < 8; i++) {
                            JSONObject s = arr.optJSONObject(i);
                            if (s != null) suggestions.add(s.optString("suggestion_id") + ": " + s.optString("label"));
                        }
                    }
                    if (!suggestions.isEmpty()) event("Seed-World suggests: " + String.join(" | ", suggestionsCopy()));
                    break;
                }
                case "session.closed": {
                    running = false;
                    String why = o.optString("finish_reason", "");
                    String words = "max_duration_reached".equals(why) ? "The 60-second session ended. Reset starts a new one on the same world."
                            : "error".equals(why) ? "Seed-World closed the session after an error" : "Left the world";
                    event("session closed (" + (why.isEmpty() ? "closed" : why) + ")");
                    Sink s = sink;
                    if (s != null) s.closed(words);
                    fetchRecordingLater(sessionId);
                    break;
                }
                case "error": {
                    String msg = SeedWorldApi.redact(o.optString("message", "Seed-World error"));
                    CountDownLatch l = connectLatch;
                    if (!connected && l != null && l.getCount() > 0) { connectError = msg; l.countDown(); }
                    event("error: " + msg);
                    status(msg);
                    break;
                }
                case "guided": event("drag path sent (" + o.optInt("points") + " points)"); break;
                case "sent": event("instruction delivered"); break;
                default: break;
            }
        }

        @JavascriptInterface public void onSnapshot(String tag, String dataUrl) {
            snapData = dataUrl == null ? "" : dataUrl;
            CountDownLatch l = snapLatch;
            if (l != null) l.countDown();
        }
    }

    // ---------- Inputs ----------

    private void js(String code) {
        a.runOnUiThread(() -> { WebView w = web; if (w != null) w.evaluateJavascript(code, null); });
    }

    @Override public void move(String direction, int steps) {
        String k = WorldCommands.key(direction);
        if (k.isEmpty() || !running) return;
        js("cvMove('" + k + "'," + WorldCommands.holdMs(steps) + ")");
        event("move " + direction + " " + WorldCommands.clampSteps(steps));
    }

    @Override public boolean holdKey(String direction, boolean down) {
        String k = WorldCommands.key(direction);
        if (k.isEmpty() || !running) return false;
        js("cvKey('" + k + "'," + down + ")");
        if (down) event("hold " + direction);
        return true;
    }

    @Override public void look(double yawDegrees, double pitchDegrees) {
        if (!running) return;
        double[] dx = WorldCommands.viewDeltas(yawDegrees), dy = WorldCommands.viewDeltas(-pitchDegrees);
        js("cvLook(" + arr(dx) + "," + arr(dy) + ")");
        if (Math.abs(yawDegrees) >= 1 || Math.abs(pitchDegrees) >= 1) event(String.format(java.util.Locale.ROOT, "look yaw %+.0f pitch %+.0f", yawDegrees, pitchDegrees));
    }

    private static String arr(double[] v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) { if (i > 0) sb.append(','); sb.append(String.format(java.util.Locale.ROOT, "%.4f", v[i])); }
        return sb.append(']').toString();
    }

    @Override public String instruct(String text) {
        if (!running) return "The world isn't running";
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return "Nothing to send";
        if (t.matches("(?i)^suggestion\\s*[:#]?\\s*([A-Za-z0-9._-]+)$")) {
            String id = t.replaceAll("(?i)^suggestion\\s*[:#]?\\s*", "");
            js("cvSuggest(" + SeedWorldApi.quote(id) + ")");
            event("picked suggestion " + id);
            return "Picked suggestion " + id;
        }
        js("cvSend(" + SeedWorldApi.quote(WorldScene.Ui0.clip(t, 500)) + ")");
        event("instruction: " + WorldScene.Ui0.clip(t, 80));
        return "Sent to Seed-World: \u201C" + WorldScene.Ui0.clip(t, 80) + "\u201D (the next frames show the change)";
    }

    @Override public String guide(String objectName, List<double[]> path) {
        if (!running) return "The world isn't running";
        if (path == null || path.size() < 2) return "Draw a longer path";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < path.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(String.format(java.util.Locale.ROOT, "[%.4f,%.4f]", path.get(i)[0], path.get(i)[1]));
        }
        js("cvGuide(" + sb.append(']') + ")");
        event("drag path (" + path.size() + " points)" + (objectName == null || objectName.isEmpty() ? "" : " for " + objectName));
        return "Sent the drag path to Seed-World";
    }

    @Override public void setFirstPerson(boolean fp) {
        if (fp == firstPerson) return;
        firstPerson = fp;
        // Seed-World fixes the perspective when the world is built; mid-session, ask for it in words too.
        if (running) instruct(fp ? "Switch to a first-person view" : "Switch to a third-person view, showing the main character");
    }

    @Override public void reset() throws Exception {
        if (worldId.isEmpty()) throw new Exception("No world yet");
        closeSession();
        enterSession();
        event("reset: new session on the same world");
    }

    @Override public Bitmap snapshot() {
        if (web == null) return null;
        snapData = "";
        snapLatch = new CountDownLatch(1);
        js("cvSnapshot('s')");
        try { snapLatch.await(4, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        String d = snapData;
        int comma = d.indexOf(',');
        if (comma < 0) return null;
        try {
            byte[] b = Base64.decode(d.substring(comma + 1), Base64.DEFAULT);
            return BitmapFactory.decodeByteArray(b, 0, b.length);
        } catch (Exception e) { return null; }
    }

    @Override public String describe() {
        List<String> s = suggestionsCopy();
        return (running ? "Seed-World session live" : "Seed-World session not running")
                + (firstPerson ? ", first person" : ", third person")
                + (s.isEmpty() ? "" : ". Seed-World's suggestions (pick one with world_change suggestion_id): " + String.join(" | ", s));
    }

    @Override public String sound() {
        return running ? "Seed-World plays synchronized audio with the video on the phone's speaker (the audio itself isn't sent to you)" : "";
    }

    List<String> suggestionsCopy() { synchronized (suggestions) { return new ArrayList<>(suggestions); } }

    List<String> events(int n) {
        synchronized (events) { return new ArrayList<>(events.subList(Math.max(0, events.size() - n), events.size())); }
    }

    @Override public View view(Activity act) { return web; }

    private void closeSession() {
        if (web != null) js("cvClose()");
        running = false;
    }

    @Override public void exit() {
        boolean had = web != null;
        closeSession();
        if (had) {
            WebView w = web;
            web = null;
            a.runOnUiThread(() -> {
                try {
                    w.evaluateJavascript("cvClose()", null);
                    w.postDelayed(() -> { try { w.destroy(); } catch (Exception ignored) { } }, 1500);
                } catch (Exception ignored) { }
            });
        }
    }

    // ---------- Recording ----------

    /** After a session ends, Seed-World makes a 720p mp4 and an interaction log (links last 24 h). Polls up to 5 minutes. */
    private void fetchRecordingLater(String sid) {
        if (sid == null || sid.isEmpty()) return;
        new Thread(() -> {
            long end = System.currentTimeMillis() + 5 * 60_000L;
            try {
                for (int i = 0; i < 30 && System.currentTimeMillis() < end; i++) {
                    Thread.sleep(10_000);
                    JSONObject s = new JSONObject(http("GET", SeedWorldApi.sessionUrl(base(), sid), null));
                    String st = s.optString("status", "");
                    if ("failed".equals(st)) { event("recording failed"); return; }
                    if ("succeeded".equals(st)) {
                        JSONObject c = s.optJSONObject("content");
                        String v = c == null ? "" : c.optString("video_url", "");
                        if (!v.isEmpty()) {
                            event("recording ready (link valid 24 h)");
                            Sink k = sink;
                            if (k != null) k.event("RECORDING " + v);
                        }
                        return;
                    }
                }
            } catch (Exception e) {
                event("couldn't fetch the recording: " + SeedWorldApi.redact(String.valueOf(e.getMessage())));
            }
        }, "SeedWorldRecording").start();
    }

    // ---------- HTTP ----------

    private String http(String method, String url, String body) throws Exception {
        String k = key();
        if (k.isEmpty()) throw new Exception(WorldAccess.WAITING + ": no API key saved in Settings > World");
        HttpURLConnection c = Net.open(url);
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(15_000);
            c.setReadTimeout(30_000);
            c.setRequestProperty("Authorization", "Bearer " + k);
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                try (OutputStream o = c.getOutputStream()) { o.write(b); }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = "";
            if (in != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                in.close();
                text = out.toString("UTF-8");
            }
            if (code >= 400) throw new Exception(SeedWorldApi.errorWords(code, text));
            return text;
        } finally {
            c.disconnect();
        }
    }

    private void status(String s) { Sink k = sink; if (k != null) k.status(s); }

    private void event(String e) {
        synchronized (events) {
            events.add(e);
            if (events.size() > 40) events.remove(0);
        }
        Sink k = sink;
        if (k != null) k.event(e);
    }
}
