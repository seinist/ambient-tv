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
    private val loaded = HashSet<String>()

    init { require(maxTagsPerProfile > 0) }

    // Treat a failed local trust checkpoint as an integrity incident, not ordinary
    // network unavailability that AUTO could present as a Buildbot fallback.
    private inline fun <T> checkpoint(action: () -> T): T = try {
        action()
    } catch (error: GameCoreSignatureException) {
        throw error
    } catch (error: IOException) {
        throw GameCoreSignatureException("Cannot verify or persist core index revision").apply { initCause(error) }
    } catch (error: SecurityException) {
        throw GameCoreSignatureException("Cannot access core index revision").apply { initCause(error) }
    }

    private fun load(profile: String): CoreIndexRevisionSnapshot? {
        if (profile !in loaded) {
            val snapshot = checkpoint { store?.load(profile) }
            if (snapshot != null) {
                if (snapshot.tags.size !in 1..maxTagsPerProfile || snapshot.tag !in snapshot.tags ||
                    parseCoreIndexCreated(snapshot.created) == null)
                    throw GameCoreSignatureException("Invalid persisted core index revision")
                observed[profile] = snapshot.copy(tags = LinkedHashSet(snapshot.tags))
            }
            loaded.add(profile)
        }
        return observed[profile]
    }

    @Synchronized
    fun checkMissing(profile: String) {
        if (load(profile) != null) throw GameCoreSignatureException("Previously verified core index is missing")
    }

    @Synchronized
    fun accept(profile: String, tag: String, created: String, digest: String) {
        val instant = parseCoreIndexCreated(created)
            ?: throw GameCoreSignatureException("Invalid signed core index creation time")
        val previous = load(profile)
        if (previous != null) {
            if (tag == previous.tag) {
                if (digest != previous.digest || created != previous.created)
                    throw GameCoreSignatureException("Signed core index changed under an existing release tag")
                return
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
        checkpoint { store?.save(profile, next) }
        observed[profile] = next
    }
}
