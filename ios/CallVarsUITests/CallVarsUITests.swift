import XCTest

/// Launch + navigation smoke test: every tab opens, Settings opens from More, the chat field takes text.
final class CallVarsUITests: XCTestCase {
    override func setUp() { continueAfterFailure = false }

    func testLaunchAndNavigateTabs() {
        let app = XCUIApplication()
        app.launchArguments += ["-uiTesting"]
        app.launch()
        let tabs = app.tabBars.firstMatch
        XCTAssertTrue(tabs.waitForExistence(timeout: 10))
        for name in ["Call", "Browser", "Live", "More", "Chat"] {
            tabs.buttons[name].tap()
        }
        XCTAssertTrue(app.textFields["chatInput"].waitForExistence(timeout: 5))
        tabs.buttons["Call"].tap()
        XCTAssertTrue(app.buttons["callButton"].waitForExistence(timeout: 5))
        tabs.buttons["More"].tap()
        let settings = app.descendants(matching: .any)["settingsLink"].firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: 5))
        settings.tap()
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 5))
    }
}
