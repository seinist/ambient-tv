package com.ambient.tv.games

import com.ambient.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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

    private fun candidate(): Candidate {
        if (!available) throw IOException("Signed shader pack channel unavailable")
        val repo = BuildConfig.CORES_REPO
        val release = json.decodeFromString(Release.serializer(),
            fetch("https://api.github.com/repos/" + repo + "/releases/tags/" + RELEASE_TAG, 2 * 1024 * 1024)
                .decodeToString())
        if (release.draft || release.prerelease || release.tag != RELEASE_TAG)
            throw IOException("No published shader packs")
        val names = listOf("shader-pack.zip", "shader-pack-v2.zip", "shader-pack-v3.zip", "shader-pack-v4.zip")
        val name = names.lastOrNull { candidate -> release.assets.any { it.name == candidate } }
            ?: throw IOException("Signed shader pack archive missing")
        val version = names.indexOf(name) + 1
        val max = if (version == 4) GameShaderPackArchive.MAX_ADVANCED_ARCHIVE_BYTES
            else GameShaderPackArchive.MAX_ARCHIVE_BYTES
        val prefix = "https://github.com/" + repo + "/releases/download/" + RELEASE_TAG + "/"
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
        val hasMetadata = release.assets.any { it.name == manifestName || it.name == signatureName }
        val revision = if (hasMetadata) {
            store.remoteRevision(fetch(asset(manifestName).url, 262144),
                fetch(asset(signatureName).url, 512)).also {
                if (it.id != PACK_ID || it.version != version)
                    throw IOException("Unexpected shader pack metadata")
            }
        } else {
            // The original V1 release predates detached metadata. It remains
            // installable explicitly, but cannot claim to be up to date.
            if (version != 1) throw IOException("Signed shader update metadata missing")
            null
        }
        return Candidate(ReleaseInfo(version, archive.size, revision), archive.url, max)
    }

    private fun fetch(url: String, maxBytes: Int): ByteArray {
        val request = Request.Builder().url(url).header("Accept", "application/octet-stream").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Shader download HTTP " + response.code)
            val body = response.body
            if (body.contentLength() > maxBytes) throw IOException("Shader download exceeds size limit")
            val out = ByteArrayOutputStream()
            body.byteStream().use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (out.size() + count > maxBytes) throw IOException("Shader download exceeds size limit")
                    if (count > 0) out.write(buffer, 0, count)
                }
            }
            return out.toByteArray()
        }
    }

    private companion object {
        const val PACK_ID = "ambient-extras"
        const val RELEASE_TAG = "shader-packs-37f9468720bc0a7146afea5be86c94142e78839e"
    }

    @Serializable
    private data class Asset(val name: String, @SerialName("browser_download_url") val url: String, val size: Long)
    @Serializable
    private data class Release(
        @SerialName("tag_name") val tag: String,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<Asset> = emptyList(),
    )
}
