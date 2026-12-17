import Foundation

/// 4.4.26 Browser operator and Coder specialists (port of Android `BrowserOperator`). Main starts a website task with
/// browser_task and stays in the conversation; this runs it in the background in the Agent Browser:
/// observe (read_page, optionally a screenshot for a vision model) -> decide (one tool call) -> act, one action per turn.
/// Step budget 40 (25 under Max 2, 15 under Max 1); LoopGuard warns on the first loop and asks the user on the second;
/// at the step limit it asks for 15 more. Every commit-type action goes through ApprovalGate and waits for Approve/Deny
/// (10 min timeout = deny). Secrets never reach the AI: fill_login types saved logins on their own site only.
@MainActor
final class BrowserOperator: ObservableObject {
    struct Approval: Identifiable, Equatable {
        let id = UUID()
        let category: ApprovalGate.Category
        let reason: String
        let what: String
        let site: String
        let values: String
    }

    struct Question: Identifiable, Equatable {
        let id = UUID()
        let text: String
        let secret: Bool
        let elementId: Int?
    }

    enum State: String { case idle, running, paused, takenOver, waitingApproval, waitingAnswer, finished, stopped }

    @Published private(set) var state: State = .idle
    @Published private(set) var status = ""
    @Published private(set) var log: [String] = []
    @Published var approval: Approval?
    @Published var question: Question?
    @Published private(set) var task = ""
    @Published private(set) var specialist = BrowserIntent.browser

    let browser: AgentBrowser
    let logins: LoginVault
    private let ai: AIChatService
    private var guardrail = LoopGuard(LoopGuard.defaultSteps)
    private var runner: Task<Void, Never>?
    private var approvalCont: CheckedContinuation<Bool, Never>?
    private var answerCont: CheckedContinuation<String?, Never>?
    /// Called with progress lines, approval cards and questions so Main can post them to chat and speak them.
    var onNote: ((String) -> Void)?

    static let approvalTimeout: UInt64 = 10 * 60 * 1_000_000_000

    init(browser: AgentBrowser, logins: LoginVault, ai: AIChatService) {
        self.browser = browser
        self.logins = logins
        self.ai = ai
    }

    var running: Bool { [.running, .paused, .takenOver, .waitingApproval, .waitingAnswer].contains(state) }

    // MARK: Control (browser_task_control)

    func start(task: String, startURL: String?, loginId: String?, specialist: String, maxLevel: Int) -> String {
        if running { return "A website task is already running: \(self.task). Stop it first or wait." }
        self.task = task
        self.specialist = specialist == BrowserIntent.coder ? BrowserIntent.coder : BrowserIntent.browser
        guardrail = LoopGuard(LoopGuard.stepBudget(maxLevel))
        log.removeAll()
        state = .running
        status = "Starting"
        let steps = BrowserIntent.defaultSplit(task, specialist)
        runner = Task { [weak self] in
            guard let self = self else { return }
            if let u = startURL, !u.isEmpty { await self.browser.open(u) }
            for step in steps {
                let ok = await self.run(step: step, loginId: loginId)
                if !ok { break }
            }
            if self.state == .running { self.state = .finished }
        }
        return "Started in the Agent Browser (\(AgentLevels.specialistName(self.specialist)), up to \(guardrail.maxSteps) steps). "
            + "I'll post progress and ask before anything that signs in, submits, pays, sends, commits or changes an account."
    }

    func control(_ action: String) -> String {
        switch action {
        case "pause": if state == .running { state = .paused }; return "Paused."
        case "resume", "hand_back": if state == .paused || state == .takenOver { state = .running; guardrail.resetAfterUser() }; return "Resumed."
        case "take_over": state = .takenOver; return "You have the page. Say hand back when you're done."
        case "stop": stopTask(); return "Stopped."
        case "show": return "The Agent Browser tab shows the page."
        default: return "Unknown control \(action)."
        }
    }

