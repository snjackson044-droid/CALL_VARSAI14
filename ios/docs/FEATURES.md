# CallVars iOS — feature inventory (step 1)

Source of truth: the Android app at `android/app/src/main/java/com/snjackson/callvars/` (4.4.27, versionCode 49,
172 Java files, ~51k lines). Every Android class was read for this inventory. Status legend:

- **Ported** — the logic runs on iOS (pure rules ported 1:1 and unit-tested, or a native iOS implementation).
- **Partial** — the main path works on iOS; named parts are missing.
- **Stubbed** — the iOS seam (protocol / screen / settings) exists, but the engine is a documented TODO.
- **Not possible on iOS** — iOS does not let third-party apps do it (reason given).
- **Not ported yet** — possible on iOS, not done in this first port.

## 1. Conversation and AI

| Feature | Android class(es) | iOS equivalent | Status |
|---|---|---|---|
| AI chat with tools (OpenAI / any OpenAI-compatible / Gemini OpenAI endpoint) | `AiClient`, `Provider`, `Tools` | `Core/ChatProtocol.swift` (`AIConfig.resolve` = `Provider.apply`, `geminiSafe`, request body, reply + SSE parsing), `Services/AIChatService.swift` (tool loop, 8 rounds, streaming), `Services/ToolRegistry.swift` | **Ported** (same pref keys `provider/url/model/gemini_model`, same secret names `key/gemini_key`) |
| Agent levels (Quick / Main / Specialist / Deep think), rule router, tool filter per specialist | `AgentLevels` | `Core/AgentLevels.swift` (`rules`, `domainOf`, `filterTools`, model per level) | **Partial**: rule router + tool filters ported 1:1 and tested; the optional tiny-model router, Deep-think planner and reviewer passes are TODO |
| Typed chat with Markdown, copy, share | `MainActivity` chat, `ChatMarkdown`, `ChatLinks` | `Views/ChatView.swift` (AttributedString Markdown, context menu Copy/Share) | **Partial**: rich link previews / inline video not ported |
| Read links pasted in chat | `LinkReader` | `PageReader` + `read_page` tool | **Partial** (pages yes; YouTube transcripts / TikTok not ported) |
| Memory (remember / forget facts) | `Brain` (brain.json) | `Services/MemoryStore.swift` | **Ported** |
| History of chats and calls, pin, delete, export | `HistoryDb`, `HistoryHub` | `MemoryStore` (history.json), `HistoryView` | **Partial** (Ideas & Brainstorms notebook, tags, search not ported) |
| Self-knowledge / "what's new" / upgrade notice | `SelfKnowledge`, `assets/whats_new.json` | `Core/WhatsNew.swift`, `Services/SelfKnowledge.swift`, `Resources/whats_new.json` (Android changelog + iOS line), `WhatsNewView` | **Ported** (`whats_new` tool, once-per-update notice) |
| Owner accounts: main Google account snjackson045@gmail.com, older 044 | `OwnerAccount` | `Core/OwnerAccount.swift` | **Ported 1:1** (10 tests) |
| Remote brain (brain/brain.json from repo) | `RemoteBrain` | — | **Not ported yet** |
| Self code / propose self change (draft PR) | `SelfCode`, `SelfChange` | GitHub tool covers read/commit; draft-PR flow TODO | **Not ported yet** |
| AI output reporting (Play policy) | `AiReport` | — | **Not ported yet** (App Store needs a report/block path for UGC-like AI output before review; see DEPLOYMENT.md checklist) |
| Phantom transcript filter | `Phantom` | not needed: Apple's recognizer doesn't hallucinate on silence like Whisper | **Not needed** |

## 2. Voice

