package com.offlinebrouter.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL

class LocalHttpServerSecurityTest {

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

        engine = BRouterEngine(segmentsDir, profilesDir).apply { start() }
        server = LocalHttpServer(
            engine = engine,
            profilesDir = profilesDir,
            tilesDir = tilesDir,
            assetOpener = { path ->
                if (path == "index.html") "<html></html>".byteInputStream() else null
            },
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
    fun `cors headers restrict Access-Control-Allow-Origin to exact local loopback origin`() {
        val expected = LocalHttpServer.ALLOWED_ORIGIN
        assertEquals("http://127.0.0.1:17777", expected)

        for ((method, path) in listOf("GET" to "/", "GET" to "/api/layers", "OPTIONS" to "/brouter")) {
            val conn = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 3_000
                readTimeout = 3_000
            }
            try {
                assertEquals(200, conn.responseCode)
                assertEquals(expected, conn.getHeaderField("Access-Control-Allow-Origin"))
            } finally {
                conn.disconnect()
            }
        }
    }

    @Test
    fun `brouter and profile upload reject disallowed Origin with 403 and allow loopback origin`() {
        val badOrigins = listOf("https://evil.example", "http://localhost:17777", "http://127.0.0.1:8080", "null")
        for (bad in badOrigins) {
            val routeCode = sendRawHttp(
                "GET /brouter?lonlats=24.0,49.0|24.1,49.1&profile=trekking HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\nOrigin: $bad\r\nConnection: close\r\n\r\n",
            )
            assertEquals("Expected 403 for /brouter Origin=$bad", 403, routeCode)

            val uploadCode = sendRawHttp(
                "POST /brouter/profile HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\nOrigin: $bad\r\nContent-Length: 4\r\nConnection: close\r\n\r\ntest",
            )
            assertEquals("Expected 403 for /brouter/profile Origin=$bad", 403, uploadCode)
        }

        val okUploadCode = sendRawHttp(
            "POST /brouter/profile HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nOrigin: ${LocalHttpServer.ALLOWED_ORIGIN}\r\n" +
                "Content-Length: 17\r\nConnection: close\r\n\r\n---context:global",
        )
        assertEquals(200, okUploadCode)
    }

    @Test
    fun `profile upload rejects oversized or invalid Content-Length with 413 before reading body`() {
        // Declare 50 MB without sending a single body byte: if parseBody were invoked it would block/timeout
        val hugeCode = sendRawHttp(
            "POST /brouter/profile HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nContent-Length: 50000000\r\nConnection: close\r\n\r\n",
        )
        assertEquals(413, hugeCode)

        val overLimit = LocalHttpServer.MAX_PROFILE_POST_BYTES + 1L
        val boundaryCode = sendRawHttp(
            "POST /brouter/profile HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nContent-Length: $overLimit\r\nConnection: close\r\n\r\n",
        )
        assertEquals(413, boundaryCode)

        val missingLenCode = sendRawHttp(
            "POST /brouter/profile HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nConnection: close\r\n\r\n",
        )
        assertEquals(413, missingLenCode)

        val invalidLenCode = sendRawHttp(
            "POST /brouter/profile HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nContent-Length: not-a-number\r\nConnection: close\r\n\r\n",
        )
        assertEquals(413, invalidLenCode)
    }

    @Test
    fun `post brouter enforces Content-Length before parseBody while get brouter is unaffected`() {
        val missingLenCode = sendRawHttp(
            "POST /brouter HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nConnection: close\r\n\r\n",
        )
        assertEquals(413, missingLenCode)

        val overLimit = LocalHttpServer.MAX_ROUTE_POST_BYTES + 1L
        val oversizedCode = sendRawHttp(
            "POST /brouter HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nContent-Length: $overLimit\r\nConnection: close\r\n\r\n",
        )
        assertEquals(413, oversizedCode)

        // Normal GET /brouter without Content-Length reaches the router (400 missing params/segments, never 413)
        val getCode = sendRawHttp(
            "GET /brouter?lonlats=24.0,49.0|24.1,49.1&profile=trekking HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nConnection: close\r\n\r\n",
        )
        assertTrue("GET /brouter must not be rejected with 413, got $getCode", getCode != 413 && getCode != 403)
    }

    @Test
    fun `profile upload allows Cyrillic UTF-8 body above MAX_PROFILE_CHARS bytes when char count is within limit`() {
        // 60,000 Cyrillic letters = 120,000 UTF-8 bytes (> MAX_PROFILE_CHARS), but ~60,020 chars (< MAX_PROFILE_CHARS)
        val cyrillicProfile = "---context:global\n# " + "а".repeat(60_000)
        val bodyBytes = cyrillicProfile.toByteArray(Charsets.UTF_8)
        assertTrue(bodyBytes.size > BRouterEngine.MAX_PROFILE_CHARS)
        assertTrue(cyrillicProfile.length <= BRouterEngine.MAX_PROFILE_CHARS)

        val conn = (URL("$baseUrl/brouter/profile").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 5_000
            readTimeout = 5_000
            setRequestProperty("Origin", LocalHttpServer.ALLOWED_ORIGIN)
            setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            setFixedLengthStreamingMode(bodyBytes.size)
        }
        try {
            conn.outputStream.use { it.write(bodyBytes) }
            assertEquals(200, conn.responseCode)
            val resp = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            assertTrue("Expected profileid JSON response, got: $resp", resp.contains("\"profileid\":\"custom_"))
        } finally {
            conn.disconnect()
        }
    }

    @Test
    fun `saveCustomProfile caps distinct files in profiles2 custom directory while allowing overwrite`() {
        for (i in 1..BRouterEngine.MAX_CUSTOM_PROFILES) {
            engine.saveCustomProfile("p$i", "---context:global\n")
        }
        // Overwriting an existing custom profile must still succeed
        val updated = engine.saveCustomProfile("p1", "---context:global\n# updated")
        assertEquals("custom_p1", updated.profileId)

        // Creating one beyond MAX_CUSTOM_PROFILES must fail
        val rejected = runCatching { engine.saveCustomProfile("overflow_profile", "---context:global\n") }.isFailure
        assertTrue("Expected custom profile cap to reject profile #${BRouterEngine.MAX_CUSTOM_PROFILES + 1}", rejected)
    }

    private fun sendRawHttp(rawRequest: String): Int {
        Socket(LocalHttpServer.BIND_HOST, server.listeningPort).use { sock ->
            sock.soTimeout = 3_000
            sock.getOutputStream().apply {
                write(rawRequest.toByteArray(Charsets.US_ASCII))
                flush()
            }
            val statusLine = BufferedReader(InputStreamReader(sock.getInputStream())).readLine()
                ?: error("Empty HTTP response")
            return statusLine.split(' ')[1].toInt()
        }
    }
}
