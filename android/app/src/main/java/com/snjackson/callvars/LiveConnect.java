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
 * 4.4.6 Live Studio one-tap Connect: get a platform's stream key without copying, pasting or typing server URLs.
 *
 * - Connect opens the platform's own stream-key page in an in-app WebView (persistent cookies: sign in once). Injected
 *   JavaScript reads the stream-key field (and a server URL field where the platform has no fixed server) and hooks the
 *   site's own Copy button (navigator.clipboard.writeText, document copy events, execCommand('copy')).
 * - YouTube opens in a Chrome Custom Tab instead: Google refuses sign-in inside embedded WebViews ("This browser or app
 *   may not be secure"), so the user taps YouTube Studio's Copy button and the key is picked up from the clipboard when
 *   CallVars comes back to the screen. The WebView also switches to a Custom Tab by itself if any page sends it to a
 *   Google sign-in.
 * - Fallback for everything: when the window closes or the app resumes, the clipboard is checked for something shaped
 *   like that platform's stream key and a one-tap "Use this key" is offered.
 *
 * On capture the key is saved in SecureStore with the preset (or captured) server URL, the destination is turned on
 * (respecting the 3-at-once limit), the window closes and the clipboard is wiped if it holds the key. Keys are never
 * logged; only "connected" / "not found" lines go to the diagnostics log.
 */
final class LiveConnect {
    interface Listener { void onConnected(StudioDestinations.Dest d, boolean enabled); }

    private final Activity a;
    private final StudioDestinations dests;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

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
            case "youtube": return "https://studio.youtube.com/channel/UC/livestreaming/stream";   // "UC" = your own channel
            case "facebook": return "https://www.facebook.com/live/producer";
            case "twitch": return "https://dashboard.twitch.tv/settings/stream";
            case "kick": return "https://kick.com/dashboard/settings/stream";
            default: return p.link;
        }
    }

    /** Google blocks sign-in in embedded WebViews, so YouTube goes through a Custom Tab + clipboard. */
    static boolean usesCustomTab(StudioDestinations.Preset p) { return "youtube".equals(p.id); }

    private static boolean hostAllowed(String id, String host) {
        String h = host == null ? "" : host.toLowerCase(Locale.ROOT);
        switch (id) {
            case "youtube": return h.endsWith("youtube.com");
            case "facebook": return h.endsWith("facebook.com");
            case "twitch": return h.endsWith("twitch.tv");
            case "kick": return h.endsWith("kick.com");
            case "tiktok": return h.endsWith("tiktok.com");
            case "instagram": return h.endsWith("instagram.com") || h.endsWith("facebook.com");
            case "x": return h.endsWith("x.com") || h.endsWith("twitter.com");
            default: return !h.isEmpty();
        }
    }

    private static final Pattern YT = Pattern.compile("^[a-z0-9]{4}(-[a-z0-9]{4}){3,4}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TWITCH = Pattern.compile("^live_[0-9]+_[A-Za-z0-9]{16,}$");
    private static final Pattern FB = Pattern.compile("^FB-[A-Za-z0-9_\\-?&=.]{16,}$");
    private static final Pattern GENERIC = Pattern.compile("^[A-Za-z0-9_\\-?&=.:]{16,200}$");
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
            case "facebook": return FB.matcher(v).matches();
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
     * 4.4.7: every platform opens in a Chrome Custom Tab, which shares his Chrome sign-in (the in-app WebView has its own
     * cookie jar, so his existing sessions never carried over and nothing was captured). The key is taken from the
     * clipboard when he comes back. The in-app window stays as a fallback ("Sign in inside CallVars").
     */
    void connect(StudioDestinations.Preset p) {
        if (p == null) { toast("Connect: no platform was chosen."); return; }
        openCustomTab(p);
    }

    /** The old in-app sign-in window, offered as a fallback. */
    void connectInApp(StudioDestinations.Preset p) {
        if (p == null) return;
        openWebView(p);
    }

    static boolean hasFixedServer(StudioDestinations.Preset p) { return !p.defaultUrl.isEmpty(); }

    /** A server picked up from the page/clipboard may replace the preset (regional Facebook / Instagram / X servers). */
    static boolean takesCapturedServer(StudioDestinations.Preset p) {
        return !hasFixedServer(p) || !StudioDestinations.serverAlwaysPreset(p);
    }

    /** A browser that supports Custom Tabs: Chrome first (where he's signed in), then the default browser, then any. */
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
                Intent svc = new Intent("android.support.customtabs.action.CustomTabsService").setPackage(pkg);
                if (pm.resolveService(svc, 0) != null && !cct.contains(pkg)) cct.add(pkg);
            }
            for (String pref : new String[]{"com.android.chrome", "com.chrome.beta", "com.chrome.dev"}) if (cct.contains(pref)) return pref;
            if (defPkg != null && cct.contains(defPkg)) return defPkg;
            if (!cct.isEmpty()) return cct.get(0);
            return defPkg != null && !"android".equals(defPkg) ? defPkg : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Chrome Custom Tab (no library needed: the session extra marks the VIEW intent as a Custom Tab). */
    private void openCustomTab(StudioDestinations.Preset p) {
        closeWindow(false);
        setPending(p);
        String url = keyPage(p);
        String pkg = customTabsPackage();
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        Bundle extras = new Bundle();
        extras.putBinder("android.support.customtabs.extra.SESSION", null);
        i.putExtras(extras);
        i.putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", 0xFF101014);
        // Pinning the browser keeps Android from handing studio.youtube.com / facebook.com to the platform's own app,
        // which doesn't show stream keys.
        if (pkg != null) i.setPackage(pkg);
        Exception err = null;
        try {
            a.startActivity(i);
        } catch (Exception e) {
            err = e;
            if (pkg != null) {
                try { i.setPackage(null); a.startActivity(i); err = null; } catch (Exception e2) { err = e2; }
            }
        }
        if (err != null) {
            setAway(false);
            toast("Couldn't open a web browser for " + p.name + " (" + err.getClass().getSimpleName()
                    + "). Opening the sign-in inside CallVars instead.");
            MicDoctor.log("Live connect: no browser for " + p.name + ": " + err.getClass().getSimpleName());
            openWebView(p);
            return;
        }
        setAway(true);
        String steps = hasFixedServer(p)
                ? "Sign in if asked, tap Copy next to your " + p.name + " Stream key, then come back to CallVars. It's picked up automatically."
                : (pendingServer.isEmpty()
                    ? p.name + ": copy the Server URL first and come back, then tap Connect again, copy the Stream key and come back."
                    : p.name + ": server URL saved. Now copy the Stream key and come back.");
        toast(steps);
        MicDoctor.log("Live connect: opened " + p.name + " in a Custom Tab" + (pkg == null ? "" : " (" + pkg + ")"));
    }

    private void openWebView(StudioDestinations.Preset p) {
        try {
            openWebViewInner(p);
        } catch (Throwable e) {
            // e.g. Android System WebView missing, disabled or updating: say so instead of crashing or doing nothing.
            closeWindow(false);
            MicDoctor.log("Live connect: in-app window failed: " + e.getClass().getSimpleName());
            new AlertDialog.Builder(a).setTitle("Couldn't open the " + p.name + " sign-in window")
                    .setMessage("Android's web component failed to start (" + e.getClass().getSimpleName()
                            + "). Update \"Android System WebView\" and Chrome in the Play Store, or paste the key manually.")
                    .setPositiveButton("Paste key manually", (x, w) -> { clearPending(); manual(p); })
                    .setNegativeButton("Close", null).show();
        }
    }

    private void openWebViewInner(StudioDestinations.Preset p) {
        closeWindow(false);
        current = p;
        currentId = p.id;
        capturedKey = "";
        capturedServer = "";
        done = false;
        setPending(p);   // if the window is closed without a capture, the clipboard is checked
        awayInTab = false;

        Dialog d = new Dialog(a, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10), Ui.dp(a, 4));
        bar.addView(Ui.pill(a, "Close", 0xFF8E8E93, v -> closeWindow(true)));
        TextView t = Ui.label(a, "  Connect " + p.name, 15, 0xFF222222);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        bar.addView(Ui.pill(a, "Paste key manually", 0xFF2D7FF9, v -> { closeWindow(false); clearPending(); manual(p); }));
        page.addView(bar);
        hint = Ui.label(a, "Sign in once. CallVars picks up the stream key by itself; if it doesn't, tap the site's Copy button next to it.", 12, 0xFF555555);
        hint.setPadding(Ui.dp(a, 12), 0, Ui.dp(a, 12), Ui.dp(a, 6));
        page.addView(hint);

        WebView w = new WebView(a);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        // The stream-key pages are desktop pages; a phone user agent gets sent to the mobile site or the app store.
        s.setUserAgentString(DESKTOP_UA);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);   // cookies persist across launches: sign in once
        cm.setAcceptThirdPartyCookies(w, true);
        w.addJavascriptInterface(new Bridge(), "CVLive");
        w.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String sch = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
                String h = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
                if (sch.equals("https") && h.equals("accounts.google.com") && current != null) {
                    // Google refuses embedded sign-in: continue in a Custom Tab and capture from the clipboard.
                    StudioDestinations.Preset p2 = current;
                    main.post(() -> openCustomTab(p2));
                    return true;
                }
                if (sch.equals("https") || sch.equals("about") || sch.equals("data") || sch.equals("blob")) return false;
                if (sch.equals("http")) { v.loadUrl("https://" + u.toString().substring(7)); return true; }
                return true;   // intent:, market:, app links: stay here, don't bounce to the platform's app
            }
            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap fav) {
                currentHost = hostOf(url);
            }
            @Override public void onPageFinished(WebView v, String url) {
                currentHost = hostOf(url);
                v.evaluateJavascript(CAPTURE_JS, null);
                CookieManager.getInstance().flush();
            }
        });
        w.setWebChromeClient(new android.webkit.WebChromeClient());
        page.addView(w, new LinearLayout.LayoutParams(-1, 0, 1f));
        d.setContentView(Ui.safe(page));
        Ui.lightBars(d.getWindow());
        d.setOnKeyListener((dd, code, ev) -> {
            if (code == android.view.KeyEvent.KEYCODE_BACK && ev.getAction() == android.view.KeyEvent.ACTION_UP && w.canGoBack()) { w.goBack(); return true; }
            return false;
        });
        d.setOnCancelListener(x -> closeWindow(true));
        dlg = d;
        web = w;
        w.loadUrl(keyPage(p));
        d.show();
        main.removeCallbacks(reinject);
        main.postDelayed(reinject, 2000);
        MicDoctor.log("Live connect: opened " + p.name + " key page");
    }

    private static String hostOf(String url) {
        try { String h = Uri.parse(url).getHost(); return h == null ? "" : h; } catch (Exception e) { return ""; }
    }

    /** Single-page dashboards swap content without a page load: run the scan again every 2 s (the hooks install once). */
    private final Runnable reinject = new Runnable() {
        @Override public void run() {
            WebView w = web;
            if (w == null || done) return;
            w.evaluateJavascript(CAPTURE_JS, null);
            main.postDelayed(this, 2000);
        }
    };

    private void closeWindow(boolean checkClipboardAfter) {
        main.removeCallbacks(reinject);
        WebView w = web;
        Dialog d = dlg;
        web = null;
        dlg = null;
        hint = null;
        if (w != null) {
            try { w.removeJavascriptInterface("CVLive"); } catch (Exception ignored) { }
            try { w.stopLoading(); w.destroy(); } catch (Exception ignored) { }
        }
        if (d != null) { d.setOnCancelListener(null); try { d.dismiss(); } catch (Exception ignored) { } }
        CookieManager.getInstance().flush();
        if (checkClipboardAfter && !done && current != null) {
            // A key on its own isn't enough for a platform with no fixed server: finish in the manual form, key filled in.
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
            String k = capturedKey;
            closeWindow(false);
            save(p, server, k);
        } else if (!capturedKey.isEmpty() && hint != null) {
            hint.setText("Got the stream key (" + mask(capturedKey) + "). Now the Server URL: tap the Copy button next to it.");
            hint.setTextColor(0xFF1E8E3E);
        }
    }

    /**
     * The clipboard, after the window closes or the app comes back from a Custom Tab. Returns true when it acted (a key or
     * server URL was found, or a question was shown), false when nothing usable was on the clipboard (the caller retries).
     * A key in the platform's own shape is saved straight away; a generic-looking one is confirmed first.
     */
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
                    toast("Got the " + p.name + " Server URL \u2713. Opening " + p.name + " again: copy the Stream key and come back.");
                    main.postDelayed(() -> openCustomTab(p), 1800);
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
            toast("Got the " + p.name + " Stream key \u2713. It also needs the Server URL: copy it on the " + p.name + " page and come back.");
            MicDoctor.log("Live connect: " + p.name + " key saved, waiting for its server URL");
            listener.onConnected(d, false);
            if (linking) main.postDelayed(() -> openCustomTab(p), 1800);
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

    // ===================================================================== 4.4.7 Link all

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

    boolean linking() { return linking; }

    /** Walks every platform that isn't linked yet, one Custom Tab at a time, then shows what happened to each. */
    void linkAll() {
        linkQueue.clear();
        linkResults.clear();
        for (String id : LINK_ORDER) {
            StudioDestinations.Preset p = StudioDestinations.preset(id);
            if (p == null) continue;
            if (dests.load(p).ready()) linkResults.put(p.name, "Connected \u2713 (already)");
            else linkQueue.add(p);
        }
        for (String[] n : NO_LINK) {
            StudioDestinations.Preset p = StudioDestinations.preset(n[0]);
            if (p != null && !dests.load(p).ready()) linkResults.put(p.name, "Not linked: " + n[1]);
        }
        if (linkQueue.isEmpty()) { linkSummary(); return; }
        linking = true;
        MicDoctor.log("Live connect: Link all started (" + linkQueue.size() + " to link)");
        linkNext();
    }

    private void linkNext() {
        if (!linking) return;
        if (linkQueue.isEmpty()) { linking = false; linkCurrent = null; linkSummary(); return; }
        linkCurrent = linkQueue.remove(0);
        openCustomTab(linkCurrent);
    }

    private void linkDone(StudioDestinations.Preset p, String result) {
        linkResults.put(p.name, result);
        if (!linking) return;
        if (!linkQueue.isEmpty()) toast(p.name + ": " + result + ". Next: " + linkQueue.get(0).name + "\u2026");
        main.postDelayed(this::linkNext, 1800);
    }

    private void linkStop() {
        if (linkCurrent != null && !linkResults.containsKey(linkCurrent.name)) linkResults.put(linkCurrent.name, "Not linked: you stopped linking here.");
        for (StudioDestinations.Preset q : linkQueue) linkResults.put(q.name, "Not linked: you stopped linking before this one.");
        linkQueue.clear();
        linking = false;
        linkCurrent = null;
        clearPending();
        linkSummary();
    }

    private void linkSummary() {
        StringBuilder b = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : linkResults.entrySet()) b.append(e.getKey()).append(": ").append(e.getValue()).append("\n\n");
        MicDoctor.log("Live connect: Link all finished");
        if (!a.isFinishing())
            new AlertDialog.Builder(a).setTitle("Linking finished").setMessage(b.toString().trim()).setPositiveButton("OK", null).show();
        listener.onConnected(null, false);
    }

    /** After a Custom Tab trip that found nothing: what went wrong and the ways forward. */
    private void notFound(StudioDestinations.Preset p) {
        if (p == null || a.isFinishing()) return;
        MicDoctor.log("Live connect: came back from " + p.name + " with no stream key on the clipboard");
        String how = hasFixedServer(p)
                ? "On the " + p.name + " page, tap Copy next to the Stream key, then come back to CallVars."
                : "On the " + p.name + " page, copy the Server URL and come back, then tap Connect again, copy the Stream key and come back.";
        String msg = "CallVars checks the clipboard when you come back, and nothing shaped like a " + p.name
                + " stream key was on it.\n\n" + how + "\n\nIf the page shows the mobile site or asks for the app, open the "
                + "browser menu (\u22EE) and tick Desktop site.\n\nWhy it can fail: " + p.note;
        if (linking) {
            new AlertDialog.Builder(a).setTitle(p.name + ": no stream key found").setMessage(msg).setCancelable(false)
                    .setPositiveButton("Try again", (d, w) -> openCustomTab(p))
                    .setNeutralButton("Skip", (d, w) -> { clearPending(); linkDone(p, "Not linked: no key came back. " + p.note); })
                    .setNegativeButton("Stop linking", (d, w) -> linkStop())
                    .show();
            return;
        }
        new AlertDialog.Builder(a).setTitle(p.name + ": no stream key found").setMessage(msg)
                .setPositiveButton("Open again", (d, w) -> connect(p))
                .setNeutralButton("Sign in inside CallVars", (d, w) -> connectInApp(p))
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
        main.postDelayed(() -> wipeClipboard(key), 1500);   // the site's own Copy can land a moment after the hook fired
        clearPending();
        current = null;
        currentId = "";
        MicDoctor.log("Live connect: " + p.name + " connected" + (enable ? "" : " (not turned on: 3 already on)"));
        Toast.makeText(a, p.name + ": Connected \u2713 " + mask(key)
                + (enable ? "" : ". 3 destinations are already on; turn one off to use this one."), Toast.LENGTH_LONG).show();
        listener.onConnected(d, enable);
        if (linking) linkDone(p, "Connected \u2713" + (enable ? "" : " (not turned on: 3 already on)"));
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

    static final String DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36";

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
            + "scan(document,0);"
            + "}catch(e){}})();";
}
