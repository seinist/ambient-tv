package com.ambient.tv.youtube

import com.ambient.tv.diagnostics.DiagnosticLog
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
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

/** A refreshed live source must bypass the initial manifest lookup, even for an identical URL. */
internal fun shouldResolveYouTubeLiveVariant(
    initialUri: String?, currentUri: String, initialGeneration: Int, currentGeneration: Int,
): Boolean = initialUri != null && initialUri == currentUri && initialGeneration == currentGeneration

private data class LivePlaylistSelection(val variant: String?, val window: String? = null)

/** Consume and close the bounded response on the HTTP worker; cancel the call, not just its waiter. */
private suspend fun awaitLivePlaylist(
    call: Call, maxHeight: Int, summarizeWindow: Boolean, maxBytes: Int = 512_000,
): LivePlaylistSelection? = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { call.cancel() }
    if (!continuation.isActive) return@suspendCancellableCoroutine
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWith(Result.failure(e))
        }

        override fun onResponse(call: Call, response: Response) {
            val result = try {
                val selection = response.use {
                    if (!continuation.isActive) throw CancellationException()
                    // Do not select a variant from a syntactically valid but partial manifest.
                    if (it.code != 200 || it.header("Content-Range") != null) return@use null
                    val playlist = boundedYouTubePlaylist(it, maxBytes) ?: return@use null
                    if (!continuation.isActive) throw CancellationException()
                    val variant = selectYouTubeLiveHlsVariant(playlist, it.request.url, maxHeight)
                    LivePlaylistSelection(variant,
                        if (summarizeWindow && variant == null) describeYouTubeLiveWindow(playlist) else null)
                }
                Result.success(selection)
            } catch (e: Exception) {
                Result.failure(e)
            }
            continuation.resumeWith(result)
        }
    })
}

/** Best effort: any failure, timeout or unexpected playlist keeps the original [masterUrl]. */
internal suspend fun resolveYouTubeLiveMpvUrl(
    masterUrl: String, headers: Map<String, String>, maxHeight: Int,
    client: OkHttpClient = liveManifestClient,
): String {
    val base = masterUrl.toHttpUrlOrNull() ?: return masterUrl
    return try {
        val result = withTimeoutOrNull(5_000L) {
            val request = Request.Builder().url(base).apply {
                headers.forEach { (name, value) -> if (name.isNotBlank() && value.isNotBlank()) header(name, value) }
            }.build()
            awaitLivePlaylist(client.newCall(request), maxHeight, DiagnosticLog.verbose)
        }
        // Reuse a media playlist already fetched; no second request on the startup path.
        result?.window?.let { DiagnosticLog.info("playback", "YouTube live window $it") }
        result?.variant ?: masterUrl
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
        .mapNotNull { it.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()?.takeIf { n -> n.isFinite() && n >= 0.0 } }
    if (durations.isEmpty()) return null
    fun tag(name: String) = lines.firstOrNull { it.startsWith("$name:") }?.substringAfter(':')?.trim()
    fun numericTag(name: String) = tag(name)?.toLongOrNull()?.takeIf { it >= 0L }
    val type = tag("#EXT-X-PLAYLIST-TYPE")?.takeIf { it == "EVENT" || it == "VOD" } ?: "none"
    return "segments=${durations.size} window_s=${durations.sum().toLong()} target_s=${numericTag("#EXT-X-TARGETDURATION") ?: "?"}" +
        " first_sequence=${numericTag("#EXT-X-MEDIA-SEQUENCE") ?: "?"} type=$type" +
        " ended=${lines.any { it == "#EXT-X-ENDLIST" }} dated=${lines.any { it.startsWith("#EXT-X-PROGRAM-DATE-TIME:") }}"
}

/**
 * Optional post-start DVR diagnostics. The caller waits for playback readiness; recheck verbose
 * mode here so normal playback never downloads a playlist for logging. A retired renderer's
 * coroutine cancels the HTTP call, and only bounded, numeric/enum summaries reach the log.
 */
internal suspend fun logYouTubeLiveWindow(mediaPlaylistUrl: String, headers: Map<String, String>) {
    if (!DiagnosticLog.verbose) return
    val url = mediaPlaylistUrl.toHttpUrlOrNull() ?: return
    val summary = try {
        withTimeoutOrNull(5_000L) {
            val request = Request.Builder().url(url).apply {
                headers.forEach { (name, value) -> if (name.isNotBlank() && value.isNotBlank()) header(name, value) }
            }.build()
            awaitLivePlaylist(liveManifestClient.newCall(request), maxHeight = 0,
                summarizeWindow = true, maxBytes = 4_000_000)?.window
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    if (DiagnosticLog.verbose && summary != null) DiagnosticLog.info("playback", "YouTube live window $summary")
}
