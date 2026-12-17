package com.snjackson.callvars;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 4.4.17 Agent levels. Every turn he answers (calls, wake-word conversation, the live room, typed chat, chat and email
 * auto-replies) is routed to one of four levels:
 * <ol>
 *   <li>Quick: small talk, acknowledgements, simple facts. A small, fast model, a short reply, no tools.</li>
 *   <li>Main: normal conversation. gpt-4o with the shared "understanding" block (slang, fragments, mishears, intent).</li>
 *   <li>Specialists: tasks that need tools or care (messages and chats, calls, email and calendar, live streaming, car
 *       and machines, lookups, code, cameras, the store). gpt-4o with that domain's tools, one specialist per domain.</li>
 *   <li>Deep think: multi-step, ambiguous or high-stakes (money, codes, addresses, passwords). A planner pass drafts a
 *       private plan, then the answer, then a quick reviewer checks the reply before it is spoken or sent.</li>
 * </ol>
 * Routing is rule hints first (free, instant); only when the rules aren't sure does a tiny model classify the turn, with
 * a short time limit. A lower level that finds it's out of its depth escalates ([[TOOLS]] / [[UP]]). The level used is
 * logged per turn (logcat tags CallVarsLevel and CallVarsTiming) and can be shown in History.
 */
final class AgentLevels {
    static final int QUICK = 1, MAIN = 2, SPECIALIST = 3, DEEP = 4;
    static final String TAG = "CallVarsLevel";
    /** The conversational brain on api.openai.com (4.4.17; was the Model field, gpt-4o-mini by default). */
    static final String DEFAULT_MAIN_MODEL = "gpt-4o";
    static final String ROUTER_MODEL = "gpt-4.1-nano", QUICK_MODEL_BALANCED = "gpt-4o-mini", REVIEW_MODEL = "gpt-4o-mini";
    static final String UP_SIGNAL = "[[UP]]";

    static final String PREF_MODE = "agent_levels_mode", PREF_CAP = "agent_levels_cap", PREF_SHOW = "agent_levels_show_history",
            PREF_MAIN_MODEL = "agent_main_model", PREF_STT_CONTEXT = "agent_stt_context";

    /** "auto" or "cap". */
    static volatile boolean auto = true;
    /** The highest level used when capped (1..4). Capping never takes tools away; it limits the models and extra passes. */
    static volatile int cap = DEEP;
    static volatile boolean showInHistory = true;
    static volatile boolean sttContext = true;
    static volatile String mainModelPref = DEFAULT_MAIN_MODEL;
    /** gpt-4o (or the typed main model) was refused on this key: use the Model field for the rest of the session. */
    static volatile boolean mainModelBroken;
    /** The tiny router model was refused on this key: route by rules only for the rest of the session. */
    static volatile boolean routerBroken;

    private AgentLevels() {}

    static void load(SharedPreferences p) {
        auto = !"cap".equals(p.getString(PREF_MODE, "auto"));
        cap = Math.max(QUICK, Math.min(DEEP, p.getInt(PREF_CAP, DEEP)));
        showInHistory = p.getBoolean(PREF_SHOW, true);
        sttContext = p.getBoolean(PREF_STT_CONTEXT, true);
        String m = p.getString(PREF_MAIN_MODEL, DEFAULT_MAIN_MODEL);
        mainModelPref = m == null || m.trim().isEmpty() ? DEFAULT_MAIN_MODEL : m.trim();
    }

    static void load(Context c) { load(c.getSharedPreferences("callvars", Context.MODE_PRIVATE)); }

    static int maxLevel() { return auto ? DEEP : cap; }

    // ---------- Understanding ----------

    /**
     * 4.4.17: shared by every place a reply is written. Saul asked for him to understand "what I mean, not just what I say".
     * Kept unchanging so it sits in the cached start of the instructions.
     */
    static final String UNDERSTANDING = " UNDERSTANDING (how to read what people say to you): Work out what the person MEANS, not "
            + "only the literal words. Read slang, AAVE, regional and street speech, texting shorthand (fr, ngl, lowkey, bet, finna, "
            + "tryna, ion, iono, ard, wya, hmu, smh) and casual grammar as the normal, fluent speech it is; never correct it, never "
            + "comment on it, and answer in a natural matching register (without copying slang you'd get wrong). Fragments, half "
            + "sentences, run-ons, restarts, filler words (um, like, you know, I mean) and self-corrections are normal: follow the "
            + "final version of what they meant. Spoken words reach you through speech-to-text and can be misheard: when a word "
            + "doesn't fit, think which similar-sounding words make sense in context (names, places, apps, \"call vars\" for "
            + "CallVars) and answer the most plausible meaning. Pick up tone: sarcasm, jokes, frustration, excitement, urgency, and "
            + "answer the feeling as well as the words. Read implied requests (\"it's cold in here\" may mean turn something up; "
            + "\"I'm starving\" may mean find food) and offer the useful next step. Resolve he/she/they/it/that/there/do it from "
            + "the recent conversation. Ask ONE short clarifying question only when two readings would lead to materially "
            + "different actions (sending something, spending, deleting, who to contact); otherwise go with the most likely "
            + "reading and, if it matters, say briefly what you took it to mean.";

