import Foundation

/// 4.4.26 Agent Browser approval gate (ported 1:1 from Android `ApprovalGate.java`). Before the Browser operator or the
/// Coder specialist does anything that commits something on a website (a sign-in submit, a form or application submit,
/// a payment or checkout, sending a message / email / post, a GitHub commit / push / merge / pull request, deleting an
/// account or changing account settings), the app shows an approval card and waits for Approve or Deny. The decision
/// combines the intent the AI declares with heuristics on the element.
enum ApprovalGate {

    enum Category: String, CaseIterable {
        case allowed, signIn, submit, payment, send, code, account

        var title: String {
            switch self {
            case .allowed: return ""
            case .signIn: return "Sign in"
            case .submit: return "Submit"
            case .payment: return "Payment"
            case .send: return "Send"
            case .code: return "Code change"
            case .account: return "Account change"
            }
        }

        var verb: String {
            switch self {
            case .allowed: return ""
            case .signIn: return "submit a sign-in"
            case .submit: return "submit a form or application"
            case .payment: return "pay or check out"
            case .send: return "send or post something"
            case .code: return "commit, push, merge or open a pull request"
            case .account: return "delete an account or change account settings"
            }
        }

        var rank: Int {
            switch self {
            case .payment: return 6
            case .code: return 5
            case .account: return 4
            case .signIn: return 3
            case .send: return 2
            case .submit: return 1
            case .allowed: return 0
            }
        }
    }

    /// What the agent is about to do, as the page describes the element. Every field may be empty.
    struct Action {
        /// click, type_submit, select, fill_login, upload.
        var kind = "click"
        /// The intent the AI declared (sign_in, submit, pay, send, commit, delete_account, navigate, ...).
        var intent = ""
        var tag = "", type = "", label = "", href = "", url = ""
        /// The element submits its form (a submit button, or Enter in a form field).
        var submit = false
        var formAction = "", formText = ""
        var formHasPassword = false, formHasPayment = false

        init() {}

        func kind(_ k: String?) -> Action { var a = self; a.kind = k ?? ""; return a }
        func intent(_ i: String?) -> Action { var a = self; a.intent = i ?? ""; return a }
        func label(_ l: String?) -> Action { var a = self; a.label = l ?? ""; return a }
        func tag(_ t: String?) -> Action { var a = self; a.tag = t ?? ""; return a }
        func type(_ t: String?) -> Action { var a = self; a.type = t ?? ""; return a }
        func href(_ h: String?) -> Action { var a = self; a.href = h ?? ""; return a }
        func url(_ u: String?) -> Action { var a = self; a.url = u ?? ""; return a }
        func submit(_ s: Bool) -> Action { var a = self; a.submit = s; return a }
        func form(_ action: String?, _ text: String?, _ password: Bool, _ payment: Bool) -> Action {
            var a = self
            a.formAction = action ?? ""
            a.formText = text ?? ""
            a.formHasPassword = password
            a.formHasPayment = payment
            return a
        }
    }

    struct Decision: CustomStringConvertible {
        let needed: Bool
        let category: Category
        let reason: String
        init(_ c: Category, _ reason: String) { category = c; needed = c != .allowed; self.reason = reason }
        var description: String { needed ? "\(category.title) (\(reason))" : "no approval needed" }
    }

    // MARK: Word lists (same patterns as Android)

