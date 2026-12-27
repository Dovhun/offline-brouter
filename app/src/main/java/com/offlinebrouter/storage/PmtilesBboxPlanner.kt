package com.offlinebrouter.storage

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Pure-JVM PMTiles download planning helpers: bbox -> tile IDs, HTTP Range coalescing,
 * retrying strict readFully HTTP Range fetcher, and daily Protomaps build discovery.
 */
object PmtilesBboxPlanner {

    const val DEFAULT_MAX_GAP_BYTES = 65_536L
    const val DEFAULT_MAX_BATCH_BYTES = 2_097_152L
    private const val PROTOMAPS_BASE = "https://build.protomaps.com/"
    private const val MAX_RETRIES = 5
    private val BACKOFF_MS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 12_000L)
    private val DATE_FMT = DateTimeFormatter.BASIC_ISO_DATE
    private val CONTENT_RANGE_REGEX = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)

    data class BBox(val west: Double, val south: Double, val east: Double, val north: Double) {
        init {
            require(west.isFinite() && south.isFinite() && east.isFinite() && north.isFinite()) { "Non-finite BBox" }
            require(west < east && south < north) { "Invalid bbox bounds" }
            require(west >= -180.0 && east <= 180.0 && south >= -90.0 && north <= 90.0) { "BBox out of range" }
        }
    }

    data class ByteSpan(val start: Long, val length: Int) {
        val endInclusive: Long get() = start + length - 1L
    }

    data class ByteBatch(val start: Long, val endInclusive: Long, val spans: List<ByteSpan>)

    fun interface RangeFetcher {
        fun fetchRange(url: String, start: Long, endInclusive: Long): ByteArray
    }

    class HttpRangeFetcher(
        private val maxRetries: Int = MAX_RETRIES,
        private val backoffMs: LongArray = BACKOFF_MS,
    ) : RangeFetcher {
        override fun fetchRange(url: String, start: Long, endInclusive: Long): ByteArray =
            fetchRangeCancellable(url, start, endInclusive) { false }

        fun fetchRangeCancellable(url: String, start: Long, endInclusive: Long, isCancelled: () -> Boolean): ByteArray {
            require(start >= 0L && endInclusive >= start) { "Invalid byte range $start-$endInclusive" }
            val requestedLen = (endInclusive - start + 1L).toInt()
            var lastError: Throwable? = null
            for (attempt in 0..maxRetries) {
                if (isCancelled() || Thread.currentThread().isInterrupted) throw CancellationException("Cancelled")
                try {
                    return fetchOnce(url, start, endInclusive, requestedLen, forceClose = attempt > 0)
                } catch (e: IOException) {
                    lastError = e
                    if (attempt < maxRetries) sleepCancellable(backoffMs[min(attempt, backoffMs.lastIndex)], isCancelled)
                }
            }
            throw IOException("Range $start-$endInclusive failed after ${maxRetries + 1} attempts", lastError)
        }

        private fun sleepCancellable(delayMs: Long, isCancelled: () -> Boolean) {
            var remaining = delayMs
            while (remaining > 0L) {
                if (isCancelled() || Thread.currentThread().isInterrupted) throw CancellationException("Cancelled")
                val step = min(remaining, 150L)
                try { Thread.sleep(step) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt(); throw CancellationException("Cancelled")
                }
                remaining -= step
            }
        }

        private fun fetchOnce(
            url: String, start: Long, endInclusive: Long, requestedLen: Int, forceClose: Boolean,
        ): ByteArray {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Range", "bytes=$start-$endInclusive")
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", "OfflineBRouter-Android/0.2")
                if (forceClose) setRequestProperty("Connection", "close")
            }
            return try {
                val code = conn.responseCode
                if (code != HttpURLConnection.HTTP_PARTIAL && code != HttpURLConnection.HTTP_OK) {
                    throw IOException("HTTP $code fetching range $start-$endInclusive")
                }
                if (code == HttpURLConnection.HTTP_PARTIAL) {
                    val expected = parseExpectedPartialLen(conn.getHeaderField("Content-Range"), start, requestedLen)
                    conn.inputStream.use { readFullyExact(it, expected) }
                } else {
                    conn.inputStream.use { input ->
                        skipFully(input, start)
                        readUpTo(input, requestedLen, allowEof = start == 0L)
                    }
                }
            } finally {
                conn.disconnect()
            }
        }

        private fun parseExpectedPartialLen(header: String?, start: Long, requestedLen: Int): Int {
            if (header.isNullOrBlank()) return requestedLen
            val m = CONTENT_RANGE_REGEX.matchEntire(header.trim()) ?: return requestedLen
            val rStart = m.groupValues[1].toLong()
            val rEnd = m.groupValues[2].toLong()
            if (rStart != start || rEnd < rStart) {
                throw IOException("Unexpected Content-Range '$header' for start=$start")
            }
            val span = (rEnd - rStart + 1L).toInt()
            if (span > requestedLen) throw IOException("Oversized Content-Range '$header'")
            // Short span is only valid if the archive itself ends before endInclusive (e.g. initial 16 KiB probe)
            val total = m.groupValues[3].toLongOrNull()
            if (span < requestedLen && (total == null || rEnd != total - 1L)) {
                throw IOException("Truncated Content-Range '$header' (wanted $requestedLen bytes)")
            }
            return span
        }

        private fun readFullyExact(input: InputStream, expectedLen: Int): ByteArray {
            val out = ByteArray(expectedLen)
            var offset = 0
            while (offset < expectedLen) {
                val n = input.read(out, offset, expectedLen - offset)
                if (n < 0) throw IOException("Short read: got $offset of $expectedLen bytes")
                offset += n
            }
            return out
        }

        private fun skipFully(input: InputStream, bytesToSkip: Long) {
            var remaining = bytesToSkip
            val scratch = ByteArray(8192)
            while (remaining > 0L) {
                val n = input.read(scratch, 0, min(scratch.size.toLong(), remaining).toInt())
                if (n < 0) throw IOException("EOF while skipping $bytesToSkip bytes")
                remaining -= n
            }
        }

        private fun readUpTo(input: InputStream, maxLen: Int, allowEof: Boolean): ByteArray {
            val baos = ByteArrayOutputStream(min(maxLen, 65_536))
            val buf = ByteArray(16_384)
            var remaining = maxLen
            while (remaining > 0) {
                val n = input.read(buf, 0, min(buf.size, remaining))
                if (n < 0) {
                    if (!allowEof) throw IOException("Short HTTP 200 read: got ${baos.size()} of $maxLen")
                    break
                }
                baos.write(buf, 0, n)
                remaining -= n
            }
            return baos.toByteArray()
        }
    }

    fun resolveLatestProtomapsUrl(
        todayUtc: LocalDate = LocalDate.now(ZoneOffset.UTC),
        maxDaysBack: Int = 7,
        headExists: (String) -> Boolean = ::httpHeadExists,
    ): String? {
        for (daysBack in 0..maxDaysBack) {
            val date = todayUtc.minusDays(daysBack.toLong()).format(DATE_FMT)
            val url = "$PROTOMAPS_BASE$date.pmtiles"
            if (headExists(url)) return url
        }
        return null
    }

    fun bboxTileIds(bbox: BBox, minZoom: Int, maxZoom: Int): LongArray {
        val ids = ArrayList<Long>()
        val sLat = bbox.south.coerceIn(-85.05112878, 85.05112878)
        val nLat = bbox.north.coerceIn(-85.05112878, 85.05112878)
        for (z in minZoom..maxZoom) {
            val n = 1 shl z
            val minX = lonToTileX(bbox.west, n)
            val maxX = lonToTileX(bbox.east, n)
            val minY = latToTileY(nLat, n)
            val maxY = latToTileY(sLat, n)
            for (x in minX..maxX) for (y in minY..maxY) ids.add(PmtilesV3Codec.zxyToTileId(z, x, y))
        }
        return ids.toLongArray().apply { sort() }
    }

    fun coalesceRanges(
        spans: List<ByteSpan>,
        maxGapBytes: Long = DEFAULT_MAX_GAP_BYTES,
        maxBatchBytes: Long = DEFAULT_MAX_BATCH_BYTES,
    ): List<ByteBatch> {
        if (spans.isEmpty()) return emptyList()
        val sorted = spans.sortedBy { it.start }
        val batches = ArrayList<ByteBatch>()
        var batchStart = sorted[0].start
        var batchEnd = sorted[0].endInclusive
        var current = ArrayList<ByteSpan>().apply { add(sorted[0]) }
        for (i in 1 until sorted.size) {
            val s = sorted[i]
            val gap = s.start - (batchEnd + 1L)
            val newEnd = max(batchEnd, s.endInclusive)
            if (gap <= maxGapBytes && (newEnd - batchStart + 1L) <= maxBatchBytes) {
                batchEnd = newEnd; current.add(s)
            } else {
                batches.add(ByteBatch(batchStart, batchEnd, current))
                batchStart = s.start; batchEnd = s.endInclusive
                current = ArrayList<ByteSpan>().apply { add(s) }
            }
        }
        batches.add(ByteBatch(batchStart, batchEnd, current))
        return batches
    }

    private fun lonToTileX(lon: Double, n: Int): Int =
        floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)

    private fun latToTileY(lat: Double, n: Int): Int {
        val rad = lat * PI / 180.0
        return floor((1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
    }

    private fun httpHeadExists(url: String): Boolean = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "HEAD"
            instanceFollowRedirects = true
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", "OfflineBRouter-Android/0.2")
        }
        try { conn.responseCode in 200..299 } finally { conn.disconnect() }
    }.getOrDefault(false)
}
