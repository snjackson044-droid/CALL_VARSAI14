package com.snjackson.callvars;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Connect to other apps the Play-safe way: open an installed app by name with its launcher intent, hand it media
 * or text with ACTION_SEND / ACTION_VIEW (or the share sheet), and open a Play Store page for apps that aren't
 * installed. Visibility comes from the manifest's &lt;queries&gt; (launcher apps only), never QUERY_ALL_PACKAGES.
 */
final class AppConnector {
    /** Common apps by spoken name, so he can find them on Play when they aren't installed. */
    private static final Map<String, String> KNOWN = new HashMap<>();
    static {
        KNOWN.put("capcut", "com.lemon.lvoverseas");
        KNOWN.put("youtube", "com.google.android.youtube");
        KNOWN.put("spotify", "com.spotify.music");
        KNOWN.put("tiktok", "com.zhiliaoapp.musically");
        KNOWN.put("instagram", "com.instagram.android");
        KNOWN.put("whatsapp", "com.whatsapp");
        KNOWN.put("gmail", "com.google.android.gm");
        KNOWN.put("google maps", "com.google.android.apps.maps");
        KNOWN.put("maps", "com.google.android.apps.maps");
        KNOWN.put("chrome", "com.android.chrome");
        KNOWN.put("github", "com.github.android");
        KNOWN.put("snapchat", "com.snapchat.android");
        KNOWN.put("facebook", "com.facebook.katana");
        KNOWN.put("messenger", "com.facebook.orca");
        KNOWN.put("discord", "com.discord");
        KNOWN.put("netflix", "com.netflix.mediaclient");
        KNOWN.put("playstation", "com.scee.psxandroid");
        KNOWN.put("google home", "com.google.android.apps.chromecast.app");
        KNOWN.put("meta horizon", "com.oculus.twilight");
        KNOWN.put("meta quest", "com.oculus.twilight");
        KNOWN.put("termux", "com.termux");
    }

    private final Activity a;
    private final Tools tools;

    AppConnector(Activity a, Tools tools) {
        this.a = a;
        this.tools = tools;
    }

    /** Lower case, letters and digits only: "AiXcore", "AIX Core" and "aixcore" all become "aixcore"; "Yo Yo" is "yoyo". */
    static String key(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    // ---------- 3.7: shortcuts the user saves ("Yo Yo" -> the app they picked) ----------

    private SharedPreferences prefs() { return a.getSharedPreferences("callvars", Context.MODE_PRIVATE); }

    /** Saved shortcuts: spoken name -> package. */
    Map<String, String> aliases() {
        Map<String, String> out = new java.util.TreeMap<>();
        try {
            JSONObject o = new JSONObject(prefs().getString("app_aliases", "{}"));
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) { String k = it.next(); out.put(k, o.getString(k)); }
        } catch (Exception ignored) { }
        return out;
    }

    void setAlias(String spoken, String pkg) {
        try {
            JSONObject o = new JSONObject(prefs().getString("app_aliases", "{}"));
            if (pkg == null) o.remove(spoken); else o.put(spoken.trim(), pkg);
            prefs().edit().putString("app_aliases", o.toString()).apply();
        } catch (Exception ignored) { }
    }

    private String aliasPackage(String name) {
        String want = key(name);
        for (Map.Entry<String, String> e : aliases().entrySet()) if (key(e.getKey()).equals(want)) return e.getValue();
        return null;
    }

    /** Installed launcher apps whose label matches, best first: saved shortcut, package, exact, prefix, contains, then fuzzy. */
    ResolveInfo find(String name) {
        String want = name == null ? "" : name.toLowerCase(Locale.ROOT).trim();
        if (want.isEmpty()) return null;
        String wantKey = key(want);
        PackageManager pm = a.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
        ResolveInfo best = null;
        int bestScore = 0;
        String knownPkg = KNOWN.get(want);
        String aliasPkg = aliasPackage(want);
        for (ResolveInfo r : apps) {
            String label = String.valueOf(r.loadLabel(pm)).toLowerCase(Locale.ROOT);
            String labelKey = key(label);
            String pkg = r.activityInfo.packageName;
            int score = 0;
            if (pkg.equals(aliasPkg)) score = 120;
            else if (pkg.equals(want) || pkg.equals(knownPkg)) score = 100;
            else if (label.equals(want)) score = 90;
            else if (!wantKey.isEmpty() && labelKey.equals(wantKey)) score = 85;
            else if (label.startsWith(want) || (!wantKey.isEmpty() && labelKey.startsWith(wantKey))) score = 70;
            else if (label.contains(want) || (wantKey.length() > 2 && labelKey.contains(wantKey))) score = 50;
            else if (want.contains(label) && label.length() > 3) score = 30;
            else if (wantKey.length() > 3 && labelKey.length() > 2) {
                double sim = WakeWord.similarity(labelKey, wantKey);
                if (sim >= 0.75) score = (int) (20 + 20 * sim);   // 35..40: "Yoyo" for "Yo-Yo", "AIXCor" for "AIXCore"
            }
            if (score > bestScore) { bestScore = score; best = r; }
        }
        return best;
    }

