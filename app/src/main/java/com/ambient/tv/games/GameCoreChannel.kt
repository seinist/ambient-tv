package com.ambient.tv.games

import android.content.Context
import com.ambient.tv.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Where cores come from. */
enum class GameCoreSource(val key: String, val experimentalProfile: String? = null) {
    /** The app's own signed build when it has the core, otherwise the libretro buildbot. */
    AUTO("auto"),
    /** Only the app's own build (pinned commits, 16 KB pages, signed manifest). */
    AMBIENT("ambient"),
    /** Only the libretro buildbot (nightly). */
    BUILDBOT("buildbot"),
    OPTIMIZED("experiment-optimized", "optimized"),
    OPTIMIZED_A57("experiment-optimized-a57", "optimized-a57"),
    CITRA_ARM64_JIT("experiment-citra-arm64-jit", "citra-arm64-jit"),
    YABAUSE_ARM64_JIT("experiment-yabause-arm64-jit", "yabause-arm64-jit"),
    // Legacy profiles remain addressable for legacy saved routes.
    HOTPATHS("experiment-hotpaths", "core-hotpaths"),
    O3("experiment-o3", "o3"),
    THINLTO("experiment-thinlto", "thinlto"),
    O3_THINLTO("experiment-o3-thinlto", "o3-thinlto"),
    TUNE_A57("experiment-a57", "tune-a57"),
    PICODRIVE_SH2("experiment-sh2", "picodrive-sh2"),
    SNES_THREADED("experiment-snes-threaded", "snes9x2010-threaded"),
    ;

    companion object {
        /** Three performance types; AUTO is policy and BUILDBOT is a separate origin. */
        val publicVariants = listOf(AMBIENT, OPTIMIZED, OPTIMIZED_A57)
        val regular = listOf(AUTO) + publicVariants + BUILDBOT
        val publicExperiments = publicVariants.drop(1)
        /** Includes archived slots for accounting/removal, never for public selection. */
        val storageSources = listOf(AUTO, BUILDBOT) + entries.filter { it.experimentalProfile != null }

        fun fromKey(key: String?) = entries.firstOrNull { it.key == key } ?: AUTO

        /** Read old persisted public selections without conflating unknown keys with AUTO. */
        fun storedSelection(key: String?): GameCoreSource? =
            entries.firstOrNull { it.key == key }?.publicReplacement()
    }

    /** Retain legacy enum keys for binary origins/rollback, not public selection. */
    fun publicReplacement(): GameCoreSource = when (this) {
        CITRA_ARM64_JIT, YABAUSE_ARM64_JIT, HOTPATHS, O3, THINLTO, O3_THINLTO,
        PICODRIVE_SH2, SNES_THREADED -> OPTIMIZED
        TUNE_A57 -> OPTIMIZED_A57
        else -> this
    }

    /** Playback preference can fall back to another public type, not another emulator. */
    fun supportsPlaybackPreference(core: GameCore, abi: String): Boolean =
        if (publicReplacement() in publicExperiments) preferredSources(core, abi).isNotEmpty()
        else supportsCore(core, abi)

    /** Selectable concrete variants share one capability check regardless of release channel. */
    fun supportsCore(core: GameCore, abi: String): Boolean =
        (core.supportedAbis.isEmpty() || abi in core.supportedAbis) &&
            (experimentalProfile == null || supportsExperiment(core, abi))

    /** Ordered signed preferences; optionally consider an already installed buildbot as the last resort. */
    fun preferredSources(core: GameCore, abi: String, includeInstalledBuildbot: Boolean = false): List<GameCoreSource> {
        val preference = publicReplacement()
        val candidates = when (preference) {
            OPTIMIZED_A57 -> listOf(OPTIMIZED_A57, OPTIMIZED, AMBIENT)
            OPTIMIZED -> listOf(OPTIMIZED, AMBIENT)
            else -> listOf(preference)
        }
        val signed = candidates.filter { it.supportsCore(core, abi) }
        return if (includeInstalledBuildbot && preference in publicExperiments && BUILDBOT.supportsCore(core, abi))
            signed + BUILDBOT else signed
    }

    /** Settings must not advertise an ARM64-only profile on a 32-bit process. */
    fun supportsSelectionAbi(abi: String?): Boolean = when (this) {
        OPTIMIZED_A57, CITRA_ARM64_JIT, YABAUSE_ARM64_JIT -> abi == "arm64-v8a"
        else -> true
    }

