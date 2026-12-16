package com.snjackson.callvars;

import android.accounts.Account;
import android.content.Context;
import android.content.SharedPreferences;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.Tasks;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import javax.mail.Folder;
import javax.mail.Session;
import javax.mail.Store;
import javax.mail.Transport;

/**
 * 4.4.22: the email accounts CallVars watches (Gmail, Outlook/Hotmail, Yahoo, AOL, iCloud, Zoho, any IMAP). The list
 * (address, provider, servers, on/off, Auto-reply or Just tell me, when added) is in the plain settings; passwords and
 * Microsoft refresh tokens only in the encrypted store (SecureStore). Gmail signs in with the phone's Google account
 * (Play services authorization, scope https://mail.google.com/, XOAUTH2 to IMAP/SMTP). Outlook signs in with Microsoft
 * (OAuth PKCE, needs EmailOAuth.OUTLOOK_CLIENT_ID). Everything else uses an app password.
 */
final class EmailAccounts {
    static final String PREF_LIST = "email_accounts", PREF_MIGRATED = "email_accounts_migrated_4422";
    static final String AUTH_PASSWORD = "password", AUTH_GOOGLE = "google", AUTH_MICROSOFT = "microsoft";
    static final String GMAIL_SCOPE = "https://mail.google.com/";
    private static final String SECRET_PASS = "email_acct_pass_", SECRET_REFRESH = "email_acct_token_";

    /** One watched inbox. */
    static final class Acct {
        String id, email, provider, auth, imapHost, smtpHost, status = "";
        int imapPort, smtpPort;
        boolean smtpSsl, enabled = true, autoReply;
        long addedAt;
        /** 4.4.23: only for the old single Settings email (not saved in the list): its app password, kept in memory. */
        transient String legacySecret;

        String label() { return EmailProviders.label(provider) + " \u00B7 " + email; }

        JSONObject json() throws Exception {
            return new JSONObject().put("id", id).put("email", email).put("provider", provider).put("auth", auth)
                    .put("imapHost", imapHost).put("imapPort", imapPort).put("smtpHost", smtpHost).put("smtpPort", smtpPort)
                    .put("smtpSsl", smtpSsl).put("enabled", enabled).put("autoReply", autoReply).put("addedAt", addedAt).put("status", status);
        }

        static Acct of(JSONObject o) {
            Acct a = new Acct();
            a.id = o.optString("id"); a.email = o.optString("email"); a.provider = o.optString("provider", EmailProviders.OTHER);
            a.auth = o.optString("auth", AUTH_PASSWORD); a.imapHost = o.optString("imapHost"); a.imapPort = o.optInt("imapPort", 993);
            a.smtpHost = o.optString("smtpHost"); a.smtpPort = o.optInt("smtpPort", 587); a.smtpSsl = o.optBoolean("smtpSsl", false);
            a.enabled = o.optBoolean("enabled", true); a.autoReply = o.optBoolean("autoReply", false);
            a.addedAt = o.optLong("addedAt", System.currentTimeMillis()); a.status = o.optString("status", "");
            return a;
        }
    }

