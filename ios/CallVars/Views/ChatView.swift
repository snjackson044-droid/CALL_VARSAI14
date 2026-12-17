import SwiftUI
import UIKit

/// Typed chat (Android chat screen: bubbles, Markdown, links, copy). Markdown renders with AttributedString.
struct ChatView: View {
    @EnvironmentObject var model: AppModel
    @State private var draft = ""
    @FocusState private var focused: Bool

    var body: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 12) {
                        if model.lines.isEmpty {
                            ContentUnavailableView("Ask CallVars anything", systemImage: "sparkles",
                                                   description: Text("Type below, or open Call to talk. Try \u{201C}what's new?\u{201D} or \u{201C}go to indeed.com and find warehouse jobs\u{201D}."))
                                .padding(.top, 60)
                        }
                        ForEach(model.lines) { line in
                            Bubble(line: line).id(line.id)
                        }
                        if model.thinking { ProgressView().padding(.leading) }
                    }
                    .padding()
                }
                .onChange(of: model.lines.count) { _, _ in
                    if let last = model.lines.last { withAnimation { proxy.scrollTo(last.id, anchor: .bottom) } }
                }
            }
            .safeAreaInset(edge: .bottom) {
                HStack(alignment: .bottom, spacing: 8) {
                    TextField("Message CallVars", text: $draft, axis: .vertical)
                        .lineLimit(1...6)
                        .textFieldStyle(.roundedBorder)
                        .focused($focused)
                        .submitLabel(.send)
                        .onSubmit(send)
                        .accessibilityIdentifier("chatInput")
                    Button(action: send) { Image(systemName: "arrow.up.circle.fill").font(.title) }
                        .disabled(draft.trimmingCharacters(in: .whitespaces).isEmpty || model.thinking)
                        .accessibilityLabel("Send")
                }
                .padding(.horizontal).padding(.vertical, 8)
                .background(.bar)
            }
            .navigationTitle("CallVars")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { model.newChat() } label: { Image(systemName: "square.and.pencil") }.accessibilityLabel("New chat")
                }
            }
        }
    }

    private func send() {
        let t = draft
        draft = ""
        Task { await model.send(t) }
    }
}

struct Bubble: View {
    let line: AppModel.ChatLine

    var body: some View {
        HStack {
            if line.role == "user" { Spacer(minLength: 40) }
            VStack(alignment: .leading, spacing: 4) {
                Text(markdown(line.text.isEmpty ? "…" : line.text))
                    .textSelection(.enabled)
                    .padding(12)
                    .background(background, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .foregroundStyle(line.role == "user" ? Color.white : Color.primary)
                if !line.level.isEmpty {
                    Text(line.level).font(.caption2).foregroundStyle(.secondary)
                }
            }
            .contextMenu {
                Button { UIPasteboard.general.string = line.text } label: { Label("Copy", systemImage: "doc.on.doc") }
                ShareLink(item: line.text) { Label("Share", systemImage: "square.and.arrow.up") }
            }
            if line.role != "user" { Spacer(minLength: 40) }
        }
    }

    private var background: Color {
        switch line.role {
        case "user": return .accentColor
        case "note": return Color.orange.opacity(0.18)
        default: return Color(.secondarySystemBackground)
        }
    }

    private func markdown(_ s: String) -> AttributedString {
        (try? AttributedString(markdown: s, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace))) ?? AttributedString(s)
    }
}