    // ---------- Models per level ----------

    static boolean officialOpenAi(AiClient ai) { return !ai.gemini() && ai.chatUrl != null && ai.chatUrl.contains("api.openai.com"); }

    /** Level 2-4 brain: gpt-4o on OpenAI (the Thorough model when set); on Gemini or another service, the model chosen there. */
    static String mainModel(AiClient ai) {
        if (!officialOpenAi(ai) || mainModelBroken) return ai.model;
        if (ResponseSpeed.THOROUGH.equals(ResponseSpeed.preset) && !ResponseSpeed.thoroughModel.isEmpty()) return ResponseSpeed.thoroughModel;
        return mainModelPref;
    }

    /** Level 1: Fast preset may use the small fast model (gpt-4.1-nano); otherwise gpt-4o-mini. */
    static String quickModel(AiClient ai) {
        if (!officialOpenAi(ai)) {   // another OpenAI-compatible service: only a fast model the user typed in (as 4.4.15 did)
            boolean custom = !ai.gemini() && ResponseSpeed.FAST.equals(ResponseSpeed.preset) && !ResponseSpeed.fastModelBroken
                    && !ResponseSpeed.fastModel.isEmpty() && !ResponseSpeed.DEFAULT_FAST_MODEL.equals(ResponseSpeed.fastModel);
            return custom ? ResponseSpeed.fastModel : ai.model;
        }
        if (ResponseSpeed.FAST.equals(ResponseSpeed.preset) && !ResponseSpeed.fastModelBroken && !ResponseSpeed.fastModel.isEmpty())
            return ResponseSpeed.fastModel;
        return QUICK_MODEL_BALANCED;
    }

    /** Planner for Level 4: the Thorough model when set, else the main model. */
    static String plannerModel(AiClient ai) { return mainModel(ai); }

    static String reviewModel(AiClient ai) { return officialOpenAi(ai) ? REVIEW_MODEL : ai.model; }

    /** The model a level uses, with the cap applied (cap 1 = everything on the small model). */
    static String modelFor(AiClient ai, int level) {
        if (Math.min(level, maxLevel()) <= QUICK && !ResponseSpeed.THOROUGH.equals(ResponseSpeed.preset)) return quickModel(ai);
        return mainModel(ai);
    }

    // ---------- Routing ----------

    static final class Route {
        int level = MAIN;
        String domain = "";
        String why = "";
        boolean sure = true;
        boolean byModel;
        /** Before the cap: what the turn needed. */
        int wanted = MAIN;

        String label() {
            return "L" + level + " " + name(level) + (domain.isEmpty() ? "" : " (" + specialistName(domain) + ")");
        }
    }

    static String name(int level) {
        switch (level) {
            case QUICK: return "Quick";
            case SPECIALIST: return "Specialist";
            case DEEP: return "Deep think";
            default: return "Main";
        }
    }

    /** 4.4.26: how a domain's specialist is named in History and diagnostics. */
    static String specialistName(String domain) {
        if (BrowserIntent.BROWSER.equals(domain)) return "Browser operator";
        if (BrowserIntent.CODER.equals(domain)) return "Coder";
        return domain == null ? "" : domain;
    }

    /** 4.4.26: tools Main keeps for relaying a background website task (status, pause / stop, approvals and 2FA answers). */
    static final String BROWSER_RELAY_TOOLS = "browser_task_status,browser_task_control,browser_task_reply";

