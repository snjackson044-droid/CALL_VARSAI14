package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Export his whole program state (workspace, brain memory, face clips, settings) to one .zip, without any
 * token, password or key, and import it back. Shared through the share sheet or saved with the system file picker.
 */
final class Backup {
    static final int SAVE_ZIP = 7311, OPEN_ZIP = 7312;
    static final String SOURCE_ZIP = "https://github.com/Snjackson025/Call_VarsAI14/archive/refs/heads/master.zip";
    /** Settings whose names look like secrets never leave the phone. */
    private static final Pattern SECRET = Pattern.compile("(?i).*(token|pass|key|secret|auth|cred).*");
    private static final String[] FACE_FILES = {"brain.json", "face.jpg", "listen.mp4", "talk.mp4"};

    private final Activity a;
    private final SharedPreferences prefs;
    private final Tools tools;
    private final Runnable afterImport;
    private File lastExport;

    Backup(Activity a, SharedPreferences prefs, Tools tools, Runnable afterImport) {
        this.a = a;
        this.prefs = prefs;
        this.tools = tools;
        this.afterImport = afterImport;
    }

    static String authority(Activity a) { return a.getPackageName() + ".files"; }

    void menu() {
        String[] items = {"Export backup and share it", "Export backup and save it to a folder", "Import from a backup .zip",
                "Get his source code (.zip from GitHub)"};
        new AlertDialog.Builder(a).setTitle("Backup")
                .setItems(items, (d, w) -> {
                    if (w == 0) export(true);
                    else if (w == 1) export(false);
                    else if (w == 2) pickImport();
                    else openSourceZip();
                }).show();
    }

