package com.offlinebrouter.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentTileMathTest {

    @Test
    fun tileNameForCoversAllHemispheresAndBoundaries() {
        assertEquals("E5_N45.rd5", SegmentTileMath.tileNameFor(47.3769, 8.5417))
        assertEquals("W5_N50.rd5", SegmentTileMath.tileNameFor(51.5074, -0.1278))
        assertEquals("E0_N0.rd5", SegmentTileMath.tileNameFor(0.0, 0.0))
        assertEquals("W5_S5.rd5", SegmentTileMath.tileNameFor(-0.01, -5.0))
        assertEquals("W10_S5.rd5", SegmentTileMath.tileNameFor(-0.01, -5.01))
        assertEquals("E10_S35.rd5", SegmentTileMath.tileNameFor(-33.8688, 14.9))
        assertEquals("E175_N85.rd5", SegmentTileMath.tileNameFor(90.0, 180.0))
        assertEquals("W180_S90.rd5", SegmentTileMath.tileNameFor(-90.0, -180.0))
    }

    @Test
    fun tilesForBoundsEnumeratesExpectedGrid() {
        val tiles = SegmentTileMath.tilesForBounds(
            minLat = -1.0,
            minLon = -1.0,
            maxLat = 1.0,
            maxLon = 1.0,
        )
        assertEquals(
            listOf("W5_S5.rd5", "W5_N0.rd5", "E0_S5.rd5", "E0_N0.rd5"),
            tiles,
        )
    }

    @Test
    fun normalizeUserInputHandlesTilesAndCoordinates() {
        assertEquals("E5_N45.rd5", SegmentTileMath.normalizeUserInput("e5_n45"))
        assertEquals("W10_N50.rd5", SegmentTileMath.normalizeUserInput("  W10_N50.rd5  "))
        assertEquals("E5_N45.rd5", SegmentTileMath.normalizeUserInput("47.3769, 8.5417"))
        assertEquals("W5_N50.rd5", SegmentTileMath.normalizeUserInput("51.5 -0.1"))
    }

    @Test
    fun normalizeUserInputRejectsInvalidOrTraversalInputs() {
        assertNull(SegmentTileMath.normalizeUserInput(""))
        assertNull(SegmentTileMath.normalizeUserInput("E3_N45.rd5"))
        assertNull(SegmentTileMath.normalizeUserInput("E180_N0.rd5"))
        assertNull(SegmentTileMath.normalizeUserInput("W0_N0.rd5"))
        assertNull(SegmentTileMath.normalizeUserInput("../E5_N45.rd5"))
        assertNull(SegmentTileMath.normalizeUserInput("95.0, 8.0"))
        assertFalse(SegmentTileMath.isValidTileName("E5_N45"))
        assertTrue(SegmentTileMath.isValidTileName("E5_N45.rd5"))
    }
}
