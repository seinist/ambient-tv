package com.ambient.tv.data.browse

import com.ambient.tv.domain.model.LibrarySection
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Priority is relative to other browse work, not to playback. Streaming and connection/WOL
 * workers deliberately do not acquire a browse slot.
 */
enum class BrowseLoadPriority { VISIBLE, HOME, BACKGROUND }

/** A Home refresh cannot starve under continuous visible requests. Background is still idle-only. */
internal const val BROWSE_HOME_AGE_MS = 2_000L

/** Cancellable FIFO-within-priority permits with age protection for eligible Home work. */
internal class BrowseLoadGate(
    private val limit: Int,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    init { require(limit > 0) }

    private class Waiter(val priority: () -> BrowseLoadPriority, val enqueuedAt: Long) {
        val ready = CompletableDeferred<Unit>()
        var granted = false
        var grantedPriority = BrowseLoadPriority.BACKGROUND
        val lowerPrioritySlot: Boolean get() = grantedPriority != BrowseLoadPriority.VISIBLE
    }
    private val mutex = Mutex()
    private val pending = mutableListOf<Waiter>()
    private var active = 0
    // Keep two slots for newly opened visible views in larger pools, even if Home
    // refreshes or speculative provider reads are slow.
    private val lowerPriorityLimit = when {
        limit >= 4 -> limit - 2
        limit > 1 -> limit - 1
        else -> limit
    }
    private var lowerPriorityActive = 0

    suspend fun <T> withPermit(priority: () -> BrowseLoadPriority, block: suspend (BrowseLoadPriority) -> T): T {
        currentCoroutineContext().ensureActive()
        val waiter = Waiter(priority, nowMs())
        mutex.withLock {
            pending += waiter
            grantAvailable()
        }
        try {
            waiter.ready.await()
            // An already-completed deferred does not necessarily suspend or check
            // cancellation. A retired caller must release, not consume, its permit.
            currentCoroutineContext().ensureActive()
            return block(waiter.grantedPriority)
        } finally {
            // A cancelled request must not strand a permit, even if it was cancelled immediately
            // after being granted but before resuming its suspended caller.
            withContext(NonCancellable) {
                mutex.withLock {
                    if (waiter.granted) {
                        active--
                        if (waiter.lowerPrioritySlot) lowerPriorityActive--
                    } else pending.remove(waiter)
                    grantAvailable()
                }
            }
        }
    }

    /** A coalesced request may become visible while queued behind lower-priority slots. */
    suspend fun reprioritize() = mutex.withLock { grantAvailable() }

    private fun grantAvailable() {
        while (active < limit && pending.isNotEmpty()) {
            var selected: Waiter? = null
            var selectedPriority = BrowseLoadPriority.BACKGROUND
            val allowLowerPriority = lowerPriorityActive < lowerPriorityLimit
            val now = if (allowLowerPriority) nowMs() else 0L
            for (waiter in pending) {
                val priority = waiter.priority()
                if (priority != BrowseLoadPriority.VISIBLE && !allowLowerPriority) continue
                // Aging applies at an eligible permit release, never to a reserved slot.
                // Keep one pass and FIFO for equally aged Home requests; no wakeup timer.
                if (priority == BrowseLoadPriority.HOME && now - waiter.enqueuedAt >= BROWSE_HOME_AGE_MS) {
                    selected = waiter
                    selectedPriority = priority
                    break
                }
                if (selected == null || priority < selectedPriority) {
                    selected = waiter
                    selectedPriority = priority
                    if (priority == BrowseLoadPriority.VISIBLE && !allowLowerPriority) break
                }
            }
            val next = selected ?: break
            pending.remove(next)
            next.granted = true
            next.grantedPriority = selectedPriority
            active++
            if (next.lowerPrioritySlot) lowerPriorityActive++
            next.ready.complete(Unit)
        }
    }
}

/**
 * Process-wide single-flight for equal, provider-scoped browse requests. One view disappearing
 * cannot cancel a request still needed by another view. The last departing consumer cancels it.
 *
 * The key is a *typed resource identity*: all callers of a key must expect the same result type.
 * No completed response is retained here; the provider repositories remain the source of truth
 * for TTL, persistent caching, account isolation and invalidation.
 */
