import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// 4.4.24 web search (port of Android `WebTools.search`): with both a Brave Search key and a Google Programmable Search
/// key + cx, both engines are asked at once and merged (SearchMerge); with one, that one; DuckDuckGo's no-key HTML page
/// when none answers. Plus page reading for read_page / LinkReader.
struct WebSearchService {
    var session: URLSession = .shared
    var keychain: KeychainStore = .shared
    var defaults: UserDefaults = .standard

    struct Result { let label: String; let hits: [SearchMerge.Hit] }

    func search(_ q: String, options: SearchOptions = .defaults(), count: Int = 8) async -> Result {
        let n = SearchMerge.clampCount(count)
        let braveKey = keychain.get(SecretKey.braveKey), gKey = keychain.get(SecretKey.googleSearchKey)
        let cx = defaults.str(Pref.googleSearchCx)
        let braveSet = !braveKey.isEmpty, googleSet = !gKey.isEmpty && !cx.isEmpty
        async let b = brave(q, key: braveSet ? braveKey : "", options: options, n: n)
        async let g = google(q, key: googleSet ? gKey : "", cx: cx, options: options, n: n)
        let (bh, be) = await b, (gh, ge) = await g
        if let label = SearchMerge.label("Brave", braveSet, bh.count, be, "Google", googleSet, gh.count, ge) {
            return Result(label: label, hits: SearchMerge.merge(bh, "Brave", gh, "Google", n))
        }
        let (dh, de) = await duck(q, options: options)
        return Result(label: de == nil ? "DuckDuckGo" : "DuckDuckGo (failed: \(de!))", hits: SearchMerge.tag(dh, "DuckDuckGo", n))
    }

    /// Text for the AI: numbered results with engine tags.
    static func format(_ r: Result, query: String, options: SearchOptions) -> String {
        if r.hits.isEmpty { return "No results for \"\(query)\" (\(r.label))." }
        var s = "Results for \"\(query)\" from \(r.label)" + (options.isDefault ? "" : " [\(options.describe())]") + ":\n"
        for (i, h) in r.hits.enumerated() {
            s += "\(i + 1). \(h.title) [\(h.source)]\n   \(h.image.isEmpty ? h.url : h.image)\n"
            if !h.snippet.isEmpty { s += "   \(h.snippet)\n" }
        }
        return s
    }

