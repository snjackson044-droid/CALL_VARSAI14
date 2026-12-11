package com.snjackson.callvars;

import android.app.Activity;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4.4 "open links he puts in chat": when a typed message has links, she reads them before answering.
 *  - Web pages: the page text (same reader as read_page).
 *  - YouTube: title and channel (oEmbed), description, and the transcript when YouTube offers public captions; otherwise
 *    she says she can only see the title and description.
 *  - TikTok / Vimeo / other video pages: oEmbed title/caption + page description (no transcript).
 *  - Pictures: downloaded and given to the AI as an image, so she can actually look at it.
 * He can then say "open that link" to see it in the in-app browser.
 */
final class LinkReader {
    private static final Pattern YT = Pattern.compile("(?i)(?:youtube\\.com/(?:watch\\?(?:.*&)?v=|shorts/|embed/|live/)|youtu\\.be/)([A-Za-z0-9_-]{11})");
    private static final Pattern IMG = Pattern.compile("(?i)\\.(jpe?g|png|gif|webp|bmp|heic)(\\?.*)?$");
    private static final Pattern TIKTOK = Pattern.compile("(?i)://(www\\.|m\\.|vm\\.|vt\\.)?tiktok\\.com/");
    private static final Pattern VIMEO = Pattern.compile("(?i)://(www\\.|player\\.)?vimeo\\.com/");

    private final Activity a;
    private final Features.Host host;
    private final WebTools web;
    /** The links from his latest typed message, newest first, for "open that link". */
    volatile List<String> lastLinks = new ArrayList<>();

    LinkReader(Activity a, Features.Host host, WebTools web) { this.a = a; this.host = host; this.web = web; }

    static List<String> urls(String text) {
        List<String> out = new ArrayList<>();
        for (String[] l : ChatLinks.links(text)) {
            String u = l.length > 1 ? l[1] : l[0];
            if (u != null && u.startsWith("http") && !out.contains(u)) out.add(u);
        }
        if (out.isEmpty()) {
            Matcher m = ChatLinks.URL.matcher(text == null ? "" : text);
            while (m.find()) if (!out.contains(m.group(1))) out.add(m.group(1));
        }
        return out;
    }

    /** Reads the links in a typed message (background), attaches what it found to her next turn, then runs then on the UI thread. */
    void readThen(String message, Runnable then) {
        List<String> links = urls(message);
        if (links.isEmpty()) { then.run(); return; }
        lastLinks = links;
        host.status(links.size() == 1 ? "Reading link\u2026" : "Reading " + links.size() + " links\u2026");
        new Thread(() -> {
            StringBuilder notes = new StringBuilder("[The user's message has link(s). The app opened and read them just now, before you "
                    + "answer. Use this to answer; mention which link you're talking about; if something couldn't be read, say so plainly "
                    + "and offer to open it in the browser (open_page). Never invent what a link says.]\n");
            int n = 0;
            for (String u : links) {
                if (n++ >= 3) { notes.append("\n(More links not read: only the first 3.)"); break; }
                try { notes.append("\n").append(read(u)); }
                catch (Exception e) { notes.append("\nLINK: ").append(u).append("\nCouldn't read it: ").append(e.getMessage()).append("\n"); }
            }
            host.ai().attachText(Ui.clip(notes.toString(), 24000));
            a.runOnUiThread(() -> { host.status(""); then.run(); });
        }, "link-reader").start();
    }

    private String read(String url) throws Exception {
        String u = WebTools.normalize(url);
        Matcher y = YT.matcher(u);
        if (y.find()) return youtube(u, y.group(1));
        if (IMG.matcher(u).find()) return image(u, null);
        if (TIKTOK.matcher(u).find()) return oembedVideo(u, "https://www.tiktok.com/oembed?url=" + WebTools.enc(u), "TikTok");
        if (VIMEO.matcher(u).find()) return oembedVideo(u, "https://vimeo.com/api/oembed.json?url=" + WebTools.enc(u), "Vimeo");
        WebTools.Page p = web.read(u, 7000);
        String t = p.type == null ? "" : p.type.toLowerCase(Locale.ROOT);
        if (t.startsWith("image/")) return image(u, t);
        if (t.startsWith("video/") || t.startsWith("audio/"))
            return "LINK: " + u + "\nIt's a " + t + " file. You can't watch or hear it from a link; say what it is and offer to open it.\n";
        return "LINK: " + p.url + "\nTitle: " + (p.title.isEmpty() ? "(none)" : p.title)
                + (p.description.isEmpty() ? "" : "\nDescription: " + p.description) + "\nPage text:\n"
                + (p.text.isEmpty() ? "(no readable text; the page may need JavaScript or a sign-in)" : p.text) + "\n";
    }