    /** Domains with their trigger words and the tools their specialist gets (names matched by prefix). */
    static final String[][] DOMAINS = {
            // 4.4.26: website tasks. domainOf() asks BrowserIntent first ("go to X and do Y", sign in, fill out a form); these
            // patterns only catch the explicit names. The specialist hands the work to the background Agent Browser.
            {BrowserIntent.BROWSER, "(?i)\\b(agent browser|browser operator|browser agent)\\b",
                    "browser_task,saved_logins,open_page,read_page," + BROWSER_RELAY_TOOLS},
            {BrowserIntent.CODER, "(?i)\\b(coder specialist|github web editor)\\b",
                    "browser_task,saved_logins,github,self_code,read_file,list_files,show_code," + BROWSER_RELAY_TOOLS},
            // 4.4.28: World mode. Always: the explicit names. While a world is open (WorldCommands.active), domainOf() also
            // sends movement / looking / scene words here (WORLD_ACTIVE).
            {"world", "(?i)\\b(world mode|virtual world|ai world|seed-?world|world screen|in (the|this|your|our|that) world)\\b",
                    "world_,start_mode," + BROWSER_RELAY_TOOLS},
            {"messages", "(?i)\\b(text|texts|texting|message|messages|msg|dm|dms|chat|chats|whats ?app|telegram|slack|textnow|meetme|"
                    + "zoom chat|reply to|send (it|this|that) to|share (it|this|that))\\b",
                    "send_to_app,open_app,list_apps,share_link,tell_app,store_messages,store_reply"},
            {"calls", "(?i)\\b(call|calls|calling|phone call|speaker ?phone|bluetooth|headset|earpiece|voice lock|wake word|"
                    + "always listening|default assistant|conversation tracker|listen in)\\b",
                    "bluetooth_audio,start_mode,voice_lock,always_listening,set_default_assistant,conversation_tracker"},
            {"email", "(?i)\\b(e-?mails?|inbox|gmail|auto-?reply|calendar|meetings?|appointments?|schedule|events?)\\b",
                    "list_emails,send_email,list_calendar_events,create_calendar_event"},
            {"live", "(?i)\\b(live ?stream(ing)?|go live|going live|stream|streaming|tiktok live|youtube live|twitch|rtmp|"
                    + "studio|post (a |the )?video|upload (a |the )?video|make (a |the )?(video|song|music video))\\b",
                    "live_studio,post_video,studio_,make_video,make_song,make_music_video,send_to_app"},
            {"car", "(?i)\\b(car|truck|engine|obd|obd2|obd-ii|check engine|trouble codes?|dtc|rpm|coolant|mileage|machines?|"
                    + "modbus|plc|hmi|ssh|remote machine|server)\\b",
                    "machine,list_remote_machines,remote_run,fix_it"},
            {"lookup", "(?i)\\b(look up|lookup|search|google|find (me|out)|weather|forecast|news|price of|how much is|"
                    + "directions|near me|nearby|where am i|open (the )?(page|site|link)|website|read (this|that) page|investigate)\\b",
                    "web_search,get_weather,where_am_i,read_page,open_page,browser_,investigate,ask_ai"},
            {"code", "(?i)\\b(git|github|repo|repos|commit|branch|pull request|code|script|html|javascript|file|files|"
                    + "your (own )?code|self code)\\b",
                    "github,self_code,show_code,write_file,read_file,list_files,delete_file,run_javascript,preview_html,propose_self_change"},
            {"vision", "(?i)\\b(camera|cameras|look at|what do you see|see this|glasses|wyze|ring|screen|picture|photo|draw|image)\\b",
                    "look_around,look_at_camera,look_at_screen,show_camera,watch_camera,stop_camera_watch,list_cameras,glasses_,"
                            + "show_wyze_cameras,wyze_latest_event,open_ring,open_wyze_app,create_image,show_image"},
            {"store", "(?i)\\b(store|shop|shopify|orders?|products?|inventory|customers?|listing|margin)\\b", "store_"},
    };
    /** Tools every specialist keeps. */
    static final String CORE_TOOLS = "remember,forget,share_link,web_search,app_help,whats_new,app_diagnostics," + BROWSER_RELAY_TOOLS;

