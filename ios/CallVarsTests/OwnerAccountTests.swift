import XCTest
#if canImport(CallVarsCore)
@testable import CallVarsCore
#else
@testable import CallVars
#endif

/// Port of Android OwnerAccountTest (10 tests).
final class OwnerAccountTests: XCTestCase {
    private let none: [String] = []

    func testMainIs045AndKnownListsItFirst() {
        XCTAssertEqual("snjackson045@gmail.com", OwnerAccount.primary)
        XCTAssertEqual("snjackson044@gmail.com", OwnerAccount.previous)
        XCTAssertEqual(["snjackson045@gmail.com", "snjackson044@gmail.com"], OwnerAccount.known)
        XCTAssertTrue(OwnerAccount.isKnown(" SNJackson044@Gmail.com "))
        XCTAssertFalse(OwnerAccount.isKnown("callvars517@gmail.com"))
    }

    func testPickerDefaultsTo045WhenAdding() {
        XCTAssertEqual("snjackson045@gmail.com", OwnerAccount.pickerDefault(nil, none))
        XCTAssertEqual("snjackson045@gmail.com", OwnerAccount.pickerDefault("", ["snjackson044@gmail.com"]))
    }

    func testPickerNoPreselectWhen045AlreadyLinked() {
        XCTAssertNil(OwnerAccount.pickerDefault(nil, ["SNJACKSON045@gmail.com"]))
    }

    func testPickerReSignInKeepsThatAccount() {
        XCTAssertEqual("snjackson044@gmail.com", OwnerAccount.pickerDefault("snjackson044@gmail.com", ["snjackson045@gmail.com"]))
    }

    func testMigratesUnlinked044() {
        XCTAssertEqual("snjackson045@gmail.com", OwnerAccount.migratedDefault("snjackson044@gmail.com", none, false))
        XCTAssertEqual("snjackson045@gmail.com", OwnerAccount.migratedDefault(" SNJackson044@gmail.com ", ["other@gmail.com"], false))
    }

    func testKeeps044WhenLinkedWithGoogle() {
        XCTAssertNil(OwnerAccount.migratedDefault("snjackson044@gmail.com", ["snjackson044@gmail.com"], false))
    }

    func testKeeps044WhenItHasItsOwnPassword() {
        XCTAssertNil(OwnerAccount.migratedDefault("snjackson044@gmail.com", none, true))
    }

    func testLeavesOtherSettingsAlone() {
        XCTAssertNil(OwnerAccount.migratedDefault("", none, false))
        XCTAssertNil(OwnerAccount.migratedDefault(nil, none, false))
        XCTAssertNil(OwnerAccount.migratedDefault("snjackson045@gmail.com", none, false))
        XCTAssertNil(OwnerAccount.migratedDefault("callvars517@gmail.com", none, false))
    }

    func testOrderedPutsMainFirstThenOlderThenRest() {
        XCTAssertEqual(["snjackson045@gmail.com", "snjackson044@gmail.com", "saul@yahoo.com"],
                       OwnerAccount.ordered(["saul@yahoo.com", "SNJackson044@gmail.com", "snjackson045@gmail.com", "saul@yahoo.com"]))
        XCTAssertTrue(OwnerAccount.ordered(nil).isEmpty)
    }

    func testPromptNames045AsMain() {
        let p = OwnerAccount.promptLine()
        XCTAssertLessThan(p.jIndexOf("snjackson045@gmail.com"), p.jIndexOf("snjackson044@gmail.com"))
        XCTAssertTrue(p.contains("main snjackson045@gmail.com"))
    }

    /// iOS: Google sign-in sends the picker default as login_hint.
    func testGoogleAuthorizeURLHints045() {
        let url = GoogleOAuth.authorizeURL(clientId: "123-abc.apps.googleusercontent.com", codeChallenge: "ch", state: "st",
                                           loginHint: OwnerAccount.pickerDefault(nil, []))!.absoluteString
        XCTAssertTrue(url.contains("login_hint=snjackson045@gmail.com"))
        XCTAssertTrue(url.contains("redirect_uri=com.googleusercontent.apps.123-abc:/oauthredirect"))
        XCTAssertTrue(url.contains("code_challenge_method=S256"))
        XCTAssertEqual(.code("C1"), GoogleOAuth.parseCallback(URL(string: "com.googleusercontent.apps.123-abc:/oauthredirect?code=C1&state=st")!, expectedState: "st"))
        XCTAssertEqual(.error("state mismatch"), GoogleOAuth.parseCallback(URL(string: "x:/r?code=C1&state=bad")!, expectedState: "st"))
    }
}
