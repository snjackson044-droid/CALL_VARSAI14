package com.snjackson.callvars;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.SpeakerModel;

import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Always listening, like Alexa: an opt-in foreground service of type microphone with a persistent notification
 * (Mute and Stop). It listens on the phone for the wake phrase (default "Hey Call Vars") with the free offline Vosk
 * model, grammar-limited to the phrase, falling back to Android's speech recognizer when the model can't load. When
 * it hears the phrase (from the enrolled voice, when voice lock is on) it hands over to the normal live conversation
 * and goes back to waiting after he's quiet.
 *
 * The same service keeps the microphone available while another app is in front, which is what lets Game coach keep
 * hearing the user mid-game: features "hold" it (coach, live call, voice enrollment) and the wake word pauses while a
 * conversation owns the mic.
 */
public final class ListenService extends Service {
    /** MainActivity, while it exists: starts a conversation in place. Returns false if it can't. */
    interface WakeListener { boolean onWake(); }

    static final String ACTION_REFRESH = "com.snjackson.callvars.LISTEN_REFRESH";
    static final String ACTION_STOP = "com.snjackson.callvars.LISTEN_STOP";
    static final String ACTION_MUTE = "com.snjackson.callvars.LISTEN_MUTE";
    static final String EXTRA_WAKE = "callvars_wake", EXTRA_RESUME = "callvars_resume_listening";
    static final String PREF = "always_listening";
    /** 4.4.1: listen for the wake phrase while the app is open on screen, even with Always listening off (4.4.3: default off). */
    static final String PREF_IN_APP = "wake_in_app";
    /** 4.4.1: the last wake phrase came with "can you hear me" (read once by the app). */
    private static volatile boolean lastWakeHearMe;
    static boolean consumeHearMe() { boolean h = lastWakeHearMe; lastWakeHearMe = false; return h; }
    /** 4.4.3: off by default; turned on in Settings after the microphone disclosure. */
    static boolean inAppWanted(Context c) { return prefs(c).getBoolean(PREF_IN_APP, false); }
    private static final String CHANNEL = "listening", CHANNEL_ALERT = "listening_alert";
    static final int NOTE = 4502, NOTE_TAP = 4503;

    static volatile WakeListener wakeListener;
    static volatile boolean running, muted;
    /** Who needs the mic kept open: "coach", "live", "enroll"; 4.4.1 "inapp" = the app is on screen (wake word, not a mic user). */
    static final Set<String> holds = ConcurrentHashMap.newKeySet();
    private static ListenService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean wakeRunning;
    private Thread wakeThread;
    private SpeechRecognizer fallback;
    private boolean waitingForTap;
    private String note = "";

