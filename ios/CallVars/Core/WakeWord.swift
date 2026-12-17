import Foundation

/// The wake phrase and a forgiving match on what was heard (ported 1:1 from Android `WakeWord.java`, minus the Vosk
/// grammar builder: iOS listens with the Speech framework, which takes no grammar; `grammar()` is kept for parity and
/// is used as `contextualStrings` hints).
enum WakeWord {
    static let defaultPhrase = "Hey Call Vars"
    private static let arsAlikes = ["vars", "bars", "cars", "mars", "stars", "cards", "vas"]

    static let nameAlikes = ["call vars", "call bars", "call cars", "carl vars", "carl bars", "cole vars", "coal vars",
                             "cold vars", "call mars", "call stars", "call vas", "called vars", "call the vars", "paul vars", "cal vars", "kohl vars",
                             "call far", "call vars ai", "call bar", "call var"]
    static let hearMe = ["can you hear me", "do you hear me", "are you hearing me", "can you hear us"]
    private static let greetings = ["hey", "hi", "hay", "he", "a", "okay", "ok", "yo", "hello"]

    private static let callLike: Set<String> = ["call", "carl", "cole", "coal", "cold", "cal", "kohl", "paul", "called", "kyle", "cool", "col", "calls"]
    private static let varsLike: Set<String> = ["vars", "bars", "cars", "mars", "stars", "vas", "var", "bar", "far", "cards", "verse", "fars",
                                                "bards", "vards", "vers", "varsai14", "varsai"]

    private static let nonAlnum = Rx("[^a-z0-9 ]")
    private static let spaces = Rx("\\s+")
    private static let unk = Rx("\\bunk\\b")

    static func phrase(_ saved: String?) -> String {
        let p = (saved ?? defaultPhrase).jTrim
        return p.isEmpty ? defaultPhrase : p
    }

    static func norm(_ s: String?) -> String {
        guard let s = s else { return "" }
        return spaces.replaceAll(nonAlnum.replaceAll(s.jLower, with: " "), with: " ").jTrim
    }

    /// The phrase plus sound-alike spellings (Android's Vosk grammar list, without "[unk]").
    static func grammar(_ phrase: String) -> [String] {
        let p = norm(phrase)
        var all: [String] = [p]
        func add(_ s: String) { if !all.contains(s) { all.append(s) } }
        let words = p.split(separator: " ").map(String.init)
        for i in words.indices where words[i].hasSuffix("ars") || words[i] == "vas" {
            for alt in arsAlikes { var w = words; w[i] = alt; add(w.joined(separator: " ")) }
        }
        if words.count > 1 && ["hey", "hi", "ok", "okay"].contains(words[0]) {
            for g in ["hey", "hi", "a", "okay"] { var w = words; w[0] = g; add(w.joined(separator: " ")) }
        }
        if isDefaultFamily(p) { for alike in nameAlikes { add("hey " + alike); add(alike) } }
        for q in hearMe { add(q); add(p + " " + q) }
        return all
    }

    /// The phrase is the default wake phrase or a spelling of it ("Hey Call_Vars", "Call Vars").
    static func isDefaultFamily(_ normPhrase: String) -> Bool {
        stripGreeting(normPhrase).replacingOccurrences(of: " ", with: "") == "callvars"
    }

    static func stripGreeting(_ normText: String) -> String {
        let t = normText.jTrim
        for g in greetings where t.hasPrefix(g + " ") { return t.jSub(g.count + 1).jTrim }
        return t
    }

    /// On noisy audio recognizers split or bend the name: a call-like word followed (within one word) by a vars-like word.
    static func nameNearby(_ normText: String) -> Bool {
        let tk = normText.split(separator: " ").map(String.init)
        if tk.count >= 2 {
            for i in 0..<(tk.count - 1) where callLike.contains(tk[i]) {
                if varsLike.contains(tk[i + 1]) || (i + 2 < tk.count && varsLike.contains(tk[i + 2])) { return true }
            }
        }
        return tk.contains { $0.hasPrefix("callvars") }
    }

    private static let canYouHear1 = Rx(".*\\b(can|could|do|did|are)( you| ya| u)( hear| hearing)( me| us| this| my voice)?\\b.*")
    private static let canYouHear2 = Rx(".*\\byou hear me\\b.*")
    private static let canYouHear3 = Rx(".*\\bhear me (ok|okay|alright|now)\\b.*")

    /// "can you hear me?" and its cousins (the demo question).
    static func asksCanYouHear(_ text: String?) -> Bool {
        let t = norm(text)
        return canYouHear1.matches(t) || canYouHear2.matches(t) || canYouHear3.matches(t)
    }

    /// True when what was heard contains the wake phrase closely enough.
    static func matches(_ heard: String?, _ phrase: String) -> Bool {
        let text = (heard ?? "").jTrim
        let h = spaces.replaceAll(unk.replaceAll(norm(text), with: " "), with: " ").jTrim
        let p = norm(phrase)
        if h.isEmpty || p.isEmpty { return false }
        if h.contains(p) { return true }
        let core = stripGreeting(p)
        if isDefaultFamily(p) && nameNearby(h) { return true }
        if isDefaultFamily(p) {
            for alike in nameAlikes {
                if h.contains("hey " + alike) || h.contains("hi " + alike) || h.contains("okay " + alike) { return true }
                if h == alike || h.hasPrefix(alike + " ") || stripGreeting(h).hasPrefix(alike) { return true }
            }
        }
        if core != p && core.count >= 5 {
            let hs0 = stripGreeting(h).replacingOccurrences(of: " ", with: ""), cs = core.replacingOccurrences(of: " ", with: "")
            let head = hs0.count > cs.count + 1 ? hs0.jSub(0, cs.count + 1) : hs0
            if similarity(head.count > cs.count ? head.jSub(0, cs.count) : head, cs) >= 0.75 { return true }
        }
        let hs = h.replacingOccurrences(of: " ", with: ""), ps = p.replacingOccurrences(of: " ", with: "")
        // Slide a window the length of the phrase over what was heard and keep the best similarity.
        let len = ps.count
        var best = 0.0
        if hs.count <= len {
            best = similarity(hs, ps)
        } else {
            let chars = Array(hs)
            for i in 0...(chars.count - len) { best = max(best, similarity(String(chars[i..<(i + len)]), ps)) }
        }
        return best >= 0.78
    }

    static func similarity(_ a: String, _ b: String) -> Double {
        let m = max(a.count, b.count)
        if m == 0 { return 1 }
        return 1.0 - Double(levenshtein(a, b)) / Double(m)
    }

    static func levenshtein(_ a: String, _ b: String) -> Int {
        let a = Array(a), b = Array(b)
        var prev = Array(0...b.count), cur = Array(repeating: 0, count: b.count + 1)
        if a.isEmpty { return b.count }
        for i in 1...a.count {
            cur[0] = i
            if !b.isEmpty {
                for j in 1...b.count {
                    let cost = a[i - 1] == b[j - 1] ? 0 : 1
                    cur[j] = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                }
            }
            swap(&prev, &cur)
        }
        return prev[b.count]
    }
}