internal class BrowseLoadScheduler(
    maxConcurrent: Int = 4,
    private val idle: () -> Boolean = { true },
    private val awaitBackgroundAdmission: suspend (StateFlow<BrowseLoadPriority>) -> Unit = { priority ->
        // Safe default for an injected idle predicate without an idle-event source.
        priority.first { it != BrowseLoadPriority.BACKGROUND }
    },
) {
    private class Shared(val key: String, initialPriority: BrowseLoadPriority) {
        val priority = MutableStateFlow(initialPriority)
        private val demand = IntArray(BrowseLoadPriority.entries.size)
        var consumers = 0
            private set
        lateinit var job: Deferred<Any?>

        // Call under the scheduler lock. A departed visible consumer no longer lends
        // priority to queued speculative work. An already-running call is not restarted.
        fun add(priority: BrowseLoadPriority): Boolean {
            demand[priority.ordinal]++
            consumers++
            return updatePriority()
        }

        fun remove(priority: BrowseLoadPriority) {
            check(demand[priority.ordinal] > 0)
            demand[priority.ordinal]--
            consumers--
            updatePriority()
        }

        private fun updatePriority(): Boolean {
            val next = BrowseLoadPriority.entries.firstOrNull { demand[it.ordinal] > 0 }
                ?: BrowseLoadPriority.BACKGROUND
            val promoted = next < priority.value
            priority.value = next
            return promoted
        }
    }

    private object RetryAdmission

    private val gate = BrowseLoadGate(maxConcurrent)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val flights = mutableMapOf<String, Shared>()

    val inFlightCount: Int get() = synchronized(lock) { flights.size }

    suspend fun <T> load(
        key: String,
        priority: BrowseLoadPriority,
        block: suspend () -> T,
    ): T {
        require(key.isNotBlank())
        currentCoroutineContext().ensureActive()
        // Retain request-local context without inheriting the caller's Main dispatcher.
        // Provider work and large response parsing must not block Compose grid navigation.
        val callerContext = currentCoroutineContext().minusKey(Job)
        var promoted = false
        val shared = synchronized(lock) {
            flights[key]?.also { current ->
                promoted = current.add(priority)
            } ?: Shared(key, priority).also { fresh ->
                fresh.add(priority)
                fresh.job = scope.async<Any?>(start = CoroutineStart.LAZY) {
                    while (true) {
                        // Do not occupy a network slot while waiting for optional-work admission.
                        if (fresh.priority.value == BrowseLoadPriority.BACKGROUND && !idle()) {
                            awaitBackgroundAdmission(fresh.priority)
                        }
                        val result = gate.withPermit({ fresh.priority.value }) { granted ->
                            // A visible owner may leave after a reserved permit was granted.
                            // Never spend a reserved visible slot on a demoted queued request.
                            val demand = fresh.priority.value
                            if ((granted == BrowseLoadPriority.VISIBLE && demand != BrowseLoadPriority.VISIBLE) ||
                                (demand == BrowseLoadPriority.BACKGROUND && !idle())) {
                                RetryAdmission
                            } else {
                                Timber.tag("browse-load").d("start priority=%s", demand)
                                withContext(callerContext + Dispatchers.IO) { block() }
                            }
                        }
                        if (result !== RetryAdmission) return@async result
                    }
                }
                flights[key] = fresh
            }
        }
        try {
            if (promoted) gate.reprioritize()
            shared.job.start()
            @Suppress("UNCHECKED_CAST")
            return shared.job.await() as T
        } finally {
            synchronized(lock) {
                shared.remove(priority)
                if (shared.consumers == 0) {
                    if (flights[key] === shared) flights.remove(key)
                    if (!shared.job.isCompleted) shared.job.cancel()
                }
            }
        }
    }
}

/** Shared scheduling, not a second content cache and not a replacement for BrowseReconnects. */
@Singleton
class BrowseLoadCoordinator @Inject constructor(private val scopes: BrowseScopes) {
    private val scheduler = BrowseLoadScheduler(
        maxConcurrent = 6,
        idle = BrowseWorkBudget::idle,
        awaitBackgroundAdmission = { priority ->
            BrowseWorkBudget.awaitIdleOr(priority.map { it != BrowseLoadPriority.BACKGROUND })
        },
    )

    val activeRequests: Int get() = scheduler.inFlightCount

    suspend fun <T> request(
        provider: String,
        resource: String,
        priority: BrowseLoadPriority,
        block: suspend () -> T,
    ): T {
        // Count demand per consumer, including visible joins of an existing background flight.
        val tracked = priority != BrowseLoadPriority.BACKGROUND
        if (tracked) BrowseWorkBudget.beginForegroundRequest()
        try {
            return scheduler.load("${scopes.forProvider(provider)}:$resource", priority, block)
        } finally {
            if (tracked) BrowseWorkBudget.endForegroundRequest()
        }
    }

    suspend fun librarySections(
        provider: String,
        priority: BrowseLoadPriority,
        block: suspend () -> Result<List<LibrarySection>>,
    ): Result<List<LibrarySection>> = request(provider, "library-sections", priority, block)
}
