import Foundation
import WebKit
import AVFoundation

/// 4.4.25 Realistic (Simli) face (port of Android `SimliFace`). A WKWebView runs the same `simli_face.html` (Simli Compose
/// peer-to-peer over WebRTC, which WKWebView supports on iOS 14.3+). The session token is made natively with the API
/// key (sent only in the x-simli-api-key header to api.simli.ai; never given to the page). Android's `CVSimli` JavaScript
/// bridge becomes a WKScriptMessageHandler named "cvsimli". All connect / retry / fallback rules are FaceMode's.
///
/// Lip-sync audio: Android streams the TTS PCM into the page (cvAudio). AVSpeechSynthesizer only exposes audio through
/// `write(_:toBufferCallback:)`; TODO(simli-audio): render each spoken line with `write`, resample with FaceMode.to16k
/// and call `feed(pcm16k:)`. Until then the Simli face runs with handleSilence (idle motion) and the layered face's
/// mouth follows the voice.
@MainActor
final class SimliFaceController: NSObject, ObservableObject, WKScriptMessageHandler {
    @Published private(set) var state = FaceMode.sOff
    @Published private(set) var error = ""
    let webView: WKWebView
    private var failedAt: Int64 = 0
    private var retryAfter: Int64 = FaceMode.retryAfterMs
    private var startedAt: Int64 = 0

    override init() {
        let cfg = WKWebViewConfiguration()
        cfg.allowsInlineMediaPlayback = true
        cfg.mediaTypesRequiringUserActionForPlayback = []
        let shim = WKUserScript(source: "window.CVSimli = { onEvent: function (t, d) { window.webkit.messageHandlers.cvsimli.postMessage({type: t, detail: d}); } };",
                                injectionTime: .atDocumentStart, forMainFrameOnly: true)
        cfg.userContentController.addUserScript(shim)
        webView = WKWebView(frame: .zero, configuration: cfg)
        webView.isOpaque = false
        webView.backgroundColor = .black
        super.init()
        cfg.userContentController.add(self, name: "cvsimli")
        if let url = Bundle.main.url(forResource: "simli_face", withExtension: "html") {
            webView.loadFileURL(url, allowingReadAccessTo: url.deletingLastPathComponent())
        }
    }

    private var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    func update(wanted: Bool, key: String, faceId: String, hologram: Bool) {
        if state == FaceMode.sConnecting && FaceMode.timedOut(state, startedAt, now) { fail("timed out", status: 0) }
        if !wanted {
            if state == FaceMode.sLive || state == FaceMode.sConnecting { stop() }
            return
        }
        guard FaceMode.shouldConnect(wanted, state, now, failedAt, retryAfter) else { return }
        state = FaceMode.sConnecting
        startedAt = now
        Task { await connect(key: key, faceId: faceId, hologram: hologram) }
    }

    private func connect(key: String, faceId: String, hologram: Bool) async {
        do {
            var req = URLRequest(url: URL(string: "https://api.simli.ai/compose/token")!, timeoutInterval: 15)
            req.httpMethod = "POST"
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.setValue(key, forHTTPHeaderField: "x-simli-api-key")
            req.httpBody = Data(FaceMode.tokenBody(faceId, nil, 600, 120).utf8)
            let (d, r) = try await URLSession.shared.data(for: req)
            let code = (r as? HTTPURLResponse)?.statusCode ?? 0
            guard code < 400 else { fail(FaceMode.scrub("HTTP \(code) " + String(decoding: d, as: UTF8.self), key), status: code); return }
            let token = JSONValue.parse(d)?.optString("session_token") ?? ""
            guard !token.isEmpty else { fail("no session token", status: 0); return }
            let tokenJS = JSONValue.string(token).compactString
            _ = try? await webView.evaluateJavaScript("cvFit('\(FaceMode.videoFit(hologram))'); cvStart(\(tokenJS), '[]');")
        } catch {
            fail(FaceMode.scrub(error.localizedDescription, key), status: 0)
        }
    }

    /// 16 kHz PCM16 little-endian audio for lip-sync.
    func feed(pcm16k: [UInt8]) {
        guard state == FaceMode.sLive, !pcm16k.isEmpty else { return }
        webView.evaluateJavaScript("cvAudio('\(Data(pcm16k).base64EncodedString())')")
    }

    func stop() {
        webView.evaluateJavaScript("cvStop()")
        state = FaceMode.sOff
    }

    private func fail(_ msg: String, status: Int) {
        error = msg
        failedAt = now
        retryAfter = FaceMode.retryAfter(status)
        state = FaceMode.sFailed
        webView.evaluateJavaScript("cvStop()")
    }

    nonisolated func userContentController(_ c: WKUserContentController, didReceive message: WKScriptMessage) {
        let body = message.body as? [String: Any]
        let type = body?["type"] as? String ?? ""
        let detail = body?["detail"] as? String ?? ""
        Task { @MainActor in
            switch type {
            case "video", "playing": self.state = FaceMode.sLive
            case "error": self.fail(detail, status: 0)
            case "stop": if self.state == FaceMode.sLive { self.state = FaceMode.sOff }
            default: break
            }
        }
    }
}
