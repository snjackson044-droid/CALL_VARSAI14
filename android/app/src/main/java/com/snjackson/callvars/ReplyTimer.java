package com.snjackson.callvars;

import java.util.Locale;

/**
 * 4.4.15: how long one spoken turn took, stage by stage, from the moment the person stopped talking to his first sound.
 * Stages: end of speech -> end of turn (the silence wait) -> speech-to-text -> AI first text -> first sentence / clause
 * -> voice fetch -> first audio out. One line per turn goes to the diagnostics log ("Reply timing: ...") and to logcat
 * under the tag CallVarsTiming, so a slow turn shows where its time went. Timestamps are System.currentTimeMillis().
 */
final class ReplyTimer {
    static final String TAG = "CallVarsTiming";
    /** 4.4.15: the room ear (live) hands the end of a turn's speech to the conversation that answers it. */
    static volatile long roomSpeechEnd, roomSttMs, roomFloorMs;

    final int gen;
    final String where;
    volatile long speechEnd, endpoint, sttStart, sttDone, aiStart, aiFirstText, firstClause, ttsStart, firstAudio, fillerAt;
    volatile String path = "", sttModel = "", note = "";
    private volatile boolean logged;

    ReplyTimer(int gen, String where) { this.gen = gen; this.where = where; }

    static long now() { return System.currentTimeMillis(); }

    void mark(String stage) {
        long t = now();
        switch (stage) {
            case "sttStart": if (sttStart == 0) sttStart = t; break;
            case "sttDone": sttDone = t; break;
            case "aiStart": if (aiStart == 0) aiStart = t; break;
            case "aiFirstText": if (aiFirstText == 0) aiFirstText = t; break;
            case "firstClause": if (firstClause == 0) firstClause = t; break;
            case "ttsStart": if (ttsStart == 0) ttsStart = t; break;
            case "filler": if (fillerAt == 0) fillerAt = t; break;
            default: break;
        }
    }

    /** True once any of his sound for this turn (the answer or the filler) has started. */
    boolean anySound() { return firstAudio != 0 || fillerAt != 0; }

    /** The first audio of the answer itself started: log the line (once). */
    void audioStarted() {
        if (firstAudio == 0) firstAudio = now();
        log();
    }

    private static String d(long from, long to) { return from > 0 && to >= from ? (to - from) + " ms" : "-"; }

    void log() {
        if (logged) return;
        logged = true;
        long start = speechEnd > 0 ? speechEnd : endpoint > 0 ? endpoint : sttStart > 0 ? sttStart : aiStart;
        String line = String.format(Locale.US, "Reply timing (%s%s): end of speech->end of turn %s, speech-to-text %s%s, AI first text %s, "
                        + "first clause +%s, voice %s, first audio %s after end of speech%s%s",
                where, path.isEmpty() ? "" : ", " + path,
                d(speechEnd, endpoint), d(sttStart, sttDone), sttModel.isEmpty() ? "" : " (" + sttModel + ")",
                d(aiStart, aiFirstText), d(aiFirstText, firstClause), d(ttsStart, firstAudio), d(start, firstAudio),
                fillerAt > 0 ? ", filler at " + d(start, fillerAt) : "", note.isEmpty() ? "" : " · " + note);
        MicDoctor.log(line);
        try { android.util.Log.i(TAG, line); } catch (Throwable ignored) { }
    }
}
