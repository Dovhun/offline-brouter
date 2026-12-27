package com.offlinebrouter.ble

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.TimeZone

/**
 * Pure-JVM GFDI session handshake parsers and responders (5024, 5050, 5101, 5052, 5036, 5043).
 */
object GfdiHandshake {

    const val GARMIN_EPOCH_UNIX_SEC = 631_065_600L

    data class DeviceInfo(val protocolVersion: Int, val maxPacketSize: Int?)

    fun parseDeviceInfo(payload: ByteArray): DeviceInfo {
        val proto = if (payload.size >= 2) GfdiProtocol.le16(payload, 0) else 0
        val rawMaxPkt = if (payload.size >= 12) GfdiProtocol.le16(payload, 10) else 0
        return DeviceInfo(proto, rawMaxPkt.takeIf { it in 64..4096 })
    }

    fun computeChunkSize(deviceMaxPacketSize: Int?): Int {
        val maxData = (deviceMaxPacketSize ?: (GfdiProtocol.DEFAULT_CHUNK_SIZE + 13)) - 13
        return maxData.coerceIn(64, GfdiProtocol.DEFAULT_CHUNK_SIZE)
    }

    /** Proactive DEVICE_INFORMATION (5024) request when a device does not initiate handshake first. */
    fun buildDeviceInfoRequest(
        protocolVersion: Int = 0x96,
        appVersion: Int = 1,
        friendlyName: String = "OfflineBRouter",
        manufacturer: String = "Android",
        model: String = "Phone",
        seq: Int? = null,
    ): ByteArray = GfdiProtocol.encodeFrame(
        GfdiProtocol.MSG_DEVICE_INFO,
        buildDeviceInfoBody(protocolVersion, appVersion, friendlyName, manufacturer, model, protocolFlags = 1),
        seq,
    )

    fun buildDeviceInfoResponse(
        incomingPayload: ByteArray,
        seq: Int? = null,
        friendlyName: String = "OfflineBRouter",
        manufacturer: String = "Android",
        model: String = "Phone",
    ): ByteArray {
        val devProto = if (incomingPayload.size >= 2) GfdiProtocol.le16(incomingPayload, 0) else 0
        val replyProto = if (devProto >= 0x96) 0x96 else 0x71
        val body = buildDeviceInfoBody(replyProto, 1, friendlyName, manufacturer, model, protocolFlags = 1)
        return GfdiProtocol.encodeResponse(GfdiProtocol.MSG_DEVICE_INFO, GfdiProtocol.STATUS_ACK, body, seq)
    }

    private fun buildDeviceInfoBody(
        protocolVersion: Int,
        appVersion: Int,
        friendlyName: String,
        manufacturer: String,
        model: String,
        protocolFlags: Int,
    ): ByteArray {
        val n = friendlyName.toByteArray(StandardCharsets.UTF_8).take(40).toByteArray()
        val m = manufacturer.toByteArray(StandardCharsets.UTF_8).take(40).toByteArray()
        val d = model.toByteArray(StandardCharsets.UTF_8).take(40).toByteArray()
        val buf = ByteBuffer.allocate(16 + n.size + m.size + d.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(protocolVersion.toShort())
        buf.putShort(0xFFFF.toShort())
        buf.putInt(0xFFFFFFFF.toInt())
        buf.putShort(appVersion.toShort())
        buf.putShort(0xFFFF.toShort())
        buf.put(n.size.toByte()).put(n)
        buf.put(m.size.toByte()).put(m)
        buf.put(d.size.toByte()).put(d)
        buf.put((protocolFlags and 0xFF).toByte())
        return buf.array()
    }

    fun buildConfigurationReply(payload: ByteArray, seq: Int? = null): ByteArray? {
        if (payload.isEmpty()) return null
        val count = payload[0].toInt() and 0xFF
        val end = minOf(1 + count, payload.size)
        val echoed = ByteArray(end)
        echoed[0] = (end - 1).toByte()
        if (end > 1) System.arraycopy(payload, 1, echoed, 1, end - 1)
        return GfdiProtocol.encodeFrame(GfdiProtocol.MSG_CONFIGURATION, echoed, seq)
    }

    fun buildAuthNegotiationReply(seq: Int? = null): ByteArray =
        GfdiProtocol.encodeResponse(GfdiProtocol.MSG_AUTH_NEGOTIATION, GfdiProtocol.STATUS_ACK, ByteArray(5), seq)

    fun buildCurrentTimeReply(payload: ByteArray, nowUnixSec: Long, utcOffsetSec: Int, seq: Int? = null): ByteArray {
        val refId = if (payload.size >= 4) GfdiProtocol.le32(payload, 0) else 0
        val garminSec = (nowUnixSec - GARMIN_EPOCH_UNIX_SEC).coerceAtLeast(0L).toInt()
        val body = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(refId).putInt(garminSec).putInt(utcOffsetSec).putInt(0).putInt(0).array()
        return GfdiProtocol.encodeResponse(GfdiProtocol.MSG_CURRENT_TIME_REQ, GfdiProtocol.STATUS_ACK, body, seq)
    }

    fun buildNotificationSubReply(payload: ByteArray, seq: Int? = null): ByteArray {
        val enable = payload.getOrElse(0) { 0 }
        val arg = payload.getOrElse(1) { 0 }
        return GfdiProtocol.encodeResponse(
            GfdiProtocol.MSG_NOTIFICATION_SUB, GfdiProtocol.STATUS_ACK, byteArrayOf(0, enable, arg), seq,
        )
    }

    /** Builds the GFDI reply for any watch-initiated request frame; returns optional parsed DeviceInfo + reply frame. */
    fun replyForWatchFrame(frame: GfdiProtocol.Frame, nowUnixSec: Long): Pair<DeviceInfo?, ByteArray?> = when (frame.messageType) {
        GfdiProtocol.MSG_DEVICE_INFO ->
            parseDeviceInfo(frame.payload) to buildDeviceInfoResponse(frame.payload, frame.sequence)
        GfdiProtocol.MSG_CONFIGURATION -> null to buildConfigurationReply(frame.payload, frame.sequence)
        GfdiProtocol.MSG_AUTH_NEGOTIATION -> null to buildAuthNegotiationReply(frame.sequence)
        GfdiProtocol.MSG_CURRENT_TIME_REQ -> {
            val tzSec = TimeZone.getDefault().getOffset(nowUnixSec * 1000L) / 1000
            null to buildCurrentTimeReply(frame.payload, nowUnixSec, tzSec, frame.sequence)
        }
        GfdiProtocol.MSG_NOTIFICATION_SUB -> null to buildNotificationSubReply(frame.payload, frame.sequence)
        GfdiProtocol.MSG_PROTOBUF_REQ -> null to GfdiProtocol.encodeResponse(
            GfdiProtocol.MSG_PROTOBUF_REQ, GfdiProtocol.STATUS_UNSUPPORTED, seq = frame.sequence,
        )
        else -> null to GfdiProtocol.encodeResponse(frame.messageType, GfdiProtocol.STATUS_ACK, seq = frame.sequence)
    }
}
