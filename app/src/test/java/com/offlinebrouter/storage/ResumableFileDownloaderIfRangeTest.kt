package com.offlinebrouter.storage

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

class ResumableFileDownloaderIfRangeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `sends If-Range from attempt 0 ETag on retry and cleanly overwrites tmp on 200 OK`() = runBlocking {
        val v1Payload = ByteArray(20_000) { i -> ((i * 7 + 1) and 0xFF).toByte() }
        val v2Payload = ByteArray(18_000) { i -> ((i * 13 + 99) and 0xFF).toByte() }
        val receivedIfRanges = Collections.synchronizedList(ArrayList<String?>())
        val receivedRanges = Collections.synchronizedList(ArrayList<String?>())
        val attempt = AtomicInteger(0)
        val firstChunkWritten = CountDownLatch(1)

        withRawTcpServer(
            handler = { socket, headers ->
                val n = attempt.getAndIncrement()
                receivedIfRanges.add(headers["if-range"])
                receivedRanges.add(headers["range"])
                val out = socket.getOutputStream()
                if (n == 0) {
                    out.write(
                        ("HTTP/1.1 200 OK\r\n" +
                            "ETag: \"rd5-v1\"\r\n" +
                            "Content-Length: ${v1Payload.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(),
                    )
                    out.write(v1Payload, 0, 8_000)
                    out.flush()
                    firstChunkWritten.await(3, TimeUnit.SECONDS)
                    socket.setSoLinger(true, 0)
                } else {
                    // Server notices If-Range mismatch ("rd5-v1" != "rd5-v2") and sends full 200 OK with v2
                    out.write(
                        ("HTTP/1.1 200 OK\r\n" +
                            "ETag: \"rd5-v2\"\r\n" +
                            "Content-Length: ${v2Payload.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(),
                    )
                    out.write(v2Payload)
                    out.flush()
                }
            },
        ) { url ->
            val target = File(tempFolder.root, "E25_N45.rd5")
            val finalSize = ResumableFileDownloader.downloadWithResume(
                url = url,
                targetFile = target,
                backoffMs = longArrayOf(10L, 10L),
                onProgress = { dl, _ -> if (dl >= 8_000L) firstChunkWritten.countDown() },
            )
            assertEquals(v2Payload.size.toLong(), finalSize)
            assertArrayEquals(v2Payload, target.readBytes())
            assertFalse(File(tempFolder.root, "E25_N45.rd5.tmp").exists())
            assertEquals(null, receivedIfRanges[0])
            assertEquals("\"rd5-v1\"", receivedIfRanges[1])
            assertEquals("bytes=8000-", receivedRanges[1])
        }
    }

    @Test
    fun `falls back to Last-Modified for If-Range when ETag is weak and resumes with 206`() = runBlocking {
        val payload = ByteArray(16_000) { i -> ((i * 19 + 3) and 0xFF).toByte() }
        val lastMod = "Mon, 01 Jan 2026 00:00:00 GMT"
        val receivedIfRanges = Collections.synchronizedList(ArrayList<String?>())
        val attempt = AtomicInteger(0)
        val firstChunkWritten = CountDownLatch(1)

        withRawTcpServer(
            handler = { socket, headers ->
                val n = attempt.getAndIncrement()
                receivedIfRanges.add(headers["if-range"])
                val out = socket.getOutputStream()
                if (n == 0) {
                    out.write(
                        ("HTTP/1.1 200 OK\r\n" +
                            "ETag: W/\"weak-ignored\"\r\n" +
                            "Last-Modified: $lastMod\r\n" +
                            "Content-Length: ${payload.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(),
                    )
                    out.write(payload, 0, 6_000)
                    out.flush()
                    firstChunkWritten.await(3, TimeUnit.SECONDS)
                    socket.setSoLinger(true, 0)
                } else {
                    val start = Regex("bytes=(\\d+)-").find(headers["range"].orEmpty())!!.groupValues[1].toInt()
                    val rem = payload.size - start
                    out.write(
                        ("HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Range: bytes $start-${payload.size - 1}/${payload.size}\r\n" +
                            "Content-Length: $rem\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(),
                    )
                    out.write(payload, start, rem)
                    out.flush()
                }
            },
        ) { url ->
            val target = File(tempFolder.root, "E30_N50.rd5")
            ResumableFileDownloader.downloadWithResume(
                url = url,
                targetFile = target,
                backoffMs = longArrayOf(10L, 10L),
                onProgress = { dl, _ -> if (dl >= 6_000L) firstChunkWritten.countDown() },
            )
            assertArrayEquals(payload, target.readBytes())
            assertEquals(null, receivedIfRanges[0])
            assertEquals(lastMod, receivedIfRanges[1])
        }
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
                    reader.readLine()
                    val headers = LinkedHashMap<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val sep = line.indexOf(':')
                        if (sep > 0) headers[line.substring(0, sep).trim().lowercase()] = line.substring(sep + 1).trim()
                    }
                    handler(sock, headers)
                } catch (_: Exception) {
                } finally {
                    runCatching { sock.close() }
                }
            }
        }
        try {
            block("http://127.0.0.1:${server.localPort}/tile.rd5")
        } finally {
            runCatching { server.close() }
            worker.join(1_000L)
        }
    }
}
