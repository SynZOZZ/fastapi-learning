package com.yahia.yolosensor

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Light IoU tracker. Gives every object a stable id, smooths its box, estimates distance and
 * how fast it is approaching (time to collision), and decides an alert level:
 *   0 = nothing, 1 = near (gentle notice), 2 = danger (about to hit / vehicle closing in).
 * Boxes are in upright image pixels.
 */
class Tracker {
    class Track(val id: Int, val cls: Int, var x: Float, var y: Float, var w: Float, var h: Float) {
        var hits = 1
        var last = 0L
        var dist = 99f
        var pos = 1
        var rate = 0f            // d(ln height)/dt, >0 means getting closer
        var ttc = Float.POSITIVE_INFINITY
        var level = 0
        var rawSince = 0L        // when the raw level last went below the held level
        var spoken = 0           // highest level already announced for this track
        var calmSince = 0L       // standing still near something: mute beeps after a while
        var muted = false
        var mutedDist = 0f
        val name get() = Labels.EN[cls]
        val vehicle get() = name in Labels.VEHICLES
    }

    private var nextId = 1
    val tracks = ArrayList<Track>()

    fun update(dets: List<Detector.Det>, W: Int, H: Int, now: Long): List<Track> {
        val used = BooleanArray(dets.size)
        // greedy match: best IoU, same class
        for (t in tracks) {
            var best = -1; var bi = 0.25f
            for ((i, d) in dets.withIndex()) {
                if (used[i] || d.c != t.cls) continue
                val v = iou(t.x, t.y, t.w, t.h, d.x, d.y, d.w, d.h)
                if (v > bi) { bi = v; best = i }
            }
            if (best >= 0) {
                used[best] = true
                val d = dets[best]
                val dt = (now - t.last) / 1000f
                if (dt in 0.01f..0.6f) {
                    val r = (ln(max(1f, d.h)) - ln(max(1f, t.h))) / dt
                    t.rate = 0.6f * t.rate + 0.4f * r
                }
                val a = 0.55f   // EMA: smooth but responsive
                t.x += a * (d.x - t.x); t.y += a * (d.y - t.y); t.w += a * (d.w - t.w); t.h += a * (d.h - t.h)
                t.hits++; t.last = now
            }
        }
        for ((i, d) in dets.withIndex()) if (!used[i]) {
            tracks += Track(nextId++, d.c, d.x, d.y, d.w, d.h).also { it.last = now }
        }
        tracks.removeAll { now - it.last > 700 }

        val f = if (H >= W) H / 1.23f else H / 0.73f        // focal length from the camera's field of view
        for (t in tracks) {
            var dist = (Labels.HEIGHT[t.name] ?: 0.5f) * f / max(1f, t.h)
            // a box cut by the frame edge, or filling the view, means the object is very close
            val area = (t.w * t.h) / (W.toFloat() * H)
            if (area > 0.35f) dist = min(dist, 0.7f) else if (area > 0.2f) dist = min(dist, 1.2f)
            t.dist = dist.coerceIn(0.3f, 30f)
            val cx = (t.x + t.w / 2) / W
            t.pos = if (cx < 0.33f) 0 else if (cx > 0.67f) 2 else 1
            t.ttc = if (t.rate > 0.08f) 1f / t.rate else Float.POSITIVE_INFINITY

            // walking corridor: the middle of the view, where the user is heading
            val l = t.x / W; val r = (t.x + t.w) / W
            val inPath = r > 0.3f && l < 0.7f
            val raw = when {
                t.hits < 2 -> 0
                t.vehicle && (t.dist < 4f || (t.ttc < 2.5f && t.dist < 12f)) -> 2
                t.vehicle && t.dist < 8f -> 1
                inPath && (t.dist < 0.9f || (t.ttc < 1.5f && t.dist < 2.5f)) -> 2
                inPath && t.dist < 1.8f -> 1
                else -> 0
            }
            // hold the level a moment so alerts don't flicker on and off
            if (raw >= t.level) { t.level = raw; t.rawSince = 0 }
            else { if (t.rawSince == 0L) t.rawSince = now; if (now - t.rawSince > 500) { t.level = raw; t.rawSince = 0 } }

            // standing still next to the same thing (a wall, a table): stop beeping after 6 s,
            // start again only if it gets clearly closer
            if (t.level > 0 && t.ttc == Float.POSITIVE_INFINITY) {
                if (t.calmSince == 0L) t.calmSince = now
                if (!t.muted && now - t.calmSince > 6000) { t.muted = true; t.mutedDist = t.dist }
            } else t.calmSince = 0
            if (t.muted && (t.dist < t.mutedDist * 0.7f || t.level == 0)) { t.muted = false; t.calmSince = 0 }
        }
        return tracks.filter { it.hits >= 2 }.sortedBy { it.dist }
    }

    private fun iou(ax: Float, ay: Float, aw: Float, ah: Float, bx: Float, by: Float, bw: Float, bh: Float): Float {
        val x1 = max(ax, bx); val y1 = max(ay, by)
        val x2 = min(ax + aw, bx + bw); val y2 = min(ay + ah, by + bh)
        val i = max(0f, x2 - x1) * max(0f, y2 - y1)
        return i / (aw * ah + bw * bh - i + 1e-6f)
    }
}
