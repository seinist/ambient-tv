package com.ambient.tv.games

import android.content.Context
import com.ambient.tv.data.browse.BrowseWorkBudget
import com.ambient.tv.data.browse.OptionalBrowseRevoked
import kotlinx.coroutines.withTimeoutOrNull
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Newer signed builds exist for packages that are already installed. */
data class GamePackageUpdateState(
    val cores: Int = 0,
    val shaders: Boolean = false,
    /** Ids of the cores with at least one loaded build that has a newer signed build. */
    val coreIds: Set<String> = emptySet(),
) {
    val any: Boolean get() = cores > 0 || shaders
}

/** A check is due when none is recorded, the interval has passed, or the clock went backwards. */
internal fun packageUpdateCheckDue(now: Long, last: Long, intervalMs: Long): Boolean =
    last <= 0L || now - last !in 0L until intervalMs

/** Identifies one finding, so the same pending updates are announced only once. */
internal fun packageUpdateFingerprint(cores: List<String>, shaderDigest: String?): String =
    (cores.sorted() + listOfNotNull(shaderDigest?.let { "shader:$it" })).joinToString("|")

/**
 * A failed part (null) keeps what the previous check found for it; a check in which nothing
 * could be determined yields null and is not recorded, so the next occasion retries.
 */
internal fun mergePackageUpdateState(
    previous: GamePackageUpdateState, cores: Int?, shaders: Boolean?,
): GamePackageUpdateState? =
    if (cores == null && shaders == null) null
    else GamePackageUpdateState(cores ?: previous.cores, shaders ?: previous.shaders, previous.coreIds)

/** Core ids of the "core/slot" entries in a finding (shader entries are skipped). */
internal fun packageUpdateCoreIds(entries: List<String>): Set<String> =
    entries.filterNot { it.startsWith("shader:") }.mapNotNull { it.substringBefore('/', "").ifEmpty { null } }.toSet()

/**
 * Looks, at most once a day, whether the signed channels offer newer builds of retro cores and
 * shader packs that are ALREADY installed. It reads channel metadata only: nothing is downloaded
 * or installed here, and without an installed package no request is made at all.
 */
