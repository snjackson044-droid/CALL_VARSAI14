package com.snjackson.callvars;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Surface;

import com.pedro.encoder.input.sources.OrientationConfig;
import com.pedro.encoder.input.sources.OrientationForced;
import com.pedro.encoder.input.sources.video.VideoSource;

import java.util.ArrayList;
import java.util.List;

/**
 * 4.4 Live Studio picture: a RootEncoder video source that draws the studio scene with a Canvas onto the encoder's
 * surface, about 30 times a second. Scenes: his face alone, split with his camera, picture-in-picture either way, his
 * shared screen with him in the corner, and a Be-right-back card. Overlays: title / lower third, the comment he is
 * answering, a few recent (already moderated) chat lines, and the "AI co-host" disclosure badge.
 *
 * Inputs are just the latest bitmaps (his face, his front camera, the shared screen), set from other threads.
 */
final class StudioVideo extends VideoSource {
    static final int SOLO = 0, SPLIT = 1, PIP_HER = 2, HER_FULL = 3, SCREEN = 4, BRB = 5;
    static final String[] SCENE_NAMES = {"Solo (him)", "Co-host split", "You + his corner", "Him + you corner", "Screen share", "Be right back"};

    volatile int scene = SPLIT;
    volatile Bitmap face, cam, screen;
    volatile String title = "", subtitle = "", comment = "", commentUser = "", brbText = "Be right back";
    volatile boolean disclosure = true, solo, showChat = true, showTitle = true;
    volatile String disclosureText = "AI co-host";
    private final List<String> chat = new ArrayList<>();

    private volatile boolean running;
    private Thread thread;
    private Surface surface;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    volatile long framesDrawn;

    void addChatLine(String line) {
        synchronized (chat) {
            chat.add(line);
            while (chat.size() > 4) chat.remove(0);
        }
    }

    void clearChat() { synchronized (chat) { chat.clear(); } }

    /** Size of the rectangle his face fills in the current scene, so the face can be drawn at that shape. */
    int[] faceSize() {
        int w = Math.max(2, getWidth()), h = Math.max(2, getHeight());
        RectF r = herRect(w, h);
        if (r == null) return new int[]{Math.min(w, 540), Math.min(h, 540)};
        float s = Math.min(1f, 720f / Math.max(r.width(), r.height()));
        return new int[]{Math.max(2, (int) (r.width() * s)), Math.max(2, (int) (r.height() * s))};
    }

    @Override
    protected boolean create(int width, int height, int fps, int rotation) { return width > 0 && height > 0; }

    @Override
    public void start(SurfaceTexture st) {
        setSurfaceTexture(st);
        if (running) return;
        st.setDefaultBufferSize(getWidth(), getHeight());
        surface = new Surface(st);
        running = true;
        thread = new Thread(this::loop, "studio-video");
        thread.start();
    }

