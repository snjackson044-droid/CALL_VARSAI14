package com.snjackson.callvars;

import android.accounts.AccountManager;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.AccountPicker;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.CommonStatusCodes;
import com.google.android.gms.common.api.Scope;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 4.4.22: one-tap sign-in for email accounts.
 * Gmail: pick a Google account on the phone (AccountPicker), then Play services authorization for
 * https://mail.google.com/ (consent sheet once); the token signs in to IMAP/SMTP with XOAUTH2. Uses the Android OAuth
 * client in Google Cloud project "callvars" (package + signing SHA-1); no client id in code.
 * Outlook/Hotmail/Live: Microsoft sign-in page in the browser (OAuth 2 auth code + PKCE, /consumers, scopes
 * IMAP.AccessAsUser.All, SMTP.Send, offline_access) back to com.snjackson.callvars://outlook-auth (OAuthRedirectActivity).
 * Needs an Azure app registration: OUTLOOK_CLIENT_ID. While it is empty the Outlook button explains that and offers the
 * password route instead.
 */
final class EmailOAuth {
    /** Azure app (client) id for "CallVars Mail" (personal Microsoft accounts, public client). Empty = not registered yet. */
    static final String OUTLOOK_CLIENT_ID = "";
    static final String OUTLOOK_REDIRECT = "com.snjackson.callvars://outlook-auth";
    static final String MS_BASE = "https://login.microsoftonline.com/consumers/oauth2/v2.0/";
    static final String MS_SCOPES = "offline_access openid email https://outlook.office.com/IMAP.AccessAsUser.All https://outlook.office.com/SMTP.Send";
    static final int REQ_PICK = 7422, REQ_CONSENT = 7423;

    interface Done { void done(EmailAccounts.Acct added, String problem, boolean offerPassword); }

    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Done pending;
    private static String pendingEmail;

    private EmailOAuth() {}

    static boolean outlookReady() { return !OUTLOOK_CLIENT_ID.isEmpty(); }

    // ---------- Gmail ----------

    static void startGmail(Activity a, Done cb) { startGmail(a, null, cb); }

    /**
     * 4.4.27: the picker starts on {@code reSignIn} when signing an existing account in again, otherwise on the main Google
     * account (OwnerAccount.PRIMARY, snjackson045@gmail.com) unless it is already linked. Always shown, so he can pick another.
     */
    static void startGmail(Activity a, String reSignIn, Done cb) {
        pending = cb;
        pendingEmail = null;
        try {
            AccountPicker.AccountChooserOptions.Builder b = new AccountPicker.AccountChooserOptions.Builder()
                    .setAllowableAccountsTypes(Collections.singletonList("com.google"))
                    .setAlwaysShowAccountPicker(true)
                    .setTitleOverrideText("Which Gmail should CallVars watch?");
            String pre = null;
            try { pre = OwnerAccount.pickerDefault(reSignIn, EmailAccounts.googleLinked(a)); } catch (Exception ignored) { }
            if (pre != null) b.setSelectedAccount(new android.accounts.Account(pre, "com.google"));
            Intent pick = AccountPicker.newChooseAccountIntent(b.build());
            a.startActivityForResult(pick, REQ_PICK);
        } catch (Exception e) {
            finish(null, "Google's account picker couldn't open on this phone.", true);
        }
    }

    private static void authorizeGmail(Activity a, String email) {
        pendingEmail = email;
        try {
            AuthorizationRequest req = AuthorizationRequest.builder()
                    .setRequestedScopes(Collections.singletonList(new Scope(EmailAccounts.GMAIL_SCOPE)))
                    .setAccount(new android.accounts.Account(email, "com.google")).build();
            Identity.getAuthorizationClient(a).authorize(req)
                    .addOnSuccessListener(r -> {
                        if (r.hasResolution()) {
                            PendingIntent pi = r.getPendingIntent();
                            try {
                                if (pi == null) throw new IllegalStateException();
                                a.startIntentSenderForResult(pi.getIntentSender(), REQ_CONSENT, null, 0, 0, 0);
                            } catch (Exception e) {
                                finish(null, "Google's permission sheet couldn't open.", true);
                            }
                        } else gmailToken(a, r);
                    })
                    .addOnFailureListener(e -> gmailFailed(e));
        } catch (Throwable t) {
            finish(null, "Google sign-in isn't available on this phone (Play services).", true);
        }
    }

