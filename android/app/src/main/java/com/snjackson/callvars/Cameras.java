package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.Presentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.text.InputType;
import android.view.Display;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.snjackson.callvars.Tools.bool;
import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.num;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * 3.8 Security cameras: the Cameras page (live grid, full screen, show on a TV), adding RTSP / ONVIF / Wyze
 * cameras, the Ring entry (opens the Ring app; Ring offers no way for outside apps to pull its video), per-camera
 * AI watch, and the voice tools: show me the camera, what's happening on it, watch it for something, stop watching.
 */
@OptIn(markerClass = UnstableApi.class)
final class Cameras {
    static final String RING_PACKAGE = "com.ringapp";

    static final String WYZE_HELP = "Wyze cameras can reach this app in two ways.\n\n"
            + "1. The camera's own RTSP stream. In 2026 Wyze added RTSP to the regular firmware of the Wyze Cam v3 and Wyze Cam "
            + "Pan v3 (v3 firmware 4.36.16 or newer, Pan v3 4.50.16 or newer; Wyze rolled it out gradually and paused it at "
            + "times, and it needs a current Wyze app). If your camera has it, look for RTSP in the camera's Advanced Settings "
            + "in the Wyze app, turn it on, set a user name and password, and copy the rtsp:// address it shows into this app. "
            + "Other models (for example the Cam v4, Cam OG, doorbells and battery cameras) didn't have it when this was "
            + "written, and the old separate RTSP firmware for the Cam v2 and Pan v1 was taken down by Wyze. Check Wyze's "
            + "firmware release notes for your model.\n\n"
            + "2. Wyze bridge (docker-wyze-bridge). A free, unofficial open-source program, not made or supported by Wyze, that "
            + "you run in Docker on a computer that stays on at home (Windows, Mac, Linux, a Raspberry Pi) or as a Home "
            + "Assistant add-on. It signs in to your Wyze account (it needs an API key and ID that you create on Wyze's "
            + "support site) and shares each camera on your home network at rtsp://<computer>:8554/<camera-name>, using the "
            + "camera's name from the Wyze app in lower case with dashes for spaces. It works with most Wyze cameras but not "
            + "all of them; its README lists which. Don't forward its ports to the internet.\n\n"
            + "Either way, the phone needs to be on the same home network (or a VPN to it).\n\n"
            + "3. Sign in to Wyze (new in 3.9, optional): on the Wyze cameras page, with your Wyze email and password plus an API "
            + "Key ID and API Key you create at developer-api-console.wyze.com, he lists all your Wyze cameras (online or not) "
            + "and their latest motion and person events with snapshots and clips, and can describe them. Live video still comes "
            + "through RTSP or a bridge; otherwise Watch live opens the Wyze app.";

    static final String RING_HELP = "Ring doesn't offer a public way for other apps to show its cameras, and this app doesn't use "
            + "unofficial workarounds, which go against Ring's terms and can put your account at risk. So your Ring cameras stay in "
            + "the Ring app: the Ring button (or saying \"open Ring\") opens it, or its Google Play page if it isn't installed. "
            + "Live view in this app, \"what's happening\" and AI watch can't see Ring cameras.";

    static final String HELP = "Security cameras: three dots, Security cameras (or Settings, Security cameras). Add a camera "
            + "with its RTSP address, find ONVIF cameras on your Wi-Fi, or use the Wyze preset. Tap a camera for full screen, "
            + "where you can ask what's happening, show it on a TV, or turn on AI watch. AI watch sends a picture to your AI "
            + "service every few seconds and tells you about people, packages, fire or smoke, vehicles, or anything you describe; "
            + "it uses paid AI calls, runs only while the app is open, and the red bar or the notification stops it. Ring cameras "
            + "open in the Ring app, because Ring doesn't let other apps show its video.";

    private static final String LOOK_PROMPT = "You are looking at one frame from a home security camera for its owner. Say what's "
            + "happening plainly in one to three short spoken sentences: people (never guess who they are), vehicles, packages, "
            + "animals, open doors, fire or smoke, anything unusual. If nothing is going on, say so briefly. Answer the question if "
            + "one is asked.";

    private final Activity a;
    private final Features.Host host;
    private final AppConnector apps;
    final CameraStore store;
    final CameraWatch watch;
    /** 3.9: the Wyze page (account sign-in, cameras, events, Watch live). */
    final Wyze wyze;
    private Dialog pageDialog;
    private final List<ExoPlayer> tilePlayers = new ArrayList<>();
    private volatile CameraStore.Cam viewerCam;
    private volatile TextureView viewerTexture;
    private Presentation tv;
    private ExoPlayer tvPlayer;

    Cameras(Activity a, Features.Host host, AppConnector apps) {
        this.a = a;
        this.host = host;
        this.apps = apps;
        store = new CameraStore(a, host.prefs());
        watch = new CameraWatch(a, host, store);
        wyze = new Wyze(a, host, this, apps);
    }

