package com.ambient.tv.data.l10n

import android.content.Context
import com.ambient.tv.BuildConfig
import com.ambient.tv.games.awaitCoreHttpResponse
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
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

/**
 * Downloads language packs from the GitHub release "lang-packs-<catalog>" that the release
 * workflow publishes for each app release (.github/workflows/lang-packs.yml). The catalog is the
 * hash of this APK's English texts, so the direct URL names packs built from exactly these texts.
 */
@Singleton
class LanguagePackChannel @Inject constructor(@ApplicationContext private val context: Context) {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    val available: Boolean get() = REPO.matches(BuildConfig.CORES_REPO)

    class NotPublished(message: String) : IOException(message)

    /**
     * Installs the pack for [tag]: the one for this app version, or, when none is published for
     * it (local build with changed texts), the newest published one; changed texts stay English.
     */
    suspend fun install(tag: String): LanguagePackStore.InstallResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!LanguagePackStore.isPackLanguage(tag)) throw IOException("No language pack for $tag")
            val archive = try {
                exact(tag)
            } catch (_: NotPublished) {
                newest(tag) ?: throw NotPublished("No language pack published for $tag")
            }
            LanguagePackStore.install(context, archive, LanguagePackStore.ORIGIN_GITHUB, tag)
        }
    }

    /**
     * After an app update: replaces [tag]'s pack by the one built for this app's texts. Only an
     * exact match counts as newer, so a pack installed from a file is never replaced by an older
     * or unrelated release. False when nothing was published for this version.
     */
    suspend fun updateToCurrent(tag: String): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            val installed = LanguagePackStore.installed(context, tag) ?: return@withContext false
            if (installed.current) return@withContext false
            val archive = try { exact(tag) } catch (_: NotPublished) { return@withContext false }
            LanguagePackStore.install(context, archive, LanguagePackStore.ORIGIN_GITHUB, tag).current
        }
    }

    private suspend fun exact(tag: String): ByteArray {
        if (!available) throw IOException("Language pack downloads unavailable")
        val catalog = LanguagePackStore.indexCatalog(context)
        return fetch(downloadUrl(BuildConfig.CORES_REPO, releaseTag(catalog), tag), LanguagePackArchive.MAX_ARCHIVE_BYTES)
    }

    private suspend fun newest(tag: String): ByteArray? {
        val name = LanguagePackArchive.archiveName(tag)
        // Core, shader, APK and language releases share the repository; small pages keep the
        // metadata of core releases with hundreds of assets bounded. Newest first.
        for (page in 1..MAX_PAGES) {
            val batch = json.decodeFromString(ListSerializer(Release.serializer()),
                fetch("https://api.github.com/repos/${BuildConfig.CORES_REPO}/releases?per_page=$PAGE_SIZE&page=$page",
                    16 * 1024 * 1024, API_ACCEPT).decodeToString())
            val release = batch.filter { !it.draft && RELEASE_TAG.matches(it.tag) && it.publishedAt != null }
                .sortedByDescending { it.publishedAt }
                .firstOrNull { release -> release.assets.any { it.name == name } }
            if (release != null) {
                val url = downloadUrl(BuildConfig.CORES_REPO, release.tag, tag)
                if (release.assets.none { it.url == url }) throw IOException("Unexpected language pack origin")
                return fetch(url, LanguagePackArchive.MAX_ARCHIVE_BYTES)
            }
            if (batch.size < PAGE_SIZE) return null
        }
        return null
    }

    private suspend fun fetch(url: String, maxBytes: Int, accept: String = ASSET_ACCEPT): ByteArray {
        val request = Request.Builder().url(url).header("Accept", accept).build()
        return awaitCoreHttpResponse(http.newCall(request)) { response, checkActive ->
            if (response.code == 404) throw NotPublished("Not published: $url")
            if (!response.isSuccessful) throw IOException("Language pack download HTTP " + response.code)
            val body = response.body
            if (body.contentLength() > maxBytes) throw IOException("Language pack download exceeds size limit")
            val out = ByteArrayOutputStream()
            body.byteStream().use { stream ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    checkActive()
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (out.size() + count > maxBytes) throw IOException("Language pack download exceeds size limit")
                    out.write(buffer, 0, count)
                }
            }
            out.toByteArray()
        }
    }

    companion object {
        private val REPO = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
        private val RELEASE_TAG = Regex("lang-packs-[0-9a-f]{12}")
        private const val API_ACCEPT = "application/vnd.github+json"
        private const val ASSET_ACCEPT = "application/octet-stream"
        private const val PAGE_SIZE = 20
        private const val MAX_PAGES = 25

        fun releaseTag(catalog: String) = "lang-packs-$catalog"

        fun downloadUrl(repo: String, release: String, tag: String) =
            "https://github.com/$repo/releases/download/$release/${LanguagePackArchive.archiveName(tag)}"
    }

    @Serializable
    private data class Asset(val name: String, @SerialName("browser_download_url") val url: String)

    @Serializable
    private data class Release(
        @SerialName("tag_name") val tag: String,
        val draft: Boolean = false,
        @SerialName("published_at") val publishedAt: String? = null,
        val assets: List<Asset> = emptyList(),
    )
}
