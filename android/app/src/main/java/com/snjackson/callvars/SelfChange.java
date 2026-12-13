package com.snjackson.callvars;

import android.app.Activity;
import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * He can propose a change to his own source code: a new branch on the repo the user configured in Settings (their own
 * fork; 4.4.3: there is no default repo, so it's off until they set one) and a DRAFT pull request, through the user's
 * GitHub token, only after the user approves the exact change on screen.
 * Nothing is merged, released or installed: a person reviews and merges it, and Play delivers the build.
 */
final class SelfChange {
    static final String PREF_REPO = "self_change_repo";

    /** The repo the user chose ("owner/name"), or "" when self-change is off. */
    static String repo(Context c) {
        return clean(c.getSharedPreferences("callvars", Context.MODE_PRIVATE).getString(PREF_REPO, ""));
    }

    static boolean configured(Context c) { return !repo(c).isEmpty(); }

    /** "owner/name" from what was typed (a github.com URL works too); "" when it isn't one. */
    static String clean(String typed) {
        String t = typed == null ? "" : typed.trim();
        t = t.replaceFirst("(?i)^https?://(www\\.)?github\\.com/", "").replaceFirst("(?i)\\.git$", "").replaceAll("/+$", "");
        return t.matches("[A-Za-z0-9-]+/[A-Za-z0-9._-]+") ? t : "";
    }
    private final Activity a;
    private final Tools tools;

    SelfChange(Activity a, Tools tools) {
        this.a = a;
        this.tools = tools;
    }

    String propose(JSONObject args) throws Exception {
        final String REPO = repo(a);
        if (REPO.isEmpty())
            return "Self-change isn't set up. The user can enter their own fork (owner/name) in Settings > Accounts > Repo for his "
                    + "proposed code changes, plus a GitHub token. Nothing was sent.";
        String title = args.optString("title", "").trim();
        String summary = args.optString("summary", "").trim();
        JSONArray files = args.optJSONArray("files");
        if (title.isEmpty() || files == null || files.length() == 0)
            return "Give a title and at least one file (path and full new content).";
        if (files.length() > 10) return "Keep a proposal to 10 files or fewer.";
        if (!args.optBoolean("confirmed", false))
            return "Not proposed. Tell the user the title and which files you'd change, get a yes, then call again with confirmed=true.";
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.getJSONObject(i);
            String path = f.optString("path", "").replaceFirst("^/+", "");
            if (path.isEmpty() || path.contains("..")) return "Bad file path: " + path;
            if (path.startsWith(".github/") || path.endsWith(".keystore") || path.endsWith(".jks"))
                return "I can't change workflows or keystores; leave " + path + " out.";
            list.append("• ").append(path).append(" (").append(f.optString("content", "").length()).append(" chars)\n");
        }
        String branch = "ai-proposal-" + System.currentTimeMillis() / 1000;
        boolean ok = Approvals.ask(a, "Propose a change to his own code?",
                "Repo: " + REPO + "\nNew branch: " + branch + "\nDraft pull request: " + title + "\n\nFiles:\n" + list
                        + "\n" + (summary.isEmpty() ? "" : summary + "\n\n")
                        + "Nothing is merged or installed. You review the draft pull request on GitHub.",
                "Open draft PR");
        if (!ok) return "The user didn't approve it, so nothing was sent to GitHub.";

        JSONObject repo = new JSONObject(tools.gh("GET", "/repos/" + REPO, null));
        String base = repo.optString("default_branch", "master");
        String sha = new JSONObject(tools.gh("GET", "/repos/" + REPO + "/git/ref/heads/" + base, null))
                .getJSONObject("object").getString("sha");
        tools.gh("POST", "/repos/" + REPO + "/git/refs", new JSONObject().put("ref", "refs/heads/" + branch).put("sha", sha));
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.getJSONObject(i);
            String path = f.getString("path").replaceFirst("^/+", "");
            String existing = null;
            try {
                existing = new JSONObject(tools.gh("GET", "/repos/" + REPO + "/contents/" + path + "?ref="
                        + URLEncoder.encode(branch, "UTF-8"), null)).optString("sha", null);
            } catch (Exception ignored) {
            }
            JSONObject body = new JSONObject()
                    .put("message", f.optString("message", title))
                    .put("branch", branch)
                    .put("content", Base64.encodeToString(f.optString("content", "").getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
            if (existing != null) body.put("sha", existing);
            tools.gh("PUT", "/repos/" + REPO + "/contents/" + path, body);
        }
        JSONObject pr = new JSONObject(tools.gh("POST", "/repos/" + REPO + "/pulls", new JSONObject()
                .put("title", title).put("head", branch).put("base", base).put("draft", true)
                .put("body", (summary.isEmpty() ? "" : summary + "\n\n") + "Proposed by the in-app assistant after the user approved it on screen. Review before merging.")));
        return "Opened draft pull request #" + pr.optInt("number") + " on branch " + branch + ": " + pr.optString("html_url")
                + ". Tell the user it's a draft for them to review; nothing changes in the app until it's merged and a new build ships.";
    }
}
