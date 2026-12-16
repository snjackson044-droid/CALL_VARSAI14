package com.snjackson.callvars;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 4.4.26 Agent Browser: the in-app browser screen the Browser operator and Coder specialists drive, like a computer-use
 * agent, while the user watches. A WebView with persistent cookies (sign-ins stick; per-site clear), a Desktop / Mobile
 * user-agent toggle, Pause / Take over / Stop, a Logins button for the encrypted Saved logins, file uploads through the
 * phone's picker, and on-page cards for approvals and questions (2FA codes). The user can tap the page themselves any time.
 * Everything stays inside CallVars: no AccessibilityService, no driving other apps.
 *
 * The methods under "Driving" are called from the operator's background thread and block until the page answers. Secret
 * values (saved passwords, 2FA answers) are only ever put into the page by evaluateJavascript; they are never logged and
 * never returned.
 */
final class AgentBrowser {
    /** The operator listens to the screen's buttons. */
    interface Listener {
        void onPause(boolean paused);
        void onTakeOver(boolean takenOver);
        void onStop();
        void onApprove(boolean yes);
        void onAnswer(String answer);
    }

    static final int REQ_UPLOAD = 7461;
    static final String DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    static final String PREF_DESKTOP = "agent_browser_desktop", PREF_SITES = "agent_browser_sites";

    private final Activity a;
    private final SharedPreferences prefs;
    volatile Listener listener;
    private Dialog dlg;
    private WebView web;
    private EditText address;
    private ProgressBar progress;
    private TextView statusLine;
    private LinearLayout controls, card;
    private Button pauseBtn, takeBtn, uaBtn;
    private volatile boolean loading;
    private volatile String currentUrl = "", currentTitle = "";
    private volatile boolean desktop;
    private ValueCallback<Uri[]> fileCallback;
    private volatile CountDownLatch uploadDone;
    private volatile int uploadCount = -1;

    AgentBrowser(Activity a, SharedPreferences prefs) {
        this.a = a;
        this.prefs = prefs;
        desktop = prefs.getBoolean(PREF_DESKTOP, false);
    }

    boolean isOpen() { return dlg != null && dlg.isShowing(); }
    String url() { return currentUrl; }
    String title() { return currentTitle; }
    String host() { return BrowserIntent.hostOf(currentUrl); }
    boolean desktop() { return desktop; }

    // ---------- Screen ----------

    /** Shows the screen (main thread). */
    void show(String url) {
        if (dlg == null) build();
        if (!dlg.isShowing()) dlg.show();
        if (url != null && !url.trim().isEmpty()) load(url);
        else if (web.getUrl() == null) load("https://duckduckgo.com/");
    }

    void hide() { if (dlg != null && dlg.isShowing()) dlg.dismiss(); }

