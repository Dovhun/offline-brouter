package com.offlinebrouter.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Discovers bonded BLE devices immediately (offline zero-wait picker) plus an 8-second
 * low-latency BLE scan filtering Garmin devices in Kotlin by Manufacturer ID 0x0087,
 * Multi-Link UUID, or Garmin product name. Excludes Bluetooth-Classic-only entries.
 */
class GarminScanner(private val context: Context) {

    data class DiscoveredDevice(
        val name: String,
        val address: String,
        val device: BluetoothDevice,
        val deviceType: Int,
        val bonded: Boolean,
        val isGarmin: Boolean,
        val rssi: Int?,
    )

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeCallback: ScanCallback? = null
    private var timeoutRunnable: Runnable? = null

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun hasPermissions(): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun getBondedBleDevices(): List<DiscoveredDevice> {
        if (!hasPermissions() || !isBluetoothEnabled()) return emptyList()
        return adapter?.bondedDevices.orEmpty()
            .filter { it.bondState == BluetoothDevice.BOND_BONDED && GarminDeviceFilter.isEligibleBleDevice(it.name, it.type) }
            .map { dev ->
                val uuids = dev.uuids?.map { it.uuid.toString() }.orEmpty()
                val label = dev.name?.ifBlank { null } ?: dev.address
                val isGarmin = GarminDeviceFilter.isGarminBleCandidate(
                    name = dev.name,
                    deviceType = dev.type,
                    serviceUuids = uuids,
                )
                DiscoveredDevice(
                    name = label,
                    address = dev.address,
                    device = dev,
                    deviceType = dev.type,
                    bonded = true,
                    isGarmin = isGarmin,
                    rssi = null,
                )
            }
            .sortedWith(
                compareByDescending<DiscoveredDevice> {
                    GarminDeviceFilter.priority(it.name, it.device.type, it.isGarmin)
                }.thenBy { it.name },
            )
    }

    @SuppressLint("MissingPermission")
    fun startScan(
        onFound: (DiscoveredDevice) -> Unit,
        onFinished: (Int) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (!hasPermissions()) {
            onError("Bluetooth permissions not granted")
            return
        }
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null || !isBluetoothEnabled()) {
            onError("Bluetooth is turned off")
            return
        }
        stopScan()
        val foundAddresses = HashSet<String>()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleScanResult(result, foundAddresses, onFound)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (result in results) handleScanResult(result, foundAddresses, onFound)
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "BLE scan failed: errorCode=$errorCode")
                stopScan()
                onError("BLE scan failed (code=$errorCode)")
            }
        }
        val autoStop = Runnable {
            Log.i(TAG, "BLE scan finished after ${SCAN_TIMEOUT_MS}ms (found=${foundAddresses.size})")
            stopScan()
            onFinished(foundAddresses.size)
        }
        activeCallback = cb
        timeoutRunnable = autoStop
        Log.i(TAG, "Starting Garmin BLE scan (${SCAN_TIMEOUT_MS}ms, low latency, Kotlin filter)")
        runCatching {
            scanner.startScan(emptyList(), settings, cb)
            mainHandler.postDelayed(autoStop, SCAN_TIMEOUT_MS)
        }.onFailure { err ->
            Log.w(TAG, "Cannot start BLE scan: ${err.message}")
            stopScan()
            onError("Cannot start scan: ${err.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResult(
        result: ScanResult,
        foundAddresses: MutableSet<String>,
        onFound: (DiscoveredDevice) -> Unit,
    ) {
        val dev = result.device ?: return
        val record = result.scanRecord
        val devName = dev.name?.ifBlank { null }
        val advName = record?.deviceName?.ifBlank { null }
        if (!GarminDeviceFilter.isEligibleBleDevice(devName, dev.type)) return
        if (!GarminDeviceFilter.isEligibleBleDevice(advName, dev.type)) return
        val hasGarminMfg = record?.getManufacturerSpecificData(GarminDeviceFilter.GARMIN_MANUFACTURER_ID) != null
        val serviceUuids = record?.serviceUuids?.map { it.uuid.toString() }.orEmpty()
        val bestName = devName ?: advName
        if (!GarminDeviceFilter.isGarminBleCandidate(bestName, dev.type, hasGarminMfg, serviceUuids)) return

        val label = bestName ?: "Garmin BLE (${dev.address.takeLast(5)})"
        if (foundAddresses.add(dev.address)) {
            Log.i(TAG, "Discovered Garmin BLE: name='$label' addr=${dev.address} rssi=${result.rssi} mfg=$hasGarminMfg")
        }
        onFound(
            DiscoveredDevice(
                name = label,
                address = dev.address,
                device = dev,
                deviceType = dev.type,
                bonded = dev.bondState == BluetoothDevice.BOND_BONDED,
                isGarmin = true,
                rssi = result.rssi,
            ),
        )
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnable = null
        val cb = activeCallback ?: return
        activeCallback = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(cb) }
    }

    companion object {
        private const val TAG = "GarminScanner"
        const val SCAN_TIMEOUT_MS = 8_000L
    }
}
