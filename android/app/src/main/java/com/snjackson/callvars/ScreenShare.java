package com.snjackson.callvars;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.util.function.Consumer;

/**
 * Screen sharing with him: asks Android for consent (every time), runs {@link ScreenShareService}, and keeps the
 * latest screenshot. In "share" mode he keeps a one-line note of what's on screen so he can help; the Game
 * coach can take the frames instead.
 */
final class ScreenShare implements ScreenShareService.Listener {
    static final int REQUEST = 7321;

    private final Activity a;
    private final Features.Host host;
    private volatile Bitmap latest;
    private volatile long latestAt;
    private volatile String summary = "";
    private volatile long summaryAt;
    private volatile boolean busy;
    private long lastHash;
    private Consumer<Bitmap> frameSink;
    private Runnable onStop;
    private String label = "Sharing your screen";

    ScreenShare(Activity a, Features.Host host) {
        this.a = a;
        this.host = host;
    }

    boolean running() { return ScreenShareService.running; }

    /** Starts sharing. {@code sink} (may be null) gets every frame instead of the default "help me" notes. */
    void start(String label, Consumer<Bitmap> sink, Runnable stopped) {
        fast = false;
        if (!host.ai().configured()) {
            Toast.makeText(a, "Add an AI key in Settings so he can see your screen", Toast.LENGTH_LONG).show();
            return;
        }
        this.label = label;
        this.frameSink = sink;
        this.onStop = stopped;
        if (running()) { showBanner(); return; }
        // The notification shows the Stop button; ask for it now, but share either way.
        PermissionCenter.ensure(a, new String[]{"android.permission.POST_NOTIFICATIONS"}, this::askConsent, this::askConsent);
    }

    /** 4.4 Live Studio: frames about 15 times a second for the stream (no AI key needed: nothing is sent to the AI). */
    private boolean fast;

    void startFast(String label, Consumer<Bitmap> sink, Runnable stopped) {
        this.label = label;
        this.frameSink = sink;
        this.onStop = stopped;
        this.fast = true;
        if (running()) { showBanner(); return; }
        PermissionCenter.ensure(a, new String[]{"android.permission.POST_NOTIFICATIONS"}, this::askConsent, this::askConsent);
    }

    private void askConsent() {
        MediaProjectionManager mpm = (MediaProjectionManager) a.getSystemService(Activity.MEDIA_PROJECTION_SERVICE);
        a.startActivityForResult(mpm.createScreenCaptureIntent(), REQUEST);
    }

    boolean onResult(int request, int result, Intent data) {
        if (request != REQUEST) return false;
        if (result != Activity.RESULT_OK || data == null) {
            host.status("Screen sharing wasn't allowed");
            return true;
        }
        ScreenShareService.listener = this;
        Intent svc = new Intent(a, ScreenShareService.class)
                .putExtra(ScreenShareService.EXTRA_CODE, result)
                .putExtra(ScreenShareService.EXTRA_DATA, data)
                .putExtra(ScreenShareService.EXTRA_LABEL, label)
                .putExtra(ScreenShareService.EXTRA_INTERVAL, fast ? 66L : frameSink != null ? 4000L : 5000L);
        if (Build.VERSION.SDK_INT >= 26) a.startForegroundService(svc);
        else a.startService(svc);
        showBanner();
        host.status(label);
        return true;
    }

    private void showBanner() {
        host.banner("screen", "● " + label, this::stop);
    }

    void stop() {
        ScreenShareService.stop(a);
        onStopped();
    }

    @Override
    public void onFrame(Bitmap frame) {
        latest = frame;
        latestAt = System.currentTimeMillis();
        Consumer<Bitmap> sink = frameSink;
        if (sink != null) { sink.accept(frame); return; }
        // Default: keep a short note of what's on screen, only when it changed, at most every 10 seconds.
        long hash = roughHash(frame);
        if (busy || (Math.abs(hash - lastHash) < 2000 && !summary.isEmpty()) || latestAt - summaryAt < 10000) return;
        lastHash = hash;
        busy = true;
        new Thread(() -> {
            try {
                String s = host.ai().vision("You see the user's phone screen, which they chose to share with you. In one or two "
                                + "sentences say which app or page it is and what's on it that matters (titles, errors, numbers, choices).",
                        dataUrl(frame, 70), "What's on the screen?", "low");
                summary = s == null ? "" : s.trim();
                summaryAt = System.currentTimeMillis();
            } catch (Exception ignored) {
            } finally {
                busy = false;
            }
        }).start();
    }

    @Override
    public void onStopped() {
        a.runOnUiThread(() -> {
            host.banner("screen", null, null);
            Runnable r = onStop;
            onStop = null;
            frameSink = null;
            summary = "";
            latest = null;
            if (r != null) r.run();
        });
    }

    /** For the AI tool: looks at the newest screenshot with a question. */
    String look(String question) throws Exception {
        Bitmap b = latest;
        if (!running() || b == null) return "Screen sharing is off. Ask the user to start it from the ⋯ menu (Share my screen).";
        String q = question == null || question.isEmpty() ? "What's on the screen, and how can I help?" : question;
        return "Screen (" + (System.currentTimeMillis() - latestAt) / 1000 + " s ago): "
                + host.ai().vision("You see the user's phone screen, which they chose to share. Read it carefully and answer.",
                dataUrl(b, 85), q, "high");
    }

    /** Added to his instructions while sharing. */
    String promptNote() {
        if (!running()) return "";
        String s = summary;
        return " The user is sharing their screen with you right now" + (s.isEmpty() ? "." : "; the latest view ("
                + (System.currentTimeMillis() - summaryAt) / 1000 + " s ago): " + s) + " Use look_at_screen for details.";
    }

    static String dataUrl(Bitmap b, int quality) {
        Bitmap s = b;
        int m = Math.max(b.getWidth(), b.getHeight());
        if (m > 1024) {
            float f = 1024f / m;
            s = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * f), Math.round(b.getHeight() * f), true);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        s.compress(Bitmap.CompressFormat.JPEG, quality, out);
        return "data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP);
    }

    private static long roughHash(Bitmap b) {
        long sum = 0;
        int w = b.getWidth(), h = b.getHeight();
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 8; x++) {
                int c = b.getPixel(x * (w - 1) / 7, y * (h - 1) / 7);
                sum += ((c >> 16) & 0xFF) + ((c >> 8) & 0xFF) + (c & 0xFF);
            }
        return sum;
    }
}