    private func get(_ url: String, headers: [String: String]) async -> (Data?, String?) {
        guard let u = URL(string: url) else { return (nil, "bad URL") }
        var req = URLRequest(url: u, timeoutInterval: 15)
        for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }
        do {
            let (d, r) = try await session.data(for: req)
            let code = (r as? HTTPURLResponse)?.statusCode ?? 0
            return code >= 400 ? (nil, "HTTP \(code)") : (d, nil)
        } catch { return (nil, error.localizedDescription) }
    }

    private func brave(_ q: String, key: String, options: SearchOptions, n: Int) async -> ([SearchMerge.Hit], String?) {
        if key.isEmpty { return ([], nil) }
        let ep = options.images ? "images" : "web"
        let url = "https://api.search.brave.com/res/v1/\(ep)/search?count=\(options.images ? min(50, n) : min(20, n))&q="
            + SearchOptions.enc(options.braveQuery(q)) + options.braveParams()
        let (d, e) = await get(url, headers: ["X-Subscription-Token": key, "Accept": "application/json"])
        guard let data = d, let j = JSONValue.parse(data) else { return ([], e ?? "unreadable reply") }
        let items = options.images ? (j["results"]?.array ?? []) : (j["web"]?["results"]?.array ?? [])
        return (items.map { r in
            SearchMerge.Hit(r.optString("title"), r.optString("url"), r.optString("description"),
                            options.images ? (r["properties"]?.optString("url") ?? "") : "")
        }, nil)
    }

    private func google(_ q: String, key: String, cx: String, options: SearchOptions, n: Int) async -> ([SearchMerge.Hit], String?) {
        if key.isEmpty { return ([], nil) }
        let url = "https://www.googleapis.com/customsearch/v1?num=\(min(10, n))&key=\(SearchOptions.enc(key))&cx=\(SearchOptions.enc(cx))&q="
            + SearchOptions.enc(q) + options.googleParams()
        let (d, e) = await get(url, headers: [:])
        guard let data = d, let j = JSONValue.parse(data) else { return ([], e ?? "unreadable reply") }
        return ((j["items"]?.array ?? []).map { r in
            SearchMerge.Hit(r.optString("title"), r.optString("link"), r.optString("snippet"), options.images ? r.optString("link") : "")
        }, nil)
    }

    private func duck(_ q: String, options: SearchOptions) async -> ([SearchMerge.Hit], String?) {
        guard let u = URL(string: "https://html.duckduckgo.com/html/") else { return ([], "bad URL") }
        var req = URLRequest(url: u, timeoutInterval: 15)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.setValue("https://html.duckduckgo.com/", forHTTPHeaderField: "Referer")
        req.httpBody = Data(("q=" + SearchOptions.enc(options.braveQuery(q)) + options.duckForm()).utf8)
        do {
            let (d, _) = try await session.data(for: req)
            let html = String(decoding: d, as: UTF8.self)
            let rx = Rx("(?s)<a[^>]+class=\"result__a\"[^>]+href=\"([^\"]+)\"[^>]*>(.*?)</a>.*?(?:class=\"result__snippet\"[^>]*>(.*?)</a>)?")
            let hits = rx.allMatches(html).prefix(15).map { m -> SearchMerge.Hit in
                var link = m.group(1) ?? ""
                if let r = link.range(of: "uddg="), let decoded = String(link[r.upperBound...]).components(separatedBy: "&").first?.removingPercentEncoding {
                    link = decoded
                }
                return SearchMerge.Hit(PageReader.strip(m.group(2) ?? ""), link, PageReader.strip(m.group(3) ?? ""))
            }
            return (Array(hits), nil)
        } catch { return ([], error.localizedDescription) }
    }
}

/// Reads a page as plain text (Android `WebTools.readPage`). HTTPS only, except the user's own local network.
enum PageReader {
    static func read(_ raw: String, session: URLSession = .shared, max: Int = 8000) async -> String {
        var s = raw.trimmingCharacters(in: .whitespaces)
        if !s.lowercased().hasPrefix("http") { s = "https://" + s }
        guard let url = URL(string: s) else { return "That isn't a web address." }
        var req = URLRequest(url: url, timeoutInterval: 20)
        req.setValue("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1",
                     forHTTPHeaderField: "User-Agent")
        do {
            let (d, r) = try await session.data(for: req)
            let code = (r as? HTTPURLResponse)?.statusCode ?? 0
            if code >= 400 { return "The page answered HTTP \(code)." }
            let html = String(decoding: d, as: UTF8.self)
            let title = Rx("(?is)<title[^>]*>(.*?)</title>").firstMatch(html)?.group(1).map(strip) ?? ""
            var text = strip(html)
            if text.count > max { text = String(text.prefix(max)) + " …[clipped]" }
            return "Title: \(title)\nURL: \(url.absoluteString)\n\n\(text)"
        } catch { return "Couldn't open the page: \(error.localizedDescription)" }
    }

    /// HTML to readable text: drops scripts/styles/tags and decodes the common entities.
    static func strip(_ html: String) -> String {
        var t = Rx("(?is)<(script|style|noscript|svg|head)[^>]*>.*?</\\1>").replaceAll(html, with: " ")
        t = Rx("(?i)<(br|/p|/div|/li|/h[1-6]|/tr)[^>]*>").replaceAll(t, with: "\n")
        t = Rx("(?s)<[^>]+>").replaceAll(t, with: " ")
        for (k, v) in ["&amp;": "&", "&lt;": "<", "&gt;": ">", "&quot;": "\"", "&#39;": "'", "&nbsp;": " ", "&#x27;": "'"] {
            t = t.replacingOccurrences(of: k, with: v)
        }
        t = Rx("[ \\t]+").replaceAll(t, with: " ")
        t = Rx("\\n\\s*\\n+").replaceAll(t, with: "\n")
        return t.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
