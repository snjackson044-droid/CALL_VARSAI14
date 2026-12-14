package com.snjackson.callvars;

/**
 * 4.4.18 Face and reactions: one place where the conversation tells the animated face what is going on (his mood, a nod,
 * a raised eyebrow, a small smile, being interrupted, how loud the person is talking, and how loud his own voice is right
 * now for the lip-sync). Every face that is showing (the Face screen, the bubble on the call screen, the stream picture)
 * reads from here when it draws, so the conversation code only ever makes one small call and never waits for a view.
 *
 * Everything here is plain volatile fields and timestamps: safe to set from the audio thread, cheap to read 30 times a
 * second, and nothing is allocated per frame except the short lip-sync timeline.
 */
final class FaceBus {
    private FaceBus() { }

    static final int IDLE = 0, LISTENING = 1, THINKING = 2, SPEAKING = 3, INTERRUPTED = 4;

    /** His conversation mood (the same values as FaceView: IDLE, LISTENING, THINKING, SPEAKING), plus INTERRUPTED. */
    static volatile int mood = IDLE;
    static volatile long moodAt;
    /** A conversation (call or wake-word talk) is running. */
    static volatile boolean callActive;

    static volatile long nodAt = -100000;
    static volatile float nodStrength;
    static volatile long browAt = -100000;
    static volatile long smileAt = -100000;
    static volatile float smileStrength;
    static volatile long glanceAt = -100000;
    static volatile long interruptedAt = -100000;
    /** He is holding back because the person started talking over him (ducked, not yet stopped). */
    static volatile long attentiveAt = -100000;

    /** The person's voice level right now, 0..1 above the room, and when it was last set. */
    static volatile float userLevel;
    static volatile long userLevelAt;
    /** The person is in the middle of a turn. */
    static volatile boolean userTalking;

    /** He is talking (any voice). With no fresh amplitude, the face moves its mouth from word timing instead. */
    static volatile boolean talking;
    static volatile long wordAt;

    static long now() { return android.os.SystemClock.uptimeMillis(); }

    static void mood(int m) {
        if (m == mood && m != INTERRUPTED) return;
        // An interruption holds the attentive look for a moment, then the next mood the conversation sets takes over.
        mood = m;
        moodAt = now();
        if (m == THINKING) glanceAt = moodAt;
        if (m != SPEAKING) talking = false;
    }

    static void nod(float strength) {
        long t = now();
        if (t - nodAt < 450 && strength <= nodStrength) return;   // one nod at a time
        nodStrength = Math.max(0.15f, Math.min(1f, strength));
        nodAt = t;
    }

    static void nod() { nod(0.6f); }
    static void brows() { browAt = now(); }
    static void smile(float strength) { smileStrength = Math.max(0.1f, Math.min(1f, strength)); smileAt = now(); }
    static void glance() { glanceAt = now(); }

    /** The person talked over him and he stopped: a still, attentive look. */
    static void interrupted() {
        long t = now();
        interruptedAt = t;
        talking = false;
        clearMouth();
        mood = INTERRUPTED;
        moodAt = t;
    }

    /** The person may be starting to talk over him (his voice is turned down while that is decided). */
    static void attentive(boolean on) { attentiveAt = on ? now() : -100000; }

    static void userLevel(double db, double floorDb, boolean talkingNow) {
        float v = (float) ((db - floorDb - 6) / 30.0);
        userLevel = Math.max(0f, Math.min(1f, v));
        userLevelAt = now();
        userTalking = talkingNow;
    }

    static void talking(boolean on) {
        talking = on;
        if (!on) clearMouth();
    }

    static void word() { wordAt = now(); talking = true; }

    // ---- lip-sync: a short timeline of his own voice's loudness, filled from the audio as it goes out ----

    private static final int SLOTS = 512;            // 20 ms slots: about 10 s ahead
    private static final long[] slotAt = new long[SLOTS];
    private static final float[] slotLevel = new float[SLOTS];
    private static int head;
    private static long writeEnd;                     // when the audio queued so far ends (uptime ms)

    static synchronized void clearMouth() {
        java.util.Arrays.fill(slotAt, 0);
        writeEnd = 0;
    }

