package com.snjackson.callvars;

import java.util.Locale;

/**
 * 4.4.28 World mode: the Seed-World 1.0 Open API on Volcano Engine Ark, as published on 2026-12-15 (plain Java, unit
 * tested; the HTTP calls are in SeedWorldProvider).
 *
 * Docs: https://ark.volcengine.com/region:cn-beijing/docs/seed-world-1-0 (integration guide),
 * https://docs.volcengine.com/docs/ark/create-world-api (Create World) and .../seed-world-create-session-api (Create Session),
 * https://ark.volcengine.com/region:cn-beijing/docs/seed-world-web-sdk (client Web SDK, @volcengine/seed-world).
 *
 *   POST {base}/seed_world/worlds        {model, content:[{type:text,text}, {type:image_url, role:first_frame, image_url:{url}}],
 *                                         perspective: first_person | third_person}           -> {world_id}
 *   GET  {base}/seed_world/worlds/{id}   -> {status: queued | running | succeeded | failed, error:{code,message}}
 *   POST {base}/seed_world/sessions      {world_id, resolution:"720p", max_duration:60, watermark}
 *                                         -> {session_id, connection_config:{app_id,room_id,user_id},
 *                                             connection_token:{value, expires_at}}  (token: 15 minutes, one entry)
 *   GET  {base}/seed_world/sessions/{id} -> {status: pending | in_progress | processing | succeeded | failed,
 *                                             content:{video_url, session_info_url}}
 *
 * Auth: "Authorization: Bearer <Ark API key>". The model is invite-only (doubao-seed-world-1-0-preview-261215); a session
 * runs at most 60 s; preview limits are 3 world builds / min and 1 live session at a time. The live video, audio and inputs
 * go through the Web SDK (WebTransport, Chrome 97+), which the World screen hosts in a WebView: only the short-lived
 * session token ever reaches the WebView, the long-lived key stays in the encrypted store and in these REST calls.
 */
final class SeedWorldApi {
    static final String DEFAULT_BASE_URL = "https://ark.cn-beijing.volces.com/api/v3";
    static final String DEFAULT_MODEL = "doubao-seed-world-1-0-preview-261215";
    /** The Web SDK as an ES module from a public npm CDN; changeable in Settings > World. */
    static final String DEFAULT_SDK_URL = "https://esm.sh/@volcengine/seed-world";
    static final int MAX_DURATION_S = 60;
    static final int PROMPT_MAX_CHARS = 4000;

    private SeedWorldApi() {}

    static boolean validBaseUrl(String u) {
        if (u == null) return false;
        String s = u.trim();
        return s.matches("(?i)https://[a-z0-9.-]+(:\\d+)?(/[A-Za-z0-9._~%/-]*)?") && !s.contains(" ");
    }

