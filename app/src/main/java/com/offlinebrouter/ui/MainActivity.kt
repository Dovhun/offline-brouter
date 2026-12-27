package com.offlinebrouter.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.offlinebrouter.AppContainer
import com.offlinebrouter.BuildConfig
import com.offlinebrouter.bridge.AppWebChromeClient
import com.offlinebrouter.bridge.WebAppBridge
import com.offlinebrouter.databinding.ActivityMainBinding
import com.offlinebrouter.nav.LocationCompassProvider
import com.offlinebrouter.server.LocalHttpServer
import com.offlinebrouter.storage.ExportManager
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Single full-screen Activity hosting brouter-web in a WebView backed by 127.0.0.1:17777.
 * Starts the backend in onStart(), stops in onStop(), and applies Android 15+ system bar insets.
 */
class MainActivity : AppCompatActivity(), DataManagerSheet.Host {

    private lateinit var binding: ActivityMainBinding
    private lateinit var container: AppContainer
    private lateinit var navProvider: LocationCompassProvider
    private var webViewLoaded = false
    private var lastSeenMapsToken = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        configureSystemBars()
        container = AppContainer.from(this)
        navProvider = LocationCompassProvider(this, container.bRouterEngine) { binding.webView }
        configureWebView()
        setupControls()
        setupBackNavigation()
    }

    override fun onStart() {
        super.onStart()
        if (!webViewLoaded) binding.startupProgress.isVisible = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { container.startBackend() } }
            binding.startupProgress.isVisible = false
            result.onSuccess {
                if (!webViewLoaded) {
                    webViewLoaded = true
                    lastSeenMapsToken = container.downloadStateHolder.state.value.mapsChangedToken
                    binding.webView.loadUrl(AppContainer.LOCAL_BASE_URL)
                } else if (container.downloadStateHolder.state.value.mapsChangedToken != lastSeenMapsToken) {
                    onOfflineLayersChanged()
                }
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "Failed to start local router: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        container.stopBackend()
    }

    override fun onDestroy() {
        binding.webView.removeJavascriptInterface(JS_BRIDGE_NAME)
        binding.webView.destroy()
        super.onDestroy()
    }

    override fun onOfflineLayersChanged() {
        lastSeenMapsToken = container.downloadStateHolder.state.value.mapsChangedToken
        binding.webView.evaluateJavascript("window.OfflineBRouterBridge && window.OfflineBRouterBridge.reloadOfflineLayers()", null)
    }

    override fun onProfilesChanged() {
        val json = JSONArray().apply { for (p in container.fileStore.listProfiles()) put(p.name) }.toString()
        binding.webView.evaluateJavascript("window.OfflineBRouterBridge && window.OfflineBRouterBridge.refreshProfiles($json)", null)
    }

    private fun configureSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }
        ViewCompat.requestApplyInsets(binding.rootContainer)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        val bridge = WebAppBridge(
            segmentManager = container.segmentManager,
            fileStore = container.fileStore,
            bRouterEngine = container.bRouterEngine,
            onOpenDataManager = ::showDataManagerSheet,
            onOpenExportDialog = ::showExportRouteDialog,
            onNoRouteToExport = { Toast.makeText(this, com.offlinebrouter.R.string.export_no_route, Toast.LENGTH_SHORT).show() },
            onExportError = { msg -> Toast.makeText(this, "Export error: $msg", Toast.LENGTH_LONG).show() },
            onSetNavHudEnabled = navProvider::setEnabled,
            onViewportUpdated = { lat, lon, bbox -> container.lastViewport = Triple(lat, lon, bbox) },
        )
        binding.webView.apply {
            clearCache(true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.setGeolocationEnabled(true)
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            addJavascriptInterface(bridge, JS_BRIDGE_NAME)
            webChromeClient = AppWebChromeClient(this@MainActivity)
            webViewClient = LocalOnlyWebViewClient()
            setDownloadListener { url, _, _, mimeType, _ -> handleWebDownload(url, mimeType) }
        }
    }

    private fun setupControls() { binding.dataManagerFab.setOnClickListener { queryViewportAndOpenSheet() } }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) binding.webView.goBack()
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })
    }

    private fun queryViewportAndOpenSheet() {
        binding.webView.evaluateJavascript("(window.OfflineBRouterBridge && window.OfflineBRouterBridge.getViewportJson()) || ''") { raw ->
            val (lat, lon, bbox) = parseViewportJson(raw)
            showDataManagerSheet(lat, lon, bbox)
        }
    }

    private fun parseViewportJson(rawJsResult: String?): Triple<Double, Double, BBox?> {
        val fallback = container.lastViewport ?: Triple(DEFAULT_LAT, DEFAULT_LON, null)
        if (rawJsResult.isNullOrBlank() || rawJsResult == "null") return fallback
        return runCatching {
            val unwrapped = JSONObject("{\"v\":$rawJsResult}").getString("v")
            if (unwrapped.isBlank()) return fallback
            val obj = JSONObject(unwrapped)
            val lat = obj.getDouble("lat")
            val lon = obj.getDouble("lon")
            if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return fallback
            val bbox = obj.optJSONObject("bounds")?.let {
                runCatching { BBox(it.getDouble("west"), it.getDouble("south"), it.getDouble("east"), it.getDouble("north")) }.getOrNull()
            }
            Triple(lat, lon, bbox).also { container.lastViewport = it }
        }.getOrDefault(fallback)
    }

    private fun showDataManagerSheet(lat: Double, lon: Double, bbox: BBox?) {
        if (isFinishing || isDestroyed) return
        if (supportFragmentManager.findFragmentByTag(DataManagerSheet.TAG) != null) return
        DataManagerSheet.newInstance(lat, lon, bbox).show(supportFragmentManager, DataManagerSheet.TAG)
    }

    private fun handleWebDownload(url: String, mimeType: String?) {
        val parsed = Uri.parse(url)
        if (parsed.host != LocalHttpServer.BIND_HOST && parsed.host != "localhost") return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = java.net.URL(url).openStream().use { it.readBytes() }
                    val ext = parsed.getQueryParameter("format")?.lowercase() ?: "gpx"
                    val name = parsed.getQueryParameter("trackname")?.ifBlank { null } ?: "route"
                    container.exportManager.writeAndCreateShareIntent("$name.$ext", bytes, mimeType ?: "*/*")
                }
            }
            result.onSuccess { intent ->
                startActivity(Intent.createChooser(intent, "Share route"))
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "Download failed: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showExportRouteDialog(payload: ExportManager.PendingRoute) {
        runOnUiThread {
            try {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (supportFragmentManager.findFragmentByTag(ExportRouteDialog.TAG) != null) return@runOnUiThread
                container.exportManager.pendingRoute = payload
                ExportRouteDialog().show(supportFragmentManager, ExportRouteDialog.TAG)
            } catch (t: Throwable) {
                Toast.makeText(this, "Cannot open export dialog: ${t.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private inner class LocalOnlyWebViewClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri: Uri = request.url
            val host = uri.host.orEmpty()
            if (host == LocalHttpServer.BIND_HOST || host == "localhost") return false
            if (uri.scheme == "http" || uri.scheme == "https") {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            }
            return true
        }
    }

    companion object {
        private const val JS_BRIDGE_NAME = "AndroidBridge"
        private const val DEFAULT_LAT = 48.9226
        private const val DEFAULT_LON = 24.7111
    }
}
