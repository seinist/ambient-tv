package com.ambient.tv.ui.player

import com.ambient.tv.ui.common.requestHeaders
import coil3.request.crossfade
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.runtime.key
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.DialogButtonFocusScope
import com.ambient.tv.ui.common.LocalDialogButtonFocus
import com.ambient.tv.ui.common.TvActionButton

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NextUpOverlay(
    candidate: NextUpCandidate,
    secondsRemaining: Int,
    leadSeconds: Int,
    autoplay: Boolean,
    stillWatching: Boolean,
    onPlayNow: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onSkipCredits: (() -> Unit)? = null,
    onAutoplayChanged: ((Boolean) -> Unit)? = null,
    creditsCountdown: Boolean = false,
    /** Primary action; the host uses it to pull a stray remote key back into the card. */
    playFocus: FocusRequester = remember(candidate.source, candidate.mediaId) { FocusRequester() },
    /** False while a player panel or dialog owns the remote: the card then does not take focus. */
    claimFocus: Boolean = true,
    minimal: Boolean = false,
    /** An outgoing fade is visual only; it must release remote, Back and pointer input at once. */
    interactive: Boolean = true,
    remainingMs: Long = secondsRemaining.toLong() * 1_000L,
    countdownPlaying: Boolean = true,
    countdownSeekVersion: Long = 0L,
) {
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    var actionFocused by remember(candidate.source, candidate.mediaId) { mutableStateOf(false) }
    val footerButtons = remember { DialogButtonFocusScope(containSingleButton = true) }
    TransientPlayerActionFocus(
        visible = claimFocus && interactive,
        requester = playFocus,
        hasActionFocus = actionFocused,
        onDismiss = onDismiss,
        persistent = true,
    )
    val actionModifier = Modifier.fillMaxWidth()
        .onFocusChanged { actionFocused = it.hasFocus }
        .focusProperties {
            onExit = {
                if (interactive) {
                    when (requestedFocusDirection) {
                        FocusDirection.Left, FocusDirection.Right,
                        FocusDirection.Up, FocusDirection.Down -> cancelFocusChange()
                        else -> Unit
                    }
                }
            }
        }.focusGroup()
    val countdownTrack: @Composable () -> Unit = {
        // The label is intentionally rounded; the bar follows the millisecond clock.
        // A seek or another countdown starts a new bar; play/pause does not (it holds and resumes).
        key(candidate.source, candidate.mediaId, creditsCountdown, leadSeconds, countdownSeekVersion) {
            val clock = remember { NextUpCountdownClock(remainingMs) }
            val progress = remember { androidx.compose.runtime.mutableFloatStateOf(nextUpProgressFraction(remainingMs, leadSeconds)) }
            val running = countdownPlaying && interactive && remainingMs > 0L
            // Samples only steer the clock (see NextUpCountdownClock); frames move the bar.
            androidx.compose.runtime.SideEffect { clock.sample(remainingMs) }
            androidx.compose.runtime.LaunchedEffect(running) {
                if (!running) {
                    clock.hold()
                    progress.floatValue = nextUpProgressFraction(clock.displayedMs.toLong(), leadSeconds)
                    return@LaunchedEffect
                }
                clock.restart()
                // Ends at zero like the former tween, so the composition can become idle.
                do {
                    val shown = androidx.compose.runtime.withFrameNanos(clock::frame)
                    progress.floatValue = nextUpProgressFraction(kotlin.math.ceil(shown).toLong(), leadSeconds)
                } while (shown > 0.0)
            }
            // Read in the track's layout phase: no recomposition per frame.
            PlayerOsdProgressTrack(progress = progress, modifier = Modifier.fillMaxWidth())
        }
    }
    if (minimal) {
        MinimalNextUpCard(candidate, secondsRemaining, autoplay, stillWatching,
            onPlayNow, onDismiss, modifier, playFocus, interactive, actionModifier, footerButtons, countdownTrack,
            actionFocusChanged = { actionFocused = it })
        return
    }
    // One decision per card: play the next title or keep watching. Autoplay and the other
    // Next Up options live in the player panel and Settings, not in this moment.
    val shape = RoundedCornerShape(14.dp)
    val countdown = nextUpCountdown(autoplay, stillWatching, secondsRemaining)
    val countdownText = when (countdown) {
        // The question and Continue action already provide the complete confirmation prompt.
        NextUpCountdown.CONFIRMATION -> ""
        NextUpCountdown.DISABLED -> stringResource(R.string.next_up_autoplay_off_short)
        NextUpCountdown.READY -> stringResource(R.string.next_up_ready)
        NextUpCountdown.COUNTDOWN -> stringResource(R.string.next_up_starts_in_short, secondsRemaining)
    }
    val context = if (stillWatching) stringResource(R.string.next_up_still_watching) else {
        val position = if (candidate.mediaType == "episode") buildList {
            candidate.season?.takeIf { it >= 0 }?.let { add("S${it.toString().padStart(2, '0')}") }
            candidate.episode?.takeIf { it > 0 }?.let { add("E${it.toString().padStart(2, '0')}") }
        }.joinToString(" ") else candidate.year?.takeIf { it > 0 }?.toString().orEmpty()
        listOf(candidate.subtitle.trim().takeUnless { it == candidate.title }.orEmpty(), position)
            .filter(String::isNotBlank).joinToString(" · ").ifBlank { stringResource(R.string.next_up_title) }
    }
    Column(
        modifier = modifier
            .then(if (handheld) Modifier.widthIn(max = 560.dp).fillMaxWidth() else Modifier.width(560.dp))
            .background(com.ambient.tv.ui.common.AppOverlayColors.surface, shape)
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
            .padding(if (handheld) 14.dp else 20.dp),
        verticalArrangement = Arrangement.spacedBy(if (handheld) 10.dp else 14.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(if (handheld) 12.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
            NextUpImage(candidate, compact = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(context, Modifier.weight(1f), color = Color.White.copy(alpha = 0.72f), fontSize = 13.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (countdownText.isNotEmpty()) {
                        Text(countdownText, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
                Text(candidate.title, color = Color.White, fontSize = if (handheld) 18.sp else 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        CompositionLocalProvider(LocalDialogButtonFocus provides footerButtons) {
            FlowRow(
                modifier = actionModifier,
                horizontalArrangement = Arrangement.spacedBy(if (handheld) 8.dp else 10.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TvActionButton(
                    stringResource(if (creditsCountdown) R.string.next_up_keep_watching else R.string.next_up_close),
                    { if (interactive) onDismiss() },
                    Modifier.focusProperties { canFocus = interactive },
                    enabled = interactive,
                )
                TvActionButton(
                    stringResource(if (stillWatching) R.string.next_up_continue else R.string.next_up_play_now),
                    { if (interactive) onPlayNow() },
                    Modifier.focusRequester(playFocus).focusProperties { canFocus = interactive },
                    enabled = interactive,
                    prominent = true,
                )
            }
        }
        // A thin line at the bottom edge instead of a row of its own.
        if (countdown == NextUpCountdown.COUNTDOWN) countdownTrack()
    }
}

/** Presentation-only transition. Session replacement removes this host instead of fading stale actions. */
@Composable
internal fun NextUpOverlayVisibility(
    visible: Boolean,
    minimal: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (minimal && !com.ambient.tv.ui.performance.LocalPerformanceProfile.current.reducedEffects) {
        AnimatedVisibility(
            visible = visible,
            modifier = modifier,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(140)),
        ) { content() }
    } else if (visible) {
        Box(modifier) { content() }
    }
}

/** The small card never enters the image loader or renders the full card's secondary controls. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MinimalNextUpCard(
    candidate: NextUpCandidate,
    secondsRemaining: Int,
    autoplay: Boolean,
    stillWatching: Boolean,
    onPlayNow: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier,
    playFocus: FocusRequester,
    interactive: Boolean,
    actionModifier: Modifier,
    footerButtons: DialogButtonFocusScope,
    countdownTrack: @Composable () -> Unit,
    actionFocusChanged: (Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val context = remember(candidate) {
        val episode = if (candidate.mediaType == "episode") buildList {
            candidate.season?.takeIf { it >= 0 }?.let { add("S${it.toString().padStart(2, '0')}") }
            candidate.episode?.takeIf { it > 0 }?.let { add("E${it.toString().padStart(2, '0')}") }
        }.joinToString(" ") else ""
        episode.ifBlank { candidate.subtitle.trim().takeUnless { it == candidate.title }.orEmpty() }
    }
    val heading = stringResource(if (stillWatching) R.string.next_up_still_watching else R.string.next_up_title)
    val countdown = nextUpCountdown(autoplay, stillWatching, secondsRemaining)
    val countdownText = when (countdown) {
        // The question and Continue action already provide the complete confirmation prompt.
        NextUpCountdown.CONFIRMATION -> ""
        NextUpCountdown.DISABLED -> stringResource(R.string.next_up_autoplay_off_short)
        NextUpCountdown.READY -> stringResource(R.string.next_up_ready)
        NextUpCountdown.COUNTDOWN -> stringResource(R.string.next_up_starts_in_short, secondsRemaining)
    }
    val headingLine: @Composable (Modifier) -> Unit = { lineModifier ->
        // Natural wrapping preserves readable text for narrow handsets and larger font scales.
        FlowRow(
            lineModifier,
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                if (context.isNotBlank() && !stillWatching) "$heading · $context" else heading,
                Modifier.padding(end = 12.dp),
                color = Color.White.copy(alpha = 0.72f), fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (countdownText.isNotEmpty()) {
                Text(countdownText, color = Color.White, fontSize = 13.sp)
            }
        }
    }
    val title: @Composable () -> Unit = {
        Text(candidate.title, color = Color.White, fontSize = if (handheld) 18.sp else 20.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    val actions: @Composable (Modifier) -> Unit = { rowModifier ->
        CompositionLocalProvider(LocalDialogButtonFocus provides footerButtons) {
            FlowRow(
                modifier = rowModifier,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TvActionButton(
                    stringResource(if (stillWatching) R.string.next_up_continue else R.string.player_play),
                    { if (interactive) onPlayNow() },
                    Modifier.focusRequester(playFocus).focusProperties { canFocus = interactive },
                    enabled = interactive,
                    prominent = true,
                )
                TvActionButton(
                    stringResource(R.string.next_up_close),
                    { if (interactive) onDismiss() },
                    Modifier.focusProperties { canFocus = interactive },
                    enabled = interactive,
                )
            }
        }
    }
    Column(
        modifier = modifier.widthIn(max = if (handheld) 400.dp else 560.dp).fillMaxWidth()
            .background(com.ambient.tv.ui.common.AppOverlayColors.surface, shape)
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
            .padding(if (handheld) 14.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (handheld) {
            headingLine(Modifier.fillMaxWidth())
            title()
            actions(actionModifier)
        } else {
            // TV: one flat bar. Text on the left, both actions beside it.
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    headingLine(Modifier.fillMaxWidth())
                    title()
                }
                // The shared modifier fills the width for the stacked layouts; here the
                // actions keep their natural size next to the text.
                actions(Modifier.onFocusChanged { actionFocusChanged(it.hasFocus) }
                    .focusProperties {
                        onExit = {
                            if (interactive) when (requestedFocusDirection) {
                                FocusDirection.Left, FocusDirection.Right,
                                FocusDirection.Up, FocusDirection.Down -> cancelFocusChange()
                                else -> Unit
                            }
                        }
                    }.focusGroup())
            }
        }
        // A thin line at the bottom edge instead of a row of its own.
        if (countdown == NextUpCountdown.COUNTDOWN) countdownTrack()
    }
}

/** Changes geometry with the fallback, so a missing episode still never crops a season poster. */
@Composable
private fun NextUpImage(candidate: NextUpCandidate, compact: Boolean) {
    val choices = remember(candidate) { candidate.artworkChoices() }
    var index by remember(choices) { mutableIntStateOf(0) }
    val artwork = choices.getOrNull(index) ?: return
    val context = LocalContext.current
    val request = remember(artwork, candidate.artworkHeaders, context) {
        ImageRequest.Builder(context).data(artwork.url).apply {
            requestHeaders(candidate.artworkHeaders)
        }.crossfade(false).build()
    }
    AsyncImage(
        model = request, contentDescription = candidate.title,
        modifier = Modifier.width(if (artwork.poster) { if (compact) 64.dp else 88.dp } else { if (compact) 120.dp else 192.dp })
            .height(if (artwork.poster) { if (compact) 96.dp else 132.dp } else { if (compact) 68.dp else 108.dp }).clip(RoundedCornerShape(8.dp)),
        contentScale = if (artwork.poster) ContentScale.Fit else ContentScale.Crop,
        colorFilter = com.ambient.tv.ui.display.uiHdrBitmapColorFilter(
            com.ambient.tv.ui.display.LocalUiHdrState.current?.headroom ?: 1f,
        ),
        onError = { index++ },
    )
}