    fun supportsExperiment(core: GameCore, abi: String): Boolean =
        (core.supportedAbis.isEmpty() || abi in core.supportedAbis) && when (this) {
            PICODRIVE_SH2 -> core.id == "picodrive" && abi == "arm64-v8a"
            SNES_THREADED -> core.id == "snes9x2010"
            TUNE_A57, OPTIMIZED_A57 -> abi == "arm64-v8a"
            OPTIMIZED -> true
            CITRA_ARM64_JIT -> core.id == "citra2018" && abi == "arm64-v8a"
            YABAUSE_ARM64_JIT -> core.id == "yabause" && abi == "arm64-v8a"
            HOTPATHS, O3, THINLTO, O3_THINLTO -> true
            AUTO, AMBIENT, BUILDBOT -> false
        }
}

/** Only a negative availability result permits moving to the next preference. Errors propagate. */
internal suspend fun firstAvailableCoreSource(
    candidates: List<GameCoreSource>,
    available: suspend (GameCoreSource) -> Boolean,
): GameCoreSource? {
    for (candidate in candidates) {
        if (available(candidate)) return candidate
    }
    return null
}

/** A test signed for one core, selected explicitly for this player route. */
data class GameCoreExperiment(val coreId: String, val source: GameCoreSource) {
    val key: String get() = "$coreId:${source.key}"

    companion object {
        /** General one-session selection. The old route key is kept for restored navigation. */
        fun fromSelectionKey(key: String): GameCoreExperiment? {
            val coreId = key.substringBefore(':', "").takeIf(String::isNotEmpty) ?: return null
            val source = GameCoreSource.entries.firstOrNull { it.key == key.substringAfter(':', "") } ?: return null
            return GameCoreExperiment(coreId, source.publicReplacement())
        }

        fun fromKey(key: String): GameCoreExperiment? {
            val coreId = key.substringBefore(':', "").takeIf(String::isNotEmpty) ?: return null
            val source = GameCoreSource.fromKey(key.substringAfter(':'))
            return source.experimentalProfile?.let { GameCoreExperiment(coreId, source) }
        }
    }
}

/** One core build of the app's own channel. */
@Serializable
data class GameCoreBuild(
    val core: String,
    val abi: String,
    val asset: String,
    val sha256: String,
    val size: Long = 0,
    val commit: String = "",
    val repo: String = "",
)

@Serializable
data class GameCoreManifest(val version: Int = 1, val tag: String = "", val created: String = "", val cores: List<GameCoreBuild> = emptyList(), val profile: String = "baseline")

class GameCoreSignatureException(message: String) : IOException(message)

/**
 * The app's own core channel: the newest "cores-…" release of the app repository, whose
 * manifest.json is signed (ECDSA P-256) by the key in cores/signing-public.pem. Every core zip is
 * checked against the manifest's SHA-256 before it is installed.
 */
@Singleton
class GameCoreChannel @Inject constructor(@ApplicationContext context: Context) {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .followSslRedirects(false).build()
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private data class VerifiedRelease(val manifest: GameCoreManifest, val assets: Set<String>)
    private data class CachedRelease(val tag: String, val prerelease: Boolean, val published: String?, val assets: Set<String>)
    private var cachedReleases = emptyList<CachedRelease>()
    private var cachedAt = 0L
    private val verified = CoreVerifiedManifestCache<VerifiedRelease>()
    private data class VerifiedIndex(val manifest: GameCoreManifest, val digest: String)
    private data class CachedIndex(val checkedAt: Long, val index: VerifiedIndex?)
    private val channelIndices = mutableMapOf<String, CachedIndex>()
    // Scope the ledger to the exact repository and pinned trust key. Do not restore it
    // from a device backup or silently reset it after a process restart.
    private val indexRevisions = CoreIndexRevisionGuard(store = FileCoreIndexRevisionStore(
        File(context.noBackupFilesDir, "core-index-revisions-" + sha256(
            (BuildConfig.CORES_REPO + "\n" + BuildConfig.CORES_PUBLIC_KEY).toByteArray(Charsets.UTF_8))),
    ))

    /** False in builds without the public key: the channel then never answers. */
    val available: Boolean get() = BuildConfig.CORES_PUBLIC_KEY.isNotBlank()

    data class Download(val build: GameCoreBuild, val url: String, val tag: String)

