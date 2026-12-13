package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import static com.snjackson.callvars.Tools.bool;
import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * 3.9 Wyze, as its own page: sign in with the user's Wyze account and their own API key, see every camera (name, model,
 * online), its latest events with thumbnails and clips and an AI description on request, and Watch live through the
 * camera's own RTSP, a docker-wyze-bridge, or the Wyze app. Reached from the Security cameras screen, the ⋯ menu,
 * Settings, and "show my Wyze cameras".
 */
final class Wyze {
    static final String WYZE_APP = "com.hualai";
    static final String CONSOLE = "https://developer-api-console.wyze.com";

    static final String SIGN_IN_HELP = "Signing in to Wyze needs four things: your Wyze email and password, and an API Key ID and "
            + "API Key that you create yourself at developer-api-console.wyze.com (sign in there with the same Wyze account, then "
            + "Create API key). It's the same sign-in the open-source docker-wyze-bridge and wyze-sdk use. It isn't an official "
            + "Wyze app integration, so Wyze could change or block it at any time.\n\n"
            + "If it fails:\n"
            + "- Email or password not accepted: check them in the Wyze app first. If you signed up with Google or Apple, set a Wyze "
            + "password in the Wyze app (Account > Change password) and use that.\n"
            + "- API key not accepted: the key must belong to the same Wyze account as the email. Copy both the Key ID and the API "
            + "Key (the key is shown only once; create a new one if you lost it). Keys can expire; make a new one.\n"
            + "- Two-step verification: signing in with an API key normally skips the code. If Wyze still asks for one, this app "
            + "can't enter it; use the RTSP or bridge options below instead, or turn two-step verification off in the Wyze app "
            + "(not recommended).\n"
            + "- Too many requests: Wyze limits sign-ins; wait a few minutes.\n\n"
            + "Your email, the API key and the sign-in tokens are kept encrypted on this phone (Android Keystore), never in backups "
            + "or logs; the password itself isn't stored (only Wyze's scrambled form of it, to sign in again).";

    static final String RTSP_STEPS = "Turn on RTSP for a Wyze camera:\n"
            + "1. Open the Wyze app and tap the camera.\n"
            + "2. Tap the gear (Settings) > Advanced Settings > RTSP.\n"
            + "3. Turn RTSP on, set a user name and password, and tap Generate URL.\n"
            + "4. Copy the rtsp:// address and paste it in the next screen here (keep the phone on the same Wi-Fi).\n\n"
            + "Which cameras have it: Wyze added RTSP to the regular firmware of the Wyze Cam v3 (firmware 4.36.16 or newer) and "
            + "Cam Pan v3 (4.50.16 or newer) in 2026, rolled out gradually and needing a current Wyze app. If you don't see RTSP, "
            + "update the camera firmware; other models (Cam v4, Cam OG, doorbells, battery cameras) didn't have it when this was "
            + "written. No RTSP? Use a Wyze bridge, or watch in the Wyze app.";

    private final Activity a;
    private final Features.Host host;
    private final Cameras cameras;
    private final AppConnector apps;
    final WyzeApi api;
    private List<WyzeApi.Camera> cams = new ArrayList<>();
    private Dialog pageDialog;

    Wyze(Activity a, Features.Host host, Cameras cameras, AppConnector apps) {
        this.a = a;
        this.host = host;
        this.cameras = cameras;
        this.apps = apps;
        this.api = new WyzeApi(a);
    }

    static String modelName(String m) {
        if (m == null) return "Wyze camera";
        switch (m) {
            case "WYZE_CAKP2JFUS": return "Wyze Cam v3";
            case "HL_CAM4": return "Wyze Cam v4";
            case "HL_CAM3P": return "Wyze Cam v3 Pro";
            case "HL_PAN3": return "Wyze Cam Pan v3";
            case "HL_PANP": return "Wyze Cam Pan Pro";
            case "HL_PAN2": return "Wyze Cam Pan v2";
            case "WYZECP1_JEF": return "Wyze Cam Pan";
            case "WYZEC1-JZ": return "Wyze Cam v2";
            case "WYZEC1": return "Wyze Cam v1";
            case "WYZEDB3": return "Wyze Video Doorbell";
            case "GW_BE1": return "Wyze Video Doorbell Pro";
            case "HL_DB2": return "Wyze Video Doorbell v2";
            case "WVOD1": case "HL_WCO2": return "Wyze Cam Outdoor";
            case "AN_RSCW": return "Wyze Battery Cam Pro";
            case "HL_CFL2": return "Wyze Cam Floodlight v2";
            case "WYZE_CAKP2JFUS_FL": return "Wyze Cam Floodlight";
            case "GW_GC1": case "GW_GC2": return "Wyze Cam OG";
            default: return m.isEmpty() ? "Wyze camera" : m;
        }
    }

