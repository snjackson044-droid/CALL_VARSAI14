import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Email accounts (port of Android `EmailAccounts` + `EmailMonitor` + chat email tools).
/// - The list (address, provider, servers, on/off, auto-reply) lives in UserDefaults under "email_accounts" (same JSON
///   shape as Android); app passwords and OAuth refresh tokens only in the Keychain.
/// - Gmail with Google sign-in reads and sends through the Gmail REST API (users.messages) with the OAuth token, which
///   needs no IMAP/SMTP library on iOS.
/// - App-password accounts (Yahoo, AOL, iCloud, Zoho, other IMAP): iOS has no built-in IMAP/SMTP client. `MailTransport`
///   is the seam; `UnsupportedIMAPTransport` explains it. TODO(native-IMAP): implement IMAP/SMTP over Network.framework
///   (NWConnection + TLS) or add MailCore2 (documented in ARCHITECTURE.md) to bring these to parity.
final class EmailStore {
    private let defaults: UserDefaults
    private let keychain: KeychainStore

    init(defaults: UserDefaults = .standard, keychain: KeychainStore = .shared) {
        self.defaults = defaults
        self.keychain = keychain
    }

    var all: [EmailAccount] {
        guard let d = defaults.string(forKey: EmailAccount.prefList)?.data(using: .utf8),
              let list = try? JSONDecoder().decode([EmailAccount].self, from: d) else { return [] }
        return list
    }

    func saveAll(_ list: [EmailAccount]) {
        if let d = try? JSONEncoder().encode(list) { defaults.set(String(decoding: d, as: UTF8.self), forKey: EmailAccount.prefList) }
    }

    @discardableResult
    func put(_ a: EmailAccount) -> [EmailAccount] {
        let list = EmailAccount.put(a, into: all)
        saveAll(list)
        return list
    }

    func update(_ a: EmailAccount) { saveAll(all.map { $0.id == a.id ? a : $0 }) }

    func remove(_ id: String) {
        keychain.remove(EmailAccount.secretPassPrefix + id)
        keychain.remove(EmailAccount.secretTokenPrefix + id)
        saveAll(all.filter { $0.id != id })
    }

    var googleLinked: [String] { EmailAccount.googleLinked(all) }

    /// 4.4.27 one-time migration, 1:1 with Android `EmailAccounts.migrateOwnerAccount`: a saved default email setting
    /// that is snjackson044@gmail.com moves to snjackson045@gmail.com unless 044 is Google-linked or has its own password.
    func migrateOwnerAccount() {
        if defaults.bool(forKey: OwnerAccount.prefMigrated) { return }
        let linked = googleLinked
        if let mu = OwnerAccount.migratedDefault(defaults.string(forKey: Pref.mailUser), linked, keychain.has(SecretKey.mailPass)) {
            defaults.set(mu, forKey: Pref.mailUser)
        }
        if let ar = OwnerAccount.migratedDefault(defaults.string(forKey: Pref.autoReplyAddress), linked, keychain.has("email_ar_pass")) {
            defaults.set(ar, forKey: Pref.autoReplyAddress)
        }
        defaults.set(true, forKey: OwnerAccount.prefMigrated)
    }

    /// Entries for EmailSetup (no secrets, only whether each kind is saved).
    var entries: [EmailSetup.Entry] {
        all.map { a in
            EmailSetup.Entry(a.email, a.provider, a.auth, keychain.has(a.secretPassKey), keychain.has(a.secretTokenKey))
        }
    }

    /// Google: a refresh token counts as connected (Android: the phone's account gives the token).
    func usable(_ a: EmailAccount) -> Bool {
        if a.auth == EmailAuth.google { return keychain.has(a.secretTokenKey) }
        return EmailSetup.isConnected(EmailSetup.Entry(a.email, a.provider, a.auth, keychain.has(a.secretPassKey), false), false)
    }

    func summary() -> String { EmailSetup.summary(entries, false) }
}

struct MailMessage: Equatable {
    var id: String
    var threadId: String
    var from: String
    var subject: String
    var date: String
    var snippet: String
    var headers: [String: String]
}

protocol MailTransport {
    func list(max: Int, query: String) async throws -> [MailMessage]
    func send(to: String, subject: String, body: String, inReplyTo: MailMessage?) async throws -> String
}

struct UnsupportedIMAPTransport: MailTransport {
    let email: String
    var reason: String { "\(email) uses an app password over IMAP/SMTP, which the iPhone version can't do yet. Sign in with Google for Gmail, or use the Android app for this inbox." }
    func list(max: Int, query: String) async throws -> [MailMessage] { throw NSError(domain: "CallVars", code: 1, userInfo: [NSLocalizedDescriptionKey: reason]) }
    func send(to: String, subject: String, body: String, inReplyTo: MailMessage?) async throws -> String {
        throw NSError(domain: "CallVars", code: 1, userInfo: [NSLocalizedDescriptionKey: reason])
    }
}

