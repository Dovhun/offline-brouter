package com.offlinebrouter.bridge

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import com.offlinebrouter.AppContainer
import com.offlinebrouter.server.LocalHttpServer
import com.offlinebrouter.storage.ExportManager
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.math.min

/**
 * Pure helper utilities and local-only WebViewClient keeping MainActivity slim and focused.
 */
object WebViewSupport {

    private const val DEFAULT_LAT = 48.9226
    private const val DEFAULT_LON = 24.7111
    private const val DOWNLOAD_CONNECT_TIMEOUT_MS = 5_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 15_000
    const val MAX_WEB_DOWNLOAD_BYTES = 12 * 1024 * 1024
    private val ALLOWED_DOWNLOAD_EXTS = setOf("gpx", "geojson", "kml", "csv")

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

    fun pickBestSavedUrl(
        pendingUrl: String?,
        liveUrl: String?,
        preferPending: Boolean = false,
    ): String? {
        val validPending = pendingUrl?.takeIf(::isLocalUrl)
        val validLive = liveUrl?.takeIf(::isLocalUrl)
        val ordered = if (preferPending) listOfNotNull(validPending, validLive)
        else listOfNotNull(validLive, validPending)
        return ordered.firstOrNull { it.contains('#') }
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

    fun isAllowedLocalOrigin(scheme: String?, host: String?, port: Int, userInfo: String? = null): Boolean {
        if (!userInfo.isNullOrEmpty()) return false
        val s = scheme?.lowercase() ?: return false
        val h = host?.lowercase() ?: return false
        return s == "http" &&
            (h == LocalHttpServer.BIND_HOST || h == "localhost") &&
            port == LocalHttpServer.DEFAULT_PORT
    }

    fun isAllowedLocalOrigin(origin: String?): Boolean {
        if (origin.isNullOrBlank()) return false
        val trimmed = origin.trim()
        val schemeSep = trimmed.indexOf("://")
        if (schemeSep <= 0) return false
        val rest = trimmed.substring(schemeSep + 3)
        val authEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authEnd)
        if (authority.isEmpty() || authority.contains('\\')) return false
        val uri = runCatching { URI("${trimmed.substring(0, schemeSep)}://$authority") }.getOrNull() ?: return false
        return isAllowedLocalOrigin(uri.scheme, uri.host, uri.port, uri.rawUserInfo)
    }

    fun resolveDownloadExtension(rawFormat: String?): String {
        val ext = rawFormat?.trim()?.lowercase()?.ifEmpty { null } ?: return "gpx"
        require(ext in ALLOWED_DOWNLOAD_EXTS) { "Unsupported download format: $ext" }
        return ext
    }

    fun downloadLocalBytes(url: String, maxBytes: Int = MAX_WEB_DOWNLOAD_BYTES): ByteArray {
        require(isAllowedLocalOrigin(url)) { "Blocked non-local download URL" }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = DOWNLOAD_CONNECT_TIMEOUT_MS
            readTimeout = DOWNLOAD_READ_TIMEOUT_MS
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Download failed (HTTP $code)")
            val declaredLen = conn.contentLengthLong
            if (declaredLen > maxBytes.toLong()) throw IOException("Download exceeds $maxBytes byte limit")
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = input.read(buf, 0, min(buf.size.toLong(), maxBytes.toLong() - total + 1L).toInt())
                    if (n < 0) break
                    total += n
                    if (total > maxBytes.toLong()) throw IOException("Download exceeds $maxBytes byte limit")
                    out.write(buf, 0, n)
                }
                return out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    fun downloadLocalRouteShareIntent(
        url: String,
        mimeType: String?,
        exportManager: ExportManager,
    ): Intent {
        val parsed = Uri.parse(url)
        val ext = resolveDownloadExtension(parsed.getQueryParameter("format"))
        val bytes = downloadLocalBytes(url)
        val name = parsed.getQueryParameter("trackname")?.ifBlank { null } ?: "route"
        return exportManager.writeAndCreateShareIntent("$name.$ext", bytes, mimeType ?: "*/*")
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun applyLocalWebViewSettings(webView: WebView) {
        webView.clearCache(true)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            setGeolocationEnabled(true)
            cacheMode = WebSettings.LOAD_NO_CACHE
            allowFileAccess = false
            allowContentAccess = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
    }

    fun createLocalOnlyWebViewClient(context: Context): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri: Uri = request.url
            if (isAllowedLocalOrigin(uri.scheme, uri.host, uri.port, uri.userInfo)) return false
            if (uri.scheme == "http" || uri.scheme == "https") {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            }
            return true
        }
    }
}
