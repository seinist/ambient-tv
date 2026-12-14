@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.ambient.tv.youtube

import android.content.Context
import android.util.Pair
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.MappingTrackSelector

/**
 * Applies an explicit SmartTube quality profile inside Media3's *first* track selection.
 *
 * Setting a track override after onTracksChanged made Media3 select once, start loading
 * those chunks and then reselect, discarding the startup buffer on every video. Here the
 * profile takes part in the selection pass itself, so the initial load already uses it.
 *
 * Fallbacks:
 * - No supported representation fits the profile: Media3's regular automatic selection
 *   (display/decoder constraints from the parameters) runs instead; never an empty selection.
 * - The decoder rejects the profile's track at runtime: [abandonProfile] drops the profile
 *   for this player and the caller re-prepares with automatic selection.
 * - User overrides (a pinned quality) are applied by Media3 before this hook and win.
 */
internal class YouTubeMedia3TrackSelector(
    context: Context,
    target: YouTubeVideoPreset?,
    /** HDR kinds ("hdr10", "hlg") the connected display shows; read once per player. */
    private val displayHdr: Set<String> = youtubeDisplayHdrKinds(context),
) : DefaultTrackSelector(context) {
    @Volatile
    var profileTarget: YouTubeVideoPreset? = target
        private set

    /** Whether the latest video selection came from the profile (read by the UI thread). */
    @Volatile
    var profileApplied: Boolean = false
        private set

    /**
     * Drop the profile after a decoder failure. True only when the failing selection came from
     * the profile; a user-pinned track (override) keeps the ordinary error path.
     */
    fun abandonProfile(): Boolean {
        if (profileTarget == null || !profileApplied) return false
        profileTarget = null
        profileApplied = false
        return true
    }

    override fun selectAllTracks(
        definitions: Array<ExoTrackSelection.Definition?>,
        mappedTrackInfo: MappingTrackSelector.MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        rendererMixedMimeTypeAdaptationSupports: IntArray,
        params: DefaultTrackSelector.Parameters,
    ) {
        // An override skips selectVideoTrack; do not report a stale profile selection then.
        profileApplied = false
        super.selectAllTracks(definitions, mappedTrackInfo, rendererFormatSupports,
            rendererMixedMimeTypeAdaptationSupports, params)
    }

    override fun selectVideoTrack(
        mappedTrackInfo: MappingTrackSelector.MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        mixedMimeTypeSupports: IntArray,
        params: DefaultTrackSelector.Parameters,
        selectedAudioLanguage: String?,
    ): Pair<ExoTrackSelection.Definition, Int>? {
        val target = profileTarget
        if (target != null &&
            params.audioOffloadPreferences.audioOffloadMode != androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_REQUIRED) {
            profileSelection(mappedTrackInfo, rendererFormatSupports, target)?.let {
                profileApplied = true
                return singleDynamicRange(it)
            }
        }
        profileApplied = false
        return super.selectVideoTrack(mappedTrackInfo, rendererFormatSupports, mixedMimeTypeSupports,
            params, selectedAudioLanguage)?.let(::singleDynamicRange)
    }

    /**
     * YouTube's manifest can list SDR and HDR representations of one codec together. Adapting
     * between them keeps the decoder and its colour setup of the first track: an HDR (BT.2020,
     * PQ) picture after an SDR start is shown as SDR, far too saturated. One selection
     * therefore stays in one dynamic range: HDR where the display shows it, otherwise SDR.
     */
    private fun singleDynamicRange(
        selection: Pair<ExoTrackSelection.Definition, Int>,
    ): Pair<ExoTrackSelection.Definition, Int> {
        val definition = selection.first
        if (definition.tracks.size < 2) return selection
        val ranges = definition.tracks.map { youtubeMedia3DynamicRange(definition.group.getFormat(it)) }
        val keep = youtubeSingleDynamicRange(ranges, displayHdr)
        if (keep.size == definition.tracks.size) return selection
        val tracks = keep.map { definition.tracks[it] }.toIntArray()
        return Pair.create(ExoTrackSelection.Definition(definition.group, tracks, definition.type), selection.second)
    }

    private fun profileSelection(
        mapped: MappingTrackSelector.MappedTrackInfo,
        supports: Array<Array<IntArray>>,
        target: YouTubeVideoPreset,
    ): Pair<ExoTrackSelection.Definition, Int>? {
        for (renderer in 0 until mapped.rendererCount) {
            if (mapped.getRendererType(renderer) != C.TRACK_TYPE_VIDEO) continue
            val groups = mapped.getTrackGroups(renderer)
            fun formats(hardwareOnly: Boolean) = (0 until groups.length).map { gi ->
                val group = groups[gi]
                (0 until group.length).map { ti ->
                    val support = supports[renderer][gi][ti]
                    val handled = RendererCapabilities.getFormatSupport(support) == C.FORMAT_HANDLED &&
                        (!hardwareOnly || RendererCapabilities.getHardwareAccelerationSupport(support) ==
                            RendererCapabilities.HARDWARE_ACCELERATION_SUPPORTED)
                    if (handled) group.getFormat(ti) else null
                }
            }
            // SmartTube targets hardware decoders; software decoding of a UHD/AV1 profile track
            // stutters on TV boxes. Fall back to any handled decoder only when nothing else fits.
            val choice = youtubeMedia3ProfileChoice(formats(hardwareOnly = true), target)
                ?: youtubeMedia3ProfileChoice(formats(hardwareOnly = false), target) ?: continue
            return Pair.create(
                ExoTrackSelection.Definition(groups[choice.group], *choice.indices.toIntArray()), renderer)
        }
        return null
    }
}

