import Foundation

/// 4.4.27 (ported 1:1 from Android `OwnerAccount.java`): the owner's Google accounts. His main Google account is
/// snjackson045@gmail.com (his phone uses it for everything); snjackson044@gmail.com is his older account (it still owns
/// the Play developer account and the Google Cloud project "callvars", where both are OAuth test users).
enum OwnerAccount {
    /// Main Google account: the default everywhere (Google sign-in `login_hint`, prompts).
    static let primary = "snjackson045@gmail.com"
    /// Older Google account, still his: known, never the default.
    static let previous = "snjackson044@gmail.com"
    /// Every Google account known to be his, main first.
    static let known: [String] = [primary, previous]

    static let prefMigrated = "owner_account_045_migrated_4427"

    static func norm(_ email: String?) -> String { (email ?? "").jTrim.jLower }

    static func isPrevious(_ email: String?) -> Bool { previous == norm(email) }

    static func isKnown(_ email: String?) -> Bool { known.contains(norm(email)) }

    static func contains(_ emails: [String]?, _ want: String) -> Bool {
        guard let emails = emails else { return false }
        return emails.contains { norm($0) == want }
    }

    /// The account the "Sign in with Google" sheet starts on (sent as `login_hint`). Re-signing in an existing account:
    /// that account. Adding a new one: the main account, unless it is already linked with Google sign-in (then no
    /// preselection, he is adding another). nil = no preselection. He can always pick another account on Google's page.
    static func pickerDefault(_ reSignInEmail: String?, _ googleLinked: [String]?) -> String? {
        let again = norm(reSignInEmail)
        if !again.isEmpty { return again }
        return contains(googleLinked, primary) ? nil : primary
    }

    /// One-time upgrade rule for a saved default/primary email setting. Returns the new value, or nil to leave it.
    /// Moves only snjackson044@gmail.com, and only when 044 is not linked with Google sign-in and has no saved password
    /// of its own for that setting.
    static func migratedDefault(_ saved: String?, _ googleLinked: [String]?, _ hasOwnPassword: Bool) -> String? {
        if !isPrevious(saved) { return nil }
        if contains(googleLinked, previous) { return nil }
        if hasOwnPassword { return nil }
        return primary
    }

    /// Known accounts first (main, then older), then any others in their original order; no duplicates.
    static func ordered(_ emails: [String]?) -> [String] {
        var out: [String] = []
        guard let emails = emails else { return out }
        for k in known where contains(emails, k) { out.append(k) }
        for e in emails {
            let n = norm(e)
            if !n.isEmpty && !out.contains(n) { out.append(n) }
        }
        return out
    }

    /// One line for SelfKnowledge / prompts.
    static func promptLine() -> String {
        "Owner's Google accounts: main \(primary) (default for Gmail sign-in, Google and YouTube); also \(previous) "
            + "(older account; still owns the Play developer account and the Google Cloud project callvars). "
            + "Use \(primary) unless he names the other one"
    }
}
