package com.ambient.tv.moonlight

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test

class MoonlightAudioFocusReconcilerTest {
    @Test fun burstCoalescesWhileDeviceOperationIsBlockedAndPreservesLossEpoch() {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val owner = MoonlightAudioFocusReconciler()
        val focus = MoonlightAudioFocusIntent()
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val second = CountDownLatch(1)
        val calls = AtomicInteger()
        val observed = java.util.concurrent.atomic.AtomicReference<MoonlightAudioFocusIntent.Snapshot>()
        val reconcile = {
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                check(unblock.await(5, TimeUnit.SECONDS))
            }
            observed.set(focus.snapshot())
            if (calls.get() == 2) second.countDown()
        }
        try {
            focus.grantInitial()
            owner.request(scope, dispatcher, reconcile)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            repeat(1000) {
                focus.suspendAudio()
                owner.request(scope, dispatcher, reconcile)
                focus.grant()
                owner.request(scope, dispatcher, reconcile)
            }
            assertEquals(1, calls.get())
            unblock.countDown()
            assertTrue(second.await(5, TimeUnit.SECONDS))
            assertEquals(2, calls.get())
            assertEquals(1000L, observed.get().lossEpoch)
            assertFalse(observed.get().muted)
        } finally {
            unblock.countDown()
            owner.retire()
            scope.cancel()
            dispatcher.close()
        }
    }

    @Test fun retirementDiscardsPendingWakeupAndRejectsLateRequests() {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val owner = MoonlightAudioFocusReconciler()
        val focus = MoonlightAudioFocusIntent()
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val calls = AtomicInteger()
        val reconcile = {
            calls.incrementAndGet()
            entered.countDown()
            check(unblock.await(5, TimeUnit.SECONDS))
            Unit
        }
        try {
            owner.request(scope, dispatcher, reconcile)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            owner.request(scope, dispatcher, reconcile)
            focus.retire()
            owner.retire()
            repeat(100) { owner.request(scope, dispatcher, reconcile) }
            unblock.countDown()
            executor.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, calls.get())
            assertTrue(focus.muted)
        } finally {
            unblock.countDown()
            owner.retire()
            scope.cancel()
            dispatcher.close()
        }
    }
}
