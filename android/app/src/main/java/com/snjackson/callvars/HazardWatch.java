package com.snjackson.callvars;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.widget.Toast;

import java.util.Locale;

/**
 * "Watch my surroundings": an opt-in mode that looks through the back camera every few seconds and speaks and
 * vibrates when the AI vision model sees a danger. It is a helper, not a safety device.
 */
final class HazardWatch {
    static final String DISCLAIMER = "This is not a safety device. It can miss dangers, warn late, or warn about nothing, "
            + "and it needs a working internet connection. Keep watching where you're going and never rely on it to stay safe.";
    private static final String PROMPT = "You are a spotter looking through the back camera of a phone held by someone who is "
            + "walking or moving. If there is a danger right now (a moving car, bike or vehicle close by, traffic at a crossing, "
            + "fire or smoke, stairs or a drop ahead, a curb, a low obstacle or something to trip on, wet floor, a hole, glass, "
            + "an animal, a person about to collide), reply with one short spoken warning under 12 words, most urgent first, "
            + "with the direction (ahead, left, right). Otherwise reply with exactly NONE.";

    private final Activity a;
    private final Features.Host host;
    private final SharedPreferences prefs;
    private final CameraWatcher camera;
    private volatile boolean busy;
    private String lastAlert = "";
    private long lastAlertAt;

    HazardWatch(Activity a, Features.Host host, SharedPreferences prefs, CameraWatcher camera) {
        this.a = a;
        this.host = host;
        this.prefs = prefs;
        this.camera = camera;
    }

    boolean running() { return camera.running() && mine; }
    private volatile boolean mine;

    void toggle() {
        if (running()) { stop(); return; }
        if (!host.ai().configured()) {
            Toast.makeText(a, "Add an AI key in Settings so he can see", Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(a).setTitle("Watch my surroundings")
                .setMessage("He looks through the back camera every few seconds and warns you out loud, with a vibration, "
                        + "about traffic, fire, stairs, obstacles and similar dangers. Pictures go to your AI service.\n\n" + DISCLAIMER)
                .setPositiveButton("Start watching", (d, w) -> {
                    prefs.edit().putBoolean("hazard_disclaimer_seen", true).apply();
                    PermissionCenter.ensure(a, new String[]{Manifest.permission.CAMERA}, this::start,
                            () -> Toast.makeText(a, "The camera is needed to watch your surroundings", Toast.LENGTH_LONG).show());
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void start() {
        if (camera.running()) { Toast.makeText(a, "The camera is busy with another mode; stop it first", Toast.LENGTH_LONG).show(); return; }
        host.setSelfCamera(false);
        mine = true;
        camera.start(3000, this::frame, err -> a.runOnUiThread(() -> {
            mine = false;
            host.banner("hazard", null, null);
            host.setSelfCamera(true);
            Toast.makeText(a, "Camera error: " + err, Toast.LENGTH_LONG).show();
        }));
        host.banner("hazard", "⚠ Watching your surroundings · not a safety device", this::stop);
        host.announce("I'm watching. I'll warn you if I see something, but keep your eyes open too.", false);
    }

    void stop() {
        if (!mine) return;
        mine = false;
        camera.stop();
        host.banner("hazard", null, null);
        host.setSelfCamera(true);
        host.status("Stopped watching");
    }

    private void frame(Bitmap b) {
        if (busy) return;
        busy = true;
        try {
            String r = host.ai().vision(PROMPT, ScreenShare.dataUrl(b, 70), "Any danger right now?", "low");
            r = r == null ? "" : r.trim().replaceAll("[\"*]", "");
            if (r.isEmpty() || r.toUpperCase(Locale.ROOT).startsWith("NONE") || !mine) return;
            long now = System.currentTimeMillis();
            if (r.equalsIgnoreCase(lastAlert) && now - lastAlertAt < 15000) return;
            lastAlert = r;
            lastAlertAt = now;
            vibrate(a);
            host.announce(r, true);
        } catch (Exception ignored) {
        } finally {
            busy = false;
        }
    }

    /** The hazard buzz; 3.8 camera watch alerts use it too. */
    @SuppressWarnings("deprecation")
    static void vibrate(Context a) {
        try {
            Vibrator v = Build.VERSION.SDK_INT >= 31
                    ? ((VibratorManager) a.getSystemService(Context.VIBRATOR_MANAGER_SERVICE)).getDefaultVibrator()
                    : (Vibrator) a.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.vibrate(VibrationEffect.createWaveform(new long[]{0, 250, 120, 250, 120, 400}, -1));
        } catch (Exception ignored) {
        }
    }
}
