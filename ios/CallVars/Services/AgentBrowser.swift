import Foundation
import WebKit
import UIKit

/// Saved logins (port of Android `LoginVault`): usernames + labels in UserDefaults, passwords only in the Keychain.
/// fill_login types them straight into the page, and only on the login's own site or a subdomain (BrowserIntent.hostMatches).
final class LoginVault {
    private let defaults: UserDefaults
    private let keychain: KeychainStore
    private let key = "agent_browser_logins"

    init(defaults: UserDefaults = .standard, keychain: KeychainStore = .shared) { self.defaults = defaults; self.keychain = keychain }

    var all: [SavedLogin] {
        guard let d = defaults.data(forKey: key), let l = try? JSONDecoder().decode([SavedLogin].self, from: d) else { return [] }
        return l
    }

    func save(domain: String, label: String, username: String, password: String, id: String? = nil) -> SavedLogin {
        var list = all
        let host = BrowserIntent.hostOf(domain)
        let l = SavedLogin(id: id ?? LoginRules.newId(list, host), domain: host, label: label, username: username)
        list.removeAll { $0.id == l.id }
        list.append(l)
        if let d = try? JSONEncoder().encode(list) { defaults.set(d, forKey: key) }
        keychain.set(SecretKey.loginPassword(l.id), password)
        return l
    }

    func delete(_ id: String) {
        let list = all.filter { $0.id != id }
        if let d = try? JSONEncoder().encode(list) { defaults.set(d, forKey: key) }
        keychain.remove(SecretKey.loginPassword(id))
    }

    func password(_ id: String) -> String { keychain.get(SecretKey.loginPassword(id)) }
    func publicList() -> String { LoginRules.publicList(all) }
}

/// 4.4.26 Agent Browser (port of Android `AgentBrowser`): the in-app browser the Browser operator and Coder drive
/// while the user watches. WKWebView with the persistent website data store (sign-ins stick; per-site clear), a
/// Desktop / Mobile user-agent toggle, injected JavaScript that numbers visible interactive elements (sensitive values
/// never leave the page), screenshots for vision models, and the user can tap the page any time.
@MainActor
final class AgentBrowser: NSObject, ObservableObject, WKNavigationDelegate, WKUIDelegate {
    @Published var url: String = ""
    @Published var title: String = ""
    @Published var loading = false
    @Published var desktop: Bool {
        didSet { UserDefaults.standard.set(desktop, forKey: Pref.browserDesktop); webView.customUserAgent = desktop ? Self.desktopUA : nil }
    }

    let webView: WKWebView
    static let desktopUA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15"
    private var loadWaiters: [CheckedContinuation<Void, Never>] = []

    override init() {
        let cfg = WKWebViewConfiguration()
        cfg.websiteDataStore = .default()          // persistent cookies: sign in once per site
        cfg.allowsInlineMediaPlayback = true
        webView = WKWebView(frame: .zero, configuration: cfg)
        desktop = UserDefaults.standard.bool(forKey: Pref.browserDesktop)
        super.init()
        webView.navigationDelegate = self
        webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.customUserAgent = desktop ? Self.desktopUA : nil
    }

    // MARK: Navigation

    func open(_ raw: String) async {
        var s = raw.trimmingCharacters(in: .whitespaces)
        if !s.contains("://") { s = s.contains(".") && !s.contains(" ") ? "https://" + s : "https://duckduckgo.com/?q=" + (s.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? s) }
        guard let u = URL(string: s) else { return }
        webView.load(URLRequest(url: u))
        await waitForLoad()
    }

    func back() async { if webView.canGoBack { webView.goBack(); await waitForLoad() } }
    func reload() { webView.reload() }

