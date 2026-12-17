import XCTest
#if canImport(CallVarsCore)
@testable import CallVarsCore
#else
@testable import CallVars
#endif

/// iOS-only logic tests: wake word, chat protocol, provider config, what's new.
final class CoreLogicTests: XCTestCase {
    func testWakeWordMatchesSoundAlikes() {
        let p = WakeWord.defaultPhrase
        XCTAssertTrue(WakeWord.matches("hey call vars", p))
        XCTAssertTrue(WakeWord.matches("Hey Carl Bars what's up", p))
        XCTAssertTrue(WakeWord.matches("okay cole vars", p))
        XCTAssertTrue(WakeWord.matches("call the vars can you hear me", p))
        XCTAssertFalse(WakeWord.matches("what's for dinner tonight", p))
        XCTAssertTrue(WakeWord.asksCanYouHear("can you hear me?"))
        XCTAssertEqual(1, WakeWord.levenshtein("vars", "bars"))
        XCTAssertTrue(WakeWord.grammar(p).contains("hey call bars"))
    }

    func testProviderResolveAndLabel() {
        let o = AIConfig.resolve(provider: "openai", openaiURL: "", openaiKey: " sk-x ", geminiKey: "g", model: "", geminiModel: "")
        XCTAssertEqual(AIConfig.openaiURLDefault, o.chatURL)
        XCTAssertEqual("sk-x", o.key)
        XCTAssertEqual("OpenAI (gpt-4o-mini)", o.label)
        XCTAssertTrue(o.isOfficialOpenAI)
        let g = AIConfig.resolve(provider: "gemini", openaiURL: nil, openaiKey: "sk-x", geminiKey: "gk", model: nil, geminiModel: nil)
        XCTAssertEqual(AIConfig.geminiURL, g.chatURL)
        XCTAssertEqual("gk", g.key)
        XCTAssertEqual("sk-x", g.openaiKey)
        XCTAssertEqual("Gemini (gemini-2.5-flash)", g.label)
        let local = AIConfig.resolve(provider: "openai", openaiURL: "http://192.168.1.5:1234/v1/chat/completions", openaiKey: "k",
                                     geminiKey: nil, model: "llama", geminiModel: nil)
        XCTAssertEqual("", local.openaiKey)
        XCTAssertEqual("your AI service (llama)", local.label)
    }

    func testGeminiSafeDropsAdditionalPropertiesAndEmptyParams() {
        let tools: [JSONValue] = [
            ["type": "function", "function": ["name": "a", "parameters": ["type": "object", "additionalProperties": false,
                "properties": ["files": ["type": "object", "description": "d"], "x": ["type": "string"]]]]],
            ["type": "function", "function": ["name": "b", "parameters": ["type": "object", "properties": [:]]]],
        ]
        let out = AIConfig.geminiSafe(tools)
        let p = out[0]["function"]?["parameters"]
        XCTAssertNil(p?["additionalProperties"])
        XCTAssertEqual("string", p?["properties"]?["files"]?["type"]?.string)
        XCTAssertEqual("d (as JSON text)", p?["properties"]?["files"]?["description"]?.string)
        XCTAssertNil(out[1]["function"]?["parameters"])
    }

    func testChatBodyAndParse() throws {
        let cfg = AIConfig.resolve(provider: "openai", openaiURL: nil, openaiKey: "k", geminiKey: nil, model: "gpt-4o", geminiModel: nil)
        let body = ChatProtocol.body(config: cfg, messages: [.system("s"), .user("hi")],
                                     tools: [ToolSpec.strings("web_search", "Search", [("query", "q")], required: ["query"])], stream: false, maxTokens: 100)
        let j = JSONValue.parse(body)!
        XCTAssertEqual("gpt-4o", j["model"]?.string)
        XCTAssertEqual("auto", j["tool_choice"]?.string)
        XCTAssertEqual(100, j["max_completion_tokens"]?.int)
        XCTAssertEqual("web_search", j["tools"]?[0]?["function"]?["name"]?.string)
        let reply = try ChatProtocol.parse(Data("""
        {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
        "tool_calls":[{"id":"c1","type":"function","function":{"name":"web_search","arguments":"{\\"query\\":\\"flint weather\\"}"}}]}}]}
        """.utf8))
        XCTAssertEqual("tool_calls", reply.finishReason)
        XCTAssertEqual("flint weather", reply.toolCalls[0].args["query"]?.string)
        XCTAssertThrowsError(try ChatProtocol.parse(Data("{\"error\":{\"code\":401,\"message\":\"bad key\"}}".utf8)))
    }

    func testStreamAccumulatorMergesToolCallPieces() {
        var acc = ChatProtocol.StreamAccumulator()
        XCTAssertEqual("Hel", acc.feed(line: "data: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}"))
        _ = acc.feed(line: "data: {\"choices\":[{\"delta\":{\"content\":\"lo.\"}}]}")
        _ = acc.feed(line: "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"c1\",\"function\":{\"name\":\"git\",\"arguments\":\"{\\\"a\\\"\"}}]}}]}")
        _ = acc.feed(line: "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"name\":\"hub\",\"arguments\":\":1}\"}}]},\"finish_reason\":\"tool_calls\"}]}")
        _ = acc.feed(line: "data: [DONE]")
        XCTAssertTrue(acc.done)
        XCTAssertEqual("Hello.", acc.reply.content)
        XCTAssertEqual("github", acc.reply.toolCalls[0].name)
        XCTAssertEqual(1, acc.reply.toolCalls[0].args["a"]?.int)
        let (s, rest) = ChatProtocol.takeSentences("One. Two! Thr")
        XCTAssertEqual(["One.", "Two!"], s)
        XCTAssertEqual("Thr", rest)
    }

    func testWhatsNewText() {
        let w = WhatsNew.parse(Data("{\"versions\":[{\"version\":\"4.4.27\",\"date\":\"2026-12-16\",\"changes\":[\"Uses 045\"]},{\"version\":\"4.4.26\",\"changes\":[\"Agent Browser\"]}]}".utf8))
        XCTAssertEqual(2, w.versions.count)
        let t = w.text(currentVersion: "4.4.27", version: nil, max: 3)
        XCTAssertTrue(t.contains("4.4.27 (2026-12-16):\n- Uses 045"))
        XCTAssertTrue(w.text(currentVersion: "4.4.27", version: "9.9", max: 3).contains("isn't in the bundled changelog"))
        XCTAssertNil(w.upgradeNotice(currentVersion: "4.4.27", lastSeen: ""))
        XCTAssertEqual("I just got upgraded to 4.4.27: Uses 045", w.upgradeNotice(currentVersion: "4.4.27", lastSeen: "4.4.26"))
        XCTAssertEqual(WhatsNew.empty, WhatsNew.parse(Data("nope".utf8)))
    }

    /// The bundled changelog resource parses and starts with the iOS entry.
    func testBundledWhatsNewParses() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("CallVars/Resources/whats_new.json")
        let w = WhatsNew.parse(try Data(contentsOf: url))
        XCTAssertFalse(w.versions.isEmpty)
        XCTAssertEqual("4.4.27", w.versions[0].version)
    }

    func testAgentLevelsToolFilter() {
        let all = ["web_search", "github", "browser_task", "remember", "list_emails"]
        XCTAssertEqual(["web_search", "github", "remember"], AgentLevels.filterTools(all, "code"))
        XCTAssertEqual(all, AgentLevels.filterTools(all, nil))
        XCTAssertEqual("what's new", AgentLevels.unaddressed("Hey CallVars, what's new"))
    }
}
