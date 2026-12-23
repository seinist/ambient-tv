package com.ambient.tv.youtube

import java.util.Locale

/**
 * Whether the device plays [family] ("avc", "vp9", "av1") at width×height and fps in hardware;
 * [hdr] ("hdr10", "hlg") additionally needs the 10-bit HDR decoder profile and a matching display.
 */
typealias YouTubeDecodeCheck = (family: String, width: Int, height: Int, fps: Int, hdr: String?) -> Boolean

/** Any SDR stream, no HDR: the default when nothing about the device is known. */
val youtubeDecodeAnything: YouTubeDecodeCheck = { _, _, _, _, hdr -> hdr == null }

const val YOUTUBE_STREAM_AUTO = "auto"

/**
 * A selectable video quality: one resolution/frame rate/codec combination. [hardware] false: no
 * hardware decoder reports this size and frame rate; VLC/MPV may still decode it in software.
 */
data class YouTubeVideoOption(val key: String, val height: Int, val fps: Int, val family: String, val hdr: String? = null, val hardware: Boolean = true, val frameRate: Double = fps.toDouble()) {
    val label: String get() = "${height}p" + (youtubeFpsLabel(frameRate)?.let { " · $it" } ?: "") + " · ${youtubeFamilyLabel(family)}" +
        when (hdr) { "hdr10" -> " · HDR10"; "hlg" -> " · HLG"; else -> "" } + if (hardware) "" else " · SW"
}

/** Canonical display/key form, without inventing a cadence for missing metadata. */
fun youtubeFpsValue(rate: Double): String? =
    rate.takeIf { it.isFinite() && it > 0.0 }?.let {
        String.format(Locale.ROOT, "%.3f", it).trimEnd('0').trimEnd('.')
    }

fun youtubeFpsLabel(rate: Double): String? = youtubeFpsValue(rate)?.let { "$it FPS" }

/**
 * SmartTube's video format presets: the target resolution, frame rate and codec. Automatic
 * selection takes the best stream within the target and prefers its codec.
 */
data class YouTubeVideoPreset(
    val height: Int, val fps: Int, val family: String,
    val frameRate: Double = fps.toDouble(),
    val preferFps: Boolean = false,
    val dynamicRange: String = "auto",
) {
    val key: String get() {
        val base = "$height:${youtubeFpsValue(frameRate) ?: "0"}:$family"
        return if (!preferFps && dynamicRange == "auto") base else "$base:${if (preferFps) "fps" else "resolution"}:$dynamicRange"
    }
    val label: String get() = "${height}p · ${youtubeFpsLabel(frameRate).orEmpty()} · ${youtubeFamilyLabel(family)}"
}

const val YOUTUBE_PRESET_AUTO = "auto"

val YOUTUBE_VIDEO_PRESETS = listOf(
    YouTubeVideoPreset(720, 30, "avc"),
    YouTubeVideoPreset(1080, 30, "avc"),
    YouTubeVideoPreset(1080, 60, "avc"),
    YouTubeVideoPreset(1080, 60, "vp9"),
    YouTubeVideoPreset(1440, 60, "vp9"),
    YouTubeVideoPreset(2160, 60, "vp9"),
    YouTubeVideoPreset(2160, 60, "av1"),
    YouTubeVideoPreset(4320, 60, "av1"),
)

val YOUTUBE_QUALITY_HEIGHTS = listOf(0, 144, 240, 360, 480, 720, 1080, 1440, 2160, 4320)
val YOUTUBE_QUALITY_RATES = listOf(0.0, 23.976, 24.0, 25.0, 29.97, 30.0, 48.0, 50.0, 59.94, 60.0)
val YOUTUBE_QUALITY_FAMILIES = listOf("auto", "avc", "vp9", "av1")
val YOUTUBE_QUALITY_RANGES = listOf("auto", "hdr", "sdr")

fun youtubeVideoPreset(key: String?): YouTubeVideoPreset? {
    val parts = key?.split(':') ?: return null
    if (parts.size != 3 && parts.size != 5) return null
    val height = parts[0].toIntOrNull()?.takeIf { it in YOUTUBE_QUALITY_HEIGHTS } ?: return null
    val rate = parts[1].toDoubleOrNull()?.takeIf { it in YOUTUBE_QUALITY_RATES } ?: return null
    val family = parts[2].takeIf { it in YOUTUBE_QUALITY_FAMILIES } ?: return null
    val priority = parts.getOrNull(3) ?: "resolution"
    if (priority !in setOf("resolution", "fps")) return null
    val range = (parts.getOrNull(4) ?: "auto").takeIf { it in YOUTUBE_QUALITY_RANGES } ?: return null
    return YouTubeVideoPreset(height, kotlin.math.ceil(rate).toInt(), family, rate, priority == "fps", range)
}

