package com.offlinebrouter.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.offlinebrouter.server.RangeFileResponder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Manages local/SAF .pmtiles maps (zero-copy HTTP 206 via persisted SAF URI or
 * getExternalFilesDir("tiles")) and custom .brf profiles with bundled-profile protection.
 */
class FileStore(
    private val context: Context,
    private val profilesDir: File,
) {
    enum class TileSlot(val fileName: String, val prefUri: String, val prefName: String) {
        BASE("base.pmtiles", "saf_base_uri", "saf_base_name"),
        CONTOURS("contours.pmtiles", "saf_contours_uri", "saf_contours_name");

        companion object {
            fun fromFileName(name: String): TileSlot? = entries.firstOrNull { it.fileName == name }
        }
    }

    data class TileSlotStatus(val displayName: String, val sizeBytes: Long, val isSaf: Boolean)
    data class ProfileInfo(val name: String, val fileName: String, val isBundled: Boolean)

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    var hasExtraBaseMaps: () -> Boolean = { false }
    val managedTilesDir: File =
        (context.getExternalFilesDir("tiles") ?: File(context.filesDir, "tiles")).also { it.mkdirs() }

    fun managedTileFile(slot: TileSlot): File = File(managedTilesDir, slot.fileName)

    fun setManagedTileActive(slot: TileSlot) {
        prefs.edit().remove(slot.prefUri).remove(slot.prefName).apply()
    }

    fun clearTileSlot(slot: TileSlot) {
        prefs.edit().remove(slot.prefUri).remove(slot.prefName).apply()
        managedTileFile(slot).delete()
    }

    fun importPmtilesFromSaf(slot: TileSlot, uri: Uri): Result<TileSlotStatus> = runCatching {
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val header = ByteArray(PmtilesV3Codec.HEADER_SIZE)
        val count = context.contentResolver.openInputStream(uri)?.use { readFully(it, header) }
            ?: throw IOException("Cannot open selected file")
        require(count >= 8 && FileStoreRules.isValidPmtilesV3Header(header)) {
            "Selected file is not a valid PMTiles v3 archive"
        }
        val (displayName, size) = queryDisplayNameAndSize(uri)
        require(size > 0L) { "Selected PMTiles file is empty or unreadable" }

        managedTileFile(slot).delete()
        prefs.edit().putString(slot.prefUri, uri.toString()).putString(slot.prefName, displayName).apply()
        TileSlotStatus(displayName, size, isSaf = true)
    }

    fun hasAnyBaseMap(): Boolean = getTileSlotStatus(TileSlot.BASE) != null || hasExtraBaseMaps()

    fun getTileSlotStatus(slot: TileSlot): TileSlotStatus? {
        val safUriStr = prefs.getString(slot.prefUri, null)
        if (!safUriStr.isNullOrBlank()) {
            val size = querySizeViaFd(Uri.parse(safUriStr))
            if (size > 0L) {
                return TileSlotStatus(prefs.getString(slot.prefName, null) ?: slot.fileName, size, true)
            }
        }
        val local = managedTileFile(slot)
        return if (local.isFile && local.length() > 0L) TileSlotStatus(local.name, local.length(), false) else null
    }

    fun openTileSource(fileName: String): RangeFileResponder.ByteRangeSource? {
        val slot = TileSlot.fromFileName(fileName) ?: return null
        val safUriStr = prefs.getString(slot.prefUri, null)
        if (!safUriStr.isNullOrBlank()) {
            val uri = Uri.parse(safUriStr)
            val size = querySizeViaFd(uri)
            if (size > 0L) return SafByteRangeSource(context, uri, size, "\"saf-${uri.hashCode()}-$size\"")
        }
        val file = managedTileFile(slot)
        return if (file.isFile && file.length() > 0L) RangeFileResponder.FileByteRangeSource(file) else null
    }

    fun importBrfFromSaf(uri: Uri): Result<ProfileInfo> = runCatching {
        val (rawName, _) = queryDisplayNameAndSize(uri)
        val safeName = FileStoreRules.sanitizeBrfFileName(rawName)
            ?: throw IllegalArgumentException("Invalid or reserved profile filename: $rawName")
        val bytes = context.contentResolver.openInputStream(uri)?.use {
            readBounded(it, FileStoreRules.MAX_BRF_BYTES + 1)
        } ?: throw IOException("Cannot open selected profile")
        val text = FileStoreRules.validateBrfContent(bytes)

        profilesDir.mkdirs()
        val target = File(profilesDir, safeName)
        val tmp = File(profilesDir, "$safeName.tmp")
        tmp.writeText(text, StandardCharsets.UTF_8)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        ProfileInfo(safeName.removeSuffix(".brf"), safeName, isBundled = false)
    }

    fun listProfiles(): List<ProfileInfo> {
        val bundled = FileStoreRules.BUNDLED_PROFILES.map { ProfileInfo(it, "$it.brf", true) }
        val bundledSet = FileStoreRules.BUNDLED_PROFILES.toSet()
        val userFiles = profilesDir.listFiles { f ->
            f.isFile && f.name.endsWith(".brf") && f.name.removeSuffix(".brf").lowercase() !in bundledSet
        }.orEmpty()
        val custom = userFiles
            .map { ProfileInfo(it.name.removeSuffix(".brf"), it.name, false) }
            .sortedBy { it.name.lowercase() }
        return bundled + custom
    }

    fun deleteUserProfile(profileName: String): Boolean {
        if (!FileStoreRules.canDeleteProfile(profileName)) return false
        val fileName = if (profileName.endsWith(".brf")) profileName else "$profileName.brf"
        return RangeFileResponder.resolveSafeFile(profilesDir, fileName)?.delete() ?: false
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "imported"
        var size = -1L
        context.contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null,
        )?.use { c ->
            if (c.moveToFirst()) {
                val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nIdx >= 0 && !c.isNull(nIdx)) name = c.getString(nIdx)
                if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
            }
        }
        if (size <= 0L) size = querySizeViaFd(uri)
        return name to size
    }

    private fun querySizeViaFd(uri: Uri): Long = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            if (pfd.statSize > 0L) pfd.statSize else FileInputStream(pfd.fileDescriptor).channel.size()
        } ?: -1L
    }.getOrDefault(-1L)

    private fun readFully(input: InputStream, dest: ByteArray): Int {
        var total = 0
        while (total < dest.size) {
            val r = input.read(dest, total, dest.size - total)
            if (r < 0) break
            total += r
        }
        return total
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val r = input.read(buf, 0, min(buf.size, maxBytes - total))
            if (r < 0) break
            out.write(buf, 0, r)
            total += r
        }
        return out.toByteArray()
    }

    private class SafByteRangeSource(
        private val context: Context,
        private val uri: Uri,
        override val length: Long,
        override val etag: String,
    ) : RangeFileResponder.ByteRangeSource {
        override fun openRange(offset: Long, length: Long): InputStream {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IOException("Unable to open SAF URI")
            return try {
                val fis = FileInputStream(pfd.fileDescriptor)
                BoundedChannelInputStream(pfd, fis, fis.channel, offset, length)
            } catch (t: Throwable) {
                runCatching { pfd.close() }
                throw t
            }
        }
    }

    private class BoundedChannelInputStream(
        private val pfd: ParcelFileDescriptor,
        private val fis: FileInputStream,
        private val channel: FileChannel,
        private var pos: Long,
        private var remaining: Long,
    ) : InputStream() {
        private val closed = AtomicBoolean(false)

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) == 1) one[0].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining <= 0L) return -1
            val n = channel.read(ByteBuffer.wrap(b, off, min(len.toLong(), remaining).toInt()), pos)
            if (n > 0) { pos += n; remaining -= n }
            return n
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                runCatching { fis.close() }
                runCatching { pfd.close() }
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "offline_brouter_files"
    }
}
