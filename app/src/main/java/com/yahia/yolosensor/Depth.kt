package com.yahia.yolosensor

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin

/**
 * Metric depth (Depth Anything V2, small) → finds ANY obstacle in the walking path:
 * walls, lamp posts, columns, doors, trees, open cabinets… things YOLO has no class for.
 * Uses the phone's tilt to tell the floor apart from things standing on it.
 */
class Depth(ctx: Context) {
    companion object {
        const val W = 168; const val H = 224
        const val CAM_H = 1.3f          // phone held at chest height, metres
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        // (v/255 − mean)/std folded into one multiply-add per channel
        private val K0 = 1f / (255f * STD[0]); private val B0 = MEAN[0] / STD[0]
        private val K1 = 1f / (255f * STD[1]); private val B1 = MEAN[1] / STD[1]
        private val K2 = 1f / (255f * STD[2]); private val B2 = MEAN[2] / STD[2]
    }
    /** kind: 0 = something, 1 = wall, 2 = pole/column. Box in 0..1 of the upright frame. */
    data class Obstacle(val dist: Float, val kind: Int, val x: Float, val y: Float, val w: Float, val h: Float, val pos: Int)

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inName: String
    private val q = W * H
    private val input: FloatBuffer = ByteBuffer.allocateDirect(4 * 3 * q).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val px = IntArray(q)
    private val obs = BooleanArray(q)
    private val tmp = FloatArray(q)
    private val inArr = FloatArray(3 * q)
    private val dArr = FloatArray(q)
    val ms get() = lastMs
    @Volatile private var lastMs = 0L

