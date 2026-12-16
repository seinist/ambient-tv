package com.ambient.tv.ui.player

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.player.backend.MpvPlaybackController
import com.ambient.tv.ui.player.backend.MpvPlaybackSnapshot
import com.ambient.tv.ui.player.backend.VlcPlaybackController
import com.ambient.tv.ui.player.backend.formatSvpStatus

/** Processing chain re-read at most this often; it only changes on user or fallback actions. */
internal const val PROCESSING_SAMPLE_MS = 1_000L

/**
 * The stages the renderer really runs, as short chips: output path and decoder (mpv), then
 * filters, deinterlacer, upscaler and frame interpolation exactly as Stats for Nerds shows
 * them. Null when the backend exposes nothing; stages reported as off are left out.
 */
internal fun sampleProcessingChips(handle: PlaybackHandle?, sparsam: Boolean): List<String>? = when (handle) {
    is MpvPlaybackController -> {
        val snapshot = MpvPlaybackSnapshot(
            processingSampled = true,
            activeVideoFilters = handle.activeVideoFilters(),
            activeImageShaders = handle.loadedImageShaders(),
            activeBuiltinSharpen = handle.activeBuiltinSharpen(),
            activeScaler = handle.activeScaler(),
            activeUpscaling = handle.activeUpscaling(),
            activeShaderPreset = handle.activeShaderPreset(),
            configuredScaler = handle.imageOptions.scaler,
            sparsam = handle.supportsGpuFilters && sparsam,
            activeDeinterlace = handle.activeDeinterlace(),
            svpStatus = formatSvpStatus(handle.svpState()),
            gpuScalerExposed = handle.supportsGpuFilters,
        )
        listOfNotNull(handle.configuredVideoOutput(), handle.decoder()) + appliedProcessingChips(mpvAppliedProcessing(snapshot))
    }
    is VlcPlaybackController -> appliedProcessingChips(handle.appliedVideoProcessing())
    is Media3PlaybackHandle -> appliedProcessingChips(Media3ImageProcessing.peekApplied(handle.player))
    else -> null
}

/** Splits [AppliedVideoProcessing] into chips; "off", "n/a" and empty stages are dropped. */
internal fun appliedProcessingChips(applied: AppliedVideoProcessing): List<String> =
    listOfNotNull(applied.videoFilters, applied.deinterlacer, applied.upscaler, applied.frameInterpolation)
        .flatMap { stage -> stage.split(", ") }
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != "off" && it != "n/a" && it != "on" }
        .distinct()

/**
 * Bounded record of the processing chain for one overlay: the current chips and a marker for
 * each change within [windowMs]. The first sample after a (re)start sets the baseline
 * without a marker, so opening the card never shows a change that did not happen.
 */
internal class PlaybackProcessingTrack(private val windowMs: Long) {
    var current: List<String> = emptyList()
        private set
    private var baseline: List<String>? = null
    private val list = ArrayDeque<StatisticsGraphMarker>()
    val markers: List<StatisticsGraphMarker> get() = list.toList()

    /** A hidden or background interval may hide changes: the next sample is a new baseline. */
    fun breakTrack() { baseline = null }

    /** True when the chips or markers changed. [offLabel] names a stage that was switched off. */
    fun record(nowMs: Long, chips: List<String>?, offLabel: (String) -> String): Boolean {
        var changed = false
        while (list.isNotEmpty() && nowMs - list.first().realtimeMs > windowMs) { list.removeFirst(); changed = true }
        chips ?: return changed
        val previous = baseline
        if (previous != null && previous != chips) {
            val added = chips - previous.toSet()
            val removed = previous - chips.toSet()
            val label = added.firstOrNull()?.let { if (added.size > 1) "$it +${added.size - 1}" else it }
                ?: removed.firstOrNull()?.let(offLabel)
            if (label != null) {
                list.addLast(StatisticsGraphMarker(nowMs, label.take(MARKER_LABEL_MAX)))
                while (list.size > MARKER_MAX) list.removeFirst()
                changed = true
            }
        }
        baseline = chips
        if (current != chips) { current = chips; changed = true }
        return changed
    }

    private companion object {
        const val MARKER_MAX = 32
        const val MARKER_LABEL_MAX = 24
    }
}

/** "Active processing" section of the frame-drop card. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackProcessingChips(chips: List<String>) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(stringResource(R.string.statistics_active_processing), color = Color.White.copy(alpha = 0.6f),
            fontSize = 10.sp, lineHeight = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
        if (chips.isEmpty()) {
            Text("—", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, lineHeight = 14.sp)
            return@Column
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (chip in chips) {
                Text(chip, color = Color.White.copy(alpha = 0.9f), fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1,
                    modifier = Modifier.background(Color.White.copy(alpha = 0.1f), RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
    }
}
