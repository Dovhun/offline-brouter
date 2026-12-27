package com.offlinebrouter.fit

import com.garmin.fit.CRC
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FitCrc16Test {

    @Test
    fun matchesGarminSdkCrcOnKnownVectorsAndIncrementalUpdates() {
        assertEquals(0, FitCrc16.compute(ByteArray(0)))

        val samples = listOf(
            "123456789".toByteArray(Charsets.US_ASCII),
            byteArrayOf(0x0E, 0x10, 0xD9.toByte(), 0x08, 0x00, 0x00, 0x00, 0x00, 0x2E, 0x46, 0x49, 0x54),
            ByteArray(256) { it.toByte() },
        )
        for (sample in samples) {
            var sdkCrc = 0
            for (b in sample) sdkCrc = CRC.get16(sdkCrc, b)
            assertEquals(sdkCrc, FitCrc16.compute(sample))

            // Incremental update must match batch compute
            var inc = 0
            for (b in sample) inc = FitCrc16.update(inc, b)
            assertEquals(sdkCrc, inc)
        }

        // Sub-slice check
        val padded = byteArrayOf(0xAA.toByte(), 0xBB.toByte()) + "123456789".toByteArray() + byteArrayOf(0xCC.toByte())
        assertEquals(FitCrc16.compute("123456789".toByteArray()), FitCrc16.compute(padded, 2, 9))
    }

    @Test
    fun matchesTrailingTwoByteCrcProducedByGarminEncoder() {
        val route = GeoJsonRouteParser.parse(
            """
            {
              "type": "FeatureCollection",
              "features": [{
                "type": "Feature",
                "properties": { "name": "CRC Test", "filtered ascend": "25" },
                "geometry": {
                  "type": "LineString",
                  "coordinates": [[24.5000, 48.1600, 1200.0], [24.5100, 48.1650, 1225.0]]
                }
              }]
            }
            """.trimIndent(),
        )
        val fitBytes = FitCourseEncoder.encode(route, profileName = "hiking-mountain", startEpochSeconds = 1_700_000_000L)
        assertTrue("Valid FIT file must pass CRC check", FitCrc16.verifyFitFileCrc(fitBytes))

        // Flip 1 bit in payload -> CRC verification must fail
        val tampered = fitBytes.copyOf()
        tampered[fitBytes.size / 2] = (tampered[fitBytes.size / 2].toInt() xor 0x01).toByte()
        assertFalse("Tampered FIT bytes must fail CRC check", FitCrc16.verifyFitFileCrc(tampered))
    }
}
