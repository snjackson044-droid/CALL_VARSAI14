package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.InputType;
import android.util.Base64;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 4.4.1: never type the keys again.
 *
 * Back up keys: every API key, stream key, token and setting goes into one file, encrypted with AES-256-GCM using a key
 * made from a PIN or passphrase he picks (PBKDF2-HMAC-SHA256, 150,000 rounds, random salt). It's saved to
 * Documents/CallVarsAI/callvars-keys.cvkeys (or a place he picks) and to a copy inside the app that Android's own backup
 * and phone-to-phone transfer carry (the encrypted copy only, never the plain settings). Once set up, the file rewrites
 * itself whenever a key changes. After a reinstall, or whenever the key store is empty, the app offers Restore my keys at
 * startup and asks for the PIN. Import also takes a plain KEY=VALUE list from a file or the clipboard.
 *
 * Keys are never logged, and on screen only the last four characters show.
 */
final class KeyVault {
    /** Prefix of this class's own entries; never backed up. */
    static final String INTERNAL = "kb_";
    static final int REQ_CREATE = 7411, REQ_OPEN = 7412, REQ_IMPORT = 7413;
    static final String FILE_NAME = "callvars-keys.cvkeys";
    static final String FOLDER = "Documents/CallVarsAI/";
    private static final String MAGIC = "CVKEYS1";
    private static final int ITER = 150_000;
    private static final Pattern SECRET = Pattern.compile("(?i).*(token|pass|key|secret|auth|cred).*");
    /** Plain-settings entries that look like secrets by name but aren't. */
    private static final Set<String> NOT_SECRET = new HashSet<>(java.util.Arrays.asList(
            "secure_store_name", "wake_phrase", "voice_lock", "bt_route", "always_listening"));
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static SharedPreferences.OnSharedPreferenceChangeListener plainListener;
    private static volatile long changeSeq;
    /** Between the PIN dialog and the "choose a place" picker. */
    private static volatile byte[] pendingKey, pendingSalt;
    private static Runnable pendingAfter;

    private KeyVault() {}

    static SharedPreferences plain(Context c) { return c.getSharedPreferences("callvars", Context.MODE_PRIVATE); }
    private static SharedPreferences voice(Context c) { return c.getSharedPreferences("callvars_voice", Context.MODE_PRIVATE); }

    /** Watches the plain settings for key changes (the AI keys live there), so the backup stays current. */
    static void init(Context c) {
        Context app = c.getApplicationContext();
        if (plainListener != null) return;
        plainListener = (p, k) -> { if (k == null || isSecretName(k)) changed(app); };
        plain(app).registerOnSharedPreferenceChangeListener(plainListener);
    }

    static boolean isSecretName(String k) {
        return k != null && !k.startsWith(INTERNAL) && !NOT_SECRET.contains(k) && SECRET.matcher(k).matches();
    }

    // ---------------------------------------------------------------- crypto

    static byte[] derive(char[] pin, byte[] salt, int iter) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(pin, salt, iter, 256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        finally { spec.clearPassword(); }
    }

    /** The whole file: MAGIC, a JSON header line (also the GCM associated data), then the base64 ciphertext. */
    static byte[] seal(byte[] key, byte[] salt, int iter, byte[] plaintext, String appVersion) throws Exception {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        JSONObject h = new JSONObject().put("kdf", "PBKDF2WithHmacSHA256").put("iter", iter)
                .put("salt", Base64.encodeToString(salt, Base64.NO_WRAP)).put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                .put("cipher", "AES-256-GCM").put("app", appVersion).put("saved", System.currentTimeMillis());
        String header = h.toString();
        Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
        ci.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        ci.updateAAD(header.getBytes(StandardCharsets.UTF_8));
        byte[] ct = ci.doFinal(plaintext);
        String out = MAGIC + "\n" + header + "\n" + Base64.encodeToString(ct, Base64.NO_WRAP) + "\n";
        return out.getBytes(StandardCharsets.UTF_8);
    }

    static final class Opened { byte[] plaintext, key, salt; }