    func statusText() -> String {
        if state == .idle { return "No website task has run yet." }
        return "Task: \(task)\nState: \(state.rawValue)\nSteps: \(guardrail.steps)/\(guardrail.maxSteps)\nNow: \(status)\nRecent:\n"
            + log.suffix(6).joined(separator: "\n")
    }

    private func stopTask() {
        runner?.cancel()
        state = .stopped
        resolveApproval(false)
        answer(nil)
    }

    // MARK: Approvals and questions (card buttons, voice, or relayed by Main only on the user's own yes)

    func resolveApproval(_ ok: Bool) {
        approval = nil
        let c = approvalCont
        approvalCont = nil
        c?.resume(returning: ok)
    }

    /// Main relays a reply; an approval only counts when the user's own latest words were a yes (ApprovalGate.userSaidYes).
    func relay(userWords: String, answerText: String?) -> String {
        if approval != nil {
            if ApprovalGate.userSaidYes(userWords) { resolveApproval(true); return "Approved." }
            if ApprovalGate.userSaidNo(userWords) { resolveApproval(false); return "Denied." }
            return "The approval needs the user's own clear yes or no; ask them."
        }
        if question != nil { answer(answerText ?? userWords); return "Answer passed on." }
        return "Nothing is waiting for an answer."
    }

    func answer(_ text: String?) {
        question = nil
        let c = answerCont
        answerCont = nil
        c?.resume(returning: text)
    }

