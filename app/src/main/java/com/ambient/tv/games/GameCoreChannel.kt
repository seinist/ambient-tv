package com.ambient.tv.games

import com.ambient.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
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
        val regular = listOf(AUTO, AMBIENT, BUILDBOT, OPTIMIZED, OPTIMIZED_A57, CITRA_ARM64_JIT, YABAUSE_ARM64_JIT)
        val publicExperiments = listOf(OPTIMIZED, OPTIMIZED_A57, CITRA_ARM64_JIT, YABAUSE_ARM64_JIT)

        fun fromKey(key: String?) = entries.firstOrNull { it.key == key } ?: AUTO
    }

    /** Selectable concrete variants share one capability check regardless of release channel. */
    fun supportsCore(core: GameCore, abi: String): Boolean =
        (core.supportedAbis.isEmpty() || abi in core.supportedAbis) &&
            (experimentalProfile == null || supportsExperiment(core, abi))

    /** Ordered signed preferences; optionally consider an already installed buildbot as the last resort. */
    fun preferredSources(core: GameCore, abi: String, includeInstalledBuildbot: Boolean = false): List<GameCoreSource> {
        val candidates = when (this) {
            OPTIMIZED_A57 -> listOf(OPTIMIZED_A57, OPTIMIZED, AMBIENT)
            OPTIMIZED -> listOf(OPTIMIZED, AMBIENT)
            CITRA_ARM64_JIT, YABAUSE_ARM64_JIT -> listOf(this, OPTIMIZED, AMBIENT)
            else -> listOf(this)
        }
        val signed = candidates.filter { it.experimentalProfile == null || it.supportsExperiment(core, abi) }
        return if (includeInstalledBuildbot && this in publicExperiments) signed + BUILDBOT else signed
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
            return GameCoreExperiment(coreId, source)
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
class GameCoreChannel @Inject constructor() {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private data class VerifiedRelease(val manifest: GameCoreManifest, val assets: Map<String, String>)
    private var cachedReleases = emptyList<Release>()
    private var cachedAt = 0L
    private val verified = mutableMapOf<String, VerifiedRelease>()
    private data class CachedIndex(val checkedAt: Long, val manifest: GameCoreManifest?)
    private val channelIndices = mutableMapOf<String, CachedIndex>()

    /** False in builds without the public key: the channel then never answers. */
    val available: Boolean get() = BuildConfig.CORES_PUBLIC_KEY.isNotBlank()

    data class Download(val build: GameCoreBuild, val url: String, val tag: String)

    /** Resolve partial experimental releases per core and ABI; never mix channels. */
    suspend fun build(core: GameCore, abi: String, source: GameCoreSource = GameCoreSource.AMBIENT): Download? = lock.withLock {
        if (!available) return@withLock null
        withContext(Dispatchers.IO) {
            val profile = source.experimentalProfile ?: "baseline"
            if (profile in indexedProfiles) {
                val now = System.currentTimeMillis()
                val cached = channelIndices[profile]?.takeIf { now - it.checkedAt in 0L until CACHE_MS }
                    ?: CachedIndex(now, fetchSignedIndex(profile)).also { channelIndices[profile] = it }
                cached.manifest?.let { manifest ->
                    val build = manifest.cores.singleOrNull { it.core == core.id && it.abi == abi }
                        ?: return@withContext null
                    val expected = "$abi--${core.id}_libretro_android.so.zip"
                    if (build.asset != expected || !build.sha256.matches(Regex("[0-9a-fA-F]{64}")) || build.size <= 0)
                        throw GameCoreSignatureException("invalid indexed core manifest entry")
                    return@withContext Download(build,
                        "https://github.com/${BuildConfig.CORES_REPO}/releases/download/${manifest.tag}/${build.asset}", manifest.tag)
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
                } catch (_: MetadataLimitException) {
                    fetchReleaseHistory(10)
                }
                cachedAt = System.currentTimeMillis()
                verified.clear()
            }
            val candidates = cachedReleases.filter { !it.draft && matchesChannel(it.tag, it.prerelease, profile) }
                .sortedByDescending { it.published.orEmpty() }
            for (release in candidates) {
                val expectedAsset = "$abi--${core.id}_libretro_android.so.zip"
                // Only the signed manifest may establish that a core is absent.
                val entry = verified[release.tag] ?: run {
                    val assets = release.assets.associate { it.name to it.url }
                    if (assets.size != release.assets.size) throw GameCoreSignatureException("duplicate release assets")
                    val bytes = get(assets["manifest.json"] ?: throw GameCoreSignatureException("manifest missing"))
                    val signature = get(assets["manifest.json.sig"] ?: throw GameCoreSignatureException("signature missing"))
                    if (!verify(bytes, signature, BuildConfig.CORES_PUBLIC_KEY)) throw GameCoreSignatureException("manifest signature invalid")
                    val manifest = try {
                        json.decodeFromString(GameCoreManifest.serializer(), bytes.decodeToString())
                    } catch (_: kotlinx.serialization.SerializationException) {
                        throw GameCoreSignatureException("invalid signed manifest")
                    }
                    if (!matchesManifest(manifest, release.tag, profile)) throw GameCoreSignatureException("manifest channel mismatch")
                    VerifiedRelease(manifest, assets).also { verified[release.tag] = it }
                }
                val build = entry.manifest.cores.singleOrNull { it.core == core.id && it.abi == abi }
                if (build == null) {
                    if (expectedAsset in entry.assets) throw GameCoreSignatureException("core missing from signed manifest")
                    if (profile == "baseline") return@withContext null
                    continue
                }
                if (build.asset != expectedAsset || !build.sha256.matches(Regex("[0-9a-fA-F]{64}")) || build.size <= 0)
                    throw GameCoreSignatureException("invalid core manifest entry")
                val url = entry.assets[build.asset] ?: throw GameCoreSignatureException("signed asset missing")
                return@withContext Download(build, url, release.tag)
            }
            null
        }
    }

    @Serializable private data class IndexEnvelope(val manifest: String, val signature: String)

    private fun fetchSignedIndex(profile: String): GameCoreManifest? {
        require(profile in indexedProfiles)
        val raw = try {
            get("https://raw.githubusercontent.com/${BuildConfig.CORES_REPO}/refs/heads/core-index-$profile/index.json", optional = true)
        } catch (_: IndexNotFoundException) {
            return null
        }
        try {
            val envelope = json.decodeFromString(IndexEnvelope.serializer(), raw.decodeToString())
            val bytes = java.util.Base64.getDecoder().decode(envelope.manifest)
            val signature = java.util.Base64.getDecoder().decode(envelope.signature)
            if (!verify(bytes, signature, BuildConfig.CORES_PUBLIC_KEY))
                throw GameCoreSignatureException("channel index signature invalid")
            val manifest = json.decodeFromString(GameCoreManifest.serializer(), bytes.decodeToString())
            if (!validIndexedTag(manifest.tag, profile) || !matchesManifest(manifest, manifest.tag, profile))
                throw GameCoreSignatureException("channel index identity mismatch")
            return manifest
        } catch (error: kotlinx.serialization.SerializationException) {
            throw GameCoreSignatureException("invalid signed channel index")
        } catch (error: IllegalArgumentException) {
            throw GameCoreSignatureException("invalid channel index encoding")
        }
    }

    private fun fetchReleaseHistory(pageSize: Int): List<Release> {
        val releases = mutableListOf<Release>()
        for (page in 1..100) {
            val batch = json.decodeFromString(ListSerializer(Release.serializer()),
                get("https://api.github.com/repos/${BuildConfig.CORES_REPO}/releases?per_page=$pageSize&page=$page").decodeToString())
            releases += batch
            if (batch.size < pageSize) return releases
        }
        throw IOException("Core release history exceeds supported search limit")
    }

    private class MetadataLimitException : IOException("Core channel metadata exceeds limit")

    /** Release-list and signature files are untrusted until the manifest signature is verified. */
    private class IndexNotFoundException : IOException("Core channel index not found")

    private fun get(url: String, optional: Boolean = false): ByteArray {
        val builder = Request.Builder().url(url).header("Accept", "application/octet-stream, application/json")
        if (optional) builder.header("Cache-Control", "no-cache")
        val request = builder.build()
        http.newCall(request).execute().use { response ->
            if (optional && response.code == 404) throw IndexNotFoundException()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body
            if (body.contentLength() > MAX_METADATA_BYTES)
                throw MetadataLimitException()
            val result = java.io.ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (result.size().toLong() + n > MAX_METADATA_BYTES)
                        throw MetadataLimitException()
                    result.write(buffer, 0, n)
                }
            }
            return result.toByteArray()
        }
    }

    @Serializable private data class Asset(
        val name: String,
        @SerialName("browser_download_url") val url: String,
    )
    @Serializable private data class Release(
        @SerialName("tag_name") val tag: String,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        @SerialName("published_at") val published: String? = null,
        val assets: List<Asset> = emptyList(),
    )

    companion object {
        internal val indexedProfiles = setOf("baseline", "optimized", "optimized-a57", "citra-arm64-jit", "yabause-arm64-jit")
        internal fun validIndexedTag(tag: String, profile: String): Boolean =
            profile in indexedProfiles && tag.matches(Regex("[a-z0-9-]{1,160}")) &&
                matchesChannel(tag, profile != "baseline", profile)

        internal fun matchesChannel(tag: String, prerelease: Boolean, profile: String): Boolean =
            if (profile == "baseline") !prerelease && tag.startsWith("cores-")
            else prerelease && tag.startsWith("core-experiments-$profile--")

        internal fun matchesManifest(manifest: GameCoreManifest, tag: String, profile: String): Boolean =
            manifest.version == 1 && manifest.tag == tag && manifest.profile == profile &&
                manifest.cores.map { it.core to it.abi }.distinct().size == manifest.cores.size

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
