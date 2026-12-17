import Foundation

/// 4.4.26 Agent Browser routing and planning helpers (ported 1:1 from Android `BrowserIntent.java`).
/// - `domain()`: does a message ask him to go and DO something on a website? That's the Browser operator specialist;
///   a GitHub web task goes to the Coder specialist.
/// - Deep think splits: planner lines "STEP browser: ..." / "STEP coder: ..." become hand-offs.
/// - `hostMatches()`: a saved login is only ever filled on its own site (or a subdomain of it).
/// - `supportsImages()`: whether the operator's model can look at a screenshot of the page.
enum BrowserIntent {
    static let browser = "browser", coder = "coder"

    private static let tlds = "com|org|net|io|gov|edu|co|us|uk|ca|app|dev|ai|me|info|biz|tv|xyz|ly|gg|so|to"
    private static let siteNames = "(github|gitlab|linkedin|indeed|glassdoor|ziprecruiter|amazon|ebay|etsy|walmart|target|"
        + "best ?buy|facebook|instagram|twitter|x\\.com|tiktok|youtube|reddit|craigslist|zillow|airbnb|expedia|doordash|"
        + "uber ?eats|grubhub|instacart|shopify|paypal|chase|wells fargo|bank of america|capital one|irs|dmv|usps|ups|fedex|"
        + "google docs|google drive|gmail|outlook|yahoo|soundcloud|spotify|netflix|hulu|canva|notion|trello|asana|wordpress|"
        + "squarespace|wix|godaddy|namecheap|cloudflare|vercel|netlify|heroku|replit|kaggle|coursera|udemy|south university)"
    /// Words that mean "do something there", not just "look".
    private static let act = "(sign (me )?(in|up|on)|log ?(me )?(in|on)|login|fill (out|in)|apply|submit|order|buy|purchase|book|"
        + "reserve|check ?out|pay|post|upload|download|register|sign ?up|create (an? |my )?(account|repo|repository|post|listing|issue|branch)|"
        + "edit|change|update|cancel|unsubscribe|delete|add (it |this |that )?to (my |the )?cart|add to cart|send|message|reply|"
        + "comment|schedule|renew|claim|redeem|track|enroll|set up|setup|configure|commit|merge|open (a |the )?(pr|pull request)|"
        + "make (a |the )?(pr|pull request)|fork|star|follow|subscribe|list|sell|request|file (a |an )?(claim|report|complaint|issue)|"
        + "do (it|that|this|the|my)|handle|finish|complete)"

