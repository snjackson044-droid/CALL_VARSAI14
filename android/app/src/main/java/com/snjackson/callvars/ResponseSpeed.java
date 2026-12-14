package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

/**
 * 3.9 Response speed: how quickly he answers on calls (and after the wake word). Presets Fast / Balanced / Thorough set
 * the silence wait, how long his spoken replies are and which model answers; the user can then fine-tune the silence wait,
 * streaming (speak the first sentence while the rest is still coming), interrupting him by talking, and speaking speed.
 * Values live in the app settings and are mirrored in static fields so the audio loop can read them every frame.
 */
final class ResponseSpeed {
    static final String FAST = "fast", BALANCED = "balanced", THOROUGH = "thorough", CUSTOM = "custom";
    /**
     * Silence wait limits (ms). 3.8 always waited 650 ms. 4.4.16: "Wait after you stop talking" runs 3.00 s to 10.00 s in
     * 0.25 s steps (default 3.00 s) and is the one end-of-turn wait everywhere (calls, the wake-word conversation, a direct
     * question while live). No preset or Reply speed setting shortens it.
     */
    static final int MIN_SILENCE = 3000, MAX_SILENCE = 10000, SILENCE_STEP = 250, DEFAULT_SILENCE = 3000;
    static final String DEFAULT_FAST_MODEL = "gpt-4.1-nano";

    static volatile String preset = BALANCED;
    static volatile int silenceMs = DEFAULT_SILENCE;   // 4.4.16: 3.00 s (4.4.4: 800 ms, before that 500)
    static volatile int maxSentences = 3;
    static volatile boolean stream = true;
    static volatile boolean bargeIn = true;
    static volatile float rate = 1.0f;
    static volatile String fastModel = DEFAULT_FAST_MODEL;
    static volatile String thoroughModel = "";
    /** Set when the fast model failed (wrong name for this AI service): fall back to the main model for this session. */
    static volatile boolean fastModelBroken;

    /**
     * 4.4.15 Reply speed: Fast (default) answers quickly once the wait after you stop talking is over (4.4.16: it no longer
     * shortens that wait; FAST_ENDPOINT_MS is only the room ear's pause between people): a quick no-tools answer for simple questions, speaking
     * from the first clause, his voice streamed as it is made, and a short "One sec." in his voice when a reply needs
     * longer (tools, a web lookup). Normal is how 4.4.14 answered.
     */
    static volatile boolean replyFast = true;
    static final int FAST_ENDPOINT_MS = 650, FAST_SHORT_GRACE_MS = 450, NORMAL_SHORT_GRACE_MS = 700;

    private ResponseSpeed() {}

    static void load(SharedPreferences p) {
        migrate444(p);
        migrate4416(p);
        preset = p.getString("speed_preset", BALANCED);
        silenceMs = snap(p.getInt("speed_silence_ms", DEFAULT_SILENCE));
        maxSentences = p.getInt("speed_max_sentences", defaultSentences(preset));
        stream = p.getBoolean("speed_stream", true);
        bargeIn = p.getBoolean("speed_barge_in", true);
        rate = p.getFloat("rate", 1.0f);
        fastModel = p.getString("speed_fast_model", DEFAULT_FAST_MODEL).trim();
        thoroughModel = p.getString("speed_thorough_model", "").trim();
        replyFast = !"normal".equals(p.getString("reply_speed", "fast"));
    }

    /**
     * The silence that ends a turn spoken to him directly: the "Wait after you stop talking" value, exactly. 4.4.16: Reply
     * speed Fast and the presets no longer shorten it (4.4.15 cut it to 0.65 s), and it is never below 3.00 s.
     */
    static int endpointMs() { return snap(silenceMs); }

    /** 4.4.16: into 3.00..10.00 s on the 0.25 s grid. */
    static int snap(int ms) {
        int v = clamp(ms, MIN_SILENCE, MAX_SILENCE);
        return MIN_SILENCE + Math.round((v - MIN_SILENCE) / (float) SILENCE_STEP) * SILENCE_STEP;
    }