    static let pay = Rx("(?i)\\b(pay|pay now|payment|checkout|check out|place (your |my )?order|order now|"
        + "complete (order|purchase|payment)|confirm (order|purchase|payment)|purchase|buy|buy now|donate|add card|save card|"
        + "start (free )?trial|subscribe|upgrade|book now|reserve|rent now|bid|transfer|withdraw|send money|wire)\\b")
    static let code = Rx("(?i)\\b(commit|commit changes|commit new file|push|force push|merge|"
        + "merge pull request|squash and merge|rebase and merge|confirm merge|create pull request|open pull request|"
        + "propose (changes|file change|new file)|create branch|delete branch|delete (this )?repository|archive (this )?repository|"
        + "transfer (this )?repository|create release|publish release|tag release)\\b")
    static let account = Rx("(?i)\\b(delete (my |your |this )?account|close (my |your )?account|"
        + "deactivate|delete profile|remove account|change password|update password|change (e-?mail|username|phone)|"
        + "update (e-?mail|username|phone)|disable two.?factor|turn off two.?factor|remove (two.?factor|2fa)|revoke|"
        + "save (changes|settings|profile)|update (settings|profile)|reset (password|account))\\b")
    static let signIn = Rx("(?i)\\b(sign ?in|log ?in|login|log on|sign on|verify|continue|next|submit)\\b")
    static let send = Rx("(?i)\\b(send|send message|send email|post|publish|tweet|reply|comment|"
        + "share now|share post|submit (comment|review|message)|message now|invite)\\b")
    static let submitWords = Rx("(?i)\\b(submit|apply|apply now|submit application|send application|finish|"
        + "confirm|register|sign ?up|create (my |an |your )?account|join now|agree and continue|accept and continue|i agree|"
        + "complete|enroll|request)\\b")
    static let searchy = Rx("(?i)\\b(search|find|filter|go|look ?up|sort)\\b")
    static let gitHost = Rx("(?i)(^|\\.)(github\\.com|gitlab\\.com|bitbucket\\.org)$")
    static let settingsURL = Rx("(?i)/(settings|account|preferences|profile|security)(/|$|\\?)")
    private static let payLink = Rx("(?i)\\b(pay now|place (your )?order|buy now|complete (order|purchase)|checkout)\\b")
    private static let saveWords = Rx("(?i)\\b(save|update|apply|delete|remove)\\b")
    private static let signInLabel = Rx("(?i)\\b(sign ?in|log ?in|login)\\b")
    private static let applicationWords = Rx("(?i)\\b(applica|resume|cover letter)")

    private static let intentPay = Rx(".*_(pay|payment|checkout|check_out|purchase|buy|order|place_order|donate|subscribe|book|reserve|transfer|send_money|tip)_.*")
    private static let intentCode = Rx(".*_(commit|push|merge|pull_request|pr|open_pr|create_pr|release|delete_branch|delete_repo|delete_repository)_.*")
    private static let intentAccount = Rx(".*_(delete_account|close_account|deactivate|settings|change_settings|change_password|account_change|change_email|account|security)_.*")
    private static let intentSignIn = Rx(".*_(sign_in|signin|log_in|login|authenticate)_.*")
    private static let intentSend = Rx(".*_(send|post|message|email|publish|tweet|reply|comment|share|send_message|send_email)_.*")
    private static let intentSubmit = Rx(".*_(submit|apply|application|register|sign_up|signup|confirm|enroll)_.*")

    // MARK: Declared intent

    /// The category the AI's declared intent names, or `.allowed` for navigation / reading / typing.
    static func fromIntent(_ intent: String?) -> Category {
        let i = (intent ?? "").jLower.replacingOccurrences(of: "-", with: "_").replacingOccurrences(of: " ", with: "_").jTrim
        if i.isEmpty { return .allowed }
        let t = "_" + i + "_"
        if intentPay.matches(t) { return .payment }
        if intentCode.matches(t) { return .code }
        if intentAccount.matches(t) { return .account }
        if intentSignIn.matches(t) { return .signIn }
        if intentSend.matches(t) { return .send }
        if intentSubmit.matches(t) { return .submit }
        return .allowed
    }

    static func host(_ url: String?) -> String {
        var u = (url ?? "").jTrim.jLower
        let s = u.jIndexOf("://")
        if s >= 0 { u = u.jSub(s + 3) }
        var e = 0
        let chars = Array(u)
        while e < chars.count && !"/?#".contains(chars[e]) { e += 1 }
        u = u.jSub(0, e)
        let at = u.jLastIndexOf("@")
        if at >= 0 { u = u.jSub(at + 1) }
        let colon = u.jIndexOf(":")
        return colon >= 0 ? u.jSub(0, colon) : u
    }

    /// A link that only navigates (a real href, not "#" or javascript:).
    private static func plainLink(_ a: Action) -> Bool {
        if a.tag.jLower != "a" || a.submit { return false }
        let h = a.href.jTrim.jLower
        return !h.isEmpty && !h.hasPrefix("javascript:") && !h.hasSuffix("#") && h != "#"
    }

    // MARK: The decision

    static func classify(_ a: Action?) -> Decision {
        guard let a = a else { return Decision(.allowed, "") }
        let declared = fromIntent(a.intent)
        let seen = heuristic(a)
        // The stronger of the two (declared intent can only add a gate, never remove one the page shows).
        if declared.rank > seen.category.rank { return Decision(declared, "declared intent " + a.intent.jTrim) }
        return seen
    }

