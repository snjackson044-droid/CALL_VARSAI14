package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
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

    LiveConnect(Activity a, StudioDestinations dests, Listener listener) {
        this.a = a;
        this.dests = dests;
        this.listener = listener;
        a.getApplication().registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity act) {
                // Android 10+ only lets the focused app read the clipboard; give the window a moment to take focus.
                if (act == a && pending != null) main.postDelayed(() -> checkClipboard(false), 700);
            }
            @Override public void onActivityCreated(Activity act, Bundle b) { }
            @Override public void onActivityStarted(Activity act) { }
            @Override public void onActivityPaused(Activity act) { }
            @Override public void onActivityStopped(Activity act) { }
            @Override public void onActivitySaveInstanceState(Activity act, Bundle b) { }
            @Override public void onActivityDestroyed(Activity act) { }
        });
    }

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

    void connect(StudioDestinations.Preset p) {
        if (usesCustomTab(p)) { openCustomTab(p); return; }
        openWebView(p);
    }

    /** Chrome Custom Tab (no library needed: the session extra marks the VIEW intent as a Custom Tab). */
    private void openCustomTab(StudioDestinations.Preset p) {
        closeWindow(false);
        pending = p;
        pendingUntil = System.currentTimeMillis() + 15 * 60_000L;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(keyPage(p)));
            Bundle extras = new Bundle();
            extras.putBinder("android.support.customtabs.extra.SESSION", null);
            i.putExtras(extras);
            i.putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", 0xFF101014);
            a.startActivity(i);
            Toast.makeText(a, "Sign in, then tap Copy next to your " + p.name + " stream key and come back. CallVars picks it up.", Toast.LENGTH_LONG).show();
            MicDoctor.log("Live connect: opened " + p.name + " in a Custom Tab");
        } catch (Exception e) {
            pending = null;
            openWebView(p);   // no browser that can open it; try the in-app window
        }
    }

    private void openWebView(StudioDestinations.Preset p) {
        closeWindow(false);
        current = p;
        currentId = p.id;
        capturedKey = "";
        capturedServer = "";
        done = false;
        pending = p;   // if the window is closed without a capture, the clipboard is checked
        pendingUntil = System.currentTimeMillis() + 15 * 60_000L;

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
        bar.addView(Ui.pill(a, "Paste key manually", 0xFF2D7FF9, v -> { closeWindow(false); pending = null; manual(p); }));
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
            if (!capturedKey.isEmpty()) { StudioDestinations.Preset p = current; String k = capturedKey, sv = capturedServer; pending = null; manualWith(p, sv, k); }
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
            if (p.defaultUrl.isEmpty() || "facebook".equals(p.id)) capturedServer = v;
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

    /** Fallback: the clipboard, after the window closes or the app comes back from a Custom Tab. */
    void checkClipboard(boolean afterClose) {
        StudioDestinations.Preset p = pending;
        if (p == null) return;
        if (System.currentTimeMillis() > pendingUntil) { pending = null; return; }
        String clip = clipText();
        if (clip.isEmpty()) { if (afterClose) Toast.makeText(a, "No stream key picked up. Tap Connect again or Paste key manually.", Toast.LENGTH_LONG).show(); return; }
        if (clip.hashCode() == declinedClipHash) return;
        if (looksLikeServer(clip) && p.defaultUrl.isEmpty()) {
            Toast.makeText(a, "That's the server URL. Now copy the stream key and come back.", Toast.LENGTH_LONG).show();
            capturedServer = clip;
            return;
        }
        if (!looksLikeKey(p.id, clip, false)) { if (afterClose) Toast.makeText(a, "No stream key picked up. Tap Connect again or Paste key manually.", Toast.LENGTH_LONG).show(); return; }
        String key = clip.trim();
        new AlertDialog.Builder(a).setTitle("Use this key for " + p.name + "?")
                .setMessage("Found a stream key on the clipboard: " + mask(key) + ". It's saved encrypted on this phone and the clipboard is cleared.")
                .setPositiveButton("Use this key", (d, w) -> {
                    pending = null;
                    String server = !capturedServer.isEmpty() && p.id.equals(currentId) ? capturedServer : p.defaultUrl;
                    if (server.isEmpty()) { wipeClipboard(key); manualWith(p, "", key); return; }
                    save(p, server, key);
                })
                .setNegativeButton("Not this", (d, w) -> declinedClipHash = clip.hashCode())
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
        dests.save(d);
        wipeClipboard(key);
        main.postDelayed(() -> wipeClipboard(key), 1500);   // the site's own Copy can land a moment after the hook fired
        pending = null;
        current = null;
        currentId = "";
        MicDoctor.log("Live connect: " + p.name + " connected" + (enable ? "" : " (not turned on: 3 already on)"));
        Toast.makeText(a, p.name + ": Connected \u2713 " + mask(key)
                + (enable ? "" : ". 3 destinations are already on; turn one off to use this one."), Toast.LENGTH_LONG).show();
        listener.onConnected(d, enable);
    }

    // ===================================================================== manual

    private java.util.function.Consumer<StudioDestinations.Dest> manualEditor;

    /** LiveStudio's existing Set up form (server URL + key), used for "Paste key manually". */
    void setManualEditor(java.util.function.Consumer<StudioDestinations.Dest> editor) { manualEditor = editor; }

    void manual(StudioDestinations.Preset p) {
        if (manualEditor != null) manualEditor.accept(dests.load(p));
    }

    private void manualWith(StudioDestinations.Preset p, String server, String key) {
        StudioDestinations.Dest d = dests.load(p);
        if (server != null && !server.isEmpty()) d.url = server;
        d.key = key;
        Toast.makeText(a, "Got the key for " + p.name + ". Paste its Server URL to finish.", Toast.LENGTH_LONG).show();
        if (manualEditor != null) manualEditor.accept(d);
    }

    void release() {
        pending = null;
        closeWindow(false);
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
