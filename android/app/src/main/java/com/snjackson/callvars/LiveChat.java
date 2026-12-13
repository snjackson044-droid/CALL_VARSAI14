package com.snjackson.callvars;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.view.Gravity;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 4.4 Live Studio: reading viewers' comments so he can take prompts from them.
 *
 *  - Twitch: anonymous, read-only IRC (irc.chat.twitch.tv, TLS port 6697, a "justinfan" guest nick; no account or key).
 *  - YouTube: the YouTube Data API v3 with the user's own API key and the live video's id/link (public streams).
 *  - Every other platform (TikTok, Instagram, Facebook, X, Kick, Tagged, or YouTube/Twitch without the above): a
 *    "Chat window": the platform's own live / comments page in a WebView he signs in to himself; injected JavaScript
 *    watches the comment list and passes new comments to the app. This is best effort: sites change their pages often.
 *
 * Nothing here posts, replies, likes or types on any platform; it only reads.
 */
final class LiveChat {
    static final class Comment {
        final String platform, user, text;
        final long at = System.currentTimeMillis();
        Comment(String platform, String user, String text) { this.platform = platform; this.user = user; this.text = text; }
    }

    interface Listener {
        void onComment(Comment c);
        void onChatStatus(String text);
    }

    private final Activity a;
    private final Listener listener;
    private volatile boolean twitchOn, youtubeOn;
    private Thread twitchThread, youtubeThread;
    private SSLSocket twitchSock;
    private Dialog windowDlg;
    private WebView window;
    private String windowPlatform = "";
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    LiveChat(Activity a, Listener l) { this.a = a; this.listener = l; }

    boolean twitchRunning() { return twitchOn; }
    boolean youtubeRunning() { return youtubeOn; }
    boolean windowOpen() { return window != null; }

    // ---------- Twitch (anonymous IRC, read only) ----------

    void startTwitch(String channel) {
        String ch = channel == null ? "" : channel.trim().toLowerCase(java.util.Locale.ROOT)
                .replaceAll("^https?://(www\\.)?twitch\\.tv/", "").replaceAll("[^a-z0-9_]", "");
        if (ch.isEmpty()) { listener.onChatStatus("Type your Twitch channel name first."); return; }
        stopTwitch();
        twitchOn = true;
        twitchThread = new Thread(() -> twitchLoop(ch), "twitch-chat");
        twitchThread.start();
    }

    private static final Pattern PRIV = Pattern.compile("^(?:@(\\S+) )?:(\\w+)!\\S+ PRIVMSG #\\S+ :(.*)$");

    private void twitchLoop(String ch) {
        int backoff = 2000;
        while (twitchOn) {
            try {
                SSLSocket s = (SSLSocket) SSLSocketFactory.getDefault().createSocket("irc.chat.twitch.tv", 6697);
                twitchSock = s;
                s.setSoTimeout(6 * 60 * 1000);
                OutputStream o = s.getOutputStream();
                String nick = "justinfan" + (10000 + new Random().nextInt(80000));
                o.write(("CAP REQ :twitch.tv/tags\r\nNICK " + nick + "\r\nJOIN #" + ch + "\r\n").getBytes(StandardCharsets.UTF_8));
                o.flush();
                listener.onChatStatus("Reading Twitch chat for " + ch + " (read only)");
                backoff = 2000;
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while (twitchOn && (line = in.readLine()) != null) {
                    if (line.startsWith("PING")) { o.write(("PONG" + line.substring(4) + "\r\n").getBytes(StandardCharsets.UTF_8)); o.flush(); continue; }
                    Matcher m = PRIV.matcher(line);
                    if (!m.matches()) continue;
                    String user = m.group(2);
                    String tags = m.group(1);
                    if (tags != null) {
                        Matcher dn = Pattern.compile("(?:^|;)display-name=([^;]*)").matcher(tags);
                        if (dn.find() && !dn.group(1).isEmpty()) user = dn.group(1);
                    }
                    String text = m.group(3);
                    if (text.startsWith("\u0001ACTION ")) text = text.substring(8).replace("\u0001", "");
                    listener.onComment(new Comment("Twitch", user, text));
                }
            } catch (Exception e) {
                if (twitchOn) listener.onChatStatus("Twitch chat dropped, reconnecting...");
            } finally {
                try { if (twitchSock != null) twitchSock.close(); } catch (Exception ignored) { }
                twitchSock = null;
            }
            if (!twitchOn) break;
            try { Thread.sleep(backoff); } catch (InterruptedException e) { break; }
            backoff = Math.min(backoff * 2, 60000);
        }
    }

