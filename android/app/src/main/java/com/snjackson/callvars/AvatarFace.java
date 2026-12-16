package com.snjackson.callvars;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.Random;

/**
 * 4.4.18: the drawn face that reacts while you talk. 4.4.19: the Real look is drawn by RealFace (photo layers); the
 * drawn looks below stay selectable.
 * An original cartoon character in three looks (Classic, Warm, Robot),
 * drawn with plain Canvas shapes, so it costs little to draw and needs no 3D, no model files and no real person's likeness.
 *
 * It reads FaceBus each frame: idle (blinks, breathes, sways, eyes drift), listening (nods at your pauses, eyebrows up at a
 * question, small smiles), thinking (glances away), speaking (mouth follows the loudness of his voice, or word timing when
 * no loudness reading is available) and interrupted (stops, still and attentive). One instance per place it is drawn.
 */
final class AvatarFace {
    private final Random rnd = new Random();
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF r = new RectF();

    AvatarFace() {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
    }

    private long last;
    private long nextBlink, blinkStart = -100000;
    private boolean doubleBlink;
    private float gx, gy, gtx, gty;
    private long nextGaze;
    private float mouth, smile, brow, lean;
    private Shader bg;
    private int bgW, bgH, bgLook = -1;
    private Shader skinShader, metalShader;
    private float skinH, metalH;
    private int skinLook = -1;

    // Per-look colours.
    private static final int[][] BG = {{0xFF0B1230, 0xFF2A2F6B}, {0xFF2B1236, 0xFF8A3B2E}, {0xFF04161C, 0xFF0F3A44}};
    private static final int[] SKIN = {0xFFE8B996, 0xFFB97A4A, 0xFFA7B3BF};
    private static final int[] SKIN_SHADE = {0xFFD49B78, 0xFF9C6236, 0xFF7E8B98};
    private static final int[] HAIR = {0xFF2C1E17, 0xFF161212, 0xFF33414E};
    private static final int[] IRIS = {0xFF3B6EA5, 0xFF5A3A1E, 0xFF35E6FF};
    private static final int[] LIP = {0xFFB35A5E, 0xFF7E3A33, 0xFF35E6FF};

    private RealFace real;   // 4.4.19: the photoreal look