fun youtubeDesiredQuality(key: String?): YouTubeVideoPreset =
    youtubeVideoPreset(key) ?: YouTubeVideoPreset(0, 0, "auto")

fun YouTubeVideoPreset.preferenceKey(): String =
    if (height == 0 && frameRate == 0.0 && family == "auto" && !preferFps && dynamicRange == "auto") YOUTUBE_PRESET_AUTO else key

fun YouTubeVideoPreset.withRate(rate: Double): YouTubeVideoPreset =
    copy(fps = kotlin.math.ceil(rate).toInt(), frameRate = rate)

/** SmartTube's per-device default (PlayerData.getDefaultVideoFormat): VP9 where the hardware has it. */
fun youtubeDefaultVideoPreset(decode: YouTubeDecodeCheck): YouTubeVideoPreset = when {
    decode("vp9", 3840, 2160, 0, null) -> YouTubeVideoPreset(2160, 60, "vp9")
    decode("vp9", 1920, 1080, 0, null) -> YouTubeVideoPreset(1080, 60, "vp9")
    else -> YouTubeVideoPreset(720, 30, "avc")
}

/**
 * The target for automatic selection: a chosen preset as is, "automatic" SmartTube's device
 * default; both limited by [maxHeight] (the user's cap or the display, 0 = none).
 */
fun youtubeVideoTarget(presetKey: String?, maxHeight: Int, decode: YouTubeDecodeCheck, maxFps: Int = 0): YouTubeVideoPreset {
    val defaults = youtubeDefaultVideoPreset(decode)
    val desired = youtubeVideoPreset(presetKey) ?: defaults
    val requestedHeight = desired.height.takeIf { it > 0 } ?: defaults.height
    val requestedRate = desired.frameRate.takeIf { it > 0 } ?: defaults.frameRate
    return desired.copy(
        height = if (maxHeight > 0) minOf(maxHeight, requestedHeight) else requestedHeight,
        family = desired.family.takeUnless { it == "auto" } ?: defaults.family,
    ).withRate(if (maxFps > 0) minOf(maxFps.toDouble(), requestedRate) else requestedRate)
}

/**
 * What the display can show for YouTube: the quality step of its resolution ([youtubeAutoMaxHeight],
 * short side) and the highest frame rate (60 only with a mode of at least 50 Hz at that size).
 */
data class YouTubeDisplayLimit(val height: Int, val maxFps: Int)

/**
 * The display limit under the display-mode policy: the automatic policies switch up to the largest
 * permitted mode ([whitelist], else all), a fixed mode key pins that mode, "system" keeps [current].
 * [canSwitchRate] false (adjustment off) leaves only the reference mode's own refresh rate.
 * Null when no mode is known.
 */
fun youtubeDisplayLimit(
    modes: List<com.ambient.tv.ui.player.SupportedDisplayMode>,
    current: com.ambient.tv.ui.player.SupportedDisplayMode?,
    preferredModeKey: String,
    whitelist: Set<String> = emptySet(),
    canSwitchRate: Boolean = true,
): YouTubeDisplayLimit? {
    val allowed = modes.filter { whitelist.isEmpty() || it.key in whitelist }.ifEmpty { modes }
    val automatic = preferredModeKey == com.ambient.tv.data.local.AppPreferences.DISPLAY_MODE_AUTO_CONTENT ||
        preferredModeKey == com.ambient.tv.data.local.AppPreferences.DISPLAY_MODE_AUTO_DISPLAY
    val reference = when {
        automatic -> allowed.maxWithOrNull(compareBy<com.ambient.tv.ui.player.SupportedDisplayMode>({ it.width.toLong() * it.height }, { it.refreshRate }))
        else -> modes.firstOrNull { it.key == preferredModeKey }
    } ?: current ?: return null
    val rates = if (canSwitchRate || automatic) {
        (allowed.filter { it.width == reference.width && it.height == reference.height } + reference)
    } else listOf(reference)
    val highestRefresh = rates.maxOf { it.refreshRate }
    // Preserve the established 30-fps floor for fixed 24-Hz playback; 50-Hz-only
    // displays must no longer select a 60-fps stream just because they are "high FPS".
    val maxFps = when {
        highestRefresh >= 59.9f -> 60
        highestRefresh >= 49.5f -> 50
        highestRefresh >= 47.9f -> 48
        else -> 30
    }
    return YouTubeDisplayLimit(youtubeAutoMaxHeight(minOf(reference.width, reference.height)), maxFps)
}