    /** Decrypts a backup with the PIN. Throws SecurityException("wrong PIN") when the PIN doesn't fit. */
    static Opened unseal(byte[] file, char[] pin) throws Exception {
        String text = new String(file, StandardCharsets.UTF_8).trim();
        String[] lines = text.split("\n");
        if (lines.length < 3 || !MAGIC.equals(lines[0].trim())) throw new IllegalArgumentException("That isn't a Call_Vars key backup file");
        String header = lines[1].trim();
        JSONObject h = new JSONObject(header);
        byte[] salt = Base64.decode(h.getString("salt"), Base64.NO_WRAP);
        byte[] iv = Base64.decode(h.getString("iv"), Base64.NO_WRAP);
        int iter = h.optInt("iter", ITER);
        byte[] key = derive(pin, salt, iter);
        Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
        ci.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        ci.updateAAD(header.getBytes(StandardCharsets.UTF_8));
        Opened o = new Opened();
        try { o.plaintext = ci.doFinal(Base64.decode(lines[2].trim(), Base64.NO_WRAP)); }
        catch (javax.crypto.AEADBadTagException e) { throw new SecurityException("wrong PIN"); }
        o.key = key;
        o.salt = salt;
        return o;
    }

    // ---------------------------------------------------------------- what's in a backup

