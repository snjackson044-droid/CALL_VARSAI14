import Foundation

/// Port of Android `Brain` (facts it remembers, brain.json) and `HistoryDb` (conversations), kept as JSON files in the
/// app's Application Support folder (excluded from nothing: no secrets in here, so iCloud/device backup is fine).
final class MemoryStore {
    static let maxFacts = 200

    struct Conversation: Codable, Identifiable, Equatable {
        var id: String
        var title: String
        var started: Date
        var kind: String           // chat | call
        var pinned: Bool
        var lines: [Line]
    }

    struct Line: Codable, Equatable {
        var role: String           // user | assistant | note
        var text: String
        var at: Date
        var level: String?
    }

    private let dir: URL
    private let lock = NSLock()
    private(set) var facts: [String] = []
    private(set) var conversations: [Conversation] = []

    init(directory: URL? = nil) {
        let base = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("CallVars")
        dir = base
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        facts = (try? JSONDecoder().decode([String].self, from: Data(contentsOf: base.appendingPathComponent("brain.json")))) ?? []
        let dec = JSONDecoder()
        dec.dateDecodingStrategy = .iso8601
        conversations = (try? dec.decode([Conversation].self, from: Data(contentsOf: base.appendingPathComponent("history.json")))) ?? []
    }

    // MARK: Facts (remember / forget tools)

    func remember(_ fact: String) -> String {
        let f = fact.trimmingCharacters(in: .whitespacesAndNewlines)
        if f.isEmpty { return "Nothing to remember." }
        lock.lock(); defer { lock.unlock() }
        if facts.contains(where: { $0.lowercased() == f.lowercased() }) { return "Already known." }
        facts.append(f)
        while facts.count > MemoryStore.maxFacts { facts.removeFirst() }
        saveFacts()
        return "Remembered."
    }

    func forget(_ what: String) -> String {
        let w = what.lowercased().trimmingCharacters(in: .whitespaces)
        lock.lock(); defer { lock.unlock() }
        let before = facts.count
        facts.removeAll { w.isEmpty ? false : $0.lowercased().contains(w) }
        saveFacts()
        return before == facts.count ? "I didn't have anything like that." : "Forgot \(before - facts.count) thing(s)."
    }

    func factsPrompt() -> String {
        lock.lock(); defer { lock.unlock() }
        return facts.isEmpty ? "" : " Things you remember about the user:\n" + facts.map { "- " + $0 }.joined(separator: "\n")
    }

    private func saveFacts() {
        try? JSONEncoder().encode(facts).write(to: dir.appendingPathComponent("brain.json"), options: .atomic)
    }

    // MARK: History

    func startConversation(kind: String) -> String {
        let c = Conversation(id: UUID().uuidString, title: kind == "call" ? "Call" : "Chat", started: Date(), kind: kind, pinned: false, lines: [])
        lock.lock(); conversations.insert(c, at: 0); lock.unlock()
        saveHistory()
        return c.id
    }

    func append(_ id: String, role: String, text: String, level: String? = nil) {
        lock.lock()
        if let i = conversations.firstIndex(where: { $0.id == id }) {
            conversations[i].lines.append(Line(role: role, text: text, at: Date(), level: level))
            if conversations[i].lines.count == 1 && role == "user" { conversations[i].title = String(text.prefix(60)) }
        }
        lock.unlock()
        saveHistory()
    }

    func delete(_ id: String) { lock.lock(); conversations.removeAll { $0.id == id }; lock.unlock(); saveHistory() }

    func togglePin(_ id: String) {
        lock.lock()
        if let i = conversations.firstIndex(where: { $0.id == id }) { conversations[i].pinned.toggle() }
        lock.unlock()
        saveHistory()
    }

    private func saveHistory() {
        lock.lock(); let snapshot = conversations; lock.unlock()
        let enc = JSONEncoder()
        enc.dateEncodingStrategy = .iso8601
        try? enc.encode(snapshot).write(to: dir.appendingPathComponent("history.json"), options: .atomic)
    }

    /// Export of one conversation as plain text (History > Share).
    func export(_ id: String) -> String {
        guard let c = conversations.first(where: { $0.id == id }) else { return "" }
        return "\(c.title)\n\(c.started)\n\n" + c.lines.map { "\($0.role == "user" ? "You" : "CallVars"): \($0.text)" }.joined(separator: "\n\n")
    }
}
