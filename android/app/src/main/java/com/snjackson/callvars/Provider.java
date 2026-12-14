package com.snjackson.callvars;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;

/**
 * 4.3: which AI service runs his brain. OpenAI (or any OpenAI-compatible service) or Google Gemini through its
 * OpenAI-compatible endpoint. On Gemini, chat, tools and pictures he looks at go to Gemini; calls are written down by
 * sending each turn's audio to Gemini as input_audio; he speaks with the phone's voice. Drawing pictures and the
 * ChatGPT second opinion need an OpenAI key and say so politely when there isn't one.
 */
final class Provider {
    static final String OPENAI = "openai", GEMINI = "gemini";
    static final String GEMINI_URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
    static final String GEMINI_MODEL_DEFAULT = "gemini-2.5-flash";
    static final String GEMINI_STT_DEFAULT = "gemini-2.5-flash";
    static final String NEEDS_OPENAI_IMAGES = "Drawing pictures uses OpenAI's image model, and his brain is on Gemini right now. "
            + "To draw, add an OpenAI key in Settings (AI service), or switch the provider back to OpenAI.";

    private Provider() {}

    static boolean gemini(SharedPreferences p) { return GEMINI.equals(p.getString("provider", OPENAI)); }

    /** Points an AiClient at the chosen service with the saved keys and models. */
    static void apply(AiClient ai, SharedPreferences p) {
        AgentLevels.load(p);   // 4.4.17: level settings wherever an AI client is set up (app, services, workers)
        String openaiUrl = p.getString("url", "https://api.openai.com/v1/chat/completions");
        String openaiKey = Secrets.read(p, Secrets.OPENAI_KEY);   // 4.4.3: encrypted store
        ai.provider = gemini(p) ? GEMINI : OPENAI;
        ai.openaiKey = openaiUrl.contains("api.openai.com") ? openaiKey : "";
        ai.geminiSttModel = p.getString("gemini_stt_model", GEMINI_STT_DEFAULT);
        if (gemini(p)) {
            ai.key = Secrets.read(p, Secrets.GEMINI_KEY);
            ai.chatUrl = GEMINI_URL;
            String m = p.getString("gemini_model", GEMINI_MODEL_DEFAULT).trim();
            ai.model = m.isEmpty() ? GEMINI_MODEL_DEFAULT : m;
        } else {
            ai.key = openaiKey;
            ai.chatUrl = openaiUrl;
            ai.model = p.getString("model", "gpt-4o-mini");
        }
    }

    /** Short label for status lines: "OpenAI (gpt-4o-mini)" / "Gemini (gemini-2.5-flash)". */
    static String label(AiClient ai) {
        return (ai.gemini() ? "Gemini" : ai.chatUrl != null && ai.chatUrl.contains("api.openai.com") ? "OpenAI" : "your AI service")
                + " (" + ai.model + ")";
    }

    /**
     * Gemini's function declarations accept a subset of JSON Schema: no additionalProperties, and an object's
     * properties may not be empty. Returns a cleaned copy of the tool list.
     */
    static JSONArray geminiSafe(JSONArray tools) throws Exception {
        JSONArray out = new JSONArray(tools.toString());
        for (int i = 0; i < out.length(); i++) {
            JSONObject f = out.getJSONObject(i).optJSONObject("function");
            if (f == null) continue;
            JSONObject params = f.optJSONObject("parameters");
            if (params == null) continue;
            clean(params);
            JSONObject props = params.optJSONObject("properties");
            if (props == null || props.length() == 0) f.remove("parameters");
        }
        return out;
    }

    private static void clean(JSONObject o) throws Exception {
        o.remove("additionalProperties");
        Iterator<String> it = o.keys();
        java.util.List<String> keys = new java.util.ArrayList<>();
        while (it.hasNext()) keys.add(it.next());
        for (String k : keys) {
            Object v = o.opt(k);
            if (v instanceof JSONObject) {
                JSONObject child = (JSONObject) v;
                clean(child);
                // An object-typed property with no properties of its own becomes a free-form string (JSON text).
                if ("object".equals(child.optString("type")) && !"properties".equals(k) && child.optJSONObject("properties") == null
                        && isPropertySchema(o, k)) {
                    child.put("type", "string");
                    child.put("description", child.optString("description", "") + " (as JSON text)");
                }
            } else if (v instanceof JSONArray) {
                JSONArray a = (JSONArray) v;
                for (int i = 0; i < a.length(); i++) if (a.opt(i) instanceof JSONObject) clean(a.getJSONObject(i));
            }
        }
    }

    /** True when o is a "properties" map (so key k names a parameter), not a schema keyword. */
    private static boolean isPropertySchema(JSONObject parent, String k) {
        return !("items".equals(k) || "parameters".equals(k));
    }
}
