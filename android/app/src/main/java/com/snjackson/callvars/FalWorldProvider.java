package com.snjackson.callvars;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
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
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 4.4.29 World mode, Abot World (fal): Alibaba's realtime world model alibaba/abot-world-0 on fal ($0.00125 / second).
 *
 * fal serves it over WMA (WebRTC). This provider speaks the same protocol as fal.realtime.open(wma(...)) in the official
 * JS client, split so the fal key never leaves Java:
 *  - Java (this class) makes every fal call with "Authorization: Key ..." : ICE servers (wma.fal.run/ice, then the app's
 *    /ice, then public STUN), the session (one complete SDP offer to wma.fal.run/session, answer back), a heartbeat every
 *    5 s (3 refusals = the lease is gone), and uploading a picked picture to fal storage (image_url is capped at 4096
 *    characters, so a data: URL can't be sent). The key is never logged, shown, or passed to the WebView.
 *  - The WebView (assets/falworld/world.html) does only WebRTC: the receive-only video, the "control" data channel, ICE
 *    gathering, and sending the JSON control messages Java builds (FalWorldApi).
 *
 * Flow: open the session -> first video frame -> (optional) configure with the user's description / uploaded picture and
 * wait for "configured" -> controls. Moves and turns are held commands with timed releases (FalWorldApi.Held); text
 * changes are "prompt" updates, one at a time; Reset sends "reset" in a live session, or opens a new session when it ended.
 * The cost guard (WorldCost) bills from fal's answer to close, shows the running cost every second, warns 30 s before the
 * cap and closes the session at the cap (Settings > World, default 5 minutes).
 */
final class FalWorldProvider implements WorldProvider {
    static final String PREF_CAP = "world_fal_cap_min";

    private final Activity a;
    private final SharedPreferences prefs;
    private volatile Sink sink;
    private volatile WebView web;
    private volatile boolean running, firstPerson = true;
    private volatile String sessionId = "", scene = "", imageUrl = "", startPrompt = "";
    private volatile String pendingUpdate = "";
    private volatile long pendingSince;
    private volatile CountDownLatch pageLatch, offerLatch, frameLatch, updateLatch, snapLatch;
    private volatile String offerSdp = "", offerType = "offer", startError = "", snapData = "";
    private volatile WorldCost cost = new WorldCost(FalWorldApi.USD_PER_SECOND, WorldCost.DEFAULT_CAP_MIN);
    private final FalWorldApi.Held held = new FalWorldApi.Held();
    private final List<String> presets = new ArrayList<>();
    private ScheduledExecutorService ticker;
    private final ExecutorService beat = Executors.newSingleThreadExecutor(r -> new Thread(r, "FalWorldHeartbeat"));
    private final AtomicBoolean beatInFlight = new AtomicBoolean();
    private volatile int beatStrikes;
    private volatile long lastCommandSent;
    private final List<ScheduledFuture<?>> tasks = new ArrayList<>();

    FalWorldProvider(Activity a, SharedPreferences prefs) {
        this.a = a;
        this.prefs = prefs;
    }

    // ---------- Key ----------

    /** The fal key wherever the app has it (FalKey.find), or null. */
    static FalKey.Found found(Context c) {
        try {
            String seed = "";
            java.util.Map<String, ?> secure;
            try {
                SharedPreferences s = SecureStore.get(c);
                secure = s.getAll();
                seed = s.getString(SeedWorldProvider.KEY, "");
            } catch (Exception e) { secure = null; }
            return FalKey.find(secure, KeyVault.plain(c).getAll(), seed);
        } catch (Exception e) { return null; }
    }

    static boolean keySet(Context c) { return found(c) != null; }

    private String key() {
        FalKey.Found f = found(a);
        return f == null ? "" : f.value;
    }

    static int capMinutes(SharedPreferences p) { return WorldCost.clampCap(p.getInt(PREF_CAP, WorldCost.DEFAULT_CAP_MIN)); }

    WorldCost cost() { return cost; }

    @Override public String id() { return WorldAccess.FAL; }

    @Override public String label() { return "Abot World (fal)"; }

    @Override public boolean paid() { return true; }

    @Override public boolean running() { return running; }

    // ---------- Start ----------

    @Override public void start(String prompt, String imageDataUrl, boolean firstPerson, Sink sink) throws Exception {
        exit();
        this.sink = sink;
        this.firstPerson = firstPerson;
        if (key().isEmpty()) throw new Exception(WorldAccess.WAITING_FAL + ": no fal key saved in Settings > World");
        startPrompt = FalWorldApi.startPrompt(prompt, firstPerson);
        scene = startPrompt;
        imageUrl = "";
        if (imageDataUrl != null && imageDataUrl.startsWith("data:")) {
            status("Uploading your picture to fal\u2026");
            try {
                imageUrl = upload(imageDataUrl);
                event("picture uploaded for the first frame");
            } catch (Exception e) {
                event("couldn't upload the picture (" + FalWorldApi.redact(String.valueOf(e.getMessage())) + "); using the description only");
            }
        } else if (imageDataUrl != null && imageDataUrl.startsWith("https://")) imageUrl = imageDataUrl;
        openSession(true);
    }

    /** Negotiates a session, waits for the first frame, and (configure=true) applies the description / picture. */
    private void openSession(boolean configure) throws Exception {
        String k = key();
        if (k.isEmpty()) throw new Exception(WorldAccess.WAITING_FAL + ": no fal key saved in Settings > World");
        cost = new WorldCost(FalWorldApi.USD_PER_SECOND, capMinutes(prefs));
        held.clear();
        synchronized (presets) { presets.clear(); }
        pendingUpdate = "";
        startError = "";
        status("Asking fal for a network route\u2026");
        String ice = iceServers(k);

        CountDownLatch page = new CountDownLatch(1);
        a.runOnUiThread(() -> ensureWeb(page));
        if (!page.await(20, TimeUnit.SECONDS)) throw new Exception("The Abot World screen didn't load");

        offerSdp = "";
        offerLatch = new CountDownLatch(1);
        js("cvOffer(" + SeedWorldApi.quote(ice) + ")");
        status("Preparing the live connection\u2026");
        if (!offerLatch.await(30, TimeUnit.SECONDS) || offerSdp.isEmpty())
            throw new Exception(startError.isEmpty() ? "The phone couldn't prepare the WebRTC connection" : startError);

        status("Waiting for an Abot World runner on fal\u2026");
        JSONObject ans = new JSONObject(post(FalWorldApi.SESSION_URL, FalWorldApi.sessionBody(offerSdp, offerType), k, 150_000));
        sessionId = ans.optString("session_id", "");
        String sdp = ans.optString("sdp", "");
        if (sessionId.isEmpty() || sdp.isEmpty()) throw new Exception("fal didn't return a world session");
        cost.start(System.currentTimeMillis());   // billed from here
        beatStrikes = 0;
        startTicker();
        frameLatch = new CountDownLatch(1);
        js("cvAnswer(" + SeedWorldApi.quote(sdp) + "," + SeedWorldApi.quote(ans.optString("type", "answer")) + ")");
        status("Connecting to the live world\u2026");
        try {
            if (!frameLatch.await(60, TimeUnit.SECONDS)) throw new Exception("Abot World's video didn't arrive within a minute");
            if (!startError.isEmpty()) throw new Exception(startError);
            running = true;
            event("session started (" + label() + ")");
            if (configure && (!startPrompt.isEmpty() || !imageUrl.isEmpty())) {
                status("Building your world\u2026");
                String r = update("configure", FalWorldApi.configure(startPrompt, imageUrl, null), 45);
                if (!r.isEmpty()) event(r);
            }
            status("In the world (Abot World on fal)");
        } catch (Exception e) {
            endSession("", false);   // stop billing at once
            throw e;
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void ensureWeb(CountDownLatch pageReady) {
        pageLatch = pageReady;
        if (web != null) { web.reload(); return; }
        WebView w = new WebView(a);
        WebSettings ws = w.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setDomStorageEnabled(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        w.setBackgroundColor(0xFF000000);
        w.setWebChromeClient(new WebChromeClient());
        w.setWebViewClient(new WebViewClient());
        w.addJavascriptInterface(new Bridge(), "CallVarsFal");
        web = w;
        String html;
        try (InputStream in = a.getAssets().open("falworld/world.html")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            html = out.toString("UTF-8");
        } catch (Exception e) {
            html = "<html><body style='background:#000;color:#fff'>World page missing</body></html>";
        }
        // An https origin: a secure context, which WebRTC needs. The page loads nothing from the network.
        w.loadDataWithBaseURL("https://falworld.callvars.app/", html, "text/html", "UTF-8", null);
    }

    /** Calls from world.html (on a WebView thread). Nothing here is logged raw. */
    private final class Bridge {
        @JavascriptInterface public void onEvent(String type, String json) {
            JSONObject o;
            try { o = new JSONObject(json == null ? "{}" : json); } catch (Exception e) { o = new JSONObject(); }
            switch (type == null ? "" : type) {
                case "page_ready": { CountDownLatch l = pageLatch; if (l != null) l.countDown(); break; }
                case "ice_gathered":
                    event(String.format(Locale.ROOT, "network candidates: %d host, %d reflexive, %d relay (%s)",
                            o.optInt("host"), o.optInt("srflx"), o.optInt("relay"), o.optString("state")));
                    break;
                case "first_frame": {
                    CountDownLatch l = frameLatch;
                    if (l != null) l.countDown();
                    event("first frame shown");
                    break;
                }
                case "channel_open": event("control channel open"); break;
                case "channel_closed":
                    if (running) endSession("The connection to Abot World closed.", true);
                    break;
                case "hidden":
                    if (held.any()) { held.clear(); send(FalWorldApi.releaseAll()); }
                    break;
                case "error": {
                    String msg = FalWorldApi.redact(o.optString("message", "Abot World error"));
                    startError = msg;
                    CountDownLatch l = offerLatch;
                    if (l != null && l.getCount() > 0) l.countDown();
                    l = frameLatch;
                    if (l != null && l.getCount() > 0) l.countDown();
                    event("error: " + msg);
                    status(msg);
                    if (running && "ice".equals(o.optString("code"))) endSession(msg, true);
                    break;
                }
                default: break;
            }
        }

        @JavascriptInterface public void onOffer(String sdp, String type) {
            offerSdp = sdp == null ? "" : sdp;
            offerType = type == null || type.isEmpty() ? "offer" : type;
            CountDownLatch l = offerLatch;
            if (l != null) l.countDown();
        }

        @JavascriptInterface public void onData(String raw) { onServer(raw); }

        @JavascriptInterface public void onSnapshot(String tag, String dataUrl) {
            snapData = dataUrl == null ? "" : dataUrl;
            CountDownLatch l = snapLatch;
            if (l != null) l.countDown();
        }
    }

    /** A message from the model over the control channel. */
    private void onServer(String raw) {
        String t = FalWorldApi.type(raw);
        String settled = FalWorldApi.settles(t);
        if (!settled.isEmpty()) {
            if (settled.equals(pendingUpdate)) {
                pendingUpdate = "";
                CountDownLatch l = updateLatch;
                if (l != null) l.countDown();
            }
            event(settled.equals("configure") ? "world configured" : settled.equals("prompt") ? "change applied" : "world restarted");
            return;
        }
        switch (t) {
            case "session_info": {
                List<String> p = FalWorldApi.presetNames(raw);
                synchronized (presets) { presets.clear(); presets.addAll(p); }
                if (!p.isEmpty()) event("Abot World presets: " + String.join(", ", p));
                break;
            }
            case "error": {
                // Diagnostic only (the docs: it doesn't mark a failed update).
                String e = FalWorldApi.errorText(raw);
                event("Abot World: " + e);
                status(e);
                break;
            }
            case "stream_exhausted":
                endSession("Abot World ended this stream. Reset starts a new paid session.", true);
                break;
            default: break;   // stats, pong
        }
    }

    // ---------- Ticker: releases, cost, cap, heartbeat ----------

    private synchronized void startTicker() {
        stopTicker();
        ticker = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "FalWorldTicker"));
        tasks.add(ticker.scheduleAtFixedRate(this::tickHeld, 100, 100, TimeUnit.MILLISECONDS));
        tasks.add(ticker.scheduleAtFixedRate(this::tickCost, 1000, 1000, TimeUnit.MILLISECONDS));
        tasks.add(ticker.scheduleAtFixedRate(this::tickBeat, FalWorldApi.HEARTBEAT_MS, FalWorldApi.HEARTBEAT_MS, TimeUnit.MILLISECONDS));
    }

    private synchronized void stopTicker() {
        for (ScheduledFuture<?> f : tasks) f.cancel(false);
        tasks.clear();
        if (ticker != null) ticker.shutdownNow();
        ticker = null;
    }

    private void tickHeld() {
        try {
            long now = System.currentTimeMillis();
            if (held.expire(now)) sendCommands(new ArrayList<>());
            else if (held.any() && now - lastCommandSent > 500) sendCommands(new ArrayList<>());   // keep reporting what's held
        } catch (Exception ignored) { }
    }

    private void tickCost() {
        try {
            WorldCost c = cost;
            long now = System.currentTimeMillis();
            Sink s = sink;
            if (s != null && c.started()) s.cost("Abot World " + c.line(now));
            if (c.warnNow(now)) {
                status("30 seconds left in this Abot World session (cap " + WorldCost.clock(c.capSeconds) + ")");
                event("30 seconds left before the session cap");
            }
            if (c.overCap(now)) endSession("Session cap reached (" + WorldCost.clock(c.capSeconds) + "). Reset or Create starts a new paid session.", true);
        } catch (Exception ignored) { }
    }

    private void tickBeat() {
        String sid = sessionId;
        if (sid.isEmpty() || !cost.live() || !beatInFlight.compareAndSet(false, true)) return;
        beat.execute(() -> {
            try {
                String k = key();
                if (k.isEmpty()) return;
                HttpURLConnection c = Net.open(FalWorldApi.HEARTBEAT_URL);
                try {
                    c.setRequestMethod("POST");
                    c.setConnectTimeout(4000);
                    c.setReadTimeout(4000);
                    c.setRequestProperty("Authorization", FalWorldApi.authHeader(k));
                    c.setRequestProperty("Content-Type", "application/json");
                    c.setDoOutput(true);
                    try (OutputStream o = c.getOutputStream()) { o.write(FalWorldApi.heartbeatBody(sid).getBytes(StandardCharsets.UTF_8)); }
                    int code = c.getResponseCode();
                    String body = read(code >= 400 ? c.getErrorStream() : c.getInputStream());
                    if (code >= 400) { strike(); return; }
                    JSONObject o;
                    try { o = new JSONObject(body); } catch (Exception e) { strike(); return; }
                    beatStrikes = 0;
                    if (o.has("alive") && !o.optBoolean("alive", true) && running)
                        endSession("fal says this world session is no longer alive.", true);
                } finally { c.disconnect(); }
            } catch (Exception ignored) {
                // A network blip is not a strike (the bridge said nothing).
            } finally {
                beatInFlight.set(false);
            }
        });
    }

    private void strike() {
        if (++beatStrikes >= FalWorldApi.HEARTBEAT_MAX_STRIKES && running)
            endSession("fal stopped keeping this world session (heartbeat refused " + beatStrikes + " times).", true);
    }

    // ---------- Inputs ----------

    private void js(String code) {
        a.runOnUiThread(() -> { WebView w = web; if (w != null) w.evaluateJavascript(code, null); });
    }

    private void send(String message) { js("cvSend(" + SeedWorldApi.quote(message) + ")"); }

    private void sendCommands(List<String> activated) {
        lastCommandSent = System.currentTimeMillis();
        send(FalWorldApi.commands(held.active(), activated));
    }

    /** Controls wait for the first frame and for "configured". */
    private boolean controlsReady() { return running && !"configure".equals(pendingUpdate); }

    @Override public void move(String direction, int steps) {
        String c = FalWorldApi.moveCommand(direction);
        if (c.isEmpty() || !controlsReady()) return;
        boolean fresh = held.press(c, System.currentTimeMillis(), WorldCommands.holdMs(steps));
        List<String> act = new ArrayList<>();
        if (fresh) act.add(c);
        sendCommands(act);
        event("move " + direction + " " + WorldCommands.clampSteps(steps));
    }

    @Override public boolean holdKey(String direction, boolean down) {
        String c = FalWorldApi.moveCommand(direction);
        if (c.isEmpty() || !controlsReady()) return false;
        List<String> act = new ArrayList<>();
        if (down) { if (held.press(c, System.currentTimeMillis(), 0)) act.add(c); }
        else held.release(c);
        sendCommands(act);
        if (down) event("hold " + direction);
        return true;
    }

    @Override public void look(double yawDegrees, double pitchDegrees) {
        if (!controlsReady()) return;
        List<Object[]> holds = FalWorldApi.lookHolds(yawDegrees, pitchDegrees);
        if (holds.isEmpty()) return;
        List<String> act = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (Object[] h : holds) if (held.press((String) h[0], now, (Integer) h[1])) act.add((String) h[0]);
        sendCommands(act);
        if (Math.abs(yawDegrees) >= 5 || Math.abs(pitchDegrees) >= 5)
            event(String.format(Locale.ROOT, "look yaw %+.0f pitch %+.0f", yawDegrees, pitchDegrees));
    }

    /** One world update at a time (configure / prompt / reset); waits for it to apply. "" when it did. */
    private String update(String kind, String message, int waitSeconds) throws InterruptedException {
        if (!pendingUpdate.isEmpty() && System.currentTimeMillis() - pendingSince < 45_000)
            return "Still applying the last change; try again in a moment";
        pendingUpdate = kind;
        pendingSince = System.currentTimeMillis();
        CountDownLatch l = new CountDownLatch(1);
        updateLatch = l;
        if ("configure".equals(kind) || "reset".equals(kind)) { held.clear(); sendCommands(new ArrayList<>()); }
        send(message);
        if (!l.await(waitSeconds, TimeUnit.SECONDS)) {
            pendingUpdate = "";
            return "Abot World didn't confirm the " + ("prompt".equals(kind) ? "change" : kind) + " yet (it may still apply)";
        }
        return running ? "" : "The session ended before Abot World applied it";
    }

    @Override public String instruct(String text) throws Exception {
        if (!running) return "The world isn't running";
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return "Nothing to send";
        String preset = t.replaceFirst("(?i)^preset\\s*[:#]?\\s*", "");
        if (!preset.equals(t) && !preset.isEmpty()) {
            String r = update("reset", FalWorldApi.reset(null, null, preset), 30);
            scene = "";
            return r.isEmpty() ? "Switched to the " + preset + " preset world" : r;
        }
        String next = FalWorldApi.updatedScene(scene, t);
        String r = update("prompt", FalWorldApi.prompt(next), 30);
        if (r.startsWith("Still")) return r;
        scene = next;
        return r.isEmpty() ? "Changed: \u201C" + WorldScene.Ui0.clip(t, 80) + "\u201D" : r;
    }

    @Override public String guide(String objectName, List<double[]> path) {
        return "Abot World can't drag objects along a path. Ask for the change in words instead (world_change)";
    }

    @Override public void setFirstPerson(boolean fp) {
        if (fp == firstPerson) return;
        firstPerson = fp;
        if (running) {
            try { instruct(fp ? "Switch to a first-person camera at eye level" : "Switch to a third-person follow camera behind the main character"); }
            catch (Exception ignored) { }
        }
    }

    @Override public void reset() throws Exception {
        if (running) {
            String r = update("reset", FalWorldApi.reset(startPrompt, imageUrl, null), 30);
            scene = startPrompt;
            event(r.isEmpty() ? "reset to the start" : r);
            return;
        }
        // The session ended: a new one (billed again; the hub asks first).
        openSession(true);
        scene = startPrompt;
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
        WorldCost c = cost;
        long now = System.currentTimeMillis();
        List<String> p;
        synchronized (presets) { p = new ArrayList<>(presets); }
        return (running ? "Abot World (fal) session live, " + c.line(now) : "Abot World session not running"
                + (c.started() ? " (last one: " + WorldCost.clock(c.seconds(now)) + ", about " + WorldCost.money(c.usd(now)) + ")" : ""))
                + (firstPerson ? ", first person" : ", third person")
                + ". Abot World takes moves, turns and scene changes; it has no drag paths."
                + (p.isEmpty() ? "" : " Presets (world_change \"preset NAME\"): " + String.join(", ", p));
    }

    @Override public String sound() { return ""; }

    @Override public View view(Activity act) { return web; }

    /** Ends the live session: stop billing, stop the heartbeat, close WebRTC. notify = tell the hub. */
    private void endSession(String reason, boolean notify) {
        boolean was = cost.live();
        running = false;
        held.clear();
        long now = System.currentTimeMillis();
        cost.stop(now);
        stopTicker();
        if (web != null) js("cvClose()");
        sessionId = "";
        pendingUpdate = "";
        CountDownLatch l = updateLatch;
        if (l != null) l.countDown();
        if (was) {
            String sum = "session ended: " + WorldCost.clock(cost.seconds(now)) + ", about " + WorldCost.money(cost.usd(now));
            event(sum);
            Sink s = sink;
            if (s != null) s.cost("Abot World " + sum);
            if (notify && s != null && reason != null && !reason.isEmpty())
                s.closed(reason + " (" + WorldCost.clock(cost.seconds(now)) + ", about " + WorldCost.money(cost.usd(now)) + ")");
        }
    }

    @Override public void exit() {
        endSession("", false);
        WebView w = web;
        web = null;
        if (w != null) {
            a.runOnUiThread(() -> {
                try { w.postDelayed(() -> { try { w.destroy(); } catch (Exception ignored) { } }, 1500); } catch (Exception ignored) { }
            });
        }
    }

    // ---------- fal HTTP (the key stays here) ----------

    /** ICE servers as a JSON array for the page: the bridge's, else the app's /ice, else public STUN. */
    private String iceServers(String k) {
        for (String url : new String[]{FalWorldApi.ICE_URL, FalWorldApi.APP_ICE_URL}) {
            try {
                String body = url.equals(FalWorldApi.ICE_URL) ? FalWorldApi.iceBody() : "{}";
                JSONObject o = new JSONObject(post(url, body, k, 5000));
                JSONArray arr = o.optJSONArray("ice_servers");
                if (arr != null && arr.length() > 0) return arr.toString();
            } catch (Exception ignored) { }
        }
        event("no TURN relay from fal; using public STUN");
        return "[{\"urls\":\"" + FalWorldApi.DEFAULT_STUN + "\"}]";
    }

    /** Puts the picked picture on fal storage (expires in a day) and returns its https link. */
    private String upload(String dataUrl) throws Exception {
        int comma = dataUrl.indexOf(',');
        if (comma < 0) throw new Exception("not a picture");
        String type = dataUrl.substring(5, Math.max(5, dataUrl.indexOf(';'))).trim();
        if (!type.startsWith("image/")) type = "image/jpeg";
        byte[] bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
        String name = "callvars-world-" + System.currentTimeMillis() + (type.contains("png") ? ".png" : ".jpg");
        JSONObject init = new JSONObject(post(FalWorldApi.STORAGE_INITIATE_URL, FalWorldApi.uploadInitiateBody(type, name), key(), 30_000));
        String up = init.optString("upload_url", ""), file = init.optString("file_url", "");
        if (!up.startsWith("https://") || !file.startsWith("https://")) throw new Exception("fal storage didn't return an upload link");
        HttpURLConnection c = Net.open(up);
        try {
            c.setRequestMethod("PUT");
            c.setConnectTimeout(15_000);
            c.setReadTimeout(60_000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", type);
            try (OutputStream o = c.getOutputStream()) { o.write(bytes); }
            int code = c.getResponseCode();
            if (code >= 400) throw new Exception("upload failed (HTTP " + code + ")");
        } finally { c.disconnect(); }
        return file;
    }

    private String post(String url, String body, String k, int readTimeoutMs) throws Exception {
        HttpURLConnection c = Net.open(url);
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(15_000);
            c.setReadTimeout(readTimeoutMs);
            c.setRequestProperty("Authorization", FalWorldApi.authHeader(k));
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Content-Type", "application/json");
            if (url.equals(FalWorldApi.STORAGE_INITIATE_URL)) c.setRequestProperty("X-Fal-Object-Lifecycle", FalWorldApi.uploadLifecycleHeader());
            c.setDoOutput(true);
            try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
            int code = c.getResponseCode();
            String text = read(code >= 400 ? c.getErrorStream() : c.getInputStream());
            if (code >= 400) throw new Exception(FalWorldApi.errorWords(code, text));
            return text;
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return "";
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private void status(String s) { Sink k = sink; if (k != null) k.status(s); }

    private void event(String e) { Sink k = sink; if (k != null) k.event(e); }

    void release() {
        exit();
        beat.shutdownNow();
    }
}
