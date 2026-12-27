package com.offlinebrouter.ble

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Pure-JVM Multi-Link / MLR logical GFDI channel wrapper managing handle registration,
 * ML/MLR fragmentation & ACK flushing, COBS stream decoding, and CLOSE_HANDLE teardown.
 */
class MultiLinkChannel(
    private val transport: GarminUploadSession.Transport,
    private val trace: BlePacketTrace,
    private val clientUuid: Long = MultiLinkCodec.DEFAULT_CLIENT_UUID,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val cobsDecoder = CobsCodec.StreamDecoder()
    private val pendingFrames = ArrayDeque<GfdiProtocol.Frame>()
    private val prefetchedPackets = ArrayDeque<ByteArray>()

    var rawHandle: Int? = null
        private set
    var effectiveHandle: Int? = null
        private set
    var isReliableMlr: Boolean = false
        private set

    private var mlrSendSeq: Int = 0
    private var mlrExpectedRecvSeq: Int = 0
    private var mlrUnackedRecv: Int = 0

    suspend fun closeAll(waitMs: Long) {
        sendRaw(MultiLinkCodec.encodeCloseAll(clientUuid))
        drainControlUntil(waitMs) { it is MultiLinkCodec.ControlResponse.CloseAll }
    }

    suspend fun registerGfdi(timeoutMs: Long) {
        sendRaw(MultiLinkCodec.encodeRegisterService(MultiLinkCodec.SERVICE_GFDI, false, clientUuid))
        val reg = drainControlUntil(timeoutMs) {
            it is MultiLinkCodec.ControlResponse.Register && it.serviceId == MultiLinkCodec.SERVICE_GFDI
        } as? MultiLinkCodec.ControlResponse.Register
            ?: throw GarminUploadSession.ChannelProbeException("No Multi-Link register response on pair")

        when (reg.status) {
            MultiLinkCodec.REG_STATUS_SUCCESS -> {
                rawHandle = reg.rawHandle
                effectiveHandle = reg.effectiveHandle
                isReliableMlr = reg.reliable
                mlrSendSeq = 0
                mlrExpectedRecvSeq = 0
                mlrUnackedRecv = 0
                cobsDecoder.reset()
                pendingFrames.clear()
                prefetchedPackets.clear()
                trace.logEvent(
                    "GFDI registered handle=0x%02X raw=0x%02X mode=%s"
                        .format(reg.effectiveHandle, reg.rawHandle, if (isReliableMlr) "MLR" else "ML"),
                )
            }
            MultiLinkCodec.REG_STATUS_ALREADY_IN_USE -> throw GarminUploadSession.ChannelProbeException(
                "GFDI channel busy (occupied=0x%04X)".format(reg.occupiedCharShortId ?: 0),
                reg.occupiedCharShortId,
            )
            else -> throw IllegalStateException(
                "GFDI registration failed: ${MultiLinkCodec.registerStatusName(reg.status)}",
            )
        }
    }

    suspend fun sendGfdi(gfdiFrame: ByteArray, preferNoResponse: Boolean = false) {
        val h = effectiveHandle ?: error("GFDI handle not registered")
        val cobs = CobsCodec.encode(gfdiFrame)
        val maxPayload = MultiLinkCodec.maxBlePayloadForMtu(transport.negotiatedMtu)
        val packets = if (isReliableMlr) {
            mlrUnackedRecv = 0
            val (frags, nextSeq) = MultiLinkCodec.fragmentMlr(h, mlrSendSeq, mlrExpectedRecvSeq, cobs, maxPayload)
            mlrSendSeq = nextSeq
            frags
        } else {
            MultiLinkCodec.fragmentMl(h, cobs, maxPayload)
        }
        for (pkt in packets) {
            checkPendingEvictions()
            sendRaw(pkt, preferNoResponse)
        }
    }

    suspend fun readNextGfdiFrame(timeoutMs: Long): GfdiProtocol.Frame? {
        pendingFrames.removeFirstOrNull()?.let { return it }
        val deadline = clockMs() + timeoutMs
        while (clockMs() < deadline) {
            val pkt = nextIncomingPacket((deadline - clockMs()).coerceAtLeast(1L)) ?: return null
            if (MultiLinkCodec.isControlFrame(pkt)) {
                checkHandleEviction(pkt)
                continue
            }
            val payload = extractChannelPayload(pkt) ?: continue
            for (raw in cobsDecoder.feed(payload)) {
                val decoded = GfdiProtocol.decodeFrame(raw) ?: continue
                if (!decoded.crcValid) trace.logEvent("Dropped bad-CRC GFDI type=${decoded.messageType}")
                else pendingFrames.addLast(decoded)
            }
            if (isReliableMlr && (mlrUnackedRecv >= 4 || pendingFrames.isNotEmpty())) flushMlrAck()
            pendingFrames.removeFirstOrNull()?.let { return it }
        }
        return null
    }

    suspend fun closeHandleSafely() {
        val raw = rawHandle ?: return
        rawHandle = null
        effectiveHandle = null
        withContext(NonCancellable) {
            runCatching {
                sendRaw(MultiLinkCodec.encodeCloseHandle(MultiLinkCodec.SERVICE_GFDI, raw, clientUuid))
                drainControlUntil(400L) { it is MultiLinkCodec.ControlResponse.CloseHandle }
            }
        }
    }

    private fun extractChannelPayload(pkt: ByteArray): ByteArray? {
        val h = effectiveHandle ?: return null
        return if (isReliableMlr) {
            val hdr = MultiLinkCodec.decodeMlrHeader(pkt) ?: return null
            if (hdr.handle != h || pkt.size <= 2 || hdr.seqNum != mlrExpectedRecvSeq) return null
            mlrExpectedRecvSeq = (mlrExpectedRecvSeq + 1) and 0x3F
            mlrUnackedRecv++
            pkt.copyOfRange(2, pkt.size)
        } else {
            if (pkt.size <= 1 || (pkt[0].toInt() and 0xFF) != h) null else pkt.copyOfRange(1, pkt.size)
        }
    }

    private suspend fun flushMlrAck() {
        val h = effectiveHandle ?: return
        if (!isReliableMlr || mlrUnackedRecv <= 0) return
        mlrUnackedRecv = 0
        sendRaw(MultiLinkCodec.encodeMlrAck(h, mlrExpectedRecvSeq))
    }

    private suspend fun drainControlUntil(
        timeoutMs: Long,
        match: (MultiLinkCodec.ControlResponse) -> Boolean,
    ): MultiLinkCodec.ControlResponse? {
        val deadline = clockMs() + timeoutMs
        while (clockMs() < deadline) {
            val pkt = nextIncomingPacket((deadline - clockMs()).coerceAtLeast(1L)) ?: return null
            val ctrl = MultiLinkCodec.decodeControlMessage(pkt) ?: continue
            if (match(ctrl)) return ctrl
        }
        return null
    }

    private suspend fun nextIncomingPacket(timeoutMs: Long): ByteArray? {
        prefetchedPackets.removeFirstOrNull()?.let { return it }
        val pkt = transport.awaitNotification(timeoutMs) ?: return null
        trace.logRx(pkt)
        return pkt
    }

    private fun checkPendingEvictions() {
        while (true) {
            val pkt = transport.pollNotification() ?: break
            trace.logRx(pkt)
            if (MultiLinkCodec.isControlFrame(pkt)) checkHandleEviction(pkt)
            else prefetchedPackets.addLast(pkt)
        }
    }

    private fun checkHandleEviction(pkt: ByteArray) {
        val raw = rawHandle ?: return
        val eff = effectiveHandle ?: return
        val ctrl = MultiLinkCodec.decodeControlMessage(pkt) ?: return
        val evicted = when (ctrl) {
            is MultiLinkCodec.ControlResponse.CloseHandle -> ctrl.handle == raw || ctrl.handle == eff
            is MultiLinkCodec.ControlResponse.UnknownHandle -> ctrl.handle == raw || ctrl.handle == eff
            else -> false
        }
        if (evicted) {
            rawHandle = null
            effectiveHandle = null
            trace.logEvent("Channel evicted mid-session ($ctrl)")
            throw IllegalStateException(EVICTED_ERROR)
        }
    }

    private suspend fun sendRaw(bytes: ByteArray, preferNoResponse: Boolean = false) {
        trace.logTx(bytes)
        transport.writePacket(bytes, preferNoResponse)
    }

    companion object {
        const val EVICTED_ERROR =
            "Watch closed GFDI channel (Garmin Connect reconnected). Pause Garmin Connect and retry."
    }
}
