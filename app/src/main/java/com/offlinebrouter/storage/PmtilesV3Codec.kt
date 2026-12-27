package com.offlinebrouter.storage

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-JVM PMTiles v3 binary codec: 127-byte header, Hilbert curve (z,x,y) <-> tileId,
 * varint/gzip directory encoding/decoding, and automatic leaf directory splitting.
 */
object PmtilesV3Codec {

    const val HEADER_SIZE = 127
    const val MAX_ROOT_DIR_BYTES = 16_257
    const val MAX_GZIP_DECOMPRESS_BYTES = 16 * 1024 * 1024
    const val VERSION_3 = 3
    const val COMPRESSION_UNKNOWN = 0
    const val COMPRESSION_NONE = 1
    const val COMPRESSION_GZIP = 2
    const val TILE_TYPE_MVT = 1

    private val MAGIC = "PMTiles".toByteArray(Charsets.US_ASCII)
    private val TZ_VALUES = LongArray(27).also { arr ->
        var acc = 0L
        for (z in arr.indices) {
            arr[z] = acc
            val side = 1L shl z
            acc += side * side
        }
    }

    data class Header(
        val rootDirOffset: Long, val rootDirLength: Long,
        val metadataOffset: Long, val metadataLength: Long,
        val leafDirsOffset: Long, val leafDirsLength: Long,
        val tileDataOffset: Long, val tileDataLength: Long,
        val addressedTilesCount: Long, val tileEntriesCount: Long, val tileContentsCount: Long,
        val clustered: Boolean, val internalCompression: Int, val tileCompression: Int,
        val tileType: Int, val minZoom: Int, val maxZoom: Int,
        val minLon: Double, val minLat: Double, val maxLon: Double, val maxLat: Double,
        val centerZoom: Int, val centerLon: Double, val centerLat: Double,
    )

    data class DirEntry(val tileId: Long, val offset: Long, val length: Int, val runLength: Int)
    data class TileCoord(val z: Int, val x: Int, val y: Int)
    data class BuiltDirectories(val rootBytes: ByteArray, val leafBytes: ByteArray)

