package com.snjackson.callvars;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 4.4.18: the full-screen "Face" screen (his animated face, live captions, Call / End) and the small face bubble on the
 * call screen during a conversation. Both live inside the main screen, so the running conversation keeps going while
 * either is showing; neither draws anything while hidden.
 */
final class FaceScreen {
    interface Host {
        void toggleCall();
        boolean inCall();
        String caption();
        String name();
    }

    /** 4.4.21: the live face is the main face on the call screen, so the small bubble is not shown. */
    static volatile boolean mainIsLive = true;

    private static java.lang.ref.WeakReference<FaceScreen> current = new java.lang.ref.WeakReference<>(null);

    private final Activity a;
    private final Host host;
    private final FrameLayout layer;
    private final AvatarView big;
    private final AvatarView bubble;
    private final TextView title, state, caption;
    private final Button callBtn;
    private final LinearLayout topBar, bottomBar;
    private final HoloMask mask;
    private SimliFace simli;                       // 4.4.25
    private android.view.ViewGroup simliHome;
    private int simliHomeIndex;
    private boolean holoShown;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean open;

    static FaceScreen attach(Activity a, FrameLayout root, Host host) {
        FaceSettings.load(a.getSharedPreferences("callvars", Activity.MODE_PRIVATE));
        FaceScreen f = new FaceScreen(a, root, host);
        current = new java.lang.ref.WeakReference<>(f);
        return f;
    }

    /** Opens the Face screen on the main screen that is showing (from Settings or the More menu). */
    static void openCurrent() {
        FaceScreen f = current.get();
        if (f != null) f.main.post(f::open);
    }