/** [formats] per track group; null marks a representation the renderer cannot handle. */
internal fun youtubeMedia3ProfileChoice(
    formats: List<List<Format?>>, target: YouTubeVideoPreset,
): YouTubeMedia3QualitySelection? {
    val candidates = buildList {
        formats.forEachIndexed { gi, group ->
            group.forEachIndexed { ti, format ->
                youtubeMedia3ProfileFormat(format)?.let { add(YouTubeMedia3TrackCandidate(gi, ti, it)) }
            }
        }
    }
    return youtubeMedia3QualitySelection(candidates, target)?.takeIf { it.indices.isNotEmpty() }
}

internal fun youtubeMedia3ProfileFormat(format: Format?): YouTubeAdaptiveFormat? {
    format ?: return null
    val codec = format.codecs ?: format.sampleMimeType ?: return null
    if (format.width <= 0 || format.height <= 0) return null
    val rate = format.frameRate.toDouble().takeIf { it.isFinite() && it > 0.0 } ?: 0.0
    return YouTubeAdaptiveFormat(
        mimeType = codec, url = null, height = format.height, width = format.width,
        fps = kotlin.math.round(rate).toInt(), frameRate = rate,
        bitrate = format.bitrate.toLong().coerceAtLeast(0L),
    )
}

/** Decoder failures that a different video representation can plausibly avoid. */
internal fun youtubeProfileDecoderFailure(errorCode: Int): Boolean = errorCode in setOf(
    androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
    androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
    androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
)

/** "hdr10", "hlg" or null (SDR) for a video representation: colour info, else the codec string. */
internal fun youtubeMedia3DynamicRange(format: Format): String? = when (format.colorInfo?.colorTransfer) {
    C.COLOR_TRANSFER_ST2084 -> "hdr10"
    C.COLOR_TRANSFER_HLG -> "hlg"
    else -> youtubeHdrKind(format.codecs)
}

/**
 * Positions in [ranges] one adaptive selection keeps. Mixed SDR/HDR: the HDR kind the display
 * shows (the one with most representations), otherwise SDR. A single range stays untouched.
 */
internal fun youtubeSingleDynamicRange(ranges: List<String?>, displayHdr: Set<String>): List<Int> {
    val all = ranges.indices.toList()
    if (ranges.distinct().size < 2) return all
    val shown = ranges.indices.filter { ranges[it] != null && ranges[it] in displayHdr }
        .groupBy { ranges[it] }.values.maxByOrNull { it.size }
    if (shown != null) return shown
    val sdr = ranges.indices.filter { ranges[it] == null }
    return sdr.ifEmpty { all }
}

internal fun youtubeDisplayHdrKinds(context: Context): Set<String> =
    com.ambient.tv.ui.player.HdrSupport.displayStandards(context).mapNotNull {
        when (it) {
            com.ambient.tv.ui.player.HdrStandard.HDR10 -> "hdr10"
            com.ambient.tv.ui.player.HdrStandard.HLG -> "hlg"
            else -> null
        }
    }.toSet()
