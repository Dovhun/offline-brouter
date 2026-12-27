package com.offlinebrouter.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileStoreTest {

    @Test
    fun validatesPmtilesV3MagicHeaderStrictly() {
        val valid = ByteArray(127)
        "PMTiles".toByteArray(Charsets.US_ASCII).copyInto(valid, 0)
        valid[7] = 3
        assertTrue(FileStoreRules.isValidPmtilesV3Header(valid))

        val v2 = valid.copyOf().also { it[7] = 2 }
        assertFalse(FileStoreRules.isValidPmtilesV3Header(v2))
        assertFalse(FileStoreRules.isValidPmtilesV3Header("NotPMTiles".toByteArray()))
        assertFalse(FileStoreRules.isValidPmtilesV3Header(ByteArray(4)))
    }

    @Test
    fun sanitizesBrfFileNamesAndRejectsReservedOrBundledCollisions() {
        assertEquals("Carpathian_Hike.brf", FileStoreRules.sanitizeBrfFileName("Carpathian Hike.brf"))
        assertEquals("gravel_custom.brf", FileStoreRules.sanitizeBrfFileName("content://docs/../../gravel custom.BRF"))
        assertEquals("mtb-pro.brf", FileStoreRules.sanitizeBrfFileName("mtb-pro"))

        // Reject collisions with bundled profiles & reserved prefixes
        for (bundled in FileStoreRules.BUNDLED_PROFILES) {
            assertNull("Should reject collision with $bundled", FileStoreRules.sanitizeBrfFileName("$bundled.brf"))
        }
        assertNull(FileStoreRules.sanitizeBrfFileName("lookups.brf"))
        assertNull(FileStoreRules.sanitizeBrfFileName("custom_12345.brf"))
        assertNull(FileStoreRules.sanitizeBrfFileName("shared_abc.brf"))
        assertNull(FileStoreRules.sanitizeBrfFileName("..."))
        assertNull(FileStoreRules.sanitizeBrfFileName(""))
    }

    @Test
    fun validatesBrfUtf8ContentAndSizeLimit() {
        val ok = FileStoreRules.validateBrfContent("---context:global\nassign validForBikes = true".toByteArray())
        assertTrue(ok.contains("validForBikes"))

        var invalidUtf8Rejected = false
        try {
            FileStoreRules.validateBrfContent(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x80.toByte()))
        } catch (_: IllegalArgumentException) {
            invalidUtf8Rejected = true
        }
        assertTrue("Invalid UTF-8 bytes must be rejected", invalidUtf8Rejected)

        var oversizedRejected = false
        try {
            FileStoreRules.validateBrfContent(ByteArray(FileStoreRules.MAX_BRF_BYTES + 1) { 'a'.code.toByte() })
        } catch (_: IllegalArgumentException) {
            oversizedRejected = true
        }
        assertTrue("Oversized .brf must be rejected", oversizedRejected)
    }

    @Test
    fun protectsBundledProfilesFromDeletionWhileAllowingCustomProfiles() {
        for (bundled in FileStoreRules.BUNDLED_PROFILES) {
            assertFalse("Bundled $bundled must be protected", FileStoreRules.canDeleteProfile(bundled))
            assertFalse("Bundled $bundled.brf must be protected", FileStoreRules.canDeleteProfile("$bundled.brf"))
        }
        assertFalse(FileStoreRules.canDeleteProfile("lookups.dat"))
        assertFalse(FileStoreRules.canDeleteProfile("../trekking.brf"))
        assertTrue(FileStoreRules.canDeleteProfile("my-carpathian-hike"))
        assertTrue(FileStoreRules.canDeleteProfile("my-carpathian-hike.brf"))
    }
}
