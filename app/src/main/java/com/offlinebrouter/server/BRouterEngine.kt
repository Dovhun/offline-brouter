package com.offlinebrouter.server

import btools.router.FormatCsv
import btools.router.FormatGpx
import btools.router.FormatJson
import btools.router.FormatKml
import btools.router.OsmTrack
import btools.router.ProfileCache
import btools.router.RoutingContext
import btools.router.RoutingEngine
import com.offlinebrouter.server.BRouterRequestParser.OutputFormat
import com.offlinebrouter.server.BRouterRequestParser.ParsedRouteRequest
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Pure-JVM embedded BRouter engine with strict single-active concurrency guard:
 * at most one RoutingEngine runs at a time; newer requests terminate any in-flight run
 * before acquiring the routing lock to prevent Android OOM during waypoint dragging.
 */
class BRouterEngine internal constructor(
    private val segmentDir: File,
    private val profileDir: File,
    private val timeoutMs: Long,
    private val memoryClassMb: Int,
    private val executor: RouteExecutor?,
) {
    constructor(
        segmentDir: File,
        profileDir: File,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        memoryClassMb: Int = DEFAULT_MEMORY_CLASS_MB,
    ) : this(segmentDir, profileDir, timeoutMs, memoryClassMb, null)

    internal fun interface RouteExecutor {
        fun execute(
            request: ParsedRouteRequest,
            timeoutMs: Long,
            registerCancel: (() -> Unit) -> Unit,
        ): ExecutionOutput
    }

    internal data class ExecutionOutput(
        val body: String? = null,
        val errorMessage: String? = null,
    )

    sealed class RouteResult {
        data class Success(
            val body: String,
            val mimeType: String,
            val fileName: String,
        ) : RouteResult()

        data class Error(val httpStatus: Int, val message: String) : RouteResult()
        data class Cancelled(val reason: String) : RouteResult()
    }

    data class CustomProfileResult(val profileId: String, val error: String? = null)
    data class CachedRoute(val geoJson: String, val profile: String, val trackName: String)

    @Volatile
    var lastGeoJsonRoute: CachedRoute? = null
        private set

    fun clearLastGeoJsonRoute() {
        lastGeoJsonRoute = null
    }

    private val customProfileDir = File(profileDir, "custom")
    private val latestSeq = AtomicLong(0L)
    private val activeCancel = AtomicReference<(() -> Unit)?>(null)
    private val executionLock = ReentrantLock()
    private val stopped = AtomicBoolean(false)

    fun start() {
        stopped.set(false)
        segmentDir.mkdirs()
        profileDir.mkdirs()
        customProfileDir.mkdirs()
        System.setProperty("profileBaseDir", profileDir.absolutePath)
        ProfileCache.setSize(2)
    }

    fun stop() {
        stopped.set(true)
        latestSeq.incrementAndGet()
        activeCancel.get()?.invoke()
    }

    fun route(params: Map<String, String>): RouteResult {
        if (stopped.get()) {
            return RouteResult.Error(503, "BRouter engine is stopped")
        }
        val parsed = try {
            BRouterRequestParser.parse(params, memoryClassMb)
        } catch (e: IllegalArgumentException) {
            return RouteResult.Error(400, e.message ?: "Invalid routing parameters")
        }

        val mySeq = latestSeq.incrementAndGet()
        // Signal any currently running RoutingEngine to terminate immediately.
        activeCancel.get()?.invoke()

        return executionLock.withLock {
            if (stopped.get()) {
                return@withLock RouteResult.Error(503, "BRouter engine is stopped")
            }
            if (latestSeq.get() != mySeq) {
                return@withLock RouteResult.Cancelled("Superseded by newer route request")
            }

            System.setProperty("profileBaseDir", profileDir.absolutePath)
            val output = try {
                if (executor != null) {
                    executor.execute(parsed, timeoutMs) { cancelFn -> activeCancel.set(cancelFn) }
                } else {
                    executeWithCore(parsed, timeoutMs)
                }
            } catch (t: Throwable) {
                ExecutionOutput(errorMessage = t.message ?: t.javaClass.simpleName)
            } finally {
                activeCancel.set(null)
            }

            if (stopped.get()) {
                return@withLock RouteResult.Error(503, "BRouter engine stopped during routing")
            }
            if (latestSeq.get() != mySeq) {
                return@withLock RouteResult.Cancelled("Superseded by newer route request")
            }
            if (output.errorMessage != null) {
                return@withLock RouteResult.Error(400, output.errorMessage)
            }
            val body = output.body ?: return@withLock RouteResult.Error(400, "No route found")
            if (parsed.format == OutputFormat.GEOJSON) {
                lastGeoJsonRoute = CachedRoute(body, params["profile"].orEmpty(), parsed.trackName)
            }
            val fileName = "${parsed.trackName}.${parsed.format.extension}"
            RouteResult.Success(body, parsed.format.mimeType, fileName)
        }
    }

    fun saveCustomProfile(existingProfileId: String?, content: String): CustomProfileResult {
        require(content.length <= MAX_PROFILE_CHARS) {
            "Profile exceeds maximum length of $MAX_PROFILE_CHARS characters"
        }
        val id = if (existingProfileId.isNullOrBlank()) {
            System.currentTimeMillis().toString()
        } else {
            val cleaned = existingProfileId.removePrefix(BRouterRequestParser.CUSTOM_PREFIX)
            require(SAFE_CUSTOM_ID.matches(cleaned)) { "Invalid custom profile id" }
            cleaned
        }

        customProfileDir.mkdirs()
        val target = File(customProfileDir, "$id.brf")
        if (!target.exists()) {
            val count = customProfileDir.listFiles { f -> f.isFile && f.name.endsWith(".brf") }?.size ?: 0
            require(count < MAX_CUSTOM_PROFILES) { "Maximum number of custom profiles ($MAX_CUSTOM_PROFILES) reached" }
        }
        val tmp = File(customProfileDir, "$id.brf.tmp")
        tmp.writeText(content, StandardCharsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, StandardCharsets.UTF_8)
            tmp.delete()
        }

        val validationError = executionLock.withLock {
            System.setProperty("profileBaseDir", profileDir.absolutePath)
            validateProfile("custom/$id")
        }
        return CustomProfileResult(
            profileId = "${BRouterRequestParser.CUSTOM_PREFIX}$id",
            error = validationError,
        )
    }

    private fun executeWithCore(parsed: ParsedRouteRequest, timeoutMs: Long): ExecutionOutput {
        val engine = RoutingEngine(
            null,
            null,
            segmentDir,
            parsed.waypoints,
            parsed.routingContext,
            parsed.engineMode,
        ).apply {
            quite = true
        }
        activeCancel.set { engine.terminate() }
        engine.doRun(timeoutMs)

        engine.errorMessage?.let { return ExecutionOutput(errorMessage = it) }

        return if (
            parsed.engineMode == RoutingEngine.BROUTER_ENGINEMODE_GETELEV ||
            parsed.engineMode == RoutingEngine.BROUTER_ENGINEMODE_GETINFO
        ) {
            ExecutionOutput(body = engine.foundInfo ?: "")
        } else {
            val track = engine.foundTrack ?: return ExecutionOutput(errorMessage = "No track found")
            ExecutionOutput(body = formatTrack(track, parsed))
        }
    }

    private fun formatTrack(track: OsmTrack, parsed: ParsedRouteRequest): String {
        track.name = parsed.trackName
        track.exportWaypoints = parsed.exportWaypoints
        track.exportCorrectedWaypoints = parsed.exportCorrectedWaypoints
        return when (parsed.format) {
            OutputFormat.GEOJSON -> FormatJson(parsed.routingContext).format(track)
            OutputFormat.GPX -> FormatGpx(parsed.routingContext).format(track)
            OutputFormat.KML -> FormatKml(parsed.routingContext).format(track)
            OutputFormat.CSV -> FormatCsv(parsed.routingContext).format(track)
        }
    }

    private fun validateProfile(localFunction: String): String? = try {
        val rc = RoutingContext().apply { this.localFunction = localFunction }
        RoutingEngine(null, null, null, null, rc)
        null
    } catch (e: Exception) {
        val msg = e.message.orEmpty()
        val idx = msg.indexOf("does not contain expressions for context")
        "Profile error: ${if (idx >= 0) msg.substring(idx) else msg}"
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 45_000L
        const val DEFAULT_MEMORY_CLASS_MB = 128
        const val MAX_PROFILE_CHARS = 100_000
        const val MAX_CUSTOM_PROFILES = 64
        private val SAFE_CUSTOM_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    }
}
