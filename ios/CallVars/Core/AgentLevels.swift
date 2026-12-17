import Foundation

/// 4.4.17 Agent levels (rule router ported 1:1 from Android `AgentLevels.rules` + the `AiClient` topic helpers it uses).
/// Every turn is routed to Quick (1), Main (2), Specialist (3) or Deep think (4). The optional tiny-model router that
/// Android asks when the rules aren't sure is in `AIChatService.route` (app layer, needs the network).
enum AgentLevels {
    static let quick = 1, main = 2, specialist = 3, deep = 4
    static let defaultMainModel = "gpt-4o"
    static let routerModel = "gpt-4.1-nano", quickModelBalanced = "gpt-4o-mini", reviewModel = "gpt-4o-mini"
    static let upSignal = "[[UP]]", toolsSignal = "[[TOOLS]]"
    static let prefMode = "agent_levels_mode", prefCap = "agent_levels_cap", prefMainModel = "agent_main_model"

    struct Route: Equatable {
        var level = main
        var domain = ""
        var why = ""
        var sure = true
        var byModel = false
        var wanted = main
        var label: String { "L\(level) \(AgentLevels.name(level))" + (domain.isEmpty ? "" : " (\(AgentLevels.specialistName(domain)))") }
    }

    static func name(_ level: Int) -> String {
        switch level {
        case quick: return "Quick"
        case specialist: return "Specialist"
        case deep: return "Deep think"
        default: return "Main"
        }
    }

    static func specialistName(_ domain: String) -> String {
        if domain == BrowserIntent.browser { return "Browser operator" }
        if domain == BrowserIntent.coder { return "Coder" }
        return domain
    }

    /// The highest level used ("auto" = Deep; "cap" = the saved cap).
    static func maxLevel(mode: String, cap: Int) -> Int { mode == "cap" ? max(quick, min(deep, cap)) : deep }

    static let browserRelayTools = "browser_task_status,browser_task_control,browser_task_reply"
    static let coreTools = "remember,forget,share_link,web_search,app_help,whats_new,app_diagnostics," + browserRelayTools

    /// Domains with their trigger words and the tools their specialist gets (names matched by prefix). iOS keeps the
    /// same table so a specialist's tool filter is identical; tools iOS doesn't have are simply absent from the registry.
    static let domains: [(id: String, rx: Rx, tools: String)] = [
        (BrowserIntent.browser, Rx("(?i)\\b(agent browser|browser operator|browser agent)\\b"),
         "browser_task,saved_logins,open_page,read_page," + browserRelayTools),
        (BrowserIntent.coder, Rx("(?i)\\b(coder specialist|github web editor)\\b"),
         "browser_task,saved_logins,github,self_code,read_file,list_files,show_code," + browserRelayTools),
        ("messages", Rx("(?i)\\b(text|texts|texting|message|messages|msg|dm|dms|chat|chats|whats ?app|telegram|slack|textnow|meetme|"
            + "zoom chat|reply to|send (it|this|that) to|share (it|this|that))\\b"),
         "send_to_app,open_app,list_apps,share_link,tell_app,store_messages,store_reply"),
        ("calls", Rx("(?i)\\b(call|calls|calling|phone call|speaker ?phone|bluetooth|headset|earpiece|voice lock|wake word|"
            + "always listening|default assistant|conversation tracker|listen in)\\b"),
         "bluetooth_audio,start_mode,voice_lock,always_listening,set_default_assistant,conversation_tracker"),
        ("email", Rx("(?i)\\b(e-?mails?|inbox|gmail|auto-?reply|calendar|meetings?|appointments?|schedule|events?)\\b"),
         "list_emails,send_email,email_inboxes,list_calendar_events,create_calendar_event"),
        ("live", Rx("(?i)\\b(live ?stream(ing)?|go live|going live|stream|streaming|tiktok live|youtube live|twitch|rtmp|"
            + "studio|post (a |the )?video|upload (a |the )?video|make (a |the )?(video|song|music video))\\b"),
         "live_studio,post_video,studio_,make_video,make_song,make_music_video,send_to_app"),
        ("car", Rx("(?i)\\b(car|truck|engine|obd|obd2|obd-ii|check engine|trouble codes?|dtc|rpm|coolant|mileage|machines?|"
            + "modbus|plc|hmi|ssh|remote machine|server)\\b"),
         "machine,list_remote_machines,remote_run,fix_it"),
        ("lookup", Rx("(?i)\\b(look up|lookup|search|google|find (me|out)|weather|forecast|news|price of|how much is|"
            + "directions|near me|nearby|where am i|open (the )?(page|site|link)|website|read (this|that) page|investigate)\\b"),
         "web_search,get_weather,where_am_i,read_page,open_page,browser_,investigate,ask_ai"),
        ("code", Rx("(?i)\\b(git|github|repo|repos|commit|branch|pull request|code|script|html|javascript|file|files|"
            + "your (own )?code|self code)\\b"),
         "github,self_code,show_code,write_file,read_file,list_files,delete_file,run_javascript,preview_html,propose_self_change"),
        ("vision", Rx("(?i)\\b(camera|cameras|look at|what do you see|see this|glasses|wyze|ring|screen|picture|photo|draw|image)\\b"),
         "look_around,look_at_camera,look_at_screen,show_camera,watch_camera,stop_camera_watch,list_cameras,glasses_,"
            + "show_wyze_cameras,wyze_latest_event,open_ring,open_wyze_app,create_image,show_image"),
        ("store", Rx("(?i)\\b(store|shop|shopify|orders?|products?|inventory|customers?|listing|margin)\\b"), "store_"),
    ]

