package com.snjackson.callvars;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;

import org.json.JSONObject;

import java.io.InputStream;
import java.util.Random;

/**
 * 4.4.20: two lifelike looks share this code, each with its own layers: Real (a fictional Black man, assets/realface_warm,
 * the default) and Real 2 (the 4.4.19 face, assets/realface). Both are AI-generated, not real people.
 * 4.4.19: the "Real" look. A photoreal portrait of a fictional man (AI-generated, not a real person) that moves and carries
 * expressions. It is built from small photo layers in assets/realface: the full portrait, eye/brow layers (blink, half
 * blink, raised brows, concern, thinking glance, surprised, laughing, smiling eyes) and mouth layers (neutral, soft smile,
 * big smile, the speaking shapes "ah", wide "ah", "oh", "ee", "mm", "f/v", laughing, surprised, concern). Each layer has a
 * soft feathered edge, so the eyes and the mouth are mixed independently over the portrait with crossfades.
 *
 * Every frame: the layers are mixed into one picture (only when the mix changed), then the picture is drawn through a
 * small bending grid so the head nods, tilts, turns a little, sways and breathes while the shoulders and the background stay
 * put. Expressions follow FaceBus: listening (leans in, soft smile, nods, eyebrows up at a question), thinking (glances up and
 * away), speaking (mouth shapes from the letters he is saying, opened by the loudness of his voice, with eyebrow lifts on
 * stressed words), laughing, concern and surprise from the words, and still and attentive when interrupted.
 *
 * Loading is in the background on first use (about 270 KB of WebP); until it is ready draw() returns false and the caller
 * draws the Classic look instead.
 */
final class RealFace {
    // ---- shared assets (decoded once) ----
    static final String[] UPPER = {"blink", "half", "brows", "concern", "think", "surprised", "laugh", "smile"};
    static final String[] LOWER = {"neutral", "soft", "smile", "ah", "aah", "oh", "ee", "mm", "fv", "laugh", "surprised", "concern"};
    static final int U_BLINK = 0, U_HALF = 1, U_BROWS = 2, U_CONCERN = 3, U_THINK = 4, U_SURPRISED = 5, U_LAUGH = 6, U_SMILE = 7;
    static final int L_NEUTRAL = 0, L_SOFT = 1, L_SMILE = 2, L_AH = 3, L_AAH = 4, L_OH = 5, L_EE = 6, L_MM = 7, L_FV = 8,
            L_LAUGH = 9, L_SURPRISED = 10, L_CONCERN = 11;

    /** 4.4.20: one set of photo layers per lifelike look: "realface_warm" (Real, the default) and "realface" (Real 2, the 4.4.19 face). */
    static final String DIR_REAL = "realface_warm", DIR_REAL2 = "realface";
    private static volatile Context appCtx;

    /** The decoded layers of one lifelike face (decoded once, in the background, on first use). */
    private static final class Set {
        final String dir;
        volatile boolean loaded, loading;
        Bitmap base;
        final Bitmap[] up = new Bitmap[UPPER.length], lo = new Bitmap[LOWER.length];
        final int[] upX = new int[UPPER.length], upY = new int[UPPER.length], loX = new int[LOWER.length], loY = new int[LOWER.length];
        int w = 576, h = 715;
        int bgTop = 0xFF0B1230, bgBottom = 0xFF1B2050;
        float cy = 0.36f;   // face centre, as a fraction of the height (for the bending grid)
        Set(String dir) { this.dir = dir; }