    private static let goDo = Rx("(?i)\\b(go|head|hop|get|jump|navigate|browse) (on ?to|onto|over to|to|on|into)\\s+"
        + "(the )?(\\S+\\.(" + tlds + ")\\b|" + siteNames + "|(their|the|my|his|her|that|this) "
        + "(web ?site|site|page|portal)|[\\w'-]+(\\s[\\w'-]+)? (web ?site|site|portal|dot com))")
    private static let onSite = Rx("(?i)\\b(on|at|in|through|via|from|using) (the |my |their |his |her )?"
        + "(\\S+\\.(" + tlds + ")\\b|" + siteNames + "( (web ?site|site|account|page|app))?\\b|"
        + "(web ?site|site|portal|browser|agent browser|web page|webpage))")
    private static let actWord = Rx("(?i)\\b" + act + "\\b")
    private static let signInTo = Rx("(?i)\\b(sign|log) ?(me )?(in|into|on) (to |on )?(my |the |his |her )?"
        + "(\\S+\\.(" + tlds + ")\\b|" + siteNames + "|[\\w'-]+ (account|portal|web ?site|site))")
    private static let fillForm = Rx("(?i)\\b(fill (out|in)|complete|submit) (the |an |a |my |this |that |his |her )?"
        + "(online )?(form|application|survey|questionnaire|sign ?up|registration|checkout)\\b")
    private static let explicit = Rx("(?i)\\b(agent browser|browser agent|browser operator|use (the |your )?browser"
        + "( to)?|operate (the |that |this )?(web ?site|site|browser)|do it (yourself )?(on|in) the (browser|web ?site|site)|"
        + "drive the browser|take (over|control of) the browser|computer[- ]use)\\b")
    private static let applyOnline = Rx("(?i)\\bapply (for|to) .{2,60}\\b(online|on (the )?(web ?site|site|\\S+\\.(" + tlds + ")|" + siteNames + "))\\b")
    private static let url = Rx("(?i)\\b(https?://\\S+|(www\\.)?[a-z0-9-]+\\.(" + tlds + ")(/\\S*)?)\\b")
    /// Only reading or looking things up: the lookup specialist, not the operator.
    private static let lookOnly = Rx("(?i)^\\s*(what|who|when|where|why|how|is|are|does|do you know|tell me|"
        + "search( the web)?( for)?|look up|google|find (me )?(info|information|out)|read|summari[sz]e|check (the )?(news|weather|price))\\b")
    /// Things the phone's own apps do better (post a video to TikTok, text or DM someone).
    private static let appFirst = Rx("(?i)\\b(post|upload|share) (this |that |the |a |my |his |her )?(new )?"
        + "(video|clip|reel|story|song|photo|picture|pic)\\b|\\b(text|texts|texting|dm|msg|facetime|call|phone)\\b|\\bmessage (him|her|them|my|\\w+ on)\\b")
    private static let webWords = Rx("(?i)\\b(web ?site|web page|webpage|browser|portal|online)\\b")
    private static let github = Rx("(?i)\\b(github|github\\.com|git hub)\\b")
    private static let githubWeb = Rx("(?i)\\b(github\\.com|on (the )?github( web ?site| site| website| web)?|in (the )?github"
        + "( web ?site| site| web)?|github (web ?site|site|website|web ui|web editor|in the browser)|go (on ?to|to) github|"
        + "(in|with|using) the browser)\\b")
    private static let codeAct = Rx("(?i)\\b(edit|change|update|fix|rename|delete|add|create|write) (a |the |my |this |that )?"
        + "(file|readme|code|line|function|workflow|config)|\\b(commit|push|merge|fork|open (a |the )?(pr|pull request)|make (a |the )?"
        + "(pr|pull request)|create (a |the )?(pr|pull request|branch|repo|repository|release|issue)|pull request|review (the |a )?pr)\\b")
    private static let andThen = Rx("(?is).*\\b(and|then|to)\\b.{3,}")

    /// The website-task specialist a message points at: "coder", "browser" or "".
    static func domain(_ text: String?) -> String {
        guard let text = text else { return "" }
        let t = text.jTrim
        if t.isEmpty { return "" }
        let isBrowser = isBrowserTask(t)
        if github.find(t) && codeAct.find(t) && (isBrowser || githubWeb.find(t)) { return coder }
        return isBrowser ? browser : ""
    }

    /// "Go to X and do Y", "sign in to my X account", "fill out the application on X", "use the browser to ...".
    static func isBrowserTask(_ text: String?) -> Bool {
        guard let text = text else { return false }
        let t = text.jTrim
        if t.isEmpty { return false }
        if explicit.find(t) { return true }
        if signInTo.find(t) { return true }
        if appFirst.find(t) && !url.find(t) && !webWords.find(t) { return false }
        if fillForm.find(t) { return true }
        if applyOnline.find(t) { return true }
        let hasAct = actWord.find(t)
        if goDo.find(t) && (hasAct || andThen.matches(t)) {
            // "go to example.com" alone is just opening a page; "go to X and/to <something>" is a task.
            if let m = goDo.firstMatch(t), t.jSub(m.endOffset).jTrim.count >= 4 { return true }
        }
        if hasAct && onSite.find(t) && !lookOnly.find(t) { return true }
        if hasAct && url.find(t) && !lookOnly.find(t) { return true }
        return false
    }

    private static let multi = Rx("(?i)\\b(and then|then|after that|once (you'?re|you are|i'?m) (in|signed in|logged in)|"
        + "first .{2,60} then|step by step|next)\\b")

