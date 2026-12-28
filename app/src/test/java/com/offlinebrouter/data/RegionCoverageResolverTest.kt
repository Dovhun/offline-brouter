package com.offlinebrouter.data

import com.offlinebrouter.data.RegionCoverageResolver.InstalledArchiveInfo
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RegionCoverageResolverTest {

    private val fullUa = UkraineRegionsCatalog.findById("ua_all")!!
    private val carpathians = UkraineRegionsCatalog.findById("ua_carpathians")!!
    private val ternopil = UkraineRegionsCatalog.findById("ua_ternopil")!!
    private val vinnytsia = UkraineRegionsCatalog.findById("ua_vinnytsia")!!
    private val luhansk = UkraineRegionsCatalog.findById("ua_luhansk")!!

    private val fullUaBytes = (3580.7 * 1_048_576.0).toLong()
    private val ternopilBytes = (108.0 * 1_048_576.0).toLong()

    private fun archive(
        regionId: String,
        sizeBytes: Long,
        bbox: BBox?,
        maxZoom: Int = 15,
    ): InstalledArchiveInfo = InstalledArchiveInfo(regionId, sizeBytes, bbox, maxZoom)

    @Test
    fun fullUkraineCoversCarpathiansAndEveryOblastBbox() {
        assertTrue(
            "Carpathians (West) must be fully inside Full Ukraine bounds",
            RegionCoverageResolver.bboxContains(fullUa.bbox, carpathians.bbox),
        )
        for (oblast in UkraineRegionsCatalog.OBLASTS) {
            assertTrue(
                "${oblast.id} must be fully inside Full Ukraine bounds",
                RegionCoverageResolver.bboxContains(fullUa.bbox, oblast.bbox),
            )
        }
    }

    @Test
    fun fullUkraineInstalledAloneMarksOblastsAndCarpathiansAsCovered() {
        val installed = listOf(archive(fullUa.id, fullUaBytes, fullUa.bbox))

        val fullStatus = RegionCoverageResolver.resolveRegion(fullUa.id, fullUa.bbox, installed)
        assertNotNull(fullStatus.directInstalled)
        assertNull(fullStatus.coveredBy)
        assertFalse(fullStatus.isDuplicate)

        for (spec in listOf(carpathians, ternopil, vinnytsia, luhansk)) {
            val status = RegionCoverageResolver.resolveRegion(spec.id, spec.bbox, installed)
            assertNull("Should not be directly installed: ${spec.id}", status.directInstalled)
            assertEquals("Should be covered by ua_all: ${spec.id}", fullUa.id, status.coveredBy?.regionId)
            assertTrue(status.isMapAvailable)
            assertTrue(status.isCoveredOnly)
            assertFalse(status.isDuplicate)
        }

        val summary = RegionCoverageResolver.summarize(installed)
        assertEquals(1, summary.totalCount)
        assertEquals(1, summary.primaryCount)
        assertEquals(0, summary.duplicateCount)
        assertEquals(fullUaBytes, summary.totalBytes)
        assertEquals(0L, summary.duplicateBytes)
    }

    @Test
    fun fullUkrainePlusTernopilFlagsDuplicateExcludesFromUpdateAllAndSumsExactDiskSize() {
        val installedInfos = listOf(
            archive(fullUa.id, fullUaBytes, fullUa.bbox),
            archive(ternopil.id, ternopilBytes, ternopil.bbox),
        )

        val ternopilStatus = RegionCoverageResolver.resolveRegion(ternopil.id, ternopil.bbox, installedInfos)
        assertNotNull(ternopilStatus.directInstalled)
        assertEquals(fullUa.id, ternopilStatus.coveredBy?.regionId)
        assertTrue(ternopilStatus.isDuplicate)

        val fullStatus = RegionCoverageResolver.resolveRegion(fullUa.id, fullUa.bbox, installedInfos)
        assertFalse(fullStatus.isDuplicate)
        assertNull(fullStatus.coveredBy)

        val summary = RegionCoverageResolver.summarize(installedInfos)
        assertEquals(2, summary.totalCount)
        assertEquals(1, summary.primaryCount)
        assertEquals(1, summary.duplicateCount)
        assertEquals(fullUaBytes + ternopilBytes, summary.totalBytes)
        assertEquals(ternopilBytes, summary.duplicateBytes)
        assertEquals(listOf(fullUa.id), summary.primaryRegions.map { it.regionId })
        assertEquals(listOf(ternopil.id), summary.duplicateRegions.map { it.regionId })

        val installedRegions = listOf(
            RegionStorage.InstalledRegion(fullUa.id, File("ua_all.pmtiles"), fullUaBytes, 0L, fullUa.bbox, 0, 15),
            RegionStorage.InstalledRegion(ternopil.id, File("ua_ternopil.pmtiles"), ternopilBytes, 0L, ternopil.bbox, 0, 15),
        )
        val toUpdate = RegionCoverageResolver.regionsToUpdate(installedRegions)
        assertEquals(listOf(fullUa.id), toUpdate.map { it.regionId })
    }

    @Test
    fun withoutFullUkraineStandardPerOblastBehaviorIsPreserved() {
        val installed = listOf(archive(ternopil.id, ternopilBytes, ternopil.bbox))

        val ternopilStatus = RegionCoverageResolver.resolveRegion(ternopil.id, ternopil.bbox, installed)
        assertNotNull(ternopilStatus.directInstalled)
        assertNull(ternopilStatus.coveredBy)
        assertFalse(ternopilStatus.isDuplicate)

        val vinnytsiaStatus = RegionCoverageResolver.resolveRegion(vinnytsia.id, vinnytsia.bbox, installed)
        assertNull(vinnytsiaStatus.directInstalled)
        assertNull(vinnytsiaStatus.coveredBy)
        assertFalse(vinnytsiaStatus.isMapAvailable)

        val summary = RegionCoverageResolver.summarize(installed)
        assertEquals(1, summary.primaryCount)
        assertEquals(0, summary.duplicateCount)
        assertEquals(ternopilBytes, summary.totalBytes)
    }

    @Test
    fun currentMapCenterInTernopilTargetsFullUkraineWhenCoveredOrDuplicate() {
        val centerRegion = UkraineRegionsCatalog.findRegionForPoint(49.537, 25.606)
        assertEquals(ternopil.id, centerRegion?.id)

        // Only Full Ukraine installed
        val onlyFull = listOf(archive(fullUa.id, fullUaBytes, fullUa.bbox))
        val actionCovered = RegionCoverageResolver.resolveCurrentAreaAction(centerRegion!!, onlyFull)
        assertEquals(fullUa.id, actionCovered.targetRegion.id)
        assertTrue(actionCovered.forceUpdate)
        assertTrue(actionCovered.coverage.isCoveredOnly)

        // Both Full Ukraine and Ternopil installed
        val both = listOf(
            archive(fullUa.id, fullUaBytes, fullUa.bbox),
            archive(ternopil.id, ternopilBytes, ternopil.bbox),
        )
        val actionDup = RegionCoverageResolver.resolveCurrentAreaAction(centerRegion, both)
        assertEquals(fullUa.id, actionDup.targetRegion.id)
        assertTrue(actionDup.forceUpdate)
        assertTrue(actionDup.coverage.isDuplicate)

        // Neither installed
        val actionNone = RegionCoverageResolver.resolveCurrentAreaAction(centerRegion, emptyList())
        assertEquals(ternopil.id, actionNone.targetRegion.id)
        assertFalse(actionNone.forceUpdate)
        assertFalse(actionNone.coverage.isMapAvailable)
    }

    @Test
    fun lowerZoomSupersetDoesNotMarkHigherZoomOblastAsDuplicate() {
        val installed = listOf(
            archive(fullUa.id, fullUaBytes, fullUa.bbox, maxZoom = 12),
            archive(ternopil.id, ternopilBytes, ternopil.bbox, maxZoom = 15),
        )
        val status = RegionCoverageResolver.resolveRegion(ternopil.id, ternopil.bbox, installed)
        assertNull(status.coveredBy)
        assertFalse(status.isDuplicate)
    }

    @Test
    fun deletingTernopilWhileFullUkraineRemainsKeepsAllRoutingTiles() {
        val allTiles = UkraineRegionsCatalog.requiredRd5Tiles(fullUa.bbox)
        val orphans = UkraineRegionsCatalog.orphanedRd5TilesAfterDeleting(
            deletedRegionId = ternopil.id,
            remainingInstalledRegionIds = listOf(fullUa.id),
            allInstalledRd5Files = allTiles,
        )
        assertTrue("No routing tiles should be deleted while Full Ukraine remains", orphans.isEmpty())
    }
}