    private static JSONObject dump(Map<String, ?> all, boolean skipInternal) throws Exception {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (k == null || v == null) continue;
            if (skipInternal && (k.startsWith(INTERNAL) || k.equals("secure_store_name") || k.startsWith("__androidx_security"))) continue;
            JSONObject t = new JSONObject();
            if (v instanceof String) t.put("t", "s").put("v", v);
            else if (v instanceof Boolean) t.put("t", "b").put("v", v);
            else if (v instanceof Integer) t.put("t", "i").put("v", v);
            else if (v instanceof Long) t.put("t", "l").put("v", v);
            else if (v instanceof Float) t.put("t", "f").put("v", (double) (Float) v);
            else if (v instanceof Set) { JSONArray a = new JSONArray(); for (Object x : (Set<?>) v) a.put(String.valueOf(x)); t.put("t", "set").put("v", a); }
            else continue;
            o.put(k, t);
        }
        return o;
    }

    static JSONObject snapshot(Context c) throws Exception {
        return new JSONObject()
                .put("plain", dump(plain(c).getAll(), true))
                .put("voice", dump(voice(c).getAll(), true))
                .put("secure", dump(SecureStore.get(c).getAll(), true))
                .put("format", 1);
    }

    private static void load(SharedPreferences.Editor ed, JSONObject entries) throws Exception {
        if (entries == null) return;
        Iterator<String> it = entries.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k.startsWith(INTERNAL) || k.equals("secure_store_name")) continue;
            // 4.4.3: microphone listening is only turned on after the on-screen disclosure, never by a restore.
            if (k.equals("always_listening") || k.equals("wake_in_app")) continue;
            JSONObject t = entries.getJSONObject(k);
            switch (t.optString("t")) {
                case "s": ed.putString(k, t.getString("v")); break;
                case "b": ed.putBoolean(k, t.getBoolean("v")); break;
                case "i": ed.putInt(k, t.getInt("v")); break;
                case "l": ed.putLong(k, t.getLong("v")); break;
                case "f": ed.putFloat(k, (float) t.getDouble("v")); break;
                case "set": {
                    JSONArray a = t.getJSONArray("v");
                    Set<String> set = new HashSet<>();
                    for (int i = 0; i < a.length(); i++) set.add(a.getString(i));
                    ed.putStringSet(k, set);
                    break;
                }
                default: break;
            }
        }
    }

    /** Puts a backup's contents back. Returns how many secrets it held. */
    static int restore(Context c, JSONObject payload) throws Exception {
        SharedPreferences.Editor p = plain(c).edit();
        load(p, payload.optJSONObject("plain"));
        p.commit();
        SharedPreferences.Editor v = voice(c).edit();
        load(v, payload.optJSONObject("voice"));
        v.commit();
        SharedPreferences.Editor s = SecureStore.get(c).edit();
        load(s, payload.optJSONObject("secure"));
        s.commit();
        int n = 0;
        JSONObject pl = payload.optJSONObject("plain");
        if (pl != null) for (Iterator<String> it = pl.keys(); it.hasNext(); ) if (isSecretName(it.next())) n++;
        JSONObject se = payload.optJSONObject("secure");
        if (se != null) n += se.length();
        MicDoctor.log("Keys restored from backup (" + n + " secrets)");
        return n;
    }

    /** name, where, value — every non-empty secret on the phone. Values only for redaction and last-4 display. */
    static List<String[]> secrets(Context c) {
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, ?> e : plain(c).getAll().entrySet())
            if (isSecretName(e.getKey()) && e.getValue() instanceof String && !((String) e.getValue()).trim().isEmpty())
                out.add(new String[]{e.getKey(), "settings", ((String) e.getValue()).trim()});
        try {
            for (Map.Entry<String, ?> e : SecureStore.get(c).getAll().entrySet()) {
                String k = e.getKey();
                if (k == null || k.startsWith(INTERNAL) || k.startsWith("__androidx_security")) continue;
                if (e.getValue() instanceof String && !((String) e.getValue()).trim().isEmpty())
                    out.add(new String[]{k, "encrypted", ((String) e.getValue()).trim()});
            }
        } catch (Exception ignored) { }
        Collections.sort(out, (a, b) -> a[0].compareTo(b[0]));
        return out;
    }

    static List<String> secretValues(Context c) {
        List<String> out = new ArrayList<>();
        for (String[] s : secrets(c)) if (SECRET.matcher(s[0]).matches() || s[0].startsWith("live_key_") || s[0].startsWith("cam_pass_")) out.add(s[2]);
        return out;
    }

    /** "…abcd": the last four characters only. */
    static String last4(String v) {
        if (v == null || v.isEmpty()) return "not set";
        return v.length() < 8 ? "set (short)" : "\u2026" + v.substring(v.length() - 4);
    }

    /** The key store is empty: no AI key and no saved secrets (fresh install or wiped data). */
    static boolean storeEmpty(Context c) {
        for (String[] s : secrets(c)) if (isSecretName(s[0]) || s[0].startsWith("live_key_")) return false;
        return true;
    }

    // ---------------------------------------------------------------- saving

    static boolean configured(Context c) {
        try { return !SecureStore.get(c).getString(INTERNAL + "dk", "").isEmpty(); } catch (Exception e) { return false; }
    }

    static String statusLine(Context c) {
        SharedPreferences p = plain(c);
        if (!configured(c)) return "not set up" + (SecureStore.startedFresh() ? " · secure storage was reset: " + SecureStore.health() : "");
        long at = p.getLong(INTERNAL + "saved_at", 0);
        String where = p.getString(INTERNAL + "where", "");
        return "on, last saved " + (at == 0 ? "never" : new java.text.SimpleDateFormat("MMM d, h:mm a", Locale.US).format(new java.util.Date(at)))
                + (where.isEmpty() ? "" : " to " + where) + (p.getString(INTERNAL + "error", "").isEmpty() ? "" : " · last error: " + p.getString(INTERNAL + "error", ""));
    }

    /** A key changed: rewrite the backup a few seconds later (several changes in a row make one write). */
    static void changed(Context c) {
        Context app = c.getApplicationContext();
        long seq = ++changeSeq;
        main.postDelayed(() -> {
            if (seq != changeSeq || !configured(app)) return;
            io.execute(() -> saveNow(app));
        }, 4000);
    }

    /** Writes the backup with the stored key. Returns where it went, or an error line. Runs on a background thread. */
    static String saveNow(Context c) {
        try {
            SharedPreferences s = SecureStore.get(c);
            byte[] key = Base64.decode(s.getString(INTERNAL + "dk", ""), Base64.NO_WRAP);
            byte[] salt = Base64.decode(s.getString(INTERNAL + "salt", ""), Base64.NO_WRAP);
            if (key.length != 32 || salt.length < 8) return "Key backup isn't set up";
            return write(c, key, salt);
        } catch (Exception e) {
            plain(c).edit().putString(INTERNAL + "error", e.getClass().getSimpleName()).apply();
            MicDoctor.log("Key backup: save failed (" + e.getClass().getSimpleName() + ")");
            return "Couldn't save the key backup (" + e.getClass().getSimpleName() + ")";
        }
    }

    private static String write(Context c, byte[] key, byte[] salt) throws Exception {
        byte[] data = seal(key, salt, ITER, snapshot(c).toString().getBytes(StandardCharsets.UTF_8), Updater.version(c));
        // 1) The copy inside the app: Android's backup and phone-to-phone transfer carry this file (encrypted) and nothing else.
        File local = localMirror(c);
        local.getParentFile().mkdirs();
        try (FileOutputStream o = new FileOutputStream(local)) { o.write(data); }
        // 2) The copy he can see and keep: Documents/CallVarsAI (or the place he chose).
        String where = writeExternal(c, data);
        plain(c).edit().putLong(INTERNAL + "saved_at", System.currentTimeMillis()).putString(INTERNAL + "where", where)
                .putString(INTERNAL + "error", "").apply();
        MicDoctor.log("Key backup saved (" + where + ")");
        return where;
    }

    static File localMirror(Context c) { return new File(c.getFilesDir(), "keybackup/" + FILE_NAME); }

    private static String writeExternal(Context c, byte[] data) {
        SharedPreferences p = plain(c);
        ContentResolver cr = c.getContentResolver();
        String saf = p.getString(INTERNAL + "saf_uri", "");
        if (!saf.isEmpty()) {
            try (OutputStream o = cr.openOutputStream(Uri.parse(saf), "wt")) {
                if (o == null) throw new Exception("no stream");
                o.write(data);
                return "the file you chose";
            } catch (Exception e) {
                MicDoctor.log("Key backup: chosen location not writable any more; using Documents/CallVarsAI");
                p.edit().remove(INTERNAL + "saf_uri").apply();
            }
        }
        if (Build.VERSION.SDK_INT < 29) return "inside the app only (pick a place with Back up keys to keep a copy)";
        String mine = p.getString(INTERNAL + "ext_uri", "");
        if (!mine.isEmpty()) {
            try (OutputStream o = cr.openOutputStream(Uri.parse(mine), "wt")) {
                if (o == null) throw new Exception("no stream");
                o.write(data);
                return FOLDER + FILE_NAME;
            } catch (Exception e) {
                p.edit().remove(INTERNAL + "ext_uri").apply();
            }
        }
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, FILE_NAME);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER);
            Uri u = cr.insert(MediaStore.Files.getContentUri("external"), v);
            if (u == null) throw new Exception("insert refused");
            try (OutputStream o = cr.openOutputStream(u, "wt")) { if (o == null) throw new Exception("no stream"); o.write(data); }
            p.edit().putString(INTERNAL + "ext_uri", u.toString()).apply();
            return FOLDER + FILE_NAME;
        } catch (Exception e) {
            MicDoctor.log("Key backup: Documents folder refused the file (" + e.getClass().getSimpleName() + ")");
            return "inside the app only (Documents refused it; use Choose a place)";
        }
    }

    // ---------------------------------------------------------------- reading a backup

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private static byte[] read(Context c, Uri u) throws Exception {
        try (InputStream in = c.getContentResolver().openInputStream(u)) {
            if (in == null) throw new Exception("Couldn't open that file");
            return readAll(in);
        }
    }

    /** A backup this phone can read without asking: the in-app copy (also what Android restores) or one in Documents we can see. */
    static byte[] findBackup(Context c) {
        try {
            File f = localMirror(c);
            if (f.isFile() && f.length() > 20) try (InputStream in = new java.io.FileInputStream(f)) { return readAll(in); }
        } catch (Exception ignored) { }
        if (Build.VERSION.SDK_INT >= 29) {
            String[] cols = {MediaStore.MediaColumns._ID};
            try (Cursor cur = c.getContentResolver().query(MediaStore.Files.getContentUri("external"), cols,
                    MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND " + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                    new String[]{FOLDER + "%", "callvars-keys%"}, MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
                if (cur != null && cur.moveToFirst()) {
                    Uri u = android.content.ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), cur.getLong(0));
                    return read(c, u);
                }
            } catch (Exception ignored) { }
        }
        return null;
    }

    // ---------------------------------------------------------------- screens

    private static EditText pinField(Activity a, LinearLayout f, String hint) {
        EditText e = new EditText(a);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        f.addView(e);
        return e;
    }

    private static LinearLayout form(Activity a, String message) {
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(a, 20);
        f.setPadding(pad, Ui.dp(a, 8), pad, 0);
        if (message != null) f.addView(Ui.label(a, message, 14, 0xFF333333));
        return f;
    }

    /** Settings > Keys. afterRestore runs on the main thread after keys were restored or imported (reload the app). */
    static void settingsSection(Activity a, LinearLayout form, Runnable afterRestore) {
        Ui.header(form, "Keys (back up so you never type them again)");
        TextView st = Ui.note(form, "Key backup: " + statusLine(a) + ". Saved keys show only their last 4 characters.");
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Back up keys", 0xFF34C759, v -> backupDialog(a, () -> st.setText("Key backup: " + statusLine(a) + "."))),
                Ui.pill(a, "Restore my keys", 0xFF2D7FF9, v -> restoreMenu(a, afterRestore))));
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Import keys (file / paste)", 0xFF2D7FF9, v -> importMenu(a, afterRestore)),
                Ui.pill(a, "Show saved keys", 0xFF8E8E93, v -> showKeys(a))));
    }

    static void showKeys(Activity a) {
        StringBuilder b = new StringBuilder();
        for (String[] s : secrets(a)) b.append(s[0]).append("  ").append(last4(s[2])).append('\n');
        new AlertDialog.Builder(a).setTitle("Saved keys (last 4 only)")
                .setMessage(b.length() == 0 ? "No keys saved yet." : b.toString().trim())
                .setPositiveButton("OK", null).show();
    }

    /** Back up keys: pick a PIN, then save to Documents/CallVarsAI or a place he picks. */
    static void backupDialog(Activity a, Runnable after) {
        LinearLayout f = form(a, "Pick a PIN or passphrase (at least 4 characters). You'll need it to restore your keys after a "
                + "reinstall. Write it down: nobody can recover it, and the file can't be opened without it.");
        EditText pin = pinField(a, f, "PIN or passphrase");
        EditText again = pinField(a, f, "Same PIN again");
        f.addView(Ui.label(a, "\nThe backup holds your API keys, stream keys, tokens and settings, encrypted (AES-256). It updates "
                + "itself whenever a key changes.", 12, 0xFF666666));
        AlertDialog d = new AlertDialog.Builder(a).setTitle("Back up keys").setView(f)
                .setPositiveButton("Save to Documents", null)
                .setNeutralButton("Choose a place\u2026", null)
                .setNegativeButton("Cancel", null).create();
        d.setOnShowListener(x -> {
            View.OnClickListener go = btn -> {
                String p1 = pin.getText().toString(), p2 = again.getText().toString();
                if (p1.length() < 4) { pin.setError("At least 4 characters"); return; }
                if (!p1.equals(p2)) { again.setError("The two don't match"); return; }
                boolean choose = btn == d.getButton(AlertDialog.BUTTON_NEUTRAL);
                d.dismiss();
                Toast.makeText(a, "Locking your keys\u2026", Toast.LENGTH_SHORT).show();
                io.execute(() -> {
                    try {
                        byte[] salt = new byte[16];
                        new SecureRandom().nextBytes(salt);
                        byte[] key = derive(p1.toCharArray(), salt, ITER);
                        remember(a, key, salt);
                        if (choose) {
                            pendingKey = key; pendingSalt = salt; pendingAfter = after;
                            main.post(() -> {
                                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                        .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, FILE_NAME);
                                try { a.startActivityForResult(i, REQ_CREATE); }
                                catch (Exception e) { Toast.makeText(a, "No file picker on this phone", Toast.LENGTH_LONG).show(); }
                            });
                            return;
                        }
                        String where = write(a, key, salt);
                        int n = secrets(a).size();
                        main.post(() -> {
                            new AlertDialog.Builder(a).setTitle("Keys backed up")
                                    .setMessage("Saved " + n + " keys and your settings to " + where + ", locked with your PIN.\n\nAfter a reinstall, "
                                            + "open the app and tap Restore my keys (or Settings > Keys > Restore my keys), then enter the PIN. "
                                            + "From now on the backup updates itself when a key changes.")
                                    .setPositiveButton("OK", null).show();
                            if (after != null) after.run();
                        });
                    } catch (Exception e) {
                        main.post(() -> Toast.makeText(a, "Couldn't back up: " + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show());
                    }
                });
            };
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(go);
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(go);
        });
        d.show();
    }

    /** Keeps the PIN-derived key (encrypted, in the Keystore-backed store) so later changes re-save without asking. */
    private static void remember(Context c, byte[] key, byte[] salt) {
        SecureStore.get(c).edit().putString(INTERNAL + "dk", Base64.encodeToString(key, Base64.NO_WRAP))
                .putString(INTERNAL + "salt", Base64.encodeToString(salt, Base64.NO_WRAP)).commit();
    }

    /** Restore my keys: the backup this phone can see, or a file he picks. */
    static void restoreMenu(Activity a, Runnable after) {
        io.execute(() -> {
            byte[] found = findBackup(a);
            main.post(() -> {
                if (found != null) {
                    new AlertDialog.Builder(a).setTitle("Restore my keys")
                            .setMessage("Found your key backup. Enter its PIN to put your keys back.")
                            .setPositiveButton("Enter PIN", (d, w) -> askPin(a, found, after))
                            .setNeutralButton("Use another file", (d, w) -> pickBackup(a, after))
                            .setNegativeButton("Cancel", null).show();
                } else pickBackup(a, after);
            });
        });
    }

    private static void pickBackup(Activity a, Runnable after) {
        pendingAfter = after;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                        Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADocuments%2FCallVarsAI"));
            } catch (Exception ignored) { }
        }
        Toast.makeText(a, "Pick " + FILE_NAME + " (in Documents > CallVarsAI)", Toast.LENGTH_LONG).show();
        try { a.startActivityForResult(i, REQ_OPEN); }
        catch (Exception e) { Toast.makeText(a, "No file picker on this phone", Toast.LENGTH_LONG).show(); }
    }

    private static void askPin(Activity a, byte[] file, Runnable after) {
        LinearLayout f = form(a, "Enter the PIN or passphrase you picked when you backed up your keys.");
        EditText pin = pinField(a, f, "PIN or passphrase");
        AlertDialog d = new AlertDialog.Builder(a).setTitle("Restore my keys").setView(f)
                .setPositiveButton("Restore", null).setNegativeButton("Cancel", null).create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String p = pin.getText().toString();
            if (p.isEmpty()) return;
            d.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            io.execute(() -> {
                try {
                    Opened o = unseal(file, p.toCharArray());
                    int n = restore(a, new JSONObject(new String(o.plaintext, StandardCharsets.UTF_8)));
                    remember(a, o.key, o.salt);   // keep the same PIN for automatic updates
                    try { File lm = localMirror(a); lm.getParentFile().mkdirs(); try (FileOutputStream out = new FileOutputStream(lm)) { out.write(file); } } catch (Exception ignored) { }
                    plain(a).edit().putBoolean(INTERNAL + "offer_done", true).apply();
                    main.post(() -> {
                        d.dismiss();
                        Toast.makeText(a, "Restored " + n + " keys and your settings", Toast.LENGTH_LONG).show();
                        if (after != null) after.run();
                    });
                } catch (SecurityException e) {
                    main.post(() -> { d.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true); pin.setError("That PIN doesn't open this backup"); });
                } catch (Exception e) {
                    main.post(() -> { d.dismiss(); Toast.makeText(a, "Couldn't restore: " + MicDoctor.redact(String.valueOf(e.getMessage())), Toast.LENGTH_LONG).show(); });
                }
            });
        }));
        d.show();
    }

    /** At startup: when the key store is empty (fresh install, wiped data), offer Restore my keys. */
    static void offerRestoreAtStart(Activity a, Runnable after) {
        if (!storeEmpty(a)) return;
        io.execute(() -> {
            byte[] found = findBackup(a);
            boolean asked = plain(a).getBoolean(INTERNAL + "offer_done", false);
            if (found == null && asked) return;   // offered once on this install already, and nothing new to restore
            main.post(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                plain(a).edit().putBoolean(INTERNAL + "offer_done", true).apply();
                AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle("Restore my keys?");
                if (found != null) {
                    b.setMessage("Your keys aren't on this phone, but your key backup is. Enter its PIN to put every key back.")
                            .setPositiveButton("Restore my keys", (d, w) -> askPin(a, found, after));
                } else {
                    b.setMessage("No keys are saved in the app yet. If you backed them up (Documents/CallVarsAI/" + FILE_NAME
                            + "), restore them now. You can also paste a KEY=VALUE list.")
                            .setPositiveButton("Find my backup", (d, w) -> pickBackup(a, after));
                }
                b.setNeutralButton("Paste / import keys", (d, w) -> importMenu(a, after))
                        .setNegativeButton("Not now", null).show();
            });
        });
    }

    // ---------------------------------------------------------------- import KEY=VALUE

    /** Friendly names people keep in a text file, and where each goes ("s:" = encrypted store, else plain settings). */
    private static final String[][] NAMES = {
            {"OPENAI_API_KEY", "s:key"}, {"OPENAI_KEY", "s:key"}, {"OPENAI", "s:key"},
            {"GEMINI_API_KEY", "s:gemini_key"}, {"GEMINI_KEY", "s:gemini_key"}, {"GOOGLE_AI_KEY", "s:gemini_key"}, {"GEMINI", "s:gemini_key"},
            {"GITHUB_TOKEN", "s:github_token"}, {"GH_TOKEN", "s:github_token"}, {"GITHUB", "s:github_token"},
            {"BRAVE_API_KEY", "brave_key"}, {"BRAVE_KEY", "brave_key"},
            {"SIMLI_API_KEY", "simli_key"}, {"SIMLI_KEY", "simli_key"}, {"SIMLI_FACE_ID", "simli_face_id"},
            {"GOOGLE_CSE_KEY", "google_cse_key"}, {"GOOGLE_SEARCH_KEY", "google_cse_key"},
            {"GOOGLE_CSE_CX", "google_cse_cx"}, {"GOOGLE_CSE_ID", "google_cse_cx"},
            {"MAIL_USER", "mail_user"}, {"EMAIL", "mail_user"}, {"MAIL_PASS", "s:mail_pass"}, {"EMAIL_APP_PASSWORD", "s:mail_pass"},
            {"CALLVARS_EMAIL_APP_PASSWORD", "s:email_ar_pass"}, {"AUTOREPLY_APP_PASSWORD", "s:email_ar_pass"},
            {"REPLICATE_API_TOKEN", "s:replicate_token"}, {"REPLICATE_TOKEN", "s:replicate_token"},
            {"SEED_WORLD_API_KEY", "s:seed_world_key"}, {"SEEDWORLD_API_KEY", "s:seed_world_key"}, {"ARK_API_KEY", "s:seed_world_key"},   // 4.4.28
            {"FAL_KEY", "s:fal_key"}, {"FAL_API_KEY", "s:fal_key"}, {"FAL_AI_KEY", "s:fal_key"}, {"FALAI_KEY", "s:fal_key"}, {"FAL_AI_API_KEY", "s:fal_key"},   // 4.4.29
            {"SEED_WORLD_BASE_URL", "seed_world_base_url"}, {"SEED_WORLD_MODEL", "seed_world_model"},
            {"HF_TOKEN", "s:hf_token"}, {"HUGGINGFACE_TOKEN", "s:hf_token"},
            {"YOUTUBE_API_KEY", "s:live_yt_key"}, {"YOUTUBE_DATA_API_KEY", "s:live_yt_key"},
    };
    private static final String[] STREAM_IDS = {"tiktok", "instagram", "facebook", "x", "youtube", "twitch", "kick", "tagged", "custom"};

    /** Where a name goes: {prefsKey, "s" or "p"}; null when unknown. */
    static String[] target(Context c, String rawName) {
        String n = rawName.trim();
        String up = n.toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (String[] m : NAMES) if (m[0].equals(up)) return m[1].startsWith("s:") ? new String[]{m[1].substring(2), "s"} : new String[]{m[1], "p"};
        for (String id : STREAM_IDS) {
            String U = id.toUpperCase(Locale.ROOT);
            if (up.equals(U + "_STREAM_KEY") || up.equals(U + "_KEY") || up.equals(U + "_LIVE_KEY")) return new String[]{"live_key_" + id, "s"};
            if (up.equals(U + "_STREAM_URL") || up.equals(U + "_URL") || up.equals(U + "_SERVER")) return new String[]{"live_url_" + id, "s"};
        }
        String low = n.toLowerCase(Locale.ROOT);
        if (low.startsWith(INTERNAL) || low.isEmpty() || !low.matches("[a-z0-9_.]+")) return null;
        if (SecureStore.get(c).contains(low) || low.startsWith("live_") || low.startsWith("store_") || low.startsWith("cam_")
                || low.startsWith("ssh_") || low.equals("replicate_token") || low.equals("seed_world_key") || low.equals("fal_key") || low.equals("hf_token") || low.startsWith("wyze_"))
            return new String[]{low, "s"};
        if (plain(c).contains(low) || isSecretName(low)) return new String[]{low, "p"};
        return null;
    }

    /** Imports a KEY=VALUE (or KEY: VALUE) list. Returns a summary with last-4 only. */
    static String importText(Context c, String text) {
        if (text == null) return "Nothing to import.";
        SharedPreferences.Editor p = plain(c).edit();
        SharedPreferences.Editor s = SecureStore.get(c).edit();
        List<String> done = new ArrayList<>(), unknown = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            String l = line.trim();
            if (l.isEmpty() || l.startsWith("#") || l.startsWith("//")) continue;
            if (l.startsWith("export ")) l = l.substring(7).trim();
            int eq = l.indexOf('='), colon = l.indexOf(':');
            int cut = eq > 0 ? eq : colon > 0 && !l.substring(0, colon).contains("/") ? colon : -1;
            if (cut <= 0) continue;
            String name = l.substring(0, cut).trim();
            String value = l.substring(cut + 1).trim();
            if ((value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2) || (value.startsWith("'") && value.endsWith("'") && value.length() >= 2))
                value = value.substring(1, value.length() - 1);
            if (value.isEmpty()) continue;
            String[] t = target(c, name);
            if (t == null) { unknown.add(name); continue; }
            if ("s".equals(t[1])) s.putString(t[0], value); else p.putString(t[0], value);
            done.add(t[0] + " " + (t[0].contains("url") || t[0].equals("mail_user") || t[0].equals("google_cse_cx") ? "set" : last4(value)));
        }
        p.commit();
        s.commit();
        MicDoctor.log("Imported " + done.size() + " keys from a list" + (unknown.isEmpty() ? "" : " (" + unknown.size() + " names not recognized)"));
        StringBuilder b = new StringBuilder();
        b.append(done.isEmpty() ? "No keys found. Use lines like OPENAI_API_KEY=sk-..." : "Imported " + done.size() + ":\n");
        for (String d : done) b.append("  ").append(d).append('\n');
        if (!unknown.isEmpty()) b.append("\nNot recognized (skipped): ").append(String.join(", ", unknown));
        return b.toString().trim();
    }

    static void importMenu(Activity a, Runnable after) {
        String[] items = {"From a text file", "Paste from clipboard", "Type or paste here"};
        new AlertDialog.Builder(a).setTitle("Import keys")
                .setItems(items, (d, w) -> {
                    if (w == 0) {
                        pendingAfter = after;
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                        try { a.startActivityForResult(i, REQ_IMPORT); } catch (Exception e) { Toast.makeText(a, "No file picker on this phone", Toast.LENGTH_LONG).show(); }
                    } else if (w == 1) {
                        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                        ClipData clip = cm == null ? null : cm.getPrimaryClip();
                        CharSequence t = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).coerceToText(a);
                        finishImport(a, t == null ? "" : t.toString(), after, true);
                    } else {
                        LinearLayout f = form(a, "One per line, like:\nOPENAI_API_KEY=sk-...\nGEMINI_API_KEY=...\nTIKTOK_STREAM_KEY=...\nTIKTOK_STREAM_URL=rtmps://...");
                        EditText e = new EditText(a);
                        e.setMinLines(5);
                        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                        f.addView(e);
                        new AlertDialog.Builder(a).setTitle("Paste keys").setView(f)
                                .setPositiveButton("Import", (d2, w2) -> finishImport(a, e.getText().toString(), after, false))
                                .setNegativeButton("Cancel", null).show();
                    }
                }).show();
    }

    private static void finishImport(Activity a, String text, Runnable after, boolean fromClipboard) {
        io.execute(() -> {
            String summary = importText(a, text);
            main.post(() -> {
                AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle("Import keys").setMessage(summary)
                        .setPositiveButton("OK", (d, w) -> { if (after != null) after.run(); });
                if (fromClipboard && Build.VERSION.SDK_INT >= 28)
                    b.setNeutralButton("Clear clipboard", (d, w) -> {
                        try { ((ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE)).clearPrimaryClip(); } catch (Exception ignored) { }
                        if (after != null) after.run();
                    });
                b.show();
            });
        });
    }

    /** File pickers come back here (MainActivity.onActivityResult). */
    static boolean onActivityResult(Activity a, int request, int result, Intent data, Runnable afterDefault) {
        if (request != REQ_CREATE && request != REQ_OPEN && request != REQ_IMPORT) return false;
        Runnable after = pendingAfter != null ? pendingAfter : afterDefault;
        pendingAfter = null;
        Uri u = result == Activity.RESULT_OK && data != null ? data.getData() : null;
        if (u == null) { pendingKey = null; pendingSalt = null; return true; }
        if (request == REQ_CREATE) {
            try { a.getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); }
            catch (Exception ignored) { }
            plain(a).edit().putString(INTERNAL + "saf_uri", u.toString()).apply();
            byte[] key = pendingKey, salt = pendingSalt;
            pendingKey = null; pendingSalt = null;
            io.execute(() -> {
                String where;
                try { where = key == null ? saveNow(a) : write(a, key, salt); } catch (Exception e) { where = "error: " + e.getClass().getSimpleName(); }
                String w = where;
                main.post(() -> {
                    Toast.makeText(a, "Keys backed up to " + w, Toast.LENGTH_LONG).show();
                    if (after != null) after.run();
                });
            });
        } else if (request == REQ_OPEN) {
            io.execute(() -> {
                try {
                    byte[] file = read(a, u);
                    main.post(() -> askPin(a, file, after));
                } catch (Exception e) {
                    main.post(() -> Toast.makeText(a, "Couldn't open that file", Toast.LENGTH_LONG).show());
                }
            });
        } else {
            io.execute(() -> {
                try {
                    byte[] raw = read(a, u);
                    String text = new String(raw, StandardCharsets.UTF_8);
                    if (text.startsWith(MAGIC)) { main.post(() -> askPin(a, raw, after)); return; }   // they picked the encrypted backup
                    main.post(() -> finishImport(a, text, after, false));
                } catch (Exception e) {
                    main.post(() -> Toast.makeText(a, "Couldn't open that file", Toast.LENGTH_LONG).show());
                }
            });
        }
        return true;
    }
}
