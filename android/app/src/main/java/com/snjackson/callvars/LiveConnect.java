package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Live Studio one-tap Connect and Link all (4.4.10): stream keys without copying, pasting, typing server URLs or other apps.
 *
 * - Connect opens the platform's DESKTOP stream-key page inside CallVars: an in-app WebView with a desktop Chrome user
 *   agent and wide viewport (persistent cookies: sign in once per platform). Mobile pages pushed "get the app" instead.
 * - intent://, market://, platform app schemes, Play Store links and open-in-app redirects are blocked; the page stays.
 * - Injected JavaScript reads the stream-key field (and a server URL field where the platform has no fixed server) and
 *   hooks the site's own Copy button. Link all walks every unlinked platform in the same window and advances by itself.
 * - Google sign-in runs in the WebView with a desktop Firefox user agent; only if Google still refuses
 *   (disallowed_useragent) does the sign-in open in a Custom Tab of the default browser, with the clipboard as the
 *   fallback capture. Nothing here ever opens the Play Store.
 *
 * 4.4.11: YouTube links first with the Google account already on the phone (YouTubeAccountLink: Google Play services
 * authorization + YouTube Data API liveStreams.list), one tap and no web sign-in; the desktop page is only the fallback.
 * A sign-in page that keeps coming back (more than 2 returns for one platform) stops the window with "Sign-in isn't going
 * through here" and Skip instead of asking again.
 *
 * On capture the key is saved in SecureStore with the preset (or captured) server URL, the destination is turned on
 * (respecting the 3-at-once limit) and the clipboard is wiped if it holds the key. Keys are never logged; only
 * "connected" / "not found" lines go to the diagnostics log.
 */
final class LiveConnect {
    interface Listener { void onConnected(StudioDestinations.Dest d, boolean enabled); }

    private final Activity a;
    private final StudioDestinations dests;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** 4.4.11: YouTube through the phone's Google account (no web sign-in). */
    private final YouTubeAccountLink yt;
    /** The native YouTube path already ran in this Connect / Link all (so a fallback never loops back into it). */
    private boolean ytTried;

    // Current session (main thread only, except the volatile fields read by the JS bridge).
    private Dialog dlg;
    private WebView web;
    private TextView hint;
    private StudioDestinations.Preset current;
    private volatile String currentId = "";
    private volatile String currentHost = "";
    private String capturedServer = "";
    private String capturedKey = "";
    private boolean done;
    /** Preset waiting for the user to come back from a Custom Tab / closed window, and until when. */
    private StudioDestinations.Preset pending;
    private long pendingUntil;
    private int declinedClipHash;

    /** 4.4.7: the clipboard is polled a few times after he comes back (Android only lets a focused window read it). */
    private int clipTry;
    /** 4.4.7: true from opening a Custom Tab until the first return to CallVars; a miss then gets a clear message. */
    private boolean awayInTab;
    /** 4.4.7: the Server URL picked up from the clipboard for a platform with no fixed server (TikTok, Instagram, X, Kick...). */
    private String pendingServer = "";
    private int usedClipHash;
    private final Application.ActivityLifecycleCallbacks lifecycle;

    private static final String P_PENDING = "live_connect_pending", P_UNTIL = "live_connect_until", P_AWAY = "live_connect_away",
            S_SERVER = "live_connect_server";

