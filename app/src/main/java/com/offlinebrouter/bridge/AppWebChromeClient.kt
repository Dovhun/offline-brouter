package com.offlinebrouter.bridge

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.net.URI

/**
 * WebChromeClient supporting:
 * 1) Loopback-only WebView Geolocation prompts (127.0.0.1 / localhost) with runtime location permission.
 * 2) Android SAF file picker (ACTION_OPEN_DOCUMENT, wildcard MIME) for brouter-web GPX/KML/GeoJSON import.
 * 3) Forwarding WebView JS console messages to Logcat under tag "WebViewJS".
 */
class AppWebChromeClient(
    private val activity: ComponentActivity,
) : WebChromeClient(), DefaultLifecycleObserver {

    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private val fileCallbackSlot = PendingCallbackSlot<Array<Uri>>()

    private val locationPermLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        resolvePendingGeolocation(granted)
    }

    private val fileChooserLauncher = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uris = extractSelectedUris(result.resultCode, result.data)
        resolvePendingFileChooser(uris)
    }

    init {
        activity.lifecycle.addObserver(this)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        resolvePendingGeolocation(false)
        resolvePendingFileChooser(null)
    }

    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
        val text = "${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
        when (consoleMessage.messageLevel()) {
            ConsoleMessage.MessageLevel.ERROR -> Log.e(JS_LOG_TAG, text)
            ConsoleMessage.MessageLevel.WARNING -> Log.w(JS_LOG_TAG, text)
            else -> Log.d(JS_LOG_TAG, text)
        }
        return true
    }

    override fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: GeolocationPermissions.Callback?,
    ) {
        if (callback == null) return
        if (!isAllowedLocalOrigin(origin)) {
            callback.invoke(origin, false, false)
            return
        }
        if (hasLocationPermission()) {
            callback.invoke(origin, true, false)
            return
        }
        resolvePendingGeolocation(false)
        pendingGeoOrigin = origin
        pendingGeoCallback = callback
        runCatching {
            locationPermLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        }.onFailure {
            resolvePendingGeolocation(false)
        }
    }

    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?,
    ): Boolean {
        if (filePathCallback == null) return false
        fileCallbackSlot.replace { uris -> filePathCallback.onReceiveValue(uris) }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        }
        return runCatching {
            fileChooserLauncher.launch(intent)
            true
        }.getOrElse { err ->
            Log.e(JS_LOG_TAG, "Failed to launch file chooser: ${err.message}")
            resolvePendingFileChooser(null)
            false
        }
    }

    private fun resolvePendingFileChooser(uris: Array<Uri>?) {
        fileCallbackSlot.resolve(uris)
    }

    private fun resolvePendingGeolocation(granted: Boolean) {
        val cb = pendingGeoCallback ?: return
        val origin = pendingGeoOrigin
        pendingGeoCallback = null
        pendingGeoOrigin = null
        runCatching { cb.invoke(origin, granted, false) }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(activity, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(activity, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun extractSelectedUris(resultCode: Int, data: Intent?): Array<Uri>? {
        if (resultCode != Activity.RESULT_OK || data == null) return null
        val single = data.data
        if (single != null) return arrayOf(single)
        val clip = data.clipData ?: return null
        if (clip.itemCount <= 0) return null
        val list = ArrayList<Uri>(clip.itemCount)
        for (i in 0 until clip.itemCount) {
            clip.getItemAt(i)?.uri?.let { list.add(it) }
        }
        return if (list.isEmpty()) null else list.toTypedArray()
    }

    /** Pure-JVM slot ensuring superseded callbacks always resolve with null so inputs never lock up. */
    class PendingCallbackSlot<T> {
        private var current: ((T?) -> Unit)? = null

        fun replace(next: ((T?) -> Unit)?) {
            val prev = current
            current = next
            if (prev != null && prev !== next) runCatching { prev(null) }
        }

        fun resolve(value: T?) {
            val cb = current ?: return
            current = null
            runCatching { cb(value) }
        }

        fun hasPending(): Boolean = current != null
    }

    companion object {
        private const val JS_LOG_TAG = "WebViewJS"

        /** Pure-JVM allowlist: permits only local loopback HTTP origins (127.0.0.1 or localhost). */
        fun isAllowedLocalOrigin(origin: String?): Boolean {
            if (origin.isNullOrBlank()) return false
            val uri = runCatching { URI(origin.trim()) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.lowercase() ?: return false
            return scheme == "http" && (host == "127.0.0.1" || host == "localhost")
        }
    }
}
