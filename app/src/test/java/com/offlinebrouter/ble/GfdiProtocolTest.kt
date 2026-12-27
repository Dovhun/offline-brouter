package com.offlinebrouter.ble

import com.offlinebrouter.fit.FitCrc16
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GfdiProtocolTest {

    @Test
    fun `encodeFrame and decodeFrame match real Garmin Forerunner 245 GFDI wire vectors`() {
        val req5008 = GfdiProtocol.encodeFrame(5008, hex("28 01 10"), seq = 0x18)
        assertArrayEquals(hex("0900 0898 2801 10 d7f5"), req5008)

        val decReq = GfdiProtocol.decodeValidFrame(req5008)
        assertNotNull(decReq)
        assertEquals(5008, decReq!!.messageType)
        assertEquals(0x18, decReq.sequence)
        assertArrayEquals(hex("280110"), decReq.payload)

        val rsp1 = GfdiProtocol.decodeValidFrame(hex("0d00 0096 9013 00 00c50010 31b1"))!!
        assertEquals(GfdiProtocol.MSG_RESPONSE, rsp1.messageType)
        assertEquals(0x16, rsp1.sequence)
        val parsed1 = GfdiProtocol.decodeResponse(rsp1)!!
        assertEquals(5008, parsed1.originalType)
        assertEquals(GfdiProtocol.STATUS_ACK, parsed1.status)
        assertArrayEquals(hex("00c50010"), parsed1.data)

        val rsp2 = GfdiProtocol.encodeResponse(5008, GfdiProtocol.STATUS_ACK, hex("00270110"), seq = 0x18)
        assertArrayEquals(hex("0d00 0098 9013 00 00270110 119b"), rsp2)
    }

    @Test
    fun `corrupted CRC is rejected by decodeFrame and decodeValidFrame`() {
        val frame = GfdiProtocol.buildCreateFile(fileSize = 1024, fileId = 42L, seq = 1)
        frame[frame.size - 1] = (frame[frame.size - 1].toInt() xor 0xFF).toByte()

        val raw = GfdiProtocol.decodeFrame(frame)
        assertNotNull(raw)
        assertFalse(raw!!.crcValid)
        assertNull(GfdiProtocol.decodeValidFrame(frame))
    }

    @Test
    fun `CREATE_FILE, UPLOAD_REQUEST, FILE_TRANSFER_DATA, and RESPONSE codecs match wire layout`() {
        val createFrame = GfdiProtocol.buildCreateFile(fileSize = 4096, fileId = 0x1122334455667788L, seq = 2)
        val cf = GfdiProtocol.decodeValidFrame(createFrame)!!
        assertEquals(GfdiProtocol.MSG_CREATE_FILE, cf.messageType)
        assertEquals(22, cf.payload.size)
        assertEquals(4096, GfdiProtocol.le32(cf.payload, 0))
        assertEquals(GfdiProtocol.DATA_TYPE_FIT, cf.payload[4].toInt() and 0xFF)
        assertEquals(GfdiProtocol.SUBTYPE_COURSE, cf.payload[5].toInt() and 0xFF)
        assertEquals(0xFFFF, GfdiProtocol.le16(cf.payload, 10))

        val cfResp = GfdiProtocol.decodeResponse(
            GfdiProtocol.decodeValidFrame(
                GfdiProtocol.encodeResponse(GfdiProtocol.MSG_CREATE_FILE, 0, hex("00 FBFF 80 06 0100"), seq = 2),
            )!!,
        )!!
        val cfParsed = GfdiProtocol.parseCreateFileResponse(cfResp)
        assertTrue(cfParsed.ok)
        assertEquals(0xFFFB, cfParsed.fileIndex)

        val upFrame = GfdiProtocol.buildUploadRequest(fileIndex = 0xFFFB, fileSize = 4096, offset = 0, crcSeed = 0, seq = 3)
        val up = GfdiProtocol.decodeValidFrame(upFrame)!!
        assertEquals(GfdiProtocol.MSG_UPLOAD_REQUEST, up.messageType)
        assertEquals(12, up.payload.size)
        assertEquals(0xFFFB, GfdiProtocol.le16(up.payload, 0))
        assertEquals(4096, GfdiProtocol.le32(up.payload, 2))
        assertEquals(0, GfdiProtocol.le32(up.payload, 6))

        val upResp = GfdiProtocol.parseUploadRequestResponse(
            GfdiProtocol.decodeResponse(
                GfdiProtocol.decodeValidFrame(
                    GfdiProtocol.encodeResponse(GfdiProtocol.MSG_UPLOAD_REQUEST, 0, hex("00 00000000 00100000 3412"), seq = 3),
                )!!,
            )!!,
        )
        assertTrue(upResp.ok)
        assertEquals(0, upResp.dataOffset)
        assertEquals(4096, upResp.maxFileSize)
        assertEquals(0x1234, upResp.crcSeed)

        // Verify FILE_TRANSFER_DATA carries cumulative running FIT CRC-16 updated THROUGH offset + chunk.size
        val fullFile = ByteArray(100) { (it * 7 + 3).toByte() }
        val chunk1 = fullFile.copyOfRange(0, 40)
        val chunk2 = fullFile.copyOfRange(40, 100)
        val crcAfter1 = FitCrc16.computeSeeded(upResp.crcSeed, chunk1)
        val crcAfter2 = FitCrc16.computeSeeded(crcAfter1, chunk2)
        assertEquals(FitCrc16.computeSeeded(upResp.crcSeed, fullFile), crcAfter2)

        val td2 = GfdiProtocol.decodeValidFrame(
            GfdiProtocol.buildTransferData(offset = 40, runningCrcAfterChunk = crcAfter2, chunk = chunk2, seq = 5),
        )!!
        assertEquals(GfdiProtocol.MSG_FILE_TRANSFER_DATA, td2.messageType)
        assertEquals(0, td2.payload[0].toInt() and 0xFF)
        assertEquals(crcAfter2, GfdiProtocol.le16(td2.payload, 1))
        assertEquals(40, GfdiProtocol.le32(td2.payload, 3))
        assertArrayEquals(chunk2, td2.payload.copyOfRange(7, td2.payload.size))

        val errAck = GfdiProtocol.parseTransferDataResponse(
            GfdiProtocol.decodeResponse(
                GfdiProtocol.decodeValidFrame(
                    GfdiProtocol.encodeResponse(GfdiProtocol.MSG_FILE_TRANSFER_DATA, GfdiProtocol.STATUS_CRC_ERROR, seq = 5),
                )!!,
            )!!,
        )
        assertFalse(errAck.ok)
        assertTrue(errAck.message.contains("CRC_ERROR"))
    }

    @Test
    fun `SYSTEM_EVENT 5030 encodes verified 2-byte payloads for SYNC_READY and SYNC_COMPLETE`() {
        val ready = GfdiProtocol.decodeValidFrame(GfdiProtocol.buildSyncReady(seq = 4))!!
        assertEquals(GfdiProtocol.MSG_SYSTEM_EVENT, ready.messageType)
        assertEquals(4, ready.sequence)
        assertArrayEquals(byteArrayOf(8, 0), ready.payload)

        val complete = GfdiProtocol.decodeValidFrame(GfdiProtocol.buildSyncComplete(seq = 5))!!
        assertEquals(GfdiProtocol.MSG_SYSTEM_EVENT, complete.messageType)
        assertEquals(5, complete.sequence)
        assertArrayEquals(byteArrayOf(0, 0), complete.payload)
    }

    @Test
    fun `handshake DeviceInfo parses maxPacketSize and caps chunk size cleanly`() {
        val devPayload = hex("9600 040c efbeadde 1405 c800") // proto=0x96, maxPacketSize=200 (0x00c8)
        val info = GfdiHandshake.parseDeviceInfo(devPayload)
        assertEquals(0x96, info.protocolVersion)
        assertEquals(200, info.maxPacketSize)
        assertEquals(187, GfdiHandshake.computeChunkSize(info.maxPacketSize))
        assertEquals(GfdiProtocol.DEFAULT_CHUNK_SIZE, GfdiHandshake.computeChunkSize(512))
    }

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        return ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}
