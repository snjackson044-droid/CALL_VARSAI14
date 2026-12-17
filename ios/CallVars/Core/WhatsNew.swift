import Foundation

/// What's new (ported from Android `SelfKnowledge.changelog / whatsNewText / upgradeNoticeOnce`). Reads the same
/// `whats_new.json` format (bundled as a resource): {"versions":[{"version","date","changes":[...]}]}, newest first.
/// The iOS build ships the Android changelog plus an "iOS" entry at the top.
struct WhatsNew: Codable, Equatable {
    struct Version: Codable, Equatable {
        var version: String
        var date: String?
        var changes: [String]
    }

    var versions: [Version]

    static let empty = WhatsNew(versions: [])

    static func parse(_ data: Data?) -> WhatsNew {
        guard let data = data, let w = try? JSONDecoder().decode(WhatsNew.self, from: data) else { return .empty }
        return w
    }

    /// Readable changelog for the whats_new tool: one version, or the newest few.
    func text(currentVersion: String, version: String?, max: Int) -> String {
        if versions.isEmpty {
            return "No changelog is bundled in this build. Current version: \(currentVersion). Use the capability list instead."
        }
        var sb = "Current version: \(currentVersion)\n"
        var shown = 0
        let want = (version ?? "").jTrim
        for v in versions where shown < Swift.max(1, max) {
            if !want.isEmpty && want != v.version { continue }
            let date = v.date ?? ""
            sb += "\n" + v.version + (date.isEmpty ? "" : " (" + date + ")") + ":\n"
            for c in v.changes { sb += "- " + c + "\n" }
            shown += 1
        }
        if shown == 0 { sb += "\nThat version isn't in the bundled changelog." }
        return sb
    }

    /// Once per update: the line he posts in chat on first open after an upgrade. nil on a fresh install or no change.
    /// Returns the notice and the version to record as last seen.
    func upgradeNotice(currentVersion: String, lastSeen: String) -> String? {
        if currentVersion == lastSeen || lastSeen.isEmpty { return nil }
        guard let v = versions.first(where: { $0.version == currentVersion }), let first = v.changes.first else {
            return "I just got upgraded to \(currentVersion)."
        }
        let short = first.count > 220 ? first.jSub(0, 217) + "..." : first
        return "I just got upgraded to \(currentVersion): \(short)"
    }
}