/**
 * Media3 has no short-side limit: a square box of the [maxQualityHeight]'s 16:9 width (+5 %)
 * keeps landscape, cinemascope and portrait streams of that quality step and drops larger ones.
 */
fun youtubeMedia3MaxVideoSize(maxQualityHeight: Int): Int = (maxQualityHeight * 16 / 9) * 105 / 100

/**
 * The square box alone lets square (and near-square) streams of a higher step through: 1440×1440
 * is a 1440p stream but fits the 2016 box of 1080p. Of the [sizes] (width to height) of the selected
 * video group, the indices whose quality step ([youtubeQualityHeight]) is within [maxQualityHeight]
 * (+5 %). An override is needed only when an over-cap stream also fits Media3's square size
 * box: normal over-cap landscape tracks are already excluded by setMaxVideoSize. Avoid pinning
 * Auto to its initially chosen track group when that is unnecessary.
 * Null when nothing needs excluding, or when nothing would remain (the box stays the limit).
 */
fun youtubeMedia3AllowedVideoTracks(sizes: List<Pair<Int, Int>>, maxQualityHeight: Int): List<Int>? {
    if (maxQualityHeight <= 0) return null
    val limit = maxQualityHeight * 105 / 100
    val box = youtubeMedia3MaxVideoSize(maxQualityHeight)
    // Only square or unusual aspect ratios can exceed the quality step while fitting the box.
    // Returning an override for ordinary 4K tracks would lock a 360p starting group and block
    // Media3 from choosing a better codec group at 1080p.
    if (sizes.none { (width, height) ->
            width > 0 && height > 0 && width <= box && height <= box &&
                youtubeQualityHeight(width, height) > limit
        }) return null
    val allowed = sizes.indices.filter { youtubeQualityHeight(sizes[it].first, sizes[it].second) <= limit }
    return allowed.takeIf { it.isNotEmpty() && it.size < sizes.size }
}

/** [YouTubeAdaptiveFormat.qualityHeight] for a bare size. */
fun youtubeQualityHeight(width: Int, height: Int): Int {
    if (width <= 0 || height <= 0) return height
    return maxOf(minOf(width, height), (maxOf(width, height) * 9 + 8) / 16)
}

/** A selectable audio language: the original or a dubbed/described track; [kind] is YouTube's `acont`. */
data class YouTubeAudioOption(
    val key: String,
    val language: String?,
    val original: Boolean,
    val kind: String? = null,
    /** Codec and bitrate of the stream this choice plays (see [youtubePickAudio]). */
    val codec: String? = null,
    val bitrate: Long = 0L,
)

/** Names for YouTube's track kinds in the panel ("Deutsch (synchronisiert)"). */
data class YouTubeAudioKindNames(val original: String, val dubbed: String, val autoDubbed: String, val descriptive: String)

private val YOUTUBE_HEIGHT_STEPS = listOf(720, 1080, 1440, 2160, 4320)

/**
 * "Automatic" quality for players without adaptive bitrate (VLC, MPV): the display's resolution,
 * read from its short side (a portrait phone is 1080 wide), with 5 % tolerance for odd panels
 * (1080×2340, 1440×3200). Never below 720p.
 */
fun youtubeAutoMaxHeight(displayShortSide: Int): Int =
    YOUTUBE_HEIGHT_STEPS.lastOrNull { it <= displayShortSide * 1.05 } ?: YOUTUBE_HEIGHT_STEPS.first()

internal fun youtubeVideoFamily(mime: String?): String? {
    val value = mime?.lowercase() ?: return null
    return when {
        "avc1" in value || value == "video/avc" -> "avc"
        "vp09" in value || "vp9" in value -> "vp9"
        "av01" in value -> "av1"
        else -> null
    }
}

private fun youtubeFamilyLabel(family: String) = when (family) {
    "avc" -> "H.264"
    "vp9" -> "VP9"
    "av1" -> "AV1"
    else -> family.uppercase(Locale.ROOT)
}

/**
 * HDR kind of a video format from its codec string: "hdr10" (PQ, transfer 16) or "hlg"
 * (transfer 18); null for SDR. VP9: `vp09.PP.LL.DD.CC.cp.tc…` (profile 2 is 10-bit),
 * AV1: `av01.P.LLT.DD.M.CCC.cp.tc…`. A 10-bit stream without transfer field counts as HDR10,
 * YouTube's usual HDR format.
 */
