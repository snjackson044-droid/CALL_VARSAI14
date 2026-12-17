import Foundation

/// 4.4.25 (ported 1:1 from Android `FaceMode.java`): rules for the face mode (layered face or the Realistic (Simli)
/// face) and for when the Simli session connects, falls back and reconnects, plus the hologram helpers.
enum FaceMode {
    static let layered = 0, simli = 1
    static let names = ["Layered (the look below)", "Realistic (Simli)"]

    static let sOff = 0, sConnecting = 1, sLive = 2, sFailed = 3

    /// Simli preset "Fred" (a Trinity-2 preset face of a man, close to his Real look). CallVars is he/him.
    static let defaultFaceId = "c1cf7312-5b70-454b-a3c2-a0b0b7e32caf"
    static let malePresets: [(name: String, id: String)] = [
        ("Fred", defaultFaceId),
        ("Jordan", "3dcb9c78-8822-4e6e-913f-b629c602524a"),
        ("Daniel", "03ce3ee8-db97-4150-a333-8f643d48fee9"),
        ("Mateo", "99767950-9d68-4783-a305-9118006d3363"),
        ("Lukas", "a36d66df-a23d-4569-996b-d0e990019857"),
        ("Hank", "9fcd5739-bf66-49a5-b525-d02d7f0bc2fc"),
        ("Victor", "3bad681f-1b4a-4507-bc54-fbc675c191b7"),
    ]

    static let connectTimeoutMs: Int64 = 20_000
    static let retryAfterMs: Int64 = 60_000
    static let retryBadKeyMs: Int64 = Int64.max / 4
    static let lingerMs: Int64 = 30_000