    private static final String MIGRATED_4416 = "speed_silence_migrated_4416";

    /** 4.4.16, once: a saved wait below 3.00 s (every 4.4.15 value was 0.30..2.00 s) is saved as 3.00 s. */
    private static void migrate4416(SharedPreferences p) {
        if (p.getBoolean(MIGRATED_4416, false)) return;
        SharedPreferences.Editor e = p.edit().putBoolean(MIGRATED_4416, true);
        if (p.contains("speed_silence_ms") && p.getInt("speed_silence_ms", DEFAULT_SILENCE) < MIN_SILENCE)
            e.putInt("speed_silence_ms", MIN_SILENCE);
        e.apply();
    }

    /** 4.4.15: how much longer a very short fragment ("so", "and the") waits for the rest of the sentence. */
    static int shortGraceMs() { return replyFast ? FAST_SHORT_GRACE_MS : NORMAL_SHORT_GRACE_MS; }

    /**
     * 4.4.4: 500 ms (Balanced) and 350 ms (Fast) ended his turn at ordinary mid-sentence pauses, so one sentence went out
     * as two or three fragments, each transcribed on its own (often badly) and answered out of context. 800 / 550 ms let a
     * normal breath or "um" pass; the short-fragment grace in TurnTaker covers the rest.
     */
    static int defaultSilence(String preset) {
        switch (preset) {
            case FAST: return 550;
            case THOROUGH: return 900;
            default: return 800;
        }
    }

    /** 4.4.4: the old defaults, for the one-time move to the new ones. */
    private static final int OLD_FAST_SILENCE = 350, OLD_BALANCED_SILENCE = 500;
    private static final String MIGRATED_444 = "speed_silence_migrated_444";

    /**
     * 4.4.4: once, moves a saved silence wait to the new default, but only when it is exactly the old default of its
     * preset (the user never touched the slider; moving the slider switches the preset to Custom). Custom values stay.
     */
    private static void migrate444(SharedPreferences p) {
        if (p.getBoolean(MIGRATED_444, false)) return;
        SharedPreferences.Editor e = p.edit().putBoolean(MIGRATED_444, true);
        if (p.contains("speed_silence_ms")) {
            String pr = p.getString("speed_preset", BALANCED);
            int saved = p.getInt("speed_silence_ms", -1);
            if (BALANCED.equals(pr) && saved == OLD_BALANCED_SILENCE) e.putInt("speed_silence_ms", defaultSilence(BALANCED));
            else if (FAST.equals(pr) && saved == OLD_FAST_SILENCE) e.putInt("speed_silence_ms", defaultSilence(FAST));
        }
        e.apply();
    }

    static int defaultSentences(String preset) {
        switch (preset) {
            case FAST: return 2;
            case THOROUGH: return 0;   // no limit beyond his usual short turns
            default: return 3;
        }
    }

    /**
     * Applies a preset: reply length and (through chatModel) the model. Streaming stays as the user set it. 4.4.16: the
     * wait after you stop talking is the user's own setting and a preset no longer changes it.
     */
    static void applyPreset(SharedPreferences p, String which) {
        p.edit().putString("speed_preset", which)
                .putInt("speed_max_sentences", defaultSentences(which)).apply();
        load(p);
    }

    static String label() {
        switch (preset) {
            case FAST: return "Fast";
            case THOROUGH: return "Thorough";
            case CUSTOM: return "Custom";
            default: return "Balanced";
        }
    }

