import Foundation

/// 4.4.26 Agent Browser (ported 1:1 from Android `PageElements.java`): the compact page view the Browser operator
/// reads. One numbered line per visible interactive element plus clipped page text. Values of password, card and other
/// sensitive fields are never written out (the app types secrets into the page itself).
enum PageElements {
    static let maxLabel = 80, maxValue = 50, maxOptions = 8

    struct Element: Codable, Equatable {
        var id: Int
        var tag = "", type = "", label = "", value = "", href = "", role = ""
        var sensitive = false, checkable = false, checked = false, inView = true, disabled = false
        var options: [String] = []

        init(_ id: Int, _ tag: String?, _ label: String?) { self.id = id; self.tag = tag ?? ""; self.label = label ?? "" }
        func type(_ t: String?) -> Element { var e = self; e.type = t ?? ""; return e }
        func value(_ v: String?) -> Element { var e = self; e.value = v ?? ""; return e }
        func href(_ h: String?) -> Element { var e = self; e.href = h ?? ""; return e }
        func sensitive(_ s: Bool) -> Element { var e = self; e.sensitive = s; return e }
        func checked(_ c: Bool) -> Element { var e = self; e.checkable = true; e.checked = c; return e }
        func inView(_ v: Bool) -> Element { var e = self; e.inView = v; return e }
        func disabled(_ d: Bool) -> Element { var e = self; e.disabled = d; return e }
        func option(_ o: String?) -> Element { var e = self; e.options.append(o ?? ""); return e }
    }

    private static let spaces = Rx("\\s+")
    private static let hSpaces = Rx("[ \\t]+")
    private static let blankLines = Rx("\\n\\s*\\n+")

    static func oneLine(_ s: String?, _ max: Int) -> String {
        let t = spaces.replaceAll(s ?? "", with: " ").jTrim
        return t.count > max ? t.jSub(0, Swift.max(0, max - 1)) + "\u{2026}" : t
    }

    /// "https://github.com/a/b?x" on github.com reads "/a/b?x"; other hosts keep the host.
    static func shortHref(_ href: String?, _ pageHost: String?) -> String {
        let h = (href ?? "").jTrim
        if h.isEmpty || h.hasPrefix("javascript:") { return "" }
        let lower = h.jLower
        let rest: String?
        if lower.hasPrefix("https://") { rest = h.jSub(8) } else if lower.hasPrefix("http://") { rest = h.jSub(7) } else { rest = nil }
        guard let r = rest else { return oneLine(h, 70) }
        let slash = r.jIndexOf("/")
        let host = (slash < 0 ? r : r.jSub(0, slash)).jLower
        let path = slash < 0 ? "/" : r.jSub(slash)
        let ph = (pageHost ?? "").jLower
        if !ph.isEmpty && (host == ph || host == "www." + ph || "www." + host == ph) { return oneLine(path, 70) }
        return oneLine(host + (path == "/" ? "" : path), 70)
    }

    /// One element as a line: [7] button "Sign in" / [8] input(email) "Email" = "s@x.com" / [9] input(password) ... [secret].
    static func line(_ e: Element, _ pageHost: String?) -> String {
        var sb = "[\(e.id)] "
        let tag = e.tag.isEmpty ? "el" : e.tag.jLower
        sb += tag
        let t = e.type.jLower
        if !t.isEmpty && t != tag && !(tag == "button" && (t == "submit" || t == "button")) {
            sb += "(" + t + ")"
        } else if tag == "button" && t == "submit" {
            sb += "(submit)"
        }
        let lab = oneLine(e.label, maxLabel)
        sb += " " + (lab.isEmpty ? "(no label)" : "\"" + lab + "\"")
        if e.sensitive {
            sb += " [secret field: use fill_login or ask_user; never type it yourself]"
            if !e.value.isEmpty { sb += " (filled)" }
        } else if e.checkable {
            sb += e.checked ? " [x]" : " [ ]"
        } else if !e.value.isEmpty {
            sb += " = \"" + oneLine(e.value, maxValue) + "\""
        }
        if !e.options.isEmpty {
            sb += " options: "
            let k = min(maxOptions, e.options.count)
            sb += e.options.prefix(k).map { oneLine($0, 30) }.joined(separator: " | ")
            if e.options.count > k { sb += " | (+\(e.options.count - k) more)" }
        }
        let href = shortHref(e.href, pageHost)
        if !href.isEmpty && tag == "a" { sb += " -> " + href }
        if e.disabled { sb += " (disabled)" }
        if !e.inView { sb += " (off screen)" }
        return sb
    }

