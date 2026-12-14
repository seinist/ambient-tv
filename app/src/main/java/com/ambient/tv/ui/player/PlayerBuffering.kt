package com.ambient.tv.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ambient.tv.R
import androidx.media3.common.Player
import com.ambient.tv.ui.common.FullscreenSpinner
import kotlinx.coroutines.delay

private const val BUFFERING_SPINNER_DELAY_MS = 280L

/** True while the engine intends to play but has not produced a picture (or audio) yet. */
fun waitingForPlaybackPicture(wantsToPlay: Boolean, isPlaying: Boolean): Boolean =
    wantsToPlay && !isPlaying

/** True while Media3 is preparing or rebuffering with play intent. */
fun media3WaitingForPlaybackPicture(playbackState: Int, playWhenReady: Boolean): Boolean =
    playWhenReady &&
        playbackState != Player.STATE_READY &&
        playbackState != Player.STATE_ENDED

/**
 * Centered [FullscreenSpinner] for the black player surface. Delayed slightly so brief
 * seeks and instant starts do not flash it.
 */
@Composable
fun PlayerBufferingSpinner(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            delay(BUFFERING_SPINNER_DELAY_MS)
            shown = true
        } else {
            shown = false
        }
    }
    AnimatedVisibility(
        visible = shown,
        modifier = modifier,
        enter = fadeIn(animationSpec = tween(160)),
        exit = fadeOut(animationSpec = tween(110)),
    ) {
        FullscreenSpinner()
    }
}

/**
 * Quiet status under the spinner while an optional analysis holds playback (HDR10+
 * two-pass). Names the stage and, where known, its progress, and how to skip it.
 */
@Composable
fun PlayerPreparationNotice(
    preparation: PlaybackPreparation?,
    modifier: Modifier = Modifier,
) {
    // Keep the last stage readable while the notice fades out.
    var last by remember { mutableStateOf(preparation) }
    if (preparation != null && preparation != last) last = preparation
    AnimatedVisibility(
        visible = preparation != null,
        modifier = modifier,
        enter = fadeIn(animationSpec = tween(160)),
        exit = fadeOut(animationSpec = tween(110)),
    ) {
        val current = last ?: return@AnimatedVisibility
        val stage = stringResource(when (current.phase) {
            PlaybackPreparationPhase.COPY -> R.string.player_preparation_copy
            PlaybackPreparationPhase.SCAN -> R.string.player_preparation_scan
            PlaybackPreparationPhase.CAPTURE -> R.string.player_preparation_capture
        })
        val percent = current.fraction?.let { " · ${(it * 100f).toInt()} %" }.orEmpty()
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(top = 72.dp),
        ) {
            Text(stringResource(R.string.player_preparation_title) + " · " + stage + percent,
                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Text(stringResource(R.string.player_preparation_skip_hint),
                color = Color.White.copy(alpha = 0.64f), fontSize = 13.sp, textAlign = TextAlign.Center)
        }
    }
}
