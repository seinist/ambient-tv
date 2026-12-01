package com.ambient.tv.ui.common

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.player.backend.AudioSpectrumAnalyzer
import kotlinx.coroutines.delay
import kotlin.math.max

/**
 * Audio-reactive spectrum for PCM-backed players. The bars are driven by real decoded samples
 * supplied by [AudioSpectrumAnalyzer]; no synthetic beat/sine animation is used here.
 *
 * VLC and MPV use their native spectrum renderers because those backends don't expose decoded
 * PCM through their Kotlin player APIs. This Compose visualizer is therefore primarily used by
 * Media3, where a TeeAudioProcessor feeds the analyser directly from the playback pipeline.
 */
@Composable
fun AudioPlaybackVisualizer(
    modifier: Modifier = Modifier,
    analyzer: AudioSpectrumAnalyzer? = null,
) {
    val performance = LocalPerformanceProfile.current
    val pollMs = if (performance.throttleSpectrumVisualizer) 100L else 42L
    var bands by remember(analyzer) { mutableStateOf(FloatArray(AudioSpectrumAnalyzer.BAND_COUNT)) }
    DisposableEffect(analyzer) {
        analyzer?.addSpectrumConsumer()
        onDispose { analyzer?.removeSpectrumConsumer() }
    }
    LaunchedEffect(analyzer, pollMs) {
        analyzer ?: return@LaunchedEffect
        while (true) {
            bands = analyzer.snapshotForDisplay(bands)
            delay(pollMs)
        }
    }

    Spacer(modifier.audioSpectrumDrawing { bands })
}

/** Only the levels change during playback; cache the background and bar geometry. */
internal fun Modifier.audioSpectrumDrawing(bands: () -> FloatArray): Modifier = drawWithCache {
    val background = Brush.verticalGradient(listOf(Color(0xFF090B10), Color.Black))
    val count = AudioSpectrumAnalyzer.BAND_COUNT
    val gap = size.width * 0.0055f
    val usableWidth = size.width * 0.66f
    val barW = ((usableWidth - gap * (count - 1)) / count).coerceAtLeast(1f)
    val startX = (size.width - usableWidth) / 2f
    val baseline = size.height * 0.68f
    val maxH = size.height * 0.34f
    val radius = CornerRadius(barW * 0.28f, barW * 0.28f)
    val left = FloatArray(count) { i -> startX + i * (barW + gap) }
    onDrawBehind {
        drawRect(background)
        val values = bands()
        repeat(count) { i ->
            val level = max(0.025f, values[i].coerceIn(0f, 1f))
            val h = maxH * level
            drawRoundRect(
                color = Color.White.copy(alpha = 0.12f + level * 0.58f),
                topLeft = Offset(left[i], baseline - h),
                size = Size(barW, h),
                cornerRadius = radius,
            )
        }
    }
}
