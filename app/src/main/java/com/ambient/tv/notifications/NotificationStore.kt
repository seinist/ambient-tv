package com.ambient.tv.notifications

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class NoticePhase { WORKING, SUCCESS, ERROR, INFO }
enum class NoticeKind { CONNECTION, WAKE, VPN, LOGIN, LIBRARY, RECORDING, SETTINGS, PLAYBACK }

/** The user-facing lifetime choice. Errors keep their longer base lifetime. */
enum class NotificationDisplayDuration(val key: String, val timeoutScale: Float, val enabled: Boolean = true) {
    OFF("off", 0f, false),
    SHORT("short", 2f / 3f),
    NORMAL("normal", 1f),
    LONG("long", 5f / 3f);

    companion object {
        val KEYS = entries.mapTo(mutableSetOf()) { it.key }
        fun fromKey(key: String?): NotificationDisplayDuration = entries.firstOrNull { it.key == key } ?: NORMAL
    }
}

data class AppNotice(
    val key: String,
    val message: Int,
    val systems: List<String> = emptyList(),
    val subject: String? = null,
    val phase: NoticePhase = NoticePhase.INFO,
    val kind: NoticeKind = NoticeKind.CONNECTION,
    val args: List<String> = emptyList(),
    /** Automatic checks should not announce a fast, unchanged healthy connection. */
    val quietSuccess: Boolean = false,
    val interruptPlayback: Boolean = true,
    /** Wall-clock start of a timed operation (a wake); with [progressTotalMs] the card shows how far it is. */
    val progressStartedAt: Long = 0L,
    /** The operation's time budget; 0 = open-ended (spinner only). */
    val progressTotalMs: Long = 0L,
    /** Wake: magic-packet bursts sent so far and at most (0 = not reported). */
    val packetsSent: Int = 0,
    val packets: Int = 0,
    /** Wake: wall-clock time of the next burst if no answer comes first (0 = none follows). */
    val nextPacketAt: Long = 0L,
    /** Canonical physical-machine key shared by wake and service connection producers. */
    val machine: String? = null,
    /** The operation could not run until this prerequisite succeeds. Never inferred from text. */
    val blockedBy: ConnectivityDependency? = null,
    /** User cancellation is a retained, retryable result rather than a connection failure. */
    val cancelled: Boolean = false,
    /** Own headline (string resource) instead of the system/app name, e.g. for playback fallbacks. */
    val title: Int? = null,
    /** Services whose sign-in was rejected: the row leads to their settings instead of a retry. */
    val loginSystems: List<String> = emptyList(),
)

data class NoticeEntry(
    val id: Long,
    val notice: AppNotice,
    val createdAt: Long,
    val changedAt: Long,
    val wallTime: Long,
    val shownAt: Long? = null,
)

data class NotificationSnapshot(
    val pending: List<NoticeEntry> = emptyList(),
    val visible: List<NoticeEntry> = emptyList(),
    val history: List<NoticeEntry> = emptyList(),
    val connectivity: ConnectivitySnapshot = ConnectivitySnapshot(),
)

/**
 * Several producers of one in-progress notice (e.g. systems waking the same machine) keep each
 * other's systems instead of replacing them. Results carry their own final system list.
 */
internal fun mergeWorkingSystems(old: AppNotice?, new: AppNotice): AppNotice =
    if (old != null && old.phase == NoticePhase.WORKING && new.phase == NoticePhase.WORKING && old.kind == new.kind)
        new.copy(systems = (old.systems + new.systems).distinct()).let { merged ->
            // A producer without a time budget must not drop the progress another one announced.
            val timed = if (merged.progressTotalMs > 0 || old.progressTotalMs <= 0) merged
                else merged.copy(progressStartedAt = old.progressStartedAt, progressTotalMs = old.progressTotalMs)
            if (timed.packets > 0 || old.packets <= 0) timed
            else timed.copy(packetsSent = old.packetsSent, packets = old.packets, nextPacketAt = old.nextPacketAt)
        } else new