    private static void gmailFailed(Exception e) {
        int code = e instanceof ApiException ? ((ApiException) e).getStatusCode() : -1;
        MicDoctor.log("Email: Gmail authorization failed (status " + code + ")");
        if (code == CommonStatusCodes.DEVELOPER_ERROR)
            finish(null, "This CallVars build isn't registered with Google for Gmail yet, so use an app password for now.", true);
        else if (code == CommonStatusCodes.CANCELED || code == 12501)
            finish(null, "Sign-in cancelled.", false);
        else
            finish(null, "Google couldn't sign in to Gmail (" + (code >= 0 ? "status " + code : e.getClass().getSimpleName()) + ").", true);
    }

    private static void gmailToken(Activity a, AuthorizationResult r) {
        String token = r.getAccessToken(), email = pendingEmail;
        if (token == null || email == null) { finish(null, "Google gave no Gmail permission.", true); return; }
        EmailAccounts.Acct acct = EmailAccounts.create(email, EmailProviders.GMAIL, EmailAccounts.AUTH_GOOGLE);
        Context app = a.getApplicationContext();
        io.execute(() -> {
            EmailAccounts.Acct saved = EmailAccounts.put(app, acct);
            Object[] t = EmailAccounts.test(app, saved);
            saved.status = (String) t[1];
            EmailAccounts.update(app, saved);
            main.post(() -> finish(saved, (Boolean) t[0] ? null : (String) t[1], false));
        });
    }

