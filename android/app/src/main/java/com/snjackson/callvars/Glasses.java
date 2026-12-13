package com.snjackson.callvars;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaMetadataRetriever;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.view.KeyEvent;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 3.9 Smart glasses, the part that works without the call screen (also from the Always listening service):
 * which paired Bluetooth device is "my glasses", whether it's connected (AudioDeviceCallback, no permission needed),
 * call and wake-word audio routing to it, the glasses' touchpad buttons (a MediaSession that exists only while Glasses
 * mode is on), the newest photo or video from the glasses (shared to the app or picked with the system photo picker; 4.4.3:
 * the app has no photo or video permission and never scans the gallery), and describing it with the AI.
 *
 * These are white-label AI glasses run by the AIXcore app (com.legend.smartwatch.aigadgets). They act as a normal
 * Bluetooth headset; photos and videos reach the phone only after AIXcore syncs them over the glasses' own Wi-Fi.
 * There is no public SDK and no live video for other apps, and this app does not talk to AIXcore's private protocol.
 */
final class Glasses {
    static final String AIX_PKG = "com.legend.smartwatch.aigadgets";
    static final String REFERRER_PKG = AIX_PKG;
    static final String EXTRA_LOOK = "callvars_glasses_look";
    static final String TALK = "talk", LOOK = "look", STOP = "stop", NOTHING = "nothing";
    static final String[] ACTIONS = {TALK, LOOK, STOP, NOTHING};
    static final String[] ACTION_LABELS = {"Talk to him", "What am I looking at? (newest photo)", "Stop him talking", "Nothing"};

    static final String LOOK_PROMPT = "You are looking at a photo the user just took with their smart glasses, so it shows what they "
            + "are looking at, first person. Describe what matters in one to three short spoken sentences: the place, people "
            + "(never guess who they are), objects, any text you can read (read short text out), and anything they should "
            + "notice. If several frames from a video are shown side by side, describe what happens across them. Answer the "
            + "question if one is asked.";

    /** The call screen's glasses module while it exists (null when only the service is running). */
    static volatile SmartGlasses ui;
    private static final Set<String> holders = ConcurrentHashMap.newKeySet();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Context app;

    private Glasses() {}

