package com.snjackson.callvars;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 4.4 Live Studio: small PCM helpers (decode his AI-voice mp3, read the phone voice's WAV, resample, mix). */
final class StudioAudio {
    private StudioAudio() {}

    /** Decodes any audio file Android can read (mp3, aac, wav) to 16-bit mono PCM. Returns {short[] pcm, Integer rate}. */
    static Object[] decodeToMono(File f) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(f.getAbsolutePath());
        int track = -1;
        MediaFormat fmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat m = ex.getTrackFormat(i);
            String mime = m.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) { track = i; fmt = m; break; }
        }
        if (track < 0) { ex.release(); throw new Exception("No audio in that file"); }
        ex.selectTrack(track);
        MediaCodec dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
        dec.configure(fmt, null, null, 0);
        dec.start();
        int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 24000;
        int channels = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inDone = false, outDone = false;
        long started = System.currentTimeMillis();
        try {
            while (!outDone && System.currentTimeMillis() - started < 30000) {
                if (!inDone) {
                    int ii = dec.dequeueInputBuffer(10000);
                    if (ii >= 0) {
                        ByteBuffer in = dec.getInputBuffer(ii);
                        int n = in == null ? -1 : ex.readSampleData(in, 0);
                        if (n < 0) { dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true; }
                        else { dec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0); ex.advance(); }
                    }
                }
                int oi = dec.dequeueOutputBuffer(info, 10000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                } else if (oi >= 0) {
                    ByteBuffer ob = dec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        byte[] chunk = new byte[info.size];
                        ob.position(info.offset);
                        ob.get(chunk, 0, info.size);
                        out.write(chunk);
                    }
                    dec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                }
            }
        } finally {
            try { dec.stop(); } catch (Exception ignored) { }
            dec.release();
            ex.release();
        }
        short[] inter = toShorts(out.toByteArray());
        return new Object[]{downmix(inter, Math.max(1, channels)), rate};
    }

    /** Reads a PCM WAV file (what TextToSpeech.synthesizeToFile writes). Returns {short[] pcm (mono), Integer rate}. */
    static Object[] readWav(File f) throws Exception {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            byte[] all = new byte[(int) Math.min(r.length(), 40L * 1024 * 1024)];
            r.readFully(all);
            ByteBuffer b = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
            if (all.length < 12 || all[0] != 'R' || all[1] != 'I' || all[2] != 'F' || all[3] != 'F') return decodeToMono(f);
            int pos = 12, rate = 22050, channels = 1, bits = 16;
            while (pos + 8 <= all.length) {
                String id = new String(all, pos, 4, "US-ASCII");
                int size = b.getInt(pos + 4);
                if ("fmt ".equals(id)) {
                    int format = b.getShort(pos + 8) & 0xFFFF;
                    channels = b.getShort(pos + 10);
                    rate = b.getInt(pos + 12);
                    bits = b.getShort(pos + 22);
                    if (format != 1 || bits != 16) return decodeToMono(f);
                } else if ("data".equals(id)) {
                    int len = Math.max(0, Math.min(size < 0 ? all.length : size, all.length - pos - 8));
                    byte[] d = new byte[len];
                    System.arraycopy(all, pos + 8, d, 0, len);
                    return new Object[]{downmix(toShorts(d), Math.max(1, channels)), rate};
                }
                pos += 8 + Math.max(0, size) + (size & 1);
            }
            throw new Exception("Empty voice file");
        }
    }

    static short[] toShorts(byte[] le) {
        short[] s = new short[le.length / 2];
        ByteBuffer.wrap(le).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(s);
        return s;
    }

    static short[] downmix(short[] inter, int channels) {
        if (channels <= 1) return inter;
        short[] m = new short[inter.length / channels];
        for (int i = 0; i < m.length; i++) {
            int sum = 0;
            for (int c = 0; c < channels; c++) sum += inter[i * channels + c];
            m[i] = (short) (sum / channels);
        }
        return m;
    }

    /** Linear-interpolation resampler (good enough for speech). */
    static short[] resample(short[] in, int from, int to) {
        if (from == to || in.length == 0) return in;
        int n = (int) ((long) in.length * to / from);
        short[] out = new short[n];
        double step = (double) from / to;
        for (int i = 0; i < n; i++) {
            double x = i * step;
            int j = (int) x;
            double frac = x - j;
            int a = in[Math.min(j, in.length - 1)], b = in[Math.min(j + 1, in.length - 1)];
            out[i] = (short) (a + (b - a) * frac);
        }
        return out;
    }

    static short clip(float v) { return (short) Math.max(-32768, Math.min(32767, Math.round(v))); }

    /** Root-mean-square level 0..1 of a block, for the studio's meters. */
    static float level(short[] s, int n) {
        if (n <= 0) return 0;
        double sum = 0;
        for (int i = 0; i < n; i++) sum += (double) s[i] * s[i];
        return (float) Math.min(1.0, Math.sqrt(sum / n) / 8000.0);
    }
}
