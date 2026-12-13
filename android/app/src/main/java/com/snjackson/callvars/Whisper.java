package com.snjackson.callvars;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 4.2 Whisper boost: makes a whisper loud enough to hear and understand, on the phone, before turn-taking,
 * the wake phrase, or transcription see it. A rumble filter, then a gain that rises fast for quiet speech
 * (up to +30 dB) but stays low on silence so room hiss isn't pumped up, then a soft limiter so nothing clips.
 * Also notices when you whispered, so he can answer softly ("Whisper back").
 */
final class Whisper {
    static final String PREF = "whisper_boost", PREF_BACK = "whisper_back";
    static final double WHISPER_DB = -50.0;   // 4.2.2: was -42, which caught normal speech on quiet mics      // speech under this (before the boost) counts as a whisper

    static boolean on(Context c) { migrate(c); return prefs(c).getBoolean(PREF, false); }
    static boolean back(Context c) { migrate(c); return prefs(c).getBoolean(PREF_BACK, false); }

    /**
     * 4.2.2: Whisper boost and Whisper back start off. With them on, room noise was boosted into fake "speech"
     * (he answered things you never said) and normal speech on quiet mics counted as a whisper, so he
     * replied at 40% volume. Turns both off once on update; you can turn them back on in Always listening.
     */
    private static void migrate(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean("whisper_422", false)) return;
        p.edit().putBoolean(PREF, false).putBoolean(PREF_BACK, false).putBoolean("whisper_422", true).apply();
    }
    static void set(Context c, String key, boolean v) { prefs(c).edit().putBoolean(key, v).apply(); }
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("callvars", Context.MODE_PRIVATE); }

    private final boolean enabled;
    private double hpPrevIn, hpPrevOut;
    private double gainDb = 0, noiseDb = -70, rawDb = -90;
    private double uttSum; private int uttFrames;

    Whisper(boolean enabled) { this.enabled = enabled; }

    /** Level of the last frame before the boost, in dBFS. */
    double rawDb() { return rawDb; }

    /** Cleans and boosts n samples in place. */
    void process(short[] s, int n) {
        if (n <= 0) return;
        double sum = 0;
        // 1) ~100 Hz high-pass: removes handling noise and hum that would eat the gain.
        double a = 0.96;
        double[] x = new double[n];
        for (int i = 0; i < n; i++) {
            double in = s[i];
            double out = a * (hpPrevOut + in - hpPrevIn);
            hpPrevIn = in; hpPrevOut = out;
            x[i] = out;
            sum += out * out;
        }
        double rms = Math.sqrt(sum / n) / 32768.0;
        rawDb = 20 * Math.log10(rms + 1e-9);
        if (!enabled) { for (int i = 0; i < n; i++) s[i] = (short) Math.max(-32768, Math.min(32767, x[i])); return; }

        // 2) noise floor: falls fast, rises slowly.
        if (rawDb < noiseDb) noiseDb = noiseDb * 0.6 + rawDb * 0.4; else noiseDb += 0.01;
        if (noiseDb < -90) noiseDb = -90;

        // 3) gain: aim speech at -20 dBFS; near the noise floor, back off so silence stays quiet.
        boolean voice = rawDb > noiseDb + 9;   // 4.2.2: was +4, which boosted room noise
        double want = voice ? Math.min(20, Math.max(0, -20 - rawDb)) : Math.min(6, Math.max(0, -50 - rawDb));
        gainDb += (want - gainDb) * (want > gainDb ? 0.35 : 0.05);   // quick attack, slow release
        double g = Math.pow(10, gainDb / 20);

        // 4) soft limiter.
        for (int i = 0; i < n; i++) {
            double v = x[i] * g / 32768.0;
            v = Math.tanh(v * 1.2) / Math.tanh(1.2);
            s[i] = (short) Math.max(-32768, Math.min(32767, v * 32767));
        }
    }

    /** Turn bookkeeping: call per frame while the user talks. */
    void noteSpeech() { uttSum += rawDb; uttFrames++; }
    void resetUtterance() { uttSum = 0; uttFrames = 0; }
    /** True when the last utterance was whispered (quiet before the boost). */
    boolean wasWhisper() { return uttFrames > 5 && uttSum / uttFrames < WHISPER_DB; }

    /** TurnTaker tuned for quiet speech when the boost is on. */
    static void tune(TurnTaker t, boolean whisper) {
        if (!whisper) return;
        t.speechAboveNoiseDb = 7;    // 4.4.1: the defaults are now 9 / -62, so the whisper tuning goes further
        t.minSpeechDb = -66;
    }
}
