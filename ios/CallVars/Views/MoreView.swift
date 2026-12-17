import SwiftUI

/// Android's More menu as a List of NavigationLinks (Apple HIG), plus an honest "Android only" section.
struct MoreView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        NavigationStack {
            List {
                Section {
                    NavigationLink { EmailAccountsView() } label: { Label("Email accounts", systemImage: "envelope") }
                    NavigationLink { SearchView() } label: { Label("Web search", systemImage: "magnifyingglass") }
                    NavigationLink { HistoryView() } label: { Label("History", systemImage: "clock.arrow.circlepath") }
                    NavigationLink { WhatsNewView() } label: { Label("What's new", systemImage: "sparkles") }
                    NavigationLink { SettingsView() } label: { Label("Settings", systemImage: "gearshape") }
                        .accessibilityIdentifier("settingsLink")
                }
                Section {
                    ForEach(AndroidOnly.all, id: \.name) { f in
                        NavigationLink {
                            List { Section(f.name) { Text(f.why) } }.navigationTitle(f.name)
                        } label: { Label(f.name, systemImage: f.icon).foregroundStyle(.secondary) }
                    }
                } header: { Text("On Android only (for now)") } footer: {
                    Text("These need things iOS doesn't give apps, or a native engine that isn't in the iPhone version yet.")
                }
            }
            .navigationTitle("More")
        }
    }
}

enum AndroidOnly {
    struct Feature { let name: String; let icon: String; let why: String }
    static let all: [Feature] = [
        Feature(name: "Answer my chats", icon: "message", why: "iOS doesn't let apps read or reply to other apps' notifications (WhatsApp, Telegram, Slack...)."),
        Feature(name: "Always listening in the background", icon: "ear", why: "Only Siri may listen while an app is closed. CallVars listens for \u{201C}Hey Call Vars\u{201D} while it's open; use \u{201C}Hey Siri, ask CallVars\u{201D} otherwise."),
        Feature(name: "Phone call audio / conversation tracker on calls", icon: "phone.badge.waveform", why: "iOS gives apps no access to phone-call audio."),
        Feature(name: "Security cameras (RTSP / ONVIF / Wyze)", icon: "video", why: "Needs an RTSP player and local-network discovery engine that isn't in the iPhone version yet."),
        Feature(name: "Store agent", icon: "bag", why: "Not ported yet: 10 store connectors and the daily cycle (planned; logic is platform-neutral)."),
        Feature(name: "Creative Studio / 3D-7D renders", icon: "film", why: "Not ported yet (Canvas renderer + Media3 assembler need a Metal/AVFoundation rewrite)."),
        Feature(name: "Cars & machines (OBD-II, Modbus, USB serial)", icon: "car", why: "iOS has no USB serial or classic-Bluetooth SPP for apps without MFi certification."),
        Feature(name: "Screen sharing / Game coach", icon: "rectangle.on.rectangle", why: "Needs a ReplayKit broadcast extension (not built yet)."),
        Feature(name: "Open and control other apps", icon: "square.grid.2x2", why: "iOS apps can't list, launch by name or control other apps; Shortcuts is the closest."),
        Feature(name: "Offline brain (on-device LLM)", icon: "cpu", why: "Not ported yet (MediaPipe LLM; would use Core ML / MLX on iOS)."),
        Feature(name: "Voice lock", icon: "lock.shield", why: "Needs the Vosk speaker model; not ported yet."),
        Feature(name: "Go live (RTMP)", icon: "dot.radiowaves.left.and.right", why: UnavailableRTMPPublisher.reason),
        Feature(name: "App-password email (Yahoo, AOL, iCloud, IMAP)", icon: "envelope.badge", why: "iOS has no built-in IMAP/SMTP client. Gmail works with Sign in with Google."),
    ]
}

struct WhatsNewView: View {
    @EnvironmentObject var model: AppModel
    var body: some View {
        List(model.whatsNew.versions, id: \.version) { v in
            Section(v.version + (v.date.map { " · \($0)" } ?? "")) {
                ForEach(v.changes, id: \.self) { Text($0).font(.callout) }
            }
        }
        .navigationTitle("What's new")
    }
}

struct HistoryView: View {
    @EnvironmentObject var model: AppModel
    @State private var items: [MemoryStore.Conversation] = []
    var body: some View {
        List {
            ForEach(items) { c in
                NavigationLink {
                    List(c.lines, id: \.at) { l in
                        VStack(alignment: .leading) {
                            Text(l.role == "user" ? "You" : "CallVars").font(.caption.bold())
                            Text(l.text)
                            if let lv = l.level { Text(lv).font(.caption2).foregroundStyle(.secondary) }
                        }
                    }
                    .navigationTitle(c.title)
                    .toolbar { ShareLink(item: model.memory.export(c.id)) }
                } label: {
                    VStack(alignment: .leading) {
                        Text((c.pinned ? "\u{1F4CC} " : "") + c.title).lineLimit(1)
                        Text(c.started, style: .date).font(.caption).foregroundStyle(.secondary)
                    }
                }
                .swipeActions {
                    Button(role: .destructive) { model.memory.delete(c.id); items = model.memory.conversations } label: { Label("Delete", systemImage: "trash") }
                    Button { model.memory.togglePin(c.id); items = model.memory.conversations } label: { Label("Pin", systemImage: "pin") }
                }
            }
        }
        .overlay { if items.isEmpty { ContentUnavailableView("No history yet", systemImage: "clock") } }
        .navigationTitle("History")
        .onAppear { items = model.memory.conversations }
    }
}

struct SearchView: View {
    @State private var query = ""
    @State private var result = ""
    @State private var busy = false
    var body: some View {
        List {
            Section {
                TextField("Search the web", text: $query).onSubmit(run).submitLabel(.search)
            }
            if busy { ProgressView() }
            if !result.isEmpty { Section("Results") { Text(result).font(.callout).textSelection(.enabled) } }
        }
        .navigationTitle("Web search")
    }
    private func run() {
        busy = true
        Task {
            let r = await WebSearchService().search(query)
            result = WebSearchService.format(r, query: query, options: .defaults())
            busy = false
        }
    }
}
