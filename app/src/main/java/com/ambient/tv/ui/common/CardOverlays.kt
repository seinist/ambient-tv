package com.ambient.tv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.theme.LocalAccentStyle
import com.ambient.tv.ui.theme.LocalPlaybackAccent
import com.ambient.tv.ui.theme.accentBrush

/*
 * Card overlays shared by media and YouTube cards: the playback strip along the bottom carries
 * the whole watch state (partial = started, full = watched); the top-right corner holds the
 * status (a check once watched, else the episodes still to watch); 4K is a quiet tag top-left.
 * Only the watch state uses the accent, so it never competes with technical tags.
 */

/** Inset of the corner overlays; with the 2 dp focus-border gap it keeps their corners concentric to the card's. */
private val CardOverlayInset = 7.dp
private val CardOverlayGlass = Color(0xFF0A0B0E).copy(alpha = 0.70f)
private val CardOverlayEdge = Color.White.copy(alpha = 0.22f)

/** Below this card width (dense grids, phone posters) the corner overlays step down one size. */
private val CompactCardWidth = 136.dp
private const val COMPACT_OVERLAY_SCALE = 0.8f

/**
 * Scales a corner overlay from its own corner once the card (the overlay's incoming max width)
 * is compact. Measured in layout, so it costs no composition and follows every grid density.
 */
private fun Modifier.cardOverlayScale(origin: TransformOrigin): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val compact = constraints.hasBoundedWidth && constraints.maxWidth < CompactCardWidth.roundToPx()
    layout(placeable.width, placeable.height) {
        if (compact) placeable.placeWithLayer(0, 0) {
            scaleX = COMPACT_OVERLAY_SCALE
            scaleY = COMPACT_OVERLAY_SCALE
            transformOrigin = origin
        } else placeable.place(0, 0)
    }
}

/**
 * The strip's fill for a card: the position while started (also when watching again), full once
 * watched, else none.
 */
internal fun cardWatchStripProgress(watched: Boolean, progress: Float?): Float? = when {
    progress != null && progress.isFinite() && progress > 0f && progress < 1f -> progress
    watched -> 1f
    else -> null
}

/**
 * Watch state of one card. Call inside the card's artwork box (clipped to the card shape).
 * [episodesLeft] is shown only while the item is not watched.
 */
@Composable
internal fun BoxScope.CardWatchOverlay(watched: Boolean, progress: Float?, episodesLeft: Int? = null) {
    val corner = Modifier.align(Alignment.TopEnd).cardOverlayScale(TransformOrigin(1f, 0f)).padding(CardOverlayInset)
    when {
        watched -> CardWatchedMark(corner)
        episodesLeft != null && episodesLeft > 0 -> CardCountBadge(episodesLeft, corner)
    }
    cardWatchStripProgress(watched, progress)?.let { fraction ->
        PlaybackStatusBar(progress = fraction, modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth())
    }
}

/** Accent disc with a drawn check: the same accent and material as the playback strip. */
@Composable
private fun CardWatchedMark(modifier: Modifier) {
    val accent = LocalPlaybackAccent.current.indicator
    val style = LocalAccentStyle.current
    val description = stringResource(R.string.media_watched_badge)
    Box(
        modifier
            .size(22.dp)
            .semantics { contentDescription = description }
            .border(2.dp, Color.Black.copy(alpha = 0.45f), CircleShape)
            .padding(1.dp)
            .drawBehind { drawCircle(accentBrush(accent, style)) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = if (accent.luminance() > 0.4f) Color(0xFF15120A) else Color.White,
        )
    }
}

/** Neutral counter of the episodes still to watch. */
@Composable
private fun CardCountBadge(count: Int, modifier: Modifier) {
    Box(
        modifier
            .height(22.dp)
            .widthIn(min = 22.dp)
            .background(CardOverlayGlass, CircleShape)
            .border(1.dp, CardOverlayEdge, CircleShape)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = count.toString(),
            color = Color.White,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** Quiet resolution tag for the card's top-left corner. */
@Composable
internal fun BoxScope.CardUhdTag() {
    CardTechTag("4K", Modifier.align(Alignment.TopStart).cardOverlayScale(TransformOrigin(0f, 0f)).padding(CardOverlayInset))
}

/** The same quiet tag outside a card (settings previews). */
@Composable
internal fun CardTechTag(text: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier
            .background(CardOverlayGlass, shape)
            .border(1.dp, CardOverlayEdge, shape)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = Color(0xFFF2F3F5),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.06.em,
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
}
