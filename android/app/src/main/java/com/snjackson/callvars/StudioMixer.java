package com.snjackson.callvars;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;

import com.pedro.common.TimeUtils;
import com.pedro.encoder.Frame;
import com.pedro.encoder.input.audio.GetMicrophoneData;
import com.pedro.encoder.input.sources.audio.AudioSource;

/**
 * 4.4 Live Studio audio: one RootEncoder audio source that mixes his microphone with his voice, so his voice is in the
 * stream itself (not only coming out of the phone speaker and back in through the mic).
 *
 * His mic: its own AudioRecord, or, while a call with him is running, the call's microphone frames (shared through
 * LiveConversation.micTap, so two recorders never fight over the mic). His voice: every line he speaks while live is
 * rendered to PCM (AI voice mp3 decoded, or the phone voice rendered to a file) and handed to {@link #play}, which mixes it
 * into the stream and, if monitoring is on, also plays it on the phone. While he talks and he isn't on headphones, his
 * mic is ducked so the speaker doesn't echo him into the stream twice.
 */
final class StudioMixer extends AudioSource implements LiveConversation.VoiceTap, LiveConversation.MicTap {
    private static final int FRAME = 1024;   // samples per channel per block (~23 ms at 44.1 kHz)

    volatile boolean himMuted, herMuted, headphones, monitor = true;
    volatile float herGain = 1f, micGain = 1f, monitorVolume = 0.8f;
    volatile float himLevel, herLevel;

    private volatile boolean running;
    private Thread thread;
    private AudioRecord rec;
    private int rate = 44100;
    private boolean stereo = true;

    // His voice, already at the stream rate, waiting to be mixed.
    // Allocated when the stream starts (the app builds the studio at launch; no reason to hold ~5 MB until then).
    private final Object herLock = new Object();
    private short[] her = new short[0];
    private int herRead, herWrite, herCount;
    // The call's microphone (upsampled), when a call is running.
    private short[] callMic = new short[0];
    private int cmRead, cmWrite, cmCount;
    private volatile long callMicAt;
    private final Object callMicLock = new Object();
    private volatile AudioTrack track;
    private volatile boolean stopLine;

    /** 4.4.13: gets every microphone block the stream gets (raw, before Mute me / ducking), so the room ear needs no second recorder. */
    interface RoomEar { void pcm(short[] mono, int n, int rate); }
    volatile RoomEar ear;
    private boolean wasCall;
    private long callSince;

    @Override
    protected boolean create(int sampleRate, boolean isStereo, boolean echoCanceler, boolean noiseSuppressor) {
        rate = sampleRate;
        stereo = isStereo;
        return true;
    }

    @Override
    public void start(GetMicrophoneData getMicrophoneData) {
        setGetMicrophoneData(getMicrophoneData);
        if (running) return;
        synchronized (herLock) { if (her.length != rate * 60) { her = new short[rate * 60]; herRead = herWrite = herCount = 0; } }
        synchronized (callMicLock) { if (callMic.length != rate * 2) { callMic = new short[rate * 2]; cmRead = cmWrite = cmCount = 0; } }
        running = true;
        thread = new Thread(this::loop, "studio-mixer");
        thread.start();
    }

    @Override
    public void stop() {
        running = false;
        if (thread != null) { thread.interrupt(); thread = null; }
        closeRec();
    }

    @Override public boolean isRunning() { return running; }

    @Override public void release() { stop(); }

    // ---------- the mixing loop ----------

