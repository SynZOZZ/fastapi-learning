import Foundation

struct Det { var x: Float; var y: Float; var w: Float; var h: Float; var s: Float; var c: Int }

/// Light IoU tracker: stable ids, smoothed boxes, distance, approach speed (time to collision) and an
/// alert level — 0 nothing, 1 near (gentle notice), 2 danger. Boxes are in upright image pixels.
final class Track {
    let id: Int; let cls: Int
    var x: Float, y: Float, w: Float, h: Float
    var hits = 1
    var last: Double = 0
    var dist: Float = 99
    var pos = 1
    var rate: Float = 0
    var ttc: Float = .infinity
    var level = 0
    var rawSince: Double = 0
    var spoken = 0
    var calmSince: Double = 0
    var muted = false
    var mutedDist: Float = 0
    var name: String { Labels.EN[cls] }
    var vehicle: Bool { Labels.VEHICLES.contains(name) }
    init(id: Int, cls: Int, x: Float, y: Float, w: Float, h: Float) { self.id = id; self.cls = cls; self.x = x; self.y = y; self.w = w; self.h = h }
}

final class Tracker {
    private var nextId = 1
    private(set) var tracks: [Track] = []

    /// f = focal length in upright pixels (from the camera's intrinsics)
    func update(_ dets: [Det], W: Float, H: Float, now: Double, f: Float) -> [Track] {
        var used = [Bool](repeating: false, count: dets.count)
        for t in tracks {
            var best = -1; var bi: Float = 0.25
            for (i, d) in dets.enumerated() where !used[i] && d.c == t.cls {
                let v = iou(t.x, t.y, t.w, t.h, d.x, d.y, d.w, d.h)
                if v > bi { bi = v; best = i }
            }
            if best >= 0 {
                used[best] = true
                let d = dets[best]
                let dt = Float(now - t.last)
                if dt >= 0.01 && dt <= 0.6 {
                    let r = (log(max(1, d.h)) - log(max(1, t.h))) / dt
                    t.rate = 0.6 * t.rate + 0.4 * r
                }
                let a: Float = 0.55
                t.x += a * (d.x - t.x); t.y += a * (d.y - t.y); t.w += a * (d.w - t.w); t.h += a * (d.h - t.h)
                t.hits += 1; t.last = now
            }
        }
        for (i, d) in dets.enumerated() where !used[i] {
            let t = Track(id: nextId, cls: d.c, x: d.x, y: d.y, w: d.w, h: d.h); t.last = now
            nextId += 1; tracks.append(t)
        }
        tracks.removeAll { now - $0.last > 0.7 }

        for t in tracks {
            var dist = (Labels.HEIGHT[t.name] ?? 0.5) * f / max(1, t.h)
            let area = (t.w * t.h) / (W * H)
            if area > 0.35 { dist = min(dist, 0.7) } else if area > 0.2 { dist = min(dist, 1.2) }
            t.dist = min(30, max(0.3, dist))
            let cx = (t.x + t.w / 2) / W
            t.pos = cx < 0.33 ? 0 : (cx > 0.67 ? 2 : 1)
            t.ttc = t.rate > 0.08 ? 1 / t.rate : .infinity
            let l = t.x / W, r = (t.x + t.w) / W
            let inPath = r > 0.3 && l < 0.7
            var raw = 0
            if t.hits < 2 { raw = 0 }
            else if t.vehicle && (t.dist < 4 || (t.ttc < 2.5 && t.dist < 12)) { raw = 2 }
            else if t.vehicle && t.dist < 8 { raw = 1 }
            else if inPath && (t.dist < 0.9 || (t.ttc < 1.5 && t.dist < 2.5)) { raw = 2 }
            else if inPath && t.dist < 1.8 { raw = 1 }
            if raw >= t.level { t.level = raw; t.rawSince = 0 }
            else { if t.rawSince == 0 { t.rawSince = now }; if now - t.rawSince > 0.5 { t.level = raw; t.rawSince = 0 } }
            if t.level > 0 && t.ttc == .infinity {
                if t.calmSince == 0 { t.calmSince = now }
                if !t.muted && now - t.calmSince > 6 { t.muted = true; t.mutedDist = t.dist }
            } else { t.calmSince = 0 }
            if t.muted && (t.dist < t.mutedDist * 0.7 || t.level == 0) { t.muted = false; t.calmSince = 0 }
        }
        return tracks.filter { $0.hits >= 2 }.sorted { $0.dist < $1.dist }
    }

    private func iou(_ ax: Float, _ ay: Float, _ aw: Float, _ ah: Float, _ bx: Float, _ by: Float, _ bw: Float, _ bh: Float) -> Float {
        let x1 = max(ax, bx), y1 = max(ay, by), x2 = min(ax + aw, bx + bw), y2 = min(ay + ah, by + bh)
        let i = max(0, x2 - x1) * max(0, y2 - y1)
        return i / (aw * ah + bw * bh - i + 1e-6)
    }
}
