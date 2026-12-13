package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UserInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Remote: the user's own machines over SSH. Hosts and credentials live in encrypted storage. He can run a
 * command only after the user sees the exact command and host on screen and taps Run, every single time.
 */
final class RemoteAccess {
    private final Activity a;
    private final Features.Host sink;

    RemoteAccess(Activity a, Features.Host sink) {
        this.a = a;
        this.sink = sink;
    }

    private SharedPreferences store() { return SecureStore.get(a); }

    JSONArray hosts() {
        try {
            return new JSONArray(store().getString("ssh_hosts", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private void saveHosts(JSONArray h) { store().edit().putString("ssh_hosts", h.toString()).apply(); }

    /** For the AI: names and addresses only, never credentials. */
    String describeHosts() {
        JSONArray h = hosts();
        if (h.length() == 0) return "No machines yet. The user can add one in Settings > Remote machines.";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < h.length(); i++) {
            JSONObject o = h.optJSONObject(i);
            sb.append("- ").append(o.optString("name")).append(": ").append(o.optString("user")).append('@')
              .append(o.optString("host")).append(':').append(o.optInt("port", 22)).append('\n');
        }
        return sb.toString();
    }

    private JSONObject find(String name) {
        JSONArray h = hosts();
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() && h.length() == 1) return h.optJSONObject(0);
        for (int i = 0; i < h.length(); i++) {
            JSONObject o = h.optJSONObject(i);
            if (o.optString("name").equalsIgnoreCase(n) || o.optString("host").equalsIgnoreCase(n)) return o;
        }
        return null;
    }

    /** The AI tool: shows the exact command, waits for Run, then runs it and shows the output. */
    String run(String hostName, String command) throws Exception {
        if (command == null || command.trim().isEmpty()) return "No command given.";
        JSONObject h = find(hostName);
        if (h == null) return "No machine called '" + hostName + "'. Known machines:\n" + describeHosts();
        String where = h.optString("user") + "@" + h.optString("host") + ":" + h.optInt("port", 22);
        boolean ok = Approvals.ask(a, "Run this on " + h.optString("name") + "?",
                "Machine: " + where + "\n\nCommand (runs exactly as shown):\n\n" + command, "Run");
        if (!ok) return "The user didn't approve it, so the command was not run.";
        sink.status("Running on " + h.optString("name") + "...");
        String out = exec(h, command, 60);
        sink.showCode(h.optString("name") + " $ " + Ui.clip(command, 60), "shell", out);
        sink.status("");
        return "Output (shown on screen; summarize it in a sentence or two, don't read it all aloud):\n" + Ui.clip(out, 6000);
    }

    private String exec(JSONObject h, String command, int timeoutSec) throws Exception {
        JSch jsch = new JSch();
        File known = new File(a.getFilesDir(), "ssh_known_hosts");
        if (!known.exists()) known.createNewFile();
        jsch.setKnownHosts(known.getAbsolutePath());
        String key = h.optString("key", "").trim();
        if (!key.isEmpty()) {
            String pp = h.optString("passphrase", "");
            jsch.addIdentity(h.optString("name", "key"), key.getBytes(StandardCharsets.UTF_8), null,
                    pp.isEmpty() ? null : pp.getBytes(StandardCharsets.UTF_8));
        }
        Session s = jsch.getSession(h.optString("user"), h.optString("host"), h.optInt("port", 22));
        String pw = h.optString("password", "");
        if (!pw.isEmpty()) s.setPassword(pw);
        s.setConfig("StrictHostKeyChecking", "ask");
        s.setUserInfo(new UserInfo() {
            @Override public String getPassphrase() { return null; }
            @Override public String getPassword() { return pw.isEmpty() ? null : pw; }
            @Override public boolean promptPassword(String message) { return !pw.isEmpty(); }
            @Override public boolean promptPassphrase(String message) { return false; }
            @Override public boolean promptYesNo(String message) {
                // First connection to a machine (or a changed key): the user checks the fingerprint.
                return Approvals.ask(a, "Trust this machine?", message, "Trust");
            }
            @Override public void showMessage(String message) { sink.status(Ui.clip(message, 120)); }
        });
        s.connect(15000);
        try {
            ChannelExec ch = (ChannelExec) s.openChannel("exec");
            ch.setCommand(command);
            ch.setInputStream(null);
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            ch.setErrStream(err);
            InputStream in = ch.getInputStream();
            ch.connect(15000);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            long end = System.currentTimeMillis() + timeoutSec * 1000L;
            boolean timedOut = false;
            while (true) {
                while (in.available() > 0) {
                    int n = in.read(buf);
                    if (n < 0) break;
                    if (out.size() < 200_000) out.write(buf, 0, n);
                }
                if (ch.isClosed()) {
                    if (in.available() > 0) continue;
                    break;
                }
                if (System.currentTimeMillis() > end) { timedOut = true; break; }
                Thread.sleep(150);
            }
            int code = ch.getExitStatus();
            ch.disconnect();
            StringBuilder r = new StringBuilder(out.toString("UTF-8"));
            if (err.size() > 0) r.append(r.length() > 0 ? "\n" : "").append("[stderr]\n").append(err.toString("UTF-8"));
            r.append(timedOut ? "\n[stopped waiting after " + timeoutSec + " s]" : "\n[exit code " + code + "]");
            return r.toString();
        } finally {
            s.disconnect();
        }
    }

    // ---------- Settings page ----------

    void manage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Remote machines", d);
        Ui.note(form, "Your own computers and servers he can reach over SSH. Passwords and keys are stored encrypted on this "
                + "phone and never included in backups. Every command is shown to you first and runs only when you tap Run.");
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        form.addView(list);
        Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> {
            list.removeAllViews();
            JSONArray h = hosts();
            if (h.length() == 0) Ui.note(list, "No machines yet.");
            for (int i = 0; i < h.length(); i++) {
                JSONObject o = h.optJSONObject(i);
                int idx = i;
                LinearLayout row = new LinearLayout(a);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
                row.addView(Ui.label(a, o.optString("name") + "\n" + o.optString("user") + "@" + o.optString("host") + ":" + o.optInt("port", 22)
                        + (o.optString("key").isEmpty() ? " · password" : " · key"), 14, 0xFF111111), new LinearLayout.LayoutParams(0, -2, 1f));
                row.addView(Ui.pill(a, "Edit", 0xFF2D7FF9, v -> edit(idx, refresh[0])), new LinearLayout.LayoutParams(-2, Ui.dp(a, 36)));
                row.addView(Ui.pill(a, "Remove", 0xFFFF3B30, v -> {
                    JSONArray all = hosts();
                    all.remove(idx);
                    saveHosts(all);
                    refresh[0].run();
                }), new LinearLayout.LayoutParams(-2, Ui.dp(a, 36)));
                list.addView(row);
            }
        };
        refresh[0].run();
        form.addView(Ui.pill(a, "Add a machine", 0xFF34C759, v -> edit(-1, refresh[0])));
    }

    private void edit(int index, Runnable done) {
        JSONArray all = hosts();
        JSONObject o = index >= 0 ? all.optJSONObject(index) : new JSONObject();
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(a, 20);
        f.setPadding(p, 0, p, 0);
        EditText name = Ui.field(f, "Name (what you'll call it, like 'desktop')", o.optString("name"), false);
        EditText host = Ui.field(f, "Host or IP", o.optString("host"), false);
        EditText port = Ui.field(f, "Port", String.valueOf(o.optInt("port", 22)), false);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText user = Ui.field(f, "User", o.optString("user"), false);
        EditText pass = Ui.field(f, "Password (leave empty when using a key)", o.optString("password"), true);
        EditText key = Ui.field(f, "Private key (paste PEM/OpenSSH text; RSA or ECDSA)", o.optString("key"), false);
        key.setSingleLine(false);
        key.setMinLines(3);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText pp = Ui.field(f, "Key passphrase (optional)", o.optString("passphrase"), true);
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(f);
        new AlertDialog.Builder(a).setTitle(index >= 0 ? "Edit machine" : "Add a machine").setView(sv)
                .setPositiveButton("Save", (dd, w) -> {
                    try {
                        String n = name.getText().toString().trim();
                        String hst = host.getText().toString().trim();
                        String u = user.getText().toString().trim();
                        if (n.isEmpty() || hst.isEmpty() || u.isEmpty()) {
                            Toast.makeText(a, "Name, host and user are needed", Toast.LENGTH_LONG).show();
                            return;
                        }
                        int pt = 22;
                        try { pt = Integer.parseInt(port.getText().toString().trim()); } catch (Exception ignored) {}
                        JSONObject h = new JSONObject().put("name", n).put("host", hst).put("port", pt).put("user", u)
                                .put("password", pass.getText().toString()).put("key", key.getText().toString().trim())
                                .put("passphrase", pp.getText().toString());
                        JSONArray now = hosts();
                        if (index >= 0 && index < now.length()) now.put(index, h);
                        else now.put(h);
                        saveHosts(now);
                        done.run();
                    } catch (Exception e) {
                        Toast.makeText(a, "Couldn't save: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }
}
