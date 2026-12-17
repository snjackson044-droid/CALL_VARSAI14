import Foundation
import AuthenticationServices
import CryptoKit
import UIKit

/// "Sign in with Google" for Gmail (replaces Android AccountPicker + Play services authorization). Opens Google's
/// sign-in in ASWebAuthenticationSession with PKCE, starting on snjackson045@gmail.com (OwnerAccount.pickerDefault:
/// `login_hint`), and saves the refresh token in the Keychain under the account's id. Needs an iOS OAuth client id from
/// the Google Cloud project "callvars" (Info.plist GOOGLE_IOS_CLIENT_ID + its reversed id as a URL scheme).
@MainActor
final class GoogleSignInService: NSObject, ASWebAuthenticationPresentationContextProviding {
    enum SignInError: LocalizedError {
        case noClientId, cancelled, failed(String)
        var errorDescription: String? {
            switch self {
            case .noClientId: return "Google sign-in isn't configured in this build yet (no iOS OAuth client id). See Settings > Email accounts > Help."
            case .cancelled: return "Sign-in was cancelled."
            case .failed(let m): return "Google sign-in failed: \(m)"
            }
        }
    }

    private var session: ASWebAuthenticationSession?
    private let store: EmailStore
    private let keychain: KeychainStore

    init(store: EmailStore, keychain: KeychainStore = .shared) {
        self.store = store
        self.keychain = keychain
    }

    nonisolated func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        MainActor.assumeIsolated {
            UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first ?? ASPresentationAnchor()
        }
    }

    /// Adds (reSignIn == nil) or signs an existing account in again. Returns the saved account.
    func signIn(reSignIn: EmailAccount?) async throws -> EmailAccount {
        let clientId = AppInfo.googleClientId
        guard !clientId.isEmpty else { throw SignInError.noClientId }
        let verifier = Self.randomURLSafe(64)
        let challenge = Self.challenge(verifier)
        let state = Self.randomURLSafe(16)
        let hint = OwnerAccount.pickerDefault(reSignIn?.email, store.googleLinked)
        guard let url = GoogleOAuth.authorizeURL(clientId: clientId, codeChallenge: challenge, state: state, loginHint: hint) else {
            throw SignInError.failed("bad URL")
        }
        let callback: URL = try await withCheckedThrowingContinuation { cont in
            let s = ASWebAuthenticationSession(url: url, callbackURLScheme: GoogleOAuth.redirectScheme(clientId: clientId)) { u, e in
                if let u = u { cont.resume(returning: u) }
                else if let e = e as? ASWebAuthenticationSessionError, e.code == .canceledLogin { cont.resume(throwing: SignInError.cancelled) }
                else { cont.resume(throwing: SignInError.failed(e?.localizedDescription ?? "no reply")) }
            }
            s.presentationContextProvider = self
            s.prefersEphemeralWebBrowserSession = false
            self.session = s
            s.start()
        }
        guard case .code(let code) = GoogleOAuth.parseCallback(callback, expectedState: state) else {
            throw SignInError.failed("Google didn't return a code")
        }
        var req = URLRequest(url: URL(string: GoogleOAuth.tokenEndpoint)!)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data(GoogleOAuth.tokenBody(clientId: clientId, code: code, verifier: verifier).utf8)
        let (d, _) = try await URLSession.shared.data(for: req)
        let j = JSONValue.parse(d) ?? .null
        let refresh = j.optString("refresh_token"), access = j.optString("access_token")
        guard !access.isEmpty else { throw SignInError.failed(j.optString("error_description", j.optString("error", "no token"))) }
        let email = try await Self.userEmail(access) ?? hint ?? ""
        var acct = reSignIn ?? EmailAccount.create(email, provider: EmailProviders.gmail, auth: EmailAuth.google)
        acct.auth = EmailAuth.google
        acct.status = ""
        let list = store.put(acct)
        let saved = list.first { $0.email == acct.email } ?? acct
        if !refresh.isEmpty { keychain.set(saved.secretTokenKey, refresh) }
        return saved
    }

    private static func userEmail(_ token: String) async throws -> String? {
        var req = URLRequest(url: URL(string: "https://openidconnect.googleapis.com/v1/userinfo")!)
        req.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        let (d, _) = try await URLSession.shared.data(for: req)
        let e = JSONValue.parse(d)?.optString("email") ?? ""
        return e.isEmpty ? nil : e.lowercased()
    }

    static func randomURLSafe(_ n: Int) -> String {
        var bytes = [UInt8](repeating: 0, count: n)
        _ = SecRandomCopyBytes(kSecRandomDefault, n, &bytes)
        return base64url(Data(bytes))
    }

    static func challenge(_ verifier: String) -> String { base64url(Data(SHA256.hash(data: Data(verifier.utf8)))) }

    static func base64url(_ d: Data) -> String {
        d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
}
