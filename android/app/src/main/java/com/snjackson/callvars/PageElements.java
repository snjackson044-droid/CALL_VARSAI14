package com.snjackson.callvars;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 4.4.26 Agent Browser: the compact page view the Browser operator reads (plain Java, unit tested). One numbered line per
 * visible interactive element plus a clipped page text. Values of password, card and other sensitive fields are never
 * written out (the AI fills sign-ins by saved-login id; the app types the secret into the page itself).
 */
final class PageElements {
    private PageElements() {}

    static final int MAX_LABEL = 80, MAX_VALUE = 50, MAX_OPTIONS = 8;

    static final class Element {
        int id;
        String tag = "", type = "", label = "", value = "", href = "", role = "";
        boolean sensitive, checkable, checked, inView = true, disabled;
        List<String> options = new ArrayList<>();

        Element(int id, String tag, String label) { this.id = id; this.tag = n(tag); this.label = n(label); }
        Element type(String t) { type = n(t); return this; }
        Element value(String v) { value = n(v); return this; }
        Element href(String h) { href = n(h); return this; }
        Element sensitive(boolean s) { sensitive = s; return this; }
        Element checked(boolean c) { checkable = true; checked = c; return this; }
        Element inView(boolean v) { inView = v; return this; }
        Element disabled(boolean d) { disabled = d; return this; }
        Element option(String o) { options.add(n(o)); return this; }
    }

    private static String n(String s) { return s == null ? "" : s; }

    static String oneLine(String s, int max) {
        String t = n(s).replaceAll("\\s+", " ").trim();
        return t.length() > max ? t.substring(0, Math.max(0, max - 1)) + "\u2026" : t;
    }

    /** "https://github.com/a/b?x" on github.com reads "/a/b?x"; other hosts keep the host. */
    static String shortHref(String href, String pageHost) {
        String h = n(href).trim();
        if (h.isEmpty() || h.startsWith("javascript:")) return "";
        String lower = h.toLowerCase(Locale.ROOT);
        String rest = lower.startsWith("https://") ? h.substring(8) : lower.startsWith("http://") ? h.substring(7) : null;
        if (rest == null) return oneLine(h, 70);
        int slash = rest.indexOf('/');
        String host = (slash < 0 ? rest : rest.substring(0, slash)).toLowerCase(Locale.ROOT);
        String path = slash < 0 ? "/" : rest.substring(slash);
        String ph = n(pageHost).toLowerCase(Locale.ROOT);
        if (!ph.isEmpty() && (host.equals(ph) || host.equals("www." + ph) || ("www." + host).equals(ph))) return oneLine(path, 70);
        return oneLine(host + (path.equals("/") ? "" : path), 70);
    }

    /** One element as a line: [7] button "Sign in" / [8] input(email) "Email" = "s@x.com" / [9] input(password) "Password" [secret]. */
    static String line(Element e, String pageHost) {
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(e.id).append("] ");
        String tag = e.tag.isEmpty() ? "el" : e.tag.toLowerCase(Locale.ROOT);
        sb.append(tag);
        String t = e.type.toLowerCase(Locale.ROOT);
        if (!t.isEmpty() && !t.equals(tag) && !(tag.equals("button") && (t.equals("submit") || t.equals("button")))) sb.append('(').append(t).append(')');
        else if (tag.equals("button") && t.equals("submit")) sb.append("(submit)");
        String lab = oneLine(e.label, MAX_LABEL);
        sb.append(' ').append(lab.isEmpty() ? "(no label)" : "\"" + lab + "\"");
        if (e.sensitive) {
            sb.append(" [secret field: use fill_login or ask_user; never type it yourself]");
            if (!e.value.isEmpty()) sb.append(" (filled)");
        } else if (e.checkable) {
            sb.append(e.checked ? " [x]" : " [ ]");
        } else if (!e.value.isEmpty()) {
            sb.append(" = \"").append(oneLine(e.value, MAX_VALUE)).append('"');
        }
        if (!e.options.isEmpty()) {
            sb.append(" options: ");
            int k = Math.min(MAX_OPTIONS, e.options.size());
            for (int i = 0; i < k; i++) { if (i > 0) sb.append(" | "); sb.append(oneLine(e.options.get(i), 30)); }
            if (e.options.size() > k) sb.append(" | (+").append(e.options.size() - k).append(" more)");
        }
        String href = shortHref(e.href, pageHost);
        if (!href.isEmpty() && tag.equals("a")) sb.append(" -> ").append(href);
        if (e.disabled) sb.append(" (disabled)");
        if (!e.inView) sb.append(" (off screen)");
        return sb.toString();
    }