    LiveConnect(Activity a, StudioDestinations dests, Listener listener) {
        this.a = a;
        this.dests = dests;
        this.listener = listener;
        this.yt = new YouTubeAccountLink(a);
        restorePending();
        lifecycle = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity act) {
                // Android 10+ only lets the focused app read the clipboard; give the window a moment to take focus, then retry.
                if (act == a && pending != null) { clipTry = 0; main.removeCallbacks(clipPoll); main.postDelayed(clipPoll, 600); }
            }
            @Override public void onActivityCreated(Activity act, Bundle b) { }
            @Override public void onActivityStarted(Activity act) { }
            @Override public void onActivityPaused(Activity act) { }
            @Override public void onActivityStopped(Activity act) { }
            @Override public void onActivitySaveInstanceState(Activity act, Bundle b) { }
            @Override public void onActivityDestroyed(Activity act) { }
        };
        a.getApplication().registerActivityLifecycleCallbacks(lifecycle);
    }

    /** Polls the clipboard up to 4 times after a return; if a Custom Tab was open and nothing turned up, says so. */
    private final Runnable clipPoll = new Runnable() {
        @Override public void run() {
            if (pending == null) return;
            if (checkClipboard(false)) { setAway(false); return; }
            if (++clipTry < 4) { main.postDelayed(this, 900L * clipTry); return; }
            if (awayInTab) { setAway(false); notFound(pending); }
        }
    };

    // 4.4.7: the pending Connect survives Android closing CallVars while he is in the browser (common on Samsung).
    private SharedPreferences plain() { return a.getSharedPreferences("callvars", Context.MODE_PRIVATE); }

    private void restorePending() {
        try {
            SharedPreferences p = plain();
            String id = p.getString(P_PENDING, "");
            long until = p.getLong(P_UNTIL, 0);
            if (id.isEmpty() || System.currentTimeMillis() > until) return;
            StudioDestinations.Preset pr = StudioDestinations.preset(id);
            if (pr == null) return;
            pending = pr;
            pendingUntil = until;
            awayInTab = p.getBoolean(P_AWAY, false);
            pendingServer = p.getString(S_SERVER, "");
        } catch (Exception ignored) { }
    }

    private void persistPending() {
        try {
            StudioDestinations.Preset p = pending;
            // The server URL is not a secret (it's the platform's public ingest address); the key itself is never stored here.
            plain().edit().putString(P_PENDING, p == null ? "" : p.id).putLong(P_UNTIL, p == null ? 0 : pendingUntil)
                    .putBoolean(P_AWAY, p != null && awayInTab).putString(S_SERVER, p == null ? "" : pendingServer).apply();
        } catch (Exception ignored) { }
    }

    private void setPending(StudioDestinations.Preset p) {
        if (p == null || pending == null || !pending.id.equals(p.id)) pendingServer = "";
        pending = p;
        pendingUntil = System.currentTimeMillis() + 30 * 60_000L;
        persistPending();
    }

    private void clearPending() {
        pending = null;
        pendingServer = "";
        awayInTab = false;
        main.removeCallbacks(clipPoll);
        persistPending();
    }

    private void setAway(boolean v) { awayInTab = v; persistPending(); }

    private void toast(String s) { Toast.makeText(a, s, Toast.LENGTH_LONG).show(); }

    // ===================================================================== where each platform keeps its key

    /** The page that shows the stream key (sign-in first if needed). */
    static String keyPage(StudioDestinations.Preset p) {
        switch (p.id) {
            // 4.4.10: desktop pages, opened in the in-app desktop window. "UC" = your own channel (Live Control Room).
            case "youtube": return "https://studio.youtube.com/channel/UC/livestreaming";
            case "facebook": return "https://www.facebook.com/live/producer";
            case "twitch": return "https://dashboard.twitch.tv/settings/stream";
            case "kick": return "https://kick.com/dashboard/settings/stream";
            case "tiktok": return "https://livecenter.tiktok.com/producer";   // TikTok LIVE Producer (desktop web)
            default: return p.link;   // Instagram, X: unchanged
        }
    }


    private static boolean hostAllowed(String id, String host) {
        String h = host == null ? "" : host.toLowerCase(Locale.ROOT);
        switch (id) {
            case "youtube": return h.endsWith("youtube.com");
            case "facebook": return h.endsWith("facebook.com");
            case "twitch": return h.endsWith("twitch.tv");
            case "kick": return h.endsWith("kick.com");
            case "tiktok": return h.endsWith("tiktok.com");   // includes livecenter.tiktok.com
            case "instagram": return h.endsWith("instagram.com") || h.endsWith("facebook.com");
            case "x": return h.endsWith("x.com") || h.endsWith("twitter.com");
            default: return !h.isEmpty();
        }
    }

    private static final Pattern YT = Pattern.compile("^[a-z0-9]{4}(-[a-z0-9]{4}){3,4}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TWITCH = Pattern.compile("^live_[0-9]+_[A-Za-z0-9]{16,}$");
    /**
     * 4.4.12: Facebook (and Instagram, same Meta ingest) keys come in two shapes: the current FB-<video id>-0-<token> (persistent
     * and per-live) and the older <video id>?s_bl=1&s_psm=1&...&a=<token>. 4.4.6-4.4.11 only took the first, and Java threw
     * the second away even when the site's own Copy button handed it over, so those accounts never filled in.
     */
    private static final Pattern FB = Pattern.compile("^(FB-[0-9]{6,}-[0-9]+-[A-Za-z0-9_\\-]{8,}|FB-[A-Za-z0-9_\\-?&=.%]{16,}|[0-9]{6,}\\?[A-Za-z0-9_\\-?&=.%]{12,})$");
    private static final Pattern KICK = Pattern.compile("^sk_[A-Za-z0-9_\\-]{8,}$");
    private static final Pattern GENERIC = Pattern.compile("^[A-Za-z0-9_\\-?&=.:%]{16,200}$");
    private static final Pattern SERVER = Pattern.compile("^rtmps?://[^\\s]+$", Pattern.CASE_INSENSITIVE);

    /** strict = the platform's own key shape (auto-capture); otherwise the generic shape is accepted too (user confirms). */
    static boolean looksLikeKey(String id, String s, boolean strict) {
        if (s == null) return false;
        String v = s.trim();
        if (v.isEmpty() || v.contains(" ") || v.length() > 200) return false;
        String low = v.toLowerCase(Locale.ROOT);
        if (low.startsWith("http") || low.startsWith("rtmp") || low.contains("@") || low.contains("://")) return false;
        switch (id) {
            case "youtube": return YT.matcher(v).matches() || (!strict && GENERIC.matcher(v).matches() && v.contains("-"));
            case "twitch": return TWITCH.matcher(v).matches();
            case "facebook": return FB.matcher(v).matches() || (!strict && GENERIC.matcher(v).matches() && hasMixedChars(v));
            case "instagram": return FB.matcher(v).matches() || (GENERIC.matcher(v).matches() && hasMixedChars(v));
            case "kick": return KICK.matcher(v).matches() || (!strict && GENERIC.matcher(v).matches() && hasMixedChars(v));
            default: return GENERIC.matcher(v).matches() && hasMixedChars(v);
        }
    }

    /** Filters words and numbers out of the generic shape: a key has letters and digits. */
    private static boolean hasMixedChars(String v) {
        boolean letter = false, digit = false;
        for (int i = 0; i < v.length(); i++) { char c = v.charAt(i); if (Character.isLetter(c)) letter = true; else if (Character.isDigit(c)) digit = true; }
        return letter && digit;
    }

    static boolean looksLikeServer(String s) { return s != null && SERVER.matcher(s.trim()).matches() && s.trim().length() < 300; }

    static String mask(String k) {
        String v = k == null ? "" : k.trim();
        return v.length() <= 4 ? "\u2022\u2022\u2022\u2022" : "\u2022\u2022\u2022\u2022" + v.substring(v.length() - 4);
    }

    // ===================================================================== Connect

    /**
     * 4.4.10: every Connect opens the platform's DESKTOP stream-key page inside CallVars (in-app WebView, desktop user
     * agent, wide viewport). 4.4.7-4.4.9 used a Custom Tab, which is the phone browser with a phone user agent: mobile
     * studio.youtube.com (and the mobile Facebook / Twitch / TikTok / Instagram / X dashboards) answer that with "get the
     * app" instead of the key page. App-store and open-in-app redirects are blocked in the WebView.
     */
    void connect(StudioDestinations.Preset p) {
        if (p == null) { toast("Connect: no platform was chosen."); return; }
        if ("youtube".equals(p.id)) { ytTried = false; linkYouTubeNative(p); return; }
        openWebView(p);
    }

    // ===================================================================== 4.4.11 YouTube with the phone's Google account

    /** From Activity.onActivityResult (Google's account / consent sheet). */
    boolean onResult(int request, int result, Intent data) { return yt.onResult(request, result, data); }

    /**
     * One tap: Google Play services authorizes youtube.readonly with the account already on the phone and the stream key
     * comes from the YouTube Data API. The desktop web page is used only if this path can't run on this phone/build.
     */
    private void linkYouTubeNative(StudioDestinations.Preset p) {
        if (yt.busy()) return;
        ytTried = true;
        toast("Linking YouTube with the Google account on this phone\u2026");
        MicDoctor.log("Live connect: YouTube through the phone's Google account");
        yt.link((o, server, key, msg) -> onYouTubeNative(p, o, key, msg));
    }

    private void onYouTubeNative(StudioDestinations.Preset p, YouTubeAccountLink.Outcome o, String key, String msg) {
        if (a.isFinishing()) return;
        switch (o) {
            case LINKED:
                current = p;
                currentId = p.id;
                // YouTube's server is the fixed public ingest (StudioDestinations always uses the preset for YouTube).
                try { plain().edit().putString("live_youtube_linked_via", "phone_google_account").apply(); } catch (Exception ignored) { }
                save(p, p.defaultUrl, key);
                return;
            case NO_STREAM:
                new AlertDialog.Builder(a).setTitle("YouTube: no stream key yet")
                        .setMessage("Your channel doesn't have a stream key yet. CallVars can create a reusable one now. Google will ask once "
                                + "to let CallVars manage your YouTube live streams (that's what creating a key needs).")
                        .setPositiveButton("Create stream key", (d, w) -> yt.createStream((o2, s2, k2, m2) -> {
                            if (o2 == YouTubeAccountLink.Outcome.NO_STREAM) o2 = YouTubeAccountLink.Outcome.FAILED;
                            onYouTubeNative(p, o2, k2, m2);
                        }))
                        .setNegativeButton("Skip", (d, w) -> ytEnd(p, R_SKIPPED + " (no stream key on the channel yet)."))
                        .setOnCancelListener(d -> ytEnd(p, R_SKIPPED + " (no stream key on the channel yet)."))
                        .show();
                return;
            case CANCELLED:
                // He said no to Google's sheet: don't push him into a web sign-in instead.
                ytEnd(p, R_SKIPPED + " (you closed Google's account sheet).");
                if (!linking) toast("YouTube not linked. Tap Connect again any time.");
                return;
            case LIVE_NOT_ENABLED:
            case NO_CHANNEL:
                // The web page couldn't show a key either.
                ytEnd(p, "Not linked: " + msg);
                if (!linking) new AlertDialog.Builder(a).setTitle("YouTube isn't ready to stream").setMessage(msg).setPositiveButton("OK", null).show();
                return;
            default:
                // NOT_CONFIGURED, NO_PLAY_SERVICES, FAILED: the desktop page is the fallback.
                MicDoctor.log("Live connect: YouTube account path unavailable (" + o + "), using the web page");
                toast(msg + " Opening the YouTube page instead.");
                openWebView(p);
        }
    }

    /** Finishes the YouTube step without the web page: Link all records it and moves on. */
    private void ytEnd(StudioDestinations.Preset p, String result) {
        clearPending();
        if (linking) linkDone(p, result);
    }

    /** Kept for callers of the 4.4.7 API: same as connect(). */
    void connectInApp(StudioDestinations.Preset p) { connect(p); }

    static boolean hasFixedServer(StudioDestinations.Preset p) { return !p.defaultUrl.isEmpty(); }

    /** A server picked up from the page/clipboard may replace the preset (regional Facebook / Instagram / X servers). */
    static boolean takesCapturedServer(StudioDestinations.Preset p) {
        return !hasFixedServer(p) || !StudioDestinations.serverAlwaysPreset(p);
    }

    /**
     * A browser that supports Custom Tabs, only for a Google sign-in Google refuses inside the WebView: the DEFAULT browser
     * first when it supports Custom Tabs (Samsung Internet or Chrome), then Chrome, then any. Never the Play Store.
     */
    private String customTabsPackage() {
        try {
            PackageManager pm = a.getPackageManager();
            Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.example.com/"));
            ResolveInfo def = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY);
            String defPkg = def != null && def.activityInfo != null ? def.activityInfo.packageName : null;
            List<ResolveInfo> all = pm.queryIntentActivities(probe, PackageManager.MATCH_ALL);
            List<String> cct = new ArrayList<>();
            for (ResolveInfo r : all) {
                if (r.activityInfo == null) continue;
                String pkg = r.activityInfo.packageName;
                if (STORE_PKG.equals(pkg)) continue;
                Intent svc = new Intent("android.support.customtabs.action.CustomTabsService").setPackage(pkg);
                if (pm.resolveService(svc, 0) != null && !cct.contains(pkg)) cct.add(pkg);
            }
            if (defPkg != null && cct.contains(defPkg)) return defPkg;
            for (String pref : new String[]{"com.android.chrome", "com.sec.android.app.sbrowser", "com.chrome.beta"}) if (cct.contains(pref)) return pref;
            return cct.isEmpty() ? null : cct.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private static final String STORE_PKG = "com.android.vending";

    /**
     * Last resort for YouTube only: Google refused the sign-in inside CallVars (disallowed_useragent), so just the Google
     * sign-in opens in a Custom Tab (default browser), continuing to the Studio key page; the key is picked up from the
     * clipboard on return. No Custom Tabs browser: the default browser through ACTION_VIEW with a browser selector. The
     * Play Store is never targeted.
     */
    private void openGoogleSignInTab(StudioDestinations.Preset p, String signInUrl) {
        closeWindow(false);
        setPending(p);
        googleTabUsed = true;
        String url = signInUrl != null && signInUrl.startsWith("https://accounts.google.com/") ? signInUrl
                : "https://accounts.google.com/ServiceLogin?service=youtube&continue=" + Uri.encode(keyPage(p));
        String pkg = customTabsPackage();
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
        if (pkg != null) {
            Bundle extras = new Bundle();
            extras.putBinder("android.support.customtabs.extra.SESSION", null);
            i.putExtras(extras);
            i.putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", 0xFF101014);
            i.setPackage(pkg);
        } else {
            // Default browser, never an app or the store: the selector limits resolution to browsers.
            i.setSelector(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER));
        }
        try {
            ResolveInfo ri = a.getPackageManager().resolveActivity(i, 0);
            if (ri != null && ri.activityInfo != null && STORE_PKG.equals(ri.activityInfo.packageName)) throw new ActivityNotFoundException("store");
            a.startActivity(i);
        } catch (Exception e) {
            MicDoctor.log("Live connect: no browser for the Google sign-in: " + e.getClass().getSimpleName());
            clearPending();
            if (linking) linkDone(p, R_SIGNIN + " Google refused the sign-in inside CallVars and no web browser could open it.");
            else toast("Google refused the sign-in inside CallVars and no web browser could open it. Use Paste key manually.");
            return;
        }
        setAway(true);
        toast("Google won't sign in inside apps. Sign in here, tap Copy next to the Stream key, then come back: CallVars picks it up.");
        MicDoctor.log("Live connect: Google sign-in in a Custom Tab" + (pkg == null ? " (default browser)" : " (" + pkg + ")"));
    }

    private void openWebView(StudioDestinations.Preset p) {
        try {
            openWebViewInner(p);
        } catch (Throwable e) {
            // e.g. Android System WebView missing, disabled or updating: say so instead of crashing or doing nothing.
            closeWindow(false);
            MicDoctor.log("Live connect: in-app window failed: " + e.getClass().getSimpleName());
            if (linking) { linkStop(); return; }
            new AlertDialog.Builder(a).setTitle("Couldn't open the " + p.name + " page")
                    .setMessage("Android's web component failed to start (" + e.getClass().getSimpleName()
                            + "). Restart the phone or update Android System WebView, or paste the key manually.")
                    .setPositiveButton("Paste key manually", (x, w) -> { clearPending(); manual(p); })
                    .setNegativeButton("Close", null).show();
        }
    }

    // Window widgets (main thread).
    private TextView titleView;
    private Button sideBtn;
    /** Seen a sign-in page for the current platform; when it lands back on the platform the key page is reloaded once. */
    private boolean sawLogin, reloadedAfterLogin, googleTabUsed, googleRetried;
    /** 4.4.11 loop guard: times this platform came (back) to a sign-in page, sign-in page loads, and the stopped state. */
    private int loginReturns, loginLoads;
    private boolean lastWasLogin, stuck;
    static final int MAX_LOGIN_RETURNS = 2, MAX_LOGIN_LOADS = 15;
    private long platformStarted;

    private void openWebViewInner(StudioDestinations.Preset p) {
        current = p;
        currentId = p.id;
        capturedKey = "";
        capturedServer = "";
        done = false;
        sawLogin = false;
        reloadedAfterLogin = false;
        googleRetried = false;
        loginReturns = 0;
        loginLoads = 0;
        lastWasLogin = false;
        stuck = false;
        platformStarted = System.currentTimeMillis();
        setPending(p);   // if the window is closed without a capture, the clipboard is checked
        awayInTab = false;
        persistPending();
        if (dlg == null || web == null) buildWindow();
        String step = linking ? "  " + p.name + " (" + linkPos + "/" + linkTotal + ")" : "  Connect " + p.name;
        titleView.setText(step);
        sideBtn.setText(linking ? "Skip" : "Paste key manually");
        setHint("Opening " + p.name + "\u2026 Sign in once if asked; CallVars finds the stream key by itself.", 0xFF555555);
        web.getSettings().setUserAgentString(DESKTOP_UA);
        web.loadUrl(keyPage(p));
        if (!dlg.isShowing()) dlg.show();
        reportedMiss = false;
        lastReport = "";
        main.removeCallbacks(reinject);
        main.postDelayed(reinject, 1000);
        MicDoctor.log("Live connect: opened " + p.name + " desktop key page");
    }

    private void setHint(String s, int color) {
        if (hint == null) return;
        hint.setText(s);
        hint.setTextColor(color);
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void buildWindow() {
        Dialog d = new Dialog(a, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10), Ui.dp(a, 4));
        bar.addView(Ui.pill(a, "Close", 0xFF8E8E93, v -> onCloseTapped()));
        titleView = Ui.label(a, "", 15, 0xFF222222);
        titleView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        bar.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));
        sideBtn = Ui.pill(a, "Skip", 0xFF2D7FF9, v -> onSideTapped());
        bar.addView(sideBtn);
        page.addView(bar);
        hint = Ui.label(a, "", 12, 0xFF555555);
        hint.setPadding(Ui.dp(a, 12), 0, Ui.dp(a, 12), Ui.dp(a, 6));
        page.addView(hint);

        WebView w = new WebView(a);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        // Desktop mode: desktop user agent, wide viewport zoomed out to fit, pinch zoom.
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(false);   // target=_blank opens right here, never in another app
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setUserAgentString(DESKTOP_UA);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);   // cookies persist across launches: each platform is a one-time sign-in
        cm.setAcceptThirdPartyCookies(w, true);
        w.addJavascriptInterface(new Bridge(), "CVLive");
        captureJs(a);
        w.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return route(v, r.getUrl(), r.getMethod());
            }
            @SuppressWarnings("deprecation")
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return route(v, Uri.parse(url), "GET");
            }
            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap fav) {
                currentHost = hostOf(url);
                checkGoogleRejected(url);
            }
            @Override public void onPageCommitVisible(WebView v, String url) {
                currentHost = hostOf(url);
                injectCapture(v);   // 4.4.12: as soon as the new page is visible, not only after every subresource loaded
            }
            @Override public void onPageFinished(WebView v, String url) {
                currentHost = hostOf(url);
                v.evaluateJavascript(CLEAN_JS, null);
                injectCapture(v);
                CookieManager.getInstance().flush();
                onPageSettled(v, url);
            }
        });
        w.setWebChromeClient(new android.webkit.WebChromeClient());
        w.setDownloadListener((url, ua, cd, mime, len) -> { });   // nothing to download here; never hand off
        page.addView(w, new LinearLayout.LayoutParams(-1, 0, 1f));
        d.setContentView(Ui.safe(page));
        Ui.lightBars(d.getWindow());
        d.setOnKeyListener((dd, code, ev) -> {
            if (code == android.view.KeyEvent.KEYCODE_BACK && ev.getAction() == android.view.KeyEvent.ACTION_UP && w.canGoBack()) { w.goBack(); return true; }
            return false;
        });
        d.setOnCancelListener(x -> onCloseTapped());
        dlg = d;
        web = w;
    }

    private void onCloseTapped() {
        if (linking) { closeWindow(false); linkStop(); }
        else closeWindow(true);
    }

    private void onSideTapped() {
        StudioDestinations.Preset p = current;
        if (p == null) return;
        if (!linking && stuck) { closeWindow(false); clearPending(); return; }
        if (!linking) { closeWindow(false); clearPending(); manual(p); return; }
        done = true;
        main.removeCallbacks(reinject);
        clearPending();
        recordCaptureMiss(p, "skipped");
        linkDone(p, skipReason(p));
    }

    /** What a Skip means for the summary: still on a sign-in page, TikTok without producer access, or just skipped. */
    private String skipReason(StudioDestinations.Preset p) {
        String url = web != null && web.getUrl() != null ? web.getUrl() : "";
        if (isLoginUrl(url)) return R_SIGNIN + " (skipped at the sign-in page).";
        if ("tiktok".equals(p.id)) return R_TIKTOK;
        return R_SKIPPED;
    }

    static final String R_LINKED = "Linked \u2713", R_SIGNIN = "Needs sign-in", R_SKIPPED = "Skipped",
            R_TIKTOK = "Needs TikTok LIVE Producer access (TikTok shows no stream key to this account; no app can get around that).";

    /** Schemes that hand off to another app or the Play Store. */
    private static final Pattern APP_SCHEME = Pattern.compile("^(intent|market|vnd\\.youtube|youtube|fb|fb-messenger|snssdk\\d+|tiktok|musically|instagram|twitter|twitch|kick|android-app)$");

    private static boolean isStoreOrHandoff(Uri u) {
        String h = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
        String path = u.getPath() == null ? "" : u.getPath();
        if (h.equals("play.google.com") && (path.startsWith("/store") || path.startsWith("/apps"))) return true;
        if (h.equals("market.android.com") || h.equals("apps.apple.com") || h.equals("itunes.apple.com")) return true;
        // Deferred deep-link services that bounce to the app or the store ("open in app").
        return h.endsWith(".app.link") || h.endsWith(".onelink.me") || h.endsWith(".page.link") || h.equals("app.adjust.com")
                || h.endsWith(".adj.st") || h.equals("go.onelink.me");
    }

    /**
     * Every navigation in the key-page window. Returns true (stay on the page) for anything that would leave CallVars:
     * intent://, market://, platform app schemes, Play Store / App Store links and open-in-app redirects. Mobile hosts are
     * rewritten to the desktop site. Google sign-in gets a desktop Firefox user agent (Google rejects embedded Chrome).
     */
    private boolean route(WebView v, Uri u, String method) {
        String sch = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        String h = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
        boolean get = method == null || "GET".equalsIgnoreCase(method);
        if (sch.equals("intent")) {
            // An intent link may name a web fallback; follow it only when it's an ordinary page (not a store).
            try {
                Intent it = Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME);
                String fb = it.getStringExtra("browser_fallback_url");
                if (fb != null) {
                    Uri f = Uri.parse(fb);
                    if ("https".equalsIgnoreCase(f.getScheme()) && !isStoreOrHandoff(f)) { v.loadUrl(fb); return true; }
                }
            } catch (Exception ignored) { }
            MicDoctor.log("Live connect: blocked an open-in-app link");
            return true;
        }
        if (sch.equals("http")) { v.loadUrl("https://" + u.toString().substring(7)); return true; }
        if (!(sch.equals("https") || sch.equals("about") || sch.equals("data") || sch.equals("blob"))) {
            if (APP_SCHEME.matcher(sch).matches()) MicDoctor.log("Live connect: blocked a " + sch + ": app link");
            return true;   // any other scheme would leave CallVars: stay here
        }
        if (!sch.equals("https")) return false;
        if (isStoreOrHandoff(u)) { MicDoctor.log("Live connect: blocked an app-store / open-in-app redirect"); return true; }
        if (get) {
            String desk = desktopHost(h);
            if (desk != null) { v.loadUrl(u.buildUpon().authority(desk).build().toString()); return true; }
        }
        // Google sign-in: switch user agent before the page loads (GET only; a POST keeps going as it is).
        String want = isGoogleSignIn(h) ? GOOGLE_UA : DESKTOP_UA;
        if (!want.equals(v.getSettings().getUserAgentString())) {
            v.getSettings().setUserAgentString(want);
            if (get) { v.loadUrl(u.toString()); return true; }
        }
        return false;
    }

    private static boolean isGoogleSignIn(String h) { return h.equals("accounts.google.com") || h.endsWith(".accounts.google.com"); }

    /** Mobile hosts to their desktop site (only reached if a page still sends us there). */
    private static String desktopHost(String h) {
        switch (h) {
            case "m.youtube.com": return "www.youtube.com";
            case "m.facebook.com": case "mobile.facebook.com": case "touch.facebook.com": case "mbasic.facebook.com": return "www.facebook.com";
            case "m.twitch.tv": return "www.twitch.tv";
            case "mobile.twitter.com": case "mobile.x.com": return "x.com";
            case "m.tiktok.com": return "www.tiktok.com";
            default: return null;
        }
    }

    /** Sign-in pages, to tell "still signing in" from "signed in, on the dashboard". */
    static boolean isLoginUrl(String url) {
        if (url == null) return false;
        String u = url.toLowerCase(Locale.ROOT);
        return u.contains("accounts.google.com") || u.contains("/login") || u.contains("/signin") || u.contains("/sign-in")
                || u.contains("/accounts/login") || u.contains("/i/flow/login") || u.contains("/checkpoint") || u.contains("/two_step_verification")
                || u.contains("passport.twitch.tv") || u.contains("/auth/");
    }

    /** Google's "This browser or app may not be secure" page (disallowed_useragent). */
    private void checkGoogleRejected(String url) {
        if (url == null) return;
        String u = url.toLowerCase(Locale.ROOT);
        if (u.contains("accounts.google.com") && (u.contains("/signin/rejected") || u.contains("disallowed_useragent"))) googleRejected(url);
    }

    private void googleRejected(String url) {
        StudioDestinations.Preset p = current;
        if (p == null || done) return;
        if (!googleRetried && web != null) {
            // One retry with the plain desktop user agent before giving up on the in-app sign-in.
            googleRetried = true;
            web.getSettings().setUserAgentString(DESKTOP_UA);
            web.loadUrl(keyPage(p));
            return;
        }
        MicDoctor.log("Live connect: Google refused the in-app sign-in");
        if ("youtube".equals(p.id) && !ytTried) {
            // 4.4.11: the phone's own Google account instead of another sign-in.
            done = true;
            main.removeCallbacks(reinject);
            if (!linking) closeWindow(false);
            main.post(() -> linkYouTubeNative(p));
            return;
        }
        if (googleTabUsed) {
            // Already went through the browser once this session: don't loop.
            done = true;
            main.removeCallbacks(reinject);
            if (linking) { clearPending(); linkDone(p, R_SIGNIN + ": Google won't let apps sign in to YouTube on this phone."); }
            else setHint("Google won't sign in inside apps on this phone. Use Paste key manually for YouTube.", 0xFFD70015);
            return;
        }
        done = true;
        main.post(() -> openGoogleSignInTab(p, null));
    }

    /** After each page load: notice a finished sign-in and go (back) to the key page; check Google's refusal page text. */
    private void onPageSettled(WebView v, String url) {
        StudioDestinations.Preset p = current;
        if (p == null || done) return;
        if (isLoginUrl(url)) {
            if (!lastWasLogin) loginReturns++;
            lastWasLogin = true;
            loginLoads++;
            if (loginReturns > MAX_LOGIN_RETURNS || loginLoads > MAX_LOGIN_LOADS) { signInStuck(p); return; }
            sawLogin = true;
            setHint("Sign in to " + p.name + " (one time only; CallVars remembers it). It carries on by itself after.", 0xFF555555);
            if (hostOf(url).contains("accounts.google.com"))
                v.evaluateJavascript("(function(){var t=(document.body&&document.body.innerText||'');"
                        + "return /may not be secure|disallowed_useragent|browser or app may not be secure/i.test(t)?'1':'0';})()",
                        r -> { if ("\"1\"".equals(r)) googleRejected(url); });
            return;
        }
        lastWasLogin = false;
        if (!hostAllowed(p.id, hostOf(url))) return;
        if (sawLogin && !reloadedAfterLogin && !sameKeyPage(url, keyPage(p))) {
            // Signed in, but the platform landed on its home page: open the key page again, once.
            reloadedAfterLogin = true;
            setHint("Signed in \u2713 Opening the " + p.name + " stream key page\u2026", 0xFF1E8E3E);
            v.loadUrl(keyPage(p));
            return;
        }
        setHint(keyHint(p), 0xFF555555);
    }

    /**
     * 4.4.11: the platform keeps sending the window back to its sign-in page (Google often refuses embedded sign-ins and
     * bounces). Stop loading and say so, with Skip, instead of asking him to sign in again.
     */
    private void signInStuck(StudioDestinations.Preset p) {
        if (stuck) return;
        stuck = true;
        done = true;
        main.removeCallbacks(reinject);
        if (web != null) { try { web.stopLoading(); web.loadUrl("about:blank"); } catch (Exception ignored) { } }
        setHint("Sign-in isn't going through here.", 0xFFD70015);
        if (sideBtn != null) sideBtn.setText("Skip");
        MicDoctor.log("Live connect: " + p.name + " sign-in kept looping; stopped (" + loginReturns + " returns, " + loginLoads + " loads)");
        if (a.isFinishing()) return;
        AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle("Sign-in isn't going through here")
                .setMessage(p.name + " keeps sending this page back to its sign-in, so CallVars stopped instead of asking you again.")
                .setPositiveButton("Skip", (d, w) -> stuckSkip(p))
                .setOnCancelListener(d -> stuckSkip(p));
        if ("youtube".equals(p.id) && !ytTried)
            b.setNeutralButton("Use phone's Google account", (d, w) -> {
                if (!linking) closeWindow(false);
                linkYouTubeNative(p);
            });
        else if (!linking)
            b.setNeutralButton("Paste key manually", (d, w) -> { closeWindow(false); clearPending(); manual(p); });
        b.show();
    }

    private void stuckSkip(StudioDestinations.Preset p) {
        clearPending();
        if (linking) linkDone(p, R_SIGNIN + ": the sign-in kept looping on the in-app page, so it was skipped.");
        else closeWindow(false);
    }

    private static boolean sameKeyPage(String url, String key) {
        try { return Uri.parse(url).getPath() != null && Uri.parse(url).getPath().startsWith(Uri.parse(key).getPath()); }
        catch (Exception e) { return false; }
    }

    /** What, if anything, the page still needs from him before it shows a key. */
    private static String keyHint(StudioDestinations.Preset p) {
        switch (p.id) {
            case "tiktok": return "Looking for the TikTok key\u2026 TikTok only shows one after you set a title and tap Save & Go LIVE on this page (you're not live yet), and only to accounts with LIVE Producer access.";
            case "instagram": return "Looking for the Instagram key\u2026 If none shows, tap Create > Live video on this page; the key appears there for accounts allowed to go live from software.";
            case "x": return "Looking for the X key\u2026 If none shows, create an RTMP source on this page; X needs Premium for streaming software.";
            case "facebook": return "Looking for the Facebook key\u2026 CallVars picks Streaming software on this page by itself. Later, start the stream from CallVars' Go Live, not Facebook's.";
            default: return "Looking for the " + p.name + " stream key\u2026 If it doesn't show up by itself, tap Copy next to it on this page.";
        }
    }

    private static String hostOf(String url) {
        try { String h = Uri.parse(url).getHost(); return h == null ? "" : h; } catch (Exception e) { return ""; }
    }

    /** Single-page dashboards swap content without a page load: run the scan again every 2 s (the hooks install once). */
    private final Runnable reinject = new Runnable() {
        @Override public void run() {
            WebView w = web;
            if (w == null || done) return;
            injectCapture(w);
            String u = w.getUrl();
            if (u != null && !isLoginUrl(u) && current != null && hostAllowed(current.id, hostOf(u))) onPageSettledSpa(w, u);
            long age = System.currentTimeMillis() - platformStarted;
            // 4.4.12: every second for the first minute on the key page, then every 2 s. At the one-minute mark with no key,
            // the capture report is written for diagnostics and the hint says what to tap.
            if (age > 60_000 && !reportedMiss && current != null && u != null && !isLoginUrl(u)) {
                reportedMiss = true;
                recordCaptureMiss(current, "no key after 60 s on the page");
                setHint("Still looking for the " + current.name + " key\u2026 Tap Copy (or Show) next to the stream key on this page and CallVars takes it.", 0xFFB26B00);
            }
            main.postDelayed(this, age < 60_000 ? 1000 : 2000);
        }
    };

    /** A sign-in finished inside a single-page app (no page load): same as onPageSettled for the reload-once rule. */
    private void onPageSettledSpa(WebView w, String url) {
        if (sawLogin && !reloadedAfterLogin) onPageSettled(w, url);
    }

    private void closeWindow(boolean checkClipboardAfter) {
        main.removeCallbacks(reinject);
        if (!done && current != null && capturedKey.isEmpty() && !lastReport.isEmpty() && !reportedMiss) recordCaptureMiss(current, "window closed");
        WebView w = web;
        Dialog d = dlg;
        web = null;
        dlg = null;
        hint = null;
        titleView = null;
        sideBtn = null;
        if (w != null) {
            try { w.removeJavascriptInterface("CVLive"); } catch (Exception ignored) { }
            try { w.stopLoading(); w.destroy(); } catch (Exception ignored) { }
        }
        if (d != null) { d.setOnCancelListener(null); try { d.dismiss(); } catch (Exception ignored) { } }
        CookieManager.getInstance().flush();
        if (checkClipboardAfter && !done && current != null) {
            if (!capturedKey.isEmpty()) { StudioDestinations.Preset p = current; String k = capturedKey; useKey(p, k); }
            else main.postDelayed(() -> checkClipboard(true), 300);
        }
    }

    // ===================================================================== capture

    private final class Bridge {
        /** kind = "key" | "server" | "copy"; called on a WebView thread. Values are never logged. */
        @JavascriptInterface
        public void found(String kind, String value) {
            String id = currentId, host = currentHost;
            if (value == null || !hostAllowed(id, host)) return;
            String v = value.trim();
            main.post(() -> onFound(id, kind == null ? "" : kind, v));
        }

        /** 4.4.12: counts from the page scan (never a value), kept for the capture report. */
        @JavascriptInterface
        public void report(String json) {
            if (json == null || json.length() > 2000) return;
            main.post(() -> lastReport = sanitizeReport(json));
        }
    }

    private void onFound(String id, String kind, String v) {
        StudioDestinations.Preset p = current;
        if (p == null || done || !p.id.equals(id)) return;
        if (looksLikeServer(v)) {
            if (takesCapturedServer(p)) capturedServer = v;
        } else if (looksLikeKey(p.id, v, true) || ("copy".equals(kind) && looksLikeKey(p.id, v, false))) {
            capturedKey = v;
        } else {
            return;
        }
        String server = !capturedServer.isEmpty() ? capturedServer : p.defaultUrl;
        if (!capturedKey.isEmpty() && !server.isEmpty()) {
            done = true;
            main.removeCallbacks(reinject);
            String k = capturedKey;
            // Link all keeps the same window for the next platform; a single Connect closes it.
            if (!linking) closeWindow(false);
            save(p, server, k);
        } else if (!capturedKey.isEmpty()) {
            setHint("Got the stream key (" + mask(capturedKey) + "). Now the Server URL: it's picked up as soon as it shows on this page.", 0xFF1E8E3E);
        }
    }

    boolean checkClipboard(boolean afterClose) {
        StudioDestinations.Preset p = pending;
        if (p == null) return true;
        if (System.currentTimeMillis() > pendingUntil) { clearPending(); return true; }
        String clip = clipText();
        String miss = "No " + p.name + " stream key on the clipboard. Tap Connect again, or Paste key manually.";
        if (clip.isEmpty() || clip.hashCode() == declinedClipHash || clip.hashCode() == usedClipHash) {
            if (afterClose) toast(miss);
            return false;
        }
        if (looksLikeServer(clip)) {
            usedClipHash = clip.hashCode();
            if (takesCapturedServer(p)) {
                if (hasFixedServer(p) && dests.load(p).key.isEmpty()) {
                    // The preset already covers it; keep this one in case the platform gave a regional server, and wait for the key.
                    pendingServer = clip.trim();
                    persistPending();
                    toast(p.name + "'s server is already filled in. Copy the Stream key and come back.");
                    return true;
                }
                if (finishWithServer(p, clip.trim())) return true;   // key already saved: this completes the link
                pendingServer = clip.trim();
                persistPending();
                MicDoctor.log("Live connect: " + p.name + " server URL picked up from the clipboard");
                if (linking) {
                    toast("Got the " + p.name + " Server URL \u2713. Opening " + p.name + " again for the Stream key.");
                    main.postDelayed(() -> openWebView(p), 1200);
                } else {
                    toast("Got the " + p.name + " Server URL \u2713. Now tap Connect again, copy the Stream key and come back.");
                }
            } else {
                toast("That's a server URL. CallVars already has " + p.name + "'s server; copy the Stream key instead.");
            }
            return true;
        }
        String key = clip.trim();
        if (looksLikeKey(p.id, key, true)) { usedClipHash = clip.hashCode(); useKey(p, key); return true; }
        if (!looksLikeKey(p.id, key, false)) { if (afterClose) toast(miss); return false; }
        new AlertDialog.Builder(a).setTitle("Use this key for " + p.name + "?")
                .setMessage("Found something that looks like a stream key on the clipboard: " + mask(key) + ". It's saved encrypted on this phone and the clipboard is cleared.")
                .setPositiveButton("Use this key", (d, w) -> { usedClipHash = clip.hashCode(); useKey(p, key); })
                .setNegativeButton("Not this", (d, w) -> { declinedClipHash = clip.hashCode(); if (linking) notFound(p); })
                .show();
        return true;
    }

    /**
     * Saves a key with the preset server (or the one picked up from the clipboard). 4.4.7: when the platform has no fixed
     * server and none was picked up yet, the key is saved on its own and he's sent back for the Server URL (no typing).
     */
    private void useKey(StudioDestinations.Preset p, String key) {
        String captured = !pendingServer.isEmpty() ? pendingServer : (!capturedServer.isEmpty() && p.id.equals(currentId) ? capturedServer : "");
        String server = !captured.isEmpty() && takesCapturedServer(p) ? captured : p.defaultUrl;
        if (server.isEmpty()) {
            StudioDestinations.Dest saved = dests.load(p);
            if (looksLikeServer(saved.url)) server = saved.url.trim();   // a server he saved earlier for this platform
        }
        if (server.isEmpty()) {
            StudioDestinations.Dest d = dests.load(p);
            d.key = key;
            if (!dests.save(d)) { storageFailed(p); return; }
            wipeClipboard(key);
            usedClipHash = 0;
            toast("Got the " + p.name + " Stream key \u2713. It also needs the Server URL; opening " + p.name + " for it.");
            MicDoctor.log("Live connect: " + p.name + " key saved, waiting for its server URL");
            listener.onConnected(d, false);
            if (linking) main.postDelayed(() -> openWebView(p), 1200);
            return;
        }
        clearPending();
        save(p, server, key);
    }

    /** A Server URL from the clipboard for a platform whose key is already saved: finishes the link. */
    private boolean finishWithServer(StudioDestinations.Preset p, String server) {
        StudioDestinations.Dest d = dests.load(p);
        if (d.key == null || d.key.trim().isEmpty()) return false;
        clearPending();
        save(p, server, d.key.trim());
        return true;
    }

    private void storageFailed(StudioDestinations.Preset p) {
        MicDoctor.log("Live connect: " + p.name + " key could not be saved (" + SecureStore.health() + ")");
        new AlertDialog.Builder(a).setTitle(p.name + ": couldn't save the key")
                .setMessage("The stream key was found but this phone's secure storage refused to save it ("
                        + SecureStore.health() + "). Restart CallVars and tap Connect again.")
                .setPositiveButton("OK", null).show();
    }

    // ===================================================================== 4.4.10 Link all: one continuous in-app flow

    /** The order Link all walks; Tagged and Custom have no web page that gives a key, so they get a reason instead. */
    static final String[] LINK_ORDER = {"youtube", "facebook", "twitch", "kick", "x", "tiktok", "instagram"};
    private static final String[][] NO_LINK = {
            {"tagged", "Tagged streams only from the Tagged app; it gives no stream key a third-party app can link."},
            {"custom", "Custom RTMP has no account to sign in to. Use Paste key manually with the server and key your service gives you."},
    };
    private final List<StudioDestinations.Preset> linkQueue = new ArrayList<>();
    private final java.util.LinkedHashMap<String, String> linkResults = new java.util.LinkedHashMap<>();
    private boolean linking;
    private StudioDestinations.Preset linkCurrent;
    private int linkPos, linkTotal;

    boolean linking() { return linking; }

    /**
     * Walks every platform that isn't linked yet in ONE in-app desktop window: opens each key page, waits for the sign-in
     * (first time only; cookies persist), captures the key (and server where needed), shows "<name> linked ✓" and moves on
     * by itself. Skip is the only button. Ends with a one-screen summary.
     */
    void linkAll() {
        linkQueue.clear();
        linkResults.clear();
        googleTabUsed = false;
        ytTried = false;
        for (String id : LINK_ORDER) {
            StudioDestinations.Preset p = StudioDestinations.preset(id);
            if (p == null) continue;
            if (dests.load(p).ready()) linkResults.put(p.name, R_LINKED + " (already)");
            else linkQueue.add(p);
        }
        for (String[] n : NO_LINK) {
            StudioDestinations.Preset p = StudioDestinations.preset(n[0]);
            if (p != null && !dests.load(p).ready()) linkResults.put(p.name, "Not linkable: " + n[1]);
        }
        if (linkQueue.isEmpty()) { linkSummary(); return; }
        linking = true;
        linkPos = 0;
        linkTotal = linkQueue.size();
        MicDoctor.log("Live connect: Link all started (" + linkTotal + " to link)");
        linkNext();
    }

    private void linkNext() {
        if (!linking) return;
        if (linkQueue.isEmpty()) { linking = false; linkCurrent = null; closeWindow(false); linkSummary(); return; }
        linkCurrent = linkQueue.remove(0);
        linkPos++;
        // 4.4.11: YouTube uses the phone's Google account first; the in-app page only as the fallback.
        if ("youtube".equals(linkCurrent.id) && !ytTried) { linkYouTubeNative(linkCurrent); return; }
        openWebView(linkCurrent);
    }

    private void linkDone(StudioDestinations.Preset p, String result) {
        linkResults.put(p.name, result);
        if (!linking) return;
        main.postDelayed(this::linkNext, 900);
    }

    private void linkStop() {
        if (linkCurrent != null && !linkResults.containsKey(linkCurrent.name)) {
            String r = R_SKIPPED + " (you closed Link all here).";
            if ("tiktok".equals(linkCurrent.id)) r = R_TIKTOK;
            linkResults.put(linkCurrent.name, r);
        }
        for (StudioDestinations.Preset q : linkQueue) linkResults.put(q.name, R_SKIPPED + " (you closed Link all before this one).");
        linkQueue.clear();
        linking = false;
        linkCurrent = null;
        clearPending();
        linkSummary();
    }

    private void linkSummary() {
        StringBuilder linked = new StringBuilder(), other = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : linkResults.entrySet()) {
            StringBuilder b = e.getValue().startsWith(R_LINKED) ? linked : other;
            b.append(e.getKey()).append(": ").append(e.getValue()).append("\n");
        }
        String msg = (linked.length() > 0 ? linked.toString() : "Nothing linked this time.\n")
                + (other.length() > 0 ? "\n" + other : "");
        MicDoctor.log("Live connect: Link all finished");
        if (!a.isFinishing())
            new AlertDialog.Builder(a).setTitle("Linking finished").setMessage(msg.trim()).setPositiveButton("OK", null).show();
        listener.onConnected(null, false);
    }

    /** After the browser trip for a Google sign-in found nothing (single Connect): what went wrong and the ways forward. */
    private void notFound(StudioDestinations.Preset p) {
        if (p == null || a.isFinishing()) return;
        MicDoctor.log("Live connect: came back from " + p.name + " with no stream key on the clipboard");
        if (linking) { clearPending(); linkDone(p, R_SIGNIN + ": Google wouldn't sign in inside CallVars and no key came back from the browser."); return; }
        new AlertDialog.Builder(a).setTitle(p.name + ": no stream key found")
                .setMessage("CallVars checks the clipboard when you come back, and nothing shaped like a " + p.name
                        + " stream key was on it.\n\nWhy it can fail: " + p.note)
                .setPositiveButton("Try again", (d, w) -> connect(p))
                .setNegativeButton("Paste key manually", (d, w) -> { clearPending(); manual(p); })
                .show();
    }
    private String clipText() {
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return "";
            ClipData c = cm.getPrimaryClip();
            if (c == null || c.getItemCount() == 0) return "";
            CharSequence t = c.getItemAt(0).coerceToText(a);
            return t == null ? "" : t.toString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    /** Clears the clipboard if it holds this key (the site's Copy button or the user put it there). */
    private void wipeClipboard(String key) {
        try {
            if (!clipText().equals(key.trim())) return;
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip();
            else cm.setPrimaryClip(ClipData.newPlainText("", ""));
        } catch (Exception ignored) { }
    }

    private void save(StudioDestinations.Preset p, String server, String key) {
        done = true;   // stops the page scan; a single Connect's window closes (Link all reuses it for the next platform)
        main.removeCallbacks(reinject);
        if (!linking) closeWindow(false);
        StudioDestinations.Dest d = dests.load(p);
        d.url = server;
        d.key = key;
        int othersOn = 0;
        for (StudioDestinations.Dest o : dests.active()) if (!o.preset.id.equals(p.id)) othersOn++;
        boolean enable = d.ready() && othersOn < StudioDestinations.MAX_AT_ONCE;
        if (enable) d.enabled = true;
        if (!dests.save(d)) {
            storageFailed(p);
            if (linking) linkDone(p, "Not linked: secure storage refused to save the key (" + SecureStore.health() + ").");
            return;
        }
        wipeClipboard(key);
        main.postDelayed(() -> wipeClipboard(key), 1500);
        try { plain().edit().remove("live_capture_report_" + p.id).apply(); } catch (Exception ignored) { }   // the site's own Copy can land a moment after the hook fired
        clearPending();
        current = null;
        currentId = "";
        MicDoctor.log("Live connect: " + p.name + " connected" + (enable ? "" : " (not turned on: 3 already on)"));
        Toast.makeText(a, shortName(p) + " linked \u2713 " + mask(key)
                + (enable ? "" : ". 3 destinations are already on; turn one off to use this one."), Toast.LENGTH_LONG).show();
        listener.onConnected(d, enable);
        if (linking) linkDone(p, R_LINKED + (enable ? "" : " (not turned on: 3 already on)"));
    }

    static String shortName(StudioDestinations.Preset p) {
        switch (p.id) {
            case "facebook": return "Facebook";
            case "instagram": return "Instagram";
            case "tiktok": return "TikTok";
            default: return p.name;
        }
    }

    // ===================================================================== 4.4.12 capture script + capture report

    private static volatile String captureJs;
    private boolean reportedMiss;
    /** Latest page-scan counts (no values) for the current platform. */
    private String lastReport = "";

    /** The capture script lives in assets/live_capture.js (readable, testable); read once. */
    static String captureJs(Context c) {
        String js = captureJs;
        if (js != null) return js;
        try (java.io.InputStream in = c.getAssets().open("live_capture.js")) {
            js = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            js = CAPTURE_JS;   // the 4.4.10 scan as a fallback
            MicDoctor.log("Live connect: capture script asset missing, using the built-in scan");
        }
        captureJs = js;
        return js;
    }

    private void injectCapture(WebView v) {
        String id = currentId;
        if (v == null || id.isEmpty()) return;
        v.evaluateJavascript("window.__cvPid='" + id.replaceAll("[^a-z]", "") + "';" + captureJs(a), null);
    }

    /** Keeps only known counter names with integer values: the report can never carry a key. */
    static String sanitizeReport(String json) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            StringBuilder b = new StringBuilder();
            for (String k : new String[]{"inputs", "password", "labelled", "masked", "iframes", "crossFrames", "shadowRoots", "toggles",
                    "fbSoftware", "fbPersistent", "textHits", "sent", "hooks"}) {
                if (!o.has(k)) continue;
                b.append(b.length() > 0 ? " " : "").append(k).append('=').append(Math.max(0, Math.min(99999, o.optInt(k, 0))));
            }
            return b.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Saved (no key values) when a page gave no key: which detectors ran, field counts, iframe / shadow presence and the page
     * host + path (no query). app_diagnostics includes it, so CallVars' chat can explain why a platform didn't fill in.
     */
    private void recordCaptureMiss(StudioDestinations.Preset p, String why) {
        try {
            String url = web != null && web.getUrl() != null ? web.getUrl() : "";
            Uri u = Uri.parse(url);
            String where = (u.getHost() == null ? "?" : u.getHost()) + (u.getPath() == null ? "" : u.getPath());
            if (where.length() > 120) where = where.substring(0, 120);
            String line = new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new java.util.Date()) + " " + p.name + ": " + why
                    + " @ " + MicDoctor.redact(where) + (isLoginUrl(url) ? " (sign-in page)" : "")
                    + " · detectors: input-scan, shadow-roots, same-origin-iframes, show-toggles, text-scan, copy-hooks"
                    + ("facebook".equals(p.id) ? ", fb-streaming-software, fb-persistent-key" : "")
                    + " · " + (lastReport.isEmpty() ? "scan never reported (script didn't run on this page)" : lastReport);
            plain().edit().putString("live_capture_report_" + p.id, line).apply();
            MicDoctor.log("Live connect capture report: " + line);
        } catch (Exception ignored) { }
    }

    /** All saved capture reports, for app_diagnostics. */
    static String captureReports(Context c) {
        StringBuilder b = new StringBuilder();
        SharedPreferences sp = c.getSharedPreferences("callvars", Context.MODE_PRIVATE);
        for (StudioDestinations.Preset p : StudioDestinations.PRESETS) {
            String l = sp.getString("live_capture_report_" + p.id, "");
            if (!l.isEmpty()) b.append("  ").append(l).append('\n');
        }
        return b.length() == 0 ? "" : "Live Studio key capture (pages that gave no key):\n" + b;
    }

    // ===================================================================== manual

    private java.util.function.Consumer<StudioDestinations.Dest> manualEditor;

    /** LiveStudio's existing Set up form (server URL + key), used for "Paste key manually". */
    void setManualEditor(java.util.function.Consumer<StudioDestinations.Dest> editor) { manualEditor = editor; }

    void manual(StudioDestinations.Preset p) {
        if (manualEditor != null) manualEditor.accept(dests.load(p));
        else toast("Open Live Studio to paste the " + p.name + " key manually.");
    }

    void release() {
        // The pending Connect is kept (saved) so a return after Android recreated the screen still picks the key up.
        main.removeCallbacks(clipPoll);
        closeWindow(false);
        try { a.getApplication().unregisterActivityLifecycleCallbacks(lifecycle); } catch (Exception ignored) { }
    }

    /** 4.4.10: desktop Chrome on Windows, so every platform serves its desktop dashboard instead of "get the app". */
    static final String DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    /** Only on accounts.google.com: Google refuses embedded Chrome ("disallowed_useragent") more often than desktop Firefox. */
    static final String GOOGLE_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0";

    /**
     * 4.4.10 desktop mode clean-up: a desktop-width layout (like the browser's "Desktop site") and hidden "open in app" /
     * app-install banners. Only banner-shaped selectors are hidden, so the page itself is untouched.
     */
    static final String CLEAN_JS = "(function(){try{"
            + "if(!/accounts\\.google|login|signin/i.test(location.href)){"
            + "var m=document.querySelector('meta[name=viewport]');if(!m){m=document.createElement('meta');m.name='viewport';(document.head||document.documentElement).appendChild(m);}"
            + "if(m.content!=='width=1100')m.content='width=1100';}"
            + "if(!document.getElementById('cv-noapp')){var st=document.createElement('style');st.id='cv-noapp';"
            + "st.textContent='[id*=\\\"smartbanner\\\" i],[class*=\\\"smartbanner\\\" i],[class*=\\\"smart-banner\\\" i],[id*=\\\"app-banner\\\" i],"
            + "[class*=\\\"app-banner\\\" i],[class*=\\\"AppBanner\\\"],[class*=\\\"open-in-app\\\" i],[class*=\\\"OpenInApp\\\"],"
            + "[data-testid*=\\\"open-in-app\\\" i],[data-testid*=\\\"app-download\\\" i],ytm-app-promo-renderer,ytm-mealbar-promo-renderer"
            + "{display:none!important}';(document.head||document.documentElement).appendChild(st);}"
            + "}catch(e){}})();";

    /**
     * Installs the copy hooks once per document, then scans every input / textarea (through shadow roots) for a value
     * labelled like a stream key or server URL. Reports through CVLive.found(kind, value); Java validates the shape.
     */
    static final String CAPTURE_JS = "(function(){try{"
            + "var B=window.CVLive;if(!B)return;"
            + "function send(k,v){try{if(v&&typeof v==='string'&&v.length<400)B.found(k,v.trim());}catch(e){}}"
            + "if(!window.__cvLiveHooks){window.__cvLiveHooks=1;"
            + " try{if(navigator.clipboard&&navigator.clipboard.writeText){var ow=navigator.clipboard.writeText.bind(navigator.clipboard);"
            + "  navigator.clipboard.writeText=function(t){send('copy',String(t));return ow(t);};}}catch(e){}"
            + " try{if(navigator.clipboard&&navigator.clipboard.write){var ow2=navigator.clipboard.write.bind(navigator.clipboard);"
            + "  navigator.clipboard.write=function(items){try{(items||[]).forEach(function(it){if(it.types&&it.types.indexOf('text/plain')>=0)"
            + "   it.getType('text/plain').then(function(b){return b.text();}).then(function(t){send('copy',t);});});}catch(e){}return ow2(items);};}}catch(e){}"
            + " try{var osd=DataTransfer.prototype.setData;DataTransfer.prototype.setData=function(f,d){if(String(f).indexOf('text')>=0)send('copy',String(d));return osd.apply(this,arguments);};}catch(e){}"
            + " function selText(){try{var ae=document.activeElement;if(ae&&(ae.tagName==='INPUT'||ae.tagName==='TEXTAREA')&&typeof ae.selectionStart==='number')"
            + "  return ae.value.substring(ae.selectionStart,ae.selectionEnd);return String(window.getSelection()||'');}catch(e){return '';}}"
            + " document.addEventListener('copy',function(){send('copy',selText());},true);"
            + " try{var oec=document.execCommand.bind(document);document.execCommand=function(c){if(String(c).toLowerCase()==='copy')send('copy',selText());return oec.apply(document,arguments);};}catch(e){}"
            + "}"
            + "function lab(el){var s=[el.getAttribute('aria-label'),el.getAttribute('placeholder'),el.name,el.id,el.getAttribute('data-a-target')].join(' ');"
            + " try{if(el.labels)for(var i=0;i<el.labels.length;i++)s+=' '+el.labels[i].textContent;}catch(e){}"
            + " try{var lb=el.getAttribute('aria-labelledby');if(lb)lb.split(' ').forEach(function(x){var n=document.getElementById(x);if(n)s+=' '+n.textContent;});}catch(e){}"
            + " var p=el.parentElement;for(var j=0;j<4&&p;j++,p=p.parentElement){var t=(p.innerText||p.textContent||'');if(t.length<300){s+=' '+t;}}"
            + " return s.toLowerCase();}"
            + "function scan(root,depth){if(!root||depth>6)return;var els=root.querySelectorAll('input,textarea');"
            + " for(var i=0;i<els.length;i++){var el=els[i],v=(el.value||'').trim();if(v.length<10||v.indexOf(' ')>=0)continue;"
            + "  if(/^rtmps?:\\/\\//i.test(v)){send('server',v);continue;}"
            + "  var l=lab(el);if(l.indexOf('key')>=0||l.indexOf('clave')>=0||/^(live_|FB-|sk_)/.test(v)||/^[a-z0-9]{4}(-[a-z0-9]{4}){3,4}$/i.test(v))send('key',v);}"
            + " var all=root.querySelectorAll('*');for(var k=0;k<all.length;k++)if(all[k].shadowRoot)scan(all[k].shadowRoot,depth+1);}"
            + "function scanText(root,depth){if(!root||depth>6)return;"
            + " var els=root.querySelectorAll('[aria-label*=\\\"stream key\\\" i],[class*=\\\"stream-key\\\" i],[class*=\\\"streamkey\\\" i],[class*=\\\"stream_key\\\" i],"
            + "[id*=\\\"stream-key\\\" i],[id*=\\\"streamkey\\\" i],[data-testid*=\\\"stream-key\\\" i],[data-a-target*=\\\"stream-key\\\" i],[data-a-target*=\\\"stream_key\\\" i]');"
            + " for(var i=0;i<els.length;i++){var e=els[i];var v=(e.value||e.getAttribute('value')||((e.children.length===0)?e.textContent:'')||'').trim();"
            + "  if(v.length>=10&&v.length<200&&v.indexOf(' ')<0)send(/^rtmps?:/i.test(v)?'server':'key',v);}"
            + " var all=root.querySelectorAll('*');for(var k=0;k<all.length;k++)if(all[k].shadowRoot)scanText(all[k].shadowRoot,depth+1);}"
            + "scan(document,0);scanText(document,0);"
            + "}catch(e){}})();";
}
