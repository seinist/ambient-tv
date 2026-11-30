package com.ambient.tv.ui.player.backend

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class HdrIntegrationRetirementTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun deferredTransitionsKeepLatestSeekUntilFinallyCompletes() = runBlocking {
        val dispatch = mutableListOf<() -> Unit>()
        val actions = mutableListOf<String>()
        val cleanup = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val job = launch {
            started.complete(Unit)
            try { CompletableDeferred<Unit>().await() }
            finally { withContext(NonCancellable) { cleanup.await() } }
        }
        started.await()
        val barrier = HdrTransitionBarrier({ dispatch.add(it) },{true},{actions.add("idle")})
        barrier.retire(job)
        assertTrue(barrier.defer("seek"){actions.add("old")})
        assertTrue(barrier.defer("seek"){actions.add("latest")})
        assertTrue(barrier.defer("reopen"){actions.add("reopen")})
        yield()
        assertTrue(actions.isEmpty())
        assertTrue(dispatch.isEmpty())
        cleanup.complete(Unit)
        job.join()
        assertTrue(barrier.waiting)
        dispatch.single().invoke()
        assertEquals(listOf("reopen","latest"),actions)
        assertFalse(barrier.waiting)
    }

    @Test fun blockedOwnerDiscardsDeferredTransitions() {
        val queue = mutableListOf<() -> Unit>()
        val job = kotlinx.coroutines.Job()
        val barrier = HdrTransitionBarrier({queue.add(it)},{false},{fail("resumed blocked owner")})
        barrier.retire(job)
        assertTrue(barrier.defer("seek"){fail("ran blocked seek")})
        queue.single().invoke()
        assertFalse(barrier.waiting)
    }

    @Test fun progressDeadlineQuarantinesWithoutClaimingRetirement() {
        val gate=AudioOutputReleaseGate()
        var now=0L
        val watchdog=HdrNativeProgress("test",100L,gate){now}
        val snapshot=gate.snapshot()
        assertFalse(snapshot.isDone)
        now=TimeUnit.MILLISECONDS.toNanos(101)
        watchdog.checkDeadline()
        assertTrue(snapshot.blocked)
        assertThrows(NativeOutputReleaseUncertain::class.java){watchdog.finish()}
        assertTrue(gate.snapshot().blocked)
    }

    @Test fun enteringCleanupCannotEraseExpiredDeadline() {
        val gate=AudioOutputReleaseGate()
        var now=0L
        val watchdog=HdrNativeProgress("test",100L,gate){now}
        now=TimeUnit.MILLISECONDS.toNanos(101)
        watchdog.cleanupStarted()
        assertTrue(gate.snapshot().blocked)
        assertThrows(NativeOutputReleaseUncertain::class.java){watchdog.finish()}
    }

    @Test fun healthyProgressSettlesOnlyAtFinish() {
        val gate=AudioOutputReleaseGate()
        var now=0L
        val watchdog=HdrNativeProgress("test",100L,gate){now}
        val snapshot=gate.snapshot()
        now=TimeUnit.MILLISECONDS.toNanos(80);watchdog.checkpoint()
        now=TimeUnit.MILLISECONDS.toNanos(160);watchdog.checkpoint()
        assertFalse(snapshot.isDone)
        watchdog.finish()
        assertTrue(snapshot.isDone)
        assertFalse(snapshot.blocked)
    }

    @Test fun snapshotStorageReclaimsOnlyOrphansAndEnforcesAggregateBudget() {
        val root=folder.newFolder()
        val stale=java.io.File(root,"hdr-stale").apply{mkdirs()}
        java.io.File(stale,"source.media").writeText("abandoned")
        val unrelated=java.io.File(root,"keep").apply{mkdirs()}
        HdrSceneStorageOwner(1000L,0L).use { storage ->
            assertTrue(storage.initialize(root))
            assertFalse(stale.exists())
            assertTrue(unrelated.exists())
            val first=storage.create(root)!!
            val second=storage.create(root)!!
            assertTrue(storage.reserve(first,700L))
            assertFalse(storage.reserve(second,400L))
            HdrSceneStorageOwner(1000L,0L).use { other ->
                assertFalse(other.initialize(root))
                assertTrue(first.exists())
            }
            storage.discard(first)
            assertTrue(storage.reserve(second,400L))
            storage.discard(second)
        }
    }

    @Test fun stalledRelayWriteInvokesAbortAndReturnsTimeout() {
        val abort=CountDownLatch(1)
        val stream=object:OutputStream(){
            override fun write(b:Int){ assertTrue(abort.await(3,TimeUnit.SECONDS)) }
        }
        val output=RelayDeadlineOutput(stream,50L){abort.countDown()}
        assertThrows(java.net.SocketTimeoutException::class.java){output.write(1)}
    }
}
