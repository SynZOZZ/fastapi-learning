import Foundation
import ARKit
import Vision
import CoreML
import AVFoundation
import CoreLocation
import CoreMotion
import UIKit
import MessageUI

struct UIBox: Identifiable { let id: String; let x: CGFloat; let y: CGFloat; let w: CGFloat; let h: CGFloat; let label: String; let level: Int }

/// Confidence / overlap thresholds for the YOLO11s CoreML model (its NMS stage takes them as inputs)
final class Thresholds: NSObject, MLFeatureProvider {
    var featureNames: Set<String> { ["iouThreshold", "confidenceThreshold"] }
    func featureValue(for name: String) -> MLFeatureValue? {
        if name == "iouThreshold" { return MLFeatureValue(double: 0.45) }
        if name == "confidenceThreshold" { return MLFeatureValue(double: 0.40) }
        return nil
    }
}

/// Smoothed state of the nearest obstacle from depth (LiDAR or the depth model)
struct DSnap { let dist: Float; let kind: Int; let x: Float; let y: Float; let w: Float; let h: Float
               let pos: Int; let level: Int; let ttc: Float; let muted: Bool; let at: Double }

/// The whole guide: ARKit camera (+ LiDAR depth on Pro iPhones), YOLO11s on the Neural Engine,
/// the depth model on other iPhones, tracking, collision alerts, calm narration, recording and SOS.
final class Engine: NSObject, ObservableObject, ARSessionDelegate, CLLocationManagerDelegate, MFMessageComposeViewControllerDelegate {
    static let shared = Engine()
    let session = ARSession()
    @Published var boxes: [UIBox] = []
    @Published var engineName = "…"
    @Published var lastSaid = ""
    @Published var isRecording = false

    private var prefs: Prefs { Prefs.shared }
    private let speech = Speech()
    private let beeper = Beeper()
    let recorder = SegmentRecorder()
    private let tracker = Tracker()
    private let finder = ObstacleFinder()

    private let aq = DispatchQueue(label: "nw.ar", qos: .userInitiated)       // ARKit delegate
    private let vq = DispatchQueue(label: "nw.vision", qos: .userInitiated)   // YOLO + tracking + alerts
    private let dq = DispatchQueue(label: "nw.depth", qos: .userInitiated)    // depth → obstacles
    private var yolo: VNCoreMLModel?
    private var depthNet: VNCoreMLModel?
    private var lidar = false
    private var started = false

    // aq state
    private var busy = false, depthBusy = false
    private var lastDet: Double = 0, lastDepth: Double = 0, lastRec: Double = 0
    private var detInterval: Double = 1.0 / 15

    // vq state
    private var depthSnap: DSnap?
    private var lastList: [Track] = []
    private var spokeCls: [Int: Double] = [:]
    private var quietUntil: Double = 0
    private var dSpoken = 0, dZero: Double = 0
    private var toldId = Set<Int>(), toldCls: [String: Double] = [:]
    private var lastTalk: Double = 0
    private var lastLog: Double = 0
    private var dropHits = 0, dropSaid: Double = 0

    // dq state (depth smoothing)
    private var dDist: Float = 99, dRate: Float = 0, dLast: Double = 0, dHits = 0, dMiss = 0
    private var dLevel = 0, dLowSince: Double = 0, dCalm: Double = 0, dMuted = false, dMutedDist: Float = 0

    private let overlayLock = NSLock()
    private var overlayImg: CGImage?

    private let loc = CLLocationManager()
    private var lastLocation: CLLocation?
    private let motion = CMMotionManager()
    private var lastJolt: Double = 0
    private var pendingPhone = ""

    private var en: Bool { prefs.en }
    private func now() -> Double { ProcessInfo.processInfo.systemUptime }

    // ================= start =================
    func start() {
        guard !started else { return }
        started = true
        AVCaptureDevice.requestAccess(for: .video) { _ in
            AVAudioSession.sharedInstance().requestRecordPermission { _ in
                DispatchQueue.main.async { self.boot() }
            }
        }
    }

