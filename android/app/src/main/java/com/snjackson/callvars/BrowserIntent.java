package com.snjackson.callvars;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4.4.26 Agent Browser routing and planning helpers (plain Java, unit tested).
 * <ul>
 *   <li>domain(): does a message ask him to go and DO something on a website ("go to indeed.com and apply", "sign in to my
 *       Chase account and download the statement", "fill out the form on ...")? That's the Browser operator specialist.
 *       A GitHub web task (edit a file, commit, open a PR on github.com) goes to the Coder specialist.</li>
 *   <li>Deep think splits: planner lines "STEP browser: ..." / "STEP coder: ..." become hand-offs, one specialist each
 *       (one signs in, the next fills the application), run in the same browser session.</li>
 *   <li>hostMatches(): a saved login is only ever filled on its own site (or a subdomain of it).</li>
 *   <li>supportsImages(): whether the operator's model can look at a screenshot of the page.</li>
 * </ul>
 */
final class BrowserIntent {
    private BrowserIntent() {}

    static final String BROWSER = "browser", CODER = "coder";

    private static final String TLD = "(com|org|net|io|gov|edu|co|us|uk|ca|app|dev|ai|me|info|biz|tv|xyz|ly|gg|so|to)";
    private static final String SITE_NAMES = "(github|gitlab|linkedin|indeed|glassdoor|ziprecruiter|amazon|ebay|etsy|walmart|target|"
            + "best ?buy|facebook|instagram|twitter|x\\.com|tiktok|youtube|reddit|craigslist|zillow|airbnb|expedia|doordash|"
            + "uber ?eats|grubhub|instacart|shopify|paypal|chase|wells fargo|bank of america|capital one|irs|dmv|usps|ups|fedex|"
            + "google docs|google drive|gmail|outlook|yahoo|soundcloud|spotify|netflix|hulu|canva|notion|trello|asana|wordpress|"
            + "squarespace|wix|godaddy|namecheap|cloudflare|vercel|netlify|heroku|replit|kaggle|coursera|udemy|south university)";
    /** Words that mean "do something there", not just "look". */
    private static final String ACT = "(sign (me )?(in|up|on)|log ?(me )?(in|on)|login|fill (out|in)|apply|submit|order|buy|purchase|book|"
            + "reserve|check ?out|pay|post|upload|download|register|sign ?up|create (an? |my )?(account|repo|repository|post|listing|issue|branch)|"
            + "edit|change|update|cancel|unsubscribe|delete|add (it |this |that )?to (my |the )?cart|add to cart|send|message|reply|"
            + "comment|schedule|renew|claim|redeem|track|enroll|set up|setup|configure|commit|merge|open (a |the )?(pr|pull request)|"
            + "make (a |the )?(pr|pull request)|fork|star|follow|subscribe|list|sell|request|file (a |an )?(claim|report|complaint|issue)|"
            + "do (it|that|this|the|my)|handle|finish|complete)";

    private static final Pattern GO_DO = Pattern.compile("(?i)\\b(go|head|hop|get|jump|navigate|browse) (on ?to|onto|over to|to|on|into)\\s+"
            + "(the )?(\\S+\\.(" + TLD.substring(1, TLD.length() - 1) + ")\\b|" + SITE_NAMES + "|(their|the|my|his|her|that|this) "
            + "(web ?site|site|page|portal)|[\\w'-]+(\\s[\\w'-]+)? (web ?site|site|portal|dot com))");
    private static final Pattern ON_SITE = Pattern.compile("(?i)\\b(on|at|in|through|via|from|using) (the |my |their |his |her )?"
            + "(\\S+\\.(" + TLD.substring(1, TLD.length() - 1) + ")\\b|" + SITE_NAMES + "( (web ?site|site|account|page|app))?\\b|"
            + "(web ?site|site|portal|browser|agent browser|web page|webpage))");
    private static final Pattern ACT_WORD = Pattern.compile("(?i)\\b" + ACT + "\\b");
    private static final Pattern SIGN_IN_TO = Pattern.compile("(?i)\\b(sign|log) ?(me )?(in|into|on) (to |on )?(my |the |his |her )?"
            + "(\\S+\\.(" + TLD.substring(1, TLD.length() - 1) + ")\\b|" + SITE_NAMES + "|[\\w'-]+ (account|portal|web ?site|site))");
    private static final Pattern FILL_FORM = Pattern.compile("(?i)\\b(fill (out|in)|complete|submit) (the |an |a |my |this |that |his |her )?"
            + "(online )?(form|application|survey|questionnaire|sign ?up|registration|checkout)\\b");
    private static final Pattern EXPLICIT = Pattern.compile("(?i)\\b(agent browser|browser agent|browser operator|use (the |your )?browser"
            + "( to)?|operate (the |that |this )?(web ?site|site|browser)|do it (yourself )?(on|in) the (browser|web ?site|site)|"
            + "drive the browser|take (over|control of) the browser|computer[- ]use)\\b");
    private static final Pattern APPLY_ONLINE = Pattern.compile("(?i)\\bapply (for|to) .{2,60}\\b(online|on (the )?(web ?site|site|\\S+\\.(" + TLD.substring(1, TLD.length() - 1) + ")|" + SITE_NAMES + "))\\b");
    private static final Pattern URL = Pattern.compile("(?i)\\b(https?://\\S+|(www\\.)?[a-z0-9-]+\\.(" + TLD.substring(1, TLD.length() - 1) + ")(/\\S*)?)\\b");
    /** Only reading or looking things up: the lookup specialist, not the operator. */
    private static final Pattern LOOK_ONLY = Pattern.compile("(?i)^\\s*(what|who|when|where|why|how|is|are|does|do you know|tell me|"
            + "search( the web)?( for)?|look up|google|find (me )?(info|information|out)|read|summari[sz]e|check (the )?(news|weather|price))\\b");

    /** Things the phone's own apps do better (post a video to TikTok, text or DM someone): existing specialists keep them. */
    private static final Pattern APP_FIRST = Pattern.compile("(?i)\\b(post|upload|share) (this |that |the |a |my |his |her )?(new )?"
            + "(video|clip|reel|story|song|photo|picture|pic)\\b|\\b(text|texts|texting|dm|msg|facetime|call|phone)\\b|\\bmessage (him|her|them|my|\\w+ on)\\b");
    private static final Pattern WEB_WORDS = Pattern.compile("(?i)\\b(web ?site|web page|webpage|browser|portal|online)\\b");

    private static final Pattern GITHUB = Pattern.compile("(?i)\\b(github|github\\.com|git hub)\\b");
    private static final Pattern GITHUB_WEB = Pattern.compile("(?i)\\b(github\\.com|on (the )?github( web ?site| site| website| web)?|in (the )?github"
            + "( web ?site| site| web)?|github (web ?site|site|website|web ui|web editor|in the browser)|go (on ?to|to) github|"
            + "(in|with|using) the browser)\\b");
    private static final Pattern CODE_ACT = Pattern.compile("(?i)\\b(edit|change|update|fix|rename|delete|add|create|write) (a |the |my |this |that )?"
            + "(file|readme|code|line|function|workflow|config)|\\b(commit|push|merge|fork|open (a |the )?(pr|pull request)|make (a |the )?"
            + "(pr|pull request)|create (a |the )?(pr|pull request|branch|repo|repository|release|issue)|pull request|review (the |a )?pr)\\b");

    /** The website-task specialist a message points at: "coder", "browser" or "". */
    static String domain(String text) {
        if (text == null) return "";
        String t = text.trim();
        if (t.isEmpty()) return "";
        boolean browser = isBrowserTask(t);
        if (GITHUB.matcher(t).find() && CODE_ACT.matcher(t).find() && (browser || GITHUB_WEB.matcher(t).find())) return CODER;
        return browser ? BROWSER : "";
    }

    /** "Go to X and do Y", "sign in to my X account", "fill out the application on X", "use the browser to ...". */
    static boolean isBrowserTask(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.isEmpty()) return false;
        if (EXPLICIT.matcher(t).find()) return true;
        if (SIGN_IN_TO.matcher(t).find()) return true;
        if (APP_FIRST.matcher(t).find() && !URL.matcher(t).find() && !WEB_WORDS.matcher(t).find()) return false;
        if (FILL_FORM.matcher(t).find()) return true;
        if (APPLY_ONLINE.matcher(t).find()) return true;
        boolean act = ACT_WORD.matcher(t).find();
        if (GO_DO.matcher(t).find() && (act || t.matches("(?is).*\\b(and|then|to)\\b.{3,}"))) {
            // "go to example.com" alone is just opening a page; "go to X and/to <something>" is a task.
            Matcher m = GO_DO.matcher(t);
            if (m.find() && t.substring(m.end()).trim().length() >= 4) return true;
        }
        if (act && ON_SITE.matcher(t).find() && !LOOK_ONLY.matcher(t).find()) return true;
        if (act && URL.matcher(t).find() && !LOOK_ONLY.matcher(t).find()) return true;
        return false;
    }

    private static final Pattern MULTI = Pattern.compile("(?i)\\b(and then|then|after that|once (you'?re|you are|i'?m) (in|signed in|logged in)|"
            + "first .{2,60} then|step by step|next)\\b");

    /** A website task with several parts (sign in, then fill the application): Deep think plans and splits it. */
    static boolean multiStep(String text) {
        if (!isBrowserTask(text) && domain(text).isEmpty()) return false;
        String t = text.trim();
        if (MULTI.matcher(t).find()) return true;
        int acts = 0;
        Matcher m = ACT_WORD.matcher(t);
        java.util.Set<String> seen = new java.util.HashSet<>();
        while (m.find()) if (seen.add(m.group().toLowerCase(Locale.ROOT).replaceAll("\\s+", " "))) acts++;
        return acts >= 3;
    }

    // ---------- Deep think hand-offs ----------

    static final class Step {
        final String specialist, task;
        Step(String specialist, String task) { this.specialist = specialist; this.task = task; }
        @Override public String toString() { return specialist + ": " + task; }
    }

    static final int MAX_STEPS = 6;
    private static final Pattern STEP_LINE = Pattern.compile("(?im)^\\s*(?:[-*\u2022]\\s*)?(?:\\d+[.)]\\s*)?(?:step\\s*\\d*\\s*[:.)-]?\\s*)?"
            + "\\[?(browser(?: operator)?|coder|operator)\\]?\\s*[:\\-\u2013\u2014]\\s*(.+?)\\s*$");

    /** "STEP browser: sign in to indeed.com" lines from the Deep think plan or browser_task's steps (max 6). */
    static List<Step> parseSteps(String text) {
        List<Step> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = STEP_LINE.matcher(text);
        while (m.find() && out.size() < MAX_STEPS) {
            String who = m.group(1).toLowerCase(Locale.ROOT).startsWith("coder") ? CODER : BROWSER;
            String task = m.group(2).trim();
            if (task.length() >= 3) out.add(new Step(who, task));
        }
        return out;
    }

    private static final Pattern SIGN_THEN = Pattern.compile("(?is)^(.*?\\b(?:sign|log) ?(?:me )?(?:in|into|on)\\b.*?)"
            + "(?:,\\s*|\\s+)(?:and then|then|and|after that,?|once (?:you'?re|you are) (?:in|signed in|logged in),?)\\s+(.{4,})$");

    /** Without a plan: "sign in to X and Y" becomes two hand-offs (sign in, then the rest), else one. */
    static List<Step> defaultSplit(String task, String specialist) {
        List<Step> out = new ArrayList<>();
        String who = CODER.equals(specialist) ? CODER : BROWSER;
        String t = task == null ? "" : task.trim();
        if (t.isEmpty()) return out;
        Matcher m = SIGN_THEN.matcher(t);
        if (m.find()) {
            out.add(new Step(BROWSER, m.group(1).trim() + " (stop once signed in)"));
            out.add(new Step(who, m.group(2).trim()));
        } else out.add(new Step(who, t));
        return out;
    }

    // ---------- Saved logins only on their own site ----------

    static String hostOf(String urlOrDomain) { return PageElements.ApprovalHost.of(urlOrDomain); }

    /** The page's host is the login's domain or a subdomain of it (accounts.google.com for google.com; never github.com.evil.io). */
    static boolean hostMatches(String loginDomain, String pageUrl) {
        String d = hostOf(loginDomain), h = hostOf(pageUrl);
        if (d.isEmpty() || h.isEmpty()) return false;
        return h.equals(d) || h.endsWith("." + d);
    }

    // ---------- Vision ----------

    /** Whether a chat model can take a screenshot (images) as input. */
    static boolean supportsImages(String model) {
        String m = model == null ? "" : model.toLowerCase(Locale.ROOT).trim();
        if (m.isEmpty()) return false;
        if (m.contains("gpt-3.5") || m.contains("text-") || m.contains("instruct") || m.contains("embedding") || m.contains("whisper")
                || m.contains("tts") || m.equals("o1-mini") || m.equals("o3-mini") || m.contains("gemma")) return false;
        return m.contains("gpt-4o") || m.contains("gpt-4.1") || m.contains("gpt-4-turbo") || m.contains("gpt-5") || m.matches("o[134](-.*)?")
                || m.contains("gemini") || m.contains("claude") || m.contains("llava") || m.contains("vision") || m.contains("pixtral")
                || m.contains("grok-2-vision") || m.contains("qwen-vl") || m.contains("qwen2.5-vl");
    }
}
