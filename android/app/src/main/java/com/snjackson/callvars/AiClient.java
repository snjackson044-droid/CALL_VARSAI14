package com.snjackson.callvars;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Chat and speech-to-text with any OpenAI-compatible service (OpenAI, Gemini's OpenAI endpoint), or the 4.3 on-device brain. */
final class AiClient {
    String key = "", chatUrl = "https://api.openai.com/v1/chat/completions", model = "gpt-4o-mini",
           sttModel = "whisper-1";
    /** 4.3: "openai" (any OpenAI-compatible service) or "gemini" (Google's OpenAI-compatible endpoint). */
    String provider = Provider.OPENAI;
    /** 4.3: an OpenAI key kept for OpenAI-only extras (pictures, ChatGPT second opinion) while the brain runs on Gemini. */
    String openaiKey = "";
    /** 4.3: Gemini model used to write down what was said on calls. */
    String geminiSttModel = Provider.GEMINI_STT_DEFAULT;
    /** 4.3: the on-device brain for Offline mode (null until Features sets it). */
    volatile Offline offline;
    /** 4.3.1: the current message was typed in the chat screen (links allowed in the reply) rather than spoken. */
    volatile boolean typedTurn;
    private final List<JSONObject> history = new ArrayList<>();
    private String systemPrompt = "";

    boolean gemini() { return Provider.GEMINI.equals(provider); }

    /** 4.3: true while Offline mode is answering instead of the online AI. */
    boolean offlineNow() { Offline o = offline; return o != null && o.active(); }

    /** An online AI key is set. */
    boolean onlineConfigured() { return key != null && !key.trim().isEmpty(); }

    boolean configured() { return offlineNow() || onlineConfigured(); }

    /** 4.3: natural AI voices only on OpenAI and only online; Gemini and Offline mode speak with the phone voice. */
    boolean naturalVoices() { return !gemini() && !offlineNow() && onlineConfigured(); }

    /** 4.3: whether a call can write down speech itself (online AI, or offline with the Vosk speech model). */
    boolean canTranscribe() { Offline o = offline; return offlineNow() ? o != null && o.canTranscribe() : onlineConfigured(); }

    /** An image part for a chat message. Gemini's endpoint gets no "detail" field. */
    JSONObject imagePart(String dataUrl, String detail) throws Exception {
        JSONObject u = new JSONObject().put("url", dataUrl);
        if (!gemini() && detail != null) u.put("detail", detail);
        return new JSONObject().put("type", "image_url").put("image_url", u);
    }

    /**
     * 4.4.4: added to every spoken turn. The words reach him through speech recognition on a phone (often on the loudspeaker),
     * so they can be slightly wrong; he was taking them literally and saying he didn't understand plain English.
     */
    static final String SPOKEN_NOTE = " The user's words came through speech recognition on a phone, so they may contain "
            + "misheard, missing or oddly spelled words, and the user may have any accent (for example Nigerian, Ghanaian, Kenyan, "
            + "South African, Indian, Caribbean or British English). Work out the most likely meaning from the words and the "
            + "conversation, and answer that. If it ends with a [speech recognition unsure] tag, it may be badly garbled: if it "
            + "still makes sense, answer it; if it really doesn't, ask a short, natural question like \"Sorry, did you mean ...?\" "
            + "or \"Say that again?\". Never tell the user you can't understand them or their English, and never refuse something "
            + "your tools can do because a word looked odd.";

    /**
     * 4.4.4: the app is used worldwide. His replies follow the language the user speaks, and units, money and dates follow
     * the phone's region unless the user says otherwise.
     */
    static String localeNote() {
        java.util.Locale l = java.util.Locale.getDefault();
        String lang = l.getDisplayLanguage(java.util.Locale.ENGLISH), country = l.getDisplayCountry(java.util.Locale.ENGLISH);
        return " Always reply in the language the user is speaking or writing to you (their phone is set to " + lang
                + (country.isEmpty() ? "" : ", region " + country) + "); if they switch or mix languages, follow them. Use the "
                + "units, currency and date format usual in their region unless they ask otherwise, and never assume they're in "
                + "the United States.";
    }

    synchronized void setSystemPrompt(String prompt) {
        systemPrompt = prompt;
    }

    synchronized void reset() { history.clear(); sttContextText = ""; }

    /** 4.0 History: puts a past conversation back (text lines only, newest 40) so he remembers it. who, kind, text. */
    synchronized void restore(List<String[]> lines) {
        history.clear();
        int start = Math.max(0, lines.size() - 40);
        for (int i = start; i < lines.size(); i++) {
            String[] l = lines.get(i);
            if (!"text".equals(l[1]) || l[2] == null || l[2].isEmpty()) continue;
            history.add(msg("You".equals(l[0]) ? "user" : "assistant", ("You".equals(l[0]) || "Agent".equals(l[0]) ? "" : "") + l[2]));
        }
        sttContextText = "";
    }

    Tools tools;
    Brain brain;

    /** A one-off completion with no history or tools. */
    String complete(String system, String user) throws Exception {
        JSONArray messages = new JSONArray().put(msg("system", system)).put(msg("user", user));
        JSONObject body = new JSONObject().put("model", model).put("messages", messages);
        String response = post(chatUrl, "application/json", body.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject m = new JSONObject(response).getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        return m.isNull("content") ? "" : m.optString("content", "");
    }

    /**
     * 4.4.17: a one-off completion on a chosen model with an output limit and a read time limit (the level router, the
     * Level 4 planner and reviewer, chat and email replies). If the service refuses the model name, the Model field's
     * model answers instead. json = ask for a JSON object (OpenAI only).
     */
    String completeWith(String useModel, String system, String user, int maxTokens, int readTimeoutMs, boolean json) throws Exception {
        if (offlineNow()) return complete(system, user);
        String m = useModel == null || useModel.trim().isEmpty() ? model : useModel.trim();
        JSONArray messages = new JSONArray().put(msg("system", system)).put(msg("user", user));
        JSONObject body = new JSONObject().put("model", m).put("messages", messages);
        boolean openai = !gemini() && chatUrl != null && chatUrl.contains("api.openai.com");
        if (openai && maxTokens > 0) body.put("max_completion_tokens", maxTokens);
        else if (gemini() && maxTokens > 0) body.put("max_tokens", Math.max(maxTokens, 1024));   // Gemini counts thinking here
        if (openai && json) body.put("response_format", new JSONObject().put("type", "json_object"));
        if (openai && json) body.put("temperature", 0);
        String response;
        try {
            response = post(chatUrl, "application/json", body.toString().getBytes(StandardCharsets.UTF_8), key, readTimeoutMs);
        } catch (Exception e) {
            String em = String.valueOf(e.getMessage());
            if (m.equals(model) || !(em.startsWith("HTTP 400") || em.startsWith("HTTP 404"))) throw e;
            body.put("model", model);
            body.remove("response_format");
            response = post(chatUrl, "application/json", body.toString().getBytes(StandardCharsets.UTF_8), key, readTimeoutMs);
        }
        JSONObject mm = new JSONObject(response).getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        return mm.isNull("content") ? "" : mm.optString("content", "");
    }

    /**
     * 4.4.26: one chat turn with tools and its own message list (the Agent Browser's Browser operator / Coder loop). Not
     * synchronized and touches no conversation history, so Main keeps talking while a website task runs. If the service
     * refuses the model name, the Model field's model answers instead. Returns the assistant message.
     */
    JSONObject chatOnce(String useModel, JSONArray messages, JSONArray tools, int maxTokens, int readTimeoutMs) throws Exception {
        if (offlineNow()) throw new Exception("Website tasks need the online AI (Offline mode is on).");
        String m = useModel == null || useModel.trim().isEmpty() ? model : useModel.trim();
        JSONObject body = new JSONObject().put("model", m).put("messages", messages);
        if (tools != null && tools.length() > 0) body.put("tools", gemini() ? Provider.geminiSafe(tools) : tools);
        boolean openai = !gemini() && chatUrl != null && chatUrl.contains("api.openai.com");
        if (openai && maxTokens > 0) body.put("max_completion_tokens", maxTokens);
        else if (gemini() && maxTokens > 0) body.put("max_tokens", Math.max(maxTokens, 2048));
        String response;
        try {
            response = post(chatUrl, "application/json", body.toString().getBytes(StandardCharsets.UTF_8), key, readTimeoutMs);
        } catch (Exception e) {
            String em = String.valueOf(e.getMessage());
            if (m.equals(model) || !(em.startsWith("HTTP 400") || em.startsWith("HTTP 404"))) throw e;
            body.put("model", model);
            response = post(chatUrl, "application/json", body.toString().getBytes(StandardCharsets.UTF_8), key, readTimeoutMs);
        }
        return new JSONObject(response).getJSONArray("choices").getJSONObject(0).getJSONObject("message");
    }

    /** Looks at one picture and answers a question about it. */
    String see(String dataUrl, String question) throws Exception {
        JSONArray content = new JSONArray()
                .put(new JSONObject().put("type", "text").put("text", question))
                .put(imagePart(dataUrl, "high"));
        JSONArray messages = new JSONArray()
                .put(msg("system", "Describe what the camera sees plainly and concretely: the place, objects, people (without guessing identity), text you can read, lighting, anything notable. Answer the question if one is asked."))
                .put(new JSONObject().put("role", "user").put("content", content));
        JSONObject body = new JSONObject().put("model", model).put("messages", messages);
        JSONObject m = new JSONObject(post(chatUrl, "application/json", body.toString().getBytes(StandardCharsets.UTF_8)))
                .getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        return m.isNull("content") ? "" : m.optString("content", "");
    }

    /** Looks at one picture with its own instructions (screen sharing, hazard alerts, game coach). */
    String vision(String system, String dataUrl, String question, String detail) throws Exception {
        JSONArray content = new JSONArray()
                .put(new JSONObject().put("type", "text").put("text", question))
                .put(imagePart(dataUrl, detail));
        JSONArray messages = new JSONArray().put(msg("system", system))
                .put(new JSONObject().put("role", "user").put("content", content));
        JSONObject body = new JSONObject().put("model", model).put("messages", messages);
        JSONObject m = new JSONObject(post(chatUrl, "application/json", body.toString().getBytes(StandardCharsets.UTF_8)))
                .getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        return m.isNull("content") ? "" : m.optString("content", "");
    }

    /** 4.3 Fix-It: several pictures (label, item, scanned code) with one set of instructions; no history, no tools. */
    String visionMulti(String system, List<String> dataUrls, String question, String detail) throws Exception {
        JSONArray content = new JSONArray().put(new JSONObject().put("type", "text").put("text", question));
        for (String d : dataUrls) content.put(imagePart(d, detail));
        JSONArray messages = new JSONArray().put(msg("system", system))
                .put(new JSONObject().put("role", "user").put("content", content));
        JSONObject body = new JSONObject().put("model", model).put("messages", messages);
        JSONObject m = new JSONObject(post(chatUrl, "application/json", body.toString().getBytes(StandardCharsets.UTF_8)))
                .getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        return m.isNull("content") ? "" : m.optString("content", "");
    }

    /** Asks ChatGPT (OpenAI) directly, with a stronger model, for a second opinion. */
    String askChatGpt(String question) throws Exception {
        JSONArray messages = new JSONArray().put(msg("user", question));
        JSONObject body = new JSONObject().put("model", "gpt-4o").put("messages", messages);
        String url = !gemini() && chatUrl.contains("openai.com") ? chatUrl : "https://api.openai.com/v1/chat/completions";
        String k = gemini() ? openaiKey : key;
        if (k == null || k.trim().isEmpty()) throw new Exception("No OpenAI key is saved, so I can't reach ChatGPT.");
        JSONObject m = new JSONObject(post(url, "application/json", body.toString().getBytes(StandardCharsets.UTF_8), k))
                .getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        return m.isNull("content") ? "" : m.optString("content", "");
    }

    private final List<JSONObject> pendingImages = new ArrayList<>();
    private final StringBuilder pendingText = new StringBuilder();

    /** Attaches a picture (data: URL) to the next message. */
    synchronized void attachImage(String dataUrl) {
        try {
            pendingImages.add(imagePart(dataUrl, "low"));
        } catch (Exception ignored) {
        }
    }

    /** Attaches text (a transcript, a file) to the next message. */
    synchronized void attachText(String text) { pendingText.append(text).append("\n\n"); }

    synchronized boolean hasAttachments() { return !pendingImages.isEmpty() || pendingText.length() > 0; }

    interface ToolNotice { void using(String toolName); }
    ToolNotice notice;
    /**
     * 4.4.15: told (on the asking thread) when a turn is about to take a slow step: a tool round ("tool name") or a web
     * lookup ("search"). The call uses it to say a short "One sec." in his voice right away instead of a long silence.
     */
    volatile java.util.function.Consumer<String> onSlowStep;
    /** 4.4.15: what the last ask() did ("quick, no tools", "tools: get_weather", "search"); for the timing log. */
    volatile String lastPath = "";

    private void slowStep(String what) {
        java.util.function.Consumer<String> s = onSlowStep;
        if (s != null) try { s.accept(what); } catch (Exception ignored) { }
    }

    synchronized String ask(String userText) throws Exception { return ask(userText, null); }

    /**
     * One conversation turn. With onText set (3.9 Response speed), the reply is streamed and each piece of text is handed
     * over as it arrives, so he can start speaking at the first sentence. Falls back to a normal request when the service
     * doesn't stream.
     */
    synchronized String ask(String userText, java.util.function.Consumer<String> onText) throws Exception {
        if (offlineNow()) return askOffline(userText, onText);
        // 4.4.8: "latest / recent / news / research" questions on Gemini are answered with Google Search grounding and sources.
        // Any failure (older key, quota, network) falls through to the normal answer.
        lastPath = "";
        String said0 = quickText != null ? quickText : userText;   // 4.4.15
        quickText = null;
        if (gemini() && onlineConfigured() && pendingImages.isEmpty() && pendingText.length() == 0 && needsSearch(userText)
                && !toolTopic(userText) && !toolTopic(recentUserText())) {   // 4.4.9: grounded turns have no tools
            lastPath = "L3 Specialist (lookup), search";
            lastLevel = "L3 Specialist (lookup)";
            { AgentLevels.Route g = new AgentLevels.Route(); g.level = g.wanted = AgentLevels.SPECIALIST; g.domain = "lookup";
              g.why = "time-sensitive, Google Search"; AgentLevels.logLevel(typedTurn ? "typed" : "spoken", g, model, null); }
            slowStep("search");   // 4.4.15: grounded answers don't stream; he says "One sec." while it looks
            try {
                String grounded = groundedAnswer(userText);
                if (grounded != null && !grounded.trim().isEmpty()) {
                    history.add(msg("user", userText));
                    history.add(msg("assistant", grounded));
                    if (onText != null) onText.accept(grounded);
                    return grounded;
                }
            } catch (Exception e) {
                MicDoctor.log("Google Search grounding unavailable (" + MicDoctor.redact(String.valueOf(e.getMessage())) + "); answering without it");
            }
        }
        int mark = history.size();
        int images = pendingImages.size();
        String fullText = pendingText.length() > 0 ? pendingText + userText : userText;
        // 4.4.17 Agent levels: route this turn (rule hints; the tiny router model only when the rules aren't sure).
        AgentLevels.Route route = AgentLevels.route(this, said0, unaddressed(previousUserTextBefore()), true);
        if ((images > 0 || pendingText.length() > 0) && route.level < AgentLevels.MAIN) {   // pictures and files: never the quick model
            route.level = AgentLevels.MAIN;
            route.why += ", has attachments";
        }
        if (images > 0) {
            JSONArray parts = new JSONArray().put(new JSONObject().put("type", "text").put("text", fullText));
            for (JSONObject img : pendingImages) parts.put(img);
            history.add(new JSONObject().put("role", "user").put("content", parts));
        } else history.add(msg("user", fullText));
        pendingImages.clear();
        pendingText.setLength(0);
        // 4.4.15 quick turn, 4.4.17 by level: Levels 1 and 2 on a spoken turn get no tools attached (smaller request, no tool
        // rounds). If the model finds it needs a tool it answers [[TOOLS]] (Level 3, tools); Level 1 answers [[UP]] when the
        // turn isn't as simple as it looked (Level 2). Typed turns and Reply speed Normal keep every tool, as before.
        boolean gateable = onText != null && !typedTurn && ResponseSpeed.replyFast && images == 0 && fullText.equals(userText);
        int level = route.level;
        boolean quick = gateable && level <= AgentLevels.MAIN;
        // Level 3: the domain specialist gets that domain's tools (plus a few core ones); [[TOOLS]] widens to every tool.
        boolean subset = level == AgentLevels.SPECIALIST && !route.domain.isEmpty() && onText != null && tools != null;
        boolean deepThink = level == AgentLevels.DEEP;
        String plan = "";
        if (deepThink) {
            slowStep("think");   // "One sec." while the planner works
            plan = AgentLevels.plan(this, recentTranscript(12), said0);
        }
        String where = typedTurn ? "typed" : "spoken";
        AgentLevels.logLevel(where, route, AgentLevels.modelFor(this, level), null);
        lastLevel = route.label();
        lastPath = route.label() + (quick ? ", quick, no tools" : "");
        // Level 4 speaks only after the reviewer has checked the reply, so it isn't streamed.
        java.util.function.Consumer<String> emit = deepThink ? null : onText;
        try {
            for (int round = 0; round < 16; round++) {
                JSONArray messages = new JSONArray();
                // 4.4.4: the user's own time zone by name and UTC offset ("WAT" alone is ambiguous abroad).
                java.util.TimeZone tz = java.util.TimeZone.getDefault();
                String now = new java.text.SimpleDateFormat("EEEE, MMMM d, yyyy, h:mm a z", java.util.Locale.US)
                        .format(new java.util.Date()) + " (" + tz.getID() + ", UTC"
                        + new java.text.SimpleDateFormat("XXX", java.util.Locale.US).format(new java.util.Date()) + ")";
                // 4.4.15: the clock line (it changes every minute) and the per-turn notes go LAST, so the long, unchanging
                // start of the instructions is the same on every turn and the AI service can reuse it (prompt caching), which
                // makes its first words come back sooner. 4.4.14 put the time near the top, so nothing after it was reused.
                // 4.4.17: the understanding block sits in that unchanging start; the level notes go at the end.
                messages.put(msg("system", systemPrompt
                        + AgentLevels.UNDERSTANDING
                        + localeNote()
                        + (tools != null ? tools.agencyNote() : "")
                        + (tools != null ? SelfKnowledge.promptSection(tools) + SelfCode.promptSummary(tools.context())
                                + RemoteBrain.promptSection(tools.context()) : "")   // 4.4.9: version, what's new, capabilities, code, brain file
                        + TIME_NOTE
                        + (brain != null ? brain.promptSection() : "")
                        + (typedTurn ? TYPED_NOTE : ResponseSpeed.promptNote() + SPOKEN_STYLE + SPOKEN_NOTE)
                        + (quick ? QUICK_NOTE : "")
                        + (quick && level == AgentLevels.QUICK ? AgentLevels.QUICK_LEVEL_NOTE : "")
                        + (subset ? AgentLevels.specialistNote(route.domain) : "")
                        + (deepThink && !plan.isEmpty() ? AgentLevels.planNote(plan) : "")
                        + " Right now it is " + now + "."));
                int from = Math.max(0, history.size() - 40);
                while (from > 0 && from < history.size() && !"user".equals(history.get(from).optString("role"))) from--;
                for (int i = from; i < history.size(); i++) {
                    JSONObject h = history.get(i);
                    if (quick) {   // 4.4.15: no tools attached, so earlier tool steps go as plain text (or not at all)
                        if ("tool".equals(h.optString("role"))) continue;
                        if (h.has("tool_calls")) {
                            String c = h.isNull("content") ? "" : h.optString("content", "").trim();
                            if (!c.isEmpty()) messages.put(msg("assistant", c));
                            continue;
                        }
                    }
                    messages.put(h);
                }
                boolean deep = typedTurn && deepQuestion(userText);
                String deepModel = deep ? deepModel() : null;
                String useModel = deepModel != null ? deepModel : AgentLevels.modelFor(this, level);
                JSONObject body = new JSONObject().put("model", useModel).put("messages", messages);
                if (tools != null && !quick) {
                    JSONArray all = gemini() ? Provider.geminiSafe(tools.schema()) : tools.schema();
                    JSONArray some = subset ? AgentLevels.filterTools(all, route.domain) : null;
                    if (subset && some == null) subset = false;   // too few matched: every tool, no escape needed
                    body.put("tools", some != null ? some : all);
                }
                addOutputLimit(body, deep);
                JSONObject message;
                if (quick || (subset && emit != null)) {
                    // Hold back the first characters until it's clear the reply isn't a [[TOOLS]] / [[UP]] signal.
                    StringBuilder held = new StringBuilder();
                    boolean[] open = {false};
                    java.util.function.Consumer<String> gate = t -> {
                        if (open[0]) { emit.accept(t); return; }
                        held.append(t);
                        String h = held.toString().trim();
                        if (h.isEmpty() || h.equals("[") || h.startsWith("[[")) return;
                        open[0] = true;
                        emit.accept(held.toString());
                    };
                    try {
                        message = turnWithLimitRetry(body, gate);
                    } catch (Exception e) {
                        if (open[0] || LiveConversation.keyOrNetworkProblem(e)) throw e;
                        String em = String.valueOf(e.getMessage());
                        if ((em.startsWith("HTTP 400") || em.startsWith("HTTP 404")) && !useModel.equals(model)) markModelBroken(useModel);
                        MicDoctor.log("Level " + level + " answer failed (" + MicDoctor.redact(em) + "); asking with every tool");
                        quick = false;
                        subset = false;
                        level = Math.max(level, AgentLevels.SPECIALIST);
                        lastPath = "L" + level + " (escalated after a failed answer)";
                        round--;
                        continue;
                    }
                    String said = message.isNull("content") ? "" : message.optString("content", "").trim();
                    JSONArray tc = message.optJSONArray("tool_calls");
                    boolean hasCalls = tc != null && tc.length() > 0;
                    if (!open[0] && !hasCalls && said.startsWith(AgentLevels.UP_SIGNAL) && quick && level == AgentLevels.QUICK) {
                        level = AgentLevels.MAIN;   // under a cap of 1 it stays on the small model (modelFor applies the cap)
                        MicDoctor.log("Level 1 was unsure; escalating to Level 2");
                        lastPath = "L2 Main (escalated from L1), quick, no tools";
                        round--;
                        continue;
                    }
                    if (!open[0] && !hasCalls && (said.startsWith(TOOLS_SIGNAL) || said.startsWith("[[TOOL") || said.startsWith("[["))) {
                        MicDoctor.log("Level " + level + ": needs " + (subset ? "a tool outside its domain" : "a tool") + "; asking again with every tool");
                        quick = false;
                        subset = false;
                        level = Math.max(level, AgentLevels.SPECIALIST);
                        lastPath = "L3 Specialist (escalated), tools";
                        slowStep("tools");
                        round--;
                        continue;
                    }
                    if (!open[0] && !hasCalls && !held.toString().trim().isEmpty()) emit.accept(held.toString());   // a very short reply
                } else try {
                    message = turnWithLimitRetry(body, emit);
                } catch (Exception e) {
                    String m = String.valueOf(e.getMessage());
                    boolean modelProblem = m.startsWith("HTTP 400") || m.startsWith("HTTP 404")
                            || (deepModel != null && (m.startsWith("HTTP 429") || m.startsWith("HTTP 403")));
                    if (useModel.equals(model) || !modelProblem) throw e;
                    if (deepModel != null) { deepModelFailedAt = System.currentTimeMillis(); MicDoctor.log("Deep model " + deepModel + " unavailable on this key; using " + model); }
                    else markModelBroken(useModel);   // that model name doesn't work here: use the Model field's model
                    body.put("model", model);
                    body.remove("reasoning_effort");
                    message = turnWithLimitRetry(body, emit);
                }
                JSONArray calls = message.optJSONArray("tool_calls");
                if (calls != null && calls.length() > 0 && tools != null) {
                    if (!lastPath.contains("tools")) lastPath = lastPath + ", tools";
                    slowStep("tools");   // 4.4.15: "One sec." while tools run
                    JSONObject keep = new JSONObject().put("role", "assistant").put("tool_calls", calls);
                    keep.put("content", message.isNull("content") ? JSONObject.NULL : message.optString("content"));
                    history.add(keep);
                    for (int i = 0; i < calls.length(); i++) {
                        JSONObject call = calls.getJSONObject(i);
                        if (call.optString("id", "").isEmpty()) call.put("id", "call_" + round + "_" + i);   // 4.3: Gemini may leave ids empty
                        JSONObject f = call.getJSONObject("function");
                        if (notice != null) notice.using(f.optString("name"));
                        String result = tools.run(f.optString("name"), f.optString("arguments", "{}"));
                        history.add(new JSONObject().put("role", "tool").put("tool_call_id", call.getString("id")).put("content", result));
                    }
                    continue;
                }
                String reply = message.isNull("content") ? "" : message.optString("content", "").trim();
                if (reply.isEmpty()) reply = "Done.";
                if (deepThink) {   // 4.4.17 Level 4: a quick reviewer checks it before he speaks
                    reply = AgentLevels.review(this, recentTranscript(6) + "\nNewest message: " + Ui.clip(said0, 1500)
                            + (typedTurn ? "\n(Typed chat: Markdown is fine.)" : "\n(Spoken reply.)"), reply);
                    if (onText != null) onText.accept(reply);
                }
                history.add(msg("assistant", reply));
                // Keep later requests small: the pictures were seen once, a note stays.
                if (images > 0) history.set(mark, msg("user", fullText + " [shared " + images + " picture(s)]"));
                sttContextText = Ui.clip(said0, 120) + " " + Ui.clip(reply, 120);
                return reply;
            }
            String reply = "That took more steps than I expected. Want me to try again?";
            history.add(msg("assistant", reply));
            return reply;
        } catch (Exception e) {
            while (history.size() > mark) history.remove(history.size() - 1);
            throw e;
        }
    }

    /** 4.4.17: the label of the level the last ask() used ("L2 Main"). */
    volatile String lastLevel = "";
    /** 4.4.17: the last exchange, short, for the speech-to-text context hint (read off the asking thread). */
    volatile String sttContextText = "";

    /** 4.4.17: a model name this key refused: the main or fast model falls back to the Model field for the session. */
    private void markModelBroken(String m) {
        if (m == null) return;
        if (m.equals(AgentLevels.mainModelPref) || m.equals(ResponseSpeed.thoroughModel)) {
            AgentLevels.mainModelBroken = true;
            MicDoctor.log("Main model " + m + " unavailable on this key; using " + model);
        } else ResponseSpeed.fastModelBroken = true;
    }

    /** 4.4.17: the user's message before the one being answered, read before this turn is added to the history. */
    private String previousUserTextBefore() {
        for (int i = history.size() - 1; i >= 0; i--) {
            JSONObject h = history.get(i);
            if (!"user".equals(h.optString("role"))) continue;
            String c = h.opt("content") instanceof String ? h.optString("content") : "";
            int room = c.indexOf("\n\n[LIVE ROOM");
            return room >= 0 ? c.substring(0, room) : c;
        }
        return "";
    }

    /** 4.4.17: the last n text lines of the conversation ("User: ..." / "Assistant: ..."), for the planner and reviewer. */
    private String recentTranscript(int n) {
        StringBuilder sb = new StringBuilder();
        int found = 0;
        java.util.List<String> lines = new ArrayList<>();
        for (int i = history.size() - 1; i >= 0 && found < n; i--) {
            JSONObject h = history.get(i);
            String role = h.optString("role");
            Object c = h.opt("content");
            if (!("user".equals(role) || "assistant".equals(role)) || !(c instanceof String) || ((String) c).isEmpty()) continue;
            lines.add(0, ("user".equals(role) ? "User: " : "Assistant: ") + Ui.clip((String) c, 600));
            found++;
        }
        for (String l : lines) sb.append(l).append('\n');
        return sb.toString();
    }

    // ---------- 4.4.8: depth ----------

    /** Typed chat: full, structured, expert answers when the question calls for it; short for small talk. */
    static final String TYPED_NOTE = " This message was TYPED in the chat screen, where your full answer is shown as text (the voice "
            + "reads it too, skipping links and formatting). Answer at the depth the question deserves: for small talk or a quick "
            + "fact, a sentence or two; for a real question (science, technology, history, health, money, law, how something works, "
            + "comparisons, research, plans, troubleshooting) give a thorough, expert answer like a top AI assistant: open with the "
            + "direct answer, then explain the core concepts and the why, key details and mechanisms, concrete examples, numbers or "
            + "equations where they help, the current state of knowledge and open questions, common misconceptions, and practical "
            + "next steps. Several paragraphs or more is fine when it is earned. Use Markdown structure for anything longer: short "
            + "## headings, bullet or numbered lists, **bold** key terms, tables for comparisons, and code blocks for code. Don't pad, "
            + "don't repeat yourself, and don't stop at a shallow overview. You may include helpful links as [words](https://link).";

    /** Spoken turns: short and conversational; long answers are cut off by the app with "The full answer is in chat". */
    static final String SPOKEN_STYLE = " This message was SPOKEN on a call and your reply is spoken aloud: no lists, markdown, "
            + "emojis or stage directions, and don't put URLs in your reply (use share_link for a link and say you put it in chat). "
            + "Keep it conversational. For a question that needs depth, say the key points in a few spoken sentences; the full text "
            + "of your reply also appears in the chat, so you may add a fuller explanation after the spoken summary.";

    private static final java.util.regex.Pattern DEEP = java.util.regex.Pattern.compile("(?i)\\b(explain|how does|how do|why does|why do|why is|"
            + "what is|what are|what's the difference|difference between|compare|vs\\.?|versus|in depth|in detail|detailed|thorough|"
            + "deep dive|everything about|teach me|walk me through|step by step|research|study|studies|paper|theory|quantum|physics|"
            + "chemistry|biology|math|proof|history of|analy[sz]e|pros and cons|troubleshoot|not working|broken|error|fix|"
            + "latest|recent|news)\\b");

    /** A typed question that deserves the strongest model and a long answer (not small talk). */
    static boolean deepQuestion(String text) {
        if (text == null) return false;
        String t = text.trim();
        return t.length() > 160 || (t.length() > 12 && DEEP.matcher(t).find());
    }

    private static final java.util.regex.Pattern SEARCHY = java.util.regex.Pattern.compile("(?i)\\b(latest|newest|recent|recently|"
            + "news|headlines?|today|tonight|yesterday|this (week|month|year)|current(ly)?|right now|as of|update[sd]?|new research|"
            + "research|stud(y|ies)|paper|preprint|breakthrough|discovered|announced|released?|launch(ed)?|20[2-3][0-9]|"
            + "who won|score|price of|stock|election|weather forecast|"
            // 4.4.9: anything time-sensitive is searched live per question, never answered from memory
            + "weather|forecast|temperature|rain(ing)?|snow(ing)?|prices?|cost(s)? (now|today)|how much is|exchange rate|crypto|"
            + "bitcoin|stocks?|stock market|scores?|standings|game (last night|tonight)|"
            + "breaking|trending|this weekend|open now|new (study|paper|model))\\b");

    /** 4.4.9: time-sensitive facts come from a live search, not memory (OpenAI-compatible providers use web_search). */
    static final String TIME_NOTE = " For anything time-sensitive (news, prices, research, scores, weather, schedules), get it live "
            + "for this question (web_search, or get_weather for weather) and say how recent it is; never answer it from memory.";

    /**
     * 4.4.9: questions about the user's own repos, mail, calendar or this app need the function tools, which a Google Search
     * grounded turn can't use. "What's the latest commit on my repo?" was grounded and answered with "I can't access GitHub".
     */
    private static final java.util.regex.Pattern TOOL_TOPIC = java.util.regex.Pattern.compile("(?i)\\b(git|github|gh|repos?|"
            + "repository|repositories|commits?|committed|push(ed|ing)?|pull requests?|PRs?|branch(es)?|merge[ds]?|issues?|"
            + "my code|source code|e-?mails?|inbox|auto-?reply|calendar|meetings?|my (account|files?|workspace)|"
            + "call ?vars|this app|your (version|tools|features|code)|what('?s| is) new|what can you do|upgraded?|changelog|"
            + "remind(er)?|timer|alarm|draw|picture|image|camera|screen|live ?stream|go live|my store|send|post)\\b");

    /** 4.4.9: the message is about something a tool (GitHub, email, calendar, the app itself) answers. */
    static boolean toolTopic(String text) { return text != null && TOOL_TOPIC.matcher(text).find(); }

    // ---------- 4.4.15: quick answers ----------

    static final String TOOLS_SIGNAL = "[[TOOLS]]";
    /** 4.4.15: what was actually said this turn, when the text sent to the AI carries an extra note (the live room context). */
    volatile String quickText;

    private static final java.util.regex.Pattern ADDRESS_START = java.util.regex.Pattern.compile(
            "(?i)^\\s*((hey|hi|hello|ok|okay|yo|so)[ ,]+)?(call ?vars?|cal ?vars?|call ?bars|col ?vars)\\b[\\s,.!?:;-]*");
    private static final java.util.regex.Pattern ADDRESS_END = java.util.regex.Pattern.compile(
            "(?i)[\\s,]+(call ?vars?|cal ?vars?|call ?bars|col ?vars)\\s*([.!?]*)\\s*$");

    /** 4.4.15: the text without "Hey CallVars," in front or ", CallVars?" at the end (his name alone needs no tool). */
    static String unaddressed(String text) {
        if (text == null) return "";
        String t = ADDRESS_START.matcher(text.trim()).replaceFirst("");
        return ADDRESS_END.matcher(t).replaceFirst("$2").trim();
    }

    /** The user's message before this turn's (for follow-ups such as "and tomorrow?"). */
    private String previousUserText() {
        boolean skipped = false;
        for (int i = history.size() - 1; i >= 0; i--) {
            JSONObject h = history.get(i);
            if (!"user".equals(h.optString("role"))) continue;
            if (!skipped) { skipped = true; continue; }
            String c = h.opt("content") instanceof String ? h.optString("content") : "";
            int room = c.indexOf("\n\n[LIVE ROOM");
            return room >= 0 ? c.substring(0, room) : c;
        }
        return "";
    }
    static final String QUICK_NOTE = " QUICK TURN: no tools are attached to this turn so you can answer instantly. If a good answer "
            + "truly needs one of your tools (camera, location, files, email, calendar, GitHub, weather, a web search for anything "
            + "time-sensitive, pictures, code, reminders, memory, diagnostics), reply with exactly " + TOOLS_SIGNAL + " and nothing "
            + "else, and you'll get the tools. Otherwise answer right away, with the answer in your first few words.";

    /** Words that point to a tool even when TOOL_TOPIC and SEARCHY don't match. */
    private static final java.util.regex.Pattern TOOLISH = java.util.regex.Pattern.compile("(?i)\\b(look|see|seeing|watch|camera|"
            + "photo|picture|image|draw|show|where am i|where are we|location|nearby|near me|directions|map|address|weather|"
            + "forecast|file|files|folder|code|script|html|javascript|remember|forget|note|save|solve|calculate|equation|"
            + "diagnos\\w*|search|look up|google|find|link|open|play|text|message|call|share|upload|download|translate this|"
            + "read (this|that|it)|what('?s| is) (this|that) (on|in))\\b");

    /**
     * 4.4.15: a short spoken question or remark that a plain answer covers (no tool, nothing time-sensitive): "how are you",
     * "what's the capital of Peru", "tell me a joke", "explain black holes quickly".
     */
    static boolean simpleSpoken(String text) {
        if (text == null) return false;
        String t = unaddressed(text);
        if (t.isEmpty() || t.length() > 220) return false;
        if (t.split("\\s+").length > 35) return false;
        return !toolTopic(t) && !needsSearch(t) && !TOOLISH.matcher(t).find();
    }

    /** The user's previous message (a follow-up like "and today?" keeps the topic of the one before). */
    private String recentUserText() {
        for (int i = history.size() - 1; i >= 0; i--) {
            JSONObject h = history.get(i);
            if ("user".equals(h.optString("role")) && h.opt("content") instanceof String) return h.optString("content");
        }
        return "";
    }

    /** 4.4.9: a line he said that wasn't a reply (the upgrade note on first open), kept so follow-ups make sense. */
    synchronized void noteAssistant(String text) {
        if (text == null || text.trim().isEmpty()) return;
        try { history.add(msg("assistant", text)); } catch (Exception ignored) { }
    }

    /** 4.4.8: a question whose answer depends on what is new (Google Search grounding helps). */
    static boolean needsSearch(String text) { return text != null && text.trim().length() > 8 && SEARCHY.matcher(text).find(); }

    /** The strongest Gemini model this app supports, unless the user already chose a "pro" model; null off Gemini. */
    static final String GEMINI_DEEP_MODEL = "gemini-2.5-pro";
    private volatile long deepModelFailedAt;

    String deepModel() {
        if (!gemini()) return null;
        if (model != null && model.toLowerCase(java.util.Locale.ROOT).contains("pro")) return null;   // already strong
        if (System.currentTimeMillis() - deepModelFailedAt < 15 * 60_000L) return null;   // refused lately (quota / not on key)
        return GEMINI_DEEP_MODEL;
    }

    /** Output token limit: high for typed answers so long replies are never cut off; lower for spoken turns. */
    private void addOutputLimit(JSONObject body, boolean deep) throws Exception {
        if (gemini()) {
            // Gemini 2.5 counts its thinking inside this limit, so leave plenty of room.
            body.put("max_tokens", typedTurn ? 32768 : 8192);
            if (deep) body.put("reasoning_effort", "medium");
        } else if (chatUrl != null && chatUrl.contains("api.openai.com")) {
            if (typedTurn) body.put("max_completion_tokens", 16000);
        }
    }

    /** turn(), retried once without the 4.4.8 limit fields if a service turns them down. */
    private JSONObject turnWithLimitRetry(JSONObject body, java.util.function.Consumer<String> onText) throws Exception {
        try {
            return turn(body, onText);
        } catch (Exception e) {
            String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
            boolean limitField = m.startsWith("http 400") && (m.contains("max_tokens") || m.contains("max_completion_tokens")
                    || m.contains("reasoning") || m.contains("thinking") || m.contains("unknown name") || m.contains("unrecognized"));
            if (!limitField || !(body.has("max_tokens") || body.has("max_completion_tokens") || body.has("reasoning_effort"))) throw e;
            body.remove("max_tokens");
            body.remove("max_completion_tokens");
            body.remove("reasoning_effort");
            return turn(body, onText);
        }
    }

    /**
     * 4.4.8: one answer from Gemini's own API with the google_search tool (Search grounding). Uses the recent text
     * conversation, the same instructions as a normal turn, and ends with a "Sources:" list (titles linked) from the
     * grounding metadata. Returns null when the model gave no text.
     */
    private String groundedAnswer(String userText) throws Exception {
        String m = deepModel();
        try { return groundedAnswer(userText, m != null && typedTurn ? m : model); }
        catch (Exception e) {
            String msg = String.valueOf(e.getMessage());
            if (m == null || !typedTurn || !(msg.startsWith("HTTP 4"))) throw e;
            deepModelFailedAt = System.currentTimeMillis();
            return groundedAnswer(userText, model);
        }
    }

    private String groundedAnswer(String userText, String modelName) throws Exception {
        String name = modelName.startsWith("models/") ? modelName.substring(7) : modelName;
        String url = "https://generativelanguage.googleapis.com/v1beta/models/" + java.net.URLEncoder.encode(name, "UTF-8") + ":generateContent";
        JSONArray contents = new JSONArray();
        int from = Math.max(0, history.size() - 16);
        for (int i = from; i < history.size(); i++) {
            JSONObject h = history.get(i);
            String role = h.optString("role");
            Object c = h.opt("content");
            if (!("user".equals(role) || "assistant".equals(role)) || !(c instanceof String) || ((String) c).isEmpty()) continue;
            contents.put(new JSONObject().put("role", "user".equals(role) ? "user" : "model")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", c))));
        }
        while (contents.length() > 0 && !"user".equals(contents.getJSONObject(0).optString("role"))) contents.remove(0);
        contents.put(new JSONObject().put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text", userText))));
        java.util.TimeZone tz = java.util.TimeZone.getDefault();
        String now = new java.text.SimpleDateFormat("EEEE, MMMM d, yyyy, h:mm a z", java.util.Locale.US).format(new java.util.Date())
                + " (" + tz.getID() + ")";
        String sys = systemPrompt + " Right now it is " + now + "." + localeNote()
                + (tools != null ? SelfKnowledge.promptSection(tools) + RemoteBrain.promptSection(tools.context()) : "")
                + " Use Google Search to answer with current, accurate information, and say how recent the findings are."
                + (typedTurn ? TYPED_NOTE : ResponseSpeed.promptNote() + SPOKEN_STYLE + SPOKEN_NOTE);
        JSONObject gen = new JSONObject().put("maxOutputTokens", typedTurn ? 32768 : 8192);
        JSONObject body = new JSONObject()
                .put("system_instruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", sys))))
                .put("contents", contents)
                .put("tools", new JSONArray().put(new JSONObject().put("google_search", new JSONObject())))
                .put("generationConfig", gen);
        HttpURLConnection c = Net.open(url);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(120000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("x-goog-api-key", key == null ? "" : key.trim());
        try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
        }
        String text = out.toString("UTF-8");
        if (code >= 400) throw new Exception("HTTP " + code + ": " + (text.length() > 200 ? text.substring(0, 200) : text));
        JSONArray cands = new JSONObject(text).optJSONArray("candidates");
        if (cands == null || cands.length() == 0) return null;
        JSONObject cand = cands.getJSONObject(0);
        JSONObject content = cand.optJSONObject("content");
        JSONArray ps = content == null ? null : content.optJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        if (ps != null) for (int i = 0; i < ps.length(); i++) {
            JSONObject p = ps.getJSONObject(i);
            if (p.optBoolean("thought", false)) continue;
            sb.append(p.optString("text", ""));
        }
        String answer = sb.toString().trim();
        if (answer.isEmpty()) return null;
        JSONObject meta = cand.optJSONObject("groundingMetadata");
        JSONArray chunks = meta == null ? null : meta.optJSONArray("groundingChunks");
        if (chunks != null && chunks.length() > 0) {
            StringBuilder src = new StringBuilder("\n\nSources:");
            java.util.Set<String> seen = new java.util.HashSet<>();
            int k = 0;
            for (int i = 0; i < chunks.length() && k < 8; i++) {
                JSONObject web = chunks.getJSONObject(i).optJSONObject("web");
                if (web == null) continue;
                String uri = web.optString("uri", ""), title = web.optString("title", uri).replace("[", "(").replace("]", ")");
                if (uri.isEmpty() || !seen.add(title + uri)) continue;
                k++;
                src.append("\n").append(k).append(". [").append(title.isEmpty() ? "source" : title).append("](").append(uri).append(")");
            }
            if (k > 0) answer += src;
        }
        lastGrounded = true;
        return answer;
    }

    /** 4.4.8: the last answer came from Google Search grounding. */
    volatile boolean lastGrounded;

    private volatile boolean noStreaming;

    /** One request of a turn: streamed when onText is set and the service streams, else a normal request. */
    private JSONObject turn(JSONObject body, java.util.function.Consumer<String> onText) throws Exception {
        if (onText != null && !noStreaming) {
            boolean[] spoke = {false};
            try {
                return postStream(body, t -> { spoke[0] = true; onText.accept(t); });
            } catch (Exception e) {
                if (spoke[0]) throw e;
                String m = String.valueOf(e.getMessage());
                if (m.startsWith("HTTP 400") || m.startsWith("HTTP 404")) {
                    if (m.toLowerCase(java.util.Locale.ROOT).contains("model")) throw e;
                }
                // 4.4.4: a dropped connection or a busy server says nothing about whether the service streams. Before, one
                // network hiccup turned streaming off for the rest of the session, so every later reply was slower.
                if (e instanceof java.net.SocketTimeoutException && !transientNet(e)) throw e;   // it stalled mid-reply: don't wait twice
                if (!transientNet(e) && !m.startsWith("HTTP 5") && !m.startsWith("HTTP 429") && !m.startsWith("HTTP 401")
                        && !m.startsWith("HTTP 403"))
                    noStreaming = true;   // this service doesn't stream; use normal requests from now on
                else if (m.startsWith("HTTP 401") || m.startsWith("HTTP 403") || m.startsWith("HTTP 429")) throw e;
            }
        }
        String response = post(chatUrl, "application/json", body.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject message = new JSONObject(response).getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        if (onText != null) {
            JSONArray calls = message.optJSONArray("tool_calls");
            if ((calls == null || calls.length() == 0) && !message.isNull("content")) onText.accept(message.optString("content", ""));
        }
        return message;
    }

    /** 4.4.4: one more try when the connection failed before anything came back (slow or patchy mobile data). */
    private JSONObject postStream(JSONObject body, java.util.function.Consumer<String> onText) throws Exception {
        boolean[] got = {false};
        java.util.function.Consumer<String> track = t -> { got[0] = true; onText.accept(t); };
        try {
            return postStreamOnce(body, track);
        } catch (Exception e) {
            if (got[0] || !retryable(e)) throw e;
            MicDoctor.log("AI request: connection problem, trying once more");
            Thread.sleep(RETRY_PAUSE_MS);
            return postStreamOnce(body, track);
        }
    }

    /** Server-sent events (stream: true): passes text deltas on and rebuilds the full message, tool calls included. */
    private JSONObject postStreamOnce(JSONObject body, java.util.function.Consumer<String> onText) throws Exception {
        if (offlineNow()) throw new java.io.IOException(Offline.BLOCKED);
        JSONObject req = new JSONObject(body.toString()).put("stream", true);
        lastNetAt = System.currentTimeMillis();
        HttpURLConnection c = Net.open(chatUrl);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(120000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Accept", "text/event-stream");
        c.setRequestProperty("Authorization", "Bearer " + key.trim());
        try (OutputStream o = c.getOutputStream()) { o.write(req.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        if (code >= 400) {
            String text = "";
            InputStream es = c.getErrorStream();
            if (es != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = es.read(buf)) > 0) out.write(buf, 0, n);
                es.close();
                text = out.toString("UTF-8");
            }
            throw new Exception("HTTP " + code + ": " + (text.length() > 200 ? text.substring(0, 200) : text));
        }
        String ctype = String.valueOf(c.getContentType());
        StringBuilder content = new StringBuilder();
        java.util.TreeMap<Integer, JSONObject> calls = new java.util.TreeMap<>();
        boolean sawEvent = false;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.equals("[DONE]")) {
                    // 4.4.15: read the stream to its end so the connection goes back to the pool for the next request
                    try { while (r.readLine() != null) { /* drain */ } } catch (Exception ignored) { }
                    break;
                }
                if (data.isEmpty()) continue;
                sawEvent = true;
                JSONArray choices = new JSONObject(data).optJSONArray("choices");
                if (choices == null || choices.length() == 0) continue;
                JSONObject delta = choices.getJSONObject(0).optJSONObject("delta");
                if (delta == null) continue;
                if (!delta.isNull("content")) {
                    String t = delta.optString("content", "");
                    if (!t.isEmpty()) { content.append(t); onText.accept(t); }
                }
                JSONArray tc = delta.optJSONArray("tool_calls");
                if (tc != null) for (int i = 0; i < tc.length(); i++) {
                    JSONObject d = tc.getJSONObject(i);
                    int idx = d.optInt("index", i);
                    JSONObject call = calls.get(idx);
                    if (call == null) {
                        call = new JSONObject().put("id", "").put("type", "function")
                                .put("function", new JSONObject().put("name", "").put("arguments", ""));
                        calls.put(idx, call);
                    }
                    if (d.has("id") && !d.isNull("id")) call.put("id", d.getString("id"));
                    JSONObject f = d.optJSONObject("function");
                    if (f != null) {
                        JSONObject cf = call.getJSONObject("function");
                        if (f.has("name") && !f.isNull("name")) cf.put("name", cf.getString("name") + f.getString("name"));
                        if (f.has("arguments") && !f.isNull("arguments")) cf.put("arguments", cf.getString("arguments") + f.getString("arguments"));
                    }
                }
            }
        }
        if (!sawEvent) throw new Exception("not a stream (" + ctype + ")");
        JSONObject message = new JSONObject().put("role", "assistant");
        message.put("content", content.length() == 0 ? JSONObject.NULL : content.toString());
        if (!calls.isEmpty()) {
            JSONArray arr = new JSONArray();
            for (java.util.Map.Entry<Integer, JSONObject> en : calls.entrySet()) {
                JSONObject call = en.getValue();
                if (call.optString("id", "").isEmpty()) call.put("id", "call_s" + en.getKey());   // 4.3: Gemini
                arr.put(call);
            }
            message.put("tool_calls", arr);
        }
        return message;
    }

    /** After an interruption, keep only what was actually heard of the last reply. */
    synchronized void markLastReplyCut(String heardPart) {
        if (history.isEmpty()) return;
        JSONObject last = history.get(history.size() - 1);
        if (!"assistant".equals(last.optString("role"))) return;
        history.set(history.size() - 1, msg("assistant", (heardPart.isEmpty() ? "" : heardPart + " ") + "[cut off]"));
    }

    /** 4.3 Offline mode: the on-device model answers; web tasks wait in a queue until the phone is back online. */
    private String askOffline(String userText, java.util.function.Consumer<String> onText) throws Exception {
        Offline o = offline;
        int images = pendingImages.size();
        String fullText = pendingText.length() > 0 ? pendingText + userText : userText;
        pendingImages.clear();
        pendingText.setLength(0);
        List<String[]> past = new ArrayList<>();
        int from = Math.max(0, history.size() - 8);
        for (int i = from; i < history.size(); i++) {
            JSONObject h = history.get(i);
            String role = h.optString("role");
            Object c = h.opt("content");
            if (("user".equals(role) || "assistant".equals(role)) && c instanceof String && !((String) c).isEmpty())
                past.add(new String[]{role, (String) c});
        }
        String reply = o.ask(systemPrompt, past, fullText, images, onText);
        history.add(msg("user", fullText + (images > 0 ? " [shared " + images + " picture(s)]" : "")));
        history.add(msg("assistant", reply));
        return reply;
    }

    /** 4.4.1: the Vosk offline speech model as a backup ear, even when Offline mode isn't on. Null if not installed. */
    String transcribeOffline(byte[] wav) throws Exception {
        Offline o = offline;
        return o == null || !o.canTranscribe() ? null : o.transcribe(wav);
    }

    /** 4.4.1: the on-device model is downloaded (it can answer when no online key works). */
    boolean offlineModelReady() { Offline o = offline; return o != null && o.modelReady(); }

    /** 4.4.1: one answer from the on-device model, used when the online AI refuses the key or there's no internet. */
    String askOfflineAnyway(String userText) throws Exception {
        if (!offlineModelReady()) throw new Exception("No offline model");
        return askOffline(userText, null);
    }

    /**
     * 4.4.17: the name hint plus, when on (Settings > Agent levels), the last exchange in a few words, so names and slang
     * from the conversation are written down right. Kept short so it can't outweigh the audio.
     */
    String sttPrompt() {
        String ctx = sttContextText;
        if (!AgentLevels.sttContext || ctx == null || ctx.trim().isEmpty()) return STT_HINT;
        ctx = ctx.replaceAll("[\\r\\n]+", " ").replaceAll("https?://\\S+", "").trim();
        if (ctx.length() > 200) ctx = ctx.substring(ctx.length() - 200);
        return STT_HINT + " " + ctx;
    }

    /** 4.4.2: a vocabulary hint for the recognizer, so the assistant's made-up name comes out right. */
    static final String STT_HINT = "Call Vars, Call_VarsAI14.";
    /**
     * 4.4.4: the call-turn instruction for Gemini. 4.4.2 forced English for everyone; now the phone's language is the
     * expected one, whatever is really spoken is written down as spoken (never translated), and accents are named so
     * English from Lagos, Nairobi or Johannesburg is written as the English it is.
     */
    static String sttInstruction() {
        String lang = java.util.Locale.getDefault().getDisplayLanguage(java.util.Locale.ENGLISH);
        if (lang == null || lang.isEmpty()) lang = "English";
        return "Transcribe the speech in this audio verbatim, in the language actually spoken (most likely " + lang
                + "; write other languages as spoken, never translate). It is one person talking to a voice assistant named Call "
                + "Vars (also written Call_VarsAI14), often on a phone's loudspeaker, and they may have any accent (for example "
                + "Nigerian, Kenyan, South African, Indian or British English). Write exactly the words spoken, including short "
                + "replies like yes, okay or thank you. Return only the words, with no quotes, labels, timestamps, translation or "
                + "commentary. If there is no speech at all, return an empty response.";
    }
    /** 4.4.2: which model wrote down the last call turn ("gpt-4o-mini-transcribe", "whisper-1", "gemini-2.5-flash"). */
    volatile String lastSttModel = "";
    /**
     * 4.4.4: how sure the recognizer was about the last call turn, 0..1 (the average token probability that
     * gpt-4o-mini-transcribe reports), or NaN when the recognizer doesn't say (whisper-1, Gemini, Vosk, other services).
     */
    volatile double lastSttConfidence = Double.NaN;
    /** 4.4.4: this service turned down the logprobs request or the language hint once; stop sending it. */
    private static volatile boolean noLogprobs, noLanguageHint;

    /**
     * 4.4.4: the language hint for OpenAI's transcription, from the phone's language: an ISO-639-1 code the models
     * accept, or null to let them detect it (languages they don't list, such as Igbo or Zulu, are detected, not forced).
     */
    static String sttLanguage() {
        String l = java.util.Locale.getDefault().getLanguage();
        if (l == null) return null;
        l = l.toLowerCase(java.util.Locale.ROOT);
        switch (l) {   // Java's legacy codes and Android's names that differ from Whisper's
            case "iw": l = "he"; break;
            case "in": l = "id"; break;
            case "ji": l = "yi"; break;
            case "nb": l = "no"; break;
            case "fil": l = "tl"; break;
            case "jv": l = "jw"; break;
            default: break;
        }
        return WHISPER_LANGS.contains(l) ? l : null;
    }

    private static final java.util.Set<String> WHISPER_LANGS = new java.util.HashSet<>(java.util.Arrays.asList(
            "af", "am", "ar", "as", "az", "ba", "be", "bg", "bn", "bo", "br", "bs", "ca", "cs", "cy", "da", "de", "el", "en",
            "es", "et", "eu", "fa", "fi", "fo", "fr", "gl", "gu", "ha", "haw", "he", "hi", "hr", "ht", "hu", "hy", "id", "is",
            "it", "ja", "jw", "ka", "kk", "km", "kn", "ko", "la", "lb", "ln", "lo", "lt", "lv", "mg", "mi", "mk", "ml", "mn",
            "mr", "ms", "mt", "my", "ne", "nl", "nn", "no", "oc", "pa", "pl", "ps", "pt", "ro", "ru", "sa", "sd", "si", "sk",
            "sl", "sn", "so", "sq", "sr", "su", "sv", "sw", "ta", "te", "tg", "th", "tk", "tl", "tr", "tt", "uk", "ur", "uz",
            "vi", "yi", "yo", "zh"));

    /** For Copy diagnostics: what an OpenAI-compatible setup uses to write down speech. */
    static String sttLabel(String chatUrl) {
        String lang = sttLanguage();
        String l = lang == null ? "language auto-detect" : "language " + lang + " (phone)";   // 4.4.4: was always "en"
        return chatUrl != null && chatUrl.contains("api.openai.com")
                ? "OpenAI gpt-4o-mini-transcribe (whisper-1 as backup for turns over 1.5 s), " + l + ", name hint"
                : "OpenAI-compatible service, whisper-1, " + l + ", name hint";
    }

    /**
     * Writes down one spoken turn (16 kHz mono 16-bit WAV). Calls, Mic test and the tracker use this; shared audio files
     * use {@link #transcribeFile}, which always auto-detects. 4.4.4: the phone's language is the hint (was English for all).
     */
    String transcribe(byte[] wav) throws Exception {
        lastSttConfidence = Double.NaN;
        if (offlineNow()) { lastSttModel = "Vosk"; return offline.transcribe(wav); }
        if (gemini()) return transcribeGeminiSpeech(wav);
        return transcribeOpenAiSpeech(wav);
    }

    /**
     * 4.4.2 OpenAI: gpt-4o-mini-transcribe on api.openai.com (better than whisper-1 on quiet, noisy phone audio and far
     * less prone to inventing words), with language=en and the name hint. If it errors (other than a key / network
     * problem) or writes nothing, whisper-1 gets the same audio. Other OpenAI-compatible services keep their model.
     */
    String transcribeOpenAiSpeech(byte[] wav) throws Exception {
        boolean official = chatUrl != null && chatUrl.contains("api.openai.com");
        String first = official && "whisper-1".equals(sttModel) ? "gpt-4o-mini-transcribe" : sttModel;
        if (!"whisper-1".equals(first)) {
            try {
                String t = openAiTranscription(wav, "turn.wav", "audio/wav", first, true);
                lastSttModel = first;
                if (!t.isEmpty()) return t;
                // 4.4.4: a short turn with nothing in it is almost always a cough, a bump or his own echo tail; a second
                // full upload to whisper-1 just added a second or two before he could answer. Longer turns still get it.
                if (wavMs(wav) < WHISPER_RETRY_MIN_MS) {
                    MicDoctor.log("Speech-to-text: " + first + " wrote nothing on a short turn; not asking whisper-1");
                    return t;
                }
                MicDoctor.log("Speech-to-text: " + first + " wrote nothing; asking whisper-1 too");
            } catch (Exception e) {
                if (LiveConversation.keyOrNetworkProblem(e)) throw e;
                MicDoctor.sttError(first, e);
            }
        }
        String t = openAiTranscription(wav, "turn.wav", "audio/wav", "whisper-1", true);
        lastSttModel = "whisper-1";
        lastSttConfidence = Double.NaN;
        return t;
    }

    /** 4.4.4: turns shorter than this don't get the whisper-1 second try. */
    static final long WHISPER_RETRY_MIN_MS = 1500;

    /** 4.4.4: length of a 16 kHz mono 16-bit WAV built by SttAudio (44-byte header). */
    static long wavMs(byte[] wav) {
        return wav == null || wav.length <= 44 ? 0 : (wav.length - 44) * 1000L / (SttAudio.RATE * 2L);
    }

    /**
     * One transcription request. callTurn = a live spoken turn: the phone's language as the hint (4.4.4; English before),
     * the name hint, and on gpt-4o* models the token probabilities so a garbled turn can be noticed. If the service turns
     * down the language or the logprobs, the same audio goes again without them (auto-detect) and they stay off.
     */
    private String openAiTranscription(byte[] data, String filename, String mime, String modelName, boolean callTurn) throws Exception {
        try {
            return openAiTranscriptionOnce(data, filename, mime, modelName, callTurn);
        } catch (Exception e) {
            String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (!callTurn || !m.startsWith("http 400")) throw e;
            boolean changed = false;
            if (m.contains("language") && !noLanguageHint) { noLanguageHint = true; changed = true; }
            if ((m.contains("logprob") || m.contains("include")) && !noLogprobs) { noLogprobs = true; changed = true; }
            if (!changed) throw e;
            MicDoctor.log("Speech-to-text: the service refused an option; sending again without it");
            return openAiTranscriptionOnce(data, filename, mime, modelName, callTurn);
        }
    }

    private String openAiTranscriptionOnce(byte[] data, String filename, String mime, String modelName, boolean english) throws Exception {
        String url = chatUrl.contains("/chat/completions")
                ? chatUrl.replace("/chat/completions", "/audio/transcriptions")
                : chatUrl;
        String boundary = "----callvars" + System.nanoTime();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        StringBuilder head = new StringBuilder();
        java.util.function.BiConsumer<String, String> field = (k, v) -> head.append("--").append(boundary)
                .append("\r\nContent-Disposition: form-data; name=\"").append(k).append("\"\r\n\r\n").append(v).append("\r\n");
        field.accept("model", modelName);
        field.accept("response_format", "json");
        field.accept("temperature", "0");
        boolean wantLogprobs = false;
        if (english) {
            String lang = noLanguageHint ? null : sttLanguage();   // 4.4.4: the phone's language, or auto-detect
            if (lang != null) field.accept("language", lang);
            field.accept("prompt", sttPrompt());
            wantLogprobs = !noLogprobs && modelName.startsWith("gpt-4o") && chatUrl.contains("api.openai.com");
            if (wantLogprobs) field.accept("include[]", "logprobs");
        }
        head.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"file\"; filename=\"").append(filename)
                .append("\"\r\nContent-Type: ").append(mime).append("\r\n\r\n");
        b.write(head.toString().getBytes(StandardCharsets.UTF_8));
        b.write(data);
        b.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        // 4.4.4: a turn's audio is small; 30 s is plenty even on slow mobile data, where 4.4.3's 120 s left his silent for minutes.
        String response = post(url, "multipart/form-data; boundary=" + boundary, b.toByteArray(), key, STT_READ_TIMEOUT_MS);
        JSONObject o = new JSONObject(response);
        if (wantLogprobs) lastSttConfidence = meanProb(o.optJSONArray("logprobs"));
        return o.optString("text", "").trim();
    }

    /** 4.4.4: average token probability (0..1) from a transcription's logprobs, NaN when there are none. */
    static double meanProb(JSONArray lp) {
        if (lp == null || lp.length() == 0) return Double.NaN;
        double sum = 0;
        int n = 0;
        for (int i = 0; i < lp.length(); i++) {
            JSONObject t = lp.optJSONObject(i);
            if (t == null || !t.has("logprob")) continue;
            sum += t.optDouble("logprob", 0);
            n++;
        }
        return n == 0 ? Double.NaN : Math.exp(sum / n);
    }

    /**
     * 4.4.2 Gemini: the audio goes inline as audio/wav to Gemini's own generateContent API with a verbatim-English
     * instruction (and thinking off on Flash, so it's quick). If that call fails for a reason other than the key or the
     * network, the OpenAI-compatible endpoint gets the same audio.
     */
    String transcribeGeminiSpeech(byte[] wav) throws Exception {
        String m = geminiSttModel == null || geminiSttModel.trim().isEmpty() ? model : geminiSttModel.trim();
        try {
            String t = geminiNative(wav, "audio/wav", m);
            lastSttModel = m;
            return t;
        } catch (Exception e) {
            if (LiveConversation.keyOrNetworkProblem(e)) throw e;
            MicDoctor.sttError("Gemini " + m, e);
        }
        lastSttModel = m + " (OpenAI-compatible)";
        return transcribeGemini(wav, "wav", true);
    }

    private String geminiNative(byte[] audio, String mime, String modelName) throws Exception {
        String name = modelName.startsWith("models/") ? modelName.substring(7) : modelName;
        String url = "https://generativelanguage.googleapis.com/v1beta/models/" + java.net.URLEncoder.encode(name, "UTF-8") + ":generateContent";
        JSONArray parts = new JSONArray()
                .put(new JSONObject().put("text", sttInstruction()))
                .put(new JSONObject().put("inline_data", new JSONObject().put("mime_type", mime)
                        .put("data", android.util.Base64.encodeToString(audio, android.util.Base64.NO_WRAP))));
        JSONObject gen = new JSONObject().put("temperature", 0);
        String low = name.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("flash") && (low.contains("2.5") || low.contains("2.0"))) gen.put("thinkingConfig", new JSONObject().put("thinkingBudget", 0));
        JSONObject body = new JSONObject().put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts)))
                .put("generationConfig", gen);
        HttpURLConnection c = Net.open(url);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(STT_READ_TIMEOUT_MS);   // 4.4.4: 30 s (was 60 s) for one spoken turn
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("x-goog-api-key", key == null ? "" : key.trim());
        try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
        }
        String text = out.toString("UTF-8");
        if (code >= 400) throw new Exception("HTTP " + code + ": " + (text.length() > 200 ? text.substring(0, 200) : text));
        JSONArray cands = new JSONObject(text).optJSONArray("candidates");
        if (cands == null || cands.length() == 0) return "";
        JSONObject content = cands.getJSONObject(0).optJSONObject("content");
        JSONArray ps = content == null ? null : content.optJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        if (ps != null) for (int i = 0; i < ps.length(); i++) {
            JSONObject p = ps.getJSONObject(i);
            if (p.optBoolean("thought", false)) continue;
            sb.append(p.optString("text", ""));
        }
        return cleanTranscript(sb.toString());
    }

    /**
     * 4.4.8: on silence or noise Gemini sometimes answers the transcription request in words ("There is no speech in this
     * audio.", "I'm sorry, I can't understand the audio.") instead of returning nothing. That sentence used to go to the AI as
     * if the user had said it, and he answered it ("I didn't understand you"). Such commentary is now an empty transcript.
     */
    static boolean modelCommentary(String low) {
        if (low == null || low.length() > 200) return false;
        return low.matches("(?s).*\\b(no (discernible |audible |intelligible |clear |actual )?(speech|spoken words|voice|dialogue|talking)"
                + " (in|on|detected|was|is|found|present)|(the )?audio (contains|only contains|consists|appears to|seems to|does not|doesn't)|"
                + "(this|the) (audio|recording|clip) (contains|does not|doesn't|has no|is silent|is empty)|unintelligible|inaudible|"
                + "(can't|cannot|couldn't|could not|unable to) (understand|make out|transcribe|detect) (the |any |this )?(audio|speech|"
                + "words|recording)|only (background )?(noise|static|silence)|no transcri[a-z]*)\\b.*");
    }

    /** Strips what chat models wrap around a transcript ("Transcript:", quotes, "(no speech)"). */
    static String cleanTranscript(String raw) {
        String t = raw == null ? "" : raw.trim();
        t = t.replaceFirst("(?is)^(here(?: is|'s) (?:the |a )?(?:verbatim )?transcri(?:pt|ption)(?: of the audio)?\\s*[:.]|transcri(?:pt|ption)\\s*:)\\s*", "");
        t = t.trim();
        if (t.length() >= 2 && (t.startsWith("\"") && t.endsWith("\"") || t.startsWith("\u201C") && t.endsWith("\u201D")))
            t = t.substring(1, t.length() - 1).trim();
        String low = t.toLowerCase(java.util.Locale.ROOT);
        if (low.matches("^[\\[(]?(no speech|silence|empty|inaudible|no audio|blank)[^a-z]*[\\])]?\\.?$") || low.equals("[no speech]")) return "";
        if (modelCommentary(low)) return "";   // 4.4.8
        return t;
    }

    /**
     * 4.3 Gemini: there is no /audio/transcriptions on Gemini's OpenAI endpoint, so the turn's audio goes to chat as
     * input_audio with a strict "write down exactly what was said" instruction. 4.4.2: the backup for Gemini's own API.
     */
    String transcribeGemini(byte[] audio, String format) throws Exception { return transcribeGemini(audio, format, false); }

    String transcribeGemini(byte[] audio, String format, boolean english) throws Exception {
        JSONArray content = new JSONArray()
                .put(new JSONObject().put("type", "text").put("text", english ? sttInstruction() :
                        "Transcribe this audio exactly as spoken, in the language spoken. Return only the words, with no "
                        + "quotes, labels, timestamps or commentary. If there is no speech, return an empty response."))
                .put(new JSONObject().put("type", "input_audio").put("input_audio", new JSONObject()
                        .put("data", android.util.Base64.encodeToString(audio, android.util.Base64.NO_WRAP)).put("format", format)));
        JSONArray messages = new JSONArray().put(new JSONObject().put("role", "user").put("content", content));
        JSONObject body = new JSONObject().put("model", geminiSttModel == null || geminiSttModel.trim().isEmpty() ? model : geminiSttModel.trim())
                .put("messages", messages).put("temperature", 0);
        JSONObject m = new JSONObject(post(chatUrl, "application/json", body.toString().getBytes(StandardCharsets.UTF_8), key,
                        english ? STT_READ_TIMEOUT_MS : 120000))   // 4.4.4: a call turn doesn't wait 2 minutes
                .getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        Object c = m.opt("content");
        String t;
        if (c instanceof JSONArray) {   // some compatible servers answer with content parts
            StringBuilder sb = new StringBuilder();
            JSONArray arr = (JSONArray) c;
            for (int i = 0; i < arr.length(); i++) { JSONObject p = arr.optJSONObject(i); if (p != null) sb.append(p.optString("text", "")); }
            t = sb.toString();
        } else t = m.isNull("content") ? "" : m.optString("content", "");
        return cleanTranscript(t);
    }

    String transcribeFile(byte[] data, String filename, String mime) throws Exception {
        if (offlineNow()) throw new Exception("Offline mode is on; shared audio is transcribed when you're back online.");
        if (gemini()) {
            String m = mime == null ? "" : mime.toLowerCase(java.util.Locale.ROOT);
            if (m.startsWith("video/")) throw new Exception("Video audio isn't transcribed on Gemini.");
            String fmt = m.contains("wav") ? "wav" : m.contains("mpeg") || m.contains("mp3") ? "mp3"
                    : m.contains("/") ? m.substring(m.indexOf('/') + 1) : "mp3";
            return transcribeGemini(data, fmt);
        }
        return openAiTranscription(data, filename, mime, sttModel, false);
    }

    /** Draws an image (OpenAI-compatible /images/generations). Returns PNG bytes. */
    byte[] image(String prompt, String size) throws Exception {
        String url = chatUrl.contains("/chat/completions") ? chatUrl.replace("/chat/completions", "/images/generations") : chatUrl;
        String k = key;
        if (gemini()) {   // 4.3: pictures use OpenAI's image model, so on Gemini they need a saved OpenAI key
            if (openaiKey == null || openaiKey.trim().isEmpty()) throw new Exception(Provider.NEEDS_OPENAI_IMAGES);
            url = "https://api.openai.com/v1/images/generations";
            k = openaiKey;
        }
        JSONObject body = new JSONObject().put("model", "gpt-image-1").put("prompt", prompt).put("size", size).put("n", 1);
        JSONObject r = new JSONObject(post(url, "application/json", body.toString().getBytes(StandardCharsets.UTF_8), k));
        JSONObject d = r.getJSONArray("data").getJSONObject(0);
        if (d.has("b64_json")) return android.util.Base64.decode(d.getString("b64_json"), android.util.Base64.DEFAULT);
        try (InputStream in = new URL(d.getString("url")).openStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    /** Natural AI speech (OpenAI-compatible /audio/speech). Returns mp3 bytes. */
    byte[] speech(String text, String voice) throws Exception {
        if (!naturalVoices()) throw new Exception("Natural AI voices need OpenAI and internet; using the phone voice.");
        String url = chatUrl.contains("/chat/completions") ? chatUrl.replace("/chat/completions", "/audio/speech") : chatUrl;
        JSONObject body = new JSONObject().put("model", "gpt-4o-mini-tts").put("voice", voice)
                .put("input", text).put("response_format", "mp3")
                .put("instructions", "Speak casually and warmly, like a friend on a video call.");
        HttpURLConnection c = Net.open(url);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);   // 4.4.4
        c.setReadTimeout(60000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Authorization", "Bearer " + key.trim());
        try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
        }
        if (code >= 400) throw new Exception("HTTP " + code);
        return out.toByteArray();
    }

    /** 4.4.15: sample rate of OpenAI's raw "pcm" speech (16-bit signed little-endian, mono). */
    static final int SPEECH_PCM_RATE = 24000;

    /**
     * 4.4.15: natural AI speech as raw PCM (24 kHz mono 16-bit), handed to sink in pieces AS IT ARRIVES, so playback can
     * start on the first few hundred milliseconds of audio instead of waiting for the whole sentence's MP3. Same voice
     * and instructions as {@link #speech}. Returns the total bytes delivered; throws if nothing came.
     */
    long speechPcmStream(String text, String voice, java.util.function.Consumer<byte[]> sink, java.util.function.BooleanSupplier cancelled) throws Exception {
        if (!naturalVoices()) throw new Exception("Natural AI voices need OpenAI and internet; using the phone voice.");
        String url = chatUrl.contains("/chat/completions") ? chatUrl.replace("/chat/completions", "/audio/speech") : chatUrl;
        JSONObject body = new JSONObject().put("model", "gpt-4o-mini-tts").put("voice", voice)
                .put("input", text).put("response_format", "pcm")
                .put("instructions", "Speak casually and warmly, like a friend on a video call.");
        lastNetAt = System.currentTimeMillis();
        HttpURLConnection c = Net.open(url);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(30000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Authorization", "Bearer " + key.trim());
        try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        if (code >= 400) {
            InputStream es = c.getErrorStream();
            if (es != null) try { while (es.read(new byte[4096]) > 0) { /* drain */ } es.close(); } catch (Exception ignored) { }
            throw new Exception("HTTP " + code);
        }
        long total = 0;
        try (InputStream in = c.getInputStream()) {
            byte[] buf = new byte[4800];   // 100 ms of audio
            int carry = -1;                // an odd byte left from the last read (samples are 2 bytes)
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancelled != null && cancelled.getAsBoolean()) break;
                int start = 0;
                byte[] out;
                if (carry >= 0) {
                    out = new byte[((n + 1) / 2) * 2];
                    out[0] = (byte) carry;
                    int take = out.length - 1;
                    System.arraycopy(buf, 0, out, 1, take);
                    carry = n - take > 0 ? buf[n - 1] & 0xFF : -1;
                } else {
                    int even = n & ~1;
                    out = java.util.Arrays.copyOfRange(buf, start, even);
                    carry = n > even ? buf[n - 1] & 0xFF : -1;
                }
                if (out.length > 0) { total += out.length; sink.accept(out); }
            }
        }
        if (total == 0) throw new Exception("No audio came back");
        return total;
    }

    /** 4.4.15: the whole sentence as raw PCM (24 kHz mono), for the live stream (no MP3 to decode). */
    short[] speechPcm(String text, String voice) throws Exception {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        speechPcmStream(text, voice, b -> all.write(b, 0, b.length), null);
        byte[] b = all.toByteArray();
        short[] pcm = new short[b.length / 2];
        java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
        return pcm;
    }

    // ---- 4.4.15: a warm connection ----
    private volatile long lastNetAt, lastWarmAt;
    private static final java.util.concurrent.ExecutorService WARM = java.util.concurrent.Executors.newSingleThreadExecutor();

    /**
     * 4.4.15: opens (or refreshes) the connection to the AI service while the person is still talking, so the speech-to-
     * text upload that follows doesn't pay for DNS and the TLS handshake (0.2 to 0.8 s on mobile data, every time the
     * phone's idle connection was dropped). A tiny GET with no key; its answer is ignored. At most every 20 s.
     */
    void warmUp() {
        if (offlineNow() || !onlineConfigured() || chatUrl == null || !chatUrl.startsWith("https://")) return;
        long now = System.currentTimeMillis();
        if (now - lastNetAt < 20000 || now - lastWarmAt < 20000) return;
        lastWarmAt = now;
        String url = chatUrl;
        WARM.execute(() -> {
            HttpURLConnection c = null;
            try {
                c = Net.open(url);
                c.setConnectTimeout(5000);
                c.setReadTimeout(5000);
                c.setRequestMethod("GET");
                int code = c.getResponseCode();
                InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                if (in != null) { byte[] b = new byte[2048]; while (in.read(b) > 0) { /* drain so the connection is reused */ } in.close(); }
                lastNetAt = System.currentTimeMillis();
            } catch (Exception ignored) {
            }
        });
    }

    private String post(String url, String contentType, byte[] body) throws Exception { return post(url, contentType, body, key); }

    private String post(String url, String contentType, byte[] body, String authKey) throws Exception {
        return post(url, contentType, body, authKey, 120000);
    }

    // ---- 4.4.4: slow or patchy networks (mobile data in much of the world, high-latency links) ----
    /** Connect timeout for AI requests. 20 s (was 15) so a slow cellular handshake isn't counted as "no internet". */
    static final int CONNECT_TIMEOUT_MS = 20000;
    /** Read timeout for one spoken turn's transcription. */
    static final int STT_READ_TIMEOUT_MS = 30000;
    /** Pause before the one retry. */
    static final long RETRY_PAUSE_MS = 700;

    /**
     * 4.4.4: the connection itself failed (DNS hiccup, refused, reset, TLS handshake, connect timeout), so nothing reached
     * the server and sending again is safe. A read timeout after the request went out is NOT retried here: the server may
     * have done the work, and the user would wait twice.
     */
    static boolean transientNet(Exception e) {
        if (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException
                || e instanceof java.net.NoRouteToHostException || e instanceof javax.net.ssl.SSLHandshakeException) return true;
        String m = e == null || e.getMessage() == null ? "" : e.getMessage().toLowerCase(java.util.Locale.ROOT);
        if (e instanceof java.net.SocketTimeoutException) return m.contains("connect");
        return e instanceof java.io.IOException && (m.contains("connection reset") || m.contains("unexpected end of stream")
                || m.contains("connection abort") || m.contains("broken pipe"));
    }

    /** 4.4.4: worth one more try: a connection failure, or the server/gateway saying it's briefly unavailable. */
    static boolean retryable(Exception e) {
        String m = e == null || e.getMessage() == null ? "" : e.getMessage();
        return transientNet(e) || m.startsWith("HTTP 502") || m.startsWith("HTTP 503") || m.startsWith("HTTP 504");
    }

    /** 4.4.4: one POST with one retry on a connection failure or 502/503/504. */
    private String post(String url, String contentType, byte[] body, String authKey, int readTimeoutMs) throws Exception {
        try {
            return postOnce(url, contentType, body, authKey, readTimeoutMs);
        } catch (Exception e) {
            if (!retryable(e) || offlineNow()) throw e;
            MicDoctor.log("AI request: connection problem, trying once more");
            Thread.sleep(RETRY_PAUSE_MS);
            return postOnce(url, contentType, body, authKey, readTimeoutMs);
        }
    }

    private String postOnce(String url, String contentType, byte[] body, String authKey, int readTimeoutMs) throws Exception {
        if (offlineNow()) throw new java.io.IOException(Offline.BLOCKED);
        lastNetAt = System.currentTimeMillis();
        HttpURLConnection c = Net.open(url);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(readTimeoutMs);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", contentType);
        c.setRequestProperty("Authorization", "Bearer " + (authKey == null ? "" : authKey.trim()));
        try (OutputStream o = c.getOutputStream()) { o.write(body); }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
        }
        String text = out.toString("UTF-8");
        if (code >= 400) throw new Exception("HTTP " + code + ": " + (text.length() > 200 ? text.substring(0, 200) : text));
        return text;
    }

    private static JSONObject msg(String role, String content) {
        try {
            return new JSONObject().put("role", role).put("content", content);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** 16 kHz-style mono WAV; 4.4.2: built by SttAudio from the real rate (callers pass what they recorded at). */
    static byte[] wav(short[] pcm, int rate) { return SttAudio.wav(pcm, rate, 1); }

    // ---- 4.4.18: an answer made ready while the person is still talking (EarlyIntent) ----

    /**
     * A short spoken answer to userText with no tools, built like a quick turn but WITHOUT adding anything to the
     * conversation history (the person may still go on talking, and then it is thrown away). Returns null when the model
     * says it needs a tool, or there is nothing to say. Never runs offline or with something attached.
     */
    String draftQuick(String userText) throws Exception {
        if (userText == null || userText.trim().isEmpty() || offlineNow() || !onlineConfigured()) return null;
        // 4.4.17 agent levels: only turns that Level 1 or 2 would answer without tools get a draft (L3/L4 need tools or a plan).
        String prev;
        synchronized (this) { prev = unaddressed(previousUserTextBefore()); }
        AgentLevels.Route route = AgentLevels.route(this, userText, prev, true);
        if (route.level > AgentLevels.MAIN) return null;
        int level = route.level;
        JSONArray messages = new JSONArray();
        synchronized (this) {
            if (!pendingImages.isEmpty() || pendingText.length() > 0) return null;
            java.util.TimeZone tz = java.util.TimeZone.getDefault();
            String now = new java.text.SimpleDateFormat("EEEE, MMMM d, yyyy, h:mm a z", java.util.Locale.US)
                    .format(new java.util.Date()) + " (" + tz.getID() + ", UTC"
                    + new java.text.SimpleDateFormat("XXX", java.util.Locale.US).format(new java.util.Date()) + ")";
            messages.put(msg("system", systemPrompt
                    + AgentLevels.UNDERSTANDING
                    + localeNote()
                    + (tools != null ? tools.agencyNote() : "")
                    + (tools != null ? SelfKnowledge.promptSection(tools) + SelfCode.promptSummary(tools.context())
                            + RemoteBrain.promptSection(tools.context()) : "")
                    + TIME_NOTE
                    + (brain != null ? brain.promptSection() : "")
                    + ResponseSpeed.promptNote() + SPOKEN_STYLE + SPOKEN_NOTE
                    + QUICK_NOTE
                    + (level == AgentLevels.QUICK ? AgentLevels.QUICK_LEVEL_NOTE : "")
                    + " Right now it is " + now + "."));
            int from = Math.max(0, history.size() - 40);
            while (from > 0 && from < history.size() && !"user".equals(history.get(from).optString("role"))) from--;
            for (int i = from; i < history.size(); i++) {
                JSONObject h = history.get(i);
                if ("tool".equals(h.optString("role"))) continue;
                if (h.has("tool_calls")) {
                    String c = h.isNull("content") ? "" : h.optString("content", "").trim();
                    if (!c.isEmpty()) messages.put(msg("assistant", c));
                    continue;
                }
                messages.put(h);
            }
        }
        messages.put(msg("user", userText));
        JSONObject body = new JSONObject().put("model", AgentLevels.modelFor(this, level)).put("messages", messages);
        addOutputLimit(body, false);
        JSONObject message = turnWithLimitRetry(body, null);
        String said = message.isNull("content") ? "" : message.optString("content", "").trim();
        // [[TOOLS]] / [[UP]] / any other signal: no draft; the normal turn decides with its usual escalation.
        if (said.isEmpty() || said.startsWith("[[")) return null;
        lastDraftLevel = route.label();
        lastDraftRoute = route;
        lastDraftModel = body.optString("model");
        return said;
    }

    /** 4.4.18: a turn answered with a draft made ready early goes into the history like any other turn. */
    synchronized void noteTurn(String userText, String reply) {
        try {
            history.add(msg("user", userText));
            history.add(msg("assistant", reply));
            lastLevel = lastDraftLevel;
            AgentLevels.Route r = lastDraftRoute;
            if (r != null) AgentLevels.logLevel("spoken, early draft", r, lastDraftModel, null);   // the level line + History tag
            lastPath = lastDraftLevel + ", early draft";
            sttContextText = Ui.clip(userText, 120) + " " + Ui.clip(reply, 120);   // 4.4.17 speech-to-text context hint
        } catch (Exception ignored) { }
    }

    /** 4.4.18: the agent level the last early draft was made at. */
    volatile String lastDraftLevel = "", lastDraftModel = "";
    private volatile AgentLevels.Route lastDraftRoute;
}
