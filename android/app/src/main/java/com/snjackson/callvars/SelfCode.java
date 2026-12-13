package com.snjackson.callvars;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * 4.4.9 "teach him his code": the code map generated at build time (assets/code_map.json, by the genSelfAssets Gradle task:
 * every Java class with its purpose, key methods, the settings it reads and its path in the repo) and read-only access to
 * the real source on GitHub. Writes never happen here: a patch goes through the github tool (write_file / commit_files)
 * or propose_self_change, after the user's yes.
 */
final class SelfCode {
    private SelfCode() { }

    static final String REPO = "Snjackson025/Call_VarsAI14";
    static final String SRC_DIR = "android/app/src/main/java/com/snjackson/callvars/";

    private static volatile JSONObject map;

    /** {"generated":..., "version":..., "classes":[{"name","path","purpose","methods":[...],"settings":[...],"lines"}]}; empty if missing. */
    static synchronized JSONObject map(Context c) {
        if (map != null) return map;
        JSONObject out = new JSONObject();
        try (InputStream in = c.getAssets().open("code_map.json")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            out = new JSONObject(b.toString("UTF-8"));
        } catch (Exception e) {
            MicDoctor.log("code_map.json missing or unreadable");
        }
        map = out;
        return out;
    }

    static JSONArray classes(Context c) {
        JSONArray a = map(c).optJSONArray("classes");
        return a == null ? new JSONArray() : a;
    }

    /** One short line for every turn's instructions; details come from the tool. */
    static String promptSummary(Context c) {
        int n = classes(c).length();
        if (n == 0) return "";
        return " You know your own code: " + n + " Java classes in repo " + REPO + " under " + SRC_DIR
                + "; use self_code (map / find / read) to look up how any feature works before explaining, debugging or patching yourself.";
    }

    static String run(Context ctx, Tools tools, JSONObject a) throws Exception {
        String action = a.optString("action", "map").toLowerCase(Locale.ROOT);
        String q = a.optString("query", "").trim();
        JSONArray cls = classes(ctx);
        if (cls.length() == 0 && !"read".equals(action))
            return "The code map isn't bundled in this build. With a GitHub token you can still use github read_repo_tree and "
                    + "read_file on " + REPO + " (folder " + SRC_DIR + ").";
        switch (action) {
            case "map": {
                StringBuilder sb = new StringBuilder("Code map (" + cls.length() + " classes, repo " + REPO + ", built for version "
                        + map(ctx).optString("version", "?") + "):\n");
                for (int i = 0; i < cls.length(); i++) {
                    JSONObject o = cls.getJSONObject(i);
                    if (!q.isEmpty() && !matches(o, q)) continue;
                    sb.append("- ").append(o.optString("name")).append(": ").append(o.optString("purpose")).append('\n');
                }
                return clip(sb.toString(), 12000);
            }
            case "find": {
                if (q.isEmpty()) return "Give a query (class, feature, method or setting).";
                StringBuilder sb = new StringBuilder();
                int hits = 0;
                for (int i = 0; i < cls.length() && hits < 8; i++) {
                    JSONObject o = cls.getJSONObject(i);
                    if (!matches(o, q)) continue;
                    hits++;
                    sb.append(detail(o)).append('\n');
                }
                return hits == 0 ? "Nothing in the code map matches \"" + q + "\"." : clip(sb.toString(), 12000);
            }
            case "read": {
                if (q.isEmpty()) return "Which class or file? (query = class name like Tools, or a repo path)";
                String path = q.contains("/") ? q.replaceFirst("^/+", "") : null;
                if (path == null) {
                    for (int i = 0; i < cls.length(); i++) {
                        JSONObject o = cls.getJSONObject(i);
                        if (o.optString("name").equalsIgnoreCase(q.replaceFirst("(?i)\\.java$", ""))) { path = o.optString("path"); break; }
                    }
                }
                if (path == null) path = SRC_DIR + q.replaceFirst("(?i)\\.java$", "") + ".java";
                String src = fetch(tools, path);
                if (src == null)
                    return "Couldn't read " + path + " from " + REPO + " (not found, or the repo is private and no GitHub token is saved: "
                            + "Settings → GitHub token).";
                String[] lines = src.split("\n", -1);
                int from = Math.max(1, a.optInt("from_line", 1));
                int count = Math.max(20, Math.min(600, a.optInt("lines", 250)));
                StringBuilder sb = new StringBuilder(path + " (lines " + from + "-" + Math.min(lines.length, from + count - 1)
                        + " of " + lines.length + "; the repo's default branch, which may be newer than this installed build "
                        + SelfKnowledge.versionName(ctx) + "):\n");
                for (int i = from - 1; i < lines.length && i < from - 1 + count; i++) sb.append(i + 1).append(": ").append(lines[i]).append('\n');
                return clip(sb.toString(), 30000);
            }
            default:
                return "Unknown self_code action " + action + " (map, find or read).";
        }
    }

    private static boolean matches(JSONObject o, String q) {
        String hay = o.toString().toLowerCase(Locale.ROOT);
        for (String w : q.toLowerCase(Locale.ROOT).split("\\s+")) if (!w.isEmpty() && !hay.contains(w)) return false;
        return true;
    }

    private static String detail(JSONObject o) {
        StringBuilder sb = new StringBuilder(o.optString("name")).append(" (").append(o.optString("path")).append(", ")
                .append(o.optInt("lines")).append(" lines): ").append(o.optString("purpose")).append('\n');
        JSONArray m = o.optJSONArray("methods");
        if (m != null && m.length() > 0) {
            sb.append("  methods: ");
            for (int i = 0; i < m.length(); i++) sb.append(i == 0 ? "" : "; ").append(m.optString(i));
            sb.append('\n');
        }
        JSONArray s = o.optJSONArray("settings");
        if (s != null && s.length() > 0) sb.append("  settings it reads/writes: ").append(s.toString().replaceAll("[\\[\\]\"]", "").replace(",", ", ")).append('\n');
        return sb.toString();
    }

    /** The file from GitHub: through the token when one is saved, else the public raw URL. Null when unreachable. */
    private static String fetch(Tools tools, String path) {
        try { return tools.githubRaw("/repos/" + REPO + "/contents/" + path); } catch (Exception ignored) { }
        try {
            HttpURLConnection c = (HttpURLConnection) new URL("https://raw.githubusercontent.com/" + REPO + "/HEAD/" + path).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                return b.toString("UTF-8");
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static String clip(String s, int max) { return s.length() <= max ? s : s.substring(0, max) + "\n[truncated]"; }
}
