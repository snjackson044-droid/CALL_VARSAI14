import Foundation
import AVFoundation
import Speech

/// Speech-to-text with the Speech framework (replaces Android's cloud Whisper / Gemini STT, PhoneStt, Vosk, MicDoctor).
/// On-device recognition when the phone supports it. Calls `onFinal` when the person stops talking for the silence wait
/// (Response speed, 0.30-2.00 s, Balanced 0.50 s), like Android TurnTaker's end of turn.
@MainActor
final class SpeechRecognizer: ObservableObject {
    @Published private(set) var partial = ""
    @Published private(set) var listening = false
    @Published var lastError: String?

    private let recognizer = SFSpeechRecognizer(locale: Locale(identifier: "en-US"))
    private let engine = AVAudioEngine()
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private var silenceTimer: Timer?
    var silenceWait: TimeInterval = 0.5
    var contextualStrings: [String] = WakeWord.grammar(WakeWord.defaultPhrase)

    static func requestPermissions() async -> Bool {
        let speech = await withCheckedContinuation { c in SFSpeechRecognizer.requestAuthorization { c.resume(returning: $0 == .authorized) } }
        let mic = await AVAudioApplication.requestRecordPermission()
        return speech && mic
    }

    /// Starts listening. `onFinal` gets each finished utterance; listening continues until `stop()`.
    func start(onFinal: @escaping (String) -> Void) throws {
        stop()
        guard let recognizer = recognizer, recognizer.isAvailable else { throw NSError(domain: "Speech", code: 1,
            userInfo: [NSLocalizedDescriptionKey: "Speech recognition isn't available right now."]) }
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.defaultToSpeaker, .allowBluetooth, .allowBluetoothA2DP])
        try session.setActive(true, options: .notifyOthersOnDeactivation)
        let req = SFSpeechAudioBufferRecognitionRequest()
        req.shouldReportPartialResults = true
        req.requiresOnDeviceRecognition = recognizer.supportsOnDeviceRecognition
        req.contextualStrings = contextualStrings
        request = req
        let input = engine.inputNode
        let format = input.outputFormat(forBus: 0)
        input.removeTap(onBus: 0)
        input.installTap(onBus: 0, bufferSize: 1024, format: format) { [weak req] buffer, _ in req?.append(buffer) }
        engine.prepare()
        try engine.start()
        listening = true
        task = recognizer.recognitionTask(with: req) { [weak self] result, error in
            Task { @MainActor in
                guard let self = self else { return }
                if let r = result {
                    self.partial = r.bestTranscription.formattedString
                    self.armSilenceTimer(onFinal: onFinal)
                    if r.isFinal { self.finish(onFinal: onFinal) }
                }
                if let e = error, self.listening {
                    let ns = e as NSError
                    // 1110 = no speech detected: just restart quietly.
                    if ns.code != 1110 && ns.code != 216 { self.lastError = e.localizedDescription }
                    self.restart(onFinal: onFinal)
                }
            }
        }
    }

    private func armSilenceTimer(onFinal: @escaping (String) -> Void) {
        silenceTimer?.invalidate()
        silenceTimer = Timer.scheduledTimer(withTimeInterval: silenceWait, repeats: false) { [weak self] _ in
            Task { @MainActor in self?.finish(onFinal: onFinal) }
        }
    }

    private func finish(onFinal: @escaping (String) -> Void) {
        silenceTimer?.invalidate()
        let text = partial.trimmingCharacters(in: .whitespacesAndNewlines)
        partial = ""
        if !text.isEmpty { onFinal(text) }
        restart(onFinal: onFinal)
    }

    private func restart(onFinal: @escaping (String) -> Void) {
        guard listening else { return }
        task?.cancel(); task = nil
        request?.endAudio(); request = nil
        engine.stop(); engine.inputNode.removeTap(onBus: 0)
        listening = false
        try? start(onFinal: onFinal)
    }

    func stop() {
        silenceTimer?.invalidate()
        task?.cancel(); task = nil
        request?.endAudio(); request = nil
        if engine.isRunning { engine.stop() }
        engine.inputNode.removeTap(onBus: 0)
        listening = false
        partial = ""
    }
}