    func waitForLoad(timeout: Double = 15) async {
        if !webView.isLoading { try? await Task.sleep(nanoseconds: 400_000_000); return }
        await withTaskGroup(of: Void.self) { g in
            g.addTask { @MainActor in await withCheckedContinuation { c in self.loadWaiters.append(c) } }
            g.addTask { try? await Task.sleep(nanoseconds: UInt64(timeout * 1_000_000_000)) }
            await g.next()
            self.flushWaiters()   // resumes a still-waiting load continuation so the group can finish
            g.cancelAll()
        }
        try? await Task.sleep(nanoseconds: 500_000_000)
    }

    private func flushWaiters() { let w = loadWaiters; loadWaiters.removeAll(); w.forEach { $0.resume() } }

    nonisolated func webView(_ wv: WKWebView, didStartProvisionalNavigation n: WKNavigation!) {
        Task { @MainActor in self.loading = true }
    }
    nonisolated func webView(_ wv: WKWebView, didFinish n: WKNavigation!) {
        Task { @MainActor in self.loading = false; self.url = wv.url?.absoluteString ?? ""; self.title = wv.title ?? ""; self.flushWaiters() }
    }
    nonisolated func webView(_ wv: WKWebView, didFail n: WKNavigation!, withError e: Error) {
        Task { @MainActor in self.loading = false; self.flushWaiters() }
    }
    nonisolated func webView(_ wv: WKWebView, didFailProvisionalNavigation n: WKNavigation!, withError e: Error) {
        Task { @MainActor in self.loading = false; self.flushWaiters() }
    }
    /// target=_blank opens in the same view.
    func webView(_ wv: WKWebView, createWebViewWith c: WKWebViewConfiguration, for a: WKNavigationAction, windowFeatures f: WKWindowFeatures) -> WKWebView? {
        if a.targetFrame == nil { wv.load(a.request) }
        return nil
    }

