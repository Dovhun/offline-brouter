package com.offlinebrouter.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UkraineRegionsCatalogTest {

    @Test
    fun containsAll25AdministrativeRegionsPlus2PresetsWithValidUkraineBboxes() {
        assertEquals(25, UkraineRegionsCatalog.OBLASTS.size)
        assertEquals(2, UkraineRegionsCatalog.PRESETS.size)
        assertEquals(27, UkraineRegionsCatalog.ALL_REGIONS.size)

        val uniqueIds = UkraineRegionsCatalog.ALL_REGIONS.map { it.id }.toSet()
        assertEquals(27, uniqueIds.size)

        for (region in UkraineRegionsCatalog.ALL_REGIONS) {
            assertTrue("Empty Ukrainian name for ${region.id}", region.nameUk.isNotBlank())
            assertTrue("Empty English name for ${region.id}", region.nameEn.isNotBlank())
            val b = region.bbox
            assertTrue("West out of Ukraine bounds for ${region.id}: ${b.west}", b.west in 22.0..40.5)
            assertTrue("East out of Ukraine bounds for ${region.id}: ${b.east}", b.east in 22.0..40.5)
            assertTrue("South out of Ukraine bounds for ${region.id}: ${b.south}", b.south in 44.0..52.6)
            assertTrue("North out of Ukraine bounds for ${region.id}: ${b.north}", b.north in 44.0..52.6)
            assertTrue("Non-empty width/height for ${region.id}", b.east > b.west && b.north > b.south)
        }
    }

    @Test
    fun requiredRd5TilesMatchesTernopilLvivZakarpattiaCrimeaLuhanskAndFullUkraine() {
        val ternopil = UkraineRegionsCatalog.findById("ua_ternopil")!!
        assertEquals(
            listOf("E20_N45.rd5", "E20_N50.rd5", "E25_N45.rd5", "E25_N50.rd5"),
            UkraineRegionsCatalog.requiredRd5Tiles(ternopil.bbox),
        )

        val lviv = UkraineRegionsCatalog.findById("ua_lviv")!!
        assertEquals(
            listOf("E20_N45.rd5", "E20_N50.rd5", "E25_N45.rd5", "E25_N50.rd5"),
            UkraineRegionsCatalog.requiredRd5Tiles(lviv.bbox),
        )

        val zakarpattia = UkraineRegionsCatalog.findById("ua_zakarpattia")!!
        assertEquals(
            listOf("E20_N45.rd5"),
            UkraineRegionsCatalog.requiredRd5Tiles(zakarpattia.bbox),
        )

        val crimea = UkraineRegionsCatalog.findById("ua_crimea")!!
        val crimeaTiles = UkraineRegionsCatalog.requiredRd5Tiles(crimea.bbox)
        assertEquals(
            listOf("E30_N40.rd5", "E30_N45.rd5", "E35_N40.rd5", "E35_N45.rd5"),
            crimeaTiles,
        )

        val luhansk = UkraineRegionsCatalog.findById("ua_luhansk")!!
        val luhanskTiles = UkraineRegionsCatalog.requiredRd5Tiles(luhansk.bbox)
        assertTrue("Eastern Luhansk must include E40_N45.rd5", "E40_N45.rd5" in luhanskTiles)

        val fullUkraine = UkraineRegionsCatalog.findById("ua_all")!!
        val fullTiles = UkraineRegionsCatalog.requiredRd5Tiles(fullUkraine.bbox)
        assertTrue("Full Ukraine must cover E20_N45.rd5", "E20_N45.rd5" in fullTiles)
        assertTrue("Full Ukraine must cover southern Crimea E30_N40.rd5", "E30_N40.rd5" in fullTiles)
        assertTrue("Full Ukraine must cover eastern Luhansk E40_N45.rd5", "E40_N45.rd5" in fullTiles)
        assertTrue("Full Ukraine must cover northern Sumy/Chernihiv E30_N50.rd5", "E30_N50.rd5" in fullTiles)
    }

    @Test
    fun uniqueRequiredRd5TilesDeduplicatesSharedTilesAcrossMultipleOblasts() {
        val tiles = UkraineRegionsCatalog.uniqueRequiredRd5Tiles(
            listOf("ua_ternopil", "ua_khmelnytskyi", "ua_lviv"),
        )
        assertEquals(
            listOf("E20_N45.rd5", "E20_N50.rd5", "E25_N45.rd5", "E25_N50.rd5"),
            tiles,
        )
    }

    @Test
    fun findRegionForPointResolvesTernopilBorderTownsAndUkrainianCities() {
        // Ternopil center & suburbs -> ua_ternopil (never Ivano-Frankivsk)
        assertEquals("ua_ternopil", UkraineRegionsCatalog.findRegionForPoint(49.5535, 25.5948)?.id)
        assertEquals("ua_ternopil", UkraineRegionsCatalog.findRegionForPoint(49.5301, 25.5693)?.id)
        // Border towns on the Ternopil / Ivano-Frankivsk boundary
        assertEquals("ua_ternopil", UkraineRegionsCatalog.findRegionForPoint(49.446, 24.936)?.id) // Berezhany
        assertEquals("ua_ivano_frankivsk", UkraineRegionsCatalog.findRegionForPoint(49.410, 24.611)?.id) // Rohatyn
        assertEquals("ua_ivano_frankivsk", UkraineRegionsCatalog.findRegionForPoint(48.9226, 24.7111)?.id)

        // Major cities across Ukraine
        assertEquals("ua_lviv", UkraineRegionsCatalog.findRegionForPoint(49.8397, 24.0297)?.id)
        assertEquals("ua_kyiv", UkraineRegionsCatalog.findRegionForPoint(50.4501, 30.5234)?.id)
        assertEquals("ua_chernihiv", UkraineRegionsCatalog.findRegionForPoint(51.4982, 31.2893)?.id)
        assertEquals("ua_zakarpattia", UkraineRegionsCatalog.findRegionForPoint(48.6208, 22.2879)?.id)
        assertEquals("ua_chernivtsi", UkraineRegionsCatalog.findRegionForPoint(48.2921, 25.9358)?.id)
        assertEquals("ua_khmelnytskyi", UkraineRegionsCatalog.findRegionForPoint(49.4230, 26.9871)?.id)
        assertEquals("ua_odesa", UkraineRegionsCatalog.findRegionForPoint(46.4825, 30.7233)?.id)
        assertEquals("ua_mykolaiv", UkraineRegionsCatalog.findRegionForPoint(46.9750, 31.9946)?.id)
        assertEquals("ua_kharkiv", UkraineRegionsCatalog.findRegionForPoint(49.9935, 36.2304)?.id)
        assertEquals("ua_crimea", UkraineRegionsCatalog.findRegionForPoint(44.9521, 34.1024)?.id) // Simferopol
        assertEquals("ua_crimea", UkraineRegionsCatalog.findRegionForPoint(44.4952, 34.1663)?.id) // Yalta

        // Every administrative region's anchor resolves to itself
        for (oblast in UkraineRegionsCatalog.OBLASTS) {
            assertEquals(
                "Anchor of ${oblast.id} should resolve to itself",
                oblast.id,
                UkraineRegionsCatalog.findRegionForPoint(oblast.anchorLat, oblast.anchorLon)?.id,
            )
        }

        // Points outside Ukraine return null
        assertNull(UkraineRegionsCatalog.findRegionForPoint(52.2297, 21.0122)) // Warsaw
        assertNull(UkraineRegionsCatalog.findRegionForPoint(46.9480, 7.4474)) // Bern
        assertNull(UkraineRegionsCatalog.findRegionForPoint(47.0105, 28.8638)) // Chisinau
    }

    @Test
    fun orphanedRd5TilesPreservesSharedAndUnrelatedManualTiles() {
        val installedRd5 = listOf(
            "E20_N45.rd5",
            "E20_N50.rd5",
            "E25_N45.rd5",
            "E25_N50.rd5",
            "E5_N45.rd5", // unrelated manually downloaded Alps tile
        )

        // Deleting Ternopil while Khmelnytskyi remains keeps E25_N45 & E25_N50 + manual E5_N45
        val orphansWhileKhmelnytskyiRemains = UkraineRegionsCatalog.orphanedRd5TilesAfterDeleting(
            deletedRegionId = "ua_ternopil",
            remainingInstalledRegionIds = listOf("ua_khmelnytskyi"),
            allInstalledRd5Files = installedRd5,
        )
        assertEquals(listOf("E20_N45.rd5", "E20_N50.rd5"), orphansWhileKhmelnytskyiRemains)

        // Deleting Khmelnytskyi when no regions remain cleans up E25_N45 & E25_N50, never manual E5_N45
        val orphansWhenLastDeleted = UkraineRegionsCatalog.orphanedRd5TilesAfterDeleting(
            deletedRegionId = "ua_khmelnytskyi",
            remainingInstalledRegionIds = emptyList(),
            allInstalledRd5Files = listOf("E25_N45.rd5", "E25_N50.rd5", "E5_N45.rd5"),
        )
        assertEquals(listOf("E25_N45.rd5", "E25_N50.rd5"), orphansWhenLastDeleted)
    }

    @Test
    fun searchMatchesBothUkrainianAndEnglishNames() {
        assertTrue(UkraineRegionsCatalog.search("Тернопіль").any { it.id == "ua_ternopil" })
        assertTrue(UkraineRegionsCatalog.search("ternopil").any { it.id == "ua_ternopil" })
        assertTrue(UkraineRegionsCatalog.search("карпат").any { it.id == "ua_carpathians" })
        assertTrue(UkraineRegionsCatalog.search("crimea").any { it.id == "ua_crimea" })
    }
}