    private static let smallTalk = Rx("(?i)^\\s*(hi|hey|hello|yo|sup|wassup|what'?s up|wsg|wyd|"
        + "good (morning|afternoon|evening|night)|gm|gn|thanks?|thank you|thx|ty|appreciate (it|you)|ok|okay|k|kk|bet|cool|"
        + "nice|great|perfect|awesome|word|facts|fr|for real|true|lol|lmao|haha+|ha|yes|yeah|yep|yup|ya|nah|no|nope|sure|"
        + "alright|aight|ard|got it|gotcha|say less|i see|oh|ohh|ah|hmm+|mm+|right|exactly|same|bye|goodbye|later|peace|"
        + "see (you|ya)|night|how are you|how you doing|how'?s it going|how u doin|you good|u good|what'?s good|"
        + "i'?m good|good|fine|not bad|never ?mind|nvm|my bad|sorry|you'?re welcome|no problem|np)"
        + "([\\s,.!?]+(bro|fam|man|dude|g|bruh|call ?vars|thanks|thank you|lol|fr|tho|though|then|too|again|and you|wbu|hbu))*[\\s,.!?]*$")
    private static let simpleFact = Rx("(?i)^\\s*(what'?s|what is|who is|who was|who'?s|when is|when was|"
        + "where is|how many|how much does|how old|how tall|how far|what does .{1,30} mean|define|spell|tell me a joke|"
        + "say something|what'?s \\d)")
    private static let highStakes = Rx("(?i)\\b(send (me |him |her |them )?(some )?(money|cash|\\$\\d*)|"
        + "pay (me|him|her|them|you|u|for|my|the|a|bills?)|payment|wire transfer|zelle|venmo|cash ?app|paypal|bank|routing number|account number|card number|credit card|debit card|"
        + "bitcoin|crypto|gift ?card|loan|lend|invest|password|passcode|pin|otp|verification code|security code|2fa|"
        + "ssn|social security|home address|your address|my address|where (do|does) (you|u|he|saul) live|send .{0,12}location|"
        + "sign (the |a )?(contract|lease)|legal|lawyer|diagnos\\w*|medication|dosage|overdose|emergency)\\b")
    private static let multiStep = Rx("(?i)\\b(and then|after that|first .{2,60} then|step by step|"
        + "plan (out|my|a|the)|make a plan|figure out|help me (decide|figure|plan|choose)|should i|which (one|is better)|"
        + "pros and cons|compare|versus|vs\\.?|walk me through|troubleshoot|why (isn'?t|won'?t|doesn'?t)|not working)\\b")
    private static let followUp = Rx("(?i)^\\s*(do it|do that|go ahead|send it|send that|yes (do it|send it|go ahead|please)|"
        + "yeah (do it|send it|go ahead)|ok (do it|send it)|that one|the (first|second|last) one|same (thing|again)|again|"
        + "and (him|her|them|that|this|it)|what about (him|her|them|that|this|it|tomorrow|today)|and (tomorrow|today|tonight)|"
        + "try again|one more)\\b")

    // AiClient helpers (same patterns as Android).
    static let searchy = Rx("(?i)\\b(latest|newest|recent|recently|"
        + "news|headlines?|today|tonight|yesterday|this (week|month|year)|current(ly)?|right now|as of|update[sd]?|new research|"
        + "research|stud(y|ies)|paper|preprint|breakthrough|discovered|announced|released?|launch(ed)?|20[2-3][0-9]|"
        + "who won|score|price of|stock|election|weather forecast|"
        + "weather|forecast|temperature|rain(ing)?|snow(ing)?|prices?|cost(s)? (now|today)|how much is|exchange rate|crypto|"
        + "bitcoin|stocks?|stock market|scores?|standings|game (last night|tonight)|"
        + "breaking|trending|this weekend|open now|new (study|paper|model))\\b")
    static let toolTopicRx = Rx("(?i)\\b(git|github|gh|repos?|"
        + "repository|repositories|commits?|committed|push(ed|ing)?|pull requests?|PRs?|branch(es)?|merge[ds]?|issues?|"
        + "my code|source code|e-?mails?|inbox|auto-?reply|calendar|meetings?|my (account|files?|workspace)|"
        + "call ?vars|this app|your (version|tools|features|code)|what('?s| is) new|what can you do|upgraded?|changelog|"
        + "remind(er)?|timer|alarm|draw|picture|image|camera|screen|live ?stream|go live|my store|send|post)\\b")
    private static let toolish = Rx("(?i)\\b(look|see|seeing|watch|camera|"
        + "photo|picture|image|draw|show|where am i|where are we|location|nearby|near me|directions|map|address|weather|"
        + "forecast|file|files|folder|code|script|html|javascript|remember|forget|note|save|solve|calculate|equation|"
        + "diagnos\\w*|search|look up|google|find|link|open|play|text|message|call|share|upload|download|translate this|"
        + "read (this|that|it)|what('?s| is) (this|that) (on|in))\\b")
    private static let addressStart = Rx("(?i)^\\s*((hey|hi|hello|ok|okay|yo|so)[ ,]+)?(call ?vars?|cal ?vars?|call ?bars|col ?vars)\\b[\\s,.!?:;-]*")
    private static let addressEnd = Rx("(?i)[\\s,]+(call ?vars?|cal ?vars?|call ?bars|col ?vars)\\s*([.!?]*)\\s*$")
    private static let nameWords = Rx("(?i)\\b(call ?vars?|cal ?vars?|call ?bars|col ?vars)\\b")
    private static let spaces = Rx("\\s+")

