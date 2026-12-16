package com.snjackson.callvars;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 4.4.9 "learn its upgrades": what he knows about himself, built at run time so it never goes stale.
 *
 *  - His version (versionName / versionCode from the installed package).
 *  - What he can do: generated from the tools actually registered this turn (Tools.schema(), which includes every
 *    feature's tools), grouped by subject, plus the live state of the things that need setup (GitHub token, email,
 *    email auto-reply, AI keys, offline model) and the approval switches.
 *  - What's new: assets/whats_new.json, one entry per version. Missing or broken file: no "what's new", nothing crashes.
 */
final class SelfKnowledge {
    private SelfKnowledge() { }

    static final String PREF_LAST_SEEN = "self_last_seen_version";

    // ---------- Version ----------

    static String versionName(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    static long versionCode(Context c) {
        try {
            android.content.pm.PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return android.os.Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
        } catch (Exception e) { return 0; }
    }

    // ---------- What's new (assets/whats_new.json) ----------

    private static volatile JSONObject changelog;

    /** {"versions":[{"version":"4.4.9","date":"...","changes":["..."]}, ...]} newest first; empty when missing. */
    static synchronized JSONObject changelog(Context c) {
        if (changelog != null) return changelog;
        JSONObject out = new JSONObject();
        try (InputStream in = c.getAssets().open("whats_new.json")) {
            byte[] buf = new byte[64 * 1024];
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            out = new JSONObject(b.toString("UTF-8"));
            if (out.optJSONArray("versions") == null) out = new JSONObject();
        } catch (Exception e) {
            MicDoctor.log("whats_new.json missing or unreadable; no changelog this time");
        }
        changelog = out;
        return out;
    }

    /** The changes listed for one version (empty when it isn't in the changelog). */
    static List<String> changesFor(Context c, String version) {
        List<String> out = new ArrayList<>();
        JSONArray v = changelog(c).optJSONArray("versions");
        for (int i = 0; v != null && i < v.length(); i++) {
            JSONObject o = v.optJSONObject(i);
            if (o == null || !version.equals(o.optString("version"))) continue;
            JSONArray ch = o.optJSONArray("changes");
            for (int j = 0; ch != null && j < ch.length(); j++) if (!ch.optString(j).isEmpty()) out.add(ch.optString(j));
        }
        return out;
    }

    /** Readable changelog for the whats_new tool: one version, or the newest few. */
    static String whatsNewText(Context c, String version, int max) {
        JSONArray v = changelog(c).optJSONArray("versions");
        if (v == null || v.length() == 0)
            return "No changelog is bundled in this build. Current version: " + versionName(c) + ". Use the capability list instead.";
        StringBuilder sb = new StringBuilder("Current version: " + versionName(c) + "\n");
        int shown = 0;
        for (int i = 0; i < v.length() && shown < Math.max(1, max); i++) {
            JSONObject o = v.optJSONObject(i);
            if (o == null) continue;
            String ver = o.optString("version");
            if (version != null && !version.trim().isEmpty() && !version.trim().equals(ver)) continue;
            sb.append("\n").append(ver).append(o.optString("date").isEmpty() ? "" : " (" + o.optString("date") + ")").append(":\n");
            JSONArray ch = o.optJSONArray("changes");
            for (int j = 0; ch != null && j < ch.length(); j++) sb.append("- ").append(ch.optString(j)).append('\n');
            shown++;
        }
        if (shown == 0) sb.append("\nThat version isn't in the bundled changelog.");
        return sb.toString();
    }

    /**
     * Once per update: the line he posts in chat on first open after an upgrade ("I just got upgraded to 4.4.9: ...").
     * Null on a fresh install (it just records the version) or when nothing changed.
     */
    static String upgradeNoticeOnce(Context c, SharedPreferences prefs) {
        String now = versionName(c);
        String last = prefs.getString(PREF_LAST_SEEN, "");
        if (now.equals(last)) return null;
        prefs.edit().putString(PREF_LAST_SEEN, now).apply();
        // A fresh install has no history yet; an update from before 4.4.9 has (brain.json from any earlier version).
        boolean upgraded = !last.isEmpty() || new java.io.File(c.getFilesDir(), "brain.json").exists();
        if (!upgraded) return null;
        List<String> ch = changesFor(c, now);
        StringBuilder sb = new StringBuilder("I just got upgraded to " + now
                + (last.isEmpty() ? "" : " (from " + last + ")") + ".");
        if (ch.isEmpty()) sb.append(" Ask me \"what's new?\" or \"what can you do?\" any time.");
        else {
            sb.append(" What's new:");
            for (int i = 0; i < Math.min(5, ch.size()); i++) sb.append("\n- ").append(ch.get(i));
            sb.append("\nAsk me \"what can you do?\" for everything.");
        }
        return sb.toString();
    }

    // ---------- What I can do (from the registered tools) ----------

    /** Subject groups, matched in order against a tool's name and description; first match wins. */
    private static final String[][] GROUPS = {
            {"GitHub (see and work on the user's repos)", "github"},
            {"Email", "email|e-mail|inbox|auto.?repl"},
            {"Calendar", "calendar"},
            {"Livestreaming and video studio", "live_studio|livestream|stream|studio|rtmp"},
            {"Social videos and media generation", "song|video|music|replicate|post_video|social"},
            {"Web, browser and research", "web_search|read_page|browser|open_page|investigate|share_link|link"},
            {"Store / shop agent", "store|shop|product|order|listing"},
            {"Cameras, glasses and the world around the user", "camera|wyze|ring|glasses|look_around|where_am_i|hazard|surround"},
            {"Code and files on the phone", "code|file|javascript|html|workspace"},
            {"Pictures", "image|picture|draw"},
            {"Phone, apps and devices", "app|bluetooth|screen|remote|ssh|machine|obd|modbus|vr|tv"},
            {"Memory and history", "remember|forget|history|brain"},
            {"Conversation tracker and listening", "tracker|listen|conversation"},
            {"Help and diagnostics", "help|diagnos"},
    };

    private static volatile String cachedCaps = "";
    private static volatile long cachedAt;
    private static volatile int cachedState;

    /** Group label -> tool names, from the tools actually registered. */
    static Map<String, List<String>> groupedTools(Tools tools) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        JSONArray schema;
        try { schema = tools.schema(); } catch (Exception e) { return out; }
        for (int i = 0; i < schema.length(); i++) {
            JSONObject f = schema.optJSONObject(i) == null ? null : schema.optJSONObject(i).optJSONObject("function");
            if (f == null) continue;
            String name = f.optString("name");
            String hay = (name + " " + f.optString("description")).toLowerCase(Locale.ROOT);
            String label = "Other";
            for (String[] g : GROUPS) {
                if (java.util.regex.Pattern.compile("(" + g[1] + ")").matcher(name.toLowerCase(Locale.ROOT)).find()) { label = g[0]; break; }
            }
            if ("Other".equals(label))
                for (String[] g : GROUPS) if (java.util.regex.Pattern.compile("(" + g[1] + ")").matcher(hay).find()) { label = g[0]; break; }
            String entry = name;
            JSONObject params = f.optJSONObject("parameters");
            JSONObject props = params == null ? null : params.optJSONObject("properties");
            JSONObject action = props == null ? null : props.optJSONObject("action");
            if (action != null && !action.optString("description").isEmpty()) entry += " (" + action.optString("description") + ")";
            out.computeIfAbsent(label, k -> new ArrayList<>()).add(entry);
        }
        return out;
    }

