package com.ambient.tv.network

import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ArtworkNetworkAccessChangesTest {
    @Test fun serverChecksDoNotRunOnTheImageCollectorThread() = runBlocking {
        Executors.newSingleThreadExecutor { task -> Thread(task, "artwork-test-ui") }
            .asCoroutineDispatcher().use { ui ->
                withContext(ui) {
                    val uiThread = Thread.currentThread()
                    var checkedOn: Thread? = null
                    withTimeout(5_000) {
                        artworkNetworkAccessChanges(listOf(Unit).asFlow()) {
                            checkedOn = Thread.currentThread()
                            true
                        }.first()
                    }
                    assertNotEquals(uiThread, checkedOn)
                    assertEquals(uiThread, Thread.currentThread())
                }
            }
    }

    @Test fun repeatedFailureReportsDoNotRepublishImagesButRecoveryIsPreserved() = runBlocking {
        var blocked = false
        val reports = (List(50) { false } + List(100) { true } + List(50) { false })
            .asFlow().map { blocked = it }
        val received = withTimeout(5_000) {
            artworkNetworkAccessChanges(reports) { blocked }.toList()
        }
        assertEquals(listOf(false, true, false), received)
    }
    @Test fun manyVisibleImagesShareOneUpstreamAndResubscribeWithCurrentValue() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val state = MutableStateFlow(false)
        val starts = AtomicInteger()
        val stops = AtomicInteger()
        val source = flow {
            starts.incrementAndGet()
            try { emitAll(state) } finally { stops.incrementAndGet() }
        }
        val shared = shareArtworkNetworkChanges(source, scope)
        try {
            withTimeout(5_000) {
                val channels = List(24) { Channel<Boolean>(Channel.UNLIMITED) }
                val observers = channels.map { channel ->
                    launch { artworkNetworkAccessChanges(shared.filterNotNull()) { state.value }.collect { channel.send(it) } }
                }
                try {
                    channels.forEach { assertEquals(false, it.receive()) }
                    assertEquals(1, starts.get())
                    state.value = true
                    channels.forEach { assertEquals(true, it.receive()) }
                    state.value = false
                    channels.forEach { assertEquals(false, it.receive()) }
                } finally {
                    observers.forEach { it.cancelAndJoin() }
                }
                while (stops.get() != 1 || shared.value != null) delay(1)
                state.value = true
                assertEquals(true, artworkNetworkAccessChanges(shared.filterNotNull()) { state.value }.first())
                assertEquals(2, starts.get())
            }
        } finally { scope.cancel() }
    }

    @Test fun suspendedTileDoesNotDelayOtherTilesRecovery() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val state = MutableStateFlow(false)
        val shared = shareArtworkNetworkChanges(state, scope)
        val slowEntered = CompletableDeferred<Unit>()
        val releaseSlow = CompletableDeferred<Unit>()
        val fastValues = Channel<Boolean>(Channel.UNLIMITED)
        try {
            withTimeout(5_000) {
                val slow = launch {
                    artworkNetworkAccessChanges(shared.filterNotNull()) { state.value }.collect {
                        slowEntered.complete(Unit)
                        releaseSlow.await()
                    }
                }
                val fast = launch {
                    artworkNetworkAccessChanges(shared.filterNotNull()) { state.value }.collect { fastValues.send(it) }
                }
                try {
                    slowEntered.await()
                    assertEquals(false, fastValues.receive())
                    repeat(10) {
                        state.value = !state.value
                        assertEquals(state.value, fastValues.receive())
                    }
                } finally {
                    releaseSlow.complete(Unit)
                    slow.cancelAndJoin()
                    fast.cancelAndJoin()
                }
            }
        } finally { scope.cancel() }
    }

}
