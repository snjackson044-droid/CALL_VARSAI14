package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 4.4.22: Settings > Email. The inboxes CallVars watches: Add account (Gmail and Outlook sign in with one tap; Yahoo,
 * AOL and others with an app password, servers filled in from the address), per inbox Watch on/off, Auto-reply on/off
 * (off = Just tell me: a notification for new email from real people), Test with a plain answer, Sign in again / change
 * password, Remove, and the history of what came in and what CallVars replied.
 */
final class EmailScreen {
    static final String EXTRA_OPEN = "open_email_accounts";
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());

    private EmailScreen() {}

    static void open(Activity a) {
        Dialog[] dlg = new Dialog[1];
        LinearLayout form = Ui.page(a, "Email", dlg);
        Ui.note(form, "CallVars watches the inboxes switched on below every 15 minutes. For new email from real people he tells you "
                + "(Just tell me), or replies for you in the same thread when Auto-reply is on. He never answers newsletters, "
                + "no-reply senders, codes, or bank and payment alerts, and if someone asks about money, codes, addresses or "
                + "passwords he only says \u201C" + EmailRules.SAUL_LATER + "\u201D Only email that arrives after you add an inbox counts. "
                + "Passwords and sign-ins are stored encrypted on this phone.");
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        form.addView(list);
        Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> fill(a, list, refresh[0]);
        refresh[0].run();
        TextView status = Ui.note(form, "");
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "+ Add account", 0xFF2D7FF9, v -> addAccount(a, refresh[0])),
                Ui.pill(a, "Check now", 0xFF34C759, v -> {
                    status.setText("Checking your inboxes\u2026");
                    io.execute(() -> {
                        String r;
                        try { r = EmailAutoReply.runOnce(a.getApplicationContext(), true); }
                        catch (Throwable t) { r = "Couldn't check: " + t.getClass().getSimpleName(); }
                        String fr = r;
                        main.post(() -> { status.setText(fr); refresh[0].run(); });
                    });
                })));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "History", 0xFF5856D6, v -> history(a))));
    }

    // ---------- Account list ----------

    private static void fill(Activity a, LinearLayout list, Runnable refresh) {
        list.removeAllViews();
        List<EmailAccounts.Acct> all = EmailAccounts.all(a);
        Ui.header(list, "Your inboxes");
        if (all.isEmpty()) Ui.note(list, "None yet. Tap + Add account.");
        for (EmailAccounts.Acct acct : all) {
            TextView title = Ui.label(a, acct.label(), 16, 0xFF111111);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setPadding(0, Ui.dp(a, 12), 0, 0);
            list.addView(title);
            String how = EmailAccounts.AUTH_GOOGLE.equals(acct.auth) ? "Signed in with Google"
                    : EmailAccounts.AUTH_MICROSOFT.equals(acct.auth) ? "Signed in with Microsoft" : "App password";
            TextView st = Ui.note(list, how + (acct.status.isEmpty() ? "" : " \u00B7 " + Ui.clip(acct.status, 220)));
            android.widget.Switch watch = sw(a, list, "Watch this inbox", acct.enabled);
            android.widget.Switch auto = sw(a, list, "Auto-reply (off = Just tell me)", acct.autoReply);
            auto.setEnabled(acct.enabled);
            watch.setOnCheckedChangeListener((b, on) -> {
                EmailAccounts.Acct x = EmailAccounts.find(a, acct.id);
                if (x == null) return;
                x.enabled = on;
                EmailAccounts.update(a, x);
                auto.setEnabled(on);
                EmailAutoReply.scheduleSafely(a);
            });
            auto.setOnCheckedChangeListener((b, on) -> {
                EmailAccounts.Acct x = EmailAccounts.find(a, acct.id);
                if (x == null) return;
                if (on && !StoreAgent.aiReady(a)) Toast.makeText(a, "Auto-reply needs an AI key (Settings, AI service) to write replies.", Toast.LENGTH_LONG).show();
                x.autoReply = on;
                EmailAccounts.update(a, x);
                MicDoctor.log("Email: Auto-reply " + (on ? "on" : "off") + " for an inbox");
            });
            Button getPw = Ui.pill(a, "Get app password", 0xFFFF9500, v -> openUrl(a, EmailProviders.servers(acct.provider, acct.email).appPasswordUrl));
            getPw.setVisibility(View.GONE);
            Button test = Ui.pill(a, "Test", 0xFF34C759, null);
            test.setOnClickListener(v -> {
                st.setText("Testing\u2026");
                io.execute(() -> {
                    EmailAccounts.Acct x = EmailAccounts.find(a.getApplicationContext(), acct.id);
                    Object[] r = x == null ? new Object[]{false, "Removed."} : EmailAccounts.test(a.getApplicationContext(), x);
                    main.post(() -> {
                        st.setText((String) r[1]);
                        st.setTextColor((Boolean) r[0] ? 0xFF1E8E3E : 0xFFD93025);
                        boolean pwProblem = !(Boolean) r[0] && EmailAccounts.AUTH_PASSWORD.equals(acct.auth)
                                && !EmailProviders.servers(acct.provider, acct.email).appPasswordUrl.isEmpty();
                        getPw.setVisibility(pwProblem ? View.VISIBLE : View.GONE);
                    });
                });
            });
            Button again = Ui.pill(a, EmailAccounts.oauth(acct) ? "Sign in again" : "Change password", 0xFF2D7FF9, v -> {
                if (EmailAccounts.AUTH_GOOGLE.equals(acct.auth)) EmailOAuth.startGmail(a, acct.email, done(a, refresh));
                else if (EmailAccounts.AUTH_MICROSOFT.equals(acct.auth)) EmailOAuth.startOutlook(a, done(a, refresh));
                else passwordDialog(a, acct.provider, acct.email, null, refresh);
            });
            Button remove = Ui.pill(a, "Remove", 0xFFFF3B30, v -> new AlertDialog.Builder(a)
                    .setMessage("Stop watching " + acct.email + " and remove it from CallVars? Your mail itself isn't touched.")
                    .setPositiveButton("Remove", (d, w) -> { EmailAccounts.remove(a, acct.id); EmailAutoReply.scheduleSafely(a); refresh.run(); })
                    .setNegativeButton("Keep", null).show());
            list.addView(Ui.buttonRow(a, test, again, remove));
            list.addView(Ui.buttonRow(a, getPw));
        }
    }

    private static android.widget.Switch sw(Activity a, LinearLayout form, String label, boolean on) {
        android.widget.Switch s = new android.widget.Switch(a);
        s.setText(label);
        s.setTextColor(0xFF222222);
        s.setChecked(on);
        s.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 4));
        form.addView(s);
        return s;
    }

    // ---------- Adding ----------

    private static void addAccount(Activity a, Runnable refresh) {
        String[] names = {"Gmail", "Outlook / Hotmail / Live", "Yahoo", "AOL", "Other (iCloud, Zoho, any IMAP)"};
        new AlertDialog.Builder(a).setTitle("Add an email account").setItems(names, (d, which) -> {
            switch (which) {
                case 0: EmailOAuth.startGmail(a, done(a, refresh)); break;
                case 1: EmailOAuth.startOutlook(a, done(a, refresh)); break;
                case 2: passwordDialog(a, EmailProviders.YAHOO, "", null, refresh); break;
                case 3: passwordDialog(a, EmailProviders.AOL, "", null, refresh); break;
                default: passwordDialog(a, EmailProviders.OTHER, "", null, refresh); break;
            }
        }).setNegativeButton("Cancel", null).show();
    }

    /** After a one-tap sign-in: show the result; if it couldn't be used, offer the app-password route. */
    private static EmailOAuth.Done done(Activity a, Runnable refresh) {
        return (added, problem, offerPassword) -> {
            if (a.isFinishing()) return;
            refresh.run();
            EmailAutoReply.scheduleSafely(a);
            if (added != null) {
                new AlertDialog.Builder(a).setTitle(added.email)
                        .setMessage(problem == null ? "Connected \u2713 CallVars is watching this inbox and will tell you about new email "
                                + "from real people. Switch Auto-reply on below if you want him to answer for you." : problem)
                        .setPositiveButton("OK", null).show();
                return;
            }
            if (problem == null) return;
            AlertDialog.Builder b = new AlertDialog.Builder(a).setMessage(problem).setNegativeButton("OK", null);
            if (offerPassword) b.setPositiveButton("Use an app password", (d, w) -> passwordDialog(a,
                    problem.contains("Microsoft") || problem.contains("Outlook") ? EmailProviders.OUTLOOK : EmailProviders.GMAIL, "", null, refresh));
            b.show();
        };
    }

    /** Email + app password (+ servers for Other). Tests before saving; keeps the dialog open on a problem. */
    static void passwordDialog(Activity a, String provider, String email, String intro, Runnable refresh) {
        EmailProviders.Servers s0 = EmailProviders.servers(provider, email);
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0);
        String hint = intro != null ? intro
                : EmailProviders.YAHOO.equals(provider) || EmailProviders.AOL.equals(provider)
                ? s0.label + " needs an app password, not your normal password. Tap Get app password, sign in, make one named CallVars, copy it, and paste it below."
                : EmailProviders.GMAIL.equals(provider) ? "Paste a 16-letter Gmail app password (needs 2-Step Verification). Your normal password won't work."
                : EmailProviders.OUTLOOK.equals(provider) ? "Outlook.com only works with Sign in with Microsoft now. A work or school address that still allows app passwords can try here."
                : "Your email and its password (an app password if your provider has them). The servers fill in from the address; change them if your provider says otherwise.";
        Ui.note(f, hint);
        EditText em = Ui.field(f, "Email address", email, false);
        em.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        EditText pw = Ui.field(f, "App password", "", true);
        Button get = Ui.pill(a, "Get app password", 0xFFFF9500, null);
        f.addView(Ui.buttonRow(a, get));
        boolean other = EmailProviders.OTHER.equals(provider);
        EditText ih = null, ip = null, sh = null, sp = null;
        if (other) {
            ih = Ui.field(f, "Incoming (IMAP) server", s0.imapHost, false);
            ip = Ui.field(f, "IMAP port (SSL)", String.valueOf(s0.imapPort), false);
            sh = Ui.field(f, "Outgoing (SMTP) server", s0.smtpHost, false);
            sp = Ui.field(f, "SMTP port (587 or 465)", String.valueOf(s0.smtpPort), false);
            EditText fih = ih, fip = ip, fsh = sh, fsp = sp;
            em.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence x, int i, int j, int k) { }
                @Override public void onTextChanged(CharSequence x, int i, int j, int k) { }
                @Override public void afterTextChanged(Editable e) {
                    EmailProviders.Servers d = EmailProviders.detect(e.toString());
                    fih.setText(d.imapHost); fip.setText(String.valueOf(d.imapPort));
                    fsh.setText(d.smtpHost); fsp.setText(String.valueOf(d.smtpPort));
                }
            });
        }
        get.setOnClickListener(v -> {
            String url = EmailProviders.detect(em.getText().toString()).appPasswordUrl;
            if (url.isEmpty()) url = s0.appPasswordUrl;
            if (url.isEmpty()) Toast.makeText(a, "Look for \u201Capp passwords\u201D in your email provider's security settings.", Toast.LENGTH_LONG).show();
            else openUrl(a, url);
        });
        TextView result = Ui.note(f, "");
        ScrollView sv = new ScrollView(a);
        sv.addView(f);
        AlertDialog d = new AlertDialog.Builder(a).setTitle(email.isEmpty() ? "Add " + s0.label : email).setView(sv)
                .setPositiveButton("Add and test", null).setNegativeButton("Cancel", null).create();
        EditText fih = ih, fip = ip, fsh = sh, fsp = sp;
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String addr = em.getText().toString().trim().toLowerCase(Locale.ROOT);
            if (!addr.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) { result.setText("Type the full email address."); return; }
            String prov = other ? EmailProviders.providerFor(addr) : provider;
            String pass = EmailAccounts.cleanAppPassword(prov, pw.getText().toString());
            if (pass.isEmpty()) { result.setText("Paste the app password."); return; }
            EmailAccounts.Acct acct = EmailAccounts.create(addr, prov, EmailAccounts.AUTH_PASSWORD);
            if (other) {
                acct.imapHost = fih.getText().toString().trim();
                acct.smtpHost = fsh.getText().toString().trim();
                try { acct.imapPort = Integer.parseInt(fip.getText().toString().trim()); } catch (Exception e) { acct.imapPort = 993; }
                try { acct.smtpPort = Integer.parseInt(fsp.getText().toString().trim()); } catch (Exception e) { acct.smtpPort = 587; }
                acct.smtpSsl = acct.smtpPort == 465;
                if (acct.imapHost.isEmpty() || acct.smtpHost.isEmpty()) { result.setText("Fill in both server names."); return; }
            }
            // Same address already in the list: keep its id (its history and Auto-reply choice).
            for (EmailAccounts.Acct old : EmailAccounts.all(a)) if (old.email.equalsIgnoreCase(addr)) { acct.id = old.id; acct.addedAt = old.addedAt; acct.autoReply = old.autoReply; }
            result.setTextColor(0xFF666666);
            result.setText("Testing\u2026");
            d.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            android.content.Context app = a.getApplicationContext();
            io.execute(() -> {
                String oldPass = EmailAccounts.password(app, acct.id);
                EmailAccounts.setPassword(app, acct.id, pass);
                Object[] r = EmailAccounts.test(app, acct);
                if ((Boolean) r[0]) {
                    acct.status = (String) r[1];
                    EmailAccounts.put(app, acct);
                    EmailAutoReply.scheduleSafely(app);
                } else {
                    EmailAccounts.setPassword(app, acct.id, oldPass);           // keep what worked before
                }
                main.post(() -> {
                    if (!d.isShowing()) return;
                    d.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    if ((Boolean) r[0]) {
                        d.dismiss();
                        refresh.run();
                        Toast.makeText(a, addr + ": connected \u2713 Watching it now (Just tell me).", Toast.LENGTH_LONG).show();
                    } else {
                        result.setTextColor(0xFFD93025);
                        result.setText((String) r[1]);
                    }
                });
            });
        }));
        d.show();
    }

    private static void openUrl(Activity a, String url) {
        try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { Toast.makeText(a, url, Toast.LENGTH_LONG).show(); }
    }

    // ---------- History ----------

    static void history(Activity a) {
        LinearLayout form = Ui.page(a, "Email history", null);
        JSONArray h = EmailMonitor.history(a);
        if (h.length() == 0) Ui.note(form, "Nothing yet. New email from real people shows up here, with what CallVars replied.");
        SimpleDateFormat fmt = new SimpleDateFormat("MMM d, h:mm a", Locale.US);
        for (int i = h.length() - 1; i >= 0; i--) {
            JSONObject e = h.optJSONObject(i);
            if (e == null) continue;
            TextView top = Ui.label(a, fmt.format(new Date(e.optLong("t"))) + " \u00B7 " + EmailProviders.label(e.optString("provider"))
                    + " \u00B7 " + e.optString("acct"), 12, 0xFF0B5CD5);
            top.setPadding(0, Ui.dp(a, 14), 0, 0);
            form.addView(top);
            TextView t = Ui.label(a, e.optString("from") + "\n" + (e.optString("subject").isEmpty() ? "(no subject)" : e.optString("subject")), 15, 0xFF111111);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            form.addView(t);
            Ui.note(form, e.optString("snippet"));
            String action = e.optString("action");
            String reply = e.optString("reply");
            TextView act = Ui.label(a, "replied".equals(action) ? ChatReply.name(a) + " replied:\n" + reply
                    : "Told you" + (action.startsWith("told (") ? " " + action.substring(5) : "") + ", no reply sent", 13,
                    "replied".equals(action) ? 0xFF1E8E3E : 0xFF666666);
            form.addView(act);
        }
    }
}
