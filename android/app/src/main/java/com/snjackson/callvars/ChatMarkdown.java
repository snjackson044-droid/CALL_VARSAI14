package com.snjackson.callvars;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4.4.8: typed answers are now long and structured (Markdown). Chat bubbles showed the raw marks ("## ", "**"). This draws
 * the common ones: headings (bold, a little larger), bullets ("• "), numbered lists, **bold**, *italic*, `code` and
 * ``` code blocks ``` (monospace), and table rows (pipes kept, separator lines dropped). The full text is always shown.
 */
final class ChatMarkdown {
    private ChatMarkdown() {}

    private static final Pattern BOLD = Pattern.compile("\\*\\*(.+?)\\*\\*|__(.+?)__");
    private static final Pattern ITALIC = Pattern.compile("(?<![*\\w])\\*(?!\\s)([^*\\n]+?)\\*(?![*\\w])");
    private static final Pattern CODE = Pattern.compile("`([^`\\n]+)`");

    /** True when the text looks like Markdown worth drawing. */
    static boolean looksLike(String t) {
        return t != null && (t.contains("**") || t.contains("```") || t.contains("`") || Pattern.compile("(?m)^\\s{0,3}(#{1,6}\\s|[-*]\\s|\\d+\\.\\s|\\|)").matcher(t).find());
    }

    /** Plain text with the marks removed (for bubbles that also carry tappable links). */
    static String plain(String t) {
        if (t == null) return "";
        String s = t.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "").replaceAll("(?m)^(\\s*)[-*]\\s+", "$1\u2022 ")
                .replaceAll("(?m)^\\s*\\|?\\s*:?-{3,}[-|: ]*$\\n?", "").replace("```", "");
        s = BOLD.matcher(s).replaceAll("$1$2");
        return CODE.matcher(s).replaceAll("$1");
    }

    static CharSequence render(String text) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        String[] lines = text.split("\n", -1);
        boolean inCode = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.trim().startsWith("```")) { inCode = !inCode; continue; }
            int start = out.length();
            if (inCode) {
                out.append(line);
                out.setSpan(new TypefaceSpan("monospace"), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (line.matches("^\\s*\\|?\\s*:?-{3,}[-|: ]*$")) {
                continue;   // table separator
            } else {
                Matcher h = Pattern.compile("^\\s{0,3}(#{1,6})\\s+(.*)$").matcher(line);
                if (h.matches()) {
                    inline(out, h.group(2));
                    out.setSpan(new StyleSpan(Typeface.BOLD), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new RelativeSizeSpan(h.group(1).length() <= 2 ? 1.18f : 1.08f), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                } else {
                    Matcher b = Pattern.compile("^(\\s*)[-*]\\s+(.*)$").matcher(line);
                    if (b.matches()) { out.append(b.group(1)).append("\u2022 "); inline(out, b.group(2)); }
                    else inline(out, line);
                }
            }
            if (i < lines.length - 1) out.append('\n');
        }
        return out;
    }

    /** **bold**, *italic* and `code` inside one line. */
    private static void inline(SpannableStringBuilder out, String s) {
        int base = out.length();
        StringBuilder plain = new StringBuilder();
        java.util.List<int[]> spans = new java.util.ArrayList<>();   // {start, end, kind} 0 bold 1 italic 2 code
        int i = 0;
        while (i < s.length()) {
            Matcher mb = BOLD.matcher(s), mi = ITALIC.matcher(s), mc = CODE.matcher(s);
            int nb = mb.find(i) ? mb.start() : Integer.MAX_VALUE, ni = mi.find(i) ? mi.start() : Integer.MAX_VALUE,
                    nc = mc.find(i) ? mc.start() : Integer.MAX_VALUE;
            int next = Math.min(nb, Math.min(ni, nc));
            if (next == Integer.MAX_VALUE) { plain.append(s.substring(i)); break; }
            plain.append(s, i, next);
            Matcher m = next == nc ? mc : next == nb ? mb : mi;
            String inner = m.group(1) != null ? m.group(1) : m.group(2);
            int st = plain.length();
            plain.append(inner);
            spans.add(new int[]{st, plain.length(), m == mb ? 0 : m == mi ? 1 : 2});
            i = m.end();
        }
        out.append(plain);
        for (int[] sp : spans) {
            Object o = sp[2] == 0 ? new StyleSpan(Typeface.BOLD) : sp[2] == 1 ? new StyleSpan(Typeface.ITALIC) : new TypefaceSpan("monospace");
            out.setSpan(o, base + sp[0], base + sp[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }
}
