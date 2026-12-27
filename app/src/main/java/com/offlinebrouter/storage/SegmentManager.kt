package com.offlinebrouter.storage

import android.content.Context
import com.offlinebrouter.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Manages local BRouter storage: seeds bundled authentic profiles + lookups.dat,
 * lists/deletes .rd5 routing segments, and resumably/atomically downloads tiles from brouter.de.
 */
class SegmentManager(private val context: Context) {

    data class SegmentInfo(val name: String, val sizeBytes: Long)

    val brouterRootDir: File = File(context.filesDir, "brouter")
    val segmentsDir: File = File(brouterRootDir, "segments4")
    val profilesDir: File = File(brouterRootDir, "profiles2")
    val tilesDir: File = File(context.filesDir, "tiles")

    @Synchronized
    fun ensureSeeded() {
        segmentsDir.mkdirs()
        profilesDir.mkdirs()
        File(profilesDir, "custom").mkdirs()
        tilesDir.mkdirs()

        val prefs = context.getSharedPreferences(SEED_PREFS_NAME, Context.MODE_PRIVATE)
        val versionChanged = prefs.getInt(KEY_SEEDED_VERSION, -1) != BuildConfig.VERSION_CODE

        val assetFiles = context.assets.list(ASSET_PROFILES_DIR) ?: return
        for (fileName in assetFiles) {
            val target = File(profilesDir, fileName)
            if (!versionChanged && target.isFile && target.length() > 0L) continue
            val tmp = File(profilesDir, "$fileName.tmp")
            context.assets.open("$ASSET_PROFILES_DIR/$fileName").use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output) }
            }
            FileStoreRules.atomicReplace(tmp, target)
        }
        if (versionChanged) {
            prefs.edit().putInt(KEY_SEEDED_VERSION, BuildConfig.VERSION_CODE).apply()
        }
    }

    fun listInstalledSegments(): List<SegmentInfo> {
        val files = segmentsDir.listFiles { file ->
            file.isFile && SegmentTileMath.isValidTileName(file.name)
        } ?: return emptyList()
        return files
            .map { SegmentInfo(it.name, it.length()) }
            .sortedBy { it.name }
    }

    fun isInstalled(tileName: String): Boolean {
        if (!SegmentTileMath.isValidTileName(tileName)) return false
        return File(segmentsDir, tileName).let { it.isFile && it.length() > 0L }
    }

    fun deleteSegment(tileName: String): Boolean {
        if (!SegmentTileMath.isValidTileName(tileName)) return false
        return File(segmentsDir, tileName).delete()
    }

    suspend fun downloadSegment(
        tileName: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<SegmentInfo> = withContext(Dispatchers.IO) {
        if (!SegmentTileMath.isValidTileName(tileName)) {
            return@withContext Result.failure(IllegalArgumentException("Invalid tile name: $tileName"))
        }
        segmentsDir.mkdirs()
        val target = File(segmentsDir, tileName)
        try {
            val finalSize = ResumableFileDownloader.downloadWithResume(
                url = "$SEGMENTS_BASE_URL$tileName",
                targetFile = target,
                onProgress = onProgress,
                notFoundMessage = "Tile $tileName not found on brouter.de (ocean or unmapped area)",
            )
            Result.success(SegmentInfo(tileName, finalSize))
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    companion object {
        const val SEGMENTS_BASE_URL = "https://brouter.de/brouter/segments4/"
        private const val ASSET_PROFILES_DIR = "brouter/profiles2"
        private const val SEED_PREFS_NAME = "offline_brouter_seed"
        private const val KEY_SEEDED_VERSION = "seeded_version_code"
    }
}
