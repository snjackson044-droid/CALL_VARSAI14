import Foundation

/// 4.4.22 (ported 1:1 from Android `EmailProviders.java`): mail server settings per provider, picked from the
/// address's domain (Gmail, Outlook/Hotmail/Live, Yahoo, AOL, iCloud, Zoho, and a best guess for any other domain).
enum EmailProviders {
    static let gmail = "gmail", outlook = "outlook", yahoo = "yahoo", aol = "aol", icloud = "icloud", zoho = "zoho", other = "other"

    /// One provider's servers. smtpSsl = implicit TLS (465); otherwise STARTTLS (587).
    struct Servers: Equatable {
        let provider: String, label: String, imapHost: String
        let imapPort: Int
        let smtpHost: String
        let smtpPort: Int
        let smtpSsl: Bool
        let appPasswordUrl: String
    }

    static func domainOf(_ email: String?) -> String {
        guard let email = email else { return "" }
        let e = email.jTrim.jLower
        let at = e.jLastIndexOf("@")
        return at < 0 || at == e.count - 1 ? "" : e.jSub(at + 1)
    }

    /// gmail / outlook / yahoo / aol / icloud / zoho / other, from the address.
    static func providerFor(_ email: String?) -> String {
        let d = domainOf(email)
        if d.isEmpty { return other }
        if d == "gmail.com" || d == "googlemail.com" { return gmail }
        if ["outlook.com", "hotmail.com", "live.com", "msn.com", "passport.com"].contains(d)
            || d.hasPrefix("outlook.") || d.hasPrefix("hotmail.") || d.hasPrefix("live.") { return outlook }
        if d == "ymail.com" || d == "rocketmail.com" || d.hasPrefix("yahoo.") { return yahoo }
        if ["aol.com", "aim.com", "love.com", "ygm.com", "games.com", "wow.com"].contains(d) || d.hasPrefix("aol.") { return aol }
        if d == "icloud.com" || d == "me.com" || d == "mac.com" { return icloud }
        if d == "zoho.com" || d == "zohomail.com" || d.hasPrefix("zoho.") { return zoho }
        return other
    }

    /// Servers for a provider id; for `other`, a guess from the domain (imap.domain / smtp.domain), editable by hand.
    static func servers(_ provider: String?, _ email: String?) -> Servers {
        switch provider ?? other {
        case gmail: return Servers(provider: gmail, label: "Gmail", imapHost: "imap.gmail.com", imapPort: 993, smtpHost: "smtp.gmail.com",
                                   smtpPort: 587, smtpSsl: false, appPasswordUrl: "https://myaccount.google.com/apppasswords")
        case outlook: return Servers(provider: outlook, label: "Outlook", imapHost: "outlook.office365.com", imapPort: 993,
                                     smtpHost: "smtp-mail.outlook.com", smtpPort: 587, smtpSsl: false,
                                     appPasswordUrl: "https://account.live.com/proofs/AppPassword")
        case yahoo: return Servers(provider: yahoo, label: "Yahoo", imapHost: "imap.mail.yahoo.com", imapPort: 993,
                                   smtpHost: "smtp.mail.yahoo.com", smtpPort: 465, smtpSsl: true,
                                   appPasswordUrl: "https://login.yahoo.com/account/security/app-passwords")
        case aol: return Servers(provider: aol, label: "AOL", imapHost: "imap.aol.com", imapPort: 993, smtpHost: "smtp.aol.com",
                                 smtpPort: 465, smtpSsl: true, appPasswordUrl: "https://login.aol.com/account/security/app-passwords")
        case icloud: return Servers(provider: icloud, label: "iCloud", imapHost: "imap.mail.me.com", imapPort: 993,
                                    smtpHost: "smtp.mail.me.com", smtpPort: 587, smtpSsl: false,
                                    appPasswordUrl: "https://account.apple.com/account/manage")
        case zoho: return Servers(provider: zoho, label: "Zoho", imapHost: "imap.zoho.com", imapPort: 993, smtpHost: "smtp.zoho.com",
                                  smtpPort: 465, smtpSsl: true, appPasswordUrl: "https://accounts.zoho.com/home#security/app_password")
        default:
            let d = domainOf(email)
            return Servers(provider: other, label: d.isEmpty ? "Email" : d, imapHost: d.isEmpty ? "" : "imap." + d, imapPort: 993,
                           smtpHost: d.isEmpty ? "" : "smtp." + d, smtpPort: 587, smtpSsl: false, appPasswordUrl: "")
        }
    }

    static func detect(_ email: String?) -> Servers { servers(providerFor(email), email) }

    static func label(_ provider: String?) -> String { servers(provider, "").label }

    /// What to tell him when the server refuses the password.
    static func passwordRejected(_ provider: String?, _ email: String) -> String {
        switch provider ?? other {
        case yahoo: return "Yahoo needs an app password, not your normal password. Tap Get app password, make one for CallVars, and paste it here."
        case aol: return "AOL needs an app password, not your normal password. Tap Get app password, make one for CallVars, and paste it here."
        case gmail: return "Gmail refused the password for \(email). Tap Sign in with Google in Settings > Email accounts (no password needed), "
            + "or use a 16-letter app password (2-Step Verification must be on), not your normal password."
        case outlook: return "Hotmail / Outlook.com isn't supported yet: it no longer accepts passwords from mail apps (Microsoft turned that off in Sept 2024) and needs Sign in with Microsoft, which this version doesn't have."
        case icloud: return "iCloud needs an app-specific password, not your Apple ID password. Make one at account.apple.com > Sign-In and Security."
        case zoho: return "Zoho refused the password. If 2-factor is on, make an app password in Zoho > Security > App passwords."
        default: return "The mail server refused the email or password for \(email). If the provider has app passwords, use one."
        }
    }
}
