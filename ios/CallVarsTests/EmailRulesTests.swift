import XCTest
#if canImport(CallVarsCore)
@testable import CallVarsCore
#else
@testable import CallVars
#endif

/// Port of Android EmailRulesTest (9 tests).
final class EmailRulesTests: XCTestCase {
    private let own = ["snjackson045@gmail.com", "snjackson044@gmail.com", "saul@yahoo.com"]
    private func h(_ kv: String...) -> [String: String] {
        var m: [String: String] = [:]
        var i = 0
        while i + 1 < kv.count { m[kv[i]] = kv[i + 1]; i += 2 }
        return m
    }

    func testRealPersonIsAnswered() {
        XCTAssertNil(EmailRules.skipReason("friend@gmail.com", h(), "Lunch Friday?", "Hey Saul, are you free for lunch on Friday?", own))
        XCTAssertNil(EmailRules.skipReason("jane.doe@acme-construction.com", h(), "Following up", "Hi Saul, following up on the interview.", own))
    }

    func testSkipsOwnMail() {
        XCTAssertNotNil(EmailRules.skipReason("SNJackson045@gmail.com", h(), "note", "hi", own))
        XCTAssertNotNil(EmailRules.skipReason("SNJackson044@gmail.com", h(), "note", "hi", own))
        XCTAssertNotNil(EmailRules.skipReason("saul@yahoo.com", h(), "note", "hi", own))
        XCTAssertNotNil(EmailRules.skipReason("x@gmail.com", h("reply-to", "Saul <snjackson045@gmail.com>"), "note", "hi", own))
    }

    func testSkipsNoReplyAndMachines() {
        XCTAssertNotNil(EmailRules.skipReason("no-reply@accounts.google.com", h(), "Security alert", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("noreply@github.com", h(), "x", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("donotreply@bank.com", h(), "x", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("mailer-daemon@googlemail.com", h(), "Delivery failure", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("newsletter@store.com", h(), "Our picks", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("notifications@slack.com", h(), "x", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("", h(), "x", "x", own))
    }

    func testSkipsBulkListsAndMarketing() {
        XCTAssertNotNil(EmailRules.skipReason("deals@shop.com", h("list-unsubscribe", "<mailto:u@shop.com>"), "Sale", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("anna@gmail.com", h("list-unsubscribe", "<https://x>"), "Hi", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("anna@gmail.com", h("list-id", "<group.googlegroups.com>"), "Hi", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("bob@company.com", h("precedence", "bulk"), "Hi", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("bob@company.com", h("auto-submitted", "auto-generated"), "Hi", "x", own))
        XCTAssertNil(EmailRules.skipReason("bob@company.com", h("auto-submitted", "no"), "Hi", "Hi Saul", own))
        XCTAssertNotNil(EmailRules.skipReason("bob@company.com", h("return-path", "<>"), "Hi", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("bob@company.com", h("feedback-id", "1:2:3"), "Hi", "x", own))
        XCTAssertNotNil(EmailRules.skipReason("bob@company.com", h(), "Big news", "Click here. Unsubscribe from these emails.", own))
    }

    func testSkipsCodesAndBankAlerts() {
        XCTAssertNotNil(EmailRules.skipReason("security@site.com", h(), "Your code", "Your verification code is 482913", own))
        XCTAssertNotNil(EmailRules.skipReason("friend@gmail.com", h(), "code", "123 456 is your login code", own))
        XCTAssertNotNil(EmailRules.skipReason("alerts@chase.com", h(), "Payment received", "Your payment of $40.00 was received", own))
        XCTAssertNotNil(EmailRules.skipReason("service@paypal.com", h(), "You sent a payment", "Transaction details", own))
        XCTAssertNotNil(EmailRules.skipReason("bob@company.com", h(), "Invoice 2231", "Your invoice is attached", own))
        XCTAssertNil(EmailRules.skipReason("friend@gmail.com", h(), "dinner", "I paid for dinner last time lol", own))
    }

    func testSensitiveAsksGetSaulLater() {
        XCTAssertTrue(EmailRules.asksSensitive("Can you send me money for the trip?"))
        XCTAssertTrue(EmailRules.asksSensitive("What's Saul's address?"))
        XCTAssertTrue(EmailRules.asksSensitive("what is your password"))
        XCTAssertTrue(EmailRules.asksSensitive("Send me the code you got"))
        XCTAssertTrue(EmailRules.asksSensitive("How much do you charge?"))
        XCTAssertTrue(EmailRules.asksSensitive("Please pay the invoice"))
        XCTAssertFalse(EmailRules.asksSensitive("Are you free for lunch Friday?"))
        XCTAssertFalse(EmailRules.asksSensitive("Thanks for the help with the app!"))
        XCTAssertEqual("Saul will get back to you on that.", EmailRules.saulLater)
    }

    func testReplyLeaksBecomeSaulLater() {
        XCTAssertEqual(EmailRules.saulLater, EmailRules.safeReply("Sure, the code is 482913."))
        XCTAssertEqual(EmailRules.saulLater, EmailRules.safeReply("Write to him at saul@example.com"))
        XCTAssertEqual(EmailRules.saulLater, EmailRules.safeReply("He lives at 4171 Doran St."))
        XCTAssertEqual(EmailRules.saulLater, EmailRules.safeReply("His password is hunter2"))
        XCTAssertEqual(EmailRules.saulLater, EmailRules.safeReply("[removed]"))
        XCTAssertEqual(EmailRules.saulLater, EmailRules.safeReply(""))
        let ok = "Hi Jane, I'm CallVars, Saul's AI assistant. He'll be glad to meet in 2027; he'll get back to you on the time."
        XCTAssertEqual(ok, EmailRules.safeReply(ok))
    }

    func testThreading() {
        XCTAssertEqual("<root@x>", EmailRules.threadKey("<c@x>", "<b@x>", "<root@x> <b@x>"))
        XCTAssertEqual("<b@x>", EmailRules.threadKey("<c@x>", "<b@x>", nil))
        XCTAssertEqual("<c@x>", EmailRules.threadKey("<C@x>", nil, ""))
        XCTAssertEqual("Re: Hello", EmailRules.replySubject("Hello"))
        XCTAssertEqual("RE: Hello", EmailRules.replySubject("RE: Hello"))
        XCTAssertEqual("<root@x> <b@x> <c@x>", EmailRules.replyReferences("<c@x>", "<b@x>", "<root@x> <b@x>"))
        XCTAssertEqual("<b@x> <c@x>", EmailRules.replyReferences("<c@x>", "<b@x>", nil))
        XCTAssertEqual("<c@x>", EmailRules.replyReferences("<c@x>", nil, nil))
    }

    func testFreeMailDomains() {
        XCTAssertTrue(EmailRules.freeMailDomain("gmail.com"))
        XCTAssertTrue(EmailRules.freeMailDomain("yahoo.co.uk"))
        XCTAssertTrue(EmailRules.freeMailDomain("hotmail.com"))
        XCTAssertFalse(EmailRules.freeMailDomain("chase.com"))
    }
}
