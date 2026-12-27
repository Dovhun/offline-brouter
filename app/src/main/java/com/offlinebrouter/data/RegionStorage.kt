package com.offlinebrouter.data

import android.content.Context
import com.offlinebrouter.server.LocalHttpServer
import com.offlinebrouter.server.RangeFileResponder
import com.offlinebrouter.storage.FileStore
import com.offlinebrouter.storage.FileStore.TileSlot
import com.offlinebrouter.storage.FileStoreRules
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import com.offlinebrouter.storage.PmtilesV3Codec
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/**
 * Manages multi-region PMTiles archives in filesDir/maps/regions/<regionId>.pmtiles while keeping
 * backwards compatibility with legacy base.pmtiles and SAF-imported base archives.
 */
class RegionStorage(
    context: Context,
    private val fileStore: FileStore,
) {
    data class InstalledRegion(
        val regionId: String,
        val file: File,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val bbox: BBox?,
        val minZoom: Int,
        val maxZoom: Int,
    )

    val regionsDir: File = File(context.filesDir, "maps/regions").also { it.mkdirs() }

    fun isValidRegionId(regionId: String): Boolean = SAFE_REGION_ID.matches(regionId)

    fun regionFile(regionId: String): File {
        require(isValidRegionId(regionId)) { "Invalid regionId: $regionId" }
        regionsDir.mkdirs()
        return File(regionsDir, "$regionId.pmtiles")
    }

    fun listInstalledRegions(): List<InstalledRegion> {
        val files = regionsDir.listFiles { f ->
            f.isFile && f.name.endsWith(".pmtiles") && f.length() > 0L
        }.orEmpty()
        return files.mapNotNull { file ->
            val id = file.name.removeSuffix(".pmtiles")
            if (!isValidRegionId(id)) return@mapNotNull null
            inspectArchiveFile(id, file)
        }.sortedBy { it.regionId }
    }

    fun getInstalledRegion(regionId: String): InstalledRegion? {
        if (!isValidRegionId(regionId)) return null
        val file = File(regionsDir, "$regionId.pmtiles")
        if (!file.isFile || file.length() <= 0L) return null
        return inspectArchiveFile(regionId, file)
    }

    fun deleteRegion(regionId: String): Boolean {
        if (!isValidRegionId(regionId)) return false
        val file = File(regionsDir, "$regionId.pmtiles")
        File(regionsDir, "$regionId.pmtiles.tmp").delete()
        return file.delete()
    }

    fun openRegionSource(regionId: String): RangeFileResponder.ByteRangeSource? {
        if (!isValidRegionId(regionId)) return null
        val file = RangeFileResponder.resolveSafeFile(regionsDir, "$regionId.pmtiles") ?: return null
        return RangeFileResponder.FileByteRangeSource(file)
    }

    fun hasAnyBaseMap(): Boolean =
        listInstalledRegions().isNotEmpty() || fileStore.getTileSlotStatus(TileSlot.BASE) != null

    fun buildManifestJson(origin: String = DEFAULT_ORIGIN): String {
        val archives = JSONArray()
        for (region in listInstalledRegions()) {
            archives.put(
                archiveJson(
                    id = region.regionId,
                    url = "$origin/pmtiles/region/${region.regionId}.pmtiles",
                    sizeBytes = region.sizeBytes,
                    minZoom = region.minZoom,
                    maxZoom = region.maxZoom,
                    bbox = region.bbox,
                    lastModified = region.lastModifiedMs,
                    isLegacy = false,
                ),
            )
        }
        val legacySource = fileStore.openTileSource(TileSlot.BASE.fileName)
        if (legacySource != null && legacySource.length > 0L) {
            val header = readHeaderFromSource(legacySource)
            val bbox = header?.let { validBBoxOrNull(it.minLon, it.minLat, it.maxLon, it.maxLat) }
            archives.put(
                archiveJson(
                    id = LEGACY_BASE_ID,
                    url = "$origin/tiles/${TileSlot.BASE.fileName}",
                    sizeBytes = legacySource.length,
                    minZoom = header?.minZoom ?: 0,
                    maxZoom = header?.maxZoom ?: 15,
                    bbox = bbox,
                    lastModified = legacySource.etag.hashCode().toLong() and 0x7FFFFFFFL,
                    isLegacy = true,
                ),
            )
        }
        return JSONObject().apply {
            put("version", 1)
            put("archives", archives)
        }.toString()
    }

    private fun inspectArchiveFile(id: String, file: File): InstalledRegion {
        val header = readHeaderFromFile(file)
        val bbox = header?.let { validBBoxOrNull(it.minLon, it.minLat, it.maxLon, it.maxLat) }
            ?: UkraineRegionsCatalog.findById(id)?.bbox
        return InstalledRegion(
            regionId = id,
            file = file,
            sizeBytes = file.length(),
            lastModifiedMs = file.lastModified(),
            bbox = bbox,
            minZoom = header?.minZoom ?: 0,
            maxZoom = header?.maxZoom ?: 15,
        )
    }

    private fun readHeaderFromFile(file: File): PmtilesV3Codec.Header? = runCatching {
        if (file.length() < PmtilesV3Codec.HEADER_SIZE) return null
        val buf = ByteArray(PmtilesV3Codec.HEADER_SIZE)
        FileInputStream(file).use { input ->
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) return null
                off += n
            }
        }
        if (!FileStoreRules.isValidPmtilesV3Header(buf)) return null
        PmtilesV3Codec.readHeader(buf)
    }.getOrNull()

    private fun readHeaderFromSource(source: RangeFileResponder.ByteRangeSource): PmtilesV3Codec.Header? = runCatching {
        if (source.length < PmtilesV3Codec.HEADER_SIZE) return null
        val buf = ByteArray(PmtilesV3Codec.HEADER_SIZE)
        source.openRange(0L, PmtilesV3Codec.HEADER_SIZE.toLong()).use { input ->
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) return null
                off += n
            }
        }
        if (!FileStoreRules.isValidPmtilesV3Header(buf)) return null
        PmtilesV3Codec.readHeader(buf)
    }.getOrNull()

    private fun validBBoxOrNull(west: Double, south: Double, east: Double, north: Double): BBox? =
        runCatching { BBox(west, south, east, north) }.getOrNull()

    private fun archiveJson(
        id: String,
        url: String,
        sizeBytes: Long,
        minZoom: Int,
        maxZoom: Int,
        bbox: BBox?,
        lastModified: Long,
        isLegacy: Boolean,
    ): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("sizeBytes", sizeBytes)
        put("minZoom", minZoom)
        put("maxZoom", maxZoom)
        put("lastModified", lastModified)
        put("legacy", isLegacy)
        if (bbox != null) {
            put("bounds", JSONArray().put(bbox.west).put(bbox.south).put(bbox.east).put(bbox.north))
        }
    }

    companion object {
        const val LEGACY_BASE_ID = "legacy_base"
        private const val DEFAULT_ORIGIN = "http://${LocalHttpServer.BIND_HOST}:${LocalHttpServer.DEFAULT_PORT}"
        private val SAFE_REGION_ID = Regex("^[a-z0-9_]{2,48}$")

        fun formatBytes(bytes: Long): String = when {
            bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
            bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
