package com.offlinebrouter.server

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response.Status
import java.io.File
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JVM loopback-only HTTP server (127.0.0.1) hosting brouter-web assets,
 * /brouter API, profile downloads, PMTiles (HTTP 206 + HEAD), local PBF fonts, and /api endpoints.
 */
class LocalHttpServer(
    private val engine: BRouterEngine,
    private val profilesDir: File,
    private val tilesDir: File,
    private val assetOpener: (String) -> InputStream?,
    port: Int = DEFAULT_PORT,
    private val tileSourceResolver: (String) -> RangeFileResponder.ByteRangeSource? = { name ->
        RangeFileResponder.resolveSafeFile(tilesDir, name)?.let { RangeFileResponder.FileByteRangeSource(it) }
    },
    private val profilesListProvider: () -> List<String> = {
        profilesDir.listFiles { f -> f.isFile && f.name.endsWith(".brf") }
            ?.map { it.name.removeSuffix(".brf") }?.sorted().orEmpty()
    },
    private val regionManifestProvider: () -> String = { "{\"version\":1,\"archives\":[]}" },
    private val regionSourceResolver: (String) -> RangeFileResponder.ByteRangeSource? = { null },
    private val hasBaseMapProvider: () -> Boolean = { tileSourceResolver("base.pmtiles") != null },
) : NanoHTTPD(BIND_HOST, port) {

    private val customProfilesDir = File(profilesDir, "custom")
    private var executor: ExecutorService? = null

    fun startServer() {
        val pool = createWorkerPool()
        executor = pool
        setAsyncRunner(PooledAsyncRunner(pool))
        start(SOCKET_READ_TIMEOUT, false)
    }

    fun stopServer() {
        stop()
        executor?.shutdownNow()
        executor = null
    }

    override fun serve(session: IHTTPSession): Response {
        val method = session.method
        val uri = session.uri ?: "/"
        if (method == Method.OPTIONS) return corsPreflight()

        return when {
            uri == "/brouter" -> handleRouteRequest(session)
            uri == "/brouter/profile" || uri.startsWith("/brouter/profile/") -> handleProfileUpload(session, uri)
            uri.startsWith("/brouter/profiles2/") -> handleProfileDownload(session, uri.removePrefix("/brouter/profiles2/"))
            uri.startsWith("/tiles/") -> handleTileRequest(session, uri.removePrefix("/tiles/"))
            uri == "/pmtiles/manifest.json" -> handleManifestApi()
            uri.startsWith("/pmtiles/region/") -> handleRegionTileRequest(session, uri.removePrefix("/pmtiles/region/"))
            uri.startsWith("/fonts/") -> handleFontRequest(method, uri.removePrefix("/fonts/"))
            uri == "/api/layers" -> handleLayersApi()
            uri == "/api/profiles" -> handleProfilesApi()
            else -> handleStaticAsset(method, uri)
        }
    }

    private fun handleRouteRequest(session: IHTTPSession): Response {
        if (isDisallowedOrigin(session)) return corsText(Status.FORBIDDEN, "Forbidden origin")
        val params = LinkedHashMap<String, String>()
        if (session.method == Method.POST) {
            checkContentLengthLimit(session, MAX_ROUTE_POST_BYTES, "Route request exceeds max size")?.let { return it }
            runCatching { session.parseBody(HashMap()) }
        }
        for ((k, v) in session.parameters) if (v.isNotEmpty()) params[k] = v[0]
        return when (val r = engine.route(params)) {
            is BRouterEngine.RouteResult.Success -> RangeFileResponder.addCorsHeaders(
                newFixedLengthResponse(Status.OK, r.mimeType, r.body),
            ).apply { addHeader("Content-Disposition", "attachment; filename=\"${r.fileName}\"") }
            is BRouterEngine.RouteResult.Cancelled -> corsText(Status.BAD_REQUEST, r.reason)
            is BRouterEngine.RouteResult.Error -> corsText(httpStatus(r.httpStatus), r.message)
        }
    }

    private fun handleProfileUpload(session: IHTTPSession, uri: String): Response {
        if (session.method != Method.POST) return corsText(Status.METHOD_NOT_ALLOWED, "POST required")
        if (isDisallowedOrigin(session)) return corsText(Status.FORBIDDEN, "Forbidden origin")
        checkContentLengthLimit(session, MAX_PROFILE_POST_BYTES, "Profile exceeds max size")?.let { return it }
        val files = HashMap<String, String>()
        try { session.parseBody(files) } catch (e: Exception) {
            return corsText(Status.BAD_REQUEST, e.message ?: "Bad body")
        }
        val existingId = uri.removePrefix("/brouter/profile").removePrefix("/").ifBlank { null }
        return try {
            val saved = engine.saveCustomProfile(existingId, files["postData"].orEmpty())
            val idEsc = escapeJson(saved.profileId)
            val json = if (saved.error == null) "{\"profileid\":\"$idEsc\"}"
            else "{\"profileid\":\"$idEsc\",\"error\":\"${escapeJson(saved.error)}\"}"
            RangeFileResponder.addCorsHeaders(newFixedLengthResponse(Status.OK, "application/json", json))
        } catch (e: IllegalArgumentException) {
            corsText(Status.BAD_REQUEST, e.message ?: "Invalid profile")
        }
    }

    private fun handleProfileDownload(session: IHTTPSession, rawName: String): Response {
        if (hasPathSeparators(rawName) || !RangeFileResponder.isSafeFileName(rawName)) return corsText(Status.BAD_REQUEST, "Invalid profile path")
        if (!rawName.endsWith(".brf")) return corsText(Status.FORBIDDEN, "Only .brf files allowed")
        val range = session.headers["range"]
        RangeFileResponder.resolveSafeFile(customProfilesDir, rawName)?.let {
            return RangeFileResponder.serveResolvedFile(session.method, range, it, "text/plain; charset=utf-8")
        }
        return RangeFileResponder.serveFile(session.method, range, profilesDir, rawName, "text/plain; charset=utf-8")
    }

    private fun handleTileRequest(session: IHTTPSession, rawName: String): Response {
        if (hasPathSeparators(rawName) || !RangeFileResponder.isSafeFileName(rawName)) return corsText(Status.BAD_REQUEST, "Invalid tile path")
        val source = tileSourceResolver(rawName) ?: return corsText(Status.NOT_FOUND, "Tile archive not found")
        return RangeFileResponder.serveSource(session.method, session.headers["range"], source, RangeFileResponder.guessMimeType(rawName))
    }

    private fun handleManifestApi(): Response = corsJson(regionManifestProvider())

    private fun handleRegionTileRequest(session: IHTTPSession, rawName: String): Response {
        if (hasPathSeparators(rawName) || !RangeFileResponder.isSafeFileName(rawName) || !rawName.endsWith(".pmtiles")) {
            return corsText(Status.BAD_REQUEST, "Invalid region path")
        }
        val source = regionSourceResolver(rawName.removeSuffix(".pmtiles")) ?: return corsText(Status.NOT_FOUND, "Region archive not found")
        return RangeFileResponder.serveSource(session.method, session.headers["range"], source, "application/vnd.pmtiles")
    }

    private fun handleFontRequest(method: Method, subPath: String): Response {
        if (method != Method.GET && method != Method.HEAD) return corsText(Status.METHOD_NOT_ALLOWED, "Method not allowed")
        val parts = subPath.split('/')
        if (parts.size != 2 || !SAFE_FONT_STACK.matches(parts[0]) || !SAFE_GLYPH_RANGE.matches(parts[1])) {
            return corsText(Status.BAD_REQUEST, "Invalid glyph path")
        }
        val bytes = assetOpener("fonts/${parts[0]}/${parts[1]}")?.use { it.readBytes() } ?: ByteArray(0)
        val bodyStream = if (method == Method.HEAD) "".byteInputStream() else bytes.inputStream()
        val resp = newFixedLengthResponse(Status.OK, "application/x-protobuf", bodyStream, bytes.size.toLong())
        return RangeFileResponder.addCorsHeaders(resp).apply { addHeader("Cache-Control", "public, max-age=86400") }
    }

    private fun handleLayersApi(): Response =
        corsJson("{\"base\":${hasBaseMapProvider()},\"contours\":${tileSourceResolver("contours.pmtiles") != null}}")

    private fun handleProfilesApi(): Response =
        corsJson("[" + profilesListProvider().joinToString(",") { "\"${escapeJson(it)}\"" } + "]")

    private fun handleStaticAsset(method: Method, uri: String): Response {
        if (method != Method.GET && method != Method.HEAD) return newFixedLengthResponse(Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "Method not allowed")
        val normalized = normalizeAssetPath(uri) ?: return newFixedLengthResponse(Status.BAD_REQUEST, MIME_PLAINTEXT, "Invalid path")
        val stream = assetOpener(normalized) ?: return newFixedLengthResponse(Status.NOT_FOUND, MIME_PLAINTEXT, "Not found: $normalized")
        val mime = RangeFileResponder.guessMimeType(normalized)
        val resp = if (method == Method.HEAD) {
            newFixedLengthResponse(Status.OK, mime, "".byteInputStream(), stream.use { it.readBytes().size.toLong() })
        } else {
            RangeFileResponder.addCorsHeaders(newChunkedResponse(Status.OK, mime, stream))
        }
        return resp.apply { addHeader("Cache-Control", "no-store") }
    }

    private fun normalizeAssetPath(uri: String): String? {
        val raw = uri.substringBefore('?').removePrefix("/").ifEmpty { "index.html" }
        if (raw.contains("..") || raw.contains('\\') || raw.contains('\u0000')) return null
        val segments = raw.split('/')
        return if (segments.any { it.isEmpty() || it == "." || it == ".." }) null else raw
    }

    private fun isDisallowedOrigin(session: IHTTPSession): Boolean {
        val origin = session.headers["origin"] ?: return false
        return !origin.trim().equals(ALLOWED_ORIGIN, ignoreCase = true)
    }

    private fun checkContentLengthLimit(session: IHTTPSession, maxBytes: Long, message: String): Response? {
        val len = session.headers["content-length"]?.trim()?.toLongOrNull()
        if (len != null && len in 0L..maxBytes) return null
        return corsText(Status.PAYLOAD_TOO_LARGE, message).apply { addHeader("Connection", "close") }
    }

    private fun hasPathSeparators(name: String): Boolean = name.contains('/') || name.contains('\\')

    private fun corsText(status: Response.IStatus, message: String): Response =
        RangeFileResponder.addCorsHeaders(newFixedLengthResponse(status, MIME_PLAINTEXT, message))
            .apply { addHeader("Cache-Control", "no-store") }

    private fun corsJson(json: String): Response =
        RangeFileResponder.addCorsHeaders(newFixedLengthResponse(Status.OK, "application/json", json))
            .apply { addHeader("Cache-Control", "no-store") }

    private fun httpStatus(code: Int): Response.IStatus = when (code) {
        404 -> Status.NOT_FOUND
        503 -> Status.SERVICE_UNAVAILABLE
        else -> Status.BAD_REQUEST
    }

    private fun corsPreflight(): Response = corsText(Status.OK, "").apply {
        addHeader("Access-Control-Allow-Methods", "GET, POST, HEAD, OPTIONS")
        addHeader("Access-Control-Allow-Headers", "Content-Type, Range")
    }

    private fun escapeJson(v: String): String =
        v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")

    private class PooledAsyncRunner(private val pool: ExecutorService) : AsyncRunner {
        private val running = Collections.synchronizedList(ArrayList<ClientHandler>())
        override fun closeAll() { synchronized(running) { ArrayList(running) }.forEach { it.close() } }
        override fun closed(clientHandler: ClientHandler) { running.remove(clientHandler) }
        override fun exec(code: ClientHandler) { running.add(code); pool.execute(code) }
    }

    companion object {
        const val BIND_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 17777
        const val ALLOWED_ORIGIN = "http://$BIND_HOST:$DEFAULT_PORT"
        const val MAX_ROUTE_POST_BYTES = 64 * 1024L
        const val MAX_PROFILE_POST_BYTES = BRouterEngine.MAX_PROFILE_CHARS.toLong() * 4L
        private const val SOCKET_READ_TIMEOUT = 5_000
        private val SAFE_FONT_STACK = Regex("^[A-Za-z0-9 _-]{1,64}$")
        private val SAFE_GLYPH_RANGE = Regex("^\\d+-\\d+\\.pbf$")

        private fun createWorkerPool(): ExecutorService {
            val counter = AtomicInteger(1)
            return ThreadPoolExecutor(
                16, 32, 10L, TimeUnit.SECONDS, LinkedBlockingQueue(64),
                { r -> Thread(r, "local-http-${counter.getAndIncrement()}").apply { isDaemon = true } },
                ThreadPoolExecutor.CallerRunsPolicy(),
            ).apply { allowCoreThreadTimeOut(true) }
        }
    }
}
