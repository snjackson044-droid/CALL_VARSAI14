package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 4.4.26 Agent Browser "Saved logins": one username + password per site, kept in their own EncryptedSharedPreferences file
 * (AES-256-GCM, Android Keystore master key). The AI only ever sees an id, the site, a label and a masked username; when it
 * calls fill_login with an id, the app types the username and password straight into the page, and only on that site or
 * its subdomains. Values never go to the AI, the logs, diagnostics or the key backup. If the Keystore can't be opened, the
 * vault refuses to save rather than storing passwords in plain settings.
 */
final class LoginVault {
    static final class Login {
        String id = "", domain = "", label = "", username = "", password = "";
        String masked() { return mask(username); }
    }

    private static final String FILE = "callvars_logins", KEY = "logins";
    private static SharedPreferences store;
    private static volatile String health = "not opened yet";

    private LoginVault() {}

    static String health() { return health; }

    private static synchronized SharedPreferences store(Context c) {
        if (store != null) return store;
        Context app = c.getApplicationContext();
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                MasterKey key = new MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build();
                store = EncryptedSharedPreferences.create(app, FILE, key,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
                health = "ok";
                return store;
            } catch (Exception e) {
                health = "Android Keystore unavailable (" + e.getClass().getSimpleName() + ")";
                try { Thread.sleep(150L * (attempt + 1)); } catch (InterruptedException ignored) { }
            }
        }
        MicDoctor.log("Saved logins: " + health);
        return null;
    }

    static synchronized List<Login> all(Context c) {
        List<Login> out = new ArrayList<>();
        SharedPreferences p = store(c);
        if (p == null) return out;
        try {
            JSONArray a = new JSONArray(p.getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Login l = new Login();
                l.id = o.optString("id");
                l.domain = o.optString("domain");
                l.label = o.optString("label");
                l.username = o.optString("username");
                l.password = o.optString("password");
                out.add(l);
            }
        } catch (Exception e) {
            MicDoctor.log("Saved logins: couldn't read the list");
        }
        return out;
    }

    static Login get(Context c, String id) {
        if (id == null) return null;
        String want = id.trim().toLowerCase(Locale.ROOT);
        for (Login l : all(c)) if (l.id.equalsIgnoreCase(want)) return l;
        // An id the AI shortened to the site name: only when exactly one login is saved for it.
        Login only = null;
        int n = 0;
        for (Login l : all(c)) if (BrowserIntent.hostOf(l.domain).equals(BrowserIntent.hostOf(want))) { only = l; n++; }
        return n == 1 ? only : null;
    }

    private static synchronized boolean write(Context c, List<Login> list) {
        SharedPreferences p = store(c);
        if (p == null) return false;
        try {
            JSONArray a = new JSONArray();
            for (Login l : list) a.put(new JSONObject().put("id", l.id).put("domain", l.domain).put("label", l.label)
                    .put("username", l.username).put("password", l.password));
            return p.edit().putString(KEY, a.toString()).commit();
        } catch (Exception e) {
            return false;
        }
    }

    /** Adds or replaces (same id). Returns false when the Keystore can't be used. */
    static synchronized boolean save(Context c, Login l) {
        List<Login> list = all(c);
        l.domain = BrowserIntent.hostOf(l.domain);
        if (l.id == null || l.id.isEmpty()) l.id = newId(list, l.domain);
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) if (list.get(i).id.equals(l.id)) { list.set(i, l); replaced = true; }
        if (!replaced) list.add(l);
        return write(c, list);
    }

    static synchronized boolean delete(Context c, String id) {
        List<Login> list = all(c);
        boolean gone = list.removeIf(l -> l.id.equals(id));
        return gone && write(c, list);
    }

    private static String newId(List<Login> list, String domain) {
        String base = domain.replaceAll("^www\\.", "").replaceAll("\\..*$", "").replaceAll("[^a-z0-9]", "");
        if (base.isEmpty()) base = "login";
        for (int n = 1; ; n++) {
            String id = base + "-" + n;
            boolean used = false;
            for (Login l : list) if (l.id.equals(id)) used = true;
            if (!used) return id;
        }
    }

    /** s***@gmail.com / s***9 — enough for the user to know which account, nothing more. */
    static String mask(String u) {
        if (u == null || u.isEmpty()) return "(no username)";
        int at = u.indexOf('@');
        if (at > 0) return u.charAt(0) + "***" + u.substring(at);
        return u.length() <= 2 ? "***" : u.charAt(0) + "***" + u.charAt(u.length() - 1);
    }

    /** For the AI: ids, sites, labels and masked usernames. Never a password. */
    static String publicList(Context c) {
        List<Login> list = all(c);
        if (list.isEmpty()) return store(c) == null ? "Saved logins can't be opened on this phone right now (" + health + ")."
                : "No saved logins yet. The user adds them in the Agent Browser (Logins button) or Settings > Web > Saved logins.";
        StringBuilder sb = new StringBuilder("Saved logins (pass the id to browser_task / fill_login; you never see the password):\n");
        for (Login l : list) sb.append("- ").append(l.id).append(": ").append(l.domain)
                .append(l.label.isEmpty() ? "" : " (" + l.label + ")").append(", user ").append(l.masked()).append('\n');
        return sb.toString().trim();
    }

    // ---------- Screens ----------

    /** The Saved logins list: add, edit, delete. */
    static void manage(Activity a) {
        List<Login> list = all(a);
        List<String> items = new ArrayList<>();
        for (Login l : list) items.add(l.domain + (l.label.isEmpty() ? "" : " (" + l.label + ")") + " \u00B7 " + l.masked());
        items.add("+ Add a login");
        new AlertDialog.Builder(a).setTitle("Saved logins")
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    if (w == list.size()) edit(a, null, "");
                    else {
                        Login l = list.get(w);
                        new AlertDialog.Builder(a).setTitle(l.domain).setItems(new String[]{"Edit", "Delete"}, (d2, w2) -> {
                            if (w2 == 0) edit(a, l, "");
                            else new AlertDialog.Builder(a).setTitle("Delete the login for " + l.domain + "?")
                                    .setPositiveButton("Delete", (d3, w3) -> { delete(a, l.id); manage(a); })
                                    .setNegativeButton("Cancel", null).show();
                        }).show();
                    }
                })
                .setNegativeButton("Close", null).show();
    }

    /** Add or edit one login (domain prefilled from the page the Agent Browser is on). */
    static void edit(Activity a, Login existing, String domainHint) {
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(a, 20);
        f.setPadding(pad, Ui.dp(a, 8), pad, 0);
        EditText dom = new EditText(a), lab = new EditText(a), user = new EditText(a), pass = new EditText(a);
        dom.setHint("Site, like github.com");
        dom.setSingleLine(true);
        dom.setText(existing != null ? existing.domain : BrowserIntent.hostOf(domainHint));
        lab.setHint("Label (optional), like work");
        lab.setSingleLine(true);
        if (existing != null) lab.setText(existing.label);
        user.setHint("Username or email");
        user.setSingleLine(true);
        user.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        if (existing != null) user.setText(existing.username);
        pass.setHint(existing != null ? "Password (leave empty to keep it)" : "Password");
        pass.setSingleLine(true);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        f.addView(dom);
        f.addView(lab);
        f.addView(user);
        f.addView(pass);
        new AlertDialog.Builder(a).setTitle(existing == null ? "Add a login" : "Edit login").setView(f)
                .setMessage("Kept encrypted on this phone. CallVars fills it into that site for you and never sees or says the password.")
                .setPositiveButton("Save", (d, w) -> {
                    String site = BrowserIntent.hostOf(dom.getText().toString());
                    if (site.isEmpty() || !site.contains(".")) { android.widget.Toast.makeText(a, "Type the site, like github.com", android.widget.Toast.LENGTH_LONG).show(); return; }
                    Login l = existing != null ? existing : new Login();
                    l.domain = site;
                    l.label = lab.getText().toString().trim();
                    l.username = user.getText().toString().trim();
                    String pw = pass.getText().toString();
                    if (!pw.isEmpty() || existing == null) l.password = pw;
                    boolean ok = save(a, l);
                    android.widget.Toast.makeText(a, ok ? "Saved login " + l.id : "Couldn't save: " + health, android.widget.Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Cancel", null).show();
    }
}