/// Text-to-speech with AVSpeechSynthesizer (replaces Android `AppVoice`: one male voice for every line the app speaks).
/// Picks the saved voice if set, otherwise the best-quality male English voice on the phone.
@MainActor
final class SpeechOutput: NSObject, ObservableObject, AVSpeechSynthesizerDelegate {
    @Published private(set) var speaking = false
    /// 0..1 loudness of the current word, for the face's lip-sync (FaceBus equivalent).
    @Published private(set) var mouth: Double = 0
    private let synth = AVSpeechSynthesizer()
    var voiceId: String = ""
    var rate: Float = AVSpeechUtteranceDefaultSpeechRate

    override init() {
        super.init()
        synth.delegate = self
    }

    static func maleVoices() -> [AVSpeechSynthesisVoice] {
        AVSpeechSynthesisVoice.speechVoices().filter { $0.language.hasPrefix("en") && $0.gender == .male }
            .sorted { $0.quality.rawValue > $1.quality.rawValue }
    }

    var voice: AVSpeechSynthesisVoice? {
        if !voiceId.isEmpty, let v = AVSpeechSynthesisVoice(identifier: voiceId) { return v }
        return SpeechOutput.maleVoices().first ?? AVSpeechSynthesisVoice(language: "en-US")
    }

    func speak(_ text: String) {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return }
        let u = AVSpeechUtterance(string: t)
        u.voice = voice
        u.rate = rate
        synth.speak(u)
    }

    func stop() { synth.stopSpeaking(at: .immediate); speaking = false; mouth = 0 }

    nonisolated func speechSynthesizer(_ s: AVSpeechSynthesizer, didStart u: AVSpeechUtterance) {
        Task { @MainActor in self.speaking = true }
    }
    nonisolated func speechSynthesizer(_ s: AVSpeechSynthesizer, willSpeakRangeOfSpeechString r: NSRange, utterance u: AVSpeechUtterance) {
        Task { @MainActor in self.mouth = Double.random(in: 0.35...1.0) }
    }
    nonisolated func speechSynthesizer(_ s: AVSpeechSynthesizer, didFinish u: AVSpeechUtterance) {
        Task { @MainActor in if !self.synth.isSpeaking { self.speaking = false; self.mouth = 0 } }
    }
    nonisolated func speechSynthesizer(_ s: AVSpeechSynthesizer, didCancel u: AVSpeechUtterance) {
        Task { @MainActor in self.speaking = false; self.mouth = 0 }
    }
}

/// Always listening, iOS version (Android `ListenService` + `WakeWord`). iOS does not let an app keep the microphone open
/// in the background for a wake word (only Siri can), so this listens for "Hey Call Vars" only while CallVars is open and
/// on screen. For hands-free use when the app is closed, the App Intent "Ask CallVars" works with "Hey Siri, ask CallVars".
@MainActor
final class WakeWordListener: ObservableObject {
    @Published private(set) var active = false
    private let recognizer = SpeechRecognizer()
    var phrase = WakeWord.defaultPhrase

    func start(onWake: @escaping (_ rest: String) -> Void) {
        recognizer.silenceWait = 0.8
        recognizer.contextualStrings = WakeWord.grammar(phrase)
        do {
            try recognizer.start { [weak self] heard in
                guard let self = self else { return }
                if WakeWord.matches(heard, self.phrase) {
                    // What he said after the name in one breath ("Hey CallVars what's the weather") is the question.
                    let rest = AgentLevels.unaddressed(heard)
                    onWake(rest)
                }
            }
            active = true
        } catch {
            active = false
        }
    }

    func stop() { recognizer.stop(); active = false }
}
