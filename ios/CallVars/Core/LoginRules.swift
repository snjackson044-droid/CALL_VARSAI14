import Foundation

/// The non-secret half of a saved login (Android `LoginVault.Login` without the password). The password lives only in
/// the Keychain (`KeychainStore`, item "login_<id>"); the AI only ever sees id, site, label and a masked username.
struct SavedLogin: Codable, Identifiable, Equatable {
    var id: String
    var domain: String
    var label: String
    var username: String

    var masked: String { LoginRules.mask(username) }
}

/// Pure rules ported from Android `LoginVault.java`.
enum LoginRules {
    private static let www = Rx("^www\\.")
    private static let afterDot = Rx("\\..*$")
    private static let nonAlnum = Rx("[^a-z0-9]")

    /// s***@gmail.com / s***9: enough for the user to know which account, nothing more.
    static func mask(_ u: String?) -> String {
        guard let u = u, !u.isEmpty else { return "(no username)" }
        let at = u.jIndexOf("@")
        if at > 0 { return u.jSub(0, 1) + "***" + u.jSub(at) }
        return u.count <= 2 ? "***" : u.jSub(0, 1) + "***" + u.jSub(u.count - 1)
    }

    /// "github-1", "github-2", ... unique within the list.
    static func newId(_ list: [SavedLogin], _ domain: String) -> String {
        var base = nonAlnum.replaceAll(afterDot.replaceAll(www.replaceAll(domain, with: ""), with: ""), with: "")
        if base.isEmpty { base = "login" }
        var n = 1
        while true {
            let id = "\(base)-\(n)"
            if !list.contains(where: { $0.id == id }) { return id }
            n += 1
        }
    }

    /// For the AI: ids, sites, labels and masked usernames. Never a password.
    static func publicList(_ list: [SavedLogin], vaultOpen: Bool = true) -> String {
        if list.isEmpty {
            return vaultOpen ? "No saved logins yet. The user adds them in the Agent Browser (Logins button) or Settings > Web > Saved logins."
                : "Saved logins can't be opened on this phone right now (Keychain unavailable)."
        }
        var sb = "Saved logins (pass the id to browser_task / fill_login; you never see the password):\n"
        for l in list {
            sb += "- \(l.id): \(l.domain)" + (l.label.isEmpty ? "" : " (\(l.label))") + ", user \(l.masked)\n"
        }
        return sb.jTrim
    }
}

/// Google sign-in for Gmail on iOS (replaces Android's AccountPicker + Play services authorization): an OAuth 2.0
/// authorization-code flow with PKCE in ASWebAuthenticationSession. Pure URL building/parsing lives here; the
/// session and the SHA-256 code challenge are in the app layer (CryptoKit).
enum GoogleOAuth {
    static let authEndpoint = "https://accounts.google.com/o/oauth2/v2/auth"
    static let tokenEndpoint = "https://oauth2.googleapis.com/token"
    static let gmailScope = "https://mail.google.com/"
    static let scopes = ["openid", "email", gmailScope]

    /// iOS OAuth clients redirect to the reversed client id: com.googleusercontent.apps.<id>:/oauthredirect
    static func redirectScheme(clientId: String) -> String {
        let parts = clientId.split(separator: ".").map(String.init).reversed()
        return parts.joined(separator: ".")
    }

    static func redirectURI(clientId: String) -> String { redirectScheme(clientId: clientId) + ":/oauthredirect" }

    /// The authorization URL. `loginHint` comes from `OwnerAccount.pickerDefault` (snjackson045@gmail.com when adding).
    static func authorizeURL(clientId: String, codeChallenge: String, state: String, loginHint: String?) -> URL? {
        var c = URLComponents(string: authEndpoint)
        var q = [
            URLQueryItem(name: "client_id", value: clientId),
            URLQueryItem(name: "redirect_uri", value: redirectURI(clientId: clientId)),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "scope", value: scopes.joined(separator: " ")),
            URLQueryItem(name: "code_challenge", value: codeChallenge),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "state", value: state),
            URLQueryItem(name: "access_type", value: "offline"),
            URLQueryItem(name: "prompt", value: "select_account consent"),
        ]
        if let hint = loginHint, !hint.isEmpty { q.append(URLQueryItem(name: "login_hint", value: hint)) }
        c?.queryItems = q
        return c?.url
    }

    enum CallbackResult: Equatable { case code(String), error(String) }

    /// Reads the redirect: the code when the state matches, otherwise the error.
    static func parseCallback(_ url: URL, expectedState: String) -> CallbackResult {
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        func v(_ n: String) -> String? { items.first { $0.name == n }?.value }
        if let e = v("error") { return .error(e) }
        guard v("state") == expectedState else { return .error("state mismatch") }
        guard let code = v("code"), !code.isEmpty else { return .error("no code") }
        return .code(code)
    }

    /// Form body for the token exchange (iOS clients have no client secret).
    static func tokenBody(clientId: String, code: String, verifier: String) -> String {
        form(["client_id": clientId, "code": code, "code_verifier": verifier, "grant_type": "authorization_code",
              "redirect_uri": redirectURI(clientId: clientId)])
    }

    static func refreshBody(clientId: String, refreshToken: String) -> String {
        form(["client_id": clientId, "refresh_token": refreshToken, "grant_type": "refresh_token"])
    }

    static func form(_ fields: [String: String]) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return fields.keys.sorted().map { k in
            k + "=" + (fields[k]!.addingPercentEncoding(withAllowedCharacters: allowed) ?? "")
        }.joined(separator: "&")
    }

    /// XOAUTH2 SASL string for IMAP/SMTP (base64 of "user=...^Aauth=Bearer ...^A^A"), as Android EmailAccounts uses.
    static func xoauth2(email: String, accessToken: String) -> String {
        Data("user=\(email)\u{1}auth=Bearer \(accessToken)\u{1}\u{1}".utf8).base64EncodedString()
    }
}
