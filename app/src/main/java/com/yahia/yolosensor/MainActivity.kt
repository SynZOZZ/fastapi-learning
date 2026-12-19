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
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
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
 * Basira — vision assistant for blind users (optimised for Galaxy M52 / Snapdragon 778G).
 * Native: CameraX preview + analysis + hardware H.264 recording, ONNX Runtime (XNNPACK) YOLO,
 * TTS, GPS, SOS, volume keys, thermal throttling. UI + guidance logic live in the WebView.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var previewView: PreviewView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsLang = ""
    private val prefs by lazy { getSharedPreferences("basira", Context.MODE_PRIVATE) }
    private val url = "https://appassets.androidplatform.net/assets/www/index.html"
    private val folder = "Basira"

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

        tts = TextToSpeech(this) { status -> ttsReady = status == TextToSpeech.SUCCESS }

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
    @Volatile private var minIntervalMs = 70L      // ~14 detections/s max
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
    }

    private fun bindCamera(engine: String) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(Size(640, 480),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(analysisExec) { img -> analyze(img) }
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.SD, FallbackStrategy.higherQualityOrLowerThan(Quality.SD)))
                .build()
            val vc = VideoCapture.withOutput(recorder)
            provider.unbindAll()
            videoOk = try {
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, vc)
                videoCapture = vc; true
            } catch (e: Exception) {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                false
            }
            js("window.nativeReady&&window.nativeReady('$engine',$videoOk)")
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(img: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        val d = detector
        if (d == null || now - lastRun < minIntervalMs) { img.close(); return }
        lastRun = now
        try {
            val raw = img.toBitmap()
            val rot = img.imageInfo.rotationDegrees
            img.close()
            val bmp = if (rot != 0) {
                rotM.reset(); rotM.postRotate(rot.toFloat())
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, rotM, false)
            } else raw
            val t0 = SystemClock.elapsedRealtime()
            val dets = d.detect(bmp)
            val ms = SystemClock.elapsedRealtime() - t0
            val sb = StringBuilder("[")
            dets.forEachIndexed { i, a ->
                if (i > 0) sb.append(',')
                sb.append('[').append(a.x.toInt()).append(',').append(a.y.toInt()).append(',')
                  .append(a.w.toInt()).append(',').append(a.h.toInt()).append(',')
                  .append(String.format(Locale.US, "%.3f", a.s)).append(',').append(a.c).append(']')
            }
            sb.append(']')
            js("window.nativeDets&&window.nativeDets(${sb},${bmp.width},${bmp.height},$ms)")
            if (bmp !== raw) bmp.recycle()
            raw.recycle()
        } catch (e: Throwable) {
            try { img.close() } catch (_: Throwable) {}
        }
    }

    private fun watchThermal() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.addThermalStatusListener(mainExecutor) { s ->
            minIntervalMs = when {
                s >= PowerManager.THERMAL_STATUS_CRITICAL -> 600L
                s >= PowerManager.THERMAL_STATUS_SEVERE -> 300L
                s >= PowerManager.THERMAL_STATUS_MODERATE -> 140L
                else -> 70L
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
        val name = "basira_${stamp()}"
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

    // ================= speech =================
    private fun say(text: String, lang: String, rate: Float, urgent: Boolean) {
        val t = tts ?: return
        if (!ttsReady) return
        if (lang != ttsLang) {
            val loc = if (lang == "en") Locale.US else Locale("ar", "EG")
            if (t.setLanguage(loc) < TextToSpeech.LANG_AVAILABLE && lang != "en") t.setLanguage(Locale("ar"))
            ttsLang = lang
        }
        t.setSpeechRate(rate)
        t.speak(text, if (urgent) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "b${System.nanoTime()}")
    }

    private fun prefObj(): JSONObject = try { JSONObject(prefs.getString("p", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    // ================= SOS =================
    @SuppressLint("MissingPermission")
    private fun sos() {
        val p = prefObj()
        val en = p.optString("lang", "ar") == "en"
        val lang = if (en) "en" else "ar"
        val phone = p.optString("phone", "").trim()
        val name = p.optString("name", "").ifBlank { if (en) "Basira user" else "مستخدم بصيرة" }
        js("window.onSos&&window.onSos()")
        if (phone.isEmpty()) {
            say(if (en) "No emergency number is set. Ask your family to set it." else "رقم الطوارئ مش متسجل. اطلب من أسرتك يضبطه.", lang, 1f, true)
            return
        }
        val l = lastLoc
        val where = if (l != null) "https://maps.google.com/?q=${l.latitude},${l.longitude}" else if (en) "location unknown" else "الموقع غير معروف"
        val msg = if (en) "EMERGENCY from Basira: $name needs help. Location: $where"
                  else "استغاثة من بصيرة: $name محتاج مساعدة. الموقع: $where"
        var sent = false
        try {
            if (granted(Manifest.permission.SEND_SMS)) {
                val sms = if (Build.VERSION.SDK_INT >= 31) getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
                sms.sendMultipartTextMessage(phone, null, sms.divideMessage(msg), null, null)
                sent = true
            }
        } catch (_: Exception) {}
        say(if (en) (if (sent) "Emergency message sent. Calling your family now." else "Calling your family now.")
            else (if (sent) "تم إرسال رسالة الاستغاثة. بتصل بأسرتك دلوقتي." else "بتصل بأسرتك دلوقتي."), lang, 1f, true)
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
        @JavascriptInterface fun setPrefs(json: String) { prefs.edit().putString("p", json).apply() }
        @JavascriptInterface fun speak(text: String, lang: String, rate: Double, urgent: Boolean) = say(text, lang, rate.toFloat(), urgent)
        @JavascriptInterface fun isSpeaking(): Boolean = tts?.isSpeaking == true
        @JavascriptInterface fun startGps() { gpsWanted = true; runOnUiThread { startLocation() } }
        @JavascriptInterface fun sos() = runOnUiThread { this@MainActivity.sos() }
        @JavascriptInterface fun setDim(dim: Boolean) = runOnUiThread {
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
