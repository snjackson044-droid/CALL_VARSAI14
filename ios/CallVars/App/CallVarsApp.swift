import SwiftUI
import UIKit
import AppIntents

@main
struct CallVarsApp: App {
    @StateObject private var model = AppModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
                .onChange(of: phase) { _, p in
                    // iOS allows the wake word only while the app is open (see FEATURES.md).
                    if p == .active { model.startWakeIfEnabled() } else if p == .background { model.wakeListener.stop() }
                }
                .onOpenURL { url in
                    // callvars://ask?q=...  (App Intent / Shortcuts hand-off)
                    if url.host == "ask", let q = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "q" })?.value {
                        model.selectedTab = .chat
                        Task { await model.send(q) }
                    }
                }
        }
    }
}

/// "Hey Siri, ask CallVars ..." — the iOS replacement for being the phone's default assistant (Android `Listening`).
struct AskCallVarsIntent: AppIntent {
    static var title: LocalizedStringResource = "Ask CallVars"
    static var description = IntentDescription("Opens CallVars and asks him your question.")
    static var openAppWhenRun = true

    @Parameter(title: "Question") var question: String

    @MainActor
    func perform() async throws -> some IntentResult {
        if let url = URL(string: "callvars://ask?q=" + (question.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? "")) {
            _ = await UIApplication.shared.open(url)
        }
        return .result()
    }
}

struct CallVarsShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: AskCallVarsIntent(), phrases: ["Ask \(.applicationName)", "Talk to \(.applicationName)"],
                    shortTitle: "Ask CallVars", systemImageName: "waveform")
    }
}
