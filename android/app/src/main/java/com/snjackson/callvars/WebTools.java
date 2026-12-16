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
 * 4.3.1: web search and page reading for his tools. 4.4.24: with both a Brave Search API key and a Google Programmable
 * Search key + cx in Settings, both engines are asked at once and their results combined (SearchMerge); with one, that one;
 * DuckDuckGo's no-key HTML page when none answers. Optional SearchOptions: freshness, site, images, newest first, country/language. Pages come back as cleaned, readable
 * text (scripts, styles, menus and footers removed), capped at about 12,000 characters.
 */
final class WebTools {
    static final String UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/130.0 Mobile Safari/537.36";
    static final int PAGE_CAP = 12000;

    /** One search result. source says which engine(s) found it ("Brave+Google" when both did); image is set for image results. */
    static final class Result {
        final String title, url, snippet;
        String source = "", image = "";
        Result(String title, String url, String snippet) { this.title = title; this.url = url; this.snippet = snippet; }
    }

    private final SharedPreferences prefs;
    /** What answered the last search, e.g. "Brave + Google" or "Brave (Google failed: HTTP 429)". Never holds a key. */
    private volatile String lastEngine = null;
    /** The same, for the search this thread ran last (so a result header never shows another search's engines). */
    private final ThreadLocal<String> threadEngine = new ThreadLocal<>();

