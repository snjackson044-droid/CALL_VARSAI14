package com.snjackson.callvars;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 4.3.1: the in-app browser. A full-screen WebView with an address bar, back / forward / reload, Open in Chrome and Share.
 * Cookies persist, so the user can sign in to sites themselves. He drives it through injected JavaScript that numbers
 * every link, button and input on the page. Anything that looks like buying, paying, sending, posting, deleting,
 * subscribing or confirming asks the user on screen first, and he never types into password or card fields.
 */
final class InAppBrowser {
    private final Activity a;
    private Dialog dlg;
    private WebView web;
    private EditText address;
    private ProgressBar progress;
    private TextView title;
    private volatile boolean loading;
    private volatile String currentUrl = "", currentTitle = "";

    /** Words that make a click need the user's yes. */
    static final Pattern RISKY = Pattern.compile("(?i)\\b(buy|pay|payment|checkout|check out|place (your )?order|order now|complete (order|purchase)|"
            + "purchase|send|post|publish|tweet|reply|share now|delete|remove|erase|cancel (my )?(account|subscription|order)|unsubscribe|"
            + "subscribe|confirm|submit order|donate|transfer|withdraw|book now|reserve|add card|save card|apply now|sign (the )?contract|"
            + "agree and|accept and|upgrade|start (free )?trial|bid|wire)\\b");

    InAppBrowser(Activity a) { this.a = a; }

    boolean isOpen() { return dlg != null && dlg.isShowing(); }

    // ---------- Screen ----------

    /** Opens the browser (on the main thread), loading url when given. */
    void open(String url) {
        if (dlg == null) build();
        if (!dlg.isShowing()) dlg.show();
        if (url != null && !url.trim().isEmpty()) load(url);
        else if (web.getUrl() == null) load("https://duckduckgo.com/");
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void build() {
        dlg = new Dialog(a, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);

        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(a, 8), Ui.dp(a, 6), Ui.dp(a, 8), Ui.dp(a, 4));
        bar.setBackgroundColor(0xFFF4F5F7);
        bar.addView(Ui.pill(a, "Close", 0xFF8E8E93, v -> dlg.dismiss()), new LinearLayout.LayoutParams(-2, Ui.dp(a, 38)));
        address = new EditText(a);
        address.setSingleLine(true);
        address.setTextSize(14);
        address.setHint("Search or type a web address");
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setSelectAllOnFocus(true);
        address.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_GO || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                go(address.getText().toString());
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, -2, 1f);
        ap.setMargins(Ui.dp(a, 6), 0, Ui.dp(a, 6), 0);
        bar.addView(address, ap);
        bar.addView(Ui.pill(a, "Go", 0xFF2D7FF9, v -> go(address.getText().toString())), new LinearLayout.LayoutParams(-2, Ui.dp(a, 38)));
        page.addView(bar);

