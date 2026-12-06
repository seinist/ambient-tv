package com.ambient.tv.data.browse

import android.os.SystemClock
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Input cancels speculative work immediately. No decoder or UI object belongs in this budget. */
object BrowseWorkBudget {
    private val quietWindow = BrowseQuietWindow(SystemClock::elapsedRealtime)
    private val pressure = BrowsePressurePolicy(SystemClock::elapsedRealtime)
    private val sessions = BrowseSessionLeases { quietWindow.signal() }

    /** Ownership persists through native teardown, not merely a visible player phase. */
    internal fun enterSession(kind: BrowseSessionKind): java.io.Closeable = sessions.acquire(kind)
    @Volatile var foreground = false
        set(value) {
            if (field == value) return
            field = value
            quietWindow.signal()
        }
    private val startupUi = BrowseStartupUiAdmission()
    private val foregroundOwners = BrowseForegroundOwners { active ->
        startupUi.onActive(active)
        foreground = active
        quietWindow.signal()
    }

    /** Release the cold-start hold and wake event-driven idle admission. */
    fun onFirstUiFrame() {
        if (startupUi.onFirstUiFrame()) quietWindow.signal()
    }

    suspend fun awaitFirstUiFrame() {
        startupUi.awaitFirstUiFrame()
    }

    /** A retiring Activity must never clear another Activity's foreground admission. */
    internal fun enterForeground(): java.io.Closeable = foregroundOwners.acquire()

    @Volatile var speculativeJob: Job? = null
    @Volatile var musicPlaying = false
        set(value) {
            if (field == value) return
            field = value
            quietWindow.signal()
        }
    val scrolling = quietWindow.scrolling
    private val foregroundRequests = java.util.concurrent.atomic.AtomicInteger()

    fun beginForegroundRequest() {
        if (foregroundRequests.incrementAndGet() == 1) {
            quietWindow.signal()
            speculativeJob?.cancel()
        }
    }

    fun endForegroundRequest() {
        if (foregroundRequests.decrementAndGet() == 0) quietWindow.signal()
    }

    fun onGameOwnershipChanged() = quietWindow.signal()

    /** Pressure affects speculative browse work, not visible requests or media deadlines. */
    fun onThermalStatus(status: Int) {
        if (pressure.thermalStatus(status)) {
            quietWindow.signal()
            if (pressure.delayMs() != 0L) speculativeJob?.cancel()
        }
    }

    fun onMemoryTrim(level: Int) {
        if (pressure.memoryTrim(level)) {
            quietWindow.signal()
            speculativeJob?.cancel()
        }
    }

    fun interact() {
        quietWindow.interact()
        speculativeJob?.cancel()
    }

    fun beginScroll() {
        scrolling.incrementAndGet()
        interact()
    }

    fun endScroll() {
        scrolling.decrementAndGet()
        interact()
    }

    fun recentlyInteracting(quietMs: Long = 600L): Boolean =
        quietWindow.recentlyInteracting(quietMs)

    suspend fun awaitScrollIdle() = quietWindow.awaitScrollIdle()

    suspend fun awaitQuietWindow(quietMs: Long, maxWaitMs: Long) =
        quietWindow.await(quietMs, maxWaitMs)

    // Capture before starting optional work and carry through network, parsing and storage.
    // A game that started and ended between two checks still invalidates the old work.
    fun gameEpoch(): Long = com.ambient.tv.ui.gamepad.GameInputRouting.gameStartEpoch.value

    fun gameFreeSince(epoch: Long): Boolean =
        !com.ambient.tv.ui.gamepad.GameInputRouting.active && gameEpoch() == epoch

    fun idleSince(epoch: Long): Boolean = idle() && gameFreeSince(epoch)

    /** Observe the start epoch, not just a Boolean: a very short game session still
     * invalidates older speculative work. Cancel blocking calls on IO, not the UI thread. */
    suspend fun <T> interruptOnGameStart(
        cancel: () -> Unit, epoch: Long = gameEpoch(), block: suspend () -> T,
    ): T = coroutineScope {
        val routing = com.ambient.tv.ui.gamepad.GameInputRouting
        check(gameFreeSince(epoch)) { "Game owns foreground" }
        val watcher = launch(Dispatchers.IO) {
            routing.gameStartEpoch.first { it != epoch }
            cancel()
        }
        try {
            val result = block()
            check(gameFreeSince(epoch)) { "Game interrupted speculative work" }
            result
        } finally {
            watcher.cancel()
        }
    }

