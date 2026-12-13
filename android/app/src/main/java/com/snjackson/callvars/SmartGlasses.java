package com.snjackson.callvars;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.snjackson.callvars.Tools.bool;
import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * 3.9 Smart glasses on the call screen: the Smart glasses page (choose my glasses, Glasses mode, audio, buttons, the
 * photo picker, AIXcore, help), the glasses' button actions, and the voice tools ("what am I looking at", "open AIXcore",
 * "take a picture with my glasses", pick glasses photos).
 */
final class SmartGlasses {
    static final String HELP = "Smart glasses (AIXcore glasses, like the gs-98 / ECHO094 kind).\n\n"
            + "What works: the glasses are a Bluetooth headset, so with Glasses mode on he hears you through their microphone "
            + "and talks in your ears on calls, says \"Glasses connected\" when they connect, and the touchpad's tap goes to him "
            + "(talk, \"what am I looking at\", or stop talking; you choose). Photos and videos you take with the glasses reach "
            + "him after AIXcore copies them to the phone.\n\n"
            + "What doesn't: these glasses don't give other apps a live video feed, and there's no remote shutter for other "
            + "apps, so he can't see live or take a picture by himself. You press the button on the glasses (one press is a "
            + "photo, two presses a video).\n\n"
            + "How photos get to him: AIXcore pulls them off the glasses over the glasses' own Wi-Fi (the phone joins the "
            + "glasses' hotspot for a moment while it syncs). Open AIXcore and sync, then either:\n"
            + "1. Share: in AIXcore's album, open a photo or video, tap Share, and pick Call_Vars AI14. He describes it and you "
            + "can ask about it. Several at once work too.\n"
            + "2. Pick glasses photos: if AIXcore saves them to the phone's gallery, tap Pick glasses photos (Smart glasses page) "
            + "and choose one or more in Android's photo picker. He only sees the ones you pick; the app has no access to the "
            + "rest of your photos.\n\n"
            + "Buttons: Android sends the touchpad to the app that played sound last. If a tap plays your music instead, say "
            + "something to him first or pause the music app. During a real phone call the tap answers or ends the call as usual.\n\n"
            + "Costs: each look is one AI vision call on your AI key.";

    /** 4.4.3: request code for the system photo picker (Pick glasses photos). */
    static final int REQ_PICK = 7451;
    private static final int MAX_PICK = 4;

    private final Activity a;
    private final Features.Host host;
    private final SharedPreferences prefs;
    private final AppConnector apps;
    private Dialog pageDialog;

    SmartGlasses(Activity a, Features.Host host, AppConnector apps) {
        this.a = a;
        this.host = host;
        this.prefs = host.prefs();
        this.apps = apps;
        Glasses.ui = this;
        Glasses.attach(a, "app");
    }

    void release() {
        if (Glasses.ui == this) Glasses.ui = null;
        Glasses.detach(a, "app");
        if (pageDialog != null && pageDialog.isShowing()) pageDialog.dismiss();
    }

    void status(String text) { host.status(text); }

    void announce(String text) { host.announce(text, false); }

    // ---------- Buttons ----------

    void onButton(String action) {
        switch (action) {
            case Glasses.TALK: host.talkNow(); break;
            case Glasses.LOOK: lookLatest(""); break;
            case Glasses.STOP: host.hush(); break;
            default: break;
        }
        Glasses.claimButtons();
    }

    /** "What am I looking at": the newest glasses photo goes into the conversation, so follow-up questions work. */
    void lookLatest(String question) {
        new Thread(() -> {
            Glasses.Media m = Glasses.latest(a);
            if (m == null) {
                host.announce("I don't have a photo from your glasses yet. Press the photo button on the glasses, sync in "
                        + "AIXcore, then share it to me or tap Pick glasses photos.", false);
                return;
            }
            send(m, question);
        }, "glasses-look").start();
    }

    /** From a "new photo from your glasses" notification. */
    void lookAt(Uri uri) {
        new Thread(() -> {
            String type = null;
            try { type = a.getContentResolver().getType(uri); } catch (Exception ignored) { }
            send(new Glasses.Media(uri, type != null && type.startsWith("video"), System.currentTimeMillis(), true), "");
        }, "glasses-look").start();
    }

    private void send(Glasses.Media m, String question) {
        if (!host.ai().configured()) { host.announce("Add an AI key in Settings so I can see your glasses photos.", false); return; }
        try {
            List<String> pics = Glasses.pictures(a, m);
            String what = m.video ? "three frames from the newest video from my smart glasses" : "the newest photo from my smart glasses";
            String q = question == null || question.trim().isEmpty() ? "What am I looking at?" : question.trim();
            host.askAbout(pics, q + " Attached is " + what + ", taken " + m.age() + "."
                    + (m.sure ? "" : " (It's the newest on the phone; it may not be from the glasses.)"));
        } catch (Exception e) {
            host.announce("I couldn't open the newest glasses " + (m.video ? "video" : "photo") + ": " + e.getMessage(), false);
        }
    }

