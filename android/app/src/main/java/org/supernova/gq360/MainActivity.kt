package org.supernova.gq360

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.File

/**
 * L'app = la web app Green Quest 360 (accueil, conseils, assemblage, envoi Drive), embarquée dans l'APK
 * pour fonctionner hors ligne, + une prise de vue native (ultra grand-angle, exposition verrouillée,
 * photos pleine résolution) appelée depuis le JavaScript via window.GQNative.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private val host = "appassets.androidplatform.net"

    private val capture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val json = if (r.resultCode == RESULT_OK) r.data?.getStringExtra(CaptureActivity.EXTRA_RESULT) else null
        web.evaluateJavascript("window.__gqNativeResult && window.__gqNativeResult(${JSONObject.quote(json ?: "")})", null)
    }

    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        perms.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))

        val loader = WebViewAssetLoader.Builder()
            .setDomain(host)
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/shots/", WebViewAssetLoader.InternalStoragePathHandler(this, File(filesDir, "shots").apply { mkdirs() }))
            .build()

        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION") databaseEnabled = true
            setGeolocationEnabled(true)
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url).also { if (it == null && request.url.host == host) android.util.Log.w("GQ360", "introuvable : ${request.url}") }
            override fun onPageFinished(view: WebView, url: String) { android.util.Log.d("GQ360", "page chargée : $url") }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // Liens externes (Drive…) : on les ouvre dans le navigateur
                if (request.url.host != host) { startActivity(Intent(Intent.ACTION_VIEW, request.url)); return true }
                return false
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                callback.invoke(origin, true, false)
            }
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                android.util.Log.d("GQ360", "${m.messageLevel()} ${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                return true
            }
        }
        if (0 != (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)) WebView.setWebContentsDebuggingEnabled(true)
        web.addJavascriptInterface(Bridge(), "GQNative")
        setContentView(web)
        if (savedInstanceState == null) web.loadUrl("https://$host/assets/www/index.html")
        else web.restoreState(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); web.saveState(outState) }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("(window.__gqBack && window.__gqBack()) ? 1 : 0") { handled -> if (handled != "1") @Suppress("DEPRECATION") super.onBackPressed() }
    }

    inner class Bridge {
        @JavascriptInterface fun version(): String = "1"

        /** opts : { captureId, lang, retake?: { targets, refYaw, exposure } } */
        @JavascriptInterface fun startCapture(opts: String) {
            runOnUiThread { capture.launch(Intent(this@MainActivity, CaptureActivity::class.java).putExtra(CaptureActivity.EXTRA_OPTS, opts)) }
        }

        /** Repère d'orientation en cours (0 = capteur arrêté : reprise ciblée impossible). */
        @JavascriptInterface fun orientationSession(): String = if (OrientationKeeper.running) OrientationKeeper.session.toString() else "0"

        @JavascriptInterface fun releaseOrientation() { runOnUiThread { OrientationKeeper.stop() } }

        /** Supprime les fichiers natifs d'une prise (une fois copiés dans l'app). */
        @JavascriptInterface fun deleteShots(captureId: String) {
            val safe = captureId.replace(Regex("[^A-Za-z0-9_-]"), "")
            if (safe.isNotEmpty()) File(filesDir, "shots/$safe").deleteRecursively()
        }

        @JavascriptInterface fun openUrl(url: String) { runOnUiThread { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
    }
}