    /** Draws the face into the rectangle 0,0,w,h of the canvas. Safe on any thread that owns the canvas. */
    void draw(Canvas c, int w, int h) {
        if (w <= 0 || h <= 0) return;
        if (FaceSettings.isReal(FaceSettings.look)) {   // 4.4.19/4.4.20: Real or Real 2 (falls back to Classic until its layers are loaded)
            String dir = FaceSettings.look == FaceSettings.REAL2 ? RealFace.DIR_REAL2 : RealFace.DIR_REAL;
            if (real == null || !real.dir.equals(dir)) real = new RealFace(dir);
            if (real.draw(c, w, h)) return;
        }
        long now = FaceBus.now();
        float dt = last == 0 ? 16 : Math.min(100, now - last);
        last = now;
        int look = FaceSettings.isReal(FaceSettings.look) ? 0 : Math.max(0, Math.min(2, FaceSettings.look));
        int mood = FaceBus.mood;
        if (mood == FaceBus.INTERRUPTED && now - FaceBus.interruptedAt >= 2500) mood = FaceBus.LISTENING;
        float t = now / 1000f;

        // ---- background ----
        if (bg == null || bgW != w || bgH != h || bgLook != look) {
            bg = new LinearGradient(0, 0, 0, h, BG[look][0], BG[look][1], Shader.TileMode.CLAMP);
            bgW = w; bgH = h; bgLook = look;
        }
        if (FaceSettings.holoActive) c.drawColor(FaceMode.HOLO_BG);   // 4.4.25 hologram: pure black behind him
        else {
            p.setShader(bg);
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
        }

        float s = Math.min(w, h * 0.82f);
        float cx = w / 2f, cy = h * 0.52f;

        // ---- animation targets ----
        boolean interrupted = mood == FaceBus.INTERRUPTED && now - FaceBus.interruptedAt < 2500;
        boolean attentive = now - FaceBus.attentiveAt < 1500 || interrupted;
        boolean listening = mood == FaceBus.LISTENING;
        boolean thinking = mood == FaceBus.THINKING;
        boolean speaking = mood == FaceBus.SPEAKING || FaceBus.talking;
        boolean userFresh = now - FaceBus.userLevelAt < 300;
        float uLevel = userFresh && FaceBus.userTalking ? FaceBus.userLevel : 0f;

        // gaze
        if (now >= nextGaze) {
            float range = listening || speaking ? 0.10f : 0.32f;
            gtx = (rnd.nextFloat() * 2 - 1) * range;
            gty = (rnd.nextFloat() * 2 - 1) * range * 0.5f;
            nextGaze = now + 1200 + rnd.nextInt(listening ? 2600 : 3000);
        }
        float tx = gtx, ty = gty;
        long sinceGlance = now - FaceBus.glanceAt;
        if (thinking && sinceGlance < 1600) { tx = -0.55f; ty = -0.5f; }       // looks up and away to think
        else if (thinking) { tx = -0.25f + 0.1f * (float) Math.sin(t * 0.9); ty = -0.25f; }
        if (attentive) { tx = 0; ty = 0; }
        float ge = Math.min(1f, dt / (thinking ? 140f : 90f));
        gx += (tx - gx) * ge;
        gy += (ty - gy) * ge;

        // blink (not while startled into attention)
        if (nextBlink == 0) nextBlink = now + 1500 + rnd.nextInt(3000);
        if (now >= nextBlink && !attentive) {
            blinkStart = now;
            doubleBlink = rnd.nextInt(6) == 0;
            nextBlink = now + 2200 + rnd.nextInt(3600);
        }
        float blink = blinkAmount(now - blinkStart);
        if (doubleBlink) blink = Math.max(blink, blinkAmount(now - blinkStart - 260));

        // nod
        float nod = 0;
        long sinceNod = now - FaceBus.nodAt;
        if (sinceNod >= 0 && sinceNod < 560) nod = (float) Math.sin(Math.PI * sinceNod / 560.0) * FaceBus.nodStrength;

        // eyebrows
        float browT = 0;
        long sinceBrow = now - FaceBus.browAt;
        if (sinceBrow >= 0 && sinceBrow < 1500) browT = envelope(sinceBrow, 1500, 180, 500);
        if (attentive) browT = Math.max(browT, 0.55f);
        float be = Math.min(1f, dt / 90f);
        brow += (browT - brow) * be;

        // smile
        float smileT = listening ? 0.18f : speaking ? 0.22f : thinking ? 0.05f : 0.12f;
        long sinceSmile = now - FaceBus.smileAt;
        if (sinceSmile >= 0 && sinceSmile < 2200) smileT += FaceBus.smileStrength * envelope(sinceSmile, 2200, 300, 700) * 0.7f;
        if (attentive) smileT = 0.05f;
        smile += (smileT - smile) * Math.min(1f, dt / 200f);

        // mouth
        float mouthT = 0;
        if (speaking && !interrupted) {
            float lvl = FaceBus.mouthAt(now);
            if (lvl >= 0) mouthT = lvl;
            else {   // no loudness reading (phone voice): syllable-like motion from word timing
                float syl = (float) Math.abs(Math.sin(t * Math.PI * 4.2)) * (0.6f + 0.4f * (float) Math.sin(t * 7.3));
                mouthT = now - FaceBus.wordAt < 700 ? 0.15f + 0.55f * Math.max(0, syl) : 0.1f + 0.25f * Math.max(0, syl);
            }
        }
        mouth += (mouthT - mouth) * Math.min(1f, dt / 45f);

        // lean in a little while you talk
        float leanT = listening ? 0.4f + uLevel * 0.6f : attentive ? 0.8f : 0f;
        lean += (leanT - lean) * Math.min(1f, dt / 400f);

        float breathe = 1f + 0.009f * (float) Math.sin(t * 2 * Math.PI / 4.2) + lean * 0.018f;
        float sway = (float) (1.4 * Math.sin(t * 2 * Math.PI / 7.3) + 0.6 * Math.sin(t * 2 * Math.PI / 3.1));
        if (attentive) sway *= 0.2f;
        if (thinking) sway += -3f;

        c.save();
        c.translate(cx, cy + nod * s * 0.035f);
        c.rotate(sway);
        c.scale(breathe, breathe);

        float headW = s * 0.56f, headH = s * 0.70f;
        if (look == 2) drawRobot(c, s, headW, headH, blink, nod, mood, now);
        else drawPerson(c, look, s, headW, headH, blink, nod, now, attentive);

        c.restore();

    }

    private static float blinkAmount(long since) {
        if (since < 0 || since > 150) return 0;
        return (float) Math.sin(Math.PI * since / 150.0);
    }

    /** 0..1..0 with a rise over inMs and a fall over the last outMs of total. */
    private static float envelope(long since, long total, long inMs, long outMs) {
        if (since < inMs) return since / (float) inMs;
        if (since > total - outMs) return Math.max(0, (total - since) / (float) outMs);
        return 1;
    }

