package com.yahia.yolosensor

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Native YOLO11s detector — ONNX Runtime Android with the XNNPACK CPU backend.
 * Tuned for Snapdragon 778G (Galaxy M52): 4 threads on the big cores, no busy-waiting between frames.
 * Rotation + letterbox happen in a single bitmap draw, so there is no extra copy per frame.
 */
class Detector(ctx: Context) {
    data class Det(val x: Float, val y: Float, val w: Float, val h: Float, val s: Float, val c: Int)

    private val SZ = 416
    private val conf = 0.40f
    private val iouThr = 0.45f
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inName: String
    val engine: String

    private val q = SZ * SZ
    private val input: FloatBuffer = ByteBuffer.allocateDirect(4 * 3 * q).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val letter = Bitmap.createBitmap(SZ, SZ, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(letter)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pixels = IntArray(q)
    private val inArr = FloatArray(3 * q)        // filled in plain Kotlin, then copied to the tensor in one go
    private var outArr = FloatArray(0)
    private val m = Matrix()
    private val rect = RectF()

    /** upright size of the last frame */
    var W = 0; private set
    var H = 0; private set

    init {
        val bytes = ctx.assets.open("www/yolo11s.onnx").use { it.readBytes() }
        var label: String
        var s: OrtSession
        try {
            val o = OrtSession.SessionOptions()
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            noSpin(o)
            o.addXnnpack(mapOf("intra_op_num_threads" to "4"))
            o.setIntraOpNumThreads(1)
            s = env.createSession(bytes, o)
            label = "YOLO11s · XNNPACK ×4"
        } catch (e: Throwable) {
            val o = OrtSession.SessionOptions()
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            noSpin(o)
            o.setIntraOpNumThreads(4)
            s = env.createSession(bytes, o)
            label = "YOLO11s · CPU ×4"
        }
        session = s
        engine = label
        inName = session.inputNames.first()
    }

    /** raw = camera buffer as delivered, rot = clockwise degrees to make it upright.
     *  Returns detections in upright pixel coordinates (size W × H). */
    fun detect(raw: Bitmap, rot: Int): List<Det> {
        // upright transform
        m.reset(); m.postRotate(rot.toFloat())
        rect.set(0f, 0f, raw.width.toFloat(), raw.height.toFloat()); m.mapRect(rect)
        m.postTranslate(-rect.left, -rect.top)
        val vw = rect.width(); val vh = rect.height()
        W = vw.toInt(); H = vh.toInt()
        // letterbox
        val r = minOf(SZ / vw, SZ / vh)
        val dx = (SZ - vw * r) / 2f; val dy = (SZ - vh * r) / 2f
        m.postScale(r, r); m.postTranslate(dx, dy)
        canvas.drawColor(Color.rgb(114, 114, 114))
        canvas.drawBitmap(raw, m, paint)
        letter.getPixels(pixels, 0, SZ, 0, 0, SZ, SZ)
        val a = inArr; val q2 = 2 * q
        for (i in 0 until q) {
            val p = pixels[i]
            a[i] = ((p shr 16) and 0xFF) * INV
            a[i + q] = ((p shr 8) and 0xFF) * INV
            a[i + q2] = (p and 0xFF) * INV
        }
        input.rewind(); input.put(a); input.rewind()
        val tensor = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, SZ.toLong(), SZ.toLong()))
        val out = ArrayList<Det>()
        tensor.use {
            session.run(mapOf(inName to tensor)).use { res ->
                val t = res.get(0) as OnnxTensor
                val shape = t.info.shape          // [1, 84, N]
                val c = shape[1].toInt(); val n = shape[2].toInt(); val nc = c - 4
                val fb = t.floatBuffer
                if (outArr.size != c * n) outArr = FloatArray(c * n)
                val d = outArr; fb.get(d)                // one bulk copy instead of ~300 000 single reads
                val cand = ArrayList<Det>()
                for (j in 0 until n) {
                    var best = 0f; var cls = -1
                    var idx = 4 * n + j
                    for (k in 0 until nc) { val v = d[idx]; if (v > best) { best = v; cls = k }; idx += n }
                    if (best < conf) continue
                    val cx = d[j]; val cy = d[n + j]; val w = d[2 * n + j]; val h = d[3 * n + j]
                    cand += Det((cx - w / 2 - dx) / r, (cy - h / 2 - dy) / r, w / r, h / r, best, cls)
                }
                cand.sortByDescending { it.s }
                for (a in cand) {
                    if (out.all { it.c != a.c || iou(it, a) < iouThr }) out += a
                    if (out.size >= 40) break
                }
            }
        }
        return out
    }

    private fun iou(a: Det, b: Det): Float {
        val x1 = maxOf(a.x, b.x); val y1 = maxOf(a.y, b.y)
        val x2 = minOf(a.x + a.w, b.x + b.w); val y2 = minOf(a.y + a.h, b.y + b.h)
        val i = maxOf(0f, x2 - x1) * maxOf(0f, y2 - y1)
        return i / (a.w * a.h + b.w * b.h - i)
    }

    companion object {
        private const val INV = 1f / 255f
        /** worker threads sleep between frames instead of spinning: much less heat and battery on phones */
        fun noSpin(o: OrtSession.SessionOptions) {
            try { o.addConfigEntry("session.intra_op.allow_spinning", "0"); o.addConfigEntry("session.inter_op.allow_spinning", "0") } catch (_: Throwable) {}
        }
    }
}