    private func boot() {
        let s = AVAudioSession.sharedInstance()
        try? s.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetoothA2DP, .mixWithOthers])
        try? s.setActive(true)
        beeper.start()
        loc.delegate = self
        loc.requestWhenInUseAuthorization()
        loc.desiredAccuracy = kCLLocationAccuracyBest
        loc.startUpdatingLocation()
        startMotion()
        NotificationCenter.default.addObserver(forName: ProcessInfo.thermalStateDidChangeNotification, object: nil, queue: nil) { [weak self] _ in
            guard let self = self else { return }
            let st = ProcessInfo.processInfo.thermalState
            let iv: Double = st == .critical ? 0.33 : (st == .serious ? 0.15 : 1.0 / 15)
            self.aq.async { self.detInterval = iv }
        }
        runAR()
        DispatchQueue.global(qos: .userInitiated).async { self.loadModels() }
        recorder.withAudio = prefs.audio
        recorder.capGB = prefs.capGB
        setRecording(prefs.record)
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) {
            let rec = self.prefs.record
            self.say(self.en ? "Hi, I'm NoorWayz and I'm with you. I'll let you know if something gets close. Tap the screen any time to hear what's in front of you." + (rec ? " Recording is on so your family can check in." : "")
                             : "أهلاً بيك، أنا نور وايز ومعاك. هنبهك لو فيه حاجة قريبة منك. ولو عايز تعرف إيه اللي قدامك، المس الشاشة." + (rec ? " والتسجيل شغال عشان أسرتك تطمن عليك." : ""),
                     urgent: true)
            self.vq.async { self.lastTalk = self.now() }
        }
    }

    private func runAR() {
        let c = ARWorldTrackingConfiguration()
        if let f = ARWorldTrackingConfiguration.supportedVideoFormats.first(where: { $0.framesPerSecond == 30 && $0.imageResolution.width == 1920 }) {
            c.videoFormat = f
        }
        if ARWorldTrackingConfiguration.supportsFrameSemantics(.smoothedSceneDepth) {
            c.frameSemantics.insert(.smoothedSceneDepth); lidar = true
        } else if ARWorldTrackingConfiguration.supportsFrameSemantics(.sceneDepth) {
            c.frameSemantics.insert(.sceneDepth); lidar = true
        }
        c.providesAudioData = prefs.record && prefs.audio
        c.planeDetection = []
        session.delegate = self
        session.delegateQueue = aq
        session.run(c)
    }

    private func loadModels() {
        let cfg = MLModelConfiguration(); cfg.computeUnits = .all
        var name = ""
        if let u = Bundle.main.url(forResource: "yolo11s", withExtension: "mlmodelc"),
           let m = try? MLModel(contentsOf: u, configuration: cfg), let v = try? VNCoreMLModel(for: m) {
            v.featureProvider = Thresholds()
            yolo = v; name = "YOLO11s · Neural Engine"
        } else { name = "YOLO missing" }
        if lidar { name += " + LiDAR" }
        else if let u = Bundle.main.url(forResource: "depth", withExtension: "mlmodelc"),
                let m = try? MLModel(contentsOf: u, configuration: cfg), let v = try? VNCoreMLModel(for: m) {
            depthNet = v; name += " + Depth V2"
        }
        DispatchQueue.main.async { self.engineName = name }
    }

    func setRecording(_ on: Bool) {
        if on { recorder.begin() } else { recorder.end() }
        DispatchQueue.main.async { self.isRecording = on }
    }

    // ================= ARKit frames (aq) =================
    func session(_ session: ARSession, didUpdate frame: ARFrame) {
        let t = frame.timestamp
        let pb = frame.capturedImage
        let cam = frame.camera
        let fx = Float(cam.intrinsics[0][0])
        let resW = Float(cam.imageResolution.width)          // sensor width = upright height
        let c2 = cam.transform.columns.2
        let pitch = asin(max(-1, min(1, c2.y))) * 180 / .pi   // degrees the camera looks below the horizon

        if !busy && t - lastDet >= detInterval, let y = yolo {
            busy = true; lastDet = t
            vq.async {
                self.detect(pb, model: y, fx: fx, resW: resW, t: t)
                self.aq.async { self.busy = false }
            }
        }

        if !depthBusy && t - lastDepth >= 0.15 {
            if let sd = frame.smoothedSceneDepth ?? frame.sceneDepth {
                lastDepth = t; depthBusy = true
                let up = uprightDepth(sd.depthMap)
                let fD = fx * Float(up.H) / resW
                dq.async {
                    let o = self.finder.analyse(up.d, W: up.W, H: up.H, f: fD, pitchDeg: pitch, calibrate: false)
                    self.updateDepth(o, drop: self.finder.dropAhead, t: t)
                    self.aq.async { self.depthBusy = false }
                }
            } else if let dn = depthNet {
                lastDepth = t; depthBusy = true
                dq.async {
                    if let m = self.runDepthNet(pb, dn) {
                        let fD = fx * Float(m.H) / resW
                        let o = self.finder.analyse(m.d, W: m.W, H: m.H, f: fD, pitchDeg: pitch, calibrate: true)
                        self.updateDepth(o, drop: self.finder.dropAhead, t: t)
                    }
                    self.aq.async { self.depthBusy = false }
                }
            }
        }

        if recorder.active && t - lastRec >= 1.0 / 15 {
            lastRec = t
            overlayLock.lock(); let ov = overlayImg; overlayLock.unlock()
            recorder.frame(pb, time: t, overlay: ov)
        }
    }

    func session(_ session: ARSession, didOutputAudioSampleBuffer audioSampleBuffer: CMSampleBuffer) {
        if recorder.active { recorder.audio(audioSampleBuffer) }
    }

    /// LiDAR depth comes in sensor orientation (landscape): turn it upright for a phone held in portrait
    private func uprightDepth(_ pb: CVPixelBuffer) -> (d: [Float], W: Int, H: Int) {
        CVPixelBufferLockBaseAddress(pb, .readOnly); defer { CVPixelBufferUnlockBaseAddress(pb, .readOnly) }
        let wr = CVPixelBufferGetWidth(pb), hr = CVPixelBufferGetHeight(pb), rb = CVPixelBufferGetBytesPerRow(pb)
        guard let base = CVPixelBufferGetBaseAddress(pb) else { return ([], 0, 0) }
        let W = hr, H = wr
        var out = [Float](repeating: 0, count: W * H)
        for uy in 0..<H {
            for ux in 0..<W {
                let ry = hr - 1 - ux, rx = uy
                let row = base.advanced(by: ry * rb).assumingMemoryBound(to: Float32.self)
                out[uy * W + ux] = row[rx]
            }
        }
        return (out, W, H)
    }

    private func runDepthNet(_ pb: CVPixelBuffer, _ dn: VNCoreMLModel) -> (d: [Float], W: Int, H: Int)? {
        let req = VNCoreMLRequest(model: dn); req.imageCropAndScaleOption = .scaleFill
        try? VNImageRequestHandler(cvPixelBuffer: pb, orientation: .right, options: [:]).perform([req])
        guard let ob = req.results?.first as? VNCoreMLFeatureValueObservation, let a = ob.featureValue.multiArrayValue else { return nil }
        let sh = a.shape.map { $0.intValue }
        guard sh.count >= 2 else { return nil }
        let H = sh[sh.count - 2], W = sh[sh.count - 1], n = W * H
        guard a.count >= n else { return nil }
        var d = [Float](repeating: 0, count: n)
        if a.dataType == .float32 {
            let p = a.dataPointer.bindMemory(to: Float32.self, capacity: n)
            for i in 0..<n { d[i] = p[i] }
        } else {
            for i in 0..<n { d[i] = a[i].floatValue }
        }
        return (d, W, H)
    }

    // ================= depth smoothing (dq) =================
    private func updateDepth(_ o: Obstacle?, drop: Bool, t: Double) {
        let snap: DSnap?
        var clear = false
        if let o = o {
            dMiss = 0
            let dt = Float(t - dLast)
            if dHits > 0 && dt >= 0.05 && dt <= 1.2 {
                let r = (dDist - o.dist) / dt
                dRate = 0.5 * dRate + 0.5 * r
                dDist = 0.5 * dDist + 0.5 * o.dist
            } else { dDist = o.dist; dRate = 0 }
            dLast = t; dHits += 1
            let ttc: Float = dRate > 0.2 ? dDist / dRate : .infinity
            var raw = 0
            if dHits < 2 { raw = 0 }
            else if dDist < 1.1 || (ttc < 1.8 && dDist < 2.2) { raw = 2 }
            else if dDist < 1.9 { raw = 1 }
            if raw >= dLevel { dLevel = raw; dLowSince = 0 }
            else { if dLowSince == 0 { dLowSince = t }; if t - dLowSince > 0.6 { dLevel = raw; dLowSince = 0 } }
            if dLevel > 0 && ttc == .infinity {
                if dCalm == 0 { dCalm = t }
                if !dMuted && t - dCalm > 6 { dMuted = true; dMutedDist = dDist }
            } else { dCalm = 0 }
            if dMuted && (dDist < dMutedDist * 0.7 || dLevel == 0) { dMuted = false; dCalm = 0 }
            snap = DSnap(dist: dDist, kind: o.kind, x: o.x, y: o.y, w: o.w, h: o.h, pos: o.pos, level: dLevel, ttc: ttc, muted: dMuted, at: t)
        } else {
            dMiss += 1
            if dMiss >= 2 { dHits = 0; dLevel = 0; dMuted = false; dCalm = 0; clear = true }
            snap = nil
        }
        vq.async {
            if snap != nil || clear { self.depthSnap = snap }   // one missed reading keeps the last one
            self.updateDrop(drop, t: t)
        }
    }

    private func updateDrop(_ drop: Bool, t: Double) {
        dropHits = drop ? dropHits + 1 : 0
        if dropHits == 3 && t - dropSaid > 15 && t > quietUntil {
            dropSaid = t
            say(en ? "Heads up, the ground drops ahead. Maybe stairs or a kerb." : "خد بالك، الأرض نازلة قدامك. ممكن سلم أو رصيف.", urgent: !speech.isSpeaking)
            Haptics.warn()
            quietUntil = t + 3
        }
    }

    // ================= detection (vq) =================
    private func detect(_ pb: CVPixelBuffer, model: VNCoreMLModel, fx: Float, resW: Float, t: Double) {
        let req = VNCoreMLRequest(model: model)
        req.imageCropAndScaleOption = .scaleFill
        try? VNImageRequestHandler(cvPixelBuffer: pb, orientation: .right, options: [:]).perform([req])
        let W: Float = 480, H: Float = 640
        var dets: [Det] = []
        for case let o as VNRecognizedObjectObservation in req.results ?? [] {
            guard o.confidence >= 0.4, let l = o.labels.first, let c = Labels.EN.firstIndex(of: l.identifier) else { continue }
            let b = o.boundingBox
            dets.append(Det(x: Float(b.minX) * W, y: Float(1 - b.maxY) * H, w: Float(b.width) * W, h: Float(b.height) * H, s: o.confidence, c: c))
        }
        let list = tracker.update(dets, W: W, H: H, now: t, f: fx * H / resW)
        lastList = list
        let ds = depthSnap.flatMap { t - $0.at < 0.9 ? $0 : nil }
        let alerted = handleAlerts(list, ds, t)
        if !alerted { narrate(list, ds, t) }
        publish(list, ds, W: W, H: H, t: t)
    }

    /// true when an alert was just spoken
    private func handleAlerts(_ list: [Track], _ ds: DSnap?, _ t: Double) -> Bool {
        var mode = 0
        let covered = ds.map { d in list.contains { $0.level > 0 && abs($0.dist - d.dist) < 0.7 } } ?? false
        if let d = ds, d.level > 0, !covered, !d.muted { mode = d.level }
        if ds == nil || ds!.level == 0 { if dZero == 0 { dZero = t }; if t - dZero > 1.5 { dSpoken = 0 } } else { dZero = 0 }
        for tr in list {
            if tr.level == 0 && tr.dist > 2.5 { tr.spoken = 0 }
            if tr.muted || tr.level == 0 { continue }
            if tr.vehicle && tr.level == 1 { continue }
            mode = max(mode, tr.level)
        }
        beeper.mode = prefs.beeps ? mode : 0
        beeper.at = now()

        for tr in list.sorted(by: { $0.level != $1.level ? $0.level > $1.level : $0.dist < $1.dist }) {
            if tr.level <= tr.spoken { continue }
            let lvl = tr.level
            tr.spoken = lvl
            let gap: Double = lvl == 2 ? 4 : 10
            if t - (spokeCls[tr.cls] ?? 0) < gap { continue }
            if lvl == 1 && speech.isSpeaking { continue }
            spokeCls[tr.cls] = t
            let n = Labels.name(tr.cls, en: en), w = Labels.whereIs(tr.pos, en: en), f = Labels.far(tr.dist, en: en)
            let msg: String
            if en {
                if lvl == 2 && tr.vehicle { msg = "Careful! A \(n) \(w). Please stay where you are." }
                else if lvl == 2 && tr.ttc < 1.5 { msg = "Stop! There's a \(n) \(w), \(f)." }
                else if lvl == 2 { msg = "Careful, there's a \(n) \(w), \(f)." }
                else if tr.vehicle { msg = "Heads up, there's a \(n) \(w)." }
                else { msg = "Heads up, a \(n) \(w), \(f)." }
            } else {
                if lvl == 2 && tr.vehicle { msg = "حاسب! فيه \(n) \(w). خليك مكانك لحظة." }
                else if lvl == 2 && tr.ttc < 1.5 { msg = "اقف! فيه \(n) \(w)، \(f)." }
                else if lvl == 2 { msg = "حاسب، فيه \(n) \(w)، \(f)." }
                else if tr.vehicle { msg = "خد بالك، فيه \(n) \(w)." }
                else { msg = "خد بالك، فيه \(n) \(w)، \(f)." }
            }
            say(msg, urgent: true)
            if lvl == 2 { Haptics.warn() }
            quietUntil = t + 3.5
            return true
        }
        if let d = ds, !covered, d.level > dSpoken {
            let lvl = d.level
            dSpoken = lvl
            let key = -10 - d.kind
            let gap: Double = lvl == 2 ? 4 : 10
            if t - (spokeCls[key] ?? 0) >= gap && !(lvl == 1 && speech.isSpeaking) {
                spokeCls[key] = t
                let n = Labels.kind(d.kind, en: en), w = Labels.whereIs(d.pos, en: en), f = Labels.far(d.dist, en: en)
                let msg: String
                if en { msg = lvl == 2 ? (d.ttc < 1.5 ? "Stop! There's \(n) \(w), \(f)." : "Careful, there's \(n) \(w), \(f).") : "Heads up, \(n) \(w), \(f)." }
                else { msg = lvl == 2 ? (d.ttc < 1.5 ? "اقف! فيه \(n) \(w)، \(f)." : "حاسب، فيه \(n) \(w)، \(f).") : "خد بالك، فيه \(n) \(w)، \(f)." }
                say(msg, urgent: true)
                if lvl == 2 { Haptics.warn() }
                quietUntil = t + 3.5
                return true
            }
        }
        return false
    }

    private struct Thing { let name: String; let label: String; let dist: Float; let pos: Int; let level: Int; let id: Int? }
    private func things(_ list: [Track], _ ds: DSnap?) -> [Thing] {
        var out = list.map { Thing(name: $0.name, label: Labels.name($0.cls, en: en), dist: $0.dist, pos: $0.pos, level: $0.level, id: $0.id) }
        if let d = ds, !list.contains(where: { $0.level > 0 && abs($0.dist - d.dist) < 0.7 }) {
            out.append(Thing(name: ["obstacle", "wall", "pole"][d.kind], label: Labels.kind(d.kind, en: en), dist: d.dist, pos: d.pos, level: d.level, id: nil))
        }
        return out.sorted { $0.dist < $1.dist }
    }
    private func phrase(_ o: Thing) -> String {
        en ? "\(o.label.hasPrefix("a ") || o.label == "something" ? o.label : "a " + o.label) \(Labels.whereIs(o.pos, en: true)), \(Labels.far(o.dist, en: true))"
           : "فيه \(o.label) \(Labels.whereIs(o.pos, en: false))، \(Labels.far(o.dist, en: false))"
    }

    /// calm narration: each useful new thing once, never on top of other speech
    private func narrate(_ list: [Track], _ ds: DSnap?, _ t: Double) {
        guard prefs.narrate, !speech.isSpeaking, t >= quietUntil, t - lastTalk >= 5 else { return }
        let fresh = things(list, ds).filter { o in
            o.dist < 6 && (Labels.IMPORTANT.contains(o.name) || o.dist < 2.5) && o.level == 0
                && !(o.id.map { toldId.contains($0) } ?? false) && t - (toldCls[o.name] ?? 0) > 25
        }
        guard !fresh.isEmpty else { return }
        let pick = Array(fresh.prefix(2))
        say(pick.map(phrase).joined(separator: en ? ", and " : "، و"), urgent: false)
        lastTalk = t
        for o in pick { if let i = o.id { toldId.insert(i) }; toldCls[o.name] = t }
        if toldId.count > 500 { toldId.removeAll() }
    }

    /// a tap on the screen: what is in front of me right now?
    func describeNow() {
        Haptics.tap()
        vq.async {
            let t = self.now()
            let ds = self.depthSnap.flatMap { t - $0.at < 0.9 ? $0 : nil }
            let all = self.things(self.lastList, ds)
            if all.isEmpty {
                self.say(self.en ? "Nothing in front of you right now, the way is clear." : "مفيش حاجة قدامك دلوقتي، الطريق فاضي.", urgent: true); return
            }
            var s = all.prefix(3).map(self.phrase).joined(separator: self.en ? ", and " : "، و")
            if all.count > 3 { s += self.en ? ". And \(all.count - 3) more things around you." : ". وفيه \(all.count - 3) حاجات تانية حواليك." }
            self.say(s, urgent: true)
            self.lastTalk = t
            for o in all { if let i = o.id { self.toldId.insert(i) }; self.toldCls[o.name] = t }
        }
    }

    private func say(_ text: String, urgent: Bool) {
        DispatchQueue.main.async { self.lastSaid = text }
        speech.say(text, en: en, rate: prefs.rate, urgent: urgent)
    }

    // ================= screen + video overlay =================
    private func publish(_ list: [Track], _ ds: DSnap?, W: Float, H: Float, t: Double) {
        var items: [(CGRect, String, Int, String)] = list.prefix(12).map {
            (CGRect(x: CGFloat($0.x / W), y: CGFloat($0.y / H), width: CGFloat($0.w / W), height: CGFloat($0.h / H)),
             Labels.name($0.cls, en: en) + "  " + String(format: "%.1f", $0.dist) + (en ? " m" : " م"), $0.level, "t\($0.id)")
        }
        if let d = ds {
            items.append((CGRect(x: CGFloat(d.x), y: CGFloat(d.y), width: CGFloat(d.w), height: CGFloat(d.h)),
                          Labels.kindShort(d.kind, en: en) + "  " + String(format: "%.1f", d.dist) + (en ? " m" : " م"), d.level, "depth"))
        }
        let ui = items.map { UIBox(id: $0.3, x: $0.0.minX, y: $0.0.minY, w: $0.0.width, h: $0.0.height, label: $0.1, level: $0.2) }
        DispatchQueue.main.async { self.boxes = ui }

        if recorder.active {
            let img = drawOverlay(items.map { ($0.0, $0.1, $0.2) })
            overlayLock.lock(); overlayImg = img; overlayLock.unlock()
            if t - lastLog >= 1 {
                lastLog = t
                let f = ISO8601DateFormatter()
                let ll = lastLocation.map { String(format: "%.6f,%.6f", $0.coordinate.latitude, $0.coordinate.longitude) } ?? ","
                recorder.log("\(f.string(from: Date())),\(ll),\(items.map { $0.1.replacingOccurrences(of: ",", with: " ") }.joined(separator: " | "))")
            }
        }
    }

    private let stampFmt: DateFormatter = { let f = DateFormatter(); f.dateFormat = "yyyy-MM-dd  HH:mm:ss"; f.locale = Locale(identifier: "en_US_POSIX"); return f }()

    private func drawOverlay(_ items: [(CGRect, String, Int)]) -> CGImage? {
        let size = SegmentRecorder.size
        let fmt = UIGraphicsImageRendererFormat(); fmt.scale = 1; fmt.opaque = false
        let yellow = UIColor(red: 1, green: 0.83, blue: 0, alpha: 1), red = UIColor(red: 1, green: 0.3, blue: 0.37, alpha: 1)
        let stamp = "NoorWayz  " + stampFmt.string(from: Date())
        let img = UIGraphicsImageRenderer(size: size, format: fmt).image { ctx in
            let c = ctx.cgContext
            let lab: [NSAttributedString.Key: Any] = [.font: UIFont.boldSystemFont(ofSize: 22), .foregroundColor: UIColor.black]
            for (r0, label, lvl) in items {
                let r = CGRect(x: r0.minX * size.width, y: r0.minY * size.height, width: r0.width * size.width, height: r0.height * size.height)
                let col = lvl == 2 ? red : yellow
                c.setStrokeColor(col.cgColor); c.setLineWidth(4); c.stroke(r)
                let s = NSAttributedString(string: label, attributes: lab)
                let ts = s.size()
                let ty = r.minY < ts.height + 6 ? r.minY : r.minY - ts.height - 6
                c.setFillColor(col.cgColor); c.fill(CGRect(x: r.minX, y: ty, width: ts.width + 12, height: ts.height + 6))
                s.draw(at: CGPoint(x: r.minX + 6, y: ty + 3))
            }
            let st = NSAttributedString(string: stamp, attributes: [.font: UIFont.boldSystemFont(ofSize: 22), .foregroundColor: UIColor.white])
            let sz = st.size()
            c.setFillColor(UIColor(white: 0, alpha: 0.55).cgColor); c.fill(CGRect(x: 12, y: 12, width: sz.width + 16, height: sz.height + 10))
            st.draw(at: CGPoint(x: 20, y: 17))
        }
        return img.cgImage
    }

    // ================= safety: jolts, location, SOS =================
    private func startMotion() {
        guard motion.isDeviceMotionAvailable else { return }
        motion.deviceMotionUpdateInterval = 1.0 / 30
        motion.startDeviceMotionUpdates(to: OperationQueue()) { [weak self] m, _ in
            guard let self = self, let m = m else { return }
            let a = m.userAcceleration, r = m.rotationRate
            let acc = sqrt(a.x * a.x + a.y * a.y + a.z * a.z)            // in g
            let rot = sqrt(r.x * r.x + r.y * r.y + r.z * r.z) * 180 / .pi // °/s
            let t = self.now()
            if (acc > 1.25 || rot > 300) && t - self.lastJolt > 20 {
                self.lastJolt = t
                self.recorder.markAlert()
                self.say(self.en ? "Are you okay? If you need help, press and hold the red button and I will contact your family."
                                 : "إنت كويس؟ لو محتاج مساعدة، دوس مطوّل على الزرار الأحمر وهكلم أسرتك.", urgent: true)
                Haptics.warn()
            }
        }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) { lastLocation = locations.last }

    func sos() {
        DispatchQueue.main.async {
            Haptics.warn()
            self.recorder.markAlert()
            let phone = self.prefs.phone.filter { "+0123456789".contains($0) }
            if phone.isEmpty {
                self.say(self.en ? "No family number is saved yet. Ask your family to add it in settings." : "مفيش رقم أسرة متسجل. خلي حد من أسرتك يضيفه من الإعدادات.", urgent: true)
                return
            }
            self.say(self.en ? "Sending an emergency message to your family." : "ببعت رسالة استغاثة لأسرتك دلوقتي.", urgent: true)
            let name = self.prefs.name.isEmpty ? (self.en ? "NoorWayz user" : "مستخدم نور وايز") : self.prefs.name
            let w = self.lastLocation.map { "https://maps.google.com/?q=\($0.coordinate.latitude),\($0.coordinate.longitude)" } ?? (self.en ? "unknown" : "غير معروف")
            let body = self.en ? "EMERGENCY from NoorWayz: \(name) needs help. Location: \(w)"
                               : "استغاثة من نور وايز: \(name) محتاج مساعدة. الموقع: \(w)"
            self.pendingPhone = phone
            if MFMessageComposeViewController.canSendText(), let top = Engine.topVC() {
                let vc = MFMessageComposeViewController()
                vc.recipients = [phone]; vc.body = body; vc.messageComposeDelegate = self
                top.present(vc, animated: true)
            } else { self.call(phone) }
        }
    }

    func messageComposeViewController(_ controller: MFMessageComposeViewController, didFinishWith result: MessageComposeResult) {
        controller.dismiss(animated: true) { self.call(self.pendingPhone) }
    }

    private func call(_ p: String) { if let u = URL(string: "tel://\(p)") { UIApplication.shared.open(u) } }

    static func topVC() -> UIViewController? {
        let w = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap { $0.windows }.first { $0.isKeyWindow }
        var v = w?.rootViewController
        while let p = v?.presentedViewController { v = p }
        return v
    }
}
