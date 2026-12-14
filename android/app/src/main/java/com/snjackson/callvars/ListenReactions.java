package com.snjackson.callvars;

import java.util.Random;

/**
 * 4.4.18: how the face (and, if allowed, his little sounds) react while someone is talking, decided on the phone from the
 * microphone alone: no cloud, no words needed.
 *
 *  - The face nods now and then at natural pauses, and gives a tiny nod on a stressed word.
 *  - A rising pitch right before a pause reads as a question: eyebrows up (and no "mm-hm" over a question).
 *  - A lively voice (pitch moving a lot) gets an occasional small smile.
 *  - At a micro-pause of about 300 to 700 ms, after enough talking, it may say one soft "mm-hm" / "right" / "yeah" /
 *    "okay": Light at least 8 s apart (plus a random extra), Normal at least 6 s apart; never during words.
 *
 * Fed one 20 ms frame at a time from the ear's own loop, after its turn-taker (TurnTaker) has seen the frame.
 */
final class ListenReactions {
    /** What the conversation lets it do right now. */
    interface Out {
        /** True when a listening sound may play now (call running, he is silent, not live, clips ready...). */
        boolean canSpeak();
        void backchannel();
    }

    private final Random rnd = new Random();
    private final boolean allowSound;
    private boolean wasTalking;
    private long turnStartAt, pauseStartAt, lastBcAt = -100000, lastNodAt, nextGapMs = 8000;
    private int speechMs, speechSinceBc, pauseTargetMs;
    private boolean pauseNodded, pauseHandled, question;
    private double energyMean = -60;

    // pitch track: last voiced estimates (Hz) with their times
    private final float[] pitch = new float[64];
    private final long[] pitchAt = new long[64];
    private int pitchPos, pitchFill;
    private final short[] win = new short[640];   // last 40 ms at 16 kHz
    private final float[] ds = new float[320];     // the same, at 8 kHz

    ListenReactions(boolean allowSound) { this.allowSound = allowSound; }

    void feed(short[] frame, int n, TurnTaker t, long now, Out out) {
        if (n <= 0) return;
        int ms = n * 1000 / TurnTaker.SAMPLE_RATE;
        double level = t.levelDb(), floor = t.noiseDb();
        boolean talking = t.userTalking();
        boolean loud = level > -150 && level > floor + t.speechAboveNoiseDb && level > t.minSpeechDb;
        FaceBus.userLevel(level, floor, talking);

        if (talking && !wasTalking) {   // a new turn
            turnStartAt = now;
            speechMs = 0;
            speechSinceBc = 0;
            pauseStartAt = 0;
            pitchFill = 0;
            energyMean = level;
        }
        if (!talking) {
            wasTalking = false;
            pauseStartAt = 0;
            return;
        }
        wasTalking = true;

        if (loud) {
            speechMs += ms;
            speechSinceBc += ms;
            pauseStartAt = 0;
            trackPitch(frame, n, now);
            energyMean = energyMean * 0.97 + level * 0.03;
            // a tiny nod on a clearly stressed word, not too often
            if (level > energyMean + 7 && speechMs > 1200 && now - lastNodAt > 2600) {
                lastNodAt = now;
                FaceBus.nod(0.25f);
            }
            return;
        }

        // A frame that isn't "speech" to the turn-taker but is still close to the voice's own level (a soft syllable, or a
        // noise floor that crept up during a long stretch of talk) is not a pause either: wait for clearly quiet frames.
        if (level > -150 && level > energyMean - 10) return;

        // quiet frame inside the turn: a pause
        if (pauseStartAt == 0) {
            pauseStartAt = now;
            pauseTargetMs = 300 + rnd.nextInt(400);   // 300..700 ms
            pauseNodded = false;
            pauseHandled = false;
            question = risingPitch(now);
            if (question && speechMs > 600) FaceBus.brows();
            else if (lively(now) && rnd.nextInt(3) == 0) FaceBus.smile(0.45f);
        }
        long pauseMs = now - pauseStartAt;
        if (!pauseNodded && pauseMs >= 250 && speechMs >= 1000 && now - lastNodAt > 1200) {
            pauseNodded = true;
            if (rnd.nextFloat() < 0.55f) { lastNodAt = now; FaceBus.nod(0.45f); }
        }
        if (!pauseHandled && pauseMs >= pauseTargetMs) {
            pauseHandled = true;
            if (pauseMs > 700) return;   // a long pause is not a backchannel moment
            int lvl = FaceSettings.reactions;
            if (!allowSound || lvl == FaceSettings.OFF || question) return;
            if (speechSinceBc < 1800 || now - turnStartAt < 2000 || now - lastBcAt < nextGapMs) return;
            float chance = lvl == FaceSettings.NORMAL ? 0.7f : 0.45f;
            if (rnd.nextFloat() >= chance || !out.canSpeak()) return;
            out.backchannel();
            lastBcAt = now;
            speechSinceBc = 0;
            nextGapMs = lvl == FaceSettings.NORMAL ? 6000 + rnd.nextInt(2000) : 8000 + rnd.nextInt(4000);
            lastNodAt = now;
            FaceBus.nod(0.7f);
        }
    }

