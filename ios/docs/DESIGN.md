# CallVars iOS — UI/UX (step 2)

The Android app is one FaceTime-style call screen with an overflow ("More") menu that opens dozens of full-screen
Activities/dialogs built in code (`Ui.java`, Material widgets). The iOS version follows Apple's Human Interface
Guidelines instead of copying Material. No Figma: the SwiftUI views are the design.

## Navigation

| Android | iOS (SwiftUI) |
|---|---|
| Call screen is the home screen; chat panel inside it | `TabView` with 5 tabs: **Chat**, **Call**, **Browser**, **Live**, **More** (`RootView`) |
| Overflow menu (⋮) → feature screens | **More** tab: `List` + `NavigationStack` + `NavigationLink` rows (`MoreView`) |
| Settings Activity with long scrolling cards | `Form` with `Section`s, header/footer help text (`SettingsView`) |
| AlertDialog yes/no (`Approvals`) | `.alert(isPresented:presenting:)` driven by `AppModel.confirmation` |
| Agent Browser approval card overlaid on the page | `.sheet(item:)` with `.presentationDetents([.medium])`, `interactiveDismissDisabled()` (`ApprovalCard`) |
| Question card (2FA, "what should I do?") | Sheet with `TextField` / `SecureField` (secret answers typed into the page, never sent to the AI) |
| Toasts / status lines | Inline secondary text, `ProgressView`, task bar under the address bar |
| Bottom-sheet menus | `Menu` in the toolbar (`ellipsis.circle`) |
| Features iOS can't do | Greyed rows in More → "On Android only (for now)" with the honest reason (`AndroidOnly`) |

## Screens

- **Chat** — message bubbles (user = accent colour, CallVars = `secondarySystemBackground`, notes = orange tint),
  Markdown via `AttributedString`, text selection, context menu Copy / Share, `ContentUnavailableView` empty state,
  input in `safeAreaInset(edge: .bottom)` on `.bar` material, "New chat" (`square.and.pencil`).
- **Call** — his face (`LayeredFace` Canvas or the Simli video) in a rounded card, live captions, one large
  `borderedProminent` Call/End button (green/red), status line for the Simli fallback. Hologram mode: pure black, no
  chrome, optional horizontal mirror, double-tap to leave.
- **Browser** — address field with `.URL` keyboard, back/reload, the page full width, task bar (task, status,
  Pause/Resume, Take over/Hand back, Stop) while an agent task runs, toolbar menu (Desktop site toggle, Saved logins,
  Clear this site).
- **Live** — destinations list with server, `SecureField` stream key, help text; the iOS limitation shown at the top;
  Go live disabled until an RTMP engine ships.
- **More** — Email accounts, Web search, History (swipe to delete/pin, share export), What's new, Settings, Android-only list.

## SF Symbols used

`bubble.left.and.bubble.right`, `phone.fill`, `phone.down.fill`, `safari`, `dot.radiowaves.left.and.right`,
`ellipsis.circle`, `envelope`, `magnifyingglass`, `clock.arrow.circlepath`, `sparkles`, `gearshape`, `key`, `trash`,
`chevron.backward`, `arrow.clockwise`, `arrow.up.circle.fill`, `square.and.pencil`, `creditcard`,
`chevron.left.forwardslash.chevron.right`, `person.badge.key`, `paperplane`, `doc.badge.arrow.up`,
`person.crop.circle.badge.plus`, `checkmark.seal.fill`, `info.circle`.

## Accessibility and appearance

- **Dynamic Type**: only text styles (`.title2`, `.headline`, `.callout`, `.footnote`, `.caption`) — no fixed font sizes.
- **Dark mode**: semantic colours only (`systemBackground`, `secondarySystemBackground`, `.primary/.secondary`,
  accent colour asset); hologram mode is intentionally black in both.
- **VoiceOver**: icon-only buttons have `accessibilityLabel`s ("Send", "Back", "Reload", "New chat"); the face has a label.
- **UI-test identifiers**: `chatInput`, `callButton`, `captions`, `settingsLink`, `approveButton`, `googleSignIn`,
  `openaiKey`, `saveKeys`.
- **Haptics / motion**: the face animation uses `TimelineView(.animation)`, which pauses off screen.
- iPhone only (`TARGETED_DEVICE_FAMILY = 1`), portrait + landscape.

## Voice-first rules carried over

- Spoken replies: no lists/markdown/URLs (`AIChatService.spokenStyle`), spoken sentence by sentence while streaming.
- Approvals can be answered by voice ("approve"/"deny") — intercepted on the phone, never decided by the AI.
- A spoken 2FA code goes straight into the page and shows as "••••" in chat.
