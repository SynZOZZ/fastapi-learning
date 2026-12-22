import SwiftUI
import ARKit
import SceneKit

@main
struct NoorWayzApp: App {
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup { ContentView() }
            .onChange(of: phase) { p in
                if p == .background { Engine.shared.recorder.cut() }   // close the current clip safely
            }
    }
}

/// camera picture from the AR session
struct ARPreview: UIViewRepresentable {
    let session: ARSession
    func makeUIView(context: Context) -> ARSCNView {
        let v = ARSCNView(frame: .zero)
        v.session = session
        v.scene = SCNScene()
        v.preferredFramesPerSecond = 30
        v.automaticallyUpdatesLighting = false
        v.rendersCameraGrain = false
        v.isAccessibilityElement = false
        return v
    }
    func updateUIView(_ uiView: ARSCNView, context: Context) {}
}

/// Full-screen tap area that also works with VoiceOver on (direct touch), for "what is in front of me?"
final class TapView: UIView {
    var onTap: (() -> Void)?
    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isAccessibilityElement = true
        accessibilityTraits = [.allowsDirectInteraction]
        addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tapped)))
    }
    required init?(coder: NSCoder) { fatalError() }
    @objc private func tapped() { onTap?() }
}

struct TapArea: UIViewRepresentable {
    let label: String
    let onTap: () -> Void
    func makeUIView(context: Context) -> TapView { let v = TapView(frame: .zero); v.onTap = onTap; v.accessibilityLabel = label; return v }
    func updateUIView(_ v: TapView, context: Context) { v.onTap = onTap; v.accessibilityLabel = label }
}

/// yellow boxes (red for danger) over the camera picture, matching its aspect-fill crop
struct BoxesOverlay: View {
    let boxes: [UIBox]
    var body: some View {
        GeometryReader { g in
            let s = max(g.size.width / 3, g.size.height / 4)
            let dw = 3 * s, dh = 4 * s
            let ox = (g.size.width - dw) / 2, oy = (g.size.height - dh) / 2
            ZStack(alignment: .topLeading) {
                ForEach(boxes) { b in
                    let col = b.level == 2 ? Color(red: 1, green: 0.3, blue: 0.37) : Color(red: 1, green: 0.83, blue: 0)
                    Rectangle().stroke(col, lineWidth: 3)
                        .frame(width: b.w * dw, height: b.h * dh)
                        .position(x: ox + (b.x + b.w / 2) * dw, y: oy + (b.y + b.h / 2) * dh)
                    Text(b.label).font(.system(size: 14, weight: .bold)).foregroundColor(.black)
                        .padding(.horizontal, 5).padding(.vertical, 2).background(col)
                        .fixedSize()
                        .position(x: ox + b.x * dw + 50, y: max(12, oy + b.y * dh - 12))
                }
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

struct ContentView: View {
    @ObservedObject var e = Engine.shared
    @ObservedObject var p = Prefs.shared
    @State private var showSettings = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            ARPreview(session: e.session).ignoresSafeArea().opacity(p.dark ? 0 : 1)
            BoxesOverlay(boxes: e.boxes).ignoresSafeArea().opacity(p.dark ? 0 : 1)
            TapArea(label: p.en ? "Tap anywhere to hear what is in front of you" : "المس أي مكان عشان تعرف إيه اللي قدامك") { e.describeNow() }
                .ignoresSafeArea()
            VStack(spacing: 12) {
                HStack(alignment: .top) {
                    Button { showSettings = true } label: {
                        Image(systemName: "gearshape.fill").font(.title2).foregroundColor(.white).padding(12)
                            .background(Color.black.opacity(0.45)).clipShape(Circle())
                    }
                    .accessibilityLabel(p.en ? "Settings, for the family" : "الإعدادات، للأسرة")
                    Spacer()
                    VStack(alignment: .trailing, spacing: 2) {
                        Text("نور وايز").font(.system(size: 30, weight: .bold)).foregroundColor(.white)
                        Text("NoorWayz · " + e.engineName).font(.caption2).foregroundColor(.gray)
                        if e.isRecording { Text("● REC").font(.caption.bold()).foregroundColor(.red) }
                    }
                    .padding(10).background(Color.black.opacity(0.45)).cornerRadius(12)
                    .accessibilityHidden(true)
                }
                Spacer()
                if !e.lastSaid.isEmpty {
                    Text(e.lastSaid).font(.system(size: 24, weight: .semibold)).foregroundColor(.white)
                        .multilineTextAlignment(.center).padding(14)
                        .background(Color.black.opacity(0.6)).cornerRadius(16)
                        .allowsHitTesting(false).accessibilityHidden(true)
                }
                Text(p.en ? "SOS · press and hold" : "استغاثة · اضغط مطوّل")
                    .font(.system(size: 24, weight: .bold)).foregroundColor(.white)
                    .frame(maxWidth: .infinity).padding(.vertical, 22)
                    .background(Color(red: 0.8, green: 0.1, blue: 0.15)).cornerRadius(18)
                    .onLongPressGesture(minimumDuration: 1.2) { e.sos() }
                    .accessibilityLabel(p.en ? "Emergency" : "استغاثة")
                    .accessibilityHint(p.en ? "Double tap to message and call your family" : "اضغط مرتين عشان تبعت لأسرتك وتكلمهم")
                    .accessibilityAddTraits(.isButton)
                    .accessibilityAction { e.sos() }
            }
            .padding()
        }
        .sheet(isPresented: $showSettings) { SettingsView() }
        .onAppear { e.start() }
        .statusBarHidden(true)
    }
}

/// for the family: set once
struct SettingsView: View {
    @ObservedObject var p = Prefs.shared
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationView {
            Form {
                Section(header: Text("الصوت · Voice")) {
                    Picker("اللغة · Language", selection: $p.lang) {
                        Text("عربي").tag("ar"); Text("English").tag("en")
                    }
                    VStack(alignment: .leading) {
                        Text("سرعة الكلام · Speech rate  \(String(format: "%.1f", p.rate))")
                        Slider(value: $p.rate, in: 0.6...1.6, step: 0.1)
                    }
                    Toggle("وصف هادي للأشياء الجديدة · Calm narration", isOn: $p.narrate)
                    Toggle("صفارة لما يقرب من حاجة · Proximity beeps", isOn: $p.beeps)
                }
                Section(header: Text("التسجيل للأسرة · Family recording"), footer: Text("الفيديوهات في تطبيق الملفات ← على الآيفون ← NoorWayz. Videos are in Files → On My iPhone → NoorWayz.")) {
                    Toggle("تسجيل فيديو طول اليوم · Record all day", isOn: $p.record)
                    Toggle("الصوت مع الفيديو · Record sound (next launch)", isOn: $p.audio)
                    Stepper("أقصى مساحة · Storage cap: \(Int(p.capGB)) GB", value: $p.capGB, in: 2...64, step: 2)
                }
                Section(header: Text("الاستغاثة · SOS")) {
                    TextField("اسم المستخدم · User name", text: $p.name)
                    TextField("رقم الأسرة · Family phone", text: $p.phone).keyboardType(.phonePad)
                }
                Section {
                    Toggle("شاشة سودا لتوفير البطارية · Dark screen", isOn: $p.dark)
                }
            }
            .navigationTitle("نور وايز · NoorWayz")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("تم · Done") { dismiss() } } }
        }
    }
}
