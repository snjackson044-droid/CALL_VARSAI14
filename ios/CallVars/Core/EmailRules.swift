import Foundation

/// 4.4.22 (ported 1:1 from Android `EmailRules.java`): who CallVars may answer by email. Real people only; never
/// no-reply senders, newsletters, marketing or bulk mail, OTP / verification codes, bank or payment alerts, or Saul's
/// own mail. If a person asks about money, codes, addresses or passwords the reply is only "Saul will get back to you
/// on that." Headers are passed as a lowercase-key map.
enum EmailRules {
    static let saulLater = "Saul will get back to you on that."

    /// Free mail domains: a person writing from one of these is a person, not a company's alert system.
    private static let freeMail = Rx(
        "(?i)^(gmail\\.com|googlemail\\.com|outlook\\.[a-z.]+|hotmail\\.[a-z.]+|live\\.[a-z.]+|msn\\.com|yahoo\\.[a-z.]+|ymail\\.com|"
            + "rocketmail\\.com|aol\\.[a-z.]+|aim\\.com|icloud\\.com|me\\.com|mac\\.com|proton\\.me|protonmail\\.com|zoho\\.com|"
            + "zohomail\\.com|gmx\\.[a-z.]+|mail\\.com|comcast\\.net|att\\.net|sbcglobal\\.net|verizon\\.net|charter\\.net|cox\\.net)$")
    /// Sender names that mean a machine or a mailing.
    private static let machineLocal = Rx(
        "(?i)(no-?reply|do-?not-?reply|donotreply|mailer-daemon|postmaster|bounce|newsletter|^news$|^news[.-]|marketing|promo|"
            + "offers?$|deals?$|^info$|^hello$|^team$|notifications?|^notify|^alerts?$|^alert[.-]|updates?$|^billing|receipts?$|"
            + "^orders?$|^shipping|^support$|^digest|automated|^system$|^admin$|^accounts?$|^security$|^verify|^verification)")
    static let otp = Rx(
        "(?i)(\\botp\\b|one[- ]time (code|pass|password|pin)|verification code|verify your|security code|passcode|login code|"
            + "log-in code|sign[- ]in code|auth(entication)? code|\\b2fa\\b|two[- ]factor|confirmation code|your code is|code is \\d|"
            + "\\bcode:?\\s*\\d{4,}|\\d{3}[- ]?\\d{3} is your|reset your password|password reset)")
    static let money = Rx(
        "(?i)(\\bbank\\b|banking|payment|\\bpaid\\b|transaction|debit|credit card|card ending|account balance|balance:|"
            + "deposit|withdraw|transfer(red)?\\b|zelle|venmo|cash ?app|paypal|\\bwire\\b|invoice|billing|\\bcharged\\b|refund|statement)")
    /// The other person asks for money, a code, an address or a password: Saul answers that himself.
    static let asksSensitivePattern = Rx(
        "(?i)(send (me )?(some )?(money|cash|\\$)|lend me|loan me|wire (me|the)|pay (me|for|the)|how much (do|does|is|are|would|will)|"
            + "\\$\\s?\\d|money|payment|invoice|gift ?card|bitcoin|crypto|bank (account|details|info)|\\b(otp|pin|passcode|password|"
            + "verification code|security code|the code|ssn|social security)\\b|card number|account number|routing number|"
            + "(your|ur|his|saul'?s) (home |mailing |street )?address|where (do|does) (you|u|he|saul) live|send (me )?(your|ur) (location|address))")
    /// Things an AI reply must never contain: a code-like number (years are fine), an email address, a street address, a password.
    private static let replyLeak = Rx(
        "(?i)(\\b(?!(?:19|20)\\d\\d\\b)\\d{4,}\\b|[\\w.+-]+@[\\w-]+\\.[\\w.]+|\\b\\d{1,5}\\s+\\w+(\\s\\w+)?\\s(st|street|ave|avenue|rd|road|dr|drive|ln|lane|blvd|ct|court|way)\\b|password|passcode)")
    private static let bulkMailer = Rx(".*(mailchimp|sendgrid|constant contact|hubspot|klaviyo|marketo|campaign).*")

    static func lower(_ s: String?) -> String { (s ?? "").jTrim.jLower }

