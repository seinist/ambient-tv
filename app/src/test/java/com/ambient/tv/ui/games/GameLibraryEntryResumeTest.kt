package com.ambient.tv.ui.games

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GameLibraryEntryResumeTest {
    @Test fun onlyPositiveProbeAcquiresOwnerAndRunsOnMainDispatcher() = runBlocking {
        // Coroutine debug mode appends its own suffix to thread names. Assert actual
        // executor-thread identity, not a mutable debugging label.
        val probeThread = AtomicReference<Thread>()
        val ownerThread = AtomicReference<Thread>()
        Executors.newSingleThreadExecutor { Thread(it, "entry-probe").also(probeThread::set) }.asCoroutineDispatcher().use { io ->
            Executors.newSingleThreadExecutor { Thread(it, "entry-owner").also(ownerThread::set) }.asCoroutineDispatcher().use { main ->
                var acquisitions = 0
                repeat(100) { index ->
                    resumePersistedGameWorkIfPending(
                        probe = {
                            assertSame(probeThread.get(), Thread.currentThread())
                            index % 2 == 0
                        },
                        resume = {
                            assertSame(ownerThread.get(), Thread.currentThread())
                            acquisitions++
                        },
                        ioDispatcher = io,
                        mainDispatcher = main,
                    )
                }
                assertEquals(50, acquisitions)
            }
        }
    }

    @Test fun cancelledPreflightDoesNotAcquireOwnerAfterDiskRead() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
                val entered = CompletableDeferred<Unit>()
                val release = CountDownLatch(1)
                val entry = launch {
                    resumePersistedGameWorkIfPending(
                        probe = {
                            entered.complete(Unit)
                            check(release.await(5, TimeUnit.SECONDS))
                            true
                        },
                        resume = { fail("Cancelled entry acquired the queue owner") },
                        ioDispatcher = io,
                        mainDispatcher = main,
                    )
                }
                try {
                    entered.await()
                    entry.cancel()
                } finally {
                    release.countDown()
                    entry.cancelAndJoin()
                }
                assertTrue(entry.isCancelled)
            }
        }
    }

    @Test fun coldNegativeIsReusedUntilTheQueueOwnerExists() {
        val admission = GameLibraryEntryAdmission()
        var probes = 0
        assertFalse(admission.shouldAcquire { probes++; false })
        repeat(100) { assertFalse(admission.shouldAcquire { error("Repeated disk probe") }) }
        admission.ownerInitialized()
        // The owner may now enqueue work despite the original negative disk probe.
        repeat(100) { assertTrue(admission.shouldAcquire { error("Owner already loaded") }) }
        assertEquals(1, probes)
    }

    @Test fun positivePreflightKeepsForegroundAdmissionSynchronous() {
        val admission = GameLibraryEntryAdmission()
        assertTrue(admission.shouldAcquire { true })
        assertTrue(admission.shouldAcquire { error("Foreground callback must not re-read disk") })
        admission.ownerInitialized()
        assertTrue(admission.shouldAcquire { error("Owner already loaded") })
    }

    @Test fun racingNegativeProbeCannotHideNewlyInitializedOwner() {
        val admission = GameLibraryEntryAdmission()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val result = executor.submit<Boolean> {
                admission.shouldAcquire {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    false
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            // The foreground callback has not seen the unfinished preflight. It may
            // complete its own synchronous probe and initialize the queue owner.
            assertTrue(admission.shouldAcquire { true })
            admission.ownerInitialized()
            release.countDown()
            assertTrue(result.get(5, TimeUnit.SECONDS))
            assertTrue(admission.shouldAcquire { error("Stale negative escaped owner fence") })
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }
}