    @SuppressLint("SetJavaScriptEnabled")
    private void build() {
        dlg = new Dialog(a, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);

        LinearLayout bar = row(0xFFF4F5F7);
        bar.addView(Ui.pill(a, "Hide", 0xFF8E8E93, v -> dlg.dismiss()), new LinearLayout.LayoutParams(-2, Ui.dp(a, 38)));
        address = new EditText(a);
        address.setSingleLine(true);
        address.setTextSize(14);
        address.setHint("Search or web address");
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setSelectAllOnFocus(true);
        address.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_GO || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) { go(address.getText().toString()); return true; }
            return false;
        });
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, -2, 1f);
        ap.setMargins(Ui.dp(a, 6), 0, Ui.dp(a, 6), 0);
        bar.addView(address, ap);
        bar.addView(Ui.pill(a, "Go", 0xFF2D7FF9, v -> go(address.getText().toString())), new LinearLayout.LayoutParams(-2, Ui.dp(a, 38)));
        page.addView(bar);

        LinearLayout nav = row(0xFFF4F5F7);
        uaBtn = Ui.pill(a, desktop ? "Desktop" : "Mobile", 0xFF5856D6, v -> setDesktop(!desktop));
        Button[] navs = {Ui.pill(a, "\u25C0", 0xFF5B5B60, v -> { if (web.canGoBack()) web.goBack(); }),
                Ui.pill(a, "\u27F3", 0xFF5B5B60, v -> web.reload()), uaBtn,
                Ui.pill(a, "Logins", 0xFF34A853, v -> LoginVault.manage(a)),
                Ui.pill(a, "Clear site", 0xFF8E8E93, v -> confirmClearSite())};
        for (Button b : navs) nav.addView(b, weighted(34));
        page.addView(nav);

        statusLine = new TextView(a);
        statusLine.setTextSize(12);
        statusLine.setTextColor(0xFF333333);
        statusLine.setMaxLines(2);
        statusLine.setPadding(Ui.dp(a, 12), Ui.dp(a, 2), Ui.dp(a, 12), Ui.dp(a, 2));
        statusLine.setBackgroundColor(0xFFEFF4FF);
        statusLine.setText("Agent Browser: tell CallVars \"go to ... and ...\", or browse yourself.");
        page.addView(statusLine);

        controls = row(0xFFEFF4FF);
        pauseBtn = Ui.pill(a, "Pause", 0xFFFF9500, v -> { Listener l = listener; if (l != null) l.onPause(!"Resume".contentEquals(pauseBtn.getText()) ); });
        takeBtn = Ui.pill(a, "Take over", 0xFF2D7FF9, v -> { Listener l = listener; if (l != null) l.onTakeOver(!"Hand back".contentEquals(takeBtn.getText())); });
        Button stop = Ui.pill(a, "Stop", 0xFFD32F2F, v -> { Listener l = listener; if (l != null) l.onStop(); });
        controls.addView(pauseBtn, weighted(34));
        controls.addView(takeBtn, weighted(34));
        controls.addView(stop, weighted(34));
        controls.setVisibility(View.GONE);
        page.addView(controls);

        progress = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        page.addView(progress, new LinearLayout.LayoutParams(-1, Ui.dp(a, 3)));

        FrameLayout stack = new FrameLayout(a);
        web = new WebView(a);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        if (desktop) s.setUserAgentString(DESKTOP_UA);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String sch = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
                if (sch.equals("http")) {
                    String up = Net.upgradeForWeb(u.toString());
                    if (!up.equals(u.toString())) { v.loadUrl(up); return true; }
                    return false;
                }
                if (sch.equals("https") || sch.equals("about") || sch.equals("data") || sch.equals("blob")) return false;
                // Other apps' links (tel:, intent:, market:) are not followed by the agent; the user can open them in Chrome.
                a.runOnUiThread(() -> Toast.makeText(a, "That link opens another app; the Agent Browser stays here.", Toast.LENGTH_SHORT).show());
                return true;
            }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return Net.intercept(r); }
            @Override public void onPageStarted(WebView v, String url, Bitmap fav) {
                loading = true;
                currentUrl = url;
                if (!address.hasFocus()) address.setText(url);
                progress.setVisibility(View.VISIBLE);
            }
            @Override public void onPageFinished(WebView v, String url) {
                loading = false;
                currentUrl = url;
                currentTitle = v.getTitle() == null ? "" : v.getTitle();
                if (!address.hasFocus()) address.setText(url);
                progress.setVisibility(View.GONE);
                CookieManager.getInstance().flush();   // sign-ins stick across restarts
                rememberSite(url);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) { progress.setProgress(p); }
            @Override public void onReceivedTitle(WebView v, String t) { currentTitle = t == null ? "" : t; }
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    Intent i = params.createIntent();
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    a.startActivityForResult(Intent.createChooser(i, "Choose a file to upload"), REQ_UPLOAD);
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    finishUpload(0);
                    return false;
                }
            }
        });
        web.setDownloadListener((url, ua, cd, mime, len) -> InAppBrowser.openExternal(a, url));
        stack.addView(web, new FrameLayout.LayoutParams(-1, -1));

        card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF7FFFFFF);
        bg.setCornerRadius(Ui.dp(a, 16));
        bg.setStroke(Ui.dp(a, 2), 0xFF2D7FF9);
        card.setBackground(bg);
        card.setElevation(Ui.dp(a, 8));
        card.setVisibility(View.GONE);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        cp.setMargins(Ui.dp(a, 10), 0, Ui.dp(a, 10), Ui.dp(a, 12));
        stack.addView(card, cp);
        page.addView(stack, new LinearLayout.LayoutParams(-1, 0, 1f));

        dlg.setContentView(Ui.safe(page));
        Ui.lightBars(dlg.getWindow());
        dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dlg.setOnKeyListener((d, code, ev) -> {
            if (code == KeyEvent.KEYCODE_BACK && ev.getAction() == KeyEvent.ACTION_UP && web.canGoBack()) { web.goBack(); return true; }
            return false;
        });
        dlg.setOnDismissListener(d -> CookieManager.getInstance().flush());
    }

    private LinearLayout row(int color) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 8), Ui.dp(a, 4));
        r.setBackgroundColor(color);
        return r;
    }

    private LinearLayout.LayoutParams weighted(int hDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, Ui.dp(a, hDp), 1f);
        p.setMargins(Ui.dp(a, 3), 0, Ui.dp(a, 3), 0);
        return p;
    }

    private void go(String typed) {
        String t = typed == null ? "" : typed.trim();
        if (t.isEmpty()) return;
        address.clearFocus();
        boolean looksUrl = t.matches("(?i)^(https?://)?[\\w-]+(\\.[\\w-]+)+(:\\d+)?(/\\S*)?$") || t.matches("(?i)^https?://\\S+$");
        load(looksUrl ? t : "https://duckduckgo.com/?q=" + WebTools.enc(t));
    }

    private void load(String url) {
        String u = url.trim();
        if (!u.matches("(?i)^[a-z][a-z0-9+.-]*:.*")) u = "https://" + u;
        currentUrl = u;
        address.setText(u);
        web.loadUrl(Net.upgradeForWeb(u));
    }

    /** Desktop or mobile site (the user agent), saved for next time; reloads the page. */
    void setDesktop(boolean on) {
        desktop = on;
        prefs.edit().putBoolean(PREF_DESKTOP, on).apply();
        a.runOnUiThread(() -> {
            if (web == null) return;
            web.getSettings().setUserAgentString(on ? DESKTOP_UA : null);
            if (uaBtn != null) uaBtn.setText(on ? "Desktop" : "Mobile");
            web.reload();
        });
    }

    /** Status line on the screen (any thread). */
    void status(String text) { a.runOnUiThread(() -> { if (statusLine != null) statusLine.setText(text); }); }

    /** Pause / Take over / Stop are shown while a task runs (any thread). */
    void setRunning(boolean running, boolean paused, boolean takenOver) {
        a.runOnUiThread(() -> {
            if (controls == null) return;
            controls.setVisibility(running ? View.VISIBLE : View.GONE);
            pauseBtn.setText(paused ? "Resume" : "Pause");
            takeBtn.setText(takenOver ? "Hand back" : "Take over");
        });
    }

    // ---------- Cards ----------

    /** The approval card: what, where and the exact values (secrets as dots), with Approve / Deny. */
    void showApproval(String title, String body) {
        a.runOnUiThread(() -> {
            if (dlg == null) build();
            if (!dlg.isShowing()) dlg.show();
            card.removeAllViews();
            card.addView(Ui.label(a, title, 17, 0xFF111111));
            card.addView(scrollText(body));
            Button yes = Ui.pill(a, "Approve", 0xFF34C759, v -> { hideCard(); Listener l = listener; if (l != null) l.onApprove(true); });
            Button no = Ui.pill(a, "Deny", 0xFFD32F2F, v -> { hideCard(); Listener l = listener; if (l != null) l.onApprove(false); });
            card.addView(Ui.buttonRow(a, no, yes));
            card.setVisibility(View.VISIBLE);
        });
    }

    /** A question for the user (a 2FA code, a choice). secret: the field hides what they type. */
    void showQuestion(String question, boolean secret) {
        a.runOnUiThread(() -> {
            if (dlg == null) build();
            if (!dlg.isShowing()) dlg.show();
            card.removeAllViews();
            card.addView(Ui.label(a, "CallVars needs your answer", 17, 0xFF111111));
            card.addView(scrollText(question));
            EditText in = new EditText(a);
            in.setSingleLine(true);
            in.setHint(secret ? "Type it here (hidden)" : "Type your answer, or just say it");
            in.setInputType(secret ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_CLASS_TEXT);
            card.addView(in);
            Button send = Ui.pill(a, "Send", 0xFF2D7FF9, v -> {
                String ans = in.getText().toString();
                if (ans.trim().isEmpty()) return;
                hideCard();
                Listener l = listener;
                if (l != null) l.onAnswer(ans);
            });
            Button skip = Ui.pill(a, "Stop the task", 0xFF8E8E93, v -> { hideCard(); Listener l = listener; if (l != null) l.onStop(); });
            card.addView(Ui.buttonRow(a, skip, send));
            card.setVisibility(View.VISIBLE);
        });
    }

    void hideCard() { a.runOnUiThread(() -> { if (card != null) { card.setVisibility(View.GONE); card.removeAllViews(); } }); }

    private View scrollText(String body) {
        TextView t = Ui.label(a, body, 14, 0xFF333333);
        t.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(a);
        sv.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
        sv.setLayoutParams(lp);
        sv.post(() -> { if (sv.getHeight() > Ui.dp(a, 220)) { sv.getLayoutParams().height = Ui.dp(a, 220); sv.requestLayout(); } });
        return sv;
    }

    // ---------- Cookies per site ----------

    private void rememberSite(String url) {
        String h = BrowserIntent.hostOf(url);
        if (h.isEmpty() || h.equals("duckduckgo.com")) return;
        Set<String> s = new HashSet<>(prefs.getStringSet(PREF_SITES, new HashSet<>()));
        if (s.add(h)) {
            if (s.size() > 60) s.remove(s.iterator().next());
            prefs.edit().putStringSet(PREF_SITES, s).apply();
        }
    }

    List<String> sites() {
        List<String> l = new ArrayList<>(prefs.getStringSet(PREF_SITES, new HashSet<>()));
        java.util.Collections.sort(l);
        return l;
    }

    private void confirmClearSite() {
        String h = host();
        if (h.isEmpty()) return;
        new android.app.AlertDialog.Builder(a).setTitle("Clear " + h + "?")
                .setMessage("Signs you out of " + h + " in the Agent Browser (its cookies and site storage). Other sites stay signed in.")
                .setPositiveButton("Clear", (d, w) -> { clearSite(h); Toast.makeText(a, "Cleared " + h, Toast.LENGTH_SHORT).show(); web.reload(); })
                .setNegativeButton("Cancel", null).show();
    }

    /** Expires every cookie the site (and its parent domains) set, and deletes its web storage. Main thread. */
    static void clearSite(String host) {
        String h = BrowserIntent.hostOf(host);
        if (h.isEmpty()) return;
        CookieManager cm = CookieManager.getInstance();
        List<String> domains = new ArrayList<>();
        String d = h;
        while (d.contains(".")) { domains.add(d); d = d.substring(d.indexOf('.') + 1); }
        for (String dom : new String[]{h, "www." + h}) {
            for (String scheme : new String[]{"https://", "http://"}) {
                String url = scheme + dom;
                String all = cm.getCookie(url);
                if (all == null) continue;
                for (String part : all.split(";")) {
                    int eq = part.indexOf('=');
                    String name = (eq > 0 ? part.substring(0, eq) : part).trim();
                    if (name.isEmpty()) continue;
                    String gone = name + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT";
                    for (String path : new String[]{"/", ""}) {
                        String p = path.isEmpty() ? "" : "; Path=" + path;
                        cm.setCookie(url, gone + p);
                        for (String pd : domains) cm.setCookie(url, gone + p + "; Domain=" + pd);
                    }
                }
            }
            try { WebStorage.getInstance().deleteOrigin("https://" + dom); } catch (Exception ignored) { }
        }
        cm.flush();
    }

    // ---------- Driving (operator thread) ----------

    private <T> T onUi(Callable<T> c, long ms) throws Exception {
        Object[] out = {null};
        Exception[] err = {null};
        CountDownLatch done = new CountDownLatch(1);
        a.runOnUiThread(() -> {
            try { out[0] = c.call(); } catch (Exception e) { err[0] = e; } finally { done.countDown(); }
        });
        if (!done.await(ms, TimeUnit.MILLISECONDS)) throw new Exception("The screen didn't answer in time.");
        if (err[0] != null) throw err[0];
        @SuppressWarnings("unchecked") T t = (T) out[0];
        return t;
    }

    private String eval(String js, long timeoutMs) throws Exception {
        if (web == null) throw new Exception("The Agent Browser isn't open.");
        String[] out = {null};
        CountDownLatch done = new CountDownLatch(1);
        a.runOnUiThread(() -> {
            try { web.evaluateJavascript(js, v -> { out[0] = v; done.countDown(); }); }
            catch (Exception e) { done.countDown(); }
        });
        if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) throw new Exception("The page didn't answer in time.");
        String v = out[0];
        if (v == null || "null".equals(v)) return null;
        if (v.startsWith("\"")) return new JSONArray("[" + v + "]").getString(0);
        return v;
    }

    private void settle(long ms) throws InterruptedException {
        Thread.sleep(600);
        long end = System.currentTimeMillis() + ms;
        while (loading && System.currentTimeMillis() < end) Thread.sleep(200);
    }

    /** Opens the screen (shown) and a page. */
    String open(String url) throws Exception {
        String u = WebTools.normalize(url);
        onUi(() -> { show(u); return null; }, 10000);
        settle(15000);
        return "Opened " + currentUrl + (currentTitle.isEmpty() ? "" : " (\"" + currentTitle + "\")") + ". Call read_page to see it.";
    }

    /** Makes sure the screen exists (shown when show is true). */
    void ensure(boolean showIt) throws Exception {
        onUi(() -> {
            if (dlg == null) build();
            if (showIt && !dlg.isShowing()) dlg.show();
            if (web.getUrl() == null) load("https://duckduckgo.com/");
            return null;
        }, 10000);
    }

    static final class Observation {
        String text = "", fingerprint = "", url = "", title = "", screenshot = "";
    }

    private static final String SENS = "function sens(e){var t=(e.type||'').toLowerCase();if(t==='password')return true;"
            + "var k=((e.getAttribute('autocomplete')||'')+' '+(e.name||'')+' '+(e.id||'')+' '+(e.getAttribute('placeholder')||'')+' '+(e.getAttribute('aria-label')||'')).toLowerCase();"
            + "return /cc-|card.?num|cardnumber|cvv|cvc|csc|security.?code|expir|passcode|password|\\bpin\\b|ssn|social.?security|routing|account.?num|iban|one-time-code|otp/.test(k);}"
            + "function pay(e){var k=((e.getAttribute('autocomplete')||'')+' '+(e.name||'')+' '+(e.id||'')+' '+(e.getAttribute('placeholder')||'')+' '+(e.getAttribute('aria-label')||'')).toLowerCase();"
            + "return /cc-|card.?num|cardnumber|cvv|cvc|csc|expir|billing/.test(k);}";

    private static final String LABEL = "function lab(e){var t=(e.getAttribute('aria-label')||'');"
            + "if(!t&&e.labels&&e.labels.length)t=e.labels[0].innerText;"
            + "if(!t){var tg=e.tagName;if(tg!=='INPUT'&&tg!=='TEXTAREA'&&tg!=='SELECT')t=e.innerText||'';}"
            + "if(!t)t=e.getAttribute('placeholder')||e.getAttribute('title')||e.getAttribute('alt')||'';"
            + "if(!t&&(e.type==='submit'||e.type==='button'))t=e.value||'';"
            + "if(!t){var im=e.querySelector&&e.querySelector('img[alt],svg[aria-label]');if(im)t=im.getAttribute('alt')||im.getAttribute('aria-label')||'';}"
            + "if(!t)t=e.name||e.id||'';return String(t).replace(/\\s+/g,' ').trim().slice(0,120);}";

    private static final String READ_JS = "(function(){" + SENS + LABEL
            + "function vis(e){var r=e.getBoundingClientRect();if(r.width<2||r.height<2)return false;var s=getComputedStyle(e);"
            + "return s.visibility!=='hidden'&&s.display!=='none'&&s.opacity!=='0';}"
            + "document.querySelectorAll('[data-ab-id]').forEach(function(e){e.removeAttribute('data-ab-id');});"
            + "var sel='a[href],button,input:not([type=hidden]),textarea,select,[role=button],[role=link],[role=tab],[role=menuitem],[role=checkbox],[role=radio],[role=option],[role=switch],[role=combobox],[onclick],[contenteditable=true],[contenteditable=\"\"],summary,label[for]';"
            + "var els=document.querySelectorAll(sel),items=[],n=0,H=innerHeight;"
            + "for(var i=0;i<els.length&&items.length<200;i++){var e=els[i];if(!vis(e)&&!(e.type==='file'))continue;"
            + "if(e.tagName==='LABEL'){var f=document.getElementById(e.htmlFor);if(f&&vis(f))continue;}"
            + "var r=e.getBoundingClientRect();n++;e.setAttribute('data-ab-id',n);var tg=e.tagName.toLowerCase();"
            + "var o={id:n,tag:tg,label:lab(e),inView:r.bottom>0&&r.top<H,disabled:!!e.disabled};"
            + "if(e.getAttribute('role'))o.role=e.getAttribute('role');"
            + "if(tg==='input'||tg==='textarea'||tg==='select'){o.type=(e.type||tg).toLowerCase();o.sensitive=sens(e);"
            + "if(o.type==='checkbox'||o.type==='radio'){o.checkable=true;o.checked=!!e.checked;}"
            + "else if(o.type==='file'){o.value=e.files&&e.files.length?e.files.length+' file(s) chosen':'';}"
            + "else if(tg==='select'){o.value=e.selectedIndex>=0?e.options[e.selectedIndex].text:'';o.options=[];for(var j=0;j<e.options.length&&j<40;j++)o.options.push(e.options[j].text);}"
            + "else if(e.value){o.value=o.sensitive?'1':String(e.value).slice(0,80);}}"
            + "else if(tg==='button'){o.type=(e.getAttribute('type')||(e.form?'submit':'button')).toLowerCase();}"
            + "else if(e.isContentEditable){o.type='editor';o.value=(e.innerText||'').slice(0,80);}"
            + "if(e.getAttribute('role')==='checkbox'||e.getAttribute('role')==='switch'){o.checkable=true;o.checked=e.getAttribute('aria-checked')==='true';}"
            + "if(tg==='a')o.href=(e.href||'').slice(0,200);items.push(o);}"
            + "var txt=(document.body?document.body.innerText:'');"
            + "return JSON.stringify({title:document.title,url:location.href,scrollY:Math.round(scrollY),height:document.documentElement.scrollHeight,"
            + "viewport:H,text:txt.slice(0,9000),items:items});})()";

    /** The page as the operator sees it, with an optional screenshot (JPEG data URL) for a vision model. */
    Observation read(boolean screenshot, int textMax, int maxEls) throws Exception {
        ensure(false);
        settle(8000);
        String json = eval(READ_JS, 9000);
        Observation ob = new Observation();
        if (json == null) { ob.text = "The page gave no content yet (still loading?). Try wait then read_page."; return ob; }
        JSONObject o = new JSONObject(json);
        List<PageElements.Element> els = new ArrayList<>();
        JSONArray items = o.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            PageElements.Element e = new PageElements.Element(it.optInt("id"), it.optString("tag"), it.optString("label"))
                    .type(it.optString("type")).href(it.optString("href")).sensitive(it.optBoolean("sensitive"))
                    .inView(it.optBoolean("inView", true)).disabled(it.optBoolean("disabled"));
            e.role = it.optString("role");
            if (it.optBoolean("checkable")) e.checked(it.optBoolean("checked"));
            // Sensitive fields only say whether they're filled; the value never leaves the page.
            String val = it.optString("value");
            e.value(e.sensitive ? (val.isEmpty() ? "" : "1") : val);
            JSONArray opts = it.optJSONArray("options");
            for (int j = 0; opts != null && j < opts.length(); j++) e.option(opts.optString(j));
            els.add(e);
        }
        int h = o.optInt("height"), vp = Math.max(1, o.optInt("viewport")), y = o.optInt("scrollY");
        ob.url = o.optString("url");
        ob.title = o.optString("title");
        ob.text = PageElements.page(ob.title, ob.url, Math.min(100, (y + vp) * 100 / Math.max(1, h)), h <= vp + 4, o.optString("text"), textMax, els, maxEls);
        ob.fingerprint = PageElements.fingerprint(ob.url, els);
        if (screenshot) try { ob.screenshot = screenshot(); } catch (Exception ignored) { }
        return ob;
    }

    /** A JPEG of what the WebView shows, at most 768 px wide. */
    String screenshot() throws Exception {
        Bitmap bm = onUi(() -> {
            if (web == null || web.getWidth() <= 0 || web.getHeight() <= 0) return null;
            float s = Math.min(1f, 768f / web.getWidth());
            Bitmap b = Bitmap.createBitmap(Math.max(1, (int) (web.getWidth() * s)), Math.max(1, (int) (web.getHeight() * s)), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            c.scale(s, s);
            web.draw(c);
            return b;
        }, 6000);
        if (bm == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bm.compress(Bitmap.CompressFormat.JPEG, 60, out);
        bm.recycle();
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    private static final String DESCRIBE_JS = "(function(id){" + SENS + LABEL + "var e=document.querySelector('[data-ab-id=\"'+id+'\"]');if(!e)return null;"
            + "var tg=e.tagName.toLowerCase();var t=(e.type||'').toLowerCase();var f=e.form||(e.closest&&e.closest('form'));"
            + "var sub=(tg==='button'&&(e.getAttribute('type')||'submit').toLowerCase()==='submit'&&!!f)||(tg==='input'&&(t==='submit'||t==='image'));"
            + "var pw=false,payf=false,vals=[];if(f){var ins=f.querySelectorAll('input:not([type=hidden]),textarea,select');"
            + "for(var i=0;i<ins.length&&vals.length<20;i++){var x=ins[i];var xt=(x.type||'').toLowerCase();if(xt==='submit'||xt==='button'||xt==='image')continue;"
            + "var s=sens(x);if(xt==='password')pw=true;if(pay(x))payf=true;var v;"
            + "if(xt==='checkbox'||xt==='radio'){if(!x.checked)continue;v='checked';}else if(x.tagName==='SELECT'){v=x.selectedIndex>=0?x.options[x.selectedIndex].text:'';}"
            + "else v=x.value||'';if(!v)continue;vals.push({label:lab(x),value:s?'':String(v).slice(0,120),sensitive:s});}}"
            + "return JSON.stringify({tag:tg,type:t,label:lab(e),href:e.href||'',submit:sub,sensitive:sens(e),editable:!!e.isContentEditable,"
            + "formAction:f?(f.getAttribute('action')||''):'',formText:f?(f.innerText||'').replace(/\\s+/g,' ').slice(0,300):'',"
            + "formHasPassword:pw,formHasPayment:payf,formValues:vals});})";

    /** What an element is and the form it's in (for the approval gate and the card). null when it's gone. */
    JSONObject describe(int id) throws Exception {
        String j = eval(DESCRIBE_JS + "(" + id + ")", 6000);
        return j == null ? null : new JSONObject(j);
    }

    String click(int id) throws Exception {
        String r = eval("(function(id){var e=document.querySelector('[data-ab-id=\"'+id+'\"]');if(!e)return 'gone';"
                + "e.scrollIntoView({block:'center'});if(e.focus)e.focus();"
                + "var o={bubbles:true,cancelable:true,view:window};"
                + "try{e.dispatchEvent(new PointerEvent('pointerdown',o));}catch(x){}e.dispatchEvent(new MouseEvent('mousedown',o));"
                + "try{e.dispatchEvent(new PointerEvent('pointerup',o));}catch(x){}e.dispatchEvent(new MouseEvent('mouseup',o));"
                + "e.click();return 'ok';})(" + id + ")", 6000);
        if (!"ok".equals(r)) return "Element [" + id + "] is gone (the page changed). Call read_page again.";
        settle(12000);
        return "Clicked [" + id + "]. Now on: " + currentTitle + " (" + currentUrl + ").";
    }

    private static final String SET_JS = "function setv(e,v){var tg=e.tagName;if(e.isContentEditable){e.focus();"
            + "try{document.execCommand('selectAll',false,null);document.execCommand('insertText',false,v);}catch(x){e.textContent=v;}"
            + "if((e.innerText||'').trim()!==v.trim()){e.textContent=v;}}"
            + "else{var p=tg==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;var s=Object.getOwnPropertyDescriptor(p,'value');"
            + "if(s&&s.set)s.set.call(e,v);else e.value=v;}"
            + "e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));}"
            + "function subm(e){var f=e.form||(e.closest&&e.closest('form'));if(f){if(f.requestSubmit)f.requestSubmit();else f.submit();return;}"
            + "['keydown','keypress','keyup'].forEach(function(t){e.dispatchEvent(new KeyboardEvent(t,{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));});}";

    /** Types into an input, textarea or editor (GitHub's code editor included). Never used for secret fields. */
    String type(int id, String text, boolean submit) throws Exception {
        String r = eval("(function(id,v,sub){" + SET_JS + "var e=document.querySelector('[data-ab-id=\"'+id+'\"]');if(!e)return 'gone';"
                + "e.scrollIntoView({block:'center'});if(e.focus)e.focus();setv(e,v);if(sub)subm(e);return 'ok';})("
                + id + "," + JSONObject.quote(text == null ? "" : text) + "," + submit + ")", 8000);
        if (!"ok".equals(r)) return "Element [" + id + "] is gone. Call read_page again.";
        if (submit) settle(12000); else Thread.sleep(250);
        return "Typed into [" + id + "]" + (submit ? " and submitted. Now on: " + currentTitle + " (" + currentUrl + ")." : ".");
    }

    String select(int id, String value) throws Exception {
        String r = eval("(function(id,v){var e=document.querySelector('[data-ab-id=\"'+id+'\"]');if(!e)return 'gone';"
                + "if(e.tagName!=='SELECT')return 'notselect';var lv=v.trim().toLowerCase(),k=-1;"
                + "for(var i=0;i<e.options.length;i++){var o=e.options[i];if(o.value===v||o.text.trim().toLowerCase()===lv){k=i;break;}}"
                + "if(k<0)for(var i=0;i<e.options.length;i++){if(e.options[i].text.toLowerCase().indexOf(lv)>=0){k=i;break;}}"
                + "if(k<0)return 'nomatch';e.selectedIndex=k;e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));"
                + "return 'ok:'+e.options[k].text;})(" + id + "," + JSONObject.quote(value == null ? "" : value) + ")", 6000);
        if (r == null || "gone".equals(r)) return "Element [" + id + "] is gone. Call read_page again.";
        if ("notselect".equals(r)) return "[" + id + "] isn't a dropdown (select). For a custom dropdown, click it, read_page, then click the option.";
        if ("nomatch".equals(r)) return "No option like \"" + value + "\" in [" + id + "]. Its options are in read_page.";
        Thread.sleep(300);
        return "Selected \"" + r.substring(3) + "\" in [" + id + "].";
    }

    String scroll(String dir) throws Exception {
        String d = dir == null ? "down" : dir.toLowerCase(Locale.ROOT);
        String js = d.startsWith("top") ? "scrollTo(0,0)" : d.startsWith("bot") ? "scrollTo(0,document.documentElement.scrollHeight)"
                : d.startsWith("up") ? "scrollBy(0,-Math.round(innerHeight*0.8))" : "scrollBy(0,Math.round(innerHeight*0.8))";
        eval("(function(){" + js + ";return 1;})()", 4000);
        Thread.sleep(500);
        return "Scrolled " + d + ".";
    }

    String back() throws Exception {
        Boolean went = onUi(() -> { if (web != null && web.canGoBack()) { web.goBack(); return true; } return false; }, 6000);
        if (went == null || !went) return "There's no page to go back to.";
        settle(10000);
        return "Went back. Now on: " + currentTitle + " (" + currentUrl + ").";
    }

    /** Fills a saved login into the page: given element numbers, or the visible username/email and password fields. */
    String fillLogin(String username, String password, int userEl, int passEl, boolean submit) throws Exception {
        String js = "(function(u,p,ui,pi,sub){" + SET_JS
                + "function vis(e){var r=e.getBoundingClientRect();return r.width>1&&r.height>1&&getComputedStyle(e).visibility!=='hidden';}"
                + "function byId(n){return n>0?document.querySelector('[data-ab-id=\"'+n+'\"]'):null;}"
                + "var pe=byId(pi),ue=byId(ui);"
                + "if(!pe&&pi<=0){var ps=document.querySelectorAll('input[type=password]');for(var i=0;i<ps.length;i++)if(vis(ps[i])){pe=ps[i];break;}}"
                + "if(!ue&&ui<=0){var c=document.querySelectorAll('input[type=email],input[type=text],input[type=tel],input:not([type])');var best=null;"
                + "for(var i=0;i<c.length;i++){var x=c[i];if(!vis(x))continue;var k=((x.getAttribute('autocomplete')||'')+' '+(x.name||'')+' '+(x.id||'')+' '+(x.type||'')+' '+(x.getAttribute('placeholder')||'')+' '+(x.getAttribute('aria-label')||'')).toLowerCase();"
                + "if(pe&&(pe.compareDocumentPosition(x)&Node.DOCUMENT_POSITION_FOLLOWING))continue;"
                + "if(/user|email|login|phone|account|identifier/.test(k)){best=x;}else if(!best&&pe)best=x;}ue=best;}"
                + "var r={user:false,pass:false,submitted:false};"
                + "if(ue&&u){ue.focus();setv(ue,u);r.user=true;}if(pe&&p){pe.focus();setv(pe,p);r.pass=true;}"
                + "if(sub&&(r.user||r.pass)){subm(pe||ue);r.submitted=true;}return JSON.stringify(r);})("
                + JSONObject.quote(username == null ? "" : username) + "," + JSONObject.quote(password == null ? "" : password) + ","
                + userEl + "," + passEl + "," + submit + ")";
        String out = eval(js, 8000);
        if (out == null) return "Couldn't find a sign-in form on this page.";
        JSONObject r = new JSONObject(out);
        if (!r.optBoolean("user") && !r.optBoolean("pass")) return "No username or password field found on this page. read_page and pass the element numbers.";
        if (r.optBoolean("submitted")) settle(12000); else Thread.sleep(300);
        return "Filled the saved login (" + (r.optBoolean("user") ? "username" : "") + (r.optBoolean("user") && r.optBoolean("pass") ? " + " : "")
                + (r.optBoolean("pass") ? "password" : "") + ")" + (r.optBoolean("submitted") ? " and submitted. Now on: " + currentTitle + " (" + currentUrl + ")." : ".")
                + (r.optBoolean("user") && !r.optBoolean("pass") ? " This site asks for the password on the next screen: click Next/Continue, then fill_login again." : "");
    }

    /** Taps an element like a finger would (file inputs need a real tap to open the picker). */
    private boolean tap(int id) throws Exception {
        String j = eval("(function(id){var e=document.querySelector('[data-ab-id=\"'+id+'\"]');if(!e)return null;"
                + "var t=e;if(e.type==='file'){var l=e.id?document.querySelector('label[for=\"'+e.id+'\"]'):null;if(l&&l.getBoundingClientRect().width>1)t=l;}"
                + "t.scrollIntoView({block:'center'});var r=t.getBoundingClientRect();"
                + "return JSON.stringify({x:r.left+r.width/2,y:r.top+r.height/2,w:innerWidth,ok:r.width>1&&r.height>1});})(" + id + ")", 5000);
        if (j == null) return false;
        JSONObject r = new JSONObject(j);
        if (!r.optBoolean("ok")) return false;
        Thread.sleep(300);
        return Boolean.TRUE.equals(onUi(() -> {
            float scale = web.getWidth() / (float) Math.max(1, r.optInt("w", 1));
            float x = (float) r.optDouble("x") * scale, y = (float) r.optDouble("y") * scale;
            long t = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0);
            MotionEvent up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0);
            web.dispatchTouchEvent(down);
            web.dispatchTouchEvent(up);
            down.recycle();
            up.recycle();
            return true;
        }, 5000));
    }

    /** Opens the phone's file picker for a file input and waits (up to 3 minutes) for the user to choose. */
    String upload(int id) throws Exception {
        JSONObject d = describe(id);
        if (d == null) return "Element [" + id + "] is gone. Call read_page again.";
        uploadCount = -1;
        uploadDone = new CountDownLatch(1);
        boolean tapped = tap(id);
        if (!uploadDone.await(4, TimeUnit.SECONDS) && fileCallback == null) {
            // No picker yet: the tap may have missed; try a script click on the input itself.
            eval("(function(id){var e=document.querySelector('[data-ab-id=\"'+id+'\"]');if(e)e.click();return 1;})(" + id + ")", 4000);
        }
        a.runOnUiThread(() -> Toast.makeText(a, "Choose the file to upload", Toast.LENGTH_LONG).show());
        if (!uploadDone.await(3, TimeUnit.MINUTES)) return "The file picker is still open; the user hasn't chosen a file yet." + (tapped ? "" : " (The tap may have missed.)");
        int n = uploadCount;
        if (n <= 0) return "No file was chosen (the user cancelled, or this isn't a file upload). Ask the user what to do.";
        Thread.sleep(500);
        return "The user chose " + n + " file(s) in the phone's picker and they're attached to [" + id + "].";
    }

    /** The picker's result (Features.onActivityResult). */
    boolean onResult(int request, int result, Intent data) {
        if (request != REQ_UPLOAD) return false;
        Uri[] uris = WebChromeClient.FileChooserParams.parseResult(result, data);
        if (uris == null && result == Activity.RESULT_OK && data != null && data.getData() != null) uris = new Uri[]{data.getData()};
        if (fileCallback != null) fileCallback.onReceiveValue(uris);
        fileCallback = null;
        finishUpload(uris == null ? 0 : uris.length);
        return true;
    }

    private void finishUpload(int n) {
        uploadCount = n;
        CountDownLatch l = uploadDone;
        if (l != null) l.countDown();
    }

    void release() {
        if (web != null) { try { web.destroy(); } catch (Exception ignored) { } web = null; }
        if (dlg != null && dlg.isShowing()) dlg.dismiss();
        dlg = null;
    }
}
