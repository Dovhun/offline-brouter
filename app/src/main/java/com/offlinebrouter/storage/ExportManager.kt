package com.offlinebrouter.storage

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.garmin.fit.Sport
import com.offlinebrouter.fit.FitCourseEncoder
import com.offlinebrouter.fit.GeoJsonRouteParser
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Encodes active routes to Garmin .fit (or .gpx fallback), saves to SAF URIs,
 * and constructs FileProvider ACTION_SEND share intents (offline Garmin Explore / USB-OTG).
 */
class ExportManager(private val context: Context) {

    data class PendingRoute(
        val name: String,
        val profile: String,
        val geoJson: String,
        val gpx: String,
    )

    @Volatile
    var pendingRoute: PendingRoute? = null

    @Volatile
    var pendingFitUpload: EncodedCourse? = null

    @Volatile
    var pendingSaveCourse: EncodedCourse? = null

    data class EncodedCourse(
        val fileName: String,
        val courseName: String,
        val bytes: ByteArray,
        val pointCount: Int,
        val turnCount: Int,
        val distanceMeters: Double,
        val ascentMeters: Double,
    )

    private val exportDir = File(context.cacheDir, "exports")

    fun encodeFitCourse(
        geoJson: String,
        courseName: String,
        profileName: String?,
        sportOverride: Sport? = null,
    ): EncodedCourse {
        val parsed = GeoJsonRouteParser.parse(geoJson, fallbackName = courseName.ifBlank { "Course" })
        val sanitized = FitCourseEncoder.sanitizeCourseName(courseName.ifBlank { parsed.name }, parsed)
        val bytes = FitCourseEncoder.encode(
            route = parsed,
            profileName = profileName,
            sportOverride = sportOverride,
            courseNameOverride = courseName.ifBlank { parsed.name },
        )
        val safeFile = "${sanitized.replace(SAFE_FILE_CHARS, "_")}.fit"
        return EncodedCourse(
            fileName = safeFile,
            courseName = sanitized,
            bytes = bytes,
            pointCount = parsed.points.size,
            turnCount = minOf(parsed.turnCues.size, FitCourseEncoder.MAX_COURSE_POINTS),
            distanceMeters = parsed.totalDistanceMeters,
            ascentMeters = parsed.totalAscentMeters,
        )
    }

    fun writeBytesToUri(uri: Uri, bytes: ByteArray) {
        context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw IOException("Cannot write to selected location")
    }

    fun writeExportFile(fileName: String, bytes: ByteArray, requiredExtension: String? = null): File {
        exportDir.mkdirs()
        pruneOldExports()
        var cleanName = fileName.substringAfterLast('/').substringAfterLast('\\')
            .replace(SAFE_FILE_CHARS, "_").ifBlank { "course" }
        if (!requiredExtension.isNullOrBlank()) {
            val ext = if (requiredExtension.startsWith('.')) requiredExtension else ".$requiredExtension"
            if (!cleanName.endsWith(ext, ignoreCase = true)) cleanName += ext
        }
        val file = File(exportDir, cleanName)
        file.writeBytes(bytes)
        return file
    }

    fun buildOpenWithIntent(file: File, mimeType: String, targetPackage: String? = null): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (!targetPackage.isNullOrBlank()) setPackage(targetPackage)
        }
    }

    fun openInGarminConnectOrChooser(
        hostContext: Context,
        file: File,
        mimeType: String = MIME_FIT,
        chooserTitle: String = "Open course with",
    ) {
        try {
            hostContext.startActivity(buildOpenWithIntent(file, mimeType, GARMIN_CONNECT_PACKAGE))
        } catch (_: ActivityNotFoundException) {
            val fallback = buildOpenWithIntent(file, mimeType, targetPackage = null)
            val chooser = Intent.createChooser(fallback, chooserTitle).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            hostContext.startActivity(chooser)
        }
    }

    fun writeAndCreateShareIntent(fileName: String, bytes: ByteArray, mimeType: String): Intent {
        val defaultExt = if (mimeType == MIME_GPX) ".gpx" else ".fit"
        val file = writeExportFile(fileName, bytes, requiredExtension = if ('.' in fileName) null else defaultExt)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun createGpxShareIntent(courseName: String, gpxXml: String, fallbackRoute: GeoJsonRouteParser.ParsedRoute?): Intent {
        val xml = gpxXml.ifBlank {
            val route = fallbackRoute ?: throw IllegalStateException("No route available for GPX export")
            buildGpxXml(courseName.ifBlank { route.name }, route)
        }
        val base = FitCourseEncoder.transliterateToAscii(courseName).ifBlank { "course" }
            .replace(SAFE_FILE_CHARS, "_")
        return writeAndCreateShareIntent("$base.gpx", xml.toByteArray(StandardCharsets.UTF_8), MIME_GPX)
    }

    fun buildGpxXml(name: String, route: GeoJsonRouteParser.ParsedRoute): String {
        val escName = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return buildString(route.points.size * 64 + 256) {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<gpx version=\"1.1\" creator=\"OfflineBRouter\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            append("  <trk><name>").append(escName).append("</name><trkseg>\n")
            for (pt in route.points) {
                append(
                    String.format(
                        Locale.US,
                        "    <trkpt lat=\"%.6f\" lon=\"%.6f\"><ele>%.1f</ele></trkpt>\n",
                        pt.lat, pt.lon, pt.elevationMeters,
                    ),
                )
            }
            append("  </trkseg></trk>\n</gpx>\n")
        }
    }

    private fun pruneOldExports() {
        val files = exportDir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        if (files.size > MAX_CACHED_EXPORTS) files.drop(MAX_CACHED_EXPORTS).forEach { it.delete() }
    }

    companion object {
        const val MIME_FIT = "application/octet-stream"
        const val MIME_GPX = "application/gpx+xml"
        const val GARMIN_CONNECT_PACKAGE = "com.garmin.android.apps.connectmobile"
        const val GARMIN_EXPLORE_PACKAGE = "com.garmin.android.apps.explore"
        private const val MAX_CACHED_EXPORTS = 10
        private val SAFE_FILE_CHARS = Regex("[^A-Za-z0-9._-]")
    }
}
