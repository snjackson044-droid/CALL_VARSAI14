import XCTest
#if canImport(CallVarsCore)
@testable import CallVarsCore
#else
@testable import CallVars
#endif

/// Port of Android EmailProvidersTest (3) and EmailSetupTest (4).
final class EmailProvidersTests: XCTestCase {
    func testDetectsProvidersFromDomain() {
        let P = EmailProviders.self
        XCTAssertEqual(P.gmail, P.providerFor("snjackson045@gmail.com"))
        XCTAssertEqual(P.gmail, P.providerFor("Someone@GoogleMail.com"))
        XCTAssertEqual(P.outlook, P.providerFor("snjackson025@hotmail.com"))
        XCTAssertEqual(P.outlook, P.providerFor("a@outlook.com"))
        XCTAssertEqual(P.outlook, P.providerFor("a@live.com"))
        XCTAssertEqual(P.outlook, P.providerFor("a@msn.com"))
        XCTAssertEqual(P.outlook, P.providerFor("a@hotmail.co.uk"))
        XCTAssertEqual(P.yahoo, P.providerFor("a@yahoo.com"))
        XCTAssertEqual(P.yahoo, P.providerFor("a@ymail.com"))
        XCTAssertEqual(P.yahoo, P.providerFor("a@yahoo.co.uk"))
        XCTAssertEqual(P.aol, P.providerFor("a@aol.com"))
        XCTAssertEqual(P.aol, P.providerFor("a@aim.com"))
        XCTAssertEqual(P.icloud, P.providerFor("a@icloud.com"))
        XCTAssertEqual(P.icloud, P.providerFor("a@me.com"))
        XCTAssertEqual(P.zoho, P.providerFor("a@zohomail.com"))
        XCTAssertEqual(P.other, P.providerFor("saul@example.org"))
        XCTAssertEqual(P.other, P.providerFor("not-an-email"))
        XCTAssertEqual(P.other, P.providerFor(nil))
    }

    func testServersPerProvider() {
        let g = EmailProviders.detect("x@gmail.com")
        XCTAssertEqual("imap.gmail.com", g.imapHost); XCTAssertEqual(993, g.imapPort)
        XCTAssertEqual("smtp.gmail.com", g.smtpHost); XCTAssertEqual(587, g.smtpPort); XCTAssertFalse(g.smtpSsl)
        let o = EmailProviders.detect("x@hotmail.com")
        XCTAssertEqual("outlook.office365.com", o.imapHost); XCTAssertEqual("smtp-mail.outlook.com", o.smtpHost); XCTAssertEqual(587, o.smtpPort)
        let y = EmailProviders.detect("x@yahoo.com")
        XCTAssertEqual("imap.mail.yahoo.com", y.imapHost); XCTAssertEqual("smtp.mail.yahoo.com", y.smtpHost); XCTAssertEqual(465, y.smtpPort); XCTAssertTrue(y.smtpSsl)
        XCTAssertTrue(y.appPasswordUrl.hasPrefix("https://login.yahoo.com/"))
        let a = EmailProviders.detect("x@aol.com")
        XCTAssertEqual("imap.aol.com", a.imapHost); XCTAssertEqual("smtp.aol.com", a.smtpHost); XCTAssertEqual(465, a.smtpPort)
        XCTAssertTrue(a.appPasswordUrl.hasPrefix("https://login.aol.com/"))
        let i = EmailProviders.detect("x@icloud.com")
        XCTAssertEqual("imap.mail.me.com", i.imapHost); XCTAssertEqual("smtp.mail.me.com", i.smtpHost)
        let z = EmailProviders.detect("x@zoho.com")
        XCTAssertEqual("imap.zoho.com", z.imapHost); XCTAssertEqual("smtp.zoho.com", z.smtpHost)
        let other = EmailProviders.detect("saul@mybiz.net")
        XCTAssertEqual("imap.mybiz.net", other.imapHost); XCTAssertEqual("smtp.mybiz.net", other.smtpHost)
        XCTAssertEqual(993, other.imapPort); XCTAssertEqual(587, other.smtpPort)
    }

