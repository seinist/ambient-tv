package com.ambient.tv.ui.player

import com.ambient.tv.ui.common.requestHeaders
import coil3.request.crossfade
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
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
        key(candidate.source, candidate.mediaId, creditsCountdown, leadSeconds, countdownSeekVersion, countdownPlaying) {
            val target = nextUpProgressFraction(remainingMs, leadSeconds)
            val running = countdownPlaying && interactive && target > 0f
            val animated = remember { androidx.compose.animation.core.Animatable(target) }
            // The transport clock arrives about twice a second. Chasing each sample with a short
            // tween moved the bar in visible steps; instead it runs continuously to zero and each
            // sample only corrects its speed.
            androidx.compose.runtime.LaunchedEffect(running, remainingMs, leadSeconds) {
                if (!running || nextUpCountdownNeedsSnap(animated.value, target, leadSeconds)) animated.snapTo(target)
                if (running) animated.animateTo(0f, tween(nextUpCountdownRunMs(remainingMs), easing = LinearEasing))
            }
            // Read in the track's layout phase (as on main): no recomposition per frame.
            val progress = animated.asState()
            PlayerOsdProgressTrack(progress = progress, modifier = Modifier.fillMaxWidth())
        }
    }
    if (minimal) {
        MinimalNextUpCard(candidate, secondsRemaining, autoplay, stillWatching,
            onPlayNow, onDismiss, modifier, playFocus, interactive, actionModifier, footerButtons, countdownTrack)
        return
    }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .then(if (handheld) Modifier.widthIn(max = 560.dp).fillMaxWidth() else Modifier.width(560.dp))
            .background(Color(0xF216181B), shape)
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
            .padding(if (handheld) 14.dp else 20.dp),
        verticalArrangement = Arrangement.spacedBy(if (handheld) 10.dp else 14.dp),
    ) {
        val countdown = nextUpCountdown(autoplay, stillWatching, secondsRemaining)
        val countdownText = when (countdown) {
            NextUpCountdown.CONFIRMATION -> stringResource(R.string.next_up_confirm)
            // The footer toggle already says that autoplay is off.
            NextUpCountdown.DISABLED -> if (onAutoplayChanged != null) "" else stringResource(R.string.next_up_autoplay_off)
            NextUpCountdown.READY -> stringResource(R.string.next_up_ready)
            NextUpCountdown.COUNTDOWN -> stringResource(
                if (candidate.mediaType == "episode") R.string.next_up_episode_starts_in else R.string.next_up_item_starts_in,
                secondsRemaining,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (stillWatching) R.string.next_up_still_watching else R.string.next_up_title),
                modifier = if (handheld) Modifier.weight(1f) else Modifier,
                color = Color.White.copy(alpha = 0.72f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            )
            // Keep the countdown on its own line on narrow phones.
            if (!handheld) {
                Text(
                    text = countdownText,
                    modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                )
            }
        }
        if (handheld && countdownText.isNotEmpty()) {
            Text(countdownText, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        if (countdown == NextUpCountdown.COUNTDOWN) {
            countdownTrack()
        }
        Row(horizontalArrangement = Arrangement.spacedBy(if (handheld) 12.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
            NextUpImage(candidate, compact = handheld)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(candidate.title, color = Color.White, fontSize = if (handheld) 18.sp else 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (candidate.subtitle.isNotBlank()) Text(candidate.subtitle, color = Color.White.copy(alpha = 0.64f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val metadata = buildList {
                    if (candidate.mediaType == "episode") {
                        candidate.season?.takeIf { it >= 0 }?.let { add("S${it.toString().padStart(2, '0')}") }
                        candidate.episode?.takeIf { it > 0 }?.let { add("E${it.toString().padStart(2, '0')}") }
                    } else candidate.year?.takeIf { it > 0 }?.let { add(it.toString()) }
                    candidate.durationMs?.takeIf { it >= 60_000 }?.let {
                        add(stringResource(R.string.next_up_runtime_minutes, it / 60_000))
                    }
                    candidate.contentRating?.trim()?.takeIf(String::isNotBlank)?.let {
                        val fsk = com.ambient.tv.ui.common.parseGermanFskAge(it)
                        add(if (fsk != null) "FSK $fsk" else it)
                    }
                }.joinToString(" · ")
                if (metadata.isNotBlank()) Text(metadata, color = Color.White.copy(alpha = 0.55f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // Autoplay and Close stay together at the left. Long labels and optional
        // credits controls wrap; the primary action stays at the end of its line.
        CompositionLocalProvider(LocalDialogButtonFocus provides footerButtons) {
            FlowRow(
                modifier = actionModifier,
                horizontalArrangement = Arrangement.spacedBy(if (handheld) 8.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                onAutoplayChanged?.let { change ->
                    TvActionButton(
                        stringResource(if (autoplay) R.string.next_up_autoplay_on else R.string.next_up_autoplay_off),
                        { change(!autoplay) },
                        modifier = Modifier.align(Alignment.CenterVertically).semantics {
                            role = Role.Switch
                            toggleableState = ToggleableState(autoplay)
                        },
                        selected = autoplay,
                        prominent = false,
                    )
                }
                TvActionButton(
                    stringResource(if (creditsCountdown) R.string.next_up_keep_watching else R.string.next_up_close),
                    onDismiss,
                    Modifier.align(Alignment.CenterVertically),
                )
                onSkipCredits?.let {
                    TvActionButton(stringResource(R.string.player_skip_credits), it, Modifier.align(Alignment.CenterVertically))
                }
                Box(
                    // FlowRow uses intrinsic width to decide where a weighted child wraps.
                    // Reserve the full label before taking the remaining space on that line.
                    modifier = Modifier.weight(1f).width(IntrinsicSize.Max).align(Alignment.CenterVertically),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    TvActionButton(
                        stringResource(if (stillWatching) R.string.next_up_continue else R.string.next_up_play_now),
                        onPlayNow,
                        Modifier.focusRequester(playFocus),
                        prominent = true,
                    )
                }
            }
        }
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
    Column(
        modifier = modifier.widthIn(max = 400.dp).fillMaxWidth()
            .background(Color(0xF216181B), shape)
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
            .padding(if (handheld) 14.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Natural wrapping preserves readable text for narrow handsets and larger font scales.
        FlowRow(
            Modifier.fillMaxWidth(),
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
        if (countdown == NextUpCountdown.COUNTDOWN) countdownTrack()
        Text(candidate.title, color = Color.White, fontSize = if (handheld) 18.sp else 20.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        CompositionLocalProvider(LocalDialogButtonFocus provides footerButtons) {
            FlowRow(
                modifier = actionModifier,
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
