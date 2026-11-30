package com.ambient.tv.games

import java.time.Instant

/** Session-local defense against stale or disappearing previously authenticated channel indices. */
internal class CoreIndexRevisionGuard {
    private data class Revision(val tag: String, val created: Instant, val digest: String)
    private val observed = HashMap<String, Revision>()
    private val utcFormat = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")

    fun checkMissing(profile: String) {
        if (profile in observed) throw GameCoreSignatureException("Previously verified core index is missing")
    }

    fun accept(profile: String, tag: String, created: String, digest: String) {
        val instant = if (utcFormat.matches(created)) runCatching { Instant.parse(created) }.getOrNull() else null
        if (instant == null || created.startsWith("0000-") || created.substring(17, 19) == "60")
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
        observed[profile] = Revision(tag, instant, digest)
    }
}
