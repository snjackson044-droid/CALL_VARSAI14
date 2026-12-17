import Foundation
import SwiftUI
import UIKit

/// The app's shared state (Android: MainActivity's fields + CallVarsApp). One instance, injected as an EnvironmentObject.
@MainActor
final class AppModel: ObservableObject {
    enum Tab: Hashable { case chat, call, browser, live, more }

    struct ChatLine: Identifiable, Equatable {
        let id = UUID()
        var role: String      // user | assistant | note
        var text: String
        var level: String = ""
    }

    struct Confirmation: Identifiable {
        let id = UUID()
        let title: String, message: String, action: String
        let done: (Bool) -> Void
    }

    @Published var selectedTab: Tab = .chat
    @Published var lines: [ChatLine] = []
    @Published var thinking = false
    @Published var confirmation: Confirmation?
    @Published var callActive = false
    @Published var captions = ""

    let keychain = KeychainStore.shared
    let defaults = UserDefaults.standard
    let memory = MemoryStore()
    let emailStore = EmailStore()
    let loginVault = LoginVault()
    let ai = AIChatService()
    let agentBrowser = AgentBrowser()
    let speech = SpeechOutput()
    let recognizer = SpeechRecognizer()
    let wakeListener = WakeWordListener()
    let simli = SimliFaceController()
    lazy var browserOperator = BrowserOperator(browser: agentBrowser, logins: loginVault, ai: ai)
    lazy var tools = ToolRegistry(app: self)
    lazy var googleSignIn = GoogleSignInService(store: emailStore)
    let whatsNew = SelfKnowledge.whatsNew()
    private var chatConversation: String?
    private var spokenBuffer = ""

    var maxLevel: Int {
        AgentLevels.maxLevel(mode: defaults.str(Pref.agentLevelsMode, "auto"), cap: defaults.object(forKey: Pref.agentLevelsCap) as? Int ?? 4)
    }

    init() {
        emailStore.migrateOwnerAccount()
        browserOperator.onNote = { [weak self] note in
            guard let self = self else { return }
            self.lines.append(ChatLine(role: "note", text: note))
            if self.callActive { self.speech.speak(note) }
        }
        let last = defaults.str(Pref.lastSeenVersion)
        if let notice = whatsNew.upgradeNotice(currentVersion: AppInfo.version, lastSeen: last) {
            lines.append(ChatLine(role: "assistant", text: notice))
        }
        defaults.set(AppInfo.version, forKey: Pref.lastSeenVersion)
    }

    func systemPrompt() -> String {
        SelfKnowledge.systemPrompt(userName: defaults.str(Pref.userName), toolNames: tools.specs().map { $0.name },
                                   emailSummary: emailStore.summary(), facts: memory.factsPrompt(), version: AppInfo.version)
    }

    /// Asks the user on screen (Android `Approvals`): a yes/no sheet; blocks the tool until they tap.
    func confirm(title: String, message: String, action: String) async -> Bool {
        await withCheckedContinuation { c in
            confirmation = Confirmation(title: title, message: message, action: action) { ok in c.resume(returning: ok) }
        }
    }

    // MARK: Typed chat

    func send(_ text: String, spoken: Bool = false) async {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return }
        // A spoken/typed yes or no answers a pending Agent Browser card directly on the phone (never via the AI).
        if browserOperator.approval != nil {
            if ApprovalGate.userSaidYes(t) { lines.append(ChatLine(role: "user", text: t)); browserOperator.resolveApproval(true); return }
            if ApprovalGate.userSaidNo(t) { lines.append(ChatLine(role: "user", text: t)); browserOperator.resolveApproval(false); return }
        }
        if browserOperator.question?.secret == true {
            // A spoken code goes straight into the page and never reaches the AI.
            lines.append(ChatLine(role: "user", text: "••••"))
            browserOperator.answer(t)
            return
        }
        if chatConversation == nil { chatConversation = memory.startConversation(kind: spoken ? "call" : "chat") }
        lines.append(ChatLine(role: "user", text: t))
        memory.append(chatConversation!, role: "user", text: t)
        thinking = true
        defer { thinking = false }
        let index = lines.count
        lines.append(ChatLine(role: "assistant", text: ""))
        spokenBuffer = ""
        do {
            let turn = try await ai.send(t, system: systemPrompt(), tools: tools, spoken: spoken, onPiece: { [weak self] piece in
                Task { @MainActor in
                    guard let self = self, index < self.lines.count else { return }
                    self.lines[index].text += piece
                    if spoken {
                        self.spokenBuffer += piece
                        let (sentences, rest) = ChatProtocol.takeSentences(self.spokenBuffer)
                        self.spokenBuffer = rest
                        sentences.forEach { self.speech.speak($0) }
                        self.captions = self.lines[index].text
                    }
                }
            })
            if index < lines.count {
                lines[index].text = turn.text
                lines[index].level = turn.route.label
            }
            if spoken && !spokenBuffer.trimmingCharacters(in: .whitespaces).isEmpty { speech.speak(spokenBuffer) }
            memory.append(chatConversation!, role: "assistant", text: turn.text, level: turn.route.label)
        } catch {
            if index < lines.count { lines[index].text = "Something went wrong: \(error)" }
        }
    }

    func newChat() {
        Task { await ai.reset() }
        lines.removeAll()
        chatConversation = nil
    }

    // MARK: Voice call (Android LiveConversation, turn-taking version)

    func startCall() async {
        guard await SpeechRecognizer.requestPermissions() else {
            lines.append(ChatLine(role: "note", text: "CallVars needs the microphone and speech recognition for calls. Turn them on in Settings > CallVars."))
            return
        }
        wakeListener.stop()
        callActive = true
        chatConversation = nil
        recognizer.silenceWait = defaults.object(forKey: Pref.silenceWait) as? Double ?? 0.5
        do {
            try recognizer.start { [weak self] heard in
                guard let self = self else { return }
                if self.speech.speaking { self.speech.stop() }   // talking over him stops him (barge-in)
                Task { await self.send(heard, spoken: true) }
            }
        } catch {
            callActive = false
            lines.append(ChatLine(role: "note", text: error.localizedDescription))
        }
    }

    func endCall() {
        recognizer.stop()
        speech.stop()
        callActive = false
        captions = ""
        startWakeIfEnabled()
    }

    func startWakeIfEnabled() {
        guard defaults.bool(forKey: Pref.wakeEnabled), !callActive else { wakeListener.stop(); return }
        wakeListener.phrase = WakeWord.phrase(defaults.string(forKey: Pref.wakePhrase))
        wakeListener.start { [weak self] rest in
            guard let self = self else { return }
            self.selectedTab = .call
            Task {
                await self.startCall()
                if !rest.isEmpty && !WakeWord.asksCanYouHear(rest) { await self.send(rest, spoken: true) }
                else { self.speech.speak("Yeah, I'm here.") }
            }
        }
    }
}
