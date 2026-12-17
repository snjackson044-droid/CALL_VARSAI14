import Foundation

/// Which AI service runs his brain (ported from Android `Provider.java`): OpenAI (or any OpenAI-compatible service)
/// or Google Gemini through its OpenAI-compatible endpoint. Same preference keys and secret names as Android, so a
/// KeyVault import from the phone fills them in.
struct AIConfig: Equatable {
    static let openai = "openai", gemini = "gemini"
    static let geminiURL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
    static let geminiModelDefault = "gemini-2.5-flash"
    static let openaiURLDefault = "https://api.openai.com/v1/chat/completions"
    static let openaiModelDefault = "gpt-4o-mini"
    static let needsOpenAIImages = "Drawing pictures uses OpenAI's image model, and his brain is on Gemini right now. "
        + "To draw, add an OpenAI key in Settings (AI service), or switch the provider back to OpenAI."

    // Preference keys (Android "callvars" SharedPreferences names).
    static let prefProvider = "provider", prefURL = "url", prefModel = "model", prefGeminiModel = "gemini_model"
    // Secret names (Android Secrets.*).
    static let secretOpenAI = "key", secretGemini = "gemini_key", secretGitHub = "github_token", secretMailPass = "mail_pass"

    var provider: String
    var chatURL: String
    var key: String
    var model: String
    /// The OpenAI key when the OpenAI URL is the official one (drawing pictures, ChatGPT second opinion).
    var openaiKey: String

    var isGemini: Bool { provider == AIConfig.gemini }
    var isOfficialOpenAI: Bool { !isGemini && chatURL.contains("api.openai.com") }
    var configured: Bool { !key.jTrim.isEmpty && !chatURL.isEmpty }

    /// Provider.apply: points the client at the chosen service with the saved keys and models.
    static func resolve(provider: String?, openaiURL: String?, openaiKey: String?, geminiKey: String?,
                        model: String?, geminiModel: String?) -> AIConfig {
        let url = (openaiURL ?? "").jTrim.isEmpty ? openaiURLDefault : openaiURL!.jTrim
        let oKey = (openaiKey ?? "").jTrim
        let officialKey = url.contains("api.openai.com") ? oKey : ""
        if provider == gemini {
            let gm = (geminiModel ?? "").jTrim
            return AIConfig(provider: gemini, chatURL: geminiURL, key: (geminiKey ?? "").jTrim,
                            model: gm.isEmpty ? geminiModelDefault : gm, openaiKey: officialKey)
        }
        let m = (model ?? "").jTrim
        return AIConfig(provider: openai, chatURL: url, key: oKey, model: m.isEmpty ? openaiModelDefault : m, openaiKey: officialKey)
    }

    /// Short label for status lines: "OpenAI (gpt-4o-mini)" / "Gemini (gemini-2.5-flash)".
    var label: String {
        (isGemini ? "Gemini" : (chatURL.contains("api.openai.com") ? "OpenAI" : "your AI service")) + " (\(model))"
    }

    /// Gemini's function declarations accept a subset of JSON Schema: no additionalProperties, and an object's
    /// properties may not be empty (Provider.geminiSafe).
    static func geminiSafe(_ tools: [JSONValue]) -> [JSONValue] {
        tools.map { tool -> JSONValue in
            guard var t = tool.object, var f = t["function"]?.object, let params = f["parameters"] else { return tool }
            let cleaned = clean(params, parentIsProperties: false)
            if let props = cleaned["properties"]?.object, !props.isEmpty { f["parameters"] = cleaned } else { f.removeValue(forKey: "parameters") }
            t["function"] = .object(f)
            return .object(t)
        }
    }

