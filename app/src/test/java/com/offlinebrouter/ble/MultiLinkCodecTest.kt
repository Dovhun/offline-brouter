package com.offlinebrouter.ble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiLinkCodecTest {

    @Test
    fun `channel 0 closeAll, register, and closeHandle match verified wire byte layouts`() {
        val closeAll = MultiLinkCodec.encodeCloseAll(clientUuid = 1L)
        assertArrayEquals(hex("0005 0100000000000000 0000"), closeAll)

        val regMl = MultiLinkCodec.encodeRegisterService(MultiLinkCodec.SERVICE_GFDI, reliable = false, clientUuid = 1L)
        assertArrayEquals(hex("0000 0100000000000000 0100 00"), regMl)

        val regMlr = MultiLinkCodec.encodeRegisterService(MultiLinkCodec.SERVICE_GFDI, reliable = true, clientUuid = 1L)
        assertArrayEquals(hex("0000 0100000000000000 0100 02"), regMlr)

        val closeHandle = MultiLinkCodec.encodeCloseHandle(MultiLinkCodec.SERVICE_GFDI, rawHandle = 0x86, clientUuid = 1L)
        assertArrayEquals(hex("0002 0100000000000000 0100 86"), closeHandle)

        val randA = MultiLinkCodec.generateClientUuid()
        val randB = MultiLinkCodec.generateClientUuid()
        assertTrue(randA != 0L && randA != MultiLinkCodec.DEFAULT_CLIENT_UUID)
        assertTrue(randB != 0L && randB != MultiLinkCodec.DEFAULT_CLIENT_UUID && randA != randB)

        // Verify secondary pairs 2811..2814 precede primary 2810/2820
        assertEquals(
            listOf(0x2811, 0x2812, 0x2813, 0x2814, 0x2810),
            MultiLinkCodec.PREFERRED_CHANNEL_PAIRS.map { it.rxShortId },
        )
    }

    @Test
    fun `decodeControlMessage parses ML, MLR, ALREADY_IN_USE, and CloseHandle responses`() {
        val mlResp = MultiLinkCodec.decodeControlMessage(hex("0001 0100000000000000 0100 00 2e 00 01"))
            as MultiLinkCodec.ControlResponse.Register
        assertEquals(MultiLinkCodec.REG_STATUS_SUCCESS, mlResp.status)
        assertEquals(MultiLinkCodec.SERVICE_GFDI, mlResp.serviceId)
        assertFalse(mlResp.reliable)
        assertEquals(0x2E, mlResp.rawHandle)
        assertEquals(0x2E, mlResp.effectiveHandle)

        val mlrResp = MultiLinkCodec.decodeControlMessage(hex("0001 0100000000000000 0100 00 86 01 00"))
            as MultiLinkCodec.ControlResponse.Register
        assertTrue(mlrResp.reliable)
        assertEquals(0x86, mlrResp.rawHandle)
        assertEquals(6, mlrResp.effectiveHandle)

        val busyResp = MultiLinkCodec.decodeControlMessage(hex("0001 0100000000000000 0100 03 10 28"))
            as MultiLinkCodec.ControlResponse.Register
        assertEquals(MultiLinkCodec.REG_STATUS_ALREADY_IN_USE, busyResp.status)
        assertEquals(0x2810, busyResp.occupiedCharShortId)

        val closeResp = MultiLinkCodec.decodeControlMessage(hex("0003 0100000000000000 0100 86 00"))
            as MultiLinkCodec.ControlResponse.CloseHandle
        assertEquals(0x86, closeResp.handle)
        assertEquals(0, closeResp.status)
    }

    @Test
    fun `ML and MLR fragmentation and reassembly work across 20-byte and 185-byte MTU limits`() {
        val payload = ByteArray(410) { i -> ((i * 37) and 0xFF).toByte() }
        val cobs = CobsCodec.encode(payload)

        // 20-byte MTU payload (default BLE MTU 23)
        val ml20 = MultiLinkCodec.fragmentMl(handle = 0x32, payload = cobs, maxBlePayload = MultiLinkCodec.maxBlePayloadForMtu(23))
        assertTrue(ml20.size > 20)
        assertTrue(ml20.all { it.size <= 20 && (it[0].toInt() and 0xFF) == 0x32 })
        val dec20 = CobsCodec.StreamDecoder()
        val out20 = ml20.flatMap { dec20.feed(it, 1, it.size - 1) }
        assertEquals(1, out20.size)
        assertArrayEquals(payload, out20[0])

        // 185-byte MTU payload (MTU 188) over MLR with sequence wrap-around from 0x3E
        val (mlr185, nextSeq) = MultiLinkCodec.fragmentMlr(
            handle = 5, startSeq = 0x3E, ackReqNum = 0x15, payload = cobs,
            maxBlePayload = MultiLinkCodec.maxBlePayloadForMtu(188),
        )
        assertEquals(3, mlr185.size)
        assertEquals(1, nextSeq) // 0x3E, 0x3F, 0x00 -> next 0x01
        val dec185 = CobsCodec.StreamDecoder()
        val expectedSeqs = listOf(0x3E, 0x3F, 0x00)
        val out185 = ArrayList<ByteArray>()
        for ((idx, pkt) in mlr185.withIndex()) {
            assertTrue(pkt.size <= 185)
            val hdr = MultiLinkCodec.decodeMlrHeader(pkt)
            assertNotNull(hdr)
            assertEquals(5, hdr!!.handle)
            assertEquals(0x15, hdr.reqNum)
            assertEquals(expectedSeqs[idx], hdr.seqNum)
            out185.addAll(dec185.feed(pkt, 2, pkt.size - 2))
        }
        assertEquals(1, out185.size)
        assertArrayEquals(payload, out185[0])
    }

    @Test
    fun `COBS handles interior zeros, trailing zeros, runs over 254 bytes, and malformed input`() {
        val samples = listOf(
            byteArrayOf(0),
            byteArrayOf(0, 0, 1, 0, 2, 0),
            ByteArray(300) { i -> ((i % 253) + 1).toByte() }, // no zeros -> forces 0xFF block
            ByteArray(260) { i -> if (i == 259) 0 else ((i % 200) + 1).toByte() },
        )
        for (sample in samples) {
            val enc = CobsCodec.encode(sample)
            assertEquals(0x00.toByte(), enc.first())
            assertEquals(0x00.toByte(), enc.last())
            assertTrue("No interior 0x00 allowed", enc.copyOfRange(1, enc.size - 1).none { it == 0x00.toByte() })
            assertArrayEquals(sample, CobsCodec.decode(enc))
        }
        assertNull(CobsCodec.decode(byteArrayOf(0x00, 0x05, 0x01, 0x00)))
    }

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        return ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}
