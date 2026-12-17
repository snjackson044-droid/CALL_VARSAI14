# CallVars iOS — maintenance (step 7)

## Versioning (aligned with Android)

| | Android | iOS |
|---|---|---|
| User-facing version | `versionName` `4.4.27` (android/app/build.gradle) | `MARKETING_VERSION` `4.4.27` (ios/project.yml → CFBundleShortVersionString) |
| Build counter | `versionCode` 49 | `CURRENT_PROJECT_VERSION` starts at **1** for 4.4.27; fastlane sets it to latest TestFlight build + 1 on each upload |

Rules:

1. Both apps share the marketing version. A feature release bumps both (`4.4.28`), even if only one platform changed
   (the other gets a "no changes on this platform" line, or skip a store upload).
2. iOS build numbers only go up within a marketing version (App Store Connect rejects duplicates); fastlane handles it.
3. `whats_new.json`: the Android file is the master changelog. Copy the new entry into
   `ios/CallVars/Resources/whats_new.json`, adding an "iOS:" line when iOS behaviour differs.
4. Branch names follow Android: `v4.4.28-<topic>`; iOS-only work: `ios-<topic>`.

## Release checklist

1. `git pull` main; create the version branch.
2. Bump `MARKETING_VERSION` in `ios/project.yml` (and Android `versionName`/`versionCode`).
3. Update both `whats_new.json` files.
4. Port any Android logic change (see parity below) and its unit test.
5. Local check without Xcode: `cd ios && swift test` (Core logic, runs on Linux/macOS).
6. Push; wait for **iOS build and test** (`.github/workflows/ios.yml`) to go green (SwiftPM tests on Linux, Xcode unit +
   UI tests on a simulator, unsigned simulator .app artifact).
7. Smoke test the simulator app or a TestFlight build: chat reply, call (speak + reply), web search, Agent Browser
   approval card (try "go to github.com and sign in"), Gmail sign-in starts on snjackson045@gmail.com, Settings saves keys.
8. Run **iOS release** workflow, lane `beta` → TestFlight. Test on a real iPhone.
9. Lane `release` (with metadata and screenshots up to date) → submit for review.
10. Tag `ios-v4.4.28-<build>` after Apple approves; merge to main.

## Keeping feature parity

- `ios/docs/FEATURES.md` is the parity ledger: every Android class has a row with its iOS status. Update the row in the
  same PR that changes either side.
- **Pure logic is ported 1:1** into `ios/CallVars/Core/` with the Android name (OwnerAccount, ApprovalGate, LoopGuard,
  PageElements, BrowserIntent, AgentLevels rules, EmailRules, EmailProviders, EmailSetup, SearchMerge, SearchOptions,
  WakeWord, FaceMode). When an Android plain-Java class or its JUnit test changes, change the Swift file and the matching
  XCTest the same way (tests are ported assertion-for-assertion, so a diff of the two test files shows drift).
- Same names across platforms: SharedPreferences keys = UserDefaults keys (`Pref`), Secrets names = Keychain item names
  (`SecretKey`), AI tool names/arguments = Android `Tools` schema. Don't rename on one side only.
- Regexes: Java `Pattern` strings are copied verbatim into `Rx(...)`; `find` vs `matches` semantics are preserved by
  `Rx.find` / `Rx.matches` (whole string).
- New Android features that iOS can't do: add the row with "Not possible on iOS" and a line in `AndroidOnly` (More tab).
- Quarterly: re-check "Not ported yet" rows; highest value next: AiReport (App Store), store agent, calendar (EventKit),
  KeyVault import, RTMP (HaishinKit), IMAP.

## Dependencies and toolchain

- No third-party Swift packages. Revisit Xcode/iOS minimums once a year (WWDC): `deploymentTarget` in project.yml.
- fastlane pinned `~> 2.225` in `ios/Gemfile`; `bundle update fastlane` when App Store Connect changes break uploads.
- CI uses `macos-latest` and picks the newest available iPhone simulator automatically.

## Secrets hygiene

Never commit `.p8`, `.p12`, `.mobileprovision`, `.cvkeys`, API keys or OAuth client secrets (`ios/.gitignore` blocks the
file types). Rotate the App Store Connect API key if it leaks (revoke in App Store Connect, update `ASC_*` secrets).