    private func askApproval(_ a: Approval) async -> Bool {
        approval = a
        state = .waitingApproval
        onNote?("Approval needed: \(a.category.title) on \(a.site). \(a.what)\(a.values.isEmpty ? "" : "\n" + a.values)\nSay approve or deny.")
        let ok: Bool = await withCheckedContinuation { c in
            approvalCont = c
            Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: BrowserOperator.approvalTimeout)
                if self?.approval?.id == a.id { self?.resolveApproval(false) }
            }
        }
        if state == .waitingApproval { state = .running }
        return ok
    }

    private func ask(_ text: String, secret: Bool, elementId: Int?) async -> String? {
        question = Question(text: text, secret: secret, elementId: elementId)
        state = .waitingAnswer
        onNote?("Question from the Agent Browser: \(text)")
        let a: String? = await withCheckedContinuation { c in answerCont = c }
        if state == .waitingAnswer { state = .running }
        guardrail.resetAfterUser()
        return a
    }

    // MARK: The loop

    private func note(_ s: String) { status = s; log.append(s); if log.count > 200 { log.removeFirst() } }

    private func run(step: BrowserIntent.Step, loginId: String?) async -> Bool {
        let config = AppInfo.currentAIConfig()
        let vision = BrowserIntent.supportsImages(config.model)
        var messages: [ChatMessage] = [.system(systemPrompt(step: step, loginId: loginId)), .user("Task: " + step.task)]
        while !Task.isCancelled {
            while state == .paused || state == .takenOver { try? await Task.sleep(nanoseconds: 500_000_000); if Task.isCancelled { return false } }
            let obs = await browser.observe()
            let shot = vision ? await browser.screenshotDataURL() : nil
            messages.append(.user(obs.page() + "\n\nSteps left: \(guardrail.left). Choose ONE action.", images: shot.map { [$0] } ?? []))
            // Keep the context small: system, task, and the last 12 turns.
            if messages.count > 26 { messages = Array(messages.prefix(2)) + Array(messages.suffix(24)) }
            let reply: ChatProtocol.Reply
            do { reply = try await ai.chatOnce(messages: messages, tools: Self.operatorTools) } catch {
                note("AI error: \(error)")
                onNote?("The Agent Browser stopped: \(error)")
                state = .stopped
                return false
            }
            // Drop the screenshot from history once used (it's large).
            if var last = messages.popLast() { last.imageDataURLs = []; messages.append(last) }
            guard let call = reply.toolCalls.first else {
                messages.append(.assistant(reply.content))
                messages.append(.user("Use exactly one tool call per turn (finish when done)."))
                continue
            }
            messages.append(.assistant(reply.content, toolCalls: [call]))
            let (result, done) = await execute(call, obs: obs)
            messages.append(.tool(id: call.id, result))
            if done { return result.hasPrefix("Finished") }
            switch guardrail.record(LoopGuard.signature(call.name, call.arguments, obs.fingerprint)) {
            case .ok: break
            case .loopWarn: messages.append(.user("You are repeating yourself. Try something different (scroll, another element, or ask_user)."))
            case .askUser:
                let a = await ask("I'm going in circles on \(BrowserIntent.hostOf(obs.url)). What should I do?", secret: false, elementId: nil)
                messages.append(.user("The user says: \(a ?? "(no answer)")"))
            case .stepLimit:
                let a = await ask("I've used my \(guardrail.maxSteps) steps. Keep going for 15 more?", secret: false, elementId: nil)
                if let a = a, ApprovalGate.userSaidYes(a) { guardrail.extend(15) } else { note("Stopped at the step limit."); state = .stopped; return false }
            }
        }
        return false
    }

    private func execute(_ call: ToolCall, obs: AgentBrowser.Observation) async -> (String, Bool) {
        let a = call.args
        let id = a.optInt("element", -1)
        let intent = a.optString("intent")
        func gate(kind: String, values: String) async -> Bool {
            var act = await browser.describe(id, kind: kind, intent: intent)
            if kind == "type_submit" { act = act.submit(a.optBool("submit", false)) }
            let d = ApprovalGate.classify(act)
            guard d.needed else { return true }
            let ok = await askApproval(Approval(category: d.category, reason: d.reason, what: "He wants to \(d.category.verb) (\(d.reason)).",
                                                site: BrowserIntent.hostOf(obs.url), values: values))
            note(ok ? "Approved: \(d.category.title)" : "Denied: \(d.category.title)")
            return ok
        }
        switch call.name {
        case "open_url":
            await browser.open(a.optString("url"))
            note("Opened \(BrowserIntent.hostOf(browser.url))")
            return ("Opened \(browser.url)", false)
        case "read_page":
            return ("(The page is sent with your next turn.)", false)
        case "click":
            guard await gate(kind: "click", values: "") else { return ("Denied by the user. Don't retry it; finish or ask.", false) }
            let r = await browser.click(id); note(r); return (r, false)
        case "type":
            let submit = a.optBool("submit", false)
            if submit { guard await gate(kind: "type_submit", values: "\"\(a.optString("text"))\"") else { return ("Denied by the user.", false) } }
            let r = await browser.type(id, a.optString("text"), submit: submit); note(r); return (r, false)
        case "select":
            let r = await browser.select(id, a.optString("option")); note(r); return (r, false)
        case "scroll":
            let r = await browser.scroll(a.optString("direction", "down")); return (r, false)
        case "back":
            await browser.back(); return ("Went back.", false)
        case "wait":
            try? await Task.sleep(nanoseconds: UInt64(min(10, max(1, a.optInt("seconds", 2)))) * 1_000_000_000)
            return ("Waited.", false)
        case "fill_login":
            guard let login = logins.all.first(where: { $0.id == a.optString("login_id") }) else { return ("No saved login with that id. " + logins.publicList(), false) }
            let submit = a.optBool("submit", false)
            if submit {
                let ok = await askApproval(Approval(category: .signIn, reason: "sign-in form submit", what: "He wants to sign in.",
                                                    site: login.domain, values: "user \(login.masked), password ••••••••"))
                if !ok { return ("Denied by the user.", false) }
            }
            let r = await browser.fillLogin(login, password: logins.password(login.id), userId: a["username_element"]?.int,
                                            passId: a["password_element"]?.int, submit: submit)
            note(r); return (r, false)
        case "ask_user":
            let secret = a.optBool("secret", false)
            let ans = await ask(a.optString("question"), secret: secret, elementId: id >= 0 ? id : nil)
            if secret, id >= 0, let v = ans {
                // A code or answer typed straight into the field; it never reaches the AI.
                _ = await browser.type(id, v, submit: false)
                return ("The user typed the answer into element \(id).", false)
            }
            return ("The user says: \(ans ?? "(no answer)")", false)
        case "finish":
            let summary = a.optString("summary")
            note("Finished: \(summary)")
            onNote?("Website task finished: \(summary)")
            return ("Finished: \(summary)", true)
        case "upload_file":
            // TODO(iOS): WKWebView file inputs open the system picker for the user; the agent can't pick files itself.
            return ("Uploading a file needs the user: ask them to tap the file field and pick it (ask_user), then continue.", false)
        default:
            return ("Unknown tool \(call.name).", false)
        }
    }

    private func systemPrompt(step: BrowserIntent.Step, loginId: String?) -> String {
        "You are CallVars' \(AgentLevels.specialistName(step.specialist)) specialist, operating a real web browser for the user like a careful person. "
            + "Each turn you get the page (title, URL, text, numbered elements) and you reply with exactly ONE tool call. "
            + "Use element numbers from the latest page. Declare intent on every click/type (navigate, read, sign_in, submit, pay, send, commit, "
            + "delete_account, ...). The app asks the user before anything that commits something; if denied, don't retry it. "
            + "Never type passwords or card numbers yourself: use fill_login with a saved login id, or ask_user with secret=true for codes. "
            + "When the task is done (or impossible), call finish with a short summary of what happened. "
            + (loginId.map { "Saved login to use: \($0). " } ?? "")
            + logins.publicList()
            + (step.specialist == BrowserIntent.coder ? " For GitHub web edits: open the file, use the pencil/edit, change only what was asked, and commit with a clear message." : "")
    }

    static let operatorTools: [ToolSpec] = {
        func t(_ n: String, _ d: String, _ p: [String: JSONValue], _ req: [String] = []) -> ToolSpec {
            var s: [String: JSONValue] = ["type": "object", "properties": .object(p)]
            if !req.isEmpty { s["required"] = .array(req.map { .string($0) }) }
            return ToolSpec(name: n, description: d, parameters: .object(s))
        }
        let el: JSONValue = ["type": "number", "description": "Element number from the page"]
        let intent: JSONValue = ["type": "string", "description": "navigate, read, sign_in, submit, pay, send, commit, delete_account, ..."]
        return [
            t("open_url", "Open a web address", ["url": ["type": "string"]], ["url"]),
            t("read_page", "Read the page again (it is also sent every turn)", [:]),
            t("click", "Click an element", ["element": el, "intent": intent], ["element", "intent"]),
            t("type", "Type text into a field", ["element": el, "text": ["type": "string"], "submit": ["type": "boolean"], "intent": intent], ["element", "text"]),
            t("select", "Pick an option in a select", ["element": el, "option": ["type": "string"]], ["element", "option"]),
            t("scroll", "Scroll the page", ["direction": ["type": "string", "description": "up or down"]]),
            t("back", "Go back", [:]),
            t("wait", "Wait for the page", ["seconds": ["type": "number"]]),
            t("fill_login", "Fill a saved login (the app types it; you never see the password)",
              ["login_id": ["type": "string"], "username_element": el, "password_element": el, "submit": ["type": "boolean"]], ["login_id"]),
            t("ask_user", "Ask the user a question (secret=true types the answer straight into element)",
              ["question": ["type": "string"], "secret": ["type": "boolean"], "element": el], ["question"]),
            t("upload_file", "Upload a file into a file field", ["element": el]),
            t("finish", "The task is done or can't be done", ["summary": ["type": "string"]], ["summary"]),
        ]
    }()
}
