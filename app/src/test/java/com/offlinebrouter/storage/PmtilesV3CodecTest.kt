package com.offlinebrouter.storage

import com.offlinebrouter.storage.PmtilesV3Codec.DirEntry
import com.offlinebrouter.storage.PmtilesV3Codec.Header
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PmtilesV3CodecTest {

    @Test
    fun headerRoundTripPreservesAllFields() {
        val original = Header(
            rootDirOffset = 127L,
            rootDirLength = 512L,
            metadataOffset = 639L,
            metadataLength = 256L,
            leafDirsOffset = 895L,
            leafDirsLength = 1024L,
            tileDataOffset = 1919L,
            tileDataLength = 987_654_321L,
            addressedTilesCount = 50_000L,
            tileEntriesCount = 42_000L,
            tileContentsCount = 31_000L,
            clustered = true,
            internalCompression = PmtilesV3Codec.COMPRESSION_GZIP,
            tileCompression = PmtilesV3Codec.COMPRESSION_GZIP,
            tileType = PmtilesV3Codec.TILE_TYPE_MVT,
            minZoom = 0,
            maxZoom = 14,
            minLon = 22.1,
            minLat = 47.7,
            maxLon = 26.8,
            maxLat = 50.5,
            centerZoom = 10,
            centerLon = 24.45,
            centerLat = 49.1,
        )

        val bytes = PmtilesV3Codec.writeHeader(original)
        assertEquals(PmtilesV3Codec.HEADER_SIZE, bytes.size)
        assertTrue(PmtilesV3Codec.isValidHeaderMagic(bytes))

        val decoded = PmtilesV3Codec.readHeader(bytes)
        assertEquals(original.rootDirOffset, decoded.rootDirOffset)
        assertEquals(original.rootDirLength, decoded.rootDirLength)
        assertEquals(original.metadataOffset, decoded.metadataOffset)
        assertEquals(original.metadataLength, decoded.metadataLength)
        assertEquals(original.leafDirsOffset, decoded.leafDirsOffset)
        assertEquals(original.leafDirsLength, decoded.leafDirsLength)
        assertEquals(original.tileDataOffset, decoded.tileDataOffset)
        assertEquals(original.tileDataLength, decoded.tileDataLength)
        assertEquals(original.addressedTilesCount, decoded.addressedTilesCount)
        assertEquals(original.tileEntriesCount, decoded.tileEntriesCount)
        assertEquals(original.tileContentsCount, decoded.tileContentsCount)
        assertEquals(original.clustered, decoded.clustered)
        assertEquals(original.internalCompression, decoded.internalCompression)
        assertEquals(original.tileCompression, decoded.tileCompression)
        assertEquals(original.tileType, decoded.tileType)
        assertEquals(original.minZoom, decoded.minZoom)
        assertEquals(original.maxZoom, decoded.maxZoom)
        assertEquals(original.minLon, decoded.minLon, 1e-6)
        assertEquals(original.minLat, decoded.minLat, 1e-6)
        assertEquals(original.maxLon, decoded.maxLon, 1e-6)
        assertEquals(original.maxLat, decoded.maxLat, 1e-6)
        assertEquals(original.centerZoom, decoded.centerZoom)
        assertEquals(original.centerLon, decoded.centerLon, 1e-6)
        assertEquals(original.centerLat, decoded.centerLat, 1e-6)
    }

    @Test
    fun hilbertCurveMatchesSpecVectorsAndRoundTrips() {
        // Official PMTiles v3 spec table
        assertEquals(0L, PmtilesV3Codec.zxyToTileId(0, 0, 0))
        assertEquals(1L, PmtilesV3Codec.zxyToTileId(1, 0, 0))
        assertEquals(2L, PmtilesV3Codec.zxyToTileId(1, 0, 1))
        assertEquals(3L, PmtilesV3Codec.zxyToTileId(1, 1, 1))
        assertEquals(4L, PmtilesV3Codec.zxyToTileId(1, 1, 0))
        assertEquals(5L, PmtilesV3Codec.zxyToTileId(2, 0, 0))
        assertEquals(19_078_479L, PmtilesV3Codec.zxyToTileId(12, 3423, 1763))
        assertEquals(PmtilesV3Codec.TileCoord(12, 3423, 1763), PmtilesV3Codec.tileIdToZxy(19_078_479L))

        // Exhaustive round-trip z0..z4
        for (z in 0..4) {
            val side = 1 shl z
            for (x in 0 until side) {
                for (y in 0 until side) {
                    val id = PmtilesV3Codec.zxyToTileId(z, x, y)
                    assertEquals(PmtilesV3Codec.TileCoord(z, x, y), PmtilesV3Codec.tileIdToZxy(id))
                }
            }
        }

        // High zoom round-trip
        val z14Id = PmtilesV3Codec.zxyToTileId(14, 9321, 5678)
        assertEquals(PmtilesV3Codec.TileCoord(14, 9321, 5678), PmtilesV3Codec.tileIdToZxy(z14Id))
    }

    @Test
    fun directoryEncodeDecodeRoundTripsVarintsGzipAndSearch() {
        val entries = listOf(
            DirEntry(tileId = 0L, offset = 0L, length = 120, runLength = 1),
            DirEntry(tileId = 1L, offset = 120L, length = 80, runLength = 3), // contiguous + runLength > 1
            DirEntry(tileId = 4L, offset = 0L, length = 120, runLength = 1), // deduplicated back-ref
            DirEntry(tileId = 50L, offset = 200L, length = 400, runLength = 0), // leaf entry
        )

        val encoded = PmtilesV3Codec.encodeDirectory(entries, PmtilesV3Codec.COMPRESSION_GZIP)
        val decoded = PmtilesV3Codec.decodeDirectory(encoded, PmtilesV3Codec.COMPRESSION_GZIP)
        assertEquals(entries, decoded)

        assertEquals(entries[0], PmtilesV3Codec.findEntry(decoded, 0L))
        assertEquals(entries[1], PmtilesV3Codec.findEntry(decoded, 2L)) // inside runLength 1..3
        assertEquals(entries[2], PmtilesV3Codec.findEntry(decoded, 4L))
        assertNull(PmtilesV3Codec.findEntry(decoded, 10L)) // gap between 4 and 50
        assertEquals(entries[3], PmtilesV3Codec.findEntry(decoded, 99L)) // leaf covers >= 50
        assertFalse(PmtilesV3Codec.isValidHeaderMagic("PMTiles\u0002".toByteArray()))
    }

    @Test
    fun multiLeafBuildMatchesStrictPmtilesJsDecoderWithZeroNegativeOffsets() {
        // Build 12,000 entries with pseudo-random non-compressible tile lengths & gaps so root > 16 KiB
        // and splits into multiple leaves, with contiguous offsets across every leaf boundary.
        val count = 12_000
        val entries = ArrayList<DirEntry>(count)
        var tid = 0L
        var off = 0L
        for (i in 0 until count) {
            val len = 500 + ((i * 7919) and 0x7FFF)
            entries.add(DirEntry(tid, off, len, 1))
            tid += 1L + ((i * 31) % 17)
            off += len // strictly contiguous across leaf boundaries!
        }

        val built = PmtilesV3Codec.buildDirectories(entries, PmtilesV3Codec.COMPRESSION_GZIP)
        assertTrue("Root must fit within 16,257 bytes", built.rootBytes.size <= PmtilesV3Codec.MAX_ROOT_DIR_BYTES)
        assertTrue("Must split into leaf directories", built.leafBytes.isNotEmpty())

        // Decode root & every leaf using a verbatim pmtiles.js Ve mirror (0 at i==0 decodes to -1!)
        val root = strictJsMirrorDecode(PmtilesV3Codec.gzipDecompress(built.rootBytes))
        assertTrue("Expected multiple leaves", root.size >= 2)
        for (re in root) {
            assertTrue("Root leaf pointer offset must be >= 0", re.offset >= 0L)
            assertEquals(0, re.runLength)
        }

        val allDecoded = ArrayList<DirEntry>(count)
        for (re in root) {
            val leafRaw = built.leafBytes.copyOfRange(re.offset.toInt(), (re.offset + re.length).toInt())
            val leaf = strictJsMirrorDecode(PmtilesV3Codec.gzipDecompress(leafRaw))
            assertEquals("Leaf pointer tileId must equal leaf[0].tileId", re.tileId, leaf.first().tileId)
            for (le in leaf) {
                assertTrue("Leaf entry offset must never be negative (i==0 bug)", le.offset >= 0L)
            }
            allDecoded.addAll(leaf)
        }
        assertEquals(entries, allDecoded)

        // Verify PmtilesV3Codec.decodeDirectory rejects rawOffset==0 at i==0
        val badDir = byteArrayOf(1, 0, 1, 10, 0) // n=1, tileId=0, run=1, len=10, rawOffset=0 (ILLEGAL!)
        var rejected = false
        try {
            PmtilesV3Codec.decodeDirectory(badDir, PmtilesV3Codec.COMPRESSION_NONE)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue("decodeDirectory must reject rawOffset=0 at i=0", rejected)
    }

    @Test
    fun gzipDecompressEnforcesByteLimitAndReadVarintRejectsShiftOverflow() {
        val exact = ByteArray(1024) { 0x42 }
        val exactGz = PmtilesV3Codec.gzipCompress(exact)
        assertEquals(1024, PmtilesV3Codec.gzipDecompress(exactGz, maxBytes = 1024).size)

        val overLimitErr = runCatching { PmtilesV3Codec.gzipDecompress(exactGz, maxBytes = 1023) }.exceptionOrNull()
        assertTrue("Expected IllegalArgumentException above maxBytes", overLimitErr is IllegalArgumentException)

        // Default 16 MB limit rejects gzip bomb (17 MB of zeros compresses to ~17 KB)
        val bombGz = PmtilesV3Codec.gzipCompress(ByteArray(17 * 1024 * 1024))
        val bombErr = runCatching { PmtilesV3Codec.gzipDecompress(bombGz) }.exceptionOrNull()
        assertTrue("Default 16 MB gzip limit must reject oversized payload", bombErr is IllegalArgumentException)

        // 11 continuation bytes trigger shift >= 64 overflow guard in readVarint
        val overflowVarint = ByteArray(11) { 0x80.toByte() }.also { it[10] = 0x01 }
        val varintErr = runCatching {
            PmtilesV3Codec.decodeDirectory(overflowVarint, PmtilesV3Codec.COMPRESSION_NONE)
        }.exceptionOrNull()
        assertTrue("Varint shift >= 64 must throw IllegalArgumentException", varintErr is IllegalArgumentException)
    }

    /** Verbatim mirror of pmtiles.js Ve() where rawOffset==0 at i==0 produces offset = -1. */
    private fun strictJsMirrorDecode(data: ByteArray): List<DirEntry> {
        var pos = 0
        fun readVarint(): Long {
            var res = 0L; var shift = 0
            while (true) {
                val b = data[pos++].toInt() and 0xFF
                res = res or ((b.toLong() and 0x7FL) shl shift)
                if ((b and 0x80) == 0) return res
                shift += 7
            }
        }
        val n = readVarint().toInt()
        val ids = LongArray(n)
        var last = 0L
        for (i in 0 until n) { last += readVarint(); ids[i] = last }
        val runs = IntArray(n) { readVarint().toInt() }
        val lens = IntArray(n) { readVarint().toInt() }
        val offs = LongArray(n)
        for (i in 0 until n) {
            val v = readVarint()
            offs[i] = if (v == 0L && i > 0) offs[i - 1] + lens[i - 1] else v - 1L
        }
        return List(n) { i -> DirEntry(ids[i], offs[i], lens[i], runs[i]) }
    }
}
