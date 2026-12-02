package com.ambient.tv.games

import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

private val utcFormat = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")
private val utcParser = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'").withResolverStyle(ResolverStyle.STRICT)

internal fun parseCoreIndexCreated(created: String): Instant? =
    if (utcFormat.matches(created) && !created.startsWith("0000-")) runCatching {
        LocalDateTime.parse(created, utcParser).toInstant(ZoneOffset.UTC)
    }.getOrNull() else null

/** High-water marks for authenticated channel indices, optionally persisted across process restarts. */
internal class CoreIndexRevisionGuard(
    private val maxTagsPerProfile: Int = 4096,
    private val store: CoreIndexRevisionStore? = null,
) {
    private val observed = HashMap<String, CoreIndexRevisionSnapshot>()

    init { require(maxTagsPerProfile > 0) }

    /** Called under the store transaction. Never trust a stale in-memory copy over disk. */
    private fun load(profile: String): CoreIndexRevisionSnapshot? {
        val known = observed[profile]
        if (store == null) return known
        val snapshot = store.load(profile)
        if (snapshot == null) {
            if (known != null) throw GameCoreSignatureException("Previously verified core index revision state is missing")
            return null
        }
        val created = parseCoreIndexCreated(snapshot.created)
        if (snapshot.tags.size !in 1..maxTagsPerProfile || snapshot.tag !in snapshot.tags || created == null)
            throw GameCoreSignatureException("Invalid persisted core index revision")
        if (known != null && snapshot != known) {
            if (created <= checkNotNull(parseCoreIndexCreated(known.created)) || snapshot.tag in known.tags ||
                !snapshot.tags.containsAll(known.tags))
                throw GameCoreSignatureException("Persisted core index revision regressed")
        }
        return snapshot.copy(tags = LinkedHashSet(snapshot.tags)).also { observed[profile] = it }
    }

    private fun <T> transaction(profile: String, action: () -> T): T = try {
        if (store == null) action() else store.withLock(profile, action)
    } catch (error: GameCoreSignatureException) {
        throw error
    } catch (error: IOException) {
        throw GameCoreSignatureException("Cannot verify or persist core index revision").apply { initCause(error) }
    } catch (error: SecurityException) {
        throw GameCoreSignatureException("Cannot access core index revision").apply { initCause(error) }
    }

    @Synchronized
    fun checkMissing(profile: String) = transaction(profile) {
        if (load(profile) != null) throw GameCoreSignatureException("Previously verified core index is missing")
    }

    /** An absent-index cache is valid only while no authenticated index has been observed. */
    @Synchronized
    fun matchesCached(profile: String, tag: String?, created: String?, digest: String?): Boolean = transaction(profile) {
        val current = load(profile)
        if (tag == null) current == null && created == null && digest == null
        else current != null && current.tag == tag && current.created == created && current.digest == digest
    }

    @Synchronized
    fun accept(profile: String, tag: String, created: String, digest: String) = transaction(profile) {
        val instant = parseCoreIndexCreated(created)
            ?: throw GameCoreSignatureException("Invalid signed core index creation time")
        val previous = load(profile)
        if (previous != null) {
            if (tag == previous.tag) {
                if (digest != previous.digest || created != previous.created)
                    throw GameCoreSignatureException("Signed core index changed under an existing release tag")
                return@transaction
            }
            if (instant <= checkNotNull(parseCoreIndexCreated(previous.created)))
                throw GameCoreSignatureException("Stale signed core index")
        }
        val tags = previous?.tags.orEmpty()
        if (tag in tags) throw GameCoreSignatureException("Previously observed core release tag reused")
        if (tags.size >= maxTagsPerProfile)
            throw GameCoreSignatureException("Core index revision history exceeds limit")
        val next = CoreIndexRevisionSnapshot(tag, created, digest, tags + tag)
        // Do not advance memory or expose the verified index before the durable store accepts it.
        store?.save(profile, next)
        observed[profile] = next
    }
}
