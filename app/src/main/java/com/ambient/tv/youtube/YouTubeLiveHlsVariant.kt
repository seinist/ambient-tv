package com.ambient.tv.youtube

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * YouTube live in MPV: FFmpeg's HLS demuxer opens the first segment of *every* variant of a
 * master playlist before playback starts (mpv only picks one afterwards via hls-bitrate). For
 * YouTube's 6–8 muxed live variants that is several sequential segment downloads of black
 * picture. Handing MPV the single media playlist it would have chosen anyway skips them.
 *
 * Returns the variant URL, or null when [master] is not a plain muxed master playlist (media
 * playlist, separate audio renditions, a single variant) — the caller then keeps the master.
 */
internal fun selectYouTubeLiveHlsVariant(master: String, base: HttpUrl, maxHeight: Int): String? {
    val lines = master.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (lines.firstOrNull() != "#EXTM3U") return null
    // A media playlist already is a single variant; separate audio would be lost with one variant.
    if (lines.any { it.startsWith("#EXTINF") || it.startsWith("#EXT-X-TARGETDURATION") }) return null
    if (lines.any { it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO") && it.contains("URI=") }) return null
    data class Variant(val url: String, val bandwidth: Long, val height: Int?)
    val variants = mutableListOf<Variant>()
    lines.forEachIndexed { index, line ->
        if (!line.startsWith("#EXT-X-STREAM-INF:")) return@forEachIndexed
        val uri = lines.getOrNull(index + 1)?.takeUnless { it.startsWith("#") } ?: return@forEachIndexed
        val attributes = line.substringAfter(':')
        val bandwidth = Regex("""(?:^|,)BANDWIDTH=(\d+)""").find(attributes)?.groupValues?.get(1)?.toLongOrNull()
            ?: return@forEachIndexed
        val height = Regex("""(?:^|,)RESOLUTION=\d+x(\d+)""").find(attributes)?.groupValues?.get(1)?.toIntOrNull()
        val resolved = base.resolve(uri)?.toString() ?: return@forEachIndexed
        variants += Variant(resolved, bandwidth, height)
    }
    if (variants.size < 2) return null
    // Same choice as mpv's default hls-bitrate=max, within the SmartTube quality cap if one is set.
    val allowed = if (maxHeight > 0) variants.filter { (it.height ?: 0) in 1..maxHeight } else variants
    val pool = allowed.ifEmpty { listOf(variants.minBy { it.height ?: Int.MAX_VALUE }) }
    return pool.maxBy { it.bandwidth }.url
}

/** Bound bytes before allocating a full playlist string, including chunked responses. */
internal fun boundedYouTubePlaylist(response: okhttp3.Response, maxBytes: Int): String? {
    require(maxBytes > 0)
    val length = response.body.contentLength()
    if (length > maxBytes.toLong()) return null
    val peek = response.peekBody(maxBytes.toLong() + 1L)
    return peek.use { if (it.contentLength() > maxBytes.toLong()) null else it.string() }
}

private val liveManifestClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()
}

/** Best effort: any failure, timeout or unexpected playlist keeps the original [masterUrl]. */
internal suspend fun resolveYouTubeLiveMpvUrl(masterUrl: String, headers: Map<String, String>, maxHeight: Int): String {
    val base = masterUrl.toHttpUrlOrNull() ?: return masterUrl
    return try {
        withTimeoutOrNull(5_000L) {
            withContext(Dispatchers.IO) {
                val request = Request.Builder().url(base).apply {
                    headers.forEach { (name, value) -> if (name.isNotBlank() && value.isNotBlank()) header(name, value) }
                }.build()
                liveManifestClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val body = boundedYouTubePlaylist(response, 512_000) ?: return@use null
                    selectYouTubeLiveHlsVariant(body, response.request.url, maxHeight)
                }
            }
        } ?: masterUrl
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        masterUrl
    }
}

/**
 * Diagnostics only: what a live media playlist offers behind the live edge (how far a rewind
 * could reach). Null when [playlist] is not a media playlist.
 */
internal fun describeYouTubeLiveWindow(playlist: String): String? {
    val lines = playlist.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (lines.firstOrNull() != "#EXTM3U") return null
    val durations = lines.filter { it.startsWith("#EXTINF:") }
        .mapNotNull { it.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() }
    if (durations.isEmpty()) return null
    fun tag(name: String) = lines.firstOrNull { it.startsWith("$name:") }?.substringAfter(':')?.trim()
    return "segments=${durations.size} window_s=${durations.sum().toLong()} target_s=${tag("#EXT-X-TARGETDURATION") ?: "?"}" +
        " first_sequence=${tag("#EXT-X-MEDIA-SEQUENCE") ?: "?"} type=${tag("#EXT-X-PLAYLIST-TYPE") ?: "none"}" +
        " ended=${lines.any { it == "#EXT-X-ENDLIST" }} dated=${lines.any { it.startsWith("#EXT-X-PROGRAM-DATE-TIME:") }}"
}

/** Diagnostics only, best effort and off the playback path: one line about the live window. */
internal suspend fun logYouTubeLiveWindow(mediaPlaylistUrl: String, headers: Map<String, String>) {
    if (!com.ambient.tv.diagnostics.DiagnosticLog.verbose) return
    val url = mediaPlaylistUrl.toHttpUrlOrNull() ?: return
    val summary = try {
        withTimeoutOrNull(5_000L) {
            withContext(Dispatchers.IO) {
                val request = Request.Builder().url(url).apply {
                    headers.forEach { (name, value) -> if (name.isNotBlank() && value.isNotBlank()) header(name, value) }
                }.build()
                liveManifestClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use "http=${response.code}"
                    val body = boundedYouTubePlaylist(response, 4_000_000) ?: return@use "too large"
                    describeYouTubeLiveWindow(body) ?: "not a media playlist"
                }
            }
        } ?: "timeout"
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        "failed ${error.javaClass.simpleName}"
    }
    // The URL itself carries access tokens; only its playlist kind is of interest.
    val kind = Regex("/playlist_type/([A-Za-z]+)").find(url.encodedPath)?.groupValues?.get(1) ?: "?"
    com.ambient.tv.diagnostics.DiagnosticLog.info("playback", "YouTube live window $summary url_type=$kind")
}
