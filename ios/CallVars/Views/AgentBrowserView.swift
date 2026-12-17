import SwiftUI

/// Agent Browser screen (Android AgentBrowser): address bar, back/reload, Desktop/Mobile, Logins, Clear site, status line,
/// Pause / Take over / Stop while a task runs, approval and question cards. The user can tap the page any time.
struct AgentBrowserView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        AgentBrowserContent(browser: model.agentBrowser, op: model.browserOperator)
    }
}

private struct AgentBrowserContent: View {
    @EnvironmentObject var model: AppModel
    @ObservedObject var browser: AgentBrowser
    @ObservedObject var op: BrowserOperator
    @State private var address = ""
    @State private var showLogins = false
    @State private var answer = ""

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                HStack(spacing: 8) {
                    Button { Task { await browser.back() } } label: { Image(systemName: "chevron.backward") }.accessibilityLabel("Back")
                    TextField("Search or enter address", text: $address)
                        .textFieldStyle(.roundedBorder)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .onSubmit { Task { await browser.open(address) } }
                    Button { browser.reload() } label: { Image(systemName: "arrow.clockwise") }.accessibilityLabel("Reload")
                }
                .padding(8)
                if op.running || op.state == .finished || op.state == .stopped {
                    TaskBar(op: op)
                }
                ZStack {
                    WebViewHost(webView: browser.webView)
                    if browser.loading { ProgressView().padding().background(.thinMaterial, in: Capsule()) }
                }
            }
            .navigationTitle(browser.title.isEmpty ? "Agent Browser" : browser.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Menu {
                        Toggle("Desktop site", isOn: $browser.desktop)
                        Button { showLogins = true } label: { Label("Saved logins", systemImage: "key") }
                        Button(role: .destructive) { Task { await browser.clearSite(browser.url) } } label: { Label("Clear this site", systemImage: "trash") }
                    } label: { Image(systemName: "ellipsis.circle") }
                }
            }
            .onChange(of: browser.url) { _, u in address = u }
            .sheet(isPresented: $showLogins) { SavedLoginsView() }
            .sheet(item: $op.approval) { a in ApprovalCard(approval: a, op: op).presentationDetents([.medium]) }
            .sheet(item: $op.question) { q in
                NavigationStack {
                    Form {
                        Section(q.text) {
                            if q.secret { SecureField("Answer (typed into the page, never sent to the AI)", text: $answer) }
                            else { TextField("Answer", text: $answer) }
                        }
                        Button("Send") { op.answer(answer); answer = "" }
                    }
                    .navigationTitle("Question")
                }
                .presentationDetents([.medium])
            }
        }
    }
}

private struct TaskBar: View {
    @ObservedObject var op: BrowserOperator
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(op.task).font(.subheadline.bold()).lineLimit(1)
            Text(op.status).font(.caption).foregroundStyle(.secondary).lineLimit(2)
            HStack {
                if op.state == .paused { Button("Resume") { _ = op.control("resume") } } else if op.running { Button("Pause") { _ = op.control("pause") } }
                if op.running { Button(op.state == .takenOver ? "Hand back" : "Take over") { _ = op.control(op.state == .takenOver ? "hand_back" : "take_over") } }
                Spacer()
                if op.running { Button("Stop", role: .destructive) { _ = op.control("stop") } }
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
        }
        .padding(10)
        .background(Color(.secondarySystemBackground))
    }
}

/// The approval card: what, where, exact values (secrets as dots), Approve / Deny.
struct ApprovalCard: View {
    let approval: BrowserOperator.Approval
    @ObservedObject var op: BrowserOperator

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Label(approval.category.title, systemImage: icon).font(.title2.bold())
            Text(approval.what)
            Text("Site: \(approval.site)").font(.callout).foregroundStyle(.secondary)
            if !approval.values.isEmpty {
                Text(approval.values).font(.callout.monospaced()).padding(8)
                    .background(Color(.tertiarySystemBackground), in: RoundedRectangle(cornerRadius: 8))
            }
            Text("You can also just say \u{201C}approve\u{201D} or \u{201C}deny\u{201D}. No answer in 10 minutes counts as deny.")
                .font(.footnote).foregroundStyle(.secondary)
            HStack {
                Button("Deny", role: .destructive) { op.resolveApproval(false) }.buttonStyle(.bordered)
                Spacer()
                Button("Approve") { op.resolveApproval(true) }.buttonStyle(.borderedProminent).accessibilityIdentifier("approveButton")
            }
            .controlSize(.large)
        }
        .padding()
        .interactiveDismissDisabled()
    }

    private var icon: String {
        switch approval.category {
        case .payment: return "creditcard"
        case .code: return "chevron.left.forwardslash.chevron.right"
        case .account: return "person.crop.circle.badge.exclamationmark"
        case .signIn: return "person.badge.key"
        case .send: return "paperplane"
        case .submit: return "doc.badge.arrow.up"
        case .allowed: return "checkmark"
        }
    }
}

struct SavedLoginsView: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var logins: [SavedLogin] = []
    @State private var site = ""
    @State private var label = ""
    @State private var user = ""
    @State private var pass = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("Saved logins") {
                    if logins.isEmpty { Text("None yet").foregroundStyle(.secondary) }
                    ForEach(logins) { l in
                        VStack(alignment: .leading) {
                            Text(l.domain + (l.label.isEmpty ? "" : " (\(l.label))"))
                            Text("\(l.id) · \(l.masked)").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .onDelete { idx in idx.map { logins[$0].id }.forEach(model.loginVault.delete); logins = model.loginVault.all }
                }
                Section {
                    TextField("Site (e.g. indeed.com)", text: $site).textInputAutocapitalization(.never).keyboardType(.URL)
                    TextField("Label (optional)", text: $label)
                    TextField("Username or email", text: $user).textInputAutocapitalization(.never).textContentType(.username)
                    SecureField("Password", text: $pass).textContentType(.password)
                    Button("Save login") {
                        _ = model.loginVault.save(domain: site, label: label, username: user, password: pass)
                        site = ""; label = ""; user = ""; pass = ""
                        logins = model.loginVault.all
                    }
                    .disabled(site.isEmpty || pass.isEmpty)
                } header: { Text("Add") } footer: {
                    Text("Passwords stay in this iPhone's Keychain. CallVars' AI only sees the site and a masked username, and fills a login only on its own site.")
                }
            }
            .navigationTitle("Saved logins")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .onAppear { logins = model.loginVault.all }
        }
    }
}
