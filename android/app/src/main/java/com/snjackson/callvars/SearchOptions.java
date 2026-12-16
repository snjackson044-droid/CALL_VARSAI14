package com.snjackson.callvars;

import java.net.URLEncoder;
import java.util.Locale;

/**
 * 4.4.24: optional web_search settings (plain Java, unit tested) and how each maps onto Google Programmable Search,
 * Brave Search and DuckDuckGo request parameters. Only plain values go in here; API keys never do.
 */
final class SearchOptions {
    static final String DAY = "day", WEEK = "week", MONTH = "month", YEAR = "year";

    /** day, week, month, year, or "" for any time. */
    String freshness = "";
    /** A bare domain like nytimes.com, or "". */
    String site = "";
    /** true for image search. */
    boolean images;
    /** true to sort newest first (Google only). */
    boolean sortDate;
    /** Two-letter country, lowercase (default us). */
    String country = "us";
    /** Two-letter language, lowercase (default en). */
    String language = "en";

    static SearchOptions defaults() { return new SearchOptions(); }

    /** Builds options from the tool's loose strings; anything unrecognized falls back to the default. */
    static SearchOptions of(String freshness, String site, String type, String sort, String country, String language) {
        SearchOptions o = new SearchOptions();
        o.freshness = freshness(freshness);
        o.site = site(site);
        String t = lc(type);
        o.images = t.equals("images") || t.equals("image") || t.equals("img") || t.equals("pictures") || t.equals("photos");
        String s = lc(sort);
        o.sortDate = s.equals("date") || s.equals("newest") || s.equals("recent") || s.equals("latest");
        o.country = country(country);
        o.language = language(language);
        return o;
    }

    static String freshness(String f) {
        String v = lc(f);
        switch (v) {
            case "day": case "d": case "pd": case "d1": case "24h": case "today": case "past day": return DAY;
            case "week": case "w": case "pw": case "w1": case "7d": case "past week": case "recent": return WEEK;
            case "month": case "m": case "pm": case "m1": case "30d": case "past month": return MONTH;
            case "year": case "y": case "py": case "y1": case "365d": case "past year": return YEAR;
            default: return "";
        }
    }

    /** "https://www.Example.com/news?x" -> "example.com"; anything that isn't a plain host -> "". */
    static String site(String s) {
        String v = lc(s);
        if (v.startsWith("site:")) v = v.substring(5);
        v = v.replaceFirst("^[a-z][a-z0-9+.-]*://", "");
        int cut = v.length();
        for (char ch : new char[]{'/', '?', '#', ':'}) { int i = v.indexOf(ch); if (i >= 0 && i < cut) cut = i; }
        v = v.substring(0, cut);
        if (v.startsWith("www.")) v = v.substring(4);
        return v.matches("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+") ? v : "";
    }

    static String country(String c) {
        String v = lc(c);
        if (v.equals("uk")) v = "gb";
        if (v.equals("usa") || v.equals("united states")) v = "us";
        return v.matches("[a-z]{2}") ? v : "us";
    }

    static String language(String l) {
        String v = lc(l);
        if (v.equals("english")) v = "en";
        if (v.equals("spanish") || v.equals("español")) v = "es";
        if (v.length() > 2 && v.matches("[a-z]{2}[-_].*")) v = v.substring(0, 2);
        return v.matches("[a-z]{2}") ? v : "en";
    }

    boolean isDefault() {
        return freshness.isEmpty() && site.isEmpty() && !images && !sortDate && country.equals("us") && language.equals("en");
    }

    // ---------- Google Programmable Search (customsearch/v1) ----------

    static String googleDateRestrict(String freshness) {
        switch (freshness) {
            case DAY: return "d1";
            case WEEK: return "w1";
            case MONTH: return "m1";
            case YEAR: return "y1";
            default: return "";
        }
    }

    static String googleLr(String language) {
        if (language.equals("zh")) return "lang_zh-CN";
        return "lang_" + language;
    }

    /** Extra query-string parameters for Google, each starting with '&' (no key, cx, q, num or start). */
    String googleParams() {
        StringBuilder sb = new StringBuilder();
        String dr = googleDateRestrict(freshness);
        if (!dr.isEmpty()) sb.append("&dateRestrict=").append(dr);
        if (!site.isEmpty()) sb.append("&siteSearch=").append(enc(site)).append("&siteSearchFilter=i");
        if (images) sb.append("&searchType=image");
        if (sortDate) sb.append("&sort=date");
        sb.append("&gl=").append(country).append("&lr=").append(googleLr(language)).append("&hl=").append(language);
        return sb.toString();
    }

    // ---------- Brave Search ----------

    static String braveFreshness(String freshness) {
        switch (freshness) {
            case DAY: return "pd";
            case WEEK: return "pw";
            case MONTH: return "pm";
            case YEAR: return "py";
            default: return "";
        }
    }

    static String braveLang(String language) {
        if (language.equals("zh")) return "zh-hans";
        if (language.equals("pt")) return "pt-br";
        if (language.equals("ja")) return "jp";
        return language;
    }

    /** Brave has no site parameter, so the domain goes into the query. */
    String braveQuery(String q) {
        return site.isEmpty() ? q : q + " site:" + site;
    }

    /** Extra query-string parameters for Brave (web or images endpoint), each starting with '&'. */
    String braveParams() {
        StringBuilder sb = new StringBuilder();
        String f = braveFreshness(freshness);
        if (!f.isEmpty() && !images) sb.append("&freshness=").append(f);   // the images endpoint has no freshness
        sb.append("&country=").append(country.toUpperCase(Locale.ROOT)).append("&search_lang=").append(braveLang(language));
        return sb.toString();
    }

    // ---------- DuckDuckGo (no key) ----------

    /** Form fields for DuckDuckGo's HTML page: region and time filter (site goes into the query, like Brave). */
    String duckForm() {
        StringBuilder sb = new StringBuilder("&kl=").append(country.equals("gb") ? "uk" : country).append('-').append(language);
        String f = braveFreshness(freshness);
        if (!f.isEmpty()) sb.append("&df=").append(f.substring(1));
        return sb.toString();
    }

    /** Short plain-words description for result headers, e.g. "past week, site nytimes.com, newest first". */
    String describe() {
        StringBuilder sb = new StringBuilder();
        if (images) add(sb, "images");
        if (!freshness.isEmpty()) add(sb, "past " + freshness);
        if (!site.isEmpty()) add(sb, "site " + site);
        if (sortDate) add(sb, "newest first");
        if (!country.equals("us") || !language.equals("en")) add(sb, country.toUpperCase(Locale.ROOT) + "/" + language);
        return sb.toString();
    }

    private static void add(StringBuilder sb, String s) { if (sb.length() > 0) sb.append(", "); sb.append(s); }

    private static String lc(String s) { return s == null ? "" : s.trim().toLowerCase(Locale.ROOT); }

    private static String enc(String s) { try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; } }
}