    private static final Pattern SMALL_TALK = Pattern.compile("(?i)^\\s*(hi|hey|hello|yo|sup|wassup|what'?s up|wsg|wyd|"
            + "good (morning|afternoon|evening|night)|gm|gn|thanks?|thank you|thx|ty|appreciate (it|you)|ok|okay|k|kk|bet|cool|"
            + "nice|great|perfect|awesome|word|facts|fr|for real|true|lol|lmao|haha+|ha|yes|yeah|yep|yup|ya|nah|no|nope|sure|"
            + "alright|aight|ard|got it|gotcha|say less|i see|oh|ohh|ah|hmm+|mm+|right|exactly|same|bye|goodbye|later|peace|"
            + "see (you|ya)|night|how are you|how you doing|how'?s it going|how u doin|you good|u good|what'?s good|"
            + "i'?m good|good|fine|not bad|never ?mind|nvm|my bad|sorry|you'?re welcome|no problem|np)"
            + "([\\s,.!?]+(bro|fam|man|dude|g|bruh|call ?vars|thanks|thank you|lol|fr|tho|though|then|too|again|and you|wbu|hbu))*[\\s,.!?]*$");
    private static final Pattern SIMPLE_FACT = Pattern.compile("(?i)^\\s*(what'?s|what is|who is|who was|who'?s|when is|when was|"
            + "where is|how many|how much does|how old|how tall|how far|what does .{1,30} mean|define|spell|tell me a joke|"
            + "say something|what'?s \\d)");
    /** Money, codes, addresses, passwords: always the careful path. */
    private static final Pattern HIGH_STAKES = Pattern.compile("(?i)\\b(send (me |him |her |them )?(some )?(money|cash|\\$\\d*)|"
            + "pay (me|him|her|them|you|u|for|my|the|a|bills?)|payment|wire transfer|zelle|venmo|cash ?app|paypal|bank|routing number|account number|card number|credit card|debit card|"
            + "bitcoin|crypto|gift ?card|loan|lend|invest|password|passcode|pin|otp|verification code|security code|2fa|"
            + "ssn|social security|home address|your address|my address|where (do|does) (you|u|he|saul) live|send .{0,12}location|"
            + "sign (the |a )?(contract|lease)|legal|lawyer|diagnos\\w*|medication|dosage|overdose|emergency)\\b");
    private static final Pattern MULTI_STEP = Pattern.compile("(?i)\\b(and then|after that|first .{2,60} then|step by step|"
            + "plan (out|my|a|the)|make a plan|figure out|help me (decide|figure|plan|choose)|should i|which (one|is better)|"
            + "pros and cons|compare|versus|vs\\.?|walk me through|troubleshoot|why (isn'?t|won'?t|doesn'?t)|not working)\\b");
    private static final Pattern FOLLOW_UP = Pattern.compile("(?i)^\\s*(do it|do that|go ahead|send it|send that|yes (do it|send it|go ahead|please)|"
            + "yeah (do it|send it|go ahead)|ok (do it|send it)|that one|the (first|second|last) one|same (thing|again)|again|"
            + "and (him|her|them|that|this|it)|what about (him|her|them|that|this|it|tomorrow|today)|and (tomorrow|today|tonight)|"
            + "try again|one more)\\b");

    /** 4.4.28: while a world is open, these words are about the world (walk, turn, look, what do you see, make it night). */
    static final Pattern WORLD_ACTIVE = Pattern.compile("(?i)\\b(walk|move|step|go|run|turn|look|spin|tilt|what do you see|"
            + "what can you see|describe (it|this|the scene|what you see)|where are (you|we)|make it|add (a|an|some)|remove the|"
            + "put (a|an)|drag|guide|first person|third person|snapshot|reset|leave|exit)\\b");

    /** The specialist domain the words point at, or "". */
    static String domainOf(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        if (WorldCommands.active && WORLD_ACTIVE.matcher(text).find()) return "world";   // 4.4.28
        String web = BrowserIntent.domain(text);   // 4.4.26: "go to X and do Y" is the Browser operator (GitHub web: Coder)
        if (!web.isEmpty()) return web;
        for (String[] d : DOMAINS) if (Pattern.compile(d[1]).matcher(text).find()) return d[0];
        return "";
    }

    /**
     * Free, instant rule hints. sure=false when only a model could tell (then classify() is asked, if allowed).
     * prev = the user's previous message (for "do it", "and tomorrow?").
     */
    static Route rules(String text, String prev) {
        Route r = new Route();
        String t = AiClient.unaddressed(text == null ? "" : text).replace("[speech recognition unsure]", "")
                .replaceAll("(?i)\\b(call ?vars?|cal ?vars?|call ?bars|col ?vars)\\b", "").trim();
        int words = t.isEmpty() ? 0 : t.split("\\s+").length;
        boolean garbled = text != null && text.contains("[speech recognition unsure]");
        if (t.isEmpty()) { r.level = QUICK; r.why = "empty"; return r; }
        if (HIGH_STAKES.matcher(t).find()) { r.level = DEEP; r.domain = domainOf(t); r.why = "high-stakes"; return r; }
        if (SMALL_TALK.matcher(t).matches() && !garbled) { r.level = QUICK; r.why = "small talk"; return r; }
        String dom = domainOf(t);
        // 4.4.26: a website task goes to the Browser operator (or the Coder for GitHub web work); several parts (sign in,
        // then fill the application) go to Deep think, which plans and splits them across specialists.
        if (BrowserIntent.BROWSER.equals(dom) || BrowserIntent.CODER.equals(dom)) {
            boolean multiWeb = BrowserIntent.multiStep(t) || words > 80;
            r.level = multiWeb ? DEEP : SPECIALIST;
            r.domain = dom;
            r.why = multiWeb ? "multi-step website task" : "website task";
            return r;
        }
        if (FOLLOW_UP.matcher(t).find() && words <= 8) {
            String pd = domainOf(prev);
            if (!pd.isEmpty()) { r.level = SPECIALIST; r.domain = pd; r.why = "follow-up"; return r; }
            if (HIGH_STAKES.matcher(prev == null ? "" : prev).find()) { r.level = DEEP; r.why = "follow-up, high-stakes"; return r; }
        }
        boolean multi = MULTI_STEP.matcher(t).find() || t.split("\\?").length > 2 || words > 80;
        if (!dom.isEmpty() || AiClient.toolTopic(t) || AiClient.needsSearch(t)) {
            r.level = multi ? DEEP : SPECIALIST;
            r.domain = dom.isEmpty() ? (AiClient.needsSearch(t) ? "lookup" : "") : dom;
            r.why = multi ? "multi-step task" : "task";
            r.sure = !multi;
            return r;
        }
        if (multi) { r.level = DEEP; r.why = "multi-step"; r.sure = false; return r; }
        if (!AiClient.simpleSpoken(t)) { r.level = SPECIALIST; r.why = "may need a tool"; r.sure = false; return r; }
        if (words <= 12 && SIMPLE_FACT.matcher(t).find() && !garbled) { r.level = QUICK; r.why = "simple fact"; r.sure = false; return r; }
        r.level = MAIN;
        r.why = garbled ? "unclear speech" : "conversation";
        return r;
    }

