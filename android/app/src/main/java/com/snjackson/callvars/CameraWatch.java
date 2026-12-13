package com.snjackson.callvars;

import android.app.Activity;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.WindowManager;

import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 3.8 AI watch: for each camera the user opted in, grabs a frame every N seconds and asks the AI vision model (the
 * same call and alert style as Watch my surroundings) whether something the user cares about is in view; he says it
 * out loud, buzzes and posts a notification. Runs only while the app is open: a red bar and a notification show
 * while it is on, both with Stop, and it pauses by itself when the app goes to the background.
 */
final class CameraWatch {
    static final String DEFAULT_TARGETS = "a person, a package or delivery, fire or smoke, or a vehicle arriving or leaving";
    private static final String CH_WATCH = "camera_watch", CH_ALERT = "camera_alerts";
    private static final int NOTE_ID = 7301;
    private static final String ACTION_STOP = "com.snjackson.callvars.STOP_CAMERA_WATCH";

    private final Activity a;
    private final Features.Host host;
    private final CameraStore store;
    private final ScheduledExecutorService ex = Executors.newScheduledThreadPool(2);
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    private volatile boolean background;
    private int nextAlertId = 7310;
    private boolean receiverOn;

    private static final class Job {
        CameraStore.Cam cam;
        FrameGrabber grabber;
        ScheduledFuture<?> tick;
        volatile boolean busy;
        int[] lastSig;
        long lastSentAt, lastAlertAt;
        String lastAlert = "";
        int misses;
        int checks;
    }