| Feature | Android | iOS | Status |
|---|---|---|---|
| Voice call with the AI (turn taking, captions, barge-in) | `LiveConversation`, `TurnTaker`, `EarlyIntent`, `Backchannels`, `ReplyTimer` | `AppModel.startCall`, `SpeechRecognizer` (silence wait = end of turn), `SpeechOutput`, `CallView` | **Partial**: turn-taking + speaking sentence by sentence while streaming + talk-over-to-stop work; full-duplex echo-cancelled backchannels and early drafts not ported |
| Speech-to-text | `AiClient` STT (Whisper / Gemini), `PhoneStt`, `SttAudio`, `MicDoctor`, `Whisper` boost | `SpeechRecognizer` (Speech framework, on-device when available, contextual strings = wake-word grammar) | **Ported** (different engine) |
| Text-to-speech, one male voice everywhere | `AppVoice` | `SpeechOutput` (AVSpeechSynthesizer, best male en voice or the one picked) | **Ported** (OpenAI cloud voices TODO) |
| Response speed presets / silence wait | `ResponseSpeed` | Settings > Voice (preset, 0.30–2.00 s slider) | **Partial** (preset affects model choice + silence wait) |
| Wake word "Hey Call Vars" | `WakeWord`, `ListenService`, `VoskModels`, `BootReceiver` | `Core/WakeWord.swift` (match + sound-alikes ported 1:1), `WakeWordListener` | **Partial — background listening not possible on iOS**: iOS only lets Siri listen while an app is closed; CallVars listens only while open/foreground. Replacement: `AskCallVarsIntent` ("Hey Siri, ask CallVars …") |
| Default digital assistant, "tell any app something" | `Listening` | App Intent + Shortcuts | **Not possible on iOS** (no third-party default assistant role) |
| Voice lock (speaker verification) | `VoiceLock` | — | **Not ported yet** (needs a speaker-embedding model; Core ML possible) |
| Mic test / sound check | `MicTest`, `SoundCheck` | — | **Not ported yet** |
| Bluetooth headset routing | `BluetoothAudio` | `AVAudioSession` `.allowBluetooth/.allowBluetoothA2DP` (iOS routes automatically) | **Ported** (system-managed) |
| Conversation tracker ("sit in") | `ConversationTracker` | — | **Not ported yet** for in-person; **not possible** for phone calls |
| Phone-call audio capture / AI on a real phone call | `MainActivity` call features, `Listening` | — | **Not possible on iOS**: no app access to cellular/FaceTime call audio (CallKit only signals call state) |

## 3. Face