    /// Clears cookies and storage for one site (and its subdomains).
    func clearSite(_ domain: String) async {
        let d = BrowserIntent.hostOf(domain)
        let store = WKWebsiteDataStore.default()
        let records = await store.dataRecords(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes())
        let mine = records.filter { r in r.displayName == d || r.displayName.hasSuffix("." + d) }
        await store.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), for: mine)
    }

    // MARK: Observation

    struct Observation {
        var title: String, url: String, text: String
        var scrolledPct: Int, fits: Bool
        var elements: [PageElements.Element]
        var fingerprint: String { PageElements.fingerprint(url, elements) }
        func page(textMax: Int = 3000, maxEls: Int = 60) -> String {
            PageElements.page(title, url, scrolledPct, fits, text, textMax, elements, maxEls)
        }
    }

    func observe() async -> Observation {
        let raw = (try? await webView.callAsyncJavaScript(Self.observeJS, arguments: [:], in: nil, contentWorld: .defaultClient)) as? String ?? "{}"
        let j = JSONValue.parse(raw) ?? .object([:])
        var els: [PageElements.Element] = []
        for e in j["els"]?.array ?? [] {
            var el = PageElements.Element(e.optInt("id", 0), e.optString("tag"), e.optString("label"))
                .type(e.optString("type")).href(e.optString("href"))
                .sensitive(e.optBool("sensitive", false)).inView(e.optBool("inView", true)).disabled(e.optBool("disabled", false))
            el = el.value(e.optString("value"))   // JS already blanks sensitive values to "*" when filled
            if e.optBool("checkable", false) { el = el.checked(e.optBool("checked", false)) }
            for o in e["options"]?.array ?? [] { el = el.option(o.string) }
            els.append(el)
        }
        return Observation(title: j.optString("title"), url: j.optString("url"), text: j.optString("text"),
                           scrolledPct: j.optInt("pct", 0), fits: j.optBool("fits", true), elements: els)
    }

    /// The approval-gate view of an element (ApprovalGate.Action fields).
    func describe(_ id: Int, kind: String, intent: String) async -> ApprovalGate.Action {
        let raw = (try? await webView.callAsyncJavaScript(Self.describeJS, arguments: ["id": id], in: nil, contentWorld: .defaultClient)) as? String ?? "{}"
        let j = JSONValue.parse(raw) ?? .object([:])
        return ApprovalGate.Action().kind(kind).intent(intent).tag(j.optString("tag")).type(j.optString("type"))
            .label(j.optString("label")).href(j.optString("href")).url(webView.url?.absoluteString)
            .submit(j.optBool("submit", false))
            .form(j.optString("formAction"), j.optString("formText"), j.optBool("formHasPassword", false), j.optBool("formHasPayment", false))
    }

    /// JPEG screenshot (max 768 px wide) as a data URL for vision models.
    func screenshotDataURL() async -> String? {
        let cfg = WKSnapshotConfiguration()
        cfg.snapshotWidth = NSNumber(value: min(768, Double(webView.bounds.width)))
        guard let img = try? await webView.takeSnapshot(configuration: cfg), let jpg = img.jpegData(compressionQuality: 0.6) else { return nil }
        return "data:image/jpeg;base64," + jpg.base64EncodedString()
    }

    // MARK: Actions (return a short result line for the operator)

    func click(_ id: Int) async -> String { await act(["op": "click", "id": id]) }
    func type(_ id: Int, _ text: String, submit: Bool) async -> String { await act(["op": "type", "id": id, "text": text, "submit": submit]) }
    func select(_ id: Int, _ option: String) async -> String { await act(["op": "select", "id": id, "text": option]) }
    func scroll(_ dir: String) async -> String { await act(["op": "scroll", "text": dir]) }

    /// Types a saved login into the page, only on its own site.
    func fillLogin(_ login: SavedLogin, password: String, userId: Int?, passId: Int?, submit: Bool) async -> String {
        guard BrowserIntent.hostMatches(login.domain, webView.url?.absoluteString) else {
            return "Refused: login \(login.id) is for \(login.domain), and this page is \(BrowserIntent.hostOf(webView.url?.absoluteString))."
        }
        return await act(["op": "fill_login", "user": login.username, "pass": password, "userId": userId ?? -1, "passId": passId ?? -1, "submit": submit])
    }

    private func act(_ args: [String: Any]) async -> String {
        let r = (try? await webView.callAsyncJavaScript(Self.actJS, arguments: args, in: nil, contentWorld: .defaultClient)) as? String
        await waitForLoad(timeout: 8)
        return r ?? "done"
    }

    // MARK: Injected JavaScript (same idea as Android's numbering script)

    static let observeJS = #"""
    const vis = el => { const r = el.getBoundingClientRect(); const s = getComputedStyle(el);
      return r.width > 1 && r.height > 1 && s.visibility !== 'hidden' && s.display !== 'none'; };
    const label = el => (el.getAttribute('aria-label') || el.innerText || el.value && el.type === 'submit' && el.value
      || el.placeholder || el.title || el.name || (el.labels && el.labels[0] && el.labels[0].innerText) || '').trim().slice(0, 200);
    const sens = el => { const t = (el.type || '').toLowerCase(); const n = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.autocomplete || '')).toLowerCase();
      return t === 'password' || /cc-|card|cvc|cvv|ssn|otp|one-time-code|security.?code|pin\b/.test(n); };
    const q = 'a[href],button,input:not([type=hidden]),select,textarea,[role=button],[role=link],[role=checkbox],[role=tab],[contenteditable=true],[onclick]';
    let n = 0; const els = [];
    for (const el of document.querySelectorAll(q)) {
      if (!vis(el) || n >= 150) continue;
      n++; el.setAttribute('data-cv-id', String(n));
      const r = el.getBoundingClientRect();
      const t = (el.type || '').toLowerCase();
      const s = sens(el);
      const checkable = t === 'checkbox' || t === 'radio' || el.getAttribute('role') === 'checkbox';
      const o = { id: n, tag: el.tagName.toLowerCase(), type: t, label: label(el), href: el.getAttribute('href') || '',
        sensitive: s, checkable, checked: !!el.checked || el.getAttribute('aria-checked') === 'true',
        inView: r.bottom > 0 && r.top < innerHeight, disabled: !!el.disabled,
        value: s ? (el.value ? '*' : '') : (el.tagName === 'SELECT' ? (el.options[el.selectedIndex] || {}).text || '' : (checkable ? '' : (el.value || ''))) };
      if (el.tagName === 'SELECT') o.options = Array.from(el.options).map(x => x.text).slice(0, 30);
      els.push(o);
    }
    const h = document.documentElement.scrollHeight, y = scrollY, vh = innerHeight;
    return JSON.stringify({ title: document.title, url: location.href, text: (document.body ? document.body.innerText : '').slice(0, 20000),
      pct: h > vh ? Math.round(100 * y / (h - vh)) : 0, fits: h <= vh + 4, els });
    """#

    static let describeJS = #"""
    const el = document.querySelector('[data-cv-id="' + id + '"]');
    if (!el) return '{}';
    const f = el.form || el.closest('form');
    const t = (el.type || '').toLowerCase();
    const submit = (el.tagName === 'BUTTON' && (t === 'submit' || (!t && !!f))) || (el.tagName === 'INPUT' && t === 'submit');
    const ft = f ? f.innerText.slice(0, 500) : '';
    const pw = f ? !!f.querySelector('input[type=password]') : false;
    const pay = f ? !!f.querySelector('[autocomplete^=cc-],[name*=card i],[name*=cvc i],[name*=cvv i]') : false;
    return JSON.stringify({ tag: el.tagName.toLowerCase(), type: t, label: (el.getAttribute('aria-label') || el.innerText || el.value || '').trim().slice(0, 200),
      href: el.getAttribute('href') || '', submit, formAction: f ? (f.getAttribute('action') || '') : '', formText: ft,
      formHasPassword: pw, formHasPayment: pay });
    """#

    static let actJS = #"""
    const byId = i => document.querySelector('[data-cv-id="' + i + '"]');
    const setVal = (el, v) => { const p = Object.getPrototypeOf(el); const d = Object.getOwnPropertyDescriptor(p, 'value');
      if (d && d.set) d.set.call(el, v); else el.value = v;
      el.dispatchEvent(new Event('input', { bubbles: true })); el.dispatchEvent(new Event('change', { bubbles: true })); };
    const submitOf = el => { const f = el.form || el.closest('form'); if (f) { if (f.requestSubmit) f.requestSubmit(); else f.submit(); return true; }
      el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, bubbles: true })); return false; };
    if (op === 'scroll') { scrollBy(0, (text === 'up' ? -0.8 : 0.8) * innerHeight); return 'scrolled ' + (text || 'down'); }
    if (op === 'fill_login') {
      const u = userId > 0 ? byId(userId) : document.querySelector('input[type=email],input[autocomplete=username],input[name*=user i],input[name*=login i],input[type=text]');
      const p = passId > 0 ? byId(passId) : document.querySelector('input[type=password]');
      if (u && user) setVal(u, user);
      if (p) setVal(p, pass);
      if (submit && (p || u)) submitOf(p || u);
      return (u ? 'username filled' : 'no username field') + ', ' + (p ? 'password filled' : 'no password field') + (submit ? ', submitted' : '');
    }
    const el = byId(id);
    if (!el) return 'No element ' + id + ' on the page now; read_page again.';
    el.scrollIntoView({ block: 'center' });
    if (op === 'click') { el.focus(); el.click(); return 'clicked ' + id; }
    if (op === 'type') { el.focus(); if (el.isContentEditable) el.innerText = text; else setVal(el, text); if (submit) submitOf(el); return 'typed into ' + id + (submit ? ' and submitted' : ''); }
    if (op === 'select') { const o = Array.from(el.options || []).find(x => x.text.trim().toLowerCase() === String(text).trim().toLowerCase() || x.value === text);
      if (!o) return 'No option ' + text; el.value = o.value; el.dispatchEvent(new Event('change', { bubbles: true })); return 'selected ' + o.text; }
    return 'unknown op';
    """#
}
