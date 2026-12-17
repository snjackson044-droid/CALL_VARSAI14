# CallVars iOS — architecture and technology decision (step 3)

## Decision

| Choice | Decision | Why |
|---|---|---|
| UI | **SwiftUI** | Native, declarative, HIG-conformant, Dynamic Type/dark mode for free |
| Minimum OS | **iOS 17.0** | `ContentUnavailableView`, two-parameter `onChange`, `AVAudioApplication.requestRecordPermission`, `MainActor.assumeIsolated`, modern App Intents |
| Language | **Swift 5.9+ compiler, Swift 5 language mode** (`SWIFT_VERSION = 5.0`) | async/await + actors everywhere; strict Swift 6 concurrency checking postponed to keep the first port moving |
| Concurrency | async/await, `actor AIChatService`, `@MainActor` view models/services | Replaces Android background threads + Handlers |
| Project | **XcodeGen** `ios/project.yml` → `CallVars.xcodeproj` (generated, not committed) | Reviewable YAML instead of a pbxproj; CI regenerates |
| Dependencies | **None** (Apple frameworks only) | Speech, AVFoundation, WebKit, AuthenticationServices, CryptoKit, Security, AppIntents |
| Tests | XCTest unit tests + XCUITest; the pure-logic layer also builds as a SwiftPM package (`ios/Package.swift`) so the same tests run on Linux/macOS without Xcode | |

### Third-party dependencies (none shipped; two documented candidates)

| Candidate | For | Status |
|---|---|---|
| HaishinKit (BSD-3, SwiftPM) | RTMP(S) publishing for Live Studio | Not added. `RTMPPublisher` protocol is the seam (`Services/LiveStreaming.swift`) |
| MailCore2 (BSD) *or* a small Network.framework IMAP/SMTP client | App-password email (Yahoo, AOL, iCloud, Zoho, IMAP) | Not added. `MailTransport` protocol is the seam (`Services/EmailService.swift`) |

## Layers

```
ios/
  project.yml            XcodeGen: app "CallVars" (com.snjackson.callvars), CallVarsTests, CallVarsUITests, Info.plist strings
  Package.swift          SwiftPM: CallVarsCore (= CallVars/Core) + tests, for Linux/macOS logic checks
  CallVars/
    Core/                Foundation-only, no UIKit — ported 1:1 from the Android "plain Java" classes
      Rx.swift             NSRegularExpression wrapper with Java find/matches semantics + Java string helpers
      OwnerAccount, ApprovalGate, LoopGuard, PageElements, BrowserIntent, AgentLevels,
      EmailRules, EmailProviders, EmailSetup (+ EmailAccount model), SearchMerge, SearchOptions,
      WakeWord, FaceMode, WhatsNew, LoginRules (+ GoogleOAuth URL rules), JSONValue, ChatProtocol (AIConfig = Provider)
    Services/            iOS implementations
      KeychainStore        replaces SecureStore/Secrets (same secret names)
      AppSettings          Pref keys (same names as Android SharedPreferences), AppInfo
      AIChatService        actor: tool loop, streaming SSE, per-level model
      ToolRegistry         the AI's tools (names/args as Android)
      WebSearchService     Brave + Google + DuckDuckGo, PageReader
      GitHubService        REST + Git Data API
      EmailService         EmailStore, Gmail REST transport, token refresh, IMAP stub
      GoogleSignInService  ASWebAuthenticationSession + PKCE (CryptoKit), login_hint = OwnerAccount
      SpeechServices       SpeechRecognizer (Speech), SpeechOutput (AVSpeechSynthesizer), WakeWordListener
      AgentBrowser         WKWebView, injected JS, LoginVault
      BrowserOperator      observe→decide→act loop, approvals, questions
      SimliFace            WKWebView + face.html bridge
      LiveStreaming        destinations + RTMPPublisher stub
      MemoryStore          facts + history JSON
      SelfKnowledge        system prompt
    App/                 CallVarsApp (@main, App Intent "Ask CallVars"), AppModel (shared state)
    Views/               RootView (TabView), ChatView, CallView (+LayeredFace), AgentBrowserView (+ApprovalCard,
                         SavedLoginsView), LiveStudioView, MoreView (+WhatsNew, History, Search, Android-only),
                         SettingsView (+EmailAccountsView)
    Resources/           whats_new.json, simli_face.html, Assets.xcassets (AppIcon 1024, AccentColor)
  CallVarsTests/         XCTest ports of the Android unit tests (+ iOS logic tests)
  CallVarsUITests/       launch + tab navigation
  docs/                  FEATURES, DESIGN, ARCHITECTURE, DEPLOYMENT, MAINTENANCE
  fastlane/              build / beta / release lanes
```

The test files start with:

```swift
#if canImport(CallVarsCore)
@testable import CallVarsCore   // SwiftPM (Linux/macOS)
#else
@testable import CallVars       // Xcode app target
#endif
```

so one set of tests runs in both places.

## Android → iOS mapping of platform pieces

| Android | iOS |
|---|---|
| EncryptedSharedPreferences + Keystore | Keychain, `WhenUnlockedThisDeviceOnly` |
| SharedPreferences "callvars" | UserDefaults / `@AppStorage`, same keys |
| SpeechRecognizer / Whisper / Vosk | Speech framework (`SFSpeechRecognizer`, on-device when supported) |
| TextToSpeech | `AVSpeechSynthesizer` |
| Foreground service (mic) | Not allowed for wake word; foreground-only listening + App Intent |
| WorkManager | (BGTaskScheduler, not used yet) |
| WebView + addJavascriptInterface | `WKWebView` + `callAsyncJavaScript(contentWorld: .defaultClient)` + `WKScriptMessageHandler` |
| AccountPicker + Play services auth | `ASWebAuthenticationSession` OAuth 2.0 PKCE |
| RootEncoder (RTMP) | none built in → `RTMPPublisher` stub |
| JavaMail IMAP/SMTP | Gmail REST for Google accounts; IMAP stub |
| network_security_config (LAN cleartext) | ATS `NSAllowsLocalNetworking` |

## Data and privacy

- Secrets: Keychain only. Never in UserDefaults, logs, history, prompts, or backups.
- The AI never sees passwords, card numbers or 2FA codes (PageElements masks sensitive fields; fill_login and secret
  answers are typed by the app).
- History/facts: JSON in Application Support (part of the encrypted device backup; contains no secrets).
- Network: HTTPS everywhere; plain HTTP only to the user's own LAN (local AI server, devices).

## Verification done in this port

- `swift build --build-tests && swift test` on Linux (Swift 6.0.3, aarch64): **82 tests, 0 failures** for the Core layer.
- Foundation-only services (WebSearchService, GitHubService, MemoryStore, SelfKnowledge, AppSettings, LiveStreaming,
  EmailService) type-checked on Linux against Core with a Keychain stub.
- Every iOS-only file (App, Views, UIKit/WebKit/Speech services) passed `swiftc -parse` (syntax). Full type-checking of
  those needs Xcode — that is what the `ios.yml` CI workflow does on macOS.
