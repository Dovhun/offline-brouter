package com.offlinebrouter.storage

import com.offlinebrouter.server.BRouterEngine
import com.offlinebrouter.server.LocalHttpServer
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import com.offlinebrouter.storage.PmtilesBboxPlanner.ByteSpan
import com.offlinebrouter.storage.PmtilesV3Codec.DirEntry
import com.offlinebrouter.storage.PmtilesV3Codec.Header
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

class PmtilesExtractorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var tilesDir: File
    private lateinit var server: LocalHttpServer
    private lateinit var engine: BRouterEngine
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        val segDir = tempFolder.newFolder("segments4")
        val profDir = tempFolder.newFolder("profiles2")
        tilesDir = tempFolder.newFolder("tiles")
        engine = BRouterEngine(segDir, profDir).apply { start() }
        server = LocalHttpServer(engine, profDir, tilesDir, { null }, port = 0).apply { startServer() }
        baseUrl = "http://${LocalHttpServer.BIND_HOST}:${server.listeningPort}"
    }

    @After
    fun tearDown() {
        server.stopServer()
        engine.stop()
    }

    @Test
    fun extractsSubBboxOverRealLoopbackHttpRangePreservingDeduplication() {
        // Synthetic archive spanning z0..z2 with shared/deduplicated blobs and a leaf directory
        val sharedWater = "WATER_TILE_SHARED_PAYLOAD".toByteArray()
        val expectedPayloads = LinkedHashMap<Long, ByteArray>()
        val tileData = ByteArrayOutputStream()
        val entries = ArrayList<DirEntry>()

        // Put shared blob once at offset 0
        tileData.write(sharedWater)

        for (z in 0..2) {
            val side = 1 shl z
            for (x in 0 until side) {
                for (y in 0 until side) {
                    val id = PmtilesV3Codec.zxyToTileId(z, x, y)
                    if (z == 2 && (x == 0 || y == 0)) {
                        // Reuse shared water blob (deduplication test!)
                        entries.add(DirEntry(id, 0L, sharedWater.size, 1))
                        expectedPayloads[id] = sharedWater
                    } else {
                        val payload = "TILE_${z}_${x}_${y}".toByteArray()
                        val off = tileData.size().toLong()
                        tileData.write(payload)
                        entries.add(DirEntry(id, off, payload.size, 1))
                        expectedPayloads[id] = payload
                    }
                }
            }
        }
        entries.sortBy { it.tileId }

        // Force a leaf directory for second half of entries to verify leaf traversal
        val split = entries.size / 2
        val leafEntries = entries.subList(split, entries.size)
        val leafBytes = PmtilesV3Codec.encodeDirectory(leafEntries, PmtilesV3Codec.COMPRESSION_GZIP)
        val rootEntries = entries.subList(0, split) +
            DirEntry(leafEntries.first().tileId, 0L, leafBytes.size, 0)
        val rootBytes = PmtilesV3Codec.encodeDirectory(rootEntries, PmtilesV3Codec.COMPRESSION_GZIP)
        val metaBytes = PmtilesV3Codec.gzipCompress("{\"vector_layers\":[{\"id\":\"earth\"}]}".toByteArray())
        val tileBytes = tileData.toByteArray()

        val rootOff = PmtilesV3Codec.HEADER_SIZE.toLong()
        val metaOff = rootOff + rootBytes.size
        val leafOff = metaOff + metaBytes.size
        val dataOff = leafOff + leafBytes.size
        val srcHeader = Header(
            rootOff, rootBytes.size.toLong(), metaOff, metaBytes.size.toLong(),
            leafOff, leafBytes.size.toLong(), dataOff, tileBytes.size.toLong(),
            entries.size.toLong(), entries.size.toLong(), expectedPayloads.values.distinctBy { it.contentHashCode() }.size.toLong(),
            false, PmtilesV3Codec.COMPRESSION_GZIP, PmtilesV3Codec.COMPRESSION_NONE,
            PmtilesV3Codec.TILE_TYPE_MVT, 0, 2, -180.0, -85.0, 180.0, 85.0, 1, 0.0, 0.0,
        )

        val remoteFile = File(tilesDir, "planet.pmtiles")
        remoteFile.outputStream().use { out ->
            out.write(PmtilesV3Codec.writeHeader(srcHeader))
            out.write(rootBytes)
            out.write(metaBytes)
            out.write(leafBytes)
            out.write(tileBytes)
        }

        // Extract Western/Northern quadrant (includes multiple shared z2 water tiles + unique tiles)
        val subBbox = BBox(-170.0, 10.0, -10.0, 80.0)
        val outFile = File(tempFolder.root, "extracted.pmtiles")
        val result = PmtilesExtractor(maxGapBytes = 64, maxBatchBytes = 512).extract(
            sourceUrl = "$baseUrl/tiles/planet.pmtiles",
            bbox = subBbox,
            maxZoom = 2,
            outputFile = outFile,
        )

        assertTrue(outFile.isFile)
        val outBytes = outFile.readBytes()
        val outHeader = PmtilesV3Codec.readHeader(outBytes)
        assertEquals(0, outHeader.minZoom)
        assertEquals(2, outHeader.maxZoom)
        assertTrue("Deduplication should store fewer blobs than tiles", result.uniqueBlobCount < result.tileCount)
        assertEquals(result.tileCount.toLong(), outHeader.addressedTilesCount)
        assertEquals(result.uniqueBlobCount.toLong(), outHeader.tileContentsCount)

        // Verify every tile in requested sub-bbox decodes to exact original bytes
        val outRoot = PmtilesV3Codec.decodeDirectory(
            outBytes.copyOfRange(outHeader.rootDirOffset.toInt(), (outHeader.rootDirOffset + outHeader.rootDirLength).toInt()),
            outHeader.internalCompression,
        )
        val requestedIds = PmtilesBboxPlanner.bboxTileIds(subBbox, 0, 2)
        assertEquals(requestedIds.size, result.tileCount)
        for (id in requestedIds) {
            val hit = PmtilesV3Codec.findEntry(outRoot, id)!!
            val actual = outBytes.copyOfRange(
                (outHeader.tileDataOffset + hit.offset).toInt(),
                (outHeader.tileDataOffset + hit.offset + hit.length).toInt(),
            )
            assertArrayEquals("Mismatch for tileId $id", expectedPayloads[id], actual)
        }
    }

    @Test
    fun extractionRespectsCancellationAndCleansUpTempFile() {
        val cancelFlag = AtomicBoolean(true)
        val outFile = File(tempFolder.root, "cancelled.pmtiles")
        var caught = false
        try {
            PmtilesExtractor().extract(
                sourceUrl = "$baseUrl/tiles/planet.pmtiles",
                bbox = BBox(22.1, 47.7, 26.8, 50.5),
                maxZoom = 2,
                outputFile = outFile,
                isCancelled = { cancelFlag.get() },
            )
        } catch (_: CancellationException) {
            caught = true
        }
        assertTrue(caught)
        assertFalse(outFile.exists())
        assertFalse(File(tempFolder.root, "cancelled.pmtiles.tmp").exists())
    }

    @Test
    fun rangeCoalescerAndProtomapsUrlResolverWorkCorrectly() {
        val batches = PmtilesBboxPlanner.coalesceRanges(
            listOf(ByteSpan(0, 100), ByteSpan(150, 100), ByteSpan(5000, 100)),
            maxGapBytes = 100,
            maxBatchBytes = 1000,
        )
        assertEquals(2, batches.size)
        assertEquals(0L, batches[0].start)
        assertEquals(249L, batches[0].endInclusive)
        assertEquals(2, batches[0].spans.size)
        assertEquals(5000L, batches[1].start)

        val today = LocalDate.of(2026, 12, 26)
        val found = PmtilesBboxPlanner.resolveLatestProtomapsUrl(today, maxDaysBack = 7) { url ->
            url.endsWith("20261224.pmtiles")
        }
        assertEquals("https://build.protomaps.com/20261224.pmtiles", found)

        val missing = PmtilesBboxPlanner.resolveLatestProtomapsUrl(today, maxDaysBack = 3) { false }
        assertNull(missing)
    }

    @Test
    fun extractsMultiLeafRemoteArchiveWithRunLengthAndLeafAndBatchBoundaries() {
        // Build remote z0..z3 archive with runLength > 1 entries and multiple leaf directories
        // so requested tiles fall directly on leaf[0], leaf[last], and coalesced batch boundaries.
        val sharedOcean = "OCEAN_RUN_LENGTH_TILE".toByteArray()
        val tileData = ByteArrayOutputStream().apply { write(sharedOcean) }
        val expected = LinkedHashMap<Long, ByteArray>()
        val rawEntries = ArrayList<DirEntry>()

        for (z in 0..3) {
            val side = 1 shl z
            for (x in 0 until side) for (y in 0 until side) {
                val id = PmtilesV3Codec.zxyToTileId(z, x, y)
                if (z == 3 && x in 4..5 && y in 2..3) {
                    expected[id] = sharedOcean
                    rawEntries.add(DirEntry(id, 0L, sharedOcean.size, 1))
                } else {
                    val body = "BOUNDARY_TILE_${z}_${x}_${y}_PADDING".toByteArray()
                    val off = tileData.size().toLong()
                    tileData.write(body)
                    expected[id] = body
                    rawEntries.add(DirEntry(id, off, body.size, 1))
                }
            }
        }
        rawEntries.sortBy { it.tileId }

        // Compact adjacent shared ocean tiles into runLength > 1 entries
        val compacted = ArrayList<DirEntry>()
        for (e in rawEntries) {
            val prev = compacted.lastOrNull()
            if (prev != null && prev.tileId + prev.runLength == e.tileId &&
                prev.offset == e.offset && prev.length == e.length
            ) {
                compacted[compacted.lastIndex] = prev.copy(runLength = prev.runLength + 1)
            } else {
                compacted.add(e)
            }
        }
        assertTrue("Expected at least one runLength > 1 entry", compacted.any { it.runLength > 1 })

        // Force 5 small leaf directories (chunk=15) so multiple requested tiles hit leaf[0] boundaries
        val leafBaos = ByteArrayOutputStream()
        val rootEntries = ArrayList<DirEntry>()
        var idx = 0
        while (idx < compacted.size) {
            val slice = compacted.subList(idx, minOf(idx + 15, compacted.size))
            val encodedLeaf = PmtilesV3Codec.encodeDirectory(slice, PmtilesV3Codec.COMPRESSION_GZIP)
            rootEntries.add(DirEntry(slice[0].tileId, leafBaos.size().toLong(), encodedLeaf.size, 0))
            leafBaos.write(encodedLeaf)
            idx += 15
        }
        val rootBytes = PmtilesV3Codec.encodeDirectory(rootEntries, PmtilesV3Codec.COMPRESSION_GZIP)
        val leafBytes = leafBaos.toByteArray()
        val metaBytes = PmtilesV3Codec.gzipCompress("{}".toByteArray())
        val tileBytes = tileData.toByteArray()

        val rootOff = PmtilesV3Codec.HEADER_SIZE.toLong()
        val metaOff = rootOff + rootBytes.size
        val leafOff = metaOff + metaBytes.size
        val dataOff = leafOff + leafBytes.size
        val srcHeader = Header(
            rootOff, rootBytes.size.toLong(), metaOff, metaBytes.size.toLong(),
            leafOff, leafBytes.size.toLong(), dataOff, tileBytes.size.toLong(),
            rawEntries.size.toLong(), compacted.size.toLong(), expected.values.distinct().size.toLong(),
            false, PmtilesV3Codec.COMPRESSION_GZIP, PmtilesV3Codec.COMPRESSION_NONE,
            PmtilesV3Codec.TILE_TYPE_MVT, 0, 3, -180.0, -85.0, 180.0, 85.0, 2, 0.0, 0.0,
        )
        File(tilesDir, "multileaf.pmtiles").outputStream().use { out ->
            out.write(PmtilesV3Codec.writeHeader(srcHeader))
            out.write(rootBytes)
            out.write(metaBytes)
            out.write(leafBytes)
            out.write(tileBytes)
        }

        // Tiny batch cap (160B) forces many coalesced batch boundaries across leaves & tiles
        val bbox = BBox(0.0, 0.0, 100.0, 70.0)
        val outFile = File(tempFolder.root, "multileaf_out.pmtiles")
        val res = PmtilesExtractor(maxGapBytes = 24, maxBatchBytes = 160).extract(
            sourceUrl = "$baseUrl/tiles/multileaf.pmtiles",
            bbox = bbox,
            maxZoom = 3,
            outputFile = outFile,
        )

        val outBytes = outFile.readBytes()
        val outH = PmtilesV3Codec.readHeader(outBytes)
        assertEquals(0, outH.minZoom)
        assertEquals(3, outH.maxZoom)
        val outRoot = PmtilesV3Codec.decodeDirectory(
            outBytes.copyOfRange(outH.rootDirOffset.toInt(), (outH.rootDirOffset + outH.rootDirLength).toInt()),
            outH.internalCompression,
        )

        val reqIds = PmtilesBboxPlanner.bboxTileIds(bbox, 0, 3)
        assertEquals(reqIds.size, res.tileCount)
        for (id in reqIds) {
            var hit = PmtilesV3Codec.findEntry(outRoot, id)!!
            if (hit.runLength == 0) {
                val lr = outBytes.copyOfRange(
                    (outH.leafDirsOffset + hit.offset).toInt(),
                    (outH.leafDirsOffset + hit.offset + hit.length).toInt(),
                )
                hit = PmtilesV3Codec.findEntry(PmtilesV3Codec.decodeDirectory(lr, outH.internalCompression), id)!!
            }
            val actual = outBytes.copyOfRange(
                (outH.tileDataOffset + hit.offset).toInt(),
                (outH.tileDataOffset + hit.offset + hit.length).toInt(),
            )
            assertArrayEquals("Boundary tile $id corrupted", expected[id], actual)
        }
    }
}
