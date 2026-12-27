package com.offlinebrouter.nav

import com.offlinebrouter.server.BRouterEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class AsyncRouteCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `reset clears cachedGeoJson so same reference reparses and invokes onRouteReady`() {
        val sampleGeoJson = """
            {"type":"FeatureCollection","features":[{"type":"Feature",
             "geometry":{"type":"LineString","coordinates":[[25.000,49.000,200],[25.000,49.004,240]]},
             "properties":{"name":"Loop"}}]}
        """.trimIndent()
        val engine = BRouterEngine(
            segmentDir = tempFolder.newFolder("seg"),
            profileDir = tempFolder.newFolder("prof"),
            timeoutMs = 5_000L,
            memoryClassMb = 64,
            executor = BRouterEngine.RouteExecutor { _, _, _ -> BRouterEngine.ExecutionOutput(body = sampleGeoJson) },
        ).apply { start() }

        engine.route(mapOf("lonlats" to "25.0,49.0|25.0,49.004", "profile" to "trekking", "format" to "geojson"))
        val initialGeoRef = engine.lastGeoJsonRoute?.geoJson
        assertNotNull(initialGeoRef)

        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val readyCount = AtomicInteger(0)
        val cache = AsyncRouteCache(engine, scope) { readyCount.incrementAndGet() }

        try {
            // 1. Trigger parse and call reset() before the parse job completes
            assertNull(cache.computeProgress(49.002, 25.000))
            cache.reset()
            dispatcher.scheduler.runCurrent()
            assertEquals("Cancelled mid-flight parse must not invoke onRouteReady", 0, readyCount.get())

            // 2. Re-enable on the exact same geo String reference -> must reparse and invoke onRouteReady
            assertSame(initialGeoRef, engine.lastGeoJsonRoute?.geoJson)
            assertNull(cache.computeProgress(49.002, 25.000))
            awaitReadyCount(dispatcher, readyCount, expected = 1)

            val snapAfterFirst = cache.computeProgress(49.002, 25.000)
            assertNotNull("Parsed route must be available after onRouteReady", snapAfterFirst)

            // 3. Reset after completed parse and re-enable on the same geo reference -> reparses again
            cache.reset()
            assertSame(initialGeoRef, engine.lastGeoJsonRoute?.geoJson)
            assertNull(cache.computeProgress(49.002, 25.000))
            awaitReadyCount(dispatcher, readyCount, expected = 2)

            val snapAfterSecond = cache.computeProgress(49.002, 25.000)
            assertNotNull("Route must reparse cleanly after post-completion reset", snapAfterSecond)
        } finally {
            scope.cancel()
            engine.stop()
        }
    }

    private fun awaitReadyCount(
        dispatcher: kotlinx.coroutines.test.TestDispatcher,
        readyCount: AtomicInteger,
        expected: Int,
    ) {
        val deadline = System.currentTimeMillis() + 3_000L
        while (readyCount.get() < expected && System.currentTimeMillis() < deadline) {
            dispatcher.scheduler.runCurrent()
            if (readyCount.get() < expected) Thread.sleep(10L)
        }
        assertEquals(expected, readyCount.get())
    }
}
