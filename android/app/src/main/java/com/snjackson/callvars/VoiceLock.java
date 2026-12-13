package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.SpeakerModel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/**
 * Voice lock ("only listen to me"). The user teaches his their voice by reading three short phrases; each becomes a
 * Vosk speaker x-vector, averaged into a profile kept only on this phone (its own preferences file, never in backups).
 * While the lock is on, speech whose x-vector isn't close enough (cosine similarity) to the active profile is ignored.
 * Several people can enroll; one is active. Everything runs offline.
 */
final class VoiceLock {
    static final String[] PHRASES = {
            "Hey Call Vars, what's on my calendar today?",
            "The quick brown fox jumps over the lazy dog.",
            "Remind me to call my friend when I get home tonight.",
    };
    private static final int RATE = 16000;
    private static final int RECORD_MS = 4500;

    private VoiceLock() {}

    static SharedPreferences store(Context c) { return c.getSharedPreferences("callvars_voice", Context.MODE_PRIVATE); }

    static boolean on(Context c) { return store(c).getBoolean("lock", false); }
    static void setOn(Context c, boolean on) { store(c).edit().putBoolean("lock", on).apply(); }

    static int sensitivity(Context c) { return store(c).getInt("sensitivity", 50); }
    static void setSensitivity(Context c, int s) { store(c).edit().putInt("sensitivity", Math.max(0, Math.min(100, s))).apply(); }

    /** Higher sensitivity = stricter match. */
    static double threshold(Context c) { return 0.20 + 0.50 * sensitivity(c) / 100.0; }

    static String active(Context c) { return store(c).getString("active", ""); }
    static void setActive(Context c, String name) { store(c).edit().putString("active", name).apply(); }

    static List<String> users(Context c) {
        List<String> out = new ArrayList<>();
        try {
            JSONObject o = new JSONObject(store(c).getString("profiles", "{}"));
            Iterator<String> it = o.keys();
            while (it.hasNext()) out.add(it.next());
        } catch (Exception ignored) { }
        java.util.Collections.sort(out);
        return out;
    }

    static float[] profile(Context c, String name) {
        try {
            JSONArray a = new JSONObject(store(c).getString("profiles", "{}")).optJSONArray(name);
            if (a == null) return null;
            float[] v = new float[a.length()];
            for (int i = 0; i < v.length; i++) v[i] = (float) a.getDouble(i);
            return v;
        } catch (Exception e) {
            return null;
        }
    }

    static void save(Context c, String name, float[] v) {
        try {
            JSONObject o = new JSONObject(store(c).getString("profiles", "{}"));
            JSONArray a = new JSONArray();
            for (float f : v) a.put((double) f);
            o.put(name, a);
            store(c).edit().putString("profiles", o.toString()).putString("active", name).apply();
        } catch (Exception ignored) { }
    }

    static void remove(Context c, String name) {
        try {
            JSONObject o = new JSONObject(store(c).getString("profiles", "{}"));
            o.remove(name);
            SharedPreferences.Editor ed = store(c).edit().putString("profiles", o.toString());
            if (name.equals(active(c))) ed.putString("active", o.length() > 0 ? o.keys().next() : "");
            ed.apply();
        } catch (Exception ignored) { }
    }

    /** Finds an enrolled user by spoken name (case and spacing don't matter). */
    static String findUser(Context c, String spoken) {
        String want = WakeWord.norm(spoken).replace(" ", "");
        for (String u : users(c)) if (WakeWord.norm(u).replace(" ", "").equals(want)) return u;
        for (String u : users(c)) if (WakeWord.similarity(WakeWord.norm(u).replace(" ", ""), want) >= 0.7) return u;
        return null;
    }

    /** The lock is on and there is a voice to compare against. */
    static boolean ready(Context c, boolean needModels) {
        if (!on(c) || profile(c, active(c)) == null) return false;
        return !needModels || (VoskModels.haveSpeech(c) && VoskModels.haveSpeaker(c));
    }

    // ---------- Microphone ----------

