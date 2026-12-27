package com.offlinebrouter.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MissingTileResolverTest {

    @Test
    fun parsesMissingDatafileErrorsCaseInsensitivelyAndRejectsNonMatching() {
        assertEquals("E30_N45", MissingTileResolver.parseMissingTile("datafile E30_N45.rd5 not found"))
        assertEquals("E30_N45", MissingTileResolver.parseMissingTile("  DataFile   e30_n45.RD5   NOT   FOUND \n"))
        assertEquals("W5_N50", MissingTileResolver.parseMissingTile("Error: datafile w5_n50.rd5 not found in segments4"))
        assertEquals("E25_N50", MissingTileResolver.parseMissingTile("datafile E25_N50.rd5 not found\n"))

        assertNull(MissingTileResolver.parseMissingTile(null))
        assertNull(MissingTileResolver.parseMissingTile(""))
        assertNull(MissingTileResolver.parseMissingTile("target island detected for section 0"))
        assertNull(MissingTileResolver.parseMissingTile("no track found at pass=0"))
        assertNull(MissingTileResolver.parseMissingTile("datafile E31_N45.rd5 not found"))
        assertNull(MissingTileResolver.parseMissingTile("datafile E200_N45.rd5 not found"))
    }

    @Test
    fun resolvesEdgeTilesE30N45AndE30N50UsingUkraineRegionsCatalog() {
        val e30n45 = MissingTileResolver.resolve("datafile E30_N45.rd5 not found")!!
        assertTrue(e30n45.isUkraineTile)
        assertEquals("E30_N45", e30n45.tileId)
        assertEquals(listOf("E30_N45"), e30n45.missingTileIds)
        val ids45 = e30n45.suggestedOblasts.map { it.id }
        assertTrue("ua_kyiv" in ids45)
        assertTrue("ua_cherkasy" in ids45)
        assertTrue("ua_odesa" in ids45)
        assertFalse("ua_lviv" in ids45)

        val e30n50 = MissingTileResolver.resolve("E30_N50")!!
        assertTrue(e30n50.isUkraineTile)
        val ids50 = e30n50.suggestedOblasts.map { it.id }
        assertTrue("ua_kyiv" in ids50)
        assertTrue("ua_chernihiv" in ids50)
        assertTrue("ua_sumy" in ids50)
        assertFalse("ua_odesa" in ids50)
    }

    @Test
    fun detectsBothMissingTilesAlongKyivToBilaTserkvaRouteAndSkipsInstalledTiles() {
        // Kyiv (50.4501, 30.5234 -> E30_N50) to Bila Tserkva (49.7989, 30.1153 -> E30_N45)
        val route = listOf(50.4501 to 30.5234, 49.7989 to 30.1153)

        val bothMissing = MissingTileResolver.resolve(
            tileIdOrError = "datafile E30_N45.rd5 not found",
            routePoints = route,
            installedTileFiles = emptySet(),
        )!!
        assertEquals(listOf("E30_N45", "E30_N50"), bothMissing.missingTileIds)
        assertEquals(listOf("E30_N45.rd5", "E30_N50.rd5"), bothMissing.missingTileFiles)
        assertEquals(0, bothMissing.cappedAdditionalCount)
        assertEquals("ua_kyiv", bothMissing.primaryOblast?.id)

        // When E30_N50.rd5 is already installed, only E30_N45 should be requested
        val onlyOneMissing = MissingTileResolver.resolve(
            tileIdOrError = "datafile E30_N45.rd5 not found",
            routePoints = route,
            installedTileFiles = setOf("E30_N50.rd5"),
        )!!
        assertEquals(listOf("E30_N45"), onlyOneMissing.missingTileIds)
        assertEquals(0, onlyOneMissing.cappedAdditionalCount)
    }

    @Test
    fun capsMultiTileDetectionConservativelyForCrossContinentalRoutes() {
        // Lisbon (38.72, -9.14) to Kyiv (50.45, 30.52) spans dozens of 5x5 degree tiles
        val res = MissingTileResolver.resolve(
            tileIdOrError = "datafile E30_N50.rd5 not found",
            routePoints = listOf(38.7223 to -9.1393, 50.4501 to 30.5234),
            installedTileFiles = emptySet(),
        )!!
        assertEquals(MissingTileResolver.MAX_AUTO_TILES, res.missingTileIds.size)
        assertEquals("E30_N50", res.missingTileIds.first())
        assertTrue("Expected cappedAdditionalCount > 0", res.cappedAdditionalCount > 0)
    }

    @Test
    fun validatesTileListsStrictlyRejectingTraversalAndInvalidTileIds() {
        val parsed = MissingTileResolver.parseAndValidateTileList(
            """["e30_n50", "../etc/passwd", "E30_N45.rd5", "E31_N45", "E30_N50", "W5_N50", "E25_N45", "E20_N45"]""",
        )
        assertEquals(
            listOf("E30_N50.rd5", "E30_N45.rd5", "W5_N50.rd5", "E25_N45.rd5"),
            parsed,
        )
        assertTrue(MissingTileResolver.parseAndValidateTileList("../evil.rd5, ../../x, not_a_tile").isEmpty())
        assertTrue(MissingTileResolver.parseAndValidateTileList("").isEmpty())
    }

    @Test
    fun resolvesForeignTilesAsOutsideUkraineAndSerializesJson() {
        val foreign = MissingTileResolver.resolve("datafile E5_N45.rd5 not found")
        assertNotNull(foreign)
        assertFalse(foreign!!.isUkraineTile)
        assertTrue(foreign.suggestedOblasts.isEmpty())
        assertNull(foreign.primaryOblast)
        assertEquals(listOf("E5_N45"), foreign.missingTileIds)

        val kyivRes = MissingTileResolver.resolve(
            "datafile E30_N45.rd5 not found",
            listOf(50.4501 to 30.5234, 49.7989 to 30.1153),
        )!!
        val json = MissingTileResolver.toJson(kyivRes)
        assertTrue(json.contains("\"missingTiles\":[\"E30_N45\",\"E30_N50\"]"))
        assertTrue(json.contains("\"missingTileFiles\":[\"E30_N45.rd5\",\"E30_N50.rd5\"]"))
        assertTrue(json.contains("\"cappedExtra\":0"))
        assertTrue(json.contains("\"primaryId\":\"ua_kyiv\""))
        assertTrue(json.contains("\"shortUk\":\"Київська обл.\""))
        assertTrue(json.contains("\"shortEn\":\"Kyiv Oblast\""))

        // Verify localized summaries & display names in both UK and EN
        val ukSummary = MissingTileResolver.formatMissingSummary(kyivRes, "uk")
        val enSummary = MissingTileResolver.formatMissingSummary(kyivRes, "en")
        assertTrue(ukSummary.contains("Київська обл.") && ukSummary.contains("E30_N45.rd5, E30_N50.rd5"))
        assertTrue(enSummary.contains("Kyiv Oblast") && enSummary.contains("E30_N45.rd5, E30_N50.rd5"))

        val ukForeign = MissingTileResolver.formatMissingSummary(foreign, "uk")
        val enForeign = MissingTileResolver.formatMissingSummary(foreign, "en")
        assertTrue(ukForeign.contains("E5_N45.rd5") && ukForeign.contains("не завантажено"))
        assertTrue(enForeign.contains("E5_N45.rd5") && enForeign.contains("not downloaded"))

        val ternopil = UkraineRegionsCatalog.findById("ua_ternopil")!!
        assertEquals("Тернопільська область", ternopil.displayName("uk"))
        assertEquals("Ternopil Oblast", ternopil.displayName("en"))
    }
}