fun youtubeHdrKind(mime: String?): String? {
    val codec = mime?.lowercase()?.let { Regex("""(vp09|av01)(\.[0-9a-z]+)+""").find(it)?.value } ?: return null
    val parts = codec.split('.')
    val (bitDepth, transfer) = when (parts[0]) {
        "vp09" -> parts.getOrNull(3) to parts.getOrNull(6)
        else -> parts.getOrNull(3) to parts.getOrNull(7)
    }
    return when (transfer?.toIntOrNull()) {
        16 -> "hdr10"
        18 -> "hlg"
        null -> if (bitDepth?.toIntOrNull() == 10 || (parts[0] == "vp09" && parts.getOrNull(1) == "02")) "hdr10" else null
        else -> null
    }
}

/**
 * The quality step of a video stream as YouTube labels it (SmartTube's real height): the short
 * side, or the long side's 16:9 equivalent for wider pictures. A vertical 1080×1920 Short is
 * "1080p", a 2560×1072 cinemascope film "1440p".
 */
internal fun YouTubeAdaptiveFormat.qualityHeight(): Int = youtubeQualityHeight(width, height)

private fun YouTubeAdaptiveFormat.isVideo() = mimeType?.startsWith("video/", ignoreCase = true) == true
private fun YouTubeAdaptiveFormat.isAudio() = mimeType?.startsWith("audio/", ignoreCase = true) == true
private fun YouTubeAdaptiveFormat.usable() = !isOtf && url?.startsWith("http", ignoreCase = true) == true

private fun YouTubeAdaptiveFormat.decodable(decode: YouTubeDecodeCheck): Boolean =
    decode(youtubeVideoFamily(mimeType) ?: "", width.takeIf { it > 0 } ?: (height * 16 / 9), height, fps, youtubeHdrKind(mimeType))

private fun YouTubeAdaptiveFormat.knownVideo() = isVideo() && usable() && youtubeVideoFamily(mimeType) != null

/** Video formats this device can play: known codec, decodable in hardware at their size and frame rate. */
internal fun youtubePlayableVideos(formats: List<YouTubeAdaptiveFormat>, decode: YouTubeDecodeCheck): List<YouTubeAdaptiveFormat> =
    formats.filter { it.knownVideo() && it.decodable(decode) }

/**
 * Formats offered in the player panel: like SmartTube every SDR stream of a known codec, also
 * those no hardware decoder reports (VLC/MPV fall back to software); HDR only where [decode]
 * allows it, since an unconverted HDR picture on an SDR output is wrong.
 */
private fun youtubeListedVideos(formats: List<YouTubeAdaptiveFormat>, decode: YouTubeDecodeCheck): List<YouTubeAdaptiveFormat> =
    formats.filter { it.knownVideo() && (youtubeHdrKind(it.mimeType) == null || it.decodable(decode)) }

/** SmartTube's codec weights (MediaTrack): VP9 before H.264 before AV1. */
private fun codecWeight(family: String?) = when (family) { "vp9" -> 31; "avc" -> 28; "av1" -> 14; else -> 0 }

private fun videoKey(format: YouTubeAdaptiveFormat) =
    "v:${format.qualityHeight()}:${youtubeFpsValue(format.frameRate) ?: "0"}:${youtubeVideoFamily(format.mimeType)}:${youtubeHdrKind(format.mimeType) ?: "sdr"}"

/** The qualities offered in the player panel, best first. */
fun youtubeVideoOptions(formats: List<YouTubeAdaptiveFormat>, decode: YouTubeDecodeCheck, limit: YouTubeDisplayLimit? = null): List<YouTubeVideoOption> =
    youtubeListedVideos(formats, decode).filter { it.fits(limit) }
        .map { YouTubeVideoOption(videoKey(it), it.qualityHeight(), it.fps, youtubeVideoFamily(it.mimeType)!!, youtubeHdrKind(it.mimeType), it.decodable(decode), it.frameRate) }
        .groupBy { it.key }.map { (_, same) -> same.firstOrNull { it.hardware } ?: same.first() }
        .sortedWith(
            compareByDescending<YouTubeVideoOption> { it.height }.thenByDescending { it.frameRate }
                .thenBy { if (it.hdr != null) 0 else 1 }.thenByDescending { codecWeight(it.family) },
        )

// Preserve the 5% size tolerance, but compare real cadences with only rounding tolerance.
private fun sizeEquals(a: Int, b: Int) = kotlin.math.abs(a - b) < a / 100 * 5
private fun sizeLess(a: Int, b: Int) = !sizeEquals(a, b) && a < b
private fun effectiveFps(fps: Double) = if (!fps.isFinite() || fps <= 0) 30.0 else fps
private fun fpsLess(a: Double, b: Double) = b - a > 0.012

/** Within the target: not larger (5 %) and not faster (10 fps) than it. */
private fun YouTubeAdaptiveFormat.within(target: YouTubeVideoPreset) =
    !sizeLess(target.height, qualityHeight()) && !fpsLess(target.frameRate, effectiveFps(frameRate))

