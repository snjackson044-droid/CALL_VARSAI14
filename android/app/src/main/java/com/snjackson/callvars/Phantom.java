package com.snjackson.callvars;

import java.util.Locale;

/**
 * 4.2.2: catches "phantom" transcripts. Speech-to-text models, Whisper especially, write out words that were
 * never said when they're handed noise or near-silence ("Thank you.", "Thanks for watching!", "you").
 * Before 4.2.2 he answered those as if you'd spoken. Now a turn is dropped when the audio was quiet and the
 * text is one of the model's known noise phrases, or when the text is only filler.
 */
final class Phantom {
    private static final String[] NOISE = {
            "thank you", "thank you.", "thanks for watching", "thank you for watching", "thanks for watching!",
            "please subscribe", "subscribe", "like and subscribe", "you", "bye", "bye.", "bye-bye", "okay", "ok",
            "so", "uh", "um", "hmm", "mm", "mhm", "oh", "ah", "huh", ".", "..", "...", "the", "i", "yeah",
            "subtitles by the amara.org community", "transcribed by", "music", "[music]", "(music)", "[silence]",
            "[blank_audio]", "(silence)", "applause", "[applause]", "laughter", "*music*", "♪"
    };

    static boolean isPhantom(String text, short[] pcm) { return isPhantom(text, pcm, -70); }

    /**
     * 4.4.1: only drops a turn when the audio was near-silent. Real speech (clear energy over the room's noise floor)
     * with a non-empty transcript always gets through, even a short "okay", "yeah", "thank you" or "bye". Before,
     * anything on the noise list quieter than -38 dBFS (a normal voice on a quiet phone mic) was thrown away.
     */
    static boolean isPhantom(String text, short[] pcm, double noiseFloorDb) {
        if (text == null) return true;
        String t = text.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s]+", " ");
        String bare = t.replaceAll("[^a-z0-9' ]", "").trim();
        if (bare.isEmpty()) return true;                       // only punctuation, music notes, brackets
        double db = speechDb(pcm);
        // 4.4.2: looser, so a real "okay" / "yeah" on a quiet raw mic (Samsung) isn't thrown away: near-silent now means
        // under -62 dBFS or within 4 dB of the room.
        boolean nearSilent = db < -62 || db < noiseFloorDb + 4;
        // 4.4.2: the recognizer only repeated the name hint it was given ("Call Vars, Call_VarsAI14") on quiet audio.
        if (echoesHint(bare) && nearSilent) return true;
        boolean loudAndClear = db > -45 && db > noiseFloorDb + 12;
        // Bracketed sound tags ("[music]", "(silence)") are never words someone said.
        if (t.matches("^[\\[\\(\\*][^\\]\\)\\*]*[\\]\\)\\*][.!]?$")) return true;
        boolean credits = t.contains("amara.org") || t.contains("subtitles by") || t.contains("thanks for watching")
                || t.contains("thank you for watching") || t.contains("please subscribe");
        if (credits) return !loudAndClear;                     // classic Whisper hallucinations; real only if clearly spoken
        boolean noisePhrase = false;
        for (String n : NOISE) if (t.equals(n) || bare.equals(n.replaceAll("[^a-z' ]", "").trim())) { noisePhrase = true; break; }
        if (!noisePhrase) return false;                        // real words: never dropped
        return nearSilent;
    }

    /** 4.4.2: text that is only the name hint sent with the audio (a known way Whisper "hears" silence). */
    static boolean echoesHint(String bare) {
        String b = bare.replaceAll("[^a-z0-9]", "");
        return b.equals("callvarscallvarsai14") || b.equals("callvarsai14") || b.equals("callvars");
    }

    /** Loudness of the loudest half-second stretch, in dBFS. */
    static double speechDb(short[] pcm) {
        if (pcm == null || pcm.length == 0) return -90;
        int win = TurnTaker.SAMPLE_RATE / 2;
        double best = 0;
        for (int start = 0; start < pcm.length; start += win / 2) {
            int end = Math.min(pcm.length, start + win);
            if (end - start < win / 4) break;
            double sum = 0;
            for (int i = start; i < end; i++) sum += (double) pcm[i] * pcm[i];
            best = Math.max(best, sum / (end - start));
        }
        return 20 * Math.log10(Math.sqrt(best) / 32768.0 + 1e-9);
    }
}