        LinearLayout nav = new LinearLayout(a);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setPadding(Ui.dp(a, 8), 0, Ui.dp(a, 8), Ui.dp(a, 4));
        nav.setBackgroundColor(0xFFF4F5F7);
        Button back = Ui.pill(a, "\u25C0", 0xFF5B5B60, v -> { if (web.canGoBack()) web.goBack(); });
        Button fwd = Ui.pill(a, "\u25B6", 0xFF5B5B60, v -> { if (web.canGoForward()) web.goForward(); });
        Button reload = Ui.pill(a, "\u27F3", 0xFF5B5B60, v -> web.reload());
        Button chrome = Ui.pill(a, "Chrome", 0xFF34A853, v -> openExternal(a, currentUrl));
        Button share = Ui.pill(a, "Share", 0xFF2D7FF9, v -> share(a, currentUrl, currentTitle));
        for (Button b : new Button[]{back, fwd, reload, chrome, share}) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, Ui.dp(a, 34), 1f);
            p.setMargins(Ui.dp(a, 3), 0, Ui.dp(a, 3), 0);
            nav.addView(b, p);
        }
        page.addView(nav);

        title = new TextView(a);
        title.setTextSize(11);
        title.setTextColor(0xFF666666);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(Ui.dp(a, 12), 0, Ui.dp(a, 12), Ui.dp(a, 2));
        title.setBackgroundColor(0xFFF4F5F7);
        page.addView(title);

        progress = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        page.addView(progress, new LinearLayout.LayoutParams(-1, Ui.dp(a, 3)));

        web = new WebView(a);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(false);   // target=_blank links open right here
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);   // sign-ins that go through another domain keep working
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String sch = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
                if (sch.equals("http")) {
                    // 4.4.3: cleartext is off except for devices on the local network; public http:// links open as https://.
                    String up = Net.upgradeForWeb(u.toString());
                    if (!up.equals(u.toString())) { v.loadUrl(up); return true; }
                    return false;
                }
                if (sch.equals("https") || sch.equals("about") || sch.equals("data") || sch.equals("blob")) return false;
                // tel:, mailto:, intent:, market:, app links: hand to the phone.
                try {
                    Intent i = sch.equals("intent") ? Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME) : new Intent(Intent.ACTION_VIEW, u);
                    i.addCategory(Intent.CATEGORY_BROWSABLE);
                    i.setComponent(null);
                    i.setSelector(null);
                    a.startActivity(i);
                } catch (Exception e) {
                    Toast.makeText(a, "No app on this phone opens that link.", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return Net.intercept(r);   // 4.4.3: http:// pages on the user's own network
            }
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
                title.setText(currentTitle);
                progress.setVisibility(View.GONE);
                CookieManager.getInstance().flush();
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) { progress.setProgress(p); }
            @Override public void onReceivedTitle(WebView v, String t) { currentTitle = t == null ? "" : t; title.setText(currentTitle); }
        });
        web.setDownloadListener((url, ua, cd, mime, len) -> openExternal(a, url));
        page.addView(web, new LinearLayout.LayoutParams(-1, 0, 1f));

        dlg.setContentView(Ui.safe(page));
        Ui.lightBars(dlg.getWindow());
        dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dlg.setOnKeyListener((d, code, ev) -> {
            if (code == KeyEvent.KEYCODE_BACK && ev.getAction() == KeyEvent.ACTION_UP && web.canGoBack()) { web.goBack(); return true; }
            return false;
        });
        dlg.setOnDismissListener(d -> CookieManager.getInstance().flush());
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
        web.loadUrl(Net.upgradeForWeb(u));   // 4.4.3: public http:// opens as https://
    }

    static void openExternal(Activity a, String url) {
        if (url == null || url.isEmpty()) return;
        Uri u = Uri.parse(url);
        Intent i = new Intent(Intent.ACTION_VIEW, u).addCategory(Intent.CATEGORY_BROWSABLE);
        i.setPackage("com.android.chrome");
        try { a.startActivity(i); return; } catch (Exception ignored) { }
        try { a.startActivity(new Intent(Intent.ACTION_VIEW, u)); }
        catch (Exception e) { Toast.makeText(a, "No browser app found.", Toast.LENGTH_SHORT).show(); }
    }

    static void share(Activity a, String url, String title) {
        if (url == null || url.isEmpty()) return;
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url);
        if (title != null && !title.isEmpty()) i.putExtra(Intent.EXTRA_SUBJECT, title);
        a.startActivity(Intent.createChooser(i, "Share link"));
    }

    // ---------- Driving the page (called from his tool thread) ----------

    /** Tags interactive elements with data-cv-id and returns the page as JSON. */
    private static final String READ_JS = "(function(){"
            + "function vis(e){var r=e.getBoundingClientRect();if(r.width<2||r.height<2)return false;var s=getComputedStyle(e);"
            + "return s.visibility!=='hidden'&&s.display!=='none'&&s.opacity!=='0';}"
            + "function lab(e){var t=(e.getAttribute('aria-label')||e.innerText||e.value||e.getAttribute('placeholder')||e.getAttribute('title')||e.getAttribute('alt')||e.name||'').toString();"
            + "if(!t&&e.id){var l=document.querySelector('label[for=\"'+e.id+'\"]');if(l)t=l.innerText;}"
            + "if(!t){var im=e.querySelector&&e.querySelector('img[alt]');if(im)t=im.alt;}return t.replace(/\\s+/g,' ').trim().slice(0,90);}"
            + "function sens(e){var t=(e.type||'').toLowerCase();if(t==='password')return true;"
            + "var k=((e.getAttribute('autocomplete')||'')+' '+(e.name||'')+' '+(e.id||'')+' '+(e.getAttribute('placeholder')||'')+' '+(e.getAttribute('aria-label')||'')).toLowerCase();"
            + "return /cc-|card|cvv|cvc|csc|security.?code|expir|passcode|password|\\bpin\\b|ssn|social.?security|routing|account.?num|iban/.test(k);}"
            + "var sel='a[href],button,input:not([type=hidden]),textarea,select,[role=button],[role=link],[role=tab],[role=menuitem],[role=checkbox],[onclick],[contenteditable=true],summary';"
            + "var els=document.querySelectorAll(sel),items=[],n=0,H=innerHeight;"
            + "for(var i=0;i<els.length&&items.length<160;i++){var e=els[i];if(!vis(e))continue;var r=e.getBoundingClientRect();"
            + "n++;e.setAttribute('data-cv-id',n);var tg=e.tagName.toLowerCase();var o={id:n,tag:tg,label:lab(e)};"
            + "if(tg==='input'||tg==='textarea'||tg==='select'){o.type=(e.type||tg).toLowerCase();o.sensitive=sens(e);"
            + "if(!o.sensitive&&o.type!=='checkbox'&&o.type!=='radio'&&e.value)o.value=String(e.value).slice(0,60);"
            + "if(o.type==='checkbox'||o.type==='radio')o.checked=!!e.checked;}"
            + "if(tg==='a')o.href=(e.href||'').slice(0,160);o.inView=r.bottom>0&&r.top<H;items.push(o);}"
            + "var txt=(document.body?document.body.innerText:'').replace(/\\n{3,}/g,'\\n\\n');"
            + "return JSON.stringify({title:document.title,url:location.href,scrollY:Math.round(scrollY),height:document.documentElement.scrollHeight,"
            + "viewport:H,text:txt.slice(0,7000),items:items});})()";

    private String eval(String js, long timeoutMs) throws Exception {
        if (web == null) throw new Exception("The browser isn't open.");
        String[] out = {null};
        CountDownLatch done = new CountDownLatch(1);
        a.runOnUiThread(() -> {
            try { web.evaluateJavascript(js, v -> { out[0] = v; done.countDown(); }); }
            catch (Exception e) { done.countDown(); }
        });
        if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) throw new Exception("The page didn't answer in time.");
        String v = out[0];
        if (v == null || "null".equals(v)) return null;
        // evaluateJavascript returns a JSON-encoded string; unwrap it.
        if (v.startsWith("\"")) return new JSONArray("[" + v + "]").getString(0);
        return v;
    }

    private void onUi(Runnable r) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        a.runOnUiThread(() -> { try { r.run(); } finally { done.countDown(); } });
        done.await(10, TimeUnit.SECONDS);
    }

    /** Waits for the page to finish loading (up to ms). */
    private void settle(long ms) throws InterruptedException {
        Thread.sleep(700);
        long end = System.currentTimeMillis() + ms;
        while (loading && System.currentTimeMillis() < end) Thread.sleep(250);
    }

    String toolOpen(String url) throws Exception {
        String u = WebTools.normalize(url);
        onUi(() -> open(u));
        settle(12000);
        return "Opened " + u + " in the in-app browser on the user's screen" + (currentTitle.isEmpty() ? "" : " (\"" + currentTitle + "\")")
                + ". Call browser_read to see its text and numbered links/buttons.";
    }

    String toolRead() throws Exception {
        if (web == null) return "The browser isn't open. Use open_page first.";
        onUi(() -> { if (!dlg.isShowing()) dlg.show(); });
        settle(8000);
        String json = eval(READ_JS, 8000);
        if (json == null) return "The page gave no content (it may still be loading). Try again in a moment.";
        JSONObject o = new JSONObject(json);
        StringBuilder sb = new StringBuilder();
        sb.append("Page: ").append(o.optString("title")).append("\nURL: ").append(o.optString("url"));
        int h = o.optInt("height"), vp = Math.max(1, o.optInt("viewport")), y = o.optInt("scrollY");
        sb.append("\nScrolled ").append(h <= vp ? "(fits on screen)" : Math.min(100, (y + vp) * 100 / Math.max(1, h)) + "% down").append("\n\nText:\n");
        sb.append(o.optString("text"));
        JSONArray items = o.optJSONArray("items");
        sb.append("\n\nInteractive elements (use the number with browser_click / browser_type; * = on screen now):\n");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            sb.append('[').append(it.optInt("id")).append("] ").append(it.optBoolean("inView") ? "*" : " ").append(it.optString("tag"));
            if (it.has("type")) sb.append('(').append(it.optString("type")).append(')');
            sb.append(' ').append(it.optString("label").isEmpty() ? "(no label)" : "\"" + it.optString("label") + "\"");
            if (it.optBoolean("sensitive")) sb.append(" [PASSWORD/CARD FIELD: the user types this, never you]");
            if (it.has("value")) sb.append(" value=\"").append(it.optString("value")).append('"');
            if (it.has("checked")) sb.append(it.optBoolean("checked") ? " checked" : " unchecked");
            if (it.has("href")) sb.append(" -> ").append(it.optString("href"));
            sb.append('\n');
        }
        return Ui.clip(sb.toString(), 14000);
    }

    private static final String DESCRIBE_JS = "(function(id){var e=document.querySelector('[data-cv-id=\"'+id+'\"]');if(!e)return null;"
            + "var f=e.form||(e.closest&&e.closest('form'));var t=(e.type||'').toLowerCase();"
            + "var k=((e.getAttribute('autocomplete')||'')+' '+(e.name||'')+' '+(e.id||'')+' '+(e.getAttribute('placeholder')||'')+' '+(e.getAttribute('aria-label')||'')).toLowerCase();"
            + "var lab=(e.getAttribute('aria-label')||e.innerText||e.value||e.getAttribute('title')||e.getAttribute('alt')||'').toString().replace(/\\s+/g,' ').trim().slice(0,120);"
            + "return JSON.stringify({tag:e.tagName.toLowerCase(),type:t,label:lab,href:e.href||'',submit:(t==='submit'||(e.tagName==='BUTTON'&&t!=='button'&&!!f)),"
            + "formAction:f?(f.getAttribute('action')||''):'',formText:f?(f.innerText||'').slice(0,300):'',"
            + "sensitive:t==='password'||/cc-|card|cvv|cvc|csc|security.?code|expir|passcode|password|\\bpin\\b|ssn|social.?security|routing|account.?num|iban/.test(k)});})";

    private JSONObject describe(int id) throws Exception {
        String j = eval(DESCRIBE_JS + "(" + id + ")", 6000);
        return j == null ? null : new JSONObject(j);
    }

    /** Shows a yes/no dialog and waits for the user (up to 2 minutes). */
    private boolean askUser(String titleText, String message, String yes) throws Exception {
        boolean[] ok = {false};
        CountDownLatch done = new CountDownLatch(1);
        a.runOnUiThread(() -> new AlertDialog.Builder(a).setTitle(titleText).setMessage(message)
                .setPositiveButton(yes, (d, w) -> ok[0] = true)
                .setNegativeButton("No", null)
                .setOnDismissListener(d -> done.countDown())
                .show());
        if (!done.await(2, TimeUnit.MINUTES)) return false;
        return ok[0];
    }

    String toolClick(int id) throws Exception {
        if (web == null) return "The browser isn't open. Use open_page first.";
        JSONObject d = describe(id);
        if (d == null) return "No element [" + id + "] on this page (it may have changed). Call browser_read again.";
        String what = (d.optString("label") + " " + (d.optBoolean("submit") ? d.optString("formAction") + " " + d.optString("formText") : "")
                + " " + d.optString("href")).trim();
        if (RISKY.matcher(what).find()) {
            boolean yes = askUser("Let him click this?", "He wants to click \"" + Ui.clip(d.optString("label"), 80).replace("\n[truncated]", "…")
                    + "\" on " + host() + ".\n\nThis looks like it could buy, pay, send, post, delete, subscribe or confirm something.", "Yes, click it");
            if (!yes) return "The user said no (or didn't answer), so I did not click it. Don't try again unless they ask.";
        }
        String r = eval("(function(id){var e=document.querySelector('[data-cv-id=\"'+id+'\"]');if(!e)return 'gone';"
                + "e.scrollIntoView({block:'center'});if(e.focus)e.focus();e.click();return 'ok';})(" + id + ")", 6000);
        if (!"ok".equals(r)) return "That element is gone now. Call browser_read again.";
        settle(10000);
        return "Clicked [" + id + "] \"" + d.optString("label") + "\". Now on: " + currentTitle + " (" + currentUrl + "). Call browser_read to see the page.";
    }

    String toolType(int id, String text, boolean submit) throws Exception {
        if (web == null) return "The browser isn't open. Use open_page first.";
        JSONObject d = describe(id);
        if (d == null) return "No element [" + id + "] on this page. Call browser_read again.";
        if (d.optBoolean("sensitive")) {
            eval("(function(id){var e=document.querySelector('[data-cv-id=\"'+id+'\"]');if(e){e.scrollIntoView({block:'center'});"
                    + "e.style.outline='3px solid #FF3B30';}})(" + id + ")", 4000);
            a.runOnUiThread(() -> Toast.makeText(a, "Please type this one yourself (password / card field).", Toast.LENGTH_LONG).show());
            return "That's a password, card or other sensitive field. I never type those: I highlighted it in red and asked the user to type it "
                    + "themselves in the browser. Wait for them to say they're done.";
        }
        String js = "(function(id,v,sub){var e=document.querySelector('[data-cv-id=\"'+id+'\"]');if(!e)return 'gone';e.scrollIntoView({block:'center'});if(e.focus)e.focus();"
                + "var tg=e.tagName;if(tg==='SELECT'){for(var i=0;i<e.options.length;i++){var o=e.options[i];if(o.value===v||o.text.trim().toLowerCase()===v.toLowerCase()){e.selectedIndex=i;break;}}}"
                + "else if(e.isContentEditable){e.textContent=v;}"
                + "else{var p=tg==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;var s=Object.getOwnPropertyDescriptor(p,'value');if(s&&s.set)s.set.call(e,v);else e.value=v;}"
                + "e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));"
                + "if(sub){var f=e.form;if(f){if(f.requestSubmit)f.requestSubmit();else f.submit();}else{['keydown','keypress','keyup'].forEach(function(t){e.dispatchEvent(new KeyboardEvent(t,{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));});}}"
                + "return 'ok';})(" + id + "," + JSONObject.quote(text == null ? "" : text) + "," + submit + ")";
        if (submit) {
            String what = d.optString("label") + " " + d.optString("formAction") + " " + d.optString("formText");
            if (RISKY.matcher(what).find()) {
                boolean yes = askUser("Let him submit this?", "He wants to type \"" + Ui.clip(text, 80).replace("\n[truncated]", "…")
                        + "\" and submit the form on " + host() + ". This form looks like it could buy, pay, send, post, delete or confirm something.", "Yes, submit");
                if (!yes) return "The user said no, so I did not submit. Don't try again unless they ask.";
            }
        }
        String r = eval(js, 6000);
        if (!"ok".equals(r)) return "That element is gone now. Call browser_read again.";
        if (submit) settle(10000);
        return "Typed into [" + id + "]" + (submit ? " and submitted. Now on: " + currentTitle + " (" + currentUrl + ")." : ".");
    }

    String toolScroll(String dir) throws Exception {
        if (web == null) return "The browser isn't open. Use open_page first.";
        String d = dir == null ? "down" : dir.toLowerCase(Locale.ROOT);
        String js = d.startsWith("top") ? "scrollTo(0,0)" : d.startsWith("bot") ? "scrollTo(0,document.documentElement.scrollHeight)"
                : d.startsWith("up") ? "scrollBy(0,-Math.round(innerHeight*0.8))" : "scrollBy(0,Math.round(innerHeight*0.8))";
        eval("(function(){" + js + ";return 1;})()", 4000);
        Thread.sleep(500);
        return "Scrolled " + d + ". Call browser_read to see what's on screen now.";
    }

    String toolBack() throws Exception {
        if (web == null) return "The browser isn't open.";
        boolean[] went = {false};
        onUi(() -> { if (web.canGoBack()) { web.goBack(); went[0] = true; } });
        if (!went[0]) return "There's no page to go back to.";
        settle(8000);
        return "Went back. Now on: " + currentTitle + " (" + currentUrl + ").";
    }

    private String host() {
        try { return Uri.parse(currentUrl).getHost(); } catch (Exception e) { return "this site"; }
    }

    String state() {
        return isOpen() ? " The in-app browser is open on " + currentTitle + " (" + currentUrl + ")." : "";
    }

    void release() {
        if (web != null) { try { web.destroy(); } catch (Exception ignored) { } web = null; }
        if (dlg != null && dlg.isShowing()) dlg.dismiss();
        dlg = null;
    }
}
