import Foundation
import AVFoundation
import UIKit

/// Settings the family sets once (kept in UserDefaults).
final class Prefs: ObservableObject {
    static let shared = Prefs()
    private let d = UserDefaults.standard
    @Published var lang: String { didSet { d.set(lang, forKey: "lang") } }
    @Published var rate: Double { didSet { d.set(rate, forKey: "rate") } }
    @Published var narrate: Bool { didSet { d.set(narrate, forKey: "narrate") } }
    @Published var beeps: Bool { didSet { d.set(beeps, forKey: "beeps") } }
    @Published var record: Bool { didSet { d.set(record, forKey: "record"); Engine.shared.setRecording(record) } }
    @Published var audio: Bool { didSet { d.set(audio, forKey: "audio") } }
    @Published var capGB: Double { didSet { d.set(capGB, forKey: "capGB") } }
    @Published var dark: Bool { didSet { d.set(dark, forKey: "dark") } }
    @Published var name: String { didSet { d.set(name, forKey: "name") } }
    @Published var phone: String { didSet { d.set(phone, forKey: "phone") } }
    var en: Bool { lang == "en" }

    private init() {
        lang = d.string(forKey: "lang") ?? "ar"
        rate = d.object(forKey: "rate") as? Double ?? 1.0
        narrate = d.object(forKey: "narrate") as? Bool ?? true
        beeps = d.object(forKey: "beeps") as? Bool ?? true
        record = d.object(forKey: "record") as? Bool ?? true
        audio = d.object(forKey: "audio") as? Bool ?? true
        capGB = d.object(forKey: "capGB") as? Double ?? 8
        dark = d.object(forKey: "dark") as? Bool ?? false
        name = d.string(forKey: "name") ?? ""
        phone = d.string(forKey: "phone") ?? ""
    }
}

/// Friendly voice: Arabic by default. Every new sentence replaces the old one, so speech is never late.
final class Speech {
    private let synth = AVSpeechSynthesizer()
    private var voices: [Bool: AVSpeechSynthesisVoice] = [:]
    var isSpeaking: Bool { synth.isSpeaking }

    private func voice(_ en: Bool) -> AVSpeechSynthesisVoice? {
        if let v = voices[en] { return v }
        let all = AVSpeechSynthesisVoice.speechVoices().filter { $0.language.hasPrefix(en ? "en" : "ar") }
        let v = all.sorted { a, b in
            let pa = en ? (a.language == "en-US" ? 0 : 1) : (a.language == "ar-EG" ? 0 : 1)
            let pb = en ? (b.language == "en-US" ? 0 : 1) : (b.language == "ar-EG" ? 0 : 1)
            if pa != pb { return pa < pb }
            return a.quality.rawValue > b.quality.rawValue
        }.first ?? AVSpeechSynthesisVoice(language: en ? "en-US" : "ar-SA")
        voices[en] = v
        return v
    }

    func say(_ text: String, en: Bool, rate: Double, urgent: Bool) {
        DispatchQueue.main.async {
            if !urgent && self.synth.isSpeaking { return }
            if self.synth.isSpeaking { self.synth.stopSpeaking(at: .immediate) }
            let u = AVSpeechUtterance(string: text)
            u.voice = self.voice(en)
            u.rate = min(AVSpeechUtteranceMaximumSpeechRate, AVSpeechUtteranceDefaultSpeechRate * Float(rate))
            u.pitchMultiplier = 1.05
            self.synth.speak(u)
        }
    }
}

/// Parking-sensor style beeps: slow when near, fast when about to hit. Haptics with the fast beeps.
final class Beeper {
    private let engine = AVAudioEngine()
    private let node = AVAudioPlayerNode()
    private var soft: AVAudioPCMBuffer?
    private var sharp: AVAudioPCMBuffer?
    var mode = 0
    var at: Double = 0
    private var running = false

    private func tone(_ freq: Double, _ ms: Double, _ fmt: AVAudioFormat, _ amp: Float) -> AVAudioPCMBuffer? {
        let n = AVAudioFrameCount(fmt.sampleRate * ms / 1000)
        guard let b = AVAudioPCMBuffer(pcmFormat: fmt, frameCapacity: n), let ch = b.floatChannelData else { return nil }
        b.frameLength = n
        for i in 0..<Int(n) {
            let t = Double(i) / fmt.sampleRate
            let env = min(1.0, Double(i) / 200.0, Double(Int(n) - i) / 200.0)
            ch[0][i] = amp * Float(sin(2 * .pi * freq * t) * env)
        }
        return b
    }

    func start() {
        guard !running else { return }
        running = true
        guard let fmt = AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 1) else { return }
        engine.attach(node)
        engine.connect(node, to: engine.mainMixerNode, format: fmt)
        soft = tone(880, 45, fmt, 0.35)
        sharp = tone(1320, 70, fmt, 0.5)
        do { try engine.start(); node.play() } catch { return }
        let haptic = UIImpactFeedbackGenerator(style: .heavy)
        Thread {
            var n = 0
            while self.running {
                let m = (ProcessInfo.processInfo.systemUptime - self.at < 0.6) ? self.mode : 0
                switch m {
                case 2:
                    if let b = self.sharp { self.node.scheduleBuffer(b, completionHandler: nil) }
                    if n % 3 == 0 { DispatchQueue.main.async { haptic.impactOccurred() } }
                    n += 1; Thread.sleep(forTimeInterval: 0.23)
                case 1:
                    if let b = self.soft { self.node.scheduleBuffer(b, completionHandler: nil) }
                    n = 0; Thread.sleep(forTimeInterval: 0.85)
                default:
                    n = 0; Thread.sleep(forTimeInterval: 0.1)
                }
            }
        }.start()
    }
}

enum Haptics {
    static func warn() { DispatchQueue.main.async { UINotificationFeedbackGenerator().notificationOccurred(.warning) } }
    static func tap() { DispatchQueue.main.async { UIImpactFeedbackGenerator(style: .light).impactOccurred() } }
}
