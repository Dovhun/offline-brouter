package com.offlinebrouter.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.offlinebrouter.AppContainer
import com.offlinebrouter.R
import com.offlinebrouter.ble.GarminBleUploader
import com.offlinebrouter.ble.GarminScanner
import com.offlinebrouter.ble.GarminUploadSession.UploadState
import com.offlinebrouter.databinding.DialogBleUploadBinding
import com.offlinebrouter.storage.ExportManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Self-contained BLE upload dialog handling BLE permissions, Garmin-first paired/nearby picker,
 * live scan feedback, upload progress, on-failure Garmin Connect tip, and hex trace export.
 */
class BleUploadDialog : BottomSheetDialogFragment() {

    private var _binding: DialogBleUploadBinding? = null
    private val binding get() = _binding!!

    private lateinit var scanner: GarminScanner
    private lateinit var deviceListView: BleDeviceListView
    private var uploader: GarminBleUploader? = null
    private var uploadJob: Job? = null
    private var course: ExportManager.EncodedCourse? = null
    private var scanning = false
    private val devices = LinkedHashMap<String, GarminScanner.DiscoveredDevice>()

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            if (granted.values.all { it }) refreshBondedDevices()
            else showScanStatus(getString(R.string.ble_perm_denied), toast = true)
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogBleUploadBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        scanner = GarminScanner(requireContext().applicationContext)
        deviceListView = BleDeviceListView(requireContext())
        course = AppContainer.from(requireContext()).exportManager.pendingFitUpload
        val activeCourse = course ?: run { dismiss(); return }

        val kb = (activeCourse.bytes.size / 1024.0).coerceAtLeast(0.1)
        binding.courseInfoText.text = getString(
            R.string.ble_course_info_fmt, activeCourse.courseName, kb, activeCourse.pointCount, activeCourse.turnCount,
        )
        binding.forceStopGarminBtn.setOnClickListener { openGarminConnectSettings() }
        binding.scanToggleBtn.setOnClickListener { toggleScan() }
        binding.otherDevicesToggleBtn.setOnClickListener {
            deviceListView.toggleOtherDevices()
            renderDevices()
        }
        binding.cancelUploadBtn.setOnClickListener { cancelUpload() }
        binding.copyDebugLogBtn.setOnClickListener { copyDebugLog() }

