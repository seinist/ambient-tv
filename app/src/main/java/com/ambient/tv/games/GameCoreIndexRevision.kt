package com.ambient.tv.games

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/** Session-local defense against stale or disappearing previously authenticated channel indices. */
internal class CoreIndexRevisionGuard(private val maxTagsPerProfile: Int = 4096) {
    private data class Revision(val tag: String, val created: Instant, val digest: String)
    private val observed = HashMap<String, Revision>()
    private val observedTags = HashMap<String, MutableSet<String>>()

    init { require(maxTagsPerProfile > 0) }
    private val utcFormat = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")

    private val utcParser = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'").withResolverStyle(ResolverStyle.STRICT)

    fun checkMissing(profile: String) {
        if (profile in observed) throw GameCoreSignatureException("Previously verified core index is missing")
    }

    fun accept(profile: String, tag: String, created: String, digest: String) {
        val instant = if (utcFormat.matches(created)) runCatching {
            LocalDateTime.parse(created, utcParser).toInstant(ZoneOffset.UTC)
        }.getOrNull() else null
        if (instant == null || created.startsWith("0000-"))
            throw GameCoreSignatureException("Invalid signed core index creation time")
        val previous = observed[profile]
        if (previous != null) {
            if (tag == previous.tag) {
                if (digest != previous.digest || instant != previous.created)
                    throw GameCoreSignatureException("Signed core index changed under an existing release tag")
                return
            }
            if (instant <= previous.created) throw GameCoreSignatureException("Stale signed core index")
        }
        val tags = observedTags.getOrPut(profile) { HashSet() }
        if (tag in tags) throw GameCoreSignatureException("Previously observed core release tag reused")
        if (tags.size >= maxTagsPerProfile)
            throw GameCoreSignatureException("Core index revision history exceeds session limit")
        tags.add(tag)
        observed[profile] = Revision(tag, instant, digest)
    }
}