    /** From MainActivity.onActivityResult. True when it was ours. */
    static boolean onActivityResult(Activity a, int request, int result, Intent data) {
        if (request == REQ_PICK) {
            String email = data == null ? null : data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME);
            if (result != Activity.RESULT_OK || email == null) finish(null, "No Google account picked.", false);
            else authorizeGmail(a, email);
            return true;
        }
        if (request == REQ_CONSENT) {
            if (result != Activity.RESULT_OK || data == null) { finish(null, "You closed Google's permission sheet.", false); return true; }
            try { gmailToken(a, Identity.getAuthorizationClient(a).getAuthorizationResultFromIntent(data)); }
            catch (Exception e) { gmailFailed(e); }
            return true;
        }
        return false;
    }

    // ---------- Outlook / Hotmail / Live ----------

    static void startOutlook(Activity a, Done cb) {
        if (!outlookReady()) {
            cb.done(null, "Sign in with Microsoft isn't switched on in this build yet (CallVars needs its Microsoft app registration). "
                    + "Outlook.com stopped accepting passwords from mail apps in Sept 2024, so until then an Outlook.com inbox can't be "
                    + "watched. A work or school Microsoft 365 address that still allows app passwords can use the password route.", true);
            return;
        }
        pending = cb;
        try {
            byte[] raw = new byte[48];
            new SecureRandom().nextBytes(raw);
            String verifier = b64(raw);
            String challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            byte[] st = new byte[16];
            new SecureRandom().nextBytes(st);
            String state = b64(st);
            EmailAccounts.prefs(a).edit().putString("email_ms_verifier", verifier).putString("email_ms_state", state).commit();
            Uri u = Uri.parse(MS_BASE + "authorize").buildUpon()
                    .appendQueryParameter("client_id", OUTLOOK_CLIENT_ID)
                    .appendQueryParameter("response_type", "code")
                    .appendQueryParameter("redirect_uri", OUTLOOK_REDIRECT)
                    .appendQueryParameter("response_mode", "query")
                    .appendQueryParameter("scope", MS_SCOPES)
                    .appendQueryParameter("code_challenge", challenge)
                    .appendQueryParameter("code_challenge_method", "S256")
                    .appendQueryParameter("state", state)
                    .appendQueryParameter("prompt", "select_account").build();
            a.startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (Exception e) {
            finish(null, "Couldn't open Microsoft's sign-in page.", true);
        }
    }

    /** OAuthRedirectActivity hands the browser's return here. */
    static void onOutlookRedirect(Context c, Uri uri) {
        Context app = c.getApplicationContext();
        String err = uri.getQueryParameter("error"), code = uri.getQueryParameter("code"), state = uri.getQueryParameter("state");
        if (err != null || code == null) { finish(null, "Microsoft sign-in was cancelled" + (err == null ? "." : " (" + err + ")."), false); return; }
        String want = EmailAccounts.prefs(app).getString("email_ms_state", "");
        String verifier = EmailAccounts.prefs(app).getString("email_ms_verifier", "");
        if (want.isEmpty() || !want.equals(state)) { finish(null, "That Microsoft sign-in didn't match; please try again.", false); return; }
        EmailAccounts.prefs(app).edit().remove("email_ms_state").remove("email_ms_verifier").apply();
        io.execute(() -> {
            try {
                JSONObject t = EmailAccounts.postForm(MS_BASE + "token", "client_id", OUTLOOK_CLIENT_ID, "grant_type", "authorization_code",
                        "code", code, "redirect_uri", OUTLOOK_REDIRECT, "code_verifier", verifier, "scope", MS_SCOPES);
                String refresh = t.optString("refresh_token", ""), email = emailFromIdToken(t.optString("id_token", ""));
                if (refresh.isEmpty() || email.isEmpty()) throw new Exception(t.optString("error_description", "no token"));
                EmailAccounts.Acct acct = EmailAccounts.put(app, EmailAccounts.create(email, EmailProviders.OUTLOOK, EmailAccounts.AUTH_MICROSOFT));
                EmailAccounts.setRefreshToken(app, acct.id, refresh);
                synchronized (MS_CACHE) { MS_CACHE.put(acct.id, new Object[]{t.optString("access_token"), System.currentTimeMillis() + t.optLong("expires_in", 3000) * 1000L}); }
                Object[] r = EmailAccounts.test(app, acct);
                acct.status = (String) r[1];
                EmailAccounts.update(app, acct);
                try { EmailAutoReply.schedule(app); } catch (Exception ignored) { }
                main.post(() -> finish(acct, (Boolean) r[0] ? null : (String) r[1], false));
            } catch (Exception e) {
                MicDoctor.log("Email: Microsoft token exchange failed (" + e.getClass().getSimpleName() + ")");
                main.post(() -> finish(null, "Microsoft didn't finish the sign-in. Please try again.", false));
            }
        });
    }

    private static final java.util.Map<String, Object[]> MS_CACHE = new java.util.HashMap<>();

    /** A fresh Outlook access token from the saved refresh token (Microsoft may rotate the refresh token: saved again). */
    static String microsoftAccessToken(Context c, EmailAccounts.Acct a) throws Exception {
        synchronized (MS_CACHE) {
            Object[] hit = MS_CACHE.get(a.id);
            if (hit != null && (Long) hit[1] - 120_000 > System.currentTimeMillis()) return (String) hit[0];
        }
        if (!outlookReady()) throw new EmailAccounts.NeedsSignIn("Sign in with Microsoft isn't available in this build.");
        String refresh = EmailAccounts.refreshToken(c, a.id);
        if (refresh.isEmpty()) throw new EmailAccounts.NeedsSignIn("Sign in to " + a.email + " again (Settings > Email > Sign in).");
        JSONObject t = EmailAccounts.postForm(MS_BASE + "token", "client_id", OUTLOOK_CLIENT_ID, "grant_type", "refresh_token",
                "refresh_token", refresh, "scope", MS_SCOPES);
        String access = t.optString("access_token", "");
        if (access.isEmpty()) {
            if ("invalid_grant".equals(t.optString("error"))) throw new EmailAccounts.NeedsSignIn("Microsoft wants you to sign in to " + a.email + " again (Settings > Email > Sign in).");
            throw new Exception("Microsoft token refresh failed (HTTP " + t.optInt("_http") + ")");
        }
        String nr = t.optString("refresh_token", "");
        if (!nr.isEmpty() && !nr.equals(refresh)) EmailAccounts.setRefreshToken(c, a.id, nr);
        synchronized (MS_CACHE) { MS_CACHE.put(a.id, new Object[]{access, System.currentTimeMillis() + t.optLong("expires_in", 3000) * 1000L}); }
        return access;
    }

    static String emailFromIdToken(String jwt) {
        try {
            String[] parts = jwt.split("\\.");
            JSONObject o = new JSONObject(new String(Base64.decode(parts[1], Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING), StandardCharsets.UTF_8));
            String e = o.optString("email", "");
            if (e.isEmpty()) e = o.optString("preferred_username", "");
            return e.contains("@") ? e.trim().toLowerCase(java.util.Locale.ROOT) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String b64(byte[] b) { return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING); }

    private static void finish(EmailAccounts.Acct added, String problem, boolean offerPassword) {
        Done cb = pending;
        pending = null;
        if (cb != null) cb.done(added, problem, offerPassword);
    }
}
