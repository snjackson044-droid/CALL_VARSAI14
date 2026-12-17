import SwiftUI
import AVFoundation

/// Settings (Android Settings screen sections): AI service, voice and listening, agent levels, web search, GitHub,
/// face, about. Plain values in UserDefaults (@AppStorage, same keys as Android); keys and tokens in the Keychain.
struct SettingsView: View {
    @EnvironmentObject var model: AppModel
    @AppStorage(Pref.provider) private var provider = AIConfig.openai
    @AppStorage(Pref.url) private var url = AIConfig.openaiURLDefault
    @AppStorage(Pref.model) private var aiModel = AIConfig.openaiModelDefault
    @AppStorage(Pref.geminiModel) private var geminiModel = AIConfig.geminiModelDefault
    @AppStorage(Pref.userName) private var userName = ""
    @AppStorage(Pref.wakeEnabled) private var wakeEnabled = false
    @AppStorage(Pref.wakePhrase) private var wakePhrase = WakeWord.defaultPhrase
    @AppStorage(Pref.voiceId) private var voiceId = ""
    @AppStorage(Pref.silenceWait) private var silenceWait = 0.5
    @AppStorage(Pref.responsePreset) private var preset = "balanced"
    @AppStorage(Pref.agentLevelsMode) private var levelsMode = "auto"
    @AppStorage(Pref.agentLevelsCap) private var levelsCap = 4
    @AppStorage(Pref.googleSearchCx) private var cx = ""
    @AppStorage(Pref.faceMode) private var faceMode = FaceMode.layered
    @AppStorage(Pref.simliFaceId) private var simliFaceId = FaceMode.defaultFaceId
    @AppStorage(Pref.hologram) private var hologram = false
    @AppStorage(Pref.hologramMirror) private var mirror = false

    @State private var openaiKey = ""
    @State private var geminiKey = ""
    @State private var braveKey = ""
    @State private var googleKey = ""
    @State private var githubToken = ""
    @State private var simliKey = ""
    @State private var saved = false

    var body: some View {
        Form {
            Section("You") {
                TextField("Your name", text: $userName)
            }
            Section {
                Picker("Provider", selection: $provider) {
                    Text("OpenAI / compatible").tag(AIConfig.openai)
                    Text("Google Gemini").tag(AIConfig.gemini)
                }
                if provider == AIConfig.openai {
                    TextField("Chat URL", text: $url).textInputAutocapitalization(.never).keyboardType(.URL)
                    TextField("Model", text: $aiModel).textInputAutocapitalization(.never)
                } else {
                    TextField("Gemini model", text: $geminiModel).textInputAutocapitalization(.never)
                }
                SecureField("OpenAI key", text: $openaiKey).accessibilityIdentifier("openaiKey")
                SecureField("Gemini key", text: $geminiKey)
                Text(AppInfo.currentAIConfig().label).font(.footnote).foregroundStyle(.secondary)
            } header: { Text("AI service") } footer: { Text("Keys are saved in this iPhone's Keychain, never in backups or settings files.") }

            Section("Voice & listening") {
                Picker("Voice", selection: $voiceId) {
                    Text("Best male voice").tag("")
                    ForEach(SpeechOutput.maleVoices(), id: \.identifier) { v in Text("\(v.name) (\(v.language))").tag(v.identifier) }
                }
                Picker("Response speed", selection: $preset) {
                    Text("Fast").tag("fast"); Text("Balanced").tag("balanced"); Text("Thorough").tag("thorough")
                }
                VStack(alignment: .leading) {
                    Text("Wait after you stop talking: \(silenceWait, specifier: "%.2f") s")
                    Slider(value: $silenceWait, in: 0.3...2.0, step: 0.05)
                }
                Toggle("Listen for the wake phrase while CallVars is open", isOn: $wakeEnabled)
                    .onChange(of: wakeEnabled) { _, _ in model.startWakeIfEnabled() }
                TextField("Wake phrase", text: $wakePhrase)
                UnavailableNote(text: "iOS only lets Siri listen while an app is closed. Say \u{201C}Hey Siri, ask CallVars\u{201D} for hands-free use.")
            }

            Section {
                Picker("Levels", selection: $levelsMode) { Text("Auto").tag("auto"); Text("Cap").tag("cap") }
                if levelsMode == "cap" {
                    Stepper("Highest level: \(levelsCap) \(AgentLevels.name(levelsCap))", value: $levelsCap, in: 1...4)
                }
            } header: { Text("Agent levels") } footer: {
                Text("Quick, Main, Specialists (incl. Browser operator and Coder), Deep think. Capping limits models and Agent Browser steps (40 / 25 / 15).")
            }

            Section("Web search") {
                SecureField("Brave Search API key", text: $braveKey)
                SecureField("Google Programmable Search key", text: $googleKey)
                TextField("Google search engine id (cx)", text: $cx).textInputAutocapitalization(.never)
                Text("Both set: results combined. None: DuckDuckGo.").font(.footnote).foregroundStyle(.secondary)
            }

            Section("GitHub") {
                SecureField("GitHub token", text: $githubToken)
            }

            Section("Face") {
                Picker("Face", selection: $faceMode) {
                    Text(FaceMode.names[0]).tag(FaceMode.layered)
                    Text(FaceMode.names[1]).tag(FaceMode.simli)
                }
                if faceMode == FaceMode.simli {
                    SecureField("Simli API key", text: $simliKey)
                    Picker("Simli face", selection: $simliFaceId) {
                        ForEach(FaceMode.malePresets, id: \.id) { p in Text(p.name).tag(p.id) }
                    }
                }
                Toggle("Hologram mode (black background)", isOn: $hologram)
                Toggle("Mirror for glass reflectors", isOn: $mirror).disabled(!hologram)
            }

            Section {
                Button("Save keys") { saveKeys() }.accessibilityIdentifier("saveKeys")
                if saved { Text("Saved.").foregroundStyle(.green) }
            }

            Section("About") {
                LabeledContent("Version", value: "\(AppInfo.version) (\(AppInfo.build))")
                LabeledContent("Google account", value: OwnerAccount.primary)
                Button("Remove all saved keys", role: .destructive) { model.keychain.removeAll(); loadKeys() }
            }
        }
        .navigationTitle("Settings")
        .onAppear(perform: loadKeys)
        .onChange(of: voiceId) { _, v in model.speech.voiceId = v }
    }