    /// A website task with several parts (sign in, then fill the application): Deep think plans and splits it.
    static func multiStep(_ text: String?) -> Bool {
        if !isBrowserTask(text) && domain(text).isEmpty { return false }
        let t = (text ?? "").jTrim
        if multi.find(t) { return true }
        var seen = Set<String>()
        for m in actWord.allMatches(t) {
            seen.insert(spaces.replaceAll(m.text.jLower, with: " "))
        }
        return seen.count >= 3
    }
    private static let spaces = Rx("\\s+")

    // MARK: Deep think hand-offs

    struct Step: Equatable, CustomStringConvertible {
        let specialist: String, task: String
        var description: String { specialist + ": " + task }
    }

    static let maxSteps = 6
    private static let stepLine = Rx("(?im)^\\s*(?:[-*\u{2022}]\\s*)?(?:\\d+[.)]\\s*)?(?:step\\s*\\d*\\s*[:.)-]?\\s*)?"
        + "\\[?(browser(?: operator)?|coder|operator)\\]?\\s*[:\\-\u{2013}\u{2014}]\\s*(.+?)\\s*$")

    /// "STEP browser: sign in to indeed.com" lines from the Deep think plan or browser_task's steps (max 6).
    static func parseSteps(_ text: String?) -> [Step] {
        guard let text = text else { return [] }
        var out: [Step] = []
        for m in stepLine.allMatches(text) {
            if out.count >= maxSteps { break }
            let who = (m.group(1) ?? "").jLower.hasPrefix("coder") ? coder : browser
            let task = (m.group(2) ?? "").jTrim
            if task.count >= 3 { out.append(Step(specialist: who, task: task)) }
        }
        return out
    }

    private static let signThen = Rx("(?is)^(.*?\\b(?:sign|log) ?(?:me )?(?:in|into|on)\\b.*?)"
        + "(?:,\\s*|\\s+)(?:and then|then|and|after that,?|once (?:you'?re|you are) (?:in|signed in|logged in),?)\\s+(.{4,})$")

    /// Without a plan: "sign in to X and Y" becomes two hand-offs (sign in, then the rest), else one.
    static func defaultSplit(_ task: String?, _ specialist: String?) -> [Step] {
        let who = specialist == coder ? coder : browser
        let t = (task ?? "").jTrim
        if t.isEmpty { return [] }
        if let m = signThen.firstMatch(t), let first = m.group(1), let rest = m.group(2) {
            return [Step(specialist: browser, task: first.jTrim + " (stop once signed in)"), Step(specialist: who, task: rest.jTrim)]
        }
        return [Step(specialist: who, task: t)]
    }

    // MARK: Saved logins only on their own site

    static func hostOf(_ urlOrDomain: String?) -> String { PageElements.approvalHost(urlOrDomain) }

    /// The page's host is the login's domain or a subdomain of it (never github.com.evil.io).
    static func hostMatches(_ loginDomain: String?, _ pageUrl: String?) -> Bool {
        let d = hostOf(loginDomain), h = hostOf(pageUrl)
        if d.isEmpty || h.isEmpty { return false }
        return h == d || h.hasSuffix("." + d)
    }

    // MARK: Vision

    private static let oSeries = Rx("o[134](-.*)?")

    /// Whether a chat model can take a screenshot (images) as input.
    static func supportsImages(_ model: String?) -> Bool {
        let m = (model ?? "").jLower.jTrim
        if m.isEmpty { return false }
        if m.contains("gpt-3.5") || m.contains("text-") || m.contains("instruct") || m.contains("embedding") || m.contains("whisper")
            || m.contains("tts") || m == "o1-mini" || m == "o3-mini" || m.contains("gemma") { return false }
        return m.contains("gpt-4o") || m.contains("gpt-4.1") || m.contains("gpt-4-turbo") || m.contains("gpt-5") || oSeries.matches(m)
            || m.contains("gemini") || m.contains("claude") || m.contains("llava") || m.contains("vision") || m.contains("pixtral")
            || m.contains("grok-2-vision") || m.contains("qwen-vl") || m.contains("qwen2.5-vl")
    }
}
