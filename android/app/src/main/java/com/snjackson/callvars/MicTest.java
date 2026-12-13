package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

/**
 * 4.4.1 Mic test: records 3 seconds, shows the level while it records, plays it back, writes it down, and says which
 * microphone source and which recognizer worked. On a call it borrows the call's own microphone instead of fighting it.
 * 4.4.2: the audio is level-fixed exactly like a call turn; the screen shows the recognizer, the rate / length / peak
 * sent and any error text; when a source gives sound but no words, the next source gets a second try, and the one
 * that got words goes first from then on. "Play what he heard" plays exactly what was sent.
 */
final class MicTest {
    private MicTest() {}

    static void show(Activity a, AiClient ai, LiveConversation live) {
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(a, 20);
        f.setPadding(pad, Ui.dp(a, 8), pad, 0);
        f.addView(Ui.label(a, "Tap Start, then talk for 3 seconds, for example: \u201CHey Call Vars, can you hear me?\u201D", 14, 0xFF222222));
        ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        f.addView(bar, new LinearLayout.LayoutParams(-1, Ui.dp(a, 26)));
        TextView now = Ui.label(a, "", 13, 0xFF444444);
        f.addView(now);
        TextView result = Ui.label(a, "", 14, 0xFF111111);
        result.setTextIsSelectable(true);
        f.addView(result);
        // 4.4.2: plays the exact audio last sent to a recognizer (after level fixing), so you hear what he heard.
        Button play = new Button(a);
        play.setText("\u25B6 Play what he heard");
        play.setAllCaps(false);
        play.setOnClickListener(v -> playLast(a, live, result));
        f.addView(play, new LinearLayout.LayoutParams(-2, -2));
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(f);
        AlertDialog d = new AlertDialog.Builder(a).setTitle("Mic test").setView(sv)
                .setPositiveButton("Start", null)
                .setNeutralButton("Copy diagnostics", null)
                .setNegativeButton("Close", null).create();
        boolean[] open = {true}, busy = {false};
        d.setOnDismissListener(x -> { open[0] = false; ListenService.hold(a, "mictest", false); });
        d.setOnShowListener(x -> {
            Button start = d.getButton(AlertDialog.BUTTON_POSITIVE);
            start.setOnClickListener(v -> {
                if (busy[0]) return;
                if (!MicDoctor.permitted(a)) {
                    result.setText("The microphone permission is off. Open App settings > Permissions > Microphone > Allow, then try again.");
                    return;
                }
                busy[0] = true;
                start.setEnabled(false);
                result.setText("");
                new Thread(() -> run(a, ai, live, bar, now, result, open, () -> { busy[0] = false; start.setEnabled(true); start.setText("Test again"); }), "mic-test").start();
            });
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> copyDiagnostics(a));
        });
        d.show();
    }

    /** Copies the redacted diagnostics report to the clipboard. */
    static void copyDiagnostics(Context c) {
        String report = MicDoctor.diagnostics(c);
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Call_VarsAI14 diagnostics", report));
        Toast.makeText(c, "Diagnostics copied (no keys in it). Paste it wherever you're getting help.", Toast.LENGTH_LONG).show();
    }

    private static int pct(double db) { return (int) Math.max(0, Math.min(100, (db + 70) * 100 / 70)); }

    private static String verdict(double db) {
        return db < -60 ? "silence" : db < -45 ? "very quiet" : db < -30 ? "quiet but usable" : db < -10 ? "good" : "very loud";
    }

    /** One recognizer pass over prepared audio: the cloud, then Vosk, then the phone's recognizer, like a call. */
    private static String[] transcribeChain(Activity a, AiClient ai, SttAudio.Prepared prep, SttAudio.Heard sent, StringBuilder out) {
        byte[] wav = SttAudio.wav(prep.pcm, SttAudio.RATE, 1);
        String text = null, how = null;
        if (ai != null && ai.canTranscribe()) {
            String name = ai.offlineNow() ? "Offline speech (Vosk)" : ai.gemini() ? "Gemini" : "OpenAI";
            try {
                String t = ai.transcribe(wav);
                String model = ai.offlineNow() ? "" : " " + ai.lastSttModel;
                sent.recognizer = name + model;
                if (t != null && !t.trim().isEmpty()) { text = t.trim(); how = name + model; }
                else out.append(name).append(model).append(": heard no words\n");
            } catch (Exception e) {
                MicDoctor.sttError(name, e);
                sent.recognizer = name;
                sent.error = MicDoctor.redact(String.valueOf(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
                if (sent.error.length() > 160) sent.error = sent.error.substring(0, 160) + "\u2026";
                out.append(name).append(": failed \u2013 ").append(LiveConversation.whyFailed(e)).append('\n');
                out.append("   error text: ").append(sent.error).append('\n');
            }
        } else out.append("Cloud transcription: no AI key set (Settings > AI service, or Restore my keys)\n");
        if (text == null && ai != null && !ai.offlineNow() && VoskModels.haveSpeech(a)) {
            try {
                String t = ai.transcribeOffline(wav);
                if (t != null && !t.trim().isEmpty()) { text = t.trim(); how = "Offline speech (Vosk)"; }
                else out.append("Offline speech (Vosk): heard no words\n");
            } catch (Exception e) { MicDoctor.sttError("Vosk", e); out.append("Offline speech (Vosk): failed\n"); }
        }
        if (text == null) {
            String t = PhoneStt.transcribePcm(a, prep.pcm, 9000);
            if (t != null && !t.isEmpty()) { text = t; how = "Phone recognizer"; }
            else out.append("Phone recognizer: ").append(t == null ? (PhoneStt.canTakeRecordedAudio(a) ? "couldn't take recorded audio" : "needs Android 13+ for recorded audio (calls still use it live)") : "heard no words").append('\n');
        }
        if (text != null) { sent.recognizer = how; sent.words = true; }
        return new String[]{text, how};
    }

    /** Records up to 3 s from one source as 16 kHz mono. Null when it's silent or won't open. */
    @SuppressWarnings("MissingPermission")
    private static short[] record(Activity a, int src, ProgressBar bar, TextView now, boolean[] open, StringBuilder out, String[] fmt, String prompt) {
        Handler main = new Handler(Looper.getMainLooper());
        AudioRecord rec = MicDoctor.open(src);
        String sn = MicDoctor.name(src);
        if (rec == null) { out.append(sn).append(": wouldn't open\n"); return null; }
        fmt[0] = sn + " " + MicDoctor.format(rec);
        main.post(() -> now.setText(prompt));
        short[] buf = new short[MicDoctor.RATE * 3];
        short[] frame = new short[800];
        int len = 0;
        MicDoctor.DeadCheck dead = new MicDoctor.DeadCheck(1500);
        boolean wasDead = false;
        try {
            while (len < buf.length && open[0]) {
                int n = MicDoctor.read(rec, frame, 0, Math.min(frame.length, buf.length - len));
                if (n < 0) { wasDead = true; break; }
                if (n == 0) continue;
                System.arraycopy(frame, 0, buf, len, n);
                len += n;
                double db = MicDoctor.db(frame, n);
                if (dead.feed(db, n)) { wasDead = true; break; }
                int p = pct(db);
                String t = String.format(Locale.US, "%s: %.0f dBFS (%s)", sn, db, verdict(db));
                main.post(() -> { bar.setProgress(p); now.setText(t); });
            }
        } finally {
            MicDoctor.close(rec);
        }
        if (wasDead) { out.append(sn).append(": silent (no sound at all), trying the next source\n"); MicDoctor.log("Mic test: " + sn + " silent"); return null; }
        return java.util.Arrays.copyOf(buf, len);
    }

    @SuppressWarnings("MissingPermission")
    private static void run(Activity a, AiClient ai, LiveConversation live, ProgressBar bar, TextView now, TextView result,
                            boolean[] open, Runnable done) {
        Handler main = new Handler(Looper.getMainLooper());
        StringBuilder out = new StringBuilder();
        boolean inCall = live != null && live.inCall();
        try {
            String text = null, how = null, sourceName = null;
            double pk = -120;
            if (inCall) {
                // Borrow the call's microphone for 3 seconds.
                short[][] got = {null};
                java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                if (!live.captureNext(3000, b -> { got[0] = b; latch.countDown(); })) {
                    main.post(() -> result.setText("The call is listening with the phone's speech recognizer right now. End the call, then run Mic test."));
                    return;
                }
                main.post(() -> now.setText("Recording from the call's microphone\u2026 talk now"));
                for (int i = 0; i < 40 && latch.getCount() > 0; i++) {
                    Thread.sleep(100);
                    int p = (int) Math.min(100, (i + 1) * 100 / 30);
                    main.post(() -> bar.setProgress(p));
                }
                latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS);
                short[] pcm = got[0];
                sourceName = live.micSource() + " (the call's)";
                if (pcm == null) { main.post(() -> result.setText("The call didn't hand over any audio. End the call and run Mic test again.")); return; }
                pk = Phantom.speechDb(pcm);
                SttAudio.Prepared prep = SttAudio.prepare(pcm);
                SttAudio.Heard sent = SttAudio.remember("Mic test", prep, sourceName);
                main.post(() -> now.setText("Writing it down\u2026"));
                String[] r = transcribeChain(a, ai, prep, sent, out);
                text = r[0]; how = r[1];
            } else {
                ListenService.hold(a, "mictest", true);   // pause the wake word so the test gets the mic
                Thread.sleep(400);
                List<Integer> order = MicDoctor.order(a);
                int wordTries = 0;
                for (int k = 0; k < order.size() && open[0] && text == null && wordTries < 2; k++) {
                    int src = order.get(k);
                    String sn = MicDoctor.name(src);
                    String[] fmt = {""};
                    String prompt = wordTries == 0 ? "Recording with " + sn + "\u2026 talk now"
                            : "No words came through on the last microphone. Trying " + sn + ": say it again now";
                    short[] pcm = record(a, src, bar, now, open, out, fmt, prompt);
                    if (pcm == null || pcm.length == 0) continue;
                    MicDoctor.remember(a, src);
                    sourceName = sn;
                    pk = Phantom.speechDb(pcm);
                    SttAudio.Prepared prep = SttAudio.prepare(pcm);
                    SttAudio.Heard sent = SttAudio.remember("Mic test", prep, fmt[0]);
                    out.append(String.format(Locale.US, "%s: loudest %.0f dBFS (%s), format %s\n", sn, pk, verdict(pk), fmt[0]));
                    main.post(() -> now.setText("Writing it down\u2026"));
                    String[] r = transcribeChain(a, ai, prep, sent, out);
                    text = r[0]; how = r[1];
                    wordTries++;
                    if (text != null) MicDoctor.rememberBest(a, src);
                    else if (pk < -60) break;   // nobody talked: another source won't help
                }
                ListenService.hold(a, "mictest", false);
            }
            SttAudio.Heard h = SttAudio.last;
            if (sourceName == null || h == null) {
                String msg = out + "\nNo microphone source gave any sound. Check that nothing covers the mic, that Microphone access "
                        + "is on in quick settings, and that no other app is recording. Then tap Copy diagnostics.";
                MicDoctor.log("Mic test: every source silent");
                main.post(() -> result.setText(msg));
                return;
            }
            out.append("Microphone used: ").append(sourceName).append('\n');
            out.append(String.format(Locale.US, "Sent to the recognizer: %d Hz mono 16-bit, %.1f s, peak %.0f dBFS (mic peak %.0f dBFS, gain %+.0f dB)\n",
                    h.rate, h.seconds(), h.peakDb, h.rawPeakDb, h.gainDb));
            out.append("Recognizer: ").append(h.recognizer.isEmpty() ? "none" : h.recognizer).append('\n');
            if (!h.error.isEmpty()) out.append("Recognizer error: ").append(h.error).append('\n');
            if (text != null) {
                out.append("Heard: \u201C").append(text).append("\u201D\n");
                if (WakeWord.asksCanYouHear(text)) out.append("\nShe'd answer: \u201C").append(LiveConversation.HEAR_YOU).append("\u201D\n");
            } else {
                out.append("\nNo recognizer wrote anything down.").append(pk < -55 ? " The recording is nearly silent: the mic isn't picking you up." : "")
                        .append(" Tap Play what he heard to listen to exactly what was sent.\n");
            }
            MicDoctor.log(String.format(Locale.US, "Mic test: %s, loudest %.0f dBFS, sent peak %.0f dBFS, recognizer %s, %s", sourceName, pk,
                    h.peakDb, h.recognizer.isEmpty() ? "none" : h.recognizer, text == null ? "no words" : "got words"));
            String msg = out.toString().trim();
            main.post(() -> { result.setText(msg); now.setText("Playing back what he heard\u2026"); bar.setProgress(0); });
            if (inCall) live.holdEarFor(h.pcm.length * 1000L / h.rate + 600);
            playBack(h.pcm, h.rate);
            main.post(() -> now.setText(""));
        } catch (Exception e) {
            main.post(() -> result.setText("Mic test stopped: " + e.getClass().getSimpleName()));
        } finally {
            if (!inCall) ListenService.hold(a, "mictest", false);
            main.post(done);
        }
    }

    /** 4.4.2: plays the exact last audio sent to a recognizer (Mic test or a call turn). */
    static void playLast(Activity a, LiveConversation live, TextView into) {
        SttAudio.Heard h = SttAudio.last;
        if (h == null || h.pcm.length == 0) {
            Toast.makeText(a, "Nothing has been sent to a recognizer yet. Talk on a call or run Mic test first.", Toast.LENGTH_LONG).show();
            return;
        }
        String line = h.line();
        if (into != null) into.append("\n\nPlaying what he heard: " + line);
        else Toast.makeText(a, "Playing what he heard: " + line, Toast.LENGTH_LONG).show();
        if (live != null && live.inCall()) live.holdEarFor(h.pcm.length * 1000L / h.rate + 600);   // the call mustn't hear it as you
        new Thread(() -> playBack(h.pcm, h.rate), "play-heard").start();
    }

    static void playBack(short[] pcm, int rate) {
        AudioTrack t = null;
        try {
            int bytes = pcm.length * 2;
            t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(Math.max(bytes, AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
                    .setTransferMode(AudioTrack.MODE_STATIC).build();
            t.write(pcm, 0, pcm.length);
            t.play();
            Thread.sleep(pcm.length * 1000L / rate + 250);
        } catch (Exception ignored) {
        } finally {
            if (t != null) try { t.stop(); t.release(); } catch (Exception ignored) { }
        }
    }
}
