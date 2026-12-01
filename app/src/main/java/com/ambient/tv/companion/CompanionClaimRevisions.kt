package com.ambient.tv.companion

/**
 * Main-thread tickets scoped to one attached game. Reclaiming a port invalidates only
 * that phone's ticket; a game interaction change invalidates every current ticket.
 * The existing contextRevision wire field carries these opaque monotone values.
 */
internal class CompanionClaimRevisions {
    private var sequence = 0L
    private val claims = mutableMapOf<String, Long>()

    fun revision(session: String): Long? = claims[session]

    fun claim(session: String): Long {
        check(session !in claims)
        return next().also { claims[session] = it }
    }

    fun release(session: String) {
        claims.remove(session)
    }

    fun advance(): Long {
        check(sequence <= Long.MAX_VALUE - claims.size - 1L) { "Companion context revision exhausted" }
        val revision = next()
        // Keep tickets distinct even when two phones enter the same interaction together.
        for (entry in claims.entries) entry.setValue(next())
        return revision
    }

    private fun next(): Long {
        check(sequence < Long.MAX_VALUE) { "Companion context revision exhausted" }
        return ++sequence
    }
}