    @Override
    public void stop() {
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) { t.interrupt(); try { t.join(500); } catch (InterruptedException ignored) { } }
        if (surface != null) { surface.release(); surface = null; }
    }

    @Override public void release() { }

    @Override public boolean isRunning() { return running; }

    /** Same rule RootEncoder's screen source uses: portrait when the frame is taller than wide. */
    @Override
    public OrientationConfig getOrientationConfig() {
        boolean rotated = getRotation() == 90 || getRotation() == 270;
        boolean portrait = rotated != (getHeight() > getWidth());
        return new OrientationConfig(0, portrait, OrientationForced.NONE);
    }

    private void loop() {
        long frameMs = 1000L / Math.max(1, Math.min(60, getFps()));
        while (running) {
            long t0 = System.currentTimeMillis();
            Surface s = surface;
            if (s != null && s.isValid()) {
                Canvas c = null;
                try {
                    c = android.os.Build.VERSION.SDK_INT >= 23 ? s.lockHardwareCanvas() : s.lockCanvas(null);
                    draw(c, getWidth(), getHeight());
                    framesDrawn++;
                } catch (Exception ignored) {
                } finally {
                    if (c != null) try { s.unlockCanvasAndPost(c); } catch (Exception ignored) { }
                }
            }
            long left = frameMs - (System.currentTimeMillis() - t0);
            if (left > 0) try { Thread.sleep(left); } catch (InterruptedException e) { break; }
        }
    }

    // ---------- layout ----------

    private RectF herRect(int w, int h) {
        boolean portrait = h > w;
        switch (scene) {
            case SOLO: case HER_FULL: return new RectF(0, 0, w, h);
            case SPLIT: return portrait ? new RectF(0, 0, w, h / 2f) : new RectF(0, 0, w / 2f, h);
            case PIP_HER: case SCREEN: return pip(w, h);
            default: return null;
        }
    }

    private RectF pip(int w, int h) {
        float pw = Math.min(w, h) * 0.34f, ph = pw * (h > w ? 1.3f : 0.75f);
        float m = Math.min(w, h) * 0.03f;
        float top = h - ph - m - (h > w ? h * 0.16f : h * 0.18f);
        return new RectF(w - pw - m, top, w - m, top + ph);
    }

    void draw(Canvas c, int w, int h) {
        c.drawColor(Color.BLACK);
        boolean portrait = h > w;
        Bitmap f = face, k = cam, sc = screen;
        switch (scene) {
            case SOLO: case HER_FULL:
                drawCover(c, f, new RectF(0, 0, w, h), "His face is loading");
                if (scene == HER_FULL) drawPip(c, k, pip(w, h), "Camera off");
                break;
            case SPLIT: {
                RectF a = portrait ? new RectF(0, 0, w, h / 2f) : new RectF(0, 0, w / 2f, h);
                RectF b = portrait ? new RectF(0, h / 2f, w, h) : new RectF(w / 2f, 0, w, h);
                drawCover(c, f, a, "His face is loading");
                drawCover(c, k, b, "Your camera is off");
                paint.setColor(0x33FFFFFF);
                if (portrait) c.drawRect(0, h / 2f - 2, w, h / 2f + 2, paint); else c.drawRect(w / 2f - 2, 0, w / 2f + 2, h, paint);
                break;
            }
            case PIP_HER:
                drawCover(c, k, new RectF(0, 0, w, h), "Your camera is off");
                drawPip(c, f, pip(w, h), "");
                break;
            case SCREEN:
                drawFit(c, sc, new RectF(0, 0, w, h), "Screen share is starting");
                drawPip(c, f, pip(w, h), "");
                break;
            default:
                drawBrb(c, w, h);
                break;
        }
        drawOverlays(c, w, h);
    }

    private void drawCover(Canvas c, Bitmap b, RectF dst, String empty) {
        if (b == null || b.isRecycled()) { placeholder(c, dst, empty); return; }
        float sw = b.getWidth(), sh = b.getHeight();
        float scale = Math.max(dst.width() / sw, dst.height() / sh);
        float cw = dst.width() / scale, ch = dst.height() / scale;
        Rect src = new Rect((int) ((sw - cw) / 2), (int) ((sh - ch) / 2), (int) ((sw + cw) / 2), (int) ((sh + ch) / 2));
        c.drawBitmap(b, src, dst, paint);
    }

    private void drawFit(Canvas c, Bitmap b, RectF dst, String empty) {
        if (b == null || b.isRecycled()) { placeholder(c, dst, empty); return; }
        float scale = Math.min(dst.width() / b.getWidth(), dst.height() / b.getHeight());
        float dw = b.getWidth() * scale, dh = b.getHeight() * scale;
        RectF r = new RectF(dst.centerX() - dw / 2, dst.centerY() - dh / 2, dst.centerX() + dw / 2, dst.centerY() + dh / 2);
        c.drawBitmap(b, null, r, paint);
    }

    private void drawPip(Canvas c, Bitmap b, RectF r, String empty) {
        paint.setColor(0xFFFFFFFF);
        float rad = r.width() * 0.08f;
        c.drawRoundRect(new RectF(r.left - 4, r.top - 4, r.right + 4, r.bottom + 4), rad, rad, paint);
        c.save();
        android.graphics.Path clip = new android.graphics.Path();
        clip.addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW);
        c.clipPath(clip);
        drawCover(c, b, r, empty);
        c.restore();
    }

    private void placeholder(Canvas c, RectF r, String msg) {
        paint.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom, 0xFF1D2B4A, 0xFF3A1D4A, Shader.TileMode.CLAMP));
        c.drawRect(r, paint);
        paint.setShader(null);
        if (msg == null || msg.isEmpty()) return;
        text.setColor(0xCCFFFFFF);
        text.setTextSize(Math.max(14, r.width() / 22f));
        text.setTypeface(Typeface.DEFAULT);
        float tw = text.measureText(msg);
        c.drawText(msg, r.centerX() - tw / 2, r.centerY(), text);
    }

    private void drawBrb(Canvas c, int w, int h) {
        paint.setShader(new LinearGradient(0, 0, w, h, 0xFF2D7FF9, 0xFF8E2DE2, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, paint);
        paint.setShader(null);
        text.setColor(Color.WHITE);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setTextSize(Math.min(w, h) / 9f);
        String t = brbText == null || brbText.isEmpty() ? "Be right back" : brbText;
        drawWrapped(c, t, w * 0.1f, h * 0.4f, (int) (w * 0.8f), Layout.Alignment.ALIGN_CENTER);
        String sub = title == null ? "" : title;
        if (!sub.isEmpty()) {
            text.setTypeface(Typeface.DEFAULT);
            text.setTextSize(Math.min(w, h) / 22f);
            drawWrapped(c, sub, w * 0.1f, h * 0.62f, (int) (w * 0.8f), Layout.Alignment.ALIGN_CENTER);
        }
    }

    private float drawWrapped(Canvas c, String s, float x, float y, int width, Layout.Alignment align) {
        StaticLayout l = StaticLayout.Builder.obtain(s, 0, s.length(), text, Math.max(10, width)).setAlignment(align).setMaxLines(4)
                .setEllipsize(android.text.TextUtils.TruncateAt.END).build();
        c.save();
        c.translate(x, y);
        l.draw(c);
        c.restore();
        return l.getHeight();
    }

    private void drawOverlays(Canvas c, int w, int h) {
        float u = Math.min(w, h) / 100f;   // one "unit" = 1% of the short side
        // Disclosure badge (top-left), on by default: platforms ask creators to label realistic AI content.
        if (disclosure || FaceSettings.realOnStream()) {   // 4.4.19: always labelled with the Real face
            String d = (disclosureText == null || disclosureText.isEmpty()) ? (solo ? "AI host" : "AI co-host") : disclosureText;
            text.setTypeface(Typeface.DEFAULT_BOLD);
            text.setTextSize(3.6f * u);
            float tw = text.measureText("\u2728 " + d);
            paint.setColor(0xCC6A1B9A);
            RectF r = new RectF(3 * u, 3 * u, 3 * u + tw + 4 * u, 3 * u + 6.4f * u);
            c.drawRoundRect(r, 3 * u, 3 * u, paint);
            text.setColor(Color.WHITE);
            c.drawText("\u2728 " + d, r.left + 2 * u, r.bottom - 1.9f * u, text);
        }
        // Live chat (moderated lines only), upper right / left column.
        if (showChat && scene != BRB) {
            List<String> lines;
            synchronized (chat) { lines = new ArrayList<>(chat); }
            float y = 12 * u;
            text.setTypeface(Typeface.DEFAULT);
            text.setTextSize(3.1f * u);
            int width = (int) (h > w ? w * 0.62f : w * 0.32f);
            for (String line : lines) {
                StaticLayout l = StaticLayout.Builder.obtain(line, 0, line.length(), text, width).setMaxLines(2)
                        .setEllipsize(android.text.TextUtils.TruncateAt.END).build();
                paint.setColor(0x88000000);
                c.drawRoundRect(new RectF(3 * u, y - u, 3 * u + width + 2 * u, y + l.getHeight() + u), 2 * u, 2 * u, paint);
                text.setColor(0xFFFFFFFF);
                c.save();
                c.translate(4 * u, y);
                l.draw(c);
                c.restore();
                y += l.getHeight() + 3 * u;
            }
        }
        // The comment he's answering (card above the lower third).
        String cm = comment;
        float bottom = h - 4 * u;
        if (showTitle && title != null && !title.isEmpty() && scene != BRB) {
            float bh = (subtitle == null || subtitle.isEmpty()) ? 9 * u : 14 * u;
            RectF r = new RectF(3 * u, bottom - bh, w * (h > w ? 0.94f : 0.6f), bottom);
            paint.setColor(0xE6111111);
            c.drawRoundRect(r, 2 * u, 2 * u, paint);
            paint.setColor(0xFF2D7FF9);
            c.drawRect(r.left, r.top, r.left + 1.4f * u, r.bottom, paint);
            text.setColor(Color.WHITE);
            text.setTypeface(Typeface.DEFAULT_BOLD);
            text.setTextSize(4.4f * u);
            c.drawText(ellipsize(title, r.width() - 6 * u), r.left + 3.5f * u, r.top + 6 * u, text);
            if (subtitle != null && !subtitle.isEmpty()) {
                text.setTypeface(Typeface.DEFAULT);
                text.setTextSize(3.4f * u);
                text.setColor(0xFFCCCCCC);
                c.drawText(ellipsize(subtitle, r.width() - 6 * u), r.left + 3.5f * u, r.top + 11 * u, text);
            }
            bottom = r.top - 2 * u;
        }
        if (cm != null && !cm.isEmpty() && scene != BRB) {
            text.setTypeface(Typeface.DEFAULT);
            text.setTextSize(3.8f * u);
            int width = (int) (w - 10 * u);
            String line = (commentUser == null || commentUser.isEmpty() ? "" : "@" + commentUser + ": ") + cm;
            StaticLayout l = StaticLayout.Builder.obtain(line, 0, line.length(), text, width).setMaxLines(3)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END).build();
            RectF r = new RectF(3 * u, bottom - l.getHeight() - 4 * u, w - 3 * u, bottom);
            paint.setColor(0xF2FFFFFF);
            c.drawRoundRect(r, 2.5f * u, 2.5f * u, paint);
            text.setColor(0xFF111111);
            c.save();
            c.translate(r.left + 2 * u, r.top + 2 * u);
            l.draw(c);
            c.restore();
        }
    }

    private String ellipsize(String s, float max) {
        return android.text.TextUtils.ellipsize(s, text, Math.max(10, max), android.text.TextUtils.TruncateAt.END).toString();
    }
}
