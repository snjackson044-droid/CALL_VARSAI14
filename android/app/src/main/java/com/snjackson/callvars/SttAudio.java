package com.snjackson.callvars;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * 4.4.2: the audio that goes to a speech recognizer, made right. Plain Java (no Android), so it is tested on a computer.
 *
 * - {@link Converter}: whatever the microphone really delivers (any rate, mono or stereo, 16-bit) becomes 16 kHz mono
 *   16-bit, with a proper low-pass (windowed sinc) so 44.1 / 48 kHz audio doesn't alias into mush.
 * - {@link #prepare}: per-turn level fix before transcription. Samsung's raw sources are quiet (no AGC); speech peaking
 *   at -35 dBFS comes back from recognizers as nothing or as wrong words. The turn is DC-blocked and gained so its peak
 *   sits near -3 dBFS, with a soft limiter so it never clips, and a lower gain cap on near-silence so hiss isn't pumped up.
 * - {@link #wav}: the WAV header always built from the real rate / channels / bit depth; {@link #parseWav} reads one back.
 * - {@link Agc}: a gentle streaming gain for the offline wake word (Vosk hears quiet raw audio badly).
 * - {@link #last}: the exact audio last sent to a recognizer, for "Play what he heard" and Copy diagnostics.
 */
final class SttAudio {
    static final int RATE = 16000;
    /** Target peak for transcription audio: -3 dBFS. */
    static final double TARGET_PEAK = 32767 * 0.7079;
    static final double MAX_GAIN_DB = 30, MAX_GAIN_NEAR_SILENT_DB = 15;
    /** Turns whose loudest sample is under this are near-silence: they get the smaller gain cap. */
    static final double NEAR_SILENT_PEAK_DB = -55;

    private SttAudio() {}

    // ---------- rate / channel conversion ----------

    /** Streaming converter: interleaved 16-bit PCM at inRate with ch channels in, 16 kHz mono 16-bit out. */
    static final class Converter {
        final int inRate, channels;
        final boolean passthrough;
        private final double step;      // input samples per output sample
        private final double fc;        // cutoff, cycles per input sample
        private final int half;         // taps per side
        private float[] buf = new float[4096];
        private int bufLen;
        private double t;               // position (in buf) of the next output sample
        private short[] fifo = new short[2048];
        private int fifoLen;

        Converter(int inRate, int channels) {
            this.inRate = inRate <= 0 ? RATE : inRate;
            this.channels = Math.max(1, channels);
            this.passthrough = this.inRate == RATE && this.channels == 1;
            step = (double) this.inRate / RATE;
            fc = 0.5 * Math.min(1.0, 1.0 / step) * 0.90;
            half = (int) Math.ceil(10 * Math.max(1.0, step));
            bufLen = half;      // leading zeros so the first output sample has history
            t = half;
        }

        /** Feeds n interleaved samples; converted samples queue up for {@link #take}. */
        void feed(short[] in, int n) {
            if (n <= 0) return;
            int frames = n / channels;
            if (passthrough) { pushOut(in, frames); return; }
            ensure(bufLen + frames);
            for (int f = 0; f < frames; f++) {
                int sum = 0;
                for (int c = 0; c < channels; c++) sum += in[f * channels + c];
                buf[bufLen++] = (float) sum / channels;
            }
            // Make every output sample whose window is complete.
            while (t + half < bufLen) {
                int center = (int) Math.floor(t);
                double frac = t - center;
                double acc = 0, wsum = 0;
                for (int k = -half + 1; k <= half; k++) {
                    double x = k - frac;
                    double w = kernel(x);
                    acc += w * buf[center + k];
                    wsum += w;
                }
                double v = wsum != 0 ? acc / wsum : 0;
                if (fifoLen == fifo.length) fifo = java.util.Arrays.copyOf(fifo, fifo.length * 2);
                fifo[fifoLen++] = clip(v);
                t += step;
            }
            // Drop input no output needs any more.
            int drop = (int) Math.floor(t) - half;
            if (drop > 0) {
                System.arraycopy(buf, drop, buf, 0, bufLen - drop);
                bufLen -= drop;
                t -= drop;
            }
        }

        private double kernel(double x) {
            if (Math.abs(x) >= half) return 0;
            double s = x == 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * x) / (Math.PI * x);
            double win = 0.42 + 0.5 * Math.cos(Math.PI * x / half) + 0.08 * Math.cos(2 * Math.PI * x / half);   // Blackman
            return s * win;
        }

        private void ensure(int n) { if (n > buf.length) buf = java.util.Arrays.copyOf(buf, Math.max(n, buf.length * 2)); }

        private void pushOut(short[] in, int n) {
            if (fifoLen + n > fifo.length) fifo = java.util.Arrays.copyOf(fifo, Math.max(fifoLen + n, fifo.length * 2));
            System.arraycopy(in, 0, fifo, fifoLen, n);
            fifoLen += n;
        }

        int available() { return fifoLen; }

        /** Moves up to len converted samples into out. */
        int take(short[] out, int off, int len) {
            int k = Math.min(len, fifoLen);
            System.arraycopy(fifo, 0, out, off, k);
            System.arraycopy(fifo, k, fifo, 0, fifoLen - k);
            fifoLen -= k;
            return k;
        }

        /** Input samples (interleaved) to read for about outSamples of output. */
        int inputFor(int outSamples) {
            int frames = (int) Math.ceil(outSamples * step);
            return Math.max(channels, frames * channels);
        }

        String describe() {
            return inRate + " Hz " + (channels == 1 ? "mono" : channels == 2 ? "stereo" : channels + " ch")
                    + (passthrough ? "" : " \u2192 16000 Hz mono");
        }
    }

    /** Converts a whole recording at once. */
    static short[] toMono16k(short[] interleaved, int n, int inRate, int channels) {
        Converter c = new Converter(inRate, channels);
        if (c.passthrough) return java.util.Arrays.copyOf(interleaved, n);
        c.feed(interleaved, n);
        // Flush: enough zeros to push the window past the last real sample, then cut to the exact expected length.
        short[] pad = new short[(c.half + 2) * c.channels];
        c.feed(pad, pad.length);
        int expected = (int) Math.round((double) (n / c.channels) * RATE / c.inRate);
        short[] out = new short[Math.min(expected, c.available())];
        c.take(out, 0, out.length);
        return out;
    }

    static short clip(double v) {
        long r = Math.round(v);
        return (short) (r > 32767 ? 32767 : r < -32768 ? -32768 : r);
    }

    // ---------- per-turn level fix ----------

    static final class Prepared {
        final short[] pcm;
        final double rawPeakDb, peakDb, gainDb, rawLevelDb;
        Prepared(short[] pcm, double rawPeakDb, double peakDb, double gainDb, double rawLevelDb) {
            this.pcm = pcm; this.rawPeakDb = rawPeakDb; this.peakDb = peakDb; this.gainDb = gainDb; this.rawLevelDb = rawLevelDb;
        }
    }

    /** DC block, then gain so the peak sits near -3 dBFS, then a soft limiter that never lets a sample past -3 dBFS. 16 kHz mono in, 16 kHz mono out. */
    static Prepared prepare(short[] pcm) {
        if (pcm == null || pcm.length == 0) return new Prepared(new short[0], -120, -120, 0, -120);
        int n = pcm.length;
        double[] x = new double[n];
        // ~60 Hz one-pole high-pass, run backwards over the first 50 ms first so it starts settled.
        double a = Math.exp(-2 * Math.PI * 60.0 / RATE);
        double mean = 0;
        int warm = Math.min(n, RATE / 20);
        for (int i = 0; i < warm; i++) mean += pcm[i];
        mean /= Math.max(1, warm);
        double prevIn = mean, prevOut = 0;
        double peak = 0;
        double sumSq = 0;
        for (int i = 0; i < n; i++) {
            double in = pcm[i];
            double out = a * (prevOut + in - prevIn);
            prevIn = in; prevOut = out;
            x[i] = out;
            double m = Math.abs(out);
            if (m > peak) peak = m;
            sumSq += out * out;
        }
        double rawPeak = 0;
        for (short s : pcm) rawPeak = Math.max(rawPeak, Math.abs((double) s));
        // A robust peak: the 99.9th percentile of |x|, so a single click doesn't hold the gain down.
        int[] hist = new int[32769];
        for (double v : x) hist[(int) Math.min(32768, Math.abs(v))]++;
        int need = (int) Math.ceil(n * 0.001), acc = 0, p999 = 0;
        for (int v = 32768; v >= 0; v--) { acc += hist[v]; if (acc > need) { p999 = v; break; } }
        double ref = Math.max(Math.max(p999, peak / 4.0), 1.0);
        double rawPeakDb = db(rawPeak);
        double levelDb = db(Math.sqrt(sumSq / n));
        double cap = rawPeakDb < NEAR_SILENT_PEAK_DB ? MAX_GAIN_NEAR_SILENT_DB : MAX_GAIN_DB;
        double gain = Math.min(TARGET_PEAK / ref, Math.pow(10, cap / 20));
        short[] out = new short[n];
        double knee = TARGET_PEAK * 0.7079, ceil = TARGET_PEAK, outPeak = 0;   // soft knee from -6 dBFS, never above -3 dBFS
        for (int i = 0; i < n; i++) {
            double v = x[i] * gain;
            double m = Math.abs(v);
            if (m > knee) m = knee + (ceil - knee) * Math.tanh((m - knee) / (ceil - knee));
            v = Math.copySign(m, v);
            out[i] = clip(v);
            outPeak = Math.max(outPeak, Math.abs((double) out[i]));
        }
        return new Prepared(out, rawPeakDb, db(outPeak), 20 * Math.log10(gain), levelDb);
    }

    static double db(double amp) { return amp < 0.5 ? -120 : 20 * Math.log10(amp / 32768.0); }

    static double peakDb(short[] pcm) {
        double p = 0;
        if (pcm != null) for (short s : pcm) p = Math.max(p, Math.abs((double) s));
        return db(p);
    }

    // ---------- WAV ----------

    /** A 16-bit PCM WAV with a header built from the real rate and channel count. */
    static byte[] wav(short[] pcm, int rate, int channels) {
        int bytes = pcm.length * 2;
        byte[] out = new byte[44 + bytes];
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        bb.put(new byte[]{'R', 'I', 'F', 'F'}).putInt(36 + bytes).put(new byte[]{'W', 'A', 'V', 'E'})
          .put(new byte[]{'f', 'm', 't', ' '}).putInt(16).putShort((short) 1).putShort((short) channels).putInt(rate)
          .putInt(rate * channels * 2).putShort((short) (channels * 2)).putShort((short) 16)
          .put(new byte[]{'d', 'a', 't', 'a'}).putInt(bytes);
        for (short s : pcm) bb.putShort(s);
        return out;
    }

    static final class WavInfo {
        int rate, channels, bits, format, dataOffset, dataLen;
        double seconds() { return channels > 0 && bits > 0 && rate > 0 ? dataLen / (double) (rate * channels * bits / 8) : 0; }
    }

    /** Reads a WAV header (walks the chunks). Null when it isn't a PCM WAV. */
    static WavInfo parseWav(byte[] w) {
        if (w == null || w.length < 12 || w[0] != 'R' || w[1] != 'I' || w[2] != 'F' || w[3] != 'F'
                || w[8] != 'W' || w[9] != 'A' || w[10] != 'V' || w[11] != 'E') return null;
        ByteBuffer bb = ByteBuffer.wrap(w).order(ByteOrder.LITTLE_ENDIAN);
        WavInfo info = new WavInfo();
        int pos = 12;
        boolean fmt = false;
        while (pos + 8 <= w.length) {
            String id = new String(w, pos, 4, java.nio.charset.StandardCharsets.US_ASCII);
            int size = bb.getInt(pos + 4);
            int body = pos + 8;
            if (size < 0) return null;
            if (id.equals("fmt ") && body + 16 <= w.length) {
                info.format = bb.getShort(body) & 0xFFFF;
                info.channels = bb.getShort(body + 2) & 0xFFFF;
                info.rate = bb.getInt(body + 4);
                info.bits = bb.getShort(body + 14) & 0xFFFF;
                fmt = true;
            } else if (id.equals("data")) {
                info.dataOffset = body;
                info.dataLen = Math.min(size, w.length - body);
                return fmt ? info : null;
            }
            pos = body + size + (size & 1);
        }
        return null;
    }

    /** The 16 kHz mono samples of a WAV, converting rate / channels when needed. Null if it isn't 16-bit PCM. */
    static short[] pcm16kOf(byte[] w) {
        WavInfo i = parseWav(w);
        if (i == null || i.format != 1 || i.bits != 16) return null;
        int n = i.dataLen / 2;
        short[] s = new short[n];
        ByteBuffer.wrap(w, i.dataOffset, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(s);
        return i.rate == RATE && i.channels == 1 ? s : toMono16k(s, n, i.rate, i.channels);
    }

    // ---------- streaming gain for the wake word ----------

    /** Gentle AGC: aims speech peaks at -12 dBFS, at most +20 dB, quick to back off, slow to rise. */
    static final class Agc {
        private double env = 1000, gainDb = 0;
        void process(short[] s, int n) {
            if (n <= 0) return;
            double pk = 0;
            for (int i = 0; i < n; i++) pk = Math.max(pk, Math.abs((double) s[i]));
            env = Math.max(pk, env * 0.97);
            double floorEnv = 32768 * Math.pow(10, -50 / 20.0);   // below -50 dBFS it's room noise: don't chase it
            double want = 20 * Math.log10(32768 * Math.pow(10, -12 / 20.0) / Math.max(env, floorEnv));
            want = Math.max(0, Math.min(20, want));
            gainDb += (want - gainDb) * (want < gainDb ? 0.5 : 0.05);
            double g = Math.pow(10, gainDb / 20);
            if (g <= 1.001) return;
            for (int i = 0; i < n; i++) {
                double v = s[i] * g;
                double m = Math.abs(v);
                if (m > 26000) m = 26000 + 6000 * Math.tanh((m - 26000) / 6000);
                s[i] = clip(Math.copySign(m, v));
            }
        }
        double gainDb() { return gainDb; }
    }

    // ---------- what he heard last ----------

    /** The exact audio last sent to a recognizer, and how it went. No transcript text (diagnostics stay private). */
    static final class Heard {
        short[] pcm = new short[0];
        int rate = RATE, channels = 1;
        String recognizer = "", micFormat = "", error = "", where = "";
        double rawPeakDb = -120, peakDb = -120, gainDb = 0;
        boolean words;
        long at;
        double seconds() { return pcm.length / (double) rate; }

        String line() {
            String base = String.format(Locale.US, "%s \u00B7 %d Hz mono 16-bit \u00B7 %.1f s \u00B7 peak %.0f dBFS (mic %.0f dBFS, gain %+.0f dB)",
                    recognizer.isEmpty() ? "no recognizer" : recognizer, rate, seconds(), peakDb, rawPeakDb, gainDb);
            if (!micFormat.isEmpty()) base += " \u00B7 mic " + micFormat;
            if (!error.isEmpty()) base += " \u00B7 error: " + error;
            else base += words ? " \u00B7 got words" : " \u00B7 no words";
            return base;
        }
    }

    static volatile Heard last;

    /** Records what was sent (call this with the prepared audio before transcribing). */
    static Heard remember(String where, Prepared p, String micFormat) {
        Heard h = new Heard();
        h.where = where == null ? "" : where;
        h.pcm = p.pcm;
        h.rawPeakDb = p.rawPeakDb;
        h.peakDb = p.peakDb;
        h.gainDb = p.gainDb;
        h.micFormat = micFormat == null ? "" : micFormat;
        h.at = System.currentTimeMillis();
        last = h;
        return h;
    }

    /** Lines for Copy diagnostics. */
    static String summary() {
        Heard h = last;
        if (h == null) return "Last audio sent to a recognizer: none yet\n";
        long ago = (System.currentTimeMillis() - h.at) / 1000;
        return "Last audio sent to a recognizer (" + h.where + ", " + ago + " s ago): " + h.line() + "\n";
    }
}
