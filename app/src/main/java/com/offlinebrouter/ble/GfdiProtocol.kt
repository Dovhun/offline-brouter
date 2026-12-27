package com.offlinebrouter.ble

import com.offlinebrouter.fit.FitCrc16
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-JVM Garmin GFDI binary framing and FIT file upload RPC codec
 * (CREATE_FILE 5005, UPLOAD_REQUEST 5003, FILE_TRANSFER_DATA 5004, SYSTEM_EVENT 5030, RESPONSE 5000).
 */
object GfdiProtocol {

    const val MSG_RESPONSE = 5000
    const val MSG_DOWNLOAD_REQUEST = 5002
    const val MSG_UPLOAD_REQUEST = 5003
    const val MSG_FILE_TRANSFER_DATA = 5004
    const val MSG_CREATE_FILE = 5005
    const val MSG_DEVICE_INFO = 5024
    const val MSG_SYSTEM_EVENT = 5030
    const val MSG_NOTIFICATION_SUB = 5036
    const val MSG_PROTOBUF_REQ = 5043
    const val MSG_CONFIGURATION = 5050
    const val MSG_CURRENT_TIME_REQ = 5052
    const val MSG_AUTH_NEGOTIATION = 5101

    const val STATUS_ACK = 0
    const val STATUS_NAK = 1
    const val STATUS_UNSUPPORTED = 2
    const val STATUS_COBS_ERROR = 3
    const val STATUS_CRC_ERROR = 4
    const val STATUS_LENGTH_ERROR = 5

    const val DATA_TYPE_FIT = 0x80
    const val SUBTYPE_WORKOUT = 5
    const val SUBTYPE_COURSE = 6
    const val DEFAULT_CHUNK_SIZE = 340

    // Verified Garmin SYSTEM_EVENT (5030) ordinals (2-byte payload: [eventType:u8, value:u8=0])
    const val EVENT_SYNC_COMPLETE = 0
    const val EVENT_SYNC_FAIL = 1
    const val EVENT_HOST_FOREGROUND = 6
    const val EVENT_SYNC_READY = 8
    const val EVENT_NEW_DOWNLOAD_AVAILABLE = 9
    const val EVENT_TIME_UPDATED = 16

    data class Frame(val messageType: Int, val sequence: Int?, val payload: ByteArray, val crcValid: Boolean)
    data class Response(val originalType: Int, val status: Int, val data: ByteArray, val sequence: Int?)
    data class CreateFileResult(val ok: Boolean, val status: Int, val fileIndex: Int, val message: String)
    data class UploadRequestResult(
        val ok: Boolean, val status: Int, val dataOffset: Int, val maxFileSize: Int, val crcSeed: Int, val message: String,
    )
    data class TransferDataResult(val ok: Boolean, val status: Int, val nextOffset: Int, val message: String)

    fun statusName(code: Int): String = when (code) {
        STATUS_ACK -> "ACK"
        STATUS_NAK -> "NAK"
        STATUS_UNSUPPORTED -> "UNKNOWN_OR_NOT_SUPPORTED"
        STATUS_COBS_ERROR -> "COBS_DECODER_ERROR"
        STATUS_CRC_ERROR -> "CRC_ERROR"
        STATUS_LENGTH_ERROR -> "LENGTH_ERROR"
        else -> "STATUS_$code"
    }

    fun encodeFrame(messageType: Int, payload: ByteArray = ByteArray(0), seq: Int? = null): ByteArray {
        val totalLen = 6 + payload.size
        val typeWord = if (seq != null && messageType in 5000..5255) {
            ((0x80 or (seq and 0x1F)) shl 8) or ((messageType - 5000) and 0xFF)
        } else {
            messageType and 0xFFFF
        }
        val out = ByteArray(totalLen)
        putLe16(out, 0, totalLen)
        putLe16(out, 2, typeWord)
        if (payload.isNotEmpty()) System.arraycopy(payload, 0, out, 4, payload.size)
        putLe16(out, totalLen - 2, FitCrc16.compute(out, 0, totalLen - 2))
        return out
    }

    fun encodeResponse(
        originalType: Int,
        status: Int,
        body: ByteArray = ByteArray(0),
        seq: Int? = null,
    ): ByteArray {
        val payload = ByteArray(3 + body.size)
        putLe16(payload, 0, originalType)
        payload[2] = (status and 0xFF).toByte()
        if (body.isNotEmpty()) System.arraycopy(body, 0, payload, 3, body.size)
        return encodeFrame(MSG_RESPONSE, payload, seq)
    }

    fun decodeFrame(raw: ByteArray): Frame? {
        if (raw.size < 6 || le16(raw, 0) != raw.size) return null
        val rawType = le16(raw, 2)
        val hasSeq = (rawType and 0x8000) != 0
        val msgType = if (hasSeq) 5000 + (rawType and 0xFF) else rawType
        val seq = if (hasSeq) (rawType ushr 8) and 0x1F else null
        val crcOk = le16(raw, raw.size - 2) == FitCrc16.compute(raw, 0, raw.size - 2)
        return Frame(msgType, seq, raw.copyOfRange(4, raw.size - 2), crcValid = crcOk)
    }

    fun decodeValidFrame(raw: ByteArray): Frame? = decodeFrame(raw)?.takeIf { it.crcValid }