    private EmailAccounts() {}

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("callvars", Context.MODE_PRIVATE); }

    /** New account with servers from its domain. Watching on, Just tell me (Auto-reply off) until he switches it on. */
    static Acct create(String email, String provider, String auth) {
        Acct a = new Acct();
        a.id = UUID.randomUUID().toString().substring(0, 8);
        a.email = email.trim().toLowerCase(Locale.ROOT);
        a.provider = provider == null ? EmailProviders.providerFor(a.email) : provider;
        EmailProviders.Servers s = EmailProviders.servers(a.provider, a.email);
        a.imapHost = s.imapHost; a.imapPort = s.imapPort; a.smtpHost = s.smtpHost; a.smtpPort = s.smtpPort; a.smtpSsl = s.smtpSsl;
        a.auth = auth;
        a.enabled = true;
        a.autoReply = false;
        a.addedAt = System.currentTimeMillis();
        return a;
    }

    static synchronized List<Acct> all(Context c) {
        migrate(c);
        List<Acct> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs(c).getString(PREF_LIST, "[]"));
            for (int i = 0; i < arr.length(); i++) out.add(Acct.of(arr.getJSONObject(i)));
        } catch (Exception ignored) { }
        return out;
    }

    static synchronized void saveAll(Context c, List<Acct> list) {
        JSONArray arr = new JSONArray();
        for (Acct a : list) try { arr.put(a.json()); } catch (Exception ignored) { }
        prefs(c).edit().putString(PREF_LIST, arr.toString()).commit();
    }

    static synchronized Acct find(Context c, String id) {
        for (Acct a : all(c)) if (a.id.equals(id)) return a;
        return null;
    }

    /** Adds or replaces (same address replaces, keeping its id and history). */
    static synchronized Acct put(Context c, Acct acct) {
        List<Acct> list = all(c);
        for (int i = 0; i < list.size(); i++) {
            Acct old = list.get(i);
            if (old.id.equals(acct.id) || old.email.equalsIgnoreCase(acct.email)) {
                if (!old.id.equals(acct.id)) { acct.id = old.id; acct.addedAt = old.addedAt; acct.autoReply = old.autoReply; }
                list.set(i, acct);
                saveAll(c, list);
                return acct;
            }
        }
        list.add(acct);
        saveAll(c, list);
        return acct;
    }

    static synchronized void update(Context c, Acct acct) {
        List<Acct> list = all(c);
        for (int i = 0; i < list.size(); i++) if (list.get(i).id.equals(acct.id)) list.set(i, acct);
        saveAll(c, list);
    }

    static synchronized void remove(Context c, String id) {
        List<Acct> list = all(c);
        for (int i = list.size() - 1; i >= 0; i--) if (list.get(i).id.equals(id)) list.remove(i);
        saveAll(c, list);
        SecureStore.get(c).edit().remove(SECRET_PASS + id).remove(SECRET_REFRESH + id).apply();
        prefs(c).edit().remove("email_seen_" + id).remove("email_threads_" + id).apply();
    }

    static boolean anyEnabled(Context c) {
        for (Acct a : all(c)) if (a.enabled) return true;
        return false;
    }

    static List<String> ownAddresses(Context c) {
        List<String> out = new ArrayList<>();
        for (Acct a : all(c)) out.add(a.email);
        String mu = prefs(c).getString("mail_user", "");
        if (mu != null && mu.contains("@")) out.add(mu.trim().toLowerCase(Locale.ROOT));
        return out;
    }

    // ---------- Secrets ----------

    static void setPassword(Context c, String id, String pass) {
        String p = pass == null ? "" : pass.trim();
        if (p.isEmpty()) SecureStore.get(c).edit().remove(SECRET_PASS + id).apply();
        else SecureStore.get(c).edit().putString(SECRET_PASS + id, p).apply();
    }

    static String password(Context c, String id) {
        String p = SecureStore.get(c).getString(SECRET_PASS + id, "");
        return p == null ? "" : p.trim();
    }

    static void setRefreshToken(Context c, String id, String token) {
        SecureStore.get(c).edit().putString(SECRET_REFRESH + id, token == null ? "" : token).apply();
    }

    static String refreshToken(Context c, String id) {
        String t = SecureStore.get(c).getString(SECRET_REFRESH + id, "");
        return t == null ? "" : t;
    }

    /** App passwords are typed with spaces by Google/Yahoo ("abcd efgh ..."): those spaces aren't part of it. */
    static String cleanAppPassword(String provider, String p) {
        if (p == null) return "";
        String t = p.trim();
        if (EmailProviders.GMAIL.equals(provider) || EmailProviders.YAHOO.equals(provider) || EmailProviders.AOL.equals(provider)
                || EmailProviders.ICLOUD.equals(provider)) t = t.replace(" ", "");
        return t;
    }

    // ---------- Migration from the 4.4.5 single account ----------

    /** First start of 4.4.22: the 4.4.5 single Gmail auto-reply account (if it was set up) becomes the first list entry. */
    static synchronized void migrate(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean(PREF_MIGRATED, false)) return;
        p.edit().putBoolean(PREF_MIGRATED, true).commit();
        try {
            boolean wasOn = p.getBoolean(EmailAutoReply.PREF_ON, false);
            String oldPass = SecureStore.get(c).getString(EmailAutoReply.SECRET_PASS, "");
            if (oldPass == null) oldPass = "";
            String addr = EmailAutoReply.address(c);
            if (oldPass.trim().isEmpty()) {
                // 4.4.7 used the Accounts app password when the auto-reply address matched it.
                String mu = p.getString("mail_user", "");
                if (mu != null && mu.trim().equalsIgnoreCase(addr)) {
                    String mp = Secrets.get(c, Secrets.MAIL_PASS);
                    oldPass = mp == null ? "" : mp;
                }
            }
            if (!wasOn && oldPass.trim().isEmpty()) return;      // never set up: nothing to carry over
            JSONArray arr = new JSONArray(p.getString(PREF_LIST, "[]"));
            Acct a = create(addr, null, AUTH_PASSWORD);
            a.enabled = wasOn;
            a.autoReply = wasOn;                                  // 4.4.5 answered every email: keep doing that
            long since = p.getLong(EmailAutoReply.PREF_SINCE, 0);
            a.addedAt = since > 0 ? since : System.currentTimeMillis();
            arr.put(a.json());
            p.edit().putString(PREF_LIST, arr.toString()).commit();
            if (!oldPass.trim().isEmpty()) setPassword(c, a.id, cleanAppPassword(a.provider, oldPass));
            MicDoctor.log("Email: moved the 4.4.5 auto-reply account into the accounts list");
        } catch (Exception e) {
            MicDoctor.log("Email: couldn't move the old auto-reply account (" + e.getClass().getSimpleName() + ")");
        }
    }

    // ---------- 4.4.27: main Google account is now snjackson045@gmail.com ----------

    /** Addresses linked with Google sign-in (the Gmail one-tap), lower case. */
    static List<String> googleLinked(Context c) {
        List<String> out = new ArrayList<>();
        for (Acct a : all(c)) if (AUTH_GOOGLE.equals(a.auth)) out.add(a.email.trim().toLowerCase(Locale.ROOT));
        return out;
    }

    /**
     * Once, on the first start of 4.4.27: a saved default email setting (Settings email address, auto-reply address) that is
     * snjackson044@gmail.com moves to snjackson045@gmail.com, unless 044 is linked with Google sign-in or has its own saved
     * password there. Linked accounts in the list are never touched or removed.
     */
    static synchronized void migrateOwnerAccount(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean(OwnerAccount.PREF_MIGRATED, false)) return;
        try {
            List<String> linked = googleLinked(c);
            SharedPreferences.Editor ed = p.edit();
            int moved = 0;
            String mp = Secrets.get(c, Secrets.MAIL_PASS);
            String mu = OwnerAccount.migratedDefault(p.getString("mail_user", ""), linked, mp != null && !mp.trim().isEmpty());
            if (mu != null) { ed.putString("mail_user", mu); moved++; }
            String arPass = SecureStore.get(c).getString(EmailAutoReply.SECRET_PASS, "");
            String ar = OwnerAccount.migratedDefault(p.getString(EmailAutoReply.PREF_ADDR, ""), linked, arPass != null && !arPass.trim().isEmpty());
            if (ar != null) { ed.putString(EmailAutoReply.PREF_ADDR, ar); moved++; }
            ed.putBoolean(OwnerAccount.PREF_MIGRATED, true).commit();
            if (moved > 0) MicDoctor.log("Email: default address moved to the main Google account (" + moved + " setting" + (moved == 1 ? "" : "s") + ")");
        } catch (Exception e) {
            MicDoctor.log("Email: couldn't move the default address (" + e.getClass().getSimpleName() + ")");
        }
    }

    // ---------- 4.4.23: accounts for the chat's email tools ----------

    static final String LEGACY_ID = "legacy";

    /**
     * Every account in the list, plus the old single Settings email (Email address + app password + provider domain) when
     * it is filled in and not already in the list. That one is never saved to the list (migration stays as in 4.4.22).
     */
    static List<Acct> forChat(Context c) {
        List<Acct> out = all(c);
        try {
            SharedPreferences p = prefs(c);
            String mu = p.getString("mail_user", "");
            mu = mu == null ? "" : mu.trim().toLowerCase(Locale.ROOT);
            String mp = Secrets.get(c, Secrets.MAIL_PASS);
            mp = mp == null ? "" : mp.replace(" ", "").trim();
            if (mu.contains("@") && !mp.isEmpty()) {
                for (Acct a : out) if (a.email.equalsIgnoreCase(mu)) return out;
                String host = p.getString("mail_host", "");
                host = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
                Acct a = create(mu, null, AUTH_PASSWORD);
                if (!host.isEmpty() && !host.equals(EmailProviders.domainOf(mu))) {
                    // 4.4.5-4.4.21 used imap.<domain> / smtp.<domain> from the "Email provider domain" field.
                    String prov = EmailProviders.providerFor("x@" + host);
                    EmailProviders.Servers s = EmailProviders.servers(prov, "x@" + host);
                    a.provider = prov;
                    a.imapHost = s.imapHost; a.imapPort = s.imapPort; a.smtpHost = s.smtpHost; a.smtpPort = s.smtpPort; a.smtpSsl = s.smtpSsl;
                }
                a.id = LEGACY_ID;
                a.enabled = false;
                a.legacySecret = mp;
                out.add(a);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** What EmailSetup needs to know about this account (whether a password or token is saved, never the value). */
    static EmailSetup.Entry entry(Context c, Acct a) {
        boolean pass = (a.legacySecret != null && !a.legacySecret.isEmpty()) || !password(c, a.id).isEmpty();
        boolean token = AUTH_MICROSOFT.equals(a.auth) && !refreshToken(c, a.id).isEmpty();
        return new EmailSetup.Entry(a.email, a.provider, a.auth, pass, token);
    }

    static List<EmailSetup.Entry> entries(Context c, List<Acct> list) {
        List<EmailSetup.Entry> out = new ArrayList<>();
        for (Acct a : list) out.add(entry(c, a));
        return out;
    }

    /** True when a failure means this account's sign-in doesn't work (so the next account may be tried). */
    static boolean authProblem(Exception e) {
        if (e instanceof NeedsSignIn || e instanceof javax.mail.AuthenticationFailedException) return true;
        String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        return m.contains("authenticate failed") || m.contains("invalid credentials") || m.contains("535") || m.contains("authentication failed");
    }

    /** Sends one email from this account over its SMTP (same transport as auto-reply). inReplyTo threads it when given. */
    static void sendMail(Acct a, String secret, String to, String subject, String body, String inReplyTo) throws Exception {
        Object[] st = openTransport(a, secret);
        Session s = (Session) st[0];
        Transport t = (Transport) st[1];
        try {
            javax.mail.internet.MimeMessage m = new javax.mail.internet.MimeMessage(s);
            m.setFrom(new javax.mail.internet.InternetAddress(a.email));
            m.setRecipients(javax.mail.Message.RecipientType.TO, javax.mail.internet.InternetAddress.parse(to));
            m.setSubject(subject, "UTF-8");
            m.setText(body, "UTF-8");
            if (inReplyTo != null && !inReplyTo.trim().isEmpty()) {
                m.setHeader("In-Reply-To", inReplyTo.trim());
                m.setHeader("References", inReplyTo.trim());
            }
            m.setSentDate(new java.util.Date());
            m.saveChanges();
            t.sendMessage(m, m.getAllRecipients());
        } finally {
            try { t.close(); } catch (Exception ignored) { }
        }
    }

    // ---------- Sign-in tokens ----------

    /** Thrown when Google or Microsoft needs him to tap Sign in again (consent expired or was removed). */
    static final class NeedsSignIn extends Exception {
        NeedsSignIn(String m) { super(m); }
    }

    /** The secret for IMAP/SMTP: the app password, or a fresh OAuth access token. Call off the main thread. */
    static String secretFor(Context c, Acct a) throws Exception {
        if (a.legacySecret != null && !a.legacySecret.isEmpty()) return a.legacySecret;
        if (AUTH_GOOGLE.equals(a.auth)) return googleToken(c, a.email);
        if (AUTH_MICROSOFT.equals(a.auth)) return EmailOAuth.microsoftAccessToken(c, a);
        String p = password(c, a.id);
        if (p.isEmpty()) throw new NeedsSignIn("No password saved for " + a.email + ".");
        return p;
    }

    /** Gmail access token for this Google account on the phone, without any screen (consent was given when it was added). */
    static String googleToken(Context c, String email) throws Exception {
        AuthorizationRequest req = AuthorizationRequest.builder()
                .setRequestedScopes(Collections.singletonList(new Scope(GMAIL_SCOPE)))
                .setAccount(new Account(email, "com.google")).build();
        AuthorizationResult r = Tasks.await(Identity.getAuthorizationClient(c.getApplicationContext()).authorize(req), 30, TimeUnit.SECONDS);
        if (r.hasResolution() || r.getAccessToken() == null)
            throw new NeedsSignIn("Google wants you to sign in to " + email + " again (Settings > Email > Sign in).");
        return r.getAccessToken();
    }

    // ---------- Connections ----------

    static boolean oauth(Acct a) { return AUTH_GOOGLE.equals(a.auth) || AUTH_MICROSOFT.equals(a.auth); }

    static Store openStore(Acct a, String secret) throws Exception {
        Properties props = new Properties();
        props.put("mail.imaps.host", a.imapHost);
        props.put("mail.imaps.port", String.valueOf(a.imapPort));
        props.put("mail.imaps.ssl.enable", "true");
        props.put("mail.imaps.peek", "true");                // reading never marks his mail read
        props.put("mail.imaps.timeout", "20000");
        props.put("mail.imaps.connectiontimeout", "20000");
        if (oauth(a)) { props.put("mail.imaps.auth.mechanisms", "XOAUTH2"); props.put("mail.imaps.sasl.enable", "false"); }
        Store store = Session.getInstance(props).getStore("imaps");
        store.connect(a.imapHost, a.imapPort, a.email, secret);
        return store;
    }

    /** Opens an SMTP transport, trying the provider's port first, then the other of 587 / 465. Caller closes it. */
    static Object[] openTransport(Acct a, String secret) throws Exception {
        int first = a.smtpPort, second = first == 465 ? 587 : 465;
        Exception last = null;
        for (int port : new int[]{first, second}) {
            boolean ssl = port == 465;
            String proto = ssl ? "smtps" : "smtp";
            Properties props = new Properties();
            props.put("mail." + proto + ".host", a.smtpHost);
            props.put("mail." + proto + ".port", String.valueOf(port));
            props.put("mail." + proto + ".auth", "true");
            if (ssl) props.put("mail.smtps.ssl.enable", "true");
            else { props.put("mail.smtp.starttls.enable", "true"); props.put("mail.smtp.starttls.required", "true"); }
            if (oauth(a)) props.put("mail." + proto + ".auth.mechanisms", "XOAUTH2");
            props.put("mail." + proto + ".timeout", "20000");
            props.put("mail." + proto + ".connectiontimeout", "20000");
            Session s = Session.getInstance(props);
            Transport t = s.getTransport(proto);
            try {
                t.connect(a.smtpHost, port, a.email, secret);
                return new Object[]{s, t};
            } catch (javax.mail.AuthenticationFailedException auth) {
                try { t.close(); } catch (Exception ignored) { }
                throw auth;                                  // wrong password: the other port won't help
            } catch (Exception e) {
                last = e;
                try { t.close(); } catch (Exception ignored) { }
            }
        }
        throw last == null ? new Exception("couldn't reach the mail server") : last;
    }

    /** The Test button: signs in to the inbox and the outgoing server. Returns {ok, message}. Off the main thread. */
    static Object[] test(Context c, Acct a) {
        String secret;
        try { secret = secretFor(c, a); }
        catch (NeedsSignIn n) { return new Object[]{false, n.getMessage()}; }
        catch (Exception e) { return new Object[]{false, describe(c, a, e)}; }
        Store store = null;
        int count;
        try {
            store = openStore(a, secret);
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            count = inbox.getMessageCount();
            inbox.close(false);
        } catch (Exception e) {
            return new Object[]{false, describe(c, a, e)};
        } finally {
            try { if (store != null) store.close(); } catch (Exception ignored) { }
        }
        try {
            Object[] st = openTransport(a, secret);
            try { ((Transport) st[1]).close(); } catch (Exception ignored) { }
        } catch (Exception e) {
            return new Object[]{false, "Reading works (" + count + " emails in the inbox), but sending doesn't: " + describe(c, a, e)};
        }
        return new Object[]{true, "Connected \u2713 Reading and sending work (" + count + " emails in the inbox)."};
    }

    /** One plain-words explanation for a failure on this account. */
    static String describe(Context c, Acct a, Exception ex) {
        if (ex instanceof NeedsSignIn) return ex.getMessage();
        String m = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
        String name = EmailProviders.label(a.provider);
        if (ex instanceof javax.mail.AuthenticationFailedException || m.contains("authenticate failed") || m.contains("invalid credentials")
                || m.contains("535") || m.contains("authentication failed")) {
            if (AUTH_GOOGLE.equals(a.auth)) return "Gmail refused the Google sign-in for " + a.email + ". Tap Sign in with Google again in Settings > Email accounts.";
            if (oauth(a)) return name + " refused the sign-in for " + a.email + ". Tap Sign in again.";
            if (m.contains("imap") && (m.contains("disabled") || m.contains("not enabled")))
                return "IMAP is turned off for " + a.email + ". Turn it on in " + name + "'s mail settings, then Test again.";
            return EmailProviders.passwordRejected(a.provider, a.email);
        }
        if (m.contains("imap access is disabled") || m.contains("imap is disabled") || m.contains("enable imap"))
            return "IMAP is turned off for " + a.email + ". Turn it on in " + name + "'s mail settings, then Test again.";
        if (ex instanceof java.net.UnknownHostException || m.contains("unknownhost") || m.contains("unable to resolve") || m.contains("couldn't connect to host"))
            return "Couldn't reach " + a.imapHost + ". Check the internet connection" + (EmailProviders.OTHER.equals(a.provider) ? " and the server name" : "") + ".";
        if (ex instanceof java.net.SocketTimeoutException || m.contains("timed out") || m.contains("timeout"))
            return name + " didn't answer in time. Check the connection and try again.";
        if (ex instanceof javax.mail.MessagingException && ex.getCause() instanceof java.net.ConnectException)
            return "Couldn't connect to " + name + " (the network may block mail ports).";
        return "Couldn't connect: " + EmailAutoReply.safe(c, ex);
    }

    // ---------- Small HTTP helper (OAuth) ----------

    static JSONObject postForm(String url, String... kv) throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (body.length() > 0) body.append('&');
            body.append(URLEncoder.encode(kv[i], "UTF-8")).append('=').append(URLEncoder.encode(kv[i + 1], "UTF-8"));
        }
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(20000);
        h.setReadTimeout(20000);
        h.setRequestMethod("POST");
        h.setDoOutput(true);
        h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream os = h.getOutputStream()) { os.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = h.getResponseCode();
        InputStream in = code >= 400 ? h.getErrorStream() : h.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (in != null) { byte[] buf = new byte[8192]; int n; while ((n = in.read(buf)) > 0) bo.write(buf, 0, n); in.close(); }
        JSONObject o;
        try { o = new JSONObject(bo.toString("UTF-8")); } catch (Exception e) { o = new JSONObject(); }
        o.put("_http", code);
        return o;
    }
}
