package com.offlinebrouter.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothStatusCodes
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/**
 * Strict sequential GATT operation queue with per-op timeouts and zero-warning API 33+ compat.
 * Serializes MTU, CCCD writes, and characteristic writes so Edge 530 buffers never overflow.
 */
@SuppressLint("MissingPermission")
class GattQueue(private val opTimeoutMs: Long = 6_000L) {

    private val mutex = Mutex()
    private val notifications = Channel<ByteArray>(capacity = 256)

    @Volatile
    private var pendingStatus: CompletableDeferred<Int>? = null

    @Volatile
    private var pendingMtu: CompletableDeferred<Int>? = null

    @Volatile
    private var closedReason: String? = null

    fun offerNotification(value: ByteArray) {
        if (value.isNotEmpty()) notifications.trySend(value.copyOf())
    }

    suspend fun awaitNotification(timeoutMs: Long): ByteArray? =
        withTimeoutOrNull(timeoutMs) { notifications.receiveCatching().getOrNull() }

    fun pollNotification(): ByteArray? = notifications.tryReceive().getOrNull()

    fun drainNotifications() {
        while (notifications.tryReceive().isSuccess) { /* discard stale packets */ }
    }

    fun onMtuChanged(mtu: Int, status: Int) {
        pendingMtu?.complete(if (status == BluetoothGatt.GATT_SUCCESS) mtu else DEFAULT_MTU)
    }

    fun onDescriptorWrite(status: Int) {
        pendingStatus?.complete(status)
    }

    fun onCharacteristicWrite(status: Int) {
        pendingStatus?.complete(status)
    }

    fun onDisconnected(reason: String) {
        closedReason = reason
        val err = IOException(reason)
        pendingMtu?.completeExceptionally(err)
        pendingStatus?.completeExceptionally(err)
        notifications.close(err)
    }

    suspend fun requestMtu(gatt: BluetoothGatt, desiredMtu: Int = 517): Int = mutex.withLock {
        ensureOpen()
        val deferred = CompletableDeferred<Int>()
        pendingMtu = deferred
        try {
            if (!gatt.requestMtu(desiredMtu)) return@withLock DEFAULT_MTU
            withTimeoutOrNull(opTimeoutMs) { deferred.await() } ?: DEFAULT_MTU
        } finally {
            if (pendingMtu === deferred) pendingMtu = null
        }
    }

    suspend fun enableNotifications(
        gatt: BluetoothGatt,
        rxChar: BluetoothGattCharacteristic,
    ): Int = mutex.withLock {
        ensureOpen()
        if (!gatt.setCharacteristicNotification(rxChar, true)) {
            throw IOException("setCharacteristicNotification(true) failed for ${rxChar.uuid}")
        }
        val cccd = rxChar.getDescriptor(CCCD_UUID) ?: return@withLock -1
        val value = when {
            (rxChar.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ->
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            (rxChar.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 ->
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            else -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        val deferred = CompletableDeferred<Int>()
        pendingStatus = deferred
        try {
            val started = writeDescriptorCompat(gatt, cccd, value)
            if (!started) throw IOException("writeDescriptor failed to start for ${rxChar.uuid}")
            val status = withTimeout(opTimeoutMs) { deferred.await() }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                throw IOException("CCCD write failed (status=$status)")
            }
            status
        } finally {
            if (pendingStatus === deferred) pendingStatus = null
        }
    }

    /**
     * Disables local Android notification routing ONLY without writing DISABLE_NOTIFICATION_VALUE
     * to the watch's remote CCCD (preserving Garmin Connect's active subscription on shared links).
     */
    fun disableNotificationsLocally(gatt: BluetoothGatt, rxChar: BluetoothGattCharacteristic) {
        runCatching { gatt.setCharacteristicNotification(rxChar, false) }
    }

    suspend fun writeCharacteristic(
        gatt: BluetoothGatt,
        txChar: BluetoothGattCharacteristic,
        payload: ByteArray,
        preferNoResponse: Boolean = false,
    ) = mutex.withLock {
        ensureOpen()
        val supportsNoResp = (txChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        val supportsDefault = (txChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val writeType = when {
            preferNoResponse && supportsNoResp -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            supportsDefault -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val deferred = CompletableDeferred<Int>()
        pendingStatus = deferred
        try {
            val started = writeCharacteristicCompat(gatt, txChar, payload, writeType)
            if (!started) throw IOException("writeCharacteristic failed to start (${payload.size} B)")
            val status = withTimeout(opTimeoutMs) { deferred.await() }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                throw IOException("Characteristic write failed (status=$status)")
            }
            if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) {
                delay(NO_RESPONSE_PACING_MS)
            }
        } finally {
            if (pendingStatus === deferred) pendingStatus = null
        }
    }

    private fun ensureOpen() {
        closedReason?.let { throw IOException(it) }
    }

    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        char: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int,
    ): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        gatt.writeCharacteristic(char, value, writeType) == BluetoothStatusCodes.SUCCESS
    } else {
        writeCharacteristicLegacy(gatt, char, value, writeType)
    }

    @Suppress("DEPRECATION")
    private fun writeCharacteristicLegacy(
        gatt: BluetoothGatt,
        char: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int,
    ): Boolean {
        char.writeType = writeType
        char.value = value
        return gatt.writeCharacteristic(char)
    }

    private fun writeDescriptorCompat(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
    } else {
        writeDescriptorLegacy(gatt, descriptor, value)
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptorLegacy(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ): Boolean {
        descriptor.value = value
        return gatt.writeDescriptor(descriptor)
    }

    companion object {
        const val DEFAULT_MTU = 23
        private const val NO_RESPONSE_PACING_MS = 4L
        private val CCCD_UUID: UUID = UUID.fromString(MultiLinkCodec.CCCD_UUID)
    }
}
