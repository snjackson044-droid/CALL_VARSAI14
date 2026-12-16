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
        if (m != SPEAKING) { talking = false; textPause(); }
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
        textRunning = false;
        clearMouth();
        SimliFace.skip();                                 // 4.4.25: the realistic face stops too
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
        if (on) textGo();
        if (!on) { clearMouth(); textPause(); }
    }

    static void word() { wordAt = now(); talking = true; textGo(); }

    // ---- 4.4.19: expressions for the Real face (laugh, concern, surprise, stressed words) and visemes from his text ----

    static volatile long laughAt = -100000, concernAt = -100000, surpriseAt = -100000, emphasisAt = -100000;
    static volatile float laughStrength = 1f, concernStrength = 1f;

    static void laugh(float strength) {
        long t = now();
        if (t - concernAt < 6000) return;                 // never laugh right after something sad
        laughStrength = Math.max(0.3f, Math.min(1f, strength));
        laughAt = t;
    }
    static void concern(float strength) {
        long t = now();
        concernStrength = Math.max(0.3f, Math.min(1f, strength));
        concernAt = t;
        if (t - laughAt < 2500) laughAt = -100000;        // a sad word stops a laugh
    }
    static void surprise() { surpriseAt = now(); }
    static void emphasis() { emphasisAt = now(); }

    static final int V_REST = 0, V_MM = 1, V_FV = 2, V_OH = 3, V_EE = 4, V_AH = 5, V_AAH = 6;
    /** How far his voice has got through the reply text, in characters: set exactly by word timing when the voice
     *  reports it, otherwise estimated at a normal speaking rate from when he started. */
    private static volatile String replyText = "";
    private static volatile int basePos, toneDone;
    private static volatile long baseAt;
    private static volatile boolean textRunning;
    static final float CHARS_PER_MS = 0.0145f;           // about 14.5 characters a second

    /** The text he is about to say (append = another part of the same reply). */
    static void replyText(String text, boolean append) {
        if (text == null) text = "";
        synchronized (FaceBus.class) {
            if (!append) { basePos = 0; toneDone = 0; textRunning = false; }
            replyText = text;
        }
    }

    /** His voice just reached [start, end) of the reply text (word timing from the system voice). */
    static void spokenWord(int start, int end) {
        synchronized (FaceBus.class) { basePos = start; baseAt = now(); textRunning = true; }
    }

    /** First sign his voice is coming out: the text position starts moving. */
    private static void textGo() {
        if (!textRunning && !replyText.isEmpty()) { baseAt = now(); textRunning = true; }
    }

    /** His voice paused (end of a part): keep the place in the text so the next part carries on from there. */
    private static void textPause() {
        synchronized (FaceBus.class) {
            if (textRunning) {
                int p = basePos + (int) Math.max(0, (now() - baseAt) * CHARS_PER_MS);
                basePos = Math.min(p, replyText.length());
            }
            textRunning = false;
        }
    }

    /** Character index he is saying at time t, or -1 when no text is running. */
    static int textPos(long t) {
        String r = replyText;
        if (!textRunning || r.isEmpty() || !(talking || mood == SPEAKING)) return -1;
        int p = basePos + (int) Math.max(0, (t - baseAt) * CHARS_PER_MS);
        // word timing may lag; never run more than ~2 words past the last exact report
        return p >= r.length() ? -1 : p;
    }

    /** The mouth shape for the letter he is saying at t, or -1. */
    static int visemeAt(long t) {
        int p = textPos(t);
        if (p < 0) return -1;
        String r = replyText;
        char c = Character.toLowerCase(r.charAt(p));
        char n = p + 1 < r.length() ? Character.toLowerCase(r.charAt(p + 1)) : ' ';
        return viseme(c, n);
    }

    static int viseme(char c, char next) {
        switch (c) {
            case 'm': case 'b': case 'p': return V_MM;
            case 'f': case 'v': return V_FV;
            case 'o': case 'u': case 'w': case 'q': return V_OH;
            case 'e': case 'i': case 'y': return V_EE;
            case 'a': return V_AAH;
            case 'c': case 's': return next == 'h' ? V_EE : V_AH;   // "ch", "sh": teeth
            case 'j': case 'z': case 'x': return V_EE;
            default:
                if (Character.isLetterOrDigit(c)) return V_AH;
                return V_REST;                                      // space / punctuation: lips come together
        }
    }

    private static final java.util.regex.Pattern WORD = java.util.regex.Pattern.compile("[\\p{L}\\p{N}']+");
    private static final java.util.Set<String> LAUGH = set("haha", "hahaha", "hahahaha", "ha", "heh", "hehe", "lol", "lmao", "lmfao", "rofl");
    private static final java.util.Set<String> GOOD = set("great", "awesome", "amazing", "love", "loved", "glad", "nice", "cool", "happy",
            "excited", "perfect", "yay", "fantastic", "congrats", "congratulations", "wonderful", "beautiful", "fun", "funny", "thanks",
            "welcome", "sweet", "dope", "fire", "lit", "proud", "enjoy", "delicious", "brilliant", "excellent", "good");
    private static final java.util.Set<String> SAD = set("sorry", "unfortunately", "sadly", "sad", "worried", "worry", "sick", "hurt",
            "pain", "terrible", "awful", "loss", "lost", "died", "death", "passed", "funeral", "problem", "trouble", "afraid", "scared",
            "careful", "bad", "wrong", "failed", "broke", "broken", "stressed", "tough", "hard", "rough", "miss", "crash", "accident", "emergency");
    private static final java.util.Set<String> WOW = set("wow", "whoa", "woah", "omg", "really", "seriously", "no way", "dang", "damn", "geez");
    private static final java.util.Set<String> STRESS = set("really", "very", "so", "totally", "absolutely", "definitely", "never", "always",
            "huge", "best", "exactly", "seriously", "everything", "nothing", "only", "most", "super", "important", "must", "need");

    private static java.util.Set<String> set(String... w) { return new java.util.HashSet<>(java.util.Arrays.asList(w)); }

    /** Fires the expressions for the words his voice has finished saying since last time. Called by the Real face each frame. */
    static void advanceTone(long t) {
        int p = textPos(t);
        String r = replyText;
        if (p < 0 || r.isEmpty()) return;
        int from = Math.max(0, Math.min(toneDone, r.length()));
        if (p <= from) return;
        java.util.regex.Matcher m = WORD.matcher(r);
        m.region(from, r.length());                       // from is always the end of a word already handled
        int done = from;
        while (m.find()) {
            if (m.end() > p + 1) break;                    // not finished saying this one yet
            char after = m.end() < r.length() ? r.charAt(m.end()) : ' ';
            toneWord(m.group().toLowerCase(java.util.Locale.US), m.group(), after, true);
            done = m.end();
        }
        synchronized (FaceBus.class) { if (done > toneDone) toneDone = done; }
    }

    private static void toneWord(String w, String raw, char after, boolean his) {
        if (LAUGH.contains(w)) { laugh(his ? 1f : 0.6f); return; }
        if (SAD.contains(w)) { concern(his ? 0.9f : 0.7f); return; }
        if (WOW.contains(w) && (after == '!' || after == '?' || "wow".equals(w) || "whoa".equals(w) || "woah".equals(w) || "omg".equals(w))) {
            surprise(); return;
        }
        if (GOOD.contains(w)) smile(his ? 0.85f : 0.6f);
        boolean caps = raw.length() > 1 && raw.equals(raw.toUpperCase(java.util.Locale.US)) && !raw.equals(raw.toLowerCase(java.util.Locale.US));
        if (his && (after == '!' || caps || STRESS.contains(w))) emphasis();
        if (after == '?' && his) brows();
    }

    /** What the person has said so far in this turn (the early transcript): smiles, laughs, concern and surprise. */
    static void heard(String text) {
        if (text == null || text.isEmpty()) return;
        String tail = text.length() > 160 ? text.substring(text.length() - 160) : text;
        java.util.regex.Matcher m = WORD.matcher(tail);
        while (m.find()) {
            char after = m.end() < tail.length() ? tail.charAt(m.end()) : ' ';
            toneWord(m.group().toLowerCase(java.util.Locale.US), m.group(), after, false);
        }
    }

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
        SimliFace.pcm(b, len, rate);                      // 4.4.25: the realistic face gets the same voice
        textGo();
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
        SimliFace.pcm(pcm, rate);                         // 4.4.25
        textGo();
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

    /** 4.4.25: his voice as an audio file that is starting to play now (sent to the realistic face). */
    static void voiceFile(java.io.File f) { if (f != null && FaceSettings.faceMode == FaceMode.SIMLI) SimliFace.file(f.getAbsolutePath()); }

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