    static func unaddressed(_ text: String?) -> String {
        guard let text = text else { return "" }
        let t = addressStart.replaceFirst(text.jTrim, with: "")
        return addressEnd.replaceFirst(t, with: "$2").jTrim
    }

    static func toolTopic(_ text: String?) -> Bool { text.map { toolTopicRx.find($0) } ?? false }

    static func needsSearch(_ text: String?) -> Bool {
        guard let t = text else { return false }
        return t.jTrim.count > 8 && searchy.find(t)
    }

    static func simpleSpoken(_ text: String?) -> Bool {
        guard text != nil else { return false }
        let t = unaddressed(text)
        if t.isEmpty || t.count > 220 { return false }
        if t.jWordCount > 35 { return false }
        return !toolTopic(t) && !needsSearch(t) && !toolish.find(t)
    }

    /// The specialist domain the words point at, or "".
    static func domainOf(_ text: String?) -> String {
        guard let text = text, !text.jTrim.isEmpty else { return "" }
        let web = BrowserIntent.domain(text)
        if !web.isEmpty { return web }
        for d in domains where d.rx.find(text) { return d.id }
        return ""
    }

    /// Free, instant rule hints. sure=false when only a model could tell. prev = the user's previous message.
    static func rules(_ text: String?, _ prev: String?) -> Route {
        var r = Route()
        let raw = text ?? ""
        let t = nameWords.replaceAll(unaddressed(raw).replacingOccurrences(of: "[speech recognition unsure]", with: ""), with: "").jTrim
        let words = t.isEmpty ? 0 : t.jWordCount
        let garbled = raw.contains("[speech recognition unsure]")
        if t.isEmpty { r.level = quick; r.why = "empty"; return r }
        if highStakes.find(t) { r.level = deep; r.domain = domainOf(t); r.why = "high-stakes"; return r }
        if smallTalk.matches(t) && !garbled { r.level = quick; r.why = "small talk"; return r }
        let dom = domainOf(t)
        if dom == BrowserIntent.browser || dom == BrowserIntent.coder {
            let multiWeb = BrowserIntent.multiStep(t) || words > 80
            r.level = multiWeb ? deep : specialist
            r.domain = dom
            r.why = multiWeb ? "multi-step website task" : "website task"
            return r
        }
        if followUp.find(t) && words <= 8 {
            let pd = domainOf(prev)
            if !pd.isEmpty { r.level = specialist; r.domain = pd; r.why = "follow-up"; return r }
            if highStakes.find(prev ?? "") { r.level = deep; r.why = "follow-up, high-stakes"; return r }
        }
        // Java split("\\?") drops trailing empty parts.
        var parts = t.components(separatedBy: "?")
        while let last = parts.last, last.isEmpty { parts.removeLast() }
        let questionParts = parts.count
        let multi = multiStep.find(t) || questionParts > 2 || words > 80
        if !dom.isEmpty || toolTopic(t) || needsSearch(t) {
            r.level = multi ? deep : specialist
            r.domain = dom.isEmpty ? (needsSearch(t) ? "lookup" : "") : dom
            r.why = multi ? "multi-step task" : "task"
            r.sure = !multi
            return r
        }
        if multi { r.level = deep; r.why = "multi-step"; r.sure = false; return r }
        if !simpleSpoken(t) { r.level = specialist; r.why = "may need a tool"; r.sure = false; return r }
        if words <= 12 && simpleFact.find(t) && !garbled { r.level = quick; r.why = "simple fact"; r.sure = false; return r }
        r.level = main
        r.why = garbled ? "unclear speech" : "conversation"
        return r
    }

    /// Tool-name prefixes for a domain's specialist, or nil for an unknown domain.
    static func toolsFor(_ domain: String) -> [String]? {
        guard let d = domains.first(where: { $0.id == domain }) else { return nil }
        return (d.tools + "," + coreTools).split(separator: ",").map(String.init)
    }

    /// The specialist's tool names from the full list (nil domain or unknown = every tool).
    static func filterTools(_ all: [String], _ domain: String?) -> [String] {
        guard let d = domain, let keep = toolsFor(d) else { return all }
        return all.filter { name in keep.contains { name.hasPrefix($0) } }
    }
}
