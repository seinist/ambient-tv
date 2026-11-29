package com.ambient.tv.ui.moonlight

import android.os.SystemClock
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.ui.platform.LocalContext
import com.ambient.tv.ui.performance.PerformanceOsd
import com.ambient.tv.ui.performance.PerformanceLine
import com.ambient.tv.ui.performance.LocalPerformanceOsdAllowed
import com.ambient.tv.ui.performance.performanceOsdVisible
import com.ambient.tv.ui.performance.LocalPerformanceDrawerOpen
import com.ambient.tv.ui.player.FrameDropHistoryPoint
import com.ambient.tv.ui.player.PlaybackFrameDropHistory
import com.ambient.tv.ui.player.videoImagePreferences
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ambient.tv.R
import com.ambient.tv.moonlight.MoonlightPerformanceSample
import com.ambient.tv.moonlight.MoonlightPerformanceHistory
import com.ambient.tv.moonlight.MoonlightGraphObservation
import com.ambient.tv.moonlight.MoonlightGraphMetric
import com.ambient.tv.moonlight.MoonlightStreamPhase
import com.ambient.tv.moonlight.MoonlightStreamStatus
import com.ambient.tv.moonlight.moonlightPerformanceSample
import com.ambient.tv.moonlight.moonlightPerformanceSampleFresh
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import java.util.Locale

internal data class MoonlightPerformanceReading(
    val sample: MoonlightPerformanceSample? = null,
    val history: List<MoonlightGraphObservation> = emptyList(),
)

/** One engine subscription supplies both graph and text; no per-frame callbacks or extra JNI. */
@Composable
internal fun rememberMoonlightPerformance(
    source: StateFlow<MoonlightStreamStatus>,
    owner: Any,
): MoonlightPerformanceReading {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    if (!state.isAtLeast(Lifecycle.State.RESUMED)) return MoonlightPerformanceReading()
    val history = remember(source, owner) { MoonlightPerformanceHistory() }
    var reading by remember(source, owner) { mutableStateOf(MoonlightPerformanceReading()) }
    LaunchedEffect(source, owner) {
        var previous: MoonlightStreamStatus? = null
        source.collect { current ->
            if (current.metrics.sampledAtNanos == previous?.metrics?.sampledAtNanos &&
                current.owner === owner && current.phase == previous?.phase &&
                current.generation == previous?.generation) return@collect
            if (current.owner !== owner || current.phase != MoonlightStreamPhase.STREAMING) {
                history.clear()
                reading = MoonlightPerformanceReading()
                previous = null
                return@collect
            }
            val sample = moonlightPerformanceSample(previous, current, owner)
                ?.takeIf { moonlightPerformanceSampleFresh(it.sampledAtNanos, System.nanoTime()) }
            val points = history.record(current.generation, current.metrics.measurementId,
                SystemClock.elapsedRealtime(), sample)
            reading = MoonlightPerformanceReading(sample, points)
            previous = current
        }
    }
    // A frozen source must advance gaps even with graph smoothing disabled.
    // Once the last real point has aged out, stop the timer/graph altogether.
    val needsExpiry = reading.sample != null || reading.history.isNotEmpty()
    LaunchedEffect(source, owner, needsExpiry) {
        if (!needsExpiry) return@LaunchedEffect
        while (true) {
            delay(1000)
            val sample = reading.sample
            if ((sample != null && !moonlightPerformanceSampleFresh(sample.sampledAtNanos, System.nanoTime())) ||
                (sample == null && reading.history.isNotEmpty())) {
                reading = MoonlightPerformanceReading(null, history.advanceGap(SystemClock.elapsedRealtime()))
            }
            if (reading.sample == null && reading.history.isEmpty()) break
        }
    }
    return reading
}

@Composable
internal fun moonlightPerformanceGraphOptions(): List<Pair<String, String>> =
    MoonlightGraphMetric.entries.map { metric ->
        metric.key to stringResource(when (metric) {
            MoonlightGraphMetric.NETWORK_GAP -> R.string.moonlight_perf_network_gap
            MoonlightGraphMetric.OUTPUT_DISCARD -> R.string.moonlight_perf_output_discard_share
            MoonlightGraphMetric.CALLBACK_DEFICIT -> R.string.moonlight_perf_callback_deficit
            MoonlightGraphMetric.RTT -> R.string.moonlight_perf_rtt
            MoonlightGraphMetric.RELEASE_LATENCY -> R.string.moonlight_perf_release
            MoonlightGraphMetric.INPUT_DISPATCH -> R.string.moonlight_perf_dispatch
        })
    }