/** Within the display's [limit] (null = no limit). */
private fun YouTubeAdaptiveFormat.fits(limit: YouTubeDisplayLimit?) =
    limit == null || (!sizeLess(limit.height, qualityHeight()) && !fpsLess(limit.maxFps.toDouble(), effectiveFps(frameRate)))

/** HDR 3 points, frame rate 2, resolution 1; a tie within one codec goes to the higher bitrate. */
private fun compareVideo(a: YouTubeAdaptiveFormat, b: YouTubeAdaptiveFormat): Int {
    var score = 0
    val hdrA = youtubeHdrKind(a.mimeType) != null
    val hdrB = youtubeHdrKind(b.mimeType) != null
    if (hdrA != hdrB) score += if (hdrA) 3 else -3
    if (fpsLess(effectiveFps(b.frameRate), effectiveFps(a.frameRate))) score += 2 else if (fpsLess(effectiveFps(a.frameRate), effectiveFps(b.frameRate))) score -= 2
    if (sizeLess(b.qualityHeight(), a.qualityHeight())) score += 1 else if (sizeLess(a.qualityHeight(), b.qualityHeight())) score -= 1
    if (score == 0 && youtubeVideoFamily(a.mimeType) == youtubeVideoFamily(b.mimeType)) return a.bitrate.compareTo(b.bitrate)
    return score
}

/**
 * The video stream for [key]; [YOUTUBE_STREAM_AUTO] works like SmartTube's track selector: among
 * the hardware-decodable streams within [target], take the highest available quality step
 * first, then prefer the target codec within that step. This avoids selecting 360p VP9 instead
 * of a playable 1080p H.264 stream. Within that step prefer HDR and frame rate; nothing
 * within the target: the smallest playable stream.
 */
fun youtubePickVideo(
    formats: List<YouTubeAdaptiveFormat>, key: String, target: YouTubeVideoPreset, decode: YouTubeDecodeCheck,
    limit: YouTubeDisplayLimit? = null,
): YouTubeAdaptiveFormat? {
    // An explicit choice above the display's limit (a remembered 4K pick on a 1080p display) falls back to automatic.
    if (key != YOUTUBE_STREAM_AUTO) {
        youtubeListedVideos(formats, decode).filter { videoKey(it) == key && it.fits(limit) }
            .maxWithOrNull(compareBy<YouTubeAdaptiveFormat> { it.decodable(decode) }.thenBy { it.bitrate })?.let { return it }
    }
    val playable = youtubePlayableVideos(formats, decode)
    val within = playable.filter { it.within(target) && it.fits(limit) }
    if (within.isEmpty()) {
        // Keep the display constraint whenever possible; only exceed the requested
        // profile when there is no compatible representation.
        val displayCompatible = playable.filter { it.fits(limit) }.ifEmpty { playable }
        val rateCompatible = displayCompatible.filter { !fpsLess(target.frameRate, effectiveFps(it.frameRate)) }
        return rateCompatible.ifEmpty { displayCompatible }.minWithOrNull(
            compareBy<YouTubeAdaptiveFormat> { it.qualityHeight() }
                .thenBy { kotlin.math.abs(effectiveFps(it.frameRate) - target.frameRate) }
                .thenByDescending { codecWeight(youtubeVideoFamily(it.mimeType)) }
                .thenByDescending { it.bitrate }
        )
    }
    // Prefer the codec only among comparable quality steps; otherwise an available VP9 360p
    // would win against a smooth H.264 1080p stream and VLC/MPV cannot upgrade afterwards.
    val candidates = youtubePreferredCandidates(within, target)
    return candidates.reduce { best, next ->
        val compared = compareVideo(next, best)
        if (compared > 0 || (compared == 0 && codecWeight(youtubeVideoFamily(next.mimeType)) > codecWeight(youtubeVideoFamily(best.mimeType)))) next else best
    }
}

private fun youtubePreferredCandidates(formats: List<YouTubeAdaptiveFormat>, target: YouTubeVideoPreset): List<YouTubeAdaptiveFormat> {
    val byRate = if (target.preferFps) {
        val bestRate = formats.maxOf { effectiveFps(it.frameRate) }
        formats.filter { !fpsLess(effectiveFps(it.frameRate), bestRate) }
    } else formats
    val highestStep = byRate.maxOf { it.qualityHeight() }
    val bySize = byRate.filter { !sizeLess(it.qualityHeight(), highestStep) }
    val byRange = when (target.dynamicRange) {
        "sdr" -> bySize.filter { youtubeHdrKind(it.mimeType) == null }
        "hdr" -> bySize.filter { youtubeHdrKind(it.mimeType) != null }
        else -> bySize
    }.ifEmpty { bySize }
    val bestRate = byRange.maxOf { effectiveFps(it.frameRate) }
    val byCadence = byRange.filter { !fpsLess(effectiveFps(it.frameRate), bestRate) }
    return byCadence.filter { youtubeVideoFamily(it.mimeType) == target.family }.ifEmpty { byCadence }
}

