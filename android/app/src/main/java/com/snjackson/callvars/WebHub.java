package com.snjackson.callvars;

import android.app.Activity;
import android.content.SharedPreferences;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

import static com.snjackson.callvars.Tools.bool;
import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.num;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * 4.3.1 "browse the internet": web search and page reading, the in-app browser he can drive, link cards in chat, and
 * Investigate mode. Adds their AI tools, prompt notes, Settings fields and voice commands.
 */
final class WebHub {
    private final Activity a;
    private final Features.Host host;
    private final SharedPreferences prefs;
    private final Offline offline;
    final WebTools web;
    final InAppBrowser browser;
    final Investigate investigate;
    /** 4.4.26: the Agent Browser and its Browser operator / Coder specialists (background website tasks). */
    final BrowserOperator agent;

    WebHub(Activity a, Features.Host host, Offline offline) {
        this.a = a;
        this.host = host;
        this.prefs = host.prefs();
        this.offline = offline;
        web = new WebTools(prefs);
        browser = new InAppBrowser(a);
        investigate = new Investigate(a, host, web, offline);
        investigate.opener = this::openBrowser;
        agent = new BrowserOperator(a, host);
    }

    boolean agentResult(int request, int result, android.content.Intent data) {
        if (request != AgentBrowser.REQ_UPLOAD) return false;
        agent.onResult(request, result, data);
        return true;
    }

    /** Opens a link in the in-app browser (main thread safe). */
    void openBrowser(String url) { a.runOnUiThread(() -> browser.open(url)); }

