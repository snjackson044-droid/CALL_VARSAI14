import XCTest
#if canImport(CallVarsCore)
@testable import CallVarsCore
#else
@testable import CallVars
#endif

/// Port of Android SearchMergeTest (8) and SearchOptionsTest (6).
final class SearchTests: XCTestCase {
    typealias Hit = SearchMerge.Hit
    private func h(_ url: String) -> Hit { Hit("T " + url, url, "s") }
    private func list(_ urls: [String]) -> [Hit] { urls.map { h($0) } }
    private func urls(_ hs: [Hit]) -> [String] { hs.map { $0.url } }

    func testNormalizeStripsSchemeWwwSlashAndTracking() {
        let k = "example.com/a/b?id=7"
        XCTAssertEqual(k, SearchMerge.normalizeUrl("https://www.example.com/a/b/?id=7&utm_source=x&UTM_medium=y"))
        XCTAssertEqual(k, SearchMerge.normalizeUrl("http://Example.com/a/b?utm_campaign=z&id=7#top"))
        XCTAssertEqual("example.com", SearchMerge.normalizeUrl("https://www.example.com/"))
        XCTAssertEqual("example.com/p", SearchMerge.normalizeUrl("https://example.com:443/p?fbclid=1&gclid=2"))
        XCTAssertEqual("", SearchMerge.normalizeUrl(nil))
    }

    func testInterleavesByRank() {
        let m = SearchMerge.merge(list(["https://b1.com", "https://b2.com", "https://b3.com"]), "Brave",
                                  list(["https://g1.com", "https://g2.com"]), "Google", 8)
        XCTAssertEqual(["https://b1.com", "https://g1.com", "https://b2.com", "https://g2.com", "https://b3.com"], urls(m))
        XCTAssertEqual("Brave", m[0].source)
        XCTAssertEqual("Google", m[1].source)
    }

    func testDedupesAndRanksFoundByBothFirst() {
        let m = SearchMerge.merge(list(["https://b1.com", "https://www.shared.com/page/", "https://b3.com"]), "Brave",
                                  list(["https://g1.com", "http://shared.com/page?utm_source=google"]), "Google", 8)
        XCTAssertEqual(4, m.count)
        XCTAssertEqual("https://www.shared.com/page/", m[0].url)
        XCTAssertEqual("Brave+Google", m[0].source)
        XCTAssertEqual(["https://www.shared.com/page/", "https://b1.com", "https://g1.com", "https://b3.com"], urls(m))
    }

    func testLongerSnippetWinsAndPositionKept() {
        let m = SearchMerge.merge([Hit("A", "https://x.com/1", "short")], "Brave", [Hit("B", "https://x.com/1/", "a much longer snippet")], "Google", 8)[0]
        XCTAssertEqual("A", m.title)
        XCTAssertEqual("a much longer snippet", m.snippet)
        XCTAssertEqual("Brave+Google", m.source)
    }

    func testCountDefaultsAndCaps() {
        XCTAssertEqual(8, SearchMerge.clampCount(0))
        XCTAssertEqual(8, SearchMerge.clampCount(-3))
        XCTAssertEqual(15, SearchMerge.clampCount(40))
        XCTAssertEqual(3, SearchMerge.clampCount(3))
        let b = (0..<12).map { "https://b\($0).com" }, g = (0..<12).map { "https://g\($0).com" }
        XCTAssertEqual(8, SearchMerge.merge(list(b), "Brave", list(g), "Google", 0).count)
        XCTAssertEqual(15, SearchMerge.merge(list(b), "Brave", list(g), "Google", 99).count)
    }

    func testOneSideMissingStillWorks() {
        let m = SearchMerge.merge(nil, "Brave", list(["https://g1.com", "https://www.g1.com/"]), "Google", 8)
        XCTAssertEqual(1, m.count)
        XCTAssertEqual("Google", m[0].source)
        XCTAssertEqual(2, SearchMerge.tag(list(["https://a.com", "https://b.com"]), "DuckDuckGo", 8).count)
    }

    func testImagesDedupeByImageLink() {
        let a = [Hit("A", "https://page1.com", "", "https://cdn.com/cat.jpg")]
        let b = [Hit("B", "https://page2.com", "", "http://www.cdn.com/cat.jpg"), Hit("C", "https://page1.com", "", "https://cdn.com/dog.jpg")]
        let m = SearchMerge.merge(a, "Brave", b, "Google", 8)
        XCTAssertEqual(2, m.count)
        XCTAssertEqual("Brave+Google", m[0].source)
    }

