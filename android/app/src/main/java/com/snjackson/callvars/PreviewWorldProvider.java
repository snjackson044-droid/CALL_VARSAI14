package com.snjackson.callvars;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.View;

import java.util.List;
import java.util.Random;

/**
 * 4.4.28 World mode, Preview provider: an offline stand-in for Seed-World so every World button and CallVars' world tools
 * can be tried on the phone now. WorldScene holds the state (position, view, light, weather, objects); this draws it about
 * 12 times a second as a simple generated 3D-ish picture (sky, horizon, a perspective ground grid that moves when you walk,
 * objects as shapes, rain / snow / fog, darkness at night, and CallVars standing in view in third person). It has no real
 * audio; sound() describes what you would hear. Free, no key, no network.
 */
final class PreviewWorldProvider implements WorldProvider {
    static final int W = 640, H = 360;   // 16:9 like Seed-World's 720p
    private static final int FPS = 12;

    private final Object lock = new Object();
    private WorldScene scene;
    private Sink sink;
    private HandlerThread thread;
    private Handler handler;
    private volatile boolean running;
    private final Bitmap[] bufs = new Bitmap[3];   // rotate so the screen never draws the picture being painted
    private int bi;
    private final Random rnd = new Random(7);
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long frameNo;

    @Override public String id() { return WorldAccess.PREVIEW; }

    @Override public String label() { return "Preview (offline)"; }

    @Override public boolean paid() { return false; }

    @Override public void start(String prompt, String imageDataUrl, boolean firstPerson, Sink sink) {
        exit();
        synchronized (lock) {
            String pr = prompt == null ? "" : prompt;
            if (pr.trim().isEmpty() && imageDataUrl != null) pr = "a place from your picture";
            scene = WorldScene.fromPrompt(pr, firstPerson);
            if (imageDataUrl != null) scene.event("picture used as the first frame (Preview draws its own scene; Seed-World starts from the picture)");
            this.sink = sink;
        }
        running = true;
        thread = new HandlerThread("PreviewWorld");
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(this::loop);
        if (sink != null) {
            sink.status("Preview world ready");
            sink.event("Preview world created: " + scene.describe());
        }
    }

    private void loop() {
        if (!running) return;
        Bitmap b = render();
        Sink s;
        synchronized (lock) { s = sink; }
        if (b != null && s != null) s.frame(b);
        Handler h = handler;
        if (h != null && running) h.postDelayed(this::loop, 1000 / FPS);
    }

    @Override public boolean running() { return running; }

    @Override public void move(String direction, int steps) {
        synchronized (lock) { if (scene != null) scene.move(direction, steps); }
    }

    @Override public void look(double yawDegrees, double pitchDegrees) {
        synchronized (lock) { if (scene != null) scene.look(yawDegrees, pitchDegrees); }
    }

    @Override public String instruct(String text) {
        synchronized (lock) {
            if (scene == null) return "No world yet";
            String did = scene.instruct(text);
            return did.isEmpty() ? "The Preview world didn't understand that one (it knows light, weather, and adding, removing or "
                    + "recoloring trees, rocks, houses, towers, balls, people, cars and animals). Seed-World takes any instruction."
                    : "Changed: " + did;
        }
    }

    @Override public String guide(String objectName, List<double[]> path) {
        synchronized (lock) {
            if (scene == null) return "No world yet";
            String moved = scene.guide(objectName, path);
            return moved == null ? "Nothing in view to guide" : "Guided the " + moved + " along the path";
        }
    }

    @Override public void setFirstPerson(boolean firstPerson) {
        synchronized (lock) { if (scene != null) scene.setFirstPerson(firstPerson); }
    }

    @Override public void reset() {
        synchronized (lock) { if (scene != null) scene.reset(); }
    }

    @Override public Bitmap snapshot() {
        Bitmap b = render();
        return b == null ? null : b.copy(Bitmap.Config.ARGB_8888, false);
    }

    @Override public String describe() {
        synchronized (lock) { return scene == null ? "" : scene.describe(); }
    }

    @Override public String sound() {
        synchronized (lock) { return scene == null ? "" : scene.soundscape() + " (Preview: described, not played)"; }
    }

    @Override public View view(android.app.Activity a) { return null; }

    @Override public void exit() {
        running = false;
        Handler h = handler;
        handler = null;
        if (h != null) h.removeCallbacksAndMessages(null);
        HandlerThread t = thread;
        thread = null;
        if (t != null) t.quitSafely();
    }

    /** Recent events for CallVars' context. */
    List<String> events(int n) {
        synchronized (lock) { return scene == null ? new java.util.ArrayList<>() : scene.recentEvents(n); }
    }

    // ---------- Drawing ----------

    private Bitmap render() {
        synchronized (lock) {
            if (scene == null) return null;
            bi = (bi + 1) % bufs.length;
            if (bufs[bi] == null) bufs[bi] = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            Bitmap b = bufs[bi];
            draw(new Canvas(b), scene);
            frameNo++;
            return b;
        }
    }