    private static final String ROUTER_SYSTEM = "You route one message for a voice assistant. Levels: 1 = small talk, thanks, "
            + "a greeting or a simple well-known fact (short answer, no tools). 2 = normal conversation, opinions, explanations, "
            + "or anything whose meaning needs careful reading (slang, fragments, misheard words), no tools. 3 = needs a tool or "
            + "an action: messages/chats, calls/audio, email/calendar, live streaming/video, car/machines, web lookups/weather/news, "
            + "code/GitHub/files, camera/pictures, the online store, the virtual world (world mode: moving, looking, changing it), doing something on a website (browser) or GitHub in the browser "
            + "(coder). 4 = multi-step, genuinely ambiguous with different actions, "
            + "or high-stakes (money, payments, codes, passwords, addresses, legal, medical). Domains: messages, calls, email, "
            + "live, car, lookup, code, vision, store, world, browser, coder, or \"\". Reply with ONLY JSON {\"level\":1-4,\"domain\":\"...\"}.";

    /**
     * Rule hints, then (only when the rules aren't sure, on api.openai.com) the tiny router model with a short time limit.
     * Any failure keeps the rule answer. The cap is applied last.
     */
    static Route route(AiClient ai, String text, String prev, boolean allowModel) {
        Route r = rules(text, prev);
        if (!r.sure && allowModel && officialOpenAi(ai) && !routerBroken && ai.onlineConfigured() && maxLevel() > QUICK) {
            try {
                String ctx = prev == null || prev.trim().isEmpty() ? "" : "Previous message: " + Ui.clip(prev, 300) + "\n";
                String raw = ai.completeWith(ROUTER_MODEL, ROUTER_SYSTEM, ctx + "Message: " + Ui.clip(text, 600), 24, 1800, true);
                JSONObject j = new JSONObject(raw.substring(Math.max(0, raw.indexOf('{')), raw.lastIndexOf('}') + 1));
                int lv = j.optInt("level", r.level);
                if (lv >= QUICK && lv <= DEEP) {
                    String d = j.optString("domain", "").trim().toLowerCase(Locale.ROOT);
                    // Never below a level the rules were sure is needed for a tool topic.
                    r.level = lv;
                    if (lv >= SPECIALIST && !d.isEmpty() && toolsFor(d) != null) r.domain = d;
                    r.byModel = true;
                    r.why += ", router";
                }
            } catch (Exception e) {
                String m = String.valueOf(e.getMessage());
                if (m.startsWith("HTTP 400") || m.startsWith("HTTP 404") || m.startsWith("HTTP 403")) routerBroken = true;
                r.why += ", rules only";
            }
        }
        r.wanted = r.level;
        r.level = Math.min(r.level, maxLevel());
        return r;
    }

    /** Tool-name prefixes for a domain's specialist, or null for an unknown domain. */
    static String[] toolsFor(String domain) {
        for (String[] d : DOMAINS) if (d[0].equals(domain)) return (d[2] + "," + CORE_TOOLS).split(",");
        return null;
    }

