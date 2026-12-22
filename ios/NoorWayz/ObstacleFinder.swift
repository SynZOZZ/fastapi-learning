import Foundation

/// kind: 0 = something, 1 = wall, 2 = pole/column. Box in 0..1 of the upright frame.
struct Obstacle { var dist: Float; var kind: Int; var x: Float; var y: Float; var w: Float; var h: Float; var pos: Int }

/// Finds ANY obstacle in the walking path from a metric depth map (LiDAR or the depth model):
/// walls, lamp posts, columns, doors, trees… Uses the phone's tilt to tell the floor apart from
/// things standing on it, and warns when the floor drops away (stairs, kerb).
final class ObstacleFinder {
    static let camH: Float = 1.3          // phone held at chest height, metres
    private(set) var dropAhead = false
    private var scale: Float = 1          // self-calibration for the depth model (not needed for LiDAR)

    private func median(_ a: inout [Float]) -> Float { a.sort(); return a[a.count / 2] }

    func analyse(_ input: [Float], W: Int, H: Int, f: Float, pitchDeg: Float, calibrate: Bool) -> Obstacle? {
        let q = W * H
        guard input.count >= q, W > 4, H > 4 else { return nil }
        var d = input
        let pitch = pitchDeg * .pi / 180
        var gz = [Float](repeating: .infinity, count: H)       // where the floor should be, row by row
        for y in 0..<H {
            let a = atan((Float(y) - Float(H) / 2) / f)
            let below = pitch + a
            if below > 0.07 { gz[y] = (ObstacleFinder.camH / sin(below)) * cos(a) }
        }
        let x0 = Int(Float(W) * 0.25), x1 = Int(Float(W) * 0.75)

        // 0) calibrate on the floor just ahead: the ratio must agree on two bands of rows
        if calibrate {
            var r1: [Float] = [], r2: [Float] = []
            let ya = Int(Float(H) * 0.78), yb = Int(Float(H) * 0.87), yc = Int(Float(H) * 0.97)
            for y in ya..<yc where gz[y].isFinite {
                for x in x0..<x1 {
                    let r = gz[y] / max(0.05, d[y * W + x])
                    if y < yb { r1.append(r) } else { r2.append(r) }
                }
            }
            if r1.count > 50 && r2.count > 50 {
                let m1 = median(&r1), m2 = median(&r2), m = (m1 + m2) / 2
                if m >= 0.6 && m <= 1.7 && abs(m1 - m2) / m < 0.15 { scale = min(1.7, max(0.6, 0.92 * scale + 0.08 * m)) }
            }
            if scale != 1 { for i in 0..<q { d[i] *= scale } }
        }

        // 1) pixels standing above the floor within 2.5 m
        var obs = [Bool](repeating: false, count: q)
        for y in 0..<H {
            let g = gz[y]
            for x in 0..<W {
                let i = y * W + x, z = d[i]
                obs[i] = z > 0.05 && z < 2.5 && z < 0.72 * g
            }
        }

        // 2) the floor drops away on the lower rows: stairs going down, a kerb, a hole
        var valid = 0, deep = 0
        for y in Int(Float(H) * 0.72)..<Int(Float(H) * 0.95) where gz[y].isFinite && gz[y] <= 4 {
            for x in x0..<x1 {
                let z = d[y * W + x]
                guard z > 0.05 else { continue }
                valid += 1
                if z > 1.6 * gz[y] && z - gz[y] > 0.5 { deep += 1 }
            }
        }
        dropAhead = valid > 150 && Float(deep) > Float(valid) * 0.45

        // 3) the walking corridor straight ahead
        let y0 = Int(Float(H) * 0.06), y1 = Int(Float(H) * 0.92)
        var near: [Float] = []; var tot = 0; var sx: Float = 0
        near.reserveCapacity(q / 4)
        for y in y0..<y1 { for x in x0..<x1 { tot += 1; let i = y * W + x; if obs[i] { near.append(d[i]); sx += Float(x) } } }
        if Float(near.count) < Float(tot) * 0.04 { return nil }
        near.sort()
        let dist = near[Int(Float(near.count) * 0.15)]

        // 4) shape at that distance → wall, pole or "something"
        var bx0 = W, by0 = H, bx1 = -1, by1 = -1, cnt = 0
        let lim = dist + 0.45
        for y in 0..<H { for x in 0..<W {
            let i = y * W + x
            if obs[i] && d[i] < lim { cnt += 1; bx0 = min(bx0, x); bx1 = max(bx1, x); by0 = min(by0, y); by1 = max(by1, y) }
        } }
        if bx1 < 0 { return nil }
        let bw = Float(bx1 - bx0 + 1) / Float(W), bh = Float(by1 - by0 + 1) / Float(H)
        let fill = Float(cnt) / (Float(bx1 - bx0 + 1) * Float(by1 - by0 + 1))
        let kind = (bw > 0.6 && bh > 0.35 && fill > 0.5) ? 1 : ((bw < 0.32 && bh > 0.45) ? 2 : 0)
        let cx = sx / Float(near.count) / Float(W)
        let pos = cx < 0.42 ? 0 : (cx > 0.58 ? 2 : 1)
        return Obstacle(dist: dist, kind: kind, x: Float(bx0) / Float(W), y: Float(by0) / Float(H), w: bw, h: bh, pos: pos)
    }
}
