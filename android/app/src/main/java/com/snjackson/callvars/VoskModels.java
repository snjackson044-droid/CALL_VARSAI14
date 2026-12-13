package com.snjackson.callvars;

import android.content.Context;

import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.SpeakerModel;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The free, offline Vosk models: a small English speech model (wake word, ~40 MB) and the speaker model
 * (voice lock x-vectors, ~13 MB). They are data, not code: downloaded once into the app's own storage the first time
 * the user turns on Always listening or teaches his their voice, then loaded from disk. No key and no account.
 */
final class VoskModels {
    static final String SPEECH_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip";
    static final String SPEAKER_URL = "https://alphacephei.com/vosk/models/vosk-model-spk-0.4.zip";

    interface Progress { void update(String text); }

    private static Model speech;
    private static SpeakerModel speaker;
    private static boolean logSet;

    private VoskModels() {}

    static File speechDir(Context c) { return new File(c.getFilesDir(), "vosk/speech"); }
    static File speakerDir(Context c) { return new File(c.getFilesDir(), "vosk/speaker"); }

    static boolean haveSpeech(Context c) { return new File(speechDir(c), "am/final.mdl").isFile(); }
    static boolean haveSpeaker(Context c) { return new File(speakerDir(c), "final.ext.raw").isFile(); }

    /** Downloads whatever is missing. Blocking; run off the UI thread. Returns null on success, else why it failed. */
    static String ensure(Context c, boolean wantSpeaker, Progress p) {
        try {
            if (!haveSpeech(c)) download(c, SPEECH_URL, speechDir(c), "speech model (about 40 MB)", p);
            if (wantSpeaker && !haveSpeaker(c)) download(c, SPEAKER_URL, speakerDir(c), "voice model (about 14 MB)", p);
            return null;
        } catch (Exception e) {
            return e.getMessage() == null ? e.toString() : e.getMessage();
        }
    }

    /** The speech model, loaded once; null when it isn't downloaded or can't load. */
    static synchronized Model speech(Context c) {
        if (speech != null) return speech;
        if (!haveSpeech(c)) return null;
        quiet();
        try {
            speech = new Model(speechDir(c).getAbsolutePath());
        } catch (Throwable t) {
            speech = null;
            MicDoctor.log("Offline speech model failed to load (" + t.getClass().getSimpleName() + "); get it again in Offline mode");
        }
        return speech;
    }

    /** The speaker (x-vector) model, loaded once; null when it isn't downloaded or can't load. */
    static synchronized SpeakerModel speaker(Context c) {
        if (speaker != null) return speaker;
        if (!haveSpeaker(c)) return null;
        quiet();
        try {
            speaker = new SpeakerModel(speakerDir(c).getAbsolutePath());
        } catch (Throwable t) {
            speaker = null;
        }
        return speaker;
    }

    private static void quiet() {
        if (logSet) return;
        logSet = true;
        try { LibVosk.setLogLevel(LogLevel.WARNINGS); } catch (Throwable ignored) { }
    }

    private static void download(Context c, String url, File dest, String what, Progress p) throws Exception {
        File tmp = new File(dest.getParentFile(), dest.getName() + ".part");
        deleteTree(tmp);
        if (!tmp.mkdirs() && !tmp.isDirectory()) throw new Exception("No room to save the " + what);
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(60000);
        if (con.getResponseCode() != 200) throw new Exception("Download of the " + what + " failed (HTTP " + con.getResponseCode() + ")");
        long total = con.getContentLengthLong();
        String rootCanon = tmp.getCanonicalPath() + File.separator;
        long[] read = {0};
        long lastShown = 0;
        try (InputStream raw = new BufferedInputStream(con.getInputStream());
             ZipInputStream zip = new ZipInputStream(new CountingStream(raw, read))) {
            ZipEntry e;
            byte[] buf = new byte[64 * 1024];
            while ((e = zip.getNextEntry()) != null) {
                // Strip the zip's top folder (vosk-model-...), and refuse any path that leaves the folder.
                String name = e.getName();
                int slash = name.indexOf('/');
                String rel = slash >= 0 ? name.substring(slash + 1) : name;
                if (rel.isEmpty()) continue;
                File out = new File(tmp, rel);
                if (!out.getCanonicalPath().startsWith(rootCanon)) throw new Exception("Bad file in the " + what);
                if (e.isDirectory()) { out.mkdirs(); continue; }
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zip.read(buf)) > 0) {
                        os.write(buf, 0, n);
                        if (p != null && total > 0 && read[0] - lastShown > total / 50) {
                            lastShown = read[0];
                            p.update("Downloading the " + what + ": " + (read[0] * 100 / total) + "%");
                        }
                    }
                }
            }
        } finally {
            con.disconnect();
        }
        deleteTree(dest);
        if (!tmp.renameTo(dest)) throw new Exception("Couldn't save the " + what);
        if (p != null) p.update("The " + what + " is ready");
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    /** Counts compressed bytes read, for the progress percentage. */
    private static final class CountingStream extends java.io.FilterInputStream {
        private final long[] count;
        CountingStream(InputStream in, long[] count) { super(in); this.count = count; }
        @Override public int read() throws java.io.IOException { int b = super.read(); if (b >= 0) count[0]++; return b; }
        @Override public int read(byte[] b, int off, int len) throws java.io.IOException {
            int n = super.read(b, off, len);
            if (n > 0) count[0] += n;
            return n;
        }
    }
}
