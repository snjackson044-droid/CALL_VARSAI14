package com.snjackson.callvars;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 4.4.25: the Realistic (Simli) face. A WebView (assets/simli/face.html) runs Simli's Compose peer-to-peer session and
 * shows the lip-synced video in place of the layered face. His own voice (the same TTS audio the phone plays, from
 * FaceBus) is resampled to PCM16 16 kHz and streamed to Simli; his voice and brain are unchanged, and Simli's returned
 * audio is not played. The session token is made here with the API key (sent only in the x-simli-api-key header to
 * api.simli.ai; never logged, never given to the page). No key, an error or a slow connect: the layered face stays,
 * with a short status line (FaceMode decides).
 */
final class SimliFace {
    private static final String API = "https://api.simli.ai";
    private static volatile SimliFace current;

    private final Activity a;
    private final SharedPreferences prefs;
    private final WebView web;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final java.util.function.Consumer<String> onStatus;

    private volatile int state = FaceMode.S_OFF;
    private volatile boolean playing;      // first video frame arrived
    private volatile boolean started;      // Simli said START: audio may be sent
    private long startedAt, failedAt, retryAfter = FaceMode.RETRY_AFTER_MS, lastWantedAt;
    private String error = "";
    private String lastStatus = "";
    private String failedKeyTail = "";
    private boolean pageReady;
    private boolean faceScreenOpen;
    private boolean homeAllowed = true;
    private boolean atHome = true;
    private int session;                   // bumps on every connect/close so late callbacks are ignored
    private boolean bgUploadTried;

    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    SimliFace(Activity a, SharedPreferences prefs, java.util.function.Consumer<String> onStatus) {
        this.a = a;
        this.prefs = prefs;
        this.onStatus = onStatus;
        web = new WebView(a) {
            // Touches go through to the screen under it (long-press leaves hologram mode, taps reach the call screen).
            @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) { return false; }
        };
        web.setBackgroundColor(Color.BLACK);
        web.setVisibility(View.GONE);
        web.setContentDescription("His realistic face");
        web.setFocusable(false);
        web.setFocusableInTouchMode(false);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setDomStorageEnabled(false);
        s.setAllowFileAccess(true);
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Bridge(), "CVSimli");
        web.loadUrl("file:///android_asset/simli/face.html");
        current = this;
        main.post(tick);
    }

    View view() { return web; }

    /** Puts the video view into parent at index (the main screen, or the Face screen). Touches pass through it. */
    void moveTo(ViewGroup parent, int index, boolean home) {
        atHome = home;
        ViewGroup old = (ViewGroup) web.getParent();
        if (old != parent) {
            if (old != null) old.removeView(web);
            parent.addView(web, Math.max(0, Math.min(index, parent.getChildCount())), new ViewGroup.LayoutParams(-1, -1));
        }
        applyLook();
    }

    void setFaceScreenOpen(boolean open) { faceScreenOpen = open; main.post(tick); }
    /** The main screen shows the live face (not the user's own photo or video). */
    void setHomeAllowed(boolean allowed) { homeAllowed = allowed; applyLook(); }

    /** The Simli video is on screen now (so the layered face under it may be covered). */
    boolean showing() { return web.getVisibility() == View.VISIBLE; }

    String statusLine() { return lastStatus; }

    private String key() { return prefs.getString("simli_key", "").trim(); }
    private boolean keySet() { return FaceMode.keySet(key()); }
    private static String tail(String k) { return k.length() >= 4 ? k.substring(k.length() - 4) + k.length() : ""; }

    /** Applies hologram fit, mirroring and visibility. */
    void applyLook() {
        boolean holo = FaceSettings.holoActive;
        web.setScaleX(FaceMode.mirrorScale(holo, FaceSettings.holoMirror));
        if (pageReady) web.evaluateJavascript("cvFit('" + FaceMode.videoFit(holo) + "')", null);
        boolean show = FaceMode.showSimli(FaceSettings.faceMode, keySet(), state) && playing && FaceSettings.on
                && (!atHome || homeAllowed);
        int v = show ? View.VISIBLE : View.GONE;
        if (web.getVisibility() != v) web.setVisibility(v);
    }

    // ------------------------------------------------------------------ connect / close loop

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (a.isFinishing() || a.isDestroyed()) { stop("app closed"); return; }
            long now = SystemClock.uptimeMillis();
            int mode = FaceSettings.faceMode;
            String k = key();
            boolean keyOk = FaceMode.keySet(k);
            if (state == FaceMode.S_FAILED && keyOk && !tail(k).equals(failedKeyTail)) { failedAt = 0; state = FaceMode.S_OFF; }  // a new key: try again
            boolean wanted = FaceMode.wanted(mode, keyOk, FaceSettings.on, FaceBus.callActive, faceScreenOpen, FaceSettings.holoActive);
            if (wanted) lastWantedAt = now;
            if (FaceMode.timedOut(state, startedAt, now)) fail("timed out", 0);
            else if (FaceMode.shouldDisconnect(mode, keyOk, state, now, lastWantedAt)) stop("not needed");
            else if (pageReady && FaceMode.shouldConnect(wanted, state, now, failedAt, retryAfter)) connect(k);
            updateStatus();
            applyLook();
            main.postDelayed(this, 1000);
        }
    };

    private void updateStatus() {
        String st = FaceMode.statusLine(FaceSettings.faceMode, keySet(), state, error);
        if (!st.equals(lastStatus)) {
            lastStatus = st;
            if (onStatus != null && !st.isEmpty() && state != FaceMode.S_CONNECTING) onStatus.accept(st);
        }
    }

    private void connect(String k) {
        state = FaceMode.S_CONNECTING;
        playing = false;
        started = false;
        error = "";
        startedAt = SystemClock.uptimeMillis();
        int my = ++session;
        String faceId = FaceMode.faceId(prefs.getString("simli_face_id", FaceMode.DEFAULT_FACE_ID));
        boolean holo = FaceSettings.holoActive;
        MicDoctor.log("Realistic face: connecting (" + FaceMode.presetName(faceId) + ")");
        io.execute(() -> {
            try {
                String bg = holo ? blackBackground(k) : null;
                int[] code = new int[1];
                String tok = http("POST", "/compose/token", k, FaceMode.tokenBody(faceId, bg, 600, 120), code);
                if (code[0] / 100 != 2) {
                    String why = code[0] == 401 || code[0] == 403 ? "the key was refused" : code[0] == 402 ? "no minutes left on the plan"
                            : code[0] == 429 ? "too many sessions" : "HTTP " + code[0];
                    main.post(() -> { if (my == session) fail(why, code[0]); });
                    return;
                }
                String token = jsonString(tok, "session_token");
                if (token.isEmpty()) { main.post(() -> { if (my == session) fail("no session token", 0); }); return; }
                int[] c2 = new int[1];
                String ice = "[]";
                try { String r = http("GET", "/compose/ice", k, null, c2); if (c2[0] / 100 == 2 && r.trim().startsWith("[")) ice = r.trim(); } catch (Exception ignored) { }
                String iceF = ice;
                main.post(() -> {
                    if (my != session || state != FaceMode.S_CONNECTING) return;
                    web.evaluateJavascript("cvStart(" + jsQuote(token) + "," + jsQuote(iceF) + ")", null);
                });
            } catch (Exception e) {
                main.post(() -> { if (my == session) fail("network error", 0); });   // the message could carry request details: not shown
            }
        });
    }

    private void fail(String why, int http) {
        session++;
        if (pageReady) web.evaluateJavascript("cvStop()", null);
        state = FaceMode.S_FAILED;
        playing = false;
        started = false;
        error = FaceMode.scrub(why, key());
        failedAt = SystemClock.uptimeMillis();
        retryAfter = FaceMode.retryAfter(http);
        failedKeyTail = tail(key());
        synchronized (pending) { pending.reset(); }
        MicDoctor.log("Realistic face unavailable: " + error + " (layered face shown)");
        updateStatus();
        applyLook();
    }

    void stop(String why) {
        session++;
        if (pageReady) web.evaluateJavascript("cvStop()", null);
        if (state == FaceMode.S_LIVE || state == FaceMode.S_CONNECTING) MicDoctor.log("Realistic face closed (" + why + ")");
        state = FaceMode.S_OFF;
        playing = false;
        started = false;
        synchronized (pending) { pending.reset(); }
        applyLook();
    }

    void destroy() {
        stop("app closed");
        main.removeCallbacksAndMessages(null);
        if (current == this) current = null;
        io.shutdownNow();
        try { ViewGroup g = (ViewGroup) web.getParent(); if (g != null) g.removeView(web); web.destroy(); } catch (Exception ignored) { }
    }

    /** Called when the hologram switch changes: swap Simli's background live (black when on, the face's own when off). */
    void hologramChanged() {
        applyLook();
        if (state != FaceMode.S_LIVE || !started) return;
        boolean holo = FaceSettings.holoActive;
        String k = key();
        io.execute(() -> {
            String id = holo ? blackBackground(k) : null;
            String msg = "BG_" + (id != null ? id : "00000000-0000-0000-0000-000000000000");
            main.post(() -> { if (state == FaceMode.S_LIVE) web.evaluateJavascript("cvText(" + jsQuote(msg) + ")", null); });
        });
    }

    // ------------------------------------------------------------------ audio in (from FaceBus, any thread)

    /** 16-bit LE mono PCM going out to the speaker now. */
    static void pcm(byte[] b, int len, int rate) {
        SimliFace f = current;
        if (f == null || !f.started) return;
        f.queue(FaceMode.to16k(b, len, rate));
    }

    static void pcm(short[] s, int rate) {
        SimliFace f = current;
        if (f == null || !f.started) return;
        f.queue(FaceMode.to16k(s, rate));
    }

    /** An audio file (his voice as MP3) that is starting to play: decoded and sent in the background. */
    static void file(String path) {
        SimliFace f = current;
        if (f == null || !f.started || path == null) return;
        android.media.MediaExtractor ex = new android.media.MediaExtractor();
        try { ex.setDataSource(path); } catch (Exception e) { ex.release(); return; }   // opened now: survives the file being deleted
        f.io.execute(() -> decodeInto(f, ex));
    }

    /** He was interrupted: drop what Simli hasn't said yet. */
    static void skip() {
        SimliFace f = current;
        if (f == null || !f.started) return;
        synchronized (f.pending) { f.pending.reset(); }
        f.main.post(() -> f.web.evaluateJavascript("cvSkip()", null));
    }

    private void queue(byte[] b) {
        if (b.length == 0) return;
        boolean first;
        synchronized (pending) {
            first = pending.size() == 0;
            pending.write(b, 0, b.length);
        }
        if (first) main.postDelayed(flush, 60);
    }

    private final Runnable flush = this::flushNow;

    private void flushNow() {
        byte[] out;
        synchronized (pending) { out = pending.toByteArray(); pending.reset(); }
        if (out.length == 0 || !started) return;
        web.evaluateJavascript("cvAudio('" + Base64.encodeToString(out, Base64.NO_WRAP) + "')", null);
    }

    private static void decodeInto(SimliFace f, android.media.MediaExtractor ex) {
        android.media.MediaCodec codec = null;
        try {
            int track = -1;
            android.media.MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                android.media.MediaFormat m = ex.getTrackFormat(i);
                String mime = m.getString(android.media.MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { track = i; fmt = m; break; }
            }
            if (track < 0) return;
            ex.selectTrack(track);
            codec = android.media.MediaCodec.createDecoderByType(fmt.getString(android.media.MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();
            int rate = fmt.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE);
            int ch = fmt.containsKey(android.media.MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) : 1;
            android.media.MediaCodec.BufferInfo info = new android.media.MediaCodec.BufferInfo();
            boolean inDone = false;
            long deadline = SystemClock.uptimeMillis() + 15000;
            while (SystemClock.uptimeMillis() < deadline && f.started) {
                if (!inDone) {
                    int ii = codec.dequeueInputBuffer(5000);
                    if (ii >= 0) {
                        java.nio.ByteBuffer ib = codec.getInputBuffer(ii);
                        int n = ib == null ? -1 : ex.readSampleData(ib, 0);
                        if (n < 0) { codec.queueInputBuffer(ii, 0, 0, 0, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true; }
                        else { codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0); ex.advance(); }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 5000);
                if (oi == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    android.media.MediaFormat of = codec.getOutputFormat();
                    rate = of.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE);
                    ch = of.containsKey(android.media.MediaFormat.KEY_CHANNEL_COUNT) ? of.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) : ch;
                } else if (oi >= 0) {
                    java.nio.ByteBuffer ob = codec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        java.nio.ShortBuffer sb = ob.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                        int frames = sb.remaining() / Math.max(1, ch);
                        short[] mono = new short[frames];
                        for (int i = 0; i < frames; i++) {
                            int sum = 0;
                            for (int c = 0; c < ch; c++) sum += sb.get(i * ch + c);
                            mono[i] = (short) (sum / Math.max(1, ch));
                        }
                        f.queue(FaceMode.to16k(mono, rate));
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((info.flags & android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            try { if (codec != null) { codec.stop(); codec.release(); } } catch (Exception ignored) { }
            ex.release();
        }
    }

    // ------------------------------------------------------------------ page events

    private final class Bridge {
        @JavascriptInterface public void onEvent(String type, String detail) {
            main.post(() -> event(type, detail));
        }
    }

    private void event(String type, String detail) {
        switch (type) {
            case "ready": pageReady = true; main.post(tick); return;
            case "start": if (state == FaceMode.S_CONNECTING) started = true; break;
            case "playing":
                if (state == FaceMode.S_CONNECTING || state == FaceMode.S_LIVE) {
                    playing = true;
                    state = FaceMode.S_LIVE;
                    retryAfter = FaceMode.RETRY_AFTER_MS;
                    MicDoctor.log("Realistic face live");
                }
                break;
            case "error":
                if (state == FaceMode.S_CONNECTING || state == FaceMode.S_LIVE) fail(detail, 0);
                return;
            case "stop":
                // Simli ended the session (idle, max length): quietly back to the layered face; reconnects when needed.
                if (state == FaceMode.S_LIVE || state == FaceMode.S_CONNECTING) stop("Simli ended it: " + FaceMode.scrub(detail, key()));
                return;
            default: break;
        }
        updateStatus();
        applyLook();
    }

    // ------------------------------------------------------------------ REST

    private static String http(String method, String path, String key, String body, int[] code) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(API + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("x-simli-api-key", key);
        c.setRequestProperty("Accept", "application/json");
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        code[0] = c.getResponseCode();
        InputStream in = code[0] < 400 ? c.getInputStream() : c.getErrorStream();
        String r = in == null ? "" : read(in);
        c.disconnect();
        return r;
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0 && b.size() < 1 << 20) b.write(buf, 0, n);
        in.close();
        return b.toString("UTF-8");
    }

    private static String jsonString(String json, String name) {
        try { return new org.json.JSONObject(json).optString(name, ""); } catch (Exception e) { return ""; }
    }

    private static String jsQuote(String s) { return org.json.JSONObject.quote(s == null ? "" : s); }

    /**
     * Hologram: a pure-black 1080x1080 background uploaded once to the user's Simli account (POST /assets/backgrounds) so
     * Simli renders him on black. Best effort: on any failure the face's own background is used and the edge fade on screen
     * still darkens the corners. The id is kept per key.
     */
    private String blackBackground(String key) {
        String saved = prefs.getString("simli_black_bg", "");
        String savedFor = prefs.getString("simli_black_bg_for", "");
        if (FaceMode.validFaceId(saved) && savedFor.equals(tail(key))) return saved;
        if (bgUploadTried) return null;
        bgUploadTried = true;
        try {
            Bitmap bm = Bitmap.createBitmap(1080, 1080, Bitmap.Config.ARGB_8888);
            bm.eraseColor(Color.BLACK);
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.PNG, 100, png);
            bm.recycle();
            String boundary = "----callvars" + System.nanoTime();
            HttpURLConnection c = (HttpURLConnection) new URL(API + "/assets/backgrounds").openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(8000);
            c.setReadTimeout(20000);
            c.setDoOutput(true);
            c.setRequestProperty("x-simli-api-key", key);
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            try (OutputStream o = c.getOutputStream()) {
                o.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"image\"; filename=\"callvars-black.png\"\r\n"
                        + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                o.write(png.toByteArray());
                o.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            String r = in == null ? "" : read(in);
            c.disconnect();
            String id = code / 100 == 2 ? jsonString(r, "id") : "";
            if (FaceMode.validFaceId(id)) {
                prefs.edit().putString("simli_black_bg", id).putString("simli_black_bg_for", tail(key)).apply();
                MicDoctor.log("Realistic face: black hologram background saved to the Simli account");
                return id;
            }
            MicDoctor.log("Realistic face: black background not accepted (HTTP " + code + "); using the face's own");
        } catch (Exception e) {
            MicDoctor.log("Realistic face: black background upload failed; using the face's own");
        }
        return null;
    }
}