    /**
     * 16-bit little-endian mono PCM bytes that are being written to a player now. latencyMs is roughly how far behind
     * the write the sound comes out (the player's buffer).
     */
    static void pcmOut(byte[] b, int len, int rate, int latencyMs) {
        if (b == null || len < 2 || rate <= 0) return;
        int step = Math.max(2, rate / 50) * 2;    // 20 ms in bytes
        long t = now() + latencyMs;
        synchronized (FaceBus.class) {
            long start = Math.max(t, writeEnd);
            for (int off = 0; off + 1 < len; off += step) {
                int end = Math.min(len, off + step);
                double sum = 0;
                int n = 0;
                for (int i = off; i + 1 < end; i += 2) {
                    int s = (short) ((b[i] & 0xFF) | (b[i + 1] << 8));
                    sum += (double) s * s;
                    n++;
                }
                put(start, level(sum, n));
                start += Math.max(1, n * 1000L / rate);
            }
            writeEnd = start;
        }
    }

    /** A whole clip of 16-bit PCM that starts playing about now (the live-stream voice). */
    static void pcmClip(short[] pcm, int rate) {
        if (pcm == null || pcm.length == 0 || rate <= 0) return;
        int step = Math.max(1, rate / 50);
        synchronized (FaceBus.class) {
            long start = Math.max(now() + 40, writeEnd);
            for (int off = 0; off < pcm.length; off += step) {
                int end = Math.min(pcm.length, off + step);
                double sum = 0;
                for (int i = off; i < end; i++) sum += (double) pcm[i] * pcm[i];
                put(start, level(sum, end - off));
                start += Math.max(1, (end - off) * 1000L / rate);
            }
            writeEnd = start;
        }
    }

    /** A loudness reading taken right now (from the system's visualizer on a playing file). */
    static void levelNow(float rms01) {
        synchronized (FaceBus.class) {
            long t = now();
            put(t, Math.max(0f, Math.min(1f, rms01)));
            writeEnd = Math.max(writeEnd, t + 20);
        }
    }

    private static float level(double sum, int n) {
        if (n <= 0) return 0f;
        double rms = Math.sqrt(sum / n) / 32768.0;
        double db = 20 * Math.log10(rms + 1e-9);
        // -50 dBFS = closed, -12 dBFS and louder = wide open
        return (float) Math.max(0, Math.min(1, (db + 50) / 38.0));
    }

    private static void put(long at, float v) {
        slotAt[head] = at;
        slotLevel[head] = v;
        head = (head + 1) % SLOTS;
    }

    /** His voice loudness (0..1) at time t, or -1 when no audio reading covers t (then the face animates from words). */
    static synchronized float mouthAt(long t) {
        float best = -1;
        long bestAt = Long.MIN_VALUE;
        for (int i = 0; i < SLOTS; i++) {
            long a = slotAt[i];
            if (a == 0 || a > t || t - a > 60) continue;
            if (a > bestAt) { bestAt = a; best = slotLevel[i]; }
        }
        return best;
    }

    // ---- the system visualizer on a playing file (his natural voice as MP3), best effort ----

    private static android.media.audiofx.Visualizer viz;
    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Runnable vizTick = new Runnable() {
        @Override public void run() {
            android.media.audiofx.Visualizer v = viz;
            if (v == null) return;
            if (!talking && mood != SPEAKING) { unwatch(); return; }   // he finished: stop polling
            try {
                android.media.audiofx.Visualizer.MeasurementPeakRms m = new android.media.audiofx.Visualizer.MeasurementPeakRms();
                if (v.getMeasurementPeakRms(m) == android.media.audiofx.Visualizer.SUCCESS) {
                    // mRms is in millibels, -9600 (silence) .. 0
                    levelNow((float) ((m.mRms / 100.0 + 50) / 38.0));
                }
            } catch (Throwable ignored) { }
            main.postDelayed(this, 40);
        }
    };

    /** Follows the loudness of a MediaPlayer that just started (needs the microphone permission; silently skipped otherwise). */
    static void watchPlayer(android.media.MediaPlayer mp) {
        if (mp == null || !FaceSettings.on) return;
        main.post(() -> {
            unwatch();
            try {
                android.media.audiofx.Visualizer v = new android.media.audiofx.Visualizer(mp.getAudioSessionId());
                v.setMeasurementMode(android.media.audiofx.Visualizer.MEASUREMENT_MODE_PEAK_RMS);
                v.setEnabled(true);
                viz = v;
                main.post(vizTick);
            } catch (Throwable ignored) { viz = null; }
        });
    }

    static void unwatch() {
        main.removeCallbacks(vizTick);
        android.media.audiofx.Visualizer v = viz;
        viz = null;
        if (v != null) try { v.setEnabled(false); v.release(); } catch (Throwable ignored) { }
    }
}