    fun isValidHeaderMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return false
        return (bytes[7].toInt() and 0xFF) == VERSION_3
    }

    fun readHeader(bytes: ByteArray): Header {
        require(bytes.size >= HEADER_SIZE) { "PMTiles header requires $HEADER_SIZE bytes" }
        require(isValidHeaderMagic(bytes)) { "Not a valid PMTiles v3 archive" }
        val b = ByteBuffer.wrap(bytes, 0, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.position(8)
        return Header(
            b.long, b.long, b.long, b.long, b.long, b.long, b.long, b.long,
            b.long, b.long, b.long, b.get().toInt() == 1,
            b.get().toInt() and 0xFF, b.get().toInt() and 0xFF, b.get().toInt() and 0xFF,
            b.get().toInt() and 0xFF, b.get().toInt() and 0xFF,
            b.int / 1e7, b.int / 1e7, b.int / 1e7, b.int / 1e7,
            b.get().toInt() and 0xFF, b.int / 1e7, b.int / 1e7,
        )
    }

    fun writeHeader(h: Header): ByteArray {
        val out = ByteArray(HEADER_SIZE)
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(MAGIC); put(VERSION_3.toByte())
            putLong(h.rootDirOffset); putLong(h.rootDirLength)
            putLong(h.metadataOffset); putLong(h.metadataLength)
            putLong(h.leafDirsOffset); putLong(h.leafDirsLength)
            putLong(h.tileDataOffset); putLong(h.tileDataLength)
            putLong(h.addressedTilesCount); putLong(h.tileEntriesCount); putLong(h.tileContentsCount)
            put(if (h.clustered) 1 else 0)
            put(h.internalCompression.toByte()); put(h.tileCompression.toByte())
            put(h.tileType.toByte()); put(h.minZoom.toByte()); put(h.maxZoom.toByte())
            putInt((h.minLon * 1e7).roundToInt()); putInt((h.minLat * 1e7).roundToInt())
            putInt((h.maxLon * 1e7).roundToInt()); putInt((h.maxLat * 1e7).roundToInt())
            put(h.centerZoom.toByte())
            putInt((h.centerLon * 1e7).roundToInt()); putInt((h.centerLat * 1e7).roundToInt())
        }
        return out
    }

    fun zxyToTileId(z: Int, x: Int, y: Int): Long {
        require(z in 0..26) { "Zoom out of range: $z" }
        val n = 1L shl z
        require(x in 0 until n && y in 0 until n) { "Tile ($z/$x/$y) out of bounds" }
        var tx = x.toLong()
        var ty = y.toLong()
        var d = 0L
        var s = n / 2L
        while (s > 0L) {
            val rx = if ((tx and s) != 0L) 1L else 0L
            val ry = if ((ty and s) != 0L) 1L else 0L
            d += s * s * ((3L * rx) xor ry)
            if (ry == 0L) {
                if (rx == 1L) { tx = s - 1L - tx; ty = s - 1L - ty }
                val tmp = tx; tx = ty; ty = tmp
            }
            s /= 2L
        }
        return TZ_VALUES[z] + d
    }

    fun tileIdToZxy(tileId: Long): TileCoord {
        require(tileId >= 0L) { "Negative tileId: $tileId" }
        for (z in TZ_VALUES.indices) {
            val side = 1L shl z; val base = TZ_VALUES[z]
            if (tileId < base + side * side) {
                var pos = tileId - base; var tx = 0L; var ty = 0L; var s = 1L
                while (s < side) {
                    val rx = 1L and (pos ushr 1); val ry = 1L and (pos xor rx)
                    if (ry == 0L) {
                        if (rx == 1L) { tx = s - 1L - tx; ty = s - 1L - ty }
                        val tmp = tx; tx = ty; ty = tmp
                    }
                    tx += s * rx; ty += s * ry; pos = pos ushr 2; s = s shl 1
                }
                return TileCoord(z, tx.toInt(), ty.toInt())
            }
        }
        throw IllegalArgumentException("tileId out of range: $tileId")
    }

    fun decodeDirectory(raw: ByteArray, compression: Int): List<DirEntry> {
        val data = when (compression) {
            COMPRESSION_NONE, COMPRESSION_UNKNOWN -> raw
            COMPRESSION_GZIP -> gzipDecompress(raw)
            else -> throw IllegalArgumentException("Unsupported PMTiles compression: $compression")
        }
        val pos = IntArray(1)
        val n = readVarint(data, pos).toInt()
        if (n == 0) return emptyList()

        val tileIds = LongArray(n)
        var lastId = 0L
        for (i in 0 until n) { lastId += readVarint(data, pos); tileIds[i] = lastId }
        val runs = IntArray(n) { readVarint(data, pos).toInt() }
        val lengths = IntArray(n) { readVarint(data, pos).toInt() }
        val offsets = LongArray(n)
        for (i in 0 until n) {
            val v = readVarint(data, pos)
            require(i > 0 || v > 0L) { "Invalid PMTiles v3 directory: offset=0 at entry 0" }
            offsets[i] = if (v == 0L) offsets[i - 1] + lengths[i - 1] else v - 1L
        }
        return List(n) { i -> DirEntry(tileIds[i], offsets[i], lengths[i], runs[i]) }
    }

    fun encodeDirectory(entries: List<DirEntry>, compression: Int = COMPRESSION_GZIP): ByteArray {
        val baos = ByteArrayOutputStream(entries.size * 8 + 16)
        writeVarint(baos, entries.size.toLong())
        var lastId = 0L
        for (e in entries) {
            require(e.tileId >= lastId) { "Directory entries must be sorted by tileId" }
            writeVarint(baos, e.tileId - lastId)
            lastId = e.tileId
        }
        for (e in entries) writeVarint(baos, e.runLength.toLong())
        for (e in entries) writeVarint(baos, e.length.toLong())
        var nextByte = 0L
        for (i in entries.indices) {
            val e = entries[i]
            writeVarint(baos, if (i > 0 && e.offset == nextByte) 0L else e.offset + 1L)
            nextByte = e.offset + e.length
        }
        val raw = baos.toByteArray()
        return if (compression == COMPRESSION_GZIP) gzipCompress(raw) else raw
    }

    fun buildDirectories(entries: List<DirEntry>, compression: Int = COMPRESSION_GZIP): BuiltDirectories {
        val singleRoot = encodeDirectory(entries, compression)
        if (singleRoot.size <= MAX_ROOT_DIR_BYTES) return BuiltDirectories(singleRoot, ByteArray(0))

        var leafSize = max(4096, entries.size / 1000)
        while (true) {
            val leavesBaos = ByteArrayOutputStream()
            val rootEntries = ArrayList<DirEntry>()
            var idx = 0
            while (idx < entries.size) {
                val end = minOf(idx + leafSize, entries.size)
                val slice = entries.subList(idx, end)
                val encodedLeaf = encodeDirectory(slice, compression)
                rootEntries.add(DirEntry(slice[0].tileId, leavesBaos.size().toLong(), encodedLeaf.size, 0))
                leavesBaos.write(encodedLeaf)
                idx = end
            }
            val rootBytes = encodeDirectory(rootEntries, compression)
            if (rootBytes.size <= MAX_ROOT_DIR_BYTES || leafSize >= entries.size) {
                return BuiltDirectories(rootBytes, leavesBaos.toByteArray())
            }
            leafSize = (leafSize * 1.5).toInt()
        }
    }

    fun findEntry(entries: List<DirEntry>, tileId: Long): DirEntry? {
        var lo = 0
        var hi = entries.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val e = entries[mid]
            when {
                tileId < e.tileId -> hi = mid - 1
                tileId > e.tileId -> lo = mid + 1
                else -> return e
            }
        }
        if (hi < 0) return null
        val prev = entries[hi]
        return if (prev.runLength == 0 || tileId < prev.tileId + prev.runLength) prev else null
    }

    fun gzipCompress(data: ByteArray): ByteArray = ByteArrayOutputStream().also { baos ->
        GZIPOutputStream(baos).use { it.write(data) }
    }.toByteArray()

    fun gzipDecompress(data: ByteArray, maxBytes: Int = MAX_GZIP_DECOMPRESS_BYTES): ByteArray =
        readGzipBounded(data, maxBytes)

    private fun readVarint(buf: ByteArray, pos: IntArray): Long {
        var result = 0L; var shift = 0
        while (pos[0] < buf.size) {
            require(shift < 64) { "Varint overflow in PMTiles directory" }
            val b = buf[pos[0]++].toInt() and 0xFF
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        throw IllegalArgumentException("Truncated varint in PMTiles directory")
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v >= 0x80L) { out.write(((v and 0x7FL) or 0x80L).toInt()); v = v ushr 7 }
        out.write(v.toInt())
    }
}
