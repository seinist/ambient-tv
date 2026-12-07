package com.ambient.tv.ui.games

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameCheckpointQueueTest {
    private val auto = GameCheckpointTarget(null, "game", GameCheckpointTarget.Part.AUTO)
    private val sram = auto.copy(part = GameCheckpointTarget.Part.SRAM)

    private fun newWriter() = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }

    private fun <T> GameCheckpointQueue.capture(write: (T) -> Unit) =
        reserve<T>(setOf(auto)) { value, _ -> write(value) }
    @Test fun laterCompletedExitCaptureCannotOvertakeEarlierBackgroundCapture() {
        val executor = newWriter()
        try {
            val writes = mutableListOf<String>()
            val queue = GameCheckpointQueue(executor)
            val background = queue.capture<String> { writes += it }
            val exit = queue.capture<String> { writes += it }
            exit.complete("exit")
            assertTrue(writes.isEmpty())
            background.complete("background")
            queue.awaitPendingWrites()
            assertEquals(listOf("background", "exit"), writes)
        } finally { executor.shutdownNow() }
    }

    @Test fun resetAfterBackgroundCaptureCannotResurrectOldAutoState() {
        val executor = newWriter()
        try {
            var saved: String? = null
            val queue = GameCheckpointQueue(executor)
            val capture = queue.capture<String> { saved = it }
            queue.execute(auto) { saved = null }
            capture.complete("old auto-state")
            queue.awaitPendingWrites()
            assertEquals(null, saved)
        } finally { executor.shutdownNow() }
    }

    @Test fun slowCaptureReportsIncompleteThenRecoversWhenRendererFinishes() {
        val executor = newWriter()
        try {
            var written = false
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 20, barrierTimeoutMs = 2_000)
            val capture = queue.capture<String> { written = true }
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            assertTrue(capture.pending)
            assertFalse(written)
            assertTrue(capture.complete("late save from the same session"))
            queue.awaitPendingWrites()
            assertTrue(written)
        } finally { executor.shutdownNow() }
    }


    @Test fun lateBackgroundCaptureCannotUndoResetAfterTimeout() {
        val executor = newWriter()
        try {
            var saved: String? = null
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 20, barrierTimeoutMs = 2_000)
            val capture = queue.capture<String> { saved = it }
            queue.execute(auto) { saved = null }
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            capture.complete("obsolete auto-state")
            queue.awaitPendingWrites()
            assertEquals(null, saved)
        } finally { executor.shutdownNow() }
    }

    @Test fun rejectedGlQueueDoesNotLeaveNewGameWaitingForCapture() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, barrierTimeoutMs = 2_000)
            val capture = queue.capture<String> { error("must not save a failed capture") }
            capture.fail(IllegalStateException("renderer detached"))
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            assertFalse(capture.pending)
            queue.awaitPendingWrites() // The reported failure does not poison future sessions.
        } finally { executor.shutdownNow() }
    }

    @Test fun lateCapturePreservesSramAndOtherGamesAcrossAutoReset() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 10, barrierTimeoutMs = 2000)
            val remoteAuto = auto.copy(serverKey = "0123456789ab")
            val otherAuto = auto.copy(saveKey = "other")
            val writes = mutableMapOf<GameCheckpointTarget, String>()
            val late = queue.reserve<String>(setOf(auto, sram, remoteAuto, otherAuto)) { value, targets ->
                targets.forEach { writes[it] = value }
            }
            // Let the older capture time out before applying these operations.
            queue.execute(auto) { writes[auto] = "reset" }
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            queue.execute(otherAuto) { writes[otherAuto] = "new other" }
            late.complete("late")
            queue.awaitPendingWrites()
            assertEquals(mapOf(auto to "reset", sram to "late", remoteAuto to "late", otherAuto to "new other"), writes)
        } finally { executor.shutdownNow() }
    }

    @Test fun captureWithoutAutoDoesNotSuppressOlderAuto() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 10, barrierTimeoutMs = 2000)
            val writes = mutableMapOf<GameCheckpointTarget, String>()
            val old = queue.reserve<String>(setOf(auto, sram)) { value, active ->
                active.forEach { writes[it] = value }
            }
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            val recent = queue.reserve<String>(setOf(auto, sram), select = { setOf(sram) }) { value, active ->
                active.forEach { writes[it] = value }
            }
            recent.complete("new SRAM")
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            old.complete("old capture")
            queue.awaitPendingWrites()
            assertEquals(mapOf(auto to "old capture", sram to "new SRAM"), writes)
        } finally { executor.shutdownNow() }
    }

    @Test fun failedResetFencesOldAutoAndIsReportedOnceEvenIfLoggerThrows() {
        val executor = newWriter()
        try {
            val failure = IllegalStateException("reset failed")
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 10, barrierTimeoutMs = 2000,
                onFailure = { error("logger") })
            var written = false
            val old = queue.capture<String> { written = true }
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            queue.execute(auto) { throw failure }
            old.complete("obsolete")
            assertTrue(runCatching { queue.awaitPendingWrites() }.exceptionOrNull()?.cause === failure)
            assertFalse(written)
            queue.awaitPendingWrites()
        } finally { executor.shutdownNow() }
    }

    @Test fun completedLateCaptureQueuedBehindReadBarrierStillPersists() {
        val executor = newWriter()
        val unblock = CountDownLatch(1)
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 10, barrierTimeoutMs = 2000)
            var written = false
            val old = queue.capture<String> { written = true }
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            val entered = CountDownLatch(1)
            queue.execute(sram) { entered.countDown(); unblock.await() }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val error = AtomicReference<Throwable?>()
            val reader = thread { error.set(runCatching { queue.awaitPendingWrites() }.exceptionOrNull()) }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
            while (executor.queue.isEmpty() && System.nanoTime() < deadline) Thread.yield()
            assertFalse(executor.queue.isEmpty())
            old.complete("late")
            unblock.countDown()
            reader.join(3000)
            assertFalse(reader.isAlive)
            assertEquals(null, error.get())
            assertTrue(written)
        } finally { unblock.countDown(); executor.shutdownNow() }
    }

    @Test fun failedWriteStillRetiresReservationAndFencesItsTarget() {
        val executor = newWriter()
        try {
            val failure = IllegalStateException("disk error")
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 10, barrierTimeoutMs = 2000)
            var oldWritten = false
            val old = queue.capture<String> { oldWritten = true }
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            val recent = queue.capture<String> { throw failure }
            recent.complete("new")
            old.complete("old")
            assertTrue(runCatching { queue.awaitPendingWrites() }.exceptionOrNull()?.cause === failure)
            assertFalse(oldWritten)
            queue.awaitPendingWrites()
            val recovered = queue.capture<String> { oldWritten = true }
            recovered.complete("recovered")
            queue.awaitPendingWrites()
            assertTrue(oldWritten)
        } finally { executor.shutdownNow() }
    }

    @Test fun partialNativeCaptureFailureStillWritesValidSiblingAndDoesNotFenceAbsentFile() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 10, barrierTimeoutMs = 2000)
            val writes = mutableMapOf<GameCheckpointTarget, Int>()
            fun reserve() = queue.reserve<GameCheckpointCapture>(
                targets = setOf(sram, auto),
                select = { capture -> buildSet {
                    if (capture.sram != null) add(sram)
                    if (capture.auto != null) add(auto)
                } },
                captureFailure = { it.failure },
            ) { capture, active ->
                if (sram in active) writes[sram] = checkNotNull(capture.sram)[0].toInt()
                if (auto in active) writes[auto] = checkNotNull(capture.auto)[0].toInt()
            }
            val old = reserve()
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            val recent = reserve()
            val failure = IllegalStateException("state capture failed")
            recent.complete(captureGameCheckpoint(16, 16, { byteArrayOf(2) }, { throw failure }))
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            old.complete(captureGameCheckpoint(16, 16, { byteArrayOf(1) }, { byteArrayOf(1) }))
            assertTrue(runCatching { queue.awaitPendingWrites() }.exceptionOrNull()?.cause === failure)
            assertEquals(mapOf(sram to 2, auto to 1), writes)
            queue.awaitPendingWrites()
        } finally { executor.shutdownNow() }
    }

    @Test fun emptyRecentSramCannotFenceOlderNonemptySram() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 10, barrierTimeoutMs = 2000)
            var saved: Int? = null
            fun reserve() = queue.reserve<GameCheckpointCapture>(
                targets = setOf(sram),
                select = { if (it.sram != null) setOf(sram) else emptySet() },
                captureFailure = { it.failure },
            ) { capture, _ -> saved = checkNotNull(capture.sram)[0].toInt() }
            val old = reserve()
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            val recent = reserve()
            recent.complete(captureGameCheckpoint(16, 16, { ByteArray(0) }, null))
            assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
            old.complete(captureGameCheckpoint(16, 16, { byteArrayOf(7) }, null))
            queue.awaitPendingWrites()
            assertEquals(7, saved)
        } finally { executor.shutdownNow() }
    }

    @Test fun randomizedLateCapturesAndMutationsKeepNewestActualWritePerTarget() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 0, barrierTimeoutMs = 2000)
            val targets = (0 until 8).flatMap { index ->
                listOf(null, "0123456789ab").flatMap { server ->
                    GameCheckpointTarget.Part.entries.map { GameCheckpointTarget(server, "game$index", it) }
                }
            }
            val random = kotlin.random.Random(594)
            val actual = mutableMapOf<GameCheckpointTarget, Int>()
            repeat(80) { round ->
                val expected = actual.toMutableMap()
                val completions = mutableListOf<() -> Unit>()
                repeat(100) { index ->
                    val value = round * 100 + index
                    val owned = targets.shuffled(random).take(random.nextInt(1, 5)).toSet()
                    if (random.nextInt(4) == 0) {
                        val target = owned.first()
                        expected[target] = value
                        queue.execute(target) { actual[target] = value }
                    } else {
                        val selected = owned.filter { random.nextBoolean() }.toSet()
                        selected.forEach { expected[it] = value }
                        val capture = queue.reserve<Int>(owned, select = { selected }) { captured, active ->
                            active.forEach { actual[it] = captured }
                        }
                        completions.add { capture.complete(value) }
                    }
                }
                // Every native capture completes out of order after its initial writer timeout.
                assertTrue(runCatching { queue.awaitPendingWrites() }.isFailure)
                completions.shuffled(random).forEach { it() }
                queue.awaitPendingWrites()
                assertEquals(expected, actual)
            }
        } finally { executor.shutdownNow() }
    }

    @Test fun unrelatedUnfinishedCaptureDoesNotBlockAnotherNamespace() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 60_000, barrierTimeoutMs = 200)
            val old = queue.capture<String> { }
            val remote = auto.copy(serverKey = "0123456789ab")
            queue.awaitPendingWrites(setOf(remote, remote.copy(part = GameCheckpointTarget.Part.SRAM)))
            queue.awaitPendingWrites(setOf(auto.copy(saveKey = "different")))
            assertTrue(old.pending)
            assertTrue(runCatching { queue.awaitPendingWrites(setOf(auto)) }.exceptionOrNull() is java.util.concurrent.TimeoutException)
            old.complete("late")
            queue.awaitPendingWrites(setOf(auto))
        } finally { executor.shutdownNow() }
    }

    @Test fun readyIndependentWritesPassAnUnfinishedNativeCapture() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 60_000, barrierTimeoutMs = 2_000)
            val other = auto.copy(saveKey = "other")
            val remote = auto.copy(serverKey = "0123456789ab")
            val writes = mutableMapOf<GameCheckpointTarget, String>()
            val old = queue.capture<String> { writes[auto] = it }
            // Same target still waits; unrelated ready capture and mutation must not.
            queue.execute(auto) { writes[auto] = "reset" }
            queue.execute(other) { writes[other] = "other" }
            val recent = queue.reserve<String>(setOf(remote)) { value, _ -> writes[remote] = value }
            recent.complete("remote")
            queue.awaitPendingWrites(setOf(other, remote))
            assertTrue(old.pending)
            assertEquals(mapOf(other to "other", remote to "remote"), writes)
            old.complete("background")
            queue.awaitPendingWrites()
            assertEquals(mapOf(auto to "reset", other to "other", remote to "remote"), writes)
            assertTrue(executor.queue.isEmpty()) // no obsolete capture deadline task retained
        } finally { executor.shutdownNow() }
    }

    @Test fun deadlineAdmitsOverlappingMutationWithoutAnotherSubmission() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 50, barrierTimeoutMs = 2_000)
            val reset = CountDownLatch(1)
            var oldWritten = false
            val old = queue.capture<String> { oldWritten = true }
            queue.execute(auto) { reset.countDown() }
            assertTrue(reset.await(2, TimeUnit.SECONDS))
            assertTrue(old.pending)
            old.complete("obsolete")
            queue.awaitPendingWrites()
            assertFalse(oldWritten)
            assertTrue(executor.queue.isEmpty())
        } finally { executor.shutdownNow() }
    }

    @Test fun scopedFailureIsRetainedForItsOwnNamespaceOnly() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, barrierTimeoutMs = 2000)
            val error = IllegalStateException("disk error")
            val written = CountDownLatch(1)
            queue.execute(auto) { written.countDown(); throw error }
            assertTrue(written.await(2, TimeUnit.SECONDS))
            val other = auto.copy(serverKey = "0123456789ab")
            queue.awaitPendingWrites(setOf(other))
            assertTrue(runCatching { queue.awaitPendingWrites(setOf(auto, sram)) }.exceptionOrNull()?.cause === error)
            queue.awaitPendingWrites(setOf(auto, sram))
            queue.awaitPendingWrites()
        } finally { executor.shutdownNow() }
    }

    @Test fun scopedBarrierWaitsForLateCapturePersistenceNotJustNativeCompletion() {
        val executor = newWriter()
        val writing = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 0, barrierTimeoutMs = 2000)
            val capture = queue.capture<String> { writing.countDown(); unblock.await() }
            capture.complete("late")
            assertTrue(writing.await(2, TimeUnit.SECONDS))
            val error = AtomicReference<Throwable?>()
            val done = CountDownLatch(1)
            val reader = thread {
                error.set(runCatching { queue.awaitPendingWrites(setOf(auto)) }.exceptionOrNull())
                done.countDown()
            }
            assertFalse(done.await(50, TimeUnit.MILLISECONDS))
            queue.awaitPendingWrites(setOf(auto.copy(saveKey = "other")))
            unblock.countDown()
            assertTrue(done.await(2, TimeUnit.SECONDS))
            reader.join()
            assertEquals(null, error.get())
        } finally { unblock.countDown(); executor.shutdownNow() }
    }

    @Test fun interruptedScopedBarrierDoesNotCancelCaptureOrPoisonNextStart() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, captureTimeoutMs = 60_000, barrierTimeoutMs = 2000)
            val capture = queue.capture<String> { }
            val entered = CountDownLatch(1)
            val result = AtomicReference<Throwable?>()
            val reader = thread {
                entered.countDown()
                result.set(runCatching { queue.awaitPendingWrites(setOf(auto)) }.exceptionOrNull())
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            reader.interrupt()
            reader.join(2000)
            assertFalse(reader.isAlive)
            assertTrue(result.get() is InterruptedException)
            assertTrue(capture.pending)
            capture.complete("late")
            queue.awaitPendingWrites(setOf(auto))
        } finally { executor.shutdownNow() }
    }

    @Test fun boundedFailureRegistryReportsOverflowWithoutRemovingTrackedFailures() {
        val executor = newWriter()
        try {
            val queue = GameCheckpointQueue(executor, barrierTimeoutMs = 2000)
            val errors = List(257) { IllegalStateException("failure-$it") }
            errors.forEachIndexed { index, error ->
                queue.execute(auto.copy(saveKey = "game-$index")) { throw error }
            }
            // Drain the writer without consuming the queue's error registry.
            executor.submit {}.get(2, TimeUnit.SECONDS)
            assertTrue(runCatching { queue.awaitPendingWrites(setOf(auto.copy(saveKey = "game-0"))) }
                .exceptionOrNull()?.cause === errors[0])
            assertTrue(runCatching { queue.awaitPendingWrites(setOf(auto.copy(saveKey = "game-256"))) }
                .exceptionOrNull()?.cause === errors[256])
            assertTrue(runCatching { queue.awaitPendingWrites(setOf(auto.copy(saveKey = "game-1"))) }
                .exceptionOrNull()?.cause === errors[1])
            queue.awaitPendingWrites(setOf(auto.copy(saveKey = "game-256")))
        } finally { executor.shutdownNow() }
    }
}