    /** The model a conversation turn uses. Fast uses the small model on OpenAI (or the one the user typed); Thorough the one they chose. */
    static String chatModel(AiClient ai) {
        if (ai.gemini()) return ai.model;   // 4.3: the speed models are OpenAI names; Gemini uses its own model
        if (FAST.equals(preset) && !fastModelBroken && !fastModel.isEmpty()) {
            boolean openai = ai.chatUrl != null && ai.chatUrl.contains("api.openai.com");
            if (openai || !DEFAULT_FAST_MODEL.equals(fastModel)) return fastModel;
        }
        if (THOROUGH.equals(preset) && !thoroughModel.isEmpty()) return thoroughModel;
        return ai.model;
    }

    /** Added to his instructions on each conversation turn. */
    static String promptNote() {
        int n = maxSentences;
        if (n <= 0) return " Spoken replies can run longer when the question needs it, but stay conversational.";
        return " Response speed is " + label() + ": keep each spoken reply to at most " + n + (n == 1 ? " sentence" : " short sentences")
                + ", and put the answer in the first sentence. (Code in show_code and other tool arguments aren't limited.)";
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    // ---------- UI: the same controls in Settings and on the call screen ----------

    /** Builds the Response speed controls into form. Changes save at once; onChange runs after each one (may be null). */
    static void section(Activity a, LinearLayout form, SharedPreferences p, Runnable onChange) {
        load(p);
        Ui.header(form, "Reply speed");
        Ui.note(form, "He waits the time you set below under \u201CWait after you stop talking\u201D, then starts answering. Fast: once "
                + "that wait is over he starts answering quickly (a short \u201COne sec.\u201D in his voice when he needs to look something "
                + "up). Normal: he answers the way earlier versions did.");
        TextView replyNow = Ui.note(form, "");
        Button rFast = Ui.pill(a, "Fast", 0xFF34C759), rNormal = Ui.pill(a, "Normal", 0xFF2D7FF9);
        form.addView(Ui.buttonRow(a, rFast, rNormal));
        Runnable showReply = () -> replyNow.setText("Reply speed now: " + (replyFast ? "Fast" : "Normal"));
        rFast.setOnClickListener(v -> { p.edit().putString("reply_speed", "fast").apply(); load(p); showReply.run(); if (onChange != null) onChange.run(); });
        rNormal.setOnClickListener(v -> { p.edit().putString("reply_speed", "normal").apply(); load(p); showReply.run(); if (onChange != null) onChange.run(); });
        showReply.run();

        Ui.header(form, "Response speed");
        Ui.note(form, "How he answers on calls and after the wake word. Fast keeps replies to two sentences and uses a smaller, "
                + "quicker model; Thorough lets him say more. The wait after you stop talking (3 to 10 seconds) is yours to set "
                + "and no preset changes it.");
        TextView now = Ui.note(form, "");
        Button fast = Ui.pill(a, "Fast", 0xFF34C759), bal = Ui.pill(a, "Balanced", 0xFF2D7FF9), thor = Ui.pill(a, "Thorough", 0xFF8E5CF6);
        form.addView(Ui.buttonRow(a, fast, bal, thor));

        TextView silenceLabel = Ui.label(a, "", 14, 0xFF222222);
        form.addView(silenceLabel);
        SeekBar silence = new SeekBar(a);
        silence.setMax((MAX_SILENCE - MIN_SILENCE) / SILENCE_STEP);   // 4.4.16: 3.00 to 10.00 s, 0.25 s steps
        form.addView(silence);

        TextView rateLabel = Ui.label(a, "", 14, 0xFF222222);
        form.addView(rateLabel);
        SeekBar rateBar = new SeekBar(a);
        rateBar.setMax(15);   // 0.5x to 2.0x
        form.addView(rateBar);

        Switch streamSw = toggle(form, "Start talking at his first sentence (don't wait for the whole reply)", stream);
        Switch bargeSw = toggle(form, "Interrupt him by talking (he stops when you speak)", bargeIn);
        Ui.note(form, "With interrupting off, he finishes what he's saying and ignores the microphone until he's done. "
                + "On the loudspeaker, interrupting takes a clearly louder voice so his own voice can't cut him off; with a "
                + "headset it works at a normal volume.");   // 4.4.4

        Runnable[] show = new Runnable[1];
        show[0] = () -> {
            load(p);
            silence.setProgress((endpointMs() - MIN_SILENCE) / SILENCE_STEP);
            silenceLabel.setText(String.format(Locale.US, "Wait after you stop talking: %.2f s", endpointMs() / 1000f));
            rateBar.setProgress(Math.round(rate * 10) - 5);
            rateLabel.setText(String.format(Locale.US, "Speaking speed: %.1fx", rate));
            String m = FAST.equals(preset) ? "a quicker model (" + fastModel + ")" : THOROUGH.equals(preset) && !thoroughModel.isEmpty()
                    ? thoroughModel : "your main model";
            now.setText("Now: " + label() + " · " + (maxSentences <= 0 ? "longer replies allowed" : "up to " + maxSentences + " sentences")
                    + " · " + m);
            if (onChange != null) onChange.run();
        };
        fast.setOnClickListener(v -> { applyPreset(p, FAST); show[0].run(); });
        bal.setOnClickListener(v -> { applyPreset(p, BALANCED); show[0].run(); });
        thor.setOnClickListener(v -> { applyPreset(p, THOROUGH); show[0].run(); });
        silence.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                if (user) silenceLabel.setText(String.format(Locale.US, "Wait after you stop talking: %.2f s", (MIN_SILENCE + v * SILENCE_STEP) / 1000f));
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {
                // 4.4.16: the wait is its own setting; moving it no longer switches the preset to Custom (model / length stay)
                p.edit().putInt("speed_silence_ms", MIN_SILENCE + s.getProgress() * SILENCE_STEP).apply();
                show[0].run();
            }
        });
        rateBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                if (user) rateLabel.setText(String.format(Locale.US, "Speaking speed: %.1fx", (v + 5) / 10f));
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {
                p.edit().putFloat("rate", (s.getProgress() + 5) / 10f).apply();
                show[0].run();
            }
        });
        streamSw.setOnCheckedChangeListener((b, on) -> { p.edit().putBoolean("speed_stream", on).apply(); show[0].run(); });
        bargeSw.setOnCheckedChangeListener((b, on) -> { p.edit().putBoolean("speed_barge_in", on).apply(); show[0].run(); });
        show[0].run();
    }

    /** Settings only: which models the presets use. Returns what Save should do. */
    static Runnable modelFields(LinearLayout form, SharedPreferences p) {
        EditText fastM = Ui.field(form, "Fast model (OpenAI: gpt-4.1-nano; with another AI service, type one of its quick models)",
                p.getString("speed_fast_model", DEFAULT_FAST_MODEL), false);
        EditText thorM = Ui.field(form, "Thorough model (empty = your main model)", p.getString("speed_thorough_model", ""), false);
        return () -> {
            String f = fastM.getText().toString().trim();
            p.edit().putString("speed_fast_model", f.isEmpty() ? DEFAULT_FAST_MODEL : f)
                    .putString("speed_thorough_model", thorM.getText().toString().trim()).apply();
            fastModelBroken = false;
            load(p);
        };
    }

    /** The quick panel from the call screen's speed button. */
    static void quickDialog(Activity a, SharedPreferences p, Runnable onChange) {
        LinearLayout form = new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Ui.dp(a, 20), 0, Ui.dp(a, 20), Ui.dp(a, 8));
        section(a, form, p, onChange);
        ScrollView sv = new ScrollView(a);
        sv.addView(form);
        new AlertDialog.Builder(a).setView(sv).setPositiveButton("Done", null).show();
    }

    private static Switch toggle(LinearLayout form, String label, boolean on) {
        Switch s = new Switch(form.getContext());
        s.setText(label);
        s.setTextSize(14);
        s.setChecked(on);
        s.setPadding(0, Ui.dp(form.getContext(), 6), 0, Ui.dp(form.getContext(), 6));
        form.addView(s);
        return s;
    }
}