    private func loadKeys() {
        let k = model.keychain
        openaiKey = k.get(SecretKey.openAI); geminiKey = k.get(SecretKey.gemini); braveKey = k.get(SecretKey.braveKey)
        googleKey = k.get(SecretKey.googleSearchKey); githubToken = k.get(SecretKey.github); simliKey = k.get(SecretKey.simliKey)
    }

    private func saveKeys() {
        let k = model.keychain
        k.set(SecretKey.openAI, openaiKey); k.set(SecretKey.gemini, geminiKey); k.set(SecretKey.braveKey, braveKey)
        k.set(SecretKey.googleSearchKey, googleKey); k.set(SecretKey.github, githubToken); k.set(SecretKey.simliKey, simliKey)
        saved = true
    }
}

/// Settings > Email accounts (Android EmailScreen): Sign in with Google (starts on snjackson045@gmail.com), the list,
/// Watch / Auto-reply toggles, remove.
struct EmailAccountsView: View {
    @EnvironmentObject var model: AppModel
    @State private var accounts: [EmailAccount] = []
    @State private var error: String?
    @State private var busy = false

    var body: some View {
        List {
            Section {
                Button {
                    signIn(nil)
                } label: { Label("Sign in with Google", systemImage: "person.crop.circle.badge.plus") }
                    .disabled(busy)
                    .accessibilityIdentifier("googleSignIn")
                Text("Starts on \(OwnerAccount.pickerDefault(nil, model.emailStore.googleLinked) ?? "the account you pick"); you can pick another account on Google's page.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            Section("Accounts") {
                if accounts.isEmpty { Text(EmailSetup.notSetUp).font(.callout).foregroundStyle(.secondary) }
                ForEach(accounts) { a in
                    VStack(alignment: .leading, spacing: 6) {
                        Text(a.email).font(.headline)
                        Text("\(EmailProviders.label(a.provider)) · \(a.auth == EmailAuth.google ? "Google sign-in" : "app password") · "
                             + (model.emailStore.usable(a) ? "connected" : "needs sign-in")).font(.caption).foregroundStyle(.secondary)
                        Toggle("Watch", isOn: Binding(get: { a.enabled }, set: { v in var b = a; b.enabled = v; model.emailStore.update(b); reload() }))
                        Toggle("Auto-reply (off = just tell me)", isOn: Binding(get: { a.autoReply }, set: { v in var b = a; b.autoReply = v; model.emailStore.update(b); reload() }))
                        if a.auth == EmailAuth.google { Button("Sign in again") { signIn(a) } }
                    }
                }
                .onDelete { idx in idx.map { accounts[$0].id }.forEach(model.emailStore.remove); reload() }
            }
            Section {
                UnavailableNote(text: "Watching inboxes every 15 minutes and auto-replying run on Android (WorkManager). iOS background refresh is limited; on iPhone CallVars checks mail when you ask him.")
            }
        }
        .navigationTitle("Email accounts")
        .onAppear(perform: reload)
        .alert("Email", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) { Button("OK", role: .cancel) {} } message: { Text(error ?? "") }
    }

    private func reload() { accounts = model.emailStore.all }

    private func signIn(_ again: EmailAccount?) {
        busy = true
        Task {
            do { _ = try await model.googleSignIn.signIn(reSignIn: again) } catch { self.error = error.localizedDescription }
            busy = false
            reload()
        }
    }
}
