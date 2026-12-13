package com.yahia.yolosensor

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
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
import java.io.File

/**
 * Native shell: hosts the bundled web app (YOLOv8n via ONNX Runtime Web) in a WebView,
 * served from https://appassets.androidplatform.net so camera, GPS and motion sensors
 * work in a secure context. Grants camera/location to the page once Android grants them.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private var gpsWanted = false
    private val lm by lazy { getSystemService(Context.LOCATION_SERVICE) as LocationManager }
    private val locListener = object : LocationListener {
        override fun onLocationChanged(l: Location) = sendLocation(l)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private fun sendLocation(l: Location) {
        fun n(ok: Boolean, v: Double) = if (ok) v.toString() else "null"
        val js = "window.nativeLocation&&window.nativeLocation(${l.latitude},${l.longitude}," +
            "${n(l.hasAccuracy(), l.accuracy.toDouble())},${n(l.hasSpeed(), l.speed.toDouble())}," +
            "${n(l.hasBearing(), l.bearing.toDouble())},${n(l.hasAltitude(), l.altitude)},'${l.provider ?: ""}')"
        runOnUiThread { web.evaluateJavascript(js, null) }
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (!gpsWanted || !granted(Manifest.permission.ACCESS_FINE_LOCATION)) return
        lm.removeUpdates(locListener)
        val providers = lm.allProviders
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (p in providers) {
                lm.requestLocationUpdates(p, 500L, 0f, locListener, mainLooper)
                lm.getLastKnownLocation(p)?.let { sendLocation(it) }
            }
        }
    }

    override fun onResume() { super.onResume(); startLocation() }
    override fun onPause() { lm.removeUpdates(locListener); super.onPause() }
    private val perms = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )
    private val url = "https://appassets.androidplatform.net/assets/www/index.html"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        web = WebView(this)
        setContentView(web)
        WebView.setWebContentsDebuggingEnabled(true) // chrome://inspect for debugging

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
                // Cross-origin isolation lets ONNX Runtime use multi-threaded WASM where supported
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
                    if (granted(Manifest.permission.CAMERA)) request.grant(request.resources)
                    else request.deny()
                }
            }
            override fun onGeolocationPermissionsShowPrompt(
                origin: String, callback: GeolocationPermissions.Callback
            ) {
                callback.invoke(origin, granted(Manifest.permission.ACCESS_FINE_LOCATION), false)
            }
        }

        web.addJavascriptInterface(Bridge(), "Android")

        if (perms.all { granted(it) }) web.loadUrl(url)
        else ActivityCompat.requestPermissions(this, perms, 1)
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, p, res)
        web.loadUrl(url) // load either way; the page reports what is missing
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    /** Called from JS: Android.saveCsv(name, text) → saves to Downloads/YoloSensorCam */
    inner class Bridge {
        @JavascriptInterface
        fun startGps() { gpsWanted = true; runOnUiThread { startLocation() } }

        @JavascriptInterface
        fun saveCsv(name: String, content: String): String = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/YoloSensorCam")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                    ?: throw Exception("Cannot create file")
                contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
                "Saved to Downloads/YoloSensorCam/$name"
            } else {
                val dir = File(getExternalFilesDir(null), "logs").apply { mkdirs() }
                val f = File(dir, name); f.writeText(content)
                "Saved to ${f.absolutePath}"
            }
        } catch (e: Exception) {
            "Save failed: ${e.message}"
        }
    }
}
