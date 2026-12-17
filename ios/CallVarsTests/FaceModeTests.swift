import XCTest
#if canImport(CallVarsCore)
@testable import CallVarsCore
#else
@testable import CallVars
#endif

/// Port of Android FaceModeTest (9 tests).
final class FaceModeTests: XCTestCase {
    private let key = "sk_test_ABCDEFGH12345678"

    func testFaceIdDefaultsToMalePresetAndNormalizes() {
        XCTAssertEqual(FaceMode.defaultFaceId, FaceMode.faceId(nil))
        XCTAssertEqual(FaceMode.defaultFaceId, FaceMode.faceId("   "))
        XCTAssertEqual(FaceMode.defaultFaceId, FaceMode.faceId("not-a-face"))
        XCTAssertEqual("3dcb9c78-8822-4e6e-913f-b629c602524a", FaceMode.faceId("  3DCB9C78-8822-4E6E-913F-B629C602524A "))
        XCTAssertEqual("Fred", FaceMode.presetName(""))
        XCTAssertEqual("Jordan", FaceMode.presetName("3dcb9c78-8822-4e6e-913f-b629c602524a"))
        XCTAssertEqual("custom face", FaceMode.presetName("11111111-2222-3333-4444-555555555555"))
        XCTAssertTrue(FaceMode.validFaceId(FaceMode.defaultFaceId))
        XCTAssertFalse(FaceMode.validFaceId(""))
    }

    func testSimliShowsOnlyWhenModeKeyAndLive() {
        XCTAssertTrue(FaceMode.showSimli(FaceMode.simli, true, FaceMode.sLive))
        XCTAssertFalse(FaceMode.showSimli(FaceMode.layered, true, FaceMode.sLive))
        XCTAssertFalse(FaceMode.showSimli(FaceMode.simli, false, FaceMode.sLive))
        XCTAssertFalse(FaceMode.showSimli(FaceMode.simli, true, FaceMode.sConnecting))
        XCTAssertFalse(FaceMode.showSimli(FaceMode.simli, true, FaceMode.sFailed))
        XCTAssertFalse(FaceMode.showSimli(FaceMode.simli, true, FaceMode.sOff))
        XCTAssertEqual(FaceMode.layered, FaceMode.clampMode(7))
        XCTAssertEqual(FaceMode.simli, FaceMode.clampMode(1))
        XCTAssertFalse(FaceMode.keySet(nil))
        XCTAssertFalse(FaceMode.keySet("  short "))
        XCTAssertTrue(FaceMode.keySet(key))
    }

    func testWantedOnlyWhileTalkingOrOnScreen() {
        XCTAssertFalse(FaceMode.wanted(FaceMode.simli, true, true, false, false, false))
        XCTAssertTrue(FaceMode.wanted(FaceMode.simli, true, true, true, false, false))
        XCTAssertTrue(FaceMode.wanted(FaceMode.simli, true, true, false, true, false))
        XCTAssertTrue(FaceMode.wanted(FaceMode.simli, true, true, false, false, true))
        XCTAssertFalse(FaceMode.wanted(FaceMode.simli, false, true, true, true, true))
        XCTAssertFalse(FaceMode.wanted(FaceMode.simli, true, false, true, true, true))
        XCTAssertFalse(FaceMode.wanted(FaceMode.layered, true, true, true, true, true))
    }

    func testConnectRetryAndTimeout() {
        XCTAssertTrue(FaceMode.shouldConnect(true, FaceMode.sOff, 1000, 0, FaceMode.retryAfterMs))
        XCTAssertFalse(FaceMode.shouldConnect(false, FaceMode.sOff, 1000, 0, FaceMode.retryAfterMs))
        XCTAssertFalse(FaceMode.shouldConnect(true, FaceMode.sConnecting, 1000, 0, FaceMode.retryAfterMs))
        XCTAssertFalse(FaceMode.shouldConnect(true, FaceMode.sLive, 1000, 0, FaceMode.retryAfterMs))
        XCTAssertFalse(FaceMode.shouldConnect(true, FaceMode.sFailed, 30_000, 10_000, FaceMode.retryAfterMs))
        XCTAssertTrue(FaceMode.shouldConnect(true, FaceMode.sFailed, 70_001, 10_000, FaceMode.retryAfterMs))
        let bad = FaceMode.retryAfter(401)
        XCTAssertFalse(FaceMode.shouldConnect(true, FaceMode.sFailed, 10_000_000_000, 10_000, bad))
        XCTAssertEqual(FaceMode.retryAfterMs, FaceMode.retryAfter(500))
        XCTAssertEqual(FaceMode.retryAfterMs, FaceMode.retryAfter(0))
        XCTAssertGreaterThan(FaceMode.retryAfter(403), FaceMode.retryAfterMs)
        XCTAssertFalse(FaceMode.timedOut(FaceMode.sConnecting, 1000, 1000 + FaceMode.connectTimeoutMs - 1))
        XCTAssertTrue(FaceMode.timedOut(FaceMode.sConnecting, 1000, 1000 + FaceMode.connectTimeoutMs))
        XCTAssertFalse(FaceMode.timedOut(FaceMode.sLive, 1000, 1_000_000))
    }

