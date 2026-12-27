package com.offlinebrouter.data

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.offlinebrouter.AppContainer
import com.offlinebrouter.AppLocaleManager
import com.offlinebrouter.R
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import com.offlinebrouter.storage.SegmentTileMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Short-lived dataSync ForegroundService keeping all map (.pmtiles) and routing (.rd5) downloads
 * alive across screen lock with synchronous startForeground + PARTIAL_WAKE_LOCK + WifiLock.
 */
class RegionDownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cancelFlag = AtomicBoolean(false)
    private val timedOutFlag = AtomicBoolean(false)
    private lateinit var wakeLocks: DownloadWakeLocks
    private var activeJob: Job? = null
    private var lastNotifyMs: Long = 0L
    private var lastNotifyPct: Int = -1

    override fun onCreate() {
        super.onCreate()
        wakeLocks = DownloadWakeLocks(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_CANCEL) {
            cancelFlag.set(true); activeJob?.cancel()
            if (activeJob?.isActive != true) stopSelf()
            return START_NOT_STICKY
        }

        val container = AppContainer.from(applicationContext)
        val holder = container.downloadStateHolder
        val lctx = AppLocaleManager.localizedContext(applicationContext)

        // Promote synchronously as the very first action before opening sockets or launching IO.
        if (!promoteToForeground(lctx, holder, lctx.getString(R.string.dl_starting))) { stopSelf(); return START_NOT_STICKY }
        if (activeJob?.isActive == true) return START_NOT_STICKY

        val task = resolveTask(lctx, action, intent, container) ?: run { finishForegroundAndStop(); return START_NOT_STICKY }
        val prep = lctx.getString(R.string.dl_preparing)

        cancelFlag.set(false); timedOutFlag.set(false); lastNotifyMs = 0L; lastNotifyPct = -1
        holder.markRunning(task.first, prep)
        holder.setCancelHook { cancelFlag.set(true); activeJob?.cancel() }
        RegionDownloadNotifications.notifyNow(this, ACTION_CANCEL, task.first, prep, null)
        wakeLocks.acquire()

        activeJob = serviceScope.launch {
            try {
                val result = task.second()
                holder.markSucceeded(result.summary, result.mapsChanged)
            } catch (_: CancellationException) {
                if (!timedOutFlag.get()) holder.markCancelled(lctx.getString(R.string.dl_cancelled_intact))
            } catch (t: Throwable) {
                Log.w(TAG, "Download task failed: ${t.message}", t)
                if (!timedOutFlag.get()) {
                    val reason = t.message ?: t.javaClass.simpleName
                    holder.markFailed(reason, lctx.getString(R.string.dl_failed_fmt, reason))
                }
            } finally {
                holder.setCancelHook(null)
                wakeLocks.release()
                finishForegroundAndStop()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "ForegroundService dataSync timeout (startId=$startId, fgsType=$fgsType)")
        timedOutFlag.set(true)
        cancelFlag.set(true)
        activeJob?.cancel()
        val holder = AppContainer.from(applicationContext).downloadStateHolder
        holder.setCancelHook(null)
        val lctx = AppLocaleManager.localizedContext(applicationContext)
        val msg = lctx.getString(R.string.dl_fg_timeout)
        holder.markFailed(msg, msg)
        if (::wakeLocks.isInitialized) wakeLocks.release()
        finishForegroundAndStop()
    }

    override fun onDestroy() {
        cancelFlag.set(true); activeJob?.cancel()
        if (::wakeLocks.isInitialized) wakeLocks.release()
        serviceScope.cancel(); super.onDestroy()
    }

    private fun promoteToForeground(lctx: Context, holder: DownloadStateHolder, title: String): Boolean {
        return try {
            RegionDownloadNotifications.ensureChannel(this, lctx)
            val notif = RegionDownloadNotifications.build(
                this, lctx, ACTION_CANCEL, title, lctx.getString(R.string.dl_preparing), null,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(RegionDownloadNotifications.NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(RegionDownloadNotifications.NOTIF_ID, notif)
            }
            Log.d(TAG, "startForeground(dataSync) active")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed: ${t.message}", t)
            val err = lctx.getString(R.string.dl_fg_error_fmt, t.message ?: t.javaClass.simpleName)
            holder.markFailed(err, err)
            false
        }
    }

    private fun resolveTask(lctx: Context, action: String?, intent: Intent?, container: AppContainer):
        Pair<String, suspend () -> CombinedRegionDownloader.OpResult>? {
        val req = intent ?: return null
        val src = req.getStringExtra(EXTRA_SOURCE_URL)
        val dl = container.combinedDownloader
        return when (action) {
            ACTION_REGION -> {
                val spec = UkraineRegionsCatalog.findById(req.getStringExtra(EXTRA_REGION_ID).orEmpty()) ?: return null
                val force = req.getBooleanExtra(EXTRA_FORCE_UPDATE, false)
                val title = lctx.getString(
                    if (force) R.string.dl_title_updating_region else R.string.dl_title_downloading_region,
                    spec.displayName(container.effectiveLanguage()),
                )
                title to { dl.installOrUpdateRegion(spec, force, src, { cancelFlag.get() }, ::onProgress) }
            }
            ACTION_UPDATE_ALL -> lctx.getString(R.string.dl_title_updating_all) to
                { dl.updateAllInstalledRegions(src, { cancelFlag.get() }, ::onProgress) }
            ACTION_VIEWPORT -> readBbox(req)?.let { bbox ->
                lctx.getString(R.string.dl_title_viewport) to { dl.installViewport(bbox, src, { cancelFlag.get() }, ::onProgress) }
            }
            ACTION_SEGMENT -> {
                val tiles = req.getStringExtra(EXTRA_TILE_NAME).orEmpty()
                    .split(',').map { it.trim() }.filter { SegmentTileMath.isValidTileName(it) }.distinct()
                if (tiles.isEmpty()) return null
                val title = if (tiles.size == 1) lctx.getString(R.string.dl_title_single_segment, tiles[0])
                else lctx.getString(R.string.dl_title_multi_segments, tiles.size)
                title to { dl.downloadSegments(tiles, { cancelFlag.get() }, ::onProgress) }
            }
            else -> null
        }
    }

    private fun onProgress(p: CombinedRegionDownloader.Progress) {
        wakeLocks.renewIfHeld()
        AppContainer.from(applicationContext).downloadStateHolder.updateProgress(p.headline, p.detail, p.percent)
        val now = SystemClock.elapsedRealtime()
        val pct = p.percent ?: -1
        if (now - lastNotifyMs < 500L && pct == lastNotifyPct) return
        lastNotifyMs = now; lastNotifyPct = pct
        RegionDownloadNotifications.notifyNow(this, ACTION_CANCEL, p.headline, p.detail, p.percent)
    }

    private fun finishForegroundAndStop() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun readBbox(intent: Intent): BBox? = runCatching {
        BBox(
            intent.getDoubleExtra(EXTRA_WEST, Double.NaN), intent.getDoubleExtra(EXTRA_SOUTH, Double.NaN),
            intent.getDoubleExtra(EXTRA_EAST, Double.NaN), intent.getDoubleExtra(EXTRA_NORTH, Double.NaN),
        )
    }.getOrNull()

    companion object {
        private const val TAG = "RegionDownloadService"
        private const val ACTION_REGION = "com.offlinebrouter.action.DOWNLOAD_REGION"
        private const val ACTION_UPDATE_ALL = "com.offlinebrouter.action.UPDATE_ALL"
        private const val ACTION_VIEWPORT = "com.offlinebrouter.action.DOWNLOAD_VIEWPORT"
        private const val ACTION_SEGMENT = "com.offlinebrouter.action.DOWNLOAD_SEGMENT"
        private const val ACTION_CANCEL = "com.offlinebrouter.action.CANCEL_DOWNLOAD"
        private const val EXTRA_REGION_ID = "region_id"
        private const val EXTRA_FORCE_UPDATE = "force_update"
        private const val EXTRA_SOURCE_URL = "source_url"
        private const val EXTRA_TILE_NAME = "tile_name"
        private const val EXTRA_WEST = "west"
        private const val EXTRA_SOUTH = "south"
        private const val EXTRA_EAST = "east"
        private const val EXTRA_NORTH = "north"

        private fun launchService(context: Context, action: String, block: Intent.() -> Unit = {}): Boolean {
            val intent = Intent(context, RegionDownloadService::class.java).setAction(action).apply(block)
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.onFailure { t ->
                Log.w(TAG, "startForegroundService failed: ${t.message}", t)
                val appCtx = context.applicationContext
                val lctx = AppLocaleManager.localizedContext(appCtx)
                val msg = lctx.getString(R.string.dl_fg_error_fmt, t.message ?: t.javaClass.simpleName)
                AppContainer.from(appCtx).downloadStateHolder.markFailed(msg, msg)
            }.getOrDefault(false)
        }

        fun startRegion(context: Context, regionId: String, forceUpdate: Boolean, sourceUrl: String?) = launchService(context, ACTION_REGION) {
            putExtra(EXTRA_REGION_ID, regionId); putExtra(EXTRA_FORCE_UPDATE, forceUpdate)
            if (!sourceUrl.isNullOrBlank()) putExtra(EXTRA_SOURCE_URL, sourceUrl)
        }

        fun startUpdateAll(context: Context, sourceUrl: String?) = launchService(context, ACTION_UPDATE_ALL) {
            if (!sourceUrl.isNullOrBlank()) putExtra(EXTRA_SOURCE_URL, sourceUrl)
        }

        fun startViewport(context: Context, bbox: BBox, sourceUrl: String?) = launchService(context, ACTION_VIEWPORT) {
            putExtra(EXTRA_WEST, bbox.west); putExtra(EXTRA_SOUTH, bbox.south)
            putExtra(EXTRA_EAST, bbox.east); putExtra(EXTRA_NORTH, bbox.north)
            if (!sourceUrl.isNullOrBlank()) putExtra(EXTRA_SOURCE_URL, sourceUrl)
        }

        fun startSegment(context: Context, tileName: String): Boolean = startSegments(context, listOf(tileName))

        fun startSegments(context: Context, tileNames: List<String>): Boolean {
            val valid = tileNames.filter { SegmentTileMath.isValidTileName(it) }.distinct()
            if (valid.isEmpty()) return false
            return launchService(context, ACTION_SEGMENT) { putExtra(EXTRA_TILE_NAME, valid.joinToString(",")) }
        }
    }
}
