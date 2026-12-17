import SwiftUI

/// Live Studio (Android LiveStudio / LiveConnect): destinations and stream keys are kept here (keys in the Keychain);
/// going live is not available on iOS yet (no RTMP engine, see LiveStreaming.swift).
struct LiveStudioView: View {
    @EnvironmentObject var model: AppModel
    @State private var keys: [String: String] = [:]
    @State private var error: String?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    UnavailableNote(text: UnavailableRTMPPublisher.reason)
                }
                Section("Destinations") {
                    ForEach(StreamDestination.presets) { d in
                        VStack(alignment: .leading, spacing: 6) {
                            HStack {
                                Text(d.name).font(.headline)
                                Spacer()
                                if !(keys[d.id] ?? "").isEmpty { Image(systemName: "checkmark.seal.fill").foregroundStyle(.green) }
                            }
                            if !d.server.isEmpty { Text(d.server).font(.caption.monospaced()).foregroundStyle(.secondary) }
                            SecureField("Stream key", text: Binding(get: { keys[d.id] ?? "" }, set: { keys[d.id] = $0 }))
                                .onSubmit { model.keychain.set(d.secretKeyName, keys[d.id]) }
                            Text(d.keyHelp).font(.caption)
                            if !d.note.isEmpty { Text(d.note).font(.caption2).foregroundStyle(.secondary) }
                        }
                    }
                }
                Section {
                    Button("Save keys") { for d in StreamDestination.presets { model.keychain.set(d.secretKeyName, keys[d.id]) } }
                    Button("Go live") {
                        Task {
                            do { try await LiveStudio.publisher().start(server: "", key: "") } catch { self.error = error.localizedDescription }
                        }
                    }
                    .disabled(!LiveStudio.available)
                }
            }
            .navigationTitle("Live Studio")
            .alert("Live Studio", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
                Button("OK", role: .cancel) {}
            } message: { Text(error ?? "") }
            .onAppear {
                for d in StreamDestination.presets { keys[d.id] = model.keychain.get(d.secretKeyName) }
            }
        }
    }
}