/** A Media3 representation that has already passed the renderer's support check. */
internal data class YouTubeMedia3TrackCandidate(val group: Int, val index: Int, val format: YouTubeAdaptiveFormat)
internal data class YouTubeMedia3QualitySelection(val group: Int, val indices: List<Int>)

/**
 * Explicit desired profiles need a real track bound, not only Media3's integer FPS cap.
 * Pick a compatible group using the native selection policy, then preserve adaptive bitrate
 * among its allowed representations. No empty override: let Media3 recover if none fit.
 */
internal fun youtubeMedia3QualitySelection(
    tracks: List<YouTubeMedia3TrackCandidate>, target: YouTubeVideoPreset,
): YouTubeMedia3QualitySelection? {
    val allowed = tracks.filter { it.format.within(target) && youtubeVideoFamily(it.format.mimeType) != null }
    if (allowed.isEmpty()) return null
    val preferred = youtubePreferredCandidates(allowed.map { it.format }, target)
    val winner = preferred.reduce { best, next ->
        val comparison = compareVideo(next, best)
        if (comparison > 0 || (comparison == 0 && codecWeight(youtubeVideoFamily(next.mimeType)) > codecWeight(youtubeVideoFamily(best.mimeType)))) next else best
    }
    val group = allowed.first { it.format === winner }.group
    val rate = effectiveFps(winner.frameRate)
    val range = youtubeHdrKind(winner.mimeType)
    val indices = allowed.filter {
        it.group == group && (!target.preferFps || !fpsLess(effectiveFps(it.format.frameRate), rate)) &&
            (target.dynamicRange == "auto" || youtubeHdrKind(it.format.mimeType) == range)
    }.map { it.index }.distinct().sorted()
    return YouTubeMedia3QualitySelection(group, indices)
}

/**
 * The preferred Media3 DASH codec should have a stream at the highest playable quality step.
 * Media3 adapts within the chosen track group; preferring a codec that tops out at 360p can
 * strand Auto there when another codec offers 1080p. OTF formats are included because the
 * generated MPD handles them (unlike the fixed URLs for VLC/MPV).
 */
fun youtubeMedia3PreferredVideoFamily(
    formats: List<YouTubeAdaptiveFormat>, target: YouTubeVideoPreset, decode: YouTubeDecodeCheck,
): String? {
    val playable = formats.filter {
        it.isVideo() && it.url?.startsWith("http", ignoreCase = true) == true &&
            youtubeVideoFamily(it.mimeType) != null && it.decodable(decode) && it.within(target)
    }
    if (playable.isEmpty()) return null
    val candidates = youtubePreferredCandidates(playable, target)
    val best = candidates.reduce { current, next ->
        val score = compareVideo(next, current)
        if (score > 0 || (score == 0 && codecWeight(youtubeVideoFamily(next.mimeType)) > codecWeight(youtubeVideoFamily(current.mimeType)))) next else current
    }
    return youtubeVideoFamily(best.mimeType)
}

private val XTAG_LANG = Regex("""(?:^|[;&:])lang=([A-Za-z0-9-]+)""")
private val XTAG_ACONT = Regex("""(?:^|[;&:])acont=([A-Za-z-]+)""")
private val AUDIO_TRACK_NAME = Regex("""^\s*([A-Za-z]{2,3}(?:[-_\u2010][A-Za-z0-9]{2,8})*)\s*(?:\(([^)]+)\))?\s*$""")

/**
 * SmartTube names audio tracks `de‐DE (dubbed)` (a U+2010 hyphen, then YouTube's `acont`); the
 * MPD carries it as `lang`, so Media3 reports it (lower-cased) as the track language.
 * Returns the language tag and the kind; null for anything that is not such a name.
 */
fun youtubeParseAudioTrack(raw: String?): Pair<String, String?>? {
    val match = raw?.let(AUDIO_TRACK_NAME::matchEntire) ?: return null
    val tag = match.groupValues[1].replace('\u2010', '-').replace('_', '-')
    return tag to match.groupValues[2].trim().lowercase(Locale.ROOT).takeIf(String::isNotEmpty)
}

private fun YouTubeAdaptiveFormat.audioLanguage(): String? =
    youtubeParseAudioTrack(language)?.first ?: xtags?.let { XTAG_LANG.find(it)?.groupValues?.get(1) }
        ?: audioTrackId?.substringBefore('.')?.takeIf { it.isNotBlank() }

