# Call_Vars AI14 for Android

A FaceTime-style live call with CallVars, a male AI (he / him, one male voice):

- **Live face**: record two 10-second clips of yourself in the app (Face > listening clip, talking clip). The app loops
  them and switches to the talking clip while the AI speaks. Or use a photo, which breathes, blinks, nods and lip-syncs.
- **Real conversation**: listens while it talks, says "mm-hm" at your pauses, stops when you cut in, bold live captions.
- **Skills** (needs an AI key in Settings): writes code (shown on screen and saved), weather (Open-Meteo, your
  location), your phone's calendars (synced Google Calendar included), email (IMAP/SMTP with an app password),
  GitHub (personal access token), and the Call_Vars equation engine (same C++ code, via JNI).
- **Brain**: knows you and your projects, learns your GitHub repos, remembers facts from every call (edit them under Brain).
- **Settings** (full screen): voice, speed, his volume, call and media volume, permission switches with Allow buttons, what he may do on his own, AI service, accounts, his workspace.
- **+**: share a photo, video (frames + transcribed audio), audio (transcribed), or file with him.
- **Code workspace**: he writes files, runs JavaScript to test them, and opens HTML he builds full screen.
- It asks before sending email, adding events, filing issues or committing files.

## New in 4.4.8: one male voice, no phantom "didn't understand", deeper answers

- **CallVars is a man with one male voice.** Every spoken line (answers, errors, prompts, calls, guides, glasses, studio
  voiceovers) goes through `AppVoice`: one engine (Google TTS when installed) and one male voice, the male one picked in
  Settings or else the best installed male voice for the phone's language, saved as `phone_voice`. No male voice on the
  phone: the default voice at a lower pitch. Female voices are gone from the picker, saved female choices are cleared, and
  the old default name "Emma" becomes "CallVars". The saved voice now applies from app start (typed chat included), not
  only after a call starts. App text and the persona say he / him.
- **Never listens while speaking.** On the loudspeaker the call mic is muted while he talks and for 0.9 s after (voice
  interrupting now needs a headset; tap to stop him on the loudspeaker); the phone recognizer starts only after his voice and
  its echo end; the wake-word listener lets go of the mic while he speaks. Empty, garbled or his-own-voice transcripts are
  dropped silently (no spoken "say that again"), and Gemini's "there is no speech in this audio" style replies count as
  empty instead of being answered.