    static func freeMailDomain(_ domain: String?) -> Bool {
        guard let d = domain else { return false }
        return freeMail.matches(d.jTrim)
    }

    /// Why this email must not get an answer (or an announcement), or nil when it's from a real person.
    /// headers: lowercase header name -> first value. own: every address CallVars watches for Saul.
    static func skipReason(_ from: String?, _ headers: [String: String], _ subject: String?, _ bodyStart: String?, _ own: [String]) -> String? {
        let f = lower(from)
        if f.isEmpty || !f.contains("@") { return "no sender address" }
        for o in own where f == lower(o) { return "Saul's own mail" }
        let replyTo = lower(headers["reply-to"])
        for o in own where !replyTo.isEmpty && replyTo.contains(lower(o)) { return "Saul's own mail" }
        let at = f.jIndexOf("@")
        let local = f.jSub(0, at), domain = f.jSub(at + 1)
        if machineLocal.find(local) { return "no-reply / automatic sender" }
        let auto = lower(headers["auto-submitted"])
        if !auto.isEmpty && auto != "no" { return "automatic mail" }
        let prec = lower(headers["precedence"])
        if prec.contains("bulk") || prec.contains("list") || prec.contains("junk") { return "bulk mail" }
        if headers["list-unsubscribe"] != nil || headers["list-id"] != nil { return "newsletter / mailing list" }
        if headers["x-autoreply"] != nil || headers["x-autorespond"] != nil { return "automatic reply" }
        if lower(headers["return-path"]).filter({ !$0.isWhitespace }) == "<>" { return "bounce" }
        if headers["feedback-id"] != nil || headers["x-campaign"] != nil || headers["x-mailchimp-campaign"] != nil
            || bulkMailer.matches(lower(headers["x-mailer"])) {
            return "marketing mail"
        }
        let text = (subject ?? "") + "\n" + (bodyStart ?? "")
        if otp.find(text) { return "verification / security code" }
        let company = !freeMailDomain(domain)
        if company && money.find(text) { return "bank or payment alert" }
        if company && lower(text).contains("unsubscribe") { return "marketing mail" }
        return nil
    }

    /// True when the person asks about money, codes, addresses or passwords: answer only `saulLater`.
    static func asksSensitive(_ text: String?) -> Bool {
        guard let t = text else { return false }
        return asksSensitivePattern.find(t)
    }

    /// The thread an email belongs to: the first id in References, else In-Reply-To, else its own Message-ID.
    static func threadKey(_ messageId: String?, _ inReplyTo: String?, _ references: String?) -> String {
        let r = (references ?? "").jTrim
        if !r.isEmpty {
            let lt = r.jIndexOf("<")
            let gt = r.jIndexOf(">", from: max(lt, 0))
            if lt >= 0 && gt > lt { return r.jSub(lt, gt + 1).jLower }
            return String(r.split(whereSeparator: { $0.isWhitespace }).first ?? "").jLower
        }
        let i = (inReplyTo ?? "").jTrim
        if !i.isEmpty { return i.jLower }
        return (messageId ?? "").jTrim.jLower
    }

    /// "Re: " once.
    static func replySubject(_ subject: String?) -> String {
        let s = (subject ?? "").jTrim
        return s.jLower.hasPrefix("re:") ? s : "Re: " + s
    }

    /// References for the reply: their References (or In-Reply-To) plus their Message-ID.
    static func replyReferences(_ messageId: String?, _ inReplyTo: String?, _ references: String?) -> String? {
        let refs = (references ?? "").jTrim, irt = (inReplyTo ?? "").jTrim
        let base = !refs.isEmpty ? refs : (!irt.isEmpty ? irt : "")
        let mid = (messageId ?? "").jTrim
        if mid.isEmpty { return base.isEmpty ? nil : base }
        return base.isEmpty ? mid : base + " " + mid
    }

    /// The AI's reply made safe (secrets already scrubbed by the caller): anything leak-shaped becomes `saulLater`.
    static func safeReply(_ reply: String?) -> String {
        var r = (reply ?? "").jTrim
        if r.isEmpty || r.contains("[removed]") || replyLeak.find(r) { return saulLater }
        if r.count > 2500 { r = r.jSub(0, 2500).jTrim + "\u{2026}" }
        return r
    }
}
