import Foundation

/// 4.4.24 (ported 1:1 from Android `SearchOptions.java`): optional web_search settings and how each maps onto Google
/// Programmable Search, Brave Search and DuckDuckGo request parameters. Only plain values; API keys never go here.
struct SearchOptions: Equatable {
    static let day = "day", week = "week", month = "month", year = "year"

    /// day, week, month, year, or "" for any time.
    var freshness = ""
    /// A bare domain like nytimes.com, or "".
    var site = ""
    var images = false
    /// Sort newest first (Google only).
    var sortDate = false
    var country = "us"
    var language = "en"

    static func defaults() -> SearchOptions { SearchOptions() }

    /// Builds options from the tool's loose strings; anything unrecognized falls back to the default.
    static func of(_ freshness: String?, _ site: String?, _ type: String?, _ sort: String?, _ country: String?, _ language: String?) -> SearchOptions {
        var o = SearchOptions()
        o.freshness = SearchOptions.freshness(freshness)
        o.site = SearchOptions.site(site)
        let t = lc(type)
        o.images = ["images", "image", "img", "pictures", "photos"].contains(t)
        let s = lc(sort)
        o.sortDate = ["date", "newest", "recent", "latest"].contains(s)
        o.country = SearchOptions.country(country)
        o.language = SearchOptions.language(language)
        return o
    }

    static func freshness(_ f: String?) -> String {
        switch lc(f) {
        case "day", "d", "pd", "d1", "24h", "today", "past day": return day
        case "week", "w", "pw", "w1", "7d", "past week", "recent": return week
        case "month", "m", "pm", "m1", "30d", "past month": return month
        case "year", "y", "py", "y1", "365d", "past year": return year
        default: return ""
        }
    }

    private static let schemeRx = Rx("^[a-z][a-z0-9+.-]*://")
    private static let hostRx = Rx("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+")
    private static let twoLetters = Rx("[a-z]{2}")
    private static let langRegion = Rx("[a-z]{2}[-_].*")

    /// "https://www.Example.com/news?x" -> "example.com"; anything that isn't a plain host -> "".
    static func site(_ s: String?) -> String {
        var v = lc(s)
        if v.hasPrefix("site:") { v = v.jSub(5) }
        v = schemeRx.replaceFirst(v, with: "")
        var cut = v.count
        for ch in ["/", "?", "#", ":"] { let i = v.jIndexOf(ch); if i >= 0 && i < cut { cut = i } }
        v = v.jSub(0, cut)
        if v.hasPrefix("www.") { v = v.jSub(4) }
        return hostRx.matches(v) ? v : ""
    }

    static func country(_ c: String?) -> String {
        var v = lc(c)
        if v == "uk" { v = "gb" }
        if v == "usa" || v == "united states" { v = "us" }
        return twoLetters.matches(v) ? v : "us"
    }

    static func language(_ l: String?) -> String {
        var v = lc(l)
        if v == "english" { v = "en" }
        if v == "spanish" || v == "español" { v = "es" }
        if v.count > 2 && langRegion.matches(v) { v = v.jSub(0, 2) }
        return twoLetters.matches(v) ? v : "en"
    }

    var isDefault: Bool {
        freshness.isEmpty && site.isEmpty && !images && !sortDate && country == "us" && language == "en"
    }

    // MARK: Google Programmable Search (customsearch/v1)

    static func googleDateRestrict(_ freshness: String) -> String {
        switch freshness {
        case day: return "d1"
        case week: return "w1"
        case month: return "m1"
        case year: return "y1"
        default: return ""
        }
    }

    static func googleLr(_ language: String) -> String { language == "zh" ? "lang_zh-CN" : "lang_" + language }

    /// Extra query-string parameters for Google, each starting with '&' (no key, cx, q, num or start).
    func googleParams() -> String {
        var sb = ""
        let dr = SearchOptions.googleDateRestrict(freshness)
        if !dr.isEmpty { sb += "&dateRestrict=" + dr }
        if !site.isEmpty { sb += "&siteSearch=" + SearchOptions.enc(site) + "&siteSearchFilter=i" }
        if images { sb += "&searchType=image" }
        if sortDate { sb += "&sort=date" }
        sb += "&gl=" + country + "&lr=" + SearchOptions.googleLr(language) + "&hl=" + language
        return sb
    }

    // MARK: Brave Search

    static func braveFreshness(_ freshness: String) -> String {
        switch freshness {
        case day: return "pd"
        case week: return "pw"
        case month: return "pm"
        case year: return "py"
        default: return ""
        }
    }

    static func braveLang(_ language: String) -> String {
        switch language {
        case "zh": return "zh-hans"
        case "pt": return "pt-br"
        case "ja": return "jp"
        default: return language
        }
    }

    /// Brave has no site parameter, so the domain goes into the query.
    func braveQuery(_ q: String) -> String { site.isEmpty ? q : q + " site:" + site }

    /// Extra query-string parameters for Brave (web or images endpoint), each starting with '&'.
    func braveParams() -> String {
        var sb = ""
        let f = SearchOptions.braveFreshness(freshness)
        if !f.isEmpty && !images { sb += "&freshness=" + f } // the images endpoint has no freshness
        sb += "&country=" + country.uppercased() + "&search_lang=" + SearchOptions.braveLang(language)
        return sb
    }

    // MARK: DuckDuckGo (no key)

    /// Form fields for DuckDuckGo's HTML page: region and time filter.
    func duckForm() -> String {
        var sb = "&kl=" + (country == "gb" ? "uk" : country) + "-" + language
        let f = SearchOptions.braveFreshness(freshness)
        if !f.isEmpty { sb += "&df=" + f.jSub(1) }
        return sb
    }

    /// Short plain-words description, e.g. "past week, site nytimes.com, newest first".
    func describe() -> String {
        var parts: [String] = []
        if images { parts.append("images") }
        if !freshness.isEmpty { parts.append("past " + freshness) }
        if !site.isEmpty { parts.append("site " + site) }
        if sortDate { parts.append("newest first") }
        if country != "us" || language != "en" { parts.append(country.uppercased() + "/" + language) }
        return parts.joined(separator: ", ")
    }

    private static func lc(_ s: String?) -> String { (s ?? "").jTrim.jLower }

    /// Java URLEncoder (form encoding: space -> '+').
    static func enc(_ s: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-_.*")
        let e = s.addingPercentEncoding(withAllowedCharacters: allowed) ?? s
        return e.replacingOccurrences(of: "%20", with: "+")
    }
}
