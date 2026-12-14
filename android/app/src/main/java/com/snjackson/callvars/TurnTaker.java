package com.snjackson.callvars;

import java.util.Arrays;

/**
 * Turn-taking for a live conversation: voice activity, backchannel moments,
 * end of turn, and barge-in. Same logic as TurnTaker in VoiceAgent.h.
 */
final class TurnTaker {
    static final int NONE = 0, USER_STARTED = 1, BACKCHANNEL = 2, USER_FINISHED = 3, BARGE_IN = 4;
    /** 4.4.18: someone may be starting to talk over him (turn him down); UNDUCK: it was nothing (turn him back up). */
    static final int DUCK = 5, UNDUCK = 6;
    /** 4.4.18: how long a barge-in candidate must last before he is turned down (BARGE_IN still needs bargeInMs). */
    int duckMs = 100;
    private boolean ducked;
    static final int SAMPLE_RATE = 16000;

    int endOfTurnMs = 650, backchannelGapMs = 240, backchannelMinTalkMs = 1600,
        backchannelCooldownMs = 4500, bargeInMs = 220, minUtteranceMs = 250,
        maxUtteranceMs = 20000;
    // 4.4.1: loosened so normal and quiet voices pass. 4.2.2's 450 ms minimum dropped short answers ("yes", "okay"),
    // and 12 dB over the floor with a -55 dBFS floor missed quiet voices on Samsung's processed mic. Bumps and clicks are
    // caught later instead: an empty transcript or a hallucination phrase on near-silent audio is dropped (Phantom).
    double speechAboveNoiseDb = 9, bargeInExtraDb = 10, minSpeechDb = -62.0;
    /** The floor used for decisions never goes below this, so a mic that hands digital silence between words doesn't make every tick "speech". */
    double floorMinDb = -72;
    /** 4.4.2: audio kept from before speech starts, so recognizers get the whole first word. */
    int preRollMs = 400;
    /**
     * 4.4.4: a turn with less than this much speech in it ("so", "and the", half a word) doesn't end at the normal
     * silence wait: it waits up to shortGraceMs longer for him to go on, and anything he says next joins the same turn.
     * If he really meant just "yes" or "okay", it still goes out, only a little later. Before, such fragments went to the
     * recognizer alone (often with his voice's tail in them), came back garbled, and he said he didn't understand.
     */
    int shortTurnMs = 600, shortGraceMs = 700;
    /**
     * 4.4.4: barge-in may tolerate this much of a dip (between syllables) without restarting the count. His own echo
     * never counts toward a barge-in, because the echo estimate below follows his level for the whole reply.
     */
    int bargeInGapMs = 60;
    /** 4.4.4: how fast the echo estimate falls when his voice gets quieter (dB per 20 ms frame; 0.1 = 5 dB/s). */
    double echoDecayDb = 0.1;

    private double level = -90, noise = -60, echo = -60;
    private final double[] minWin = new double[150];   // 4.4.1: ~3 s of frame levels (20 ms frames)
    private int minPos, minFill;
    private boolean talking, gapUsed;
    private int onsetMs, talkMs, silentMs, agentMs, sinceBackchannel = 1 << 20;
    private int onsetGapMs;   // 4.4.4: dip time inside a barge-in onset
    // 4.4.4: his voice is actually coming out of the speaker (not just "replying" while the next sentence loads).
    private boolean wasAudible;
    private int warmMs, quietMs;
    /** 4.4.4: after his voice stops (between sentences), the room still rings this long; treat it as him. */
    int echoTailMs = 300;
    private short[] preRoll = new short[0];
    private short[] utt = new short[SAMPLE_RATE * 4];
    private int uttLen;

    int feed(short[] s, int n, boolean agentSpeaking) { return feed(s, n, agentSpeaking, agentSpeaking); }

