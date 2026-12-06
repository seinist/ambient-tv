package com.ambient.tv.tvheadend.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/** In-flight display evidence only. No request ownership, persistence or access proof. */
internal class TvheadendChannelGridPreview<Owner, Value> {
    class Ticket<Owner, Value>(val owner: Owner, val value: Value)

    private val active = MutableStateFlow<Ticket<Owner, Value>?>(null)

    /** The channel request mutex serializes publishers. A late observer can replay this grid. */
    fun publish(owner: Owner, value: Value): Ticket<Owner, Value> =
        Ticket(owner, value).also { active.value = it }

    /** An older producer cannot retire a replacement's publication. */
    fun retire(ticket: Ticket<Owner, Value>) {
        active.compareAndSet(ticket, null)
    }

    suspend fun await(matches: (Owner) -> Boolean): Ticket<Owner, Value> =
        active.filterNotNull().first { matches(it.owner) && active.value === it }

    fun isCurrent(ticket: Ticket<Owner, Value>): Boolean = active.value === ticket
}
