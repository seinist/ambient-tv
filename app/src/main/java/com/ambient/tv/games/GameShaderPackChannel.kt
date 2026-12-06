package com.ambient.tv.games

import com.ambient.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Explicit user-action download from the existing GitHub release publisher; NEVER at game start. */
@Singleton
class GameShaderPackChannel @Inject constructor(private val store: GameShaderPackStore) {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }

    val available: Boolean get() = store.available &&
        BuildConfig.CORES_REPO.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))

    data class ReleaseInfo(val version: Int, val bytes: Long, val revision: GameShaderPackRevision?)
    private data class Candidate(val info: ReleaseInfo, val url: String, val maxBytes: Int)

    /** Only release metadata and the bounded signed manifest are fetched. */
    suspend fun checkLatest(): ReleaseInfo = withContext(Dispatchers.IO) { candidate().info }

    /** Re-resolve on click, and verify that the archive matches the authenticated offer. */
    suspend fun installLatest(): GameShaderPackManifest = withContext(Dispatchers.IO) {
        val candidate = candidate()
        val installed = store.installation(PACK_ID)
        if (installed != null && installed.content.version > candidate.info.version)
            throw IOException("Shader package format downgrade refused")
        val expected = candidate.info.revision
        if (expected != null && installed?.content == expected) {
            // No archive traffic for a byte-identical signed content revision.
            return@withContext store.installedManifest(PACK_ID)
                ?: throw IOException("Installed shader pack changed")
        }
        store.installChecked(ByteArrayInputStream(fetch(candidate.url, candidate.maxBytes)), expected)
    }

    private suspend fun candidate(): Candidate {
        if (!available) throw IOException("Signed shader pack channel unavailable")
        val repo = BuildConfig.CORES_REPO
        val release = latestRelease(repo)
        val name = ARCHIVE_NAME
        val version = PACK_FORMAT
        val max = GameShaderPackArchive.MAX_ADVANCED_ARCHIVE_BYTES
        val prefix = "https://github.com/" + repo + "/releases/download/" + release.tag + "/"
        fun asset(name: String): Asset {
            val result = release.assets.singleOrNull { it.name == name }
                ?: throw IOException("Missing or duplicate shader release asset")
            if (result.url != prefix + name) throw IOException("Unexpected shader pack origin")
            return result
        }
        val archive = asset(name)
        if (archive.size !in 1..max.toLong()) throw IOException("Invalid shader archive size")
        val manifestName = "$name.manifest.json"
        val signatureName = "$name.manifest.sig"
        val revision = store.remoteRevision(fetch(asset(manifestName).url, 262144),
            fetch(asset(signatureName).url, 512)).also {
            if (it.id != PACK_ID || it.version != version)
                throw IOException("Unexpected shader pack metadata")
        }
        return Candidate(ReleaseInfo(version, archive.size, revision), archive.url, max)
    }

    private suspend fun latestRelease(repo: String): Release {
        // Core and APK releases share this repository. Do not use the global latest endpoint.
        // Small pages bound the metadata of core releases with hundreds of assets.
        var latest: Release? = null
        for (page in 1..200) {
            val batch = json.decodeFromString(ListSerializer(Release.serializer()),
                fetch("https://api.github.com/repos/$repo/releases?per_page=10&page=$page",
                    16 * 1024 * 1024, API_ACCEPT).decodeToString())
            for (release in batch) {
                val published = release.publishedAt ?: continue
                if (release.draft || release.prerelease ||
                    (release.tag != LEGACY_TAG && !VERSION_TAG.matches(release.tag))) continue
                val current = latest
                if (current == null || published > current.publishedAt.orEmpty() ||
                    (published == current.publishedAt && release.tag > current.tag)) latest = release
            }
            if (batch.size < 10) return latest ?: throw IOException("No published shader packs")
        }
        throw IOException("Shader release history exceeds limit")
    }

    /**
     * The REST release list answers HTTP 415 to an octet-stream-only Accept header;
     * release asset downloads (github.com/.../releases/download) keep the binary type.
     */
    private suspend fun fetch(url: String, maxBytes: Int, accept: String = ASSET_ACCEPT): ByteArray {
        val request = Request.Builder().url(url).header("Accept", accept).build()
        return awaitCoreHttpResponse(http.newCall(request)) { response, checkActive ->
            if (!response.isSuccessful) throw IOException("Shader download HTTP " + response.code)
            val body = response.body
            if (body.contentLength() > maxBytes) throw IOException("Shader download exceeds size limit")
            val out = ByteArrayOutputStream()
            body.byteStream().use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    checkActive()
                    val count = stream.read(buffer)
                    checkActive()
                    if (count < 0) break
                    if (out.size() + count > maxBytes) throw IOException("Shader download exceeds size limit")
                    if (count > 0) out.write(buffer, 0, count)
                }
            }
            out.toByteArray()
        }
    }

    private companion object {
        const val ARCHIVE_NAME = "shader-pack.zip"
        const val API_ACCEPT = "application/vnd.github+json"
        const val ASSET_ACCEPT = "application/octet-stream"
        const val PACK_FORMAT = 4
        const val PACK_ID = "ambient-extras"
        val VERSION_TAG = Regex("shader-packs-[0-9]{8}-[0-9]+-[0-9]+")
        const val LEGACY_TAG = "shader-packs-37f9468720bc0a7146afea5be86c94142e78839e"
    }

    @Serializable
    private data class Asset(val name: String, @SerialName("browser_download_url") val url: String, val size: Long)
    @Serializable
    private data class Release(
        @SerialName("tag_name") val tag: String,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        @SerialName("published_at") val publishedAt: String? = null,
        val assets: List<Asset> = emptyList(),
    )
}
