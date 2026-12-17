package com.snjackson.callvars;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 4.4.29: where the user's fal.ai API key lives (plain Java, unit tested).
 *
 * Its home is the encrypted store under "fal_key" (Settings > World, or FAL_KEY= in Paste / import keys). Before 4.4.29
 * the app had no fal slot, so a fal key the user already gave the app can sit somewhere else; find() also looks, in order:
 *  1. the encrypted store under other fal names (fal_api_key, fal_ai_key, ...);
 *  2. plain settings under those names (Paste / import keys put an unrecognised FAL_KEY=... line there as "fal_key");
 *  3. any other saved secret whose name has "fal" as a word in it (fal_token, my_fal_key, falai_api_key);
 *  4. the Seed-World key field, only when the value there has a fal key's shape ("uuid:secret"; Ark keys don't).
 * The key itself is only returned to the caller that makes fal's requests; where it was found is safe to show.
 */
final class FalKey {
    static final String SLOT = "fal_key";
    static final List<String> NAMES = Arrays.asList("fal_key", "fal_api_key", "fal_ai_key", "falai_key", "falai_api_key", "fal_ai_api_key", "fal_token", "fal");

    /** A found key: the value and where it was ("encrypted fal_key", "settings fal_key", "Seed-World key field"). */
    static final class Found {
        final String value, where;
        final boolean inSlot;   // already in the encrypted "fal_key" slot

        Found(String value, String where, boolean inSlot) {
            this.value = value;
            this.where = where;
            this.inSlot = inSlot;
        }
    }

    private FalKey() {}

    /** secure / plain: name -> value of every string setting (null maps are treated as empty). seedKey: the Seed-World field. */
    static Found find(Map<String, ?> secure, Map<String, ?> plain, String seedKey) {
        Map<String, ?> s = secure == null ? new TreeMap<String, Object>() : secure, p = plain == null ? new TreeMap<String, Object>() : plain;
        for (String n : NAMES) { String v = val(s.get(n)); if (!v.isEmpty()) return new Found(v, "encrypted " + n, n.equals(SLOT)); }
        for (String n : NAMES) { String v = val(p.get(n)); if (!v.isEmpty()) return new Found(v, "settings " + n, false); }
        Found f = scan(s, "encrypted ");
        if (f != null) return f;
        f = scan(p, "settings ");
        if (f != null) return f;
        String sk = val(seedKey);
        if (FalWorldApi.looksLikeFalKey(sk)) return new Found(sk, "Seed-World key field", false);
        return null;
    }

    private static Found scan(Map<String, ?> m, String label) {
        for (Map.Entry<String, ?> e : new TreeMap<>(m).entrySet()) {
            String k = e.getKey() == null ? "" : e.getKey().toLowerCase(Locale.ROOT);
            if (k.startsWith("__") || !isFalName(k)) continue;
            String v = val(e.getValue());
            if (!v.isEmpty() && !v.contains(" ")) return new Found(v, label + e.getKey(), false);
        }
        return null;
    }

    /** "fal" as its own word in a secret-looking name (fal_key, my_fal_token, falai_key), not "fallback" or "false". */
    static boolean isFalName(String name) {
        String k = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (!k.matches(".*(key|token|secret|cred).*")) return false;
        return k.matches("(^|.*[_.\\-])(fal|falai|fal_ai)([_.\\-].*|$)");
    }

    private static String val(Object o) { return o instanceof String ? ((String) o).trim() : ""; }

    /** Last 4 characters for display ("…a1b2"); never the key. */
    static String masked(String key) {
        String k = key == null ? "" : key.trim();
        return k.length() < 8 ? "set" : "\u2026" + k.substring(k.length() - 4);
    }
}