    /**
     * 4.4.4: agentSpeaking = he holds the floor (a reply is under way); agentAudible = his voice is playing right now.
     * They differ between streamed sentences, while the next one is still being fetched.
     */
    int feed(short[] s, int n, boolean agentSpeaking, boolean agentAudible) {
        if (n <= 0) return NONE;
        double sum = 0;
        for (int i = 0; i < n; i++) sum += (double) s[i] * s[i];
        double rms = Math.sqrt(sum / n) / 32768.0;
        level = 20.0 * Math.log10(rms + 1e-9);
        int ms = n * 1000 / SAMPLE_RATE;

        // 4.4.1: frames the call zeroed (his own voice, echo guard) say nothing about the room, so they don't move the
        // noise floor. Before, they dragged it to -90, and then ordinary room noise counted as "talking" forever and the
        // turn never ended, so he never answered. The floor also creeps up slowly while "talking", so a turn can't stick.
        boolean gatedFrame = level < -150;
        if (!gatedFrame) {
            if (level < noise) noise = noise * 0.7 + level * 0.3;
            else if (!talking) noise += 0.02 * ms / 20.0;
            // Minimum statistics: the quietest frame of the last ~3 s is the room (speech always dips between words), so the
            // floor catches up with a louder room within seconds even mid-"turn", and a turn can't stick open.
            minWin[minPos] = level;
            minPos = (minPos + 1) % minWin.length;
            if (minFill < minWin.length) minFill++;
            if (minFill == minWin.length) {
                double m = 0;
                for (double v : minWin) m = Math.min(m, v);
                if (m > noise) noise = m;
            }
        }
        if (noise < -90) noise = -90;
        double floor = Math.max(noise, floorMinDb);

        boolean loud = !gatedFrame && level > floor + speechAboveNoiseDb && level > minSpeechDb;
        // 4.4.4: decide against the echo level of the frames BEFORE this one, then update it. The estimate is a peak
        // follower for the whole time he speaks (4.4.3 only took the peak in his first 400 ms, then let it sink, so a
        // louder word later in his reply leaked into the mic, looked like him and cut him off mid-sentence: the stutter).
        // It jumps up to any frame that isn't itself a barge-in candidate and falls back slowly (echoDecayDb per frame).
        // While his voice plays (or its room tail rings), a barge-in must beat his echo by bargeInExtraDb, and never in the
        // first 400 ms after his voice (re)starts, while the estimate catches up. In a gap between sentences there is no
        // echo to beat, so it's measured against the room. The echo level is held through the gap, not let sink.
        boolean veryLoud = false;
        if (agentSpeaking) {
            if (agentAudible) { if (!wasAudible) warmMs = 0; quietMs = 0; }
            else if (quietMs < 1000000) quietMs += ms;
            boolean hearHer = agentAudible || quietMs < echoTailMs;
            double ref = hearHer ? Math.max(echo, floor) : floor;
            veryLoud = loud && agentMs >= 400 && (!hearHer || warmMs >= 400) && level > ref + bargeInExtraDb;
            if (agentMs == 0) echo = Math.max(noise, gatedFrame ? noise : level);
            else if (hearHer && !gatedFrame && !veryLoud && level > echo) echo = level;
            else if (agentAudible) echo = Math.max(echo - echoDecayDb * ms / 20.0, noise);
            if (agentAudible) warmMs += ms;
            wasAudible = agentAudible;
            agentMs += ms;
        } else {
            agentMs = 0;
            ducked = false;
            warmMs = 0;
            quietMs = 0;
            wasAudible = false;
            echo = noise;
        }

        int keep = SAMPLE_RATE * preRollMs / 1000;   // 4.4.2: 400 ms (was 300) so the first syllable is never clipped
        int newLen = Math.min(keep, preRoll.length + n);
        short[] pr = new short[newLen];
        int fromS = Math.min(n, newLen), fromOld = newLen - fromS;
        System.arraycopy(preRoll, preRoll.length - fromOld, pr, 0, fromOld);
        System.arraycopy(s, n - fromS, pr, fromOld, fromS);
        preRoll = pr;

        if (sinceBackchannel < 1000000) sinceBackchannel += ms;

        if (!talking) {
            if (agentSpeaking) {
                // 4.4.4: a short dip between syllables doesn't restart the count; a longer one does.
                if (veryLoud) { onsetMs += ms; onsetGapMs = 0; }
                else if (onsetMs > 0 && (onsetGapMs += ms) < bargeInGapMs) { /* keep counting */ }
                else { onsetMs = 0; onsetGapMs = 0; }
                if (onsetMs >= bargeInMs) { onsetGapMs = 0; ducked = false; begin(); return BARGE_IN; }
                // 4.4.18: turn him down early while it's being decided, and back up if it stops short of a barge-in.
                if (!ducked && onsetMs >= duckMs && duckMs < bargeInMs) { ducked = true; return DUCK; }
                if (ducked && onsetMs == 0) { ducked = false; return UNDUCK; }
                return NONE;
            }
            onsetMs = loud ? onsetMs + ms : 0;
            if (onsetMs >= 60) { begin(); return USER_STARTED; }
            return NONE;
        }

        append(s, n);
        if (loud) {
            talkMs += silentMs + ms;
            silentMs = 0;
            gapUsed = false;
            if (uttLen * 1000L / SAMPLE_RATE >= maxUtteranceMs) { talking = false; onsetMs = 0; return USER_FINISHED; }   // 4.4.1: never stuck
            return NONE;
        }
        silentMs += ms;
        // 4.4.4: a very short fragment waits a little longer for the rest of the sentence (see shortTurnMs).
        if (silentMs >= endOfTurnMs && talkMs < shortTurnMs && talkMs >= minUtteranceMs
                && silentMs < endOfTurnMs + shortGraceMs) return NONE;
        if (silentMs >= endOfTurnMs) {
            talking = false;
            onsetMs = 0;
            if (talkMs >= minUtteranceMs) return USER_FINISHED;
            uttLen = 0;
            return NONE;
        }
        if (!gapUsed && silentMs >= backchannelGapMs && talkMs >= backchannelMinTalkMs
                && sinceBackchannel >= backchannelCooldownMs && !agentSpeaking) {
            gapUsed = true;
            sinceBackchannel = 0;
            return BACKCHANNEL;
        }
        return NONE;
    }

