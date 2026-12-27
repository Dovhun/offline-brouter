package com.offlinebrouter.ble

import com.offlinebrouter.ble.GarminUploadSession.UploadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GarminCancellationTest {

    @Test
    fun `uploadCourse rethrows CancellationException without emitting UploadState Failed`() = runBlocking {
        val awaitingNotification = CompletableDeferred<Unit>()
        val states = ArrayList<UploadState>()

        val hangingTransport = object : GarminUploadSession.Transport {
            override val negotiatedMtu: Int = 188
            override suspend fun writePacket(bytes: ByteArray, preferNoResponse: Boolean) = Unit
            override suspend fun awaitNotification(timeoutMs: Long): ByteArray? {
                awaitingNotification.complete(Unit)
                delay(10_000L)
                return null
            }
        }

        val session = GarminUploadSession(
            transport = hangingTransport,
            onState = { states.add(it) },
            config = GarminUploadSession.Config(registerTimeoutMs = 10_000L),
        )

        val job = async { session.uploadCourse(byteArrayOf(1, 2, 3, 4)) }
        awaitingNotification.await()
        job.cancel()

        val rethrown = try {
            job.await()
            false
        } catch (_: CancellationException) {
            true
        }

        assertTrue("CancellationException must propagate out of uploadCourse", rethrown)
        assertFalse(
            "Cancellation must never emit UploadState.Failed, states=$states",
            states.any { it is UploadState.Failed },
        )
    }

    @Test
    fun `uploadAcrossTransports propagates CancellationException without falling back or failing`() = runBlocking {
        val startedFirst = CompletableDeferred<Unit>()
        val states = ArrayList<UploadState>()
        var activatedCount = 0

        val slowTransport = object : GarminUploadSession.Transport {
            override val negotiatedMtu: Int = 188
            override suspend fun writePacket(bytes: ByteArray, preferNoResponse: Boolean) = Unit
            override suspend fun awaitNotification(timeoutMs: Long): ByteArray? {
                startedFirst.complete(Unit)
                delay(10_000L)
                return null
            }
        }

        val job = async {
            GarminUploadSession.uploadAcrossTransports(
                transports = listOf(slowTransport, slowTransport),
                fitBytes = byteArrayOf(1, 2, 3, 4),
                onState = { states.add(it) },
                onPairActivate = { activatedCount++ },
            )
        }
        startedFirst.await()
        job.cancel()

        val rethrown = try {
            job.await()
            false
        } catch (_: CancellationException) {
            true
        }

        assertTrue("CancellationException must propagate out of uploadAcrossTransports", rethrown)
        assertTrue("Second transport must not be probed after cancellation", activatedCount == 1)
        assertFalse("UploadState.Failed must not be emitted on cancellation", states.any { it is UploadState.Failed })
    }
}
