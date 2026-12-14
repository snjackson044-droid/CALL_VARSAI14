package com.snjackson.callvars;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 4.4.18 "Get his answer ready while I'm still talking". When the person pauses mid-turn (about a second, well before the
 * "Wait after you stop talking" time is up), the words so far are written down and, for a simple spoken question, a short
 * answer is drafted with no tools and without touching the conversation history. If the turn then ends with no more
 * speech, the call reuses that transcript (no second speech-to-text) and, when the draft fits, speaks it at once. If the
 * person keeps talking, the next pause takes a new snapshot and the old one is simply never used.
 *
 * It never makes him speak earlier: the turn still ends only after the full wait.
 */
final class EarlyIntent {
    static final class Result {
        final int talkMs;
        volatile String text;
        volatile double conf = Double.NaN;
        volatile String model;
        volatile Exception error;
        volatile String draft;
        volatile boolean cancelled;
        volatile Future<?> sttJob;
        volatile Future<?> draftJob;
        Result(int talkMs) { this.talkMs = talkMs; }

        /** The draft, waiting up to ms for it; null when there is none (or it isn't ready). */
        String draft(long ms) {
            Future<?> f = draftJob;
            if (f == null) return null;
            try { f.get(ms, TimeUnit.MILLISECONDS); } catch (Exception e) { return null; }
            return draft;
        }
    }

    private final java.util.function.Supplier<AiClient> aiRef;
    private final ExecutorService stt = Executors.newSingleThreadExecutor();
    private final ExecutorService think = Executors.newSingleThreadExecutor();
    private volatile Result current;
    private int snaps, lastSnapTalk;

    /** Minimum pause before a snapshot, and how much time must still be left before the wait ends. */
    static final int PAUSE_MS = 900, LEFT_MS = 700, MAX_SNAPS = 3;

    /** ai is read when needed (the conversation's AI client is set after this object is made). */
    EarlyIntent(java.util.function.Supplier<AiClient> ai) { this.aiRef = ai; }

    /** Every frame of the call's ear, after TurnTaker has seen it. */
    void feed(TurnTaker t, boolean allowed) {
        if (!allowed || !FaceSettings.early || !t.userTalking()) return;
        int silent = t.lastSilentMs(), talk = t.lastTalkMs();
        if (silent < PAUSE_MS || silent > t.endOfTurnMs - LEFT_MS) return;
        if (snaps >= MAX_SNAPS || talk < 700 || talk - lastSnapTalk < 600) return;
        AiClient ai = aiRef.get();
        if (ai == null || ai.offlineNow() || !ai.onlineConfigured()) return;
        short[] pcm = t.peekUtterance();
        if (pcm.length < TurnTaker.SAMPLE_RATE / 2) return;
        snaps++;
        lastSnapTalk = talk;
        Result old = current;
        if (old != null) old.cancelled = true;
        Result r = new Result(talk);
        current = r;
        r.sttJob = stt.submit(() -> transcribe(r, pcm));
    }

    private void transcribe(Result r, short[] pcm) {
        AiClient ai = aiRef.get();
        if (r.cancelled || ai == null) return;
        try {
            SttAudio.Prepared prep = SttAudio.prepare(pcm);
            String t = ai.transcribe(SttAudio.wav(prep.pcm, SttAudio.RATE, 1));
            r.conf = ai.lastSttConfidence;
            r.model = ai.lastSttModel;
            r.text = t == null ? "" : t.trim();
        } catch (Exception e) {
            r.error = e;
            return;
        }
        String text = r.text;
        if (text.isEmpty()) return;
        react(text);
        if (r.cancelled || !AiClient.simpleSpoken(text) || ai.hasAttachments() || !ResponseSpeed.stream) return;
        r.draftJob = think.submit(() -> {
            if (r.cancelled) return;
            try { r.draft = ai.draftQuick(text); }
            catch (Exception e) { MicDoctor.log("Early draft skipped (" + e.getClass().getSimpleName() + ")"); }
        });
    }

    private static final java.util.regex.Pattern UPBEAT = java.util.regex.Pattern.compile(
            "(?i)\\b(great|awesome|amazing|love|loved|thanks|thank you|nice|cool|happy|excited|good news|haha|lol|perfect|yay|fantastic|congrat\\w*)\\b");

    /** The words so far nudge the face: a question mark lifts the eyebrows, upbeat words get a smile. */
    private static void react(String text) {
        if (text.endsWith("?")) FaceBus.brows();
        if (UPBEAT.matcher(text).find()) FaceBus.smile(0.7f);
        FaceBus.heard(text);   // 4.4.19: laughs, concern and surprise for the Real face
    }

    /**
     * The turn just ended with talkMs of speech in it. Returns the snapshot taken at exactly that point (no speech after
     * it), waiting up to 8 s for its transcript, or null. Always clears the state for the next turn.
     */
    Result take(int talkMs) {
        Result r = current;
        current = null;
        snaps = 0;
        lastSnapTalk = 0;
        if (r == null) return null;
        if (r.talkMs != talkMs) { r.cancelled = true; return null; }
        return r;
    }

    /** Waits (worker thread) for the snapshot's transcript; null if it failed, came back empty or took too long. */
    static String transcript(Result r) {
        if (r == null) return null;
        Future<?> f = r.sttJob;
        if (f == null) return null;
        try { f.get(8, TimeUnit.SECONDS); } catch (Exception e) { return null; }
        String t = r.text;
        return r.error == null && t != null && !t.isEmpty() ? t : null;
    }

    void reset() {
        Result r = current;
        if (r != null) r.cancelled = true;
        current = null;
        snaps = 0;
        lastSnapTalk = 0;
    }

    void shutdown() {
        reset();
        stt.shutdownNow();
        think.shutdownNow();
    }
}