    // ---------- AI tools (simple schemas so they work on OpenAI and Gemini alike) ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("web_search", "Search the web for current information. Returns the top results with title, link and snippet "
                        + "(with both a Brave and a Google key, both engines are searched and combined; [Brave+Google] marks results "
                        + "both found). Then use read_page on the best ones. Cite the links you used. Use the options on your own: "
                        + "news, scores, prices or anything happening now -> freshness week (day for today's news); one website -> site; "
                        + "pictures or photos -> type images; latest first -> sort date; another country or language -> country/language.",
                props("query", str("What to search for (don't add site: yourself; use site)"),
                        "count", num("How many results, 1 to 15 (default 8)"),
                        "freshness", str("Only recent pages: day, week, month or year (leave empty for any time)"),
                        "site", str("Only this website's pages, e.g. nytimes.com"),
                        "type", str("web (default) or images (returns image links and the page each came from)"),
                        "sort", str("relevance (default) or date (newest first)"),
                        "country", str("Two-letter country for local results, default us"),
                        "language", str("Two-letter language of the results, default en")), "query"));
        t.put(fn("read_page", "Read a web page and get its main text (scripts, menus and footers removed, about 12,000 characters max).",
                props("url", str("The page's full link")), "url"));
        t.put(fn("open_page", "Open a web page in the in-app browser on the user's screen, so they can see it, sign in or take over. "
                        + "Then use browser_read to see what's on it.",
                props("url", str("Link, or a web address like example.com")), "url"));
        t.put(fn("browser_read", "Read what the in-app browser shows: page text plus a numbered list of links, buttons and inputs.",
                props(), (String[]) null));
        t.put(fn("browser_click", "Click a link or button in the in-app browser by its number from browser_read. Buying, paying, "
                        + "sending, posting, deleting, subscribing or confirming asks the user on screen first.",
                props("id", num("The element's number from browser_read")), "id"));
        t.put(fn("browser_type", "Type text into an input in the in-app browser by its number from browser_read. Never for passwords, "
                        + "card numbers or other secrets: those the user types themselves.",
                props("id", num("The input's number from browser_read"), "text", str("What to type"),
                        "submit", bool("True to press Enter / submit the form after typing")), "id", "text"));
        t.put(fn("browser_scroll", "Scroll the in-app browser page.", props("direction", str("down, up, top or bottom")), "direction"));
        t.put(fn("browser_back", "Go back to the previous page in the in-app browser.", props(), (String[]) null));
        agent.schema(t);   // 4.4.26: browser_task, browser_task_status / _control / _reply, saved_logins
        t.put(fn("share_link", "Post a link card into the chat (with its title and picture) so the user can tap it. Use it on calls "
                        + "instead of reading a URL aloud, then say \"I put the link in chat\".",
                props("url", str("The full link"), "title", str("Short title for the card")), "url"));
        t.put(fn("investigate", "Investigate mode: public-source research that builds a saved case file with a source link for every "
                        + "finding, confidence, contradictions and next leads. Takes about a minute. For a person, ask what it's for "
                        + "first and pass it as purpose.",
                props("subject", str("The person's name, business, phone number, email, website, image link or workspace path, or the suspicious message"),
                        "kind", str("person, business, phone number, email, website, image or scam check"),
                        "purpose", str("Why the user wants this (required for a person)"),
                        "notes", str("Helpful details like city, state or company, optional")), "subject", "kind"));
        t.put(fn("case_files", "List saved Investigate case files, or open one on screen and read it.",
                props("action", str("list or read"), "name", str("Case file name or subject words, for read")), "action"));
    }

    /** Runs one of our tools; null when the name isn't ours. */
    String run(String name, JSONObject args) throws Exception {
        if (name.startsWith("browser_task") || name.equals("saved_logins")) {
            if (name.equals("browser_task") && !online()) return queued("Do this on the website: " + args.optString("task"));
            return agent.run(name, args);
        }
        switch (name) {
            case "web_search": {
                String q = args.optString("query", "").trim();
                if (!online()) return queued("Search the web for: " + q);
                SearchOptions so = SearchOptions.of(args.optString("freshness", args.optString("recent", "")), args.optString("site", ""),
                        args.optString("type", ""), args.optString("sort", ""), args.optString("country", ""), args.optString("language", ""));
                try { return web.searchText(q, args.optInt("count", SearchMerge.DEFAULT_COUNT), so); }
                catch (Exception e) { return "Search failed: " + e.getMessage(); }
            }
            case "read_page": {
                String u = args.optString("url", "");
                if (!online()) return queued("Read this page and tell me about it: " + u);
                try { return web.readText(u); }
                catch (Exception e) { return "Couldn't read that page: " + e.getMessage() + ". You can try open_page and browser_read instead."; }
            }
            case "open_page":
                if (!online()) return queued("Open this page: " + args.optString("url"));
                return browser.toolOpen(args.optString("url", ""));
            case "browser_read": return browser.toolRead();
            case "browser_click": return browser.toolClick(args.optInt("id", -1));
            case "browser_type": return browser.toolType(args.optInt("id", -1), args.optString("text", ""), args.optBoolean("submit", false));
            case "browser_scroll": return browser.toolScroll(args.optString("direction", "down"));
            case "browser_back": return browser.toolBack();
            case "share_link": {
                String u;
                try { u = WebTools.normalize(args.optString("url", "")); } catch (Exception e) { return e.getMessage(); }
                host.postLink(u, args.optString("title", ""));
                return "Posted the link card in the chat. If you're on a call, say you put the link in chat; don't read the URL.";
            }
            case "investigate":
                return investigate.run(args.optString("subject", ""), args.optString("kind", ""), args.optString("purpose", ""), args.optString("notes", ""));
            case "case_files":
                if ("read".equalsIgnoreCase(args.optString("action"))) return investigate.readCase(args.optString("name", ""));
                return investigate.listText();
            default: return null;
        }
    }

    private boolean online() { return offline == null || offline.online(); }

    private String queued(String task) {
        if (offline != null) offline.enqueue(task);
        return "No internet right now, so I saved that and I'll do it as soon as we're back online. Tell the user.";
    }

    String promptNote() {
        return " You can browse the internet: web_search and read_page for facts (cite the links you used, never invent a link), "
                + "open_page to show the user a page in the in-app browser, and browser_read / browser_click / browser_type / "
                + "browser_scroll / browser_back to use a site step by step. In the browser: never type passwords, card numbers or "
                + "other secrets (ask the user to type them in the browser themselves, then continue), and anything that buys, pays, "
                + "sends, posts, deletes, subscribes or confirms is asked of the user on screen; say what you're about to do first. "
                + "Links: in typed chat you may include links as [words](https://link) or plain https links; they show as tappable "
                + "links with previews (pictures, videos, page cards). Out loud you never read URLs: on calls, use share_link and say "
                + "\"I put the link in chat\"." + investigate.promptNote() + browser.state()
                // 4.4.26
                + " AGENT BROWSER: when the user asks you to go to a website and DO something (sign in, apply, fill a form, order, "
                + "post, change a setting, edit a file / commit / open a pull request on GitHub), start it with browser_task (specialist "
                + "coder for GitHub web work) instead of driving pages yourself: the Browser operator works in the background, on "
                + "screen, and you keep talking. Before any sign-in, submit, payment, send/post, commit/push/merge/pull request, "
                + "account deletion or settings change it shows the user an approval card and waits; relay approval cards and 2FA "
                + "questions and pass the user's own answer with browser_task_reply (never approve for them). Saved logins are filled "
                + "by id (saved_logins) and you never see or say passwords. It can't operate other apps, only websites inside CallVars."
                + agent.promptState();
    }

    /** Spoken commands handled on the phone: "open the browser", "open investigate". His reply, or null. */
    String intercept(String heard) {
        String h = heard == null ? "" : heard.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 .]", " ").replaceAll("\\s+", " ").trim();
        if (h.split(" ").length > 8) return null;
        if (h.matches(".*\\b(open|show|start|pull up|bring up)\\b.*\\bagent browser\\b.*") || h.matches("^agent browser$")) {   // 4.4.26
            a.runOnUiThread(() -> agent.screen.show(null));
            return "Here's the Agent Browser. Tell me what to do on a website and I'll do it here, asking you before anything gets submitted.";
        }
        if (h.matches(".*\\b(saved logins|my logins)\\b.*") && h.matches(".*\\b(open|show|manage|add)\\b.*")) {
            a.runOnUiThread(() -> LoginVault.manage(a));
            return "Here are your saved logins. They stay encrypted on this phone, and I never see the passwords.";
        }
        if (h.matches(".*\\b(open|show|start|pull up|bring up)\\b.*\\b(the )?(web )?browser\\b.*") || h.matches("^(web )?browser$")) {
            openBrowser(null);
            return "Here's the browser.";
        }
        if (h.matches(".*\\b(open|show|start)\\b.*\\b(investigate|investigation|case files?)\\b.*")) {
            a.runOnUiThread(investigate::page);
            return "Here's Investigate. Tell me who or what to look into, or fill it in on screen.";
        }
        return null;
    }

    // ---------- Settings ----------

    Runnable settingsSection(LinearLayout form) {
        Ui.header(form, "Web (search, browser, Investigate)");
        Ui.note(form, "Web search works without a key (DuckDuckGo). Optional: a Brave Search API key (api-dashboard.search.brave.com, "
                + "free tier) and/or a Google Programmable Search key + search engine ID (cx) give steadier results. With both set, "
                + "every search asks Brave and Google at the same time and combines the results; if one fails the other is used, "
                + "and DuckDuckGo if both fail. Now using: " + web.configured() + ".");
        EditText brave = Ui.field(form, "Brave Search API key (optional)", prefs.getString("brave_key", ""), true);
        EditText gk = Ui.field(form, "Google Programmable Search API key (optional)", prefs.getString("google_cse_key", ""), true);
        EditText cx = Ui.field(form, "Google search engine ID (cx)", prefs.getString("google_cse_cx", ""), false);
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Open browser", 0xFF2D7FF9, v -> browser.open(null)),
                Ui.pill(a, "Investigate", 0xFF2D7FF9, v -> investigate.page()),
                Ui.pill(a, "Clear browser data", 0xFF8E8E93, v -> clearBrowserData())));
        // 4.4.26: Agent Browser
        Ui.header(form, "Agent Browser (he operates websites)");
        Ui.note(form, "Say \"go to indeed.com and apply for ...\" or \"sign in to my account and ...\" and he does it in the Agent "
                + "Browser while you watch: Pause, Take over or Stop any time, or tap the page yourself. Before he signs in, submits, "
                + "pays, sends or posts, commits or merges on GitHub, or deletes or changes an account, you get an approval card with "
                + "the exact values. Saved logins are encrypted on this phone; he fills them into their own site only and never sees "
                + "the password. 2FA codes: he asks you. Sign-ins stick; clear one site at a time below.");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Open Agent Browser", 0xFF2D7FF9, v -> agent.screen.show(null)),
                Ui.pill(a, "Saved logins", 0xFF34A853, v -> LoginVault.manage(a)),
                Ui.pill(a, "Clear a site", 0xFF8E8E93, v -> clearOneSite())));
        return () -> prefs.edit().putString("brave_key", brave.getText().toString().trim())
                .putString("google_cse_key", gk.getText().toString().trim())
                .putString("google_cse_cx", cx.getText().toString().trim()).apply();
    }

    private void clearBrowserData() {
        new android.app.AlertDialog.Builder(a).setMessage("Sign out of every site in the in-app browser and clear its cookies and storage?")
                .setPositiveButton("Clear", (d, w) -> {
                    android.webkit.CookieManager.getInstance().removeAllCookies(null);
                    android.webkit.CookieManager.getInstance().flush();
                    android.webkit.WebStorage.getInstance().deleteAllData();
                    android.widget.Toast.makeText(a, "Browser data cleared", android.widget.Toast.LENGTH_SHORT).show();
                }).setNegativeButton("Cancel", null).show();
    }

    /** 4.4.26: sign out of one site in the Agent Browser (its cookies and storage). */
    private void clearOneSite() {
        java.util.List<String> sites = agent.screen.sites();
        if (sites.isEmpty()) { android.widget.Toast.makeText(a, "No sites visited in the Agent Browser yet", android.widget.Toast.LENGTH_SHORT).show(); return; }
        new android.app.AlertDialog.Builder(a).setTitle("Clear which site?").setItems(sites.toArray(new String[0]), (d, w) -> {
            AgentBrowser.clearSite(sites.get(w));
            android.widget.Toast.makeText(a, "Cleared " + sites.get(w), android.widget.Toast.LENGTH_SHORT).show();
        }).setNegativeButton("Cancel", null).show();
    }

    void release() { browser.release(); agent.release(); ChatLinks.releasePlayers(); }
}
