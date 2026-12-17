import XCTest
#if canImport(CallVarsCore)
@testable import CallVarsCore
#else
@testable import CallVars
#endif

/// Port of Android PageElementsTest (4) and BrowserRoutingTest (7).
final class BrowserTests: XCTestCase {
    typealias Element = PageElements.Element

    func testLinesAreCompactAndNumbered() {
        XCTAssertEqual("[1] button \"Sign in\"", PageElements.line(Element(1, "button", "Sign in").type("button"), "github.com"))
        XCTAssertEqual("[2] button(submit) \"Go\"", PageElements.line(Element(2, "button", "Go").type("submit"), ""))
        XCTAssertEqual("[3] input(email) \"Email\" = \"saul@example.com\"",
                       PageElements.line(Element(3, "input", "Email").type("email").value("saul@example.com"), ""))
        XCTAssertEqual("[4] a \"Pull requests\" -> /pulls",
                       PageElements.line(Element(4, "a", "Pull requests").href("https://github.com/pulls"), "github.com"))
        XCTAssertEqual("[5] a \"Docs\" -> docs.github.com/en",
                       PageElements.line(Element(5, "a", "Docs").href("https://docs.github.com/en"), "github.com"))
        XCTAssertEqual("[6] input(checkbox) \"Remember me\" [x]",
                       PageElements.line(Element(6, "input", "Remember me").type("checkbox").checked(true), ""))
        XCTAssertEqual("[7] select \"State\" = \"MI\" options: AL | MI",
                       PageElements.line(Element(7, "select", "State").value("MI").option("AL").option("MI"), ""))
        XCTAssertEqual("[8] button (no label) (disabled) (off screen)",
                       PageElements.line(Element(8, "button", " ").disabled(true).inView(false), ""))
    }

    func testSecretValuesNeverAppear() {
        let pw = Element(9, "input", "Password").type("password").value("hunter2-SECRET").sensitive(true)
        let l = PageElements.line(pw, "")
        XCTAssertFalse(l.contains("hunter2"))
        XCTAssertTrue(l.contains("[secret field"))
        XCTAssertTrue(l.contains("(filled)"))
        let els = [pw, Element(10, "input", "Card number").type("text").value("4111111111111111").sensitive(true)]
        let page = PageElements.page("Login", "https://site.com/login", 0, true, "Welcome", 500, els, 50)
        XCTAssertFalse(page.contains("hunter2"))
        XCTAssertFalse(page.contains("4111"))
        let stripped = els.map { Element($0.id, $0.tag, $0.label).type($0.type).sensitive($0.sensitive) }
        XCTAssertEqual(PageElements.fingerprint("u", els), PageElements.fingerprint("u", stripped))
    }

    func testOnScreenFirstLabelsClippedAndCapped() {
        var els = [Element(1, "a", "Footer link").href("/f").inView(false)]
        els.append(Element(2, "button", String(repeating: "word ", count: 30)))
        for i in 3...12 { els.append(Element(i, "a", "Item \(i)").href("/i\(i)")) }
        let lines = PageElements.list(els, "site.com", 5).components(separatedBy: "\n")
        XCTAssertEqual(6, lines.count)
        XCTAssertTrue(lines[0].hasPrefix("[2] button"))
        XCTAssertLessThan(lines[0].count, 110)
        XCTAssertTrue(lines[0].contains("\u{2026}"))
        XCTAssertEqual("(+7 more elements; scroll or read_page again)", lines[5])
        XCTAssertEqual("(no interactive elements visible)", PageElements.list([], "", 5))
    }

    func testPageTextIsClippedAndFingerprintChangesWithThePage() {
        let a = [Element(1, "button", "Next")]
        let p = PageElements.page("T", "https://www.site.com/a", 40, false, String(repeating: "text ", count: 500), 100, a, 10)
        XCTAssertTrue(p.contains("[text clipped]"))
        XCTAssertTrue(p.contains("Scroll: 40% down"))
        let b = [Element(1, "button", "Submit")]
        XCTAssertNotEqual(PageElements.fingerprint("https://site.com/a", a), PageElements.fingerprint("https://site.com/a", b))
        XCTAssertEqual("site.com", PageElements.approvalHost("https://user@www.site.com:8443/x?y"))
    }

    // MARK: BrowserRoutingTest
    private func route(_ t: String) -> AgentLevels.Route { AgentLevels.rules(t, "") }

    func testGoDoSomethingOnAWebsiteGoesToTheBrowserOperator() {
        for t in ["go to indeed.com and apply for the warehouse job",
                  "Hey CallVars, head over to amazon and add paper towels to my cart",
                  "sign in to my soundcloud account and upload the new beat",
                  "fill out the application on the south university portal",
                  "use the browser to renew my library book",
                  "update my shipping address on etsy"] {
            let r = route(t)
            XCTAssertEqual(BrowserIntent.browser, r.domain, t)
            XCTAssertGreaterThanOrEqual(r.level, AgentLevels.specialist, t)
            XCTAssertTrue(r.label.contains("Browser operator"), t)
        }
        let r = route("go to indeed.com and apply for the warehouse job")
        XCTAssertEqual(AgentLevels.specialist, r.level)
        XCTAssertTrue(r.sure)
    }

