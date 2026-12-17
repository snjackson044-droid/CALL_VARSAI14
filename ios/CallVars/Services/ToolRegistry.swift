import Foundation

/// The things the AI can do on iOS (port of Android `Tools` + feature tools that iOS allows). Names, descriptions and
/// arguments match Android so prompts, Agent-levels tool filters and the AI's habits carry over.
@MainActor
final class ToolRegistry {
    unowned let app: AppModel

    init(app: AppModel) { self.app = app }

    func specs() -> [ToolSpec] {
        [
            ToolSpec(name: "web_search", description: "Search the web (Brave + Google combined when both keys are set; DuckDuckGo otherwise). "
                + "Use for anything current: news, prices, scores, research, schedules.",
                     parameters: ["type": "object", "properties": [
                        "query": ["type": "string"], "count": ["type": "number", "description": "1-15, default 8"],
                        "freshness": ["type": "string", "description": "day, week, month, year"], "site": ["type": "string"],
                        "type": ["type": "string", "description": "web or images"], "sort": ["type": "string", "description": "relevance or date"],
                        "country": ["type": "string"], "language": ["type": "string"]], "required": ["query"]]),
            .strings("read_page", "Read a web page's text.", [("url", "The address")], required: ["url"]),
            .strings("open_page", "Open a page in the Agent Browser for the user to see.", [("url", "The address")], required: ["url"]),
            .strings("get_weather", "Current weather and today's forecast for a place.", [("place", "City or place name")], required: ["place"]),
            GitHubService.spec,
            .strings("whats_new", "What changed in this app (you) by version, from the bundled changelog.", [("version", "A version, or empty for the newest")]),
            .strings("remember", "Remember a fact about the user for later.", [("fact", "The fact")], required: ["fact"]),
            .strings("forget", "Forget remembered facts containing these words.", [("what", "Words to match")], required: ["what"]),
            .strings("email_inboxes", "Which email accounts are set up and connected.", []),
            .strings("list_emails", "List recent emails from a connected inbox.", [("account", "Address, or empty for the first connected"),
                                                                                    ("query", "Gmail search, e.g. is:unread")]),
            .strings("send_email", "Send an email. Say exactly what you'll send (to, subject, body) and get a yes first; the app also asks.",
                     [("account", "From address, or empty"), ("to", "Recipient"), ("subject", "Subject"), ("body", "Body")], required: ["to", "subject", "body"]),
            ToolSpec(name: "browser_task", description: "Start a website task in the Agent Browser (sign in, fill out a form, apply, order, edit on GitHub). "
                + "Runs in the background; the user approves every commit-type step.",
                     parameters: ["type": "object", "properties": [
                        "task": ["type": "string"], "start_url": ["type": "string"], "login_id": ["type": "string"],
                        "specialist": ["type": "string", "description": "browser or coder"]], "required": ["task"]]),
            .strings("browser_task_status", "Status of the current website task.", []),
            .strings("browser_task_control", "Control the website task.", [("action", "pause, resume, take_over, hand_back, stop, show")], required: ["action"]),
            .strings("browser_task_reply", "Relay the user's answer to an approval card or question. Approvals only count when the user's own latest words were a yes.",
                     [("answer", "The answer text for a question")]),
            .strings("saved_logins", "List saved logins (ids, sites, masked usernames; never passwords).", []),
            .strings("app_diagnostics", "Version, AI service and setup status of this app.", []),
        ]
    }

    func run(_ name: String, args a: JSONValue, userText: String) async -> String {
        switch name {
        case "web_search":
            let o = SearchOptions.of(a.optString("freshness"), a.optString("site"), a.optString("type"), a.optString("sort"),
                                     a.optString("country"), a.optString("language"))
            let q = a.optString("query")
            let r = await WebSearchService().search(q, options: o, count: a.optInt("count", 8))
            return WebSearchService.format(r, query: q, options: o)
        case "read_page":
            return await PageReader.read(a.optString("url"))
        case "open_page":
            app.selectedTab = .browser
            await app.agentBrowser.open(a.optString("url"))
            return "Opened \(app.agentBrowser.url) in the Agent Browser."
        case "get_weather":
            return await Weather.now(a.optString("place"))
        case "github":
            return await GitHubService(token: app.keychain.get(SecretKey.github)).run(a)
        case "whats_new":
            return app.whatsNew.text(currentVersion: AppInfo.version, version: a.optString("version"), max: 3)
        case "remember":
            return app.memory.remember(a.optString("fact"))
        case "forget":
            return app.memory.forget(a.optString("what"))
        case "email_inboxes":
            return app.emailStore.summary()
        case "list_emails":
            return await listEmails(a)
        case "send_email":
            return await sendEmail(a)
        case "browser_task":
            app.selectedTab = .browser
            return app.browserOperator.start(task: a.optString("task"), startURL: a.optString("start_url"), loginId: a.optString("login_id"),
                                             specialist: a.optString("specialist", BrowserIntent.domain(userText).isEmpty ? BrowserIntent.browser : BrowserIntent.domain(userText)),
                                             maxLevel: app.maxLevel)
        case "browser_task_status":
            return app.browserOperator.statusText()
        case "browser_task_control":
            return app.browserOperator.control(a.optString("action"))
        case "browser_task_reply":
            return app.browserOperator.relay(userWords: userText, answerText: a.optString("answer"))
        case "saved_logins":
            return app.loginVault.publicList()
        case "app_diagnostics":
            return "CallVars \(AppInfo.version) (\(AppInfo.build)) for iOS. AI: \(AppInfo.currentAIConfig().label). "
                + "Email: \(app.emailStore.summary()). Wake word: \(app.wakeListener.active ? "listening (app open)" : "off")."
        default:
            return "The tool \(name) isn't available on iPhone."
        }
    }

