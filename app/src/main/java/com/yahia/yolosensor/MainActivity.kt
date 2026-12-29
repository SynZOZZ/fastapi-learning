package com.yahia.yolosensor

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.HandlerThread
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.Voice
import android.speech.tts.UtteranceProgressListener
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.os.BatteryManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.telephony.SmsManager
import android.util.Size
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.effects.OverlayEffect
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * NoorWayz (نور وايز) — vision assistant for blind users (optimised for Galaxy M52 / Snapdragon 778G).
 * Native: CameraX preview + analysis + hardware H.264 recording with yellow object labels burned in,
 * ONNX Runtime (XNNPACK) YOLO11n, object tracking, collision alerts (beeps, vibration, short speech),
 * Arabic TTS, GPS, SOS, volume keys, thermal throttling. UI + narration live in the WebView.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var previewView: PreviewView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsLang = ""
    private val prefs by lazy { getSharedPreferences("basira", Context.MODE_PRIVATE) }
    private val url = "https://appassets.androidplatform.net/assets/www/index.html"
    private val folder = "NoorWayz"

    private val perms: Array<String> by lazy {
        val p = mutableListOf(
            Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) p += Manifest.permission.WRITE_EXTERNAL_STORAGE
        p.toTypedArray()
    }
    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
    private fun js(code: String) = runOnUiThread { if (::web.isInitialized) web.evaluateJavascript(code, null) }

    // ================= lifecycle =================
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // M52 has a 120 Hz panel: 60 Hz is plenty here and saves battery
        window.attributes = window.attributes.apply { preferredRefreshRate = 60f }

        loadPrefs()
        initTts(if (hasPkg(GOOGLE_TTS)) GOOGLE_TTS else null)
        startBeeper()

        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        web = WebView(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val mp = ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(previewView, FrameLayout.LayoutParams(mp, mp))
        root.addView(web, FrameLayout.LayoutParams(mp, mp))
        setContentView(root)
        WebView.setWebContentsDebuggingEnabled(true)

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(req.url)
        }
        web.addJavascriptInterface(Bridge(), "Android")

        watchThermal()
        watchPower()
        startTilt()
        if (perms.all { granted(it) }) web.loadUrl(url)
        else ActivityCompat.requestPermissions(this, perms, 1)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, p, res)
        web.loadUrl(url)
    }

    override fun onResume() {
        super.onResume()
        startLocation()
        if (recWanted && recording == null && videoOk) web.postDelayed({ startSegment() }, 800)
    }

    override fun onDestroy() {
        lm.removeUpdates(locListener)
        recording?.stop()
        analysisExec.shutdown()
        depthExec.shutdown()
        try { (getSystemService(Context.SENSOR_SERVICE) as SensorManager).run { unregisterListener(tiltListener); unregisterListener(moveListener) } } catch (_: Exception) {}
        try { unregisterReceiver(powerRx) } catch (_: Exception) {}
        dropFocus()
        beeping = false
        overlay?.close(); overlayThread.quitSafely()
        try { tone?.release() } catch (_: Exception) {}
        tts?.shutdown()
        web.destroy()
        super.onDestroy()
    }

    // ================= camera + detection =================
    private var detector: Detector? = null
    private val analysisExec: ExecutorService = Executors.newSingleThreadExecutor()
    private var videoCapture: VideoCapture<Recorder>? = null
    private var videoOk = false
    private var cameraStarted = false
    @Volatile private var minIntervalMs = 66L      // 15/s when something is close, 10/s walking, 5/s standing; frames in between are dropped
    @Volatile private var lastRun = 0L
    private val rotM = Matrix()

    private fun startCamera() {
        if (cameraStarted) return
        cameraStarted = true
        analysisExec.execute {
            val d = try { Detector(this) } catch (e: Throwable) { null }
            detector = d
            runOnUiThread { bindCamera(d?.engine ?: "error") }
        }
        depthExec.execute {                                  // distance model: walls, poles, anything in the way
            depth = try { Depth(this) } catch (e: Throwable) { null }
            js("window.nativeDepth&&window.nativeDepth(${depth != null})")
            if (depth != null) js("window.engineExtra&&window.engineExtra(' + Depth V2')")
        }
    }

    private var overlay: OverlayEffect? = null
    private val overlayThread = HandlerThread("overlay").apply { start() }
    private var overlayOk = false

    private fun bindCamera(engine: String) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(Size(640, 480),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)   // never queue old frames
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(analysisExec) { img -> analyze(img) }
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.SD, FallbackStrategy.higherQualityOrLowerThan(Quality.SD)))
                .build()
            val vc = VideoCapture.withOutput(recorder)

            fun bind(video: Boolean, effect: Boolean): Boolean = try {
                provider.unbindAll()
                val g = UseCaseGroup.Builder().addUseCase(preview).addUseCase(analysis)
                if (video) g.addUseCase(vc)
                if (effect) g.addEffect(makeOverlay())
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, g.build())
                true
            } catch (e: Exception) { false }

            // best first: video with labels burned in → plain video → no video
            when {
                bind(video = true, effect = true) -> { videoOk = true; overlayOk = true }
                bind(video = true, effect = false) -> { videoOk = true; overlayOk = false }
                else -> { bind(video = false, effect = false); videoOk = false; overlayOk = false }
            }
            if (videoOk) videoCapture = vc
            js("window.nativeReady&&window.nativeReady('$engine',$videoOk,$overlayOk)")
            js("window.nativePower&&window.nativePower($lowPower)")
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------- yellow labels drawn into the recorded video ----------
    private class OvItem(val r: RectF, val label: String, val level: Int)
    private class OvData(val items: List<OvItem>, val u2s: Matrix, val at: Long)
    @Volatile private var ovData: OvData? = null
    private val boxP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val txtP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; typeface = Typeface.DEFAULT_BOLD }
    private val stampP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD }
    private val stampFmt = SimpleDateFormat("yyyy-MM-dd  HH:mm:ss", Locale.US)
    private val YELLOW = Color.rgb(255, 212, 0)
    private val RED = Color.rgb(255, 77, 94)

    private fun makeOverlay(): OverlayEffect {
        overlay?.close()
        val fx = OverlayEffect(CameraEffect.VIDEO_CAPTURE, 0, Handler(overlayThread.looper)) { }
        fx.setOnDrawListener { frame ->
            val c = frame.overlayCanvas
            c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            val bw = frame.size.width.toFloat(); val bh = frame.size.height.toFloat()
            val rot = frame.rotationDegrees.toFloat()
            val s = maxOf(bw, bh) / 640f
            val d = ovData
            if (d != null && SystemClock.elapsedRealtime() - d.at < 800) {
                val mm = Matrix(d.u2s); mm.postConcat(frame.sensorToBufferTransform)
                boxP.strokeWidth = 3f * s; txtP.textSize = 15f * s
                val th = 22f * s
                for (it in d.items) {
                    val col = if (it.level == 2) RED else YELLOW
                    val r = RectF(it.r); mm.mapRect(r)
                    boxP.color = col; c.drawRect(r, boxP)
                    val pt = floatArrayOf(it.r.left, it.r.top); mm.mapPoints(pt)
                    // draw the label upright as it will be seen in the video player
                    c.save(); c.rotate(-rot, pt[0], pt[1])
                    val top = if (it.r.top < 30f) pt[1] else pt[1] - th
                    bgP.color = col
                    c.drawRect(pt[0], top, pt[0] + txtP.measureText(it.label) + 10f * s, top + th, bgP)
                    c.drawText(it.label, pt[0] + 5f * s, top + th - 6f * s, txtP)
                    c.restore()
                }
            }
            // date and time in the upright top-left corner, for the family
            val ax = if (rot == 180f || rot == 270f) bw else 0f
            val ay = if (rot == 90f || rot == 180f) bh else 0f
            stampP.textSize = 16f * s
            c.save(); c.rotate(-rot, ax, ay)
            val txt = "NoorWayz  " + stampFmt.format(Date())
            bgP.color = Color.argb(150, 0, 0, 0)
            c.drawRect(ax + 10f * s, ay + 10f * s, ax + 20f * s + stampP.measureText(txt), ay + 36f * s, bgP)
            c.drawText(txt, ax + 15f * s, ay + 30f * s, stampP)
            c.restore()
            true
        }
        overlay = fx
        return fx
    }

    // ---------- per-frame work (analysis thread) ----------
    private val tracker = Tracker()
    private var rawBmp: Bitmap? = null
    private val upM = Matrix()
    private val upR = RectF()

    private fun analyze(img: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        val d = detector
        if (d == null || now - lastRun < minIntervalMs) { img.close(); return }
        lastRun = now
        try {
            // copy the frame into one reused bitmap (no allocation per frame)
            val plane = img.planes[0]
            val raw: Bitmap = if (plane.pixelStride == 4 && plane.rowStride == img.width * 4) {
                val b = rawBmp?.takeIf { it.width == img.width && it.height == img.height }
                    ?: Bitmap.createBitmap(img.width, img.height, Bitmap.Config.ARGB_8888).also { rawBmp = it }
                plane.buffer.rewind(); b.copyPixelsFromBuffer(plane.buffer); b
            } else img.toBitmap()
            val rot = img.imageInfo.rotationDegrees
            val s2b = Matrix(img.imageInfo.sensorToBufferTransformMatrix)
            img.close()

            val t0 = SystemClock.elapsedRealtime()
            val dets = d.detect(raw, rot)
            val ms = SystemClock.elapsedRealtime() - t0
            val W = d.W; val H = d.H
            val list = tracker.update(dets, W, H, now)
            feedDepth(raw, rot, now)
            val ds = depthSnap?.takeIf { now - it.at < 900 }
            val alert = handleAlerts(list, ds, now)
            var nearest = ds?.dist ?: 99f
            var hot = (ds?.level ?: 0) > 0
            for (t in list) { if (t.dist < nearest) nearest = t.dist; if (t.level > 0) hot = true }
            plan(now, nearest, hot)

            // upright → sensor, for drawing on the video
            if (overlayOk) {
                upM.reset(); upM.postRotate(rot.toFloat())
                upR.set(0f, 0f, raw.width.toFloat(), raw.height.toFloat()); upM.mapRect(upR)
                upM.postTranslate(-upR.left, -upR.top)
                val u2b = Matrix(); upM.invert(u2b)
                val b2s = Matrix(); s2b.invert(b2s)
                u2b.postConcat(b2s)
                val en = isEn
                val items = ArrayList<OvItem>()
                list.take(12).forEach {
                    items += OvItem(RectF(it.x, it.y, it.x + it.w, it.y + it.h),
                        Labels.name(it.cls, en) + "  " + String.format(Locale.US, "%.1f", it.dist) + (if (en) " m" else " م"),
                        it.level)
                }
                if (ds != null) items += OvItem(RectF(ds.x * W, ds.y * H, (ds.x + ds.w) * W, (ds.y + ds.h) * H),
                    Labels.kindShort(ds.kind, en) + "  " + String.format(Locale.US, "%.1f", ds.dist) + (if (en) " m" else " م"),
                    ds.level)
                ovData = OvData(items, u2b, now)
            }

            val sb = StringBuilder("[")
            list.forEachIndexed { i, a ->
                if (i > 0) sb.append(',')
                sb.append('[').append(a.x.toInt()).append(',').append(a.y.toInt()).append(',')
                  .append(a.w.toInt()).append(',').append(a.h.toInt()).append(',')
                  .append(a.cls).append(',').append(a.id).append(',')
                  .append(String.format(Locale.US, "%.2f", a.dist)).append(',')
                  .append(a.pos).append(',').append(a.level).append(']')
            }
            sb.append(']')
            val dj = if (ds == null) "null" else String.format(Locale.US, "[%d,%d,%d,%d,%.2f,%d,%d,%d]",
                (ds.x * W).toInt(), (ds.y * H).toInt(), (ds.w * W).toInt(), (ds.h * H).toInt(), ds.dist, ds.kind, ds.pos, ds.level)
            // black screen: nobody looks at boxes, the page only needs fresh objects for narration
            if (!dimmed || alert == 1 || now - lastJsAt >= 250) {
                lastJsAt = now
                js("window.nativeDets&&window.nativeDets(${sb},$W,$H,$ms,$alert,$dj)")
            }
            if (raw !== rawBmp) raw.recycle()
        } catch (e: Throwable) {
            try { img.close() } catch (_: Throwable) {}
        }
    }

    // ---------- depth: obstacles without a name (walls, lamp posts, columns…) ----------
    private var depth: Depth? = null
    private val depthExec: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile private var depthBusy = false
    private val dBmp = Bitmap.createBitmap(Depth.W, Depth.H, Bitmap.Config.ARGB_8888)
    private val dCanvas = android.graphics.Canvas(dBmp)
    private val dPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dM = Matrix()
    @Volatile private var pitchDeg = 0f
    class DSnap(val dist: Float, val kind: Int, val x: Float, val y: Float, val w: Float, val h: Float,
                val pos: Int, val level: Int, val ttc: Float, val muted: Boolean, val at: Long)
    @Volatile private var depthSnap: DSnap? = null
    // smoothing state (depth thread only)
    private var dDist = 99f; private var dRate = 0f; private var dLast = 0L; private var dHits = 0; private var dMiss = 0
    private var dLevel = 0; private var dLowSince = 0L; private var dCalm = 0L; private var dMuted = false; private var dMutedDist = 0f

    private val tiltListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val gx = e.values[0]; val gy = e.values[1]; val gz = e.values[2]
            val n = Math.sqrt((gx * gx + gy * gy + gz * gz).toDouble()).toFloat()
            if (n > 1f) pitchDeg = Math.toDegrees(Math.asin((gz / n).toDouble().coerceIn(-1.0, 1.0))).toFloat()
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    private fun startTilt() {
        val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val s = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (s != null) sm.registerListener(tiltListener, s, SensorManager.SENSOR_DELAY_UI)
        val lin = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        if (lin != null) sm.registerListener(moveListener, lin, SensorManager.SENSOR_DELAY_UI) else noMotionSensor = true
    }

    /** hands the newest frame to the depth model: about 4 times a second while walking, less when standing still */
    private fun feedDepth(raw: Bitmap, rot: Int, now: Long) {
        val dep = depth ?: return
        if (depthBusy || now - lastDepthAt < depthEvery) return
        lastDepthAt = now
        dM.reset(); dM.postRotate(rot.toFloat())
        upR.set(0f, 0f, raw.width.toFloat(), raw.height.toFloat()); dM.mapRect(upR)
        dM.postTranslate(-upR.left, -upR.top)
        dM.postScale(Depth.W / upR.width(), Depth.H / upR.height())
        dCanvas.drawBitmap(raw, dM, dPaint)
        depthBusy = true
        val pitch = pitchDeg
        depthExec.execute {
            try {
                val o = dep.find(dBmp, pitch)
                val t = SystemClock.elapsedRealtime()
                updateDepth(o, t)
                updateDrop(dep.dropAhead, t)
            } catch (_: Throwable) {
            } finally { depthBusy = false }
        }
    }

    // stairs going down / a kerb: gentle spoken notice only, after 3 frames in a row
    private var dropHits = 0
    private var dropSaid = 0L
    private fun updateDrop(drop: Boolean, now: Long) {
        dropHits = if (drop) dropHits + 1 else 0
        if (dropHits == 3 && now - dropSaid > 15000 && now > quietUntil) {
            dropSaid = now
            val en = isEn
            say(if (en) "Heads up, the ground drops ahead. Maybe stairs or a kerb." else "انتبه، هناك انخفاض في الأرض أمامك، ربما درج أو حافة رصيف.",
                if (en) "en" else "ar", rate, tts?.isSpeaking != true)
            buzz(longArrayOf(0, 90, 120, 90))
            quietUntil = now + 3000
        }
    }

    private fun updateDepth(o: Depth.Obstacle?, now: Long) {
        if (o == null) {
            if (++dMiss >= 2) { dHits = 0; dLevel = 0; dMuted = false; dCalm = 0; depthSnap = null }
            return
        }
        dMiss = 0
        val dt = (now - dLast) / 1000f
        if (dHits > 0 && dt in 0.05f..1.2f) {
            val r = (dDist - o.dist) / dt                     // metres per second, >0 = getting closer
            dRate = 0.5f * dRate + 0.5f * r
            dDist = 0.5f * dDist + 0.5f * o.dist
        } else { dDist = o.dist; dRate = 0f }
        dLast = now; dHits++
        val ttc = if (dRate > 0.2f) dDist / dRate else Float.POSITIVE_INFINITY
        // the depth model is slower than YOLO, so it warns a little earlier
        val raw = when {
            dHits < 2 -> 0
            dDist < 1.1f || (ttc < 1.8f && dDist < 2.2f) -> 2
            dDist < 1.9f -> 1
            else -> 0
        }
        if (raw >= dLevel) { dLevel = raw; dLowSince = 0 }
        else { if (dLowSince == 0L) dLowSince = now; if (now - dLowSince > 600) { dLevel = raw; dLowSince = 0 } }
        // standing still in front of a wall: quiet after 6 s, until it gets clearly closer
        if (dLevel > 0 && ttc == Float.POSITIVE_INFINITY) {
            if (dCalm == 0L) dCalm = now
            if (!dMuted && now - dCalm > 6000) { dMuted = true; dMutedDist = dDist }
        } else dCalm = 0
        if (dMuted && (dDist < dMutedDist * 0.7f || dLevel == 0)) { dMuted = false; dCalm = 0 }
        depthSnap = DSnap(dDist, o.kind, o.x, o.y, o.w, o.h, o.pos, dLevel, ttc, dMuted, now)
    }

    // ---------- collision / too-close alerts ----------
    @Volatile private var beepMode = 0
    @Volatile private var beepAt = 0L
    @Volatile private var beeping = true
    private var tone: ToneGenerator? = null
    private val spokeCls = HashMap<Int, Long>()
    @Volatile private var quietUntil = 0L

    /** Returns 1 when an alert was just spoken (the page then stays quiet for a moment). */
    private var dSpoken = 0
    private var dZero = 0L

    private fun handleAlerts(list: List<Tracker.Track>, ds: DSnap?, now: Long): Int {
        var mode = 0
        // is the depth obstacle simply something YOLO already named? then YOLO speaks for it
        val covered = ds != null && list.any { it.level > 0 && Math.abs(it.dist - ds.dist) < 0.7f }
        if (ds != null && ds.level > 0 && !covered && !ds.muted) mode = ds.level
        if (ds == null || ds.level == 0) { if (dZero == 0L) dZero = now; if (now - dZero > 1500) dSpoken = 0 } else dZero = 0
        for (t in list) {
            if (t.level == 0 && t.dist > 2.5f) t.spoken = 0
            if (t.muted || t.level == 0) continue
            if (t.vehicle && t.level == 1) continue        // a car nearby: say it, don't beep
            if (t.level > mode) mode = t.level
        }
        beepMode = if (beepsOn) mode else 0
        beepAt = now

        val en = isEn
        for (t in list.sortedWith(compareByDescending<Tracker.Track> { it.level }.thenBy { it.dist })) {
            if (t.level <= t.spoken) continue
            val lvl = t.level
            t.spoken = lvl
            val gap = if (lvl == 2) 4000L else 10000L
            if (now - (spokeCls[t.cls] ?: 0L) < gap) continue
            if (lvl == 1 && tts?.isSpeaking == true) continue   // never cut a description for a gentle notice
            spokeCls[t.cls] = now
            val n = Labels.name(t.cls, en); val w = Labels.where(t.pos, en); val f = Labels.far(t.dist, en)
            val msg = if (en) when {
                lvl == 2 && t.vehicle -> "Careful! A $n $w. Please stay where you are."
                lvl == 2 && t.ttc < 1.5f -> "Stop! There's a $n $w, $f."
                lvl == 2 -> "Careful, there's a $n $w, $f."
                t.vehicle -> "Heads up, there's a $n $w."
                else -> "Heads up, a $n $w, $f."
            } else when {
                lvl == 2 && t.vehicle -> "انتبه! هناك $n $w. توقف لحظة من فضلك."
                lvl == 2 && t.ttc < 1.5f -> "قِف! هناك $n $w، $f."
                lvl == 2 -> "انتبه، هناك $n $w، $f."
                t.vehicle -> "تنبيه، هناك $n $w."
                else -> "تنبيه، هناك $n $w، $f."
            }
            say(msg, if (en) "en" else "ar", rate, true)
            if (lvl == 2) buzz(longArrayOf(0, 180, 90, 180))
            quietUntil = now + 3500
            return 1
        }
        // a wall, a lamp post or anything else in the way that has no name
        if (ds != null && !covered && ds.level > dSpoken) {
            val lvl = ds.level
            dSpoken = lvl
            val key = -10 - ds.kind
            val gap = if (lvl == 2) 4000L else 10000L
            if (now - (spokeCls[key] ?: 0L) >= gap && !(lvl == 1 && tts?.isSpeaking == true)) {
                spokeCls[key] = now
                val n = Labels.kind(ds.kind, en); val w = Labels.where(ds.pos, en); val f = Labels.far(ds.dist, en)
                val msg = if (en) when {
                    lvl == 2 && ds.ttc < 1.5f -> "Stop! There's $n $w, $f."
                    lvl == 2 -> "Careful, there's $n $w, $f."
                    else -> "Heads up, $n $w, $f."
                } else when {
                    lvl == 2 && ds.ttc < 1.5f -> "قِف! هناك $n $w، $f."
                    lvl == 2 -> "انتبه، هناك $n $w، $f."
                    else -> "تنبيه، هناك $n $w، $f."
                }
                say(msg, if (en) "en" else "ar", rate, true)
                if (lvl == 2) buzz(longArrayOf(0, 180, 90, 180))
                quietUntil = now + 3500
                return 1
            }
        }
        return if (now < quietUntil) 1 else 0
    }

    private fun startBeeper() {
        try { tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70) } catch (_: Exception) {}
        Thread {
            var n = 0
            while (beeping) {
                val mode = if (SystemClock.elapsedRealtime() - beepAt < 600) beepMode else 0
                try {
                    when (mode) {
                        2 -> { tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, 70); if (n++ % 3 == 0) buzz(longArrayOf(0, 60)); Thread.sleep(230) }
                        1 -> { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 40); n = 0; Thread.sleep(850) }
                        else -> { n = 0; Thread.sleep(100) }
                    }
                } catch (_: Exception) { try { Thread.sleep(200) } catch (_: Exception) {} }
            }
        }.apply { isDaemon = true; name = "beeper" }.start()
    }

    private fun buzz(p: LongArray) {
        try {
            @Suppress("DEPRECATION")
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createWaveform(p, -1))
        } catch (_: Exception) {}
    }

    // ---------- adaptive speed: full speed when something is close, lighter when the way is clear ----------
    @Volatile private var thermalMs = 66L        // floor from the phone's temperature
    @Volatile private var lowPower = false       // battery saver on, or under 20 % and not charging
    @Volatile private var lastMoveAt = SystemClock.elapsedRealtime()
    @Volatile private var noMotionSensor = false
    @Volatile private var dimmed = false
    @Volatile private var depthEvery = 250L
    private var lastDepthAt = 0L
    private var lastJsAt = 0L
    private var nearAt = 0L

    private fun plan(now: Long, nearest: Float, hot: Boolean) {
        if (hot || nearest < 3f) nearAt = now
        val busy = now - nearAt < 3000                       // something close, or just was
        val walking = noMotionSensor || now - lastMoveAt < 4000
        var det = when { busy -> 66L; walking -> 100L; else -> 200L }
        var dep = when { busy -> 250L; walking -> 300L; else -> 700L }
        if (lowPower && !busy) { det = maxOf(det, 150L); dep = maxOf(dep, 600L) }
        val t = thermalMs                                    // a hot phone always wins: it would slow down anyway
        if (t > 66L) { det = maxOf(det, t); dep = maxOf(dep, t * 3) }
        minIntervalMs = det; depthEvery = dep
    }

    private val moveListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
            if (x * x + y * y + z * z > 0.8f) lastMoveAt = SystemClock.elapsedRealtime()   // > ~0.9 m/s²: walking or turning
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private val powerRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = updatePower(if (i.action == Intent.ACTION_BATTERY_CHANGED) i else null)
    }
    private fun watchPower() {
        val f = IntentFilter().apply { addAction(Intent.ACTION_BATTERY_CHANGED); addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) }
        try { ContextCompat.registerReceiver(this, powerRx, f, ContextCompat.RECEIVER_NOT_EXPORTED)?.let { updatePower(it) } } catch (_: Exception) {}
    }
    private fun updatePower(b: Intent?) {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        var low = pm.isPowerSaveMode
        val bat = b ?: try { registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (_: Exception) { null }
        if (bat != null) {
            val lvl = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val sc = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val plugged = bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            if (!plugged && lvl >= 0 && sc > 0 && lvl * 100 / sc < 20) low = true
        }
        if (low != lowPower) { lowPower = low; js("window.nativePower&&window.nativePower($low)") }
    }

    private fun watchThermal() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.addThermalStatusListener(mainExecutor) { s ->
            thermalMs = when {
                s >= PowerManager.THERMAL_STATUS_CRITICAL -> 600L
                s >= PowerManager.THERMAL_STATUS_SEVERE -> 300L
                s >= PowerManager.THERMAL_STATUS_MODERATE -> 140L
                else -> 66L
            }
            js("window.nativeThermal&&window.nativeThermal($s)")
        }
    }

    // ================= recording (hardware H.264, 5-min segments) =================
    private var recording: Recording? = null
    private var recWanted = false
    private var recAudio = true
    private var capGB = 8.0
    private var curName = ""
    private val protectMap = HashMap<String, Boolean>()

    private fun stamp() = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())

    @SuppressLint("MissingPermission")
    private fun startSegment() {
        val vc = videoCapture ?: return
        if (recording != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val name = "noorwayz_${stamp()}"
        curName = name
        val pending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/$folder")
            }
            vc.output.prepareRecording(this, MediaStoreOutputOptions.Builder(contentResolver,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build())
        } else {
            vc.output.prepareRecording(this, FileOutputOptions.Builder(File(moviesDir(), "$name.mp4")).build())
        }
        val p = if (recAudio && granted(Manifest.permission.RECORD_AUDIO)) pending.withAudioEnabled() else pending
        recording = p.start(ContextCompat.getMainExecutor(this)) { ev ->
            if (ev is VideoRecordEvent.Finalize) onFinalize(name, ev.outputResults.outputUri)
        }
    }

    private fun onFinalize(name: String, uri: Uri) {
        if (name == curName) recording = null
        if (protectMap.remove(name) == true) {
            try {
                if (uri.scheme == "content") {
                    contentResolver.update(uri, ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, "${name}_ALERT.mp4") }, null, null)
                } else {
                    val f = File(uri.path ?: "")
                    f.renameTo(File(f.parentFile, "${name}_ALERT.mp4"))
                }
            } catch (_: Exception) {}
        }
        Thread { enforceCap(capGB) }.start()
        if (recording == null && recWanted) startSegment()
    }

    /** Close the current segment (save its CSV, mark it ALERT if needed), optionally continue. */
    private fun cutSegment(protect: Boolean, csv: String, cont: Boolean) {
        recWanted = cont
        val r = recording ?: run { if (cont) startSegment(); return }
        val name = curName
        if (protect) protectMap[name] = true
        writeCsv(if (protect) "${name}_ALERT.csv" else "$name.csv", csv)
        recording = null
        r.stop()                       // Finalize → onFinalize → next segment
    }

    private fun moviesDir() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), folder).apply { mkdirs() }

    private fun enforceCap(capGB: Double) {
        val cap = (capGB * 1024 * 1024 * 1024).toLong()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val col = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                val items = mutableListOf<Triple<Long, Long, String>>()
                contentResolver.query(col, arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DISPLAY_NAME),
                    "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?", arrayOf("%Movies/$folder%"),
                    "${MediaStore.Video.Media.DATE_ADDED} ASC")?.use { c ->
                    while (c.moveToNext()) items += Triple(c.getLong(0), c.getLong(1), c.getString(2) ?: "")
                }
                var total = items.sumOf { it.second }
                for ((id, size, name) in items) {
                    if (total <= cap) break
                    if (name.contains("_ALERT") || name == "$curName.mp4") continue
                    try { contentResolver.delete(ContentUris.withAppendedId(col, id), null, null); total -= size } catch (_: Exception) {}
                }
            } else {
                val files = moviesDir().listFiles()?.filter { it.extension == "mp4" }?.sortedBy { it.lastModified() } ?: return
                var total = files.sumOf { it.length() }
                for (f in files) { if (total <= cap) break; if (f.name.contains("_ALERT") || f.name == "$curName.mp4") continue; total -= f.length(); f.delete() }
            }
        } catch (_: Exception) {}
    }

    private fun writeCsv(name: String, csv: String) {
        Thread {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val cv = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/$folder")
                    }
                    contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)?.let { u ->
                        contentResolver.openOutputStream(u)?.use { it.write(csv.toByteArray()) }
                    }
                } else {
                    val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), folder).apply { mkdirs() }
                    File(d, name).writeText(csv)
                }
            } catch (_: Exception) {}
        }.start()
    }

    // ================= GPS =================
    private var gpsWanted = false
    private var lastLoc: Location? = null
    private val lm by lazy { getSystemService(Context.LOCATION_SERVICE) as LocationManager }
    private val locListener = object : LocationListener {
        override fun onLocationChanged(l: Location) = sendLocation(l)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }
    private fun sendLocation(l: Location) {
        val prev = lastLoc
        if (prev == null || l.provider == LocationManager.GPS_PROVIDER || prev.provider != LocationManager.GPS_PROVIDER ||
            l.time - prev.time > 10_000) lastLoc = l
        fun n(ok: Boolean, v: Double) = if (ok) v.toString() else "null"
        js("window.nativeLocation&&window.nativeLocation(${l.latitude},${l.longitude}," +
            "${n(l.hasAccuracy(), l.accuracy.toDouble())},${n(l.hasSpeed(), l.speed.toDouble())})")
    }
    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (!gpsWanted || !granted(Manifest.permission.ACCESS_FINE_LOCATION)) return
        lm.removeUpdates(locListener)
        val providers = lm.allProviders
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (p in providers) {
                lm.requestLocationUpdates(p, 1000L, 0f, locListener, mainLooper)
                lm.getLastKnownLocation(p)?.let { sendLocation(it) }
            }
        }
    }

    // ================= volume keys =================
    private var upDownAt = 0L
    private var sosFired = false
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        when (e.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) js("window.describeNow&&window.describeNow()")
                return true
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (e.action == KeyEvent.ACTION_DOWN) {
                    if (e.repeatCount == 0) { upDownAt = System.currentTimeMillis(); sosFired = false }
                    else if (!sosFired && System.currentTimeMillis() - upDownAt > 1500) { sosFired = true; sos() }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(e)
    }

    // ================= speech (clear standard Arabic, navigation audio) =================
    private val GOOGLE_TTS = "com.google.android.tts"
    private var arabicOk = false
    private var askedInstall = false
    @Volatile private var isEn = false
    @Volatile private var rate = 1f
    @Volatile private var beepsOn = true

    private fun hasPkg(p: String) = try { packageManager.getPackageInfo(p, 0); true } catch (e: Exception) { false }

    /** Samsung's own engine often has no Arabic voice, so Google's engine is preferred. */
    private fun initTts(engine: String?) {
        ttsReady = false; ttsLang = ""
        val listener = TextToSpeech.OnInitListener { st ->
            if (st != TextToSpeech.SUCCESS) { if (engine != null) { tts?.shutdown(); initTts(null) }; return@OnInitListener }
            ttsReady = true
            arabicOk = hasArabic()
            if (!arabicOk && engine != null && tts?.defaultEngine != engine) { tts?.shutdown(); initTts(null); return@OnInitListener }
            if (!arabicOk && !askedInstall) {
                askedInstall = true
                js("window.toast&&window.toast('حمّل صوتًا عربيًا من إعدادات تحويل النص إلى كلام')")
                try { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) } catch (_: Exception) {}
            }
            tts?.setPitch(1.0f)
            tts?.setAudioAttributes(ttsAttrs)              // spoken as navigation guidance: ducks music, uses the right volume
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { if (tts?.isSpeaking != true) dropFocus() }
                @Deprecated("old API") override fun onError(id: String?) { dropFocus() }
                override fun onError(id: String?, code: Int) { dropFocus() }
            })
            useLang(if (isEn) "en" else "ar")              // pick the voice now, so the first sentence starts at once
        }
        tts = if (engine != null) TextToSpeech(this, listener, engine) else TextToSpeech(this, listener)
    }

    private fun hasArabic(): Boolean {
        val t = tts ?: return false
        return try { t.isLanguageAvailable(Locale("ar", "EG")) >= TextToSpeech.LANG_AVAILABLE ||
                     t.isLanguageAvailable(Locale("ar")) >= TextToSpeech.LANG_AVAILABLE } catch (e: Exception) { false }
    }

    /** best installed voice: offline first (no delay), highest quality */
    private fun pickVoice(t: TextToSpeech, en: Boolean): Boolean {
        val vs: Set<Voice> = try { t.voices ?: emptySet() } catch (e: Exception) { emptySet() }
        val lang = if (en) "en" else "ar"
        val best = vs.filter { it.locale.language == lang &&
                !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareBy<Voice>({ it.isNetworkConnectionRequired }, { -it.quality },
                { if (en) (if (it.locale.country == "US") 0 else 1) else (if (it.locale.country == "EG" || it.locale.country == "XA") 0 else 1) }))
            .firstOrNull() ?: return false
        return t.setVoice(best) == TextToSpeech.SUCCESS
    }

    private val ttsAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val am by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val focusReq by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(ttsAttrs).build()
    }
    @Volatile private var hasFocus = false
    private fun dropFocus() { if (hasFocus) { hasFocus = false; try { am.abandonAudioFocusRequest(focusReq) } catch (_: Exception) {} } }

    private fun useLang(lang: String) {
        val t = tts ?: return
        if (lang == ttsLang) return
        val en = lang == "en"
        if (!pickVoice(t, en)) {
            val loc = if (en) Locale.US else Locale("ar")
            if (t.setLanguage(loc) < TextToSpeech.LANG_AVAILABLE && !en) t.setLanguage(Locale("ar", "EG"))
        }
        ttsLang = lang
    }

    private fun say(text: String, lang: String, rate: Float, urgent: Boolean) {
        val t = tts ?: return
        if (!ttsReady) return
        useLang(lang)
        t.setSpeechRate(rate)
        // always replace what is being said: old sentences in a queue are what made it feel late
        if (!urgent && t.isSpeaking) return
        if (!hasFocus) hasFocus = try { am.requestAudioFocus(focusReq) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED } catch (_: Exception) { false }
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "b${System.nanoTime()}")
    }

    private fun loadPrefs() {
        val p = prefObj()
        isEn = p.optString("lang", "ar") == "en"
        rate = p.optDouble("rate", 1.0).toFloat()
        beepsOn = p.optBoolean("beeps", true)
    }

    private fun prefObj(): JSONObject = try { JSONObject(prefs.getString("p", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    // ================= SOS =================
    @SuppressLint("MissingPermission")
    private fun sos() {
        val p = prefObj()
        val en = p.optString("lang", "ar") == "en"
        val lang = if (en) "en" else "ar"
        val phone = p.optString("phone", "").trim()
        val name = p.optString("name", "").ifBlank { if (en) "NoorWayz user" else "مستخدم نور وايز" }
        js("window.onSos&&window.onSos()")
        if (phone.isEmpty()) {
            say(if (en) "No emergency number is set. Ask your family to set it." else "رقم الطوارئ غير مسجَّل. اطلب من أسرتك أن تضيفه من الإعدادات.", lang, 1f, true)
            return
        }
        val l = lastLoc
        val where = if (l != null) "https://maps.google.com/?q=${l.latitude},${l.longitude}" else if (en) "location unknown" else "الموقع غير معروف"
        val msg = if (en) "EMERGENCY from NoorWayz: $name needs help. Location: $where"
                  else "استغاثة من نور وايز: $name يحتاج إلى مساعدة. الموقع: $where"
        var sent = false
        try {
            if (granted(Manifest.permission.SEND_SMS)) {
                val sms = if (Build.VERSION.SDK_INT >= 31) getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
                sms.sendMultipartTextMessage(phone, null, sms.divideMessage(msg), null, null)
                sent = true
            }
        } catch (_: Exception) {}
        say(if (en) (if (sent) "Emergency message sent. Calling your family now." else "Calling your family now.")
            else (if (sent) "أُرسلت رسالة الاستغاثة. سأتصل بأسرتك الآن." else "سأتصل بأسرتك الآن."), lang, 1f, true)
        web.postDelayed({
            try {
                val action = if (granted(Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL
                startActivity(Intent(action, Uri.parse("tel:$phone")))
            } catch (_: Exception) {}
        }, 4000)
    }

    // ================= JS bridge =================
    inner class Bridge {
        @JavascriptInterface fun isNative(): Boolean = true
        @JavascriptInterface fun startCamera() = runOnUiThread { this@MainActivity.startCamera() }
        @JavascriptInterface fun getPrefs(): String = prefs.getString("p", "{}") ?: "{}"
        @JavascriptInterface fun setPrefs(json: String) { prefs.edit().putString("p", json).commit(); loadPrefs() }
        @JavascriptInterface fun speak(text: String, lang: String, rate: Double, urgent: Boolean) = say(text, lang, rate.toFloat(), urgent)
        @JavascriptInterface fun isSpeaking(): Boolean = tts?.isSpeaking == true
        @JavascriptInterface fun quiet(): Boolean = SystemClock.elapsedRealtime() < quietUntil
        @JavascriptInterface fun arabicVoice(): Boolean = arabicOk
        @JavascriptInterface fun startGps() { gpsWanted = true; runOnUiThread { startLocation() } }
        @JavascriptInterface fun sos() = runOnUiThread { this@MainActivity.sos() }
        @JavascriptInterface fun setDim(dim: Boolean) = runOnUiThread {
            dimmed = dim
            window.attributes = window.attributes.apply { screenBrightness = if (dim) 0.01f else -1f }
            // in black-screen mode the camera preview is never seen: hide it to save GPU work
            previewView.alpha = if (dim) 0f else 1f
        }
        @JavascriptInterface fun recStart(audio: Boolean, cap: Double): Boolean {
            runOnUiThread { recAudio = audio; capGB = cap; recWanted = true; startSegment() }
            return videoOk
        }
        @JavascriptInterface fun recCut(protect: Boolean, csv: String, cont: Boolean) =
            runOnUiThread { cutSegment(protect, csv, cont) }
    }
}
