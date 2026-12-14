package com.ambient.tv.notifications

import com.ambient.tv.R

/**
 * One wake notice per machine, whichever systems wake it. Callers pass the shared machine key
 * (see [com.ambient.tv.wol.WakeMachines]); every system joining that key adds itself to the
 * same card. The result is announced once the last system of the machine has finished.
 */
class WakeNoticeTracker(
    private val post: (AppNotice) -> Unit,
    private val dismiss: (String) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** True when no magic packet for [machine] could leave the device since the given moment. */
    private val nothingSent: (machine: String, sinceMs: Long) -> Boolean = { machine, since ->
        com.ambient.tv.wol.WolSendLog.macOfMachine(machine)?.let { com.ambient.tv.wol.WolSendLog.shared.nothingSentSince(it, since) } == true
    },
) {
    private enum class State { WORKING, AWAKE, FAILED, CANCELLED }
    private class Member(val system: String, var state: State)
    private class Group(
        val members: LinkedHashMap<String, Member> = linkedMapOf(),
        val subjects: LinkedHashSet<String> = linkedSetOf(),
        val startedAt: Long = 0L,
        /** Latest moment any member's wake may still succeed; 0 while no budget is known. */
        var deadline: Long = 0L,
        var packetsSent: Int = 0,
        var packets: Int = 0,
        var nextPacketAt: Long = 0L,
    )

    private val groups = mutableMapOf<String, Group>()

    fun noticeKey(machine: String) = "wake:$machine"

    /**
     * [member] identifies the caller within its system (e.g. "files:<id>"); defaults to [system].
     * [budgetMs] is how long this wake may take at most (all retries); the card shows it as progress.
     */
    @Synchronized
    fun begin(machine: String, system: String, subject: String?, member: String = system, budgetMs: Long = 0L) {
        val group = groups.getOrPut(machine) { Group(startedAt = nowMs()) }
        if (budgetMs > 0) group.deadline = maxOf(group.deadline, nowMs() + budgetMs)
        val existing = group.members[member]
        if (existing?.state == State.WORKING) return
        group.members[member] = Member(system, State.WORKING)
        subject?.takeIf(String::isNotBlank)?.let(group.subjects::add)
        publish(machine, group)
    }

    /**
     * Manual wake: starts the machine's card only when nothing on that machine is waking yet.
     * Returns false (and changes nothing) while a wake for the machine is already running.
     */
    @Synchronized
    fun tryBegin(machine: String, system: String, subject: String?, member: String = system, budgetMs: Long = 0L): Boolean {
        if (isWaking(machine)) return false
        begin(machine, system, subject, member, budgetMs)
        return true
    }

    /**
     * A magic-packet burst went out: [attempt] (0-based) of [attempts]; the next follows after
     * [windowMs] unless the machine answers first. Repeated reports of the same burst are ignored.
     */
    @Synchronized
    fun sent(machine: String, attempt: Int, attempts: Int, windowMs: Long) {
        val group = groups[machine] ?: return
        if (attempts <= 0 || group.members.values.none { it.state == State.WORKING }) return
        if (group.packetsSent == attempt + 1 && group.packets == attempts) return
        group.packetsSent = attempt + 1
        group.packets = attempts
        group.nextPacketAt = if (attempt + 1 < attempts && windowMs > 0) nowMs() + windowMs else 0L
        publish(machine, group)
    }

    /** A running wake learned its total budget ([totalMs] from the wake's start). */
    @Synchronized
    fun setBudget(machine: String, totalMs: Long) {
        val group = groups[machine] ?: return
        if (totalMs <= 0 || group.members.values.none { it.state == State.WORKING }) return
        val deadline = maxOf(group.deadline, group.startedAt + totalMs)
        if (deadline == group.deadline) return
        group.deadline = deadline
        publish(machine, group)
    }

    @Synchronized
    fun finish(machine: String, system: String, success: Boolean, member: String = system) {
        val group = groups[machine] ?: return
        val entry = group.members[member] ?: return
        if (entry.state != State.WORKING) return
        entry.state = if (success) State.AWAKE else State.FAILED
        publish(machine, group)
    }

    /** Cancellation stays in session details, while no longer holding the wake open. */
    @Synchronized
    fun cancel(machine: String, system: String, member: String = system) {
        val group = groups[machine] ?: return
        val entry = group.members[member] ?: return
        if (entry.state != State.WORKING) return
        entry.state = State.CANCELLED
        publish(machine, group)
    }

    /** User intent is recorded before cancelling jobs, so their late completion cannot revive it. */
    @Synchronized
    fun cancelMachine(machine: String) {
        val group = groups[machine] ?: return
        val waiting = group.members.values.filter { it.state == State.WORKING }
        if (waiting.isEmpty()) return
        waiting.forEach { it.state = State.CANCELLED }
        publish(machine, group)
    }

    /**
     * The machine answers again (any of its ports): the wake itself succeeded for every member
     * still waiting, even when one service on it is still starting. Ends the card instead of
     * letting it count down to its budget; services report their own start separately.
     */
    @Synchronized
    fun machineOnline(machine: String) {
        val group = groups[machine] ?: return
        val waiting = group.members.values.filter { it.state == State.WORKING }
        if (waiting.isEmpty()) return
        waiting.forEach { it.state = State.AWAKE }
        publish(machine, group)
    }

    @Synchronized
    fun isWaking(machine: String): Boolean = groups[machine]?.members?.values?.any { it.state == State.WORKING } == true

    private fun publish(machine: String, group: Group) {
        val members = group.members.values
        val subject = group.subjects.joinToString(", ").ifBlank { null }
        val all = members.map { it.system }.distinct()
        val notice = when {
            members.any { it.state == State.WORKING } ->
                AppNotice(noticeKey(machine), R.string.notice_waking, all, subject, NoticePhase.WORKING, NoticeKind.WAKE,
                    progressStartedAt = if (group.deadline > 0) group.startedAt else 0L,
                    progressTotalMs = if (group.deadline > 0) (group.deadline - group.startedAt).coerceAtLeast(0L) else 0L,
                    packetsSent = group.packetsSent, packets = group.packets, nextPacketAt = group.nextPacketAt, machine = machine)
            members.any { it.state == State.FAILED } ->
                // The server cannot have answered a wake that never left this device.
                AppNotice(noticeKey(machine),
                    if (nothingSent(machine, group.startedAt)) R.string.notice_wake_not_sent else R.string.notice_wake_failed,
                    members.filter { it.state == State.FAILED }.map { it.system }.distinct(), subject, NoticePhase.ERROR, NoticeKind.WAKE,
                    packetsSent = group.packetsSent, packets = group.packets, machine = machine)
            members.any { it.state == State.CANCELLED } ->
                AppNotice(noticeKey(machine), R.string.notice_wake_cancelled, all, subject, NoticePhase.INFO, NoticeKind.WAKE,
                    packetsSent = group.packetsSent, packets = group.packets, machine = machine, cancelled = true)
            else -> AppNotice(noticeKey(machine), R.string.notice_awake, all, subject, NoticePhase.SUCCESS, NoticeKind.WAKE,
                packetsSent = group.packetsSent, packets = group.packets, machine = machine)
        }
        // A finished machine starts a fresh card on its next wake.
        if (notice.phase != NoticePhase.WORKING) groups.remove(machine)
        post(notice)
    }
}

/** Process-wide tracker feeding [AppNotifications]. */
val WakeNotices = WakeNoticeTracker(AppNotifications::post, AppNotifications::removeConnectivity)