    func testLabelsSayWhichEnginesAnswered() {
        XCTAssertEqual("Brave + Google", SearchMerge.label("Brave", true, 5, nil, "Google", true, 4, nil))
        XCTAssertEqual("Brave (Google failed: HTTP 429)", SearchMerge.label("Brave", true, 5, nil, "Google", true, 0, "HTTP 429"))
        XCTAssertEqual("Google (Brave: no results)", SearchMerge.label("Brave", true, 0, nil, "Google", true, 3, nil))
        XCTAssertEqual("Brave", SearchMerge.label("Brave", true, 2, nil, "Google", false, 0, nil))
        XCTAssertNil(SearchMerge.label("Brave", true, 0, "timeout", "Google", true, 0, "HTTP 403"))
        XCTAssertNil(SearchMerge.label("Brave", false, 0, nil, "Google", false, 0, nil))
    }

    // MARK: SearchOptionsTest
    private func o(_ f: String?, _ s: String?, _ t: String?, _ so: String?, _ c: String?, _ l: String?) -> SearchOptions {
        SearchOptions.of(f, s, t, so, c, l)
    }

    func testDefaultsAreUsEnglishAnyTime() {
        let d = o(nil, nil, nil, nil, nil, nil)
        XCTAssertTrue(d.isDefault)
        XCTAssertEqual("&gl=us&lr=lang_en&hl=en", d.googleParams())
        XCTAssertEqual("&country=US&search_lang=en", d.braveParams())
        XCTAssertEqual("&kl=us-en", d.duckForm())
        XCTAssertEqual("q", d.braveQuery("q"))
        XCTAssertEqual("", d.describe())
    }

    func testFreshnessMapsToEachEngine() {
        for m in [["day", "d1", "pd", "d"], ["week", "w1", "pw", "w"], ["month", "m1", "pm", "m"], ["year", "y1", "py", "y"]] {
            let x = o(m[0], "", "", "", "", "")
            XCTAssertEqual(m[0], x.freshness)
            XCTAssertTrue(x.googleParams().contains("&dateRestrict=" + m[1]))
            XCTAssertTrue(x.braveParams().contains("&freshness=" + m[2]))
            XCTAssertTrue(x.duckForm().contains("&df=" + m[3]))
        }
        XCTAssertEqual("week", SearchOptions.freshness("Recent"))
        XCTAssertEqual("day", SearchOptions.freshness("24h"))
        XCTAssertEqual("", SearchOptions.freshness("forever"))
        XCTAssertFalse(o("", "", "", "", "", "").googleParams().contains("dateRestrict"))
    }

    func testSiteGoesToGoogleParamAndBraveQuery() {
        let x = o("", "https://www.NYTimes.com/section/world?x=1", "", "", "", "")
        XCTAssertEqual("nytimes.com", x.site)
        XCTAssertTrue(x.googleParams().contains("&siteSearch=nytimes.com&siteSearchFilter=i"))
        XCTAssertEqual("election site:nytimes.com", x.braveQuery("election"))
        XCTAssertFalse(x.braveParams().contains("site"))
        XCTAssertEqual("bbc.co.uk", SearchOptions.site("site:bbc.co.uk"))
        XCTAssertEqual("", SearchOptions.site("not a site"))
        XCTAssertEqual("", SearchOptions.site("localhost"))
    }

    func testImagesAndSortDate() {
        let x = o("week", "", "images", "date", "", "")
        XCTAssertTrue(x.images)
        XCTAssertTrue(x.sortDate)
        XCTAssertTrue(x.googleParams().contains("&searchType=image"))
        XCTAssertTrue(x.googleParams().contains("&sort=date"))
        XCTAssertFalse(x.braveParams().contains("freshness"))
        XCTAssertFalse(x.braveParams().contains("sort"))
        XCTAssertFalse(o("", "", "web", "relevance", "", "").googleParams().contains("searchType"))
        XCTAssertFalse(o("", "", "web", "relevance", "", "").googleParams().contains("sort="))
    }

    func testCountryAndLanguage() {
        let x = o("", "", "", "", "DE", "de")
        XCTAssertTrue(x.googleParams().contains("&gl=de&lr=lang_de&hl=de"))
        XCTAssertTrue(x.braveParams().contains("&country=DE&search_lang=de"))
        XCTAssertEqual("&kl=de-de", x.duckForm())
        XCTAssertEqual("gb", SearchOptions.country("UK"))
        XCTAssertEqual("us", SearchOptions.country("narnia"))
        XCTAssertEqual("es", SearchOptions.language("Spanish"))
        XCTAssertEqual("pt", SearchOptions.language("pt-BR"))
        XCTAssertEqual("en", SearchOptions.language("???"))
        XCTAssertTrue(o("", "", "", "", "", "zh").googleParams().contains("lr=lang_zh-CN"))
        XCTAssertTrue(o("", "", "", "", "", "zh").braveParams().contains("search_lang=zh-hans"))
        XCTAssertEqual("&kl=uk-en", o("", "", "", "", "gb", "en").duckForm())
    }

    func testDescribeIsPlainWords() {
        XCTAssertEqual("images, past week, site cnn.com, newest first, FR/fr", o("week", "cnn.com", "images", "date", "fr", "fr").describe())
    }
}
