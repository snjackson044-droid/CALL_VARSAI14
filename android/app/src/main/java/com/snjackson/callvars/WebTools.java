package com.snjackson.callvars;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4.3.1: web search and page reading for his tools. Search uses the user's Brave Search API key or Google Programmable
 * Search key + cx when set in Settings, otherwise DuckDuckGo's no-key HTML page. Pages come back as cleaned, readable
 * text (scripts, styles, menus and footers removed), capped at about 12,000 characters.
 */
final class WebTools {
    static final String UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/130.0 Mobile Safari/537.36";
    static final int PAGE_CAP = 12000;

    /** One search result. */
    static final class Result {
        final String title, url, snippet;
        Result(String title, String url, String snippet) { this.title = title; this.url = url; this.snippet = snippet; }
    }

    private final SharedPreferences prefs;

    WebTools(SharedPreferences prefs) { this.prefs = prefs; }

    String engine() {
        if (!prefs.getString("brave_key", "").trim().isEmpty()) return "Brave Search";
        if (!prefs.getString("google_cse_key", "").trim().isEmpty() && !prefs.getString("google_cse_cx", "").trim().isEmpty())
            return "Google Programmable Search";
        return "DuckDuckGo";
    }

    // ---------- Search ----------

    List<Result> search(String query, int count) throws Exception {
        if (query == null || query.trim().isEmpty()) throw new Exception("No search words given.");
        count = Math.max(1, Math.min(10, count <= 0 ? 6 : count));
        String brave = prefs.getString("brave_key", "").trim();
        String gk = prefs.getString("google_cse_key", "").trim(), cx = prefs.getString("google_cse_cx", "").trim();
        Exception keyed = null;
        try {
            if (!brave.isEmpty()) return brave(query, count, brave);
            if (!gk.isEmpty() && !cx.isEmpty()) return google(query, count, gk, cx);
        } catch (Exception e) {
            keyed = e;   // a bad or used-up key: fall back to the no-key search so he still gets results
        }
        try {
            return duck(query, count);
        } catch (Exception e) {
            if (keyed != null) throw new Exception(engine() + " failed (" + keyed.getMessage() + ") and DuckDuckGo failed too (" + e.getMessage() + ")");
            throw e;
        }
    }

    private List<Result> brave(String q, int n, String key) throws Exception {
        String body = get("https://api.search.brave.com/res/v1/web/search?count=" + n + "&q=" + enc(q),
                new String[]{"X-Subscription-Token", key, "Accept", "application/json"}, 1_000_000).text;
        JSONArray r = new JSONObject(body).optJSONObject("web") == null ? new JSONArray()
                : new JSONObject(body).getJSONObject("web").optJSONArray("results");
        List<Result> out = new ArrayList<>();
        for (int i = 0; r != null && i < r.length() && out.size() < n; i++) {
            JSONObject o = r.getJSONObject(i);
            out.add(new Result(strip(o.optString("title")), o.optString("url"), strip(o.optString("description"))));
        }
        return out;
    }

    private List<Result> google(String q, int n, String key, String cx) throws Exception {
        String body = get("https://www.googleapis.com/customsearch/v1?num=" + n + "&key=" + enc(key) + "&cx=" + enc(cx) + "&q=" + enc(q),
                null, 1_000_000).text;
        JSONArray r = new JSONObject(body).optJSONArray("items");
        List<Result> out = new ArrayList<>();
        for (int i = 0; r != null && i < r.length() && out.size() < n; i++) {
            JSONObject o = r.getJSONObject(i);
            out.add(new Result(o.optString("title"), o.optString("link"), o.optString("snippet").replace('\n', ' ')));
        }
        return out;
    }

