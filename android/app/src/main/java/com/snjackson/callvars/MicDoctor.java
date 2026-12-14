package com.snjackson.callvars;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 4.4.1: everything about getting real sound from the microphone on phones that make it hard (Samsung especially).
 *
 * - Source fallback chain: VOICE_RECOGNITION, MIC, VOICE_COMMUNICATION, CAMCORDER, with the source that last worked
 *   tried first. A source that opens but only delivers digital silence for ~2 s is "dead" and the caller moves on.
 * - Who owns the mic: while a call runs, {@link #callActive} tells Live Studio and the conversation tracker to let go
 *   of their own recorders.
 * - A small redacted diagnostics log ("Copy diagnostics"): no keys, no transcript text.
 */
final class MicDoctor {
    static final int RATE = 16000;
    /**
     * 4.4.2: Main mic first, then Voice call (with the phone's noise suppressor, echo canceler and gain control), then
     * Voice recognition. On Samsung, VOICE_RECOGNITION is the raw, unprocessed capture with no gain control: it "hears"
     * (the meter moves) but speech arrives so quiet that recognizers return nothing or wrong words. 4.4.1 put it first.
     * Mic test moves the source that actually got words written down to the front ({@link #PREF_BEST}).
     */
    static final int[] SOURCES = {MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.CAMCORDER};
    /** 4.4.2: new key, so the source 4.4.1 remembered only because it wasn't silent no longer jumps the queue. */
    static final String PREF_SOURCE = "mic_source_ok_442";
    /** 4.4.2: the source whose audio a recognizer actually wrote words from in Mic test. */
    static final String PREF_BEST = "mic_source_best";

    /** True while a live call owns the microphone; other recorders in the app close themselves. */
    static volatile boolean callActive;

    private MicDoctor() {}

    static String name(int source) {
        switch (source) {
            case MediaRecorder.AudioSource.VOICE_RECOGNITION: return "Voice recognition";
            case MediaRecorder.AudioSource.MIC: return "Main mic";
            case MediaRecorder.AudioSource.VOICE_COMMUNICATION: return "Voice call";
            case MediaRecorder.AudioSource.CAMCORDER: return "Camcorder";
            default: return "Source " + source;
        }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("callvars", Context.MODE_PRIVATE); }

    static boolean permitted(Context c) {
        return c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    /** The chain to try: the source that got words written down in Mic test, then the one that last gave sound, then the rest. */
    static List<Integer> order(Context c) {
        List<Integer> out = new ArrayList<>();
        int best = prefs(c).getInt(PREF_BEST, -1), saved = prefs(c).getInt(PREF_SOURCE, -1);
        for (int s : SOURCES) if (s == best) out.add(s);
        for (int s : SOURCES) if (s == saved && !out.contains(s)) out.add(s);
        for (int s : SOURCES) if (!out.contains(s)) out.add(s);
        return out;
    }

    static void remember(Context c, int source) {
        if (prefs(c).getInt(PREF_SOURCE, -1) != source) {
            prefs(c).edit().putInt(PREF_SOURCE, source).apply();
            log("Remembered working mic source: " + name(source));
        }
    }

    /** 4.4.2: Mic test got words from this source: try it first from now on. */
    static void rememberBest(Context c, int source) {
        if (prefs(c).getInt(PREF_BEST, -1) != source) {
            prefs(c).edit().putInt(PREF_BEST, source).apply();
            log("Mic test: words came through on " + name(source) + "; it goes first now");
        }
    }

    /** 4.4.2: per open recorder, the real format, a converter to 16 kHz mono when needed, and its audio effects. */
    private static final class Live {
        final int rate, channels;
        final SttAudio.Converter conv;
        final List<android.media.audiofx.AudioEffect> effects = new ArrayList<>();
        short[] raw = new short[0];
        Live(int rate, int channels) { this.rate = rate; this.channels = channels; conv = new SttAudio.Converter(rate, channels); }
    }

    private static final java.util.Map<AudioRecord, Live> LIVE = java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());

    /** Rates and channel layouts to try, best first. Anything but 16 kHz mono is converted in {@link #read}. */
    private static final int[][] FORMATS = {{RATE, AudioFormat.CHANNEL_IN_MONO}, {48000, AudioFormat.CHANNEL_IN_MONO},
            {44100, AudioFormat.CHANNEL_IN_MONO}, {48000, AudioFormat.CHANNEL_IN_STEREO}, {44100, AudioFormat.CHANNEL_IN_STEREO}};

    /**
     * Opens one source. 16 kHz mono 16-bit when the phone allows it, else 48 / 44.1 kHz mono or stereo. The real rate,
     * channel count and encoding are read back from the recorder, never assumed; {@link #read} always hands out 16 kHz
     * mono 16-bit. The phone's noise suppressor / echo canceler / gain control go on Voice call only (they're built for
     * it; on the raw sources Samsung's versions mangle speech) and on Main mic during a call only the echo canceler.
     */
    @SuppressWarnings("MissingPermission")
    static AudioRecord open(int source) {
        for (int[] f : FORMATS) {
            AudioRecord rec = null;
            try {
                int min = AudioRecord.getMinBufferSize(f[0], f[1], AudioFormat.ENCODING_PCM_16BIT);
                if (min <= 0) continue;
                int ch = f[1] == AudioFormat.CHANNEL_IN_STEREO ? 2 : 1;
                rec = new AudioRecord(source, f[0], f[1], AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 2, f[0] * ch));
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) { rec.release(); rec = null; continue; }
                int realRate = rec.getSampleRate(), realCh = rec.getChannelCount(), enc = rec.getAudioFormat();
                if (enc != AudioFormat.ENCODING_PCM_16BIT || realRate <= 0 || realCh < 1 || realCh > 2) {
                    log("Mic source " + name(source) + " opened as " + realRate + " Hz/" + realCh + " ch/encoding " + enc + "; not usable");
                    rec.release(); rec = null; continue;
                }
                Live live = new Live(realRate, realCh);
                int sid = rec.getAudioSessionId();
                if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) VoiceLock.effects(sid, live.effects, true, true, true);
                // 4.4.4: during a call, the echo canceler goes on whichever source opened (4.4.2 did it for Main mic only), so on
                // the loudspeaker less of his voice comes back as "him" on any fallback source. Noise suppression and gain
                // stay on Voice call only: Samsung's versions mangle speech on the raw sources (see above).
                else if (callActive) VoiceLock.effects(sid, live.effects, false, true, false);
                rec.startRecording();
                if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                    releaseEffects(live);
                    rec.release();
                    log("Mic source " + name(source) + " opened but would not record (another app may hold the mic)");
                    return null;
                }
                LIVE.put(rec, live);
                if (realRate != RATE || realCh != 1 || f[0] != RATE)
                    log("Mic source " + name(source) + " records at " + live.conv.describe() + " (converted for the recognizer)");
                return rec;
            } catch (Throwable t) {
                if (rec != null) try { rec.release(); } catch (Throwable ignored) { }
                log("Mic source " + name(source) + " failed at " + f[0] + " Hz: " + t.getClass().getSimpleName());
            }
        }
        log("Mic source " + name(source) + " would not open");
        return null;
    }

    /**
     * 4.4.2: reads up to len samples of 16 kHz mono 16-bit from a recorder opened by {@link #open}, whatever its real
     * format is (resampled with a proper low-pass, stereo mixed down). Returns the count, or a negative AudioRecord error.
     */
    static int read(AudioRecord rec, short[] out, int off, int len) {
        Live live = rec == null ? null : LIVE.get(rec);
        if (live == null || live.conv.passthrough) return rec == null ? -1 : rec.read(out, off, len);
        SttAudio.Converter cv = live.conv;
        int guard = 0;
        while (cv.available() < len && guard++ < 16) {
            int want = cv.inputFor(len - cv.available());
            want -= want % live.channels;
            if (live.raw.length < want) live.raw = new short[want];
            int n = rec.read(live.raw, 0, want);
            if (n < 0) return n;
            if (n == 0) break;
            cv.feed(live.raw, n - n % live.channels);
        }
        return cv.take(out, off, len);
    }

    /** "16000 Hz mono" or "48000 Hz stereo → 16000 Hz mono" for a recorder opened by {@link #open}. */
    static String format(AudioRecord rec) {
        Live live = rec == null ? null : LIVE.get(rec);
        return live == null ? "" : live.conv.describe();
    }

    private static void releaseEffects(Live live) {
        for (android.media.audiofx.AudioEffect e : live.effects) try { e.setEnabled(false); e.release(); } catch (Throwable ignored) { }
        live.effects.clear();
    }

    /** One opened source and which one it is. */
    static final class Opened {
        final AudioRecord rec;
        final int source;
        Opened(AudioRecord rec, int source) { this.rec = rec; this.source = source; }
    }

    /** Opens the first source in the chain that opens, starting after skipCount entries. Retries briefly if all are busy. */
    static Opened openFirst(Context c, int skipCount) {
        List<Integer> order = order(c);
        for (int attempt = 0; attempt < 3; attempt++) {
            for (int i = skipCount; i < order.size(); i++) {
                AudioRecord r = open(order.get(i));
                if (r != null) return new Opened(r, order.get(i));
            }
            if (skipCount > 0) return null;
            try { Thread.sleep(350); } catch (InterruptedException e) { return null; }
        }
        return null;
    }

    static void close(AudioRecord r) {
        if (r == null) return;
        Live live = LIVE.remove(r);
        if (live != null) releaseEffects(live);
        try { r.stop(); } catch (Throwable ignored) { }
        try { r.release(); } catch (Throwable ignored) { }
    }

    /** dBFS of n samples (−120 for digital silence). */
    static double db(short[] s, int n) {
        if (n <= 0) return -120;
        double sum = 0;
        for (int i = 0; i < n; i++) sum += (double) s[i] * s[i];
        double rms = Math.sqrt(sum / n);
        return rms < 0.5 ? -120 : 20 * Math.log10(rms / 32768.0);
    }

    /**
     * Watches a freshly opened source. It counts as alive once any frame rises above −72 dBFS (every real microphone
     * has at least that much hiss); if ~2 s pass without that, it's dead (Samsung hands a blocked capture zeros).
     */
    static final class DeadCheck {
        private final long windowMs;
        private long heardMs;
        private boolean alive;
        private double peak = -120;
        DeadCheck(long windowMs) { this.windowMs = windowMs; }
        /** Returns true when the source should be given up on. */
        boolean feed(double frameDb, int n) {
            if (frameDb > peak) peak = frameDb;
            if (alive) return false;
            if (frameDb > -72) { alive = true; return false; }
            heardMs += n * 1000L / RATE;
            return heardMs >= windowMs;
        }
        boolean alive() { return alive; }
        double peak() { return peak; }
    }

    /** 4.4.2: the last error a recognizer gave (redacted), for the screen and Copy diagnostics. */
    static volatile String lastSttError = "";

    static void sttError(String where, Throwable e) {
        String m = e == null ? "" : redact(String.valueOf(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        if (m.length() > 220) m = m.substring(0, 220) + "\u2026";
        lastSttError = where + ": " + m;
        log("Speech-to-text error (" + where + "): " + m);
    }

    // ---------- diagnostics log ----------

    private static final ArrayDeque<String> LOG = new ArrayDeque<>();
    private static final int MAX_LOG = 160;

    /** Adds a line to the diagnostics log. Never pass keys or what the user said. Lines are redacted again on copy. */
    static void log(String line) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + redact(line);
        synchronized (LOG) {
            LOG.addLast(t);
            while (LOG.size() > MAX_LOG) LOG.removeFirst();
        }
    }

    private static final Pattern[] SECRET_SHAPES = {
            Pattern.compile("sk-[A-Za-z0-9_\\-]{8,}"), Pattern.compile("AIza[0-9A-Za-z_\\-]{16,}"),
            Pattern.compile("AQ\\.[A-Za-z0-9_\\-.]{16,}"),                                 // 4.4.5: newer Gemini keys
            Pattern.compile("ghp_[A-Za-z0-9]{12,}"),                                       // 4.4.5: GitHub classic tokens (explicit)
            Pattern.compile("gh[pousr]_[A-Za-z0-9]{12,}"), Pattern.compile("github_pat_[A-Za-z0-9_]{12,}"),
            Pattern.compile("r8_[A-Za-z0-9]{12,}"), Pattern.compile("hf_[A-Za-z0-9]{12,}"),
            Pattern.compile("live_[0-9]+_[A-Za-z0-9]{8,}"), Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._\\-]{8,}"),
            Pattern.compile("(?i)\\b[a-z0-9]{4}(-[a-z0-9]{4}){3,4}\\b"),                   // 4.4.6: YouTube stream keys
            Pattern.compile("FB-[A-Za-z0-9_\\-?&=.]{12,}"), Pattern.compile("sk_[a-z0-9\\-]+_[A-Za-z0-9]{8,}"),   // 4.4.6: Facebook, Kick keys
            Pattern.compile("[A-Za-z0-9_\\-]{32,}")};

    /** Strips anything shaped like a key or token. */
    static String redact(String s) {
        if (s == null) return "";
        String out = s;
        for (Pattern p : SECRET_SHAPES) out = p.matcher(out).replaceAll("[redacted]");
        return out;
    }

    /** Also strips the exact values of every saved secret on this phone. */
    static String redactSaved(Context c, String s) {
        String out = redact(s);
        try {
            for (String v : KeyVault.secretValues(c)) if (v != null && v.length() >= 6) out = out.replace(v, "[redacted]");
        } catch (Throwable ignored) { }
        return out;
    }

    /** The report "Copy diagnostics" puts on the clipboard. No keys (only set / not set) and no conversation text. */
    static String diagnostics(Context c) {
        StringBuilder b = new StringBuilder();
        SharedPreferences p = prefs(c);
        b.append("Call_VarsAI14 diagnostics\n");
        b.append("App ").append(Updater.version(c)).append(" · Android ").append(Build.VERSION.RELEASE).append(" (API ")
                .append(Build.VERSION.SDK_INT).append(") · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        b.append("Microphone permission: ").append(permitted(c) ? "allowed" : "NOT allowed").append('\n');
        int src = p.getInt(PREF_SOURCE, -1), best = p.getInt(PREF_BEST, -1);
        b.append("Last working mic source: ").append(src < 0 ? "none yet" : name(src))
                .append(" · best for words (Mic test): ").append(best < 0 ? "not tested yet" : name(best)).append('\n');
        List<String> names = new ArrayList<>();
        for (int s : order(c)) names.add(name(s));
        b.append("Mic order: ").append(android.text.TextUtils.join(" > ", names)).append('\n');
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            b.append("Audio mode: ").append(am.getMode()).append(" · speaker ").append(am.isSpeakerphoneOn() ? "on" : "off")
                    .append(" · mic muted ").append(am.isMicrophoneMute() ? "YES" : "no")
                    .append(" · call volume ").append(am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)).append('/')
                    .append(am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)).append('\n');
        } catch (Throwable ignored) { }
        b.append("Bluetooth route: ").append(p.getString("bt_route", "speaker/earpiece").isEmpty() ? "speaker/earpiece" : p.getString("bt_route", ""))
                .append(" · glasses calls ").append(Glasses.routeCalls(c) ? "on" : "off").append('\n');
        b.append("Phone speech recognizer: ").append(PhoneStt.available(c) ? "available" : "NOT available")
                .append(" · on-device ").append(PhoneStt.onDeviceAvailable(c) ? "yes" : "no/unknown").append('\n');
        b.append("Offline speech model (Vosk): ").append(VoskModels.haveSpeech(c) ? "installed" : "not installed").append('\n');
        b.append("Always listening: ").append(ListenService.enabled(c) ? "on" : "off")
                .append(" · while app open: ").append(ListenService.inAppWanted(c) ? "on" : "off")
                .append(" · service ").append(ListenService.running ? "running" : "stopped")
                .append(" · holds ").append(ListenService.holds).append('\n');
        b.append("Wake phrase: ").append(WakeWord.phrase(p)).append('\n');
        b.append("AI provider: ").append(Provider.gemini(p) ? "Gemini" : "OpenAI-compatible")
                .append(" · OpenAI key ").append(Secrets.read(p, Secrets.OPENAI_KEY).trim().isEmpty() ? "not set" : "set")
                .append(" · Gemini key ").append(Secrets.read(p, Secrets.GEMINI_KEY).trim().isEmpty() ? "not set" : "set").append('\n');
        b.append("Whisper boost: ").append(Whisper.on(c) ? "on" : "off").append(" · response pause ").append(ResponseSpeed.endpointMs()).append(" ms")
                .append(" · reply speed ").append(ResponseSpeed.replyFast ? "Fast" : "Normal")
                .append(" · interrupting ").append(ResponseSpeed.bargeIn ? "on" : "off").append('\n');
        b.append("Key backup: ").append(KeyVault.statusLine(c)).append('\n');
        b.append("Speech-to-text: ").append(Provider.gemini(p) ? "Gemini " + p.getString("gemini_stt_model", Provider.GEMINI_STT_DEFAULT)
                + " (audio/wav, phone language " + java.util.Locale.getDefault().toLanguageTag() + " expected, verbatim)"   // 4.4.4
                : AiClient.sttLabel(p.getString("url", "https://api.openai.com/v1/chat/completions")))
                .append('\n');
        b.append(SttAudio.summary());
        String le = lastSttError;
        if (!le.isEmpty()) b.append("Last speech-to-text error: ").append(le).append('\n');
        try { b.append(LiveConnect.captureReports(c)); } catch (Throwable ignored) { }   // 4.4.12: no key values
        b.append("\nRecent events:\n");
        synchronized (LOG) { for (String l : LOG) b.append(l).append('\n'); }
        return redactSaved(c, b.toString());
    }
}
