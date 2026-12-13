package com.snjackson.callvars;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

/**
 * Draws his live face (and the current caption) from the main screen, about 30 times a second. Used for the
 * external display (mono, up to the display's full resolution) and for VR mode (side by side, one image per eye).
 */
final class MirrorView extends View {
    interface Source {
        /** The face right now at about w x h, or null. */
        Bitmap frame(int w, int h);
        /** The caption showing right now ("" for none). */
        String caption();
    }

    private final Source source;
    private final boolean stereo;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint vignette = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long lastNanos;
    private boolean running;
    private Bitmap last;

    MirrorView(Context c, Source source, boolean stereo) {
        super(c);
        this.source = source;
        this.stereo = stereo;
        setBackgroundColor(Color.BLACK);
        text.setColor(Color.WHITE);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setShadowLayer(6, 0, 2, Color.BLACK);
        text.setTextAlign(Paint.Align.CENTER);
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(0x55B87333);   // the VREngine's copper
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        lastNanos = System.nanoTime();
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        long now = System.nanoTime();
        float dt = Math.min(0.1f, (now - lastNanos) / 1e9f);
        lastNanos = now;
        String cap = source.caption();
        if (!stereo) {
            Bitmap b = source.frame(Math.min(w, 1280), Math.min(h, 1280) * Math.min(w, 1280) / Math.max(1, w));
            if (b != null) last = b;
            if (last != null) drawCrop(c, last, new RectF(0, 0, w, h), 0);
            drawCaption(c, cap, w / 2f, h * 0.9f, h / 18f);
        } else {
            float[] vr = VrNative.step(dt);
            int eyeW = w / 2;
            Bitmap b = source.frame(Math.min(eyeW, 900), Math.min(h, 900) * Math.min(eyeW, 900) / Math.max(1, eyeW));
            if (b != null) last = b;
            // Parallax: each eye's image shifts by its VREngine eye position (metres -> pixels at ~1 m depth).
            float pxPerMetre = eyeW * 0.9f;
            for (int eye = 0; eye < 2; eye++) {
                float left = eye * eyeW;
                float shift = -vr[eye] * pxPerMetre * 0.6f;
                c.save();
                c.clipRect(left, 0, left + eyeW, h);
                float cx = left + eyeW / 2f, cy = h / 2f;
                ring.setStrokeWidth(eyeW / 60f);
                c.save();
                c.rotate(vr[2], cx + shift, cy);
                c.drawArc(new RectF(cx + shift - eyeW * 0.46f, cy - eyeW * 0.46f, cx + shift + eyeW * 0.46f, cy + eyeW * 0.46f),
                        0, 270, false, ring);
                c.restore();
                if (last != null) {
                    float size = Math.min(eyeW, h) * 0.78f;
                    drawCrop(c, last, new RectF(cx - size / 2 + shift, cy - size / 2, cx + size / 2 + shift, cy + size / 2), size * 0.12f);
                }
                vignette.setShader(new RadialGradient(cx, cy, Math.max(eyeW, h) * 0.62f,
                        new int[]{0x00000000, 0x00000000, 0xFF000000}, new float[]{0f, 0.72f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(left, 0, left + eyeW, h, vignette);
                drawCaption(c, cap, cx + shift, h * 0.86f, h / 22f);
                c.restore();
            }
            Paint divider = new Paint();
            divider.setColor(0xFF333333);
            c.drawRect(eyeW - 1, 0, eyeW + 1, h, divider);
        }
        if (running) postInvalidateOnAnimation();
    }

    private void drawCrop(Canvas c, Bitmap b, RectF dst, float radius) {
        float bw = b.getWidth(), bh = b.getHeight();
        float scale = Math.max(dst.width() / bw, dst.height() / bh);
        float sw = dst.width() / scale, sh = dst.height() / scale;
        Rect src = new Rect((int) ((bw - sw) / 2), (int) ((bh - sh) / 2), (int) ((bw + sw) / 2), (int) ((bh + sh) / 2));
        if (radius > 0) {
            c.save();
            android.graphics.Path p = new android.graphics.Path();
            p.addRoundRect(dst, radius, radius, android.graphics.Path.Direction.CW);
            c.clipPath(p);
            c.drawBitmap(b, src, dst, paint);
            c.restore();
        } else c.drawBitmap(b, src, dst, paint);
    }

    private void drawCaption(Canvas c, String cap, float x, float y, float size) {
        if (cap == null || cap.isEmpty()) return;
        text.setTextSize(size);
        c.drawText(cap.toUpperCase(java.util.Locale.ROOT), x, y, text);
    }
}