    // ---------- Settings ----------

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("callvars", Context.MODE_PRIVATE); }
    static boolean on(Context c) { return prefs(c).getBoolean("glasses_mode", false); }
    static String name(Context c) { return prefs(c).getString("glasses_name", ""); }
    static String address(Context c) { return prefs(c).getString("glasses_addr", ""); }
    static boolean routeCalls(Context c) { return on(c) && !name(c).isEmpty() && prefs(c).getBoolean("glasses_route", true); }
    static boolean micForWake(Context c) { return on(c) && !name(c).isEmpty() && prefs(c).getBoolean("glasses_mic_wake", false); }
    static String buttonAction(Context c, String button) {
        String def = "tap".equals(button) ? TALK : "next".equals(button) ? LOOK : "prev".equals(button) ? STOP : NOTHING;
        return prefs(c).getString("glasses_btn_" + button, def);
    }
    static String actionLabel(String action) {
        for (int i = 0; i < ACTIONS.length; i++) if (ACTIONS[i].equals(action)) return ACTION_LABELS[i];
        return ACTION_LABELS[3];
    }

    static boolean aixcoreInstalled(Context c) { return c.getPackageManager().getLaunchIntentForPackage(AIX_PKG) != null; }

    /** Opens AIXcore (to take or sync media). False when it isn't installed. */
    static boolean openAixcore(Context c) {
        Intent i = c.getPackageManager().getLaunchIntentForPackage(AIX_PKG);
        if (i == null) return false;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        main.post(() -> { try { c.startActivity(i); } catch (Exception ignored) { } });
        return true;
    }

    // ---------- Which device is the glasses ----------

    private static boolean isBt(AudioDeviceInfo d) {
        int t = d.getType();
        return t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || t == 26 /* TYPE_BLE_HEADSET */ || t == 27 /* TYPE_BLE_SPEAKER */ || t == 30 /* TYPE_BLE_BROADCAST */;
    }

    static boolean matches(Context c, AudioDeviceInfo d) {
        if (d == null || !isBt(d)) return false;
        String want = name(c), addr = address(c);
        if (want.isEmpty()) return false;
        String pn = String.valueOf(d.getProductName()).trim();
        if (pn.equalsIgnoreCase(want.trim())) return true;
        try {
            String a = d.getAddress();
            if (!addr.isEmpty() && a != null && a.equalsIgnoreCase(addr)) return true;
        } catch (Exception ignored) { }
        return false;
    }

    static boolean connected(Context c) {
        if (name(c).isEmpty()) return false;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) if (matches(c, d)) return true;
        return false;
    }

    /** The glasses as a call-audio device (Android 12+), or null. */
    static AudioDeviceInfo commDevice(Context c) {
        if (Build.VERSION.SDK_INT < 31 || name(c).isEmpty()) return null;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        for (AudioDeviceInfo d : am.getAvailableCommunicationDevices())
            if (d.getType() != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && matches(c, d)) return d;
        return null;
    }

    /** The glasses' microphone, or null. */
    static AudioDeviceInfo inputDevice(Context c) {
        if (name(c).isEmpty()) return null;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) if (matches(c, d)) return d;
        return null;
    }

    /** Names of Bluetooth audio devices connected right now (works without the Nearby devices permission). */
    static List<String> connectedNames(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
            if (isBt(d)) out.add(String.valueOf(d.getProductName()).trim());
        return new ArrayList<>(out);
    }

    static String statusLine(Context c) {
        if (!on(c)) return "Glasses mode is off.";
        if (name(c).isEmpty()) return "Glasses mode is on, but no glasses are chosen yet.";
        return name(c) + (connected(c) ? " is connected." : " isn't connected right now.")
                + (session != null ? " Glasses buttons go to him." : "");
    }

    // ---------- Who needs the glasses features: the call screen ("app") and the Always listening service ("service") ----------

    static void attach(Context c, String who) {
        app = c.getApplicationContext();
        holders.add(who);
        refresh(c);
    }

    static void detach(Context c, String who) {
        holders.remove(who);
        refresh(c);
    }

    /** Starts or stops the connection monitor and the button session to match the settings. */
    static void refresh(Context c) {
        Context ac = c.getApplicationContext();
        app = ac;
        main.post(() -> {
            boolean want = on(ac) && !holders.isEmpty();
            if (want) startMonitor(ac); else stopMonitor(ac);
            updateButton(ac);
        });
    }

    // ---------- Connected / disconnected ----------

    private static AudioDeviceCallback monitor;
    private static volatile boolean connectedNow;

    private static void startMonitor(Context c) {
        if (monitor != null) return;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        connectedNow = connected(c);
        monitor = new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { changed(c); }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { changed(c); }
        };
        am.registerAudioDeviceCallback(monitor, main);
    }

    private static void stopMonitor(Context c) {
        if (monitor == null) return;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        try { am.unregisterAudioDeviceCallback(monitor); } catch (Exception ignored) { }
        monitor = null;
    }

    private static void changed(Context c) {
        boolean now = connected(c);
        if (now == connectedNow) return;
        connectedNow = now;
        updateButton(c);
        SmartGlasses u = ui;
        if (now) {
            // Give Bluetooth a moment to settle before talking or moving call audio.
            main.postDelayed(() -> {
                say(c, "Glasses connected.");
                if (ListenService.holds.contains("live") && routeCalls(c)) BluetoothAudio.applyPreferred(c, prefs(c));
                if (micForWake(c)) ListenService.refresh(c);
            }, 1500);
            if (u != null) u.status("Glasses connected");
        } else {
            if (u != null) u.status("Glasses disconnected");
            if (micForWake(c)) ListenService.refresh(c);
        }
    }

    // ---------- Call audio and the wake word through the glasses ----------

    /** Android 12+: makes the glasses the call-audio device. True if it did. */
    static boolean routeToGlasses(Context c) {
        if (Build.VERSION.SDK_INT < 31) return false;
        AudioDeviceInfo g = commDevice(c);
        if (g == null) return false;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        try { return am.setCommunicationDevice(g); } catch (Exception e) { return false; }
    }

    private static volatile boolean wakeRouted;

    /**
     * Always listening with the glasses' microphone (Android 12+, opt-in): routes the communication device to the glasses
     * and points the recorder at their mic. This keeps the glasses in headset (call) mode while it listens.
     */
    static boolean useForWake(Context c, AudioRecord rec) {
        if (rec == null || Build.VERSION.SDK_INT < 31 || !micForWake(c)) return false;
        if (!routeToGlasses(c)) return false;
        AudioDeviceInfo in = inputDevice(c);
        try { if (in != null) rec.setPreferredDevice(in); } catch (Exception ignored) { }
        wakeRouted = true;
        return true;
    }

    static void releaseWake(Context c) {
        if (!wakeRouted) return;
        wakeRouted = false;
        if (ListenService.holds.contains("live")) return;   // a call took over and set its own route
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        try { if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice(); } catch (Exception ignored) { }
    }

    // ---------- The glasses' buttons (only while Glasses mode is on) ----------

    private static MediaSession session;
    private static long lastPress;

    private static void updateButton(Context c) {
        boolean want = on(c) && !holders.isEmpty() && (name(c).isEmpty() || connectedNow);
        if (want && session == null) {
            try {
                session = new MediaSession(c, "CallVarsGlasses");
                session.setCallback(new MediaSession.Callback() {
                    @Override public boolean onMediaButtonEvent(Intent i) { return onButton(c, i); }
                }, main);
                session.setPlaybackState(new PlaybackState.Builder()
                        .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                        .setState(PlaybackState.STATE_PLAYING, 0, 0f).build());
                session.setActive(true);
                claimButtons();
            } catch (Exception e) {
                session = null;
            }
        } else if (!want && session != null) {
            try { session.setActive(false); session.release(); } catch (Exception ignored) { }
            session = null;
        }
    }

    /**
     * Android sends headset buttons to the app that played audio most recently. A quarter second of silence makes that
     * this app (he also counts whenever he speaks). Music started later takes the buttons back until he speaks again.
     */
    static void claimButtons() {
        new Thread(() -> {
            AudioTrack t = null;
            try {
                int rate = 16000, n = rate / 4;
                t = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 2).build();
                t.write(new short[n], 0, n);
                t.play();
                Thread.sleep(350);
            } catch (Exception ignored) {
            } finally {
                if (t != null) try { t.stop(); t.release(); } catch (Exception ignored) { }
            }
        }, "glasses-claim").start();
    }

    @SuppressWarnings("deprecation")
    private static boolean onButton(Context c, Intent i) {
        KeyEvent ke = i == null ? null : i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        if (ke == null) return false;
        if (ke.getAction() != KeyEvent.ACTION_DOWN || ke.getRepeatCount() > 0) return true;
        long now = System.currentTimeMillis();
        if (now - lastPress < 350) return true;   // some glasses send two codes for one tap
        lastPress = now;
        String button;
        switch (ke.getKeyCode()) {
            case KeyEvent.KEYCODE_HEADSETHOOK: case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY: case KeyEvent.KEYCODE_MEDIA_PAUSE:
                button = "tap"; break;
            case KeyEvent.KEYCODE_MEDIA_NEXT: button = "next"; break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: button = "prev"; break;
            default: return false;
        }
        dispatch(c, buttonAction(c, button));
        return true;
    }

    /** Runs a button action: with the call screen when it exists, otherwise from the service. */
    static void dispatch(Context c, String action) {
        SmartGlasses u = ui;
        if (u != null) { u.onButton(action); return; }
        switch (action) {
            case TALK: ListenService.tapToTalk(c); break;
            case LOOK:
                new Thread(() -> {
                    Media m = latest(c);
                    if (m == null) { say(c, "I don't have a photo from your glasses yet. Sync in AIXcore, then share it to me or tap Pick glasses photos."); return; }
                    try { say(c, describe(c, m, "What am I looking at?")); }
                    catch (Exception e) { say(c, "I couldn't look at it: " + e.getMessage()); }
                }, "glasses-look").start();
                break;
            case STOP: stopTalking(); break;
            default: break;
        }
    }

    // ---------- Speaking without the call screen ----------

    private static TextToSpeech tts;
    private static volatile boolean ttsReady;
    private static String pendingSay;

    /** Says something: through his conversation when the call screen exists, else with the phone voice. */
    static void say(Context c, String text) {
        SmartGlasses u = ui;
        if (u != null) { u.announce(text); return; }
        main.post(() -> {
            if (tts == null) {
                pendingSay = text;
                tts = AppVoice.create(c.getApplicationContext(), st -> {
                    if (st != TextToSpeech.SUCCESS) return;
                    ttsReady = true;
                    AppVoice.apply(c, tts);   // 4.4.8: the same male voice as everywhere else
                    try { tts.setSpeechRate(prefs(c).getFloat("rate", 1.0f)); } catch (Exception ignored) { }
                    if (pendingSay != null) { tts.speak(pendingSay, TextToSpeech.QUEUE_ADD, null, "glasses"); pendingSay = null; }
                    claimButtons();
                });
                return;
            }
            if (!ttsReady) { pendingSay = text; return; }
            tts.speak(text, TextToSpeech.QUEUE_ADD, null, "glasses");
        });
    }

    static void stopTalking() {
        main.post(() -> { if (tts != null) tts.stop(); });
    }

    // ---------- The newest photo or video from the glasses ----------

    static final class Media {
        final Uri uri;
        final boolean video;
        final long time;
        /** True when it came from the chosen glasses album or a share from AIXcore; false for "newest on the phone". */
        final boolean sure;
        Media(Uri uri, boolean video, long time, boolean sure) { this.uri = uri; this.video = video; this.time = time; this.sure = sure; }

        String age() {
            long s = Math.max(0, (System.currentTimeMillis() - time) / 1000);
            if (s < 90) return "just now";
            if (s < 3600) return (s / 60) + " minutes ago";
            if (s < 172800) return (s / 3600) + " hours ago";
            return (s / 86400) + " days ago";
        }
    }

    /** Remembers a photo or video that came from the glasses (shared from AIXcore, or picked in the photo picker). */
    static void noteMedia(Context c, String uri, boolean video) {
        prefs(c).edit().putString("glasses_last_uri", uri).putBoolean("glasses_last_video", video)
                .putLong("glasses_last_time", System.currentTimeMillis()).apply();
    }

    /** The newest glasses media: the last one shared from AIXcore or picked with Pick glasses photos (4.4.3: no gallery access). */
    static Media latest(Context c) {
        SharedPreferences p = prefs(c);
        String u = p.getString("glasses_last_uri", "");
        if (u.isEmpty()) return null;
        return new Media(Uri.parse(u), p.getBoolean("glasses_last_video", false), p.getLong("glasses_last_time", 0), true);
    }

    // ---------- Looking ----------

    static AiClient client(Context c) {
        SharedPreferences p = prefs(c);
        AiClient ai = new AiClient();
        Provider.apply(ai, p);   // 4.3: OpenAI or Gemini, as chosen in Settings
        return ai;
    }

    /** Pictures for the AI: the photo, or three frames of a video side by side. */
    static List<String> pictures(Context c, Media m) throws Exception {
        List<String> out = new ArrayList<>();
        if (!m.video) {
            Bitmap b = loadBitmap(c, m.uri, 1280);
            if (b == null) throw new Exception("the photo couldn't be opened");
            out.add(ScreenShare.dataUrl(b, 82));
            return out;
        }
        MediaMetadataRetriever mr = new MediaMetadataRetriever();
        try {
            mr.setDataSource(c, m.uri);
            long ms = 0;
            try { ms = Long.parseLong(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)); } catch (Exception ignored) { }
            List<Bitmap> frames = new ArrayList<>();
            for (int k = 1; k <= 3; k++) {
                Bitmap f = mr.getFrameAtTime(ms * 1000L * (2 * k - 1) / 6, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (f != null) frames.add(f);
            }
            if (frames.isEmpty()) throw new Exception("the video couldn't be opened");
            out.add(ScreenShare.dataUrl(strip(frames, 400), 80));
        } finally {
            try { mr.release(); } catch (Exception ignored) { }
        }
        return out;
    }

    private static Bitmap strip(List<Bitmap> frames, int h) {
        int w = 0;
        List<Bitmap> scaled = new ArrayList<>();
        for (Bitmap f : frames) {
            int fw = Math.max(1, Math.round(f.getWidth() * (h / (float) f.getHeight())));
            Bitmap s = Bitmap.createScaledBitmap(f, fw, h, true);
            scaled.add(s);
            w += fw + 8;
        }
        Bitmap out = Bitmap.createBitmap(Math.max(1, w - 8), h, Bitmap.Config.RGB_565);
        Canvas cv = new Canvas(out);
        cv.drawColor(0xFF000000);
        int x = 0;
        for (Bitmap s : scaled) { cv.drawBitmap(s, x, 0, null); x += s.getWidth() + 8; }
        return out;
    }

    static Bitmap loadBitmap(Context c, Uri uri, int maxSide) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.Source src = ImageDecoder.createSource(c.getContentResolver(), uri);
                return ImageDecoder.decodeBitmap(src, (dec, info, s) -> {
                    int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                    int m = Math.max(w, h);
                    if (m > maxSide) dec.setTargetSize(Math.max(1, w * maxSide / m), Math.max(1, h * maxSide / m));
                    dec.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
            }
            ContentResolver cr = c.getContentResolver();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = cr.openInputStream(uri)) { BitmapFactory.decodeStream(in, null, o); }
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            try (InputStream in = cr.openInputStream(uri)) { return BitmapFactory.decodeStream(in, null, o2); }
        } catch (Exception e) {
            return null;
        }
    }

    /** One AI vision call about a glasses photo or video. */
    static String describe(Context c, Media m, String question) throws Exception {
        AiClient ai = client(c);
        if (!ai.configured()) throw new Exception("there's no AI key in Settings");
        List<String> pics = pictures(c, m);
        String q = (question == null || question.trim().isEmpty() ? "What am I looking at?" : question)
                + (m.video ? " (These are three frames from a short video from the glasses.)" : "");
        return ai.vision(LOOK_PROMPT, pics.get(0), q, "high");
    }
}
