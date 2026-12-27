package com.offlinebrouter.bridge

import android.content.Context
import android.os.SystemClock
import android.webkit.WebView
import com.offlinebrouter.AppContainer
import com.offlinebrouter.R
import com.offlinebrouter.data.DownloadStateHolder.Status
import com.offlinebrouter.data.RegionDownloadService
import com.offlinebrouter.storage.SegmentTileMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Bridges in-place .rd5 segment downloads from the WebView missing-tile banner to
 * RegionDownloadService and pushes live progress / completion / error events back to JS.
 */
class Rd5DownloadBridgeHelper(
    private val context: Context,
    private val container: AppContainer,
    private val scope: CoroutineScope,
    private val onBeforeStart: () -> Unit = {},
    private val webViewProvider: () -> WebView?,
) {
    private var collectorJob: Job? = null
    private var tracking = false
    private var seenRunning = false
    private var startDataToken = 0L
    private var lastEmitMs = 0L
    private var lastEmitPct = -1
    private var lastEmitHeadline = ""

    fun startDownload(tileFiles: List<String>) {
        val lctx = container.localizedContext()
        val valid = tileFiles.filter { SegmentTileMath.isValidTileName(it) }.distinct()
        if (valid.isEmpty()) {
            emit("failed", message = lctx.getString(R.string.rd5_inline_invalid_tile))
            return
        }
        val missing = valid.filterNot { container.segmentManager.isInstalled(it) }
        if (missing.isEmpty()) {
            emit("succeeded", percent = 100, message = lctx.getString(R.string.rd5_inline_already_installed))
            return
        }
        if (!container.isDeviceOnline()) {
            emit("failed", message = lctx.getString(R.string.rd5_inline_offline))
            return
        }
        val holder = container.downloadStateHolder
        if (holder.state.value.isRunning) {
            emit("failed", message = lctx.getString(R.string.rd5_inline_busy))
            return
        }

        ensureObserving()
        tracking = true
        seenRunning = false
        startDataToken = holder.state.value.dataChangedToken
        lastEmitMs = 0L
        lastEmitPct = -1
        lastEmitHeadline = ""

        val initialHeadline = if (missing.size == 1) {
            lctx.getString(R.string.dl_title_single_segment, missing[0])
        } else {
            lctx.getString(R.string.dl_title_multi_segments, missing.size)
        }
        emit("running", headline = initialHeadline, detail = lctx.getString(R.string.download_starting))
        onBeforeStart()
        if (!RegionDownloadService.startSegments(context, missing)) {
            tracking = false
            seenRunning = false
            val msg = holder.state.value.message
                ?.removePrefix("Failed: ")?.removePrefix("Помилка: ")?.ifBlank { null }
                ?: lctx.getString(R.string.rd5_inline_failed_default)
            emit("failed", message = msg)
        }
    }

    fun cancel() {
        container.downloadStateHolder.requestCancel()
    }

    private fun ensureObserving() {
        if (collectorJob?.isActive == true) return
        collectorJob = scope.launch {
            container.downloadStateHolder.state.collect { st ->
                if (!tracking) return@collect
                if (st.isRunning) {
                    seenRunning = true
                    val now = SystemClock.elapsedRealtime()
                    val pct = st.percent ?: -1
                    if (now - lastEmitMs >= 180L || pct != lastEmitPct || st.headline != lastEmitHeadline) {
                        lastEmitMs = now
                        lastEmitPct = pct
                        lastEmitHeadline = st.headline
                        emit("running", headline = st.headline, detail = st.detail, percent = st.percent)
                    }
                    return@collect
                }
                if (!seenRunning && st.dataChangedToken == startDataToken) return@collect

                tracking = false
                seenRunning = false
                val lctx = container.localizedContext()
                when (st.status) {
                    Status.SUCCEEDED -> emit("succeeded", percent = 100, message = st.message.orEmpty())
                    Status.CANCELLED -> emit("cancelled", message = lctx.getString(R.string.rd5_inline_cancelled))
                    Status.FAILED -> emit(
                        "failed",
                        message = st.message?.removePrefix("Failed: ")?.removePrefix("Помилка: ")?.ifBlank { null }
                            ?: lctx.getString(R.string.rd5_inline_failed_default),
                    )
                    else -> Unit
                }
            }
        }
    }

    private fun emit(
        status: String,
        headline: String = "",
        detail: String = "",
        percent: Int? = null,
        message: String = "",
    ) {
        val webView = webViewProvider() ?: return
        val json = JSONObject().apply {
            put("status", status)
            put("headline", headline)
            put("detail", detail)
            if (percent != null) put("percent", percent) else put("percent", JSONObject.NULL)
            put("message", message)
        }.toString()
        webView.evaluateJavascript("window.__onRd5DownloadProgress && window.__onRd5DownloadProgress($json)", null)
    }
}
