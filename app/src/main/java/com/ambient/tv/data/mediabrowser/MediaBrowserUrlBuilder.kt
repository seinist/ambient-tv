package com.ambient.tv.data.mediabrowser

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.network.NetworkEndpoint
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * The URLs both Emby-family servers share. A server says where it lives and how its token is
 * named; everything else, including the order of the query parameters, is the same for both.
 */
abstract class MediaBrowserUrlBuilder(
    private val preferences: AppPreferences,
    private val performanceProfileResolver: com.ambient.tv.ui.performance.PerformanceProfileResolver,
    val backend: MediaBrowserBackend,
    /** Query names the server accepts for the access token; this app writes the first. */
    private val tokenParameters: List<String>,
    private val hlsPlaylist: String,
) {
    protected abstract val host: String
    protected abstract val useHttps: Boolean
    protected abstract val port: Int
    protected abstract val basePath: String
    protected abstract val userId: String?
    protected abstract val token: String?
    private val tokenParameter: String get() = tokenParameters.first()

    fun imageUrl(
        itemId: String,
        type: String,
        index: Int? = null,
        tag: String? = null,
        maxWidth: Int? = null,
        format: String? = null,
    ): String? {
        if (host.isBlank()) return null
        val path = buildString {
            append("Items/").append(backend.raw(itemId)).append("/Images/").append(type)
            if (index != null) append('/').append(index)
        }
        val highQuality = performanceProfileResolver.effectiveHighQualityAssets()
        val requestedWidth = maxWidth ?: when {
            type.equals("Backdrop", true) -> if (highQuality) BACKDROP_HIGH_MAX_WIDTH else BACKDROP_MAX_WIDTH
            type.equals("Logo", true) -> if (highQuality) LOGO_HIGH_MAX_WIDTH else LOGO_MAX_WIDTH
            else -> if (highQuality) PRIMARY_HIGH_MAX_WIDTH else PRIMARY_MAX_WIDTH
        }
        val imageFormat = format ?: if (type.equals("Logo", true)) "png" else null
        return url(
            path,
            mapOf(
                "tag" to tag,
                "maxWidth" to requestedWidth.toString(),
                "quality" to if (highQuality) "95" else "85",
                "format" to imageFormat,
                // Coil uses MediaImageAuthInterceptor (header auth). Query token remains a
                // fallback for any non-Coil image fetch and older cached URL shapes (N-04 partial).
                tokenParameter to token,
            ),
        )
    }

    fun logoUrl(itemId: String, tag: String?): String? {
        if (tag.isNullOrBlank()) return null
        return imageUrl(itemId, "Logo", tag = tag, format = "png")
    }

    fun trickplayUrl(itemId: String, sourceId: String, width: Int): String = url(
        "Videos/${backend.raw(itemId)}/Trickplay/$width/__INDEX__.jpg",
        mapOf("mediaSourceId" to sourceId, tokenParameter to token),
    )

    fun personImageUrl(personId: String?, tag: String?): String? = personId?.let {
        imageUrl(
            it,
            "Primary",
            tag = tag,
            maxWidth = if (performanceProfileResolver.effectiveHighQualityAssets()) PERSON_HIGH_MAX_WIDTH else PERSON_MAX_WIDTH,
        )
    }

    fun directStreamUrl(itemId: String, mediaSource: MediaBrowserMediaSource): String? {
        val container = mediaSource.container?.lowercase()?.takeIf { it.matches(Regex("[a-z0-9]+")) } ?: "mkv"
        return url(
            "Videos/${backend.raw(itemId)}/stream.$container",
            mapOf(
                "static" to "true",
                "mediaSourceId" to mediaSource.id.takeIf { it.isNotBlank() },
                tokenParameter to token,
            ),
        )
    }

    /** Original audio file of a theme song item, unaltered by the server. */
    fun themeSongUrl(itemId: String): String = url(
        "Audio/${backend.raw(itemId)}/stream",
        mapOf("static" to "true", tokenParameter to token),
    )

    fun externalSubtitleUrl(itemId: String, mediaSourceId: String, index: Int): String = url(
        "Videos/${backend.raw(itemId)}/$mediaSourceId/Subtitles/$index/Stream.vtt",
        mapOf(tokenParameter to token),
    )

    fun absolute(path: String?): String? {
        if (path.isNullOrBlank()) return null
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        val scheme = if (useHttps) "https" else "http"
        val host = NetworkEndpoint.authorityHost(this.host)
        val base = "$scheme://$host:${port}${basePath}/".toHttpUrl()
        val relative = if (basePath.isNotBlank() && path.startsWith(basePath + "/")) {
            path.removePrefix(basePath).removePrefix("/")
        } else path.removePrefix("/")
        val resolved = base.resolve(relative) ?: return null
        if (tokenParameters.any { resolved.queryParameter(it) != null } || token.isNullOrBlank()) return resolved.toString()
        return resolved.newBuilder().addQueryParameter(tokenParameter, token).build().toString()
    }

    fun compatibilityUrl(itemId: String, mediaSourceId: String?, startPositionMs: Long, video: Boolean, audioStreamIndex: Int? = null, subtitleStreamIndex: Int = -1, audioCodec: String = "aac", playSessionId: String? = null, audioChannels: Int = if (audioCodec == "aac") 2 else 6): String = url(
        "Videos/${backend.raw(itemId)}/$hlsPlaylist",
        buildMap {
            put("UserId", userId)
            put("MediaSourceId", mediaSourceId)
            put("StartTimeTicks", (startPositionMs.coerceAtLeast(0) * 10_000L).toString())
            put("AudioStreamIndex", audioStreamIndex?.toString())
            put("SubtitleStreamIndex", subtitleStreamIndex.toString())
            put("VideoCodec", if (video) "h264" else "copy")
            putAll(com.ambient.tv.data.remote.serverAudioConversionQuery(audioCodec, video, audioStreamIndex, playSessionId, audioChannels))
            put("DeviceId", preferences.clientIdentifier)
            put("SegmentContainer", "ts")
            put("Protocol", "hls")
            put(tokenParameter, token)
        },
    )

    private fun url(path: String, query: Map<String, String?> = emptyMap()): String {
        val scheme = if (useHttps) "https" else "http"
        val host = NetworkEndpoint.authorityHost(this.host)
        val builder = "$scheme://$host:${port}${basePath}/".toHttpUrl().newBuilder()
        path.split('/').filter(String::isNotBlank).forEach(builder::addPathSegment)
        query.forEach { (key, value) -> if (!value.isNullOrBlank()) builder.addQueryParameter(key, value) }
        return builder.build().toString()
    }

    private companion object {
        const val PRIMARY_MAX_WIDTH = 600
        const val PRIMARY_HIGH_MAX_WIDTH = 1600
        const val BACKDROP_MAX_WIDTH = 1280
        const val BACKDROP_HIGH_MAX_WIDTH = 3840
        const val PERSON_MAX_WIDTH = 240
        const val PERSON_HIGH_MAX_WIDTH = 640
        const val LOGO_MAX_WIDTH = 800
        const val LOGO_HIGH_MAX_WIDTH = 1600
    }
}
