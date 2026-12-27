package com.offlinebrouter.storage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.min

/**
 * Pure-JVM resumable HTTP file downloader with exponential backoff and Range: bytes=N- resume.
 * Preserves .tmp across retries on SocketException/ECONNABORTED/EOFException and swaps atomically
 * only after verifying full Content-Length.
 */
object ResumableFileDownloader {

    const val DEFAULT_MAX_RETRIES = 5 // 6 total attempts
    val DEFAULT_BACKOFF_MS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 12_000L)
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private val CONTENT_RANGE_BYTES = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)
    private val CONTENT_RANGE_TOTAL = Regex("^bytes\\s+\\*/(\\d+)$", RegexOption.IGNORE_CASE)

    suspend fun downloadWithResume(
        url: String,
        targetFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        maxRetries: Int = DEFAULT_MAX_RETRIES,
        backoffMs: LongArray = DEFAULT_BACKOFF_MS,
        notFoundMessage: String = "File not found (HTTP 404)",
    ): Long {
        targetFile.parentFile?.mkdirs()
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        tmpFile.delete() // Start clean for a new download invocation

        var lastError: IOException? = null
        var rangeValidator: String? = null
        try {
            for (attempt in 0..maxRetries) {
                currentCoroutineContext().ensureActive()
                try {
                    val done = executeAttempt(
                        url = url,
                        tmpFile = tmpFile,
                        attempt = attempt,
                        rangeValidator = rangeValidator,
                        onValidator = { rangeValidator = it },
                        notFoundMessage = notFoundMessage,
                        onProgress = onProgress,
                    )
                    if (done) {
                        FileStoreRules.atomicReplace(tmpFile, targetFile)
                        return targetFile.length()
                    }
                } catch (e: FileNotFoundException) {
                    throw e
                } catch (e: IOException) {
                    lastError = e
                    if (attempt < maxRetries) {
                        val waitMs = backoffMs[min(attempt, backoffMs.lastIndex)]
                        delay(waitMs)
                    }
                }
            }
            throw IOException(
                lastError?.message ?: "Download failed after ${maxRetries + 1} attempts",
                lastError,
            )
        } catch (t: Throwable) {
            tmpFile.delete()
            if (t is CancellationException) throw t
            throw t
        }
    }

    private suspend fun executeAttempt(
        url: String,
        tmpFile: File,
        attempt: Int,
        rangeValidator: String?,
        onValidator: (String?) -> Unit,
        notFoundMessage: String,
        onProgress: (Long, Long) -> Unit,
    ): Boolean {
        val existingBytes = if (attempt > 0 && tmpFile.isFile) tmpFile.length() else 0L
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "OfflineBRouter-Android/0.2")
                setRequestProperty("Accept-Encoding", "identity")
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
                    if (!rangeValidator.isNullOrBlank()) setRequestProperty("If-Range", rangeValidator)
                }
                if (attempt > 0) setRequestProperty("Connection", "close")
            }

            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) throw FileNotFoundException(notFoundMessage)

            if (code == 416 && existingBytes > 0L) {
                val total = parseTotalFrom416(conn.getHeaderField("Content-Range"))
                if (total != null && total == existingBytes) return true
                tmpFile.delete()
                onValidator(null)
                throw IOException("Range mismatch (HTTP 416), restarting from 0")
            }

            val isPartial = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
            if (!isPartial && code != HttpURLConnection.HTTP_OK) {
                throw IOException("HTTP $code from server")
            }
            if (!isPartial) {
                if (existingBytes > 0L) tmpFile.delete()
                onValidator(extractRangeValidator(conn))
            }

            val expectedTotal = if (isPartial) {
                validatePartialHeader(conn.getHeaderField("Content-Range"), existingBytes, conn.contentLengthLong)
            } else {
                conn.contentLengthLong
            }

            var downloaded = if (isPartial) existingBytes else 0L
            val buffer = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile, isPartial).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded, expectedTotal)
                    }
                    output.flush()
                }
            }

            val actualLen = tmpFile.length()
            if (expectedTotal > 0L && actualLen != expectedTotal) {
                throw EOFException("Truncated download: got $actualLen of $expectedTotal bytes")
            }
            if (actualLen <= 0L) throw IOException("Empty response body")
            return true
        } finally {
            conn?.disconnect()
        }
    }

    private fun validatePartialHeader(header: String?, expectedStart: Long, contentLen: Long): Long {
        if (!header.isNullOrBlank()) {
            val m = CONTENT_RANGE_BYTES.matchEntire(header.trim())
            if (m != null) {
                val rStart = m.groupValues[1].toLong()
                if (rStart != expectedStart) {
                    throw IOException("Unexpected Content-Range start $rStart (expected $expectedStart)")
                }
                val total = m.groupValues[3].toLongOrNull()
                if (total != null && total > 0L) return total
            }
        }
        return if (contentLen > 0L) expectedStart + contentLen else -1L
    }

    private fun extractRangeValidator(conn: HttpURLConnection): String? {
        val etag = conn.getHeaderField("ETag")?.trim()
            ?.takeIf { it.isNotEmpty() && !it.startsWith("W/", ignoreCase = true) }
        return etag ?: conn.getHeaderField("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun parseTotalFrom416(header: String?): Long? {
        val m = header?.trim()?.let { CONTENT_RANGE_TOTAL.matchEntire(it) } ?: return null
        return m.groupValues[1].toLongOrNull()
    }
}