    // ---------- Settings section and page ----------

    void settingsSection(LinearLayout form) {
        Ui.header(form, "Smart glasses");
        Ui.note(form, Glasses.statusLine(a) + " Glasses as his ears and voice, the touchpad as his button, and photos from "
                + "AIXcore. Live video isn't available from these glasses.");
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Smart glasses", 0xFF2D7FF9, v -> page()),
                Ui.pill(a, "Help", 0xFF8E8E93, v -> info())));
    }

    void page() {
        if (pageDialog != null && pageDialog.isShowing()) pageDialog.dismiss();
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Smart glasses", d);
        pageDialog = d[0];
        TextView state = Ui.note(form, Glasses.statusLine(a));

        Ui.header(form, "Glasses");
        Switch mode = toggle(form, "Glasses mode", Glasses.on(a));
        Ui.note(form, "On: he uses your glasses for calls and hears the touchpad. Off: the media buttons are left alone.");
        TextView chosen = Ui.note(form, "My glasses: " + (Glasses.name(a).isEmpty() ? "not chosen" : Glasses.name(a)));
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Choose my glasses", 0xFF2D7FF9, v -> choose(() -> {
                    chosen.setText("My glasses: " + (Glasses.name(a).isEmpty() ? "not chosen" : Glasses.name(a)));
                    state.setText(Glasses.statusLine(a));
                })),
                Ui.pill(a, "Open AIXcore", 0xFF34C759, v -> openAix())));
        mode.setOnCheckedChangeListener((b, on) -> {
            prefs.edit().putBoolean("glasses_mode", on).apply();
            Glasses.refresh(a);
            ListenService.refresh(a);
            if (on && Glasses.name(a).isEmpty()) choose(() -> chosen.setText("My glasses: " + Glasses.name(a)));
            state.postDelayed(() -> state.setText(Glasses.statusLine(a)), 400);
        });

        Ui.header(form, "His ears and voice");
        Switch route = toggle(form, "Calls with him use the glasses when they're connected", prefs.getBoolean("glasses_route", true));
        route.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("glasses_route", on).apply());
        Switch mic = toggle(form, "Always listening hears me through the glasses' microphone", prefs.getBoolean("glasses_mic_wake", false));
        Ui.note(form, "Android 12 or newer. While it listens this keeps the glasses in headset (call) mode, so music sounds flatter "
                + "and the glasses' battery drains faster. Off: the phone's microphone listens for the wake phrase.");
        mic.setOnCheckedChangeListener((b, on) -> { prefs.edit().putBoolean("glasses_mic_wake", on).apply(); ListenService.refresh(a); });

        Ui.header(form, "Touchpad");
        Ui.note(form, "What each glasses button does while Glasses mode is on.");
        for (String[] btn : new String[][]{{"tap", "Tap (play / pause)"}, {"next", "Next track"}, {"prev", "Previous track"}}) {
            TextView t = Ui.note(form, "");
            Runnable show = () -> t.setText(btn[1] + ": " + Glasses.actionLabel(Glasses.buttonAction(a, btn[0])));
            show.run();
            t.setTextSize(14);
            t.setOnClickListener(v -> new AlertDialog.Builder(a).setTitle(btn[1]).setItems(Glasses.ACTION_LABELS, (dd, w) -> {
                prefs.edit().putString("glasses_btn_" + btn[0], Glasses.ACTIONS[w]).apply();
                show.run();
            }).show());
        }
        Ui.note(form, "Tap a line to change it.");

        Ui.header(form, "Photos and videos from the glasses");
        Ui.note(form, "Share from AIXcore's album to Call_Vars AI14 any time, or tap Pick glasses photos and choose up to "
                + MAX_PICK + " in Android's photo picker. He only sees what you pick (one AI vision call per look).");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Pick glasses photos", 0xFF2D7FF9, v -> pickPhotos())));

        Ui.header(form, "Help");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "How it works", 0xFF8E8E93, v -> info()),
                Ui.pill(a, "Look at the newest photo", 0xFF34C759, v -> lookLatest(""))));
    }

    /** 4.4.3: the system photo picker replaces the old gallery watcher (no photo or video permission). */
    void pickPhotos() {
        a.runOnUiThread(() -> {
            try {
                a.startActivityForResult(PhotoPicker.intent(a, PhotoPicker.BOTH, MAX_PICK), REQ_PICK);
            } catch (Exception e) {
                Toast.makeText(a, "No photo picker on this phone. Share from AIXcore instead.", Toast.LENGTH_LONG).show();
            }
        });
    }

    /** Picker results (Features.onActivityResult). Copies the picks into the app, then he looks at them together. */
    boolean onResult(int req, int res, android.content.Intent data) {
        if (req != REQ_PICK) return false;
        if (res != Activity.RESULT_OK || data == null) return true;
        List<Uri> picked = PhotoPicker.uris(data);
        if (picked.isEmpty()) return true;
        host.status("Looking at your glasses photos...");
        new Thread(() -> {
            List<Glasses.Media> media = new ArrayList<>();
            java.io.File dir = new java.io.File(a.getFilesDir(), "glasses");
            dir.mkdirs();
            int i = 0;
            for (Uri u : picked) {
                if (i >= MAX_PICK) break;
                String type = null;
                try { type = a.getContentResolver().getType(u); } catch (Exception ignored) { }
                boolean video = type != null && type.startsWith("video");
                java.io.File out = new java.io.File(dir, "pick-" + i + (video ? ".mp4" : ".jpg"));
                try (java.io.InputStream in = a.getContentResolver().openInputStream(u);
                     java.io.OutputStream o = new java.io.FileOutputStream(out)) {
                    if (in == null) continue;
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) o.write(b, 0, n);
                } catch (Exception e) { continue; }
                Uri local = Uri.fromFile(out);
                media.add(new Glasses.Media(local, video, System.currentTimeMillis(), true));
                Glasses.noteMedia(a, local.toString(), video);
                i++;
            }
            if (media.isEmpty()) { host.announce("I couldn't open those photos.", false); return; }
            if (media.size() == 1) { send(media.get(0), ""); return; }
            if (!host.ai().configured()) { host.announce("Add an AI key in Settings so I can see your glasses photos.", false); return; }
            try {
                List<String> pics = new ArrayList<>();
                for (Glasses.Media m : media) pics.addAll(Glasses.pictures(a, m));
                host.askAbout(pics, "What do these show? Attached are " + media.size() + " photos or videos from my smart glasses, in order.");
            } catch (Exception e) {
                host.announce("I couldn't open those photos: " + e.getMessage(), false);
            }
        }, "glasses-pick").start();
        return true;
    }

    @SuppressLint("MissingPermission")
    private void choose(Runnable after) {
        PermissionCenter.ensure(a, new String[]{"android.permission.BLUETOOTH_CONNECT"}, () -> chooseFrom(pairedNames(), after),
                () -> chooseFrom(Glasses.connectedNames(a), after));
    }

    @SuppressLint("MissingPermission")
    private List<String[]> pairedNames() {
        List<String[]> out = new ArrayList<>();
        try {
            BluetoothManager bm = (BluetoothManager) a.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
            if (ad != null && ad.isEnabled())
                for (BluetoothDevice d : ad.getBondedDevices()) {
                    String n = d.getName();
                    if (n != null && !n.isEmpty()) out.add(new String[]{n, d.getAddress()});
                }
        } catch (Exception ignored) { }
        // Likely glasses first.
        out.sort((x, y) -> Boolean.compare(!likely(x[0]), !likely(y[0])));
        return out;
    }

    private static boolean likely(String n) {
        String s = n.toLowerCase(Locale.ROOT);
        return s.contains("glass") || s.contains("gs-") || s.contains("gs9") || s.contains("echo") || s.contains("ai") || s.contains("oloiu");
    }

    private void chooseFrom(Object list, Runnable after) {
        List<String[]> devices = new ArrayList<>();
        if (list instanceof List) for (Object o : (List<?>) list) {
            if (o instanceof String[]) devices.add((String[]) o);
            else if (o != null) devices.add(new String[]{o.toString(), ""});
        }
        if (devices.isEmpty()) {
            new AlertDialog.Builder(a).setTitle("No Bluetooth devices").setMessage("Pair the glasses in Android's Bluetooth settings "
                    + "first (they show up as a headset), then come back and choose them.").setPositiveButton("OK", null).show();
            return;
        }
        String[] names = new String[devices.size()];
        for (int i = 0; i < names.length; i++) names[i] = devices.get(i)[0];
        new AlertDialog.Builder(a).setTitle("Which one is your glasses?").setItems(names, (d, w) -> {
            prefs.edit().putString("glasses_name", devices.get(w)[0]).putString("glasses_addr", devices.get(w)[1]).apply();
            Glasses.refresh(a);
            if (after != null) after.run();
        }).setNegativeButton("Cancel", null).show();
    }

    private void openAix() {
        if (!Glasses.openAixcore(a)) {
            new AlertDialog.Builder(a).setTitle("AIXcore isn't installed")
                    .setMessage("Your glasses' photos come through the AIXcore app. Open its Google Play page?")
                    .setPositiveButton("Google Play", (d, w) -> apps.playStore(Glasses.AIX_PKG, true))
                    .setNegativeButton("Cancel", null).show();
        }
    }

    private void info() {
        TextView t = new TextView(a);
        t.setText(HELP);
        t.setTextSize(14);
        t.setTextColor(0xFF222222);
        t.setPadding(Ui.dp(a, 22), Ui.dp(a, 10), Ui.dp(a, 22), Ui.dp(a, 10));
        ScrollView sv = new ScrollView(a);
        sv.addView(t);
        new AlertDialog.Builder(a).setTitle("Smart glasses").setView(sv).setPositiveButton("OK", null).show();
    }

    private Switch toggle(LinearLayout form, String label, boolean on) {
        Switch s = new Switch(a);
        s.setText(label);
        s.setTextSize(15);
        s.setChecked(on);
        s.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
        form.addView(s);
        return s;
    }

    // ---------- AI tools ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("glasses_look", "Look at the newest photo (or video) from the user's smart glasses and say what it shows: \"what am I "
                        + "looking at\", \"what did my glasses just see\", \"read that sign\". One AI vision call. The glasses can't stream "
                        + "live video, so it's the last photo they took.",
                props("question", str("What the user wants to know, optional")), (String[]) null));
        t.put(fn("glasses_take_picture", "The user wants a picture taken with their glasses. There's no remote shutter, so this tells "
                        + "you what to say (they press the glasses button, sync in AIXcore, then share it or pick it).",
                props(), (String[]) null));
        t.put(fn("glasses_pick", "Open Android's photo picker so the user can choose glasses photos or videos for you to look at (the "
                        + "app has no gallery access; you only see what they pick). Use when they ask you to look at photos from their glasses.",
                props(), (String[]) null));
        t.put(fn("open_aixcore", "Open the AIXcore app that runs the user's smart glasses (to take, sync or share photos). When the "
                        + "user asked for it themselves, that is their yes; otherwise ask first.",
                props("confirmed", bool("True when the user asked for it or agreed")), "confirmed"));
        t.put(fn("glasses_status", "Smart glasses: whether Glasses mode is on, which glasses, connected or not, and what the buttons do. "
                        + "Also opens the Smart glasses page when open=true.",
                props("open", bool("True to open the Smart glasses page")), (String[]) null));
    }

    String run(String name, JSONObject args) throws Exception {
        switch (name) {
            case "glasses_look": {
                Glasses.Media m = Glasses.latest(a);
                if (m == null) return "No glasses photo yet. Tell the user to press the photo button on the glasses, open AIXcore so it syncs "
                        + "over the glasses' Wi-Fi, then share the photo to this app or pick it (glasses_pick opens the photo picker).";
                if (!host.ai().configured()) return "No AI key is set, so you can't look. The user adds one in Settings.";
                String d = Glasses.describe(a, m, args.optString("question", ""));
                return "The newest glasses " + (m.video ? "video" : "photo") + " (taken " + m.age() + (m.sure ? "" : ", newest on the phone, "
                        + "may not be from the glasses") + "): " + d;
            }
            case "glasses_take_picture":
                return "Tell the user: I can't press the shutter for you; press the photo button on your glasses once (twice for a "
                        + "video). It reaches me after AIXcore syncs it over the glasses' Wi-Fi" + (Glasses.aixcoreInstalled(a) ? " (offer to "
                        + "open AIXcore if it doesn't sync by itself)" : "") + "; then share it from AIXcore to this app, or say \"pick my "
                        + "glasses photos\" and choose it in the photo picker.";
            case "glasses_pick":
                pickPhotos();
                return "The photo picker is open; you'll get the photos the user picks.";
            case "open_aixcore":
                if (!args.optBoolean("confirmed", false)) return "Not opened. Ask the user first, then call again with confirmed=true.";
                return Glasses.openAixcore(a) ? "Opened AIXcore." : "AIXcore isn't installed. Offer to open its Play Store page (play_store_page with "
                        + Glasses.AIX_PKG + ").";
            case "glasses_status":
                if (args.optBoolean("open", false)) a.runOnUiThread(this::page);
                return Glasses.statusLine(a) + " Tap: " + Glasses.actionLabel(Glasses.buttonAction(a, "tap")) + "; next: "
                        + Glasses.actionLabel(Glasses.buttonAction(a, "next")) + "; previous: " + Glasses.actionLabel(Glasses.buttonAction(a, "prev"))
                        + ". Live video from the glasses isn't available to other apps.";
            default: return null;
        }
    }

    String promptNote() {
        StringBuilder sb = new StringBuilder(" Smart glasses: glasses_look (the newest glasses photo; there is no live video), "
                + "glasses_take_picture (they press the glasses button), glasses_pick (photo picker), open_aixcore, glasses_status. ");
        if (Glasses.on(a)) sb.append(Glasses.statusLine(a)).append(' ');
        return sb.toString();
    }
}