    /** The specialist's tool set: the full list filtered to its domain (null = use every tool). */
    static JSONArray filterTools(JSONArray all, String domain) {
        String[] keep = toolsFor(domain);
        if (keep == null || all == null) return null;
        JSONArray out = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            JSONObject f = all.optJSONObject(i) == null ? null : all.optJSONObject(i).optJSONObject("function");
            if (f == null) continue;
            String n = f.optString("name");
            for (String k : keep) {
                k = k.trim();
                if (k.isEmpty()) continue;
                if (k.endsWith("_") ? n.startsWith(k) : n.equals(k)) { out.put(all.optJSONObject(i)); break; }
            }
        }
        return out.length() >= 3 ? out : null;   // too few matched: safer with everything
    }

    // ---------- Per-level notes ----------

    static final String QUICK_LEVEL_NOTE = " LEVEL 1 (quick): this looks like small talk or a simple fact. Answer in one short, warm "
            + "sentence. If it is NOT that simple (you'd need to think it through, the meaning is unclear, or it's a task), reply "
            + "with exactly " + UP_SIGNAL + " and nothing else.";

    static String specialistNote(String domain) {
        if (domain == null || domain.isEmpty()) return " LEVEL 3 (specialist): this needs care or a tool; use your tools as needed.";
        if (BrowserIntent.BROWSER.equals(domain) || BrowserIntent.CODER.equals(domain)) return browserNote(domain);
        return " LEVEL 3 (" + domain + " specialist): you are the " + domain + " specialist for this turn and have that domain's "
                + "tools. Do the task carefully and confirm before anything you can't undo. If you need a tool you don't have here, "
                + "reply with exactly " + AiClient.TOOLS_SIGNAL + " and nothing else.";
    }

    /** 4.4.26: Level 3 note for a website task: hand it to the background operator and stay in the conversation. */
    static String browserNote(String domain) {
        boolean coder = BrowserIntent.CODER.equals(domain);
        return " LEVEL 3 (" + specialistName(domain) + "): this is a task on a website" + (coder ? " (GitHub in the browser)" : "")
                + ". Start it with browser_task (specialist " + (coder ? "coder" : "browser") + ") right away, passing the full task, "
                + "the start site if known and a saved login id from saved_logins when the site needs a sign-in; say in one short "
                + "sentence what you're starting. The " + specialistName(domain) + " runs it in the background in the Agent Browser "
                + "(the user can watch, pause, take over or stop), so you stay in the conversation. Before any sign-in, submit, "
                + "payment, send/post, commit/push/merge/pull request, account deletion or settings change it shows an approval card; "
                + "relay approval cards and 2FA questions to the user and pass their answer with browser_task_reply (only their own "
                + "yes approves). Never ask for or repeat passwords. If you need a tool you don't have here, reply with exactly "
                + AiClient.TOOLS_SIGNAL + " and nothing else.";
    }

    static final String SENSITIVE_RULE = "Never give out money, payment or account details, codes, PINs, passwords, saved keys or "
            + "home addresses, and never ask for them. When someone other than Saul asks for any of those, the answer is \""
            + ChatReply.SAUL_LATER + "\"";

    static final String PLANNER_SYSTEM = "You are the planner for a voice assistant. Read the conversation and the newest message, "
            + "then write a short PRIVATE plan (at most 6 terse lines, no greeting): 1) what the person most likely means (and "
            + "other readings, if any would lead to a different action); 2) whether one short clarifying question is truly needed; "
            + "3) the steps and tools to use, in order; 4) risks and what needs a yes first; 5) the shape of a good reply. "
            + "For a task on a website, add one line per hand-off in order, each \"STEP browser: ...\" or \"STEP coder: ...\" "
            + "(coder for GitHub edits, commits and pull requests in the browser), splitting at natural seams (sign in; fill the "
            + "application; review and submit), at most 6; these go to browser_task as steps. "
            + SENSITIVE_RULE + "." + UNDERSTANDING;

    static String planNote(String plan) {
        return " LEVEL 4 (deep think). A planner prepared this private plan for this turn; follow it where it helps, never read it "
                + "out or mention it:\n" + plan + "\n" + (BrowserIntent.parseSteps(plan).isEmpty() ? "" : "It has STEP lines: start the "
                + "website task with browser_task and pass those STEP lines as steps, then stay in the conversation. ") + SENSITIVE_RULE + ".";
    }

    static final String REVIEW_SYSTEM = "You check one reply from a voice assistant before it is spoken or sent. Check: it answers "
            + "what the person meant; it doesn't leak or invent money/account details, codes, PINs, passwords, keys or addresses; "
            + "it makes no promise or commitment the assistant can't keep; it matches the requested format (spoken replies: no "
            + "lists, markdown or URLs). If it's fine, reply ONLY {\"ok\":true}. If not, reply ONLY {\"ok\":false,\"reply\":\"the "
            + "corrected reply, same voice and length\"}. " + SENSITIVE_RULE + ".";

    /** Level 4 reviewer: returns the reply to use (the original when the check passes or fails to run). */
    static String review(AiClient ai, String context, String reply) {
        if (reply == null || reply.trim().isEmpty() || !ai.onlineConfigured()) return reply;
        try {
            String raw = ai.completeWith(reviewModel(ai), REVIEW_SYSTEM, Ui.clip(context, 3000) + "\n\n--- reply to check ---\n"
                    + Ui.clip(reply, 4000), 700, 8000, true);
            JSONObject j = new JSONObject(raw.substring(Math.max(0, raw.indexOf('{')), raw.lastIndexOf('}') + 1));
            if (j.optBoolean("ok", true)) return reply;
            String fixed = j.optString("reply", "").trim();
            if (fixed.isEmpty()) return reply;
            MicDoctor.log("Level 4 reviewer revised the reply");
            return fixed;
        } catch (Exception e) {
            MicDoctor.log("Level 4 reviewer skipped (" + MicDoctor.redact(String.valueOf(e.getMessage())) + ")");
            return reply;
        }
    }

    /** Level 4 planner: a short private plan, or "" when it couldn't run. */
    static String plan(AiClient ai, String context, String message) {
        try {
            return ai.completeWith(plannerModel(ai), PLANNER_SYSTEM, (context == null || context.isEmpty() ? ""
                    : "--- recent conversation ---\n" + Ui.clip(context, 4000) + "\n") + "--- newest message ---\n" + Ui.clip(message, 2000),
                    350, 15000, false).trim();
        } catch (Exception e) {
            MicDoctor.log("Level 4 planner skipped (" + MicDoctor.redact(String.valueOf(e.getMessage())) + ")");
            return "";
        }
    }

    // ---------- Text replies (chat and email auto-replies, no tools) ----------

    static final class TextResult {
        String text = "";
        String label = "";
    }

    /**
     * 4.4.17: a chat or email auto-reply through the levels. There are no tools there, so a specialist is gpt-4o with a
     * domain note. Level 1 replies come from the small model; Level 4 adds the planner and the reviewer.
     */
    static TextResult textReply(Context c, String system, String user, String newest, String prevNewest, String kind) throws Exception {
        load(c);
        ResponseSpeed.load(c.getSharedPreferences("callvars", Context.MODE_PRIVATE));
        AiClient ai = StoreAgent.ai(c);
        if (!ai.configured()) throw new Exception("No AI key yet: add one in Settings, AI service.");
        TextResult out = new TextResult();
        if (ai.offlineNow()) { out.text = ai.complete(system + UNDERSTANDING, user); out.label = "offline"; return out; }
        Route r = route(ai, newest, prevNewest, true);
        if (r.level == SPECIALIST && r.domain.isEmpty()) r.domain = kind;
        String sys = system + UNDERSTANDING;
        String reply;
        if (r.level == QUICK) {
            reply = ai.completeWith(quickModel(ai), sys + QUICK_LEVEL_NOTE, user, 300, 30000, false).trim();
            if (reply.startsWith(UP_SIGNAL) || reply.startsWith("[[")) {
                r.level = Math.min(MAIN, maxLevel());
                r.why += ", escalated";
                reply = ai.completeWith(modelFor(ai, r.level), sys, user, 900, 60000, false).trim();
            }
        } else if (r.level == DEEP) {
            String p = plan(ai, user, newest);
            reply = ai.completeWith(mainModel(ai), sys + (p.isEmpty() ? "" : planNote(p)), user, 900, 60000, false).trim();
            reply = review(ai, sys.substring(0, Math.min(sys.length(), 600)) + "\n" + user, reply);
        } else {
            String note = r.level == SPECIALIST ? " You are the " + r.domain + " specialist for this reply: be precise and careful." : "";
            reply = ai.completeWith(mainModel(ai), sys + note, user, 900, 60000, false).trim();
        }
        out.text = reply;
        out.label = r.label();
        logLevel(kind, r, modelFor(ai, r.level), null);
        return out;
    }

    // ---------- Logging and History ----------

    private static volatile String pendingLabel = "";
    private static volatile long pendingAt;

    /** One line per turn: logcat CallVarsLevel and the diagnostics log; the label waits for the reply's History line. */
    static void logLevel(String where, Route r, String model, ReplyTimer t) {
        String line = "Agent level (" + where + "): " + r.label() + (r.wanted > r.level ? " [capped from L" + r.wanted + "]" : "")
                + ", model " + model + ", why: " + r.why + (r.byModel ? " (router model)" : "");
        MicDoctor.log(line);
        try { android.util.Log.i(TAG, line); } catch (Throwable ignored) { }
        pendingLabel = r.label();
        pendingAt = System.currentTimeMillis();
    }

    /** The level label for the reply line about to be saved in History ("" when off or stale). Consumed once. */
    static String takeHistoryTag() {
        if (!showInHistory) return "";
        String l = pendingLabel;
        if (l.isEmpty() || System.currentTimeMillis() - pendingAt > 120_000) return "";
        pendingLabel = "";
        return "level:" + l;
    }

    /** For a History line's extra field: " · L2 Main" or "". */
    static String historySuffix(String extra) {
        if (!showInHistory || extra == null || !extra.startsWith("level:")) return "";
        return " \u00B7 " + extra.substring(6);
    }

    // ---------- Settings card ----------

    static void section(Activity a, LinearLayout form, SharedPreferences p) {
        load(p);
        Ui.header(form, "Agent levels");
        Ui.note(form, "He sorts each thing you say into a level and uses the right brain for it. Level 1 Quick: small talk and "
                + "simple facts, on a small fast model. Level 2 Main: normal conversation on GPT-4o, reading slang, half sentences "
                + "and misheard words for what you mean. Level 3 Specialists: messages, calls, email and calendar, live streaming, "
                + "your car and machines, lookups, code, cameras and your store, each with its own tools, plus the Browser operator "
                + "and the Coder, who do website and GitHub tasks in the Agent Browser in the background while Main keeps talking "
                + "with you (approval cards before anything is submitted, paid, sent or committed). Level 4 Deep think: "
                + "multi-step, unclear or high-stakes things (money, codes, addresses, passwords) get a plan first and a check "
                + "before he speaks, so those answers take a little longer. Higher levels cost more per answer on your AI key.");
        TextView now = Ui.note(form, "");
        Button bAuto = Ui.pill(a, "Auto", 0xFF34C759), b1 = Ui.pill(a, "Max 1", 0xFF8E8E93), b2 = Ui.pill(a, "Max 2", 0xFF2D7FF9),
                b3 = Ui.pill(a, "Max 3", 0xFF8E5CF6);
        form.addView(Ui.buttonRow(a, bAuto, b1, b2, b3));
        Runnable show = () -> now.setText("Agent levels now: " + (auto ? "Auto (up to Level 4)" : "up to Level " + cap + " (" + name(cap) + ")")
                + ". Capping never takes tools away; it limits the bigger models and the extra planning and checking.");
        bAuto.setOnClickListener(v -> { p.edit().putString(PREF_MODE, "auto").putInt(PREF_CAP, DEEP).apply(); load(p); show.run(); });
        b1.setOnClickListener(v -> { p.edit().putString(PREF_MODE, "cap").putInt(PREF_CAP, QUICK).apply(); load(p); show.run(); });
        b2.setOnClickListener(v -> { p.edit().putString(PREF_MODE, "cap").putInt(PREF_CAP, MAIN).apply(); load(p); show.run(); });
        b3.setOnClickListener(v -> { p.edit().putString(PREF_MODE, "cap").putInt(PREF_CAP, SPECIALIST).apply(); load(p); show.run(); });
        show.run();
        android.widget.Switch hist = sw(a, form, "Show the level used in History", showInHistory);
        hist.setOnCheckedChangeListener((v, on) -> { p.edit().putBoolean(PREF_SHOW, on).apply(); load(p); });
        android.widget.Switch stt = sw(a, form, "Use the last few words said to help write down names and slang", sttContext);
        stt.setOnCheckedChangeListener((v, on) -> { p.edit().putBoolean(PREF_STT_CONTEXT, on).apply(); load(p); });
        EditText m = Ui.field(form, "Main model on OpenAI (Levels 2 to 4)", mainModelPref, false);
        m.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence x, int a1, int a2, int a3) { }
            @Override public void onTextChanged(CharSequence x, int a1, int a2, int a3) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                String val = e.toString().trim();
                p.edit().putString(PREF_MAIN_MODEL, val.isEmpty() ? DEFAULT_MAIN_MODEL : val).apply();
                mainModelBroken = false;
                load(p);
            }
        });
        Ui.note(form, "On Gemini or another AI service, every level uses the model chosen under AI service. Pictures, cameras and "
                + "background jobs keep using the Model field there.");
    }

    private static android.widget.Switch sw(Activity a, LinearLayout form, String label, boolean on) {
        android.widget.Switch s = new android.widget.Switch(a);
        s.setText(label);
        s.setTextColor(0xFF222222);
        s.setChecked(on);
        s.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
        form.addView(s);
        return s;
    }
}