    /** 4.4.24: both keyed engines run at once; each gets this long before it's treated as failed. */
    static final long ENGINE_TIMEOUT_MS = 8000;
    private static final java.util.concurrent.ExecutorService POOL = java.util.concurrent.Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "web-search");
        t.setDaemon(true);
        return t;
    });

    WebTools(SharedPreferences prefs) { this.prefs = prefs; }

    private String braveKey() { return prefs.getString("brave_key", "").trim(); }
    private String googleKey() { return prefs.getString("google_cse_key", "").trim(); }
    private String googleCx() { return prefs.getString("google_cse_cx", "").trim(); }
    boolean braveSet() { return !braveKey().isEmpty(); }
    boolean googleSet() { return !googleKey().isEmpty() && !googleCx().isEmpty(); }

    /** The engines the saved keys give, for Settings: "Brave + Google (combined)", "Brave Search", "Google Programmable Search" or "DuckDuckGo". */
    String configured() {
        if (braveSet() && googleSet()) return "Brave + Google (combined)";
        if (braveSet()) return "Brave Search";
        if (googleSet()) return "Google Programmable Search";
        return "DuckDuckGo";
    }

    /** What answered this thread's last search (else anyone's last; which engines, and why one didn't), or the configured engines before any search. */
    String engine() {
        String l = threadEngine.get();
        if (l == null) l = lastEngine;
        return l != null ? l : configured();
    }

    // ---------- Search ----------

    List<Result> search(String query, int count) throws Exception { return search(query, count, SearchOptions.defaults()); }

    /**
     * 4.4.24: with both a Brave key and a Google key + cx, both are asked in parallel (about 8 s each) and the results are
     * merged (SearchMerge: deduped by link, interleaved by rank, found-by-both first, tagged with their engines). With one
     * key, that engine; if one engine fails or finds nothing the other's results are used; if every keyed engine fails,
     * DuckDuckGo. Errors never include key values.
     */
    List<Result> search(String query, int count, SearchOptions opt) throws Exception {
        if (query == null || query.trim().isEmpty()) throw new Exception("No search words given.");
        if (opt == null) opt = SearchOptions.defaults();
        final int n = SearchMerge.clampCount(count);
        final String q = query.trim();
        final SearchOptions o = opt;
        final String bk = braveKey(), gk = googleKey(), cx = googleCx();
        final boolean bSet = !bk.isEmpty(), gSet = !gk.isEmpty() && !cx.isEmpty();

        List<SearchMerge.Hit> bHits = null, gHits = null;
        String bErr = null, gErr = null;
        if (bSet || gSet) {
            java.util.concurrent.Future<List<SearchMerge.Hit>> bf = bSet ? POOL.submit(() -> o.images ? braveImages(q, n, bk, o) : brave(q, n, bk, o)) : null;
            java.util.concurrent.Future<List<SearchMerge.Hit>> gf = gSet ? POOL.submit(() -> google(q, n, gk, cx, o)) : null;
            long deadline = System.currentTimeMillis() + ENGINE_TIMEOUT_MS;
            if (bf != null) try { bHits = bf.get(Math.max(1, deadline - System.currentTimeMillis()), java.util.concurrent.TimeUnit.MILLISECONDS); }
                catch (Exception e) { bErr = failure(e, bk); bf.cancel(true); }
            if (gf != null) try { gHits = gf.get(Math.max(1, deadline - System.currentTimeMillis()), java.util.concurrent.TimeUnit.MILLISECONDS); }
                catch (Exception e) { gErr = failure(e, gk, cx); gf.cancel(true); }
        }
        int bc = bHits == null ? 0 : bHits.size(), gc = gHits == null ? 0 : gHits.size();
        String label = SearchMerge.label("Brave", bSet, bc, bErr, "Google", gSet, gc, gErr);
        if (label != null) {
            // Newest-first searches lead with Google (Brave can't sort by date); otherwise Brave1, Google1, Brave2 ...
            List<SearchMerge.Hit> merged = o.sortDate
                    ? SearchMerge.merge(gHits, "Google", bHits, "Brave", n)
                    : SearchMerge.merge(bHits, "Brave", gHits, "Google", n);
            setEngine(label + (bSet && gSet && bc > 0 && gc > 0 && o.sortDate ? " (newest first from Google)" : ""));
            return results(merged);
        }
        // Every keyed engine failed or found nothing (or none is set): DuckDuckGo, as before.
        String keyed = bSet || gSet ? (bSet ? SearchMerge.why("Brave", bErr) : "")
                + (bSet && gSet ? "; " : "") + (gSet ? SearchMerge.why("Google", gErr) : "") : null;
        try {
            List<SearchMerge.Hit> d = duck(o.braveQuery(q), n, o);
            setEngine("DuckDuckGo" + (keyed != null ? " (" + keyed + ")" : "")
                    + (o.images ? " (image search needs a Brave or Google key; these are web pages)" : ""));
            return results(SearchMerge.tag(d, "DuckDuckGo", n));
        } catch (Exception e) {
            String msg = scrub(e.getMessage(), bk, gk, cx);
            setEngine("none (" + (keyed != null ? keyed + "; " : "") + "DuckDuckGo failed: " + msg + ")");
            if (keyed != null) throw new Exception(keyed + ", and DuckDuckGo failed too (" + msg + ")");
            throw new Exception(msg);
        }
    }

    private void setEngine(String label) {
        lastEngine = label;
        threadEngine.set(label);
    }

    private static List<Result> results(List<SearchMerge.Hit> hits) {
        List<Result> out = new ArrayList<>();
        for (SearchMerge.Hit h : hits) {
            Result r = new Result(h.title, h.url, h.snippet);
            r.source = h.source();
            r.image = h.image;
            out.add(r);
        }
        return out;
    }

    /** A plain failure reason with any key text removed. */
    private static String failure(Exception e, String... secrets) {
        Throwable t = e instanceof java.util.concurrent.ExecutionException && e.getCause() != null ? e.getCause() : e;
        if (t instanceof java.util.concurrent.TimeoutException) return "no answer in " + (ENGINE_TIMEOUT_MS / 1000) + " s";
        String m = t.getMessage();
        return scrub(m == null || m.isEmpty() ? t.getClass().getSimpleName() : m, secrets);
    }

    static String scrub(String msg, String... secrets) {
        if (msg == null) return "";
        for (String s : secrets) if (s != null && s.length() >= 4) msg = msg.replace(s, "[key]").replace(enc(s), "[key]");
        return msg;
    }

    private List<SearchMerge.Hit> brave(String q, int n, String key, SearchOptions o) throws Exception {
        String body = get("https://api.search.brave.com/res/v1/web/search?count=" + Math.min(20, n) + "&q=" + enc(o.braveQuery(q)) + o.braveParams(),
                new String[]{"X-Subscription-Token", key, "Accept", "application/json"}, 1_000_000).text;
        JSONObject web = new JSONObject(body).optJSONObject("web");
        JSONArray r = web == null ? null : web.optJSONArray("results");
        List<SearchMerge.Hit> out = new ArrayList<>();
        for (int i = 0; r != null && i < r.length() && out.size() < n; i++) {
            JSONObject x = r.getJSONObject(i);
            String age = x.optString("age", "");
            String desc = strip(x.optString("description"));
            out.add(new SearchMerge.Hit(strip(x.optString("title")), x.optString("url"), age.isEmpty() ? desc : age + " — " + desc));
        }
        return out;
    }

    private List<SearchMerge.Hit> braveImages(String q, int n, String key, SearchOptions o) throws Exception {
        String body = get("https://api.search.brave.com/res/v1/images/search?count=" + Math.min(50, n) + "&q=" + enc(o.braveQuery(q)) + o.braveParams(),
                new String[]{"X-Subscription-Token", key, "Accept", "application/json"}, 1_000_000).text;
        JSONArray r = new JSONObject(body).optJSONArray("results");
        List<SearchMerge.Hit> out = new ArrayList<>();
        for (int i = 0; r != null && i < r.length() && out.size() < n; i++) {
            JSONObject x = r.getJSONObject(i);
            JSONObject props = x.optJSONObject("properties");
            JSONObject thumb = x.optJSONObject("thumbnail");
            String img = props != null ? props.optString("url", "") : "";
            if (img.isEmpty() && thumb != null) img = thumb.optString("src", "");
            if (img.isEmpty()) continue;
            out.add(new SearchMerge.Hit(strip(x.optString("title")), x.optString("url", img), "Image from " + x.optString("source", x.optString("url")), img));
        }
        return out;
    }

    /** Google returns at most 10 per request, so 11 to 15 results take a second page (start=11). */
    private List<SearchMerge.Hit> google(String q, int n, String key, String cx, SearchOptions o) throws Exception {
        List<SearchMerge.Hit> out = new ArrayList<>();
        for (int start = 1; start <= n && start <= 91; start += 10) {
            int num = Math.min(10, n - start + 1);
            String body = get("https://www.googleapis.com/customsearch/v1?num=" + num + (start > 1 ? "&start=" + start : "")
                    + "&key=" + enc(key) + "&cx=" + enc(cx) + "&q=" + enc(q) + o.googleParams(), null, 1_000_000).text;
            JSONArray r = new JSONObject(body).optJSONArray("items");
            if (r == null || r.length() == 0) break;
            for (int i = 0; i < r.length() && out.size() < n; i++) {
                JSONObject x = r.getJSONObject(i);
                if (o.images) {
                    JSONObject im = x.optJSONObject("image");
                    String page = im == null ? "" : im.optString("contextLink", "");
                    out.add(new SearchMerge.Hit(x.optString("title"), page.isEmpty() ? x.optString("link") : page,
                            "Image from " + x.optString("displayLink", page), x.optString("link")));
                } else {
                    out.add(new SearchMerge.Hit(x.optString("title"), x.optString("link"), x.optString("snippet").replace('\n', ' ')));
                }
            }
            if (r.length() < num) break;
        }
        return out;
    }

    private static final Pattern DDG_A = Pattern.compile("<a[^>]+class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern DDG_SNIP = Pattern.compile("class=\"result__snippet\"[^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern LITE_A = Pattern.compile("<a[^>]+href=\"([^\"]+)\"[^>]*class=['\"]result-link['\"][^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern LITE_SNIP = Pattern.compile("class=['\"]result-snippet['\"][^>]*>(.*?)</td>", Pattern.DOTALL);

    private List<SearchMerge.Hit> duck(String q, int n, SearchOptions o) throws Exception {
        String html;
        // The POST form is what DuckDuckGo's own HTML page sends; GET is more often answered with a bot check.
        Fetched f = post("https://html.duckduckgo.com/html/", "q=" + enc(q) + o.duckForm());
        html = f.text;
        List<SearchMerge.Hit> out = parseDuck(html, DDG_A, DDG_SNIP, n);
        if (out.isEmpty()) {
            Fetched l = post("https://lite.duckduckgo.com/lite/", "q=" + enc(q) + o.duckForm());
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

    private static List<SearchMerge.Hit> parseDuck(String html, Pattern a, Pattern snip, int n) {
        List<SearchMerge.Hit> out = new ArrayList<>();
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
            out.add(new SearchMerge.Hit(strip(m.group(2)), url, s.find() ? strip(s.group(1)) : ""));
        }
        if (out.isEmpty()) {   // block split failed: pair links and snippets in order
            Matcher m = a.matcher(html), s = snip.matcher(html);
            while (m.find() && out.size() < n) {
                String url = ddgTarget(decodeEntities(m.group(1)));
                if (url == null || url.contains("duckduckgo.com/y.js")) continue;
                out.add(new SearchMerge.Hit(strip(m.group(2)), url, s.find() ? strip(s.group(1)) : ""));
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

    String searchText(String query, int count) throws Exception { return searchText(query, count, SearchOptions.defaults()); }

    String searchText(String query, int count, SearchOptions opt) throws Exception {
        if (opt == null) opt = SearchOptions.defaults();
        List<Result> rs = search(query, count, opt);
        String how = opt.describe();
        String answered = engine();
        String eng = answered + (how.isEmpty() ? "" : "; " + how);
        if (rs.isEmpty()) return "No results for \"" + query + "\" (" + eng + ").";
        StringBuilder sb = new StringBuilder("Results for \"" + query + "\" from " + eng + ":\n");
        boolean tags = answered.startsWith("Brave + Google");
        for (int i = 0; i < rs.size(); i++) {
            Result r = rs.get(i);
            sb.append(i + 1).append(". ").append(r.title);
            if (tags && !r.source.isEmpty()) sb.append(" [").append(r.source).append(']');
            if (!r.image.isEmpty()) sb.append("\n   Image: ").append(r.image).append("\n   Page: ").append(r.url);
            else sb.append("\n   ").append(r.url);
            if (!r.snippet.isEmpty()) sb.append("\n   ").append(Ui.clip(r.snippet, 300).replace("\n[truncated]", "…"));
            sb.append('\n');
        }
        sb.append(opt.images ? "Share an image link to show it in chat. Cite the pages you used."
                : "Use read_page on a result for details. Cite the links you used.");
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
