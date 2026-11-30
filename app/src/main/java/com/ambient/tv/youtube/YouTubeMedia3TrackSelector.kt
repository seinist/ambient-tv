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
                return it
            }
        }
        profileApplied = false
        return super.selectVideoTrack(mappedTrackInfo, rendererFormatSupports, mixedMimeTypeSupports,
            params, selectedAudioLanguage)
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