private fun YouTubeAdaptiveFormat.audioKind(): String? =
    xtags?.let { XTAG_ACONT.find(it)?.groupValues?.get(1)?.lowercase(Locale.ROOT) } ?: youtubeParseAudioTrack(language)?.second

/** The original track says so (xtags or track name); a stream without any track tags is the only (original) one. */
private fun YouTubeAdaptiveFormat.originalAudio(): Boolean =
    audioKind() == "original" || xtags?.contains("original", ignoreCase = true) == true ||
        (xtags.isNullOrBlank() && audioTrackId.isNullOrBlank() && audioKind() == null)

private fun audioKey(format: YouTubeAdaptiveFormat) = "a:" + (format.audioTrackId?.takeIf { it.isNotBlank() } ?: format.audioLanguage() ?: "default")

private fun usableAudio(formats: List<YouTubeAdaptiveFormat>) = formats.filter { it.isAudio() && it.usable() && !it.isDrc }

/** Audio languages offered in the panel, original first; a single track offers no choice. */
fun youtubeAudioOptions(formats: List<YouTubeAdaptiveFormat>): List<YouTubeAudioOption> =
    usableAudio(formats)
        .groupBy(::audioKey)
        .map { (key, group) ->
            val played = group.minWithOrNull(AUDIO_PREFERENCE)
            YouTubeAudioOption(key, group.firstNotNullOfOrNull { it.audioLanguage() }, group.any { it.originalAudio() },
                group.firstNotNullOfOrNull { it.audioKind() }, youtubeAudioCodecName(played?.mimeType), played?.bitrate ?: 0L)
        }
        .let(::youtubeSortAudioOptions)

/** AAC before Opus (wider decoder support), then the higher bitrate. */
private val AUDIO_PREFERENCE = compareBy<YouTubeAdaptiveFormat> { if (it.mimeType.orEmpty().contains("mp4a", true)) 0 else 1 }
    .thenByDescending { it.bitrate }

/** Display name of a YouTube audio codec from its mime type (`audio/webm; codecs="opus"` → Opus). */
fun youtubeAudioCodecName(mimeType: String?): String? {
    val mime = mimeType?.lowercase(Locale.ROOT) ?: return null
    return when {
        "opus" in mime -> "Opus"
        "mp4a" in mime -> "AAC"
        "ec-3" in mime || "eac3" in mime -> "E-AC-3"
        "ac-3" in mime -> "AC-3"
        "vorbis" in mime -> "Vorbis"
        "flac" in mime -> "FLAC"
        else -> null
    }
}

/** Codec and bitrate for an audio choice, e.g. `Opus · 160 kbit/s`; null when neither is known. */
fun youtubeAudioDetails(option: YouTubeAudioOption, playing: YouTubeAdaptiveFormat? = null): String? {
    val codec = playing?.let { youtubeAudioCodecName(it.mimeType) } ?: option.codec
    val bits = (playing?.bitrate?.takeIf { it > 0L } ?: option.bitrate).takeIf { it > 0L }
    val rate = bits?.let { "${kotlin.math.round(it / 1000.0).toLong()} kbit/s" }
    return listOfNotNull(codec, rate).joinToString(" · ").ifEmpty { null }
}

/** The audio format a stream URL belongs to, for its codec and bitrate. */
fun youtubeAudioFormatOf(formats: List<YouTubeAdaptiveFormat>, url: String?): YouTubeAdaptiveFormat? =
    url?.let { selected -> formats.firstOrNull { it.url == selected && it.isAudio() } }

/** Original first, then by language. */
fun youtubeSortAudioOptions(options: List<YouTubeAudioOption>): List<YouTubeAudioOption> =
    options.sortedWith(compareBy<YouTubeAudioOption> { if (it.original) 0 else 1 }.thenBy { it.language.orEmpty() }.thenBy { it.kind.orEmpty() })

/** Display label: the language in the user's locale, its kind (original, dubbed, …) in brackets. */
fun youtubeAudioLabel(option: YouTubeAudioOption, displayLocale: Locale, kinds: YouTubeAudioKindNames, fallback: String): String {
    val name = option.language?.let { runCatching { Locale.forLanguageTag(it).getDisplayLanguage(displayLocale) }.getOrNull() }
        ?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.titlecase(displayLocale) } ?: fallback
    val kind = when {
        option.original -> kinds.original
        option.kind == "dubbed-auto" -> kinds.autoDubbed
        option.kind == "dubbed" -> kinds.dubbed
        option.kind == "descriptive" -> kinds.descriptive
        else -> null
    }
    return if (kind != null) "$name ($kind)" else name
}