- **Depth.** Typed chat gets expert, structured, long answers when the question calls for it (short for small talk), a high
  output limit, and gemini-2.5-pro for real questions on Gemini (falls back to the saved model if the key can't use it).
  Spoken replies stay conversational and are cut near 900 characters with "The full answer is in chat". "Latest / news /
  research" questions on Gemini use Google Search grounding and list sources; without it the normal answer is used. Long
  replies are read in pieces under the engine limit. He is an expert troubleshooter and reads the new `app_diagnostics`
  tool (Copy diagnostics report) before troubleshooting the app.

## New in 4.4.3: Google Play policy release

- **Report AI output**: "⚑ Report" under every AI reply in Chat (text, code, links, pictures), long-press the live caption,
  Report on generated pictures, videos and music, ⚑ Report in Live Studio (the co-host's last line), Report AI content in
  Creative Studio, and three dots > Report. Reasons: offensive, harmful, sexual, hateful, false/misleading, other, plus an
  optional note. Reporting hides the output on the phone, saves it in Settings > Reports, and opens the user's mail app with
  the report addressed to the developer (`AiReport.DEV_CONTACT_EMAIL`). Settings > About also has Report a problem.
- **No photo, video, audio or storage permissions**: pictures and videos come from the Android Photo Picker (AndroidX
  `PickVisualMedia`) or a share. The smart-glasses gallery watcher is replaced by a **Pick glasses photos** button.
  Weather uses approximate location only (no `ACCESS_FINE_LOCATION`).
- **HTTPS everywhere**: cleartext is refused for internet hosts; public `http://` links are opened as `https://`. Devices on
  the user's own network (machine HMIs, local AI servers like Ollama / LM Studio at `http://192.168.x.x`) still work through a
  local-only socket client (`Net.java`). RTSP cameras and Modbus are unaffected.
- **Encrypted keys**: the OpenAI and Gemini keys, GitHub token and email app password moved into the encrypted store
  (EncryptedSharedPreferences, Android Keystore AES-256-GCM); existing values are migrated on first launch.
- **Always listening** and the in-app wake phrase are off by default and show a prominent disclosure (what is recorded, the
  microphone foreground service and its notification, how to stop) before they turn on; the notification has Stop.
- **Consent notices**: a one-time consent notice before the first Conversation tracker session, and a one-time acceptable-use
  notice (public information only, no stalking or harassment) before Investigate.
- **Generic for every user**: the built-in knowledge no longer assumes who the user is (Settings > Your name), and
  propose_self_change only works on a repo the user enters (Settings > Accounts), with no default.
- 16 KB page alignment for the app's own native libraries (`libcallvars.so`, `libcallvarsvr.so`).

## New in 4.0: store agent, full history, Creative Studio

Still Play-safe: no AccessibilityService, no QUERY_ALL_PACKAGES (installed apps come from the launcher `<queries>` already in
the manifest), no new dangerous permissions. New libraries: WorkManager (daily check) and Media3 Transformer + effects
(movie assembly on the phone). All untested against real store accounts, a real Replicate account and real devices so far.

### Autonomous e-commerce store agent (three dots > My store agent)

- **Practice store** (default, SQLite on the phone, clearly labeled "Practice store, no real money or customers"): sample
  products, categories, stock, three suppliers with prices, 45 days of orders with paid / pending / failed / canceled /
  late / suspicious cases, customer messages (routine and sensitive) and expenses. Add your own planned products and
  suppliers, run research and margin math, draft listings and ads. Pretend order / pretend message buttons, reset.
- **Real connectors** behind one interface (`StoreConnector`): Shopify (Dev Dashboard client credentials or an older
  `shpat_` token), Amazon SP-API, eBay Sell + Message APIs, Etsy Open API v3 (keystring:shared secret), WooCommerce,
  Square, BigCommerce, Wix (Stores catalog v1), Walmart Marketplace. Keys are stored encrypted (Android Keystore,
  `SecureStore`), never in backups. Each has Test connection, where-to-get-keys help (spoken too) and a capability list
  that says yes / limited / no per feature; unsupported actions fail with the reason and are never reported done.
- **Modules**: store management (weak, outdated and unsold listings, auto-improved descriptions), product research (live
  web search through OpenAI's Responses web search tool when the AI service is OpenAI; otherwise labeled as model-only),
  margin calculator with platform fee estimates, supplier comparison (landed cost, lead time), order monitoring (unpaid,
  failed, late, canceled, possible fraud), customer service (routine questions answered or drafted, sensitive ones
  escalated), marketing (ad copy, CapCut video scripts, emails, social posts, discount ideas), finances (day / week / month
  sales, product costs, fees, your expenses, estimated profit, unusual activity), inventory (low stock, reorder quantity
  from sales pace and supplier lead time).
- **Autonomy rules**: on its own it updates descriptions, organizes categories, answers routine questions, makes
  marketing, analyzes sales and prepares inventory recommendations. It asks first (approval queue + notification + voice)
  before spending money, buying inventory, refunds, price changes over your threshold (10% by default), supplier
  agreements, accessing or moving funds and legal commitments. Approving runs the API call where one exists; money moves,
  supplier deals and legal commitments are recorded and left for you to finish. Every attempt goes to the Action log
  with the store's answer.
- **Daily check** (WorkManager, 9:00 AM by default, turned on the first time you open the store agent): store status,
  orders, payments, inventory, inquiries, sales, problems, improvements, report. The owner report (orders, sales, est.
  gross profit, expenses, inventory, customer service, pending orders, marketing, problems) is saved, shareable as text,
  read aloud, and also saved in History.
- **Voice**: Guide me on every page (speaks each step, listens for next step / repeat / go back / do it / stop / approve /
  deny / read today's report / how do I get my Shopify key), Open my store walkthrough (platform, sign up, keys, test,
  move my practice products with one approval, go live), and call commands ("read today's report", "open CapCut with my ad").
- **App links**: every launchable app; pin with a role (Ads & video, Payments, ...); open, or send text + pictures/videos
  with ACTION_SEND / ACTION_SEND_MULTIPLE (text also copied, since CapCut ignores shared text). Payment apps (Chime, Cash
  App, Venmo, PayPal, banks) open only: no public payments API, so the agent can't read balances or move money.

### Full history (three dots > History & ideas)

Before 4.0 conversations lived only in memory until the app closed; only learned facts were saved (brain.json). Now every
call and typed chat line is saved (SQLite on the phone) into conversations with titles (AI-written after a call when a key
is set), dates, search, pin, favorite and tags (Idea, Brainstorm, Store, Movie, Code, Work, Personal, To do, your own);
store reports and Studio sessions are saved too. Resume any conversation (it goes back on screen and into his context),
share one or export everything as Markdown. Ideas & Brainstorms notebook ("save this idea", or the save_idea tool). Ask
"what did we brainstorm yesterday?". Migration: the earlier learned facts become one read-only "What I remembered before 4.0" entry.

### Creative Studio (three dots > Creative Studio)

- **Template library**: starter presets (ads, product promos, social posts, intros and titles, trailers, scene presets,
  dimension sequences) plus templates the AI writes for you.
- **Dimension modes** (on the phone, free): **3D** scenes (city, product turntable, neon tunnel, planets, terrain) with
  orbit / dolly / crane / push-in / handheld moves; **4D = 3D + time** with real physics at 240 steps a second (rigid bodies
  with gravity and impulse collisions, fire / smoke / sparks particles, Verlet cloth in wind, a position-based fluid, true
  sub-frame motion blur, a spring-damper camera); **5D-7D**: exact n-cubes, n-simplices and n-orthoplexes rotated in every
  plane of n-D space and projected n-D -> ... -> 3D -> screen, labeled in-app as visualizations of extra spatial dimensions
  (projections). Also usable as VFX layers and a hypercube transition.
- **VFX layers**: fire, sparks, smoke, hypercube element, light leaks, grain, vignette, letterbox, color grades
  (teal-orange, warm, cool, noir, vivid), titles, fade / flash / hypercube transitions, image camera moves and 2.5D depth
  parallax (a Replicate depth map, or an estimated depth if you skip it).
- **Movie production**: script (AI or yours) -> scene breakdown and storyboard thumbnails -> shot list (type, camera,
  dimension, VFX, grade, transition, title, voiceover per shot) -> generate shots -> sound (Replicate music, your own audio,
  on-phone text-to-speech voiceover) -> assemble on the phone with Media3 Transformer (720p H.264/AAC) -> save to gallery
  (Android 10+, no storage permission) / send to CapCut via App links / share.
- **Cloud generation** on your own Replicate token: pictures (flux-schnell, about $0.003), video shots (your video model,
  minimax/video-01 about $0.50), depth maps, image-to-3D turntables (firtoz/trellis), music. Every paid run asks first
  with the model, prompt and an estimated cost. Long renders are cloud generations; the assembly itself is on the phone.

## New in 3.9: smart glasses, response speed, Wyze

Still Play-Store-safe: no new permissions, no new foreground service, no unofficial access to the glasses' app, and he
still asks before acting for you or spending AI calls on his own.

### Smart glasses (AIXcore glasses, like the gs-98 / OLOIU ECHO094 kind)

**Three dots > Smart glasses** (or **Settings > Smart glasses**). These white-label glasses work as a Bluetooth headset,
take photos and videos with their own button, and hand them to the phone through the AIXcore app
(`com.legend.smartwatch.aigadgets`) over the glasses' own Wi-Fi. They have no public SDK and no live video for other apps;
the app doesn't touch AIXcore's private protocol.

1. **His ears and voice**: **Choose my glasses** (from your paired Bluetooth devices) and turn on **Glasses mode**. When the
   glasses connect he says "Glasses connected" (an `AudioDeviceCallback`, no extra permission), calls with him go to the
   glasses (the 3.6 Bluetooth routing, `setCommunicationDevice` on Android 12+), and, if you turn it on, Always listening
   hears you through the glasses' microphone (keeps the glasses in headset mode while listening, so it's off by default).
2. **Touchpad button**: while Glasses mode is on, a `MediaSession` takes the glasses' media buttons: tap (play / pause /
   headset hook) = talk to him, next = "what am I looking at", previous = stop talking, each changeable. Glasses mode off
   (or the glasses disconnected) means no session, so media buttons are left alone. Android sends buttons to the app that
   played sound last; he claims them when Glasses mode turns on and whenever he speaks.
3. **See what the glasses capture**:
   - **Share > Call_Vars AI14** from AIXcore's album (or any app): one or several photos and videos; he describes them and
     you can ask about them (videos: frames plus the transcribed audio, the 3.6 media pipeline). A new invisible
     `ShareActivity` forwards the share into the app's own task.
   - **Watch for new glasses media** (opt-in, cost notice first): a `ContentObserver` on the gallery (the existing Photos and
     videos permission), optionally only the album AIXcore saves into, while the app or Always listening runs. Each new
     photo or video gets one AI look and a spoken description (or only a notification, if you choose), capped at 30 an hour.
   - **Voice**: "what am I looking at" / "what did my glasses just see" (`glasses_look`, newest glasses photo),
     "open AIXcore" (`open_aixcore`), "take a picture with my glasses" (`glasses_take_picture`: he explains there's no
     remote shutter, you press the button, and he looks at the next photo that arrives within five minutes),
     `glasses_watch`, `glasses_status`.
4. **Help** explains honestly: no live video from these glasses to other apps; photos arrive after AIXcore syncs them over the
   glasses' Wi-Fi; how to share from AIXcore or save to the gallery and pick that album.

### Response speed

**Settings > Response speed**, or the **⚡** button on the call screen. Applies to calls and to wake-word (Always
listening) conversations.

- **Wait after you stop talking**: 0.30 to 2.00 s. The default dropped from 0.65 s (3.8, fixed) to **0.50 s** (Balanced).
- **Presets**: **Fast** (0.35 s wait, replies up to 2 sentences, a smaller model: `gpt-4.1-nano` on OpenAI, or the quick
  model you type for another service; falls back to your main model if that name doesn't work), **Balanced** (default:
  0.50 s, up to 3 sentences, your main model), **Thorough** (0.90 s, longer replies allowed, optionally a different model).
  Reply length is a spoken-length instruction to the model; code and tool calls are never cut.
- **Start talking at his first sentence** (new default **on**): the reply is streamed (`stream: true`) and spoken sentence
  by sentence, with phone voices and AI voices (each sentence's audio is fetched while the one before plays). Services that
  don't stream fall back to the whole reply automatically.
- **Interrupt him by talking** (default on, as before): off means he finishes and ignores the mic while he speaks.
- **Speaking speed** slider (0.5x to 2.0x), the same setting as before, now also on the call screen.

### Wyze, easy to find

A big **Wyze cameras** tile on the Security cameras screen, **Three dots > Wyze cameras**, **Settings > Security cameras >
Wyze**, and saying "show my Wyze cameras" (`show_wyze_cameras`; also handled on the phone without an AI key).

1. **Sign in to Wyze** (optional): your Wyze email and password plus an API Key ID and API Key from
   [developer-api-console.wyze.com](https://developer-api-console.wyze.com), the same sign-in docker-wyze-bridge and wyze-sdk
   use (unofficial; Wyze can change it). Stored only in `EncryptedSharedPreferences` (email, API key, tokens and Wyze's
   hashed form of the password; the plain password is never stored) and never logged. Lists every camera with name, model,
   online / offline and its thumbnail; **Events** shows the last 24 hours (motion, person, vehicle, package...) with
   snapshots, **Play clip**, and **Describe** (one AI vision call). Voice: `wyze_latest_event`, `open_wyze_app`.
2. **Watch live** per camera: the camera's own RTSP if you added it (guided steps: Wyze app > camera > Settings > Advanced
   Settings > RTSP; Cam v3 firmware 4.36.16+ and Pan v3 4.50.16+), or your docker-wyze-bridge address, otherwise **Open in
   the Wyze app**. RTSP and bridge cameras work without signing in.
3. **Sign-in help** covers wrong password (and Google / Apple sign-up accounts), API key problems, two-step verification
   (this app can't enter codes; RTSP, the bridge and the Wyze app still work) and rate limits.

New permissions in 3.9: **none** (the Review permissions screen describes the new uses of Photos and videos, Nearby
devices and the microphone service). Package visibility added for AIXcore and the Wyze app.

Setup you do once: pair the glasses in Android Bluetooth settings, then Smart glasses > Choose my glasses and Glasses mode;
in AIXcore, sync and share photos to Call_Vars AI14 (or save them to the gallery and pick that album + Watch for new glasses
media); for Wyze, create an API key at developer-api-console.wyze.com and sign in, and/or turn on RTSP / run a bridge.

## New in 3.8: security cameras

**Three dots > Security cameras** (or **Settings > Security cameras**). Still Play-Store-safe: no unofficial camera
APIs, no new runtime permissions, and he still asks before acting for you.

1. **RTSP / ONVIF cameras**: **+ Add camera** with the camera's `rtsp://` (or `rtsps://`) address, or **Find on Wi-Fi**,
   which sends an ONVIF WS-Discovery probe on the local network and then asks the chosen camera for its stream address
   (ONVIF `GetProfiles` / `GetStreamUri` with your camera login). Live video uses AndroidX Media3 ExoPlayer with its RTSP
   extension (`media3-exoplayer-rtsp` 1.11.1). The Cameras page shows a live grid (first four live, the rest tap to
   view); tap a camera for full screen with **What's happening?**, **AI watch**, **Sound**, **Show on TV** (HDMI / USB-C /
   Miracast through the 3.6 external-display support, or Android's screen cast) and **Edit**; hold a tile to edit or
   delete. User names and passwords are kept in `EncryptedSharedPreferences` (Android Keystore), never in the settings
   file, the export .zip or Android backups; a password typed inside the URL is moved there too.
2. **Wyze**: **Wyze** asks for your **Wyze bridge** address and the camera's name and builds
   `rtsp://<bridge>:8554/<camera-name>` (lower case, dashes for spaces), or takes the address from the camera's own RTSP
   setting. The in-app help explains both: Wyze added RTSP to the regular firmware of the Wyze Cam v3 and Cam Pan v3 in
   2026 (rolled out gradually; other models didn't have it when this was written), and
   [docker-wyze-bridge](https://github.com/mrlt8/docker-wyze-bridge) is a free, unofficial program you run in Docker at
   home that serves most Wyze cameras over RTSP (it needs a Wyze API key and ID). The app never signs in to Wyze.
3. **Ring**: Ring has no public API for its video and the app doesn't use unofficial ones. **Ring** (or saying "open
   Ring") opens the Ring app, or its Google Play page if it isn't installed, and the app explains why.
4. **AI watch** (per camera, off until you start it): every N seconds (default 10) a frame goes to your AI vision model,
   the same call as Watch my surroundings, and he speaks, buzzes and posts a notification (with the picture) when he
   sees a person, a package, fire or smoke, a vehicle, or whatever you typed under **Watch for**. Before it starts, a
   notice shows how many AI calls it can use (up to 360 an hour per camera at 10 s); **Only ask the AI when the picture
   changes** (on by default) skips frames that look like the last one sent. It runs only while the app is open: a red
   bar and a notification with **Stop** show while it's on, the screen stays on, and it pauses when you leave the app.
   It's a helper, not an alarm system.
5. **Voice**: "show me the front door", "what's happening on the garage camera" (one picture to the vision model),
   "watch the driveway for the mail truck" (he tells you the AI usage, gets your yes, then you tap Start on the
   phone), "stop watching", "open Ring". Tools: `list_cameras`, `show_camera`, `look_at_camera`, `watch_camera`,
   `stop_camera_watch`, `open_ring`.

New permissions in 3.8: `ACCESS_WIFI_STATE` and `CHANGE_WIFI_MULTICAST_STATE` (normal, granted at install; only for
finding ONVIF cameras), listed in **Settings > Review permissions**. No new foreground service.

Setup you do once: add your cameras (same Wi-Fi as the phone, or a VPN home), set up the Wyze bridge or the camera's
own RTSP for Wyze cameras, and have an AI key in Settings for "what's happening" and AI watch.

## New in 3.7

Still Play-Store-safe: no Accessibility service, no QUERY_ALL_PACKAGES, no input injection, and he still asks before
acting for you. Speech models are downloaded as data (never code) into the app's own storage.

1. **Always listening (like Alexa)**: **Settings > Always listening** (off until you turn it on; asks for the
   microphone and notifications then). Say the wake phrase, default **"Hey Call Vars"** (change it under *Wake phrase*),
   and he answers with "Yes?" and a normal live conversation; after 30 seconds of quiet he goes back to waiting for the
   phrase. It runs as a foreground service of type *microphone* with a notification that has **Mute** and **Stop**.
   The wake phrase is heard on the phone by the free, offline [Vosk](https://alphacephei.com/vosk/) small English model
   (about 40 MB, downloaded once; the recognizer only listens for the phrase), with Android's speech recognizer as the
   fallback if the model can't load. After a restart it comes back only if you turned it on: Android 11+ doesn't let a
   service started at boot use the microphone, so there you get a **Tap to resume listening** notification instead.
   When the app is in the background he starts talking right away; if Android has closed the app, a "Tap to talk"
   notification appears. Battery: an always-open mic uses some battery all day, so mute it when you don't need him.
   The same microphone service lets **Game coach** keep hearing you while the game is in front.
2. **Voice lock**: **Settings > Voice lock > Teach him my voice** (read three short sentences). The voice print of you is
   a Vosk speaker x-vector kept only on this phone (never in backups). With **Only listen to me** on, speech that doesn't
   match the active voice (cosine similarity; **Voice match strictness** slider) is ignored, for the wake phrase and in
   calls. Say **"only listen to me"** / **"listen to everyone"**, **"add a new voice"**, or **"switch to Sam's voice"**;
   or **Choose the active voice** in Settings. The microphone uses the voice-communication source with Android's noise
   suppressor, echo canceler and automatic gain control.
3. **Connect to AIXCore, Yo Yo and any app**: "tell AIXCore ..." hands the text to that app with a share intent aimed at
   it (or its text action, `PROCESS_TEXT`); apps that take neither open with the message copied, ready to paste. "Open
   Yo Yo" works with close spellings (AiXcore, AIX Core, Yoyo). **Settings > App shortcuts** maps any spoken name to
   the app you pick. **Make him my assistant** asks Android to make him the default digital assistant (or opens
   *Default apps > Digital assistant app*), so holding Home or the assistant gesture opens him.

New permissions in 3.7: `FOREGROUND_SERVICE_MICROPHONE`, `RECEIVE_BOOT_COMPLETED` (both listed with what they're for in
**Settings > Review permissions**). Play Console needs the foreground-service declaration for *microphone* (Always
listening and Game coach, both started by the user, with a notification and Stop).

Setup you do once: turn on Always listening, teach him your voice if you want voice lock, add shortcuts for app names
he mishears, and make him your digital assistant if you like.

## New in 3.6

Everything here is Play-Store-safe: no Accessibility service, no QUERY_ALL_PACKAGES, no installing or running
downloaded code, no SMS or call-log access. Each new permission is asked for only the first time its feature is
used, and anything he does on other devices, other apps or the network asks you first.

1. **Self-upgrade**: Google Play In-App Updates checks on start and from **Settings > Check for updates** (copies not
   installed from Play open the GitHub releases page instead). He can also *propose* a change to his own code
   (`propose_self_change`): a new branch and a **draft** pull request on this repo, only after you say yes in the call and
   tap to approve on screen. **Settings > Review permissions** lists every permission, its state, and Allow / Open settings.
2. **Backup**: **Settings > Backup** exports his workspace, memory, face clips and settings to a .zip (never tokens,
   passwords, API keys or SSH credentials) to share or save anywhere, and imports one back. Also links the
   [source code zip](https://github.com/Snjackson025/Call_VarsAI14/archive/refs/heads/master.zip).
3. **Remote machines (SSH)**: add your own computers in **Settings > Remote machines** (host, port, user, password or
   RSA/ECDSA private key; stored with EncryptedSharedPreferences). He shows the exact command and runs it only when you
   tap **Run**, every time; output appears on screen and he sums it up. First connections show the host key to trust.
4. **Screen sharing**: **⋯ > Share my screen**. Android asks for consent each time; a foreground service with a
   notification (Stop button) and a red bar in the app show while it runs. He notes what's on screen every few seconds
   and can look closely with `look_at_screen`.
5. **Voice-guided setup**: a spoken first-run walkthrough (AI key, voice, permissions, face clips); say *next*,
   *repeat*, *skip* or *do it*. Restart it from **Settings > Setup walkthrough**. Say *help* in a call (or ⋯ > Help) to
   hear how any feature works.
6. **AI video & music**: add a Replicate token in **Settings > AI video & music**. Ask for a song (`meta/musicgen`),
   a short video (`minimax/video-01`; both models can be changed), or a music video that makes both and plays them
   together. He asks before every generation because it uses your Replicate credits. Results go to
   `media/generated/` in his workspace with Share buttons.
7. **Bluetooth**: list paired devices and move call audio to a Bluetooth headset (setCommunicationDevice on Android
   12+, SCO before), back to the speaker or earpiece; say *switch to my headset*, or use **Settings > Bluetooth**.
8. **HD projection**: **⋯ > Show on a TV / Cast** shows his live face full screen on an HDMI / USB-C / Miracast
   display with the Presentation API at the display's best mode (1080p and up when supported). Wireless displays come
   from androidx.mediarouter live-video routes; Chromecast uses Android's screen cast.
9. **Connect to apps**: he can open installed apps by name, send a video, song, image or text into apps such as
   CapCut (or the share sheet when it isn't installed), and open Play Store pages for missing apps. He asks first.
10. **Hazard alerts**: **⋯ > Watch my surroundings** looks through the back camera (CameraX) every few seconds and
    speaks and vibrates on dangers like traffic, fire, stairs and obstacles. A red bar with Stop shows while it runs.
    **It is not a safety device.**
11. **Game coach**: **⋯ > Game coach** watches a phone game through screen sharing, or a console game (PlayStation,
    Xbox, Switch) through the back camera pointed at the TV, and gives quick tips by voice. No input injection.
12. **VR / Meta Quest**: **⋯ > VR mode** shows his face side by side for a Cardboard-style headset, with the stereo eye
    offsets and the copper ring's rotation driven by the C++ `VREngine` (JNI, `libcallvarsvr`); the voice call keeps
    going. The app also installs on Meta Quest as a 2D panel app (no hardware feature is required).

New permissions in 3.6: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `BLUETOOTH_CONNECT`
(and `BLUETOOTH` on Android 11 and older), `VIBRATE`. Play Console needs the foreground-service declaration for
*media projection* (screen sharing).

Setup you do once: a Replicate API token for video and music; your SSH machines under Remote machines.

Build: `gradle -p android assembleDebug`, or the **Android APK** workflow, which publishes `Call_VarsAI14.apk`
at the `android-latest` release.