    private FaceScreen(Activity a, FrameLayout root, Host host) {
        this.a = a;
        this.host = host;
        int d8 = Ui.dp(a, 8);

        // ---- small bubble on the call screen ----
        bubble = new AvatarView(a);
        bubble.setRounded(Ui.dp(a, 18));
        bubble.setElevation(Ui.dp(a, 7));
        bubble.setContentDescription("His animated face. Tap to open the Face screen.");
        bubble.setOnClickListener(v -> open());
        bubble.setVisibility(View.GONE);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(Ui.dp(a, 108), Ui.dp(a, 136), Gravity.TOP | Gravity.START);
        bp.setMargins(Ui.dp(a, 14), Ui.dp(a, 84), 0, 0);
        root.addView(bubble, bp);

        // ---- full screen ----
        layer = new FrameLayout(a);
        layer.setBackgroundColor(Color.BLACK);
        layer.setVisibility(View.GONE);
        layer.setClickable(true);   // touches don't fall through to the call screen
        big = new AvatarView(a);
        big.setContentDescription("His animated face");
        layer.addView(big, new FrameLayout.LayoutParams(-1, -1));

        // 4.4.25 hologram: an edge fade to pure black over the face (the Simli video sits between big and this)
        mask = new HoloMask(a);
        mask.setVisibility(View.GONE);
        layer.addView(mask, new FrameLayout.LayoutParams(-1, -1));
        layer.setOnLongClickListener(v -> { if (holoShown) { setHologram(false); return true; } return false; });

        LinearLayout top = new LinearLayout(a);
        topBar = top;
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(a, 18), Ui.dp(a, 14), Ui.dp(a, 14), Ui.dp(a, 24));
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xAA000000, 0x00000000}));
        LinearLayout names = new LinearLayout(a);
        names.setOrientation(LinearLayout.VERTICAL);
        title = Ui.label(a, "", 22, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        state = Ui.label(a, "", 14, 0xDDFFFFFF);
        names.addView(title);
        names.addView(state);
        top.addView(names, new LinearLayout.LayoutParams(0, -2, 1f));
        Button holoBtn = Ui.pill(a, "Holo", 0x55FFFFFF, v -> setHologram(true));   // 4.4.25 quick toggle
        holoBtn.setContentDescription("Hologram mode: black screen, face only. Long-press or Back to leave.");
        top.addView(holoBtn, new LinearLayout.LayoutParams(-2, Ui.dp(a, 40)));
        View gap0 = new View(a);
        top.addView(gap0, new LinearLayout.LayoutParams(d8, 1));
        Button look = Ui.pill(a, "Look", 0x55FFFFFF, v -> nextLook());
        top.addView(look, new LinearLayout.LayoutParams(-2, Ui.dp(a, 40)));
        View gap = new View(a);
        top.addView(gap, new LinearLayout.LayoutParams(d8, 1));
        Button close = Ui.pill(a, "\u2715", 0x55FFFFFF, v -> close());
        close.setContentDescription("Close the Face screen");
        top.addView(close, new LinearLayout.LayoutParams(Ui.dp(a, 52), Ui.dp(a, 40)));
        layer.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout bottom = new LinearLayout(a);
        bottomBar = bottom;
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.CENTER_HORIZONTAL);
        bottom.setPadding(Ui.dp(a, 16), Ui.dp(a, 40), Ui.dp(a, 16), Ui.dp(a, 22));
        bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xCC000000, 0x00000000}));
        caption = Ui.label(a, "", 22, Color.WHITE);
        caption.setTypeface(Typeface.DEFAULT_BOLD);
        caption.setGravity(Gravity.CENTER);
        caption.setShadowLayer(Ui.dp(a, 4), 0, Ui.dp(a, 1), Color.BLACK);
        caption.setPadding(0, 0, 0, Ui.dp(a, 14));
        bottom.addView(caption);
        callBtn = Ui.pill(a, "Call", 0xFF34C759, v -> { host.toggleCall(); main.postDelayed(this::refresh, 300); });
        callBtn.setTextSize(17);
        bottom.addView(callBtn, new LinearLayout.LayoutParams(Ui.dp(a, 150), Ui.dp(a, 52)));
        layer.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        layer.setElevation(Ui.dp(a, 20));
        root.addView(layer, new FrameLayout.LayoutParams(-1, -1));
        main.post(poll);
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (a.isFinishing() || a.isDestroyed()) return;
            refresh();
            main.postDelayed(this, open ? 150 : 500);
        }
    };

    private void refresh() {
        boolean showBubble = !open && !mainIsLive && FaceSettings.on && FaceSettings.inCalls && FaceBus.callActive;
        int bv = showBubble ? View.VISIBLE : View.GONE;
        if (bubble.getVisibility() != bv) bubble.setVisibility(bv);
        if (!open) return;
        if ((open && FaceSettings.holo) != holoShown) applyHologram();
        if (holoShown) return;                   // nothing but the face
        title.setText(host.name());
        boolean call = host.inCall();
        int m = FaceBus.mood;
        String simliLine = simli == null ? "" : simli.statusLine();
        state.setText(!FaceSettings.on ? "The face is off (Settings > Face & reactions)"
                : !simliLine.isEmpty() ? simliLine
                : !call ? "Tap Call to talk"
                : m == FaceBus.SPEAKING ? "Speaking" : m == FaceBus.THINKING ? "Thinking\u2026"
                : m == FaceBus.INTERRUPTED ? "Listening (you cut in)" : "Listening");
        String cap = host.caption();
        if (!cap.contentEquals(caption.getText())) caption.setText(cap);
        callBtn.setText(call ? "End" : "Call");
        GradientDrawable g = new GradientDrawable();
        g.setColor(call ? 0xFFFF3B30 : 0xFF34C759);
        g.setCornerRadius(Ui.dp(a, 26));
        callBtn.setBackground(g);
    }

    private void nextLook() {
        int next = (FaceSettings.look + 1) % FaceSettings.LOOKS.length;
        a.getSharedPreferences("callvars", Activity.MODE_PRIVATE).edit().putInt("face2_look", next).apply();
        FaceSettings.look = next;
        state.setText("Look: " + FaceSettings.LOOKS[next]);
    }

    void open() {
        if (!FaceSettings.on) {
            // Opening the screen is a clear ask to see the face: switch it back on.
            a.getSharedPreferences("callvars", Activity.MODE_PRIVATE).edit().putBoolean("face2_on", true).apply();
            FaceSettings.on = true;
        }
        open = true;
        layer.setVisibility(View.VISIBLE);
        layer.bringToFront();
        if (simli != null) { simli.moveTo(layer, layer.indexOfChild(big) + 1, false); simli.setFaceScreenOpen(true); }
        applyHologram();
        refresh();
    }

    void close() {
        open = false;
        layer.setVisibility(View.GONE);
        applyHologram();
        if (simli != null) { simli.setFaceScreenOpen(false); if (simliHome != null) simli.moveTo(simliHome, simliHomeIndex, true); }
        refresh();
    }

    boolean isOpen() { return open; }

    /** Back leaves hologram mode first, then closes the Face screen. */
    boolean onBack() {
        if (!open) return false;
        if (holoShown) { setHologram(false); return true; }
        close();
        return true;
    }

    // ---------------------------------------------------------------- 4.4.25: Realistic (Simli) face and hologram mode

    /** The Simli video view: lives on the main screen (home) at index, and moves onto the Face screen while it's open. */
    void setSimli(SimliFace s, android.view.ViewGroup home, int index) {
        simli = s;
        simliHome = home;
        simliHomeIndex = index;
        s.moveTo(home, index, true);
    }

    /** Settings changed the hologram or mirror switch. */
    static void hologramChanged() {
        FaceScreen f = current.get();
        if (f != null) f.main.post(f::applyHologram);
    }

    private void setHologram(boolean on) {
        a.getSharedPreferences("callvars", Activity.MODE_PRIVATE).edit().putBoolean("face_holo", on).apply();
        FaceSettings.holo = on;
        if (on && !open) { open(); return; }
        applyHologram();
        refresh();
    }

    private boolean windowHolo;   // the window is in hologram state (full brightness, bars hidden)

    private void applyHologram() {
        boolean h = open && FaceSettings.holo;
        holoShown = h;
        FaceSettings.holoActive = h;
        int ui = h ? View.GONE : View.VISIBLE;
        topBar.setVisibility(ui);
        bottomBar.setVisibility(ui);
        mask.setVisibility(h ? View.VISIBLE : View.GONE);
        layer.setBackgroundColor(h ? FaceMode.HOLO_BG : Color.BLACK);
        big.setScaleX(FaceMode.mirrorScale(h, FaceSettings.holoMirror));
        if (simli != null) simli.hologramChanged();
        big.invalidate();
        if (h == windowHolo) return;
        windowHolo = h;
        android.view.Window w = a.getWindow();
        android.view.WindowManager.LayoutParams lp = w.getAttributes();
        lp.screenBrightness = h ? 1f : android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        w.setAttributes(lp);
        // The main screen already keeps the screen on (MainActivity); hologram makes sure of it and never clears it.
        if (h) w.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                if (h) {
                    c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    c.hide(android.view.WindowInsets.Type.systemBars());
                } else c.show(android.view.WindowInsets.Type.systemBars());
            }
        } else {
            w.getDecorView().setSystemUiVisibility(h ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE : 0);
        }
    }

    /** Hologram: fades the edges of the picture to pure black (a soft oval around the face), so nothing but him shows. */
    static final class HoloMask extends View {
        private final android.graphics.Paint p = new android.graphics.Paint();
        private int w, h;
        HoloMask(android.content.Context c) { super(c); setClickable(false); setFocusable(false); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            int W = getWidth(), H = getHeight();
            if (W <= 0 || H <= 0) return;
            if (W != w || H != h) {
                w = W; h = H;
                float r = Math.max(W, H) * 0.62f;
                p.setShader(new android.graphics.RadialGradient(W / 2f, H * 0.46f, r,
                        new int[]{0x00000000, 0x00000000, 0xC0000000, 0xFF000000}, new float[]{0f, 0.48f, 0.78f, 1f},
                        android.graphics.Shader.TileMode.CLAMP));
            }
            c.drawRect(0, 0, W, H, p);
        }
    }
}