    /** What needs setup, and whether it's set up right now (no secrets, only yes/no). */
    static List<String> setupState(Context c, SharedPreferences prefs) {
        List<String> s = new ArrayList<>();
        boolean gh = !Secrets.get(c, Secrets.GITHUB_TOKEN).trim().isEmpty();
        s.add("GitHub: " + (gh ? "token saved, so you can list repos, read files, see commits and the file tree, file issues, and "
                + "commit or push files (yes first)"
                : "no token yet; you still have the github tool. Tell the user to add one in Settings > GitHub token and you can "
                + "work on their repos right away"));
        // 4.4.23: from the accounts list (Gmail with Google sign-in counts; no password needed), never the old single fields alone.
        String mailSummary;
        boolean mail = false;
        try {
            java.util.List<EmailSetup.Entry> es = EmailAccounts.entries(c, EmailAccounts.forChat(c));
            mail = EmailSetup.anyConnected(es, EmailOAuth.outlookReady());
            mailSummary = EmailSetup.summary(es, EmailOAuth.outlookReady());
        } catch (Exception e) { mailSummary = "couldn't read the accounts list"; }
        s.add("Email: " + (mail ? "set up: read, check and search the inbox (list_emails) and send or reply (send_email, with a yes), "
                + "from any connected account (account parameter, default the first that works)"
                : "not set up yet. Tell him: " + EmailSetup.NOT_SET_UP.substring("Email isn't set up. ".length()))
                + ". Accounts: " + mailSummary);
        s.add(OwnerAccount.promptLine());   // 4.4.27
        // 4.4.22: every inbox he added (Settings > Email); details with the email_inboxes tool.
        int inboxes = 0, watched = 0, auto = 0;
        try {
            for (EmailAccounts.Acct x : EmailAccounts.all(c)) { inboxes++; if (x.enabled) watched++; if (x.enabled && x.autoReply) auto++; }
        } catch (Exception ignored) { }
        s.add("Email inboxes (4.4.22): " + inboxes + " added, " + watched + " watched, " + auto + " on Auto-reply (the rest Just tell me). "
                + "You watch Gmail, Yahoo, AOL, iCloud, Zoho and any IMAP inbox (Hotmail/Outlook.com isn't supported yet), tell him about new email from real people and, with "
                + "Auto-reply on, answer in the thread. Use the email_inboxes tool for status, or action open to add or change one");
        s.add("Answer my chats (4.4.14): " + (ChatReply.disclosed(c) && ChatReply.accessGranted(c) && ChatReply.masterOn(c)
                ? (ChatReply.paused(c) ? "paused" : "on") : "off") + " (you answer his WhatsApp, Telegram, Slack, TextNow, MeetMe and "
                + "Zoom chats through their notifications; he sets it up in Settings > Answer my chats and pauses it in History)");
        // 4.4.24: which search engines the saved keys give (never the keys themselves).
        WebTools wt = new WebTools(prefs);
        s.add("Web search: " + wt.configured() + (wt.braveSet() && wt.googleSet()
                ? ": every web_search asks Brave and Google at once and combines the results (one fails, the other is used; both fail, DuckDuckGo)"
                : wt.braveSet() || wt.googleSet() ? " (add the other key in Settings > Web to combine Brave and Google)"
                : " (no key needed; a Brave and/or Google search key in Settings > Web makes it steadier, both combine them)")
                + ". web_search options: freshness day/week/month/year, site, type images, sort date, country, language");
        // 4.4.25: the face mode and hologram (never the key itself).
        boolean simliKey = FaceMode.keySet(prefs.getString("simli_key", ""));
        int fm = FaceMode.clampMode(prefs.getInt("face_mode", FaceMode.LAYERED));
        s.add("Face (4.4.25): mode " + FaceMode.NAMES[fm] + (fm == FaceMode.SIMLI ? (simliKey ? ", Simli key set, face "
                + FaceMode.presetName(prefs.getString("simli_face_id", "")) : ", no Simli key yet so the layered face shows") : "")
                + "; hologram mode " + (prefs.getBoolean("face_holo", false) ? "on" : "off")
                + (prefs.getBoolean("face_holo_mirror", false) ? " (mirrored)" : "")
                + ". Realistic (Simli) turns your own voice into a lip-synced video face (Settings > Face: Simli API key, Face ID, default "
                + "preset Fred; free tier 50 min/month; connects only during a conversation, on the Face screen or in hologram, and falls "
                + "back to the layered face on no key, error or timeout). Hologram mode: pure black screen, no buttons, face centred at full "
                + "brightness, screen kept on, optional mirror; Holo button on the Face screen; long-press or Back leaves it");
        // 4.4.26: the Agent Browser (never a login's password or username in full).
        int logins = LoginVault.all(c).size();
        s.add("Agent Browser (4.4.26): you can operate websites yourself, like a computer-use agent, with the user's approval. Start a "
                + "website task with browser_task (specialist browser, or coder for GitHub edits / commits / pull requests in the browser); "
                + "the Browser operator / Coder works in the background in the Agent Browser (observe -> decide -> act, about 40 steps, "
                + "stops and asks if it loops twice) while you keep talking; the user can watch, Pause, Take over, Stop or tap the page. "
                + "You MUST get the user's approval before any sign-in submit, form/application submit, payment/checkout, sending a "
                + "message/email/post, GitHub commit/push/merge/pull request, account deletion or settings change: the app shows an "
                + "approval card (what, where, exact values, secrets hidden) and waits; you relay it and pass only the user's own yes "
                + "(browser_task_reply). Saved logins: " + logins + " saved (" + (logins == 0 ? "the user adds them with the Logins button or "
                + "Settings > Web" : "ids via saved_logins") + "); they're encrypted on the phone, filled by id on their own site only, and "
                + "you never see or say passwords. 2FA codes: it asks the user (they say or type it). Cookies persist (per-site clear). "
                + "It only operates websites inside CallVars, never other apps (no accessibility control)");
        s.add("Calendar: reads and adds events on the phone's calendars (needs the calendar permission)");
        boolean openai = !prefs.getString("provider", "").equals(Provider.GEMINI) || !Secrets.get(c, Secrets.OPENAI_KEY).trim().isEmpty();
        s.add("AI service: " + (prefs.getString("provider", Provider.OPENAI).equals(Provider.GEMINI) ? "Gemini" : "OpenAI-compatible")
                + (openai ? "" : " (drawing pictures needs an OpenAI key)"));
        for (String k : new String[]{"calendar", "email", "github"})
            if (prefs.getBoolean("auto_" + k, false)) s.add("The user lets you do " + k + " actions without asking first");
        return s;
    }