@Singleton
class GamePackageUpdates @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cores: GameCoreManager,
    private val shaderStore: GameShaderPackStore,
    private val shaderChannel: GameShaderPackChannel,
) {
    private val prefs by lazy { context.getSharedPreferences("game_package_updates", Context.MODE_PRIVATE) }
    private val mutex = Mutex()
    private val mutable = MutableStateFlow(GamePackageUpdateState())
    val state = mutable.asStateFlow()

    /**
     * Publishes the last finding and repeats the check when it is due or [force]d. Returns the
     * finding when it differs from the one already reported, otherwise null.
     */
    suspend fun check(force: Boolean = false, includeCores: Boolean = true, includeShaders: Boolean = true): GamePackageUpdateState? {
        // Explicit settings demand revokes an automatic check waiting on the same mutex.
        BrowseWorkBudget.beginForegroundRequest()
        try {
            return checkInternal(force, includeCores, includeShaders, automatic = false)
        } finally {
            BrowseWorkBudget.endForegroundRequest()
        }
    }

    /** Automatic startup check: no timer loop, no network while a session owns the budget. */
    internal suspend fun checkWhenIdle(): GamePackageUpdateState? {
        while (true) {
            BrowseWorkBudget.awaitIdleOr()
            try {
                return checkInternal(false, true, true, automatic = true)
            } catch (_: OptionalBrowseRevoked) {
                currentCoroutineContext().ensureActive()
                // The mutex was released. Re-admit after a new idle window.
            }
        }
    }

    private suspend fun checkInternal(
        force: Boolean, includeCores: Boolean, includeShaders: Boolean, automatic: Boolean,
    ): GamePackageUpdateState? = mutex.withLock {
            withContext(Dispatchers.IO) {
                val known = prefs.getString(KEY_FINDING, "").orEmpty().split('|').filter { it.isNotEmpty() }
                val previous = GamePackageUpdateState(prefs.getInt(KEY_CORES, 0), prefs.getBoolean(KEY_SHADERS, false),
                    packageUpdateCoreIds(known))
                mutable.value = previous
                val now = System.currentTimeMillis()
                if (!force && !packageUpdateCheckDue(now, prefs.getLong(KEY_CHECKED_AT, 0L), INTERVAL_MS)) return@withContext null
                suspend fun readOffers(): Pair<List<String>?, String?> {
                    val pendingCores = if (includeCores) attempt { pendingCores() } else null
                    val pendingShader = if (includeShaders) attempt { pendingShaderDigest() } else null
                    return pendingCores to pendingShader
                }
                // Do not publish a partial finding or advance the daily timestamp on revocation.
                // Bound automatic history traversal; manual checks retain their original contract.
                val offers = if (automatic) BrowseWorkBudget.runWhileIdle {
                    withTimeoutOrNull(60_000L) { readOffers() }
                } else readOffers()
                val (pendingCores, pendingShader) = offers ?: return@withContext null
                currentCoroutineContext().ensureActive()
                val merged = mergePackageUpdateState(previous, pendingCores?.size, pendingShader?.let { it.isNotEmpty() })
                    ?: return@withContext null
                val found = if (pendingCores == null) merged else merged.copy(coreIds = packageUpdateCoreIds(pendingCores))
                // A partial (forced) check keeps the other part's entries in the reported finding.
                val finding = packageUpdateFingerprint(
                    pendingCores ?: known.filterNot { it.startsWith("shader:") },
                    if (pendingShader != null) pendingShader.ifEmpty { null }
                    else known.firstOrNull { it.startsWith("shader:") }?.removePrefix("shader:"),
                )
                val announced = prefs.getString(KEY_ANNOUNCED, "").orEmpty()
                prefs.edit().apply {
                    putInt(KEY_CORES, found.cores)
                    putBoolean(KEY_SHADERS, found.shaders)
                    putString(KEY_FINDING, finding)
                    // Nothing pending forgets the report, so a later release is announced again.
                    putString(KEY_ANNOUNCED, if (found.any) finding else "")
                    if (includeCores && includeShaders) putLong(KEY_CHECKED_AT, now)
                }.apply()
                mutable.value = found
                found.takeIf { it.any && finding != announced }
            }
        }

    /** "core/slot" of every loaded signed core for which its channel holds a different build. */
    private suspend fun pendingCores(): List<String> {
        val pending = ArrayList<String>()
        for (core in GameSystems.cores) {
            for (source in cores.installedUpdatableSources(core)) {
                // Buildbot nightlies carry no version: they always report a refresh.
                if (source == GameCoreSource.BUILDBOT) continue
                currentCoroutineContext().ensureActive()
                if (cores.updateAvailable(core, source)) pending += core.id + "/" + source.key
            }
        }
        return pending
    }

    /** Digest of a newer signed shader pack revision, or "" when the installed one is current. */
    private suspend fun pendingShaderDigest(): String {
        val installed = shaderStore.installation(SHADER_PACK_ID) ?: return ""
        if (!shaderChannel.available) return ""
        val offer = shaderChannel.checkLatest()
        val revision = offer.revision ?: return ""
        return if (revision != installed.content && offer.version >= installed.content.version) revision.digest else ""
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val INTERVAL_MS = 24L * 60 * 60 * 1000
        /** The one pack the signed shader channel publishes. */
        const val SHADER_PACK_ID = "ambient-extras"
        const val KEY_CHECKED_AT = "checked_at"
        const val KEY_CORES = "cores"
        const val KEY_SHADERS = "shaders"
        const val KEY_FINDING = "finding"
        const val KEY_ANNOUNCED = "announced"
    }
}
