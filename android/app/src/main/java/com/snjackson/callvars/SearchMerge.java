package com.snjackson.callvars;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 4.4.24: combines results from two search engines (plain Java, unit tested). Results are interleaved by rank
 * (A1, B1, A2, B2 ...), duplicates are merged by normalized link (scheme, www, trailing slash, utm_ and other tracking
 * parameters and #fragments ignored), every result is tagged with the engine(s) that found it ("Brave+Google" when both
 * did), and results both engines found come first, keeping their interleaved order.
 */
final class SearchMerge {
    static final int DEFAULT_COUNT = 8, MAX_COUNT = 15;

    /** One result with the engines that found it. */
    static final class Hit {
        final String title, url, snippet, image;
        final List<String> sources = new ArrayList<>();
        Hit(String title, String url, String snippet, String image) {
            this.title = title == null ? "" : title;
            this.url = url == null ? "" : url;
            this.snippet = snippet == null ? "" : snippet;
            this.image = image == null ? "" : image;
        }
        Hit(String title, String url, String snippet) { this(title, url, snippet, ""); }
        /** "Brave", "Google" or "Brave+Google". */
        String source() { return String.join("+", sources); }
    }

    /** count <= 0 -> 8; otherwise clamped to 1..15. */
    static int clampCount(int count) {
        if (count <= 0) return DEFAULT_COUNT;
        return Math.min(MAX_COUNT, count);
    }

    /** Lowercase host without www, path without trailing slash, query without tracking parameters; no scheme or fragment. */
    static String normalizeUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        u = u.replaceFirst("(?i)^[a-z][a-z0-9+.-]*://", "");
        if (u.startsWith("//")) u = u.substring(2);
        String query = "";
        int q = u.indexOf('?');
        if (q >= 0) { query = u.substring(q + 1); u = u.substring(0, q); }
        int slash = u.indexOf('/');
        String host = slash >= 0 ? u.substring(0, slash) : u, path = slash >= 0 ? u.substring(slash) : "";
        host = host.toLowerCase(Locale.ROOT);
        if (host.startsWith("www.")) host = host.substring(4);
        if (host.endsWith(":443") || host.endsWith(":80")) host = host.substring(0, host.lastIndexOf(':'));
        while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        StringBuilder kept = new StringBuilder();
        if (!query.isEmpty()) {
            for (String p : query.split("&")) {
                if (p.isEmpty()) continue;
                String name = (p.contains("=") ? p.substring(0, p.indexOf('=')) : p).toLowerCase(Locale.ROOT);
                if (name.startsWith("utm_") || name.equals("gclid") || name.equals("fbclid") || name.equals("msclkid")) continue;
                if (kept.length() > 0) kept.append('&');
                kept.append(p);
            }
        }
        return host + path + (kept.length() > 0 ? "?" + kept : "");
    }

    /** The dedupe key: the image link for image results, else the page link. */
    private static String key(Hit h) { return normalizeUrl(h.image.isEmpty() ? h.url : h.image); }

    /**
     * Merges a's and b's results (either may be null or empty) and returns at most count. The first-ranked
     * duplicate keeps its title and link; a longer snippet from the other engine replaces a shorter one.
     */
    static List<Hit> merge(List<Hit> a, String nameA, List<Hit> b, String nameB, int count) {
        if (a == null) a = new ArrayList<>();
        if (b == null) b = new ArrayList<>();
        Map<String, Hit> byKey = new LinkedHashMap<>();
        int n = Math.max(a.size(), b.size());
        for (int i = 0; i < n; i++) {
            if (i < a.size()) add(byKey, a.get(i), nameA);
            if (i < b.size()) add(byKey, b.get(i), nameB);
        }
        List<Hit> both = new ArrayList<>(), one = new ArrayList<>();
        for (Hit h : byKey.values()) (h.sources.size() > 1 ? both : one).add(h);
        List<Hit> out = new ArrayList<>(both);
        out.addAll(one);
        int c = clampCount(count);
        return out.size() > c ? new ArrayList<>(out.subList(0, c)) : out;
    }

    private static void add(Map<String, Hit> byKey, Hit h, String name) {
        if (h == null || (h.url.isEmpty() && h.image.isEmpty())) return;
        String k = key(h);
        if (k.isEmpty()) return;
        Hit have = byKey.get(k);
        if (have == null) {
            Hit copy = new Hit(h.title, h.url, h.snippet, h.image);
            copy.sources.add(name);
            byKey.put(k, copy);
            return;
        }
        if (!have.sources.contains(name)) have.sources.add(name);
        if (h.snippet.length() > have.snippet.length()) {
            Hit better = new Hit(have.title.isEmpty() ? h.title : have.title, have.url, h.snippet, have.image);
            better.sources.addAll(have.sources);
            byKey.put(k, better);   // same key: LinkedHashMap keeps the original position
        }
    }

    /** Tags a single engine's results (no merge needed) and trims to count. */
    static List<Hit> tag(List<Hit> list, String name, int count) {
        return merge(list, name, null, "", count);
    }

    /**
     * Plain-words engine label from what answered: "Brave + Google", "Brave (Google failed: ...)",
     * "Google (Brave: no results)", or null when neither keyed engine answered with results.
     */
    static String label(String nameA, boolean aSet, int aCount, String aError, String nameB, boolean bSet, int bCount, String bError) {
        boolean aOk = aSet && aError == null && aCount > 0, bOk = bSet && bError == null && bCount > 0;
        if (aOk && bOk) return nameA + " + " + nameB;
        if (aOk) return nameA + (bSet ? " (" + why(nameB, bError) + ")" : "");
        if (bOk) return nameB + (aSet ? " (" + why(nameA, aError) + ")" : "");
        return null;
    }

    static String why(String name, String error) {
        return error == null ? name + ": no results" : name + " failed: " + error;
    }
}