        if (scanner.hasPermissions()) refreshBondedDevices()
        else permLauncher.launch(scanner.requiredPermissions())
    }

    override fun onDestroyView() {
        stopScanUi(clearStatus = false)
        cancelUpload()
        _binding = null
        super.onDestroyView()
    }

    private fun refreshBondedDevices() {
        if (!scanner.isBluetoothEnabled()) {
            binding.emptyDevicesText.setText(R.string.ble_bluetooth_off)
            binding.emptyDevicesText.isVisible = true
            return
        }
        devices.clear()
        for (d in scanner.getBondedBleDevices()) devices[d.address] = d
        renderDevices()
    }

    private fun toggleScan() {
        if (scanning) { stopScanUi(clearStatus = true); return }
        if (!scanner.hasPermissions()) {
            showScanStatus(getString(R.string.ble_perm_denied))
            permLauncher.launch(scanner.requiredPermissions())
            return
        }
        if (!scanner.isBluetoothEnabled()) {
            showScanStatus(getString(R.string.ble_bluetooth_off), toast = true)
            return
        }
        scanning = true
        binding.scanToggleBtn.setText(R.string.ble_scanning)
        showScanStatus(getString(R.string.ble_scan_in_progress))
        scanner.startScan(
            onFound = { dev ->
                runIfAttached { devices[dev.address] = dev; renderDevices() }
            },
            onFinished = { foundCount ->
                runIfAttached {
                    stopScanUi(clearStatus = false)
                    val msg = when (foundCount) {
                        0 -> getString(R.string.ble_scan_none)
                        1 -> getString(R.string.ble_scan_found_one)
                        else -> getString(R.string.ble_scan_found_many, foundCount)
                    }
                    showScanStatus(msg)
                }
            },
            onError = { err ->
                runIfAttached { stopScanUi(clearStatus = false); showScanStatus(err, toast = true) }
            },
        )
    }

    private fun stopScanUi(clearStatus: Boolean) {
        scanning = false
        if (::scanner.isInitialized) scanner.stopScan()
        _binding?.scanToggleBtn?.setText(R.string.ble_scan_nearby)
        if (clearStatus) _binding?.scanStatusText?.isVisible = false
    }

    private fun showScanStatus(message: String, toast: Boolean = false) {
        _binding?.scanStatusText?.apply { text = message; isVisible = true }
        if (toast && isAdded) Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
    }

    private fun renderDevices() {
        val b = _binding ?: return
        deviceListView.render(b, devices.values, uploadJob?.isActive == true, ::startUpload)
    }

    private fun startUpload(target: GarminScanner.DiscoveredDevice) {
        val payload = course ?: return
        stopScanUi(clearStatus = false)
        cancelUpload()
        val bleUploader = GarminBleUploader(requireContext().applicationContext)
        uploader = bleUploader

        binding.conflictBanner.isVisible = false
        binding.statusGroup.isVisible = true
        binding.cancelUploadBtn.isVisible = true
        binding.copyDebugLogBtn.isVisible = false
        binding.uploadProgress.isIndeterminate = true
        renderDevices()

        uploadJob = viewLifecycleOwner.lifecycleScope.launch {
            bleUploader.uploadFitCourse(target.device, payload.bytes) { state ->
                runIfAttached { applyUploadState(target.name, state) }
            }
        }
    }

    private fun applyUploadState(deviceName: String, state: UploadState) {
        val b = _binding ?: return
        when (state) {
            UploadState.Connecting -> setPhase(getString(R.string.ble_phase_connecting, deviceName))
            UploadState.RequestingMtu -> setPhase(getString(R.string.ble_phase_mtu))
            UploadState.HandshakingML -> setPhase(getString(R.string.ble_phase_ml))
            UploadState.RegisteringGfdi -> setPhase(getString(R.string.ble_phase_gfdi))
            UploadState.CreatingFile -> setPhase(getString(R.string.ble_phase_creating, deviceName))
            UploadState.RequestingUpload -> setPhase(getString(R.string.ble_phase_requesting))
            is UploadState.Transferring -> {
                b.uploadProgress.isIndeterminate = false
                b.uploadProgress.max = state.totalBytes.coerceAtLeast(1)
                b.uploadProgress.setProgressCompat(state.sentBytes, true)
                val pct = ((state.sentBytes * 100L) / state.totalBytes.coerceAtLeast(1)).toInt()
                b.statusText.text = getString(
                    R.string.ble_phase_uploading, state.sentBytes / 1024.0, state.totalBytes / 1024.0, pct,
                )
            }
            UploadState.Finalizing -> setPhase(getString(R.string.ble_phase_finalizing))
            UploadState.Success -> {
                b.uploadProgress.isIndeterminate = false
                b.uploadProgress.max = 100
                b.uploadProgress.setProgressCompat(100, true)
                b.statusText.text = getString(R.string.ble_phase_success, deviceName)
                b.cancelUploadBtn.isVisible = false
                b.copyDebugLogBtn.isVisible = true
                renderDevices()
                Toast.makeText(requireContext(), getString(R.string.ble_toast_sent, deviceName), Toast.LENGTH_LONG).show()
            }
            is UploadState.Failed -> {
                b.uploadProgress.isIndeterminate = false
                b.statusText.text = getString(R.string.ble_phase_failed, state.reason)
                b.cancelUploadBtn.isVisible = false
                b.copyDebugLogBtn.isVisible = true
                b.conflictBanner.isVisible = true
                b.forceStopGarminBtn.setBackgroundColor(requireContext().getColor(R.color.brand_primary))
                b.forceStopGarminBtn.setTextColor(requireContext().getColor(R.color.brand_on_primary))
                renderDevices()
            }
        }
    }

    private fun setPhase(label: String) {
        _binding?.apply { statusText.text = label; uploadProgress.isIndeterminate = true }
    }

    private fun cancelUpload() {
        uploadJob?.cancel(); uploadJob = null; uploader?.cancel()
        _binding?.let { b ->
            b.cancelUploadBtn.isVisible = false
            if (uploader != null) b.copyDebugLogBtn.isVisible = true
            renderDevices()
        }
    }

    private fun openGarminConnectSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", ExportManager.GARMIN_CONNECT_PACKAGE, null)
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(requireContext(), R.string.ble_garmin_connect_missing, Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyDebugLog() {
        val dump = uploader?.traceDump().orEmpty().ifBlank { getString(R.string.ble_empty_trace) }
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Garmin BLE Debug Trace", dump))
        Toast.makeText(requireContext(), R.string.ble_log_copied, Toast.LENGTH_SHORT).show()
    }

    private fun runIfAttached(block: () -> Unit) {
        if (isAdded && _binding != null) requireActivity().runOnUiThread { if (_binding != null) block() }
    }

    companion object { const val TAG = "BleUploadDialog" }
}
