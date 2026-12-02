package com.ambient.tv.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.input.key.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay

/**
 * Focusable background playback shortcut, showing cover, title and progress.
 * Opening the card resumes fullscreen playback; transport controls live in the player OSD.
 * Provider-specific artwork is supplied through [PlaybackMetadata].
 */
@Composable
fun BackgroundPlaybackBar(
    onOpen: (String) -> Unit,
    onFocusExit: () -> Unit = {},
    onClose: () -> Unit = {},
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onExpand: () -> Unit = {},
    onFocusOwnershipChanged: (Boolean) -> Unit = {},
) {
    val session = BackgroundPlaybackSession.snapshot.collectAsState()
    val metadata = rememberMiniPlayerMetadata(session).value
    var barHasFocus by remember { mutableStateOf(false) }
    var compactHadFocus by remember { mutableStateOf(false) }
    var barHadFocus by remember { mutableStateOf(false) }
    val artworkFocus = remember { FocusRequester() }
    DisposableEffect(Unit) { onDispose { onFocusOwnershipChanged(false) } }

    LaunchedEffect(barHasFocus, metadata) {
        if (!barHasFocus && metadata != null) {
            delay(80)
            barHadFocus = false
            if (compact) compactHadFocus = false
        }
    }
    LaunchedEffect(compact) {
        if (!compact && compactHadFocus) {
            withFrameNanos { }
            runBestEffort { artworkFocus.requestFocus() }
            compactHadFocus = false
        }
    }
    LaunchedEffect(metadata, barHadFocus) {
        if (metadata == null && barHadFocus) {
            delay(16)
            onFocusExit()
            barHadFocus = false
        }
    }
    metadata ?: return

    if (compact) {
        val playing by rememberMiniPlayerPlaying(session)
        var focused by remember { mutableStateOf(false) }
        Box(
            modifier = modifier
                .height(58.dp)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) compactHadFocus = true
                    onFocusOwnershipChanged(it.hasFocus)
                    barHasFocus = it.hasFocus
                    if (it.hasFocus) barHadFocus = true
                }
                .border(1.5.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(8.dp))
                .activateOnTvKey(onClick = onExpand)
                .clickable(onClick = onExpand)
                .padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            PlaybackArtworkCard(
                artworkUrl = metadata.artworkUrl, fallbackUrls = metadata.artworkFallbackUrls,
                title = metadata.title, headers = metadata.artworkHeaders,
                modifier = Modifier.size(44.dp), contentScale = ContentScale.Crop,
                fallbackContent = {
                    MiniPlayerArtworkFallback(
                        title = metadata.title,
                        source = metadata.source,
                        playing = playing,
                        audioOnly = !metadata.hasVideo,
                    )
                },
            )
            Icon(
                if (playing) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                contentDescription = metadata.title,
                modifier = Modifier.align(Alignment.BottomEnd).background(Color.Black.copy(alpha = 0.8f), RoundedCornerShape(4.dp)).size(18.dp),
                tint = Color.White,
            )
        }
        return
    }

    val artworkShape = when {
        metadata.artworkAspectRatio >= 1.2f -> "landscape"
        metadata.artworkAspectRatio <= 0.8f -> "poster"
        else -> "square"
    }
    val secondaryLine = metadata.subtitle.takeIf(String::isNotBlank)
    var artworkFocused by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { onFocusOwnershipChanged(it.hasFocus); barHasFocus = it.hasFocus; if (it.hasFocus) barHadFocus = true }
            // The card is the only focus target. Left/Right leave the sidebar as before.
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
                ) { onClose(); true } else false
            }
            .focusGroup()
            .background(Color.White.copy(alpha = 0.045f), RoundedCornerShape(12.dp))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(artworkFocus)
                .onFocusChanged { artworkFocused = it.isFocused }
                .border(1.5.dp, if (artworkFocused) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(8.dp))
                .activateOnTvKey(onClick = { onOpen(metadata.route) })
                .clickable { onOpen(metadata.route) }
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!metadata.artworkUrl.isNullOrBlank() || metadata.artworkFallbackUrls.isNotEmpty()) {
                PlaybackArtworkCard(
                    artworkUrl = metadata.artworkUrl,
                    fallbackUrls = metadata.artworkFallbackUrls,
                    title = metadata.title,
                    modifier = when (artworkShape) {
                        "landscape" -> Modifier.width(72.dp).height(42.dp)
                        "poster" -> Modifier.width(40.dp).height(60.dp)
                        else -> Modifier.size(46.dp)
                    },
                    headers = metadata.artworkHeaders,
                    contentScale = ContentScale.Crop,
                )
            }

            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = metadata.title,
                    color = Color.White.copy(alpha = 0.96f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1500),
                )
                if (secondaryLine != null) {
                    Text(
                        text = secondaryLine,
                        color = Color.White.copy(alpha = 0.60f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1500),
                    )
                }
                Row(Modifier.height(22.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    com.ambient.tv.ui.common.MediaSystem.fromKey(metadata.source)?.let {
                        com.ambient.tv.ui.common.SystemLogo(it, size = 16.dp)
                    }
                    MiniPlayerClockText(session)
                }
            }
        }

        MiniPlayerProgressTrack(session)

    }
}