    private static int stateHash(Context c, SharedPreferences prefs) {
        return (Secrets.get(c, Secrets.GITHUB_TOKEN).trim().isEmpty() ? 1 : 0)
                + (prefs.getString("mail_user", "").isEmpty() ? 2 : 0)
                + prefs.getString(EmailAccounts.PREF_LIST, "").hashCode() * 31
                + (EmailAutoReply.on(c) ? 4 : 0)
                + (prefs.getBoolean("auto_github", false) ? 8 : 0)
                + (prefs.getBoolean("auto_email", false) ? 16 : 0)
                + (prefs.getBoolean("auto_calendar", false) ? 32 : 0)
                + prefs.getString("provider", "").hashCode() * 64
                + (prefs.getString("brave_key", "").trim().isEmpty() ? 0 : 128)
                + (prefs.getString("google_cse_key", "").trim().isEmpty() || prefs.getString("google_cse_cx", "").trim().isEmpty() ? 0 : 256);
    }

    /** The capability list, generated from the registered tools and live setup state (cached for a minute or until it changes). */
    static String capabilities(Tools tools) {
        Context c = tools.context();
        SharedPreferences prefs = tools.prefs();
        int st = stateHash(c, prefs);
        if (!cachedCaps.isEmpty() && st == cachedState && System.currentTimeMillis() - cachedAt < 60_000) return cachedCaps;
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<String>> e : groupedTools(tools).entrySet())
            sb.append("- ").append(e.getKey()).append(": ").append(String.join(", ", e.getValue())).append('\n');
        sb.append("Setup right now:\n");
        for (String s : setupState(c, prefs)) sb.append("- ").append(s).append('\n');
        cachedCaps = sb.toString();
        cachedState = st;
        cachedAt = System.currentTimeMillis();
        return cachedCaps;
    }

    /** Added to every chat and voice turn's instructions. */
    static String promptSection(Tools tools) {
        try {
            Context c = tools.context();
            String ver = versionName(c);
            StringBuilder sb = new StringBuilder("\n\nAbout yourself: you are CallVars version ").append(ver)
                    .append(" (build ").append(versionCode(c)).append("). ");
            List<String> ch = changesFor(c, ver);
            if (!ch.isEmpty()) {
                sb.append("New in ").append(ver).append(": ");
                for (int i = 0; i < Math.min(6, ch.size()); i++) sb.append(i == 0 ? "" : "; ").append(ch.get(i));
                sb.append(". ");
            }
            sb.append("For older versions' changes use the whats_new tool. When asked \"what's new\" or \"what can you do\", answer from "
                    + "this and the list below, briefly and concretely.\n"
                    + "What you can do (generated from the tools you have this turn; all of these are real and available, so never "
                    + "say you can't do or can't access any of them; if one needs setup, say exactly what to set up instead):\n")
                    .append(capabilities(tools));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** For tests and the diagnostics report: just the tool group names. */
    static String summaryLine(Tools tools) {
        StringBuilder sb = new StringBuilder();
        Iterator<String> it = groupedTools(tools).keySet().iterator();
        while (it.hasNext()) sb.append(it.next()).append(it.hasNext() ? "; " : "");
        return sb.toString();
    }
}
