package com.snjackson.callvars;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 4.4.25: plain-Java rules for the face mode (layered face or the Realistic (Simli) face) and for when the Simli session
 * connects, falls back and reconnects. No Android classes, so it is unit tested (FaceModeTest).
 */
final class FaceMode {
    private FaceMode() { }

    /** Face modes, saved by index in "face_mode". */
    static final int LAYERED = 0, SIMLI = 1;
    static final String[] NAMES = {"Layered (the look below)", "Realistic (Simli)"};

    /** Simli session states, as SimliFace reports them. */
    static final int S_OFF = 0, S_CONNECTING = 1, S_LIVE = 2, S_FAILED = 3;

    /** Simli preset "Fred" (a Trinity-2 preset face of a man, close to his Real look). CallVars is he/him. */
    static final String DEFAULT_FACE_ID = "c1cf7312-5b70-454b-a3c2-a0b0b7e32caf";
    /** Other preset men offered in Settings, from docs.simli.com/api-reference/preset-faces. */
    static final String[][] MALE_PRESETS = {
            {"Fred", DEFAULT_FACE_ID},
            {"Jordan", "3dcb9c78-8822-4e6e-913f-b629c602524a"},
            {"Daniel", "03ce3ee8-db97-4150-a333-8f643d48fee9"},
            {"Mateo", "99767950-9d68-4783-a305-9118006d3363"},
            {"Lukas", "a36d66df-a23d-4569-996b-d0e990019857"},
            {"Hank", "9fcd5739-bf66-49a5-b525-d02d7f0bc2fc"},
            {"Victor", "3bad681f-1b4a-4507-bc54-fbc675c191b7"},
    };

    /** How long a connect may take before it counts as failed (token + WebSocket + WebRTC + first video frame). */
    static final long CONNECT_TIMEOUT_MS = 20_000;
    /** After a failure, wait this long before trying Simli again (the layered face shows meanwhile). */
    static final long RETRY_AFTER_MS = 60_000;
    /** After a bad key (401/403), don't retry until the key changes. */
    static final long RETRY_BAD_KEY_MS = Long.MAX_VALUE / 4;
    /** Keep the session this long after nothing needs it (a call just ended), so a quick next call reuses it. */
    static final long LINGER_MS = 30_000;

    private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    static int clampMode(int m) { return m == SIMLI ? SIMLI : LAYERED; }

    /** A usable face ID: a trimmed lower-case UUID, or the default preset when blank or not a UUID. */
    static String faceId(String input) {
        if (input == null) return DEFAULT_FACE_ID;
        String s = input.trim().toLowerCase(Locale.ROOT);
        return UUID.matcher(s).matches() ? s : DEFAULT_FACE_ID;
    }

    static boolean validFaceId(String input) {
        return input != null && UUID.matcher(input.trim().toLowerCase(Locale.ROOT)).matches();
    }

    static String presetName(String id) {
        String f = faceId(id);
        for (String[] p : MALE_PRESETS) if (p[1].equals(f)) return p[0];
        return "custom face";
    }

    static boolean keySet(String key) { return key != null && key.trim().length() >= 8; }

    /** True when the Simli video should be what's on screen; otherwise the layered face shows. */
    static boolean showSimli(int mode, boolean keySet, int state) {
        return mode == SIMLI && keySet && state == S_LIVE;
    }

    /** Whether a Simli session is wanted right now (it costs minutes only while connected). */
    static boolean wanted(int mode, boolean keySet, boolean faceOn, boolean callActive, boolean faceScreenOpen, boolean hologram) {
        return mode == SIMLI && keySet && faceOn && (callActive || faceScreenOpen || hologram);
    }

    /** Start connecting now? Not while one is running, and not until the retry wait after a failure has passed. */
    static boolean shouldConnect(boolean wanted, int state, long now, long failedAt, long retryAfterMs) {
        if (!wanted) return false;
        if (state == S_CONNECTING || state == S_LIVE) return false;
        if (state == S_FAILED && failedAt > 0 && now - failedAt < retryAfterMs) return false;
        return true;
    }

    /** Close a running session? When it hasn't been wanted for LINGER_MS (or the mode/key went away: at once). */
    static boolean shouldDisconnect(int mode, boolean keySet, int state, long now, long lastWantedAt) {
        if (state != S_CONNECTING && state != S_LIVE) return false;
        if (mode != SIMLI || !keySet) return true;
        return now - lastWantedAt >= LINGER_MS;
    }

