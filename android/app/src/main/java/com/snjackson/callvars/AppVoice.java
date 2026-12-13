package com.snjackson.callvars;

import android.content.Context;
import android.content.SharedPreferences;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 4.4.8: one male voice for every line the app speaks. CallVars is a man. Every TextToSpeech in the app (calls, typed
 * chat, errors, guides, glasses, studio voiceovers) is made here, on the same engine, and gets the same male voice:
 * the one picked in Settings if it is a male phone voice, otherwise the best male voice the engine has installed
 * for the phone's language (saved as "phone_voice" so it never changes between launches). If the engine has no
 * male voice at all, the default voice is used at a lower pitch so it still sounds male.
 */
final class AppVoice {
    static final String GOOGLE_TTS = "com.google.android.tts";
    static final String PREF_PHONE_VOICE = "phone_voice";
    /** Pitch used only when the engine has no male voice. */
    static final float FALLBACK_PITCH = 0.78f;
    /** Google TTS voice-name codes for male / female voices ("en-us-x-iom-local" is male). */
    static final String[] MALE_CODES = {"-iol-", "-iom-", "-tpd-", "-gbb-", "-gbd-", "-rjs-", "-aub-", "-aud-", "-ene-", "-end-"};
    static final String[] FEMALE_CODES = {"-sfg-", "-iob-", "-iog-", "-tpc-", "-tpf-", "-gba-", "-gbc-", "-gbg-", "-fis-", "-aua-",
            "-auc-", "-ena-", "-enc-"};

    private AppVoice() {}

    private static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("callvars", Context.MODE_PRIVATE); }

    /** The engine every TextToSpeech in the app uses (Google's when installed, so voice names match everywhere). */
    static String engine(Context c) {
        try { c.getPackageManager().getPackageInfo(GOOGLE_TTS, 0); return GOOGLE_TTS; } catch (Exception e) { return null; }
    }

    /** Makes a TextToSpeech on the app's engine. Call {@link #apply} in the init listener once it succeeds. */
    static TextToSpeech create(Context c, TextToSpeech.OnInitListener l) {
        String e = engine(c);
        return e == null ? new TextToSpeech(c, l) : new TextToSpeech(c, l, e);
    }

    /** "Male", "Female" or "Voice" from an engine voice name. */
    static String gender(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        for (String c : MALE_CODES) if (n.contains(c)) return "Male";
        for (String c : FEMALE_CODES) if (n.contains(c)) return "Female";
        if (n.contains("female") || n.contains("woman")) return "Female";
        if (n.contains("male") || n.contains("#male")) return "Male";
        return "Voice";
    }

    static boolean isMale(Voice v) {
        if (v == null) return false;
        if ("Male".equals(gender(v.getName()))) return true;
        try { for (String f : v.getFeatures()) if (f != null && f.toLowerCase(Locale.ROOT).contains("male") && !f.toLowerCase(Locale.ROOT).contains("female")) return true; }
        catch (Exception ignored) { }
        return false;
    }

    private static boolean installed(Voice v) {
        try { return v.getFeatures() == null || !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED); }
        catch (Exception e) { return true; }
    }

    /** Male voices for the phone's language, best first (same country, works offline). */
    static List<Voice> maleVoices(TextToSpeech tts) {
        List<Voice> out = new ArrayList<>();
        Locale want = Locale.getDefault();
        try {
            for (Voice v : tts.getVoices()) {
                if (v.getLocale() == null || !v.getLocale().getLanguage().equals(want.getLanguage())) continue;
                if (!installed(v) || !isMale(v)) continue;
                out.add(v);
            }
        } catch (Exception ignored) { }
        out.sort((a, b) -> score(b, want) - score(a, want));
        return out;
    }

    private static int score(Voice v, Locale want) {
        int s = 0;
        if (want.getCountry().equalsIgnoreCase(v.getLocale().getCountry())) s += 4;
        else if ("US".equalsIgnoreCase(v.getLocale().getCountry())) s += 1;
        try { if (!v.isNetworkConnectionRequired()) s += 2; } catch (Exception ignored) { }
        s += Math.max(0, v.getQuality() / 100);
        return s;
    }

    /** Strips Settings' label ("Male · en-us-x-iom-local") to the engine name. */
    static String bareName(String label) {
        if (label == null) return "";
        int dot = label.indexOf(" \u00B7 ");
        return dot >= 0 ? label.substring(dot + 3) : label;
    }

    /**
     * Sets the app's one male voice on tts (language first, since setLanguage resets the voice). Returns the voice used,
     * or null when the engine has no male voice (then the pitch is lowered instead).
     */
    static Voice apply(Context c, TextToSpeech tts) { return apply(c, tts, null); }

    /** Same, preferring preferredLabel (a Settings voice label being tried before it is saved) when it is male. */
    static Voice apply(Context c, TextToSpeech tts, String preferredLabel) {
        if (tts == null) return null;
        try { tts.setLanguage(Locale.getDefault()); } catch (Exception ignored) { }
        Voice v = pick(c, tts, preferredLabel);
        try {
            if (v != null) { tts.setVoice(v); tts.setPitch(1.0f); }
            else tts.setPitch(FALLBACK_PITCH);
        } catch (Exception ignored) { }
        return v;
    }

    /** The male voice to use: Settings' choice when it is a male phone voice, then the saved one, then the best installed. */
    static Voice pick(Context c, TextToSpeech tts, String preferredLabel) {
        SharedPreferences p = prefs(c);
        List<Voice> males = maleVoices(tts);
        String tryNow = bareName(preferredLabel);
        String chosen = bareName(p.getString("voice", ""));
        String saved = p.getString(PREF_PHONE_VOICE, "");
        for (String want : new String[]{tryNow, chosen, saved}) {
            if (want == null || want.isEmpty()) continue;
            for (Voice v : males) if (v.getName().equals(want)) { remember(p, v); return v; }
        }
        if (males.isEmpty()) return null;
        remember(p, males.get(0));
        return males.get(0);
    }

    private static void remember(SharedPreferences p, Voice v) {
        if (!v.getName().equals(p.getString(PREF_PHONE_VOICE, ""))) p.edit().putString(PREF_PHONE_VOICE, v.getName()).apply();
    }

    /**
     * Run once at start: a saved female voice (phone or AI) or an empty choice from before 4.4.8 is cleared, so the
     * automatic male voice is used; the name "Emma" (the old default) becomes "CallVars".
     */
    static void migrate(Context c) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit();
        String voice = p.getString("voice", "");
        String low = voice.toLowerCase(Locale.ROOT);
        if (low.startsWith("female") || low.contains("(female") || "Female".equals(gender(bareName(voice)))) e.putString("voice", "");
        String name = p.getString("name", "");
        if (name.isEmpty() || "Emma".equals(name)) e.putString("name", DEFAULT_NAME);
        e.apply();
    }

    static final String DEFAULT_NAME = "CallVars";
}
