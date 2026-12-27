package com.offlinebrouter.ble

import com.offlinebrouter.ble.GarminUploadSession.UploadState
import com.offlinebrouter.fit.FitCourseEncoder
import com.offlinebrouter.fit.FitCrc16
import com.offlinebrouter.fit.GeoJsonRouteParser
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GarminUploadSessionTest {

    @Test
    fun `streams real FitCourseEncoder FIT file end-to-end over ML with running CRC seed and CLOSE_HANDLE`() = runTest {
        val fitBytes = encodeSampleFitCourse()
        assertTrue(FitCrc16.verifyFitFileCrc(fitBytes))

        val watch = FakeGarminWatch(
            negotiatedMtu = 188,
            useMlr = false,
            rawHandle = 0x2E,
            watchInitiatesHandshake = true,
            deviceMaxPacketSize = 220,
            crcSeed = 0x1234,
        )
        val states = ArrayList<UploadState>()
        val session = GarminUploadSession(
            transport = watch,
            onState = { states.add(it) },
            config = GarminUploadSession.Config(
                closeAllWaitMs = 150L, registerTimeoutMs = 500L, handshakeIdleWaitMs = 120L,
                responseTimeoutMs = 1000L, finalizeWaitMs = 300L, postSyncSettleMs = 120L, fileId = 777L,
            ),
        )

        val result = session.uploadCourse(fitBytes)
        assertTrue("Expected success, got ${result.exceptionOrNull()}", result.isSuccess)
        assertArrayEquals("Uploaded FIT bytes must match exactly", fitBytes, watch.receivedFileBytes.toByteArray())
        assertEquals(
            "Session must send SYNC_READY (8) before upload and SYNC_COMPLETE (0) after",
            listOf(GfdiProtocol.EVENT_SYNC_READY, GfdiProtocol.EVENT_SYNC_COMPLETE),
            watch.systemEventsReceived,
        )
        assertTrue("Fresh clientUuid should skip unnecessary CLOSE_ALL", watch.closeAllCount == 0)
        assertTrue("Session must handle post-sync watch frames during settle window", watch.postSyncFramesAnswered >= 1)
        assertTrue("Session must send CLOSE_HANDLE on teardown", watch.closedRawHandles.contains(0x2E))
        assertTrue("Chunk size must respect deviceMaxPacketSize=220 (<= 207)", watch.maxChunkSeen <= 207)
        assertTrue("Control frames must use WRITE_TYPE_DEFAULT", watch.controlUsedNoResponse.none { it })
        assertTrue("Transfer data chunks must request WRITE_TYPE_NO_RESPONSE", watch.dataUsedNoResponse.any { it })
        assertEquals(UploadState.Success, states.last())
    }

    @Test
    fun `switches cleanly to MLR when watch returns reliable handle and triggers proactive 5024 when silent`() = runTest {
        val fitBytes = encodeSampleFitCourse()
        val watch = FakeGarminWatch(
            negotiatedMtu = 23, // force 20-byte BLE fragmentation too!
            useMlr = true,
            rawHandle = 0x83, // MLR handle 3
            watchInitiatesHandshake = false,
            deviceMaxPacketSize = 180,
            crcSeed = 0x0000,
        )
        val session = GarminUploadSession(
            transport = watch,
            onState = {},
            config = GarminUploadSession.Config(
                closeAllWaitMs = 100L, registerTimeoutMs = 500L, handshakeIdleWaitMs = 80L,
                responseTimeoutMs = 1500L, finalizeWaitMs = 300L, postSyncSettleMs = 80L, fileId = 888L,
            ),
        )

        val result = session.uploadCourse(fitBytes)
        assertTrue("Expected MLR success, got ${result.exceptionOrNull()}", result.isSuccess)
        assertTrue("Must send proactive 5024 when watch stays silent", watch.proactiveDeviceInfoReceived)
        assertArrayEquals(fitBytes, watch.receivedFileBytes.toByteArray())
        assertTrue("CLOSE_HANDLE must pass raw handle 0x83", watch.closedRawHandles.contains(0x83))
    }

    @Test
    fun `aborts cleanly on mid-transfer rejection and closes handle`() = runTest {
        val fitBytes = encodeSampleFitCourse()
        val watch = FakeGarminWatch(
            negotiatedMtu = 188,
            useMlr = false,
            rawHandle = 0x2E,
            watchInitiatesHandshake = true,
            failChunkAtIndex = 1,
        )
        val states = ArrayList<UploadState>()
        val session = GarminUploadSession(
            transport = watch,
            onState = { states.add(it) },
            config = GarminUploadSession.Config(
                closeAllWaitMs = 80L, registerTimeoutMs = 500L, handshakeIdleWaitMs = 80L,
                responseTimeoutMs = 500L, finalizeWaitMs = 200L,
            ),
        )

        val result = session.uploadCourse(fitBytes)
        assertTrue(result.isFailure)
        assertTrue(states.last() is UploadState.Failed)
        assertTrue("Handle must still be closed on failure", watch.closedRawHandles.contains(0x2E))
    }

    @Test
    fun `fails immediately on unsolicited channel 0 close 00 03 or invalid handle 00 04 mid-transfer`() = runTest {
        for (evictType in listOf(MultiLinkCodec.CTRL_CLOSE_HANDLE_RESP, MultiLinkCodec.CTRL_UNKNOWN_HANDLE)) {
            val watch = FakeGarminWatch(
                negotiatedMtu = 23,
                useMlr = false,
                rawHandle = 0x7F,
                watchInitiatesHandshake = true,
                evictAtChunkIndex = 1,
                evictControlType = evictType,
            )
            val states = ArrayList<UploadState>()
            val startWall = System.currentTimeMillis()
            val session = GarminUploadSession(
                transport = watch,
                onState = { states.add(it) },
                config = GarminUploadSession.Config(
                    closeAllWaitMs = 80L, registerTimeoutMs = 500L, handshakeIdleWaitMs = 60L,
                    responseTimeoutMs = 6_000L, finalizeWaitMs = 200L,
                ),
            )

            val result = session.uploadCourse(encodeSampleFitCourse())
            val elapsedMs = System.currentTimeMillis() - startWall
            assertTrue("Expected failure on eviction 0x%02X".format(evictType), result.isFailure)
            val failed = states.last() as UploadState.Failed
            assertEquals(MultiLinkChannel.EVICTED_ERROR, failed.reason)
            assertTrue("Must fail fast without waiting 6s timeout (took ${elapsedMs}ms)", elapsedMs < 2_500L)
            assertTrue("Already-evicted handle should not send redundant CLOSE_HANDLE", watch.closedRawHandles.isEmpty())
        }
    }

    @Test
    fun `throws ChannelProbeException when watch reports ALREADY_IN_USE so uploader tries next ML pair`() = runTest {
        val watch = FakeGarminWatch(negotiatedMtu = 188, useMlr = false, rawHandle = 0x2E, forceBusyShortUuid = 0x2810)
        val session = GarminUploadSession(
            transport = watch,
            onState = {},
            config = GarminUploadSession.Config(closeAllWaitMs = 60L, registerTimeoutMs = 500L),
        )
        try {
            session.uploadCourse(encodeSampleFitCourse())
            fail("Expected ChannelProbeException")
        } catch (probe: GarminUploadSession.ChannelProbeException) {
            assertEquals(0x2810, probe.occupiedShortId)
        }
    }

    @Test
    fun `falls back from completely silent pair 0 to live pair 1 and completes upload`() = runTest {
        val fitBytes = encodeSampleFitCourse()
        val silentPair0 = object : GarminUploadSession.Transport {
            override val negotiatedMtu: Int = 188
            override suspend fun writePacket(bytes: ByteArray, preferNoResponse: Boolean) = Unit
            override suspend fun awaitNotification(timeoutMs: Long): ByteArray? = null
        }
        val livePair1 = FakeGarminWatch(
            negotiatedMtu = 188,
            useMlr = false,
            rawHandle = 0x42,
            watchInitiatesHandshake = true,
        )
        val activated = ArrayList<Int>()
        val fallenBack = ArrayList<Int>()
        val states = ArrayList<UploadState>()

        val result = GarminUploadSession.uploadAcrossTransports(
            transports = listOf(silentPair0, livePair1),
            fitBytes = fitBytes,
            onState = { states.add(it) },
            config = GarminUploadSession.Config(
                closeAllWaitMs = 40L, registerTimeoutMs = 80L, handshakeIdleWaitMs = 60L,
                responseTimeoutMs = 1_000L, finalizeWaitMs = 200L, postSyncSettleMs = 60L,
            ),
            onPairActivate = { activated.add(it) },
            onPairFallback = { idx, _ -> fallenBack.add(idx) },
        )

        assertTrue("Expected fallback to pair #1 to succeed, got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(listOf(0, 1), activated)
        assertEquals(listOf(0), fallenBack)
        assertArrayEquals(fitBytes, livePair1.receivedFileBytes.toByteArray())
        assertEquals(UploadState.Success, states.last())
    }

    private fun encodeSampleFitCourse(): ByteArray {
        val coords = (0..35).joinToString(",") { i ->
            val lon = 24.50 + i * 0.002
            val lat = 48.16 + i * 0.0015
            val ele = 900.0 + i * 12.0
            "[$lon,$lat,$ele]"
        }
        val geoJson = """
            {"type":"FeatureCollection","features":[{"type":"Feature",
             "geometry":{"type":"LineString","coordinates":[$coords]},
             "properties":{"name":"Hoverla BLE Test","voicehints":[[10,6,0,0,0],[22,4,0,0,0]]}}]}
        """.trimIndent()
        val route = GeoJsonRouteParser.parse(geoJson)
        return FitCourseEncoder.encode(route, profileName = "hiking-mountain")
    }

    private class FakeGarminWatch(
        override val negotiatedMtu: Int,
        private val useMlr: Boolean,
        private val rawHandle: Int,
        private val watchInitiatesHandshake: Boolean = true,
        private val deviceMaxPacketSize: Int = 353,
        private val crcSeed: Int = 0,
        private val failChunkAtIndex: Int = -1,
        private val forceBusyShortUuid: Int? = null,
        private val evictAtChunkIndex: Int = -1,
        private val evictControlType: Int = MultiLinkCodec.CTRL_CLOSE_HANDLE_RESP,
    ) : GarminUploadSession.Transport {

        private val inbox = Channel<ByteArray>(capacity = 512)
        private val cobs = CobsCodec.StreamDecoder()
        private val effHandle = if (useMlr) rawHandle and 0x07 else rawHandle
        private var watchMlrSendSeq = 0
        private var watchExpectedRecvSeq = 0
        private var runningCrc = crcSeed
        private var chunksSeen = 0
        private var lastClientBytes = ByteArray(8)

        val receivedFileBytes = ByteArrayOutputStream()
        val closedRawHandles = ArrayList<Int>()
        val systemEventsReceived = ArrayList<Int>()
        val controlUsedNoResponse = ArrayList<Boolean>()
        val dataUsedNoResponse = ArrayList<Boolean>()
        var closeAllCount = 0
        var postSyncFramesAnswered = 0
        var proactiveDeviceInfoReceived = false
        var maxChunkSeen = 0

        override suspend fun awaitNotification(timeoutMs: Long): ByteArray? =
            withTimeoutOrNull(timeoutMs) { inbox.receive() }

        override fun pollNotification(): ByteArray? = inbox.tryReceive().getOrNull()

        override suspend fun writePacket(bytes: ByteArray, preferNoResponse: Boolean) {
            if (MultiLinkCodec.isControlFrame(bytes)) {
                controlUsedNoResponse.add(preferNoResponse)
                handleControl(bytes)
                return
            }
            dataUsedNoResponse.add(preferNoResponse)
            val payload = if (useMlr) {
                val hdr = MultiLinkCodec.decodeMlrHeader(bytes) ?: return
                assertEquals(effHandle, hdr.handle)
                if (bytes.size == 2) return // pure ACK from phone
                assertEquals("Out-of-order MLR seq from phone", watchExpectedRecvSeq, hdr.seqNum)
                watchExpectedRecvSeq = (watchExpectedRecvSeq + 1) and 0x3F
                bytes.copyOfRange(2, bytes.size)
            } else {
                assertEquals(effHandle, bytes[0].toInt() and 0xFF)
                bytes.copyOfRange(1, bytes.size)
            }
            for (raw in cobs.feed(payload)) {
                val frame = GfdiProtocol.decodeValidFrame(raw) ?: error("Invalid GFDI CRC from phone")
                handleGfdi(frame)
            }
        }

        private fun handleControl(bytes: ByteArray) {
            val type = bytes[1].toInt() and 0xFF
            val client = bytes.copyOfRange(2, 10)
            lastClientBytes = client
            when (type) {
                MultiLinkCodec.CTRL_CLOSE_ALL_REQ -> {
                    closeAllCount++
                    inbox.trySend(byteArrayOf(0, 6) + client + byteArrayOf(0, 0, 1))
                }
                MultiLinkCodec.CTRL_REGISTER_REQ -> {
                    val svc = bytes.copyOfRange(10, 12)
                    if (forceBusyShortUuid != null) {
                        val busy = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
                            .putShort(forceBusyShortUuid.toShort()).array()
                        inbox.trySend(byteArrayOf(0, 1) + client + svc + byteArrayOf(3) + busy)
                        return
                    }
                    val relByte: Byte = if (useMlr) 1 else 0
                    inbox.trySend(byteArrayOf(0, 1) + client + svc + byteArrayOf(0, rawHandle.toByte(), relByte, 1))
                    if (watchInitiatesHandshake) {
                        val devBody = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                            .putShort(0x96).putShort(3076).putInt(123456).putShort(1300)
                            .putShort(deviceMaxPacketSize.toShort()).array()
                        emitGfdi(GfdiProtocol.encodeFrame(GfdiProtocol.MSG_DEVICE_INFO, devBody, seq = 1))
                        emitGfdi(GfdiProtocol.encodeFrame(GfdiProtocol.MSG_AUTH_NEGOTIATION, ByteArray(0), seq = 2))
                    }
                }
                MultiLinkCodec.CTRL_CLOSE_HANDLE_REQ -> {
                    val h = bytes[12].toInt() and 0xFF
                    closedRawHandles.add(h)
                    inbox.trySend(byteArrayOf(0, 3) + client + bytes.copyOfRange(10, 12) + byteArrayOf(h.toByte(), 0))
                }
            }
        }

        private fun handleGfdi(frame: GfdiProtocol.Frame) {
            when (frame.messageType) {
                GfdiProtocol.MSG_DEVICE_INFO -> {
                    proactiveDeviceInfoReceived = true
                    val devBody = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                        .putShort(0x96).putShort(3076).putInt(123456).putShort(1300)
                        .putShort(deviceMaxPacketSize.toShort()).array()
                    emitGfdi(GfdiProtocol.encodeResponse(GfdiProtocol.MSG_DEVICE_INFO, 0, devBody, frame.sequence))
                }
                GfdiProtocol.MSG_CREATE_FILE -> {
                    assertEquals(GfdiProtocol.DATA_TYPE_FIT, frame.payload[4].toInt() and 0xFF)
                    assertEquals(GfdiProtocol.SUBTYPE_COURSE, frame.payload[5].toInt() and 0xFF)
                    val body = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
                        .put(0).putShort(0xFFFB.toShort()).put(0x80.toByte()).put(6).putShort(1).array()
                    emitGfdi(GfdiProtocol.encodeResponse(GfdiProtocol.MSG_CREATE_FILE, 0, body, frame.sequence))
                }
                GfdiProtocol.MSG_UPLOAD_REQUEST -> {
                    val fileSize = GfdiProtocol.le32(frame.payload, 2)
                    runningCrc = crcSeed
                    val body = ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN)
                        .put(0).putInt(0).putInt(fileSize).putShort(crcSeed.toShort()).array()
                    emitGfdi(GfdiProtocol.encodeResponse(GfdiProtocol.MSG_UPLOAD_REQUEST, 0, body, frame.sequence))
                }
                GfdiProtocol.MSG_FILE_TRANSFER_DATA -> {
                    val chunkCrc = GfdiProtocol.le16(frame.payload, 1)
                    val offset = GfdiProtocol.le32(frame.payload, 3)
                    val chunk = frame.payload.copyOfRange(7, frame.payload.size)
                    if (chunksSeen == evictAtChunkIndex) {
                        val evictFrame = if (evictControlType == MultiLinkCodec.CTRL_CLOSE_HANDLE_RESP) {
                            byteArrayOf(0, 3) + lastClientBytes + byteArrayOf(1, 0, rawHandle.toByte(), 0)
                        } else {
                            byteArrayOf(0, 4) + ByteArray(10) + byteArrayOf(rawHandle.toByte())
                        }
                        inbox.trySend(evictFrame)
                        return
                    }
                    if (chunksSeen == failChunkAtIndex) {
                        val errBody = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).put(2).putInt(offset).array()
                        emitGfdi(GfdiProtocol.encodeResponse(GfdiProtocol.MSG_FILE_TRANSFER_DATA, 0, errBody, frame.sequence))
                        return
                    }
                    chunksSeen++
                    maxChunkSeen = maxOf(maxChunkSeen, chunk.size)
                    assertEquals(receivedFileBytes.size(), offset)
                    runningCrc = FitCrc16.computeSeeded(runningCrc, chunk)
                    assertEquals("Chunk running CRC must be cumulative AFTER chunk", runningCrc, chunkCrc)
                    receivedFileBytes.write(chunk)
                    val body = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
                        .put(0).putInt(receivedFileBytes.size()).array()
                    emitGfdi(GfdiProtocol.encodeResponse(GfdiProtocol.MSG_FILE_TRANSFER_DATA, 0, body, frame.sequence))
                }
                GfdiProtocol.MSG_SYSTEM_EVENT -> {
                    val eventCode = frame.payload.getOrElse(0) { -1 }.toInt() and 0xFF
                    systemEventsReceived.add(eventCode)
                    emitGfdi(GfdiProtocol.encodeResponse(GfdiProtocol.MSG_SYSTEM_EVENT, 0, ByteArray(0), frame.sequence))
                    if (eventCode == GfdiProtocol.EVENT_SYNC_COMPLETE) {
                        // Simulate watch streaming a post-sync 5043 Protobuf frame during settle window
                        emitGfdi(GfdiProtocol.encodeFrame(GfdiProtocol.MSG_PROTOBUF_REQ, byteArrayOf(1, 2, 3), seq = 9))
                    }
                }
                GfdiProtocol.MSG_RESPONSE -> {
                    val resp = GfdiProtocol.decodeResponse(frame)
                    if (resp?.originalType == GfdiProtocol.MSG_PROTOBUF_REQ) postSyncFramesAnswered++
                }
            }
        }

        private fun emitGfdi(gfdiFrame: ByteArray) {
            val encoded = CobsCodec.encode(gfdiFrame)
            val maxPayload = MultiLinkCodec.maxBlePayloadForMtu(negotiatedMtu)
            val pkts = if (useMlr) {
                val (frags, next) = MultiLinkCodec.fragmentMlr(effHandle, watchMlrSendSeq, watchExpectedRecvSeq, encoded, maxPayload)
                watchMlrSendSeq = next
                frags
            } else {
                MultiLinkCodec.fragmentMl(effHandle, encoded, maxPayload)
            }
            for (p in pkts) inbox.trySend(p)
        }
    }
}