    /** A rough pitch estimate for this frame (normalized autocorrelation at 8 kHz, 80 to 400 Hz). */
    private void trackPitch(short[] frame, int n, long now) {
        int keep = win.length - n;
        if (keep < 0) return;
        System.arraycopy(win, n, win, 0, keep);
        System.arraycopy(frame, 0, win, keep, n);
        int m = win.length / 2;
        for (int i = 0; i < m; i++) ds[i] = (win[2 * i] + win[2 * i + 1]) * 0.5f;
        int best = -1;
        double bestR = 0.5;
        for (int lag = 20; lag <= 100; lag++) {
            double xy = 0, xx = 0, yy = 0;
            for (int i = 0; i + lag < m; i++) {
                float x = ds[i], y = ds[i + lag];
                xy += x * y;
                xx += x * x;
                yy += y * y;
            }
            if (xx <= 0 || yy <= 0) continue;
            double r = xy / Math.sqrt(xx * yy);
            if (r > bestR) { bestR = r; best = lag; }
        }
        if (best < 0) return;
        pitch[pitchPos] = 8000f / best;
        pitchAt[pitchPos] = now;
        pitchPos = (pitchPos + 1) % pitch.length;
        if (pitchFill < pitch.length) pitchFill++;
    }

    /** Voiced estimates from the last ms, oldest first. */
    private float[] recent(long now, long ms) {
        float[] tmp = new float[pitchFill];
        int k = 0;
        for (int j = pitchFill; j >= 1; j--) {
            int i = (pitchPos - j + pitch.length) % pitch.length;
            if (now - pitchAt[i] <= ms) tmp[k++] = pitch[i];
        }
        return java.util.Arrays.copyOf(tmp, k);
    }

    private static float median(float[] a, int from, int to) {
        if (to <= from) return 0;
        float[] c = java.util.Arrays.copyOfRange(a, from, to);
        java.util.Arrays.sort(c);
        return c[c.length / 2];
    }

    /** The voice went up at the end (about 15 % or more): sounds like a question. */
    private boolean risingPitch(long now) {
        float[] p = recent(now, 1600);
        if (p.length < 12) return false;
        float end = median(p, p.length - 5, p.length);
        float before = median(p, 0, p.length - 8);
        return before > 0 && end / before > 1.15f;
    }

    /** The pitch moved around a lot in the last couple of seconds: an animated, upbeat delivery. */
    private boolean lively(long now) {
        float[] p = recent(now, 2500);
        if (p.length < 20) return false;
        double sum = 0, sq = 0;
        for (float v : p) { sum += v; sq += v * v; }
        double mean = sum / p.length, sd = Math.sqrt(Math.max(0, sq / p.length - mean * mean));
        return mean > 0 && sd / mean > 0.22;
    }
}
