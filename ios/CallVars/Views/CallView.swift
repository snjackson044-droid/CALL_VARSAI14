import SwiftUI
import WebKit

/// FaceTime-style call with the AI (Android MainActivity call screen + FaceScreen): his face full screen, live captions,
/// Call / End. On iOS it takes turns (speak, he answers) and you can talk over him to stop him.
struct CallView: View {
    @EnvironmentObject var model: AppModel
    var body: some View { CallContent(recognizer: model.recognizer, speech: model.speech, simli: model.simli) }
}

private struct CallContent: View {
    @EnvironmentObject var model: AppModel
    @ObservedObject var recognizer: SpeechRecognizer
    @ObservedObject var speech: SpeechOutput
    @ObservedObject var simli: SimliFaceController
    @AppStorage(Pref.faceMode) private var faceMode = FaceMode.layered
    @AppStorage(Pref.hologram) private var hologram = false
    @AppStorage(Pref.hologramMirror) private var mirror = false
    @AppStorage(Pref.simliFaceId) private var simliFaceId = FaceMode.defaultFaceId

    var body: some View {
        ZStack {
            (hologram ? Color.black : Color(.systemBackground)).ignoresSafeArea()
            VStack(spacing: 16) {
                FaceArea(faceMode: faceMode, hologram: hologram)
                    .scaleEffect(x: FaceMode.mirrorScale(hologram, mirror), y: 1)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                if !hologram {
                    Text(model.callActive ? (recognizer.partial.isEmpty ? model.captions : recognizer.partial) : "Tap Call to talk to CallVars")
                        .font(.title3)
                        .multilineTextAlignment(.center)
                        .lineLimit(4)
                        .padding(.horizontal)
                        .accessibilityIdentifier("captions")
                    let status = FaceMode.statusLine(faceMode, FaceMode.keySet(model.keychain.get(SecretKey.simliKey)), simli.state, simli.error)
                    if !status.isEmpty { Text(status).font(.footnote).foregroundStyle(.secondary) }
                    Button {
                        if model.callActive { model.endCall() } else { Task { await model.startCall() } }
                    } label: {
                        Label(model.callActive ? "End" : "Call", systemImage: model.callActive ? "phone.down.fill" : "phone.fill")
                            .font(.title2.bold())
                            .frame(maxWidth: 220)
                            .padding()
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(model.callActive ? .red : .green)
                    .accessibilityIdentifier("callButton")
                    UnavailableNote(text: "iPhone can't put CallVars on a real phone call or hear other apps' calls. This is a voice chat with him.")
                        .padding(.horizontal)
                }
            }
            .padding(.bottom)
        }
        .onTapGesture(count: 2) { if hologram { hologram = false } }
        .onChange(of: model.callActive) { _, _ in updateSimli() }
        .onAppear(perform: updateSimli)
    }

    private func updateSimli() {
        let key = model.keychain.get(SecretKey.simliKey)
        let wanted = FaceMode.wanted(faceMode, FaceMode.keySet(key), true, model.callActive, true, hologram)
        model.simli.update(wanted: wanted, key: key, faceId: simliFaceId, hologram: hologram)
    }
}

/// The layered face, or the Simli video when it's live (FaceMode.showSimli).
struct FaceArea: View {
    @EnvironmentObject var model: AppModel
    let faceMode: Int
    let hologram: Bool
    var body: some View { FaceAreaContent(faceMode: faceMode, hologram: hologram, speech: model.speech, simli: model.simli) }
}

private struct FaceAreaContent: View {
    @EnvironmentObject var model: AppModel
    let faceMode: Int
    let hologram: Bool
    @ObservedObject var speech: SpeechOutput
    @ObservedObject var simli: SimliFaceController

    var body: some View {
        let live = FaceMode.showSimli(faceMode, FaceMode.keySet(model.keychain.get(SecretKey.simliKey)), simli.state)
        ZStack {
            LayeredFace(mouth: speech.mouth, thinking: model.thinking, listening: model.callActive && !speech.speaking)
                .opacity(live ? 0 : 1)
            if faceMode == FaceMode.simli {
                WebViewHost(webView: simli.webView).opacity(live ? 1 : 0)
            }
        }
        .aspectRatio(3 / 4, contentMode: .fit)
        .clipShape(RoundedRectangle(cornerRadius: hologram ? 0 : 28, style: .continuous))
        .padding()
        .accessibilityLabel("CallVars' face")
    }
}

/// An original drawn face (Android AvatarFace "Classic"): breathes, blinks, glances up while thinking, lip-syncs.
struct LayeredFace: View {
    var mouth: Double
    var thinking: Bool
    var listening: Bool

    var body: some View {
        TimelineView(.animation) { tl in
            let t = tl.date.timeIntervalSinceReferenceDate
            let blink = (t.truncatingRemainder(dividingBy: 4.2)) < 0.12
            let breathe = 1 + 0.012 * sin(t * 1.6)
            Canvas { ctx, size in
                let w = size.width, h = size.height
                let face = CGRect(x: w * 0.12, y: h * 0.1, width: w * 0.76, height: h * 0.8)
                ctx.fill(Path(ellipseIn: face), with: .color(Color(red: 0.42, green: 0.27, blue: 0.18)))
                let eyeY = h * (thinking ? 0.38 : 0.42)
                let eyeH = blink ? 2 : h * 0.06
                for x in [w * 0.36, w * 0.64] {
                    ctx.fill(Path(ellipseIn: CGRect(x: x - w * 0.06, y: eyeY - eyeH / 2, width: w * 0.12, height: eyeH)), with: .color(.white))
                    if !blink {
                        ctx.fill(Path(ellipseIn: CGRect(x: x - w * 0.025, y: eyeY - h * 0.02 - (thinking ? h * 0.01 : 0), width: w * 0.05, height: h * 0.04)),
                                 with: .color(.black))
                    }
                }
                let browY = eyeY - h * (listening ? 0.08 : 0.07)
                for x in [w * 0.36, w * 0.64] {
                    var p = Path(); p.move(to: CGPoint(x: x - w * 0.07, y: browY)); p.addLine(to: CGPoint(x: x + w * 0.07, y: browY - 3))
                    ctx.stroke(p, with: .color(.black.opacity(0.8)), lineWidth: 5)
                }
                let mh = max(4, h * 0.09 * CGFloat(mouth))
                ctx.fill(Path(roundedRect: CGRect(x: w * 0.4, y: h * 0.66 - mh / 2, width: w * 0.2, height: mh), cornerRadius: mh / 2),
                         with: .color(Color(red: 0.25, green: 0.08, blue: 0.08)))
            }
            .scaleEffect(breathe)
        }
    }
}

struct WebViewHost: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}
