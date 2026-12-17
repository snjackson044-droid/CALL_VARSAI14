import Foundation

/// Plain settings (Android "callvars" SharedPreferences) live in UserDefaults and are read in views with @AppStorage
/// using these same key names. No secret ever goes here (see KeychainStore).
enum Pref {
    static let provider = AIConfig.prefProvider          // "openai" | "gemini"
    static let url = AIConfig.prefURL                    // OpenAI-compatible chat URL
    static let model = AIConfig.prefModel
    static let geminiModel = AIConfig.prefGeminiModel
    static let userName = "user_name"
    static let wakePhrase = "wake_phrase"
    static let wakeEnabled = "wake_enabled"
    static let voiceId = "voice_id"
    static let speechRate = "speech_rate"
    static let responsePreset = "response_preset"         // fast | balanced | thorough
    static let silenceWait = "silence_wait"               // seconds, 0.30-2.00
    static let agentLevelsMode = AgentLevels.prefMode     // auto | cap
    static let agentLevelsCap = AgentLevels.prefCap
    static let agentMainModel = AgentLevels.prefMainModel
    static let browserDesktop = "browser_desktop_ua"
    static let googleSearchCx = "google_search_cx"
    static let faceOn = "face_on"
    static let faceMode = "face_mode"                     // FaceMode.layered | .simli
    static let simliFaceId = "simli_face_id"
    static let hologram = "face_hologram"
    static let hologramMirror = "face_hologram_mirror"
    static let githubRepo = "github_repo"
    static let mailUser = "mail_user"
    static let autoReplyAddress = "email_ar_address"
    static let lastSeenVersion = "whats_new_last_seen"
    static let googleIOSClientId = "google_ios_client_id" // optional override of Info.plist GOOGLE_IOS_CLIENT_ID
}

extension UserDefaults {
    func str(_ key: String, _ fallback: String = "") -> String { string(forKey: key) ?? fallback }
}

enum AppInfo {
    static var version: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "4.4.27" }
    static var build: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "1" }

    /// The iOS OAuth client id for Google sign-in (Google Cloud project "callvars" > Credentials > iOS client, bundle id
    /// com.snjackson.callvars). Not a secret, but not created yet: empty until Saul adds one (see docs/FEATURES.md).
    static var googleClientId: String {
        let override = UserDefaults.standard.str(Pref.googleIOSClientId).trimmingCharacters(in: .whitespaces)
        if !override.isEmpty { return override }
        return (Bundle.main.object(forInfoDictionaryKey: "GOOGLE_IOS_CLIENT_ID") as? String ?? "").trimmingCharacters(in: .whitespaces)
    }

    static func currentAIConfig(_ d: UserDefaults = .standard, _ k: KeychainStore = .shared) -> AIConfig {
        AIConfig.resolve(provider: d.str(Pref.provider, AIConfig.openai), openaiURL: d.str(Pref.url), openaiKey: k.get(SecretKey.openAI),
                         geminiKey: k.get(SecretKey.gemini), model: d.str(Pref.model), geminiModel: d.str(Pref.geminiModel))
    }
}