    // ---------- The Cameras page ----------

    void page() {
        closePage();
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Security cameras", d);
        pageDialog = d[0];
        pageDialog.setOnDismissListener(x -> releaseTiles());
        Ui.note(form, "Cameras on your home network (RTSP or ONVIF), Wyze through RTSP or a Wyze bridge, and Ring through the Ring "
                + "app. Tap a camera for full screen; hold it to edit. User names and passwords are stored encrypted on this phone "
                + "and are never in backups.");
        // 3.9: Wyze is its own big tile, so it's easy to find.
        android.widget.Button wyzeTile = Ui.pill(a, "Wyze cameras  \u203A", 0xFF1BB76E, v -> wyze.page());
        wyzeTile.setTextSize(17);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-1, Ui.dp(a, 56));
        wl.setMargins(0, Ui.dp(a, 10), 0, Ui.dp(a, 4));
        form.addView(wyzeTile, wl);
        Ui.note(form, "Sign in to Wyze to see all your Wyze cameras and their events, and watch them live through RTSP, a Wyze "
                + "bridge, or the Wyze app.");
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "+ Add camera", 0xFF2D7FF9, v -> edit(null, CameraStore.KIND_RTSP, "", "")),
                Ui.pill(a, "Find on Wi-Fi", 0xFF2D7FF9, v -> discover())));
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Ring", 0xFF1C9AD6, v -> ring()),
                Ui.pill(a, "Help", 0xFF8E8E93, v -> info("Security cameras", HELP))));
        if (watch.any()) {
            Ui.note(form, "AI watching: " + String.join("; ", watch.names()));
            form.addView(Ui.buttonRow(a, Ui.pill(a, "Stop all AI watching", 0xFFFF3B30, v -> { watch.stopAll(); page(); })));
        }
        List<CameraStore.Cam> cams = store.all();
        if (cams.isEmpty()) {
            Ui.note(form, "\nNo cameras yet. Tap Wyze cameras, + Add camera, or Find on Wi-Fi.");
        }
        LinearLayout row = null;
        for (int i = 0; i < cams.size(); i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(a);
                row.setOrientation(LinearLayout.HORIZONTAL);
                form.addView(row, new LinearLayout.LayoutParams(-1, Ui.dp(a, 128)));
            }
            View tile = tile(cams.get(i), i < 4);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
            lp.setMargins(Ui.dp(a, 3), Ui.dp(a, 6), Ui.dp(a, 3), 0);
            row.addView(tile, lp);
        }
        if (row != null && cams.size() % 2 == 1) row.addView(new View(a), new LinearLayout.LayoutParams(0, -1, 1f));
        Ui.header(form, "Ring");
        Ui.note(form, "Ring cameras open in the Ring app: Ring doesn't let other apps show its video.");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Open the Ring app", 0xFF1C9AD6, v -> openRing())));
    }

    private void closePage() {
        if (pageDialog != null && pageDialog.isShowing()) pageDialog.dismiss();
        pageDialog = null;
        releaseTiles();
    }

    private void releaseTiles() {
        for (ExoPlayer p : tilePlayers) p.release();
        tilePlayers.clear();
    }

    private View tile(CameraStore.Cam cam, boolean live) {
        FrameLayout f = new FrameLayout(a);
        f.setBackgroundColor(Color.BLACK);
        TextView label = new TextView(a);
        label.setText((watch.watching(cam.id) ? "● " : "") + cam.name);
        label.setTextColor(Color.WHITE);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setShadowLayer(4, 0, 0, Color.BLACK);
        label.setPadding(Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 8), Ui.dp(a, 4));
        TextView state = new TextView(a);
        state.setTextColor(0xFFDDDDDD);
        state.setTextSize(11);
        state.setGravity(Gravity.CENTER);
        state.setPadding(Ui.dp(a, 6), 0, Ui.dp(a, 6), 0);
        if (live) {
            TextureView tvw = new TextureView(a);
            f.addView(tvw, new FrameLayout.LayoutParams(-1, -1));
            state.setText("Connecting…");
            ExoPlayer p = FrameGrabber.livePlayer(a);
            tilePlayers.add(p);
            p.setVideoTextureView(tvw);
            p.addListener(new Player.Listener() {
                @Override public void onVideoSizeChanged(@NonNull VideoSize s) {
                    state.setText("");
                    tvw.post(() -> fit(tvw, s.width, s.height, true));
                }
                @Override public void onRenderedFirstFrame() { state.setText(""); }
                @Override public void onPlayerError(@NonNull PlaybackException e) { state.setText("⚠ " + FrameGrabber.describe(e)); }
            });
            p.setMediaSource(FrameGrabber.source(store.playUri(cam), cam.tcp));
            p.prepare();
            p.setPlayWhenReady(true);
        } else {
            state.setText("Tap to view");
        }
        f.addView(state, new FrameLayout.LayoutParams(-1, -1));
        f.addView(label, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START));
        f.setOnClickListener(v -> viewer(cam));
        f.setOnLongClickListener(v -> { options(cam); return true; });
        return f;
    }

    private void options(CameraStore.Cam cam) {
        String[] items = {"Full screen", "Edit", (watch.watching(cam.id) ? "Stop AI watch" : "AI watch…"), "Delete"};
        new AlertDialog.Builder(a).setTitle(cam.name).setItems(items, (d, w) -> {
            switch (w) {
                case 0: viewer(cam); break;
                case 1: edit(cam, cam.kind, cam.url, cam.name); break;
                case 2: if (watch.watching(cam.id)) { watch.stop(cam.id, true); page(); } else watchDialog(cam, null, 0); break;
                default:
                    new AlertDialog.Builder(a).setTitle("Delete " + cam.name + "?")
                            .setMessage("Removes the camera and its saved password from this phone.")
                            .setPositiveButton("Delete", (x, y) -> { watch.stop(cam.id, false); store.remove(cam); page(); })
                            .setNegativeButton("Cancel", null).show();
            }
        }).show();
    }

    /** Centers the video in the view without stretching: crop fills the view, otherwise it fits inside. */
    static void fit(TextureView tv, int vw, int vh, boolean crop) {
        int w = tv.getWidth(), h = tv.getHeight();
        if (w == 0 || h == 0 || vw <= 0 || vh <= 0) return;
        float viewRatio = (float) w / h, videoRatio = (float) vw / vh;
        float sx = 1f, sy = 1f;
        if (crop ? videoRatio > viewRatio : videoRatio < viewRatio) sx = videoRatio / viewRatio;
        else sy = viewRatio / videoRatio;
        Matrix m = new Matrix();
        m.setScale(sx, sy, w / 2f, h / 2f);
        tv.setTransform(m);
    }

    // ---------- Adding and editing ----------

    /** Add (cam == null) or edit an RTSP camera. kind sets the label; url and name prefill the form. */
    void edit(CameraStore.Cam existing, String kind, String url, String name) {
        LinearLayout form = new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0);
        EditText nameF = Ui.field(form, "Name (what you'll call it, like Front door)", name == null || name.isEmpty() ? "" : name, false);
        EditText urlF = Ui.field(form, "RTSP address (rtsp://camera-ip:554/...)", url == null || url.isEmpty() ? "rtsp://" : url, false);
        urlF.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText userF = Ui.field(form, "User name (if the camera has one)", existing == null ? "" : store.user(existing), false);
        EditText passF = Ui.field(form, "Password", existing == null ? "" : store.pass(existing), true);
        CheckBox tcp = new CheckBox(a);
        tcp.setText("Use TCP (try this if the picture stays black or freezes)");
        tcp.setChecked(existing != null && existing.tcp || CameraStore.KIND_WYZE_BRIDGE.equals(kind));
        form.addView(tcp);
        Ui.note(form, "Tip: your camera maker's app or manual lists the RTSP address; many cameras use port 554.");
        ScrollView sv = new ScrollView(a);
        sv.addView(form);
        AlertDialog d = new AlertDialog.Builder(a).setTitle(existing == null ? "Add a camera" : "Edit " + existing.name).setView(sv)
                .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String n = nameF.getText().toString().trim(), u = urlF.getText().toString().trim();
            if (n.isEmpty()) { nameF.setError("Give it a name"); return; }
            if (!CameraStore.validUrl(u)) { urlF.setError("Starts with rtsp:// or rtsps://"); return; }
            CameraStore.Cam cam = existing != null ? existing : new CameraStore.Cam();
            cam.name = n;
            cam.url = u;
            cam.kind = kind == null ? CameraStore.KIND_RTSP : kind;
            cam.tcp = tcp.isChecked();
            store.put(cam, userF.getText().toString(), passF.getText().toString());
            d.dismiss();
            boolean wasWatching = watch.watching(cam.id);
            if (wasWatching) watch.start(cam);
            page();
        }));
        d.show();
    }

    private void discover() {
        Toast.makeText(a, "Looking for ONVIF cameras on this Wi-Fi…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            List<Onvif.Found> found;
            String err = null;
            try {
                found = Onvif.discover(a, 4000);
            } catch (Exception e) {
                found = new ArrayList<>();
                err = e.getMessage();
            }
            List<Onvif.Found> list = found;
            String error = err;
            a.runOnUiThread(() -> {
                if (list.isEmpty()) {
                    info("No ONVIF cameras found", (error == null ? "" : "(" + error + ")\n\n")
                            + "Make sure the phone is on the same Wi-Fi as the cameras and ONVIF is turned on in each camera's own app "
                            + "or web page. Some cameras only offer RTSP: add those with + Add camera. Wyze and Ring cameras don't "
                            + "use ONVIF.");
                    return;
                }
                String[] names = new String[list.size()];
                for (int i = 0; i < names.length; i++) names[i] = list.get(i).toString();
                new AlertDialog.Builder(a).setTitle("Cameras found").setItems(names, (d, w) -> onvifLogin(list.get(w)))
                        .setNegativeButton("Cancel", null).show();
            });
        }, "onvif-discovery").start();
    }

    private void onvifLogin(Onvif.Found f) {
        LinearLayout form = new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0);
        EditText nameF = Ui.field(form, "Name", f.name, false);
        EditText userF = Ui.field(form, "Camera user name", "admin", false);
        EditText passF = Ui.field(form, "Camera password", "", true);
        Ui.note(form, "The app asks the camera for its video address. The password stays encrypted on this phone.");
        new AlertDialog.Builder(a).setTitle(f.host).setView(form)
                .setPositiveButton("Connect", (d, w) -> {
                    String name = nameF.getText().toString().trim(), user = userF.getText().toString().trim(), pass = passF.getText().toString();
                    host.status("Asking " + f.host + " for its video address…");
                    new Thread(() -> {
                        try {
                            String uri = Onvif.streamUri(f.xaddr, user, pass);
                            CameraStore.Cam cam = new CameraStore.Cam();
                            cam.name = name.isEmpty() ? f.name : name;
                            cam.url = uri;
                            cam.kind = CameraStore.KIND_ONVIF;
                            store.put(cam, user, pass);
                            a.runOnUiThread(() -> { host.status("Added " + cam.name); page(); });
                        } catch (Exception e) {
                            a.runOnUiThread(() -> new AlertDialog.Builder(a).setTitle("Couldn't get the address")
                                    .setMessage(e.getMessage() + "\n\nYou can type its RTSP address yourself.")
                                    .setPositiveButton("Enter address", (x, y) -> edit(null, CameraStore.KIND_ONVIF,
                                            "rtsp://" + f.host + ":554/", name))
                                    .setNegativeButton("Cancel", null).show());
                        }
                    }, "onvif-stream").start();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void wyze() {
        String[] items = {"Through a Wyze bridge on my computer", "The camera's own RTSP (Cam v3 / Pan v3)", "How does this work?"};
        new AlertDialog.Builder(a).setTitle("Add a Wyze camera").setItems(items, (d, w) -> {
            if (w == 0) wyzeBridge();
            else if (w == 1) edit(null, CameraStore.KIND_WYZE, "rtsp://", "");
            else info("Wyze cameras", WYZE_HELP);
        }).show();
    }

    private void wyzeBridge() {
        LinearLayout form = new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0);
        EditText bridge = Ui.field(form, "Bridge address (the computer's IP, like 192.168.1.20; port 8554 if you leave it off)",
                host.prefs().getString("wyze_bridge_host", ""), false);
        EditText cam = Ui.field(form, "Camera name, exactly as in the Wyze app", "", false);
        EditText user = Ui.field(form, "Stream user (only if you set STREAM_AUTH on the bridge)", "", false);
        EditText pass = Ui.field(form, "Stream password", "", true);
        TextView preview = Ui.note(form, "");
        Runnable update = () -> preview.setText("Address: " + CameraStore.wyzeBridgeUrl(bridge.getText().toString(), cam.getText().toString()));
        android.text.TextWatcher tw = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int af) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { update.run(); }
            @Override public void afterTextChanged(android.text.Editable s) {}
        };
        bridge.addTextChangedListener(tw);
        cam.addTextChangedListener(tw);
        update.run();
        Ui.note(form, "docker-wyze-bridge is an unofficial, free program you run at home; tap Help for setup.");
        ScrollView sv = new ScrollView(a);
        sv.addView(form);
        AlertDialog d = new AlertDialog.Builder(a).setTitle("Wyze bridge").setView(sv)
                .setPositiveButton("Add", null).setNeutralButton("Help", null).setNegativeButton("Cancel", null).create();
        d.setOnShowListener(x -> {
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> info("Wyze cameras", WYZE_HELP));
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String b = bridge.getText().toString().trim(), n = cam.getText().toString().trim();
                if (b.isEmpty()) { bridge.setError("The computer running the bridge"); return; }
                if (n.isEmpty()) { cam.setError("The camera's name in the Wyze app"); return; }
                host.prefs().edit().putString("wyze_bridge_host", b).apply();
                CameraStore.Cam c = new CameraStore.Cam();
                c.name = n;
                c.url = CameraStore.wyzeBridgeUrl(b, n);
                c.kind = CameraStore.KIND_WYZE_BRIDGE;
                c.tcp = true;
                store.put(c, user.getText().toString(), pass.getText().toString());
                d.dismiss();
                page();
            });
        });
        d.show();
    }

    private void ring() {
        new AlertDialog.Builder(a).setTitle("Ring").setMessage(RING_HELP)
                .setPositiveButton("Open the Ring app", (d, w) -> openRing())
                .setNegativeButton("Close", null).show();
    }

    /** Opens the Ring app, or its Google Play page when it isn't installed. */
    String openRing() {
        Intent i = a.getPackageManager().getLaunchIntentForPackage(RING_PACKAGE);
        if (i != null) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.runOnUiThread(() -> a.startActivity(i));
            return "Opened the Ring app.";
        }
        apps.playStore(RING_PACKAGE, true);
        return "The Ring app isn't installed, so Google Play is open on its page.";
    }

    private void info(String title, String text) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(14);
        t.setTextColor(0xFF222222);
        t.setPadding(Ui.dp(a, 22), Ui.dp(a, 10), Ui.dp(a, 22), Ui.dp(a, 10));
        ScrollView sv = new ScrollView(a);
        sv.addView(t);
        new AlertDialog.Builder(a).setTitle(title).setView(sv).setPositiveButton("OK", null).show();
    }

    // ---------- Full screen ----------

    void viewer(CameraStore.Cam cam) {
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout root = new FrameLayout(a);
        root.setBackgroundColor(Color.BLACK);
        TextureView tvw = new TextureView(a);
        root.addView(tvw, new FrameLayout.LayoutParams(-1, -1));
        TextView title = new TextView(a);
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setShadowLayer(4, 0, 0, Color.BLACK);
        title.setPadding(Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 16), 0);
        title.setText(cam.name + (watch.watching(cam.id) ? "  ● AI watching" : ""));
        root.addView(title, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        TextView state = new TextView(a);
        state.setTextColor(0xFFDDDDDD);
        state.setGravity(Gravity.CENTER);
        state.setText("Connecting to " + cam.name + "…");
        root.addView(state, new FrameLayout.LayoutParams(-1, -1));

        ExoPlayer p = FrameGrabber.livePlayer(a);
        int[] size = new int[2];
        p.setVideoTextureView(tvw);
        p.addListener(new Player.Listener() {
            @Override public void onVideoSizeChanged(@NonNull VideoSize s) {
                size[0] = s.width;
                size[1] = s.height;
                tvw.post(() -> fit(tvw, s.width, s.height, false));
            }
            @Override public void onRenderedFirstFrame() { state.setText(""); }
            @Override public void onPlayerError(@NonNull PlaybackException e) {
                state.setText("⚠ " + FrameGrabber.describe(e) + "\n\nCheck the address in Edit, or try Use TCP.");
            }
        });
        tvw.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fit(tvw, size[0], size[1], false));
        p.setMediaSource(FrameGrabber.source(store.playUri(cam), cam.tcp));
        p.prepare();
        p.setPlayWhenReady(true);

        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10), Ui.dp(a, 14));
        Button close = Ui.pill(a, "Close", 0xCC333333, v -> d.dismiss());
        Button ask = Ui.pill(a, "What's happening?", 0xFF2D7FF9, v -> askAbout(cam, tvw.getBitmap()));
        Button watchB = Ui.pill(a, watch.watching(cam.id) ? "Stop AI watch" : "AI watch…", 0xFFFF9500);
        watchB.setOnClickListener(v -> {
            if (watch.watching(cam.id)) {
                watch.stop(cam.id, true);
                watchB.setText("AI watch…");
                title.setText(cam.name);
            } else {
                watchDialog(cam, null, 0);
            }
        });
        Button sound = Ui.pill(a, "Sound on", 0xCC333333);
        sound.setOnClickListener(v -> {
            boolean on = p.getVolume() > 0f;
            p.setVolume(on ? 0f : 1f);
            sound.setText(on ? "Sound on" : "Mute");
        });
        Button tvB = Ui.pill(a, "Show on TV", 0xCC333333, v -> showOnTv(cam));
        Button editB = Ui.pill(a, "Edit", 0xCC333333, v -> { d.dismiss(); edit(cam, cam.kind, cam.url, cam.name); });
        for (Button b : new Button[]{close, ask, watchB, sound, tvB, editB}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(a, 40));
            lp.setMargins(0, 0, Ui.dp(a, 8), 0);
            bar.addView(b, lp);
        }
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.addView(bar);
        root.addView(hs, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        d.setContentView(Ui.safe(root));
        d.setOnDismissListener(x -> {
            p.release();
            if (viewerCam == cam) { viewerCam = null; viewerTexture = null; }
        });
        if (d.getWindow() != null) d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        viewerCam = cam;
        viewerTexture = tvw;
        d.show();
    }

    private void askAbout(CameraStore.Cam cam, Bitmap frame) {
        if (!host.ai().configured()) { Toast.makeText(a, "Add an AI key in Settings so he can see", Toast.LENGTH_LONG).show(); return; }
        if (frame == null) { Toast.makeText(a, "No picture yet", Toast.LENGTH_SHORT).show(); return; }
        host.status("Looking at " + cam.name + "…");
        new Thread(() -> {
            try {
                String r = host.ai().vision(LOOK_PROMPT, ScreenShare.dataUrl(frame, 80), "What's happening on the " + cam.name + " camera?", "high");
                host.announce(r, false);
                a.runOnUiThread(() -> info(cam.name, r));
            } catch (Exception e) {
                a.runOnUiThread(() -> Toast.makeText(a, "AI error: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "camera-look").start();
    }

    // ---------- Show on a TV (the 3.6 external display support) ----------

    void showOnTv(CameraStore.Cam cam) {
        DisplayManager dm = (DisplayManager) a.getSystemService(Context.DISPLAY_SERVICE);
        Display[] displays = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (displays.length == 0) {
            new AlertDialog.Builder(a).setTitle("Show on a TV")
                    .setMessage("No TV or monitor is connected. Plug in HDMI / USB-C, connect a Miracast screen, or cast your whole "
                            + "screen to a Chromecast (then open the camera full screen).")
                    .setPositiveButton("Cast screen", (d, w) -> {
                        try { a.startActivity(new Intent("android.settings.CAST_SETTINGS")); }
                        catch (Exception e) { Toast.makeText(a, "Use Quick Settings > Screen cast", Toast.LENGTH_LONG).show(); }
                    })
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        stopTv();
        Display display = displays[0];
        tv = new Presentation(a, display) {
            @Override protected void onCreate(Bundle saved) {
                super.onCreate(saved);
                Display.Mode m = Projection.best(getDisplay());
                if (m != null && getWindow() != null) {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.preferredDisplayModeId = m.getModeId();
                    getWindow().setAttributes(lp);
                    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
                FrameLayout root = new FrameLayout(getContext());
                root.setBackgroundColor(Color.BLACK);
                TextureView t = new TextureView(getContext());
                root.addView(t, new FrameLayout.LayoutParams(-1, -1));
                setContentView(root);
                tvPlayer = FrameGrabber.livePlayer(a);
                tvPlayer.setVideoTextureView(t);
                int[] size = new int[2];
                tvPlayer.addListener(new Player.Listener() {
                    @Override public void onVideoSizeChanged(@NonNull VideoSize s) {
                        size[0] = s.width;
                        size[1] = s.height;
                        t.post(() -> fit(t, s.width, s.height, false));
                    }
                });
                t.addOnLayoutChangeListener((v, l, tp, r, b, ol, ot, or, ob) -> fit(t, size[0], size[1], false));
                tvPlayer.setMediaSource(FrameGrabber.source(store.playUri(cam), cam.tcp));
                tvPlayer.prepare();
                tvPlayer.setPlayWhenReady(true);
            }
        };
        tv.setOnDismissListener(x -> {
            if (tvPlayer != null) { tvPlayer.release(); tvPlayer = null; }
            host.banner("camera_tv", null, null);
        });
        try {
            tv.show();
            host.banner("camera_tv", "📺 " + cam.name + " on " + display.getName(), this::stopTv);
        } catch (WindowManager.InvalidDisplayException e) {
            tv = null;
            Toast.makeText(a, "That display went away", Toast.LENGTH_LONG).show();
        }
    }

    void stopTv() {
        if (tv != null) { tv.dismiss(); tv = null; }
        host.banner("camera_tv", null, null);
    }

    // ---------- AI watch ----------

    /** Watch settings and the cost notice; watching starts only when the user taps Start. */
    void watchDialog(CameraStore.Cam cam, String forWhat, int everySec) {
        if (!host.ai().configured()) { Toast.makeText(a, "Add an AI key in Settings first: AI watch uses your AI service", Toast.LENGTH_LONG).show(); return; }
        LinearLayout form = new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0);
        EditText what = Ui.field(form, "Watch for (leave empty for people, packages, fire or smoke, and vehicles)",
                forWhat != null && !forWhat.trim().isEmpty() ? forWhat.trim() : cam.watchFor, false);
        what.setSingleLine(false);
        EditText every = Ui.field(form, "Check every (seconds)", String.valueOf(everySec > 0 ? everySec : cam.intervalSec), false);
        every.setInputType(InputType.TYPE_CLASS_NUMBER);
        CheckBox changes = new CheckBox(a);
        changes.setText("Only ask the AI when the picture changes (saves calls)");
        changes.setChecked(cam.changesOnly);
        form.addView(changes);
        TextView cost = Ui.note(form, "");
        Runnable update = () -> {
            int s = parse(every.getText().toString(), cam.intervalSec);
            cost.setText("\nThis sends a picture from " + cam.name + " to your AI service (" + host.ai().model + ") up to every "
                    + s + " seconds: as many as " + CameraWatch.callsPerHour(s) + " AI calls an hour, about "
                    + CameraWatch.callsPerHour(s) * 24 + " a day if left on, billed to your AI account. 'Only when the picture "
                    + "changes' usually cuts that a lot, but a busy scene can still use the full amount.\n\nIt runs only while this "
                    + "app is open (the screen stays on), pauses when you leave the app, and the red bar or the notification stops "
                    + "it. It can miss things: it's a helper, not an alarm system.");
        };
        every.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int af) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { update.run(); }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        update.run();
        ScrollView sv = new ScrollView(a);
        sv.addView(form);
        new AlertDialog.Builder(a).setTitle("AI watch: " + cam.name).setView(sv)
                .setPositiveButton("Start watching (uses AI calls)", (d, w) -> {
                    cam.watchFor = what.getText().toString().trim();
                    cam.intervalSec = Math.max(3, parse(every.getText().toString(), 10));
                    cam.changesOnly = changes.isChecked();
                    store.update(cam);
                    PermissionCenter.ensure(a, new String[]{"android.permission.POST_NOTIFICATIONS"},
                            () -> { watch.start(cam); if (pageDialog != null && pageDialog.isShowing()) page(); },
                            () -> { watch.start(cam); if (pageDialog != null && pageDialog.isShowing()) page(); });
                })
                .setNegativeButton("Cancel", null).show();
    }

    private static int parse(String s, int fallback) {
        try { return Math.max(3, Math.min(3600, Integer.parseInt(s.trim()))); } catch (Exception e) { return fallback; }
    }

    // ---------- Settings, menu and lifecycle ----------

    void settingsSection(LinearLayout form) {
        Ui.header(form, "Security cameras");
        int n = store.all().size();
        Ui.note(form, (n == 0 ? "No cameras yet. " : n + (n == 1 ? " camera. " : " cameras. "))
                + "RTSP / ONVIF cameras, Wyze (RTSP or a Wyze bridge) and Ring (opens the Ring app). AI watch asks before it "
                + "uses paid AI calls.");
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Cameras", 0xFF2D7FF9, v -> page()),
                Ui.pill(a, "Wyze", 0xFF1BB76E, v -> wyze.page()),
                Ui.pill(a, "Ring", 0xFF1C9AD6, v -> ring())));
    }

    void release() {
        watch.release();
        stopTv();
        closePage();
    }

    // ---------- AI tools ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("list_cameras", "The user's security cameras (names and kinds) and which ones AI watch is on for.", props(), (String[]) null));
        t.put(fn("show_camera", "Show a security camera full screen on the phone (\"show me the front door\"). Empty name opens the "
                        + "Cameras page. No need to ask first.",
                props("name", str("Camera name as the user said it, like front door or garage; empty for the Cameras page")), (String[]) null));
        t.put(fn("look_at_camera", "Take one picture from a security camera right now and say what's happening on it "
                        + "(\"what's happening on the driveway camera\"). One AI vision call.",
                props("name", str("Camera name"), "question", str("What the user wants to know, optional")), "name"));
        t.put(fn("watch_camera", "AI watch: check a security camera every few seconds and alert the user (spoken, buzz, notification) "
                        + "when it sees people, packages, fire or smoke, vehicles, or what they describe. Uses paid AI calls continuously: "
                        + "first tell them it checks every N seconds (default 10) and costs AI calls, get a yes, then call with "
                        + "confirmed=true; the phone then shows the cost notice and they tap Start. Runs only while the app is open.",
                props("name", str("Camera name"), "watch_for", str("What to watch for, like 'the mail truck' or 'my dog getting out'; empty "
                                + "for people, packages, fire or smoke, and vehicles"),
                        "every_seconds", num("Seconds between checks, 3 to 3600; default 10"),
                        "confirmed", bool("True only after the user agreed to the AI usage")), "name", "confirmed"));
        t.put(fn("stop_camera_watch", "Stop AI watch on one security camera, or all of them (\"stop watching\"). For Watch my "
                        + "surroundings (phone camera) use start_mode instead.",
                props("name", str("Camera name; empty to stop all")), (String[]) null));
        t.put(fn("open_ring", "Open the Ring app (or its Google Play page if it's missing). Ring doesn't let outside apps show its video, "
                        + "so this is how the user sees Ring cameras. When the user asked for it themselves, that is their yes; "
                        + "otherwise ask first.",
                props("confirmed", bool("True when the user asked for it or agreed")), "confirmed"));
        wyze.schema(t);
    }

    /** Runs a camera tool; null when the name isn't ours. Called off the main thread. */
    String run(String name, JSONObject args) throws Exception {
        switch (name) {
            case "list_cameras": return describe();
            case "show_camera": {
                String n = args.optString("name", "").trim();
                if (n.isEmpty()) { a.runOnUiThread(this::page); return "Opened the Cameras page."; }
                CameraStore.Cam cam = store.find(n);
                if (cam == null) return notFound(n);
                a.runOnUiThread(() -> viewer(cam));
                return "Showing " + cam.name + " full screen.";
            }
            case "look_at_camera": return look(args.optString("name", ""), args.optString("question", ""));
            case "watch_camera": {
                CameraStore.Cam cam = store.find(args.optString("name", ""));
                if (cam == null) return notFound(args.optString("name", ""));
                int every = args.has("every_seconds") ? Math.max(3, Math.min(3600, args.optInt("every_seconds", cam.intervalSec))) : cam.intervalSec;
                if (!host.ai().configured()) return "No AI key is set, so AI watch can't run. The user adds one in Settings.";
                if (!args.optBoolean("confirmed", false))
                    return "Not started. Tell the user: watching " + cam.name + " sends a picture to their AI service every " + every
                            + " seconds, up to about " + CameraWatch.callsPerHour(every) + " paid AI calls an hour (fewer when nothing "
                            + "changes), and only while the app is open. Get a yes, then call again with confirmed=true.";
                String forWhat = args.optString("watch_for", "");
                a.runOnUiThread(() -> watchDialog(cam, forWhat, every));
                return "The phone shows the AI watch settings and cost notice for " + cam.name + "; it starts when the user taps Start watching.";
            }
            case "stop_camera_watch": {
                String n = args.optString("name", "").trim();
                if (!watch.any()) return "No camera is being watched.";
                if (n.isEmpty()) { a.runOnUiThread(watch::stopAll); return "Stopped AI watch on all cameras."; }
                CameraStore.Cam cam = store.find(n);
                if (cam == null || !watch.watching(cam.id)) return "Not watching a camera called " + n + ". Watching: " + String.join("; ", watch.names());
                a.runOnUiThread(() -> watch.stop(cam.id, true));
                return "Stopped watching " + cam.name + ".";
            }
            case "open_ring":
                if (!args.optBoolean("confirmed", false)) return "Not opened. Ask the user first, then call again with confirmed=true.";
                return openRing() + " (Ring doesn't let other apps show its cameras, so they're watched in the Ring app.)";
            default: return wyze.run(name, args);
        }
    }

    private String describe() {
        List<CameraStore.Cam> cams = store.all();
        if (cams.isEmpty()) return "No cameras added yet. The user adds them on the Cameras page (show_camera with no name). Ring cameras "
                + "are only in the Ring app (open_ring).";
        StringBuilder sb = new StringBuilder("Cameras: ");
        for (CameraStore.Cam c : cams) sb.append(c.name).append(" (").append(c.kindLabel()).append(watch.watching(c.id) ? ", AI watching" : "").append("); ");
        sb.append("Ring cameras, if any, are only in the Ring app.");
        return sb.toString();
    }

    private String notFound(String n) {
        List<CameraStore.Cam> cams = store.all();
        if (cams.isEmpty()) return "No cameras added yet. Offer to open the Cameras page so the user can add one.";
        List<String> names = new ArrayList<>();
        for (CameraStore.Cam c : cams) names.add(c.name);
        return "No camera called " + n + ". The cameras are: " + String.join(", ", names) + ". Ask which one.";
    }

    private String look(String name, String question) throws Exception {
        CameraStore.Cam cam = store.find(name);
        if (cam == null) return notFound(name);
        if (!host.ai().configured()) return "No AI key is set, so I can't look. The user adds one in Settings.";
        Bitmap frame = null;
        String err = null;
        TextureView open = viewerTexture;
        if (viewerCam != null && viewerCam.id.equals(cam.id) && open != null) {
            AtomicReference<Bitmap> out = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            a.runOnUiThread(() -> { try { out.set(open.getBitmap()); } finally { done.countDown(); } });
            done.await(2, TimeUnit.SECONDS);
            frame = out.get();
        }
        if (frame == null) {
            FrameGrabber g = new FrameGrabber(a, store.playUri(cam), cam.tcp);
            g.start();
            try {
                frame = g.grab(1024, 15000);
                err = g.error();
            } finally {
                g.release();
            }
        }
        if (frame == null) return "Couldn't get a picture from " + cam.name + (err == null ? " (no video within 15 seconds)." : ": " + err + ".");
        String q = question == null || question.trim().isEmpty() ? "What's happening on the " + cam.name + " camera?" : question;
        return "The " + cam.name + " camera right now: " + host.ai().vision(LOOK_PROMPT, ScreenShare.dataUrl(frame, 80), q, "high");
    }

    String promptNote() {
        List<CameraStore.Cam> cams = store.all();
        StringBuilder sb = new StringBuilder(" Security cameras: show_camera, look_at_camera (one picture now), watch_camera (AI watch; "
                + "paid AI calls continuously, so say so and get a yes first), stop_camera_watch, list_cameras, and open_ring (Ring "
                + "doesn't let other apps show its video, so Ring cameras open in the Ring app). ");
        if (!cams.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (CameraStore.Cam c : cams) names.add(c.name);
            sb.append("The user's cameras: ").append(String.join(", ", names)).append(". ");
        }
        if (watch.any()) sb.append("AI watch is on for: ").append(String.join("; ", watch.names())).append(". ");
        sb.append(wyze.promptNote());
        return sb.toString();
    }

    static String help() { return HELP; }
}
