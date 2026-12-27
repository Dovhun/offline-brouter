package com.offlinebrouter.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.core.view.isVisible
import com.offlinebrouter.databinding.SectionRegionsBinding

/**
 * Controls the compact battery-optimization warning banner in Regions tab.
 * Visible only while Android restricts background battery usage for this app.
 */
class BatteryOptBannerController(
    private val context: Context,
    private val binding: SectionRegionsBinding,
) {
    init {
        binding.batteryOptAllowBtn.setOnClickListener { requestUnrestrictedBattery() }
        refresh()
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun refresh() {
        binding.batteryOptBanner.isVisible = !isIgnoringBatteryOptimizations()
    }

    fun formatErrorMessage(message: String): String {
        val ignoring = isIgnoringBatteryOptimizations()
        if (!ignoring) binding.batteryOptBanner.isVisible = true
        return appendHintIfNeeded(message, ignoring)
    }

    @SuppressLint("BatteryLife")
    private fun requestUnrestrictedBattery() {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        val launchedDirect = runCatching { context.startActivity(direct) }.isSuccess
        if (launchedDirect) return

        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        runCatching { context.startActivity(fallback) }.onFailure {
            Toast.makeText(context, "Open App Info → Battery → Unrestricted", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val BATTERY_ERROR_HINT =
            "Підказка: натисніть «Дозволити» вище, щоб вимкнути обмеження батареї."

        fun appendHintIfNeeded(message: String, isIgnoringBatteryOpt: Boolean): String {
            if (isIgnoringBatteryOpt) return message
            val lower = message.lowercase()
            val isSocketAbort = lower.contains("connection abort") ||
                lower.contains("socketexception") ||
                lower.contains("econnaborted")
            return if (isSocketAbort && !message.contains(BATTERY_ERROR_HINT)) {
                "$message\n$BATTERY_ERROR_HINT"
            } else {
                message
            }
        }
    }
}
