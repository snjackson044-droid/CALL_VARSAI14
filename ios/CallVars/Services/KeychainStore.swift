import Foundation
import Security

/// Replaces Android `SecureStore` / `Secrets` (EncryptedSharedPreferences + Android Keystore). Every secret (AI keys,
/// GitHub token, email app passwords, OAuth refresh tokens, Simli key, stream keys, saved-login passwords) is a
/// generic-password item in the iOS Keychain, readable only while the device is unlocked, and never synced to iCloud
/// or included in an unencrypted backup (`...ThisDeviceOnly`). Secret names match Android so a KeyVault import maps 1:1.
final class KeychainStore {
    static let shared = KeychainStore()
    private let service: String

    init(service: String = "com.snjackson.callvars.secrets") { self.service = service }

    private func base(_ key: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: key]
    }

    func get(_ key: String) -> String {
        var q = base(key)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data else { return "" }
        return String(data: d, encoding: .utf8) ?? ""
    }

    /// Saves (trimmed); an empty value deletes the item, like Android `Secrets.put`.
    @discardableResult
    func set(_ key: String, _ value: String?) -> Bool {
        let v = (value ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        SecItemDelete(base(key) as CFDictionary)
        if v.isEmpty { return true }
        var q = base(key)
        q[kSecValueData as String] = Data(v.utf8)
        q[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        return SecItemAdd(q as CFDictionary, nil) == errSecSuccess
    }

    func has(_ key: String) -> Bool { !get(key).isEmpty }

    func remove(_ key: String) { SecItemDelete(base(key) as CFDictionary) }

    /// Every key name saved (never values), for diagnostics and the "Remove all secrets" button.
    func allKeys() -> [String] {
        var q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: service,
                                kSecReturnAttributes as String: true,
                                kSecMatchLimit as String: kSecMatchLimitAll]
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let items = out as? [[String: Any]] else { return [] }
        q.removeAll()
        return items.compactMap { $0[kSecAttrAccount as String] as? String }.sorted()
    }

    func removeAll() { for k in allKeys() { remove(k) } }
}

/// Secret names (Android `Secrets.*`, `SecureStore` keys). Never logged, never in UserDefaults.
enum SecretKey {
    static let openAI = AIConfig.secretOpenAI          // "key"
    static let gemini = AIConfig.secretGemini          // "gemini_key"
    static let github = AIConfig.secretGitHub          // "github_token"
    static let mailPass = AIConfig.secretMailPass      // "mail_pass"
    static let braveKey = "brave_key"
    static let googleSearchKey = "google_search_key"
    static let simliKey = "simli_key"
    static let replicate = "replicate_token"
    static func streamKey(_ destination: String) -> String { "stream_key_" + destination }
    static func loginPassword(_ id: String) -> String { "login_" + id }
}
