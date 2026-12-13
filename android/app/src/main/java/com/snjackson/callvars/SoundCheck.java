package com.snjackson.callvars;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * 4.3 Sound check (Settings > Volume): plays a test phrase the way chat replies play, shows the volume levels, and a live
 * microphone meter using the same microphone setup as calls, so volume and hearing problems are easy to see.
 */
final class SoundCheck {
    private SoundCheck() {}

    /** playPhrase speaks the test line; inCall says a call is running (the call owns the microphone). */
    static void show(Activity a, Runnable playPhrase, boolean inCall) {
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(a, 20);
        f.setPadding(p, p / 2, p, 0);
        AudioManager am = (AudioManager) a.getSystemService(Context.AUDIO_SERVICE);
        int mv = am.getStreamVolume(AudioManager.STREAM_MUSIC), mm = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int cv = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL), cm = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL));
        int her = a.getSharedPreferences("callvars", Context.MODE_PRIVATE).getInt("volume", 100);
        TextView vols = Ui.label(a, String.format(Locale.US, "Media volume (chat replies): %d%%\nCall volume (calls): %d%%\nHer voice volume: %d%%",
                100 * mv / mm, 100 * cv / cm, her), 14, 0xFF222222);
        f.addView(vols);
        TextView hint = Ui.label(a, (100 * mv / mm < 50 ? "\nMedia volume is low: chat replies will be quiet. " : "")
                + (100 * cv / cm < 50 ? "\nCall volume is low: he'll sound quiet on calls. " : ""), 13, 0xFFB3261E);
        f.addView(hint);
        android.widget.Button play = Ui.pill(a, "Play test phrase", 0xFF34C759, v -> { if (playPhrase != null) playPhrase.run(); });
        f.addView(Ui.buttonRow(a, play,
                Ui.pill(a, "Raise volumes", 0xFF2D7FF9, v -> {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, mm * 9 / 10, AudioManager.FLAG_SHOW_UI);
                    am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, cm * 9 / 10, 0);
                    vols.setText(String.format(Locale.US, "Media volume (chat replies): %d%%\nCall volume (calls): %d%%\nHer voice volume: %d%%",
                            100 * am.getStreamVolume(AudioManager.STREAM_MUSIC) / mm, 100 * am.getStreamVolume(AudioManager.STREAM_VOICE_CALL) / cm, her));
                    hint.setText("");
                })));
        TextView ml = Ui.label(a, "\nMicrophone (talk normally, then whisper):", 14, 0xFF222222);
        f.addView(ml);
        ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        f.addView(bar, new LinearLayout.LayoutParams(-1, Ui.dp(a, 24)));
        TextView level = Ui.label(a, "", 13, 0xFF444444);
        f.addView(level);
        boolean[] on = {true};
        AlertDialog d = new AlertDialog.Builder(a).setTitle("Sound check").setView(f).setPositiveButton("Done", null).create();
        d.setOnDismissListener(x -> { on[0] = false; if (!inCall) ListenService.hold(a, "soundcheck", false); });
        d.show();
        if (inCall) { level.setText("End the call first: the call is using the microphone."); return; }
        ListenService.hold(a, "soundcheck", true);   // pause the wake word so the meter gets the microphone
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            level.setText("Allow the microphone (Settings > Permissions) to see the meter.");
            return;
        }
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> meter(main, bar, level, on), "sound-check").start();
    }

    @SuppressWarnings("MissingPermission")
    private static void meter(Handler main, ProgressBar bar, TextView level, boolean[] on) {
        int rate = 16000;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new Exception("busy");
        } catch (Exception e) {
            main.post(() -> level.setText("The microphone is busy (Always listening or another app may be using it)."));
            return;
        }
        short[] buf = new short[800];
        double peak = -90;
        long peakAt = 0;
        rec.startRecording();
        try {
            while (on[0]) {
                int n = rec.read(buf, 0, buf.length);
                if (n <= 0) continue;
                double sum = 0;
                for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                double rms = Math.sqrt(sum / n);
                double db = rms < 1 ? -90 : 20 * Math.log10(rms / 32768.0);
                long now = System.currentTimeMillis();
                if (db > peak || now - peakAt > 2000) { peak = db; peakAt = now; }
                int pct = (int) Math.max(0, Math.min(100, (db + 70) * 100 / 70));
                String verdict = db < -60 ? "silence" : db < -45 ? "very quiet (whisper level)" : db < -30 ? "quiet speech" : db < -12 ? "good" : "loud";
                String s = String.format(Locale.US, "%.0f dBFS now, peak %.0f \u2013 %s", db, peak, verdict)
                        + (peak < -45 && now - peakAt < 2000 ? "\nIf you're talking and it stays low, move closer or check the mic isn't covered." : "");
                main.post(() -> { bar.setProgress(pct); level.setText(s); });
            }
        } finally {
            try { rec.stop(); } catch (Exception ignored) { }
            rec.release();
        }
    }
}