    void openSourceZip() {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_ZIP)));
        } catch (Exception e) {
            Toast.makeText(a, SOURCE_ZIP, Toast.LENGTH_LONG).show();
        }
    }

    /** Builds the zip off the main thread, then shares it or asks where to save it. */
    void export(boolean share) {
        Toast.makeText(a, "Packing his files...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                File zip = build();
                lastExport = zip;
                a.runOnUiThread(() -> {
                    if (share) shareFile(a, zip, "application/zip", "Share backup");
                    else {
                        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("application/zip").putExtra(Intent.EXTRA_TITLE, zip.getName());
                        a.startActivityForResult(i, SAVE_ZIP);
                    }
                });
            } catch (Exception e) {
                toast("Backup failed: " + e.getMessage());
            }
        }).start();
    }

    File build() throws Exception {
        File dir = new File(a.getCacheDir(), "exports");
        dir.mkdirs();
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
        String stamp = new SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(new Date());
        File zip = new File(dir, "CallVars-backup-" + stamp + ".zip");
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(zip))) {
            JSONObject manifest = new JSONObject()
                    .put("app", a.getPackageName())
                    .put("version", Updater.version(a))
                    .put("created", stamp)
                    .put("note", "Tokens, passwords, API keys and SSH credentials are not included.");
            put(z, "manifest.json", manifest.toString(2).getBytes(StandardCharsets.UTF_8));
            put(z, "settings.json", settingsJson().toString(2).getBytes(StandardCharsets.UTF_8));
            for (String n : FACE_FILES) {
                File f = new File(a.getFilesDir(), n);
                if (f.isFile()) putFile(z, "app/" + n, f);
            }
            addTree(z, tools.workspace(), "workspace/");
        }
        return zip;
    }

    private JSONObject settingsJson() throws Exception {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (SECRET.matcher(e.getKey()).matches()) continue;
            Object v = e.getValue();
            JSONObject item = new JSONObject();
            if (v instanceof Boolean) item.put("t", "b");
            else if (v instanceof Integer) item.put("t", "i");
            else if (v instanceof Long) item.put("t", "l");
            else if (v instanceof Float) item.put("t", "f");
            else if (v instanceof Set) { item.put("t", "s"); v = new JSONArray((Set<?>) v); }
            else item.put("t", "str");
            item.put("v", v);
            out.put(e.getKey(), item);
        }
        return out;
    }

    private static void put(ZipOutputStream z, String name, byte[] data) throws Exception {
        z.putNextEntry(new ZipEntry(name));
        z.write(data);
        z.closeEntry();
    }

    private static void putFile(ZipOutputStream z, String name, File f) throws Exception {
        z.putNextEntry(new ZipEntry(name));
        try (InputStream in = new FileInputStream(f)) { copy(in, z); }
        z.closeEntry();
    }

    private static void addTree(ZipOutputStream z, File dir, String prefix) throws Exception {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) addTree(z, k, prefix + k.getName() + "/");
            else putFile(z, prefix + k.getName(), k);
        }
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    void pickImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
        a.startActivityForResult(i, OPEN_ZIP);
    }

    /** From onActivityResult. Returns true when it was ours. */
    boolean onResult(int request, int result, Intent data) {
        if (request != SAVE_ZIP && request != OPEN_ZIP) return false;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        Uri uri = data.getData();
        if (request == SAVE_ZIP) {
            File zip = lastExport;
            new Thread(() -> {
                try (InputStream in = new FileInputStream(zip); OutputStream out = a.getContentResolver().openOutputStream(uri)) {
                    copy(in, out);
                    toast("Backup saved");
                } catch (Exception e) {
                    toast("Couldn't save: " + e.getMessage());
                }
            }).start();
        } else {
            new AlertDialog.Builder(a).setTitle("Import backup?")
                    .setMessage("This replaces his workspace, memory, face and settings with the ones in the backup. "
                            + "Your saved tokens and passwords stay as they are.")
                    .setPositiveButton("Import", (d, w) -> new Thread(() -> importZip(uri)).start())
                    .setNegativeButton("Cancel", null).show();
        }
        return true;
    }

    private void importZip(Uri uri) {
        File ws = tools.workspace();
        int files = 0;
        try (InputStream raw = a.getContentResolver().openInputStream(uri); ZipInputStream z = new ZipInputStream(raw)) {
            ZipEntry e;
            boolean sawManifest = false;
            while ((e = z.getNextEntry()) != null) {
                String name = e.getName();
                if (e.isDirectory()) continue;
                if (name.equals("manifest.json")) { sawManifest = true; continue; }
                if (name.equals("settings.json")) {
                    restoreSettings(new String(readAll(z), StandardCharsets.UTF_8));
                    continue;
                }
                File target;
                if (name.startsWith("app/")) {
                    String n = name.substring(4);
                    boolean known = false;
                    for (String f : FACE_FILES) if (f.equals(n)) known = true;
                    if (!known) continue;
                    target = new File(a.getFilesDir(), n);
                } else if (name.startsWith("workspace/")) {
                    target = new File(ws, name.substring("workspace/".length()));
                    if (!target.getCanonicalPath().startsWith(ws.getCanonicalPath() + File.separator)) continue;   // zip-slip guard
                } else continue;
                if (target.getParentFile() != null) target.getParentFile().mkdirs();
                try (OutputStream o = new FileOutputStream(target)) { copy(z, o); }
                files++;
            }
            if (!sawManifest && files == 0) { toast("That isn't a Call_Vars backup"); return; }
            int n = files;
            a.runOnUiThread(() -> {
                Toast.makeText(a, "Imported " + n + " files", Toast.LENGTH_LONG).show();
                if (afterImport != null) afterImport.run();
            });
        } catch (Exception ex) {
            toast("Import failed: " + ex.getMessage());
        }
    }

    private void restoreSettings(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        SharedPreferences.Editor ed = prefs.edit();
        JSONArray names = o.names();
        for (int i = 0; names != null && i < names.length(); i++) {
            String k = names.getString(i);
            if (SECRET.matcher(k).matches()) continue;
            if (k.equals("always_listening") || k.equals("wake_in_app")) continue;   // 4.4.3: only after the disclosure
            JSONObject item = o.getJSONObject(k);
            switch (item.optString("t")) {
                case "b": ed.putBoolean(k, item.getBoolean("v")); break;
                case "i": ed.putInt(k, item.getInt("v")); break;
                case "l": ed.putLong(k, item.getLong("v")); break;
                case "f": ed.putFloat(k, (float) item.getDouble("v")); break;
                case "s": {
                    JSONArray arr = item.getJSONArray("v");
                    java.util.HashSet<String> set = new java.util.HashSet<>();
                    for (int j = 0; j < arr.length(); j++) set.add(arr.getString(j));
                    ed.putStringSet(k, set);
                    break;
                }
                default: ed.putString(k, item.optString("v"));
            }
        }
        ed.apply();
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        copy(in, out);
        return out.toByteArray();
    }

    private void toast(String s) { a.runOnUiThread(() -> Toast.makeText(a, s, Toast.LENGTH_LONG).show()); }

    /** Shares one app file through the Android share sheet (content:// URI, read-only grant). */
    static void shareFile(Activity a, File f, String mime, String title) {
        try {
            Uri uri = FileProvider.getUriForFile(a, authority(a), f);
            Intent s = new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            s.setClipData(ClipData.newRawUri(f.getName(), uri));
            a.startActivity(Intent.createChooser(s, title));
        } catch (Exception e) {
            Toast.makeText(a, "Couldn't share: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