    /** Resolve partial experimental releases per core and ABI; never mix channels. */
    suspend fun build(core: GameCore, abi: String, source: GameCoreSource = GameCoreSource.AMBIENT): Download? = lock.withLock {
        if (!available || source == GameCoreSource.BUILDBOT || !source.supportsCore(core, abi) ||
            abi !in GameCoreManager.BUILDBOT_ABIS) return@withLock null
        withContext(Dispatchers.IO) {
            val profile = source.experimentalProfile ?: "baseline"
            // Historical slots remain manageable, but retired channels are never downloaded.
            if (profile !in indexedProfiles) return@withContext null
            if (profile in indexedProfiles) {
                val now = System.currentTimeMillis()
                val cached = channelIndices[profile]?.takeIf { now - it.checkedAt in 0L until CACHE_MS }
                    ?.takeIf { matchesCurrentIndex(profile, it.index) }
                    ?: CachedIndex(now, fetchSignedIndex(profile)).also { channelIndices[profile] = it }
                cached.index?.let { index ->
                    val manifest = index.manifest
                    val build = manifest.cores.singleOrNull { it.core == core.id && it.abi == abi }
                    currentCoroutineContext().ensureActive()
                    if (!matchesCurrentIndex(profile, index))
                        throw GameCoreSignatureException("Core channel index advanced during lookup")
                    return@withContext build?.let { Download(it, releaseUrl(manifest.tag, it.asset), manifest.tag) }
                }
                // No index on older repositories/channels: use the legacy signed
                // history path. Integrity/network failures never trigger fallback.
            }
            if (cachedAt == 0L || System.currentTimeMillis() - cachedAt !in 0L until CACHE_MS) {
                // Request larger pages when possible; restart with smaller pages if
                // release assets make a response exceed the strict metadata budget.
                // Keep complete history and published-at ordering; never infer absence
                // from an arbitrary page or a failed request.
                cachedReleases = try {
                    fetchReleaseHistory(30)
                } catch (_: CoreMetadataLimitException) {
                    fetchReleaseHistory(10)
                }
                cachedAt = System.currentTimeMillis()
                verified.clear()
            }
            val expectedAsset = "$abi--${core.id}_libretro_android.so.zip"
            // History is already sorted at cache publication; filtering preserves tie order.
            for (release in cachedReleases) {
                if (!matchesChannel(release.tag, release.prerelease, profile)) continue
                // Only the signed manifest may establish that a core is absent.
                val entry = verified[release.tag] ?: run {
                    val assets = release.assets
                    if ("manifest.json" !in assets) throw GameCoreSignatureException("manifest missing")
                    if ("manifest.json.sig" !in assets) throw GameCoreSignatureException("signature missing")
                    val bytes = get(releaseUrl(release.tag, "manifest.json"))
                    val signature = get(releaseUrl(release.tag, "manifest.json.sig"))
                    if (!verify(bytes, signature, BuildConfig.CORES_PUBLIC_KEY)) throw GameCoreSignatureException("manifest signature invalid")
                    val decodeContext = currentCoroutineContext()
                    val manifest = try {
                        json.decodeFromString(GameCoreManifest.serializer(),
                            decodeStrictCoreChannelJson(bytes, CoreChannelJsonKind.LEGACY_MANIFEST) { decodeContext.ensureActive() })
                    } catch (_: kotlinx.serialization.SerializationException) {
                        throw GameCoreSignatureException("invalid signed manifest")
                    }
                    if (!matchesManifest(manifest, release.tag, profile)) throw GameCoreSignatureException("manifest channel mismatch")
                    VerifiedRelease(manifest, assets).also {
                        verified.put(release.tag, it, bytes.size)
                    }
                }
                val build = entry.manifest.cores.singleOrNull { it.core == core.id && it.abi == abi }
                if (build == null) {
                    if (expectedAsset in entry.assets) throw GameCoreSignatureException("core missing from signed manifest")
                    if (profile == "baseline") {
                        currentCoroutineContext().ensureActive()
                        indexRevisions.checkMissing(profile)
                        return@withContext null
                    }
                    continue
                }
                if (build.asset !in entry.assets) throw GameCoreSignatureException("signed asset missing")
                currentCoroutineContext().ensureActive()
                indexRevisions.checkMissing(profile)
                return@withContext Download(build, releaseUrl(release.tag, build.asset), release.tag)
            }
            currentCoroutineContext().ensureActive()
            indexRevisions.checkMissing(profile)
            null
        }
    }

    private fun releaseUrl(tag: String, asset: String): String = try {
        canonicalCoreReleaseUrl(BuildConfig.CORES_REPO, tag, asset)
    } catch (_: IllegalArgumentException) {
        throw GameCoreSignatureException("invalid core release identity")
    }

    @Serializable private data class IndexEnvelope(val manifest: String, val signature: String)

    private fun matchesCurrentIndex(profile: String, index: VerifiedIndex?): Boolean =
        indexRevisions.matchesCached(profile, index?.manifest?.tag, index?.manifest?.created, index?.digest)

