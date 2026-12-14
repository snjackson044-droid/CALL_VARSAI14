package com.snjackson.callvars;

import android.content.Context;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 4.4.13 Live Studio's room ear. While live, he keeps listening and answering out loud.
 *
 * Before 4.4.13 going live paused the wake word ("the stream has the mic") and nothing else listened unless a call was
 * running, so on stream he never heard or answered anyone. Now one microphone capture (the stream's own, in StudioMixer,
 * or the call's microphone when a call runs) feeds both the encoder and this ear: no second recorder ever fights for the mic.
 *
 * It hears everyone the phone's mic hears (people in the room, a speakerphone caller), cuts the audio into turns at
 * pauses, writes each turn down (the call's cloud speech-to-text, the phone's recognizer as backup), labels who spoke
 * (Speaker 1, 2, ... by voice, best effort), and keeps a rolling transcript plus a running summary for the whole session.
 *
 * When he speaks (see {@link #decide}):
 *  - Called by name ("Call Vars, ..."), or a question right after he spoke (a follow-up): he answers, with his full brain.
 *  - Another question: a quick check whether it's for him / the room and he has something useful; answers if so.
 *  - Otherwise, now and then (after a few turns, 60 s since his last unprompted line), a quick check whether he has
 *    something genuinely useful to add; usually he stays quiet.
 *  - Never while someone is talking: he waits for a pause and gives up on an unprompted line if the talk moved on.
 *  - Never while "Mute him" is on, and never two unprompted lines without someone else talking in between.
 * Echo-safe: while his voice is coming out of the phone speaker (and ~0.8 s after), the ear ignores the mic, so he never
 * answers himself; with "I'm on headphones" on, someone talking over him for a moment stops him (barge-in).
 */
final class LiveRoomEar implements StudioMixer.RoomEar {
    private static final int RATE = TurnTaker.SAMPLE_RATE;   // 16 kHz
    private static final int FRAME = RATE / 50;             // 20 ms

    private final Context ctx;
    private final Features.Host host;
    private final StudioMixer mixer;
    private final LinkedBlockingQueue<short[]> in = new LinkedBlockingQueue<>(400);
    private final ExecutorService stt = Executors.newSingleThreadExecutor();
    private final ExecutorService think = Executors.newSingleThreadExecutor();
    private final RoomSpeakers speakers = new RoomSpeakers();

    private volatile boolean running;
    private Thread thread;
    private long started;

    // Transcript: whole session (capped), turns as "[m:ss] Speaker 1: text".
    private final StringBuilder transcript = new StringBuilder();
    private final List<String[]> turns = new ArrayList<>();   // {who, text}
    private volatile String summary = "";
    private int turnsSinceSummary;
    private volatile int turnSeq;
    private volatile int humanTurnsSinceHim;
    private volatile String lastHisLine = "";
    private volatile long lastHisLineAt, lastUnpromptedAt, lastHimAt;
    private volatile boolean unpromptedLast;
    private volatile boolean judging;
    private final java.util.concurrent.atomic.AtomicInteger pendingAddressed = new java.util.concurrent.atomic.AtomicInteger();

    // Room state from the audio thread.
    private volatile boolean roomTalking;
    private volatile long lastRoomVoiceAt;
    private volatile String state = "";

    LiveRoomEar(Context ctx, Features.Host host, StudioMixer mixer) {
        this.ctx = ctx.getApplicationContext();
        this.host = host;
        this.mixer = mixer;
    }

    boolean running() { return running; }

    private String name() { return host.prefs().getString("name", AppVoice.DEFAULT_NAME); }

    private String elapsed() {
        long s = (System.currentTimeMillis() - started) / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    /** One line for Live Studio's stats: what the ear is doing. */
    String status() { return state; }

    // ===================================================================== start / stop

    void start() {
        if (running) return;
        boolean canWrite = host.ai().canTranscribe() || PhoneStt.canTakeRecordedAudio(ctx);
        running = true;
        started = System.currentTimeMillis();
        synchronized (transcript) { transcript.setLength(0); turns.clear(); }
        summary = "";
        turnsSinceSummary = 0;
        humanTurnsSinceHim = 0;
        lastHisLine = "";
        lastHisLineAt = lastUnpromptedAt = lastHimAt = 0;
        unpromptedLast = false;
        speakers.reset();
        in.clear();
        state = canWrite ? "Listening to the room" : "Can't write down speech: add an AI key in Settings";
        LiveConversation.onStreamLine = this::heardHim;
        LiveConversation.roomEar = canWrite;
        if (canWrite) mixer.ear = this;
        thread = new Thread(this::loop, "room-ear");
        thread.start();
        MicDoctor.log("Room ear on (live)" + (canWrite ? "" : ": no speech-to-text available"));
    }

    void stop() {
        if (!running) return;
        running = false;
        mixer.ear = null;
        LiveConversation.roomEar = false;
        LiveConversation.onStreamLine = null;
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
        in.clear();
        state = "";
        String text;
        synchronized (transcript) { text = transcript.toString(); }
        long startedAt = started;
        int count = turnCount();
        MicDoctor.log("Room ear off: " + count + " turns written down");
        if (text.trim().isEmpty()) return;
        String sum = summary;
        think.execute(() -> {
            try {
                String title = "Live stream conversation " + new java.text.SimpleDateFormat("MMM d, h:mm a", Locale.US).format(new java.util.Date(startedAt));
                HistoryDb.get(ctx).session("live", title, (sum.isEmpty() ? "" : "SUMMARY\n" + sum + "\n\n") + "TRANSCRIPT\n" + text, "live,transcript");
            } catch (Exception ignored) { }
        });
    }

    private int turnCount() { synchronized (transcript) { return turns.size(); } }

    // ===================================================================== audio (from StudioMixer's thread)

    @Override
    public void pcm(short[] mono, int n, int rate) {
        if (!running || n <= 0) return;
        short[] down = downsample(mono, n, rate);
        if (!in.offer(down)) { in.poll(); in.offer(down); }   // never block the stream's audio thread
    }

    /** Gentle low-pass, then linear resample to 16 kHz (speech-to-text only needs up to ~8 kHz). */
    static short[] downsample(short[] s, int n, int rate) {
        short[] part = new short[n];
        if (rate > RATE && n > 2) {
            part[0] = s[0];
            for (int i = 1; i < n - 1; i++) part[i] = (short) ((s[i - 1] + 2 * s[i] + s[i + 1]) / 4);
            part[n - 1] = s[n - 1];
        } else System.arraycopy(s, 0, part, 0, n);
        return StudioAudio.resample(part, rate, RATE);
    }

    private void loop() {
        TurnTaker tt = new TurnTaker();
        ListenReactions faceReact = new ListenReactions(false);   // 4.4.18: the face reacts while live; no sounds into the stream
        tt.endOfTurnMs = 750;            // a natural pause between people (4.4.15: 650 ms with Reply speed Fast, below).
                                         // 4.4.16: this only splits the room's transcript into turns; a direct question
                                         // still waits the user's "Wait after you stop talking" before he answers (decide)
        tt.maxUtteranceMs = 20000;
        short[] frame = new short[FRAME];
        short[] pend = new short[RATE];
        int pendLen = 0;
        long hisTail = 0;
        while (running) {
            short[] b;
            try { b = in.poll(250, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { break; }
            if (b == null) continue;
            if (pendLen + b.length > pend.length) pendLen = 0;   // shouldn't happen; drop rather than grow
            System.arraycopy(b, 0, pend, pendLen, b.length);
            pendLen += b.length;
            int off = 0;
            while (pendLen - off >= FRAME) {
                System.arraycopy(pend, off, frame, 0, FRAME);
                off += FRAME;
                long now = System.currentTimeMillis();
                boolean him = mixer.herAudible();
                if (him) hisTail = now + 800;
                boolean headphones = mixer.headphones;
                // 4.4.15: Reply speed Fast ends a turn after 0.65 s of quiet (the short-fragment grace still joins "so..." + the rest)
                tt.endOfTurnMs = ResponseSpeed.replyFast ? ResponseSpeed.FAST_ENDPOINT_MS : 750;
                tt.shortGraceMs = ResponseSpeed.shortGraceMs();
                // Echo-safe: on the loudspeaker the mic hears his voice, so it's ignored while he talks (and its tail).
                if (!headphones && (him || now < hisTail || Backchannels.ownAudio(now))) java.util.Arrays.fill(frame, (short) 0);
                int e = tt.feed(frame, FRAME, him, him);
                faceReact.feed(frame, FRAME, tt, now, NO_SOUND);   // 4.4.18
                roomTalking = tt.userTalking();
                if (roomTalking) lastRoomVoiceAt = now;
                switch (e) {
                    case TurnTaker.USER_STARTED:
                        host.ai().warmUp();   // 4.4.15: connection ready before the speech-to-text upload
                        break;
                    case TurnTaker.BARGE_IN:
                        if (headphones && him) {   // someone talked over him: he stops (headphones only, no echo there)
                            MicDoctor.log("Room ear: someone talked over him; he stopped");
                            host.hush();
                        }
                        break;
                    case TurnTaker.USER_FINISHED: {
                        short[] pcm = tt.takeUtterance();
                        double floor = tt.noiseDb();
                        int talked = tt.lastTalkMs();
                        long spokeEnd = now - tt.lastSilentMs();   // 4.4.15 timing
                        if (pcm != null && pcm.length > RATE / 5) stt.execute(() -> writeDown(pcm, floor, talked, spokeEnd));
                        break;
                    }
                    default: break;
                }
            }
            if (off > 0) { System.arraycopy(pend, off, pend, 0, pendLen - off); pendLen -= off; }
        }
    }

    // ===================================================================== speech-to-text and the transcript

    private void writeDown(short[] pcm, double floor, int talkMs, long spokeEnd) {
        if (!running) return;
        long sttAt = System.currentTimeMillis();
        SttAudio.Prepared prep = SttAudio.prepare(pcm);
        String text = "";
        try {
            if (host.ai().canTranscribe()) {
                String t = host.ai().transcribe(SttAudio.wav(prep.pcm, SttAudio.RATE, 1));
                text = t == null ? "" : t.trim();
            }
        } catch (Exception e) {
            MicDoctor.sttError("room ear", e);
        }
        double db = Phantom.speechDb(pcm);
        if (text.isEmpty() && db > -60 && db > floor + 8) {
            String p = PhoneStt.transcribePcm(ctx, prep.pcm, Math.max(3000, Math.min(6000, talkMs + 2500)));
            if (p != null) text = p.trim();
        }
        if (!running || text.isEmpty() || LiveConversation.garbled(text) || Phantom.isPhantom(text, pcm, floor)) return;
        // His own voice coming back through the mic is not someone in the room.
        if (System.currentTimeMillis() - lastHisLineAt < 6000 && LiveConversation.echoOf(text, lastHisLine)) return;
        long sttMs = System.currentTimeMillis() - sttAt;
        String who = speakers.label(ctx, pcm);
        addTurn(who, text, false);
        state = who + ": " + Ui.clip(text, 80);
        decide(who, text, spokeEnd, sttMs);
    }

    /** Called (stream thread) with each line he said on the stream. */
    private void heardHim(String line) {
        if (!running || line == null || line.trim().isEmpty()) return;
        lastHisLine = line;
        lastHisLineAt = System.currentTimeMillis();
        lastHimAt = lastHisLineAt;
        humanTurnsSinceHim = 0;
        addTurn(name(), line.trim(), true);
    }

    private void addTurn(String who, String text, boolean his) {
        synchronized (transcript) {
            String[] last = turns.isEmpty() ? null : turns.get(turns.size() - 1);
            if (last != null && last[0].equals(who) && his) {
                // his streamed sentences join one turn
                last[1] = last[1] + " " + text;
                transcript.append(' ').append(text);
            } else {
                turns.add(new String[]{who, text});
                if (transcript.length() > 0) transcript.append('\n');
                transcript.append('[').append(elapsed()).append("] ").append(who).append(": ").append(text);
            }
            if (transcript.length() > 200_000) transcript.delete(0, transcript.indexOf("\n", 20_000) + 1);   // summary keeps the old part
            while (turns.size() > 400) turns.remove(0);
        }
        if (!his) { turnSeq++; humanTurnsSinceHim++; }
        if (++turnsSinceSummary >= 15) { turnsSinceSummary = 0; think.execute(this::updateSummary); }
    }

    private String recent(int chars) {
        synchronized (transcript) {
            int s = Math.max(0, transcript.length() - chars);
            int nl = s == 0 ? 0 : transcript.indexOf("\n", s);
            return transcript.substring(nl < 0 ? s : (s == 0 ? 0 : nl + 1));
        }
    }

    private void updateSummary() {
        if (!running || !host.ai().onlineConfigured()) return;
        try {
            String r = host.ai().complete("You keep a short running summary of a live stream's spoken conversation (people near the phone "
                    + "and an AI co-host named " + name() + "). Merge the old summary with the newest transcript: who's there (by speaker label), "
                    + "topics, questions asked, anything promised or decided. At most 120 words, plain text. Never record personal "
                    + "information, passwords or numbers like card numbers.", "Old summary: " + (summary.isEmpty() ? "(none)" : summary)
                    + "\n\nNewest transcript:\n" + recent(5000));
            if (r != null && !r.trim().isEmpty()) summary = Ui.clip(r.trim(), 1200);
        } catch (Exception ignored) { }
    }

    /** The room context that goes to the AI with an answer (never shown or spoken). */
    String contextNote(String who) {
        return "\n\n[LIVE ROOM: you're live on stream and hear everyone near the phone's mic; speaker labels are guesses from voices. "
                + who + " just said the line above. " + (summary.isEmpty() ? "" : "Summary of the stream's conversation so far: " + summary + " ")
                + "Recent conversation:\n" + recent(1800) + "\nAnswer " + who + " out loud, naturally, in 1 to 3 short sentences; "
                + "you're adding to a group conversation on a live stream.]";
    }

    // ===================================================================== when he speaks

    private static final java.util.regex.Pattern QUESTION = java.util.regex.Pattern.compile(
            "^(who|what|when|where|why|how|which|whose|is|are|was|were|do|does|did|can|could|would|should|will|shall|has|have|any|anyone|anybody)\\b.*",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    boolean addressed(String text) {
        String l = WakeWord.norm(text);
        String flat = l.replace(" ", "");
        String n = WakeWord.norm(name()).replace(" ", "");
        if (flat.contains("callvar") || flat.contains("calvar") || flat.contains("callbars") || flat.contains("colvars")) return true;
        return n.length() >= 3 && (" " + l + " ").contains(" " + WakeWord.norm(name()) + " ");
    }

    static boolean question(String text) {
        String t = text.trim();
        return t.endsWith("?") || QUESTION.matcher(t).matches();
    }

    /**
     * Decides whether he says something after this turn. Runs on the speech-to-text thread; the slow parts go to think.
     */
    private void decide(String who, String text, long spokeEnd, long sttMs) {
        if (mixer.herMuted) return;                                   // "Mute him": he listens, never speaks
        long now = System.currentTimeMillis();
        boolean called = addressed(text);
        boolean q = question(text);
        boolean followUp = q && lastHimAt > 0 && now - lastHimAt < 12000 && humanTurnsSinceHim <= 1;
        if (called || followUp) {
            pendingAddressed.incrementAndGet();
            int seq = turnSeq;
            think.execute(() -> {
                try {
                    // 4.4.16: a direct question waits until the room has been quiet for the user's "Wait after you stop
                    // talking" (3-10 s, counted from the last voice, so the turn's own pause counts toward it). 4.4.15 used
                    // 0.3 s / 0.5 s. He still never starts while anyone talks; the 15 s limit is on top of the wait.
                    long floorAt = System.currentTimeMillis();
                    int quiet = ResponseSpeed.endpointMs();
                    if (!waitForFloor(15000 + quiet, quiet)) return;   // someone kept talking: let it go
                    if (!running || mixer.herMuted) return;
                    // If he was called by name and the same person went on talking, it's one longer request: use the newest turn too.
                    String ask = text;
                    if (turnSeq != seq) { String[] last = lastHuman(); if (last != null && last[0].equals(who) && !last[1].equals(text)) ask = text + " " + last[1]; }
                    lastHimAt = System.currentTimeMillis();
                    unpromptedLast = false;
                    MicDoctor.log("Room ear: " + (called ? "called by name" : "follow-up question") + "; answering");
                    ReplyTimer.roomSttMs = sttMs;
                    ReplyTimer.roomFloorMs = System.currentTimeMillis() - floorAt;
                    ReplyTimer.roomSpeechEnd = spokeEnd;
                    host.roomTurn(who, ask, contextNote(who));
                } finally { pendingAddressed.decrementAndGet(); }
            });
            return;
        }
        if (!host.ai().onlineConfigured() || judging || pendingAddressed.get() > 0) return;
        if (unpromptedLast && humanTurnsSinceHim < 2) return;
        if (q) {
            if (now - lastHimAt < 8000) return;
            judge(who, text, true);
            return;
        }
        if (humanTurnsSinceHim >= 3 && now - lastUnpromptedAt >= 60000 && now - lastHimAt >= 25000) judge(who, text, false);
    }

    private String[] lastHuman() {
        synchronized (transcript) {
            for (int i = turns.size() - 1; i >= 0; i--) if (!turns.get(i)[0].equals(name())) return turns.get(i);
        }
        return null;
    }

    /** A quick yes/no from the AI: does he have something worth saying? Only a confident yes gets spoken. */
    private void judge(String who, String text, boolean isQuestion) {
        judging = true;
        int seq = turnSeq;
        think.execute(() -> {
            try {
                String sys = "You are " + name() + ", an AI co-host on a live stream, listening to the people near the phone talk (labels are "
                        + "guesses). Decide whether to say something out loud NOW. Speak only if: someone asked a question you can "
                        + "clearly answer or that's meant for the room, or you have something genuinely useful, correct and short to add "
                        + "(a fact, a quick correction, a helpful idea). Do NOT speak to react, agree, praise, repeat what was said, or "
                        + "fill silence; never answer every sentence; when unsure, stay quiet. Two people talking to each other usually "
                        + "don't need you. Keep it PG-13, no personal information, no URLs, no medical/legal/financial promises. Reply "
                        + "with ONLY JSON: {\"speak\":true|false,\"confidence\":0-100,\"line\":\"what you'd say, 1-2 short spoken "
                        + "sentences\"}";
                String user = (summary.isEmpty() ? "" : "Summary so far: " + summary + "\n\n") + "Recent conversation:\n" + recent(2500)
                        + "\n\nNewest turn (" + who + "): " + text + (isQuestion ? "\n(It's a question; it wasn't addressed to you by name.)" : "");
                // 4.4.17: the understanding block, and by level: a question in the room gets the main model (gpt-4o);
                // ordinary chatter (he usually stays quiet) is judged on the quick model.
                AiClient ai = host.ai();
                AgentLevels.Route lr = new AgentLevels.Route();
                lr.level = lr.wanted = isQuestion ? AgentLevels.MAIN : AgentLevels.QUICK;
                lr.level = Math.min(lr.level, AgentLevels.maxLevel());
                lr.why = isQuestion ? "room question" : "room chatter";
                String useModel = AgentLevels.modelFor(ai, lr.level);
                AgentLevels.logLevel("live room", lr, useModel, null);
                JSONObject j = LiveStudio.parseJson(ai.completeWith(useModel, sys + AgentLevels.UNDERSTANDING, user, 400, 30000, true));
                String line = ChatLinks.speakable(j.optString("line", "")).trim();
                int conf = j.optInt("confidence", 0);
                boolean speak = j.optBoolean("speak", false) && !line.isEmpty() && conf >= (isQuestion ? 60 : 75);
                if (!speak || !running || mixer.herMuted) return;
                if (turnSeq - seq > (isQuestion ? 1 : 0)) return;          // the conversation moved on while he thought
                if (!waitForFloor(isQuestion ? 8000 : 5000, 900)) return;
                if (turnSeq - seq > (isQuestion ? 1 : 0)) return;
                long now = System.currentTimeMillis();
                lastHimAt = now;
                lastUnpromptedAt = now;
                unpromptedLast = true;
                MicDoctor.log("Room ear: chimed in (" + (isQuestion ? "question" : "useful point") + ", confidence " + conf + ")");
                host.announce(line, false);
            } catch (Exception e) {
                MicDoctor.log("Room ear: couldn't decide (" + e.getClass().getSimpleName() + ")");
            } finally {
                judging = false;
            }
        });
    }

    /** Waits until nobody is talking (for quietMs) and he isn't speaking. False after maxMs, or when stopped. */
    private boolean waitForFloor(long maxMs, long quietMs) {
        long end = System.currentTimeMillis() + maxMs;
        while (running && System.currentTimeMillis() < end) {
            long now = System.currentTimeMillis();
            boolean free = !roomTalking && now - lastRoomVoiceAt >= quietMs && !host.herSpeaking() && !mixer.herAudible();
            if (free) return true;
            try { Thread.sleep(100); } catch (InterruptedException e) { return false; }
        }
        return false;
    }

    void release() {
        stop();
        stt.shutdownNow();
        think.shutdownNow();
    }

    // ===================================================================== who's speaking (best effort)

    /**
     * Labels turns Speaker 1, 2, ... by voice. With the offline speaker model installed (Voice lock's), it compares speaker
     * x-vectors; otherwise pitch and brightness. The enrolled voice (Voice lock) is labeled with its name.
     */
    static final class RoomSpeakers {
        private final List<float[]> vecs = new ArrayList<>();
        private final List<double[]> feats = new ArrayList<>();
        private final List<Integer> counts = new ArrayList<>();
        private final List<String> labels = new ArrayList<>();

        synchronized void reset() { vecs.clear(); feats.clear(); counts.clear(); labels.clear(); }

        synchronized String label(Context c, short[] pcm) {
            float[] v = null;
            try { if (VoskModels.haveSpeech(c) && VoskModels.haveSpeaker(c)) v = VoiceLock.embedding(c, pcm, pcm.length); } catch (Throwable ignored) { }
            if (v != null) {
                try {
                    String me = VoiceLock.active(c);
                    float[] p = me.isEmpty() ? null : VoiceLock.profile(c, me);
                    if (p != null && VoiceLock.cosine(p, v) >= VoiceLock.threshold(c)) return me;
                } catch (Throwable ignored) { }
                int best = -1; double bs = -2;
                for (int i = 0; i < vecs.size(); i++) { if (vecs.get(i) == null) continue; double s = VoiceLock.cosine(vecs.get(i), v); if (s > bs) { bs = s; best = i; } }
                if (best >= 0 && (bs >= 0.5 || labels.size() >= 8)) {
                    float[] m = vecs.get(best); int k = counts.get(best);
                    for (int i = 0; i < m.length; i++) m[i] = (m[i] * k + v[i]) / (k + 1);
                    counts.set(best, k + 1);
                    return labels.get(best);
                }
                return add(v, null);
            }
            double[] f = features(pcm);
            if (f == null) return labels.isEmpty() ? add(null, new double[]{0, 0}) : labels.get(labels.size() - 1);
            int best = -1; double bd = 1e9;
            for (int i = 0; i < feats.size(); i++) {
                double[] g = feats.get(i);
                if (g == null) continue;
                double d = Math.abs(g[0] - f[0]) / 2.5 + Math.abs(g[1] - f[1]) / 0.05;
                if (d < bd) { bd = d; best = i; }
            }
            if (best >= 0 && (bd < 1.6 || labels.size() >= 6)) {
                double[] g = feats.get(best); int k = counts.get(best);
                g[0] = (g[0] * k + f[0]) / (k + 1); g[1] = (g[1] * k + f[1]) / (k + 1);
                counts.set(best, Math.min(k + 1, 20));
                return labels.get(best);
            }
            return add(null, f);
        }

        private String add(float[] v, double[] f) {
            String l = "Speaker " + (labels.size() + 1);
            vecs.add(v == null ? null : v.clone());
            feats.add(f);
            counts.add(1);
            labels.add(l);
            return l;
        }

        /** {median pitch in semitones re 100 Hz, zero-crossing rate} over voiced 40 ms frames; null when too little voice. */
        static double[] features(short[] s) {
            int win = RATE / 25;   // 40 ms
            List<Double> pitches = new ArrayList<>();
            double zSum = 0; int zN = 0;
            for (int off = 0; off + win <= s.length; off += win) {
                double e = 0;
                for (int i = 0; i < win; i++) e += (double) s[off + i] * s[off + i];
                if (Math.sqrt(e / win) < 600) continue;   // not voiced enough
                int zc = 0;
                for (int i = 1; i < win; i++) if ((s[off + i] >= 0) != (s[off + i - 1] >= 0)) zc++;
                zSum += zc / (double) win; zN++;
                int minLag = RATE / 400, maxLag = RATE / 60;
                double[] cor = new double[maxLag + 1];
                double bestR = 0; int bestLag = 0;
                for (int lag = minLag; lag <= maxLag; lag++) {
                    double r = 0, n1 = 0, n2 = 0;
                    for (int i = 0; i + lag < win; i++) { double a = s[off + i], b = s[off + i + lag]; r += a * b; n1 += a * a; n2 += b * b; }
                    cor[lag] = n1 > 0 && n2 > 0 ? r / Math.sqrt(n1 * n2) : 0;
                    if (cor[lag] > bestR) bestR = cor[lag];
                }
                // the shortest lag that is (nearly) as periodic as the best one: avoids octave errors (2x, 3x the period)
                for (int lag = minLag + 1; lag < maxLag && bestLag == 0; lag++)
                    if (cor[lag] >= 0.9 * bestR && cor[lag] >= cor[lag - 1] && cor[lag] >= cor[lag + 1]) bestLag = lag;
                if (bestR > 0.5 && bestLag > 0) pitches.add(12 * Math.log((double) RATE / bestLag / 100.0) / Math.log(2));
            }
            if (pitches.size() < 3 || zN == 0) return null;
            java.util.Collections.sort(pitches);
            return new double[]{pitches.get(pitches.size() / 2), zSum / zN};
        }
    }

    /** 4.4.18: while live the face still nods and raises its eyebrows, but he makes no listening sounds into the stream. */
    private static final ListenReactions.Out NO_SOUND = new ListenReactions.Out() {
        @Override public boolean canSpeak() { return false; }
        @Override public void backchannel() { }
    };
}
