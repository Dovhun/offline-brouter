package com.offlinebrouter.ble

import java.io.ByteArrayOutputStream

/**
 * Pure-JVM Garmin COBS framing: <0x00> COBS(raw) <0x00>, plus streaming reassembler
 * for frames arriving across arbitrary BLE notification chunks.
 */
object CobsCodec {

    fun encode(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(raw.size + (raw.size / 254) + 4)
        out.write(0x00)
        var i = 0
        var lastWasZero = false
        while (i < raw.size) {
            var zeroPos = i
            while (zeroPos < raw.size && raw[zeroPos] != 0x00.toByte()) zeroPos++
            lastWasZero = zeroPos < raw.size
            var run = zeroPos - i
            while (run >= 0xFE) {
                out.write(0xFF)
                out.write(raw, i, 0xFE)
                i += 0xFE
                run -= 0xFE
            }
            out.write(run + 1)
            if (run > 0) out.write(raw, i, run)
            i = zeroPos + 1
        }
        if (lastWasZero) out.write(0x01)
        out.write(0x00)
        return out.toByteArray()
    }

    fun decode(encoded: ByteArray): ByteArray? {
        var start = 0
        var end = encoded.size
        while (start < end && encoded[start] == 0x00.toByte()) start++
        while (end > start && encoded[end - 1] == 0x00.toByte()) end--
        if (start >= end) return null
        val out = ByteArrayOutputStream(end - start)
        var i = start
        while (i < end) {
            val code = encoded[i++].toInt() and 0xFF
            if (code == 0) return null
            val run = code - 1
            if (i + run > end) return null
            if (run > 0) out.write(encoded, i, run)
            i += run
            if (code != 0xFF && i < end) out.write(0x00)
        }
        return out.toByteArray()
    }

    class StreamDecoder {
        private val buffer = ByteArrayOutputStream()

        fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): List<ByteArray> {
            val frames = ArrayList<ByteArray>()
            for (idx in offset until offset + length) {
                val b = bytes[idx]
                if (b == 0x00.toByte()) {
                    if (buffer.size() > 0) {
                        val decoded = decode(buffer.toByteArray())
                        buffer.reset()
                        if (decoded != null) frames.add(decoded)
                    }
                } else {
                    if (buffer.size() < MAX_FRAME_BYTES) buffer.write(b.toInt() and 0xFF)
                    else buffer.reset()
                }
            }
            return frames
        }

        fun reset() = buffer.reset()

        companion object {
            private const val MAX_FRAME_BYTES = 16_384
        }
    }
}
