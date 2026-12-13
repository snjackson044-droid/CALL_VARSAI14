package com.snjackson.callvars;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 4.0 "Guide me": speaks each step of a process with the phone's text-to-speech and listens for voice answers and commands
 * ("next step", "repeat", "go back", "do it", "stop", plus whatever the process adds, like "approve" or "read today's report").
 * Buttons do the same for anyone who'd rather tap. Used by the store agent, Open my store, Creative Studio and History.
 */
final class SpokenGuide {
    static final class Step {
        final String title, text, doLabel;
        final Runnable doIt;
        Step(String title, String text) { this(title, text, null, null); }
        Step(String title, String text, String doLabel, Runnable doIt) { this.title = title; this.text = text; this.doLabel = doLabel; this.doIt = doIt; }
    }

    /** Extra voice commands for one process. Return a reply to speak (the guide stays on this step), or null if not handled. */
    interface Commands { String handle(String heard, SpokenGuide guide); }

    private static TextToSpeech shared;
    private static boolean sharedReady;

    private final Activity a;
    private final String name;
    private final List<Step> steps;
    private final Commands commands;
    private TextToSpeech tts;
    private SpeechRecognizer rec;
    private AlertDialog dialog;
    private TextView body;
    private int index;
    private boolean active, ready, askedMic;

    SpokenGuide(Activity a, String name, List<Step> steps, Commands commands) {
        this.a = a;
        this.name = name;
        this.steps = steps == null ? new ArrayList<>() : steps;
        this.commands = commands;
    }

    /** One spoken line (voice prompts like "2 approvals are waiting"), no dialog. */
    static void say(Activity a, String text) {
        if (shared == null) {
            shared = AppVoice.create(a.getApplicationContext(), s -> {
                sharedReady = s == TextToSpeech.SUCCESS;
                if (sharedReady) { AppVoice.apply(a, shared); shared.setSpeechRate(rate()); shared.speak(text, TextToSpeech.QUEUE_FLUSH, null, "say"); }
            });
        } else if (sharedReady) { shared.setSpeechRate(rate()); shared.speak(text, TextToSpeech.QUEUE_FLUSH, null, "say"); }
    }

    static void hush() { if (shared != null && sharedReady) shared.stop(); }

    private static float rate() { try { return Math.max(0.6f, Math.min(1.6f, ResponseSpeed.rate)); } catch (Throwable t) { return 1f; } }

