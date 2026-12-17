import Foundation

/// Live Studio (port of Android `LiveStudio` / `StudioDestinations` / `LiveGoLive`), iOS status: DESTINATIONS + KEYS
/// PORTED, RTMP ENCODER STUBBED.
///
/// Android composes video + audio and pushes RTMP(S) with the RootEncoder library. iOS has no built-in RTMP client
/// (AVFoundation does HLS playback and ReplayKit broadcast extensions, not RTMP publishing). The `RTMPPublisher`
/// protocol is the seam; `UnavailableRTMPPublisher` is what ships until a native publisher is added.
/// TODO(rtmp): add HaishinKit (BSD-3, SwiftPM: https://github.com/shogo4405/HaishinKit.swift) behind `RTMPPublisher`
/// (camera via AVCaptureSession, mic + his TTS voice mixed with AVAudioEngine), then flip `LiveStudio.available`.
/// YouTube / Facebook "go live" API steps (broadcast bind, live video create) need the Google / Facebook sign-in on iOS.
struct StreamDestination: Identifiable, Codable, Equatable {
    var id: String
    var name: String
    var server: String
    var keyHelp: String
    var note: String

    var secretKeyName: String { SecretKey.streamKey(id) }

    /// Same presets as Android `StudioDestinations` (server URLs are public; stream keys are secrets in the Keychain).
    static let presets: [StreamDestination] = [
        StreamDestination(id: "youtube", name: "YouTube", server: "rtmps://a.rtmps.youtube.com/live2",
                          keyHelp: "YouTube Studio > Create > Go live > Stream key", note: "Live streaming must be enabled on the channel (24 h wait the first time)."),
        StreamDestination(id: "facebook", name: "Facebook", server: "rtmps://live-api-s.facebook.com:443/rtmp/",
                          keyHelp: "facebook.com/live/producer > Streaming software > Stream key", note: "Pages and profiles; key changes per live unless persistent."),
        StreamDestination(id: "twitch", name: "Twitch", server: "rtmp://live.twitch.tv/app",
                          keyHelp: "dashboard.twitch.tv > Settings > Stream > Primary stream key", note: "Live on the RTMP signal alone."),
        StreamDestination(id: "kick", name: "Kick", server: "rtmps://fa723fc1b171.global-contribute.live-video.net/app",
                          keyHelp: "kick.com > Creator dashboard > Settings > Stream key", note: "Live on the RTMP signal alone."),
        StreamDestination(id: "tiktok", name: "TikTok", server: "",
                          keyHelp: "TikTok LIVE Studio / Live Center gives a server URL and key", note: "Only accounts TikTok grants a stream key can use RTMP."),
        StreamDestination(id: "custom", name: "Custom RTMP", server: "", keyHelp: "Your server's URL and key", note: ""),
    ]
}

enum StreamState: Equatable { case idle, connecting, live, failed(String) }

protocol RTMPPublisher: AnyObject {
    var state: StreamState { get }
    func start(server: String, key: String) async throws
    func stop() async
}

final class UnavailableRTMPPublisher: RTMPPublisher {
    private(set) var state: StreamState = .idle
    static let reason = "Going live from the iPhone version isn't available yet: iOS has no built-in RTMP streaming, and the "
        + "streaming engine hasn't been added. Your destinations and stream keys are saved and ready; use the Android app to go live for now."
    func start(server: String, key: String) async throws {
        state = .failed(UnavailableRTMPPublisher.reason)
        throw NSError(domain: "LiveStudio", code: 1, userInfo: [NSLocalizedDescriptionKey: UnavailableRTMPPublisher.reason])
    }
    func stop() async { state = .idle }
}

enum LiveStudio {
    static let available = false
    static func publisher() -> RTMPPublisher { UnavailableRTMPPublisher() }
}
