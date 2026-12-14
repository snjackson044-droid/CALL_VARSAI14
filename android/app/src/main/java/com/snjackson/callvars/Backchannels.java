package com.snjackson.callvars;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.util.Random;

/**
 * 4.4.18: his little listening sounds ("mm-hm", "right", "yeah", "okay"), made once in his current voice and kept on the
 * phone, so one can play the moment a short pause comes, with no network and no wait. Played softly on the call's own audio
 * channel (so the phone's echo canceler knows about them), and the call's ear treats the time they play, plus a short
 * tail, as his own sound: it is never taken for the person talking and never sent to speech-to-text.
 *
 * When to play one is decided by ListenReactions (local voice activity only, nothing in the cloud).
 */
final class Backchannels {
    private Backchannels() { }

    static final String[] WORDS = {"Mm-hm.", "Right.", "Yeah.", "Okay."};
    /** Renders one line in his voice: {short[] pcm, Integer rate} (LiveConversation.renderVoice). */
    interface Renderer { Object[] render(String text) throws Exception; }

    private static volatile String readyKey = "", clipsKey = "";
    private static volatile short[][] clips = new short[0][];
    private static volatile int[] rates = new int[0];
    private static volatile boolean busy;
    private static volatile AudioTrack track;
    private static volatile long ownUntil;      // System.currentTimeMillis(): his sound (plus its tail) until then
    private static int lastIndex = -1;
    private static final Random rnd = new Random();

