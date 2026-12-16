package com.snjackson.callvars;

import android.app.Activity;
import android.content.SharedPreferences;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * 4.4.18 Settings card "Face & reactions" (4.4.19: Real look, the default; 4.4.20: new Real face, the 4.4.19 one is Real 2): the animated face (on or off, which look, where it shows), the little sounds
 * he makes while you talk (Off / Light / Normal), interrupting him on the loudspeaker, and getting his answer ready while
 * you are still talking. Saves as you change it, like Reply speed. None of these change "Wait after you stop talking".
 */
final class FaceSettings {
    private FaceSettings() { }

    /** Saved by index, so new looks go on the end. 4.4.19: index 3 was the first lifelike face; 4.4.20 calls it "Real 2" and
     *  adds the new lifelike face (index 4) as "Real". Both are AI-generated faces of fictional men, not real people. */
    static final String[] LOOKS = {"Classic", "Warm", "Robot", "Real 2", "Real"};
    static final int REAL2 = 3, REAL = 4;
    /** The order the look buttons are shown in. */
    private static final int[] LOOK_ORDER = {REAL, REAL2, 0, 1, 2};
    static final String[] REACTION_LEVELS = {"Off", "Light", "Normal"};
    static final int OFF = 0, LIGHT = 1, NORMAL = 2;

    /** The animated face is on (Face screen, call bubble, stream option). */
    static volatile boolean on = true;
    static volatile int look = REAL;
    /** Show the face as a small bubble on the call screen during a conversation (wake word or Call). */
    static volatile boolean inCalls = true;
    /** Live Studio uses the animated face as his picture instead of the 3D character / your video. */
    static volatile boolean onStream = false;
    /** Little spoken reactions while you talk: OFF, LIGHT (default), NORMAL. */
    static volatile int reactions = LIGHT;
    /** Talking over him on the phone's loudspeaker turns him down and then stops him (headsets always can). */
    static volatile boolean speakerBargeIn = false;
    /** While you're still talking, write down what you said so far and get a short answer ready. */
    static volatile boolean early = true;
    /** 4.4.25: FaceMode.LAYERED (the look above) or FaceMode.SIMLI (Realistic, with a Simli key; layered as the fallback). */
    static volatile int faceMode = FaceMode.LAYERED;
    /** 4.4.25 Hologram mode: black screen, no buttons, face only (Face screen). */
    static volatile boolean holo = false;
    /** 4.4.25: flip the face left-right in hologram mode. */
    static volatile boolean holoMirror = false;
    /** 4.4.25: the Face screen is showing hologram mode right now (faces draw on pure black). */
    static volatile boolean holoActive = false;

    static void load(SharedPreferences p) {
        on = p.getBoolean("face2_on", true);
        // 4.4.20: the new Real face becomes the look once, on the first start of this version (whatever was picked before,
        // including the 4.4.19 face, now Real 2); a look picked after that is kept.
        if (!p.getBoolean("face2_real_warm_default", false)) {
            p.edit().putInt("face2_look", REAL).putBoolean("face2_real_default", true).putBoolean("face2_real_warm_default", true).apply();
        }
        look = Math.max(0, Math.min(LOOKS.length - 1, p.getInt("face2_look", REAL)));
        inCalls = p.getBoolean("face2_in_calls", true);
        onStream = p.getBoolean("face2_on_stream", false);
        // The old on/off switch for "little reactions" (before 4.4.18) carries over: off stays off.
        int def = p.getBoolean("backchannels", true) ? LIGHT : OFF;
        reactions = Math.max(OFF, Math.min(NORMAL, p.getInt("face2_reactions", def)));
        speakerBargeIn = p.getBoolean("face2_speaker_barge", false);
        early = p.getBoolean("face2_early", true);
        faceMode = FaceMode.clampMode(p.getInt("face_mode", FaceMode.LAYERED));
        holo = p.getBoolean("face_holo", false);
        holoMirror = p.getBoolean("face_holo_mirror", false);
    }

    /** The photoreal face is his picture on the stream: the AI label must show. */
    static boolean realOnStream() { return on && onStream && isReal(look); }

    /** One of the lifelike (photo) looks: Real or Real 2. */
    static boolean isReal(int l) { return l == REAL || l == REAL2; }