    private void draw(Canvas c, WorldScene s) {
        double light = s.lightLevel();
        float horizon = (float) (H * 0.5 + s.pitch * (H / 110.0));
        double focal = W / (2 * Math.tan(Math.toRadians(WorldScene.FOV / 2)));
        double camH = s.firstPerson ? 1.6 : 2.6;

        // Sky
        int skyTop, skyLow;
        if (s.light == WorldScene.Light.NIGHT) { skyTop = 0xFF050A1E; skyLow = 0xFF1A2340; }
        else if (s.light == WorldScene.Light.DUSK) { skyTop = 0xFF2E3A78; skyLow = 0xFFF08A4B; }
        else { skyTop = 0xFF3D8BFD; skyLow = 0xFFBFE3FF; }
        if (s.weather == WorldScene.Weather.RAIN || s.weather == WorldScene.Weather.FOG) { skyTop = mix(skyTop, 0xFF6B7280, 0.6); skyLow = mix(skyLow, 0xFF9CA3AF, 0.6); }
        p.setShader(new LinearGradient(0, 0, 0, Math.max(1, horizon), skyTop, skyLow, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, Math.max(0, horizon), p);
        p.setShader(null);
        if (s.light == WorldScene.Light.NIGHT) {
            p.setColor(0xCCFFFFFF);
            Random r = new Random(42);
            for (int i = 0; i < 60; i++) {
                float sx = (float) (((r.nextFloat() * W * 3) - s.yaw * 4) % W + W) % W;
                float sy = r.nextFloat() * Math.max(1, horizon);
                c.drawCircle(sx, sy, 1.2f, p);
            }
        } else {
            // Sun (or low sun at dusk), fixed in the east-southeast of the sky.
            double rel = WorldScene.norm(110 - s.yaw);
            if (Math.abs(rel) < WorldScene.FOV / 2 + 10) {
                float sx = (float) (W / 2.0 + rel / WorldScene.FOV * W);
                float sy = s.light == WorldScene.Light.DUSK ? horizon - 18 : horizon * 0.35f;
                p.setColor(s.light == WorldScene.Light.DUSK ? 0xFFFFB74D : 0xFFFFF59D);
                c.drawCircle(sx, sy, 16, p);
            }
        }

        // Ground
        int g;
        switch (s.ground) {
            case "sand": g = 0xFFE6CF94; break;
            case "snow": g = 0xFFF1F5F9; break;
            case "street": g = 0xFF4B5563; break;
            case "desert": g = 0xFFD9A066; break;
            case "moon": g = 0xFF9CA3AF; break;
            default: g = 0xFF4CAF50;
        }
        p.setShader(new LinearGradient(0, horizon, 0, H, mix(g, 0xFF000000, 0.25), g, Shader.TileMode.CLAMP));
        c.drawRect(0, Math.min(H, Math.max(0, horizon)), W, H, p);
        p.setShader(null);

        // Perspective grid: lines across the ground every 2 m (they slide as you walk) and lines toward the horizon.
        p.setStrokeWidth(1.2f);
        p.setColor(mix(g, 0xFF000000, 0.35));
        double r = Math.toRadians(s.yaw);
        double along = s.x * Math.sin(r) + s.z * Math.cos(r);
        double phase = ((along % 2) + 2) % 2;
        for (double d = 2 - phase; d < 60; d += 2) {
            if (d < 0.8) continue;
            float y = (float) (horizon + camH * focal / d);
            if (y > H) continue;
            c.drawLine(0, y, W, y, p);
        }
        double side = s.x * Math.cos(r) - s.z * Math.sin(r);
        double sphase = ((side % 3) + 3) % 3;
        for (double lx = -30 - sphase; lx <= 30; lx += 3) {
            float xNear = (float) (W / 2.0 + lx * focal / 1.0 * (1.0 / 3.0));
            c.drawLine(W / 2f + (float) (lx * 2), horizon, xNear, H, p);
        }

        // Things, far to near.
        for (WorldScene.OnScreen o : s.view()) {
            if (!o.visible) continue;
            float sx = (float) (o.screenX * W);
            float base = (float) (horizon + camH * focal / Math.max(0.5, o.distance));
            float unit = (float) (focal / Math.max(0.5, o.distance));   // pixels per metre at that distance
            drawThing(c, o.thing, sx, base, unit);
        }

        // CallVars himself in third person.
        if (!s.firstPerson) drawAvatar(c, W / 2f, H - 8, 70);

        // Weather
        if (s.weather == WorldScene.Weather.RAIN) {
            p.setColor(0x88C7D2FE);
            p.setStrokeWidth(1.5f);
            for (int i = 0; i < 140; i++) {
                float rx = rnd.nextFloat() * W, ry = rnd.nextFloat() * H;
                c.drawLine(rx, ry, rx - 3, ry + 12, p);
            }
        } else if (s.weather == WorldScene.Weather.SNOW) {
            p.setColor(0xDDFFFFFF);
            for (int i = 0; i < 120; i++) c.drawCircle(rnd.nextFloat() * W, rnd.nextFloat() * H, 1.8f, p);
        } else if (s.weather == WorldScene.Weather.FOG) {
            p.setColor(0x88E5E7EB);
            c.drawRect(0, 0, W, H, p);
        }

        // Darkness
        int dark = (int) Math.round((1 - light) * 200);
        if (dark > 0) {
            p.setColor(Color.argb(Math.min(220, dark), 0, 0, 20));
            c.drawRect(0, 0, W, H, p);
        }

        // Small corner label
        p.setColor(0xCCFFFFFF);
        p.setTextSize(13);
        c.drawText("PREVIEW \u00B7 " + s.facing() + (s.firstPerson ? " \u00B7 1st person" : " \u00B7 3rd person"), 10, 20, p);
    }

    private void drawThing(Canvas c, WorldScene.Thing t, float x, float base, float unit) {
        int col = 0xFF000000 | t.color;
        p.setStyle(Paint.Style.FILL);
        switch (t.shape) {
            case "tree": {
                p.setColor(0xFF6D4C41);
                c.drawRect(x - unit * 0.2f, base - unit * 1.6f, x + unit * 0.2f, base, p);
                p.setColor(col);
                Path tri = new Path();
                tri.moveTo(x, base - unit * 5f);
                tri.lineTo(x - unit * 1.6f, base - unit * 1.4f);
                tri.lineTo(x + unit * 1.6f, base - unit * 1.4f);
                tri.close();
                c.drawPath(tri, p);
                break;
            }
            case "rock":
                p.setColor(col);
                c.drawOval(new RectF(x - unit * 1.1f, base - unit * 1.0f, x + unit * 1.1f, base + unit * 0.1f), p);
                break;
            case "house": {
                p.setColor(col);
                c.drawRect(x - unit * 2f, base - unit * 3f, x + unit * 2f, base, p);
                p.setColor(mix(col, 0xFF000000, 0.35));
                Path roof = new Path();
                roof.moveTo(x - unit * 2.4f, base - unit * 3f);
                roof.lineTo(x, base - unit * 4.8f);
                roof.lineTo(x + unit * 2.4f, base - unit * 3f);
                roof.close();
                c.drawPath(roof, p);
                p.setColor(0xFF3E2723);
                c.drawRect(x - unit * 0.4f, base - unit * 1.6f, x + unit * 0.4f, base, p);
                break;
            }
            case "tower":
                p.setColor(col);
                c.drawRect(x - unit * 0.9f, base - unit * 12f, x + unit * 0.9f, base, p);
                p.setColor(0xFFFFEB3B);
                c.drawRect(x - unit * 0.6f, base - unit * 12.8f, x + unit * 0.6f, base - unit * 12f, p);
                break;
            case "ball":
                p.setColor(col);
                c.drawCircle(x, base - unit * 0.5f, unit * 0.5f, p);
                break;
            case "car":
                p.setColor(col);
                c.drawRoundRect(new RectF(x - unit * 2f, base - unit * 1.3f, x + unit * 2f, base - unit * 0.3f), unit * 0.3f, unit * 0.3f, p);
                p.setColor(0xFF111111);
                c.drawCircle(x - unit * 1.2f, base - unit * 0.3f, unit * 0.35f, p);
                c.drawCircle(x + unit * 1.2f, base - unit * 0.3f, unit * 0.35f, p);
                break;
            case "animal":
                p.setColor(col);
                c.drawOval(new RectF(x - unit * 0.8f, base - unit * 0.9f, x + unit * 0.6f, base - unit * 0.3f), p);
                c.drawCircle(x + unit * 0.75f, base - unit * 0.95f, unit * 0.28f, p);
                break;
            default:   // person
                drawAvatar(c, x, base, unit * 1.8f);
        }
    }

    /** A simple standing figure (CallVars in third person, or a person in the world). height in pixels. */
    private void drawAvatar(Canvas c, float x, float feet, float height) {
        float hd = height * 0.13f;
        p.setColor(0xFF1F2937);
        c.drawRoundRect(new RectF(x - height * 0.14f, feet - height * 0.72f, x + height * 0.14f, feet - height * 0.3f), hd * 0.5f, hd * 0.5f, p);
        p.setColor(0xFF374151);
        c.drawRect(x - height * 0.12f, feet - height * 0.32f, x - height * 0.02f, feet, p);
        c.drawRect(x + height * 0.02f, feet - height * 0.32f, x + height * 0.12f, feet, p);
        p.setColor(0xFF8D5524);
        c.drawCircle(x, feet - height * 0.72f - hd, hd, p);
    }

    private static int mix(int a, int b, double t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000 | ((int) (ar + (br - ar) * t) << 16) | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }
}