    /** Makes (or loads) the clips for this voice in the background. Cheap when they are already on the phone. */
    static void prepare(Context ctx, String voiceKey, Renderer r) {
        if (FaceSettings.reactions == FaceSettings.OFF || voiceKey == null || busy || voiceKey.equals(readyKey)) return;
        busy = true;
        if (!voiceKey.equals(clipsKey)) { clips = new short[0][]; rates = new int[0]; }   // never his old voice
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                File dir = new File(app.getFilesDir(), "backchannel");
                dir.mkdirs();
                String safe = voiceKey.replaceAll("[^A-Za-z0-9]", "_");
                short[][] out = new short[WORDS.length][];
                int[] rs = new int[WORDS.length];
                int have = 0;
                for (int i = 0; i < WORDS.length; i++) {
                    File f = new File(dir, safe + "_" + i + ".pcm");
                    Object[] clip = load(f);
                    if (clip == null) {
                        try {
                            Object[] made = r.render(WORDS[i]);
                            short[] pcm = shape((short[]) made[0], (Integer) made[1]);
                            if (pcm != null) { clip = new Object[]{pcm, made[1]}; save(f, pcm, (Integer) made[1]); }
                        } catch (Exception e) {
                            MicDoctor.log("Listening sounds not ready yet (" + e.getClass().getSimpleName() + ")");
                        }
                    }
                    if (clip != null) { out[have] = (short[]) clip[0]; rs[have] = (Integer) clip[1]; have++; }
                }
                if (have > 0) {
                    short[][] c = new short[have][];
                    int[] rr = new int[have];
                    System.arraycopy(out, 0, c, 0, have);
                    System.arraycopy(rs, 0, rr, 0, have);
                    rates = rr;
                    clips = c;
                    clipsKey = voiceKey;
                    readyKey = have == WORDS.length ? voiceKey : "";
                }
            } finally { busy = false; }
        }, "backchannels").start();
    }

    static boolean ready() { return clips.length > 0; }

    /** True while one of his listening sounds (or its tail in the room) is playing: the ear ignores that audio. */
    static boolean ownAudio(long nowMs) { return nowMs < ownUntil; }

    /**
     * Plays one soft clip now. callChannel: play on the voice-call channel (inside a call); tailMs: how long after it the
     * microphone still counts as his sound (room echo on the loudspeaker). Returns false when nothing could play.
     */
    static boolean play(boolean callChannel, float volume, long tailMs) {
        short[][] c = clips;
        int[] rs = rates;
        int count = Math.min(c.length, rs.length);
        if (count == 0 || track != null) return false;
        int i = rnd.nextInt(count);
        if (count > 1 && i == lastIndex) i = (i + 1) % count;
        lastIndex = i;
        short[] pcm = c[i];
        int rate = rs[i];
        try {
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(callChannel ? AudioAttributes.USAGE_VOICE_COMMUNICATION : AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(pcm.length * 2).setTransferMode(AudioTrack.MODE_STATIC).build();
            t.write(pcm, 0, pcm.length);
            t.setVolume(Math.max(0f, Math.min(1f, volume)));
            long durMs = pcm.length * 1000L / rate;
            ownUntil = System.currentTimeMillis() + durMs + 60 + Math.max(0, tailMs);
            track = t;
            FaceBus.pcmClip(pcm, rate);
            t.play();
            new Thread(() -> {
                try { Thread.sleep(durMs + 80); } catch (InterruptedException ignored) { }
                release(t);
            }, "backchannel-play").start();
            return true;
        } catch (Exception e) {
            track = null;
            return false;
        }
    }

    /** Stops a clip that is playing (he is about to speak, or the call ended). */
    static void stop() {
        AudioTrack t = track;
        if (t != null) release(t);
    }

    private static void release(AudioTrack t) {
        try { t.stop(); } catch (Exception ignored) { }
        try { t.release(); } catch (Exception ignored) { }
        if (track == t) track = null;
    }

    // ---- making a clip soft and short: trim silence, gentle fades, about -10 dBFS peak ----

    static short[] shape(short[] pcm, int rate) {
        if (pcm == null || pcm.length < rate / 20) return null;
        int peak = 0;
        for (short s : pcm) peak = Math.max(peak, Math.abs((int) s));
        if (peak < 300) return null;
        int thr = Math.max(150, peak / 25);
        int a = 0, b = pcm.length - 1;
        while (a < pcm.length && Math.abs((int) pcm[a]) < thr) a++;
        while (b > a && Math.abs((int) pcm[b]) < thr) b--;
        a = Math.max(0, a - rate / 100);                 // keep 10 ms before the sound
        b = Math.min(pcm.length - 1, b + rate / 25);      // and 40 ms after
        int len = Math.min(b - a + 1, rate * 11 / 10);    // never longer than 1.1 s
        if (len < rate / 20) return null;
        short[] out = new short[len];
        double gain = 0.32 * 32767.0 / peak;
        int fadeIn = rate * 12 / 1000, fadeOut = Math.min(len / 3, rate * 50 / 1000);
        for (int i = 0; i < len; i++) {
            double g = gain;
            if (i < fadeIn) g *= i / (double) fadeIn;
            if (i > len - fadeOut) g *= (len - i) / (double) fadeOut;
            out[i] = (short) Math.max(-32768, Math.min(32767, Math.round(pcm[a + i] * g)));
        }
        return out;
    }

    private static Object[] load(File f) {
        if (!f.exists() || f.length() < 16) return null;
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new java.io.FileInputStream(f)))) {
            int rate = in.readInt(), n = in.readInt();
            if (rate < 8000 || rate > 48000 || n <= 0 || n > rate * 2) return null;
            short[] pcm = new short[n];
            for (int i = 0; i < n; i++) pcm[i] = in.readShort();
            return new Object[]{pcm, rate};
        } catch (Exception e) {
            return null;
        }
    }

    private static void save(File f, short[] pcm, int rate) {
        File tmp = new File(f.getPath() + ".tmp");
        try (DataOutputStream o = new DataOutputStream(new java.io.BufferedOutputStream(new java.io.FileOutputStream(tmp)))) {
            o.writeInt(rate);
            o.writeInt(pcm.length);
            for (short s : pcm) o.writeShort(s);
        } catch (Exception e) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(f)) tmp.delete();
    }
}
