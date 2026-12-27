package com.offlinebrouter.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.offlinebrouter.R
import com.offlinebrouter.ble.GarminDeviceFilter
import com.offlinebrouter.ble.GarminScanner
import com.offlinebrouter.databinding.DialogBleUploadBinding

/**
 * Renders the Garmin-first BLE device picker and collapsible non-Garmin paired devices section.
 */
class BleDeviceListView(private val context: Context) {

    private var showOtherDevices = false

    fun toggleOtherDevices(): Boolean {
        showOtherDevices = !showOtherDevices
        return showOtherDevices
    }

    fun render(
        binding: DialogBleUploadBinding,
        devices: Collection<GarminScanner.DiscoveredDevice>,
        busy: Boolean,
        onSelect: (GarminScanner.DiscoveredDevice) -> Unit,
    ) {
        binding.deviceListContainer.removeAllViews()
        binding.otherDevicesContainer.removeAllViews()

        val sorted = devices.sortedWith(
            compareByDescending<GarminScanner.DiscoveredDevice> {
                GarminDeviceFilter.priority(it.name, it.deviceType, it.isGarmin)
            }.thenBy { it.name },
        )
        val (garminDevices, otherDevices) = sorted.partition { it.isGarmin }

        binding.emptyDevicesText.isVisible = garminDevices.isEmpty()
        if (garminDevices.isEmpty()) binding.emptyDevicesText.setText(R.string.ble_no_devices)

        for (item in garminDevices) {
            binding.deviceListContainer.addView(buildDeviceButton(item, primary = true, busy = busy, onSelect = onSelect))
        }

        val hasOthers = otherDevices.isNotEmpty()
        binding.otherDevicesToggleBtn.isVisible = hasOthers
        binding.otherDevicesContainer.isVisible = hasOthers && showOtherDevices
        if (hasOthers) {
            val labelRes = if (showOtherDevices) R.string.ble_hide_other_devices else R.string.ble_show_other_devices
            binding.otherDevicesToggleBtn.text = context.getString(labelRes, otherDevices.size)
            if (showOtherDevices) {
                for (item in otherDevices) {
                    binding.otherDevicesContainer.addView(
                        buildDeviceButton(item, primary = false, busy = busy, onSelect = onSelect),
                    )
                }
            }
        }
    }

    private fun buildDeviceButton(
        item: GarminScanner.DiscoveredDevice,
        primary: Boolean,
        busy: Boolean,
        onSelect: (GarminScanner.DiscoveredDevice) -> Unit,
    ): MaterialButton {
        val tag = context.getString(if (item.bonded) R.string.ble_tag_paired else R.string.ble_tag_nearby)
        val rssi = item.rssi?.let { " • $it dBm" }.orEmpty()
        return MaterialButton(context).apply {
            text = "${item.name}\n${item.address} ($tag$rssi)"
            isAllCaps = false
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setBackgroundColor(context.getColor(if (primary) R.color.brand_primary else R.color.tonal_btn_bg))
            setTextColor(context.getColor(if (primary) R.color.brand_on_primary else R.color.tonal_btn_text))
            isEnabled = !busy
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = 8 }
            setOnClickListener { onSelect(item) }
        }
    }
}