    private suspend fun fetchSignedIndex(profile: String): VerifiedIndex? {
        require(profile in indexedProfiles)
        val raw = try {
            get("https://raw.githubusercontent.com/${BuildConfig.CORES_REPO}/refs/heads/core-index-$profile/index.json", optional = true)
        } catch (_: CoreIndexNotFoundException) {
            currentCoroutineContext().ensureActive()
            indexRevisions.checkMissing(profile)
            return null
        }
        try {
            val decodeContext = currentCoroutineContext()
            val envelope = json.decodeFromString(IndexEnvelope.serializer(),
                decodeStrictCoreChannelJson(raw, CoreChannelJsonKind.INDEX_ENVELOPE) { decodeContext.ensureActive() })
            val bytes = java.util.Base64.getDecoder().decode(envelope.manifest)
            val signature = java.util.Base64.getDecoder().decode(envelope.signature)
            if (!verify(bytes, signature, BuildConfig.CORES_PUBLIC_KEY))
                throw GameCoreSignatureException("channel index signature invalid")
            val manifest = json.decodeFromString(GameCoreManifest.serializer(),
                decodeStrictCoreChannelJson(bytes, CoreChannelJsonKind.INDEX_MANIFEST) { decodeContext.ensureActive() })
            if (!validIndexedTag(manifest.tag, profile) || !matchesManifest(manifest, manifest.tag, profile))
                throw GameCoreSignatureException("channel index identity mismatch")
            val digest = sha256(bytes)
            currentCoroutineContext().ensureActive()
            indexRevisions.accept(profile, manifest.tag, manifest.created, digest)
            currentCoroutineContext().ensureActive()
            return VerifiedIndex(manifest, digest)
        } catch (error: kotlinx.serialization.SerializationException) {
            throw GameCoreSignatureException("invalid signed channel index")
        } catch (error: IllegalArgumentException) {
            throw GameCoreSignatureException("invalid channel index encoding")
        }
    }

    private suspend fun fetchReleaseHistory(pageSize: Int): List<CachedRelease> {
        val releases = mutableListOf<CachedRelease>()
        val budget = CoreReleaseHistoryBudget()
        val context = currentCoroutineContext()
        for (page in 1..100) {
            context.ensureActive()
            val batch = json.decodeFromString(ListSerializer(Release.serializer()),
                decodeStrictCoreChannelJson(
                    get("https://api.github.com/repos/${BuildConfig.CORES_REPO}/releases?per_page=$pageSize&page=$page"),
                    CoreChannelJsonKind.RELEASE_HISTORY) { context.ensureActive() })
            context.ensureActive()
            requireCoreHistoryPageSize(pageSize, batch.size)
            for (release in batch) {
                context.ensureActive()
                if (release.draft || indexedProfiles.none { matchesChannel(release.tag, release.prerelease, it) }) continue
                val assets = budget.compactAssets(release.tag, release.assets.asSequence().map { it.name }, release.published) {
                    context.ensureActive()
                }
                releases += CachedRelease(release.tag, release.prerelease, release.published, assets)
            }
            context.ensureActive()
            if (batch.size < pageSize) {
                val sorted = releases.sortedByDescending { it.published.orEmpty() }
                context.ensureActive()
                return sorted
            }
        }
        throw IOException("Core release history exceeds supported search limit")
    }

    private suspend fun get(url: String, optional: Boolean = false): ByteArray {
        val builder = Request.Builder().url(url).header("Accept", "application/octet-stream, application/json")
        if (optional) builder.header("Cache-Control", "no-cache")
        return awaitCoreMetadata(http.newCall(builder.build()), MAX_METADATA_BYTES, optional)
    }

    @Serializable private data class Asset(
        val name: String,
    )
    @Serializable private data class Release(
        @SerialName("tag_name") val tag: String,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        @SerialName("published_at") val published: String? = null,
        val assets: List<Asset> = emptyList(),
    )

    companion object {
        internal val indexedProfiles = setOf("baseline", "optimized", "optimized-a57")
        internal fun validIndexedTag(tag: String, profile: String): Boolean =
            profile in indexedProfiles && validCoreReleaseTag(tag) &&
                matchesChannel(tag, profile != "baseline", profile)

        internal fun matchesChannel(tag: String, prerelease: Boolean, profile: String): Boolean =
            if (profile == "baseline") !prerelease && tag.startsWith("cores-")
            else prerelease && tag.startsWith("core-experiments-$profile--")

        internal fun matchesManifest(manifest: GameCoreManifest, tag: String, profile: String): Boolean =
            manifest.version == 1 && validIndexedTag(tag, profile) && manifest.tag == tag && manifest.profile == profile &&
                validCoreManifestEntries(manifest.cores, profile)

        private const val CACHE_MS = 30 * 60_000L
        private const val MAX_METADATA_BYTES = 8L * 1024 * 1024

        /** ECDSA P-256 / SHA-256 over [data] (signature DER, as openssl dgst -sign writes it). */
        fun verify(data: ByteArray, signature: ByteArray, publicKeyBase64: String): Boolean = runCatching {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(java.util.Base64.getMimeDecoder().decode(publicKeyBase64)))
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(data)
                verify(signature)
            }
        }.getOrDefault(false)

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
