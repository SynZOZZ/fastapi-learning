import Foundation
import AVFoundation
import CoreImage
import Photos

/// Day-long safety recording for the family: 5-minute H.264 segments with the yellow object labels
/// drawn in, sound included. Files are in the Files app → On My iPhone → NoorWayz → NoorWayz.
/// Clips around an emergency or a hard jolt are marked _ALERT, kept, and also saved to Photos.
final class SegmentRecorder {
    static let size = CGSize(width: 720, height: 960)
    private let q = DispatchQueue(label: "nw.writer", qos: .utility)
    private let lock = NSLock()
    private var _active = false
    private var busy = false
    var active: Bool { lock.lock(); defer { lock.unlock() }; return _active }
    var withAudio = true
    var capGB: Double = 8

    private var writer: AVAssetWriter?
    private var vin: AVAssetWriterInput?
    private var ain: AVAssetWriterInput?
    private var adaptor: AVAssetWriterInputPixelBufferAdaptor?
    private var segStart: Double = 0
    private var url: URL?
    private var csv: FileHandle?
    private var protect = false
    private var audioFormat: CMFormatDescription?
    private let ci = CIContext(options: [.cacheIntermediates: false])

    static var dir: URL {
        let d = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("NoorWayz", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    func begin() { lock.lock(); _active = true; lock.unlock() }
    func end() { lock.lock(); _active = false; lock.unlock(); q.async { self.finish() } }
    func markAlert() { q.async { self.protect = true } }
    func cut() { q.async { self.finish() } }

    /// camera frame (ARKit, landscape YCbCr) + the current label overlay
    func frame(_ pb: CVPixelBuffer, time: Double, overlay: CGImage?) {
        guard active else { return }
        lock.lock(); if busy { lock.unlock(); return }; busy = true; lock.unlock()
        q.async {
            defer { self.lock.lock(); self.busy = false; self.lock.unlock() }
            if self.writer == nil { self.startWriter(time) }
            else if time - self.segStart >= 300 { self.finish(); self.startWriter(time) }
            guard let vin = self.vin, let ad = self.adaptor, vin.isReadyForMoreMediaData,
                  let pool = ad.pixelBufferPool else { return }
            var out: CVPixelBuffer?
            CVPixelBufferPoolCreatePixelBuffer(nil, pool, &out)
            guard let o = out else { return }
            var img = CIImage(cvPixelBuffer: pb).oriented(.right)
            let s = SegmentRecorder.size.width / img.extent.width
            img = img.transformed(by: CGAffineTransform(scaleX: s, y: s))
            img = img.transformed(by: CGAffineTransform(translationX: -img.extent.minX, y: -img.extent.minY))
            if let ov = overlay { img = CIImage(cgImage: ov).composited(over: img) }
            self.ci.render(img, to: o)
            ad.append(o, withPresentationTime: CMTime(seconds: time, preferredTimescale: 600))
        }
    }

    func audio(_ sb: CMSampleBuffer) {
        q.async {
            if self.audioFormat == nil { self.audioFormat = CMSampleBufferGetFormatDescription(sb) }
            guard self.writer != nil, let ain = self.ain, ain.isReadyForMoreMediaData else { return }
            let t = CMSampleBufferGetPresentationTimeStamp(sb).seconds
            if t < self.segStart { return }
            ain.append(sb)
        }
    }

    func log(_ line: String) {
        q.async { if let h = self.csv, let d = (line + "\n").data(using: .utf8) { h.write(d) } }
    }

    private func stamp() -> String {
        let f = DateFormatter(); f.dateFormat = "yyyy-MM-dd_HH-mm-ss"; f.locale = Locale(identifier: "en_US_POSIX")
        return f.string(from: Date())
    }

    private func startWriter(_ time: Double) {
        let name = "noorwayz_\(stamp())"
        let u = SegmentRecorder.dir.appendingPathComponent(name + ".mp4")
        guard let w = try? AVAssetWriter(outputURL: u, fileType: .mp4) else { return }
        let vs: [String: Any] = [
            AVVideoCodecKey: AVVideoCodecType.h264,
            AVVideoWidthKey: Int(SegmentRecorder.size.width), AVVideoHeightKey: Int(SegmentRecorder.size.height),
            AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: 2_000_000, AVVideoMaxKeyFrameIntervalKey: 30]
        ]
        let v = AVAssetWriterInput(mediaType: .video, outputSettings: vs)
        v.expectsMediaDataInRealTime = true
        let ad = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: v, sourcePixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: Int(SegmentRecorder.size.width),
            kCVPixelBufferHeightKey as String: Int(SegmentRecorder.size.height)])
        guard w.canAdd(v) else { return }
        w.add(v)
        var a: AVAssetWriterInput? = nil
        if withAudio, let fmt = audioFormat, let asbd = CMAudioFormatDescriptionGetStreamBasicDescription(fmt)?.pointee {
            let st: [String: Any] = [AVFormatIDKey: kAudioFormatMPEG4AAC,
                                     AVNumberOfChannelsKey: Int(min(2, max(1, asbd.mChannelsPerFrame))),
                                     AVSampleRateKey: asbd.mSampleRate, AVEncoderBitRateKey: 64000]
            let ai = AVAssetWriterInput(mediaType: .audio, outputSettings: st, sourceFormatHint: fmt)
            ai.expectsMediaDataInRealTime = true
            if w.canAdd(ai) { w.add(ai); a = ai }
        }
        guard w.startWriting() else { return }
        w.startSession(atSourceTime: CMTime(seconds: time, preferredTimescale: 600))
        writer = w; vin = v; ain = a; adaptor = ad; segStart = time; url = u; protect = false
        let cu = SegmentRecorder.dir.appendingPathComponent(name + ".csv")
        FileManager.default.createFile(atPath: cu.path, contents: "time,lat,lon,seen\n".data(using: .utf8))
        csv = try? FileHandle(forWritingTo: cu); csv?.seekToEndOfFile()
    }

    private func finish() {
        guard let w = writer, let u = url else { return }
        let keep = protect
        vin?.markAsFinished(); ain?.markAsFinished()
        writer = nil; vin = nil; ain = nil; adaptor = nil; url = nil
        try? csv?.close(); csv = nil
        let cap = capGB
        w.finishWriting {
            var final = u
            if keep {
                let n = u.deletingPathExtension().lastPathComponent + "_ALERT"
                let nu = u.deletingLastPathComponent().appendingPathComponent(n + ".mp4")
                if (try? FileManager.default.moveItem(at: u, to: nu)) != nil { final = nu }
                let c0 = u.deletingPathExtension().appendingPathExtension("csv")
                try? FileManager.default.moveItem(at: c0, to: nu.deletingPathExtension().appendingPathExtension("csv"))
                PHPhotoLibrary.requestAuthorization(for: .addOnly) { st in
                    guard st == .authorized || st == .limited else { return }
                    PHPhotoLibrary.shared().performChanges({ PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: final) }, completionHandler: nil)
                }
            }
            SegmentRecorder.enforceCap(gb: cap)
        }
    }

    /// keep within the storage cap: delete the oldest ordinary clips first, never the _ALERT ones
    static func enforceCap(gb: Double) {
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.fileSizeKey, .creationDateKey]) else { return }
        let vids = files.filter { $0.pathExtension == "mp4" }.compactMap { u -> (URL, Int, Date)? in
            let r = try? u.resourceValues(forKeys: [.fileSizeKey, .creationDateKey])
            return (u, r?.fileSize ?? 0, r?.creationDate ?? Date())
        }.sorted { $0.2 < $1.2 }
        var total = vids.reduce(0) { $0 + $1.1 }
        let cap = Int(gb * 1_073_741_824)
        for (u, s, _) in vids where total > cap && !u.lastPathComponent.contains("_ALERT") {
            try? fm.removeItem(at: u)
            try? fm.removeItem(at: u.deletingPathExtension().appendingPathExtension("csv"))
            total -= s
        }
    }
}
