import Foundation

/// Chat with any OpenAI-compatible service (OpenAI, Gemini's OpenAI endpoint, a local server), with function tools.
/// Port of the parts of Android `AiClient` that iOS needs: the tool loop (call -> run tools -> answer, up to 8 rounds),
/// streaming replies for speaking sentence by sentence, the Agent-levels model choice, and a one-shot `chatOnce` used by
/// the Browser operator in the background (its own message list, so the main conversation keeps going).
actor AIChatService {
    struct Turn { let text: String; let route: AgentLevels.Route; let model: String }

    private let session: URLSession
    private(set) var history: [ChatMessage] = []
    private let maxRounds = 8
    private let maxHistory = 40

    init(session: URLSession = .shared) { self.session = session }

    func reset() { history.removeAll() }

    // MARK: Models per level (AgentLevels.mainModel / quickModel)

    nonisolated static func model(for level: Int, config: AIConfig, defaults: UserDefaults = .standard) -> String {
        let cap = AgentLevels.maxLevel(mode: defaults.str(Pref.agentLevelsMode, "auto"), cap: defaults.object(forKey: Pref.agentLevelsCap) as? Int ?? 4)
        guard config.isOfficialOpenAI else { return config.model }
        if min(level, cap) <= AgentLevels.quick && defaults.str(Pref.responsePreset, "balanced") != "thorough" {
            return AgentLevels.quickModelBalanced
        }
        let main = defaults.str(Pref.agentMainModel, AgentLevels.defaultMainModel)
        return main.isEmpty ? AgentLevels.defaultMainModel : main
    }

    // MARK: One conversation turn

    /// Sends the user's message with the system prompt and tools; runs tool calls; returns the final text.
    /// `onPiece` receives streamed text as it arrives (nil = no streaming).
    func send(_ text: String, system: String, tools: ToolRegistry, spoken: Bool,
              onPiece: (@Sendable (String) -> Void)? = nil) async throws -> Turn {
        let config = AppInfo.currentAIConfig()
        guard config.configured else {
            return Turn(text: "Add an AI key in Settings > AI service first (OpenAI or Gemini), then ask me again.",
                        route: AgentLevels.Route(), model: "")
        }
        let prev = history.last(where: { $0.role == "user" })?.content
        let route = AgentLevels.rules(text, prev)
        let model = AIChatService.model(for: route.level, config: config)
        let allSpecs = await tools.specs()
        let specs: [ToolSpec]
        if route.level == AgentLevels.quick { specs = [] } else {
            let names = AgentLevels.filterTools(allSpecs.map { $0.name }, route.domain.isEmpty ? nil : route.domain)
            specs = allSpecs.filter { names.contains($0.name) }
        }
        let style = spoken ? AIChatService.spokenStyle : AIChatService.typedNote
        history.append(.user(text))
        trim()
        var rounds = 0
        while true {
            rounds += 1
            let messages = [ChatMessage.system(system + style)] + history
            let reply = try await complete(config: config, model: model, messages: messages, tools: specs,
                                           stream: onPiece != nil, onPiece: onPiece)
            if reply.toolCalls.isEmpty || rounds > maxRounds {
                let finalText = reply.content.isEmpty && !reply.toolCalls.isEmpty ? "I couldn't finish that in time; try asking again in smaller steps." : reply.content
                history.append(.assistant(finalText))
                return Turn(text: finalText, route: route, model: model)
            }
            history.append(.assistant(reply.content, toolCalls: reply.toolCalls))
            for call in reply.toolCalls {
                let result = await tools.run(call.name, args: call.args, userText: text)
                history.append(.tool(id: call.id, String(result.prefix(12_000))))
            }
        }
    }

    /// One request with its own messages (Browser operator, router, planner). Not stored in `history`.
    func chatOnce(messages: [ChatMessage], tools: [ToolSpec], model: String? = nil) async throws -> ChatProtocol.Reply {
        let config = AppInfo.currentAIConfig()
        return try await complete(config: config, model: model ?? config.model, messages: messages, tools: tools, stream: false, onPiece: nil)
    }

    private func trim() {
        if history.count > maxHistory { history.removeFirst(history.count - maxHistory) }
        // Never start the window on a tool result without its call.
        while let first = history.first, first.role == "tool" { history.removeFirst() }
    }

    private func complete(config: AIConfig, model: String, messages: [ChatMessage], tools: [ToolSpec], stream: Bool,
                          onPiece: (@Sendable (String) -> Void)?) async throws -> ChatProtocol.Reply {
        guard let url = URL(string: config.chatURL) else { throw ChatProtocol.ParseError.malformed("bad chat URL") }
        var req = URLRequest(url: url, timeoutInterval: 90)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("Bearer " + config.key, forHTTPHeaderField: "Authorization")
        req.httpBody = ChatProtocol.body(config: config, model: model, messages: messages, tools: tools, stream: stream,
                                         maxTokens: stream ? 1200 : 4000)
        if stream {
            let (bytes, resp) = try await session.bytes(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            if code >= 400 {
                var body = ""
                for try await line in bytes.lines { body += line; if body.count > 2000 { break } }
                throw httpError(code, Data(body.utf8))
            }
            var acc = ChatProtocol.StreamAccumulator()
            for try await line in bytes.lines {
                if let piece = acc.feed(line: line) { onPiece?(piece) }
                if acc.done { break }
            }
            return acc.reply
        }
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code >= 400 { throw httpError(code, data) }
        return try ChatProtocol.parse(data)
    }

    private func httpError(_ code: Int, _ data: Data) -> ChatProtocol.ParseError {
        let msg = JSONValue.parse(data)?["error"]?.optString("message") ?? ""
        return .http(code, String(msg.prefix(200)))
    }

    // Same instructions as Android AiClient.TYPED_NOTE / SPOKEN_STYLE (shortened).
    static let typedNote = " This message was TYPED in the chat screen, where your full answer is shown as text: use Markdown "
        + "(headings, lists, code blocks) when it helps."
    static let spokenStyle = " This message was SPOKEN on a call and your reply is spoken aloud: no lists, markdown, URLs or "
        + "emoji; short natural sentences, like a person on the phone."
}