    // ---------- Static controls ----------

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("callvars", Context.MODE_PRIVATE); }
    static boolean enabled(Context c) { return prefs(c).getBoolean(PREF, false); }
    static boolean micAllowed(Context c) { return c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED; }

    /** Starts (or refreshes) the service. Call from the app in the foreground; falls back to a "tap to resume" note. */
    static void start(Context c) {
        if (!micAllowed(c)) return;
        try {
            c.startForegroundService(new Intent(c, ListenService.class).setAction(ACTION_REFRESH));
        } catch (Exception e) {
            postResume(c);
        }
    }

    /** Re-reads settings (wake phrase, voice lock, enabled) and starts or stops listening to match. */
    static void refresh(Context c) {
        ListenService s = instance;
        if (s != null) s.main.post(() -> { s.stopWake(); s.update(); });   // restart so a new phrase or voice lock applies
        else if (enabled(c)) start(c);
    }

    /** A feature takes (on) or gives back (off) the microphone. Coach also starts the service so the mic stays open. */
    static void hold(Context c, String who, boolean on) {
        if (on) holds.add(who); else holds.remove(who);
        ListenService s = instance;
        if (s != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) s.update(); else s.main.post(s::update);
        } else if (on && ("coach".equals(who) || ("inapp".equals(who) && inAppWanted(c)))) {
            start(c);
        }
    }

    /** Turns always listening off (the notification's Stop, or the Settings switch). */
    static void disable(Context c) {
        prefs(c).edit().putBoolean(PREF, false).apply();
        refresh(c);
    }

    // ---------- Service ----------

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Glasses.attach(this, "service");   // 3.9: glasses buttons and the glasses media watcher keep working with the app closed
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_REFRESH : intent.getAction();
        if (!goForeground()) return START_NOT_STICKY;
        if (ACTION_STOP.equals(action)) {
            prefs(this).edit().putBoolean(PREF, false).apply();
            holds.remove("coach");
            if (holds.contains("inapp")) prefs(this).edit().putBoolean(PREF_IN_APP, false).apply();   // Stop means stop, in the app too
        } else if (ACTION_MUTE.equals(action)) {
            muted = !muted;
        }
        update();
        return START_NOT_STICKY;
    }

    /** startForeground with type microphone. Android 14+ refuses it from the background; then we post "tap to resume". */
    private boolean goForeground() {
        try {
            Notification n = notification();
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(NOTE, n);
            running = true;
            return true;
        } catch (Exception e) {
            postResume(this);
            shutdown();
            return false;
        }
    }

    /** Decides what to do now: wake-word listening, holding the mic for someone, or stopping. */
    void update() {
        boolean enabled = enabled(this);
        boolean inApp = holds.contains("inapp") && inAppWanted(this);   // 4.4.1: the app is open on screen
        boolean needed = enabled || inApp || holds.contains("coach");
        if (!needed || !micAllowed(this)) { shutdown(); return; }
        boolean busy = MicDoctor.callActive;
        for (String h : holds) if (!"coach".equals(h) && !"inapp".equals(h)) busy = true;
        boolean wake = (enabled || inApp) && !muted && !busy && !waitingForTap;
        if (wake) startWake(); else stopWake();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) try { nm.notify(NOTE, notification()); } catch (Exception ignored) { }
    }

    private void shutdown() {
        stopWake();
        running = false;
        try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (Exception ignored) { }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        Glasses.detach(this, "service");
        stopWake();
        running = false;
        if (instance == this) instance = null;
        super.onDestroy();
    }

    // ---------- Wake word ----------

    private boolean wakeOn() { return wakeThread != null || fallback != null; }

    private void startWake() {
        if (wakeOn()) return;
        note = "";
        if (VoskModels.speech(this) != null) {
            wakeRunning = true;
            wakeThread = new Thread(this::wakeLoop, "wake-word");
            wakeThread.start();
        } else {
            startFallback();
        }
    }

    private void stopWake() {
        wakeRunning = false;
        Thread t = wakeThread;
        wakeThread = null;
        if (t != null) {
            t.interrupt();
            try { t.join(700); } catch (InterruptedException ignored) { }
        }
        if (fallback != null) {
            try { fallback.destroy(); } catch (Exception ignored) { }
            fallback = null;
        }
    }

    @SuppressWarnings("MissingPermission")
    private void wakeLoop() {
        String phrase = WakeWord.phrase(prefs(this));
        Model model = VoskModels.speech(this);
        SpeakerModel spk = VoiceLock.ready(this, true) ? VoskModels.speaker(this) : null;
        Recognizer rec = null;
        AudioRecord mic = null;
        boolean fire = false, glassesMic = false, hearMe = false, deaf = false;
        try {
            rec = new Recognizer(model, 16000f, WakeWord.grammar(phrase));
            if (spk != null) rec.setSpeakerModel(spk);
            // 4.4.1: the same source chain as calls (the source that worked last time first), skipping silent ones.
            java.util.List<Integer> order = MicDoctor.order(this);
            int pos = -1;
            for (int k = 0; k < order.size() && mic == null; k++) { mic = MicDoctor.open(order.get(k)); if (mic != null) pos = k; }
            if (mic == null) {
                MicDoctor.log("Wake word: microphone busy");
                main.post(() -> setNote("The microphone is busy; trying again soon"));
                Thread me = Thread.currentThread();
                main.postDelayed(() -> { if (wakeThread == me) { wakeThread = null; update(); } }, 5000);
                return;
            }
            glassesMic = Glasses.useForWake(this, mic);   // 3.9: listen through the glasses' microphone (opt-in)
            MicDoctor.log("Wake word listening (" + MicDoctor.name(order.get(pos)) + " " + MicDoctor.format(mic) + ", Vosk at 16000 Hz)");
            MicDoctor.DeadCheck dead = new MicDoctor.DeadCheck(2500);
            boolean remembered = false;
            short[] buf = new short[1600];
            Whisper boost = new Whisper(Whisper.on(this));   // 4.2: a whispered wake phrase works too
            SttAudio.Agc agc = Whisper.on(this) ? null : new SttAudio.Agc();   // 4.4.2: quiet raw audio up to a level Vosk hears well
            long firedAt = 0;
            int partialHits = 0;   // 4.4.2: a match in a noisy partial result must hold for two updates in a row
            while (wakeRunning && !Thread.currentThread().isInterrupted()) {
                int n = MicDoctor.read(mic, buf, 0, buf.length);   // 4.4.2: 16 kHz mono for Vosk, whatever the mic records at
                if (n < 0 || (!glassesMic && dead.feed(MicDoctor.db(buf, Math.max(n, 0)), Math.max(n, 0)))) {
                    // A dead source: try the next one; when none gives sound, hand over to the phone's recognizer.
                    MicDoctor.log("Wake word: " + MicDoctor.name(order.get(pos)) + (n < 0 ? " read error" : " silent") + "; switching");
                    MicDoctor.close(mic);
                    mic = null;
                    for (int k = pos + 1; k < order.size() && mic == null; k++) { mic = MicDoctor.open(order.get(k)); if (mic != null) pos = k; }
                    if (mic == null) { deaf = true; break; }
                    dead = new MicDoctor.DeadCheck(2500);
                    remembered = false;
                    continue;
                }
                if (n == 0) continue;
                if (dead.alive() && !remembered) { MicDoctor.remember(this, order.get(pos)); remembered = true; }
                boost.process(buf, n);
                if (agc != null) agc.process(buf, n);
                boolean done = rec.acceptWaveForm(buf, n);
                String res = done ? rec.getResult() : rec.getPartialResult();
                if (firedAt > 0) {
                    // 4.4.1: the phrase was heard; listen ~1.6 s more for "can you hear me" so he can answer it at once.
                    if (WakeWord.isHearMe(res, phrase)) { hearMe = true; break; }
                    if (System.currentTimeMillis() - firedAt > 1600) break;
                    continue;
                }
                if (done) {
                    partialHits = 0;
                    if (!WakeWord.matches(res, phrase)) continue;
                    if (spk != null && !VoiceLock.isActiveUser(this, VoiceLock.spk(res))) {
                        main.post(() -> setNote("Heard the wake phrase, but not " + VoiceLock.active(this) + "'s voice"));
                        continue;
                    }
                    fire = true;
                    if (WakeWord.isHearMe(res, phrase)) { hearMe = true; break; }
                    firedAt = System.currentTimeMillis();
                } else if (spk == null && WakeWord.matches(res, phrase)) {
                    if (++partialHits < 2) continue;   // reset below when a partial stops matching
                    fire = true;
                    if (WakeWord.isHearMe(res, phrase)) { hearMe = true; break; }
                    firedAt = System.currentTimeMillis();
                } else partialHits = 0;
            }
            if (fire && !hearMe && rec != null) { try { hearMe = WakeWord.isHearMe(rec.getFinalResult(), phrase); } catch (Throwable ignored) { } }
        } catch (Throwable t) {
            MicDoctor.log("Wake word: offline model failed (" + t.getClass().getSimpleName() + "); using the phone's recognizer");
            main.post(() -> { if (wakeThread != null) { wakeThread = null; startFallback(); } });
        } finally {
            if (mic != null) MicDoctor.close(mic);
            if (glassesMic) Glasses.releaseWake(this);
            if (rec != null) try { rec.close(); } catch (Throwable ignored) { }
        }
        if (deaf && wakeRunning) {
            MicDoctor.log("Wake word: every mic source silent for the offline model; using the phone's recognizer");
            main.post(() -> { if (wakeThread != null) { wakeThread = null; startFallback(); } });
            return;
        }
        if (fire && wakeRunning) {
            lastWakeHearMe = hearMe;
            MicDoctor.log("Wake phrase heard" + (hearMe ? " with 'can you hear me'" : ""));
            main.post(this::woke);
        }
    }

    /** Android's own recognizer, when the offline model isn't there (no voice lock in this mode). */
    private void startFallback() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { setNote("Speech recognition isn't available on this phone"); return; }
        String phrase = WakeWord.phrase(prefs(this));
        fallback = SpeechRecognizer.createSpeechRecognizer(this);
        fallback.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle b) {}
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float v) {}
            @Override public void onBufferReceived(byte[] b) {}
            @Override public void onEndOfSpeech() {}
            @Override public void onEvent(int t, Bundle b) {}
            @Override public void onError(int error) {
                listenAgain(error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS ? 2000 : 300);
            }
            @Override public void onPartialResults(Bundle b) { }   // 4.4.1: wait for the full result so "can you hear me" is in it
            @Override public void onResults(Bundle b) {
                if (heard(b, phrase)) { lastWakeHearMe = heardHearMe(b); MicDoctor.log("Wake phrase heard (phone recognizer)"); fallbackWoke(); }
                else listenAgain(200);
            }
        });
        listenAgain(0);
    }

    private static boolean heardHearMe(Bundle b) {
        ArrayList<String> r = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (r == null) return false;
        for (String s : r) if (WakeWord.asksCanYouHear(s)) return true;
        return false;
    }

    private static boolean heard(Bundle b, String phrase) {
        ArrayList<String> r = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (r == null) return false;
        for (String s : r) if (WakeWord.matches(s, phrase)) return true;
        return false;
    }

    private void listenAgain(long delay) {
        main.postDelayed(() -> {
            if (fallback == null) return;
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            try { fallback.startListening(i); } catch (Exception ignored) { }
        }, delay);
    }

    private void fallbackWoke() {
        if (fallback == null) return;
        try { fallback.destroy(); } catch (Exception ignored) { }
        fallback = null;
        woke();
    }

    /** The wake phrase was heard: chime, then start the conversation in the app, or ask for a tap. */
    private void woke() {
        wakeThread = null;
        try {
            ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70);
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 160);
            main.postDelayed(tg::release, 400);
        } catch (Exception ignored) { }
        WakeListener l = wakeListener;
        boolean taken = false;
        try { taken = l != null && l.onWake(); } catch (Exception ignored) { }
        if (!taken) {
            Intent open = new Intent(this, MainActivity.class).putExtra(EXTRA_WAKE, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try { startActivity(open); } catch (Exception ignored) { }   // Android may not allow it from the background
            postTap(this, "I'm listening. Tap to talk to " + prefs(this).getString("name", AppVoice.DEFAULT_NAME) + ".", EXTRA_WAKE);
            waitingForTap = true;
            main.postDelayed(() -> { waitingForTap = false; update(); }, 15000);
        }
        update();
    }

    private void setNote(String text) {
        note = text == null ? "" : text;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && running) try { nm.notify(NOTE, notification()); } catch (Exception ignored) { }
    }

    // ---------- Notifications ----------

    private Notification notification() {
        channels(this);
        String phrase = WakeWord.phrase(prefs(this));
        String text;
        boolean enabled = enabled(this);
        if (holds.contains("live")) text = "In a conversation" + (holds.contains("coach") ? " · Game coach can hear you" : "");
        else if (holds.contains("enroll")) text = "Learning a voice";
        else if (!enabled && holds.contains("coach")) text = "Game coach can hear you while you play";
        else if (muted) text = "Muted. Tap Unmute to listen for \u201C" + phrase + "\u201D";
        else if (!enabled && holds.contains("inapp")) text = "Listening for \u201C" + phrase + "\u201D while the app is open"
                    + (fallback != null ? " · Android recognizer" : "");
        else text = "Listening for \u201C" + phrase + "\u201D" + (VoiceLock.ready(this, true) ? " (only " + VoiceLock.active(this) + ")" : "")
                    + (fallback != null ? " · Android recognizer" : "");
        if (!note.isEmpty()) text = text + " · " + note;
        int imm = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), imm);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, ListenService.class).setAction(ACTION_STOP), imm);
        PendingIntent mute = PendingIntent.getService(this, 2, new Intent(this, ListenService.class).setAction(ACTION_MUTE), imm);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(prefs(this).getString("name", AppVoice.DEFAULT_NAME) + " · Always listening")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build());
        if (enabled) b.addAction(new Notification.Action.Builder(null, muted ? "Unmute" : "Mute", mute).build());
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Always listening", NotificationManager.IMPORTANCE_LOW));
        if (nm.getNotificationChannel(CHANNEL_ALERT) == null)
            nm.createNotificationChannel(new NotificationChannel(CHANNEL_ALERT, "Wake word and resume listening", NotificationManager.IMPORTANCE_HIGH));
    }

    /** "Tap to resume listening": Android won't start a microphone service by itself after a reboot on newer versions. */
    static void postResume(Context c) {
        postTap(c, "Tap to resume listening for \u201C" + WakeWord.phrase(prefs(c)) + "\u201D", EXTRA_RESUME);
    }

    private static void postTap(Context c, String text, String extra) {
        try {
            channels(c);
            if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
                return;
            PendingIntent pi = PendingIntent.getActivity(c, extra.hashCode(), new Intent(c, MainActivity.class).putExtra(extra, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification n = new Notification.Builder(c, CHANNEL_ALERT)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle(prefs(c).getString("name", AppVoice.DEFAULT_NAME))
                    .setContentText(text)
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .build();
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTE_TAP, n);
        } catch (Exception ignored) { }
    }

    /** 3.9 glasses button with the call screen closed: open it to talk (Android may only allow the notification). */
    static void tapToTalk(Context c) {
        Intent open = new Intent(c, MainActivity.class).putExtra(EXTRA_WAKE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try { c.startActivity(open); } catch (Exception ignored) { }
        postTap(c, "Tap to talk to " + prefs(c).getString("name", AppVoice.DEFAULT_NAME) + ".", EXTRA_WAKE);
    }

    static void clearTap(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTE_TAP);
    }
}
