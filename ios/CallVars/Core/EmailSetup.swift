import Foundation

/// How an email account signs in (same ids as Android `EmailAccounts.AUTH_*`, so a KeyVault / backup import matches).
enum EmailAuth {
    static let password = "password", google = "google", microsoft = "microsoft"
}

/// One saved email account (ported from Android `EmailAccounts.Acct`). Secrets (app password, OAuth refresh token) are
/// never in here; they live in the Keychain under `secretPassKey` / `secretTokenKey`.
struct EmailAccount: Codable, Identifiable, Equatable {
    var id: String
    var email: String
    var provider: String
    var auth: String
    var imapHost: String
    var imapPort: Int
    var smtpHost: String
    var smtpPort: Int
    var smtpSsl: Bool
    var enabled: Bool
    var autoReply: Bool
    var addedAt: Int64
    var status: String

    static let prefList = "email_accounts"
    static let secretPassPrefix = "email_acct_pass_", secretTokenPrefix = "email_acct_token_"
    var secretPassKey: String { EmailAccount.secretPassPrefix + id }
    var secretTokenKey: String { EmailAccount.secretTokenPrefix + id }

    /// New account with servers from its domain. Watching on, Just tell me (Auto-reply off) until he switches it on.
    static func create(_ email: String, provider: String? = nil, auth: String, now: Date = Date()) -> EmailAccount {
        let e = email.jTrim.jLower
        let p = provider ?? EmailProviders.providerFor(e)
        let s = EmailProviders.servers(p, e)
        return EmailAccount(id: String(UUID().uuidString.lowercased().prefix(8)), email: e, provider: p, auth: auth,
                            imapHost: s.imapHost, imapPort: s.imapPort, smtpHost: s.smtpHost, smtpPort: s.smtpPort,
                            smtpSsl: s.smtpSsl, enabled: true, autoReply: false,
                            addedAt: Int64(now.timeIntervalSince1970 * 1000), status: "")
    }

    /// Adds or replaces in a list (same address replaces, keeping its id, date and auto-reply choice), like Android `put`.
    static func put(_ acct: EmailAccount, into list: [EmailAccount]) -> [EmailAccount] {
        var out = list
        var a = acct
        for i in out.indices where out[i].id == a.id || out[i].email.caseInsensitiveCompare(a.email) == .orderedSame {
            if out[i].id != a.id { a.id = out[i].id; a.addedAt = out[i].addedAt; a.autoReply = out[i].autoReply }
            out[i] = a
            return out
        }
        out.append(a)
        return out
    }

    /// Addresses linked with Google sign-in, lower case.
    static func googleLinked(_ list: [EmailAccount]) -> [String] {
        list.filter { $0.auth == EmailAuth.google }.map { $0.email.jTrim.jLower }
    }
}

/// 4.4.23 (ported 1:1 from Android `EmailSetup.java`): which email accounts the chat's email tools can use.
enum EmailSetup {
    static let connected = "connected", needsSignIn = "needs sign-in", unsupported = "not supported yet"

    static let notSetUp = "Email isn't set up. Open Settings > Email accounts and tap Sign in with Google (Gmail) "
        + "or add an app password for other providers."
    static let hotmail = "Hotmail / Outlook.com isn't supported yet (Sign in with Microsoft isn't available in this "
        + "version of CallVars). Use a Gmail account (Sign in with Google) or another provider with an app password."

    /// What the tools know about one account: no secrets, only whether each kind is saved.
    struct Entry {
        let email: String, provider: String, auth: String
        let hasPassword: Bool, hasToken: Bool

        init(_ email: String?, _ provider: String?, _ auth: String?, _ hasPassword: Bool, _ hasToken: Bool) {
            self.email = (email ?? "").jTrim.jLower
            self.provider = provider ?? EmailProviders.providerFor(self.email)
            self.auth = auth ?? EmailAuth.password
            self.hasPassword = hasPassword
            self.hasToken = hasToken
        }
    }

    /// connected / needs sign-in / not supported yet.
    static func state(_ e: Entry, _ outlookReady: Bool) -> String {
        if e.auth == EmailAuth.google { return connected }
        if e.auth == EmailAuth.microsoft { return !outlookReady ? unsupported : (e.hasToken ? connected : needsSignIn) }
        if e.provider == EmailProviders.outlook { return unsupported }
        return e.hasPassword ? connected : needsSignIn
    }

    static func isConnected(_ e: Entry, _ outlookReady: Bool) -> Bool { state(e, outlookReady) == connected }

    static func authLabel(_ e: Entry) -> String {
        if e.auth == EmailAuth.google { return "Google sign-in" }
        if e.auth == EmailAuth.microsoft { return "Microsoft sign-in" }
        return "app password"
    }

    /// Order to try accounts in: only the wanted address when one is given, otherwise every connected account. Indexes.
    static func candidates(_ list: [Entry], _ wanted: String?, _ outlookReady: Bool) -> [Int] {
        let w = (wanted ?? "").jTrim.jLower
        var out: [Int] = []
        for (i, e) in list.enumerated() {
            if !w.isEmpty && e.email != w { continue }
            if isConnected(e, outlookReady) { out.append(i) }
        }
        return out
    }

    static func first(_ list: [Entry], _ wanted: String?, _ outlookReady: Bool) -> Int {
        candidates(list, wanted, outlookReady).first ?? -1
    }

    static func anyConnected(_ list: [Entry], _ outlookReady: Bool) -> Bool { first(list, "", outlookReady) >= 0 }

    /// What the chat tools say when no account can be used.
    static func unavailable(_ list: [Entry], _ wanted: String?, _ outlookReady: Bool) -> String {
        let w = (wanted ?? "").jTrim.jLower
        if !w.isEmpty {
            guard let match = list.first(where: { $0.email == w }) else {
                var sb = "There's no email account \(w) in CallVars."
                if anyConnected(list, outlookReady) {
                    sb += " Connected accounts:"
                    for e in list where isConnected(e, outlookReady) { sb += " " + e.email }
                    sb += "."
                } else {
                    sb += " " + notSetUp.jSub("Email isn't set up. ".count)
                }
                return sb
            }
            return blocked(match, outlookReady)
        }
        if list.isEmpty { return notSetUp }
        let allOutlook = list.allSatisfy { $0.provider == EmailProviders.outlook }
        if allOutlook { return hotmail + " " + notSetUp }
        var sb = notSetUp
        for e in list { sb += " " + blocked(e, outlookReady) }
        return sb
    }

    /// Why one account can't be used right now.
    static func blocked(_ e: Entry, _ outlookReady: Bool) -> String {
        let st = state(e, outlookReady)
        if st == connected { return e.email + " is connected." }
        if st == unsupported || e.provider == EmailProviders.outlook { return e.email + ": " + hotmail }
        if e.provider == EmailProviders.gmail {
            return e.email + " needs sign-in: open Settings > Email accounts and tap Sign in with Google."
        }
        return e.email + " needs its app password: open Settings > Email accounts and tap Change password."
    }

    /// One line per account for the AI's self-knowledge. No secrets.
    static func summary(_ list: [Entry], _ outlookReady: Bool) -> String {
        if list.isEmpty { return "no accounts yet. " + notSetUp }
        return list.map { e -> String in
            let st = state(e, outlookReady)
            let word = st == connected ? "connected" : (st == unsupported ? "Hotmail/Outlook isn't supported yet" : "needs sign-in")
            return "\(e.email) (\(EmailProviders.label(e.provider)), \(authLabel(e))): \(word)"
        }.joined(separator: "; ")
    }
}
