package com.offlinebrouter.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.offlinebrouter.ble.GarminUploadSession.UploadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.UUID

/**
 * Android BLE uploader connecting strictly with BluetoothDevice.TRANSPORT_LE,
 * discovering Multi-Link characteristic pairs dynamically (with ALREADY_IN_USE pair fallback),
 * and driving GarminUploadSession over GattQueue.
 */
@SuppressLint("MissingPermission")
class GarminBleUploader(private val context: Context) {

    private val trace = BlePacketTrace()

    @Volatile
    private var activeGatt: BluetoothGatt? = null

    fun traceDump(): String = trace.dump()

    fun cancel() {
        runCatching { activeGatt?.disconnect() }
    }

    suspend fun uploadFitCourse(
        device: BluetoothDevice,
        fitBytes: ByteArray,
        onState: (UploadState) -> Unit,
    ): Result<Unit> {
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            val msg = "Device is not paired/bonded. Pair it in Android Bluetooth settings first."
            trace.logEvent(msg)
            onState(UploadState.Failed(msg))
            return Result.failure(IllegalStateException(msg))
        }
        val queue = GattQueue()
        val connected = CompletableDeferred<Unit>()
        val servicesReady = CompletableDeferred<Unit>()
        var gatt: BluetoothGatt? = null

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                trace.logEvent("GATT conn status=$status state=$newState")
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    connected.complete(Unit)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    val reason = "BLE disconnected (status=$status). Try Force Stopping Garmin Connect."
                    if (!connected.isCompleted) connected.completeExceptionally(IOException(reason))
                    if (!servicesReady.isCompleted) servicesReady.completeExceptionally(IOException(reason))
                    queue.onDisconnected(reason)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                trace.logEvent("GATT services discovered status=$status")
                if (status == BluetoothGatt.GATT_SUCCESS) servicesReady.complete(Unit)
                else servicesReady.completeExceptionally(IOException("Service discovery failed (status=$status)"))
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                trace.logEvent("GATT MTU=$mtu status=$status")
                queue.onMtuChanged(mtu, status)
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                queue.onDescriptorWrite(status)
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                queue.onCharacteristicWrite(status)
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
                queue.offerNotification(value)
            }

            @Deprecated("Deprecated in API 33")
            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    c.value?.let { queue.offerNotification(it) }
                }
            }
        }

        return try {
            onState(UploadState.Connecting)
            trace.logEvent("Connecting TRANSPORT_LE to ${device.name ?: device.address} (${device.address})")
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: throw IOException("connectGatt returned null")
            activeGatt = gatt

            withTimeout(CONNECT_TIMEOUT_MS) { connected.await() }
            if (!gatt.discoverServices()) throw IOException("discoverServices() returned false")
            withTimeout(DISCOVER_TIMEOUT_MS) { servicesReady.await() }
            val prioOk = gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            trace.logEvent("Requested CONNECTION_PRIORITY_HIGH (accepted=$prioOk)")

            onState(UploadState.RequestingMtu)
            val mtu = queue.requestMtu(gatt, desiredMtu = 517)
            trace.logEvent("Negotiated MTU=$mtu (max ML payload=${MultiLinkCodec.maxBlePayloadForMtu(mtu)})")

            val pairs = findMultiLinkPairs(gatt)
            if (pairs.isEmpty()) {
                throw IOException("Garmin Multi-Link service (6a4e2800) not found on device")
            }
            runUploadAcrossPairs(gatt, queue, pairs, mtu, fitBytes, onState)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val reason = t.message?.ifBlank { null } ?: t.javaClass.simpleName
            trace.logEvent("Uploader error: $reason")
            onState(UploadState.Failed(reason))
            Result.failure(t)
        } finally {
            withContext(NonCancellable) {
                runCatching {
                    gatt?.disconnect()
                    gatt?.close()
                    if (activeGatt === gatt) activeGatt = null
                }
            }
        }
    }

    private suspend fun runUploadAcrossPairs(
        gatt: BluetoothGatt,
        queue: GattQueue,
        pairs: List<Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>>,
        mtu: Int,
        fitBytes: ByteArray,
        onState: (UploadState) -> Unit,
    ): Result<Unit> {
        val sessionClientUuid = MultiLinkCodec.generateClientUuid()
        trace.logEvent("Session clientUuid=0x%016X (%d ML pairs)".format(sessionClientUuid, pairs.size))
        val transports = pairs.map { (_, txChar) ->
            object : GarminUploadSession.Transport {
                override val negotiatedMtu: Int = mtu
                override suspend fun writePacket(bytes: ByteArray, preferNoResponse: Boolean) {
                    queue.writeCharacteristic(gatt, txChar, bytes, preferNoResponse)
                    if (MultiLinkCodec.isControlFrame(bytes)) trace.logEvent("Ch0 write ok (status=0)")
                }
                override suspend fun awaitNotification(timeoutMs: Long): ByteArray? = queue.awaitNotification(timeoutMs)
                override fun pollNotification(): ByteArray? = queue.pollNotification()
            }
        }
        return GarminUploadSession.uploadAcrossTransports(
            transports = transports,
            fitBytes = fitBytes,
            onState = onState,
            trace = trace,
            config = GarminUploadSession.Config(clientUuid = sessionClientUuid),
            onPairActivate = { idx ->
                val (rxChar, txChar) = pairs[idx]
                val noResp = (txChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                queue.drainNotifications()
                val cccdStatus = queue.enableNotifications(gatt, rxChar)
                trace.logEvent(
                    "ML pair #%d rx=%s(rxProps=0x%02X,cccdStatus=%d) tx=%s(txProps=0x%02X,noResp=%s)".format(
                        idx, rxChar.uuid.toString().substring(4, 8), rxChar.properties, cccdStatus,
                        txChar.uuid.toString().substring(4, 8), txChar.properties, noResp,
                    ),
                )
            },
            onPairFallback = { idx, probe ->
                val (rxChar, _) = pairs[idx]
                trace.logEvent("Pair #$idx unavailable (${probe.message}); detaching local notify & trying next pair")
                queue.disableNotificationsLocally(gatt, rxChar)
            },
        )
    }

    private fun findMultiLinkPairs(
        gatt: BluetoothGatt,
    ): List<Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>> {
        val svc = gatt.getService(UUID.fromString(MultiLinkCodec.SERVICE_UUID)) ?: return emptyList()
        // Prefer secondary pairs 2811/2821..2814/2824 first to avoid colliding with Garmin Connect on 2810/2820
        val found = ArrayList<Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>>()
        for (pair in MultiLinkCodec.PREFERRED_CHANNEL_PAIRS) {
            val rx = svc.getCharacteristic(UUID.fromString(pair.rxNotifyUuid)) ?: continue
            val tx = svc.getCharacteristic(UUID.fromString(pair.txWriteUuid)) ?: rx
            found.add(rx to tx)
        }
        return found
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val DISCOVER_TIMEOUT_MS = 8_000L
    }
}