| Feature | Android | iOS | Status |
|---|---|---|---|
| Animated layered face (blink, breathe, think, lip-sync) | `AvatarFace`, `AvatarView`, `FaceView`, `FaceBus`, `ListenReactions`, `RealFace` | `Views/CallView.swift` `LayeredFace` (Canvas + TimelineView), mouth driven by `SpeechOutput.mouth` | **Partial**: drawn look ported; photoreal Real/Real 2 layer sets not ported |
| Realistic (Simli) face | `SimliFace`, `FaceMode`, `assets/simli/face.html` | `Core/FaceMode.swift` (1:1, 9 tests), `Services/SimliFace.swift` (WKWebView + the same face.html, `CVSimli` bridge as a WKScriptMessageHandler), Settings > Face | **Partial**: session/token/fallback/retry ported; streaming his TTS PCM for lip-sync is TODO (AVSpeechSynthesizer `write(_:toBufferCallback:)` → `FaceMode.to16k` → `feed`) |
| Hologram mode (black background, mirror for Pepper's-ghost glass) | `FaceMode` hologram, `FaceScreen` | `CallView` (black bg, `mirrorScale`, `videoFit`), double-tap to exit | **Ported** |
| Face video clips of the user / selfie corner | `FaceVideoView`, `SelfView`, `MirrorView` | — | **Not ported yet** |
| HD projection / Cast / VR side-by-side | `Projection`, `VrMode`, `VrNative`, `NativeEngine` (C++) | — | **Not ported yet** (AirPlay mirroring works system-wide; C++ engines not linked) |

## 4. Web, search and the Agent Browser

| Feature | Android | iOS | Status |
|---|---|---|---|
| Web search Brave + Google merged, DuckDuckGo fallback, options | `WebTools`, `SearchMerge`, `SearchOptions` | `Core/SearchMerge.swift`, `Core/SearchOptions.swift` (1:1, 14 tests), `Services/WebSearchService.swift`, `SearchView` | **Ported** |
| Read a page | `WebTools.readPage` | `PageReader` | **Ported** |
| Weather | `Tools.get_weather` | `Weather` (Open-Meteo, no key) | **Ported** (different source) |
| In-app browser | `InAppBrowser`, `WebHub` | `AgentBrowser` / Browser tab | **Ported** |
| Agent Browser: operator + Coder specialists, observe→decide→act | `AgentBrowser`, `BrowserOperator`, `BrowserIntent`, `PageElements` | `Services/AgentBrowser.swift` (WKWebView, persistent cookies, Desktop/Mobile UA, per-site clear, injected element-numbering JS, screenshots ≤768 px for vision models), `Services/BrowserOperator.swift`, `Core/BrowserIntent.swift`, `Core/PageElements.swift` | **Ported** (upload_file asks the user to pick the file — iOS file inputs are user-only) |
| Approval gate (sign-in, submit, payment, send, code, account) + user's own yes | `ApprovalGate`, `Approvals` | `Core/ApprovalGate.swift` (1:1, 7 tests), `ApprovalCard`, voice/typed approve/deny intercepted in `AppModel.send` (never via the AI), 10-min timeout = deny | **Ported** |
| Step limits 40/25/15, loop guard, +15 on request | `LoopGuard` | `Core/LoopGuard.swift` (1:1, 4 tests) | **Ported** |
| Saved logins, only on their own site | `LoginVault` | `LoginVault` (Keychain passwords), `Core/LoginRules.swift`, `BrowserIntent.hostMatches`, `SavedLoginsView` | **Ported** |
| 2FA / questions typed straight into the page | `BrowserOperator.ask_user` | `ask_user secret=true` → typed into the element, never sent to the AI; secret answers in chat are intercepted | **Ported** |
| Investigate (public-records research) | `Investigate` | — | **Not ported yet** (web_search + read_page cover the basics) |

## 5. Email

| Feature | Android | iOS | Status |
|---|---|---|---|
| Email accounts list, providers, servers | `EmailAccounts`, `EmailProviders`, `EmailScreen` | `Core/EmailSetup.swift` (`EmailAccount`), `Core/EmailProviders.swift` (1:1), `EmailStore`, `EmailAccountsView` | **Ported** |
| Gmail "Sign in with Google", defaulting to snjackson045@gmail.com | `EmailOAuth` (AccountPicker + Play services) | `GoogleSignInService` (ASWebAuthenticationSession + PKCE, `login_hint` = `OwnerAccount.pickerDefault`), refresh token in Keychain, Gmail REST API (`GmailTransport`) | **Ported — needs config**: an **iOS OAuth client id** must be created in Google Cloud project "callvars" (bundle id `com.snjackson.callvars`) and put in `GOOGLE_IOS_CLIENT_ID` + URL scheme (project.yml). Until then the button explains it |
| 4.4.27 one-time migration 044→045 | `EmailAccounts.migrateOwnerAccount` | `EmailStore.migrateOwnerAccount` (same flag `owner_account_045_migrated_4427`) | **Ported** |
| Who may be answered (no-reply, bulk, OTP, bank alerts, own mail), safe reply, threading | `EmailRules` | `Core/EmailRules.swift` (1:1, 9 tests) | **Ported** |
| Which accounts the chat tools can use, messages | `EmailSetup` | `Core/EmailSetup.swift` (1:1, 4 tests) | **Ported** |
| list_emails / send_email / email_inboxes tools | `Tools` | `ToolRegistry` (send asks on screen first) | **Ported** for Google-linked Gmail |
| App-password IMAP/SMTP (Yahoo, AOL, iCloud, Zoho, other) | `EmailAccounts` (JavaMail) | `MailTransport` protocol, `UnsupportedIMAPTransport` | **Stubbed**: iOS has no IMAP/SMTP library; TODO Network.framework client or MailCore2 |
| Outlook / Hotmail | `EmailOAuth` (needs Azure client id, empty on Android too) | — | **Not supported** (same as Android) |
| Background inbox watch every 15 min + auto-reply | `EmailMonitor`, `EmailAutoReply`, `EmailAutoReplyWorker` | — | **Not possible as on Android**: iOS BGAppRefresh runs at the system's discretion (not every 15 min) and can't be relied on for auto-replies. Rules are ported so a server-side or BGTask version can reuse them |
| Calendar list/create | `Tools` (Android calendar provider) | — | **Not ported yet** (EventKit, needs NSCalendarsFullAccessUsageDescription) |

## 6. Live streaming and media

| Feature | Android | iOS | Status |
|---|---|---|---|
| Live Studio: RTMP(S) to YouTube / Facebook / Twitch / Kick / TikTok / custom, multistream, scenes, overlays | `LiveStudio`, `StudioVideo`, `StudioMixer`, `StudioCamera`, `StudioAudio`, `StudioService`, `StudioDestinations` | `Services/LiveStreaming.swift` (destination presets, keys in Keychain, `RTMPPublisher` protocol), `LiveStudioView` | **Stubbed**: no native RTMP on iOS; TODO HaishinKit behind `RTMPPublisher` |
| One-tap Connect / Link all (stream keys from desktop pages) | `LiveConnect` | — | **Not ported yet** (AgentBrowser could drive it) |
| YouTube account link / Facebook go-live API | `YouTubeAccountLink`, `LiveGoLive` | — | **Not ported yet** |
| Live chat reading (Twitch IRC, YouTube API), room ear | `LiveChat`, `LiveRoomEar` | — | **Not ported yet** |
| Social videos post/save | `SocialVideos`, `AppConnector`, `ShareActivity` | ShareLink in chat | **Partial** (share sheet only) |
| AI music/video (Replicate), Creative Studio, 3D–7D renders, physics | `MediaGen`, `StudioGen`, `CreativeStudio`, `StudioRenderer`, `StudioAssembler`, `Physics4D`, `NDGeometry` | — | **Not ported yet** |
| Image generation | `AiClient` images | — | **Not ported yet** (`create_image` tool) |

## 7. Devices, cameras, other apps

| Feature | Android | iOS | Status |
|---|---|---|---|
| Security cameras RTSP / ONVIF / Wyze / Ring, AI watch | `Cameras`, `CameraStore`, `CameraWatch`, `FrameGrabber`, `Onvif`, `Wyze`, `WyzeApi` | — | **Not ported yet** (needs an RTSP decoder; ONVIF discovery needs the multicast entitlement) |
| Look around / hazard watch / Fix-It (vision) | `CameraWatcher`, `HazardWatch`, `FixIt` | — | **Not ported yet** (AVCapture + vision model; camera usage string already declared) |
| Smart glasses (AIXcore) | `Glasses`, `SmartGlasses` | — | **Not ported yet** (audio routes via Bluetooth automatically) |
| Cars and machines: OBD-II (classic BT SPP), Modbus RTU (USB serial), Modbus TCP, OPC UA | `Machines`, `ObdLink`, `Modbus`, `UsbSerial` | — | **Not possible on iOS** for classic-Bluetooth SPP and USB serial without MFi; Modbus TCP over Wi-Fi is possible (not ported yet) |
| Remote machines over SSH | `RemoteAccess` | — | **Not ported yet** (needs an SSH library) |
| Screen sharing, game coach | `ScreenShare`, `ScreenShareService`, `GameCoach` | — | **Not ported yet** (ReplayKit broadcast upload extension) |
| Open / share to other apps, app links | `AppConnector`, `AppLinks` | ShareLink | **Not possible on iOS** to list or control other apps; sharing works |
| Answer my chats (WhatsApp, Telegram, Slack… via notifications) | `ChatReply`, `ChatReplyService`, `ChatReplyReceiver` | — | **Not possible on iOS**: no notification-listener / direct-reply access for third-party apps |
| Permissions center | `PermissionCenter` | iOS asks per feature (usage strings in Info.plist) | **Ported** (system) |
| Self-upgrade | `Updater` | App Store / TestFlight updates | **Ported** (system) |

## 8. Store agent

| Feature | Android | iOS | Status |
|---|---|---|---|
| E-commerce agent, Practice store, 10 connectors (Shopify, Amazon, eBay, Etsy, Woo, Square, BigCommerce, Wix, Walmart), daily cycle, policy/approvals | `StoreHub`, `StoreAgent`, `StoreCycle`, `StorePolicy`, `StoreDb`, `PracticeStore`, `*Connector`, `StoreModels`, `StorePlatforms`, `StoreHttp`, `RestConnector` | — | **Not ported yet** (pure logic; the next candidate for porting) |

## 9. Settings, storage, security

| Feature | Android | iOS | Status |
|---|---|---|---|
| Encrypted secrets (AES-256-GCM, Android Keystore) | `SecureStore`, `Secrets`, `CallVarsApp` migration | `KeychainStore` (`kSecAttrAccessibleWhenUnlockedThisDeviceOnly`, never synced/backed up), same secret names | **Ported** |
| Plain settings | SharedPreferences "callvars" | UserDefaults + `@AppStorage`, same key names (`Pref`) | **Ported** |
| Key backup file (PIN-encrypted .cvkeys) | `KeyVault` | — | **Not ported yet** (CryptoKit AES-GCM + PBKDF2 can read the same format; import would fill the Keychain 1:1) |
| Whole-app backup .zip | `Backup` | iOS device backup covers Application Support (no secrets in it) | **Ported** (system) |
| Settings screens | many | `SettingsView` (AI, voice, wake word, agent levels, search, GitHub, face, about), `EmailAccountsView`, `SavedLoginsView`, `LiveStudioView` | **Ported** for every ported feature |
| Voice-guided setup / spoken help | `VoiceGuide`, `SpokenGuide` | — | **Not ported yet** |
| Cleartext only to the LAN | `Net` + network_security_config | ATS `NSAllowsLocalNetworking` | **Ported** |
| GitHub tools (repos, files, commits, issues, PRs, write/commit with confirmation) | `Tools.github` | `Services/GitHubService.swift` (REST + Git Data API for multi-file commits) | **Ported** |
| Offline brain (on-device LLM) | `Offline` (MediaPipe) | — | **Not ported yet** |

## Summary counts

- Fully ported (logic or native equivalent): AI chat + providers, tools loop, memory, what's new, OwnerAccount, STT, TTS,
  hologram, web search (Brave+Google+DDG), page reading, weather, Agent Browser + approval gate + loop guard + saved logins,
  email rules/providers/setup/migration, Gmail via Google sign-in (needs the iOS client id), GitHub tools, Keychain store,
  settings.
- Partial: agent levels (no model router/planner), voice call (no full duplex), wake word (foreground only), layered face
  (one look), Simli (no lip-sync audio feed), history, link reading.
- Stubbed: RTMP live streaming, IMAP/SMTP app-password mail.
- Not possible on iOS: phone-call audio, background wake word, default assistant, answering other apps' chats,
  controlling other apps, classic-BT/USB serial machines, 15-minute background inbox auto-reply.
- Not ported yet: store agent, cameras, Creative Studio/media generation, screen share, SSH, voice lock, offline LLM,
  KeyVault import, calendar, AI report, remote brain, voice guide.
