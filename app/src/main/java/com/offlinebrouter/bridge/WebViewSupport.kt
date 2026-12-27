package com.offlinebrouter.bridge

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import com.offlinebrouter.AppContainer
import com.offlinebrouter.server.LocalHttpServer
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import org.json.JSONObject

/**
 * Pure helper utilities and local-only WebViewClient keeping MainActivity slim and focused.
 */
object WebViewSupport {

    private const val DEFAULT_LAT = 48.9226
    private const val DEFAULT_LON = 24.7111

    const val CLOSE_WEB_MODAL_JS =
        "(function(){ return window.closeActiveWebModal ? window.closeActiveWebModal() : false; })()"

    fun createWebModalBackCallback(
        dispatcher: OnBackPressedDispatcher,
        evaluateCloseJs: ((String?) -> Unit) -> Unit,
        onStaleState: () -> Unit,
    ): OnBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            evaluateCloseJs { result ->
                if (result != "true") {
                    isEnabled = false
                    onStaleState()
                    dispatcher.onBackPressed()
                }
            }
        }
    }

    fun createWebModalBackCallback(
        dispatcher: OnBackPressedDispatcher,
        webView: WebView,
        isAlive: () -> Boolean,
        onStaleState: () -> Unit,
    ): OnBackPressedCallback = createWebModalBackCallback(
        dispatcher = dispatcher,
        evaluateCloseJs = { cb ->
            if (isAlive()) webView.evaluateJavascript(CLOSE_WEB_MODAL_JS) { res -> if (isAlive()) cb(res) }
        },
        onStaleState = { if (isAlive()) onStaleState() },
    )

    fun isLocalUrl(url: String?): Boolean =
        !url.isNullOrBlank() && url.startsWith(AppContainer.LOCAL_BASE_URL)

    fun unwrapJsLocalUrl(rawJsResult: String?): String? {
        if (rawJsResult.isNullOrBlank() || rawJsResult == "null") return null
        return runCatching { JSONObject("{\"v\":$rawJsResult}").getString("v") }
            .getOrNull()
            ?.takeIf(::isLocalUrl)
    }

    fun pickBestSavedUrl(pendingUrl: String?, liveUrl: String?): String? {
        val validPending = pendingUrl?.takeIf(::isLocalUrl)
        val validLive = liveUrl?.takeIf(::isLocalUrl)
        return listOfNotNull(validPending, validLive).firstOrNull { it.contains('#') }
            ?: validLive
            ?: validPending
    }

    fun parseViewportJson(
        rawJsResult: String?,
        fallback: Triple<Double, Double, BBox?>?,
    ): Triple<Double, Double, BBox?> {
        val base = fallback ?: Triple(DEFAULT_LAT, DEFAULT_LON, null)
        if (rawJsResult.isNullOrBlank() || rawJsResult == "null") return base
        return runCatching {
            val unwrapped = JSONObject("{\"v\":$rawJsResult}").getString("v")
            if (unwrapped.isBlank()) return base
            val obj = JSONObject(unwrapped)
            val lat = obj.getDouble("lat")
            val lon = obj.getDouble("lon")
            if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return base
            val bbox = obj.optJSONObject("bounds")?.let {
                runCatching { BBox(it.getDouble("west"), it.getDouble("south"), it.getDouble("east"), it.getDouble("north")) }.getOrNull()
            }
            Triple(lat, lon, bbox)
        }.getOrDefault(base)
    }

    fun createLocalOnlyWebViewClient(context: Context): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri: Uri = request.url
            val host = uri.host.orEmpty()
            if (host == LocalHttpServer.BIND_HOST || host == "localhost") return false
            if (uri.scheme == "http" || uri.scheme == "https") {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            }
            return true
        }
    }
}
