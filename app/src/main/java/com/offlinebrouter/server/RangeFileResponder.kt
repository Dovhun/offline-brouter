package com.offlinebrouter.server

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.Response.Status
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Pure-JVM HTTP 200 / 206 Partial Content / 416 responder supporting both local Files
 * (O(1) RandomAccessFile seeks) and custom ByteRangeSource implementations (e.g. Android SAF).
 */
object RangeFileResponder {

    private val SAFE_FILENAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
    const val EXPOSE_HEADERS = "Accept-Ranges, Content-Length, Content-Range, ETag"

    data class ByteRange(val start: Long, val end: Long) {
        val length: Long get() = end - start + 1L
    }

    interface ByteRangeSource {
        val length: Long
        val etag: String
        fun openRange(offset: Long, length: Long): InputStream
    }

    class FileByteRangeSource(private val file: File) : ByteRangeSource {
        override val length: Long get() = file.length()
        override val etag: String get() = "\"${file.length()}-${file.lastModified()}\""
        override fun openRange(offset: Long, length: Long): InputStream =
            openBoundedStream(file, offset, length)
    }

    fun isSafeFileName(name: String): Boolean =
        name.isNotEmpty() && !name.contains("..") && SAFE_FILENAME_REGEX.matches(name)

    fun resolveSafeFile(baseDir: File, fileName: String): File? {
        if (!isSafeFileName(fileName)) return null
        val canonBase = baseDir.canonicalFile
        val candidate = File(canonBase, fileName).canonicalFile
        if (!candidate.toPath().startsWith(canonBase.toPath())) return null
        return candidate.takeIf { it.isFile && it.canRead() }
    }

    fun parseByteRange(rangeHeader: String, totalLength: Long): ByteRange? {
        if (totalLength <= 0L) return null
        val trimmed = rangeHeader.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) return null
        val spec = trimmed.substring(6).trim()
        if (spec.isEmpty() || spec.contains(',')) return null

        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()

        return if (startPart.isEmpty()) {
            val suffix = endPart.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            ByteRange((totalLength - suffix).coerceAtLeast(0L), totalLength - 1L)
        } else {
            val start = startPart.toLongOrNull() ?: return null
            if (start < 0L || start >= totalLength) return null
            val end = if (endPart.isEmpty()) {
                totalLength - 1L
            } else {
                val parsedEnd = endPart.toLongOrNull() ?: return null
                if (parsedEnd < start) return null
                min(parsedEnd, totalLength - 1L)
            }
            ByteRange(start, end)
        }
    }

    fun serveFile(
        method: Method,
        rangeHeader: String?,
        baseDir: File,
        fileName: String,
        mimeType: String,
    ): Response {
        if (!isSafeFileName(fileName)) return plainError(Status.BAD_REQUEST, "Invalid filename")
        val file = resolveSafeFile(baseDir, fileName) ?: return plainError(Status.NOT_FOUND, "File not found")
        return serveResolvedFile(method, rangeHeader, file, mimeType)
    }

    fun serveResolvedFile(
        method: Method,
        rangeHeader: String?,
        file: File,
        mimeType: String,
    ): Response = serveSource(method, rangeHeader, FileByteRangeSource(file), mimeType)

    fun serveSource(
        method: Method,
        rangeHeader: String?,
        source: ByteRangeSource,
        mimeType: String,
    ): Response {
        if (method != Method.GET && method != Method.HEAD) {
            return plainError(Status.METHOD_NOT_ALLOWED, "Method not allowed")
        }
        val totalLength = source.length
        val etag = source.etag

        if (!rangeHeader.isNullOrBlank()) {
            val range = parseByteRange(rangeHeader, totalLength)
                ?: return rangeNotSatisfiable(totalLength)
            val stream = if (method == Method.HEAD) {
                ByteArrayInputStream(ByteArray(0))
            } else {
                source.openRange(range.start, range.length)
            }
            val resp = NanoHTTPD.newFixedLengthResponse(Status.PARTIAL_CONTENT, mimeType, stream, range.length)
            return addStandardHeaders(resp, etag).apply {
                addHeader("Content-Range", "bytes ${range.start}-${range.end}/$totalLength")
            }
        }

        val stream = if (method == Method.HEAD) {
            ByteArrayInputStream(ByteArray(0))
        } else {
            source.openRange(0L, totalLength)
        }
        return addStandardHeaders(
            NanoHTTPD.newFixedLengthResponse(Status.OK, mimeType, stream, totalLength),
            etag,
        )
    }

    fun addCorsHeaders(response: Response): Response = response.apply {
        addHeader("Access-Control-Allow-Origin", LocalHttpServer.ALLOWED_ORIGIN)
        addHeader("Access-Control-Expose-Headers", EXPOSE_HEADERS)
    }

    fun guessMimeType(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html; charset=utf-8"
        "js" -> "application/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "json", "map" -> "application/json; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "ico" -> "image/x-icon"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "eot" -> "application/vnd.ms-fontobject"
        "pbf" -> "application/x-protobuf"
        "pmtiles" -> "application/vnd.pmtiles"
        "brf" -> "text/plain; charset=utf-8"
        else -> "application/octet-stream"
    }

    private fun addStandardHeaders(response: Response, etag: String): Response =
        addCorsHeaders(response).apply {
            addHeader("Accept-Ranges", "bytes")
            addHeader("ETag", etag)
        }

    private fun rangeNotSatisfiable(totalLength: Long): Response =
        addCorsHeaders(
            NanoHTTPD.newFixedLengthResponse(Status.RANGE_NOT_SATISFIABLE, NanoHTTPD.MIME_PLAINTEXT, "Range Not Satisfiable"),
        ).apply {
            addHeader("Accept-Ranges", "bytes")
            addHeader("Content-Range", "bytes */$totalLength")
        }

    private fun plainError(status: Status, message: String): Response =
        addCorsHeaders(NanoHTTPD.newFixedLengthResponse(status, NanoHTTPD.MIME_PLAINTEXT, message))

    internal fun openBoundedStream(file: File, offset: Long, length: Long): InputStream {
        val raf = RandomAccessFile(file, "r")
        return try {
            raf.seek(offset)
            BoundedRafInputStream(raf, length)
        } catch (t: Throwable) {
            runCatching { raf.close() }
            throw t
        }
    }

    internal class BoundedRafInputStream(
        private val raf: RandomAccessFile,
        length: Long,
    ) : InputStream() {
        private var remaining = length
        private val closed = AtomicBoolean(false)
        val isClosed: Boolean get() = closed.get()

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val v = raf.read()
            if (v >= 0) remaining--
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining <= 0L) return -1
            val count = raf.read(b, off, min(len.toLong(), remaining).toInt())
            if (count > 0) remaining -= count
            return count
        }

        @Throws(IOException::class)
        override fun close() {
            if (closed.compareAndSet(false, true)) raf.close()
        }
    }
}