    private final BroadcastReceiver stopReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { a.runOnUiThread(() -> stopAll()); }
    };

    private final Application.ActivityLifecycleCallbacks lifecycle = new Application.ActivityLifecycleCallbacks() {
        @Override public void onActivityStarted(Activity x) { if (x == a) foreground(); }
        @Override public void onActivityStopped(Activity x) { if (x == a) background(); }
        @Override public void onActivityCreated(Activity x, Bundle b) {}
        @Override public void onActivityResumed(Activity x) {}
        @Override public void onActivityPaused(Activity x) {}
        @Override public void onActivitySaveInstanceState(Activity x, Bundle b) {}
        @Override public void onActivityDestroyed(Activity x) {}
    };

    CameraWatch(Activity a, Features.Host host, CameraStore store) {
        this.a = a;
        this.host = host;
        this.store = store;
        a.getApplication().registerActivityLifecycleCallbacks(lifecycle);
    }

    boolean watching(String id) { return jobs.containsKey(id); }

    boolean any() { return !jobs.isEmpty(); }

    List<String> names() {
        List<String> out = new ArrayList<>();
        for (Job j : jobs.values()) out.add(j.cam.name + " (for " + targets(j.cam) + ", every " + j.cam.intervalSec + " s)");
        return out;
    }

    static String targets(CameraStore.Cam cam) {
        return cam.watchFor == null || cam.watchFor.trim().isEmpty() ? DEFAULT_TARGETS : cam.watchFor.trim();
    }

    /** About how many AI calls an hour watching costs at most, for the warning. */
    static int callsPerHour(int intervalSec) { return 3600 / Math.max(3, intervalSec); }

    /** Starts watching (after the user agreed on screen to the AI usage). Main thread. */
    void start(CameraStore.Cam cam) {
        stop(cam.id, false);
        Job j = new Job();
        j.cam = cam;
        jobs.put(cam.id, j);
        if (!background) connect(j);
        int every = Math.max(3, cam.intervalSec);
        j.tick = ex.scheduleWithFixedDelay(() -> tick(j), every, every, TimeUnit.SECONDS);
        indicator();
        host.announce("I'm watching the " + cam.name + " camera for " + targets(cam) + ".", false);
    }

    void stop(String id, boolean say) {
        Job j = jobs.remove(id);
        if (j == null) return;
        if (j.tick != null) j.tick.cancel(false);
        if (j.grabber != null) j.grabber.release();
        indicator();
        if (say) host.status("Stopped watching " + j.cam.name);
    }

    void stopAll() {
        for (String id : new ArrayList<>(jobs.keySet())) stop(id, false);
        host.status("Stopped watching cameras");
    }

    void release() {
        for (String id : new ArrayList<>(jobs.keySet())) stop(id, false);
        ex.shutdownNow();
        a.getApplication().unregisterActivityLifecycleCallbacks(lifecycle);
        cancelIndicator();
    }

    private void connect(Job j) {
        if (j.grabber != null) j.grabber.release();
        j.grabber = new FrameGrabber(a, store.playUri(j.cam), j.cam.tcp);
        j.grabber.start();
        j.misses = 0;
    }

    private void background() {
        background = true;
        for (Job j : jobs.values()) {
            if (j.grabber != null) { j.grabber.release(); j.grabber = null; }
        }
        if (any()) indicator();
    }

    private void foreground() {
        if (!background) return;
        background = false;
        for (Job j : jobs.values()) connect(j);
        if (any()) indicator();
    }

    // ---------- One check ----------

    private void tick(Job j) {
        if (background || j.busy || !jobs.containsKey(j.cam.id)) return;
        j.busy = true;
        try {
            FrameGrabber g = j.grabber;
            if (g == null) { connect(j); return; }
            Bitmap b = g.grab(640, 4000);
            if (b == null) {
                if (++j.misses == 3) {
                    String err = g.error();
                    host.announce("I can't see the " + j.cam.name + " camera right now" + (err == null ? "." : ": " + err + ".") + " I'll keep trying.", false);
                }
                if (j.misses % 3 == 0) connect(j);
                return;
            }
            j.misses = 0;
            int[] sig = signature(b);
            long now = System.currentTimeMillis();
            // Saves AI calls: skip a frame that looks like the last one we sent, but still check every 5 minutes.
            if (j.cam.changesOnly && j.lastSig != null && difference(sig, j.lastSig) < 6 && now - j.lastSentAt < 5 * 60_000) return;
            j.lastSig = sig;
            j.lastSentAt = now;
            j.checks++;
            String prompt = "You watch the home security camera called '" + j.cam.name + "' for its owner. Watch for: " + targets(j.cam)
                    + ". If you clearly see that in this picture right now, reply with one short spoken alert under 15 words that says what "
                    + "and where in the picture (for example: Someone is walking up to the front door). Never guess who a person is. "
                    + "If you don't clearly see it, reply with exactly NONE.";
            String question = j.lastAlert.isEmpty() ? "Anything to report?"
                    : "Your last alert, " + ((now - j.lastAlertAt) / 1000) + " seconds ago, was: " + j.lastAlert
                    + ". Report only if there is something new or it's still worth saying; otherwise NONE.";
            String r = host.ai().vision(prompt, ScreenShare.dataUrl(b, 70), question, "low");
            r = r == null ? "" : r.trim().replaceAll("[\"*]", "");
            if (r.isEmpty() || r.toUpperCase(Locale.ROOT).startsWith("NONE") || !jobs.containsKey(j.cam.id)) return;
            if (r.equalsIgnoreCase(j.lastAlert) && now - j.lastAlertAt < 60_000) return;
            j.lastAlert = r;
            j.lastAlertAt = now;
            String low = r.toLowerCase(Locale.ROOT);
            boolean urgent = low.contains("fire") || low.contains("smoke") || low.contains("flame");
            HazardWatch.vibrate(a);
            host.announce(j.cam.name + ": " + r, urgent);
            notifyAlert(j.cam, r, b);
        } catch (Exception ignored) {
        } finally {
            j.busy = false;
        }
    }

    /** A 16×12 grey thumbnail, to tell whether the picture changed. */
    private static int[] signature(Bitmap b) {
        Bitmap s = Bitmap.createScaledBitmap(b, 16, 12, true);
        int[] px = new int[16 * 12];
        s.getPixels(px, 0, 16, 0, 0, 16, 12);
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            px[i] = (Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100;
        }
        return px;
    }

    private static double difference(int[] x, int[] y) {
        long sum = 0;
        for (int i = 0; i < x.length; i++) sum += Math.abs(x[i] - y[i]);
        return (double) sum / x.length;
    }

    // ---------- Indicator and alerts ----------

    private void indicator() {
        a.runOnUiThread(() -> {
            if (jobs.isEmpty()) {
                host.banner("cameras", null, null);
                a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                cancelIndicator();
                return;
            }
            List<String> n = new ArrayList<>();
            for (Job j : jobs.values()) n.add(j.cam.name);
            String who = String.join(", ", n);
            host.banner("cameras", "📹 AI watching " + who + (background ? " · paused" : " · uses AI calls"), this::stopAll);
            // Watching needs the app open, so keep the screen on while it runs (the phone can sit on a stand).
            a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            postIndicator(who);
        });
    }

    private void channels(NotificationManager nm) {
        if (nm.getNotificationChannel(CH_WATCH) == null)
            nm.createNotificationChannel(new NotificationChannel(CH_WATCH, "Camera watch running", NotificationManager.IMPORTANCE_LOW));
        if (nm.getNotificationChannel(CH_ALERT) == null)
            nm.createNotificationChannel(new NotificationChannel(CH_ALERT, "Camera alerts", NotificationManager.IMPORTANCE_HIGH));
    }

    private boolean canNotify() {
        return Build.VERSION.SDK_INT < 33 || a.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private PendingIntent openApp() {
        Intent open = new Intent(a, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        return PendingIntent.getActivity(a, 7301, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void postIndicator(String who) {
        if (!receiverOn) {
            ContextCompat.registerReceiver(a, stopReceiver, new IntentFilter(ACTION_STOP), ContextCompat.RECEIVER_NOT_EXPORTED);
            receiverOn = true;
        }
        if (!canNotify()) return;
        NotificationManager nm = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
        channels(nm);
        PendingIntent stop = PendingIntent.getBroadcast(a, 7302, new Intent(ACTION_STOP).setPackage(a.getPackageName()),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(a, CH_WATCH)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(background ? "Camera watch paused" : "AI watching " + who)
                .setContentText(background ? "Open the app to keep watching " + who : "Each check is an AI call on your account. Tap Stop to end.")
                .setOngoing(true)
                .setContentIntent(openApp())
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
        nm.notify(NOTE_ID, n);
    }

    private void cancelIndicator() {
        NotificationManager nm = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTE_ID);
        if (receiverOn) {
            try { a.unregisterReceiver(stopReceiver); } catch (Exception ignored) {}
            receiverOn = false;
        }
    }

    private void notifyAlert(CameraStore.Cam cam, String text, Bitmap frame) {
        if (!canNotify()) return;
        NotificationManager nm = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
        channels(nm);
        Notification n = new Notification.Builder(a, CH_ALERT)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(cam.name)
                .setContentText(text)
                .setLargeIcon(frame)
                .setStyle(new Notification.BigPictureStyle().bigPicture(frame).setSummaryText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build();
        nm.notify(nextAlertId++, n);
        if (nextAlertId > 7390) nextAlertId = 7310;
    }
}