    static func heuristic(_ a: Action) -> Decision {
        let none = Decision(.allowed, "")
        let kind = a.kind.jLower
        let label = a.label
        let h = host(a.url)
        if kind == "fill_login" {
            if a.submit { return Decision(.signIn, "sign-in form submit") }
            return none // filling alone commits nothing
        }
        if kind == "select" || kind == "upload" { return none }
        let typing = kind == "type_submit"
        if plainLink(a) {
            // Following a link commits nothing by itself; only unmistakable money buttons styled as links count.
            if pay.find(label) && label.jWordCount <= 4 && !label.jLower.contains("pricing") {
                if payLink.find(label) { return Decision(.payment, "button text \"\(label.jTrim)\"") }
            }
            return none
        }
        // For a submit, the form's own words count too (a generic "Continue" on a card form is a payment).
        let text = label + (a.submit ? " " + a.formAction : "")
        let formWords = a.submit ? a.formText : ""
        if typing && !a.submit { return none }
        // A search box submit is not a commitment.
        if typing && searchy.find(label + " " + a.formAction) && !a.formHasPassword && !a.formHasPayment { return none }
        if !typing && searchy.find(label) && label.jWordCount <= 2 && !a.submit { return none }

        if pay.find(text) { return Decision(.payment, "button text \"\(clip(label))\"") }
        if a.submit && a.formHasPayment { return Decision(.payment, "form has payment fields") }
        if code.find(text) && (gitHost.find(h) || label.jTrim.jLower != "push") {
            return Decision(.code, "button text \"\(clip(label))\"")
        }
        if account.find(text) { return Decision(.account, "button text \"\(clip(label))\"") }
        if a.submit && settingsURL.find(a.url) && saveWords.find(label) {
            return Decision(.account, "settings page submit")
        }
        if a.formHasPassword && (a.submit || signIn.find(label)) { return Decision(.signIn, "form has a password field") }
        if signInLabel.find(label) && (a.submit || a.tag.jLower == "button" || a.type.jLower == "submit") {
            return Decision(.signIn, "button text \"\(clip(label))\"")
        }
        if send.find(text) { return Decision(.send, "button text \"\(clip(label))\"") }
        if submitWords.find(text) && (a.submit || a.tag.jLower != "a") {
            return Decision(.submit, "button text \"\(clip(label))\"")
        }
        if a.submit {
            if submitWords.find(formWords) || applicationWords.find(formWords) {
                return Decision(.submit, "form submit")
            }
            // A plain submit of a form that isn't a search: still a commitment.
            if !searchy.find(formWords + " " + label) { return Decision(.submit, "form submit") }
        }
        return none
    }

    private static func clip(_ s: String) -> String {
        let t = s.jTrim
        return t.count > 60 ? t.jSub(0, 57) + "..." : t
    }

    // MARK: Approvals relayed through Main

    private static let yes = Rx("(?i)^\\s*(approve|approved|i approve|yes|yeah|yep|yup|ya|ok|okay|sure|"
        + "go ahead|do it|confirm|confirmed|send it|submit it|pay it|post it|commit it|merge it|bet|allow|allow it|yes please)"
        + "([\\s,.!]+(go ahead|do it|please|approve|approved|call ?vars|bro|thanks|send it|submit it|it))*[\\s,.!]*$")
    private static let no = Rx("(?i)^\\s*(deny|denied|no|nope|nah|don'?t|do not|stop|cancel|never ?mind|hold on|wait|"
        + "don'?t do (it|that)|no don'?t)\\b.*$")
    private static let name = Rx("(?i)(^\\s*((hey|hi|ok|okay|yo|so)[ ,]+)?(call ?vars?|cal ?vars?|call ?bars|col ?vars)\\b[\\s,.!?:;-]*"
        + "|[\\s,]+(call ?vars?|cal ?vars?|call ?bars|col ?vars)\\s*[.!?]*\\s*$)")

    /// The words without "Hey CallVars," in front or ", CallVars" at the end.
    private static func bare(_ said: String) -> String { name.replaceAll(said.jTrim, with: " ").jTrim }

    /// The user's own words approve the pending card (used when Main relays an approval, so the AI can't approve alone).
    static func userSaidYes(_ said: String?) -> Bool {
        guard let said = said else { return false }
        let t = bare(said)
        return !t.isEmpty && yes.matches(t) && !no.matches(t)
    }

    static func userSaidNo(_ said: String?) -> Bool {
        guard let said = said else { return false }
        let t = bare(said)
        return !t.isEmpty && no.matches(t)
    }
}
