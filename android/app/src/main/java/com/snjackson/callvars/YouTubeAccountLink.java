package com.snjackson.callvars;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.CommonStatusCodes;
import com.google.android.gms.common.api.Scope;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/**
 * 4.4.11: links YouTube with the Google account already on the phone, with one tap and no web sign-in. Google Play
 * services' Authorization API (Identity.getAuthorizationClient().authorize()) asks for the youtube.readonly scope with
 * the phone's own account (an account chooser / consent sheet only if Google needs one), then the YouTube Data API v3
 * liveStreams.list(mine=true) returns the channel's stream: cdn.ingestionInfo.ingestionAddress + streamName. A reusable
 * stream is preferred. If the channel has none, a second tap may create one (liveStreams.insert), which needs the broader
 * youtube scope and is only asked for then.
 *
 * Needs an Android OAuth client in a Google Cloud project for com.snjackson.callvars with this build's signing SHA-1 and the
 * YouTube Data API v3 enabled; without it Google answers DEVELOPER_ERROR and the caller falls back to the web page.
 * The access token is kept in memory for this call only; the stream key is never logged.
 */
final class YouTubeAccountLink {
    static final int REQ = 7331;
    static final String SCOPE_READ = "https://www.googleapis.com/auth/youtube.readonly";
    static final String SCOPE_MANAGE = "https://www.googleapis.com/auth/youtube";

    /** What happened; key/server only on LINKED. */
    enum Outcome { LINKED, CANCELLED, NO_STREAM, NOT_CONFIGURED, NO_PLAY_SERVICES, LIVE_NOT_ENABLED, NO_CHANNEL, FAILED }

    interface Callback { void done(Outcome o, String server, String key, String message); }

    private final Activity a;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Callback cb;
    private boolean creating;
    private boolean busy;

    YouTubeAccountLink(Activity a) { this.a = a; }

    boolean busy() { return busy; }

    /** Reads the existing stream key (youtube.readonly). */
    void link(Callback cb) { start(false, cb); }

    /** Creates a reusable stream key (youtube scope), only after his tap. */
    void createStream(Callback cb) { start(true, cb); }

    private void start(boolean create, Callback callback) {
        cb = callback;
        creating = create;
        busy = true;
        try {
            AuthorizationRequest req = AuthorizationRequest.builder()
                    .setRequestedScopes(Collections.singletonList(new Scope(create ? SCOPE_MANAGE : SCOPE_READ))).build();
            Identity.getAuthorizationClient(a).authorize(req)
                    .addOnSuccessListener(r -> {
                        if (r.hasResolution()) {
                            PendingIntent pi = r.getPendingIntent();
                            try {
                                if (pi == null) throw new IllegalStateException("no consent screen");
                                a.startIntentSenderForResult(pi.getIntentSender(), REQ, null, 0, 0, 0);
                            } catch (Exception e) {
                                finish(Outcome.FAILED, "Google's account sheet couldn't open (" + e.getClass().getSimpleName() + ").");
                            }
                        } else {
                            withToken(r.getAccessToken());
                        }
                    })
                    .addOnFailureListener(this::authFailed);
        } catch (Throwable e) {
            // Play services missing / too old / disabled.
            MicDoctor.log("YouTube account link: Google Play services unavailable: " + e.getClass().getSimpleName());
            finish(Outcome.NO_PLAY_SERVICES, "Google Play services isn't available on this phone.");
        }
    }

    interface TokenCallback { void token(String accessToken); }

    /**
     * 4.4.12 auto go-live: a youtube-scope token only when Google hands it over with no sheet (he already granted it, e.g.
     * when CallVars created his stream key). Never shows a consent screen mid-stream; null means "use the page instead".
     */
    void silentManageToken(TokenCallback cb) {
        try {
            AuthorizationRequest req = AuthorizationRequest.builder()
                    .setRequestedScopes(Collections.singletonList(new Scope(SCOPE_MANAGE))).build();
            Identity.getAuthorizationClient(a).authorize(req)
                    .addOnSuccessListener(r -> cb.token(r.hasResolution() ? null : r.getAccessToken()))
                    .addOnFailureListener(e -> cb.token(null));
        } catch (Throwable e) {
            cb.token(null);
        }
    }