/** The shared overlay supplies its own PerformanceLine renderer and layout. */
@Composable
internal fun MoonlightPerformanceLines(
    sample: MoonlightPerformanceSample?,
    level: Int,
    line: @Composable (String, String) -> Unit,
) {
    sample ?: return
    fun number(value: Double) = String.format(Locale.getDefault(), "%.1f", value)
    fun fps(value: Double) = number(value) + " FPS"
    fun ms(value: Double) = number(value) + " ms"
    val video = sample.video
    val audio = sample.audio
    sample.callbackFps?.let { line(stringResource(R.string.moonlight_perf_callback_fps), fps(it)) }
    line(stringResource(R.string.moonlight_perf_released_fps), fps(sample.releasedFps))
    sample.rttMs?.let { line(stringResource(R.string.moonlight_perf_rtt), "$it ms") }
    if (level < 1) return
    line(stringResource(R.string.moonlight_perf_target_fps), fps(sample.nominalFps))
    line(stringResource(R.string.moonlight_perf_received_fps), fps(sample.receivedFps))
    sample.networkFrameGapPercent?.let { line(stringResource(R.string.moonlight_perf_network_gap), number(it) + " %") }
    line(stringResource(R.string.moonlight_perf_input_rejected), sample.rejectedInput.toString())
    line(stringResource(R.string.moonlight_perf_output_discarded), sample.discardedOutput.toString())
    sample.outputDiscardPercent?.let { line(stringResource(R.string.moonlight_perf_output_discard_share), number(it) + " %") }
    sample.rttVarianceMs?.let { line(stringResource(R.string.moonlight_perf_rtt_variance), "$it ms") }
    sample.audioUnderruns?.let { line(stringResource(R.string.moonlight_perf_underruns), it.toString()) }
    if (level < 2) return
    if (video.decoder.isNotBlank()) line(stringResource(R.string.moonlight_perf_decoder), video.decoder.take(48))
    if (video.compressedInputPath != "unknown") line(stringResource(R.string.moonlight_perf_input_path),
        if (video.compressedInputPath == "linear_block") "LinearBlock" else "MediaCodec")
    video.assemblyP95Ms?.let { line(stringResource(R.string.moonlight_perf_assembly), "$it ms") }
    video.releaseP95Ms?.let { line(stringResource(R.string.moonlight_perf_release), "$it ms") }
    video.presentationP95Ms?.let { line(stringResource(R.string.moonlight_perf_presentation), "$it ms") }
    sample.inputDispatchP95Ms?.let { line(stringResource(R.string.moonlight_perf_dispatch), "$it ms") }
    line(stringResource(R.string.moonlight_perf_video_queue), sample.pendingVideo.toString())
    line(stringResource(R.string.moonlight_perf_input_queue), sample.pendingInputs.toString())
    audio.estimatedQueuedMs?.takeIf { it.isFinite() && it >= 0.0 }?.let {
        line(stringResource(R.string.moonlight_perf_audio_queue), ms(it))
    }
}

/** Hardware sampling, settings and graph drawing belong to the shared overlay. */
@Composable
internal fun BoxScope.MoonlightPerformanceOverlay(
    source: StateFlow<MoonlightStreamStatus>,
    owner: Any,
    draw: Boolean,
    avoidTopRight: Boolean,
) {
    val context = LocalContext.current
    val prefs = remember(context) { videoImagePreferences(context) }
    if (!performanceOsdVisible(prefs) || !LocalPerformanceOsdAllowed.current) return
    // Keep the stream history through brief OSD/panel interactions, without a second JNI sampler.
    val reading = rememberMoonlightPerformance(source, owner)
    // The handheld's temporary settings hint occupies the top-right corner.
    if (!draw || (avoidTopRight && prefs.performanceOsdPosition == 1 && !LocalPerformanceDrawerOpen.current)) return
    val options = moonlightPerformanceGraphOptions()
    PerformanceOsd(
        mediaPlayback = false,
        externalContent = { level ->
            MoonlightPerformanceLines(reading.sample, level) { label, value -> PerformanceLine(label, value) }
        },
        externalGraphMetrics = MoonlightGraphMetric.entries.map { it.key }.toSet(),
        externalGraphContent = { key ->
            val metric = MoonlightGraphMetric.entries.firstOrNull { it.key == key }
            if (metric != null) {
                val points = reading.history.map { observation ->
                    val value = observation.value(metric)
                    FrameDropHistoryPoint(observation.realtimeMs, value, metric.estimated && value != null)
                }
                if (points.any { it.percent != null }) PlaybackFrameDropHistory(
                    points, Locale.getDefault(), options.first { it.first == key }.second,
                    milliseconds = metric.milliseconds)
            }
        },
    )
}
