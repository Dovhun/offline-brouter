package com.offlinebrouter.storage

import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import com.offlinebrouter.storage.PmtilesBboxPlanner.ByteSpan
import com.offlinebrouter.storage.PmtilesBboxPlanner.RangeFetcher
import com.offlinebrouter.storage.PmtilesV3Codec.DirEntry
import com.offlinebrouter.storage.PmtilesV3Codec.Header
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * Pure-JVM PMTiles v3 sub-bbox extractor: resolves root + multi-level leaf directories via
 * HTTP Range, preserves tile deduplication, coalesces ranges into bounded batches, and streams
 * raw compressed tiles atomically into a local .pmtiles archive.
 */
class PmtilesExtractor(
    private val fetcher: RangeFetcher = PmtilesBboxPlanner.HttpRangeFetcher(),
    private val maxGapBytes: Long = PmtilesBboxPlanner.DEFAULT_MAX_GAP_BYTES,
    private val maxBatchBytes: Long = PmtilesBboxPlanner.DEFAULT_MAX_BATCH_BYTES,
) {
    data class ExtractProgress(
        val phase: String, val completedTiles: Int, val totalTiles: Int,
        val downloadedBytes: Long, val totalBytes: Long,
    )

    data class ExtractResult(
        val outputFile: File, val tileCount: Int, val uniqueBlobCount: Int, val sizeBytes: Long,
    )

    fun extract(
        sourceUrl: String,
        bbox: BBox,
        maxZoom: Int = DEFAULT_MAX_ZOOM,
        outputFile: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (ExtractProgress) -> Unit = {},
    ): ExtractResult {
        checkNotCancelled(isCancelled)
        onProgress(ExtractProgress("Reading archive header…", 0, 0, 0L, 0L))

        val initial = fetchRange(sourceUrl, 0L, INITIAL_FETCH_BYTES - 1L, isCancelled)
        val header = PmtilesV3Codec.readHeader(initial)
        val rootRaw = sliceOrFetch(sourceUrl, initial, header.rootDirOffset, header.rootDirLength, isCancelled)
        val rootEntries = PmtilesV3Codec.decodeDirectory(rootRaw, header.internalCompression)
        val metadataRaw = sliceOrFetch(sourceUrl, initial, header.metadataOffset, header.metadataLength, isCancelled)

        val effMinZ = header.minZoom.coerceAtLeast(0)
        val effMaxZ = maxZoom.coerceIn(effMinZ, header.maxZoom)
        val requestedIds = PmtilesBboxPlanner.bboxTileIds(bbox, effMinZ, effMaxZ)

        onProgress(ExtractProgress("Resolving tile directory…", 0, requestedIds.size, 0L, 0L))
        val matched = resolveTiles(sourceUrl, header, rootEntries, requestedIds, isCancelled)
        if (matched.isEmpty()) throw IOException("No tiles found in selected region")

        val uniqueBlobs = LinkedHashMap<ByteSpan, Long>()
        val sortedBlobs = matched.values.distinct().sortedBy { it.start }
        var totalTileBytes = 0L
        for (blob in sortedBlobs) {
            uniqueBlobs[blob] = totalTileBytes
            totalTileBytes += blob.length
        }

        val outEntries = compactEntries(matched, uniqueBlobs)
        val builtDirs = PmtilesV3Codec.buildDirectories(outEntries, header.internalCompression)
        val actualMinZ = PmtilesV3Codec.tileIdToZxy(outEntries.first().tileId).z
        val actualMaxZ = PmtilesV3Codec.tileIdToZxy(outEntries.last().tileId + outEntries.last().runLength - 1L).z
        val outHeader = buildOutputHeader(
            header, bbox, actualMinZ, actualMaxZ,
            builtDirs.rootBytes.size.toLong(), metadataRaw.size.toLong(),
            builtDirs.leafBytes.size.toLong(), totalTileBytes,
            matched.size.toLong(), outEntries.size.toLong(), sortedBlobs.size.toLong(),
            isClustered(outEntries),
        )

        outputFile.parentFile?.mkdirs()
        val tmpFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
        try {
            BufferedOutputStream(FileOutputStream(tmpFile), 64 * 1024).use { out ->
                out.write(PmtilesV3Codec.writeHeader(outHeader))
                out.write(builtDirs.rootBytes)
                out.write(metadataRaw)
                out.write(builtDirs.leafBytes)
                streamTileBlobs(sourceUrl, header, sortedBlobs, totalTileBytes, out, isCancelled, onProgress)
                out.flush()
            }
            if (tmpFile.length() < PmtilesV3Codec.HEADER_SIZE) throw IOException("Extracted PMTiles archive is truncated")
            FileStoreRules.atomicReplace(tmpFile, outputFile)
            return ExtractResult(outputFile, matched.size, sortedBlobs.size, outputFile.length())
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        }
    }

    private fun streamTileBlobs(
        sourceUrl: String,
        header: Header,
        sortedBlobs: List<ByteSpan>,
        totalTileBytes: Long,
        out: BufferedOutputStream,
        isCancelled: () -> Boolean,
        onProgress: (ExtractProgress) -> Unit,
    ) {
        val batches = PmtilesBboxPlanner.coalesceRanges(sortedBlobs, maxGapBytes, maxBatchBytes)
        var downloaded = 0L; var completed = 0
        for (batch in batches) {
            checkNotCancelled(isCancelled)
            val expectedLen = (batch.endInclusive - batch.start + 1L).toInt()
            val payload = fetchRange(
                sourceUrl, header.tileDataOffset + batch.start, header.tileDataOffset + batch.endInclusive, isCancelled,
            )
            if (payload.size < expectedLen) throw IOException("Short tile batch: ${payload.size}/$expectedLen")
            for (span in batch.spans) {
                out.write(payload, (span.start - batch.start).toInt(), span.length)
                downloaded += span.length; completed++
            }
            onProgress(ExtractProgress("Downloading map tiles…", completed, sortedBlobs.size, downloaded, totalTileBytes))
        }
    }

    private fun resolveTiles(
        sourceUrl: String,
        header: Header,
        rootEntries: List<DirEntry>,
        requestedIds: LongArray,
        isCancelled: () -> Boolean,
    ): LinkedHashMap<Long, ByteSpan> {
        val result = LinkedHashMap<Long, ByteSpan>(requestedIds.size)
        var pendingLeaves = LinkedHashMap<ByteSpan, MutableList<Long>>()

        for (tileId in requestedIds) {
            val entry = PmtilesV3Codec.findEntry(rootEntries, tileId) ?: continue
            if (entry.runLength == 0) {
                pendingLeaves.getOrPut(ByteSpan(entry.offset, entry.length)) { ArrayList() }.add(tileId)
            } else {
                result[tileId] = ByteSpan(entry.offset, entry.length)
            }
        }

        var depth = 0
        while (pendingLeaves.isNotEmpty() && depth < MAX_LEAF_DEPTH) {
            val nextLeaves = LinkedHashMap<ByteSpan, MutableList<Long>>()
            val batches = PmtilesBboxPlanner.coalesceRanges(pendingLeaves.keys.toList(), maxGapBytes, maxBatchBytes)
            for (batch in batches) {
                checkNotCancelled(isCancelled)
                val expectedLen = (batch.endInclusive - batch.start + 1L).toInt()
                val data = fetchRange(
                    sourceUrl, header.leafDirsOffset + batch.start, header.leafDirsOffset + batch.endInclusive, isCancelled,
                )
                if (data.size < expectedLen) throw IOException("Short leaf batch: ${data.size}/$expectedLen")
                for (span in batch.spans) {
                    val rel = (span.start - batch.start).toInt()
                    val leafDir = PmtilesV3Codec.decodeDirectory(
                        data.copyOfRange(rel, rel + span.length), header.internalCompression,
                    )
                    for (tileId in pendingLeaves[span].orEmpty()) {
                        val hit = PmtilesV3Codec.findEntry(leafDir, tileId) ?: continue
                        if (hit.runLength == 0) {
                            nextLeaves.getOrPut(ByteSpan(hit.offset, hit.length)) { ArrayList() }.add(tileId)
                        } else {
                            result[tileId] = ByteSpan(hit.offset, hit.length)
                        }
                    }
                }
            }
            pendingLeaves = nextLeaves
            depth++
        }
        return result
    }

    private fun sliceOrFetch(
        url: String, initial: ByteArray, offset: Long, length: Long, isCancelled: () -> Boolean,
    ): ByteArray {
        if (length == 0L) return ByteArray(0)
        val end = offset + length
        return if (end <= initial.size.toLong()) {
            initial.copyOfRange(offset.toInt(), end.toInt())
        } else {
            fetchRange(url, offset, end - 1L, isCancelled)
        }
    }

    private fun fetchRange(url: String, start: Long, endInclusive: Long, isCancelled: () -> Boolean): ByteArray =
        if (fetcher is PmtilesBboxPlanner.HttpRangeFetcher) {
            fetcher.fetchRangeCancellable(url, start, endInclusive, isCancelled)
        } else {
            fetcher.fetchRange(url, start, endInclusive)
        }

    private fun compactEntries(matched: Map<Long, ByteSpan>, localOffsets: Map<ByteSpan, Long>): List<DirEntry> {
        val entries = ArrayList<DirEntry>(matched.size)
        for (id in matched.keys.sorted()) {
            val span = matched.getValue(id)
            val localOff = localOffsets.getValue(span)
            val prev = entries.lastOrNull()
            if (prev != null && prev.tileId + prev.runLength == id &&
                prev.offset == localOff && prev.length == span.length
            ) {
                entries[entries.lastIndex] = prev.copy(runLength = prev.runLength + 1)
            } else {
                entries.add(DirEntry(id, localOff, span.length, 1))
            }
        }
        return entries
    }

    private fun isClustered(entries: List<DirEntry>): Boolean {
        if (entries.isEmpty()) return true
        if (entries[0].offset != 0L) return false
        var maxEnd = entries[0].length.toLong()
        for (i in 1 until entries.size) {
            val e = entries[i]
            if (e.offset == maxEnd) maxEnd += e.length else if (e.offset > maxEnd) return false
        }
        return true
    }

    private fun buildOutputHeader(
        src: Header, bbox: BBox, minZ: Int, maxZ: Int,
        rootLen: Long, metaLen: Long, leafLen: Long, tileLen: Long,
        addressed: Long, entries: Long, blobs: Long, clustered: Boolean,
    ): Header {
        val rootOff = PmtilesV3Codec.HEADER_SIZE.toLong()
        val metaOff = rootOff + rootLen
        val leafOff = metaOff + metaLen
        return Header(
            rootOff, rootLen, metaOff, metaLen, leafOff, leafLen, leafOff + leafLen, tileLen,
            addressed, entries, blobs, clustered, src.internalCompression, src.tileCompression,
            src.tileType, minZ, maxZ, bbox.west, bbox.south, bbox.east, bbox.north,
            ((minZ + maxZ) / 2).coerceIn(minZ, maxZ),
            (bbox.west + bbox.east) / 2.0, (bbox.south + bbox.north) / 2.0,
        )
    }

    private fun checkNotCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw CancellationException("PMTiles extraction cancelled")
    }

    companion object {
        const val DEFAULT_MAX_ZOOM = 14
        const val INITIAL_FETCH_BYTES = 16_384L
        private const val MAX_LEAF_DEPTH = 3
    }
}