    // ------------------------------------------------------------------ the cartoon person (Classic, Warm)

    private void drawPerson(Canvas c, int look, float s, float headW, float headH, float blink, float nod, long now, boolean attentive) {
        float hw = headW / 2, hh = headH / 2;
        // neck and shoulders
        p.setColor(SKIN_SHADE[look]);
        c.drawRect(-hw * 0.32f, hh * 0.6f, hw * 0.32f, hh * 1.25f, p);
        p.setColor(look == 0 ? 0xFF2D7FF9 : 0xFF2E7D5B);
        r.set(-hw * 1.9f, hh * 1.08f, hw * 1.9f, hh * 2.6f);
        c.drawRoundRect(r, hw * 0.9f, hw * 0.9f, p);
        p.setColor(0x33000000);
        r.set(-hw * 0.5f, hh * 1.02f, hw * 0.5f, hh * 1.3f);
        c.drawOval(r, p);

        // ears
        p.setColor(SKIN_SHADE[look]);
        c.drawOval(-hw * 1.08f, -hh * 0.18f, -hw * 0.82f, hh * 0.22f, p);
        c.drawOval(hw * 0.82f, -hh * 0.18f, hw * 1.08f, hh * 0.22f, p);

        // head with soft shading
        if (skinShader == null || skinH != headH || skinLook != look) {
            skinShader = new RadialGradient(-hw * 0.25f, -hh * 0.3f, headH * 0.75f, SKIN[look], SKIN_SHADE[look], Shader.TileMode.CLAMP);
            skinH = headH;
            skinLook = look;
        }
        p.setShader(skinShader);
        path.reset();
        path.moveTo(0, -hh);
        path.cubicTo(hw * 0.95f, -hh, hw, -hh * 0.2f, hw * 0.92f, hh * 0.25f);
        path.cubicTo(hw * 0.8f, hh * 0.75f, hw * 0.35f, hh, 0, hh);
        path.cubicTo(-hw * 0.35f, hh, -hw * 0.8f, hh * 0.75f, -hw * 0.92f, hh * 0.25f);
        path.cubicTo(-hw, -hh * 0.2f, -hw * 0.95f, -hh, 0, -hh);
        c.drawPath(path, p);
        p.setShader(null);

        // hair
        p.setColor(HAIR[look]);
        if (look == 0) {
            path.reset();
            path.moveTo(-hw * 0.99f, -hh * 0.02f);
            path.cubicTo(-hw * 1.1f, -hh * 1.38f, hw * 1.1f, -hh * 1.38f, hw * 0.99f, -hh * 0.02f);
            path.cubicTo(hw * 0.9f, -hh * 0.42f, hw * 0.45f, -hh * 0.6f, -hw * 0.05f, -hh * 0.56f);
            path.cubicTo(-hw * 0.5f, -hh * 0.52f, -hw * 0.86f, -hh * 0.4f, -hw * 0.99f, -hh * 0.02f);
            c.drawPath(path, p);
        } else {
            // short curls
            for (int i = 0; i < 9; i++) {
                float a = (float) Math.PI * (1.08f + i * 0.105f);
                float x = (float) Math.cos(a) * hw * 0.82f, y = (float) Math.sin(a) * hh * 0.9f - hh * 0.05f;
                c.drawCircle(x, y, hw * 0.26f, p);
            }
            // short beard shadow
            p.setColor(0x33000000);
            path.reset();
            path.moveTo(-hw * 0.78f, hh * 0.2f);
            path.cubicTo(-hw * 0.7f, hh * 0.85f, hw * 0.7f, hh * 0.85f, hw * 0.78f, hh * 0.2f);
            path.cubicTo(hw * 0.5f, hh * 0.98f, -hw * 0.5f, hh * 0.98f, -hw * 0.78f, hh * 0.2f);
            c.drawPath(path, p);
        }

        // eyes
        float eyeY = -hh * 0.08f + nod * s * 0.004f, eyeDx = hw * 0.38f;
        float eyeRx = hw * 0.17f, eyeRy = hh * 0.12f * (attentive ? 1.12f : 1f);
        float squint = smile * 0.35f;
        for (int side = -1; side <= 1; side += 2) {
            float ex = side * eyeDx;
            float open = Math.max(0.04f, 1 - blink);
            float top = eyeY - eyeRy * open, bottom = eyeY + eyeRy * (open - squint * open);
            p.setColor(0xFFF8F6F2);
            r.set(ex - eyeRx, top, ex + eyeRx, Math.max(top + 1, bottom));
            c.drawOval(r, p);
            if (open > 0.2f) {
                c.save();
                c.clipRect(r);
                float ix = ex + gx * eyeRx * 0.55f, iy = eyeY + gy * eyeRy * 0.6f;
                p.setColor(IRIS[look]);
                c.drawCircle(ix, iy, eyeRx * 0.55f, p);
                p.setColor(0xFF111111);
                c.drawCircle(ix, iy, eyeRx * (attentive ? 0.3f : 0.26f), p);
                p.setColor(0xCCFFFFFF);
                c.drawCircle(ix - eyeRx * 0.16f, iy - eyeRx * 0.18f, eyeRx * 0.1f, p);
                c.restore();
            }
            // eyelid line
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setColor(0xAA2A1A12);
            stroke.setStrokeWidth(s * 0.008f);
            r.set(ex - eyeRx, top, ex + eyeRx, Math.max(top + 1, bottom));
            c.drawArc(r, 200, 140, false, stroke);
        }

        // eyebrows: raise on questions, one higher while thinking
        boolean thinking = FaceBus.mood == FaceBus.THINKING;
        stroke.setColor(HAIR[look]);
        stroke.setStrokeWidth(s * 0.022f);
        for (int side = -1; side <= 1; side += 2) {
            float ex = side * eyeDx;
            float lift = brow * hh * 0.14f + (thinking && side == -1 ? hh * 0.05f : 0) + smile * hh * 0.01f;
            float by = eyeY - eyeRy - hh * 0.09f - lift;
            path.reset();
            path.moveTo(ex - eyeRx * 1.1f, by + hh * 0.02f);
            path.quadTo(ex, by - hh * 0.035f - brow * hh * 0.02f, ex + eyeRx * 1.1f, by + hh * 0.015f);
            c.drawPath(path, stroke);
        }

        // nose
        stroke.setColor(0x40000000);
        stroke.setStrokeWidth(s * 0.01f);
        path.reset();
        path.moveTo(-hw * 0.02f, eyeY + hh * 0.08f);
        path.quadTo(-hw * 0.14f, eyeY + hh * 0.28f, hw * 0.02f, eyeY + hh * 0.3f);
        c.drawPath(path, stroke);

        // mouth: width and corners from the smile, opening from his voice
        float my = hh * 0.48f, mw = hw * (0.34f + smile * 0.08f) * (1 - 0.18f * mouth * (0.5f + 0.5f * (float) Math.sin(now / 1000f * 2 * Math.PI * 1.7)));
        float open = mouth * hh * 0.2f;
        float corner = -smile * hh * 0.1f;
        if (open > hh * 0.015f) {
            path.reset();
            path.moveTo(-mw, my + corner);
            path.cubicTo(-mw * 0.5f, my - open * 0.35f, mw * 0.5f, my - open * 0.35f, mw, my + corner);
            path.cubicTo(mw * 0.55f, my + open * 1.1f, -mw * 0.55f, my + open * 1.1f, -mw, my + corner);
            p.setColor(0xFF3A1214);
            c.drawPath(path, p);
            c.save();
            c.clipPath(path);
            p.setColor(0xFFF2EEE8);   // teeth
            c.drawRect(-mw, my - open, mw, my + open * 0.12f, p);
            p.setColor(0xFFC0505A);   // tongue
            c.drawOval(-mw * 0.45f, my + open * 0.45f, mw * 0.45f, my + open * 1.3f, p);
            c.restore();
            stroke.setColor(LIP[look]);
            stroke.setStrokeWidth(s * 0.008f);
            c.drawPath(path, stroke);
        } else {
            stroke.setColor(LIP[look]);
            stroke.setStrokeWidth(s * 0.014f);
            path.reset();
            path.moveTo(-mw, my + corner);
            path.quadTo(0, my - corner * 1.4f + hh * 0.01f, mw, my + corner);
            c.drawPath(path, stroke);
        }
        // cheeks when smiling
        if (smile > 0.3f) {
            p.setColor(Color.argb((int) (70 * Math.min(1, (smile - 0.3f) * 2)), 230, 110, 110));
            c.drawCircle(-hw * 0.55f, hh * 0.22f, hw * 0.13f, p);
            c.drawCircle(hw * 0.55f, hh * 0.22f, hw * 0.13f, p);
        }
    }