    private static func clean(_ v: JSONValue, parentIsProperties: Bool) -> JSONValue {
        switch v {
        case .object(var o):
            o.removeValue(forKey: "additionalProperties")
            for (k, child) in o {
                if case .object = child {
                    var c = clean(child, parentIsProperties: k == "properties")
                    // An object-typed property with no properties of its own becomes a free-form string (JSON text).
                    if parentIsProperties, c["type"]?.string == "object", c["properties"] == nil, var co = c.object {
                        co["type"] = .string("string")
                        co["description"] = .string((co["description"]?.string ?? "") + " (as JSON text)")
                        c = .object(co)
                    }
                    o[k] = c
                } else if case .array(let a) = child {
                    o[k] = .array(a.map { $0.object != nil ? clean($0, parentIsProperties: false) : $0 })
                }
            }
            return .object(o)
        default:
            return v
        }
    }
}

/// One chat message in the OpenAI-compatible format both providers speak.
struct ChatMessage: Equatable {
    var role: String
    var content: String
    /// JPEG data URLs ("data:image/jpeg;base64,...") for vision turns (Agent Browser screenshots, camera).
    var imageDataURLs: [String] = []
    var toolCalls: [ToolCall] = []
    var toolCallId: String?

    static func system(_ s: String) -> ChatMessage { ChatMessage(role: "system", content: s) }
    static func user(_ s: String, images: [String] = []) -> ChatMessage { ChatMessage(role: "user", content: s, imageDataURLs: images) }
    static func assistant(_ s: String, toolCalls: [ToolCall] = []) -> ChatMessage { ChatMessage(role: "assistant", content: s, toolCalls: toolCalls) }
    static func tool(id: String, _ result: String) -> ChatMessage { ChatMessage(role: "tool", content: result, toolCallId: id) }

    var json: JSONValue {
        var o: [String: JSONValue] = ["role": .string(role)]
        if imageDataURLs.isEmpty {
            o["content"] = toolCalls.isEmpty || !content.isEmpty ? .string(content) : .null
        } else {
            var parts: [JSONValue] = [["type": "text", "text": .string(content)]]
            for u in imageDataURLs { parts.append(["type": "image_url", "image_url": ["url": .string(u)]]) }
            o["content"] = .array(parts)
        }
        if !toolCalls.isEmpty { o["tool_calls"] = .array(toolCalls.map { $0.json }) }
        if let id = toolCallId { o["tool_call_id"] = .string(id) }
        return .object(o)
    }
}

struct ToolCall: Equatable {
    var id: String
    var name: String
    var arguments: String

    var json: JSONValue { ["id": .string(id), "type": "function", "function": ["name": .string(name), "arguments": .string(arguments)]] }
    var args: JSONValue { JSONValue.parse(arguments) ?? .object([:]) }
}

/// A tool the AI may call (OpenAI "function" tool).
struct ToolSpec: Equatable {
    var name: String
    var description: String
    var parameters: JSONValue

    var json: JSONValue { ["type": "function", "function": ["name": .string(name), "description": .string(description), "parameters": parameters]] }

    /// Shorthand for an object schema with string properties.
    static func strings(_ name: String, _ description: String, _ props: [(String, String)], required: [String] = []) -> ToolSpec {
        var p: [String: JSONValue] = [:]
        for (k, d) in props { p[k] = ["type": "string", "description": .string(d)] }
        var schema: [String: JSONValue] = ["type": "object", "properties": .object(p)]
        if !required.isEmpty { schema["required"] = .array(required.map { .string($0) }) }
        return ToolSpec(name: name, description: description, parameters: .object(schema))
    }
}

enum ChatProtocol {
    /// The request body for /chat/completions.
    static func body(config: AIConfig, model: String? = nil, messages: [ChatMessage], tools: [ToolSpec], stream: Bool,
                     maxTokens: Int? = nil) -> Data {
        var o: [String: JSONValue] = [
            "model": .string(model ?? config.model),
            "messages": .array(messages.map { $0.json }),
        ]
        if !tools.isEmpty {
            let t = tools.map { $0.json }
            o["tools"] = .array(config.isGemini ? AIConfig.geminiSafe(t) : t)
            o["tool_choice"] = "auto"
        }
        if stream { o["stream"] = true }
        if let m = maxTokens {
            // OpenAI's newer models take max_completion_tokens; Gemini's OpenAI endpoint takes max_tokens.
            o[config.isOfficialOpenAI ? "max_completion_tokens" : "max_tokens"] = .number(Double(m))
        }
        return (try? JSONEncoder().encode(JSONValue.object(o))) ?? Data()
    }

