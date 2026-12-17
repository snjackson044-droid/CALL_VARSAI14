# CallVars for iPhone — native SwiftUI port

Native iOS rewrite of the CallVars Android app (Android 4.4.27). SwiftUI, iOS 17+, Swift 5.9+, async/await, no
third-party dependencies. Bundle id `com.snjackson.callvars`, version 4.4.27 build 1.

(The older Safari web app lives in `iphone/`; this folder replaces it with a real App Store app.)

## What works

Chat and voice calls with the same AI providers and keys as Android (OpenAI / compatible / Gemini), tools (web search
Brave + Google + DuckDuckGo, read page, weather, GitHub, memory, what's new, email), Agent levels routing, the **Agent
Browser** with the same approval gate, 40/25/15 step limits, loop guard and saved logins, Gmail via **Sign in with Google**
starting on **snjackson045@gmail.com**, wake word "Hey Call Vars" while the app is open plus "Hey Siri, ask CallVars",
layered face, Realistic (Simli) face and hologram mode, Keychain storage. Full per-feature status:
[docs/FEATURES.md](docs/FEATURES.md).

Not possible on iOS: phone-call audio, background wake word, answering other apps' chats, controlling other apps.
Stubbed: RTMP live streaming (destinations/keys saved; engine TODO), app-password IMAP email.

## Build

```bash
brew install xcodegen
cd ios
xcodegen generate          # creates CallVars.xcodeproj (not committed)
open CallVars.xcodeproj    # set your Team under Signing, run on a simulator or iPhone
```

Logic tests without Xcode (Linux or macOS): `cd ios && swift test` (82 tests: ports of the Android unit tests
OwnerAccount, ApprovalGate, LoopGuard, PageElements, BrowserRouting, EmailRules, EmailProviders, EmailSetup,
SearchMerge, SearchOptions, FaceMode, plus iOS logic tests).

## CI and release

- `.github/workflows/ios.yml` — on push/PR touching `ios/`: SwiftPM tests on Linux; on macOS: XcodeGen, unit + UI tests on
  an iPhone simulator, unsigned simulator `.app` artifact.
- `.github/workflows/ios-release.yml` — manual: fastlane `beta` (TestFlight) / `release` (App Store) / `build`, using
  App Store Connect API key secrets. Needs the paid Apple Developer Program. See [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md).
- fastlane: `ios/fastlane/Fastfile`.

## Docs

| Step | Doc |
|---|---|
| 1. Core features | [docs/FEATURES.md](docs/FEATURES.md) |
| 2. UI/UX | [docs/DESIGN.md](docs/DESIGN.md) |
| 3. Technology | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| 4. Code | `CallVars/` (Core, Services, App, Views, Resources) |
| 5. Testing | `CallVarsTests/`, `CallVarsUITests/`, `Package.swift`, CI |
| 6. Deployment | [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md), `fastlane/` |
| 7. Maintenance | [docs/MAINTENANCE.md](docs/MAINTENANCE.md) |

## Configuration needed from Saul

1. Apple Developer Program enrollment (Apple ID snjackson045@gmail.com) → Team ID, App Store Connect API key → GitHub secrets.
2. iOS OAuth client id in Google Cloud project "callvars" (for Gmail sign-in) → `GOOGLE_IOS_CLIENT_ID` secret.
3. In the app: OpenAI or Gemini key (Settings > AI service); optional Brave / Google search keys, GitHub token, Simli key.