    func testPasswordMessagesAreHuman() {
        XCTAssertTrue(EmailProviders.passwordRejected(EmailProviders.yahoo, "x@yahoo.com").hasPrefix("Yahoo needs an app password, not your normal password"))
        XCTAssertTrue(EmailProviders.passwordRejected(EmailProviders.aol, "x@aol.com").hasPrefix("AOL needs an app password"))
        XCTAssertTrue(EmailProviders.passwordRejected(EmailProviders.outlook, "x@hotmail.com").contains("Sign in with Microsoft"))
    }

    // MARK: EmailSetupTest
    private func google(_ e: String) -> EmailSetup.Entry { EmailSetup.Entry(e, EmailProviders.gmail, EmailAuth.google, false, false) }
    private func pass(_ e: String, _ saved: Bool) -> EmailSetup.Entry { EmailSetup.Entry(e, nil, EmailAuth.password, saved, false) }

    func testGoogleOnlyAccountCountsAsSetUp() {
        let list = [google("snjackson045@gmail.com")]
        XCTAssertEqual(EmailSetup.connected, EmailSetup.state(list[0], false))
        XCTAssertTrue(EmailSetup.anyConnected(list, false))
        XCTAssertEqual(0, EmailSetup.first(list, "", false))
        XCTAssertEqual(0, EmailSetup.first(list, "SNJackson045@gmail.com", false))
        XCTAssertTrue(EmailSetup.summary(list, false).contains("snjackson045@gmail.com (Gmail, Google sign-in): connected"))
        XCTAssertFalse(EmailSetup.summary(list, false).contains("password"))
    }

    func testAppPasswordCountsOnlyWhenSaved() {
        XCTAssertTrue(EmailSetup.isConnected(pass("a@yahoo.com", true), false))
        XCTAssertFalse(EmailSetup.isConnected(pass("a@yahoo.com", false), false))
        XCTAssertTrue(EmailSetup.blocked(pass("a@gmail.com", false), false).contains("Sign in with Google"))
    }

    func testDefaultIsFirstWorkingAccount() {
        let list = [pass("a@yahoo.com", false), pass("b@hotmail.com", true), google("c@gmail.com"), pass("d@aol.com", true)]
        XCTAssertEqual([2, 3], EmailSetup.candidates(list, "", false))
        XCTAssertEqual(3, EmailSetup.first(list, "d@aol.com", false))
        XCTAssertEqual(-1, EmailSetup.first(list, "a@yahoo.com", false))
        XCTAssertTrue(EmailSetup.unavailable(list, "nobody@x.com", false).contains("c@gmail.com"))
    }

    func testNotSetUpMessages() {
        XCTAssertEqual("Email isn't set up. Open Settings > Email accounts and tap Sign in with Google (Gmail) or add an app password for other providers.",
                       EmailSetup.unavailable([], "", false))
        let hot = EmailSetup.unavailable([EmailSetup.Entry("x@hotmail.com", nil, EmailAuth.microsoft, false, true)], "", false)
        XCTAssertTrue(hot.contains("Hotmail") && hot.contains("isn't supported yet"))
        XCTAssertEqual(EmailSetup.unsupported, EmailSetup.state(pass("x@outlook.com", true), false))
        XCTAssertTrue(EmailProviders.passwordRejected(EmailProviders.gmail, "x@gmail.com").contains("Tap Sign in with Google in Settings > Email accounts"))
    }

    /// iOS: account list put/replace keeps id, like Android EmailAccounts.put.
    func testAccountPutReplacesSameAddress() {
        let a = EmailAccount.create("Snjackson045@gmail.com", auth: EmailAuth.google)
        XCTAssertEqual("snjackson045@gmail.com", a.email)
        XCTAssertEqual("imap.gmail.com", a.imapHost)
        var b = EmailAccount.create("snjackson045@gmail.com", auth: EmailAuth.password)
        b.status = "x"
        let list = EmailAccount.put(b, into: [a])
        XCTAssertEqual(1, list.count)
        XCTAssertEqual(a.id, list[0].id)
        XCTAssertEqual(EmailAuth.password, list[0].auth)
        XCTAssertEqual([], EmailAccount.googleLinked(list))
    }
}