    // ---------- YouTube ----------

    private String youtube(String url, String id) {
        StringBuilder sb = new StringBuilder("LINK: " + url + " (YouTube video " + id + ")\n");
        try {
            JSONObject o = new JSONObject(WebTools.get("https://www.youtube.com/oembed?format=json&url="
                    + WebTools.enc("https://www.youtube.com/watch?v=" + id), null, 100_000).text);
            sb.append("Title: ").append(o.optString("title")).append("\nChannel: ").append(o.optString("author_name")).append("\n");
        } catch (Exception e) {
            sb.append("Title: (YouTube didn't say: ").append(e.getMessage()).append(")\n");
        }
        String transcript = "";
        try {
            String html = WebTools.get("https://www.youtube.com/watch?v=" + id + "&hl=en", new String[]{"Cookie", "CONSENT=YES+1"}, 3_000_000).text;
            String desc = jsonString(html, "\"shortDescription\":\"");
            if (desc.isEmpty()) desc = WebTools.meta(html, "og:description");
            if (!desc.isEmpty()) sb.append("Description: ").append(Ui.clip(desc, 2500)).append("\n");
            String len = WebTools.first(html, "\"lengthSeconds\":\"(\\d+)\"");
            if (!len.isEmpty()) { int s = Integer.parseInt(len); sb.append("Length: ").append(s / 60).append(" min ").append(s % 60).append(" s\n"); }
            transcript = captions(html);
        } catch (Exception ignored) { }
        if (transcript.isEmpty())
            sb.append("Transcript: not available (YouTube didn't offer public captions to the app). Tell the user you can see the "
                    + "title and description only, not the video itself.\n");
        else sb.append("Transcript (from YouTube's captions, may be auto-generated):\n").append(Ui.clip(transcript, 9000)).append("\n");
        return sb.toString();
    }