    /** The microphone set up for speech: voice-communication source with noise suppression, echo canceling and gain control. */
    @SuppressWarnings("MissingPermission")
    static AudioRecord openMic() {
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) { rec.release(); return null; }
        effects(rec.getAudioSessionId());
        return rec;
    }

    /** Turns on Android's noise suppressor, echo canceler and automatic gain control where the phone has them. */
    static void effects(int session) { effects(session, null, true, true, true); }

    /**
     * 4.4.2: turns on the phone's chosen effects for a recording session and keeps them in keep (so they're released with
     * the recorder instead of leaking or being dropped by the garbage collector halfway through a call).
     */
    static void effects(int session, java.util.List<android.media.audiofx.AudioEffect> keep, boolean ns, boolean aec, boolean agc) {
        try {
            if (ns && NoiseSuppressor.isAvailable()) { NoiseSuppressor e = NoiseSuppressor.create(session); if (e != null) { e.setEnabled(true); if (keep != null) keep.add(e); } }
        } catch (Exception ignored) { }
        try {
            if (aec && AcousticEchoCanceler.isAvailable()) { AcousticEchoCanceler e = AcousticEchoCanceler.create(session); if (e != null) { e.setEnabled(true); if (keep != null) keep.add(e); } }
        } catch (Exception ignored) { }
        try {
            if (agc && AutomaticGainControl.isAvailable()) { AutomaticGainControl e = AutomaticGainControl.create(session); if (e != null) { e.setEnabled(true); if (keep != null) keep.add(e); } }
        } catch (Exception ignored) { }
    }

    // ---------- Speaker vectors ----------

    /** The speaker x-vector of some 16 kHz speech, or null when the models aren't there or nothing was heard. */
    static float[] embedding(Context c, short[] pcm, int n) {
        Model m = VoskModels.speech(c);
        SpeakerModel s = VoskModels.speaker(c);
        if (m == null || s == null || pcm == null || n <= 0) return null;
        Recognizer r = null;
        try {
            r = new Recognizer(m, (float) RATE, s);
            Acc acc = new Acc();
            int chunk = RATE / 5;
            for (int i = 0; i < n; i += chunk) {
                int len = Math.min(chunk, n - i);
                short[] part = Arrays.copyOfRange(pcm, i, i + len);
                if (r.acceptWaveForm(part, len)) acc.add(r.getResult());
            }
            acc.add(r.getFinalResult());
            return acc.mean();
        } catch (Throwable t) {
            return null;
        } finally {
            if (r != null) try { r.close(); } catch (Throwable ignored) { }
        }
    }

    /** Reads the "spk" vector out of a Vosk result, or null. */
    static float[] spk(String json) {
        try {
            JSONArray a = new JSONObject(json).optJSONArray("spk");
            if (a == null || a.length() == 0) return null;
            float[] v = new float[a.length()];
            for (int i = 0; i < v.length; i++) v[i] = (float) a.getDouble(i);
            return v;
        } catch (Exception e) {
            return null;
        }
    }

    static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return -1;
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i]; }
        return na == 0 || nb == 0 ? -1 : dot / Math.sqrt(na * nb);
    }

    /** True when the vector is the active user's voice (or the lock is off). */
    static boolean isActiveUser(Context c, float[] v) {
        if (!on(c)) return true;
        float[] p = profile(c, active(c));
        if (p == null || v == null) return true;   // nothing to compare: don't lock the user out
        return cosine(p, v) >= threshold(c);
    }

    /** The voice-lock gate for a finished utterance: accepts it unless the lock is on and it's someone else. */
    static boolean accepts(Context c, short[] pcm) {
        if (!ready(c, true)) return true;
        return isActiveUser(c, embedding(c, pcm, pcm == null ? 0 : pcm.length));
    }

    /** Averages several results' vectors, weighted by how many frames each covered. */
    private static final class Acc {
        double[] sum;
        double weight;

        void add(String json) {
            float[] v = spk(json);
            if (v == null) return;
            double w = 1;
            try { w = Math.max(1, new JSONObject(json).optInt("spk_frames", 1)); } catch (Exception ignored) { }
            if (sum == null) sum = new double[v.length];
            if (sum.length != v.length) return;
            for (int i = 0; i < v.length; i++) sum[i] += v[i] * w;
            weight += w;
        }

        float[] mean() {
            if (sum == null || weight == 0) return null;
            float[] out = new float[sum.length];
            for (int i = 0; i < out.length; i++) out[i] = (float) (sum[i] / weight);
            return out;
        }
    }

    // ---------- Teaching him a voice ----------

    /**
     * "Teach him my voice": asks whose voice it is, downloads the models the first time, then records the user
     * reading three phrases and saves the averaged profile as the active voice. Needs RECORD_AUDIO already granted.
     */
    static void enroll(Activity a, String suggestedName, Runnable done) {
        EditText name = new EditText(a);
        name.setSingleLine(true);
        name.setHint("Name, like Alex");
        name.setText(suggestedName == null ? "" : suggestedName);
        FrameLayout box = new FrameLayout(a);
        int p = Ui.dp(a, 20);
        box.setPadding(p, 0, p, 0);
        box.addView(name);
        new AlertDialog.Builder(a).setTitle("Teach him a voice")
                .setMessage("Whose voice is this? You'll read three short sentences out loud in a quiet spot.")
                .setView(box)
                .setPositiveButton("Next", (d, w) -> {
                    String n = name.getText().toString().trim();
                    readPhrases(a, n.isEmpty() ? "Me" : n, done);
                })
                .setNegativeButton("Cancel", null).show();
    }

    private static void readPhrases(Activity a, String who, Runnable done) {
        TextView msg = new TextView(a);
        int p = Ui.dp(a, 22);
        msg.setPadding(p, p / 2, p, 0);
        msg.setTextSize(17);
        msg.setText("Getting ready...");
        AlertDialog dlg = new AlertDialog.Builder(a).setTitle("Teach him " + who + "'s voice").setView(msg)
                .setPositiveButton("Record", null).setNegativeButton("Cancel", null).create();
        dlg.setCanceledOnTouchOutside(false);
        List<float[]> got = new ArrayList<>();
        boolean[] cancelled = {false};
        dlg.setOnDismissListener(x -> { cancelled[0] = true; ListenService.hold(a, "enroll", false); });
        dlg.setOnShowListener(x -> {
            Button rec = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
            rec.setEnabled(false);
            ListenService.hold(a, "enroll", true);
            new Thread(() -> {
                String err = VoskModels.ensure(a, true, t -> a.runOnUiThread(() -> msg.setText(t)));
                a.runOnUiThread(() -> {
                    if (cancelled[0]) return;
                    if (err != null) { msg.setText("Couldn't get the voice model: " + err + "\nCheck the connection and try again."); return; }
                    msg.setText("1 of 3. Tap Record, then read:\n\n\u201C" + PHRASES[0] + "\u201D");
                    rec.setEnabled(true);
                });
            }, "voice-models").start();
            rec.setOnClickListener(v -> {
                rec.setEnabled(false);
                int i = got.size();
                msg.setText("Listening... read:\n\n\u201C" + PHRASES[i] + "\u201D");
                new Thread(() -> {
                    float[] vec = recordVector(a);
                    a.runOnUiThread(() -> {
                        if (cancelled[0]) return;
                        if (vec == null) {
                            msg.setText("I didn't catch that. Tap Record and read it again:\n\n\u201C" + PHRASES[i] + "\u201D");
                            rec.setEnabled(true);
                            return;
                        }
                        got.add(vec);
                        if (got.size() < PHRASES.length) {
                            msg.setText((got.size() + 1) + " of 3. Tap Record, then read:\n\n\u201C" + PHRASES[got.size()] + "\u201D");
                            rec.setEnabled(true);
                            return;
                        }
                        float[] mean = new float[vec.length];
                        for (float[] g : got) for (int k = 0; k < mean.length && k < g.length; k++) mean[k] += g[k] / got.size();
                        save(a, who, mean);
                        msg.setText("Done. He knows " + who + "'s voice, and it's the active voice now.");
                        rec.setVisibility(android.view.View.GONE);
                        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setText("Close");
                        if (done != null) done.run();
                    });
                }, "voice-enroll").start();
            });
        });
        dlg.show();
    }

    @SuppressWarnings("MissingPermission")
    private static float[] recordVector(Context c) {
        AudioRecord rec;
        try { rec = openMic(); } catch (Exception e) { return null; }
        if (rec == null) return null;
        short[] pcm = new short[RATE * RECORD_MS / 1000];
        int n = 0;
        try {
            rec.startRecording();
            while (n < pcm.length) {
                int r = rec.read(pcm, n, Math.min(1600, pcm.length - n));
                if (r <= 0) break;
                n += r;
            }
        } catch (Exception e) {
            return null;
        } finally {
            try { rec.stop(); } catch (Exception ignored) { }
            rec.release();
        }
        return embedding(c, pcm, n);
    }
}
