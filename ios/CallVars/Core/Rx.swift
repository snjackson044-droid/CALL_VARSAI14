import Foundation

/// Small regular-expression wrapper so the Java `Pattern` rules port 1:1.
/// `find` = Java `Matcher.find()` (anywhere in the string); `matches` = Java `String.matches` / `Matcher.matches()`
/// (the whole string). Uses NSRegularExpression (ICU), which understands the same `(?i)`, `\b`, lookahead and
/// inline-flag syntax the Android code uses. Foundation only, so it builds on Linux for the logic tests.
struct Rx {
    let pattern: String
    private let re: NSRegularExpression
    private let whole: NSRegularExpression

    init(_ pattern: String) {
        self.pattern = pattern
        do {
            re = try NSRegularExpression(pattern: pattern)
            whole = try NSRegularExpression(pattern: "^(?:" + pattern + ")\\z")
        } catch {
            fatalError("Bad regex \(pattern): \(error)")
        }
    }

    private static func range(_ s: String) -> NSRange { NSRange(s.startIndex..<s.endIndex, in: s) }

    /// Java `Matcher.find()`.
    func find(_ s: String) -> Bool { re.firstMatch(in: s, options: [], range: Rx.range(s)) != nil }

    /// Java `Matcher.matches()`: the whole string.
    func matches(_ s: String) -> Bool { whole.firstMatch(in: s, options: [], range: Rx.range(s)) != nil }

    /// The first match: its whole text, its groups (nil when a group did not take part) and where it ends.
    func firstMatch(_ s: String) -> RxMatch? {
        guard let m = re.firstMatch(in: s, options: [], range: Rx.range(s)) else { return nil }
        return RxMatch(m, in: s)
    }

    func allMatches(_ s: String) -> [RxMatch] {
        re.matches(in: s, options: [], range: Rx.range(s)).map { RxMatch($0, in: s) }
    }

    /// Java `replaceAll` (templates use `$1` like Java).
    func replaceAll(_ s: String, with template: String) -> String {
        re.stringByReplacingMatches(in: s, options: [], range: Rx.range(s), withTemplate: template)
    }

    /// Java `replaceFirst`.
    func replaceFirst(_ s: String, with template: String) -> String {
        guard let m = re.firstMatch(in: s, options: [], range: Rx.range(s)), let r = Range(m.range, in: s) else { return s }
        let replacement = re.replacementString(for: m, in: s, offset: 0, template: template)
        return s.replacingCharacters(in: r, with: replacement)
    }
}

struct RxMatch {
    let text: String
    let groups: [String?]
    /// Character offset where the match ends (for `substring(m.end())`).
    let endOffset: Int

    init(_ m: NSTextCheckingResult, in s: String) {
        var gs: [String?] = []
        for i in 0..<m.numberOfRanges {
            let r = m.range(at: i)
            if r.location == NSNotFound { gs.append(nil); continue }
            if let rr = Range(r, in: s) { gs.append(String(s[rr])) } else { gs.append(nil) }
        }
        groups = gs
        text = gs.first.flatMap { $0 } ?? ""
        if let whole = Range(m.range, in: s) {
            endOffset = s.distance(from: s.startIndex, to: whole.upperBound)
        } else {
            endOffset = 0
        }
    }

    func group(_ i: Int) -> String? { i < groups.count ? groups[i] : nil }
}

// MARK: - Java String helpers used by the ported rules

extension String {
    /// Java `trim()`.
    var jTrim: String { trimmingCharacters(in: .whitespacesAndNewlines) }

    /// Java `toLowerCase(Locale.ROOT)`.
    var jLower: String { lowercased() }

    /// Java `indexOf(String, from)` in Characters; -1 when absent.
    func jIndexOf(_ needle: String, from: Int = 0) -> Int {
        let start = Swift.max(0, from)
        guard start <= count, let lo = index(startIndex, offsetBy: start, limitedBy: endIndex) else { return -1 }
        guard let r = self.range(of: needle, range: lo..<endIndex) else { return -1 }
        return distance(from: startIndex, to: r.lowerBound)
    }

    /// Java `lastIndexOf(String)`; -1 when absent.
    func jLastIndexOf(_ needle: String) -> Int {
        guard let r = self.range(of: needle, options: .backwards) else { return -1 }
        return distance(from: startIndex, to: r.lowerBound)
    }

    /// Java `substring(from, to)` in Characters (clamped instead of throwing).
    func jSub(_ from: Int, _ to: Int? = nil) -> String {
        let n = count
        let a = Swift.min(Swift.max(0, from), n)
        let b = Swift.min(Swift.max(a, to ?? n), n)
        let i = index(startIndex, offsetBy: a)
        let j = index(startIndex, offsetBy: b)
        return String(self[i..<j])
    }

    /// Java `trim().split("\\s+").length` (an empty string still counts as one).
    var jWordCount: Int {
        let t = jTrim
        if t.isEmpty { return 1 }
        return t.split(whereSeparator: { $0 == " " || $0 == "\t" || $0 == "\n" || $0 == "\r" }).count
    }
}
