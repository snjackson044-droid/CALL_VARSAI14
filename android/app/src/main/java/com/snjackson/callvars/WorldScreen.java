package com.snjackson.callvars;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 4.4.28 World mode: the World screen. Top: status (provider, building, waiting for access) and Exit. Middle: the world
 * itself (Preview frames, or Seed-World's live video WebView) with a touch layer: drag to look around, or in Path mode drag
 * to draw a path that guides an object. Bottom: create (describe it, or pick a picture; 1st / 3rd person), a D-pad that
 * keeps walking while held, an instruction box ("make it night"), Path, Reset, Snapshot, "What do you see?" (CallVars
 * looks) and Exit. Every button goes through WorldHub, the same calls CallVars' world tools use. Without access every
 * button stays visible but disabled, and the reason shows under them.
 */
final class WorldScreen {
    private final Activity a;
    private final WorldHub hub;
    private Dialog dlg;
    private TextView statusLine, reasonLine, providerLine, seenLine, costLine;
    private ImageView frameView;
    private FrameLayout stage;
    private PathLayer pathLayer;
    private EditText prompt, instruction;
    private Button firstBtn, thirdBtn, pathBtn, imageBtn;
    private final Map<String, List<View>> buttons = new LinkedHashMap<>();
    private boolean pathMode;
    private final Handler main = new Handler(Looper.getMainLooper());
    private View seedView;

    WorldScreen(Activity a, WorldHub hub) {
        this.a = a;
        this.hub = hub;
    }

    boolean showing() { return dlg != null && dlg.isShowing(); }

    void show() {
        if (showing()) { refresh(); return; }
        buttons.clear();
        dlg = new Dialog(a, android.R.style.Theme_Black_NoTitleBar);
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xFF0B0F17);

        // Top bar
        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(8), dp(10), dp(6));
        LinearLayout titles = new LinearLayout(a);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(a);
        title.setText("\uD83C\uDF0D World");
        title.setTextColor(Color.WHITE);
        title.setTextSize(19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titles.addView(title);
        providerLine = small(0xFF9CA3AF);
        titles.addView(providerLine);
        bar.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));
        Button settings = Ui.pill(a, "\u2699", 0xFF374151, v -> hub.openSettings());
        bar.addView(settings);
        Button exit = Ui.pill(a, "Exit", 0xFFFF3B30, v -> { hub.exitWorld("button"); close(); });
        bar.addView(exit);
        reg("exit", exit);
        page.addView(bar);

        statusLine = small(0xFFE5E7EB);
        statusLine.setPadding(dp(12), 0, dp(12), dp(4));
        page.addView(statusLine);
        costLine = small(0xFFFDE68A);
        costLine.setPadding(dp(12), 0, dp(12), dp(4));
        costLine.setVisibility(View.GONE);
        page.addView(costLine);

        // The world (16:9) with the touch layer.
        stage = new FrameLayout(a);
        stage.setBackgroundColor(Color.BLACK);
        frameView = new ImageView(a);
        frameView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        frameView.setContentDescription("The world");
        stage.addView(frameView, new FrameLayout.LayoutParams(-1, -1));
        pathLayer = new PathLayer(a);
        stage.addView(pathLayer, new FrameLayout.LayoutParams(-1, -1));
        int w = a.getResources().getDisplayMetrics().widthPixels;
        page.addView(stage, new LinearLayout.LayoutParams(-1, w * 9 / 16));

        seenLine = small(0xFFBFDBFE);
        seenLine.setPadding(dp(12), dp(4), dp(12), 0);
        page.addView(seenLine);

        // Controls (scroll so small phones reach everything)
        LinearLayout ctl = new LinearLayout(a);
        ctl.setOrientation(LinearLayout.VERTICAL);
        ctl.setPadding(dp(10), dp(6), dp(10), dp(16));
        ScrollView sv = new ScrollView(a);
        sv.addView(ctl);
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        reasonLine = small(0xFFFBBF24);
        ctl.addView(reasonLine);

        // Create
        prompt = edit("Describe a world (e.g. a misty forest trail at dawn)", hub.lastPrompt());
        ctl.addView(prompt);
        LinearLayout createRow = new LinearLayout(a);
        imageBtn = Ui.pill(a, hub.hasImage() ? "Picture \u2713" : "Pick picture", 0xFF5856D6, v -> hub.pickImage());
        firstBtn = Ui.pill(a, "1st person", 0xFF2D7FF9, v -> hub.perspective(true, "button"));
        thirdBtn = Ui.pill(a, "3rd person", 0xFF374151, v -> hub.perspective(false, "button"));
        Button create = Ui.pill(a, "Create world", 0xFF34C759, v -> hub.createFromScreen(prompt.getText().toString()));
        createRow.addView(create);
        createRow.addView(imageBtn);
        createRow.addView(firstBtn);
        createRow.addView(thirdBtn);
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.addView(createRow);
        ctl.addView(hs);
        reg("create", create);
        reg("pick_image", imageBtn);
        reg("perspective", firstBtn);
        reg("perspective", thirdBtn);

        // D-pad + actions
        LinearLayout mid = new LinearLayout(a);
        mid.setGravity(Gravity.CENTER_VERTICAL);
        mid.addView(dpad());
        LinearLayout side = new LinearLayout(a);
        side.setOrientation(LinearLayout.VERTICAL);
        Button turnL = Ui.pill(a, "\u21B6 Turn left", 0xFF374151, v -> hub.look(-45, 0, "button"));
        Button turnR = Ui.pill(a, "Turn right \u21B7", 0xFF374151, v -> hub.look(45, 0, "button"));
        Button up = Ui.pill(a, "Look up", 0xFF374151, v -> hub.look(0, 15, "button"));
        Button down = Ui.pill(a, "Look down", 0xFF374151, v -> hub.look(0, -15, "button"));
        side.addView(row(turnL, turnR));
        side.addView(row(up, down));
        reg("look", turnL, turnR, up, down);
        mid.addView(side, new LinearLayout.LayoutParams(0, -2, 1f));
        ctl.addView(mid);

        instruction = edit("Change the world (e.g. make it night, add a red ball)", "");
        instruction.setImeOptions(EditorInfo.IME_ACTION_SEND);
        instruction.setSingleLine(true);
        instruction.setOnEditorActionListener((tv, id, ev) -> { sendInstruction(); return true; });
        ctl.addView(instruction);
        Button send = Ui.pill(a, "Change it", 0xFF2D7FF9, v -> sendInstruction());
        pathBtn = Ui.pill(a, "Path: off", 0xFF374151, v -> setPathMode(!pathMode));
        Button reset = Ui.pill(a, "Reset", 0xFF8E8E93, v -> hub.resetFromScreen());
        Button snap = Ui.pill(a, "Snapshot", 0xFF8E8E93, v -> hub.snapshot("button"));
        Button see = Ui.pill(a, "\uD83D\uDC41 What do you see?", 0xFF5856D6, v -> hub.seeFromScreen());
        ctl.addView(row(send, pathBtn));
        ctl.addView(row(reset, snap, see));
        reg("instruct", send);
        reg("path", pathBtn);
        reg("reset", reset);
        reg("snapshot", snap);
        reg("see", see);

        TextView help = small(0xFF9CA3AF);
        help.setText("Drag on the picture to look around. Turn on Path, then drag from an object to where it should go. "
                + "You can also just tell CallVars: \u201Cwalk forward\u201D, \u201Cturn left\u201D, \u201Cmake it rain\u201D, "
                + "\u201Cwhat do you see?\u201D.");
        help.setPadding(0, dp(8), 0, 0);
        ctl.addView(help);

        dlg.setContentView(Ui.safe(page));
        dlg.setOnDismissListener(d -> hub.screenClosed());
        dlg.show();
        refresh();
    }

    void close() {
        if (dlg != null) { try { dlg.dismiss(); } catch (Exception ignored) { } }
        dlg = null;
    }

    private void sendInstruction() {
        String t = instruction.getText().toString().trim();
        if (t.isEmpty()) return;
        instruction.setText("");
        hub.instruct(t, "button");
    }

    // ---------- D-pad: keeps moving while held ----------

    private View dpad() {
        LinearLayout pad = new LinearLayout(a);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setGravity(Gravity.CENTER_HORIZONTAL);
        Button f = holdButton("\u25B2", WorldCommands.FORWARD);
        Button l = holdButton("\u25C0", WorldCommands.LEFT);
        Button r = holdButton("\u25B6", WorldCommands.RIGHT);
        Button b = holdButton("\u25BC", WorldCommands.BACK);
        pad.addView(f, sq());
        LinearLayout mid = new LinearLayout(a);
        mid.addView(l, sq());
        View gap = new View(a);
        mid.addView(gap, sq());
        mid.addView(r, sq());
        pad.addView(mid);
        pad.addView(b, sq());
        reg("move", f, l, r, b);
        return pad;
    }

    private LinearLayout.LayoutParams sq() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(54), dp(46));
        p.setMargins(dp(2), dp(2), dp(2), dp(2));
        return p;
    }

    @SuppressLint("ClickableViewAccessibility")
    private Button holdButton(String label, String dir) {
        Button b = Ui.pill(a, label, 0xFF2D7FF9);
        b.setContentDescription("Move " + dir);
        Runnable[] repeat = new Runnable[1];
        boolean[] held = new boolean[1];
        repeat[0] = () -> {
            hub.move(dir, 1, "button");
            main.postDelayed(repeat[0], 350);
        };
        b.setOnTouchListener((v, e) -> {
            if (!v.isEnabled()) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    held[0] = hub.hold(dir, true);              // Seed-World: key down until release
                    if (!held[0]) main.post(repeat[0]);         // Preview: a step every 350 ms while held
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    main.removeCallbacks(repeat[0]);
                    if (held[0]) hub.hold(dir, false);
                    held[0] = false;
                    return true;
                default: return true;
            }
        });
        return b;
    }

    // ---------- Touch layer: look, or draw a path ----------

    private final class PathLayer extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path drawn = new Path();
        private final List<double[]> points = new ArrayList<>();
        private float lx, ly;

        PathLayer(Activity c) {
            super(c);
            paint.setColor(0xFFFFD60A);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(4));
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!hub.canUse("look")) return false;
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lx = x; ly = y;
                    if (pathMode) { drawn.reset(); drawn.moveTo(x, y); points.clear(); add(x, y); invalidate(); }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (pathMode) { drawn.lineTo(x, y); add(x, y); invalidate(); }
                    else {
                        double dYaw = (x - lx) / Math.max(1, getWidth()) * 120.0;
                        double dPitch = -(y - ly) / Math.max(1, getHeight()) * 60.0;
                        if (Math.abs(dYaw) > 1.5 || Math.abs(dPitch) > 1.5) { hub.look(dYaw, dPitch, "drag"); lx = x; ly = y; }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (pathMode && points.size() >= 2) {
                        List<double[]> copy = new ArrayList<>(points);
                        hub.guide("", copy, "button");
                        postDelayed(() -> { drawn.reset(); invalidate(); }, 900);
                    }
                    return true;
                default: return true;
            }
        }

        private void add(float x, float y) {
            if (points.size() >= 64) points.remove(points.size() / 2);   // keep the shape, drop middle points
            points.add(new double[]{x / Math.max(1f, getWidth()), y / Math.max(1f, getHeight())});
        }

        @Override protected void onDraw(Canvas c) { c.drawPath(drawn, paint); }
    }

    private void setPathMode(boolean on) {
        pathMode = on;
        pathBtn.setText(on ? "Path: on (drag an object)" : "Path: off");
        tint(pathBtn, on ? 0xFFFF9F0A : 0xFF374151);
    }

    // ---------- Updates from WorldHub (any thread) ----------

    void frame(Bitmap b) {
        main.post(() -> { if (frameView != null && b != null && !b.isRecycled()) frameView.setImageBitmap(b); });
    }

    void status(String s) { main.post(() -> { if (statusLine != null) statusLine.setText(s); }); }

    /** 4.4.29: the paid session's running time and cost; hidden when empty. */
    void cost(String s) {
        main.post(() -> {
            if (costLine == null) return;
            costLine.setText(s == null ? "" : "\uD83D\uDCB2 " + s);
            costLine.setVisibility(s == null || s.isEmpty() ? View.GONE : View.VISIBLE);
        });
    }

    void seen(String s) { main.post(() -> { if (seenLine != null) seenLine.setText(s == null || s.isEmpty() ? "" : "CallVars sees: " + s); }); }

    void imagePicked(boolean picked) { main.post(() -> { if (imageBtn != null) imageBtn.setText(picked ? "Picture \u2713" : "Pick picture"); }); }

    /** Puts the provider's own view (Seed-World's video) on the stage, or back to Preview frames. */
    void attachProviderView(View v) {
        main.post(() -> {
            if (stage == null) return;
            if (seedView != null && seedView != v) { stage.removeView(seedView); seedView = null; }
            if (v != null && v.getParent() == null) {
                stage.addView(v, 1, new FrameLayout.LayoutParams(-1, -1));   // under the touch layer
                seedView = v;
            }
            frameView.setVisibility(v == null ? View.VISIBLE : View.GONE);
        });
    }

    /** Enables / disables every button from WorldAccess and shows why. */
    void refresh() {
        main.post(() -> {
            if (dlg == null) return;
            WorldAccess acc = hub.access();
            providerLine.setText(acc.ready ? (WorldAccess.FAL.equals(acc.provider) ? "Abot World (fal)" : WorldAccess.SEED.equals(acc.provider) ? "Seed-World 1.0" : "Preview (offline)")
                    : WorldAccess.FAL.equals(acc.choice) ? "Abot World (no fal key yet)" : "Seed-World (no access yet)");
            if (!acc.ready) statusLine.setText(acc.status);
            else if (!hub.running() && !hub.creating()) statusLine.setText(acc.status + ". Describe a world or pick a picture, then Create world.");
            String why = "";
            for (Map.Entry<String, List<View>> e : buttons.entrySet()) {
                String r = acc.disabledReason(e.getKey(), hub.running(), hub.creating(), hub.hasWorld());
                for (View v : e.getValue()) { v.setEnabled(r.isEmpty()); v.setAlpha(r.isEmpty() ? 1f : 0.4f); }
                if (!r.isEmpty() && why.isEmpty()) why = r;
            }
            prompt.setEnabled(acc.ready && !hub.creating());
            instruction.setEnabled(acc.disabledReason("instruct", hub.running(), hub.creating()).isEmpty());
            reasonLine.setText(why.isEmpty() ? "" : "\u26A0 " + why + (acc.ready ? "" : ". Tap \u2699 for Settings > World."));
            reasonLine.setVisibility(why.isEmpty() ? View.GONE : View.VISIBLE);
            boolean fp = hub.firstPerson();
            tint(firstBtn, fp ? 0xFF2D7FF9 : 0xFF374151);
            tint(thirdBtn, fp ? 0xFF374151 : 0xFF2D7FF9);
            if (!pathBtn.isEnabled() && pathMode) setPathMode(false);
        });
    }

    // ---------- Small helpers ----------

    private void reg(String key, View... vs) {
        List<View> l = buttons.get(key);
        if (l == null) { l = new ArrayList<>(); buttons.put(key, l); }
        for (View v : vs) l.add(v);
    }

    private LinearLayout row(View... vs) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        for (View v : vs) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.setMargins(0, dp(3), dp(6), dp(3));
            r.addView(v, p);
        }
        return r;
    }

    private TextView small(int color) {
        TextView t = new TextView(a);
        t.setTextColor(color);
        t.setTextSize(13);
        return t;
    }

    private EditText edit(String hint, String value) {
        EditText e = new EditText(a);
        e.setHint(hint);
        e.setText(value == null ? "" : value);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(0xFF6B7280);
        e.setTextSize(15);
        e.setLayoutParams(new ViewGroup.LayoutParams(-1, -2));
        return e;
    }

    private static void tint(View v, int color) {
        if (v.getBackground() instanceof android.graphics.drawable.GradientDrawable)
            ((android.graphics.drawable.GradientDrawable) v.getBackground()).setColor(color);
    }

    private int dp(int v) { return Ui.dp(a, v); }
}