    private static final Pattern DDG_A = Pattern.compile("<a[^>]+class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern DDG_SNIP = Pattern.compile("class=\"result__snippet\"[^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern LITE_A = Pattern.compile("<a[^>]+href=\"([^\"]+)\"[^>]*class=['\"]result-link['\"][^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern LITE_SNIP = Pattern.compile("class=['\"]result-snippet['\"][^>]*>(.*?)</td>", Pattern.DOTALL);

    private List<Result> duck(String q, int n) throws Exception {
        String html;
        // The POST form is what DuckDuckGo's own HTML page sends; GET is more often answered with a bot check.
        Fetched f = post("https://html.duckduckgo.com/html/", "q=" + enc(q) + "&kl=us-en");
        html = f.text;
        List<Result> out = parseDuck(html, DDG_A, DDG_SNIP, n);
        if (out.isEmpty()) {
            Fetched l = post("https://lite.duckduckgo.com/lite/", "q=" + enc(q));
            out = parseDuck(l.text, LITE_A, LITE_SNIP, n);
            if (out.isEmpty()) {
                String all = (html + l.text).toLowerCase(Locale.ROOT);
                if (all.contains("anomaly") || all.contains("challenge"))
                    throw new Exception("DuckDuckGo asked for a bot check. Add a free Brave Search key or a Google search key in Settings > Web.");
                if (all.contains("no results")) return out;
                throw new Exception("DuckDuckGo's page changed and no results could be read. A Brave or Google key in Settings > Web avoids this.");
            }
        }
        return out;
    }

    private static List<Result> parseDuck(String html, Pattern a, Pattern snip, int n) {
        List<Result> out = new ArrayList<>();
        if (html == null) return out;
        // Split into result blocks so each snippet stays with its link; skip ads.
        String[] blocks = html.split("<div class=\"result |<tr>\\s*<td[^>]*>\\s*\\d+\\.");
        for (String b : blocks) {
            if (out.size() >= n) break;
            if (b.contains("result--ad") || b.contains("badge--ad")) continue;
            Matcher m = a.matcher(b);
            if (!m.find()) continue;
            String url = ddgTarget(decodeEntities(m.group(1)));
            if (url == null || url.contains("duckduckgo.com/y.js")) continue;
            Matcher s = snip.matcher(b);
            out.add(new Result(strip(m.group(2)), url, s.find() ? strip(s.group(1)) : ""));
        }
        if (out.isEmpty()) {   // block split failed: pair links and snippets in order
            Matcher m = a.matcher(html), s = snip.matcher(html);
            while (m.find() && out.size() < n) {
                String url = ddgTarget(decodeEntities(m.group(1)));
                if (url == null || url.contains("duckduckgo.com/y.js")) continue;
                out.add(new Result(strip(m.group(2)), url, s.find() ? strip(s.group(1)) : ""));
            }
        }
        return out;
    }

    /** DuckDuckGo wraps some links as //duckduckgo.com/l/?uddg=<real url>. */
    static String ddgTarget(String href) {
        try {
            if (href.startsWith("//")) href = "https:" + href;
            int i = href.indexOf("uddg=");
            if (i >= 0) {
                String v = href.substring(i + 5);
                int amp = v.indexOf('&');
                if (amp >= 0) v = v.substring(0, amp);
                return URLDecoder.decode(v, "UTF-8");
            }
            return href.startsWith("http") ? href : null;
        } catch (Exception e) {
            return null;
        }
    }

    String searchText(String query, int count) throws Exception {
        List<Result> rs = search(query, count);
        if (rs.isEmpty()) return "No results for \"" + query + "\" (" + engine() + ").";
        StringBuilder sb = new StringBuilder("Results for \"" + query + "\" from " + engine() + ":\n");
        for (int i = 0; i < rs.size(); i++) {
            Result r = rs.get(i);
            sb.append(i + 1).append(". ").append(r.title).append("\n   ").append(r.url);
            if (!r.snippet.isEmpty()) sb.append("\n   ").append(Ui.clip(r.snippet, 300).replace("\n[truncated]", "…"));
            sb.append('\n');
        }
        sb.append("Use read_page on a result for details. Cite the links you used.");
        return sb.toString();
    }

    // ---------- Reading pages ----------

    /** A readable page: title, final url, cleaned text, and og:image when there is one. */
    static final class Page {
        String url = "", title = "", text = "", image = "", description = "", type = "";
    }

    Page read(String url, int cap) throws Exception {
        url = normalize(url);
        Fetched f = get(url, null, 3_000_000);
        Page p = new Page();
        p.url = f.finalUrl;
        p.type = f.type;
        String t = f.type.toLowerCase(Locale.ROOT);
        if (t.contains("pdf")) { p.title = "PDF document"; p.text = "[This is a PDF. Open it with open_page so the user can see it.]"; return p; }
        if (t.startsWith("image/") || t.startsWith("video/") || t.startsWith("audio/")) {
            p.title = t; p.text = "[This link is a " + t + " file, not a page.]"; return p;
        }
        if (t.contains("json") || t.startsWith("text/plain") || t.contains("xml") && !t.contains("html")) {
            p.text = Ui.clip(f.text, cap); return p;
        }
        String html = f.text;
        p.title = strip(first(html, "<title[^>]*>(.*?)</title>"));
        p.image = absolute(p.url, meta(html, "og:image"));
        p.description = meta(html, "og:description");
        if (p.description.isEmpty()) p.description = meta(html, "description");
        String og = meta(html, "og:title");
        if (!og.isEmpty() && p.title.isEmpty()) p.title = og;
        p.text = Ui.clip(clean(html), cap);
        return p;
    }

    String readText(String url) throws Exception {
        Page p = read(url, PAGE_CAP);
        StringBuilder sb = new StringBuilder();
        sb.append("Title: ").append(p.title.isEmpty() ? "(none)" : p.title).append("\nURL: ").append(p.url).append("\n\n");
        sb.append(p.text.isEmpty() ? "(No readable text. The page may need JavaScript; try open_page and browser_read.)" : p.text);
        return sb.toString();
    }

    private static final Pattern DROP = Pattern.compile(
            "<(script|style|noscript|svg|template|iframe|canvas|nav|header|footer|aside|form|select|button)\\b[^>]*>.*?</\\1\\s*>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** A tag, allowing quoted attribute values that contain '>' (Wikipedia's data-mw JSON does). */
    private static final String TAG = "(?s)<(?:[^>\"']|\"[^\"]*\"|'[^']*')*>";

    /** Readable text from HTML: the main article when there is one, without scripts, menus, footers and tags. */
    static String clean(String html) {
        if (html == null) return "";
        String h = html.replaceAll("(?s)<!--.*?-->", " ");
        h = DROP.matcher(h).replaceAll(" ");
        h = DROP.matcher(h).replaceAll(" ");   // nested leftovers
        String main = first(h, "(?is)<article\\b[^>]*>(.*)</article>");
        if (main.length() < 500) main = first(h, "(?is)<main\\b[^>]*>(.*)</main>");
        if (main.length() < 500) main = first(h, "(?is)<body\\b[^>]*>(.*)</body>");
        if (main.isEmpty()) main = h;
        main = main.replaceAll("(?i)<(br|/p|/div|/li|/h[1-6]|/tr|/section|/article|/blockquote|/pre|/table)\\b[^>]*>", "\n")
                .replaceAll("(?i)<li\\b[^>]*>", "\n• ")
                .replaceAll("(?i)<h[1-6]\\b[^>]*>", "\n\n")
                .replaceAll(TAG, " ");
        main = decodeEntities(main);
        StringBuilder out = new StringBuilder();
        String lastLine = "";
        for (String line : main.split("\n")) {
            String l = line.replaceAll("[ \\t\\u00A0]+", " ").trim();
            if (l.isEmpty() || l.equals("•") || l.equals(lastLine)) continue;
            out.append(l).append('\n');
            lastLine = l;
        }
        return out.toString().trim();
    }

    // ---------- Link previews (title + og:image), for chat cards ----------

    static final class Preview { String title = "", image = "", site = "", description = ""; }

    private static final java.util.Map<String, Preview> previews = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, Preview>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Preview> e) { return size() > 120; }
            });

    static Preview cachedPreview(String url) { return previews.get(url); }

    Preview preview(String url) {
        Preview c = previews.get(url);
        if (c != null) return c;
        Preview p = new Preview();
        try {
            p.site = new URL(normalize(url)).getHost().replaceFirst("^www\\.", "");
            Fetched f = get(normalize(url), null, 600_000);
            if (f.type.toLowerCase(Locale.ROOT).contains("html")) {
                String html = f.text;
                p.title = meta(html, "og:title");
                if (p.title.isEmpty()) p.title = strip(first(html, "<title[^>]*>(.*?)</title>"));
                p.image = absolute(f.finalUrl, meta(html, "og:image"));
                p.description = meta(html, "og:description");
            }
        } catch (Exception ignored) { }
        previews.put(url, p);
        return p;
    }

    // ---------- HTTP ----------

    static final class Fetched { String text = "", type = "", finalUrl = ""; int code; }

    static String normalize(String url) throws Exception {
        if (url == null || url.trim().isEmpty()) throw new Exception("No link given.");
        String u = url.trim();
        if (!u.matches("(?i)^[a-z][a-z0-9+.-]*:.*")) u = "https://" + u;
        if (!u.toLowerCase(Locale.ROOT).startsWith("http://") && !u.toLowerCase(Locale.ROOT).startsWith("https://"))
            throw new Exception("Only web links (http/https) can be read.");
        return u;
    }

    static Fetched get(String url, String[] headers, int max) throws Exception { return http("GET", url, headers, null, max); }

    static Fetched post(String url, String form) throws Exception {
        return http("POST", url, new String[]{"Content-Type", "application/x-www-form-urlencoded", "Referer", "https://html.duckduckgo.com/"},
                form.getBytes(StandardCharsets.UTF_8), 1_500_000);
    }

    /** Follows up to 6 redirects (including http to https), reads at most max bytes, decodes the page's charset. */
    static Fetched http(String method, String url, String[] headers, byte[] body, int max) throws Exception {
        String cur = url;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = Net.open(cur);
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(12000);
            c.setReadTimeout(20000);
            c.setRequestMethod(method);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8");
            if (headers != null) for (int i = 0; i + 1 < headers.length; i += 2) c.setRequestProperty(headers[i], headers[i + 1]);
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream o = c.getOutputStream()) { o.write(body); }
            }
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                cur = new URL(new URL(cur), c.getHeaderField("Location")).toString();
                c.disconnect();
                if ("POST".equals(method) && code != 307 && code != 308) { method = "GET"; body = null; }
                continue;
            }
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] bytes = in == null ? new byte[0] : readMax(in, max);
            c.disconnect();
            if (code >= 400) {
                String snippet = new String(bytes, StandardCharsets.UTF_8).replaceAll("(?s)<[^>]+>", " ").replaceAll("\\s+", " ").trim();
                throw new Exception("HTTP " + code + (code == 403 || code == 429 ? " (the site blocked automated reading)" : "")
                        + (snippet.isEmpty() ? "" : ": " + Ui.clip(snippet, 160).replace("\n[truncated]", "…")));
            }
            Fetched f = new Fetched();
            f.code = code;
            f.finalUrl = cur;
            f.type = c.getContentType() == null ? "" : c.getContentType();
            f.text = decode(bytes, f.type);
            return f;
        }
        throw new Exception("Too many redirects.");
    }

    private static byte[] readMax(InputStream in, int max) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() >= max) break;
        }
        in.close();
        return out.toByteArray();
    }

    private static String decode(byte[] b, String type) {
        String cs = null;
        Matcher m = Pattern.compile("charset=([\\w-]+)", Pattern.CASE_INSENSITIVE).matcher(type == null ? "" : type);
        if (m.find()) cs = m.group(1);
        if (cs == null) {
            String head = new String(b, 0, Math.min(b.length, 2048), StandardCharsets.ISO_8859_1);
            Matcher mm = Pattern.compile("<meta[^>]+charset=[\"']?([\\w-]+)", Pattern.CASE_INSENSITIVE).matcher(head);
            if (mm.find()) cs = mm.group(1);
        }
        try { return new String(b, cs == null ? StandardCharsets.UTF_8 : Charset.forName(cs)); }
        catch (Exception e) { return new String(b, StandardCharsets.UTF_8); }
    }

    // ---------- Small HTML helpers ----------

    static String enc(String s) { try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; } }

    static String first(String s, String regex) {
        Matcher m = Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(s == null ? "" : s);
        return m.find() ? m.group(1) : "";
    }

    /** content of <meta property|name="key" content="..."> in either attribute order. */
    static String meta(String html, String key) {
        String k = Pattern.quote(key);
        String v = first(html, "<meta[^>]+(?:property|name)=[\"']" + k + "[\"'][^>]*content=[\"']([^\"']*)[\"']");
        if (v.isEmpty()) v = first(html, "<meta[^>]+content=[\"']([^\"']*)[\"'][^>]*(?:property|name)=[\"']" + k + "[\"']");
        return decodeEntities(v).trim();
    }

    static String absolute(String base, String rel) {
        if (rel == null || rel.isEmpty()) return "";
        try { return new URL(new URL(base), rel).toString(); } catch (Exception e) { return rel; }
    }

    static String strip(String html) {
        return decodeEntities(html == null ? "" : html.replaceAll("(?s)<[^>]+>", "")).replaceAll("\\s+", " ").trim();
    }

    static String decodeEntities(String s) {
        if (s == null || s.indexOf('&') < 0) return s == null ? "" : s;
        String r = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&#x27;", "'")
                .replace("&mdash;", "—").replace("&ndash;", "–").replace("&hellip;", "…").replace("&rsquo;", "’")
                .replace("&lsquo;", "‘").replace("&ldquo;", "“").replace("&rdquo;", "”");
        Matcher m = Pattern.compile("&#(x?)([0-9a-fA-F]+);").matcher(r);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String rep;
            try {
                int cp = Integer.parseInt(m.group(2), m.group(1).isEmpty() ? 10 : 16);
                rep = new String(Character.toChars(cp));
            } catch (Exception e) { rep = m.group(); }
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