    /**
     * The numbered list. On-screen elements first (in page order), then off-screen ones, up to max lines; the rest are
     * counted so the AI knows to scroll.
     */
    static String list(List<Element> els, String pageHost, int max) {
        if (els == null || els.isEmpty()) return "(no interactive elements visible)";
        List<Element> ordered = new ArrayList<>();
        for (Element e : els) if (e.inView) ordered.add(e);
        for (Element e : els) if (!e.inView) ordered.add(e);
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (Element e : ordered) {
            if (shown >= max) break;
            sb.append(line(e, pageHost)).append('\n');
            shown++;
        }
        if (ordered.size() > shown) sb.append("(+").append(ordered.size() - shown).append(" more elements; scroll or read_page again)\n");
        return sb.toString().trim();
    }

    /** The whole observation the operator gets after read_page. */
    static String page(String title, String url, int scrolledPct, boolean fits, String text, int textMax, List<Element> els, int maxEls) {
        String host = ApprovalHost.of(url);
        StringBuilder sb = new StringBuilder();
        sb.append("Page: ").append(oneLine(title, 120)).append("\nURL: ").append(oneLine(url, 200));
        sb.append("\nScroll: ").append(fits ? "whole page on screen" : Math.max(0, Math.min(100, scrolledPct)) + "% down").append('\n');
        String tx = n(text).replaceAll("[ \\t]+", " ").replaceAll("\\n\\s*\\n+", "\n").trim();
        if (tx.length() > textMax) tx = tx.substring(0, textMax) + " \u2026[text clipped]";
        sb.append("\nText:\n").append(tx.isEmpty() ? "(no text)" : tx).append('\n');
        sb.append("\nElements (use the number as element#; off-screen ones can still be clicked or typed into by number):\n");
        sb.append(list(els, host, maxEls));
        return sb.toString();
    }

    /** A short fingerprint of what's on the page (URL + element labels), so the loop guard can tell a page changed. */
    static String fingerprint(String url, List<Element> els) {
        long h = 1125899906842597L;
        String s = n(url);
        for (int i = 0; i < s.length(); i++) h = 31 * h + s.charAt(i);
        if (els != null) for (Element e : els) {
            String k = e.tag + e.label + (e.sensitive ? "" : e.value) + e.checked;
            for (int i = 0; i < k.length(); i++) h = 31 * h + k.charAt(i);
        }
        return Long.toHexString(h);
    }

    /** Host helper kept here so PageElements stays free of android.net.Uri. */
    static final class ApprovalHost {
        private ApprovalHost() {}
        static String of(String url) {
            String u = n(url).trim().toLowerCase(Locale.ROOT);
            int s = u.indexOf("://");
            if (s >= 0) u = u.substring(s + 3);
            int e = 0;
            while (e < u.length() && "/?#".indexOf(u.charAt(e)) < 0) e++;
            u = u.substring(0, e);
            int at = u.lastIndexOf('@');
            if (at >= 0) u = u.substring(at + 1);
            int c = u.indexOf(':');
            if (c >= 0) u = u.substring(0, c);
            return u.startsWith("www.") ? u.substring(4) : u;
        }
    }
}