    static void section(Activity a, LinearLayout form, SharedPreferences p, Runnable onChange) {
        load(p);
        Ui.header(form, "Face & reactions");
        Ui.note(form, "An animated face that listens while you talk: it blinks, nods at your pauses, raises its eyebrows at a "
                + "question, looks away while he thinks and moves its mouth with his voice. Real (the default) and Real 2 are lifelike "
                + "faces: they move the head, smile, laugh, look concerned or surprised from the words, and shape the mouth to what he "
                + "says. They're AI-generated faces, not real people. Classic, Warm and Robot are drawn characters. It's a rough "
                + "imitation of how people react, not human timing.");

        Switch faceSw = toggle(form, "Show the animated face", on);
        TextView lookNow = Ui.note(form, "");
        Button[] lookBtns = new Button[LOOKS.length];
        for (int j = 0; j < LOOK_ORDER.length; j++) {
            int i = LOOK_ORDER[j];
            lookBtns[j] = Ui.pill(a, LOOKS[i], i == REAL ? 0xFF34C759 : i == REAL2 ? 0xFF30B0C7 : i == 2 ? 0xFF5856D6 : i == 1 ? 0xFFFF9500 : 0xFF2D7FF9);
        }
        form.addView(Ui.buttonRow(a, lookBtns));
        Switch callSw = toggle(form, "Small face on the call screen when my own photo or video is the main face", inCalls);
        Switch streamSw = toggle(form, "Use the animated face as his picture in Live Studio", onStream);
        Ui.note(form, "With Real or Real 2 on a stream, the \u201CAI co-host\u201D label always shows, so viewers know it's an AI face.");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Open the Face screen", 0xFF34C759, v -> FaceScreen.openCurrent())));

        TextView reactNow = Ui.note(form, "");
        Button[] reactBtns = new Button[REACTION_LEVELS.length];
        for (int i = 0; i < REACTION_LEVELS.length; i++) reactBtns[i] = Ui.pill(a, REACTION_LEVELS[i], i == 0 ? 0xFF8E8E93 : i == 1 ? 0xFF34C759 : 0xFF2D7FF9);
        form.addView(Ui.buttonRow(a, reactBtns));
        Ui.note(form, "Little sounds like \u201Cmm-hm\u201D or \u201Cright\u201D, said softly in his voice in a short pause while you're "
                + "still talking. Light: now and then, at least 8 seconds apart. Normal: a bit more often, at least 6 seconds apart. "
                + "Never while you're saying words, and not while you're live on a stream. They're made once and kept on the phone, "
                + "and he never hears them as you talking.");

        Switch bargeSw = toggle(form, "Let me interrupt him on the loudspeaker too", speakerBargeIn);
        Ui.note(form, "With a headset he turns down and stops as soon as you start talking over him. On the loudspeaker his own "
                + "voice can reach the mic, so this is off unless you turn it on: then he turns down first and stops if you keep "
                + "talking. In a loud room he may stop by mistake. \u201CInterrupt him by talking\u201D under Response speed turns "
                + "interrupting off everywhere.");

        Switch earlySw = toggle(form, "Get his answer ready while I'm still talking", early);
        Ui.note(form, "When you pause mid-sentence, he writes down what you've said so far and, for simple questions, gets a short "
                + "answer ready. He still waits the full \u201CWait after you stop talking\u201D time before he says anything, and "
                + "throws the draft away if you keep going. Uses a little more of your AI allowance.");

        // ---- 4.4.25 Settings > Face: Realistic (Simli) and Hologram ----
        Ui.header(form, "Face (realistic & hologram)");
        TextView modeNow = Ui.note(form, "");
        Button[] modeBtns = new Button[FaceMode.NAMES.length];
        for (int i = 0; i < FaceMode.NAMES.length; i++) modeBtns[i] = Ui.pill(a, FaceMode.NAMES[i], i == FaceMode.SIMLI ? 0xFFAF52DE : 0xFF34C759);
        form.addView(Ui.buttonRow(a, modeBtns));
        Ui.note(form, "Realistic (Simli) turns his own voice into a lip-synced, lifelike video face (simli.com). His voice and "
                + "brain stay the same; only the face changes. It needs a Simli API key (app.simli.com > API key). Simli's free "
                + "tier is 50 minutes a month; the face only connects while you're talking with him, on the Face screen or in "
                + "hologram mode, and closes 30 seconds after. With no key, or if Simli doesn't answer, the layered face shows "
                + "instead with a short note.");
        EditText key = Ui.field(form, "Simli API key", p.getString("simli_key", ""), true);
        EditText faceId = Ui.field(form, "Face ID (Simli face; blank = Fred)", p.getString("simli_face_id", FaceMode.DEFAULT_FACE_ID), false);
        Button[] presetBtns = new Button[FaceMode.MALE_PRESETS.length];
        for (int i = 0; i < presetBtns.length; i++) {
            String id = FaceMode.MALE_PRESETS[i][1];
            presetBtns[i] = Ui.pill(a, FaceMode.MALE_PRESETS[i][0], 0xFF8E8E93, v -> faceId.setText(id));
        }
        form.addView(Ui.buttonRow(a, presetBtns));
        Ui.note(form, "Fred is the default (one of Simli's preset men). Paste any Simli face ID, including one you made from a photo at app.simli.com.");

        Switch holoSw = toggle(form, "Hologram mode", holo);
        Switch mirrorSw = toggle(form, "Mirror the face (flip left-right)", holoMirror);
        Ui.note(form, "For holographic displays, where black shows as clear: the Face screen goes pure black with every button "
                + "and caption hidden, his face centred at full brightness, and the screen stays on. Long-press or press Back to "
                + "leave it. Mirror flips him for displays that reflect the picture. Works with the realistic and the layered "
                + "face. There's also a Holo button on the Face screen.");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Start hologram now", 0xFF000000, v -> {
            p.edit().putBoolean("face_holo", true).apply();
            holo = true;
            FaceScreen.openCurrent();
        })));

        Runnable show = () -> {
            modeNow.setText("Face mode: " + FaceMode.NAMES[faceMode]
                    + (faceMode == FaceMode.SIMLI && !FaceMode.keySet(p.getString("simli_key", "")) ? " (no key yet: layered face shows)" : ""));
            lookNow.setText("Look: " + LOOKS[look] + (on ? "" : " (face is off)"));
            reactNow.setText("Little reactions while you talk: " + REACTION_LEVELS[reactions]);
        };
        Runnable save = () -> {
            p.edit().putBoolean("face2_on", faceSw.isChecked()).putBoolean("face2_in_calls", callSw.isChecked())
                    .putBoolean("face2_on_stream", streamSw.isChecked()).putBoolean("face2_speaker_barge", bargeSw.isChecked())
                    .putBoolean("face2_early", earlySw.isChecked()).apply();
            load(p);
            show.run();
            if (onChange != null) onChange.run();
        };
        for (int j = 0; j < LOOK_ORDER.length; j++) {
            int k = LOOK_ORDER[j];
            lookBtns[j].setOnClickListener(v -> { p.edit().putInt("face2_look", k).putBoolean("main_live", true).apply(); save.run(); });   // 4.4.21: also the main face
        }
        for (int i = 0; i < REACTION_LEVELS.length; i++) {
            int k = i;
            reactBtns[i].setOnClickListener(v -> {
                p.edit().putInt("face2_reactions", k).putBoolean("backchannels", k != OFF).apply();
                save.run();
            });
        }
        faceSw.setOnCheckedChangeListener((b, c) -> save.run());
        callSw.setOnCheckedChangeListener((b, c) -> save.run());
        streamSw.setOnCheckedChangeListener((b, c) -> save.run());
        bargeSw.setOnCheckedChangeListener((b, c) -> save.run());
        earlySw.setOnCheckedChangeListener((b, c) -> save.run());
        for (int i = 0; i < modeBtns.length; i++) {
            int k = i;
            modeBtns[i].setOnClickListener(v -> { p.edit().putInt("face_mode", k).apply(); save.run(); });
        }
        key.addTextChangedListener(saver(() -> { p.edit().putString("simli_key", key.getText().toString().trim()).apply(); show.run(); }));
        faceId.addTextChangedListener(saver(() -> {
            String t = faceId.getText().toString().trim();
            p.edit().putString("simli_face_id", t.isEmpty() ? FaceMode.DEFAULT_FACE_ID : t).apply();
        }));
        holoSw.setOnCheckedChangeListener((b, c) -> { p.edit().putBoolean("face_holo", c).apply(); save.run(); FaceScreen.hologramChanged(); });
        mirrorSw.setOnCheckedChangeListener((b, c) -> { p.edit().putBoolean("face_holo_mirror", c).apply(); save.run(); FaceScreen.hologramChanged(); });
        show.run();
    }

    private static android.text.TextWatcher saver(Runnable r) {
        return new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) { r.run(); }
        };
    }

    private static Switch toggle(LinearLayout form, String label, boolean checked) {
        Switch s = new Switch(form.getContext());
        s.setText(label);
        s.setTextSize(14);
        s.setChecked(checked);
        s.setPadding(0, Ui.dp(form.getContext(), 6), 0, Ui.dp(form.getContext(), 6));
        form.addView(s);
        return s;
    }
}
