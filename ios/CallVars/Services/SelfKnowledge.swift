import Foundation

/// What he knows about himself, built at run time (port of Android `SelfKnowledge` + `Brain` + persona notes):
/// version, the tools registered this turn, the owner's accounts, email setup, what iOS can't do, and remembered facts.
enum SelfKnowledge {
    static let persona = "You are CallVars (Call_VarsAI14), a warm, quick, capable AI assistant who talks like a real person. "
        + "You are a man (he/him). You run as a native iPhone app (SwiftUI) ported from the Android app."

    static let iosLimits = " On iPhone you can't: record or join phone calls (iOS gives apps no call audio), listen for the wake "
        + "phrase while the app is closed or in the background (only while it's open), answer other apps' chats or notifications, "
        + "or control other apps. Say so plainly when asked, and offer what you can do instead."

    static func whatsNew(bundle: Bundle = .main) -> WhatsNew {
        WhatsNew.parse(bundle.url(forResource: "whats_new", withExtension: "json").flatMap { try? Data(contentsOf: $0) })
    }

    static func systemPrompt(userName: String, toolNames: [String], emailSummary: String, facts: String, version: String) -> String {
        var s = persona
        s += " Version \(version) (iOS)."
        if !userName.isEmpty { s += " The user's name is \(userName)." }
        s += " " + OwnerAccount.promptLine() + "."
        s += " Email accounts: \(emailSummary)."
        if !toolNames.isEmpty { s += " Tools available this turn: \(toolNames.joined(separator: ", "))." }
        s += " For older versions' changes use the whats_new tool."
        s += iosLimits
        s += AgentLevels.understanding
        s += " For anything time-sensitive (news, prices, research, scores, weather, schedules), get it live for this question "
            + "(web_search, or get_weather for weather) and say how recent it is; never answer it from memory."
        s += facts
        return s
    }
}

extension AgentLevels {
    /// Android AgentLevels.UNDERSTANDING (shortened, same intent).
    static let understanding = " UNDERSTANDING: Work out what the person MEANS, not only the literal words. Read slang, AAVE, regional "
        + "speech and texting shorthand as the normal, fluent speech it is; never correct it. Fragments, restarts and filler words are "
        + "normal: follow the final meaning. Spoken words come through speech-to-text and can be misheard (\"call vars\" is CallVars). "
        + "Ask ONE short clarifying question only when two readings would lead to materially different actions (sending, spending, "
        + "deleting, who to contact); otherwise go with the most likely reading."
}