/** Process-local, bounded queue. No Activity, server credentials or exception text is retained. */
class NotificationStore(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private val mutable = MutableStateFlow(NotificationSnapshot())
    val state = mutable.asStateFlow()
    private var sequence = 0L

    @Synchronized
    fun post(notice: AppNotice) {
        val state = mutable.value
        val old = state.pending.firstOrNull { it.notice.key == notice.key }
            ?: state.connectivity.entries.firstOrNull { it.notice.key == notice.key }
        @Suppress("NAME_SHADOWING")
        val notice = mergeWorkingSystems(old?.notice, notice)
        if (old?.notice == notice) return
        val now = clock()
        val entry = NoticeEntry(
            id = old?.id ?: ++sequence,
            notice = notice,
            createdAt = old?.createdAt ?: now,
            changedAt = now,
            wallTime = wallClock(),
            // Completion gets its full reading time even if progress has been visible for minutes.
            shownAt = if (old?.notice?.phase == notice.phase) old.shownAt else null,
        )
        val quiet = notice.quietSuccess && notice.phase == NoticePhase.SUCCESS && old?.shownAt == null
        val pending = state.pending.filterNot { it.notice.key == notice.key } + if (quiet) emptyList() else listOf(entry)
        val history = if (notice.phase == NoticePhase.WORKING || quiet) state.history else
            (listOf(entry) + state.history.filterNot { it.id == entry.id }).take(20)
        mutable.value = state.copy(
            pending = pending.takeLast(MAX_PENDING_NOTICES), history = history,
            connectivity = state.connectivity.postConnectivity(entry, now),
        )
    }

    @Synchronized
    fun dismiss(key: String) {
        mutable.value = mutable.value.let { state -> state.copy(
            pending = state.pending.filterNot { it.notice.key == key },
            visible = state.visible.filterNot { it.notice.key == key },
        ) }
    }

    /** Only an operation owner may remove retained state; hiding a notification is not cancellation. */
    @Synchronized
    fun removeConnectivity(key: String) {
        mutable.value = mutable.value.let { state -> state.copy(
            pending = state.pending.filterNot { it.notice.key == key },
            visible = state.visible.filterNot { it.notice.key == key },
            connectivity = state.connectivity.removeConnectivity(key, clock()),
        ) }
    }

    @Synchronized
    fun minimizeConnectivity() {
        mutable.value = mutable.value.let { state -> state.copy(
            connectivity = state.connectivity.copy(minimized = true, visible = false),
        ) }
    }

    @Synchronized
    fun restoreConnectivity() {
        mutable.value = mutable.value.let { state -> state.copy(
            connectivity = state.connectivity.copy(minimized = false),
        ) }
    }

    /** Shared by intro and the main surface, so changing windows cannot replay completion. */
    @Synchronized
    fun markConnectivityPresented() {
        mutable.value = mutable.value.let { state -> state.copy(
            connectivity = state.connectivity.markPresented(clock()),
        ) }
    }

    @Synchronized
    fun clearHistory() { mutable.value = mutable.value.copy(history = emptyList()) }

    @Synchronized
    fun cancelWorking(key: String) {
        if (mutable.value.pending.any { it.notice.key == key && it.notice.phase == NoticePhase.WORKING }) dismiss(key)
    }

    /** Reading time starts when a card can actually be seen, including after a dialog closes. */
    @Synchronized
    fun tick(presenting: Boolean = true, playback: Boolean = false, timeoutScale: Float = 1f) {
        val now = clock()
        val state = mutable.value
        val playing = if (playback) PlaybackNoticeScope.playingSystems() else emptySet()
        val connectivity = state.connectivity.tickConnectivity(now, playback, timeoutScale, playing)
        val pending = retainPendingNotices(state.pending, now, timeoutScale)
        val independentSlots = if (connectivity.visible || connectivity.working || connectivity.hasErrors ||
            connectivity.rows.any { it.notice.cancelled }) 1 else 2
        val selected = if (presenting) visibleNoticeMask(pending, now, playback, playing, independentSlots) else 0L
        val next = projectNoticeTick(pending, state.visible, selected, now)
        if (next.pending !== state.pending || next.visible !== state.visible || connectivity !== state.connectivity) {
            mutable.value = state.copy(pending = next.pending, visible = next.visible, connectivity = connectivity)
        }
    }
}

private const val MAX_PENDING_NOTICES = 32

/** Preserve the original order and list identity while no entry expires. */
internal fun retainPendingNotices(
    entries: List<NoticeEntry>, now: Long, timeoutScale: Float,
): List<NoticeEntry> {
    var retained: ArrayList<NoticeEntry>? = null
    for (index in entries.indices) {
        val entry = entries[index]
        val duration = if (entry.notice.phase == NoticePhase.ERROR) 7_000 else 3_000
        val keep = when {
            entry.notice.phase == NoticePhase.WORKING -> now - entry.changedAt <
                (if (entry.notice.kind == NoticeKind.LOGIN) 16 * 60_000 else 4 * 60_000)
            entry.shownAt != null -> now - entry.shownAt < (duration * timeoutScale).toLong()
            else -> now - entry.changedAt < 30_000
        }
        if (keep) retained?.add(entry)
        else if (retained == null) {
            retained = ArrayList(entries.size - 1)
            for (previous in 0 until index) retained.add(entries[previous])
        }
    }
    return retained ?: entries
}