        synchronized void load(Context c) {
            if (loaded || loading || c == null) return;
            loading = true;
            Context app = c.getApplicationContext();
            new Thread(() -> {
                try {
                    JSONObject meta = new JSONObject(read(app, dir + "/meta.json"));
                    w = meta.getInt("w");
                    h = meta.getInt("h");
                    cy = (float) meta.optDouble("cy", 0.36);
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    o.inScaled = false;
                    Bitmap b = decode(app, dir + "/base.webp", o);
                    JSONObject u = meta.getJSONObject("upper"), l = meta.getJSONObject("lower");
                    for (int i = 0; i < UPPER.length; i++) {
                        JSONObject e = u.getJSONObject(UPPER[i]);
                        up[i] = decode(app, dir + "/" + e.getString("file"), o);
                        upX[i] = e.getInt("x");
                        upY[i] = e.getInt("y");
                    }
                    for (int i = 0; i < LOWER.length; i++) {
                        JSONObject e = l.getJSONObject(LOWER[i]);
                        lo[i] = decode(app, dir + "/" + e.getString("file"), o);
                        loX[i] = e.getInt("x");
                        loY[i] = e.getInt("y");
                    }
                    bgTop = b.getPixel(6, 6);
                    bgBottom = b.getPixel(6, Math.min(b.getHeight() - 1, (int) (b.getHeight() * 0.62f)));
                    base = b;
                    loaded = true;
                } catch (Throwable t) {
                    MicDoctor.log("Real face could not load (" + t.getClass().getSimpleName() + ")");
                } finally {
                    loading = false;
                }
            }, "RealFaceLoad").start();
        }
    }
    private static final Set REAL_SET = new Set(DIR_REAL), REAL2_SET = new Set(DIR_REAL2);
    private static Set setFor(String dir) { return DIR_REAL2.equals(dir) ? REAL2_SET : REAL_SET; }

    /** Remembers the app and starts decoding the layers of the look in use (once). */
    static void ensure(Context c) {
        if (c == null) return;
        appCtx = c.getApplicationContext();
        if (FaceSettings.look == FaceSettings.REAL2) REAL2_SET.load(appCtx);
        else if (FaceSettings.look == FaceSettings.REAL) REAL_SET.load(appCtx);
    }

    static boolean ready() { return REAL_SET.loaded; }