    /** All launcher apps as label -> package, sorted by label, for picking a shortcut. */
    java.util.TreeMap<String, String> launcherApps() {
        PackageManager pm = a.getPackageManager();
        java.util.TreeMap<String, String> out = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            if (r.activityInfo.packageName.equals(a.getPackageName())) continue;
            out.put(String.valueOf(r.loadLabel(pm)), r.activityInfo.packageName);
        }
        return out;
    }

    /** Settings > App shortcuts: list, add ("Yo Yo" -> a chosen app) and remove. */
    void shortcutsDialog() {
        Map<String, String> al = aliases();
        java.util.List<String> rows = new java.util.ArrayList<>();
        java.util.List<String> keys = new java.util.ArrayList<>();
        PackageManager pm = a.getPackageManager();
        for (Map.Entry<String, String> e : al.entrySet()) {
            String label = e.getValue();
            try { label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(e.getValue(), 0))); } catch (Exception ignored) { }
            rows.add("\u201C" + e.getKey() + "\u201D \u2192 " + label + "   (tap to remove)");
            keys.add(e.getKey());
        }
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(a).setTitle("App shortcuts")
                .setPositiveButton("Add shortcut", (d, w) -> addShortcut())
                .setNegativeButton("Close", null);
        if (rows.isEmpty()) b.setMessage("Say a name, he opens the app you pick. For example \u201CYo Yo\u201D or \u201CAIXCore\u201D \u2192 the app on your phone.");
        else b.setItems(rows.toArray(new String[0]), (d, w) -> {
            setAlias(keys.get(w), null);
            shortcutsDialog();
        });
        b.show();
    }

    private void addShortcut() {
        android.widget.EditText name = new android.widget.EditText(a);
        name.setSingleLine(true);
        name.setHint("What you'll say, like Yo Yo");
        android.widget.FrameLayout box = new android.widget.FrameLayout(a);
        int p = Ui.dp(a, 20);
        box.setPadding(p, 0, p, 0);
        box.addView(name);
        new android.app.AlertDialog.Builder(a).setTitle("New shortcut").setView(box)
                .setPositiveButton("Pick the app", (d, w) -> {
                    String spoken = name.getText().toString().trim();
                    if (spoken.isEmpty()) return;
                    java.util.TreeMap<String, String> apps = launcherApps();
                    String[] labels = apps.keySet().toArray(new String[0]);
                    new android.app.AlertDialog.Builder(a).setTitle("\u201C" + spoken + "\u201D opens...")
                            .setItems(labels, (d2, w2) -> {
                                setAlias(spoken, apps.get(labels[w2]));
                                shortcutsDialog();
                            }).show();
                })
                .setNegativeButton("Cancel", null).show();
    }

    /**
     * tell_app: hands a message to an app. ACTION_SEND aimed at its package when it accepts text, else
     * ACTION_PROCESS_TEXT when it offers that, else opens the app with the message copied, ready to paste.
     */
    String tell(String app, String message, boolean confirmed) {
        if (message == null || message.trim().isEmpty()) return "What should I tell " + app + "?";
        if (!confirmed) return "Not sent. Read the message to the user, say it goes to " + app + ", get a yes, then call again with confirmed=true.";
        ResolveInfo r = find(app);
        if (r == null) return app + " isn't installed (or I can't find it by that name). Offer list_apps, a saved shortcut in Settings, or play_store_page.";
        PackageManager pm = a.getPackageManager();
        String pkg = r.activityInfo.packageName;
        String label = String.valueOf(r.loadLabel(pm));
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, message).setPackage(pkg);
        if (!pm.queryIntentActivities(send, 0).isEmpty()) {
            launch(send);
            return "Handed the message to " + label + " (its share screen is open). The user may need to tap Send there.";
        }
        Intent process = new Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
                .putExtra(Intent.EXTRA_PROCESS_TEXT, message).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true).setPackage(pkg);
        if (!pm.queryIntentActivities(process, 0).isEmpty()) {
            launch(process);
            return "Handed the message to " + label + " through its text action.";
        }
        Intent open = pm.getLaunchIntentForPackage(pkg);
        a.runOnUiThread(() -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Message for " + label, message));
        });
        if (open == null) return label + " can't be opened, but the message is copied: it's pasted-ready.";
        launch(open);
        return "Opened " + label + " and copied the message. Tell the user it's pasted-ready: long-press the message box and tap Paste.";
    }

    private void launch(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        a.runOnUiThread(() -> {
            try { a.startActivity(i); } catch (Exception ignored) { }
        });
    }

    String installedList() {
        PackageManager pm = a.getPackageManager();
        List<ResolveInfo> apps = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        java.util.TreeSet<String> names = new java.util.TreeSet<>();
        for (ResolveInfo r : apps) names.add(String.valueOf(r.loadLabel(pm)));
        return "Apps on the phone: " + String.join(", ", names);
    }

    /** open_app: launches an installed app by name, or offers its Play Store page. */
    String open(String name, boolean confirmed) {
        if (!confirmed) return "Not opened. Ask the user if they want you to open " + name + ", then call again with confirmed=true.";
        ResolveInfo r = find(name);
        if (r == null) return name + " isn't installed. Offer to open its Play Store page (play_store_page).";
        Intent i = a.getPackageManager().getLaunchIntentForPackage(r.activityInfo.packageName);
        if (i == null) return "Couldn't open " + name + ".";
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        a.runOnUiThread(() -> a.startActivity(i));
        return "Opened " + r.loadLabel(a.getPackageManager()) + ".";
    }

    /** send_to_app: hands a workspace file or text to an app (or the share sheet when it isn't installed). */
    String send(String app, String path, String text, boolean confirmed) throws Exception {
        if (!confirmed) return "Not sent. Tell the user what you'll send to " + app + ", get a yes, then call again with confirmed=true.";
        Intent s = new Intent(Intent.ACTION_SEND);
        String what;
        if (path != null && !path.isEmpty()) {
            File root = tools.workspace();
            File f = new File(root, path.replaceFirst("^/+", "")).getCanonicalFile();
            if (!f.getPath().startsWith(root.getCanonicalPath()) || !f.isFile()) return "No such file in the workspace: " + path;
            Uri uri = FileProvider.getUriForFile(a, Backup.authority(a), f);
            String mime = mime(f.getName());
            s.setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            s.setClipData(ClipData.newRawUri(f.getName(), uri));
            if (text != null && !text.isEmpty()) s.putExtra(Intent.EXTRA_TEXT, text);
            what = f.getName();
        } else if (text != null && !text.isEmpty()) {
            s.setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
            what = "the text";
        } else return "Give a workspace file path or some text to send.";
        ResolveInfo r = app == null || app.isEmpty() ? null : find(app);
        Intent go;
        String result;
        if (r != null) {
            s.setPackage(r.activityInfo.packageName);
            go = s;
            result = "Sent " + what + " to " + r.loadLabel(a.getPackageManager()) + ". They finish it there.";
        } else {
            go = Intent.createChooser(s, "Send " + what);
            result = (app == null || app.isEmpty() ? "" : app + " isn't installed, so ") + "the share sheet is open for " + what + ".";
        }
        go.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        a.runOnUiThread(() -> {
            try {
                a.startActivity(go);
            } catch (ActivityNotFoundException e) {
                s.setPackage(null);
                a.startActivity(Intent.createChooser(s, "Send " + what).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        });
        return result;
    }

    /** play_store_page: opens Google Play for an app by name or package. */
    String playStore(String name, boolean confirmed) {
        if (!confirmed) return "Not opened. Ask the user first, then call again with confirmed=true.";
        String key = name == null ? "" : name.toLowerCase(Locale.ROOT).trim();
        String pkg = key.matches("[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+") ? key : KNOWN.get(key);
        Uri market = pkg != null ? Uri.parse("market://details?id=" + pkg) : Uri.parse("market://search?q=" + Uri.encode(name));
        Uri web = pkg != null ? Uri.parse("https://play.google.com/store/apps/details?id=" + pkg)
                : Uri.parse("https://play.google.com/store/search?q=" + Uri.encode(name) + "&c=apps");
        a.runOnUiThread(() -> {
            try {
                a.startActivity(new Intent(Intent.ACTION_VIEW, market).setPackage("com.android.vending").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) {
                a.startActivity(new Intent(Intent.ACTION_VIEW, web).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        });
        return "Opened Google Play for " + name + ".";
    }

    static String mime(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".webm")) return "video/*";
        if (n.endsWith(".mp3") || n.endsWith(".wav") || n.endsWith(".m4a") || n.endsWith(".ogg")) return "audio/*";
        if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".webp") || n.endsWith(".gif")) return "image/*";
        if (n.endsWith(".zip")) return "application/zip";
        if (n.endsWith(".pdf")) return "application/pdf";
        return "text/plain";
    }
}