private fun noticePriority(entry: NoticeEntry): Int = when (entry.notice.phase) {
    NoticePhase.ERROR -> 0
    NoticePhase.WORKING -> 2
    else -> 1
}

private fun precedesNotice(a: NoticeEntry, b: NoticeEntry): Boolean {
    val ap = noticePriority(a)
    val bp = noticePriority(b)
    if (ap != bp) return ap < bp
    if (a.changedAt != b.changedAt) return a.changedAt > b.changedAt
    return a.id < b.id
}

/** Every eligible connectivity notice shares a slot. Only the best one/two independent
 * notices need ranking. IDs are unique in the store, and the final order is pending order,
 * not priority order. One bit per entry fits the store's fixed 32-entry queue. */
internal fun visibleNoticeMask(
    pending: List<NoticeEntry>, now: Long, playback: Boolean, playing: Set<String>, independentSlots: Int,
): Long {
    require(pending.size <= MAX_PENDING_NOTICES && independentSlots in 1..2)
    var wakingSystems: HashSet<String>? = null
    for (entry in pending) {
        val notice = entry.notice
        if (notice.kind == NoticeKind.WAKE && notice.phase == NoticePhase.WORKING && notice.systems.isNotEmpty()) {
            val systems = wakingSystems ?: HashSet<String>().also { wakingSystems = it }
            systems.addAll(notice.systems)
        }
    }
    var selected = 0L
    var best = -1
    var second = -1
    for (index in pending.indices) {
        val entry = pending[index]
        val notice = entry.notice
        if (notice.phase == NoticePhase.WORKING && now - entry.createdAt < 700) continue
        if (notice.kind == NoticeKind.CONNECTION && notice.phase == NoticePhase.WORKING &&
            notice.systems.isNotEmpty() && wakingSystems?.containsAll(notice.systems) == true) continue
        if (playback && !notice.concernsPlayback(playing)) continue
        if (notice.isConnectivity()) {
            selected = selected or (1L shl index)
        } else if (best < 0 || precedesNotice(entry, pending[best])) {
            second = best
            best = index
        } else if (independentSlots == 2 && (second < 0 || precedesNotice(entry, pending[second]))) {
            second = index
        }
    }
    if (best >= 0) selected = selected or (1L shl best)
    if (independentSlots == 2 && second >= 0) selected = selected or (1L shl second)
    return selected
}

internal data class NoticeTickProjection(val pending: List<NoticeEntry>, val visible: List<NoticeEntry>)

/** Only materialize changed entries/lists. Repeated working ticks reuse the published
 * immutable-by-convention lists, including when a hidden window presents nothing. */
internal fun projectNoticeTick(
    pending: List<NoticeEntry>, previousVisible: List<NoticeEntry>, selected: Long, now: Long,
): NoticeTickProjection {
    var updated: ArrayList<NoticeEntry>? = null
    var visible: ArrayList<NoticeEntry>? = null
    var visibleCount = 0
    for (index in pending.indices) {
        if (selected and (1L shl index) == 0L) continue
        val entry = pending[index]
        val shown = if (entry.shownAt == null) {
            val next = entry.copy(shownAt = now)
            val copy = updated ?: ArrayList(pending).also { updated = it }
            copy[index] = next
            next
        } else entry
        if (visible == null && (visibleCount >= previousVisible.size || previousVisible[visibleCount] != shown)) {
            visible = ArrayList(java.lang.Long.bitCount(selected))
            for (previous in 0 until visibleCount) visible.add(previousVisible[previous])
        }
        visible?.add(shown)
        visibleCount++
    }
    val nextVisible = visible ?: if (visibleCount == previousVisible.size) previousVisible
        else if (visibleCount == 0) emptyList() else previousVisible.take(visibleCount)
    return NoticeTickProjection(updated ?: pending, nextVisible)
}

/** Shared by background operations and UI; producers publish only confirmed operation results. */
object AppNotifications {
    val store = NotificationStore()
    fun post(notice: AppNotice) {
        if (notice.phase == NoticePhase.ERROR) com.ambient.tv.diagnostics.DiagnosticLog.notice(notice)
        store.post(notice)
    }
    fun dismiss(key: String) = store.dismiss(key)
    fun removeConnectivity(key: String) = store.removeConnectivity(key)
}
