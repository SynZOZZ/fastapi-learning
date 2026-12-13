package com.yahia.yolosensor

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.telephony.SmsManager
import android.util.Base64
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale

/**
 * Basira — vision assistant for blind users.
 * Native side: WebView host, Arabic/English TTS, GPS, video segment storage,
 * volume-key controls (Vol-Down = describe, hold Vol-Up = SOS), SOS SMS + call.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsLang = ""
    private val prefs by lazy { getSharedPreferences("basira", Context.MODE_PRIVATE) }
    private val url = "https://appassets.androidplatform.net/assets/www/index.html"

    private val perms: Array<String> by lazy {
        val p = mutableListOf(
            Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) p += Manifest.permission.WRITE_EXTERNAL_STORAGE
        p.toTypedArray()
    }

    // ---------------- GPS ----------------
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
        val js = "window.nativeLocation&&window.nativeLocation(${l.latitude},${l.longitude}," +
            "${n(l.hasAccuracy(), l.accuracy.toDouble())},${n(l.hasSpeed(), l.speed.toDouble())})"
        runOnUiThread { web.evaluateJavascript(js, null) }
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

    // ---------------- lifecycle ----------------
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        tts = TextToSpeech(this) { status -> ttsReady = status == TextToSpeech.SUCCESS }

        web = WebView(this)
        setContentView(web)
        WebView.setWebContentsDebuggingEnabled(true)

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setGeolocationEnabled(true)
            allowFileAccess = false
            allowContentAccess = false
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                val r = loader.shouldInterceptRequest(req.url) ?: return null
                val h = HashMap<String, String>(r.responseHeaders ?: emptyMap())
                h["Cross-Origin-Opener-Policy"] = "same-origin"
                h["Cross-Origin-Embedder-Policy"] = "require-corp"
                h["Cross-Origin-Resource-Policy"] = "same-origin"
                r.responseHeaders = h
                val p = req.url.path ?: ""
                if (p.endsWith(".mjs") || p.endsWith(".js")) r.mimeType = "text/javascript"
                if (p.endsWith(".wasm")) r.mimeType = "application/wasm"
                return r
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val ok = request.resources.filter {
                        (it == PermissionRequest.RESOURCE_VIDEO_CAPTURE && granted(Manifest.permission.CAMERA)) ||
                        (it == PermissionRequest.RESOURCE_AUDIO_CAPTURE && granted(Manifest.permission.RECORD_AUDIO))
                    }
                    if (ok.isEmpty()) request.deny() else request.grant(ok.toTypedArray())
                }
            }
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                callback.invoke(origin, granted(Manifest.permission.ACCESS_FINE_LOCATION), false)
            }
        }

        web.addJavascriptInterface(Bridge(), "Android")

        if (perms.all { granted(it) }) web.loadUrl(url)
        else ActivityCompat.requestPermissions(this, perms, 1)
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, p, res)
        web.loadUrl(url)
    }

    override fun onResume() { super.onResume(); startLocation() }

    override fun onDestroy() {
        lm.removeUpdates(locListener)
        tts?.shutdown()
        web.destroy()
        super.onDestroy()
    }

    // ---------------- volume keys ----------------
    private var upDownAt = 0L
    private var sosFired = false

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        when (e.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0)
                    web.evaluateJavascript("window.describeNow&&window.describeNow()", null)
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

    // ---------------- speech ----------------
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

    // ---------------- SOS ----------------
    @SuppressLint("MissingPermission")
    private fun sos() {
        val p = prefObj()
        val en = p.optString("lang", "ar") == "en"
        val phone = p.optString("phone", "").trim()
        val name = p.optString("name", "").ifBlank { if (en) "Basira user" else "مستخدم بصيرة" }
        web.evaluateJavascript("window.onSos&&window.onSos()", null)
        if (phone.isEmpty()) {
            say(if (en) "No emergency number is set. Ask your family to set it." else "رقم الطوارئ مش متسجل. اطلب من أسرتك يضبطه.", if (en) "en" else "ar", 1f, true)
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
        } catch (e: Exception) { }
        say(if (en) (if (sent) "Emergency message sent. Calling your family now." else "Calling your family now.")
            else (if (sent) "تم إرسال رسالة الاستغاثة. بتصل بأسرتك دلوقتي." else "بتصل بأسرتك دلوقتي."), if (en) "en" else "ar", 1f, true)
        web.postDelayed({
            try {
                val action = if (granted(Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL
                startActivity(Intent(action, Uri.parse("tel:$phone")))
            } catch (e: Exception) { }
        }, 4000)
    }

    // ---------------- recording storage ----------------
    private class Seg(val out: OutputStream, val uri: Uri?, val file: File?)
    private val segs = HashMap<Int, Seg>()
    private var nextId = 1
    private val folder = "Basira"

    private fun moviesDir() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), folder).apply { mkdirs() }

    private fun enforceCap(capGB: Double) {
        val cap = (capGB * 1024 * 1024 * 1024).toLong()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val col = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val items = mutableListOf<Triple<Long, Long, String>>()
            contentResolver.query(col, arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DISPLAY_NAME),
                "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?", arrayOf("%Movies/$folder%"),
                "${MediaStore.Video.Media.DATE_ADDED} ASC")?.use { c ->
                while (c.moveToNext()) items += Triple(c.getLong(0), c.getLong(1), c.getString(2) ?: "")
            }
            var total = items.sumOf { it.second }
            for ((id, size, name) in items) {
                if (total <= cap) break
                if (name.contains("_ALERT")) continue
                try { contentResolver.delete(ContentUris.withAppendedId(col, id), null, null); total -= size } catch (e: Exception) { }
            }
        } else {
            val files = moviesDir().listFiles()?.filter { it.extension in listOf("mp4", "webm") }?.sortedBy { it.lastModified() } ?: return
            var total = files.sumOf { it.length() }
            for (f in files) { if (total <= cap) break; if (f.name.contains("_ALERT")) continue; total -= f.length(); f.delete() }
        }
    }

    private fun writeCsv(name: String, csv: String) {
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
        } catch (e: Exception) { }
    }

    // ---------------- JS bridge ----------------
    inner class Bridge {
        @JavascriptInterface fun getPrefs(): String = prefs.getString("p", "{}") ?: "{}"
        @JavascriptInterface fun setPrefs(json: String) { prefs.edit().putString("p", json).apply() }
        @JavascriptInterface fun speak(text: String, lang: String, rate: Double, urgent: Boolean) = say(text, lang, rate.toFloat(), urgent)
        @JavascriptInterface fun isSpeaking(): Boolean = tts?.isSpeaking == true
        @JavascriptInterface fun startGps() { gpsWanted = true; runOnUiThread { startLocation() } }
        @JavascriptInterface fun sos() { runOnUiThread { this@MainActivity.sos() } }
        @JavascriptInterface fun setDim(dim: Boolean) {
            runOnUiThread { window.attributes = window.attributes.apply { screenBrightness = if (dim) 0.01f else -1f } }
        }

        @JavascriptInterface
        fun recStart(name: String, mime: String): Int = try {
            val id = nextId++
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cv = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, mime)
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/$folder")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv)!!
                segs[id] = Seg(contentResolver.openOutputStream(uri)!!, uri, null)
            } else {
                val f = File(moviesDir(), name)
                segs[id] = Seg(FileOutputStream(f), null, f)
            }
            id
        } catch (e: Exception) { -1 }

        @JavascriptInterface
        fun recAppend(id: Int, b64: String) {
            try { segs[id]?.out?.write(Base64.decode(b64, Base64.DEFAULT)) } catch (e: Exception) { }
        }

        @JavascriptInterface
        fun recFinish(id: Int, protect: Boolean, csvName: String, csv: String, capGB: Double) {
            val s = segs.remove(id) ?: return
            try { s.out.close() } catch (e: Exception) { }
            val tag = if (protect) "_ALERT" else ""
            try {
                if (s.uri != null) {
                    val cv = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    if (protect) {
                        contentResolver.query(s.uri, arrayOf(MediaStore.Video.Media.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) { val n = c.getString(0); cv.put(MediaStore.Video.Media.DISPLAY_NAME, n.replaceFirst(".", "$tag.")) }
                        }
                    }
                    contentResolver.update(s.uri, cv, null, null)
                } else if (protect && s.file != null) {
                    s.file.renameTo(File(s.file.parentFile, s.file.name.replaceFirst(".", "$tag.")))
                }
            } catch (e: Exception) { }
            writeCsv(csvName.replaceFirst(".", "$tag."), csv)
            enforceCap(capGB)
        }
    }
}
