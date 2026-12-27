package com.offlinebrouter.ble

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

/**
 * Pure-JVM Garmin Multi-Link (ML / MLR) UUIDs, Channel 0 handle control, and MTU chunking.
 * Zero Android framework imports.
 */
object MultiLinkCodec {

    const val SERVICE_UUID = "6a4e2800-667b-11e3-949a-0800200c9a66"
    const val CCCD_UUID = "00002902-0000-1000-8000-00805f9b34fb"
    private const val GARMIN_UUID_SUFFIX = "-667b-11e3-949a-0800200c9a66"

    data class ChannelPair(val rxNotifyUuid: String, val txWriteUuid: String, val rxShortId: Int)

    /** Dynamic Multi-Link characteristic pairs (2810/2820 .. 2814/2824). */
    val CHANNEL_PAIRS: List<ChannelPair> = (0..4).map { idx ->
        val rxShort = 0x2810 + idx
        val txShort = 0x2820 + idx
        ChannelPair(
            rxNotifyUuid = String.format("6a4e%04x%s", rxShort, GARMIN_UUID_SUFFIX),
            txWriteUuid = String.format("6a4e%04x%s", txShort, GARMIN_UUID_SUFFIX),
            rxShortId = rxShort,
        )
    }

    /** Secondary pairs (2811..2814) tried before primary 2810/2820 to avoid colliding with Garmin Connect. */
    val PREFERRED_CHANNEL_PAIRS: List<ChannelPair> = CHANNEL_PAIRS.drop(1) + CHANNEL_PAIRS.take(1)

    const val DEFAULT_CLIENT_UUID = 1L
    private val secureRandom = SecureRandom()

    fun generateClientUuid(): Long {
        var id = 0L
        while (id == 0L || id == DEFAULT_CLIENT_UUID) id = secureRandom.nextLong()
        return id
    }
    const val SERVICE_GFDI = 1
    const val SERVICE_REGISTRATION = 4
    const val SERVICE_KEEP_ALIVE = 22

    const val CTRL_REGISTER_REQ = 0x00
    const val CTRL_REGISTER_RESP = 0x01
    const val CTRL_CLOSE_HANDLE_REQ = 0x02
    const val CTRL_CLOSE_HANDLE_RESP = 0x03
    const val CTRL_UNKNOWN_HANDLE = 0x04
    const val CTRL_CLOSE_ALL_REQ = 0x05
    const val CTRL_CLOSE_ALL_RESP = 0x06
    const val CTRL_PROTOCOL_ERROR = 0xFF

    const val REG_STATUS_SUCCESS = 0x00
    const val REG_STATUS_INVALID_SERVICE = 0x01
    const val REG_STATUS_PENDING_AUTH = 0x02
    const val REG_STATUS_ALREADY_IN_USE = 0x03
    const val REG_STATUS_REJECTED = 0x04
    const val MIN_BLE_PAYLOAD = 20

    sealed class ControlResponse {
        data class Register(
            val clientUuid: Long,
            val serviceId: Int,
            val status: Int,
            val rawHandle: Int,
            val reliable: Boolean,
            val mlService: Boolean,
            val occupiedCharShortId: Int?,
        ) : ControlResponse() {
            val effectiveHandle: Int get() = if (reliable) rawHandle and 0x07 else rawHandle
        }

        data class CloseHandle(val serviceId: Int, val handle: Int, val status: Int) : ControlResponse()
        data class CloseAll(val status: Int) : ControlResponse()
        data class UnknownHandle(val handle: Int) : ControlResponse()
        data class ProtocolError(val code: Int) : ControlResponse()
    }

    data class MlrHeader(val handle: Int, val reqNum: Int, val seqNum: Int)

    fun encodeCloseAll(clientUuid: Long = DEFAULT_CLIENT_UUID): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .put(0x00).put(CTRL_CLOSE_ALL_REQ.toByte())
            .putLong(clientUuid).putShort(0).array()

    fun encodeRegisterService(
        serviceId: Int,
        reliable: Boolean = false,
        clientUuid: Long = DEFAULT_CLIENT_UUID,
    ): ByteArray = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
        .put(0x00).put(CTRL_REGISTER_REQ.toByte())
        .putLong(clientUuid)
        .putShort(serviceId.toShort())
        .put(if (reliable) 0x02 else 0x00)
        .array()

    fun encodeCloseHandle(
        serviceId: Int,
        rawHandle: Int,
        clientUuid: Long = DEFAULT_CLIENT_UUID,
    ): ByteArray = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
        .put(0x00).put(CTRL_CLOSE_HANDLE_REQ.toByte())
        .putLong(clientUuid)
        .putShort(serviceId.toShort())
        .put((rawHandle and 0xFF).toByte())
        .array()

    fun isControlFrame(packet: ByteArray): Boolean = packet.size >= 2 && packet[0] == 0x00.toByte()

