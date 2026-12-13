package com.snjackson.callvars;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.widget.EditText;
import android.widget.Toast;

import java.util.Locale;

/**
 * Game coach: he watches the game and gives quick tips by voice. Phone games come through screen sharing;
 * console games (PlayStation, Xbox, Switch) through the back camera pointed at the TV. He never presses
 * anything in the game; he only watches and talks.
 */
final class GameCoach {
    private final Activity a;
    private final Features.Host host;
    private final ScreenShare screen;
    private final CameraWatcher camera;
    private volatile boolean busy, viaCamera, on;
    private volatile String game = "";
    private String lastTip = "";
    private long lastTipAt;

    GameCoach(Activity a, Features.Host host, ScreenShare screen, CameraWatcher camera) {
        this.a = a;
        this.host = host;
        this.screen = screen;
        this.camera = camera;
    }

    boolean running() { return on; }

    void menu() {
        if (on) { stop(); return; }
        if (!host.ai().configured()) {
            Toast.makeText(a, "Add an AI key in Settings so he can watch", Toast.LENGTH_LONG).show();
            return;
        }
        EditText name = new EditText(a);
        name.setHint("Which game? (optional)");
        int p = Ui.dp(a, 20);
        android.widget.FrameLayout box = new android.widget.FrameLayout(a);
        box.setPadding(p, 0, p, 0);
        box.addView(name);
        new AlertDialog.Builder(a).setTitle("Game coach")
                .setMessage("He watches and gives you quick tips by voice. He never touches the game.")
                .setView(box)
                .setPositiveButton("Phone game (share screen)", (d, w) -> startPhone(name.getText().toString().trim()))
                .setNeutralButton("Console (camera at TV)", (d, w) -> startConsole(name.getText().toString().trim()))
                .setNegativeButton("Cancel", null).show();
    }

    private void startPhone(String g) {
        game = g;
        viaCamera = false;
        on = true;
        ListenService.hold(a, "coach", true);   // keeps the mic open while the game is in front (microphone foreground service)
        screen.start("Game coach is watching your screen", this::frame, () -> { on = false; ListenService.hold(a, "coach", false); host.banner("coach", null, null); });
        host.banner("coach", "🎮 Game coach (phone) · switch to your game", this::stop);
    }

    private void startConsole(String g) {
        PermissionCenter.ensure(a, new String[]{Manifest.permission.CAMERA}, () -> {
            if (camera.running()) { Toast.makeText(a, "The camera is busy with another mode; stop it first", Toast.LENGTH_LONG).show(); return; }
            game = g;
            viaCamera = true;
            on = true;
            ListenService.hold(a, "coach", true);
            host.setSelfCamera(false);
            camera.start(6000, this::frame, err -> a.runOnUiThread(() -> { stop(); Toast.makeText(a, "Camera error: " + err, Toast.LENGTH_LONG).show(); }));
            host.banner("coach", "🎮 Game coach · point the back camera at the TV", this::stop);
            host.announce("Point the back camera at your TV and play. I'll chime in with tips.", false);
        }, () -> Toast.makeText(a, "The camera is needed to watch the TV", Toast.LENGTH_LONG).show());
    }

    void stop() {
        if (!on) return;
        on = false;
        ListenService.hold(a, "coach", false);
        if (viaCamera) { camera.stop(); host.setSelfCamera(true); }
        else if (screen.running()) screen.stop();
        host.banner("coach", null, null);
        host.status("Game coach stopped");
    }

    private void frame(Bitmap b) {
        if (busy || !on) return;
        busy = true;
        try {
            String sys = "You are a friendly, sharp video game coach watching the player's game" + (viaCamera
                    ? " through a phone camera pointed at a TV (the picture may be angled or have glare)" : " on their phone screen")
                    + (game.isEmpty() ? "" : ". The game is " + game) + ". If there is something useful to say right now (a threat, "
                    + "a missed item, a better move, a tactic, a timing tip), reply with one short spoken tip under 15 words. If "
                    + "nothing is worth interrupting for, or it's a menu or loading screen, reply with exactly NONE.";
            String r = host.ai().vision(sys, ScreenShare.dataUrl(b, 70), "Any tip right now?", "low");
            r = r == null ? "" : r.trim().replaceAll("[\"*]", "");
            if (r.isEmpty() || r.toUpperCase(Locale.ROOT).startsWith("NONE") || !on) return;
            long now = System.currentTimeMillis();
            if (now - lastTipAt < 8000 || r.equalsIgnoreCase(lastTip)) return;
            lastTip = r;
            lastTipAt = now;
            host.announce(r, false);
        } catch (Exception ignored) {
        } finally {
            busy = false;
        }
    }
}
