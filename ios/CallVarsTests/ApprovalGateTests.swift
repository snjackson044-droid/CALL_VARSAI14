import XCTest
#if canImport(CallVarsCore)
@testable import CallVarsCore
#else
@testable import CallVars
#endif

/// Port of Android ApprovalGateTest (7 tests).
final class ApprovalGateTests: XCTestCase {
    typealias Action = ApprovalGate.Action
    private func c(_ a: Action) -> ApprovalGate.Category { ApprovalGate.classify(a).category }

    func testSignInSubmitNeedsApproval() {
        XCTAssertEqual(.signIn, c(Action().tag("button").type("submit").label("Sign in").submit(true)
            .url("https://github.com/login").form("/session", "Username Password", true, false)))
        XCTAssertEqual(.signIn, c(Action().tag("button").label("Continue").submit(true).form("", "", true, false)))
        XCTAssertEqual(.signIn, c(Action().kind("fill_login").submit(true)))
        XCTAssertEqual(.allowed, c(Action().kind("fill_login").submit(false)))
    }

    func testPaymentAndCheckout() {
        XCTAssertEqual(.payment, c(Action().tag("button").label("Place your order")))
        XCTAssertEqual(.payment, c(Action().tag("button").label("Pay $42.10")))
        XCTAssertEqual(.payment, c(Action().tag("button").label("Continue").submit(true).form("", "Card number Expiry CVC", false, true)))
        XCTAssertEqual(.payment, c(Action().tag("a").href("#").label("Checkout")))
    }

    func testSendCodeAndAccountActions() {
        XCTAssertEqual(.send, c(Action().tag("button").label("Send")))
        XCTAssertEqual(.send, c(Action().tag("div").label("Post")))
        XCTAssertEqual(.code, c(Action().tag("button").label("Commit changes").url("https://github.com/saul/repo/edit/main/README.md")))
        XCTAssertEqual(.code, c(Action().tag("button").label("Create pull request").url("https://github.com/saul/repo/compare")))
        XCTAssertEqual(.code, c(Action().tag("button").label("Squash and merge").url("https://github.com/saul/repo/pull/3")))
        XCTAssertEqual(.account, c(Action().tag("button").label("Delete my account")))
        XCTAssertEqual(.account, c(Action().tag("button").label("Save").submit(true).url("https://x.com/settings/account")))
    }

    func testFormAndApplicationSubmit() {
        XCTAssertEqual(.submit, c(Action().tag("button").label("Submit application").submit(true)))
        XCTAssertEqual(.submit, c(Action().kind("type_submit").label("Cover letter").submit(true).form("/apply", "Resume Cover letter", false, false)))
    }

    func testNavigationAndSearchDoNotNeedApproval() {
        XCTAssertEqual(.allowed, c(Action().tag("a").href("https://github.com/login").label("Sign in")))
        XCTAssertEqual(.allowed, c(Action().tag("a").href("https://shop.com/cart").label("Cart")))
        XCTAssertEqual(.allowed, c(Action().kind("type_submit").label("Search").submit(true).form("/search", "", false, false)))
        XCTAssertEqual(.allowed, c(Action().kind("type_submit").label("Email").submit(false)))
        XCTAssertEqual(.allowed, c(Action().tag("button").label("Next page")))
        XCTAssertEqual(.allowed, c(Action().kind("select").label("Country")))
    }

    func testDeclaredIntentAddsAGateButNeverRemovesOne() {
        XCTAssertEqual(.submit, c(Action().tag("div").label("Go").intent("submit_application")))
        XCTAssertEqual(.code, c(Action().tag("span").label("OK").intent("open_pr")))
        XCTAssertEqual(.signIn, c(Action().tag("span").label("->").intent("sign_in")))
        XCTAssertEqual(.payment, c(Action().tag("button").label("Buy now").intent("navigate")))
        XCTAssertEqual(.signIn, ApprovalGate.fromIntent("facebook_login"))
        XCTAssertEqual(.allowed, ApprovalGate.fromIntent("read"))
        XCTAssertTrue(ApprovalGate.classify(Action().tag("button").label("Pay")).needed)
    }

    func testOnlyTheUsersOwnYesApprovesThroughMain() {
        XCTAssertTrue(ApprovalGate.userSaidYes("approve"))
        XCTAssertTrue(ApprovalGate.userSaidYes("Yeah go ahead"))
        XCTAssertTrue(ApprovalGate.userSaidYes("ok do it, CallVars"))
        XCTAssertFalse(ApprovalGate.userSaidYes("what is it about to submit?"))
        XCTAssertFalse(ApprovalGate.userSaidYes("no don't"))
        XCTAssertFalse(ApprovalGate.userSaidYes(""))
        XCTAssertTrue(ApprovalGate.userSaidNo("deny"))
        XCTAssertTrue(ApprovalGate.userSaidNo("nah cancel that"))
        XCTAssertFalse(ApprovalGate.userSaidNo("yes"))
    }
}