    fun decodeResponse(frame: Frame): Response? {
        if (frame.messageType != MSG_RESPONSE || frame.payload.size < 3) return null
        return Response(
            originalType = le16(frame.payload, 0),
            status = frame.payload[2].toInt() and 0xFF,
            data = frame.payload.copyOfRange(3, frame.payload.size),
            sequence = frame.sequence,
        )
    }

    fun buildCreateFile(
        fileSize: Int,
        dataType: Int = DATA_TYPE_FIT,
        subType: Int = SUBTYPE_COURSE,
        fileId: Long = 1L,
        seq: Int? = null,
    ): ByteArray {
        val payload = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(fileSize).put(dataType.toByte()).put(subType.toByte())
            .putShort(0).put(0).put(0).putShort(0xFFFF.toShort()).putShort(0)
            .putLong(fileId).array()
        return encodeFrame(MSG_CREATE_FILE, payload, seq)
    }

    fun parseCreateFileResponse(resp: Response): CreateFileResult {
        if (resp.status != STATUS_ACK) {
            return CreateFileResult(false, resp.status, 0, "CREATE_FILE rejected (${statusName(resp.status)})")
        }
        if (resp.data.size < 3) {
            return CreateFileResult(false, -1, 0, "CREATE_FILE response truncated (${resp.data.size} B)")
        }
        val st = resp.data[0].toInt() and 0xFF
        val fileIndex = le16(resp.data, 1)
        val ok = st == 0
        return CreateFileResult(ok, st, fileIndex, if (ok) "OK (fileIndex=$fileIndex)" else "Refused course (code=$st)")
    }

    fun buildUploadRequest(
        fileIndex: Int,
        fileSize: Int,
        offset: Int = 0,
        crcSeed: Int = 0,
        seq: Int? = null,
    ): ByteArray {
        val payload = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(fileIndex.toShort()).putInt(fileSize).putInt(offset).putShort(crcSeed.toShort()).array()
        return encodeFrame(MSG_UPLOAD_REQUEST, payload, seq)
    }

    fun parseUploadRequestResponse(resp: Response): UploadRequestResult {
        if (resp.status != STATUS_ACK) {
            return UploadRequestResult(false, resp.status, 0, 0, 0, "UPLOAD_REQUEST rejected (${statusName(resp.status)})")
        }
        if (resp.data.size < 11) {
            return UploadRequestResult(false, -1, 0, 0, 0, "UPLOAD_REQUEST response truncated (${resp.data.size} B)")
        }
        val st = resp.data[0].toInt() and 0xFF
        val off = le32(resp.data, 1)
        val max = le32(resp.data, 5)
        val seed = le16(resp.data, 9)
        val ok = st == 0
        val msg = if (ok) "OK (offset=$off max=$max seed=0x%04X)".format(seed) else "Refused upload (code=$st)"
        return UploadRequestResult(ok, st, off, max, seed, msg)
    }

    /**
     * Builds FILE_TRANSFER_DATA (5004).
     * Garmin expects [runningCrcAfterChunk] to be the cumulative FIT CRC-16 seeded from
     * UPLOAD_REQUEST's crcSeed and updated THROUGH offset + chunk.size (inclusive of this chunk).
     */
    fun buildTransferData(
        offset: Int,
        runningCrcAfterChunk: Int,
        chunk: ByteArray,
        flags: Int = 0,
        seq: Int? = null,
    ): ByteArray {
        val payload = ByteArray(7 + chunk.size)
        payload[0] = (flags and 0xFF).toByte()
        putLe16(payload, 1, runningCrcAfterChunk)
        putLe32(payload, 3, offset)
        System.arraycopy(chunk, 0, payload, 7, chunk.size)
        return encodeFrame(MSG_FILE_TRANSFER_DATA, payload, seq)
    }

    fun parseTransferDataResponse(resp: Response): TransferDataResult {
        if (resp.status != STATUS_ACK) {
            return TransferDataResult(false, resp.status, 0, "Chunk rejected (${statusName(resp.status)})")
        }
        if (resp.data.size < 5) {
            return TransferDataResult(false, -1, 0, "Transfer ACK truncated (${resp.data.size} B)")
        }
        val st = resp.data[0].toInt() and 0xFF
        val nextOffset = le32(resp.data, 1)
        val ok = st == 0
        return TransferDataResult(ok, st, nextOffset, if (ok) "OK (nextOffset=$nextOffset)" else "Aborted (code=$st)")
    }

    fun buildSystemEvent(eventType: Int, value: Int = 0, seq: Int? = null): ByteArray =
        encodeFrame(MSG_SYSTEM_EVENT, byteArrayOf((eventType and 0xFF).toByte(), (value and 0xFF).toByte()), seq)

    fun buildSyncReady(seq: Int? = null): ByteArray = buildSystemEvent(EVENT_SYNC_READY, 0, seq)

    fun buildSyncComplete(seq: Int? = null): ByteArray = buildSystemEvent(EVENT_SYNC_COMPLETE, 0, seq)

    fun le16(b: ByteArray, off: Int): Int = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

    fun putLe16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    fun putLe32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
        b[off + 2] = ((v ushr 16) and 0xFF).toByte()
        b[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }
}
