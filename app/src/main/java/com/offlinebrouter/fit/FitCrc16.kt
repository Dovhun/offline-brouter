package com.offlinebrouter.fit

/**
 * Pure-JVM Garmin FIT CRC-16 utility (4-bit nibble lookup table matching com.garmin.fit.CRC).
 * Used both to verify .fit file checksums and for Phase 4 GFDI packet checksums.
 */
object FitCrc16 {

    private val CRC_TABLE = intArrayOf(
        0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
        0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400,
    )

    fun update(crc: Int, byte: Byte): Int {
        val b = byte.toInt() and 0xFF
        var c = crc and 0xFFFF
        var tmp = CRC_TABLE[c and 0x0F]
        c = (c ushr 4) and 0x0FFF
        c = c xor tmp xor CRC_TABLE[b and 0x0F]

        tmp = CRC_TABLE[c and 0x0F]
        c = (c ushr 4) and 0x0FFF
        c = c xor tmp xor CRC_TABLE[(b ushr 4) and 0x0F]
        return c and 0xFFFF
    }

    fun compute(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int =
        computeSeeded(0, data, offset, length)

    fun computeSeeded(seed: Int, data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        require(offset >= 0 && length >= 0 && offset + length <= data.size) {
            "Invalid range: offset=$offset length=$length size=${data.size}"
        }
        var crc = seed and 0xFFFF
        for (i in offset until offset + length) {
            crc = update(crc, data[i])
        }
        return crc and 0xFFFF
    }

    /**
     * Verifies the trailing 2-byte little-endian FIT file CRC over bytes [0, size - 2).
     */
    fun verifyFitFileCrc(fitBytes: ByteArray): Boolean {
        if (fitBytes.size < 16) return false
        val expected = (fitBytes[fitBytes.size - 2].toInt() and 0xFF) or
            ((fitBytes[fitBytes.size - 1].toInt() and 0xFF) shl 8)
        val actual = compute(fitBytes, 0, fitBytes.size - 2)
        return actual == expected
    }
}