    /** From Activity.onActivityResult. Returns true when it was ours. */
    boolean onResult(int request, int result, Intent data) {
        if (request != REQ) return false;
        if (cb == null) return true;
        if (result != Activity.RESULT_OK || data == null) { finish(Outcome.CANCELLED, "You closed Google's account sheet."); return true; }
        try {
            AuthorizationResult r = Identity.getAuthorizationClient(a).getAuthorizationResultFromIntent(data);
            withToken(r.getAccessToken());
        } catch (Exception e) {
            authFailed(e);
        }
        return true;
    }

    private void authFailed(Exception e) {
        int code = e instanceof ApiException ? ((ApiException) e).getStatusCode() : -1;
        MicDoctor.log("YouTube account link: authorization failed (status " + code + ")");
        if (code == CommonStatusCodes.DEVELOPER_ERROR)
            finish(Outcome.NOT_CONFIGURED, "This CallVars build isn't registered with Google yet (Android OAuth client), so Google won't hand it a YouTube permission.");
        else if (code == CommonStatusCodes.CANCELED || code == 12501)
            finish(Outcome.CANCELLED, "You closed Google's account sheet.");
        else if (code == CommonStatusCodes.API_NOT_CONNECTED || code == CommonStatusCodes.SERVICE_DISABLED || code == CommonStatusCodes.SERVICE_VERSION_UPDATE_REQUIRED)
            finish(Outcome.NO_PLAY_SERVICES, "Google Play services needs an update or is turned off.");
        else
            finish(Outcome.FAILED, "Google couldn't authorize YouTube (" + (code >= 0 ? "status " + code : e.getClass().getSimpleName()) + ").");
    }

    private void withToken(String token) {
        if (token == null || token.isEmpty()) { finish(Outcome.FAILED, "Google gave no YouTube permission."); return; }
        final boolean create = creating;
        new Thread(() -> {
            Outcome o; String server = "", key = "", msg = "";
            try {
                Http res = create ? insertStream(token) : listStreams(token);
                if (res.code / 100 != 2) {
                    String reason = errorReason(res.body);
                    MicDoctor.log("YouTube account link: API " + res.code + " " + reason);
                    if ("liveStreamingNotEnabled".equals(reason)) { o = Outcome.LIVE_NOT_ENABLED; msg = "YouTube hasn't turned on live streaming for this channel. Turn it on once at youtube.com/features (it can take up to 24 hours)."; }
                    else if ("youtubeSignupRequired".equals(reason) || "channelNotFound".equals(reason)) { o = Outcome.NO_CHANNEL; msg = "This Google account has no YouTube channel yet."; }
                    else if ("accessNotConfigured".equals(reason) || "SERVICE_DISABLED".equals(reason)) { o = Outcome.NOT_CONFIGURED; msg = "The YouTube Data API isn't turned on for CallVars' Google Cloud project yet."; }
                    else { o = Outcome.FAILED; msg = "YouTube answered " + res.code + (reason.isEmpty() ? "" : " (" + reason + ")") + "."; }
                } else {
                    JSONObject body = new JSONObject(res.body);
                    JSONObject pick = create ? body : pickStream(body.optJSONArray("items"));
                    if (pick == null) { o = Outcome.NO_STREAM; msg = "Your channel has no stream key yet."; }
                    else {
                        JSONObject ing = pick.optJSONObject("cdn") == null ? null : pick.optJSONObject("cdn").optJSONObject("ingestionInfo");
                        key = ing == null ? "" : ing.optString("streamName", "").trim();
                        server = ing == null ? "" : ing.optString("ingestionAddress", "").trim();
                        if (key.isEmpty()) { o = Outcome.NO_STREAM; msg = "YouTube returned a stream without a key."; }
                        else { o = Outcome.LINKED; MicDoctor.log("YouTube account link: stream key received" + (create ? " (new reusable stream)" : "")); }
                    }
                }
            } catch (Exception e) {
                MicDoctor.log("YouTube account link: request failed: " + e.getClass().getSimpleName());
                o = Outcome.FAILED; msg = "Couldn't reach YouTube (" + e.getClass().getSimpleName() + "). Check the connection.";
            }
            final Outcome fo = o; final String fs = server, fk = key, fm = msg;
            main.post(() -> finish(fo, fs, fk, fm));
        }, "yt-link").start();
    }