    /** The caption track list in the watch page's player data; English (or the first) track, as plain text. */
    private static String captions(String html) {
        int i = html.indexOf("\"captionTracks\":");
        if (i < 0) return "";
        int start = html.indexOf('[', i);
        if (start < 0) return "";
        int depth = 0, end = -1;
        boolean inStr = false;
        for (int k = start; k < html.length() && k < start + 60000; k++) {
            char ch = html.charAt(k);
            if (inStr) { if (ch == '\\') k++; else if (ch == '"') inStr = false; continue; }
            if (ch == '"') inStr = true;
            else if (ch == '[') depth++;
            else if (ch == ']') { depth--; if (depth == 0) { end = k; break; } }
        }
        if (end < 0) return "";
        try {
            JSONArray tracks = new JSONArray(html.substring(start, end + 1));
            // 4.4.4: the phone's language first, then English, then the first track (was English or the first).
            String base = "", mine = java.util.Locale.getDefault().getLanguage();
            int rank = 9;
            for (int t = 0; t < tracks.length(); t++) {
                JSONObject tr = tracks.getJSONObject(t);
                String lang = tr.optString("languageCode", "");
                int r = !mine.isEmpty() && lang.startsWith(mine) ? 0 : lang.startsWith("en") ? 1 : 2;
                if (base.isEmpty() || r < rank) { base = tr.optString("baseUrl", ""); rank = r; if (r == 0) break; }
            }
            if (base.isEmpty()) return "";
            String xml = WebTools.get(base, null, 2_000_000).text;
            StringBuilder out = new StringBuilder();
            Matcher m = Pattern.compile("(?s)<(?:text|p)\\b[^>]*>(.*?)</(?:text|p)>").matcher(xml);
            while (m.find()) {
                String line = WebTools.decodeEntities(WebTools.decodeEntities(m.group(1).replaceAll("<[^>]+>", ""))).replace('\n', ' ').trim();
                if (!line.isEmpty()) out.append(line).append(' ');
            }
            return out.toString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    /** A JSON string value from inline page data, unescaped. */
    private static String jsonString(String html, String key) {
        int i = html.indexOf(key);
        if (i < 0) return "";
        int s = i + key.length();
        StringBuilder sb = new StringBuilder();
        for (int k = s; k < html.length() && k < s + 8000; k++) {
            char ch = html.charAt(k);
            if (ch == '\\' && k + 1 < html.length()) {
                char nx = html.charAt(++k);
                if (nx == 'n') sb.append('\n');
                else if (nx == 'u' && k + 4 < html.length()) {
                    try { sb.append((char) Integer.parseInt(html.substring(k + 1, k + 5), 16)); k += 4; } catch (Exception e) { sb.append('u'); }
                } else sb.append(nx);
            } else if (ch == '"') break;
            else sb.append(ch);
        }
        return sb.toString();
    }

    // ---------- other video pages ----------

    private String oembedVideo(String url, String oembed, String site) {
        StringBuilder sb = new StringBuilder("LINK: " + url + " (" + site + " video)\n");
        try {
            JSONObject o = new JSONObject(WebTools.get(oembed, null, 200_000).text);
            if (!o.optString("title").isEmpty()) sb.append("Title / caption: ").append(o.optString("title")).append("\n");
            if (!o.optString("author_name").isEmpty()) sb.append("By: ").append(o.optString("author_name")).append("\n");
            if (!o.optString("description").isEmpty()) sb.append("Description: ").append(Ui.clip(o.optString("description"), 1500)).append("\n");
        } catch (Exception e) {
            try {
                WebTools.Preview p = web.preview(url);
                if (!p.title.isEmpty()) sb.append("Title: ").append(p.title).append("\n");
                if (!p.description.isEmpty()) sb.append("Description: ").append(p.description).append("\n");
            } catch (Exception ignored) { }
        }
        sb.append("You can't watch the video itself or hear its audio from the link; say you can see the title/caption only.\n");
        return sb.toString();
    }

    // ---------- pictures ----------

    private String image(String url, String knownType) throws Exception {
        HttpURLConnection c = Net.open(url);
        c.setConnectTimeout(12000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", WebTools.UA);
        int code = c.getResponseCode();
        if (code >= 400) throw new Exception("HTTP " + code);
        String type = c.getContentType() == null ? (knownType == null ? "image/jpeg" : knownType) : c.getContentType().split(";")[0].trim();
        if (!type.startsWith("image/")) { c.disconnect(); return "LINK: " + url + "\nNot a picture after all (" + type + ").\n"; }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = c.getInputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 8_000_000) throw new Exception("picture is over 8 MB");
            }
        }
        byte[] bytes = out.toByteArray();
        // Re-encode big or unusual formats as JPEG so every vision model accepts it.
        android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (b == null) return "LINK: " + url + "\nA picture the phone couldn't open.\n";
        int max = Math.max(b.getWidth(), b.getHeight());
        if (max > 1600) b = android.graphics.Bitmap.createScaledBitmap(b, b.getWidth() * 1600 / max, b.getHeight() * 1600 / max, true);
        ByteArrayOutputStream jpg = new ByteArrayOutputStream();
        b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, jpg);
        host.ai().attachImage("data:image/jpeg;base64," + Base64.encodeToString(jpg.toByteArray(), Base64.NO_WRAP));
        return "LINK: " + url + "\nA picture (" + b.getWidth() + "x" + b.getHeight() + "), attached so you can look at it.\n";
    }

    /** "open that link" / "open the link": the newest link from his messages in the in-app browser. Her reply, or null. */
    String intercept(String h, java.util.function.Consumer<String> opener) {
        if (!h.matches(".*\\b(open|show|pull up|bring up)\\b.*\\b(that|the|this|my|last|first|second) (link|page|video|site|website|url)\\b.*")) return null;
        List<String> l = lastLinks;
        if (l == null || l.isEmpty()) return null;
        int idx = h.contains("second") && l.size() > 1 ? 1 : 0;
        opener.accept(l.get(idx));
        return "Opening it in the browser.";
    }
}