    /** Cancel the exact speculative network call on demand, pressure, playback or game entry. */
    internal suspend fun <T> interruptOnIdleLoss(
        cancel: () -> Unit,
        epoch: Long = gameEpoch(),
        sourceChanges: Flow<Unit> = flowOf(Unit),
        sourceCurrent: () -> Boolean = { true },
        block: suspend () -> T,
    ): T {
        val revision = quietWindow.revisions.value
        val routing = com.ambient.tv.ui.gamepad.GameInputRouting
        val playback = com.ambient.tv.ui.player.BackgroundPlaybackSession.browseActivity
        val playbackRevision = playback.value.revision
        val changes = combine(
            quietWindow.revisions,
            routing.gameStartEpoch,
            playback,
            sourceChanges,
        ) { _, _, _, _ -> Unit }
        return interruptOptionalBrowseWork(
            changes,
            current = { quietWindow.revisions.value == revision &&
                playback.value.revision == playbackRevision && idleSince(epoch) && sourceCurrent() },
            cancel = cancel,
            block = block,
        )
    }

    /** For cancellable suspend-only maintenance, never cancel a foreground caller. */
    internal suspend fun <T> runWhileIdle(block: suspend () -> T): T =
        runOptionalBrowseTask({ cancel, work -> interruptOnIdleLoss(cancel, block = work) }, block)

    /** Retry only revoked optional reads; normal transport failures keep the caller's policy.
     * Callers own their lifecycle and a shared flight retains any other visible consumers. */
    internal suspend fun <T> awaitIdleThenRun(block: suspend () -> T): T {
        while (true) {
            awaitIdleOr()
            try {
                return runWhileIdle(block)
            } catch (_: OptionalBrowseRevoked) {
                currentCoroutineContext().ensureActive()
            }
        }
    }

    private fun sessionOwnersClear(): Boolean = !musicPlaying &&
        !com.ambient.tv.ui.gamepad.GameInputRouting.active && !sessions.active &&
        !com.ambient.tv.ui.player.BackgroundPlaybackSession.browseActivity.value.busy

    private fun idleExceptNavigation(): Boolean = foreground && !startupUi.pending &&
        foregroundRequests.get() == 0 && sessionOwnersClear()

    /** Explicit durable scans retain their primary worker even under pressure or playback.
     * Only supplementary workers wait; existing transfers finish before reducing concurrency. */
    internal fun additionalScanLanesAllowed(): Boolean = sessionOwnersClear() && pressure.delayMs() == 0L

    internal suspend fun awaitAdditionalScanLane(exhausted: StateFlow<Boolean>) {
        if (exhausted.value || additionalScanLanesAllowed()) return
        quietWindow.awaitAdmission(
            quietMs = 0L,
            externalChanges = com.ambient.tv.ui.player.BackgroundPlaybackSession.browseActivity
                .map { it.busy },
            override = exhausted,
            ready = ::sessionOwnersClear,
            additionalDelayMs = pressure::delayMs,
            respectNavigation = false,
        )
    }

    fun idle(): Boolean = foreground && !recentlyInteracting(1_500L) &&
        idleExceptNavigation() && pressure.delayMs() == 0L

    /** Optional work waits on ownership changes, input deadlines, or an explicit promotion. */
    internal suspend fun awaitIdleOr(
        override: Flow<Boolean> = flowOf(false),
        allowWhenBackground: Boolean = false,
    ) {
        if (idle() || (allowWhenBackground && !foreground)) return
        quietWindow.awaitAdmission(
            quietMs = 1_500L,
            externalChanges = com.ambient.tv.ui.player.BackgroundPlaybackSession.browseActivity
                .map { it.busy },
            override = override,
            ready = ::idleExceptNavigation,
            unrestricted = { allowWhenBackground && !foreground },
            additionalDelayMs = pressure::delayMs,
        )
    }

    /** Preserve the disk debounce, but wake immediately on a flush or Activity stop. */
    internal suspend fun awaitForegroundWriteDebounce(flushing: Flow<Boolean>) {
        if (!foreground) return
        withTimeoutOrNull(1_500L) {
            combine(quietWindow.revisions, flushing) { _, flush -> flush || !foreground }
                .first { it }
        }
    }
}

object SpeculativeRequest : AbstractCoroutineContextElement(Key) {
    object Key : CoroutineContext.Key<SpeculativeRequest>
}