    private static String read(Context c, String path) throws Exception {
        try (InputStream in = c.getAssets().open(path)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static Bitmap decode(Context c, String path, BitmapFactory.Options o) throws Exception {
        try (InputStream in = c.getAssets().open(path)) {
            Bitmap b = BitmapFactory.decodeStream(in, null, o);
            if (b == null) throw new IllegalStateException(path);
            return b;
        }
    }

    // ---- this face's layers (bound from its Set once loaded) ----
    private final Set set;
    final String dir;
    private Bitmap base;
    private Bitmap[] up, lo;
    private int[] upX, upY, loX, loY;
    private int W = 576, H = 715;
    private int bgTop, bgBottom;
    private float cy = 0.36f;

    RealFace(String dir) {
        this.dir = dir;
        set = setFor(dir);
        set.load(appCtx);
    }

    private boolean bind() {
        if (base != null) return true;
        if (!set.loaded) { set.load(appCtx); return false; }
        up = set.up; lo = set.lo; upX = set.upX; upY = set.upY; loX = set.loX; loY = set.loY;
        W = set.w; H = set.h; bgTop = set.bgTop; bgBottom = set.bgBottom; cy = set.cy;
        base = set.base;
        return true;
    }

    // ---- per-instance animation state ----
    private final Random rnd = new Random();
    private final Paint layerPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint meshPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint();
    private Bitmap comp;
    private Canvas compC;
    private final float[] uw = new float[UPPER.length], lw = new float[LOWER.length];
    private final float[] ut = new float[UPPER.length], lt = new float[LOWER.length];
    private final float[] drawnU = new float[UPPER.length], drawnL = new float[LOWER.length];
    private float drawnBlink = -1, drawnHalf = -1;
    private final Integer[] order = new Integer[Math.max(UPPER.length, LOWER.length)];

    private static final int MW = 10, MH = 12;
    private final float[] verts = new float[(MW + 1) * (MH + 1) * 2];

    private long last, nextBlink, blinkStart = -100000, nextGaze, lastEmphasis, levelPeakAt;
    private boolean doubleBlink;
    private float yaw, pitch, tilt, yawT, pitchT, lean, smileLvl, levelMin = 1f;
    private int synthShape = FaceBus.V_AH;
    private long synthAt;
    private Shader bgShader;
    private int bgW, bgH;

    /** Draws into 0,0,w,h. Returns false (draws nothing) until the layers are loaded. */
    boolean draw(Canvas c, int w, int h) {
        if (w <= 0 || h <= 0 || !bind()) return false;
        long now = FaceBus.now();
        float dt = last == 0 ? 33 : Math.min(100, now - last);
        last = now;
        float t = now / 1000f;
        step(now, dt, t);
        compose();

        // background behind the bending picture (only visible at the edges of wide frames)
        if (bgShader == null || bgW != w || bgH != h) {
            bgShader = new LinearGradient(0, 0, 0, h, bgTop, bgBottom, Shader.TileMode.CLAMP);
            bgW = w; bgH = h;
        }
        if (FaceSettings.holoActive) c.drawColor(FaceMode.HOLO_BG);   // 4.4.25 hologram: pure black behind him
        else {
            bgPaint.setShader(bgShader);
            c.drawRect(0, 0, w, h, bgPaint);
        }

        float scale, ox, oy;
        if (w > h * 1.05f) {                       // wide frame (stream picture): fit the height, background at the sides
            scale = h / (float) H * 1.08f;
        } else {                                   // tall or square: fill, a little overscan so the bent edges never show
            scale = Math.max(w / (float) W, h / (float) H) * 1.06f;
        }
        ox = w / 2f - W * scale / 2f;
        oy = h * 0.46f - H * 0.40f * scale;        // face centre a little above the middle of the view
        oy = Math.min(oy, -H * scale * 0.02f);                  // top edge stays out of view
        oy = Math.max(oy, h - H * scale * 0.98f);               // and so does the bottom edge
        warp(scale, ox, oy, t);
        c.drawBitmapMesh(comp, MW, MH, verts, 0, null, 0, meshPaint);
        return true;
    }

    private static float env(long since, long total, long in, long out) {
        if (since < 0 || since >= total) return 0;
        if (since < in) return ease(since / (float) in);
        if (since > total - out) return ease((total - since) / (float) out);
        return 1;
    }

    private static float ease(float x) { x = Math.max(0, Math.min(1, x)); return x * x * (3 - 2 * x); }
    private static float clamp01(float x) { return Math.max(0, Math.min(1, x)); }

    private void step(long now, float dt, float t) {
        int mood = FaceBus.mood;
        boolean interrupted = mood == FaceBus.INTERRUPTED && now - FaceBus.interruptedAt < 2500;
        if (mood == FaceBus.INTERRUPTED && !interrupted) mood = FaceBus.LISTENING;
        boolean attentive = now - FaceBus.attentiveAt < 1500 || interrupted;
        boolean listening = mood == FaceBus.LISTENING;
        boolean thinking = mood == FaceBus.THINKING;
        boolean speaking = (mood == FaceBus.SPEAKING || FaceBus.talking) && !interrupted;
        float uLevel = now - FaceBus.userLevelAt < 300 && FaceBus.userTalking ? FaceBus.userLevel : 0f;
        if (speaking) FaceBus.advanceTone(now);

        java.util.Arrays.fill(ut, 0);
        java.util.Arrays.fill(lt, 0);

        // ---- event envelopes ----
        float laughE = env(now - FaceBus.laughAt, 2200, 180, 600) * FaceBus.laughStrength;
        float concernE = env(now - FaceBus.concernAt, 3200, 300, 900) * FaceBus.concernStrength;
        float surpriseE = env(now - FaceBus.surpriseAt, 1300, 120, 500);
        float browE = env(now - FaceBus.browAt, 1500, 180, 500);
        float emphE = env(now - FaceBus.emphasisAt, 520, 90, 300);
        float smileE = env(now - FaceBus.smileAt, 2400, 300, 800) * FaceBus.smileStrength;
        long sinceGlance = now - FaceBus.glanceAt;

        // ---- smile level ----
        float smileT = listening ? 0.42f + 0.1f * uLevel : speaking ? 0.3f : thinking ? 0.05f : 0.25f;
        smileT += smileE * 0.75f;
        if (attentive) smileT = 0.1f;
        smileT *= (1 - concernE);
        smileLvl += (smileT - smileLvl) * Math.min(1f, dt / 220f);

        // ---- eyes and brows ----
        ut[U_BROWS] = Math.max(browE * 0.95f, emphE * 0.55f) + (attentive ? 0.45f : 0);
        if (thinking) ut[U_THINK] = sinceGlance < 1800 ? 1f : 0.55f + 0.25f * (float) Math.sin(t * 0.9);
        ut[U_CONCERN] = concernE * 0.9f;
        ut[U_SURPRISED] = surpriseE;
        ut[U_LAUGH] = laughE * 0.95f;
        ut[U_SMILE] = clamp01((smileLvl - 0.55f) * 1.6f);

        // blink (none while startled into attention)
        if (nextBlink == 0) nextBlink = now + 1200 + rnd.nextInt(2500);
        if (now >= nextBlink && !attentive && surpriseE < 0.3f) {
            blinkStart = now;
            doubleBlink = rnd.nextInt(6) == 0;
            nextBlink = now + 2000 + rnd.nextInt(4000);       // every 2-6 s
        }
        float b = blinkAmount(now - blinkStart);
        if (doubleBlink) b = Math.max(b, blinkAmount(now - blinkStart - 300));
        if (thinking && sinceGlance > 300 && sinceGlance < 520) b = Math.max(b, 0.5f * blinkAmount(sinceGlance - 300));
        float blinkW = clamp01((b - 0.5f) * 2f);
        float halfW = b <= 0.5f ? b * 2f : 2f - b * 2f;
        if (laughE > 0.4f) halfW = Math.max(halfW, (laughE - 0.4f) * 0.6f);   // squint a little in a laugh

        // ---- mouth ----
        float exprScale = 1f;
        if (speaking) {
            float lvl = FaceBus.mouthAt(now);
            int shape = FaceBus.visemeAt(now);
            float open;
            if (lvl >= 0) {
                open = clamp01((lvl - 0.15f) / 0.72f);
                // a sudden loud syllable after a dip is a stressed word: lift the brows a touch, small nod
                if (lvl < levelMin) levelMin = lvl;
                if (lvl > 0.78f && levelMin < 0.45f && now - lastEmphasis > 900) {
                    lastEmphasis = now;
                    FaceBus.emphasis();
                    if (rnd.nextInt(3) == 0) FaceBus.nod(0.3f);
                }
                if (now - levelPeakAt > 320) { levelMin = lvl; levelPeakAt = now; }
                if (lvl < 0.1f) shape = FaceBus.V_REST;
                else if (shape < 0) shape = synthShape(now, open);
            } else if (shape >= 0) {
                open = inherentOpen(shape) * (0.85f + 0.15f * (float) Math.sin(t * 19));
            } else {   // no loudness and no text: syllable-like motion from word timing
                float syl = Math.abs((float) Math.sin(t * Math.PI * 4.2)) * (0.6f + 0.4f * (float) Math.sin(t * 7.3));
                open = now - FaceBus.wordAt < 700 ? 0.15f + 0.6f * Math.max(0, syl) : 0.1f + 0.3f * Math.max(0, syl);
                shape = open < 0.18f ? FaceBus.V_REST : synthShape(now, open);
            }
            visemeWeights(shape, open);
            float talkMix = shape == FaceBus.V_REST ? 0.35f : 0.8f;
            exprScale = 1 - talkMix;
        }
        // expression under the speech shapes (or alone when quiet)
        float s1 = clamp01(smileLvl / 0.6f), s2 = clamp01((smileLvl - 0.6f) / 0.4f);
        lt[L_SOFT] += (s1 - s2) * exprScale;
        lt[L_SMILE] += s2 * exprScale;
        if (thinking && !speaking) lt[L_NEUTRAL] += 0.7f;
        if (attentive) lt[L_NEUTRAL] += 0.6f;
        float others = 1 - Math.max(concernE, Math.max(surpriseE * (speaking ? 0.4f : 1f), laughE));
        for (int i = 0; i < lt.length; i++) lt[i] *= others;
        lt[L_CONCERN] += concernE * (speaking ? 0.35f : 0.9f);
        lt[L_SURPRISED] += surpriseE * (speaking ? 0.4f : 1f);
        if (laughE > 0) {
            float ph = 0.5f + 0.5f * (float) Math.sin(t * 2 * Math.PI * 4.5);    // "ha-ha-ha"
            lt[L_LAUGH] += laughE * (0.6f + 0.4f * ph);
            lt[L_SMILE] += laughE * 0.4f * (1 - ph);
        }

        // ---- ease towards targets ----
        float ue = Math.min(1f, dt / 110f), le = Math.min(1f, dt / (speaking ? 45f : 120f));
        for (int i = 0; i < uw.length; i++) uw[i] += (ut[i] - uw[i]) * ue;
        for (int i = 0; i < lw.length; i++) lw[i] += (lt[i] - lw[i]) * le;
        uw[U_BLINK] = blinkW;
        uw[U_HALF] = halfW;

        // ---- head motion ----
        if (now >= nextGaze) {
            float range = listening || speaking ? 0.18f : 0.42f;
            yawT = (rnd.nextFloat() * 2 - 1) * range;
            pitchT = (rnd.nextFloat() * 2 - 1) * range * 0.45f;
            nextGaze = now + 1500 + rnd.nextInt(3000);
        }
        float ty = yawT, tp = pitchT;
        if (thinking) { ty = 0.45f; tp = -0.35f; }            // looks up and away (the thinking eyes look the same way)
        if (attentive) { ty = 0; tp = 0; }
        float ge = Math.min(1f, dt / (thinking ? 260f : 380f));
        yaw += (ty - yaw) * ge;
        pitch += (tp - pitch) * ge;

        float leanT = listening ? 0.45f + uLevel * 0.55f : attentive ? 0.85f : speaking ? 0.2f : 0f;
        lean += (leanT - lean) * Math.min(1f, dt / 450f);
        float sway = (float) (1.3 * Math.sin(t * 2 * Math.PI / 7.3) + 0.6 * Math.sin(t * 2 * Math.PI / 3.1));
        if (attentive) sway *= 0.15f;
        tilt = sway + lean * 2.0f + concernE * 1.6f + laughE * 1.4f + (thinking ? -2.2f : 0);
        if (speaking) tilt += 0.9f * (float) Math.sin(t * 2 * Math.PI * 0.33);
    }

    private static float blinkAmount(long since) {
        if (since < 0 || since > 200) return 0;
        return (float) Math.sin(Math.PI * since / 200.0);
    }

    private static float inherentOpen(int shape) {
        switch (shape) {
            case FaceBus.V_AAH: return 0.85f;
            case FaceBus.V_OH: return 0.55f;
            case FaceBus.V_AH: return 0.5f;
            case FaceBus.V_EE: return 0.45f;
            case FaceBus.V_FV: return 0.2f;
            default: return 0f;
        }
    }

    /** A believable shape when only loudness is known: changes every syllable-length step. */
    private int synthShape(long now, float open) {
        if (now - synthAt > 130 + rnd.nextInt(60)) {
            synthAt = now;
            int r = rnd.nextInt(10);
            synthShape = r < 4 ? FaceBus.V_AH : r < 6 ? FaceBus.V_EE : r < 8 ? FaceBus.V_OH : r < 9 ? FaceBus.V_MM : FaceBus.V_FV;
            if (open > 0.7f && synthShape != FaceBus.V_OH) synthShape = FaceBus.V_AAH;
        }
        return synthShape;
    }

    private void visemeWeights(int shape, float open) {
        switch (shape) {
            case FaceBus.V_MM: lt[L_MM] += 1f; break;
            case FaceBus.V_FV: lt[L_FV] += 1f; break;
            case FaceBus.V_OH: lt[L_OH] += 0.45f + 0.55f * open; break;
            case FaceBus.V_EE: lt[L_EE] += 0.45f + 0.55f * open; break;
            case FaceBus.V_AAH: open = Math.min(1f, open + 0.2f);   // falls through
            case FaceBus.V_AH:
                if (open < 0.55f) lt[L_AH] += 0.25f + open / 0.55f * 0.75f;
                else { float k = (open - 0.55f) / 0.45f; lt[L_AH] += 1 - k * 0.8f; lt[L_AAH] += k; }
                break;
            default: lt[L_NEUTRAL] += 0.35f; break;   // between words: lips come together
        }
    }

    // ---- mixing the layers ----

    private void compose() {
        if (comp == null || comp.getWidth() != W || comp.getHeight() != H) {
            comp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            compC = new Canvas(comp);
            drawnBlink = -1;
        }
        boolean dirty = drawnBlink < 0 || Math.abs(uw[U_BLINK] - drawnBlink) > 0.01f || Math.abs(uw[U_HALF] - drawnHalf) > 0.01f;
        for (int i = 0; i < uw.length && !dirty; i++) dirty = Math.abs(uw[i] - drawnU[i]) > 0.006f;
        for (int i = 0; i < lw.length && !dirty; i++) dirty = Math.abs(lw[i] - drawnL[i]) > 0.006f;
        if (!dirty) return;
        System.arraycopy(uw, 0, drawnU, 0, uw.length);
        System.arraycopy(lw, 0, drawnL, 0, lw.length);
        drawnBlink = uw[U_BLINK];
        drawnHalf = uw[U_HALF];

        layerPaint.setAlpha(255);
        compC.drawBitmap(base, 0, 0, null);
        // expressions: a normalised mix (the portrait keeps whatever weight is left), drawn smallest first
        blend(eyeWeights(), up, upX, upY, 2, UPPER.length);
        blend(lw, lo, loX, loY, 0, LOWER.length);
        // blinks go on top so the eyes really close whatever the brows are doing
        if (uw[U_HALF] > 0.01f) drawLayer(up[U_HALF], upX[U_HALF], upY[U_HALF], uw[U_HALF] * (1 - uw[U_BLINK]));
        if (uw[U_BLINK] > 0.01f) drawLayer(up[U_BLINK], upX[U_BLINK], upY[U_BLINK], uw[U_BLINK]);
    }

    private final float[] ue = new float[UPPER.length];

    /** 4.4.20: eye and brow layers point the eyes or put the brows in different places, so a half-and-half mix shows two
     *  faint irises or two grey brows (most visible with dark eyes and brows). The glance snaps across quickly (as real eyes
     *  do) and pushes the other eye layers aside; brow layers spend less time half mixed. */
    private float[] eyeWeights() {
        System.arraycopy(uw, 0, ue, 0, uw.length);
        float th = smooth(0.25f, 0.5f, uw[U_THINK]);
        ue[U_THINK] = th;
        ue[U_BROWS] = smooth(0.12f, 0.62f, uw[U_BROWS]);
        ue[U_SURPRISED] = smooth(0.12f, 0.62f, uw[U_SURPRISED]);
        ue[U_CONCERN] = smooth(0.12f, 0.62f, uw[U_CONCERN]);
        if (th > 0) for (int i = 2; i < ue.length; i++) if (i != U_THINK) ue[i] *= 1f - th;
        return ue;
    }

    private void blend(float[] w, Bitmap[] bm, int[] xs, int[] ys, int from, int to) {
        float total = 0;
        int n = 0;
        for (int i = from; i < to; i++) if (w[i] > 0.004f) { total += w[i]; order[n++] = i; }
        if (n == 0) return;
        // insertion sort by weight, ascending
        for (int i = 1; i < n; i++) {
            Integer k = order[i];
            int j = i - 1;
            while (j >= 0 && w[order[j]] > w[k]) { order[j + 1] = order[j]; j--; }
            order[j + 1] = k;
        }
        float cum = Math.max(0f, 1f - total);
        for (int i = 0; i < n; i++) {
            int k = order[i];
            cum += w[k];
            drawLayer(bm[k], xs[k], ys[k], w[k] / cum);
        }
    }

    private void drawLayer(Bitmap b, int x, int y, float a) {
        if (b == null || a <= 0.003f) return;
        layerPaint.setAlpha(Math.round(255 * Math.min(1f, a)));
        compC.drawBitmap(b, x, y, layerPaint);
    }

    // ---- bending the picture: nod, turn, tilt, breathing, lean ----

    private static float smooth(float e0, float e1, float x) {
        float k = clamp01((x - e0) / (e1 - e0));
        return k * k * (3 - 2 * k);
    }

    private void warp(float scale, float ox, float oy, float t) {
        long now = FaceBus.now();
        float nod = 0;
        long sinceNod = now - FaceBus.nodAt;
        if (sinceNod >= 0 && sinceNod < 620) nod = (float) Math.sin(Math.PI * sinceNod / 620.0) * FaceBus.nodStrength;
        float laughE = env(now - FaceBus.laughAt, 2200, 180, 600) * FaceBus.laughStrength;
        float surpriseE = env(now - FaceBus.surpriseAt, 1300, 120, 500);
        float emphE = env(now - FaceBus.emphasisAt, 520, 90, 300);
        boolean speaking = FaceBus.mood == FaceBus.SPEAKING || FaceBus.talking;
        float lvl = speaking ? Math.max(0, FaceBus.mouthAt(now)) : 0;

        float p = pitch + nod * 1.1f + emphE * 0.35f - surpriseE * 0.3f
                + laughE * 0.35f * (0.5f + 0.5f * (float) Math.sin(t * 2 * Math.PI * 4.5));
        float yw = yaw;
        if (speaking) {   // small head movement while talking
            p += 0.22f * lvl * (float) Math.sin(t * 2 * Math.PI * 2.3) + 0.12f * (float) Math.sin(t * 2 * Math.PI * 0.7);
            yw += 0.14f * (float) Math.sin(t * 2 * Math.PI * 0.41);
        }
        float breath = (float) Math.sin(t * 2 * Math.PI / 4.2);
        float zoom = 1f + 0.004f * breath + 0.022f * lean;
        double ang = Math.toRadians(tilt);
        float pivX = 0.5f * W, pivY = (cy + 0.30f) * H;
        float zx = 0.5f * W, zy = (cy + 0.06f) * H;

        int k = 0;
        for (int j = 0; j <= MH; j++) {
            float v = j / (float) MH;
            for (int i = 0; i <= MW; i++) {
                float u = i / (float) MW;
                float x = u * W, y = v * H;
                float du = (u - 0.5f) / 0.30f, dv = (v - cy) / 0.32f;
                float d = (float) Math.sqrt(du * du + dv * dv);
                float pin = smooth(0f, 0.12f, u) * smooth(0f, 0.12f, 1 - u) * smooth(0f, 0.06f, v) * smooth(0f, 0.08f, 1 - v);
                float head = smooth(1.35f, 0.7f, d) * pin;
                float neck = smooth(0.80f, 0.62f, v) * smooth(0.28f, 0.12f, Math.abs(u - 0.5f)) * pin;
                float body = smooth(0.55f, 0.8f, v) * pin;
                float hn = Math.max(head, neck * 0.6f);
                // turn: the middle of the face moves more than its sides (a hint of rotation)
                x += yw * 0.032f * W * head * (1 - 0.4f * Math.min(1f, Math.abs(du)));
                // nod: the face moves down and the top more than the chin (foreshortening)
                y += p * 0.028f * H * head * (1 - 0.35f * Math.max(-1f, Math.min(1f, dv)));
                // breathing: shoulders rise a little, the head rides on them
                y -= breath * 0.0045f * H * body + breath * 0.0025f * H * head;
                // tilt around the neck
                double a = ang * hn;
                float rx = x - pivX, ry = y - pivY;
                float cs = (float) Math.cos(a), sn = (float) Math.sin(a);
                x = pivX + rx * cs - ry * sn;
                y = pivY + rx * sn + ry * cs;
                // lean in / breathe (whole picture, overscan hides the edges)
                x = zx + (x - zx) * zoom;
                y = zy + (y - zy) * zoom;
                verts[k++] = ox + x * scale;
                verts[k++] = oy + y * scale;
            }
        }
    }
}