    /// The numbered list: on-screen elements first (page order), then off-screen ones, up to max lines.
    static func list(_ els: [Element]?, _ pageHost: String?, _ max: Int) -> String {
        guard let els = els, !els.isEmpty else { return "(no interactive elements visible)" }
        let ordered = els.filter { $0.inView } + els.filter { !$0.inView }
        var lines: [String] = []
        for e in ordered {
            if lines.count >= max { break }
            lines.append(line(e, pageHost))
        }
        if ordered.count > lines.count { lines.append("(+\(ordered.count - lines.count) more elements; scroll or read_page again)") }
        return lines.joined(separator: "\n").jTrim
    }

    /// The whole observation the operator gets after read_page.
    static func page(_ title: String?, _ url: String?, _ scrolledPct: Int, _ fits: Bool, _ text: String?, _ textMax: Int,
                     _ els: [Element]?, _ maxEls: Int) -> String {
        let host = approvalHost(url)
        var sb = "Page: " + oneLine(title, 120) + "\nURL: " + oneLine(url, 200)
        sb += "\nScroll: " + (fits ? "whole page on screen" : "\(Swift.max(0, Swift.min(100, scrolledPct)))% down") + "\n"
        var tx = blankLines.replaceAll(hSpaces.replaceAll(text ?? "", with: " "), with: "\n").jTrim
        if tx.count > textMax { tx = tx.jSub(0, textMax) + " \u{2026}[text clipped]" }
        sb += "\nText:\n" + (tx.isEmpty ? "(no text)" : tx) + "\n"
        sb += "\nElements (use the number as element#; off-screen ones can still be clicked or typed into by number):\n"
        sb += list(els, host, maxEls)
        return sb
    }

    /// A short fingerprint of what's on the page (URL + element labels), so the loop guard can tell a page changed.
    /// Same arithmetic as Java (64-bit wrap-around over UTF-16 units), printed as unsigned hex.
    static func fingerprint(_ url: String?, _ els: [Element]?) -> String {
        var h: Int64 = 1125899906842597
        for c in (url ?? "").utf16 { h = 31 &* h &+ Int64(c) }
        for e in els ?? [] {
            let k = e.tag + e.label + (e.sensitive ? "" : e.value) + (e.checked ? "true" : "false")
            for c in k.utf16 { h = 31 &* h &+ Int64(c) }
        }
        return String(UInt64(bitPattern: h), radix: 16)
    }

    /// Host helper (Android `PageElements.ApprovalHost.of`): lower case, no scheme, user, port or www.
    static func approvalHost(_ url: String?) -> String {
        var u = (url ?? "").jTrim.jLower
        let s = u.jIndexOf("://")
        if s >= 0 { u = u.jSub(s + 3) }
        let chars = Array(u)
        var e = 0
        while e < chars.count && !"/?#".contains(chars[e]) { e += 1 }
        u = u.jSub(0, e)
        let at = u.jLastIndexOf("@")
        if at >= 0 { u = u.jSub(at + 1) }
        let c = u.jIndexOf(":")
        if c >= 0 { u = u.jSub(0, c) }
        return u.hasPrefix("www.") ? u.jSub(4) : u
    }
}