    void start() {
        if (active) return;
        active = true;
        ListenService.hold(a, "spokenguide", true);   // 4.4.1: the wake word lets go of the mic while the guide listens
        index = 0;
        tts = AppVoice.create(a, s -> {
            if (s != TextToSpeech.SUCCESS) { a.runOnUiThread(this::show); return; }
            AppVoice.apply(a, tts);   // 4.4.8: his one male voice
            tts.setSpeechRate(rate());
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) { if ("guide".equals(id)) a.runOnUiThread(SpokenGuide.this::listen); }
                @Override public void onError(String id) {}
            });
            ready = true;
            a.runOnUiThread(this::show);
        });
    }

    int index() { return index; }
    void goTo(int i) { index = Math.max(0, Math.min(steps.size() - 1, i)); show(); }

    private void show() {
        if (!active) return;
        if (steps.isEmpty()) { finish(); return; }
        if (index >= steps.size()) { speakOnly("That's the end of " + name + ". Say stop, or go back."); index = steps.size() - 1; }
        Step s = steps.get(index);
        if (dialog == null) {
            body = new TextView(a);
            int p = Ui.dp(a, 20);
            body.setPadding(p, p / 2, p, 0);
            body.setTextSize(16);
            body.setTextIsSelectable(true);
            android.widget.ScrollView sv = new android.widget.ScrollView(a);
            sv.addView(body);
            dialog = new AlertDialog.Builder(a).setTitle(name).setView(sv).setCancelable(false)
                    .setPositiveButton("Next", null).setNegativeButton("Stop", null).setNeutralButton("Do it", null).create();
            dialog.setOnShowListener(d -> {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> next());
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> finish());
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> doIt());
            });
            dialog.show();
        }
        dialog.setTitle(name + " \u00B7 " + (index + 1) + " of " + steps.size() + ": " + s.title);
        body.setText(s.text + "\n\n\uD83C\uDF99 Say: next step \u00B7 repeat \u00B7 go back" + (s.doIt != null ? " \u00B7 do it (" + s.doLabel + ")" : "") + " \u00B7 stop");
        if (dialog.getButton(AlertDialog.BUTTON_NEUTRAL) != null) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setText(s.doIt != null ? s.doLabel : "Repeat");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setText(index == steps.size() - 1 ? "Done" : "Next");
        }
        speak(s.title + ". " + s.text + (s.doIt != null ? " Say do it to " + s.doLabel.toLowerCase(Locale.ROOT) + "." : ""));
    }

    private void speak(String text) {
        stopListening();
        if (ready) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "guide");
    }

    /** Speaks a reply and keeps listening on the same step. */
    void speakOnly(String text) {
        if (body != null) body.setText(text + "\n\n" + (index < steps.size() ? "(" + steps.get(index).title + ")" : ""));
        speak(text);
    }

    private void next() {
        if (index >= steps.size() - 1) { finish(); return; }
        index++;
        show();
    }

    private void doIt() {
        Step s = steps.get(index);
        if (s.doIt == null) { show(); return; }
        stopListening();
        if (ready) tts.stop();
        s.doIt.run();
    }

    private void listen() {
        if (!active) return;
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // Ask once per guide; the buttons keep working without the microphone.
            if (!askedMic) { askedMic = true; PermissionCenter.ensure(a, new String[]{Manifest.permission.RECORD_AUDIO}, this::listen, null); }
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(a)) return;
        if (rec == null) {
            rec = SpeechRecognizer.createSpeechRecognizer(a);
            rec.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle b) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float v) {}
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onError(int e) {
                    if (active && e != SpeechRecognizer.ERROR_CLIENT) a.getWindow().getDecorView().postDelayed(SpokenGuide.this::listen, 700);
                }
                @Override public void onPartialResults(Bundle b) {}
                @Override public void onEvent(int t, Bundle b) {}
                @Override public void onResults(Bundle b) {
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    command(r == null || r.isEmpty() ? "" : r.get(0).toLowerCase(Locale.ROOT));
                }
            });
        }
        try {
            rec.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM));
        } catch (Exception ignored) { }
    }

    private void command(String heard) {
        if (!active) return;
        if (heard.isEmpty()) { listen(); return; }
        if (commands != null) {
            String r = commands.handle(heard, this);
            if (r != null) { if (!r.isEmpty()) speakOnly(r); else listen(); return; }
        }
        if (heard.contains("repeat") || heard.contains("again") || heard.contains("say that")) show();
        else if (heard.contains("back") || heard.contains("previous")) { index = Math.max(0, index - 1); show(); }
        else if (heard.contains("stop") || heard.contains("cancel") || heard.contains("exit") || heard.contains("quit")) finish();
        else if (heard.contains("do it") || heard.contains("go ahead") || heard.contains("open it")) doIt();
        else if (heard.contains("next") || heard.contains("continue") || heard.contains("okay") || heard.contains("done") || heard.contains("skip")) next();
        else listen();
    }

    private void stopListening() { if (rec != null) try { rec.cancel(); } catch (Exception ignored) { } }

    boolean active() { return active; }

    void finish() {
        active = false;
        ListenService.hold(a, "spokenguide", false);
        stopListening();
        if (rec != null) { rec.destroy(); rec = null; }
        if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
        if (dialog != null) { dialog.dismiss(); dialog = null; }
    }
}
