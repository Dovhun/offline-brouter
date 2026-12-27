package com.offlinebrouter.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/**
 * One-shot non-blocking POST_NOTIFICATIONS requester for Android 13+ foreground downloads
 * initiated outside DataManagerSheet (e.g. in-place .rd5 banner downloads).
 */
class NotificationPermissionRequester(
    caller: ActivityResultCaller,
    private val contextProvider: () -> Context,
) {
    private var prompted = false
    private val launcher = caller.registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    fun requestOnceIfNeeded() {
        if (prompted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(contextProvider(), Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) return
        prompted = true
        runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }
}
