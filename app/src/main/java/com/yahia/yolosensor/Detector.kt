package com.yahia.yolosensor

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Native YOLOv8n detector — ONNX Runtime Android with the XNNPACK CPU backend.
 * Tuned for Snapdragon 778G (Galaxy M52): 4 threads on the Cortex-A78 big cores.
 */
class Detector(ctx: Context) {
    data class Det(val x: Float, val y: Float, val w: Float, val h: Float, val s: Float, val c: Int)

    private val SZ = 416
    private val conf = 0.45f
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

    init {
        val bytes = ctx.assets.open("www/yolov8n.onnx").use { it.readBytes() }
        var label: String
        var s: OrtSession
        try {
            val o = OrtSession.SessionOptions()
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            o.addXnnpack(mapOf("intra_op_num_threads" to "4"))
            o.setIntraOpNumThreads(1)
            s = env.createSession(bytes, o)
            label = "XNNPACK ×4"
        } catch (e: Throwable) {
            val o = OrtSession.SessionOptions()
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            o.setIntraOpNumThreads(4)
            s = env.createSession(bytes, o)
            label = "CPU ×4"
        }
        session = s
        engine = label
        inName = session.inputNames.first()
    }

    /** src must already be upright. Returns detections in src pixel coordinates. */
    fun detect(src: Bitmap): List<Det> {
        val vw = src.width.toFloat(); val vh = src.height.toFloat()
        val r = minOf(SZ / vw, SZ / vh)
        val nw = vw * r; val nh = vh * r
        val dx = (SZ - nw) / 2f; val dy = (SZ - nh) / 2f
        canvas.drawColor(Color.rgb(114, 114, 114))
        canvas.drawBitmap(src, null, RectF(dx, dy, dx + nw, dy + nh), paint)
        letter.getPixels(pixels, 0, SZ, 0, 0, SZ, SZ)
        input.rewind()
        for (i in 0 until q) {
            val p = pixels[i]
            input.put(i, ((p shr 16) and 0xFF) / 255f)
            input.put(i + q, ((p shr 8) and 0xFF) / 255f)
            input.put(i + 2 * q, (p and 0xFF) / 255f)
        }
        val tensor = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, SZ.toLong(), SZ.toLong()))
        val out = ArrayList<Det>()
        tensor.use {
            session.run(mapOf(inName to tensor)).use { res ->
                val t = res.get(0) as OnnxTensor
                val shape = t.info.shape          // [1, 84, N]
                val c = shape[1].toInt(); val n = shape[2].toInt(); val nc = c - 4
                val d = t.floatBuffer
                val cand = ArrayList<Det>()
                for (j in 0 until n) {
                    var best = 0f; var cls = -1
                    for (k in 0 until nc) { val v = d.get((4 + k) * n + j); if (v > best) { best = v; cls = k } }
                    if (best < conf) continue
                    val cx = d.get(j); val cy = d.get(n + j); val w = d.get(2 * n + j); val h = d.get(3 * n + j)
                    cand += Det((cx - w / 2 - dx) / r, (cy - h / 2 - dy) / r, w / r, h / r, best, cls)
                }
                cand.sortByDescending { it.s }
                for (a in cand) {
                    if (out.all { it.c != a.c || iou(it, a) < iouThr }) out += a
                    if (out.size >= 50) break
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
}
