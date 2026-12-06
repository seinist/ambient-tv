package com.ambient.tv.data.telegram

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class TelegramInteractiveDemandTest {
    @Test fun waitsForLastInteractiveOwnerOrPromotion() = runBlocking {
        val gate = TelegramInteractiveDemand()
        val release = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) { gate.track { release.await() } }
        val second = async(start = CoroutineStart.UNDISPATCHED) { gate.track { release.await() } }
        val promoted = MutableStateFlow(false)
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { gate.awaitIdle(10_000, promoted) }
        first.cancelAndJoin()
        assertFalse(waiting.isCompleted)
        promoted.value = true
        withTimeout(2_000) { waiting.await() }
        val another = async(start = CoroutineStart.UNDISPATCHED) { gate.awaitIdle(10_000) }
        assertFalse(another.isCompleted)
        release.complete(Unit)
        withTimeout(2_000) { another.await(); second.await() }
    }

    @Test fun boundedHomeWaitDoesNotCancelInteractiveWork() = runBlocking {
        val gate = TelegramInteractiveDemand()
        val held = CompletableDeferred<Unit>()
        val owner = async(start = CoroutineStart.UNDISPATCHED) { gate.track { held.await() } }
        gate.awaitIdle(10)
        assertFalse(owner.isCompleted)
        owner.cancelAndJoin()
        gate.awaitIdle(10_000)
    }
}