    /** The cameras that got RTSP in their regular firmware (see RTSP_STEPS). */
    static boolean rtspCapable(String model) { return "WYZE_CAKP2JFUS".equals(model) || "HL_PAN3".equals(model); }

    // ---------- The page ----------

    void page() {
        if (pageDialog != null && pageDialog.isShowing()) pageDialog.dismiss();
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Wyze cameras", d);
        pageDialog = d[0];
        boolean in = api.signedIn();
        Ui.note(form, in ? "Signed in to Wyze as " + api.email() + "." : "Sign in to see all your Wyze cameras and their latest events. "
                + "Or skip it: Watch live works with the camera's RTSP or a Wyze bridge without signing in.");
        if (in) form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Refresh", 0xFF2D7FF9, v -> page()),
                Ui.pill(a, "Sign out", 0xFF8E8E93, v -> { api.signOut(); cams = new ArrayList<>(); page(); })));
        else form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Sign in to Wyze", 0xFF34C759, v -> signIn()),
                Ui.pill(a, "Sign-in help", 0xFF8E8E93, v -> info("Signing in to Wyze", SIGN_IN_HELP))));
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Add with RTSP", 0xFF2D7FF9, v -> rtspSteps("")),
                Ui.pill(a, "Wyze bridge", 0xFF2D7FF9, v -> bridgeAddress(null)),
                Ui.pill(a, "Wyze app", 0xFF8E8E93, v -> openWyzeApp())));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Help", 0xFF8E8E93, v -> info("Wyze cameras", Cameras.WYZE_HELP))));

        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        form.addView(list);
        // Cameras already added by RTSP or bridge (they work without signing in).
        List<CameraStore.Cam> local = localWyze();
        if (!local.isEmpty()) {
            Ui.header(list, "Ready to watch live");
            for (CameraStore.Cam c : local) {
                TextView t = Ui.label(a, "\u25B6  " + c.name + "  (" + c.kindLabel() + ")", 15, 0xFF111111);
                t.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 8));
                t.setOnClickListener(v -> cameras.viewer(c));
                list.addView(t);
            }
        }
        if (!in) return;
        Ui.header(list, "Your Wyze account");
        TextView loading = Ui.note(list, "Loading your cameras...");
        new Thread(() -> {
            try {
                List<WyzeApi.Camera> found = api.cameras();
                a.runOnUiThread(() -> {
                    cams = found;
                    list.removeView(loading);
                    if (found.isEmpty()) Ui.note(list, "No cameras on this Wyze account.");
                    for (WyzeApi.Camera c : found) list.addView(row(c));
                });
            } catch (WyzeApi.WyzeError e) {
                a.runOnUiThread(() -> { loading.setText(e.getMessage() + " " + hint(e)); if ("expired".equals(e.kind)) api.signOut(); });
            } catch (Exception e) {
                a.runOnUiThread(() -> loading.setText("Couldn't load the cameras: " + e.getMessage()));
            }
        }, "wyze-list").start();
    }

    private LinearLayout row(WyzeApi.Camera c) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 6));
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView thumb = new ImageView(a);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackgroundColor(0xFF222222);
        top.addView(thumb, new LinearLayout.LayoutParams(Ui.dp(a, 112), Ui.dp(a, 64)));
        LinearLayout txt = new LinearLayout(a);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.setPadding(Ui.dp(a, 10), 0, 0, 0);
        txt.addView(Ui.label(a, c.name, 16, 0xFF111111));
        txt.addView(Ui.label(a, c.modelLabel() + " · " + (c.online ? "online" : "offline"), 12, c.online ? 0xFF2E8B57 : 0xFFB00020));
        top.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(top);
        row.addView(Ui.buttonRow(a,
                Ui.pill(a, "Watch live", 0xFF34C759, v -> watchLive(c)),
                Ui.pill(a, "Events", 0xFF2D7FF9, v -> events(c))));
        if (c.thumbnail != null && !c.thumbnail.isEmpty()) loadInto(thumb, c.thumbnail);
        return row;
    }

    private void loadInto(ImageView iv, String url) {
        new Thread(() -> {
            try {
                byte[] b = WyzeApi.download(url, 4 * 1024 * 1024);
                Bitmap bmp = BitmapFactory.decodeByteArray(b, 0, b.length);
                if (bmp != null) a.runOnUiThread(() -> iv.setImageBitmap(bmp));
            } catch (Exception ignored) { }
        }, "wyze-thumb").start();
    }

    // ---------- Sign in ----------

    void signIn() {
        LinearLayout form = new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0);
        EditText email = Ui.field(form, "Wyze email", api.email(), false);
        EditText pass = Ui.field(form, "Wyze password", "", true);
        EditText keyId = Ui.field(form, "API Key ID", "", false);
        EditText key = Ui.field(form, "API Key", "", true);
        Ui.note(form, "Get the API Key ID and API Key at developer-api-console.wyze.com (same Wyze account). Stored encrypted on "
                + "this phone only.");
        TextView err = Ui.note(form, "");
        err.setTextColor(0xFFB00020);
        ScrollView sv = new ScrollView(a);
        sv.addView(form);
        AlertDialog d = new AlertDialog.Builder(a).setTitle("Sign in to Wyze").setView(sv)
                .setPositiveButton("Sign in", null).setNeutralButton("Get an API key", null).setNegativeButton("Cancel", null).create();
        d.setOnShowListener(x -> {
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(CONSOLE))); } catch (Exception ignored) { }
            });
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String e = email.getText().toString().trim(), p = pass.getText().toString();
                String ki = keyId.getText().toString().trim(), k = key.getText().toString().trim();
                if (e.isEmpty() || p.isEmpty() || ki.isEmpty() || k.isEmpty()) { err.setText("All four are needed."); return; }
                err.setTextColor(0xFF666666);
                err.setText("Signing in...");
                new Thread(() -> {
                    try {
                        api.signIn(e, p, ki, k);
                        a.runOnUiThread(() -> { d.dismiss(); Toast.makeText(a, "Signed in to Wyze", Toast.LENGTH_SHORT).show(); page(); });
                    } catch (WyzeApi.WyzeError we) {
                        a.runOnUiThread(() -> { err.setTextColor(0xFFB00020); err.setText(we.getMessage() + " " + hint(we)); });
                    } catch (Exception ex) {
                        a.runOnUiThread(() -> { err.setTextColor(0xFFB00020); err.setText("Sign-in failed: " + ex.getMessage()); });
                    }
                }, "wyze-login").start();
            });
        });
        d.show();
    }

    static String hint(WyzeApi.WyzeError e) {
        switch (e.kind) {
            case "mfa": return "Signing in with an API key normally skips two-step verification; check that the key belongs to this account. "
                    + "This app can't enter verification codes, so you can still use RTSP, a bridge, or the Wyze app.";
            case "api_key": return "Make a new key at developer-api-console.wyze.com with the same Wyze account and copy both the Key ID and the Key.";
            case "password": return "Check the password in the Wyze app. Signed up with Google or Apple? Set a Wyze password first.";
            case "rate": return "";
            case "network": return "Check the internet connection.";
            case "expired": return "Sign in again.";
            default: return "See Sign-in help. RTSP, a bridge and the Wyze app still work.";
        }
    }

    // ---------- Watch live ----------

    private List<CameraStore.Cam> localWyze() {
        List<CameraStore.Cam> out = new ArrayList<>();
        for (CameraStore.Cam c : cameras.store.all())
            if (CameraStore.KIND_WYZE.equals(c.kind) || CameraStore.KIND_WYZE_BRIDGE.equals(c.kind)) out.add(c);
        return out;
    }

    private CameraStore.Cam localFor(String name) {
        for (CameraStore.Cam c : localWyze()) if (c.name.equalsIgnoreCase(name.trim())) return c;
        return null;
    }

    /** RTSP if the camera was set up with it, else the bridge if the user runs one, else choices (RTSP steps, bridge, Wyze app). */
    void watchLive(WyzeApi.Camera c) {
        CameraStore.Cam local = localFor(c.name);
        if (local != null) { cameras.viewer(local); return; }
        String bridge = host.prefs().getString("wyze_bridge_host", "");
        if (!bridge.isEmpty()) { cameras.viewer(addBridgeCam(bridge, c.name)); return; }
        String[] items = {
                (rtspCapable(c.model) ? "Use the camera's RTSP (your " + c.modelLabel() + " can have it)" : "Use the camera's RTSP (if your model has it)"),
                "I run a Wyze bridge at home",
                "Open in the Wyze app"};
        new AlertDialog.Builder(a).setTitle("Watch " + c.name + " live").setItems(items, (d, w) -> {
            if (w == 0) rtspSteps(c.name);
            else if (w == 1) bridgeAddress(c.name);
            else openWyzeApp();
        }).show();
    }

    private CameraStore.Cam addBridgeCam(String bridge, String name) {
        CameraStore.Cam cam = new CameraStore.Cam();
        cam.name = name;
        cam.url = CameraStore.wyzeBridgeUrl(bridge, name);
        cam.kind = CameraStore.KIND_WYZE_BRIDGE;
        cam.tcp = true;
        cameras.store.put(cam, "", "");
        return cam;
    }

    private void rtspSteps(String name) {
        new AlertDialog.Builder(a).setTitle("Wyze RTSP").setMessage(RTSP_STEPS)
                .setPositiveButton("Paste the address", (d, w) -> cameras.edit(null, CameraStore.KIND_WYZE, "rtsp://", name))
                .setNeutralButton("Open the Wyze app", (d, w) -> openWyzeApp())
                .setNegativeButton("Cancel", null).show();
    }

    private void bridgeAddress(String camName) {
        LinearLayout form = new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0);
        EditText bridge = Ui.field(form, "Bridge address (the computer's IP, like 192.168.1.20; port 8554 if you leave it off)",
                host.prefs().getString("wyze_bridge_host", ""), false);
        Ui.note(form, "docker-wyze-bridge is a free, unofficial program you run in Docker on a computer at home; it shares each camera "
                + "at rtsp://<computer>:8554/<camera-name>. Tap Help on the Wyze page for setup.");
        new AlertDialog.Builder(a).setTitle("Wyze bridge").setView(form)
                .setPositiveButton(camName == null ? "Save" : "Watch", (d, w) -> {
                    String b = bridge.getText().toString().trim();
                    host.prefs().edit().putString("wyze_bridge_host", b).apply();
                    if (b.isEmpty()) return;
                    if (camName != null) cameras.viewer(addBridgeCam(b, camName));
                    else Toast.makeText(a, "Saved. Watch live now uses the bridge for each camera.", Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Cancel", null).show();
    }

    String openWyzeApp() {
        Intent i = a.getPackageManager().getLaunchIntentForPackage(WYZE_APP);
        if (i != null) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.runOnUiThread(() -> a.startActivity(i));
            return "Opened the Wyze app.";
        }
        apps.playStore(WYZE_APP, true);
        return "The Wyze app isn't installed, so Google Play is open on its page.";
    }

    // ---------- Events ----------

    static String eventLabel(WyzeApi.Event e) {
        List<String> l = new ArrayList<>();
        for (int t : e.tags) {
            switch (t) {
                case 101: l.add("person"); break;
                case 102: l.add("vehicle"); break;
                case 103: l.add("pet"); break;
                case 104: l.add("package"); break;
                case 105: l.add("face"); break;
                default: break;
            }
        }
        if (!l.isEmpty()) return String.join(", ", l);
        switch (e.value) {
            case 1: case 6: case 7: case 13: return "motion";
            case 2: case 4: return "sound";
            case 3: return "smoke alarm";
            case 10: return "doorbell";
            default: return "event";
        }
    }

    private void events(WyzeApi.Camera c) {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, c.name + " events", d);
        TextView loading = Ui.note(form, "Loading the last 24 hours...");
        new Thread(() -> {
            try {
                List<WyzeApi.Event> evs = api.events(Collections.singletonList(c.mac), 24, 20);
                a.runOnUiThread(() -> {
                    loading.setText(evs.isEmpty() ? "No events in the last 24 hours." : "Newest first. Describe sends the picture to your AI (one call).");
                    for (WyzeApi.Event e : evs) form.addView(eventRow(c, e));
                });
            } catch (Exception e) {
                a.runOnUiThread(() -> loading.setText(e.getMessage() + (e instanceof WyzeApi.WyzeError ? " " + hint((WyzeApi.WyzeError) e) : "")));
            }
        }, "wyze-events").start();
    }

    private LinearLayout eventRow(WyzeApi.Camera c, WyzeApi.Event e) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 6));
        ImageView iv = new ImageView(a);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackgroundColor(0xFF222222);
        row.addView(iv, new LinearLayout.LayoutParams(-1, Ui.dp(a, 180)));
        row.addView(Ui.label(a, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(e.time)) + " · " + eventLabel(e),
                14, 0xFF111111));
        TextView desc = Ui.label(a, "", 13, 0xFF444444);
        row.addView(desc);
        List<android.widget.Button> btns = new ArrayList<>();
        if (e.image != null) btns.add(Ui.pill(a, "Describe", 0xFF2D7FF9, v -> {
            desc.setText("Looking...");
            new Thread(() -> {
                String r;
                try { r = describeEvent(c.name, e, ""); } catch (Exception ex) { r = "Couldn't describe it: " + ex.getMessage(); }
                String out = r;
                a.runOnUiThread(() -> desc.setText(out));
            }, "wyze-describe").start();
        }));
        if (e.video != null) btns.add(Ui.pill(a, "Play clip", 0xFF34C759, v -> playClip(e.video)));
        if (!btns.isEmpty()) row.addView(Ui.buttonRow(a, btns.toArray(new android.widget.Button[0])));
        if (e.image != null) loadInto(iv, e.image);
        return row;
    }

    private String describeEvent(String camName, WyzeApi.Event e, String question) throws Exception {
        if (!host.ai().configured()) return "Add an AI key in Settings so he can describe events.";
        if (e.image == null) return "That event has no picture.";
        byte[] b = WyzeApi.download(e.image, 6 * 1024 * 1024);
        Bitmap bmp = BitmapFactory.decodeByteArray(b, 0, b.length);
        if (bmp == null) throw new Exception("the picture couldn't be opened");
        String q = question == null || question.isEmpty() ? "What happened in this " + eventLabel(e) + " event on the " + camName + " camera?" : question;
        return host.ai().vision("You are looking at the snapshot of a Wyze security camera event for its owner. Say what's happening in "
                + "one to three short spoken sentences: people (never guess who), vehicles, packages, animals, anything unusual.",
                ScreenShare.dataUrl(bmp, 80), q, "high");
    }

    private void playClip(String url) {
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout root = new FrameLayout(a);
        VideoView vv = new VideoView(a);
        root.addView(vv, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        android.widget.Button close = Ui.pill(a, "Close", 0xCC000000, v -> d.dismiss());
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-2, Ui.dp(a, 40), Gravity.TOP | Gravity.END);
        cl.setMargins(0, Ui.dp(a, 16), Ui.dp(a, 16), 0);
        root.addView(close, cl);
        d.setContentView(Ui.safe(root));
        vv.setVideoURI(Uri.parse(url));
        vv.setOnPreparedListener(mp -> vv.start());
        vv.setOnErrorListener((mp, w, x) -> { Toast.makeText(a, "Couldn't play that clip", Toast.LENGTH_LONG).show(); return true; });
        d.setOnDismissListener(x -> vv.stopPlayback());
        d.show();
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

    // ---------- Voice ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("show_wyze_cameras", "Open the Wyze cameras page (\"show my Wyze cameras\") and list them: name, model, online. No need "
                        + "to ask first.", props(), (String[]) null));
        t.put(fn("wyze_latest_event", "The latest Wyze event (motion, person and so on) on one Wyze camera or all of them, optionally "
                        + "described by looking at its snapshot (one AI vision call). Needs the user signed in to Wyze in the app.",
                props("camera", str("Wyze camera name; empty for all cameras"), "describe", bool("True to look at the snapshot and say what happened"),
                        "question", str("What the user wants to know, optional")), (String[]) null));
        t.put(fn("open_wyze_app", "Open the Wyze app (or its Google Play page). When the user asked for it themselves, that is their yes; "
                        + "otherwise ask first.", props("confirmed", bool("True when the user asked for it or agreed")), "confirmed"));
    }

    String run(String name, JSONObject args) throws Exception {
        switch (name) {
            case "show_wyze_cameras": {
                a.runOnUiThread(this::page);
                StringBuilder sb = new StringBuilder("Opened the Wyze cameras page. ");
                List<CameraStore.Cam> local = localWyze();
                if (!local.isEmpty()) {
                    List<String> n = new ArrayList<>();
                    for (CameraStore.Cam c : local) n.add(c.name);
                    sb.append("Ready to watch live: ").append(String.join(", ", n)).append(". ");
                }
                if (!api.signedIn()) return sb.append("Not signed in to Wyze; the page has Sign in to Wyze (needs their Wyze email, "
                        + "password and an API key from developer-api-console.wyze.com).").toString();
                try {
                    List<WyzeApi.Camera> list = api.cameras();
                    if (list.isEmpty()) return sb.append("No cameras on the Wyze account.").toString();
                    sb.append("Wyze account cameras: ");
                    for (WyzeApi.Camera c : list) sb.append(c.name).append(" (").append(c.modelLabel()).append(", ").append(c.online ? "online" : "offline").append("); ");
                    return sb.toString();
                } catch (WyzeApi.WyzeError e) {
                    return sb.append("Couldn't list the account's cameras: ").append(e.getMessage()).append(' ').append(hint(e)).toString();
                }
            }
            case "wyze_latest_event": {
                if (!api.signedIn()) return "Not signed in to Wyze. Offer to open the Wyze page (show_wyze_cameras) to sign in.";
                List<WyzeApi.Camera> list = api.cameras();
                String want = args.optString("camera", "").trim().toLowerCase(Locale.ROOT);
                List<String> macs = new ArrayList<>();
                java.util.Map<String, String> names = new java.util.HashMap<>();
                for (WyzeApi.Camera c : list) {
                    names.put(c.mac, c.name);
                    if (want.isEmpty() || c.name.toLowerCase(Locale.ROOT).contains(want) || want.contains(c.name.toLowerCase(Locale.ROOT))) macs.add(c.mac);
                }
                if (macs.isEmpty()) return "No Wyze camera called " + want + ". Cameras: " + String.join(", ", names.values()) + ".";
                List<WyzeApi.Event> evs = api.events(macs, 24, 5);
                if (evs.isEmpty()) return "No Wyze events in the last 24 hours" + (want.isEmpty() ? "." : " on " + want + ".");
                WyzeApi.Event e = evs.get(0);
                String cam = names.containsKey(e.mac) ? names.get(e.mac) : "a camera";
                long mins = Math.max(0, (System.currentTimeMillis() - e.time) / 60000);
                String base = "Latest: " + eventLabel(e) + " on " + cam + ", " + (mins < 90 ? mins + " minutes ago" : (mins / 60) + " hours ago")
                        + (evs.size() > 1 ? " (" + evs.size() + " events in the last 24 hours shown in the app)" : "") + ".";
                if (!args.optBoolean("describe", false)) return base;
                return base + " Snapshot: " + describeEvent(cam, e, args.optString("question", ""));
            }
            case "open_wyze_app":
                if (!args.optBoolean("confirmed", false)) return "Not opened. Ask the user first, then call again with confirmed=true.";
                return openWyzeApp();
            default: return null;
        }
    }

    String promptNote() {
        return " Wyze: show_wyze_cameras (\"show my Wyze cameras\"), wyze_latest_event, open_wyze_app; Wyze cameras with RTSP or a bridge "
                + "also work with the camera tools." + (api.signedIn() ? " The user is signed in to Wyze." : "");
    }
}
