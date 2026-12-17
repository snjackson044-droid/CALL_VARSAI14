# CallVars iOS — deployment (step 6)

Status (Dec 16, 2026): Saul has an Apple Developer **account** (Apple ID snjackson045@gmail.com, Saul Jackson) but is
**not yet enrolled in the paid Apple Developer Program**. Until he is, nothing can be signed for devices other than his
own (free provisioning, 7-day apps) or uploaded to TestFlight / the App Store. Everything below is ready to run the
moment enrollment is active; no Apple submission has been attempted.

## 0. What's already in the repo

| Piece | Where |
|---|---|
| Xcode project spec (bundle id `com.snjackson.callvars`, version 4.4.27 build 1, usage strings, icon) | `ios/project.yml` |
| fastlane lanes `test`, `build`, `beta`, `release` | `ios/fastlane/Fastfile`, `ios/fastlane/Appfile`, `ios/Gemfile` |
| Manual GitHub workflow that archives an IPA and uploads to TestFlight / App Store | `.github/workflows/ios-release.yml` (`workflow_dispatch`) |
| CI build + tests + unsigned simulator `.app` | `.github/workflows/ios.yml` |

Team ID, keys, certificates and profiles are **never committed**; they come from GitHub secrets or your shell.

## 1. One-time Apple setup (needs Saul)

1. **Enroll** at https://developer.apple.com/programs/enroll/ with Apple ID snjackson045@gmail.com
   (Individual, $99/year; Apple verifies identity, usually within 48 h). Turn on two-factor auth first.
2. Note the **Team ID** (developer.apple.com > Account > Membership details, 10 characters).
3. **Register the bundle id** (Certificates, Identifiers & Profiles > Identifiers > +): App ID, explicit
   `com.snjackson.callvars`, name "CallVars". No extra capabilities are needed (Sign in with Apple/Push are not used).
4. **Create the app record** in App Store Connect (https://appstoreconnect.apple.com > Apps > + > New App): platform iOS,
   name "CallVars" (or "Call Vars AI" if taken), primary language English (U.S.), bundle id `com.snjackson.callvars`,
   SKU `callvars-ios`. (Apple's API can't create app records, so this one step is manual.)
5. **App Store Connect API key**: Users and Access > Integrations > App Store Connect API > Team keys > +, role
   **Admin** (needed for cloud-managed signing; App Manager works with match/manual). Download `AuthKey_XXXXXX.p8`
   once, note the **Key ID** and **Issuer ID**.
6. **Google sign-in for Gmail** (optional but needed for Gmail on iPhone): Google Cloud console > project "callvars" >
   APIs & Services > Credentials > Create credentials > OAuth client ID > **iOS**, bundle id `com.snjackson.callvars`.
   Copy the client id (`NNNN-xxxx.apps.googleusercontent.com`). Keep snjackson045@gmail.com and snjackson044@gmail.com as
   test users on the consent screen.

## 2. GitHub secrets (repo Settings > Secrets and variables > Actions)

| Secret | Value |
|---|---|
| `ASC_KEY_ID` | Key ID from step 5 |
| `ASC_ISSUER_ID` | Issuer ID from step 5 |
| `ASC_KEY_P8` | full text of the .p8 (`-----BEGIN PRIVATE KEY----- ...`) — or base64 of it plus `ASC_KEY_P8_BASE64` = `true` |
| `DEVELOPMENT_TEAM` | Team ID from step 2 |
| `GOOGLE_IOS_CLIENT_ID` | iOS OAuth client id from step 6 (optional) |
| `SIGNING_MODE` | optional: `auto` (default), `match` or `manual` |
| match only | `MATCH_GIT_URL`, `MATCH_PASSWORD`, `MATCH_GIT_BASIC_AUTHORIZATION` (base64 of `user:token` for a private https repo) |
| manual only | `IOS_DIST_CERT_P12_BASE64`, `IOS_DIST_CERT_PASSWORD`, `IOS_PROFILE_BASE64` (an App Store profile for the bundle id) |

**Signing modes**

- `auto` (recommended, nothing else to manage): Xcode automatic signing with cloud-managed distribution certificates,
  authenticated by the API key (`-allowProvisioningUpdates -authenticationKey...`). Requires the Admin-role key.
- `match`: certificates/profiles in a private git repo encrypted with `MATCH_PASSWORD`. Create it once from a Mac:
  `cd ios && bundle exec fastlane match appstore` (with the same env), then CI reads it read-only.
- `manual`: export an Apple Distribution certificate as .p12 and download the App Store profile; base64 both
  (`base64 -i file | pbcopy`) into the secrets.

## 3. Upload to TestFlight from GitHub (no Mac needed)

Actions > **iOS release (TestFlight / App Store)** > Run workflow > branch `ios-swiftui-port` (or main after merge) >
lane `beta`. The job checks the secrets, installs XcodeGen + fastlane, generates the project, signs, sets the build
number to latest TestFlight build + 1, archives `CallVars-4.4.27-N.ipa`, uploads it to TestFlight and keeps the IPA
as a workflow artifact. Processing in App Store Connect takes 10–30 min; then add testers in TestFlight (internal
testers = your team, no review; external testers need a short Beta App Review).

Lane `release` uploads to App Store Connect for the App Store; tick **submit_for_review** to submit right away
(only after the metadata in step 5 exists).

## 4. Same thing from a Mac (Xcode)

1. `brew install xcodegen` and Xcode 15.4+ (16 recommended).
2. `cd ios && xcodegen generate && open CallVars.xcodeproj`.
3. Target CallVars > Signing & Capabilities: Team = Saul's team, "Automatically manage signing" on.
   (Before enrollment: a "Personal Team" lets you run on your own iPhone for 7 days.)
4. Optional Gmail: put the iOS client id in Info.plist `GOOGLE_IOS_CLIENT_ID` and add its reversed id
   (`com.googleusercontent.apps.NNNN-xxxx`) under URL Types.
5. Product > Archive (destination "Any iOS Device") > Organizer > Distribute App > App Store Connect > Upload.

Or with fastlane locally: `cd ios && bundle install && ASC_KEY_ID=... ASC_ISSUER_ID=... ASC_KEY_P8="$(cat AuthKey.p8)" DEVELOPMENT_TEAM=... bundle exec fastlane ios beta`.

## 5. App Store listing checklist (before the first review)

- Privacy policy URL (required; AI chat sends text to OpenAI/Google — say so) and App Privacy answers: data used =
  user content (sent to the AI provider the user configures), no tracking, no ads.
- Age rating questionnaire (unrestricted web access via the Agent Browser → 17+ is likely).
- Screenshots: 6.9" and 6.5" iPhone (3–10 each), app description, keywords, support URL.
- Review notes: the app needs the user's own OpenAI or Gemini key — provide a demo key or demo mode for the reviewer,
  explain the Agent Browser approval gate.
- AI output reporting: Apple Guideline 1.2 expects a way to report objectionable AI content; the Android `AiReport`
  feature is not ported yet (FEATURES.md) — port it before submitting for App Store review (TestFlight internal testing
  doesn't need it).
- Export compliance: `ITSAppUsesNonExemptEncryption = false` (HTTPS only) is set in Info.plist.

## 6. Costs and limits

Apple Developer Program $99/year. GitHub macOS runners use 10× minutes on private repos (public repos are free).
TestFlight builds expire after 90 days.