    private static let uuid = Rx("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    static func clampMode(_ m: Int) -> Int { m == simli ? simli : layered }

    /// A usable face ID: a trimmed lower-case UUID, or the default preset when blank or not a UUID.
    static func faceId(_ input: String?) -> String {
        guard let input = input else { return defaultFaceId }
        let s = input.jTrim.jLower
        return uuid.matches(s) ? s : defaultFaceId
    }

    static func validFaceId(_ input: String?) -> Bool {
        guard let input = input else { return false }
        return uuid.matches(input.jTrim.jLower)
    }

    static func presetName(_ id: String?) -> String {
        let f = faceId(id)
        return malePresets.first { $0.id == f }?.name ?? "custom face"
    }

    static func keySet(_ key: String?) -> Bool { (key ?? "").jTrim.count >= 8 }

    static func showSimli(_ mode: Int, _ keySet: Bool, _ state: Int) -> Bool { mode == simli && keySet && state == sLive }

    static func wanted(_ mode: Int, _ keySet: Bool, _ faceOn: Bool, _ callActive: Bool, _ faceScreenOpen: Bool, _ hologram: Bool) -> Bool {
        mode == simli && keySet && faceOn && (callActive || faceScreenOpen || hologram)
    }

    static func shouldConnect(_ wanted: Bool, _ state: Int, _ now: Int64, _ failedAt: Int64, _ retryAfterMs: Int64) -> Bool {
        if !wanted { return false }
        if state == sConnecting || state == sLive { return false }
        if state == sFailed && failedAt > 0 && now - failedAt < retryAfterMs { return false }
        return true
    }

    static func shouldDisconnect(_ mode: Int, _ keySet: Bool, _ state: Int, _ now: Int64, _ lastWantedAt: Int64) -> Bool {
        if state != sConnecting && state != sLive { return false }
        if mode != simli || !keySet { return true }
        return now - lastWantedAt >= lingerMs
    }

    static func timedOut(_ state: Int, _ startedAt: Int64, _ now: Int64) -> Bool {
        state == sConnecting && startedAt > 0 && now - startedAt >= connectTimeoutMs
    }

    static func retryAfter(_ httpStatus: Int) -> Int64 { httpStatus == 401 || httpStatus == 403 ? retryBadKeyMs : retryAfterMs }

    static func statusLine(_ mode: Int, _ keySet: Bool, _ state: Int, _ error: String?) -> String {
        if mode != simli { return "" }
        if !keySet { return "Realistic face: add a Simli API key in Settings > Face. Showing the layered face." }
        switch state {
        case sConnecting: return "Realistic face connecting\u{2026}"
        case sFailed:
            let e = error ?? ""
            return "Realistic face unavailable" + (e.isEmpty ? "" : " (" + e + ")") + ". Showing the layered face."
        default: return ""
        }
    }

    private static let secretish = Rx("(?i)(x-simli-api-key|api[_-]?key|session[_-]?token)([\"'=: ]+)[A-Za-z0-9._\\-]{6,}")
    private static let ctrl = Rx("[\\r\\n\\t]+")

    /// Removes the key (and anything that looks like it) from a message before it is shown or logged; keeps it short.
    static func scrub(_ msg: String?, _ key: String?) -> String {
        guard var s = msg else { return "" }
        if let k = key?.jTrim, k.count >= 4 { s = s.replacingOccurrences(of: k, with: "***") }
        s = secretish.replaceAll(s, with: "$1$2***")
        s = ctrl.replaceAll(s, with: " ").jTrim
        return s.count > 120 ? s.jSub(0, 117) + "\u{2026}" : s
    }

    /// The JSON body for POST /compose/token. bgId may be nil.
    static func tokenBody(_ faceId: String?, _ bgId: String?, _ maxSessionSec: Int, _ maxIdleSec: Int) -> String {
        var b = "{\"faceId\":\"\(FaceMode.faceId(faceId))\",\"handleSilence\":true"
            + ",\"maxSessionLength\":\(max(30, maxSessionSec)),\"maxIdleTime\":\(max(10, maxIdleSec))"
        if validFaceId(bgId), let bg = bgId { b += ",\"background_id\":\"\(bg.jTrim.jLower)\"" }
        return b + "}"
    }

    // MARK: Audio: Simli takes PCM16, 16 kHz, mono, little-endian

    static let simliRate = 16000

    /// 16-bit mono samples at any rate, resampled (linear) to 16 kHz little-endian bytes.
    static func to16k(_ s: [Int16], _ rate: Int) -> [UInt8] {
        if s.isEmpty || rate <= 0 { return [] }
        let outN = rate == simliRate ? s.count : Int(Int64(s.count) * Int64(simliRate) / Int64(rate))
        var out = [UInt8](repeating: 0, count: outN * 2)
        let step = Double(rate) / Double(simliRate)
        for i in 0..<outN {
            var v: Int
            if rate == simliRate {
                v = Int(s[i])
            } else {
                let pos = Double(i) * step
                let a = Int(pos)
                let b = min(s.count - 1, a + 1)
                let f = pos - Double(a)
                v = Int((Double(s[min(a, s.count - 1)]) * (1 - f) + Double(s[b]) * f).rounded())
            }
            out[2 * i] = UInt8(truncatingIfNeeded: v & 0xFF)
            out[2 * i + 1] = UInt8(truncatingIfNeeded: (v >> 8) & 0xFF)
        }
        return out
    }

    /// 16-bit little-endian mono PCM bytes at any rate, resampled to 16 kHz little-endian bytes.
    static func to16k(bytes pcm: [UInt8], _ len: Int, _ rate: Int) -> [UInt8] {
        if len < 2 || rate <= 0 { return [] }
        let n = min(len, pcm.count) / 2
        var s = [Int16](repeating: 0, count: n)
        for i in 0..<n { s[i] = Int16(bitPattern: UInt16(pcm[2 * i]) | (UInt16(pcm[2 * i + 1]) << 8)) }
        return to16k(s, rate)
    }

    // MARK: Hologram

    /// Background colour behind the face in hologram mode (ARGB): pure black, which holographic displays show as clear.
    static let holoBG: UInt32 = 0xFF000000

    /// Horizontal scale for the face view: -1 flips it (for displays that mirror the picture, like a Pepper's ghost glass).
    static func mirrorScale(_ hologram: Bool, _ mirror: Bool) -> Double { hologram && mirror ? -1 : 1 }

    /// Simli video fit: fill the screen normally; in hologram mode show the whole picture centred on black.
    static func videoFit(_ hologram: Bool) -> String { hologram ? "contain" : "cover" }
}
