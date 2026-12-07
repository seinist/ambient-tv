package com.ambient.tv.moonlight

/** One legacy resolver at a time; bound outstanding unique services, not duplicate announcements. */
internal class MoonlightDiscoveryQueue<K, V>(private val capacity: Int) {
    init { require(capacity > 0) }

    class Ticket<K, V>(val key: K, val value: V) {
        internal var present = true
    }

    private val queued = LinkedHashMap<K, V>()
    private var active: Ticket<K, V>? = null
    private var closed = false

    @Synchronized fun offer(key: K, value: V): Boolean {
        if (closed || active?.let { it.present && it.key == key } == true) return false
        if (key in queued) {
            queued[key] = value // newest discovery metadata, same FIFO position
            return false
        }
        if (queued.size >= capacity) return false
        queued[key] = value
        return true
    }

    @Synchronized fun take(): Ticket<K, V>? {
        if (closed || active != null) return null
        val entries = queued.entries.iterator()
        if (!entries.hasNext()) return null
        val entry = entries.next()
        val ticket = Ticket(entry.key, entry.value)
        entries.remove()
        active = ticket
        return ticket
    }

    @Synchronized fun lost(key: K) {
        queued.remove(key)
        // Do not start a second resolve while the legacy callback still owns its slot.
        active?.takeIf { it.key == key }?.present = false
    }

    /** Publish only while this exact service is still present. The callback must be nonblocking. */
    @Synchronized fun complete(ticket: Ticket<K, V>, publish: () -> Unit = {}): Boolean {
        if (closed || active !== ticket) return false
        active = null
        if (ticket.present) publish()
        return true
    }

    @Synchronized fun close() {
        closed = true
        queued.clear()
        active = null
    }
}
