package com.snjackson.callvars;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 4.4.1: the phone's own speech recognizer (Google or Samsung, on-device when the phone has it) as a backup ear.
 * On Android 13+ it can be handed audio we already recorded (RecognizerIntent.EXTRA_AUDIO_SOURCE), so a call turn the
 * cloud couldn't write down gets a second try without asking the user to repeat it. Not every recognizer accepts
 * recorded audio; callers treat null as "couldn't" and fall back to live turn-taking with the recognizer.
 */
final class PhoneStt {
    private PhoneStt() {}

    static boolean available(Context c) {
        try { return SpeechRecognizer.isRecognitionAvailable(c); } catch (Throwable t) { return false; }
    }

    static boolean onDeviceAvailable(Context c) {
        if (Build.VERSION.SDK_INT < 33) return false;
        try { return SpeechRecognizer.isOnDeviceRecognitionAvailable(c); } catch (Throwable t) { return false; }
    }

    /** Whether recorded audio can be handed to the recognizer on this Android version. */
    static boolean canTakeRecordedAudio(Context c) { return Build.VERSION.SDK_INT >= 33 && available(c); }

    /**
     * Writes down 16 kHz mono PCM with the phone's recognizer. Blocks (never call on the main thread).
     * Returns the text, "" when it heard no words, or null when the recognizer couldn't take the audio.
     */
    static String transcribePcm(Context c, short[] pcm, long timeoutMs) {
        if (!canTakeRecordedAudio(c) || pcm == null || pcm.length == 0) return null;
        // 4.4.4: timeoutMs is the budget for the whole call, not per try. Before, an on-device try that timed out was
        // followed by a full-length online try, so a call turn could hang for twice the timeout before she answered.
        long deadline = System.currentTimeMillis() + timeoutMs;
        String lang = java.util.Locale.getDefault().toLanguageTag();
        String r = null;
        if (onDeviceAvailable(c)) r = run(c, pcm, timeoutMs, true, lang);
        long left = deadline - System.currentTimeMillis();
        if (r == null && left >= 1500) r = run(c, pcm, left, false, lang);
        left = deadline - System.currentTimeMillis();
        // 4.4.4: the recognizer can't do the phone's language (it answers at once): one try with its own default.
        if (r == null && left >= 1500 && languageRefused) { languageRefused = false; r = run(c, pcm, left, false, null); }
        MicDoctor.log("Phone recognizer on recorded audio: " + (r == null ? "couldn't take it" : r.isEmpty() ? "no words" : "got " + r.split("\\s+").length + " words"));
        return r;
    }

    /** 4.4.4: the last try ended with ERROR_LANGUAGE_NOT_SUPPORTED / ERROR_LANGUAGE_UNAVAILABLE. */
    private static volatile boolean languageRefused;

    @android.annotation.TargetApi(33)   // only reached through canTakeRecordedAudio() (Android 13+)
    private static String run(Context c, short[] pcm, long timeoutMs, boolean onDevice, String language) {
        Handler main = new Handler(Looper.getMainLooper());
        CountDownLatch done = new CountDownLatch(1);
        String[] out = {null};
        SpeechRecognizer[] holder = {null};
        ParcelFileDescriptor[] pipe;
        try { pipe = ParcelFileDescriptor.createPipe(); } catch (Exception e) { return null; }
        ParcelFileDescriptor readSide = pipe[0], writeSide = pipe[1];
        main.post(() -> {
            try {
                SpeechRecognizer r = onDevice && Build.VERSION.SDK_INT >= 31
                        ? SpeechRecognizer.createOnDeviceSpeechRecognizer(c) : SpeechRecognizer.createSpeechRecognizer(c);
                holder[0] = r;
                r.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle b) {}
                    @Override public void onBeginningOfSpeech() {}
                    @Override public void onRmsChanged(float v) {}
                    @Override public void onBufferReceived(byte[] b) {}
                    @Override public void onEndOfSpeech() {}
                    @Override public void onPartialResults(Bundle b) {}
                    @Override public void onEvent(int t, Bundle b) {}
                    @Override public void onError(int error) {
                        if (error == 12 || error == 13) languageRefused = true;   // 4.4.4: language not supported / unavailable
                        out[0] = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ? "" : null;
                        done.countDown();
                    }
                    @Override public void onResults(Bundle b) {
                        ArrayList<String> list = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        out[0] = list == null || list.isEmpty() || list.get(0) == null ? "" : list.get(0).trim();
                        done.countDown();
                    }
                });
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, MicDoctor.RATE);
                if (onDevice) i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
                if (language != null) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language);   // 4.4.4: the phone's language (en-NG, sw-KE...)
                r.startListening(i);
            } catch (Throwable t) {
                out[0] = null;
                done.countDown();
            }
        });
        Thread writer = new Thread(() -> {
            try (OutputStream o = new ParcelFileDescriptor.AutoCloseOutputStream(writeSide)) {
                byte[] buf = new byte[pcm.length * 2 + MicDoctor.RATE * 2];   // the turn, then ~0.5 s of silence to end it
                for (int i = 0; i < pcm.length; i++) { buf[2 * i] = (byte) (pcm[i] & 0xFF); buf[2 * i + 1] = (byte) ((pcm[i] >> 8) & 0xFF); }
                o.write(buf);
            } catch (Exception ignored) { }
        }, "phone-stt-feed");
        writer.start();
        try { done.await(timeoutMs, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) { }
        main.post(() -> { if (holder[0] != null) try { holder[0].destroy(); } catch (Throwable ignored) { } });
        try { readSide.close(); } catch (Exception ignored) { }
        return out[0];
    }
}