    init {
        val file = java.io.File(ctx.filesDir, "depth-v1.onnx")
        if (!file.exists() || file.length() < 1_000_000) {
            val tmpF = java.io.File(ctx.filesDir, "depth.tmp")
            ctx.assets.open("www/depth.onnx").use { i -> tmpF.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
            tmpF.renameTo(file)
        }
        val path = file.absolutePath
        session = try {
            val o = OrtSession.SessionOptions()
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            Detector.noSpin(o)
            o.addXnnpack(mapOf("intra_op_num_threads" to "2"))   // YOLO keeps the other big cores
            o.setIntraOpNumThreads(1)
            env.createSession(path, o)
        } catch (e: Throwable) {
            val o = OrtSession.SessionOptions()
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            Detector.noSpin(o)
            o.setIntraOpNumThreads(2)
            env.createSession(path, o)
        }
        inName = session.inputNames.first()
    }

    /** bmp: upright frame already scaled to W×H. pitchDeg: how far the camera looks below the horizon. */
    fun find(bmp: Bitmap, pitchDeg: Float): Obstacle? {
        val t0 = System.currentTimeMillis()
        bmp.getPixels(px, 0, W, 0, 0, W, H)
        val a = inArr; val q2 = 2 * q
        for (i in 0 until q) {
            val p = px[i]
            a[i] = ((p shr 16) and 0xFF) * K0 - B0
            a[i + q] = ((p shr 8) and 0xFF) * K1 - B1
            a[i + q2] = (p and 0xFF) * K2 - B2
        }
        input.rewind(); input.put(a); input.rewind()
        val d = dArr
        OnnxTensor.createTensor(env, input, longArrayOf(1, 3, H.toLong(), W.toLong())).use { t ->
            session.run(mapOf(inName to t)).use { r ->
                val fb = (r.get(0) as OnnxTensor).floatBuffer
                if (fb.remaining() < q) return null
                fb.get(d, 0, q)
            }
        }
        lastMs = System.currentTimeMillis() - t0
        return analyse(d, pitchDeg)
    }

    /** set by find(): the floor drops away ahead (stairs going down, a kerb, a hole) */
    @Volatile var dropAhead = false; private set
    /** self-calibrated scale: the indoor model can be a bit off outdoors, so the visible floor corrects it */
    private var scale = 1f
    private val r1 = FloatArray(q); private val r2 = FloatArray(q)

    private fun median(a: FloatArray, n: Int): Float { java.util.Arrays.sort(a, 0, n); return a[n / 2] }

    private fun analyse(d: FloatArray, pitchDeg: Float): Obstacle? {
        val f = H / 1.23f                                   // focal length in depth pixels (≈63° vertical view)
        val pitch = Math.toRadians(pitchDeg.toDouble()).toFloat()
        val gz = FloatArray(H)                              // where the floor should be, row by row (z, metres)
        val ca = FloatArray(H)
        for (y in 0 until H) {
            val a = atan((y - H / 2f) / f)
            ca[y] = cos(a)
            val below = pitch + a
            gz[y] = if (below > 0.07f) (CAM_H / sin(below)) * cos(a) else Float.POSITIVE_INFINITY
        }
        val x0 = (W * 0.25f).toInt(); val x1 = (W * 0.75f).toInt()

        // 0) calibrate the scale on the floor just ahead: ratio must be the same on two bands of rows
        var n1 = 0; var n2 = 0
        val ya = (H * 0.78f).toInt(); val yb = (H * 0.87f).toInt(); val yc = (H * 0.97f).toInt()
        for (y in ya until yc) {
            if (gz[y] == Float.POSITIVE_INFINITY) continue
            for (x in x0 until x1) {
                val r = gz[y] / maxOf(0.05f, d[y * W + x])
                if (y < yb) r1[n1++] = r else r2[n2++] = r
            }
        }
        if (n1 > 50 && n2 > 50) {
            val m1 = median(r1, n1); val m2 = median(r2, n2); val m = (m1 + m2) / 2
            if (m in 0.6f..1.7f && Math.abs(m1 - m2) / m < 0.15f) scale = (0.92f * scale + 0.08f * m).coerceIn(0.6f, 1.7f)
        }
        for (i in 0 until q) d[i] *= scale

        // 1) pixels that stand above the floor and are within 2.5 m
        for (y in 0 until H) for (x in 0 until W) {
            val i = y * W + x; val z = d[i]
            obs[i] = z < 2.5f && z < 0.72f * gz[y]
        }

        // 2) a drop ahead: the floor is much farther than it should be on the lower rows
        var valid = 0; var deep = 0
        for (y in (H * 0.72f).toInt() until (H * 0.95f).toInt()) {
            if (gz[y] == Float.POSITIVE_INFINITY || gz[y] > 4f) continue
            for (x in x0 until x1) {
                val z = d[y * W + x]; valid++
                if (z > 1.6f * gz[y] && z - gz[y] > 0.5f) deep++
            }
        }
        dropAhead = valid > 150 && deep > valid * 0.45f

        // 3) the walking corridor straight ahead
        val y0 = (H * 0.06f).toInt(); val y1 = (H * 0.92f).toInt()
        var n = 0; var tot = 0; var sx = 0f
        for (y in y0 until y1) for (x in x0 until x1) {
            tot++; val i = y * W + x
            if (obs[i]) { tmp[n++] = d[i]; sx += x }
        }
        if (n < tot * 0.04f) return null                    // nothing solid in the way
        java.util.Arrays.sort(tmp, 0, n)
        val dist = tmp[(n * 0.15f).toInt()]                 // near edge, robust to noise
        // 4) shape of the obstacle at that distance → wall, pole or "something"
        var bx0 = W; var by0 = H; var bx1 = -1; var by1 = -1; var cnt = 0
        val lim = dist + 0.45f
        for (y in 0 until H) for (x in 0 until W) {
            val i = y * W + x
            if (obs[i] && d[i] < lim) {
                cnt++; if (x < bx0) bx0 = x; if (x > bx1) bx1 = x; if (y < by0) by0 = y; if (y > by1) by1 = y
            }
        }
        if (bx1 < 0) return null
        val bw = (bx1 - bx0 + 1f) / W; val bh = (by1 - by0 + 1f) / H
        val fill = cnt / ((bx1 - bx0 + 1f) * (by1 - by0 + 1f))
        val kind = when {
            bw > 0.6f && bh > 0.35f && fill > 0.5f -> 1     // wide and solid: a wall
            bw < 0.32f && bh > 0.45f -> 2                    // narrow and tall: a lamp post / column
            else -> 0
        }
        val cx = sx / n / W
        val pos = if (cx < 0.42f) 0 else if (cx > 0.58f) 2 else 1
        return Obstacle(dist, kind, bx0.toFloat() / W, by0.toFloat() / H, bw, bh, pos)
    }
}
