package com.offlinebrouter.data

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log

/**
 * Manages bounded CPU PARTIAL_WAKE_LOCK + Wi-Fi lock for ForegroundService downloads so Android
 * does not drop Wi-Fi or suspend active TCP transfers when the screen locks.
 */
class DownloadWakeLocks(private val context: Context) {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    fun acquire() {
        release()
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OfflineBRouter:RegionDownload")?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }.onFailure { Log.w(TAG, "WakeLock acquire failed: ${it.message}") }.getOrNull()

        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifiLock = runCatching {
            wm?.createWifiLock(wifiLockMode(), "OfflineBRouter:RegionDownloadWifi")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { Log.w(TAG, "WifiLock acquire failed: ${it.message}") }.getOrNull()
    }

    fun release() {
        wakeLock?.let { wl -> runCatching { if (wl.isHeld) wl.release() } }
        wakeLock = null
        wifiLock?.let { wl -> runCatching { if (wl.isHeld) wl.release() } }
        wifiLock = null
    }

    private fun wifiLockMode(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
    } else {
        legacyHighPerfMode()
    }

    @Suppress("DEPRECATION")
    private fun legacyHighPerfMode(): Int = WifiManager.WIFI_MODE_FULL_HIGH_PERF

    companion object {
        private const val TAG = "DownloadWakeLocks"
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60 * 1000L
    }
}
