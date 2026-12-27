package com.offlinebrouter.server

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class LocalHttpServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var profilesDir: File
    private lateinit var tilesDir: File
    private lateinit var engine: BRouterEngine
    private lateinit var server: LocalHttpServer
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        val segmentsDir = tempFolder.newFolder("segments4")
        profilesDir = tempFolder.newFolder("profiles2")
        tilesDir = tempFolder.newFolder("tiles")

        File(profilesDir, "trekking.brf").writeText("---context:global\n")
        File(profilesDir, "lookups.dat").writeText("lookup-secret")

        engine = BRouterEngine(segmentsDir, profilesDir).apply { start() }

        val staticAssets = mapOf(
            "index.html" to "<html><body>BRouter</body></html>".toByteArray(),
            "config.js" to "BR.conf = {};".toByteArray(),
            "fonts/Noto Sans Regular/0-255.pbf" to byteArrayOf(0x0A, 0x01, 0x41),
            "fonts/Noto Sans Regular/1024-1279.pbf" to byteArrayOf(0x0A, 0x02, 0x04, 0x10),
        )
        server = LocalHttpServer(
            engine = engine,
            profilesDir = profilesDir,
            tilesDir = tilesDir,
            assetOpener = { path -> staticAssets[path]?.inputStream() },
            port = 0,
        )
        server.startServer()
        baseUrl = "http://${LocalHttpServer.BIND_HOST}:${server.listeningPort}"
    }

    @After
    fun tearDown() {
        server.stopServer()
        engine.stop()
    }

    @Test
    fun servesStaticAssetsAndRejectsTraversal() {
        val ok = request("GET", "/")
        assertEquals(200, ok.code)
        assertTrue(ok.contentType.orEmpty().startsWith("text/html"))
        assertEquals("no-store", ok.headers["Cache-Control"])
        assertEquals("<html><body>BRouter</body></html>", String(ok.body))
        assertEquals(404, request("GET", "/does-not-exist.js").code)
        assertEquals(400, request("GET", "/..%2Fsecret.txt").code)
    }

    @Test
    fun servesBaseAndContoursPmtilesWithHead206And416() {
        val baseData = ByteArray(100) { i -> (i + 1).toByte() }
        val contourData = ByteArray(60) { i -> (i + 50).toByte() }
        File(tilesDir, "base.pmtiles").writeBytes(baseData)
        File(tilesDir, "contours.pmtiles").writeBytes(contourData)

        for ((path, data) in listOf("/tiles/base.pmtiles" to baseData, "/tiles/contours.pmtiles" to contourData)) {
            val head = request("HEAD", path)
            assertEquals(200, head.code)
            assertEquals(data.size.toString(), head.headers["Content-Length"])
            assertEquals("bytes", head.headers["Accept-Ranges"])
            assertNotNull(head.headers["ETag"])
            val expose = head.headers["Access-Control-Expose-Headers"].orEmpty()
            assertTrue(expose.contains("Accept-Ranges") && expose.contains("Content-Range") && expose.contains("ETag"))
            assertEquals(0, head.body.size)

            val partial = request("GET", path, mapOf("Range" to "bytes=10-29"))
            assertEquals(206, partial.code)
            assertEquals("bytes 10-29/${data.size}", partial.headers["Content-Range"])
            assertEquals("20", partial.headers["Content-Length"])
            assertArrayEquals(data.copyOfRange(10, 30), partial.body)

            val oob = request("GET", path, mapOf("Range" to "bytes=500-600"))
            assertEquals(416, oob.code)
            assertEquals("bytes */${data.size}", oob.headers["Content-Range"])
        }

        val layers = request("GET", "/api/layers")
        assertEquals(200, layers.code)
        assertEquals("{\"base\":true,\"contours\":true}", String(layers.body))
    }

    @Test
    fun servesLocalCyrillicAndLatinFontGlyphsAndRejectsInvalidPaths() {
        val latin = request("GET", "/fonts/Noto%20Sans%20Regular/0-255.pbf")
        assertEquals(200, latin.code)
        assertTrue(latin.contentType.orEmpty().startsWith("application/x-protobuf"))
        assertArrayEquals(byteArrayOf(0x0A, 0x01, 0x41), latin.body)

        val cyrillicHead = request("HEAD", "/fonts/Noto%20Sans%20Regular/1024-1279.pbf")
        assertEquals(200, cyrillicHead.code)
        assertEquals("4", cyrillicHead.headers["Content-Length"])
        assertEquals(0, cyrillicHead.body.size)

        // Unbundled valid glyph range returns empty 200 PBF so MapLibre never aborts the whole tile
        val unbundled = request("GET", "/fonts/Noto%20Sans%20Regular/4096-4351.pbf")
        assertEquals(200, unbundled.code)
        assertTrue(unbundled.contentType.orEmpty().startsWith("application/x-protobuf"))
        assertEquals(0, unbundled.body.size)

        assertEquals(400, request("GET", "/fonts/..%2Fsecret/0-255.pbf").code)
        assertEquals(400, request("GET", "/fonts/Noto%20Sans%20Regular/evil.js").code)
    }

    @Test
    fun rejectsTraversalOnTilesAndProfilesEndpoints() {
        assertEquals(400, request("GET", "/tiles/..%2Fprofiles2%2Ftrekking.brf").code)
        assertEquals(400, request("GET", "/brouter/profiles2/..%2Fsecret.brf").code)
        assertEquals(403, request("GET", "/brouter/profiles2/lookups.dat").code)

        val prof = request("GET", "/brouter/profiles2/trekking.brf")
        assertEquals(200, prof.code)
        assertEquals("---context:global\n", String(prof.body))

        val profilesApi = request("GET", "/api/profiles")
        assertEquals(200, profilesApi.code)
        assertEquals("[\"trekking\"]", String(profilesApi.body))
    }

    @Test
    fun servesRegionManifestAndRangeRegionPmtiles() {
        val regionDir = tempFolder.newFolder("regions")
        val regionBytes = ByteArray(80) { i -> (i + 11).toByte() }
        val regionFile = File(regionDir, "ua_ternopil.pmtiles").apply { writeBytes(regionBytes) }

        val regServer = LocalHttpServer(
            engine = engine,
            profilesDir = profilesDir,
            tilesDir = tilesDir,
            assetOpener = { null },
            port = 0,
            regionManifestProvider = { "{\"version\":1,\"archives\":[{\"id\":\"ua_ternopil\"}]}" },
            regionSourceResolver = { id ->
                if (id == "ua_ternopil") RangeFileResponder.FileByteRangeSource(regionFile) else null
            },
            hasBaseMapProvider = { true },
        )
        regServer.startServer()
        try {
            val regBase = "http://${LocalHttpServer.BIND_HOST}:${regServer.listeningPort}"
            val manifestConn = URL("$regBase/pmtiles/manifest.json").openConnection() as HttpURLConnection
            assertEquals(200, manifestConn.responseCode)
            assertEquals("no-store", manifestConn.getHeaderField("Cache-Control"))
            assertTrue(String(manifestConn.inputStream.use { it.readBytes() }).contains("ua_ternopil"))
            manifestConn.disconnect()

            val rangeConn = (URL("$regBase/pmtiles/region/ua_ternopil.pmtiles").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=5-14")
            }
            assertEquals(206, rangeConn.responseCode)
            assertEquals("bytes 5-14/80", rangeConn.getHeaderField("Content-Range"))
            assertArrayEquals(regionBytes.copyOfRange(5, 15), rangeConn.inputStream.use { it.readBytes() })
            rangeConn.disconnect()

            val badConn = URL("$regBase/pmtiles/region/..%2Fsecret.pmtiles").openConnection() as HttpURLConnection
            assertEquals(400, badConn.responseCode)
            badConn.disconnect()

            val layersConn = URL("$regBase/api/layers").openConnection() as HttpURLConnection
            assertEquals("{\"base\":true,\"contours\":false}", String(layersConn.inputStream.use { it.readBytes() }))
            layersConn.disconnect()
        } finally {
            regServer.stopServer()
        }
    }

    private data class HttpResp(
        val code: Int,
        val contentType: String?,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    private fun request(
        method: String,
        path: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpResp {
        val conn = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { it.readBytes() } ?: ByteArray(0)
            val headers = LinkedHashMap<String, String>()
            conn.headerFields.forEach { (k, v) ->
                if (k != null && !v.isNullOrEmpty()) headers[k] = v[0]
            }
            HttpResp(code, conn.contentType, headers, body)
        } finally {
            conn.disconnect()
        }
    }
}
