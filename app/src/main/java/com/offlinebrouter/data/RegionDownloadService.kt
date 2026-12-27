package com.offlinebrouter.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.offlinebrouter.AppContainer
import com.offlinebrouter.R
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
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

        // Promote synchronously as the very first action before opening sockets or launching IO.
        if (!promoteToForeground(holder, "Starting offline download…")) { stopSelf(); return START_NOT_STICKY }
        if (activeJob?.isActive == true) return START_NOT_STICKY

        val task = resolveTask(action, intent, container) ?: run { finishForegroundAndStop(); return START_NOT_STICKY }

        cancelFlag.set(false); lastNotifyMs = 0L; lastNotifyPct = -1
        holder.markRunning(task.first, "Preparing…")
        holder.setCancelHook { cancelFlag.set(true); activeJob?.cancel() }
        notifyNow(task.first, "Preparing…", null)
        wakeLocks.acquire()

        activeJob = serviceScope.launch {
            try {
                val result = task.second()
                holder.markSucceeded(result.summary, result.mapsChanged)
            } catch (_: CancellationException) {
                holder.markCancelled()
            } catch (t: Throwable) {
                Log.w(TAG, "Download task failed: ${t.message}", t)
                holder.markFailed(t.message ?: t.javaClass.simpleName)
            } finally {
                holder.setCancelHook(null)
                wakeLocks.release()
                finishForegroundAndStop()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cancelFlag.set(true)
        activeJob?.cancel()
        if (::wakeLocks.isInitialized) wakeLocks.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(holder: DownloadStateHolder, title: String): Boolean {
        return try {
            ensureNotificationChannel()
            val notif = buildNotification(title, "Preparing…", null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            Log.d(TAG, "startForeground(dataSync) active")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed: ${t.message}", t)
            holder.markFailed("Foreground service error: ${t.message ?: t.javaClass.simpleName}")
            false
        }
    }

    private fun resolveTask(
        action: String?,
        intent: Intent?,
        container: AppContainer,
    ): Pair<String, suspend () -> CombinedRegionDownloader.OpResult>? {
        val req = intent ?: return null
        val sourceUrl = req.getStringExtra(EXTRA_SOURCE_URL)
        return when (action) {
            ACTION_REGION -> {
                val id = req.getStringExtra(EXTRA_REGION_ID).orEmpty()
                val spec = UkraineRegionsCatalog.findById(id) ?: return null
                val force = req.getBooleanExtra(EXTRA_FORCE_UPDATE, false)
                val title = (if (force) "Updating " else "Downloading ") + spec.nameUk
                title to {
                    container.combinedDownloader.installOrUpdateRegion(
                        spec, force, sourceUrl, { cancelFlag.get() }, ::onProgress,
                    )
                }
            }
            ACTION_UPDATE_ALL -> "Updating installed regions…" to {
                container.combinedDownloader.updateAllInstalledRegions(sourceUrl, { cancelFlag.get() }, ::onProgress)
            }
            ACTION_VIEWPORT -> {
                val bbox = readBbox(req) ?: return null
                "Downloading viewport (z15)…" to {
                    container.combinedDownloader.installViewport(bbox, sourceUrl, { cancelFlag.get() }, ::onProgress)
                }
            }
            ACTION_SEGMENT -> {
                val tile = req.getStringExtra(EXTRA_TILE_NAME).orEmpty().ifBlank { return null }
                "Downloading $tile" to {
                    container.combinedDownloader.downloadSingleSegment(tile, { cancelFlag.get() }, ::onProgress)
                }
            }
            else -> null
        }
    }

    private fun onProgress(p: CombinedRegionDownloader.Progress) {
        AppContainer.from(applicationContext).downloadStateHolder.updateProgress(p.headline, p.detail, p.percent)
        val now = SystemClock.elapsedRealtime()
        val pct = p.percent ?: -1
        if (now - lastNotifyMs < 500L && pct == lastNotifyPct) return
        lastNotifyMs = now
        lastNotifyPct = pct
        notifyNow(p.headline, p.detail, p.percent)
    }

    private fun notifyNow(title: String, detail: String, percent: Int?) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(title, detail, percent))
    }

    private fun finishForegroundAndStop() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Offline Map Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress for offline map and routing downloads"; setSound(null, null); enableVibration(false)
            },
        )
    }

    private fun buildNotification(title: String, detail: String, percent: Int?): Notification {
        val cancelPending = PendingIntent.getService(
            this, 1, Intent(this, RegionDownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setContentText(detail.ifBlank { "Working…" })
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setProgress(100, percent ?: 0, percent == null)
            .addAction(0, getString(R.string.cancel_button), cancelPending)
            .build()
    }

    private fun readBbox(intent: Intent): BBox? = runCatching {
        BBox(
            intent.getDoubleExtra(EXTRA_WEST, Double.NaN), intent.getDoubleExtra(EXTRA_SOUTH, Double.NaN),
            intent.getDoubleExtra(EXTRA_EAST, Double.NaN), intent.getDoubleExtra(EXTRA_NORTH, Double.NaN),
        )
    }.getOrNull()

    companion object {
        private const val TAG = "RegionDownloadService"
        private const val CHANNEL_ID = "offline_map_downloads"
        private const val NOTIF_ID = 4102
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

        private fun launchService(context: Context, action: String, block: Intent.() -> Unit = {}) {
            val intent = Intent(context, RegionDownloadService::class.java).setAction(action).apply(block)
            ContextCompat.startForegroundService(context, intent)
        }

        fun startRegion(context: Context, regionId: String, forceUpdate: Boolean, sourceUrl: String?) =
            launchService(context, ACTION_REGION) {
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

        fun startSegment(context: Context, tileName: String) =
            launchService(context, ACTION_SEGMENT) { putExtra(EXTRA_TILE_NAME, tileName) }
    }
}
