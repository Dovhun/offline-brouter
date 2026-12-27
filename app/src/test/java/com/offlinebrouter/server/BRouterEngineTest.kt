package com.offlinebrouter.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BRouterEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun concurrencyGuardTerminatesInFlightRouteAndNeverRunsTwoSimultaneously() {
        val segDir = tempFolder.newFolder("segments4")
        val profDir = tempFolder.newFolder("profiles2")

        val activeCount = AtomicInteger(0)
        val maxObservedConcurrent = AtomicInteger(0)
        val firstStarted = CountDownLatch(1)
        val firstCancelled = AtomicBoolean(false)

        val fakeExecutor = BRouterEngine.RouteExecutor { request, _, registerCancel ->
            val current = activeCount.incrementAndGet()
            maxObservedConcurrent.accumulateAndGet(current, Math::max)
            val cancelled = CountDownLatch(1)
            registerCancel {
                firstCancelled.set(true)
                cancelled.countDown()
            }
            try {
                if (request.trackName == "first") {
                    firstStarted.countDown()
                    cancelled.await(5, TimeUnit.SECONDS)
                    BRouterEngine.ExecutionOutput(errorMessage = "terminated")
                } else {
                    BRouterEngine.ExecutionOutput(body = "{\"type\":\"FeatureCollection\"}")
                }
            } finally {
                activeCount.decrementAndGet()
            }
        }

        val engine = BRouterEngine(segDir, profDir, timeoutMs = 5_000L, memoryClassMb = 64, executor = fakeExecutor)
        engine.start()

        val pool = Executors.newFixedThreadPool(2)
        try {
            val f1 = pool.submit<BRouterEngine.RouteResult> {
                engine.route(
                    mapOf(
                        "lonlats" to "8.54,47.37|8.55,47.38",
                        "profile" to "trekking",
                        "format" to "geojson",
                        "trackname" to "first",
                    ),
                )
            }
            assertTrue("First route should start", firstStarted.await(3, TimeUnit.SECONDS))

            val f2 = pool.submit<BRouterEngine.RouteResult> {
                engine.route(
                    mapOf(
                        "lonlats" to "8.54,47.37|8.56,47.39",
                        "profile" to "trekking",
                        "format" to "geojson",
                        "trackname" to "second",
                    ),
                )
            }

            val r1 = f1.get(5, TimeUnit.SECONDS)
            val r2 = f2.get(5, TimeUnit.SECONDS)

            assertTrue("In-flight route must be cancelled", firstCancelled.get())
            assertEquals(1, maxObservedConcurrent.get())
            assertTrue("First request should report Cancelled, got $r1", r1 is BRouterEngine.RouteResult.Cancelled)
            assertTrue("Latest request should succeed, got $r2", r2 is BRouterEngine.RouteResult.Success)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun stopRejectsNewRoutesWithServiceUnavailable() {
        val engine = BRouterEngine(tempFolder.newFolder("s"), tempFolder.newFolder("p"))
        engine.start()
        engine.stop()

        val res = engine.route(
            mapOf("lonlats" to "8.54,47.37|8.55,47.38", "profile" to "trekking"),
        )
        assertTrue(res is BRouterEngine.RouteResult.Error)
        assertEquals(503, (res as BRouterEngine.RouteResult.Error).httpStatus)
    }

    @Test
    fun realBRouterCoreValidatesAuthenticProfileAndReportsMissingSegment() {
        val segDir = tempFolder.newFolder("real_segments4")
        val profDir = tempFolder.newFolder("real_profiles2")

        // Copy authentic lookups.dat and shortest.brf from project assets
        val assetsProfiles = File("src/main/assets/brouter/profiles2")
        File(assetsProfiles, "lookups.dat").copyTo(File(profDir, "lookups.dat"))
        File(assetsProfiles, "shortest.brf").copyTo(File(profDir, "shortest.brf"))

        val engine = BRouterEngine(segDir, profDir)
        engine.start()

        val validBrf = File(profDir, "shortest.brf").readText()
        val savedValid = engine.saveCustomProfile(null, validBrf)
        assertTrue(savedValid.profileId.startsWith("custom_"))
        assertNull("Authentic profile should validate cleanly", savedValid.error)

        val savedInvalid = engine.saveCustomProfile(null, "---context:global\nnot_a_valid_expression ???")
        assertNotNull("Malformed profile should report validation error", savedInvalid.error)

        val missingSegRes = engine.route(
            mapOf(
                "lonlats" to "8.5417,47.3769|8.5500,47.3800",
                "profile" to "shortest",
                "format" to "geojson",
            ),
        )
        assertTrue("Expected Error when .rd5 segment missing, got $missingSegRes", missingSegRes is BRouterEngine.RouteResult.Error)
        val errMsg = (missingSegRes as BRouterEngine.RouteResult.Error).message
        assertTrue("Error should mention missing datafile/position, got: $errMsg", errMsg.contains("datafile", ignoreCase = true) || errMsg.contains("not mapped", ignoreCase = true))
    }

    @Test
    fun allEightBundledProfilesParseCleanlyAgainstLookupsDat() {
        val segDir = tempFolder.newFolder("all_prof_seg")
        val profDir = tempFolder.newFolder("all_prof_dir")
        val assetsProfiles = File("src/main/assets/brouter/profiles2")
        File(assetsProfiles, "lookups.dat").copyTo(File(profDir, "lookups.dat"))

        val engine = BRouterEngine(segDir, profDir)
        engine.start()

        val bundled = com.offlinebrouter.storage.FileStoreRules.BUNDLED_PROFILES
        assertEquals(8, bundled.size)
        for (name in bundled) {
            val brfFile = File(assetsProfiles, "$name.brf")
            assertTrue("Missing bundled profile asset: $name.brf", brfFile.isFile)
            val result = engine.saveCustomProfile("custom_verify_$name", brfFile.readText())
            assertNull("Bundled profile $name.brf failed validation: ${result.error}", result.error)
        }
    }
}
