package com.offlinebrouter.ble

import com.offlinebrouter.fit.FitCrc16
import kotlinx.coroutines.CancellationException

/**
 * Pure-JVM state machine orchestrating Garmin ML/MLR handshake and GFDI FIT course upload.
 * Supports bidirectional DEVICE_INFORMATION (5024), MLR fallback, and CLOSE_HANDLE teardown.
 */
class GarminUploadSession(
    transport: Transport,
    private val onState: (UploadState) -> Unit,
    val trace: BlePacketTrace = BlePacketTrace(),
    private val config: Config = Config(),
) {
    interface Transport {
        val negotiatedMtu: Int
        suspend fun writePacket(bytes: ByteArray, preferNoResponse: Boolean = false)
        suspend fun awaitNotification(timeoutMs: Long): ByteArray?
        fun pollNotification(): ByteArray? = null
    }

    data class Config(
        val clientUuid: Long = MultiLinkCodec.generateClientUuid(),
        val sendCloseAllBeforeRegister: Boolean = false,
        val closeAllWaitMs: Long = 800L,
        val registerTimeoutMs: Long = 1_500L,
        val handshakeIdleWaitMs: Long = 1_500L,
        val responseTimeoutMs: Long = 6_000L,
        val finalizeWaitMs: Long = 2_500L,
        val postSyncSettleMs: Long = 900L,
        val fileId: Long = System.currentTimeMillis(),
        val nowUnixSec: () -> Long = { System.currentTimeMillis() / 1000L },
        val clockMs: () -> Long = { System.currentTimeMillis() },
    )

    sealed class UploadState {
        data object Connecting : UploadState()
        data object RequestingMtu : UploadState()
        data object HandshakingML : UploadState()
        data object RegisteringGfdi : UploadState()
        data object CreatingFile : UploadState()
        data object RequestingUpload : UploadState()
        data class Transferring(val sentBytes: Int, val totalBytes: Int) : UploadState()
        data object Finalizing : UploadState()
        data object Success : UploadState()
        data class Failed(val reason: String) : UploadState()
    }

    class ChannelProbeException(
        message: String,
        val occupiedShortId: Int? = null,
    ) : Exception(message)

    private val channel = MultiLinkChannel(transport, trace, config.clientUuid, config.clockMs)
    private var deviceMaxPacketSize: Int? = null
    private var deviceInfoReceived: Boolean = false
    private var gfdiSeq: Int = 0

    suspend fun uploadCourse(fitBytes: ByteArray): Result<Unit> {
        require(fitBytes.isNotEmpty()) { "FIT course payload is empty" }
        try {
            if (config.sendCloseAllBeforeRegister) {
                onState(UploadState.HandshakingML)
                channel.closeAll(config.closeAllWaitMs)
            }

            onState(UploadState.RegisteringGfdi)
            channel.registerGfdi(config.registerTimeoutMs)
            performGfdiHandshake()
            sendSyncReady()

            onState(UploadState.CreatingFile)
            val fileIndex = createCourseFile(fitBytes.size)

            onState(UploadState.RequestingUpload)
            val uploadInfo = requestUpload(fileIndex, fitBytes.size)

            streamFileChunks(fitBytes, uploadInfo.dataOffset, uploadInfo.crcSeed)

            onState(UploadState.Finalizing)
            finalizeSyncSession()

            onState(UploadState.Success)
            trace.logEvent("Upload completed (${fitBytes.size} B)")
            return Result.success(Unit)
        } catch (probe: ChannelProbeException) {
            throw probe
        } catch (ce: CancellationException) { throw ce
        } catch (t: Throwable) {
            val reason = t.message?.ifBlank { null } ?: t.javaClass.simpleName
            trace.logEvent("FAILED: $reason")
            onState(UploadState.Failed(reason))
            return Result.failure(t)
        } finally {
            channel.closeHandleSafely()
        }
    }

    private suspend fun sendSyncReady() {
        channel.sendGfdi(GfdiProtocol.buildSyncReady(nextSeq()))
        val resp = awaitGfdiResponse(GfdiProtocol.MSG_SYSTEM_EVENT, config.finalizeWaitMs)
        trace.logEvent("SYNC_READY (5030/08) -> status=${resp?.status ?: -1}")
    }

    private suspend fun finalizeSyncSession() {
        channel.sendGfdi(GfdiProtocol.buildSyncComplete(nextSeq()))
        val resp = awaitGfdiResponse(GfdiProtocol.MSG_SYSTEM_EVENT, config.finalizeWaitMs)
        trace.logEvent("SYNC_COMPLETE (5030/00) -> status=${resp?.status ?: -1}")
        // Keep GFDI open briefly after SYNC_COMPLETE ACK so the watch finishes NewFiles ingestion
        val settleUntil = config.clockMs() + config.postSyncSettleMs
        while (config.clockMs() < settleUntil) {
            val rem = (settleUntil - config.clockMs()).coerceAtLeast(1L)
            val frame = channel.readNextGfdiFrame(minOf(rem, 300L)) ?: continue
            if (frame.messageType != GfdiProtocol.MSG_RESPONSE) handleWatchInitiatedFrame(frame)
        }
    }

    private suspend fun performGfdiHandshake() {
        val waitUntil = config.clockMs() + config.handshakeIdleWaitMs
        while (config.clockMs() < waitUntil) {
            val frame = channel.readNextGfdiFrame(minOf(waitUntil - config.clockMs(), 400L).coerceAtLeast(1L)) ?: break
            handleWatchInitiatedFrame(frame)
        }
        if (deviceInfoReceived) return
        trace.logEvent("Watch silent; sending proactive DEVICE_INFORMATION (5024)")
        channel.sendGfdi(GfdiHandshake.buildDeviceInfoRequest(seq = nextSeq()))
        val probeUntil = config.clockMs() + config.handshakeIdleWaitMs
        while (config.clockMs() < probeUntil) {
            val frame = channel.readNextGfdiFrame(minOf(probeUntil - config.clockMs(), 400L).coerceAtLeast(1L)) ?: break
            if (frame.messageType == GfdiProtocol.MSG_RESPONSE) {
                val resp = GfdiProtocol.decodeResponse(frame)
                if (resp?.originalType == GfdiProtocol.MSG_DEVICE_INFO) {
                    val info = GfdiHandshake.parseDeviceInfo(resp.data)
                    deviceMaxPacketSize = info.maxPacketSize ?: deviceMaxPacketSize
                    deviceInfoReceived = true
                    trace.logEvent("Proactive 5024 reply proto=0x%X maxPkt=${info.maxPacketSize}".format(info.protocolVersion))
                    break
                }
            } else {
                handleWatchInitiatedFrame(frame)
            }
        }
    }

    private suspend fun createCourseFile(fileSize: Int): Int {
        channel.sendGfdi(GfdiProtocol.buildCreateFile(fileSize, fileId = config.fileId, seq = nextSeq()))
        val resp = awaitGfdiResponse(GfdiProtocol.MSG_CREATE_FILE, config.responseTimeoutMs)
            ?: throw IllegalStateException("Timeout waiting for CREATE_FILE response")
        val parsed = GfdiProtocol.parseCreateFileResponse(resp)
        if (!parsed.ok) throw IllegalStateException(parsed.message)
        trace.logEvent("CREATE_FILE -> ${parsed.message}")
        return parsed.fileIndex
    }

    private suspend fun requestUpload(fileIndex: Int, fileSize: Int): GfdiProtocol.UploadRequestResult {
        channel.sendGfdi(GfdiProtocol.buildUploadRequest(fileIndex, fileSize, offset = 0, crcSeed = 0, seq = nextSeq()))
        val resp = awaitGfdiResponse(GfdiProtocol.MSG_UPLOAD_REQUEST, config.responseTimeoutMs)
            ?: throw IllegalStateException("Timeout waiting for UPLOAD_REQUEST response")
        val parsed = GfdiProtocol.parseUploadRequestResponse(resp)
        if (!parsed.ok) throw IllegalStateException(parsed.message)
        trace.logEvent("UPLOAD_REQUEST -> ${parsed.message}")
        return parsed
    }

    private suspend fun streamFileChunks(fitBytes: ByteArray, startOffset: Int, crcSeed: Int) {
        val chunkSize = GfdiHandshake.computeChunkSize(deviceMaxPacketSize)
        var offset = startOffset.coerceIn(0, fitBytes.size)
        var runningCrc = FitCrc16.computeSeeded(crcSeed, fitBytes, 0, offset)
        onState(UploadState.Transferring(offset, fitBytes.size))
        while (offset < fitBytes.size) {
            val end = minOf(offset + chunkSize, fitBytes.size)
            val chunk = fitBytes.copyOfRange(offset, end)
            val crcAfterChunk = FitCrc16.computeSeeded(runningCrc, chunk)
            channel.sendGfdi(
                GfdiProtocol.buildTransferData(offset, crcAfterChunk, chunk, seq = nextSeq()),
                preferNoResponse = true,
            )

            val resp = awaitGfdiResponse(GfdiProtocol.MSG_FILE_TRANSFER_DATA, config.responseTimeoutMs)
                ?: throw IllegalStateException("Timeout waiting for chunk ACK at offset $offset")
            val ack = GfdiProtocol.parseTransferDataResponse(resp)
            if (!ack.ok) throw IllegalStateException(ack.message)

            runningCrc = if (ack.nextOffset == end) crcAfterChunk
            else FitCrc16.computeSeeded(crcSeed, fitBytes, 0, ack.nextOffset.coerceIn(0, fitBytes.size))
            offset = ack.nextOffset.coerceAtLeast(offset + 1)
            onState(UploadState.Transferring(offset.coerceAtMost(fitBytes.size), fitBytes.size))
        }
    }

    private suspend fun awaitGfdiResponse(expectedOrigType: Int, timeoutMs: Long): GfdiProtocol.Response? {
        val deadline = config.clockMs() + timeoutMs
        while (config.clockMs() < deadline) {
            val frame = channel.readNextGfdiFrame((deadline - config.clockMs()).coerceAtLeast(1L)) ?: return null
            if (frame.messageType == GfdiProtocol.MSG_RESPONSE) {
                val resp = GfdiProtocol.decodeResponse(frame)
                if (resp != null && resp.originalType == expectedOrigType) return resp
            } else {
                handleWatchInitiatedFrame(frame)
            }
        }
        return null
    }

    private suspend fun handleWatchInitiatedFrame(frame: GfdiProtocol.Frame) {
        val (devInfo, reply) = GfdiHandshake.replyForWatchFrame(frame, config.nowUnixSec())
        if (devInfo != null) {
            deviceMaxPacketSize = devInfo.maxPacketSize ?: deviceMaxPacketSize
            deviceInfoReceived = true
            trace.logEvent("RX DEVICE_INFO proto=0x%X maxPkt=${devInfo.maxPacketSize}".format(devInfo.protocolVersion))
        }
        if (reply != null) channel.sendGfdi(reply)
    }

    private fun nextSeq(): Int = (gfdiSeq++ and 0x1F)

    companion object {
        /**
         * Probes candidate Multi-Link channel transports in order, advancing on busy/silent pairs
         * and invoking [onPairFallback] before moving to the next channel.
         */
        suspend fun uploadAcrossTransports(
            transports: List<Transport>,
            fitBytes: ByteArray,
            onState: (UploadState) -> Unit,
            trace: BlePacketTrace = BlePacketTrace(),
            config: Config = Config(),
            onPairActivate: suspend (index: Int) -> Unit = {},
            onPairFallback: suspend (index: Int, cause: ChannelProbeException) -> Unit = { _, _ -> },
        ): Result<Unit> {
            var lastProbe: ChannelProbeException? = null
            for (index in transports.indices) {
                onPairActivate(index)
                val session = GarminUploadSession(transports[index], onState, trace, config)
                try {
                    return session.uploadCourse(fitBytes)
                } catch (probe: ChannelProbeException) {
                    lastProbe = probe
                    onPairFallback(index, probe)
                }
            }
            val msg = "All ${transports.size} Garmin BLE channels unresponsive/busy (${lastProbe?.message}). Pause Garmin Connect and retry."
            trace.logEvent(msg)
            onState(UploadState.Failed(msg))
            return Result.failure(IllegalStateException(msg))
        }
    }
}