    // ------------------------------------------------------------------ the robot look

    private void drawRobot(Canvas c, float s, float headW, float headH, float blink, float nod, int mood, long now) {
        float hw = headW / 2 * 1.08f, hh = headH / 2 * 0.86f;
        // antenna
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setColor(0xFF7E8B98);
        stroke.setStrokeWidth(s * 0.012f);
        c.drawLine(0, -hh, 0, -hh * 1.3f, stroke);
        boolean speaking = mood == FaceBus.SPEAKING || FaceBus.talking;
        p.setColor(speaking ? 0xFF35E6FF : mood == FaceBus.THINKING ? 0xFFFFC14D : 0xFF56F09B);
        c.drawCircle(0, -hh * 1.34f, s * 0.022f + (speaking ? s * 0.01f * mouth : 0), p);
        // body
        p.setColor(0xFF51606E);
        r.set(-hw * 1.7f, hh * 1.2f, hw * 1.7f, hh * 2.8f);
        c.drawRoundRect(r, hw * 0.5f, hw * 0.5f, p);
        p.setColor(0xFF6B7A88);
        c.drawRect(-hw * 0.25f, hh * 0.95f, hw * 0.25f, hh * 1.25f, p);
        // head
        if (metalShader == null || metalH != hh) { metalShader = new LinearGradient(0, -hh, 0, hh, 0xFFC9D2DB, 0xFF7E8B98, Shader.TileMode.CLAMP); metalH = hh; }
        p.setShader(metalShader);
        r.set(-hw, -hh, hw, hh);
        c.drawRoundRect(r, hw * 0.45f, hw * 0.45f, p);
        p.setShader(null);
        // side lights (ears)
        p.setColor(0xFF33414E);
        c.drawRoundRect(-hw * 1.12f, -hh * 0.25f, -hw * 0.96f, hh * 0.25f, hw * 0.06f, hw * 0.06f, p);
        c.drawRoundRect(hw * 0.96f, -hh * 0.25f, hw * 1.12f, hh * 0.25f, hw * 0.06f, hw * 0.06f, p);
        // visor
        p.setColor(0xFF0E1B26);
        r.set(-hw * 0.82f, -hh * 0.68f, hw * 0.82f, hh * 0.72f);
        c.drawRoundRect(r, hw * 0.32f, hw * 0.32f, p);

        int glow = IRIS[2];
        // eyes: glowing rounded bars that blink, squint with a smile and lift with the eyebrows
        float eyeY = -hh * 0.18f - brow * hh * 0.06f, eyeDx = hw * 0.36f;
        float eyeW = hw * 0.22f, eyeH = hh * 0.2f * Math.max(0.08f, 1 - blink) * (1 - smile * 0.35f);
        p.setColor(glow);
        for (int side = -1; side <= 1; side += 2) {
            float ex = side * eyeDx + gx * hw * 0.12f, ey = eyeY + gy * hh * 0.08f;
            r.set(ex - eyeW / 2, ey - eyeH / 2, ex + eyeW / 2, ey + eyeH / 2);
            c.drawRoundRect(r, eyeW * 0.3f, eyeW * 0.3f, p);
            // "brow" bars
            float lift = brow * hh * 0.1f + (mood == FaceBus.THINKING && side == -1 ? hh * 0.05f : 0);
            p.setAlpha(150);
            c.drawRoundRect(ex - eyeW * 0.6f, ey - eyeH / 2 - hh * 0.12f - lift, ex + eyeW * 0.6f, ey - eyeH / 2 - hh * 0.08f - lift, 6, 6, p);
            p.setAlpha(255);
        }
        // mouth: an equaliser line that follows his voice, curved up with a smile
        int bars = 9;
        float mw = hw * 0.5f, my = hh * 0.36f;
        float bw = mw * 2 / bars;
        for (int i = 0; i < bars; i++) {
            float x = -mw + bw * (i + 0.5f);
            float rel = Math.abs(i - (bars - 1) / 2f) / ((bars - 1) / 2f);
            float wobble = 0.6f + 0.4f * (float) Math.sin(now / 90.0 + i * 1.3);
            float hgt = hh * 0.025f + mouth * hh * 0.22f * (1 - rel * 0.6f) * wobble;
            float curve = -smile * hh * 0.08f * rel * rel;
            r.set(x - bw * 0.32f, my + curve - hgt, x + bw * 0.32f, my + curve + hgt);
            c.drawRoundRect(r, bw * 0.3f, bw * 0.3f, p);
        }
        // reflection
        p.setColor(0x18FFFFFF);
        path.reset();
        path.moveTo(-hw * 0.7f, -hh * 0.6f);
        path.lineTo(-hw * 0.2f, -hh * 0.6f);
        path.lineTo(-hw * 0.55f, hh * 0.6f);
        path.lineTo(-hw * 0.78f, hh * 0.6f);
        path.close();
        c.drawPath(path, p);
    }
}
