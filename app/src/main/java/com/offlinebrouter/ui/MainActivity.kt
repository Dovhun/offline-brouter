package com.offlinebrouter.ui

import android.content.Intent
import android.os.Bundle
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.offlinebrouter.AppContainer
import com.offlinebrouter.AppLocaleManager
import com.offlinebrouter.BuildConfig
import com.offlinebrouter.R
import com.offlinebrouter.bridge.AppWebChromeClient
import com.offlinebrouter.bridge.Rd5DownloadBridgeHelper
import com.offlinebrouter.bridge.WebAppBridge
import com.offlinebrouter.bridge.WebViewSupport
import com.offlinebrouter.databinding.ActivityMainBinding
import com.offlinebrouter.nav.LocationCompassProvider
import com.offlinebrouter.storage.ExportManager
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Single full-screen Activity hosting brouter-web in a WebView backed by 127.0.0.1:17777.
 * Starts the backend in onStart(), stops in onStop(), preserves map/route hash across
 * locale-triggered recreation, and applies Android 15+ system bar insets.
 */
class MainActivity : AppCompatActivity(), DataManagerSheet.Host {

    private lateinit var binding: ActivityMainBinding
    private lateinit var container: AppContainer
    private lateinit var navProvider: LocationCompassProvider
    private lateinit var rd5DownloadHelper: Rd5DownloadBridgeHelper
    private lateinit var webModalBackCallback: OnBackPressedCallback
    private val notifPermission = NotificationPermissionRequester(this) { this }
    private var startJob: Job? = null
    private var webViewLoaded = false
    private var lastSeenMapsToken = 0L
    private var initialWebUrl: String = AppContainer.LOCAL_BASE_URL
    private var pendingWebUrl: String? = null
    private var pendingWebUrlFresh = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        configureSystemBars()
        container = AppContainer.from(this)
        initialWebUrl = savedInstanceState?.getString(STATE_WEB_URL)
            ?.takeIf(WebViewSupport::isLocalUrl) ?: AppContainer.LOCAL_BASE_URL
        navProvider = LocationCompassProvider(this, container.bRouterEngine) { binding.webView }
        rd5DownloadHelper = Rd5DownloadBridgeHelper(
            this, container, lifecycleScope, notifPermission::requestOnceIfNeeded,
        ) { binding.webView }
        setupBackNavigation()
        configureWebView()
        setupControls()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val saved = WebViewSupport.pickBestSavedUrl(pendingWebUrl, binding.webView.url, pendingWebUrlFresh)
        if (saved != null) outState.putString(STATE_WEB_URL, saved)
    }

    override fun onStart() {
        super.onStart()
        if (!webViewLoaded) binding.startupProgress.isVisible = true
        startJob?.cancel()
        startJob = lifecycleScope.launch {
            val result = runCatching { container.startBackendAsync() }
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
            binding.startupProgress.isVisible = false
            result.onSuccess {
                if (!webViewLoaded) {
                    webViewLoaded = true
                    lastSeenMapsToken = container.downloadStateHolder.state.value.mapsChangedToken
                    binding.webView.loadUrl(initialWebUrl)
                } else if (container.downloadStateHolder.state.value.mapsChangedToken != lastSeenMapsToken) {
                    onOfflineLayersChanged()
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                Toast.makeText(this@MainActivity, getString(R.string.main_router_start_failed, err.message ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        pendingWebUrl = null; pendingWebUrlFresh = false
        if (webViewLoaded) binding.webView.evaluateJavascript("window.AppI18n && window.AppI18n.refresh()", null)
    }

    override fun onStop() {
        startJob?.cancel(); startJob = null
        super.onStop(); container.stopBackendAsync()
    }

    override fun onDestroy() {
        binding.webView.removeJavascriptInterface(JS_BRIDGE_NAME)
        binding.webView.destroy(); super.onDestroy()
    }

    override fun onOfflineLayersChanged() {
        lastSeenMapsToken = container.downloadStateHolder.state.value.mapsChangedToken
        binding.webView.evaluateJavascript("window.OfflineBRouterBridge && window.OfflineBRouterBridge.reloadOfflineLayers()", null)
    }

    override fun onProfilesChanged() {
        val json = JSONArray().apply { for (p in container.fileStore.listProfiles()) put(p.name) }.toString()
        binding.webView.evaluateJavascript("window.OfflineBRouterBridge && window.OfflineBRouterBridge.refreshProfiles($json)", null)
    }

    private fun openLanguagePicker() {
        if (isFinishing || isDestroyed) return
        binding.webView.evaluateJavascript("window.location.href") { raw ->
            val captured = WebViewSupport.unwrapJsLocalUrl(raw)
            if (!isFinishing && !isDestroyed) {
                AppLocaleManager.showLanguagePicker(
                    context = this,
                    onBeforeApply = { pendingWebUrl = captured; pendingWebUrlFresh = captured != null },
                ) {
                    binding.webView.evaluateJavascript("window.AppI18n && window.AppI18n.refresh()", null)
                    binding.webView.postDelayed({ pendingWebUrl = null; pendingWebUrlFresh = false }, 2_000L)
                }
            }
        }
    }

    private fun configureSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }
        ViewCompat.requestApplyInsets(binding.rootContainer)
    }

    private fun configureWebView() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        val bridge = WebAppBridge(
            segmentManager = container.segmentManager,
            fileStore = container.fileStore,
            bRouterEngine = container.bRouterEngine,
            onOpenDataManager = ::showDataManagerSheet,
            onOpenExportDialog = ::showExportRouteDialog,
            onNoRouteToExport = { Toast.makeText(this, R.string.export_no_route, Toast.LENGTH_SHORT).show() },
            onExportError = { msg -> Toast.makeText(this, getString(R.string.main_export_error_fmt, msg), Toast.LENGTH_LONG).show() },
            onSetNavHudEnabled = navProvider::setEnabled,
            onViewportUpdated = { lat, lon, bbox -> container.lastViewport = Triple(lat, lon, bbox) },
            isOnlineProvider = container::isDeviceOnline,
            onOpenDataManagerTarget = ::showDataManagerSheet,
            onDownloadMissingRd5 = rd5DownloadHelper::startDownload,
            onCancelMissingRd5 = rd5DownloadHelper::cancel,
            languageProvider = container::effectiveLanguage,
            onOpenLanguagePicker = ::openLanguagePicker,
            onWebModalOpen = ::handleWebModalOpen,
        )
        binding.webView.apply {
            WebViewSupport.applyLocalWebViewSettings(this)
            addJavascriptInterface(bridge, JS_BRIDGE_NAME)
            webChromeClient = AppWebChromeClient(this@MainActivity)
            webViewClient = WebViewSupport.createLocalOnlyWebViewClient(this@MainActivity)
            setDownloadListener { url, _, _, mimeType, _ -> handleWebDownload(url, mimeType) }
        }
    }

    private fun setupControls() { binding.dataManagerFab.setOnClickListener { queryViewportAndOpenSheet() } }

    private fun handleWebModalOpen(open: Boolean) {
        if (isDestroyed) return
        webModalBackCallback.isEnabled = open
        if (open) binding.dataManagerFab.hide() else binding.dataManagerFab.show()
    }

    private fun setupBackNavigation() {
        webModalBackCallback = WebViewSupport.createWebModalBackCallback(
            onBackPressedDispatcher, binding.webView, { !isFinishing && !isDestroyed }, binding.dataManagerFab::show,
        )
        onBackPressedDispatcher.addCallback(this, webModalBackCallback)
    }

    private fun queryViewportAndOpenSheet() {
        binding.webView.evaluateJavascript("(window.OfflineBRouterBridge && window.OfflineBRouterBridge.getViewportJson()) || ''") { raw ->
            val vp = WebViewSupport.parseViewportJson(raw, container.lastViewport)
            container.lastViewport = vp
            showDataManagerSheet(vp.first, vp.second, vp.third)
        }
    }

    private fun showDataManagerSheet(
        lat: Double, lon: Double, bbox: BBox?,
        initialTab: Int = DataManagerSheet.TAB_REGIONS,
        focusRegionId: String? = null,
        prefillTileId: String? = null,
    ) {
        if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved) return
        if (supportFragmentManager.findFragmentByTag(DataManagerSheet.TAG) != null) return
        DataManagerSheet.newInstance(lat, lon, bbox, initialTab, focusRegionId, prefillTileId)
            .show(supportFragmentManager, DataManagerSheet.TAG)
    }

    private fun handleWebDownload(url: String, mimeType: String?) {
        if (!WebViewSupport.isAllowedLocalOrigin(url)) return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { WebViewSupport.downloadLocalRouteShareIntent(url, mimeType, container.exportManager) }
            }
            result.onSuccess { intent ->
                startActivity(Intent.createChooser(intent, getString(R.string.main_share_route_chooser)))
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, getString(R.string.main_download_failed_fmt, err.message ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showExportRouteDialog(payload: ExportManager.PendingRoute) {
        runOnUiThread {
            try {
                if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved ||
                    supportFragmentManager.findFragmentByTag(ExportRouteDialog.TAG) != null
                ) return@runOnUiThread
                container.exportManager.pendingRoute = payload
                ExportRouteDialog().show(supportFragmentManager, ExportRouteDialog.TAG)
            } catch (t: Throwable) {
                Toast.makeText(this, getString(R.string.main_cannot_open_export_fmt, t.message ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        private const val JS_BRIDGE_NAME = "AndroidBridge"
        private const val STATE_WEB_URL = "state_web_url"
    }
}