    /** The connect took too long. */
    static boolean timedOut(int state, long startedAt, long now) {
        return state == S_CONNECTING && startedAt > 0 && now - startedAt >= CONNECT_TIMEOUT_MS;
    }

    /** How long to wait after a failure with this HTTP status (0 = network/other). */
    static long retryAfter(int httpStatus) {
        return httpStatus == 401 || httpStatus == 403 ? RETRY_BAD_KEY_MS : RETRY_AFTER_MS;
    }

    /** The short status line shown when the layered face is used instead of Simli, or "" when nothing needs saying. */
    static String statusLine(int mode, boolean keySet, int state, String error) {
        if (mode != SIMLI) return "";
        if (!keySet) return "Realistic face: add a Simli API key in Settings > Face. Showing the layered face.";
        switch (state) {
            case S_CONNECTING: return "Realistic face connecting\u2026";
            case S_LIVE: return "";
            case S_FAILED: return "Realistic face unavailable" + (error == null || error.isEmpty() ? "" : " (" + error + ")") + ". Showing the layered face.";
            default: return "";
        }
    }

    /** Removes the key (and anything that looks like it) from a message before it is shown or logged, and keeps it short. */
    static String scrub(String msg, String key) {
        if (msg == null) return "";
        String s = msg;
        if (key != null && key.trim().length() >= 4) s = s.replace(key.trim(), "***");
        s = s.replaceAll("(?i)(x-simli-api-key|api[_-]?key|session[_-]?token)([\"'=: ]+)[A-Za-z0-9._\\-]{6,}", "$1$2***");
        s = s.replaceAll("[\\r\\n\\t]+", " ").trim();
        return s.length() > 120 ? s.substring(0, 117) + "\u2026" : s;
    }

    /** The JSON body for POST /compose/token. bgId may be null. */
    static String tokenBody(String faceId, String bgId, int maxSessionSec, int maxIdleSec) {
        StringBuilder b = new StringBuilder();
        b.append("{\"faceId\":\"").append(faceId(faceId)).append('"')
                .append(",\"handleSilence\":true")
                .append(",\"maxSessionLength\":").append(Math.max(30, maxSessionSec))
                .append(",\"maxIdleTime\":").append(Math.max(10, maxIdleSec));
        if (validFaceId(bgId)) b.append(",\"background_id\":\"").append(bgId.trim().toLowerCase(Locale.ROOT)).append('"');
        return b.append('}').toString();
    }

    // ---- audio: Simli takes PCM16, 16 kHz, mono, little-endian ----

    static final int SIMLI_RATE = 16000;

    /** 16-bit little-endian mono PCM bytes at any rate, resampled (linear) to 16 kHz little-endian bytes. */
    static byte[] to16k(byte[] pcm, int len, int rate) {
        if (pcm == null || len < 2 || rate <= 0) return new byte[0];
        int n = Math.min(len, pcm.length) / 2;
        short[] s = new short[n];
        for (int i = 0; i < n; i++) s[i] = (short) ((pcm[2 * i] & 0xFF) | (pcm[2 * i + 1] << 8));
        return to16k(s, rate);
    }

    /** 16-bit mono samples at any rate, resampled (linear) to 16 kHz little-endian bytes. */
    static byte[] to16k(short[] s, int rate) {
        if (s == null || s.length == 0 || rate <= 0) return new byte[0];
        int outN = rate == SIMLI_RATE ? s.length : (int) ((long) s.length * SIMLI_RATE / rate);
        byte[] out = new byte[outN * 2];
        double step = (double) rate / SIMLI_RATE;
        for (int i = 0; i < outN; i++) {
            int v;
            if (rate == SIMLI_RATE) v = s[i];
            else {
                double pos = i * step;
                int a = (int) pos;
                int b = Math.min(s.length - 1, a + 1);
                double f = pos - a;
                v = (int) Math.round(s[Math.min(a, s.length - 1)] * (1 - f) + s[b] * f);
            }
            out[2 * i] = (byte) (v & 0xFF);
            out[2 * i + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    // ---- hologram ----

    /** Background colour behind the face in hologram mode: pure black, which holographic displays show as clear. */
    static final int HOLO_BG = 0xFF000000;

    /** Horizontal scale for the face view: -1 flips it (for displays that mirror the picture, like a Pepper's ghost glass). */
    static float mirrorScale(boolean hologram, boolean mirror) { return hologram && mirror ? -1f : 1f; }

    /** Simli video fit: fill the screen normally; in hologram mode show the whole picture centred on black. */
    static String videoFit(boolean hologram) { return hologram ? "contain" : "cover"; }
}