    boolean userTalking() { return talking; }
    /** 4.4.4: how much speech (ms, not counting the silence after it) was in the turn that just finished. */
    int lastTalkMs() { return talkMs; }
    /** 4.4.15: the silence (ms) that ended the turn that just finished: end of speech = now - this. */
    int lastSilentMs() { return silentMs; }
    double levelDb() { return level; }
    /** 4.4.1: the room's noise floor right now, in dBFS (for the meter and the phantom check). */
    double noiseDb() { return Math.max(noise, floorMinDb); }

    short[] takeUtterance() {
        // 4.4.16: with a long end-of-turn wait (3-10 s) the turn ends with seconds of silence; keep 300 ms of it so
        // speech-to-text gets speech, not a long quiet tail (which also invites made-up words). Short waits are unchanged.
        int len = uttLen;
        if (!talking && silentMs > 1000) len = Math.max(0, uttLen - (int) ((silentMs - 300) * (long) SAMPLE_RATE / 1000));
        short[] out = Arrays.copyOf(utt, len);
        uttLen = 0;
        return out;
    }

    /**
     * 4.4.18: a copy of the turn so far, with the same trailing-silence trim as takeUtterance, without ending or consuming
     * it (EarlyIntent writes down what was said before the wait is over).
     */
    short[] peekUtterance() {
        int len = uttLen;
        if (silentMs > 1000) len = Math.max(0, uttLen - (int) ((silentMs - 300) * (long) SAMPLE_RATE / 1000));
        return Arrays.copyOf(utt, len);
    }

    /** 4.4.18: a DUCK was sent and neither BARGE_IN nor UNDUCK has followed yet. */
    boolean isDucked() { return ducked; }

    private void begin() {
        talking = true;
        gapUsed = false;
        talkMs = onsetMs;
        silentMs = 0;
        uttLen = 0;
        append(preRoll, preRoll.length);
    }

    private void append(short[] s, int n) {
        if (uttLen + n > utt.length) utt = Arrays.copyOf(utt, Math.max(utt.length * 2, uttLen + n));
        System.arraycopy(s, 0, utt, uttLen, n);
        uttLen += n;
    }
}