    func testDisconnectAfterLingerOrAtOnceWhenModeOrKeyGone() {
        XCTAssertFalse(FaceMode.shouldDisconnect(FaceMode.simli, true, FaceMode.sLive, 10_000, 5_000))
        XCTAssertTrue(FaceMode.shouldDisconnect(FaceMode.simli, true, FaceMode.sLive, 5_000 + FaceMode.lingerMs, 5_000))
        XCTAssertTrue(FaceMode.shouldDisconnect(FaceMode.layered, true, FaceMode.sLive, 5_001, 5_000))
        XCTAssertTrue(FaceMode.shouldDisconnect(FaceMode.simli, false, FaceMode.sConnecting, 5_001, 5_000))
        XCTAssertFalse(FaceMode.shouldDisconnect(FaceMode.layered, false, FaceMode.sOff, 99_999, 0))
    }

    func testStatusLineExplainsFallback() {
        XCTAssertEqual("", FaceMode.statusLine(FaceMode.layered, false, FaceMode.sOff, nil))
        XCTAssertTrue(FaceMode.statusLine(FaceMode.simli, false, FaceMode.sOff, nil).contains("add a Simli API key"))
        XCTAssertEqual("", FaceMode.statusLine(FaceMode.simli, true, FaceMode.sLive, nil))
        let f = FaceMode.statusLine(FaceMode.simli, true, FaceMode.sFailed, "timed out")
        XCTAssertTrue(f.contains("timed out") && f.contains("layered face"))
        XCTAssertTrue(FaceMode.statusLine(FaceMode.simli, true, FaceMode.sConnecting, nil).contains("connecting"))
    }

    func testScrubRemovesKeyAndTokens() {
        let s = FaceMode.scrub("HTTP 401 for " + key + " x-simli-api-key: abcdef123456 session_token=zzzzzzzzzz\nmore", key)
        XCTAssertFalse(s.contains(key))
        XCTAssertFalse(s.contains("abcdef123456"))
        XCTAssertFalse(s.contains("zzzzzzzzzz"))
        XCTAssertFalse(s.contains("\n"))
        XCTAssertLessThanOrEqual(FaceMode.scrub(String(repeating: "x", count: 500), nil).count, 120)
        XCTAssertEqual("", FaceMode.scrub(nil, key))
    }

    func testTokenBodyHasFaceSilenceAndOptionalBackground() {
        XCTAssertEqual("{\"faceId\":\"" + FaceMode.defaultFaceId + "\",\"handleSilence\":true,\"maxSessionLength\":600,\"maxIdleTime\":120}",
                       FaceMode.tokenBody(" ", nil, 600, 120))
        let bg = FaceMode.tokenBody(FaceMode.defaultFaceId, "6F1C2A9E-1B2C-4D3E-8F90-0123456789AB", 5, 1)
        XCTAssertTrue(bg.contains("\"background_id\":\"6f1c2a9e-1b2c-4d3e-8f90-0123456789ab\""))
        XCTAssertTrue(bg.contains("\"maxSessionLength\":30") && bg.contains("\"maxIdleTime\":10"))
        XCTAssertFalse(FaceMode.tokenBody(FaceMode.defaultFaceId, "bogus", 600, 120).contains("background_id"))
    }

    func testResampleTo16kMonoLittleEndian() {
        let out = FaceMode.to16k([0, 1000, -1000, 32767, -32768], 16000)
        XCTAssertEqual(10, out.count)
        XCTAssertEqual(0xE8, out[2])
        XCTAssertEqual(0x03, out[3])
        XCTAssertEqual(0xFF, out[6])
        XCTAssertEqual(0x7F, out[7])
        XCTAssertEqual(2 * 16000, FaceMode.to16k([Int16](repeating: 0, count: 24000), 24000).count)
        let up = FaceMode.to16k([0, 100], 8000)
        XCTAssertEqual(8, up.count)
        XCTAssertEqual(50, Int16(bitPattern: UInt16(up[2]) | (UInt16(up[3]) << 8)))
        XCTAssertEqual(FaceMode.to16k([1000, -1000], 16000), FaceMode.to16k(bytes: [0xE8, 0x03, 0x18, 0xFC], 4, 16000))
        XCTAssertEqual(0, FaceMode.to16k(bytes: [], 0, 16000).count)
        XCTAssertEqual(0, FaceMode.to16k([], 24000).count)
    }

    func testHologramMirrorAndFit() {
        XCTAssertEqual(0xFF000000, FaceMode.holoBG)
        XCTAssertEqual(-1, FaceMode.mirrorScale(true, true))
        XCTAssertEqual(1, FaceMode.mirrorScale(true, false))
        XCTAssertEqual(1, FaceMode.mirrorScale(false, true))
        XCTAssertEqual("contain", FaceMode.videoFit(true))
        XCTAssertEqual("cover", FaceMode.videoFit(false))
    }
}
