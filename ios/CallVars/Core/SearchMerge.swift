import Foundation

/// 4.4.24 (ported 1:1 from Android `SearchMerge.java`): combines results from two search engines. Interleaved by rank
/// (A1, B1, A2, B2 ...), duplicates merged by normalized link, every result tagged with the engine(s) that found it
/// ("Brave+Google" when both did), and results both engines found come first.
enum SearchMerge {
    static let defaultCount = 8, maxCount = 15

    /// One result with the engines that found it.
    struct Hit: Equatable {
        let title: String, url: String, snippet: String, image: String
        var sources: [String] = []

        init(_ title: String?, _ url: String?, _ snippet: String?, _ image: String? = "") {
            self.title = title ?? ""
            self.url = url ?? ""
            self.snippet = snippet ?? ""
            self.image = image ?? ""
        }

        /// "Brave", "Google" or "Brave+Google".
        var source: String { sources.joined(separator: "+") }
    }

    /// count <= 0 -> 8; otherwise clamped to 1..15.
    static func clampCount(_ count: Int) -> Int {
        if count <= 0 { return defaultCount }
        return min(maxCount, count)
    }

    private static let scheme = Rx("(?i)^[a-z][a-z0-9+.-]*://")

    /// Lowercase host without www, path without trailing slash, query without tracking parameters; no scheme or fragment.
    static func normalizeUrl(_ url: String?) -> String {
        guard let url = url else { return "" }
        var u = url.jTrim
        let hash = u.jIndexOf("#")
        if hash >= 0 { u = u.jSub(0, hash) }
        u = scheme.replaceFirst(u, with: "")
        if u.hasPrefix("//") { u = u.jSub(2) }
        var query = ""
        let q = u.jIndexOf("?")
        if q >= 0 { query = u.jSub(q + 1); u = u.jSub(0, q) }
        let slash = u.jIndexOf("/")
        var host = slash >= 0 ? u.jSub(0, slash) : u
        var path = slash >= 0 ? u.jSub(slash) : ""
        host = host.jLower
        if host.hasPrefix("www.") { host = host.jSub(4) }
        if host.hasSuffix(":443") || host.hasSuffix(":80") { host = host.jSub(0, host.jLastIndexOf(":")) }
        while path.hasSuffix("/") { path = String(path.dropLast()) }
        var kept: [String] = []
        if !query.isEmpty {
            for p in query.split(separator: "&", omittingEmptySubsequences: true).map(String.init) {
                let eq = p.jIndexOf("=")
                let name = (eq >= 0 ? p.jSub(0, eq) : p).jLower
                if name.hasPrefix("utm_") || name == "gclid" || name == "fbclid" || name == "msclkid" { continue }
                kept.append(p)
            }
        }
        return host + path + (kept.isEmpty ? "" : "?" + kept.joined(separator: "&"))
    }

    /// The dedupe key: the image link for image results, else the page link.
    private static func key(_ h: Hit) -> String { normalizeUrl(h.image.isEmpty ? h.url : h.image) }

    /// Merges a's and b's results and returns at most count. The first-ranked duplicate keeps its title and link;
    /// a longer snippet from the other engine replaces a shorter one.
    static func merge(_ a: [Hit]?, _ nameA: String, _ b: [Hit]?, _ nameB: String, _ count: Int) -> [Hit] {
        let a = a ?? [], b = b ?? []
        var order: [String] = []
        var byKey: [String: Hit] = [:]
        let n = max(a.count, b.count)
        for i in 0..<n {
            if i < a.count { add(&order, &byKey, a[i], nameA) }
            if i < b.count { add(&order, &byKey, b[i], nameB) }
        }
        var both: [Hit] = [], one: [Hit] = []
        for k in order { if let h = byKey[k] { if h.sources.count > 1 { both.append(h) } else { one.append(h) } } }
        let out = both + one
        let c = clampCount(count)
        return out.count > c ? Array(out.prefix(c)) : out
    }

    private static func add(_ order: inout [String], _ byKey: inout [String: Hit], _ h: Hit, _ name: String) {
        if h.url.isEmpty && h.image.isEmpty { return }
        let k = key(h)
        if k.isEmpty { return }
        guard var have = byKey[k] else {
            var copy = Hit(h.title, h.url, h.snippet, h.image)
            copy.sources.append(name)
            byKey[k] = copy
            order.append(k)
            return
        }
        if !have.sources.contains(name) { have.sources.append(name) }
        if h.snippet.count > have.snippet.count {
            var better = Hit(have.title.isEmpty ? h.title : have.title, have.url, h.snippet, have.image)
            better.sources = have.sources
            have = better
        }
        byKey[k] = have // same key keeps its original position in `order`
    }

    /// Tags a single engine's results (no merge needed) and trims to count.
    static func tag(_ list: [Hit]?, _ name: String, _ count: Int) -> [Hit] { merge(list, name, nil, "", count) }

    /// "Brave + Google", "Brave (Google failed: ...)", "Google (Brave: no results)", or nil when neither answered.
    static func label(_ nameA: String, _ aSet: Bool, _ aCount: Int, _ aError: String?,
                      _ nameB: String, _ bSet: Bool, _ bCount: Int, _ bError: String?) -> String? {
        let aOk = aSet && aError == nil && aCount > 0, bOk = bSet && bError == nil && bCount > 0
        if aOk && bOk { return nameA + " + " + nameB }
        if aOk { return nameA + (bSet ? " (" + why(nameB, bError) + ")" : "") }
        if bOk { return nameB + (aSet ? " (" + why(nameA, aError) + ")" : "") }
        return nil
    }

    static func why(_ name: String, _ error: String?) -> String {
        error == nil ? name + ": no results" : name + " failed: " + error!
    }
}
