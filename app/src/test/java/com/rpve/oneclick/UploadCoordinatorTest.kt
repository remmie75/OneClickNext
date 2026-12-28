package com.rpve.oneclick

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class UploadCoordinatorTest {
    private fun target(id: String, type: DestinationType = DestinationType.WEBHOOK, enabled: Boolean = true) =
        TargetConfig(id = id, name = id, type = type, url = "https://example.test/$id", enabled = enabled)

    @Test
    fun fansOutConcurrentlyAndWaitsForEveryTargetBeforeCleanup() = runTest {
        val file = File.createTempFile("oneclick-fanout", ".jpg")
        try {
            val gates = DestinationType.entries.associateWith { CompletableDeferred<Unit>() }
            val started = mutableSetOf<DestinationType>()
            var cleanups = 0
            val coordinator = UploadCoordinator(this, CaptureUploader { target, _, listener ->
                started += target.type
                listener.onProgress(UploadProgress(1, 2))
                gates.getValue(target.type).await()
                UploadResult.Success("ok")
            }) {
                cleanups++
                it.delete()
            }
            coordinator.enqueue(file, DestinationType.entries.map { target(it.name, it) })
            runCurrent()
            assertEquals(DestinationType.entries.toSet(), started)
            assertTrue(coordinator.captures.value.single().transfers.all { it.progress == UploadProgress(1, 2) })
            gates.getValue(DestinationType.WEBHOOK).complete(Unit)
            gates.getValue(DestinationType.WEBDAV).complete(Unit)
            runCurrent()
            assertTrue(file.exists())
            assertEquals(0, cleanups)
            gates.getValue(DestinationType.FTP).complete(Unit)
            advanceUntilIdle()
            assertFalse(file.exists())
            assertEquals(1, cleanups)
            assertTrue(coordinator.captures.value.single().transfers.all { it.status == TransferStatus.SUCCEEDED })
        } finally {
            file.delete()
        }
    }

    @Test
    fun partialFailureDoesNotBlockLaterCapturesAndRetryOnlyResendsFailures() = runTest {
        val first = File.createTempFile("oneclick-first", ".jpg")
        val second = File.createTempFile("oneclick-second", ".mp4")
        try {
            val attempts = mutableMapOf<Pair<String, String>, Int>()
            val coordinator = UploadCoordinator(this, CaptureUploader { target, file, _ ->
                val key = file.name to target.id
                val count = attempts.getOrDefault(key, 0) + 1
                attempts[key] = count
                if (file == first && target.id == "a" && count == 1) UploadResult.Failure("offline", true)
                else UploadResult.Success("ok")
            })
            coordinator.enqueue(first, listOf(target("a"), target("b")))
            coordinator.enqueue(second, listOf(target("a"), target("b")))
            advanceUntilIdle()
            assertTrue(first.exists())
            assertFalse(second.exists())
            val failed = coordinator.captures.value.first()
            assertTrue(failed.canRetry)
            assertEquals("offline", failed.transfers.first().message)
            coordinator.retry(failed.id)
            coordinator.retry(failed.id)
            advanceUntilIdle()
            assertEquals(2, attempts[first.name to "a"])
            assertEquals(1, attempts[first.name to "b"])
            assertFalse(first.exists())
            assertFalse(coordinator.captures.value.first().canRetry)
        } finally {
            first.delete()
            second.delete()
        }
    }

    @Test
    fun snapshotsEnabledConfigurationsAndSerializesCaptures() = runTest {
        val gate = CompletableDeferred<Unit>()
        val first = File.createTempFile("oneclick-snapshot", ".jpg")
        val second = File.createTempFile("oneclick-next", ".jpg")
        try {
            val original = target("a").copy(password = "test-only", url = "https://original.test")
            val targets = mutableListOf(original, target("off", enabled = false))
            val received = mutableListOf<Pair<File, TargetConfig>>()
            val coordinator = UploadCoordinator(this, CaptureUploader { config, file, _ ->
                received += file to config
                if (file == first) gate.await()
                UploadResult.Success(null)
            })
            coordinator.enqueue(first, targets)
            coordinator.enqueue(second, targets)
            targets[0] = original.copy(url = "https://changed.test", enabled = false)
            targets.clear()
            runCurrent()
            assertEquals(listOf(first to original), received)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(first to original, second to original), received)
        } finally {
            first.delete()
            second.delete()
        }
    }

    @Test
    fun thrownTargetErrorDoesNotCancelSibling() = runTest {
        val file = File.createTempFile("oneclick-exception", ".jpg")
        try {
            val coordinator = UploadCoordinator(this, CaptureUploader { target, _, _ ->
                if (target.id == "bad") throw java.io.IOException("connection closed")
                UploadResult.Success("accepted")
            })
            coordinator.enqueue(file, listOf(target("bad"), target("good")))
            advanceUntilIdle()
            val transfers = coordinator.captures.value.single().transfers
            assertEquals(TransferStatus.FAILED, transfers.first().status)
            assertEquals("connection closed", transfers.first().message)
            assertEquals(TransferStatus.SUCCEEDED, transfers.last().status)
            assertTrue(file.exists())
        } finally {
            file.delete()
        }
    }

    @Test
    fun retriesCleanupWithoutUploadingAgain() = runTest {
        val file = File.createTempFile("oneclick-cleanup", ".jpg")
        try {
            var uploads = 0
            var cleanups = 0
            val coordinator = UploadCoordinator(this, CaptureUploader { _, _, _ ->
                uploads++
                UploadResult.Success("ok")
            }) {
                cleanups++
                if (cleanups == 1) false else it.delete()
            }
            coordinator.enqueue(file, listOf(target("a")))
            advanceUntilIdle()
            val capture = coordinator.captures.value.single()
            assertNotNull(capture.cleanupError)
            assertTrue(capture.canRetry)
            coordinator.retry(capture.id)
            advanceUntilIdle()
            assertEquals(1, uploads)
            assertEquals(2, cleanups)
            assertFalse(file.exists())
            assertNull(coordinator.captures.value.single().cleanupError)
        } finally {
            file.delete()
        }
    }

    @Test
    fun rejectsNoEnabledTargets() = runTest {
        val coordinator = UploadCoordinator(this, CaptureUploader { _, _, _ -> fail("Must not upload"); UploadResult.Success(null) })
        assertThrows(IllegalArgumentException::class.java) { coordinator.enqueue(File("unused"), emptyList()) }
        assertThrows(IllegalArgumentException::class.java) {
            coordinator.enqueue(File("unused"), listOf(target("off", enabled = false)))
        }
        assertTrue(coordinator.captures.value.isEmpty())
    }

    @Test
    fun retryWhileRunningDoesNotDuplicateUploadsAndLateProgressCannotReplaceSuccess() = runTest {
        val file = File.createTempFile("oneclick-retry", ".jpg")
        try {
            val gate = CompletableDeferred<Unit>()
            var calls = 0
            var listener: ProgressListener? = null
            val coordinator = UploadCoordinator(this, CaptureUploader { _, _, progress ->
                calls++
                listener = progress
                gate.await()
                UploadResult.Success("ok")
            })
            coordinator.enqueue(file, listOf(target("a")))
            runCurrent()
            coordinator.retry(coordinator.captures.value.single().id)
            gate.complete(Unit)
            advanceUntilIdle()
            listener!!.onProgress(UploadProgress(1, 2))
            advanceUntilIdle()
            assertEquals(1, calls)
            assertEquals(TransferStatus.SUCCEEDED, coordinator.captures.value.single().transfers.single().status)
        } finally {
            file.delete()
        }
    }

    @Test
    fun stoppingRecordingIsAllowedWithoutEnabledTargets() {
        assertFalse(canUseShutter(recording = false, settingsReady = true, enabledTargetCount = 0))
        assertFalse(canUseShutter(recording = false, settingsReady = false, enabledTargetCount = 2))
        assertTrue(canUseShutter(recording = false, settingsReady = true, enabledTargetCount = 2))
        assertTrue(canUseShutter(recording = true, settingsReady = false, enabledTargetCount = 0))
    }

    @Test
    fun cancellationIsNotConvertedToFailureOrSuccessfulCleanup() = runTest {
        val file = File.createTempFile("oneclick-cancel", ".jpg")
        val job = SupervisorJob()
        try {
            var cleanups = 0
            val coordinator = UploadCoordinator(
                CoroutineScope(coroutineContext + job),
                CaptureUploader { _, _, _ -> awaitCancellation() },
            ) { cleanups++; it.delete() }
            coordinator.enqueue(file, listOf(target("a")))
            runCurrent()
            job.cancel(CancellationException("Owner closed"))
            advanceUntilIdle()
            assertEquals(0, cleanups)
            assertTrue(file.exists())
            assertFalse(coordinator.captures.value.single().transfers.any { it.status == TransferStatus.FAILED })
        } finally {
            job.cancel()
            file.delete()
        }
    }
}