internal fun miniPlayerDurationMs(session: BackgroundPlaybackSession.Snapshot): Long {
    val metadata = session.metadata ?: return 0L
    return session.status.durationMs.takeIf { it > 0L }
        ?: (metadata.durationMs - metadata.timelineOffsetMs).coerceAtLeast(0L)
}

/** 0…1 through the item (or the live programme), null when unknown. */
internal fun miniPlayerProgress(session: BackgroundPlaybackSession.Snapshot, nowMs: () -> Long = System::currentTimeMillis): Float? {
    val metadata = session.metadata ?: return null
    val durationMs = miniPlayerDurationMs(session)
    return when {
        metadata.isLive && metadata.liveProgramStartMs != null && metadata.liveProgramEndMs != null -> {
            val span = metadata.liveProgramEndMs - metadata.liveProgramStartMs
            if (span > 0L) ((nowMs() - metadata.liveProgramStartMs).toFloat() / span.toFloat()).coerceIn(0f, 1f) else null
        }
        !metadata.isLive && durationMs > 0L ->
            (session.status.positionMs.coerceAtLeast(0L).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        else -> null
    }
}

/** Projection helpers read the same atomic snapshot; no independent clocks or extra collectors. */
@Composable
internal fun rememberMiniPlayerMetadata(session: State<BackgroundPlaybackSession.Snapshot>): State<PlaybackMetadata?> =
    remember(session) { derivedStateOf(structuralEqualityPolicy()) { session.value.metadata } }

@Composable
internal fun rememberMiniPlayerPlaying(session: State<BackgroundPlaybackSession.Snapshot>): State<Boolean> =
    remember(session) { derivedStateOf(structuralEqualityPolicy()) { session.value.playing } }

internal data class MiniPlayerClock(val live: Boolean, val positionSecond: Long, val durationSecond: Long) {
    fun label(): String = if (live) "LIVE" else
        "${miniFormatDuration(positionSecond * 1000L)} / ${miniFormatDuration(durationSecond * 1000L)}"
}

internal fun miniPlayerClock(session: BackgroundPlaybackSession.Snapshot): MiniPlayerClock =
    if (session.metadata?.isLive == true) MiniPlayerClock(true, 0L, 0L)
    else MiniPlayerClock(false, session.status.positionMs.coerceAtLeast(0L) / 1000L,
        miniPlayerDurationMs(session).coerceAtLeast(0L) / 1000L)

@Composable
internal fun rememberMiniPlayerClock(session: State<BackgroundPlaybackSession.Snapshot>): State<MiniPlayerClock> =
    remember(session) { derivedStateOf(structuralEqualityPolicy()) { miniPlayerClock(session.value) } }

@Composable
internal fun rememberMiniPlayerProgress(session: State<BackgroundPlaybackSession.Snapshot>): State<Float?> =
    remember(session) { derivedStateOf(structuralEqualityPolicy()) { miniPlayerProgress(session.value) } }

@Composable
private fun MiniPlayerClockText(session: State<BackgroundPlaybackSession.Snapshot>) {
    val clock by rememberMiniPlayerClock(session)
    val label = remember(clock) { clock.label() }
    Text(text = label, color = com.ambient.tv.ui.theme.LocalPlaybackAccent.current.text,
        fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun MiniPlayerProgressTrack(session: State<BackgroundPlaybackSession.Snapshot>) {
    val progress = rememberMiniPlayerProgress(session)
    val available by remember(progress) {
        derivedStateOf(structuralEqualityPolicy()) { progress.value != null }
    }
    if (available) com.ambient.tv.ui.common.PlaybackStatusBar(
        progress = progress,
        modifier = Modifier.fillMaxWidth(),
        trackColor = Color.White.copy(alpha = 0.11f),
    )
}

/**
 * Non-focusable reminder at the collapsed menu's bottom edge that something plays in the
 * background. Focus reaches the real [BackgroundPlaybackBar] through the opened menu.
 */
@Composable
fun BackgroundPlaybackIndicator(modifier: Modifier = Modifier) {
    val session = BackgroundPlaybackSession.snapshot.collectAsState()
    val metadata = rememberMiniPlayerMetadata(session).value ?: return
    val playing by rememberMiniPlayerPlaying(session)
    val progressState = rememberMiniPlayerProgress(session)
    val track = Color.White.copy(alpha = 0.18f)
    val accent = com.ambient.tv.ui.theme.LocalPlaybackAccent.current.indicator
    Box(
        modifier
            .size(56.dp)
            .background(Color.Black, androidx.compose.foundation.shape.CircleShape)
            .drawWithCache {
                // Retain ring geometry across transport ticks. Progress runs clockwise from the top.
                val stroke = 3.dp.toPx()
                val inset = stroke / 2
                val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
                val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
                val style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                onDrawBehind {
                    val progress = progressState.value
                    drawArc(track, -90f, 360f, false, topLeft, arcSize, style = style)
                    miniPlayerRingSweep(progress, metadata.isLive)?.let { sweep ->
                        // Unknown live duration: a steady, dim accent ring, not fake progress.
                        val liveUnknown = progress == null && metadata.isLive
                        drawArc(
                            if (liveUnknown) accent.copy(alpha = if (playing) 0.75f else 0.36f) else accent,
                            -90f, sweep, false, topLeft, arcSize, style = style,
                        )
                    }
                }
            }
            .padding(5.dp),
        contentAlignment = Alignment.Center,
    ) {
        PlaybackArtworkCard(
            artworkUrl = metadata.artworkUrl, fallbackUrls = metadata.artworkFallbackUrls,
            title = metadata.title, headers = metadata.artworkHeaders,
            modifier = Modifier.size(46.dp), contentScale = ContentScale.Crop,
            shape = androidx.compose.foundation.shape.CircleShape,
            fallbackContent = {
                MiniPlayerArtworkFallback(
                    title = metadata.title,
                    source = metadata.source,
                    playing = playing,
                    audioOnly = !metadata.hasVideo,
                )
            },
        )
        Icon(
            if (playing) Icons.Filled.PlayArrow else Icons.Filled.Pause,
            contentDescription = metadata.title,
            modifier = Modifier.align(Alignment.BottomEnd).background(Color.Black.copy(alpha = 0.8f), androidx.compose.foundation.shape.CircleShape).size(16.dp),
            tint = Color.White,
        )
    }
}

internal fun miniFormatDuration(ms: Long): String = com.ambient.tv.ui.common.formatPlaybackClock(ms)
