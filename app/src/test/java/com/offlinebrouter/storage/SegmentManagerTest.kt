package com.offlinebrouter.storage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SegmentManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun resumesRd5DownloadWithRange206AfterMidStreamSocketAborts() = runBlocking {
        val payload = ByteArray(40_000) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        val receivedRanges = Collections.synchronizedList(ArrayList<String?>())
        val receivedConnections = Collections.synchronizedList(ArrayList<String?>())
        val attemptCounter = AtomicInteger(0)
        val firstChunkRead = CountDownLatch(1)
        val secondChunkRead = CountDownLatch(1)

        withRawTcpServer(
            handler = { socket, headers ->
                val attempt = attemptCounter.getAndIncrement()
                receivedRanges.add(headers["range"])
                receivedConnections.add(headers["connection"])
                val out = socket.getOutputStream()
                when (attempt) {
                    0 -> {
                        // Send 200 OK with first 12,000 bytes, wait until client writes them, then RST socket
                        out.write(
                            "HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray(),
                        )
                        out.write(payload, 0, 12_000)
                        out.flush()
                        firstChunkRead.await(3, TimeUnit.SECONDS)
                        socket.setSoLinger(true, 0) // simulate mid-stream ECONNABORTED / RST
                    }
                    1 -> {
                        // Resume from 12,000 with 206 Partial Content, wait until read, then drop again
                        val start = parseRangeStart(headers["range"])
                        val rem = payload.size - start
                        out.write(
                            ("HTTP/1.1 206 Partial Content\r\n" +
                                "Content-Range: bytes $start-${payload.size - 1}/${payload.size}\r\n" +
                                "Content-Length: $rem\r\nConnection: close\r\n\r\n").toByteArray(),
                        )
                        out.write(payload, start, 10_000)
                        out.flush()
                        secondChunkRead.await(3, TimeUnit.SECONDS)
                        socket.setSoLinger(true, 0)
                    }
                    else -> {
                        // Final resume delivers remaining bytes completely
                        val start = parseRangeStart(headers["range"])
                        val rem = payload.size - start
                        out.write(
                            ("HTTP/1.1 206 Partial Content\r\n" +
                                "Content-Range: bytes $start-${payload.size - 1}/${payload.size}\r\n" +
                                "Content-Length: $rem\r\nConnection: close\r\n\r\n").toByteArray(),
                        )
                        out.write(payload, start, rem)
                        out.flush()
                    }
                }
            },
        ) { url ->
            val target = File(tempFolder.root, "E20_N45.rd5")
            var lastBytes = 0L
            var lastTotal = 0L
            val finalSize = ResumableFileDownloader.downloadWithResume(
                url = url,
                targetFile = target,
                backoffMs = longArrayOf(10L, 10L, 10L, 10L, 10L),
                onProgress = { dl, tot ->
                    lastBytes = dl
                    lastTotal = tot
                    if (dl >= 12_000L) firstChunkRead.countDown()
                    if (dl >= 22_000L) secondChunkRead.countDown()
                },
            )

            assertEquals(payload.size.toLong(), finalSize)
            assertArrayEquals(payload, target.readBytes())
            assertFalse(File(tempFolder.root, "E20_N45.rd5.tmp").exists())
            assertEquals(payload.size.toLong(), lastBytes)
            assertEquals(payload.size.toLong(), lastTotal)
            assertEquals(3, attemptCounter.get())
            assertEquals(null, receivedRanges[0])
            assertEquals("bytes=12000-", receivedRanges[1])
            assertEquals("bytes=22000-", receivedRanges[2])
            assertEquals("close", receivedConnections[1]?.lowercase())
            assertEquals("close", receivedConnections[2]?.lowercase())
        }
    }

    @Test
    fun restartsCleanlyWhenServerResponds200InsteadOf206OnRetry() = runBlocking {
        val payload = ByteArray(16_000) { i -> (i and 0xFF).toByte() }
        val attemptCounter = AtomicInteger(0)

        withRawTcpServer(
            handler = { socket, _ ->
                val out = socket.getOutputStream()
                if (attemptCounter.getAndIncrement() == 0) {
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(payload, 0, 5_000)
                    out.flush()
                } else {
                    // Server ignores Range and sends full 200 OK
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(payload)
                    out.flush()
                }
            },
        ) { url ->
            val target = File(tempFolder.root, "E25_N45.rd5")
            ResumableFileDownloader.downloadWithResume(
                url = url,
                targetFile = target,
                backoffMs = longArrayOf(10L, 10L),
            )
            assertArrayEquals(payload, target.readBytes())
        }
    }

    @Test
    fun preservesExistingRd5FileOnCancellationAndCleansTmp() = runBlocking {
        val existingBytes = "original-valid-rd5-content".toByteArray()
        val target = File(tempFolder.root, "E25_N50.rd5").apply { writeBytes(existingBytes) }

        withRawTcpServer(
            handler = { socket, _ ->
                val out = socket.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nContent-Length: 50000\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(ByteArray(1000))
                out.flush()
                // Drop immediately to enter retry backoff where cancellation occurs
            },
        ) { url ->
            val job = async {
                ResumableFileDownloader.downloadWithResume(
                    url = url,
                    targetFile = target,
                    backoffMs = longArrayOf(5_000L),
                )
            }
            delay(150L)
            job.cancel()
            val caught = try { job.await(); false } catch (_: CancellationException) { true }
            assertTrue(caught)
            assertArrayEquals(existingBytes, target.readBytes())
            assertFalse(File(tempFolder.root, "E25_N50.rd5.tmp").exists())
        }
    }

    @Test
    fun httpRangeFetcherRetriesOnMidStreamDropWithFreshConnection() {
        val payload = ByteArray(1024) { i -> ((i * 13) and 0xFF).toByte() }
        val attempts = AtomicInteger(0)
        val retryConnHeaders = Collections.synchronizedList(ArrayList<String?>())

        withRawTcpServer(
            handler = { socket, headers ->
                retryConnHeaders.add(headers["connection"])
                val out = socket.getOutputStream()
                if (attempts.getAndIncrement() == 0) {
                    out.write("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-1023/1024\r\nContent-Length: 1024\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(payload, 0, 200)
                    out.flush()
                    socket.setSoLinger(true, 0)
                } else {
                    out.write("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-1023/1024\r\nContent-Length: 1024\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(payload)
                    out.flush()
                }
            },
        ) { url ->
            val fetcher = PmtilesBboxPlanner.HttpRangeFetcher(maxRetries = 3, backoffMs = longArrayOf(10L, 10L, 10L))
            val result = fetcher.fetchRangeCancellable(url, 0L, 1023L) { false }
            assertArrayEquals(payload, result)
            assertEquals(2, attempts.get())
            assertEquals("close", retryConnHeaders[1]?.lowercase())
        }
    }

    @Test
    fun appendsBatteryOptimizationHintOnlyWhenRestrictedAndSocketAborted() {
        val abortMsg = "Failed: Routing tile E20_N45.rd5 failed: Software caused connection abort"
        val withHint = com.offlinebrouter.ui.BatteryOptBannerController.appendHintIfNeeded(abortMsg, isIgnoringBatteryOpt = false)
        assertTrue(withHint.contains(com.offlinebrouter.ui.BatteryOptBannerController.BATTERY_ERROR_HINT))

        val noHintWhenUnrestricted =
            com.offlinebrouter.ui.BatteryOptBannerController.appendHintIfNeeded(abortMsg, isIgnoringBatteryOpt = true)
        assertEquals(abortMsg, noHintWhenUnrestricted)

        val otherError = "Failed: HTTP 500 from server"
        assertEquals(
            otherError,
            com.offlinebrouter.ui.BatteryOptBannerController.appendHintIfNeeded(otherError, isIgnoringBatteryOpt = false),
        )
    }

    private fun parseRangeStart(header: String?): Int {
        val raw = header ?: return 0
        val m = Regex("bytes=(\\d+)-").find(raw) ?: return 0
        return m.groupValues[1].toInt()
    }

    private inline fun withRawTcpServer(
        crossinline handler: (Socket, Map<String, String>) -> Unit,
        block: (url: String) -> Unit,
    ) {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = try { server.accept() } catch (_: Exception) { break }
                try {
                    sock.soTimeout = 5_000
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    reader.readLine() // request line
                    val headers = LinkedHashMap<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val sep = line.indexOf(':')
                        if (sep > 0) headers[line.substring(0, sep).trim().lowercase()] = line.substring(sep + 1).trim()
                    }
                    handler(sock, headers)
                } catch (_: Exception) {
                    // expected on abrupt abort simulation
                } finally {
                    runCatching { sock.close() }
                }
            }
        }
        try {
            block("http://127.0.0.1:${server.localPort}/E20_N45.rd5")
        } finally {
            runCatching { server.close() }
            worker.join(1_000L)
        }
    }
}