    void stopTwitch() {
        twitchOn = false;
        try { if (twitchSock != null) twitchSock.close(); } catch (Exception ignored) { }
        if (twitchThread != null) { twitchThread.interrupt(); twitchThread = null; }
    }

    // ---------- YouTube (Data API v3, user's API key) ----------

    static String youtubeId(String s) {
        if (s == null) return "";
        Matcher m = Pattern.compile("(?:v=|youtu\\.be/|/live/|/shorts/|/embed/)([A-Za-z0-9_-]{11})").matcher(s);
        if (m.find()) return m.group(1);
        String t = s.trim();
        return t.matches("[A-Za-z0-9_-]{11}") ? t : "";
    }

    void startYouTube(String apiKey, String video) {
        String key = apiKey == null ? "" : apiKey.trim();
        String id = youtubeId(video);
        if (key.isEmpty() || id.isEmpty()) { listener.onChatStatus("YouTube chat needs your YouTube Data API key and the live video's link or id."); return; }
        stopYouTube();
        youtubeOn = true;
        youtubeThread = new Thread(() -> youtubeLoop(key, id), "youtube-chat");
        youtubeThread.start();
    }

    private void youtubeLoop(String key, String id) {
        try {
            WebTools.Fetched f = WebTools.get("https://www.googleapis.com/youtube/v3/videos?part=liveStreamingDetails&id=" + id
                    + "&key=" + URLEncoder.encode(key, "UTF-8"), null, 200_000);
            JSONObject v = new JSONObject(f.text);
            if (v.has("error")) { listener.onChatStatus("YouTube said: " + v.getJSONObject("error").optString("message")); youtubeOn = false; return; }
            JSONArray items = v.optJSONArray("items");
            String chatId = items == null || items.length() == 0 ? "" : items.getJSONObject(0).optJSONObject("liveStreamingDetails") == null ? ""
                    : items.getJSONObject(0).getJSONObject("liveStreamingDetails").optString("activeLiveChatId", "");
            if (chatId.isEmpty()) { listener.onChatStatus("That video has no active live chat yet (start the stream first, or check the link)."); youtubeOn = false; return; }
            listener.onChatStatus("Reading YouTube live chat");
            String page = "";
            boolean first = true;
            while (youtubeOn) {
                String url = "https://www.googleapis.com/youtube/v3/liveChat/messages?part=snippet,authorDetails&maxResults=200&liveChatId="
                        + URLEncoder.encode(chatId, "UTF-8") + "&key=" + URLEncoder.encode(key, "UTF-8")
                        + (page.isEmpty() ? "" : "&pageToken=" + URLEncoder.encode(page, "UTF-8"));
                JSONObject r = new JSONObject(WebTools.get(url, null, 2_000_000).text);
                if (r.has("error")) {
                    listener.onChatStatus("YouTube chat stopped: " + r.getJSONObject("error").optString("message")
                            + " (you can use the Chat window instead)");
                    break;
                }
                page = r.optString("nextPageToken", page);
                JSONArray msgs = r.optJSONArray("items");
                if (!first && msgs != null) {
                    for (int i = 0; i < msgs.length(); i++) {
                        JSONObject m = msgs.getJSONObject(i);
                        String text = m.optJSONObject("snippet") == null ? "" : m.getJSONObject("snippet").optString("displayMessage", "");
                        String user = m.optJSONObject("authorDetails") == null ? "viewer" : m.getJSONObject("authorDetails").optString("displayName", "viewer");
                        if (!text.isEmpty()) listener.onComment(new Comment("YouTube", user, text));
                    }
                }
                first = false;   // skip the backlog from before we started
                long wait = Math.max(6000, r.optLong("pollingIntervalMillis", 6000));   // slower polling saves API quota
                Thread.sleep(wait);
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            if (youtubeOn) listener.onChatStatus("YouTube chat failed: " + e.getMessage());
        }
        youtubeOn = false;
    }

    void stopYouTube() {
        youtubeOn = false;
        if (youtubeThread != null) { youtubeThread.interrupt(); youtubeThread = null; }
    }

    // ---------- Chat window (any platform, best effort) ----------

    static String defaultChatPage(String platform) {
        switch (platform) {
            case "tiktok": return "https://www.tiktok.com/live";
            case "instagram": return "https://www.instagram.com/";
            case "facebook": return "https://www.facebook.com/live/producer";
            case "x": return "https://x.com/i/live-studio";
            case "youtube": return "https://studio.youtube.com/";
            case "twitch": return "https://www.twitch.tv/";
            case "kick": return "https://kick.com/";
            case "tagged": return "https://www.tagged.com/";
            default: return "https://www.google.com/";
        }
    }

    /**
     * Injected into the chat page. Per-site selectors first, then a generic heuristic (list items / articles with a short
     * name line and a message). Everything already on the page when it starts is marked seen, so only new comments flow.
     */
    private static final String WATCH_JS = "(function(){if(window.__cvchat)return 'already';window.__cvchat=1;var seen={};var first=true;"
            + "function h(s){var x=0;for(var i=0;i<s.length;i++){x=((x<<5)-x+s.charCodeAt(i))|0;}return x;}"
            + "function txt(e){return e?(e.innerText||e.textContent||'').trim():'';}"
            + "var S=[[/tiktok\\.com/,'[data-e2e=\"chat-message\"]','[data-e2e=\"message-owner-name\"]',null],"
            + "[/youtube\\.com/,'yt-live-chat-text-message-renderer','#author-name','#message'],"
            + "[/twitch\\.tv/,'.chat-line__message','.chat-author__display-name','[data-a-target=\"chat-message-text\"],.text-fragment'],"
            + "[/kick\\.com/,'#chatroom-messages [data-index], .chat-entry','.chat-entry-username, [class*=\"username\"]','.chat-entry-content, [class*=\"message-content\"], span.font-normal'],"
            + "[/facebook\\.com/,'[role=\"article\"]','a[role=\"link\"] span, strong',null],"
            + "[/instagram\\.com/,'[role=\"listitem\"], ul li','h3, h2, a[href^=\"/\"] span',null],"
            + "[/(x|twitter)\\.com/,'[data-testid=\"chatMessage\"], [data-testid=\"cellInnerDiv\"]','[data-testid=\"User-Name\"] span, a[role=\"link\"] span',null]];"
            + "function rows(){var host=location.hostname;for(var i=0;i<S.length;i++){if(S[i][0].test(host)){var r=document.querySelectorAll(S[i][1]);if(r.length)return [r,S[i]];}}"
            + "var g=document.querySelectorAll('[role=\"log\"] > *, [aria-live] > *, [class*=\"chat\" i] li, [class*=\"comment\" i] li, [class*=\"Chat\"] [class*=\"message\" i], [class*=\"comment\" i][class*=\"item\" i]');return [g,null];}"
            + "function scan(){try{var rr=rows();var list=rr[0],sel=rr[1];var out=[];var n=list.length;for(var i=Math.max(0,n-60);i<n;i++){var e=list[i];var all=txt(e);if(!all||all.length>500)continue;"
            + "var user='',msg='';if(sel){user=txt(e.querySelector(sel[2]));msg=sel[3]?txt(e.querySelector(sel[3])):all.replace(user,'').trim();}"
            + "if(!user||!msg){var parts=all.split(/\\n+/).map(function(s){return s.trim();}).filter(function(s){return s.length;});if(parts.length>=2){user=user||parts[0];msg=msg||parts.slice(1).join(' ');}else{msg=msg||all;user=user||'viewer';}}"
            + "msg=msg.replace(/^[:\\s\\-\\u2022]+/,'');if(!msg||msg.length>300)continue;var k=h(user+'|'+msg+'|'+i%7);var kk=h(user+'|'+msg);if(seen[kk])continue;seen[kk]=1;if(!first)out.push({u:user.slice(0,40),t:msg});}"
            + "first=false;if(out.length&&window.CVChat)CVChat.comments(JSON.stringify(out));}catch(err){}}"
            + "scan();setInterval(scan,1500);return 'watching';})()";

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    void openWindow(String platform, String url) {
        a.runOnUiThread(() -> {
            if (window != null) { if (windowDlg != null) windowDlg.show(); if (url != null && !url.isEmpty()) window.loadUrl(url); return; }
            windowPlatform = platform == null ? "" : platform;
            Dialog d = new Dialog(a, android.R.style.Theme_Material_Light_NoActionBar);
            LinearLayout page = new LinearLayout(a);
            page.setOrientation(LinearLayout.VERTICAL);
            LinearLayout bar = new LinearLayout(a);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10), Ui.dp(a, 8));
            bar.setBackgroundColor(Color.WHITE);
            Button hide = Ui.pill(a, "Hide (keeps reading)", 0xFF2D7FF9, v -> d.hide());
            Button close = Ui.pill(a, "Stop", 0xFF8E8E93, v -> closeWindow());
            TextView t = Ui.label(a, "  Chat window (best effort): sign in, open your live's comments", 12, 0xFF444444);
            bar.addView(hide);
            bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            bar.addView(close);
            page.addView(bar);
            WebView w = new WebView(a);
            WebSettings s = w.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setUserAgentString(WebTools.UA);
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);
            w.addJavascriptInterface(new Bridge(), "CVChat");
            w.setWebViewClient(new WebViewClient() {
                @Override public void onPageFinished(WebView view, String u) { view.evaluateJavascript(WATCH_JS, null); }
            });
            page.addView(w, new LinearLayout.LayoutParams(-1, 0, 1f));
            d.setContentView(Ui.safe(page));
            Ui.lightBars(d.getWindow());
            d.setOnCancelListener(x -> d.hide());   // Back hides; Stop closes
            window = w;
            windowDlg = d;
            w.loadUrl(url == null || url.isEmpty() ? defaultChatPage(windowPlatform) : url);
            d.show();
            main.postDelayed(keepWatching, 4000);
            listener.onChatStatus("Chat window open. Sign in and open your live comments; new comments flow to him (best effort).");
        });
    }

    /** Single-page sites swap content without a page load; re-inject now and then (the script ignores repeats). */
    private final Runnable keepWatching = new Runnable() {
        @Override public void run() {
            WebView w = window;
            if (w == null) return;
            w.evaluateJavascript(WATCH_JS, null);
            main.postDelayed(this, 4000);
        }
    };

    void showWindow() { a.runOnUiThread(() -> { if (windowDlg != null) windowDlg.show(); }); }

    void closeWindow() {
        a.runOnUiThread(() -> {
            main.removeCallbacks(keepWatching);
            if (window != null) { try { window.destroy(); } catch (Exception ignored) { } window = null; }
            if (windowDlg != null) { try { windowDlg.dismiss(); } catch (Exception ignored) { } windowDlg = null; }
        });
    }

    private final class Bridge {
        @JavascriptInterface
        public void comments(String json) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length() && i < 30; i++) {
                    JSONObject o = arr.getJSONObject(i);
                    listener.onComment(new Comment(platformLabel(windowPlatform), o.optString("u", "viewer"), o.optString("t", "")));
                }
            } catch (Exception ignored) { }
        }
    }

    static String platformLabel(String id) {
        StudioDestinations.Preset p = StudioDestinations.preset(id);
        return p == null ? "Chat" : p.name;
    }

    void stopAll() {
        stopTwitch();
        stopYouTube();
        closeWindow();
    }
}