/** The audio stream for [key]; [YOUTUBE_STREAM_AUTO] takes the original language. AAC before Opus, then bitrate. */
fun youtubePickAudio(formats: List<YouTubeAdaptiveFormat>, key: String, preferLanguage: String? = null): YouTubeAdaptiveFormat? {
    val audio = usableAudio(formats)
    val candidates = (if (key != YOUTUBE_STREAM_AUTO) audio.filter { audioKey(it) == key } else emptyList())
        // Automatic with a preferred language: that language (its original track first), if offered.
        .ifEmpty {
            if (key != YOUTUBE_STREAM_AUTO || preferLanguage == null) emptyList()
            // YouTube's machine dubs are never picked by preference, only manually.
            else audio.filter { youtubeSameLanguage(it.audioLanguage(), preferLanguage) && it.audioKind() != "dubbed-auto" }
                .sortedBy { if (it.originalAudio()) 0 else 1 }
        }
        .ifEmpty { audio.filter { it.originalAudio() } }
        .ifEmpty { audio }
    return candidates.minWithOrNull(AUDIO_PREFERENCE)
}

/**
 * Best video-only and original audio-only URLs for players that open both side by side, for the
 * SmartTube-style [target] (resolution, frame rate, codec).
 */
internal fun youtubeAdaptivePair(
    formats: List<YouTubeAdaptiveFormat>,
    target: YouTubeVideoPreset,
    decode: YouTubeDecodeCheck = youtubeDecodeAnything,
    preferLanguage: String? = null,
): Pair<String, String>? {
    val video = youtubePickVideo(formats, YOUTUBE_STREAM_AUTO, target, decode) ?: return null
    val audio = youtubePickAudio(formats, YOUTUBE_STREAM_AUTO, preferLanguage) ?: return null
    return (video.url ?: return null) to (audio.url ?: return null)
}

internal fun youtubeSelectedAudioKey(formats: List<YouTubeAdaptiveFormat>, url: String?): String? =
    url?.let { selected -> formats.firstOrNull { it.url == selected }?.let(::audioKey) }

/** A googlevideo parameter, either as query (`?itag=22`) or as path segment (`/itag/22/`). */
private fun queryParam(url: String, name: String): String? =
    Regex("""[?&]${Regex.escape(name)}=([^&#]*)""").find(url)?.groupValues?.get(1)
        ?: Regex("""/${Regex.escape(name)}/([^/?#]*)""").find(url.substringBefore('?'))?.groupValues?.get(1)

/**
 * The fresh URL for the stream an expired googlevideo URL belonged to: same format (`itag`) and,
 * for dubbed audio, same track (`xtags`). Null when the new formats do not offer it any more.
 */
fun youtubeRenewedUrl(expiredUrl: String, candidates: List<String>): String? {
    val itag = queryParam(expiredUrl, "itag") ?: return null
    val xtags = queryParam(expiredUrl, "xtags")
    val matching = candidates.filter { queryParam(it, "itag") == itag && queryParam(it, "xtags") == xtags }
    // The server may hand back the very same (still valid) link; that is a renewal, not a failure.
    return matching.firstOrNull { it != expiredUrl } ?: matching.firstOrNull()
}

/** Same base language ("de-DE" and "de"). */
fun youtubeSameLanguage(a: String?, b: String?): Boolean {
    val x = a?.substringBefore('-')?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank) ?: return false
    val y = b?.substringBefore('-')?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank) ?: return false
    return x == y
}

/**
 * Language of the global audio setting (resolved playback language) for YouTube; null for
 * "Original" (the global default), which keeps YouTube's original track.
 */
fun youtubePreferredAudioLanguage(playbackAudioLanguage: String): String? =
    playbackAudioLanguage.takeUnless { it.isBlank() || it == com.ambient.tv.data.local.LanguagePreferences.ORIGINAL }

/**
 * Language Media3 should prefer before the first prepare. This mirrors the later SmartTube
 * selection: an explicit playback language wins (excluding machine dubs), otherwise original.
 * Null keeps the manifest default when no tagged language is known.
 */
fun youtubeStartupAudioLanguage(formats: List<YouTubeAdaptiveFormat>, playbackAudioLanguage: String): String? {
    val options = youtubeAudioOptions(formats)
    val preferred = youtubePreferredAudioLanguage(playbackAudioLanguage)?.let { tag ->
        options.filter { youtubeSameLanguage(it.language, tag) && it.kind != "dubbed-auto" }
            .sortedBy { if (it.original) 0 else 1 }
            .firstOrNull()
    }
    return (preferred ?: options.firstOrNull { it.original })?.language
}