    struct Reply: Equatable {
        var content: String
        var toolCalls: [ToolCall]
        var finishReason: String
    }

    enum ParseError: Error, Equatable, CustomStringConvertible {
        case http(Int, String)
        case malformed(String)
        var description: String {
            switch self {
            case .http(let code, let msg): return "HTTP \(code)" + (msg.isEmpty ? "" : ": " + msg)
            case .malformed(let m): return "Unexpected reply: " + m
            }
        }
    }

    /// Parses a non-streaming reply.
    static func parse(_ data: Data) throws -> Reply {
        guard let j = JSONValue.parse(data) else { throw ParseError.malformed(String(decoding: data.prefix(200), as: UTF8.self)) }
        if let err = j["error"] {
            throw ParseError.http(err.optInt("code", 0), err.optString("message"))
        }
        guard let choice = j["choices"]?[0], let msg = choice["message"] else { throw ParseError.malformed("no choices") }
        var calls: [ToolCall] = []
        for c in msg["tool_calls"]?.array ?? [] {
            calls.append(ToolCall(id: c.optString("id"), name: c["function"]?.optString("name") ?? "",
                                  arguments: c["function"]?.optString("arguments") ?? "{}"))
        }
        return Reply(content: msg.optString("content"), toolCalls: calls, finishReason: choice.optString("finish_reason"))
    }

    /// Reads OpenAI-style SSE lines ("data: {...}") and merges the deltas, tool-call pieces included (same merge as
    /// Android AiClient's stream reader).
    struct StreamAccumulator {
        private(set) var content = ""
        private(set) var calls: [Int: ToolCall] = [:]
        private(set) var finishReason = ""
        private(set) var done = false

        /// Feeds one line; returns the new text piece, if any (for speaking sentence by sentence).
        mutating func feed(line: String) -> String? {
            let l = line.jTrim
            guard l.hasPrefix("data:") else { return nil }
            let payload = l.jSub(5).jTrim
            if payload == "[DONE]" { done = true; return nil }
            guard let j = JSONValue.parse(payload), let choice = j["choices"]?[0] else { return nil }
            if let fr = choice["finish_reason"]?.string { finishReason = fr }
            guard let d = choice["delta"] else { return nil }
            for tc in d["tool_calls"]?.array ?? [] {
                let idx = tc.optInt("index", 0)
                var call = calls[idx] ?? ToolCall(id: "", name: "", arguments: "")
                if let id = tc["id"]?.string { call.id = id }
                if let f = tc["function"] {
                    if let n = f["name"]?.string { call.name += n }
                    if let a = f["arguments"]?.string { call.arguments += a }
                }
                calls[idx] = call
            }
            if let piece = d["content"]?.string, !piece.isEmpty { content += piece; return piece }
            return nil
        }

        var reply: Reply {
            Reply(content: content, toolCalls: calls.keys.sorted().compactMap { calls[$0] }, finishReason: finishReason)
        }
    }

    private static let sentenceEnd = Rx("[.!?\u{2026}](\\s|$)")

    /// Splits streamed text into speakable sentences: returns the complete sentences and the leftover.
    static func takeSentences(_ buffer: String) -> (sentences: [String], rest: String) {
        var out: [String] = []
        var rest = buffer
        while let m = sentenceEnd.firstMatch(rest), m.endOffset > 0 {
            let s = rest.jSub(0, m.endOffset).jTrim
            if !s.isEmpty { out.append(s) }
            rest = rest.jSub(m.endOffset)
        }
        return (out, rest)
    }
}