    /** A reusable RTMP stream first (it keeps the same key), else any stream with a key. */
    private static JSONObject pickStream(JSONArray items) {
        if (items == null) return null;
        JSONObject any = null;
        for (int i = 0; i < items.length(); i++) {
            JSONObject s = items.optJSONObject(i);
            if (s == null) continue;
            JSONObject cdn = s.optJSONObject("cdn");
            JSONObject ing = cdn == null ? null : cdn.optJSONObject("ingestionInfo");
            if (ing == null || ing.optString("streamName", "").isEmpty()) continue;
            String type = cdn.optString("ingestionType", "rtmp");
            boolean rtmp = type.isEmpty() || "rtmp".equalsIgnoreCase(type);
            JSONObject cd = s.optJSONObject("contentDetails");
            boolean reusable = cd == null || cd.optBoolean("isReusable", true);
            if (rtmp && reusable) return s;
            if (rtmp && any == null) any = s;
        }
        return any;
    }

    static final class Http { int code; String body = ""; }

    private static Http listStreams(String token) throws Exception {
        return call("GET", "https://www.googleapis.com/youtube/v3/liveStreams?part=cdn,snippet,contentDetails&mine=true&maxResults=50", token, null);
    }

    private static Http insertStream(String token) throws Exception {
        JSONObject body = new JSONObject()
                .put("snippet", new JSONObject().put("title", "CallVars"))
                .put("cdn", new JSONObject().put("frameRate", "variable").put("resolution", "variable").put("ingestionType", "rtmp"))
                .put("contentDetails", new JSONObject().put("isReusable", true));
        return call("POST", "https://www.googleapis.com/youtube/v3/liveStreams?part=snippet,cdn,contentDetails", token, body.toString());
    }

    static Http call(String method, String url, String token, String json) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Accept", "application/json");
            if (json != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = c.getOutputStream()) { os.write(json.getBytes(StandardCharsets.UTF_8)); }
            }
            Http h = new Http();
            h.code = c.getResponseCode();
            InputStream in = h.code / 100 == 2 ? c.getInputStream() : c.getErrorStream();
            if (in != null) {
                try (InputStream is = in) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) > 0 && bo.size() < 2_000_000) bo.write(buf, 0, n);
                    h.body = bo.toString("UTF-8");
                }
            }
            return h;
        } finally {
            c.disconnect();
        }
    }

    /** error.errors[0].reason, or error.status / details reason (SERVICE_DISABLED). Never contains a key. */
    private static String errorReason(String body) {
        try {
            JSONObject e = new JSONObject(body).optJSONObject("error");
            if (e == null) return "";
            JSONArray errs = e.optJSONArray("errors");
            String r = errs != null && errs.length() > 0 ? errs.optJSONObject(0).optString("reason", "") : "";
            JSONArray det = e.optJSONArray("details");
            if (det != null) for (int i = 0; i < det.length(); i++) {
                String dr = det.optJSONObject(i) == null ? "" : det.optJSONObject(i).optString("reason", "");
                if ("SERVICE_DISABLED".equals(dr)) return dr;
            }
            return r.isEmpty() ? e.optString("status", "") : r;
        } catch (Exception x) {
            return "";
        }
    }

    private void finish(Outcome o, String message) { finish(o, "", "", message); }

    private void finish(Outcome o, String server, String key, String message) {
        busy = false;
        Callback c = cb;
        cb = null;
        if (c != null) c.done(o, server, key, message);
    }
}