    fun decodeControlMessage(packet: ByteArray): ControlResponse? {
        if (!isControlFrame(packet)) return null
        val type = packet[1].toInt() and 0xFF
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        return when (type) {
            CTRL_REGISTER_RESP -> decodeRegisterResponse(packet, buf)
            CTRL_CLOSE_HANDLE_RESP -> if (packet.size < 14) null else ControlResponse.CloseHandle(
                buf.getShort(10).toInt() and 0xFFFF, packet[12].toInt() and 0xFF, packet[13].toInt() and 0xFF,
            )
            CTRL_CLOSE_ALL_RESP -> ControlResponse.CloseAll(if (packet.size >= 13) packet[12].toInt() and 0xFF else 0)
            CTRL_UNKNOWN_HANDLE -> ControlResponse.UnknownHandle(if (packet.size >= 13) packet[12].toInt() and 0xFF else 0)
            CTRL_PROTOCOL_ERROR -> ControlResponse.ProtocolError(if (packet.size >= 13) packet[12].toInt() and 0xFF else 0xFF)
            else -> null
        }
    }

    private fun decodeRegisterResponse(packet: ByteArray, buf: ByteBuffer): ControlResponse.Register? {
        if (packet.size < 13) return null
        val clientUuid = buf.getLong(2)
        val serviceId = buf.getShort(10).toInt() and 0xFFFF
        val status = packet[12].toInt() and 0xFF
        return when (status) {
            REG_STATUS_SUCCESS -> {
                val rawHandle = if (packet.size >= 14) packet[13].toInt() and 0xFF else 0
                val reliable = packet.size >= 15 && (packet[14].toInt() and 0xFF) != 0
                val mlSvc = packet.size < 16 || ((packet[15].toInt() and 0x01) != 0)
                ControlResponse.Register(clientUuid, serviceId, status, rawHandle, reliable, mlSvc, null)
            }
            REG_STATUS_ALREADY_IN_USE -> {
                val occupied = if (packet.size >= 15) buf.getShort(13).toInt() and 0xFFFF else null
                ControlResponse.Register(clientUuid, serviceId, status, 0, false, false, occupied)
            }
            else -> ControlResponse.Register(clientUuid, serviceId, status, 0, false, false, null)
        }
    }

    fun registerStatusName(status: Int): String = when (status) {
        REG_STATUS_SUCCESS -> "SUCCESS"
        REG_STATUS_INVALID_SERVICE -> "INVALID_SERVICE_ID"
        REG_STATUS_PENDING_AUTH -> "PENDING_AUTH"
        REG_STATUS_ALREADY_IN_USE -> "ALREADY_IN_USE"
        REG_STATUS_REJECTED -> "REJECTED"
        else -> "STATUS_0x%02X".format(status)
    }

    fun maxBlePayloadForMtu(mtu: Int): Int = (mtu - 3).coerceIn(MIN_BLE_PAYLOAD, 244)

    fun fragmentMl(handle: Int, payload: ByteArray, maxBlePayload: Int): List<ByteArray> {
        require(handle in 1..255) { "ML handle must be 1..255, got $handle" }
        val chunkLimit = (maxBlePayload - 1).coerceAtLeast(1)
        val out = ArrayList<ByteArray>()
        var pos = 0
        while (pos < payload.size) {
            val end = minOf(pos + chunkLimit, payload.size)
            val pkt = ByteArray(1 + (end - pos))
            pkt[0] = handle.toByte()
            System.arraycopy(payload, pos, pkt, 1, end - pos)
            out.add(pkt)
            pos = end
        }
        return out
    }

    fun isMlrPacket(packet: ByteArray): Boolean = packet.size >= 2 && (packet[0].toInt() and 0x80) != 0

    fun encodeMlrHeader(handle: Int, reqNum: Int, seqNum: Int): ByteArray {
        require(handle in 0..7) { "MLR handle out of range: $handle" }
        val r = reqNum and 0x3F
        val s = seqNum and 0x3F
        return byteArrayOf(
            (0x80 or (handle shl 4) or (r ushr 2)).toByte(),
            (((r and 0x03) shl 6) or s).toByte(),
        )
    }

    fun decodeMlrHeader(packet: ByteArray): MlrHeader? {
        if (!isMlrPacket(packet)) return null
        val b0 = packet[0].toInt() and 0xFF
        val b1 = packet[1].toInt() and 0xFF
        return MlrHeader(
            handle = (b0 ushr 4) and 0x07,
            reqNum = ((b0 and 0x0F) shl 2) or ((b1 ushr 6) and 0x03),
            seqNum = b1 and 0x3F,
        )
    }

    fun encodeMlrAck(handle: Int, nextExpectedRecvSeq: Int): ByteArray =
        encodeMlrHeader(handle, nextExpectedRecvSeq, 0)

    fun fragmentMlr(
        handle: Int,
        startSeq: Int,
        ackReqNum: Int,
        payload: ByteArray,
        maxBlePayload: Int,
    ): Pair<List<ByteArray>, Int> {
        val chunkLimit = (maxBlePayload - 2).coerceAtLeast(1)
        val out = ArrayList<ByteArray>()
        var seq = startSeq and 0x3F
        var pos = 0
        while (pos < payload.size) {
            val end = minOf(pos + chunkLimit, payload.size)
            val hdr = encodeMlrHeader(handle, ackReqNum, seq)
            val pkt = ByteArray(2 + (end - pos))
            pkt[0] = hdr[0]
            pkt[1] = hdr[1]
            System.arraycopy(payload, pos, pkt, 2, end - pos)
            out.add(pkt)
            seq = (seq + 1) and 0x3F
            pos = end
        }
        return out to seq
    }
}
