package com.ambient.tv.ui.games

import com.ambient.tv.games.GameCacheReservations
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class GameNativeSessionOwnerTest {
    @Test fun abandonedCompositionBeforeViewCreationReleasesReservation() {
        val gate = GameNativeSessionGate(timeoutMs = 20)
        val owner = GameNativeSessionOwner(gate)
        owner.onAbandoned()
        gate.awaitClosed()
        assertNotNull(gate.tryOpen())
    }

    @Test fun viewDetachBeforeComposeDisposalRunsCleanupOnce() {
        val gate = GameNativeSessionGate(timeoutMs = 20)
        val owner = GameNativeSessionOwner(gate)
        var cleanups = 0
        owner.cleanup = { cleanups++; owner.closed?.complete(Unit) }
        owner.release() // GLRetroView.beforeDetach
        owner.onForgotten()
        assertEquals(1, cleanups)
        gate.awaitClosed()
        assertNotNull(gate.tryOpen())
    }

    @Test fun composeDisposalBeforeViewDetachRunsCleanupOnce() {
        val gate = GameNativeSessionGate(timeoutMs = 20)
        val owner = GameNativeSessionOwner(gate)
        var cleanups = 0
        owner.cleanup = { cleanups++; owner.closed?.complete(Unit) }
        owner.onForgotten()
        owner.release()
        assertEquals(1, cleanups)
        gate.awaitClosed()
    }

    @Test fun initialViewAttachDoesNotRestartLiveSession() {
        val owner = GameNativeSessionOwner(GameNativeSessionGate(timeoutMs = 20))
        var recoveries = 0
        owner.onRetainedAttach = { recoveries++ }
        owner.onRemembered()
        owner.viewAttached()
        assertEquals(0, recoveries)
        owner.onForgotten()
    }

    @Test fun retainedCompositionReattachRequestsOneRecovery() {
        val owner = GameNativeSessionOwner(GameNativeSessionGate(timeoutMs = 20))
        var recoveries = 0
        owner.onRetainedAttach = { recoveries++ }
        owner.onRemembered()
        owner.release() // A resolution-host replacement ends the original GL thread.
        owner.viewAttached()
        owner.viewAttached()
        assertEquals(1, recoveries)
        owner.onForgotten()
    }

    @Test fun forgettingBeforePostedAttachSuppressesRecovery() {
        val owner = GameNativeSessionOwner(GameNativeSessionGate(timeoutMs = 20))
        var recoveries = 0
        owner.onRetainedAttach = { recoveries++ }
        owner.onRemembered()
        owner.release()
        owner.onForgotten()
        owner.viewAttached()
        assertEquals(0, recoveries)
    }

    @Test fun abandonedCompositionCannotRestartFromAnAttachCallback() {
        val owner = GameNativeSessionOwner(GameNativeSessionGate(timeoutMs = 20))
        var recoveries = 0
        owner.onRetainedAttach = { recoveries++ }
        owner.onAbandoned()
        owner.viewAttached()
        assertEquals(0, recoveries)
    }

    @Test fun abandonedViewReleasesNativeCacheReservation() {
        val registry = GameCacheReservations()
        val lease = registry.reserve("active")
        val gate = GameNativeSessionGate(timeoutMs = 20)
        val owner = GameNativeSessionOwner(gate, lease)
        lease.close()
        assertEquals(setOf("active"), registry.protectedKeys())
        owner.onAbandoned()
        gate.awaitClosed()
        assertTrue(registry.protectedKeys().isEmpty())
    }

    @Test fun asynchronousDestroyHoldsCacheUntilSuccessfulAcknowledgement() {
        val registry = GameCacheReservations()
        val lease = registry.reserve("active")
        val gate = GameNativeSessionGate(timeoutMs = 20)
        val owner = GameNativeSessionOwner(gate, lease)
        owner.cleanup = { } // native callback arrives later
        lease.close()
        owner.release()
        assertEquals(setOf("active"), registry.protectedKeys())
        assertTrue(runCatching { gate.awaitClosed() }.isFailure)
        owner.complete()
        gate.awaitClosed()
        assertTrue(registry.protectedKeys().isEmpty())
        registry.reserve("active").use { owner.complete() }
        assertTrue(registry.protectedKeys().isEmpty())
    }

    @Test fun failedDestroyKeepsCacheAndRejectedOwnerDoesNotLeakItsLease() {
        val registry = GameCacheReservations()
        val lease = registry.reserve("active")
        val gate = GameNativeSessionGate(timeoutMs = 20)
        val owner = GameNativeSessionOwner(gate, lease)
        val rejected = registry.reserve("rejected")
        GameNativeSessionOwner(gate, rejected).onAbandoned()
        rejected.close()
        lease.close()
        owner.complete(IllegalStateException("destroy failed"))
        owner.complete() // contradictory late success cannot release an unconfirmed reader
        assertEquals(setOf("active"), registry.protectedKeys())
        assertTrue(runCatching { gate.awaitClosed() }.isFailure)
    }
    @Test fun explicitExitCannotRecoverFromPostedAttachOrInstallAnotherCleanup() {
        val gate = GameNativeSessionGate(timeoutMs = 20)
        val owner = GameNativeSessionOwner(gate)
        var cleanups = 0
        var recoveries = 0
        owner.onRemembered()
        owner.onRetainedAttach = { recoveries++ }
        owner.cleanup = { cleanups++; owner.complete() }
        owner.releaseForExit()
        owner.cleanup = { cleanups++ }
        owner.viewAttached()
        owner.onForgotten()
        assertEquals(1, cleanups)
        assertEquals(0, recoveries)
        assertEquals(null, owner.cleanup)
        gate.awaitClosed()
        assertNotNull(gate.tryOpen())
    }

    @Test fun cleanupExceptionIsTerminalAndRetainsNativeCache() {
        val registry = GameCacheReservations()
        val lease = registry.reserve("active")
        val gate = GameNativeSessionGate(timeoutMs = 20)
        val owner = GameNativeSessionOwner(gate, lease)
        val failure = IllegalStateException("cleanup failed")
        owner.cleanup = { throw failure }
        lease.close()
        assertTrue(runCatching { owner.release() }.exceptionOrNull() === failure)
        owner.complete()
        owner.onForgotten()
        assertEquals(setOf("active"), registry.protectedKeys())
        assertTrue(runCatching { gate.awaitClosed() }.exceptionOrNull()?.cause === failure)
        assertEquals(null, gate.tryOpen())
    }
}
