package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * 4.4.12: one shared "go live" step, run per destination when CallVars' RTMP connection to it succeeds.
 *
 * - Twitch, Kick, Custom RTMP, Tagged: live on the RTMP signal alone (nothing to press).
 * - YouTube: if the phone's Google account already granted CallVars the youtube scope (no sheet), the Data API makes the
 *   broadcast bound to his stream key live (waits for auto-start, else transition testing -> live). Otherwise, or if
 *   that fails, the Live Control Room page path below.
 * - Facebook, Instagram, X, TikTok (and YouTube's fallback): the platform's producer page loads in a hidden in-app
 *   WebView (same cookies as Connect, desktop user agent) and presses its enabled Go live / Save & Go LIVE button (on
 *   Facebook only after the source is Streaming software, never Webcam). No success within 60 s, or a sign-in page:
 *   a CallVars dialog "<name> is receiving CallVars. Tap Go live" opens that page visibly inside CallVars.
 * Keys are never logged.
 */
final class LiveGoLive {
    interface Status { void say(String s); }

    private final Activity a;
    private final YouTubeAccountLink yt;
    private final Status status;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Session> sessions = new HashMap<>();
    private static String js;

    static final long PAGE_TIMEOUT_MS = 60_000, POLL_MS = 2000;

    LiveGoLive(Activity a, YouTubeAccountLink yt, Status status) { this.a = a; this.yt = yt; this.status = status; }

    private final class Session {
        final StudioDestinations.Preset p;
        WebView web;
        Dialog shown;
        long started;
        int clicks, quietAfterClick;
        boolean finished, askedUser;
        Session(StudioDestinations.Preset p) { this.p = p; }
    }

    static boolean liveOnRtmpAlone(String id) {
        return "twitch".equals(id) || "kick".equals(id) || "custom".equals(id) || "tagged".equals(id);
    }

    /** Main thread. Called once per destination per stream (reconnects don't start it again). */
    void onRtmpConnected(StudioDestinations.Dest d) {
        if (d == null || sessions.containsKey(d.preset.id)) return;
        Session s = new Session(d.preset);
        sessions.put(d.preset.id, s);
        String name = LiveConnect.shortName(d.preset);
        if (liveOnRtmpAlone(d.preset.id)) {
            s.finished = true;
            say(name + " is live with CallVars (it goes live as soon as the stream arrives).");
            return;
        }
        if ("youtube".equals(d.preset.id)) {
            String key = d.key == null ? "" : d.key.trim();
            status.say("YouTube is receiving CallVars; starting the broadcast\u2026");
            yt.silentManageToken(tok -> {
                if (tok == null) { main.post(() -> openPage(s)); return; }
                new Thread(() -> {
                    String r = youTubeApiGoLive(tok, key);
                    main.post(() -> {
                        if (s.finished || !sessions.containsKey(s.p.id)) return;
                        if ("live".equals(r)) succeed(s);
                        else { MicDoctor.log("Live go-live: YouTube API path " + r + ", using Live Control Room"); openPage(s); }
                    });
                }, "yt-golive").start();
            });
            return;
        }
        openPage(s);
    }

    void stopAll() {
        for (Session s : sessions.values()) { s.finished = true; destroy(s); }
        sessions.clear();
        main.removeCallbacksAndMessages(null);
    }

    private void say(String s) {
        status.say(s);
        Toast.makeText(a, s, Toast.LENGTH_LONG).show();
    }

    private void succeed(Session s) {
        if (s.finished) return;
        s.finished = true;
        String name = LiveConnect.shortName(s.p);
        MicDoctor.log("Live go-live: " + s.p.name + " live");
        say(name + " is live with CallVars \u2713");
        if (s.shown != null) { try { s.shown.dismiss(); } catch (Exception ignored) { } s.shown = null; }
        main.postDelayed(() -> destroy(s), 4000);
    }

    // ===================================================================== producer page in a WebView

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void openPage(Session s) {
        if (s.finished || a.isFinishing()) return;
        try {
            WebView w = new WebView(a);
            WebSettings st = w.getSettings();
            st.setJavaScriptEnabled(true);
            st.setDomStorageEnabled(true);
            st.setUseWideViewPort(true);
            st.setLoadWithOverviewMode(true);
            st.setSupportZoom(true);
            st.setBuiltInZoomControls(true);
            st.setDisplayZoomControls(false);
            st.setSupportMultipleWindows(false);
            st.setMediaPlaybackRequiresUserGesture(false);
            st.setUserAgentString(LiveConnect.DESKTOP_UA);
            CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);
            w.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, android.webkit.WebResourceRequest r) {
                    String sch = r.getUrl().getScheme() == null ? "" : r.getUrl().getScheme();
                    return !(sch.equals("https") || sch.equals("about") || sch.equals("blob") || sch.equals("data"));   // never hand off to an app
                }
                @Override public void onPageFinished(WebView v, String url) { v.evaluateJavascript(LiveConnect.CLEAN_JS, null); }
            });
            w.setWebChromeClient(new android.webkit.WebChromeClient());
            // Hidden: behind the app's own content (the studio window is on top), full size so the page lays out as on desktop.
            w.setAlpha(0f);
            w.setOnTouchListener((v, e) -> !(s.shown != null));
            ViewGroup content = a.findViewById(android.R.id.content);
            if (content != null) content.addView(w, 0, new FrameLayout.LayoutParams(-1, -1));
            s.web = w;
            s.started = System.currentTimeMillis();
            w.loadUrl(LiveConnect.keyPage(s.p));
            status.say(LiveConnect.shortName(s.p) + " is receiving CallVars; pressing Go live on its page\u2026");
            main.postDelayed(() -> poll(s), POLL_MS * 2);
        } catch (Throwable e) {
            MicDoctor.log("Live go-live: page failed for " + s.p.name + ": " + e.getClass().getSimpleName());
            askUser(s);
        }
    }

    private static String script(Activity a) {
        if (js != null) return js;
        try (java.io.InputStream in = a.getAssets().open("live_golive.js")) {
            js = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            js = "'none'";
        }
        return js;
    }

    private void poll(Session s) {
        WebView w = s.web;
        if (s.finished || w == null) return;
        w.evaluateJavascript("window.__cvPid='" + s.p.id + "';" + script(a), r -> onPoll(s, r == null ? "" : r.replace("\"", "")));
    }

    private void onPoll(Session s, String r) {
        if (s.finished) return;
        switch (r) {
            case "live": succeed(s); return;
            case "login": if (!s.askedUser) askUser(s); break;
            case "clicked": s.clicks++; s.quietAfterClick = 0; break;
            case "none":
                // Go live was pressed and its button is gone (no End button text found to confirm): treat it as live.
                if (s.clicks > 0 && ++s.quietAfterClick >= 3) { succeed(s); return; }
                break;
            default: break;   // setup, disabled (page hasn't seen the signal yet)
        }
        if (!s.askedUser && System.currentTimeMillis() - s.started > PAGE_TIMEOUT_MS) askUser(s);
        if (s.clicks >= 5 && !s.askedUser) askUser(s);
        main.postDelayed(() -> poll(s), POLL_MS);
    }

    /** Fallback: say the platform is receiving CallVars and open its page inside CallVars so he taps Go live there. */
    private void askUser(Session s) {
        if (s.askedUser || s.finished || a.isFinishing()) return;
        s.askedUser = true;
        String name = LiveConnect.shortName(s.p);
        MicDoctor.log("Live go-live: " + s.p.name + " needs his tap (auto Go live didn't confirm)");
        status.say(name + " is receiving CallVars. Tap Go live on its page.");
        new AlertDialog.Builder(a).setTitle(name + " is receiving CallVars. Tap Go live")
                .setMessage("CallVars is already sending its stream to " + name + ". Open " + name + "'s page here and tap Go live "
                        + ("facebook".equals(s.p.id) ? "(video source: Streaming software). " : ". ")
                        + "Don't start a new live in the " + name + " app: that goes live with the phone camera instead of CallVars.")
                .setPositiveButton("Open " + name, (d, w) -> showPage(s))
                .setNegativeButton("Later", null).show();
    }

    private void showPage(Session s) {
        if (s.finished) return;
        if (s.web == null) openPage(s);
        WebView w = s.web;
        if (w == null) return;
        if (w.getParent() instanceof ViewGroup) ((ViewGroup) w.getParent()).removeView(w);
        w.setAlpha(1f);
        Dialog d = new Dialog(a, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10), Ui.dp(a, 4));
        bar.addView(Ui.pill(a, "Done", 0xFF8E8E93, v -> d.dismiss()));
        TextView t = Ui.label(a, "  Tap Go live on " + LiveConnect.shortName(s.p), 15, 0xFF222222);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        page.addView(bar);
        page.addView(w, new LinearLayout.LayoutParams(-1, 0, 1f));
        d.setContentView(Ui.safe(page));
        Ui.lightBars(d.getWindow());
        d.setOnDismissListener(x -> { s.shown = null; if (!s.finished) { s.finished = true; destroy(s); } });
        s.shown = d;
        d.show();
        main.postDelayed(() -> poll(s), POLL_MS);   // still watches for "live" to confirm and close
    }

    private void destroy(Session s) {
        WebView w = s.web;
        s.web = null;
        if (s.shown != null) { try { s.shown.setOnDismissListener(null); s.shown.dismiss(); } catch (Exception ignored) { } s.shown = null; }
        if (w == null) return;
        try { if (w.getParent() instanceof ViewGroup) ((ViewGroup) w.getParent()).removeView(w); } catch (Exception ignored) { }
        try { w.stopLoading(); w.destroy(); } catch (Exception ignored) { }
        CookieManager.getInstance().flush();
    }

    // ===================================================================== YouTube Data API (only with a granted youtube scope)

    /** Worker thread. Returns "live" or a short reason (no key in it). */
    static String youTubeApiGoLive(String tok, String key) {
        try {
            YouTubeAccountLink.Http h = YouTubeAccountLink.call("GET",
                    "https://www.googleapis.com/youtube/v3/liveStreams?part=id,cdn,status&mine=true&maxResults=50", tok, null);
            if (h.code / 100 != 2) return "streams " + h.code;
            String streamId = "";
            JSONArray items = new JSONObject(h.body).optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                JSONObject ing = it == null || it.optJSONObject("cdn") == null ? null : it.optJSONObject("cdn").optJSONObject("ingestionInfo");
                if (ing != null && key.equals(ing.optString("streamName", "").trim())) { streamId = it.optString("id", ""); break; }
            }
            if (streamId.isEmpty()) return "no stream for this key";
            // Already live (auto-start or he started it)?
            if (boundBroadcast(tok, "active", streamId) != null) return "live";
            // Wait for YouTube to see the stream as active (needed before a transition), up to ~20 s.
            for (int i = 0; i < 10; i++) {
                YouTubeAccountLink.Http sh = YouTubeAccountLink.call("GET",
                        "https://www.googleapis.com/youtube/v3/liveStreams?part=status&id=" + streamId, tok, null);
                JSONArray si = sh.code / 100 == 2 ? new JSONObject(sh.body).optJSONArray("items") : null;
                String ss = si != null && si.length() > 0 && si.optJSONObject(0).optJSONObject("status") != null
                        ? si.optJSONObject(0).optJSONObject("status").optString("streamStatus", "") : "";
                if ("active".equals(ss)) break;
                Thread.sleep(2000);
            }
            JSONObject b = boundBroadcast(tok, "upcoming", streamId);
            if (b == null) return "no upcoming broadcast bound to the stream";
            String id = b.optString("id", "");
            JSONObject cd = b.optJSONObject("contentDetails");
            if (cd != null && cd.optBoolean("enableAutoStart", false)) {
                for (int i = 0; i < 8; i++) { Thread.sleep(2500); if (boundBroadcast(tok, "active", streamId) != null) return "live"; }
            }
            JSONObject mon = cd == null ? null : cd.optJSONObject("monitorStream");
            if (mon != null && mon.optBoolean("enableMonitorStream", false)) {
                transition(tok, id, "testing");
                Thread.sleep(6000);
            }
            YouTubeAccountLink.Http t = transition(tok, id, "live");
            if (t.code / 100 == 2) return "live";
            Thread.sleep(4000);
            t = transition(tok, id, "live");
            return t.code / 100 == 2 ? "live" : "transition " + t.code;
        } catch (Exception e) {
            return "error " + e.getClass().getSimpleName();
        }
    }

    private static JSONObject boundBroadcast(String tok, String status, String streamId) throws Exception {
        YouTubeAccountLink.Http h = YouTubeAccountLink.call("GET",
                "https://www.googleapis.com/youtube/v3/liveBroadcasts?part=id,status,contentDetails&broadcastType=all&maxResults=50&broadcastStatus=" + status, tok, null);
        if (h.code / 100 != 2) return null;
        JSONArray items = new JSONObject(h.body).optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            JSONObject cd = it == null ? null : it.optJSONObject("contentDetails");
            if (cd != null && streamId.equals(cd.optString("boundStreamId", ""))) return it;
        }
        return null;
    }

    private static YouTubeAccountLink.Http transition(String tok, String id, String to) throws Exception {
        return YouTubeAccountLink.call("POST", "https://www.googleapis.com/youtube/v3/liveBroadcasts/transition?part=status&broadcastStatus="
                + to + "&id=" + id, tok, "");   // empty body: Content-Length 0
    }
}