/// Gmail REST API with an OAuth access token (scope https://mail.google.com/).
struct GmailTransport: MailTransport {
    let email: String
    let accessToken: () async throws -> String
    var session: URLSession = .shared

    private func call(_ method: String, _ path: String, body: Data? = nil) async throws -> JSONValue {
        let token = try await accessToken()
        guard let url = URL(string: "https://gmail.googleapis.com/gmail/v1/users/me" + path) else { throw URLError(.badURL) }
        var req = URLRequest(url: url, timeoutInterval: 30)
        req.httpMethod = method
        req.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        if let b = body { req.httpBody = b; req.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        let (d, r) = try await session.data(for: req)
        let code = (r as? HTTPURLResponse)?.statusCode ?? 0
        let j = JSONValue.parse(d) ?? .null
        if code >= 400 {
            throw NSError(domain: "Gmail", code: code, userInfo: [NSLocalizedDescriptionKey:
                code == 401 ? "Gmail refused the Google sign-in for \(email). Tap Sign in with Google again in Settings > Email accounts."
                    : "Gmail answered HTTP \(code): \(j["error"]?.optString("message") ?? "")"])
        }
        return j
    }

    func list(max: Int, query: String) async throws -> [MailMessage] {
        let q = query.isEmpty ? "in:inbox" : query
        let ids = try await call("GET", "/messages?maxResults=\(min(40, max))&q=" + (q.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? ""))
        var out: [MailMessage] = []
        for m in (ids["messages"]?.array ?? []).prefix(max) {
            let full = try await call("GET", "/messages/\(m.optString("id"))?format=metadata&metadataHeaders=From&metadataHeaders=Subject"
                + "&metadataHeaders=Date&metadataHeaders=Message-ID&metadataHeaders=References&metadataHeaders=In-Reply-To"
                + "&metadataHeaders=List-Unsubscribe&metadataHeaders=List-Id&metadataHeaders=Precedence&metadataHeaders=Auto-Submitted"
                + "&metadataHeaders=Reply-To")
            var headers: [String: String] = [:]
            for h in full["payload"]?["headers"]?.array ?? [] {
                let k = h.optString("name").lowercased()
                if headers[k] == nil { headers[k] = h.optString("value") }
            }
            out.append(MailMessage(id: full.optString("id"), threadId: full.optString("threadId"), from: headers["from"] ?? "",
                                   subject: headers["subject"] ?? "", date: headers["date"] ?? "", snippet: full.optString("snippet"),
                                   headers: headers))
        }
        return out
    }

    func send(to: String, subject: String, body: String, inReplyTo: MailMessage?) async throws -> String {
        var lines = ["From: \(email)", "To: \(to)", "Subject: \(subject)", "MIME-Version: 1.0", "Content-Type: text/plain; charset=utf-8"]
        var threadId: String?
        if let orig = inReplyTo {
            let mid = orig.headers["message-id"]
            if let m = mid { lines.append("In-Reply-To: \(m)") }
            if let refs = EmailRules.replyReferences(mid, orig.headers["in-reply-to"], orig.headers["references"]) { lines.append("References: \(refs)") }
            threadId = orig.threadId
        }
        let raw = (lines + ["", body]).joined(separator: "\r\n")
        let b64 = Data(raw.utf8).base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        var payload: [String: JSONValue] = ["raw": .string(b64)]
        if let t = threadId { payload["threadId"] = .string(t) }
        let j = try await call("POST", "/messages/send", body: try JSONEncoder().encode(JSONValue.object(payload)))
        return "Sent from \(email) (id \(j.optString("id")))."
    }
}

/// OAuth token refresh for a Google-linked account (refresh token in the Keychain).
struct GoogleTokenProvider {
    let account: EmailAccount
    var keychain: KeychainStore = .shared
    var session: URLSession = .shared

    func accessToken() async throws -> String {
        let refresh = keychain.get(account.secretTokenKey)
        let clientId = AppInfo.googleClientId
        guard !refresh.isEmpty, !clientId.isEmpty else {
            throw NSError(domain: "Gmail", code: 401, userInfo: [NSLocalizedDescriptionKey:
                "\(account.email) needs sign-in: open Settings > Email accounts and tap Sign in with Google."])
        }
        guard let url = URL(string: GoogleOAuth.tokenEndpoint) else { throw URLError(.badURL) }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data(GoogleOAuth.refreshBody(clientId: clientId, refreshToken: refresh).utf8)
        let (d, _) = try await session.data(for: req)
        let j = JSONValue.parse(d) ?? .null
        let token = j.optString("access_token")
        if token.isEmpty { throw NSError(domain: "Gmail", code: 401, userInfo: [NSLocalizedDescriptionKey: "Google sign-in expired: " + j.optString("error")]) }
        return token
    }
}