    private func transport(for wanted: String) -> (MailTransport?, String) {
        let store = app.emailStore
        let accounts = store.all
        let i = EmailSetup.first(store.entries, wanted, false)
        let pick: EmailAccount? = i >= 0 ? accounts[i] : accounts.first(where: { store.usable($0) && (wanted.isEmpty || $0.email == wanted.lowercased()) })
        guard let acct = pick else { return (nil, EmailSetup.unavailable(store.entries, wanted, false)) }
        if acct.auth == EmailAuth.google {
            let tp = GoogleTokenProvider(account: acct)
            return (GmailTransport(email: acct.email, accessToken: { try await tp.accessToken() }), acct.email)
        }
        return (UnsupportedIMAPTransport(email: acct.email), acct.email)
    }

    private func listEmails(_ a: JSONValue) async -> String {
        let (t, info) = transport(for: a.optString("account"))
        guard let tr = t else { return info }
        do {
            let own = app.emailStore.all.map { $0.email } + OwnerAccount.known
            let msgs = try await tr.list(max: 15, query: a.optString("query"))
            if msgs.isEmpty { return "No emails in \(info) for that." }
            return "Emails in \(info):\n" + msgs.map { m in
                let skip = EmailRules.skipReason(EmailService.address(m.from), m.headers, m.subject, m.snippet, own)
                return "- \(m.from) | \(m.subject) | \(m.date)\(skip.map { " [\($0)]" } ?? "")\n  \(m.snippet)"
            }.joined(separator: "\n")
        } catch { return error.localizedDescription }
    }

    private func sendEmail(_ a: JSONValue) async -> String {
        let (t, info) = transport(for: a.optString("account"))
        guard let tr = t else { return info }
        let to = a.optString("to"), subject = a.optString("subject"), body = a.optString("body")
        let ok = await app.confirm(title: "Send this email?", message: "From \(info)\nTo \(to)\nSubject: \(subject)\n\n\(body)", action: "Send")
        guard ok else { return "The user didn't approve sending it." }
        do { return try await tr.send(to: to, subject: subject, body: body, inReplyTo: nil) } catch { return error.localizedDescription }
    }
}

enum EmailService {
    /// "Jane Doe <jane@x.com>" -> "jane@x.com".
    static func address(_ from: String) -> String {
        if let m = Rx("<([^>]+)>").firstMatch(from), let a = m.group(1) { return a.lowercased() }
        return from.trimmingCharacters(in: .whitespaces).lowercased()
    }
}

/// Weather from Open-Meteo (free, no key): geocode the place, then current conditions and today's range.
enum Weather {
    static func now(_ place: String) async -> String {
        let p = place.isEmpty ? "Flint, Michigan" : place
        guard let gq = p.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
              let gu = URL(string: "https://geocoding-api.open-meteo.com/v1/search?count=1&name=\(gq)") else { return "Bad place name." }
        do {
            let (gd, _) = try await URLSession.shared.data(from: gu)
            guard let g = JSONValue.parse(gd)?["results"]?[0], let lat = g["latitude"]?.number, let lon = g["longitude"]?.number else {
                return "I couldn't find \(p)."
            }
            let wu = URL(string: "https://api.open-meteo.com/v1/forecast?latitude=\(lat)&longitude=\(lon)&current=temperature_2m,apparent_temperature,"
                + "weather_code,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&temperature_unit=fahrenheit"
                + "&wind_speed_unit=mph&timezone=auto&forecast_days=1")!
            let (wd, _) = try await URLSession.shared.data(from: wu)
            guard let w = JSONValue.parse(wd) else { return "The weather service didn't answer." }
            let c = w["current"], d = w["daily"]
            return "Weather in \(g.optString("name")), \(g.optString("admin1")) (Open-Meteo, as of \(c?.optString("time") ?? "now") local): "
                + "\(c?.optString("temperature_2m") ?? "?")°F, feels like \(c?.optString("apparent_temperature") ?? "?")°F, "
                + "wind \(c?.optString("wind_speed_10m") ?? "?") mph, code \(c?.optString("weather_code") ?? "?"). "
                + "Today \(d?["temperature_2m_min"]?[0]?.number.map { String(Int($0)) } ?? "?")-\(d?["temperature_2m_max"]?[0]?.number.map { String(Int($0)) } ?? "?")°F, "
                + "rain chance \(d?["precipitation_probability_max"]?[0]?.number.map { String(Int($0)) } ?? "?")%."
        } catch { return "Weather failed: \(error.localizedDescription)" }
    }
}