    func testGithubWebTasksGoToTheCoder() {
        XCTAssertEqual(BrowserIntent.coder, route("go to github.com and edit the readme in my CALL_Vars14Ai repo").domain)
        XCTAssertEqual(BrowserIntent.coder, route("open a pull request on the github website for the fix branch").domain)
        XCTAssertEqual("code", route("what's the latest commit on my repo").domain)
    }

    func testLookupsAndChatAreNotBrowserTasks() {
        XCTAssertEqual("", BrowserIntent.domain("what's the weather in Flint"))
        XCTAssertEqual("", BrowserIntent.domain("search the web for the best budget laptop"))
        XCTAssertEqual("", BrowserIntent.domain("go to sleep"))
        XCTAssertEqual("", BrowserIntent.domain("how are you"))
        XCTAssertEqual(AgentLevels.quick, route("thanks bro").level)
        XCTAssertFalse(BrowserIntent.isBrowserTask("open youtube.com"))
        XCTAssertEqual("", BrowserIntent.domain("post this video on tiktok"))
        XCTAssertEqual("", BrowserIntent.domain("send a text to mom"))
        XCTAssertEqual("", BrowserIntent.domain("message john on facebook"))
        XCTAssertEqual(BrowserIntent.browser, BrowserIntent.domain("sign in to soundcloud and upload my new song"))
    }

    func testMultiPartAndHighStakesWebsiteTasksGetDeepThink() {
        let r = route("sign in to indeed.com, then fill out the application for the forklift job and submit it")
        XCTAssertEqual(AgentLevels.deep, r.level)
        XCTAssertEqual(BrowserIntent.browser, r.domain)
        let pay = route("go to my bank website and pay the phone bill")
        XCTAssertEqual(AgentLevels.deep, pay.level)
        XCTAssertEqual(BrowserIntent.browser, pay.domain)
    }

    func testDeepThinkStepsSplitAcrossSpecialists() {
        let plan = "1) He wants the job application done.\n3) Steps:\nSTEP browser: sign in to indeed.com with login indeed-1\n"
            + "- STEP browser: fill the forklift application with his saved details\n2. coder: open a PR fixing the README\n"
        let steps = BrowserIntent.parseSteps(plan)
        XCTAssertEqual(3, steps.count)
        XCTAssertEqual(BrowserIntent.browser, steps[0].specialist)
        XCTAssertEqual("sign in to indeed.com with login indeed-1", steps[0].task)
        XCTAssertEqual(BrowserIntent.coder, steps[2].specialist)
        let split = BrowserIntent.defaultSplit("sign in to indeed.com and apply for the forklift job", "browser")
        XCTAssertEqual(2, split.count)
        XCTAssertTrue(split[0].task.hasPrefix("sign in to indeed.com"))
        XCTAssertEqual("apply for the forklift job", split[1].task)
        XCTAssertEqual(1, BrowserIntent.defaultSplit("order paper towels on amazon", "browser").count)
    }

    func testSavedLoginsOnlyOnTheirOwnSite() {
        XCTAssertTrue(BrowserIntent.hostMatches("github.com", "https://github.com/login"))
        XCTAssertTrue(BrowserIntent.hostMatches("google.com", "https://accounts.google.com/signin"))
        XCTAssertTrue(BrowserIntent.hostMatches("https://www.indeed.com/", "https://secure.indeed.com/auth"))
        XCTAssertFalse(BrowserIntent.hostMatches("github.com", "https://github.com.evil.io/login"))
        XCTAssertFalse(BrowserIntent.hostMatches("github.com", "https://notgithub.com/"))
        XCTAssertFalse(BrowserIntent.hostMatches("", "https://github.com/"))
        XCTAssertEqual("s***@gmail.com", LoginRules.mask("snjackson045@gmail.com"))
        XCTAssertEqual("s***l", LoginRules.mask("saul"))
        XCTAssertEqual("github-2", LoginRules.newId([SavedLogin(id: "github-1", domain: "github.com", label: "", username: "")], "www.github.com"))
    }

    func testScreenshotsOnlyForVisionModels() {
        XCTAssertTrue(BrowserIntent.supportsImages("gpt-4o"))
        XCTAssertTrue(BrowserIntent.supportsImages("gpt-4.1-mini"))
        XCTAssertTrue(BrowserIntent.supportsImages("gemini-2.5-flash"))
        XCTAssertFalse(BrowserIntent.supportsImages("gpt-3.5-turbo"))
        XCTAssertFalse(BrowserIntent.supportsImages(""))
    }
}
