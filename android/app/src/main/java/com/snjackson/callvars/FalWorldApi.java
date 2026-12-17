package com.snjackson.callvars;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4.4.29 World mode, Abot World (fal): the wire contract for fal's realtime world model alibaba/abot-world-0 (plain Java,
 * unit tested). No Android, no network, no key handling here: only URLs, request bodies, control messages and parsing.
 *
 * Contract (fal WMA, read from the model's llms.txt / AsyncAPI and the @fal-ai/client@alpha "fal/wma" extension):
 *  - POST https://wma.fal.run/ice {"app_id"} -> {"ice_servers":[RTCIceServer...]} (ephemeral TURN; STUN fallback)
 *  - POST https://wma.fal.run/session {"app_id","sdp","type":"offer"} (one complete, non-trickle offer) ->
 *    {"sdp","type":"answer","session_id"}
 *  - POST https://wma.fal.run/session/heartbeat {"session_id"} every 5 s -> {"alive":true}; 3 refusals in a row = lease gone
 *  - All three carry "Authorization: Key &lt;FAL_KEY&gt;". The phone makes these calls natively; the WebView only does WebRTC.
 *  - Media: receive-only video (1280x704 @ 16 fps). Control: a data channel named "control" carrying JSON:
 *    client: commands {active[], activated[]} | configure {prompt?, image_url?, preset?} (once, wait for "configured") |
 *    prompt {prompt} (wait for "prompt_applied") | reset {...} (wait for "reset_applied") | ping {ts} | stop
 *    server: session_info | configured | prompt_applied | reset_applied | stats | pong | error {error, retryable} |
 *    stream_exhausted (the session is over; a new one must be negotiated)
 *  - Billing: $0.00125 per second of session.
 */
final class FalWorldApi {
    static final String APP_ID = "alibaba/abot-world-0";
    static final String WMA_URL = "https://wma.fal.run";
    static final String ICE_URL = WMA_URL + "/ice";
    static final String SESSION_URL = WMA_URL + "/session";
    static final String HEARTBEAT_URL = WMA_URL + "/session/heartbeat";
    /** The app's own /ice route, the client's compatibility fallback when the bridge has no TURN for it. */
    static final String APP_ICE_URL = "https://fal.run/" + APP_ID + "/ice";
    static final String STORAGE_INITIATE_URL = "https://rest.fal.ai/storage/upload/initiate?storage_type=fal-cdn-v3";
    static final String DEFAULT_STUN = "stun:stun.l.google.com:19302";
    static final long HEARTBEAT_MS = 5_000L;
    static final int HEARTBEAT_MAX_STRIKES = 3;

    static final double USD_PER_SECOND = 0.00125;
    static final int PROMPT_MAX = 2000, IMAGE_URL_MAX = 4096, PRESET_MAX = 100, COMMANDS_MAX = 8;

    /** Every command name the model accepts, in a fixed order (messages list them in this order). */
    static final List<String> COMMANDS = Arrays.asList("forward", "backward", "left", "right", "look_up", "look_down", "look_left", "look_right");

    private FalWorldApi() {}

    // ---------- Auth ----------

    /** fal keys are "key_id:key_secret" (a UUID, a colon, then the secret). */
    private static final Pattern KEY_SHAPE = Pattern.compile("^[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}:[A-Za-z0-9]{16,128}$");

    static boolean looksLikeFalKey(String s) { return s != null && KEY_SHAPE.matcher(s.trim()).matches(); }

    /** The Authorization header value. The key itself must never reach logs, the screen, or the WebView. */
    static String authHeader(String key) {
        if (key == null || key.trim().isEmpty()) throw new IllegalArgumentException("No fal key");
        return "Key " + key.trim();
    }

    // ---------- Signalling bodies ----------

    static String iceBody() { return "{\"app_id\":" + q(APP_ID) + "}"; }

    static String sessionBody(String sdp, String type) {
        if (sdp == null || !sdp.startsWith("v=0")) throw new IllegalArgumentException("Not an SDP offer");
        return "{\"app_id\":" + q(APP_ID) + ",\"sdp\":" + q(sdp) + ",\"type\":" + q(type == null || type.isEmpty() ? "offer" : type) + "}";
    }

    static String heartbeatBody(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) throw new IllegalArgumentException("No session id");
        return "{\"session_id\":" + q(sessionId.trim()) + "}";
    }

    /** Storage upload (for a picked picture: image_url is capped at 4096 chars, so a data: URL can't be sent). */
    static String uploadInitiateBody(String contentType, String fileName) {
        return "{\"content_type\":" + q(contentType) + ",\"file_name\":" + q(fileName) + "}";
    }

    /** Uploaded pictures expire after a day. */
    static String uploadLifecycleHeader() { return "{\"expiration_duration_seconds\":86400}"; }

    // ---------- Control messages (client -> model) ----------

    /** commands: active = everything held now, activated = newly pressed since the last report. Unknown names are dropped. */
    static String commands(List<String> active, List<String> activated) {
        return "{\"type\":\"commands\",\"active\":" + names(active) + ",\"activated\":" + names(activated) + "}";
    }

    /** Released everything (also sent when the world loses focus). */
    static String releaseAll() { return commands(new ArrayList<>(), new ArrayList<>()); }

    /** configure (once per connection; image_url wins over preset). Empty parts are sent as null, as the schema allows. */
    static String configure(String prompt, String imageUrl, String preset) { return world("configure", prompt, imageUrl, preset); }

    /** reset: restart the world (optionally a new start) inside the same session. */
    static String reset(String prompt, String imageUrl, String preset) { return world("reset", prompt, imageUrl, preset); }

    private static String world(String type, String prompt, String imageUrl, String preset) {
        String p = clip(prompt, PROMPT_MAX), i = trim(imageUrl), s = clip(preset, PRESET_MAX);
        if (i.length() > IMAGE_URL_MAX) throw new IllegalArgumentException("The picture link is too long for Abot World (" + IMAGE_URL_MAX + " characters max)");
        if (!i.isEmpty() && !i.startsWith("https://")) throw new IllegalArgumentException("Abot World needs an https:// picture link");
        return "{\"type\":" + q(type) + ",\"prompt\":" + nq(p) + ",\"image_url\":" + nq(i) + ",\"preset\":" + nq(s) + "}";
    }

    /** prompt: change the scene while continuing this world. */
    static String prompt(String text) {
        String p = clip(text, PROMPT_MAX);
        if (p.isEmpty()) throw new IllegalArgumentException("Say what to change");
        return "{\"type\":\"prompt\",\"prompt\":" + q(p) + "}";
    }

    static String ping(long ts) { return "{\"type\":\"ping\",\"ts\":" + ts + "}"; }

    static String stop() { return "{\"type\":\"stop\"}"; }

    // ---------- Model -> client ----------

    private static final Pattern TYPE = Pattern.compile("\"type\"\\s*:\\s*\"([a-z_.\\-]+)\"");
    private static final Pattern ERROR = Pattern.compile("\"error\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** The message's type, or "" when it isn't a typed JSON object. */
    static String type(String raw) {
        if (raw == null) return "";
        Matcher m = TYPE.matcher(raw);
        return m.find() ? m.group(1) : "";
    }

    /** An error message's text (or a short default), redacted. */
    static String errorText(String raw) {
        Matcher m = raw == null ? null : ERROR.matcher(raw);
        String t = m != null && m.find() ? m.group(1).replace("\\\"", "\"").replace("\\n", " ") : "";
        return redact(t.isEmpty() ? "Abot World reported an error" : WorldScene.Ui0.clip(t, 200));
    }

    static boolean retryable(String raw) { return raw != null && raw.matches("(?s).*\"retryable\"\\s*:\\s*true.*"); }

    /** Which pending world update a server message settles: "configure", "prompt", "reset", or "". */
    static String settles(String type) {
        switch (type == null ? "" : type) {
            case "configured": return "configure";
            case "prompt_applied": return "prompt";
            case "reset_applied": return "reset";
            default: return "";
        }
    }

    /** True when the session is over (the model has no more frames; a new session must be negotiated). */
    static boolean ends(String type) { return "stream_exhausted".equals(type); }

    /** Preset names out of a session_info message (for CallVars and the screen), at most 12. */
    static List<String> presetNames(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        int at = raw.indexOf("\"presets\"");
        if (at < 0) return out;
        int open = raw.indexOf('[', at), depth = 0, end = -1;
        if (open < 0) return out;
        for (int i = open; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '[') depth++;
            else if (c == ']' && --depth == 0) { end = i; break; }
        }
        if (end < 0) return out;
        Matcher m = Pattern.compile("\"name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(raw.substring(open, end));
        while (m.find() && out.size() < 12) out.add(m.group(1));
        return out;
    }

    // ---------- Words -> commands ----------

    /** forward / back / left / right (WorldCommands) -> the model's movement command. */
    static String moveCommand(String direction) {
        switch (direction == null ? "" : direction) {
            case WorldCommands.FORWARD: return "forward";
            case WorldCommands.BACK: return "backward";
            case WorldCommands.LEFT: return "left";
            case WorldCommands.RIGHT: return "right";
            default: return "";
        }
    }

    /** Assumed turn rate while a look_* command is held (the docs give none; tuned on a live session later). */
    static final double LOOK_DEGREES_PER_SECOND = 90.0;

    /**
     * A turn (degrees right, degrees up) -> the look commands to hold and for how long: {command, ms} pairs, each held
     * 120 ms .. 2.5 s. Under 1 degree on an axis sends nothing for that axis.
     */
    static List<Object[]> lookHolds(double yawDegrees, double pitchDegrees) {
        List<Object[]> out = new ArrayList<>();
        if (Math.abs(yawDegrees) >= 1) out.add(new Object[]{yawDegrees > 0 ? "look_right" : "look_left", lookMs(yawDegrees)});
        if (Math.abs(pitchDegrees) >= 1) out.add(new Object[]{pitchDegrees > 0 ? "look_up" : "look_down", lookMs(pitchDegrees)});
        return out;
    }

    static int lookMs(double degrees) {
        long ms = Math.round(Math.abs(degrees) / LOOK_DEGREES_PER_SECOND * 1000.0);
        return (int) Math.max(120, Math.min(2500, ms));
    }

    /** The opposite command (pressing one releases the other), or "". */
    static String opposite(String c) {
        switch (c == null ? "" : c) {
            case "forward": return "backward";
            case "backward": return "forward";
            case "left": return "right";
            case "right": return "left";
            case "look_up": return "look_down";
            case "look_down": return "look_up";
            case "look_left": return "look_right";
            case "look_right": return "look_left";
            default: return "";
        }
    }

    /** The world's starting description: the user's words plus a camera line for the chosen perspective. */
    static String startPrompt(String userPrompt, boolean firstPerson) {
        String p = trim(userPrompt);
        if (p.isEmpty()) return "";
        String cam = firstPerson ? " First-person camera at eye level, smooth stable motion, upright horizon."
                : " Third-person follow camera directly behind the main character, whole body visible at lower center, smooth stable motion.";
        return clip(p + cam, PROMPT_MAX);
    }

    /**
     * A prompt update replaces the scene's description, so a change is sent on top of the current description
     * ("&lt;scene&gt; Now: make it night."). When that's over 2000 characters, the start of the scene is kept and the change
     * always fits. With no description yet (fal's default world) the change goes alone.
     */
    static String updatedScene(String scene, String change) {
        String c = trim(change);
        if (c.isEmpty()) throw new IllegalArgumentException("Say what to change");
        if (c.length() > 600) c = c.substring(0, 600);
        if (!c.matches("(?s).*[.!?]$")) c = c + ".";
        String sc = trim(scene);
        if (sc.isEmpty()) return c;
        String tail = " Now: " + c;
        int room = PROMPT_MAX - tail.length();
        if (sc.length() > room) sc = sc.substring(0, Math.max(0, room)).trim();
        return sc + tail;
    }

    /**
     * Held commands with timed releases (plain Java so the pad, the AI's moves and look turns are testable). press() with
     * ms <= 0 holds until release(). Pressing a command releases its opposite. At most 8 are held.
     */
    static final class Held {
        private final Map<String, Long> until = new LinkedHashMap<>();

        /** Returns true when the command was newly pressed (it goes in "activated"). */
        synchronized boolean press(String cmd, long now, long ms) {
            if (!COMMANDS.contains(cmd)) return false;
            until.remove(opposite(cmd));
            boolean fresh = !until.containsKey(cmd);
            if (!fresh && until.get(cmd) == Long.MAX_VALUE) return false;   // the pad is holding it
            long end = ms <= 0 ? Long.MAX_VALUE : now + ms;
            Long cur = until.get(cmd);
            until.put(cmd, cur == null ? end : Math.max(cur, end));
            while (until.size() > COMMANDS_MAX) until.remove(until.keySet().iterator().next());
            return fresh;
        }

        /** Returns true when something was released. */
        synchronized boolean release(String cmd) { return until.remove(cmd) != null; }

        /** Drops commands whose time is up; true when any were. */
        synchronized boolean expire(long now) {
            boolean any = false;
            for (java.util.Iterator<Map.Entry<String, Long>> it = until.entrySet().iterator(); it.hasNext(); ) {
                if (it.next().getValue() <= now) { it.remove(); any = true; }
            }
            return any;
        }

        synchronized void clear() { until.clear(); }

        synchronized boolean any() { return !until.isEmpty(); }

        /** Held now, in COMMANDS order. */
        synchronized List<String> active() {
            List<String> out = new ArrayList<>();
            for (String c : COMMANDS) if (until.containsKey(c)) out.add(c);
            return out;
        }
    }

    // ---------- Errors and redaction ----------

    /** An HTTP error from fal -> a short message with no key in it. */
    static String errorWords(int code, String body) {
        String b = body == null ? "" : body;
        String msg = "";
        Matcher m = Pattern.compile("\"(?:error|detail|message)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(b);
        if (m.find()) msg = m.group(1);
        String head;
        switch (code) {
            case 401: head = "fal refused the API key (401). Check the fal key in Settings > World"; break;
            case 403: head = "This fal account can't use Abot World (403)"; break;
            case 402: head = "fal says the account is out of credit (402)"; break;
            case 404: head = "fal couldn't find Abot World (404)"; break;
            case 429: head = "fal is busy or a limit was reached (429). Try again in a minute"; break;
            case 503: case 504: head = "No Abot World runner was free (" + code + "). Try again in a minute"; break;
            default: head = "fal answered HTTP " + code;
        }
        return redact(msg.isEmpty() ? head : head + ": " + WorldScene.Ui0.clip(msg, 200));
    }

    /** Removes fal keys ("uuid:secret", "Key ...") and anything key-like from text bound for logs or the screen. */
    static String redact(String s) {
        if (s == null) return "";
        String r = s.replaceAll("\\b[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}:[A-Za-z0-9]{8,}", "***")
                .replaceAll("(?i)(\\bkey\\s+)[A-Za-z0-9:._~+/=-]{12,}", "$1***");
        return SeedWorldApi.redact(r);
    }

    // ---------- JSON helpers ----------

    private static String names(List<String> l) {
        StringBuilder sb = new StringBuilder("[");
        int n = 0;
        if (l != null) for (String c : COMMANDS) {
            if (!l.contains(c) || n >= COMMANDS_MAX) continue;
            if (n++ > 0) sb.append(',');
            sb.append(q(c));
        }
        return sb.append(']').toString();
    }

    private static String trim(String s) { return s == null ? "" : s.trim(); }

    private static String clip(String s, int max) {
        String t = trim(s);
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static String q(String s) { return SeedWorldApi.quote(s); }

    private static String nq(String s) { return s == null || s.isEmpty() ? "null" : q(s); }

    static String lower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
}