    static String base(String u) {
        String s = u == null || u.trim().isEmpty() ? DEFAULT_BASE_URL : u.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static String worldsUrl(String base) { return base(base) + "/seed_world/worlds"; }

    static String worldUrl(String base, String worldId) { return worldsUrl(base) + "/" + pathPart(worldId); }

    static String sessionsUrl(String base) { return base(base) + "/seed_world/sessions"; }

    static String sessionUrl(String base, String sessionId) { return sessionsUrl(base) + "/" + pathPart(sessionId); }

    private static String pathPart(String id) {
        String s = id == null ? "" : id.trim();
        if (!s.matches("[A-Za-z0-9._-]{1,200}")) throw new IllegalArgumentException("Bad id from Seed-World");
        return s;
    }

    static String perspective(boolean firstPerson) { return firstPerson ? "first_person" : "third_person"; }

    /** Create World request body. imageUrl: an https link or a data: URL of the picked picture; null/empty for text only. */
    static String createWorldBody(String model, String prompt, String imageUrl, boolean firstPerson) {
        String p = prompt == null ? "" : prompt.trim();
        if (p.length() > PROMPT_MAX_CHARS) p = p.substring(0, PROMPT_MAX_CHARS);
        boolean img = imageUrl != null && !imageUrl.trim().isEmpty();
        if (p.isEmpty() && !img) throw new IllegalArgumentException("Describe the world or pick a picture first");
        StringBuilder sb = new StringBuilder("{\"model\":").append(quote(model == null || model.trim().isEmpty() ? DEFAULT_MODEL : model.trim()))
                .append(",\"content\":[");
        boolean first = true;
        if (!p.isEmpty()) {
            sb.append("{\"type\":\"text\",\"text\":").append(quote(p)).append('}');
            first = false;
        }
        if (img) {
            if (!first) sb.append(',');
            sb.append("{\"type\":\"image_url\",\"role\":\"first_frame\",\"image_url\":{\"url\":").append(quote(imageUrl.trim())).append("}}");
        }
        sb.append("],\"perspective\":").append(quote(perspective(firstPerson))).append('}');
        return sb.toString();
    }

    static String createSessionBody(String worldId, int maxDurationS, boolean watermark) {
        int d = Math.max(5, Math.min(MAX_DURATION_S, maxDurationS));
        return "{\"world_id\":" + quote(worldId) + ",\"resolution\":\"720p\",\"max_duration\":" + d + ",\"watermark\":" + watermark + "}";
    }

    /** World build states -> what the World screen says. */
    static String worldStatusWords(String status) {
        switch (status == null ? "" : status.toLowerCase(Locale.ROOT)) {
            case "queued": return "Queued at Seed-World\u2026";
            case "running": return "Seed-World is building the world\u2026";
            case "succeeded": return "World ready";
            case "failed": return "Seed-World couldn't build the world";
            default: return "Waiting for Seed-World\u2026";
        }
    }

    static boolean worldDone(String status) {
        String s = status == null ? "" : status.toLowerCase(Locale.ROOT);
        return s.equals("succeeded") || s.equals("failed");
    }

    static boolean sessionDone(String status) {
        String s = status == null ? "" : status.toLowerCase(Locale.ROOT);
        return s.equals("succeeded") || s.equals("failed");
    }

    /** The session token still lets us connect (10 s safety margin). expiresAt in Unix seconds. */
    static boolean tokenUsable(long expiresAt, long nowMs) {
        return expiresAt > 0 && nowMs / 1000L + 10 < expiresAt;
    }

    /** Polling: wait 20 s between world-status checks, stop after 90 checks or 30 minutes (as the docs advise). */
    static final int POLL_MS = 20_000, POLL_MAX = 90;
    static final long POLL_DEADLINE_MS = 30 * 60_000L;

    /** An HTTP error from Ark -> a short message with no key in it. */
    static String errorWords(int code, String body) {
        String b = body == null ? "" : body;
        String msg = "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(b);
        if (m.find()) msg = m.group(1);
        String head;
        switch (code) {
            case 401: head = "Seed-World refused the API key (401)"; break;
            case 403: head = "This Ark account doesn't have Seed-World access yet (403). It's invite-only: ask your Volcano Engine account manager"; break;
            case 404: head = "Seed-World wasn't found at that base URL or model id (404)"; break;
            case 429: head = "Seed-World is busy or the preview limit was reached (429). Preview allows 3 world builds a minute and 1 live session"; break;
            default: head = "Seed-World answered HTTP " + code;
        }
        return redact(msg.isEmpty() ? head : head + ": " + WorldScene.Ui0.clip(msg, 200));
    }

    /** Removes anything that looks like a key or bearer token from text bound for logs or the screen. */
    static String redact(String s) {
        if (s == null) return "";
        return s.replaceAll("\\b[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}:[A-Za-z0-9]{8,}", "***")   // 4.4.29: fal keys
                .replaceAll("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{8,}", "$1***")
                .replaceAll("(?i)(api[_-]?key[\"'=:\\s]+)[A-Za-z0-9._~+/=-]{8,}", "$1***")
                .replaceAll("\\b[A-Za-z0-9]{8}-[A-Za-z0-9]{4}-[A-Za-z0-9]{4}-[A-Za-z0-9]{4}-[A-Za-z0-9]{12}\\b", "***");
    }

    /** JSON string literal. */
    static String quote(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"').toString();
    }
}