    private void loop() {
        short[] mic = new short[FRAME];
        short[] voice = new short[FRAME];
        long frameNs = 1_000_000_000L * FRAME / rate;
        long next = System.nanoTime();
        while (running) {
            // 4.4.1: let go the moment a call starts. 4.4.13: but only for as long as the call actually sends its microphone
            // frames. A call taking turns with the phone's recognizer sends none, and before, the stream (and anything
            // listening to it) then got silence for the whole call. With the room ear on (it pauses that recognizer), the
            // mixer takes the mic back after 3 s without frames.
            long nowMs = System.currentTimeMillis();
            boolean callNow = MicDoctor.callActive;
            if (callNow && !wasCall) callSince = nowMs;
            wasCall = callNow;
            boolean useCall = nowMs - callMicAt < 400 || (callNow && (!LiveConversation.roomEar || nowMs - callSince < 3000));
            int got;
            if (useCall) {
                closeRec();
                // Pace ourselves: the call's recorder delivers in its own rhythm.
                long wait = next - System.nanoTime();
                if (wait > 0) try { Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L)); } catch (InterruptedException e) { break; }
                next += frameNs;
                got = takeCallMic(mic);
            } else {
                if (rec == null && !openRec()) {
                    java.util.Arrays.fill(mic, (short) 0);
                    try { Thread.sleep(frameNs / 1_000_000L); } catch (InterruptedException e) { break; }
                    got = FRAME;
                } else {
                    got = readFully(mic);
                    if (got <= 0) continue;
                }
                next = System.nanoTime() + frameNs;
            }
            RoomEar e = ear;   // 4.4.13: the same capture feeds the room ear (speech-to-text) and the encoder
            if (e != null && got > 0) try { e.pcm(mic, got, rate); } catch (Exception ignored) { }
            int herN = takeHer(voice, got);
            boolean herTalking = herN > 0;
            himLevel = StudioAudio.level(mic, got);
            herLevel = herTalking ? StudioAudio.level(voice, got) : 0f;
            float mg = himMuted ? 0f : micGain * (herTalking && monitor && !headphones ? 0.2f : 1f);
            float hg = herMuted ? 0f : herGain;
            int ch = stereo ? 2 : 1;
            byte[] out = new byte[got * ch * 2];
            for (int i = 0; i < got; i++) {
                short v = StudioAudio.clip(mic[i] * mg + (i < herN ? voice[i] * hg : 0));
                for (int c = 0; c < ch; c++) {
                    int o = (i * ch + c) * 2;
                    out[o] = (byte) (v & 0xFF);
                    out[o + 1] = (byte) ((v >> 8) & 0xFF);
                }
            }
            GetMicrophoneData sink = getGetMicrophoneData();
            if (sink != null) sink.inputPCMData(new Frame(out, 0, out.length, TimeUtils.getCurrentTimeMicro()));
        }
        closeRec();
    }

    private int readFully(short[] buf) {
        AudioRecord r = rec;
        if (r == null) return 0;
        int off = 0;
        while (off < buf.length && running) {
            int n = r.read(buf, off, buf.length - off);
            if (n <= 0) return off;
            off += n;
        }
        return off;
    }

    @SuppressLint("MissingPermission")
    private boolean openRec() {
        try {
            int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 2, FRAME * 8));
            if (r.getState() != AudioRecord.STATE_INITIALIZED) { r.release(); return false; }
            VoiceLock.effects(r.getAudioSessionId());
            r.startRecording();
            rec = r;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void closeRec() {
        AudioRecord r = rec;
        rec = null;
        if (r != null) try { r.stop(); r.release(); } catch (Exception ignored) { }
    }

    // ---------- the call's microphone (LiveConversation.MicTap) ----------

    @Override
    public void pcm(short[] frame, int n, int fromRate) {
        if (!running) return;
        short[] part = new short[n];
        System.arraycopy(frame, 0, part, 0, n);
        short[] up = StudioAudio.resample(part, fromRate, rate);
        synchronized (callMicLock) {
            if (callMic.length == 0) return;
            for (short v : up) {
                if (cmCount == callMic.length) { cmRead = (cmRead + 1) % callMic.length; cmCount--; }
                callMic[cmWrite] = v;
                cmWrite = (cmWrite + 1) % callMic.length;
                cmCount++;
            }
        }
        callMicAt = System.currentTimeMillis();
    }

    private int takeCallMic(short[] out) {
        synchronized (callMicLock) {
            if (callMic.length == 0) { java.util.Arrays.fill(out, (short) 0); return out.length; }
            int n = Math.min(out.length, cmCount);
            for (int i = 0; i < n; i++) { out[i] = callMic[cmRead]; cmRead = (cmRead + 1) % callMic.length; }
            cmCount -= n;
            for (int i = n; i < out.length; i++) out[i] = 0;
            // Keep latency low: if the call delivered a burst, drop the backlog beyond ~200 ms.
            int max = rate / 5;
            if (cmCount > max) { int drop = cmCount - max; cmRead = (cmRead + drop) % callMic.length; cmCount = max; }
        }
        return out.length;
    }

    // ---------- his voice (LiveConversation.VoiceTap) ----------

    private int takeHer(short[] out, int want) {
        synchronized (herLock) {
            int n = Math.min(want, herCount);
            for (int i = 0; i < n; i++) { out[i] = her[herRead]; herRead = (herRead + 1) % her.length; }
            herCount -= n;
            return n;
        }
    }

    private void pushHer(short[] pcm) {
        synchronized (herLock) {
            for (short v : pcm) {
                if (herCount >= her.length) break;
                her[herWrite] = v;
                herWrite = (herWrite + 1) % her.length;
                herCount++;
            }
        }
    }

    boolean herQueued() { synchronized (herLock) { return herCount > 0; } }

    /** 4.4.13: his voice is going out right now (into the stream, or on the phone speaker). */
    boolean herAudible() { return herQueued() || track != null; }

    /** Plays one line: into the stream mix and (monitor on) the phone speaker. Blocks until it has played. */
    @Override
    public void play(short[] pcm, int fromRate) {
        if (pcm == null || pcm.length == 0) return;
        stopLine = false;
        pushHer(StudioAudio.resample(pcm, fromRate, rate));
        long durMs = 1000L * pcm.length / Math.max(1, fromRate);
        long start = System.currentTimeMillis();
        if (monitor && !herMuted) {
            AudioTrack t = null;
            try {
                int min = AudioTrack.getMinBufferSize(fromRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                t = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(fromRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setBufferSizeInBytes(Math.max(min, 8192)).setTransferMode(AudioTrack.MODE_STREAM).build();
                t.setVolume(Math.max(0f, Math.min(1f, monitorVolume * herGain)));
                track = t;
                t.play();
                int off = 0;
                while (off < pcm.length && !stopLine) {
                    int n = t.write(pcm, off, Math.min(4096, pcm.length - off));
                    if (n <= 0) break;
                    off += n;
                }
            } catch (Exception ignored) {
            } finally {
                if (t != null) {
                    long left = durMs - (System.currentTimeMillis() - start);
                    if (!stopLine && left > 0) try { Thread.sleep(Math.min(left + 150, 4000)); } catch (InterruptedException ignored) { }
                    try { t.stop(); t.release(); } catch (Exception ignored) { }
                }
                track = null;
            }
        }
        // Wait until the stream has taken the whole line, so captions and the next line stay in step.
        while (!stopLine && herQueued() && running && System.currentTimeMillis() - start < durMs + 5000) {
            try { Thread.sleep(40); } catch (InterruptedException e) { break; }
        }
    }

    /** He was cut off (hush, barge-in, mute): drop what's queued now. */
    @Override
    public void cut() {
        stopLine = true;
        synchronized (herLock) { herCount = 0; herRead = herWrite = 0; }
        AudioTrack t = track;
        if (t != null) try { t.pause(); t.flush(); } catch (Exception ignored) { }
    }
}
