package com.ambient.tv.ui.common

import com.ambient.tv.ui.theme.AccentMotionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.sound.LocalUiSoundPlayer
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** Monogram source cards use the same visual language as SmartTube's 16:9 Card:
 * a single focused surface, 7dp rounded artwork, 44dp title and one metadata line.
 * The existing MediaTile remains unchanged for other providers. */
/** SmartTube-like horizontal rows use viewport-based, density-aware widths. */
internal val LocalMonogramRowCardWidth =
    androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.ui.unit.Dp?> { null }

internal fun isMonogramMediaTile(item: MediaItem): Boolean =
    item.ratingKey.startsWith("telegram:") ||
    item.ratingKey.startsWith("telegram-youtube:") ||
    item.ratingKey.startsWith("telegram-channel:")

/**
 * X clips and photos use the same SmartTube card: like a video's title and channel, the post
 * text is the title and the author leads the line under it.
 */
internal fun isXMediaCard(item: MediaItem): Boolean = com.ambient.tv.x.parseXClipKey(item.ratingKey) != null

/**
 * Title and meta line of the SmartTube card. X: the post text, then author · age · duration
 * (the author's name without the handle; not repeated when a post without text is titled by it).
 */
internal fun smartTubeCardLines(
    item: MediaItem,
    dateLabel: (Long) -> String,
    durationLabel: (Long) -> String?,
): Pair<String, String> {
    if (!isXMediaCard(item)) return item.title to monogramCardMeta(item, dateLabel, durationLabel)
    val author = com.ambient.tv.x.xCardAuthor(item)?.takeIf { it != item.title }
    return item.title to monogramCardMeta(item.copy(parentTitle = author), dateLabel, durationLabel)
}

/** A stable-height card only gets fields that the originating source actually supplied. */
internal fun monogramCardMeta(
    item: MediaItem,
    dateLabel: (Long) -> String,
    durationLabel: (Long) -> String?,
): String = buildList {
    item.parentTitle?.takeIf(String::isNotBlank)?.let(::add)
    item.addedAt?.takeIf { it > 0L }?.let { add(dateLabel(it)) }
    item.durationMs?.takeIf { it > 0L }?.let { durationLabel(it)?.let(::add) }
}.joinToString("  ·  ")

/** Square cards (Monogram audio grid), like the Radio Browser's station grid. */
internal val LocalMonogramSquareCards = androidx.compose.runtime.staticCompositionLocalOf { false }

/** The same thumbnail treatment is used by rows, grids and lists. */
@Composable
internal fun MonogramArtwork(
    item: MediaItem,
    style: MediaTileStyle,
    modifier: Modifier = Modifier,
    staggerUncached: Boolean = true,
    prioritizeUncached: Boolean = false,
) {
    val imageUrl = mediaTileImageUrl(item, style)
    val inline = remember(imageUrl) {
        imageUrl?.let { com.ambient.tv.data.telegram.parseMonogramThumbModel(it) }?.fallback
    }
    if (item.ratingKey.startsWith("telegram-channel:")) {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .4f)),
            contentAlignment = Alignment.Center) {
            if (imageUrl != null) ArtworkImage(
                imageUrl, item.title,
                Modifier.fillMaxHeight(.82f).aspectRatio(1f).clip(CircleShape),
                ContentScale.Crop,
                staggerUncached = staggerUncached,
                prioritizeUncached = prioritizeUncached,
                progressivePreview = inline,
            ) else Icon(
                Icons.Filled.AccountCircle, contentDescription = item.title,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxHeight(.64f).aspectRatio(1f),
            )
            // Unread posts, labelled like SmartTube's "new videos" so it cannot read as presence.
            if ((item.leafCount ?: 0) > 0) com.ambient.tv.ui.common.MetaBadge(
                text = androidx.compose.ui.res.stringResource(com.ambient.tv.R.string.monogram_channel_new_posts),
                emphasized = true,
                modifier = Modifier.align(Alignment.TopEnd).padding(7.dp),
            )
        }
    } else {
        // The post's inline preview is on disk already: show it at once and let the sharp
        // thumbnail cover it when loaded, instead of an empty pulsing card meanwhile.
        if (inline == null) ArtworkImage(
            imageUrl, item.title, modifier, ContentScale.Crop,
            staggerUncached = staggerUncached,
            prioritizeUncached = prioritizeUncached,
        ) else ArtworkImage(
            imageUrl, item.title, modifier, ContentScale.Crop,
            placeholder = false,
            staggerUncached = staggerUncached,
            prioritizeUncached = prioritizeUncached,
            progressivePreview = inline,
        )
    }
}

@Composable
internal fun MonogramMediaCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    requestInitialFocus: Boolean = false,
    style: MediaTileStyle = MediaTileStyle.LANDSCAPE,
    fillCell: Boolean = false,
    onInfo: (() -> Unit)? = null,
) {
    val handheld = LocalHandheldUi.current
    val resolvedStyle = resolveMediaTileStyle(style, item.type, handheld)
    val aspect = when {
        LocalMonogramSquareCards.current -> 1f
        resolvedStyle in setOf(MediaTileStyle.POSTER, MediaTileStyle.AUTO) -> 2f / 3f
        else -> 16f / 9f
    }
    val width = LocalMonogramRowCardWidth.current ?: mediaTileWidth(resolvedStyle)
    val shape = BrowseCardShape
    val artworkShape = BrowseCardArtworkShape
    val heroRow = LocalHeroRowTiles.current
    val uiSounds = LocalUiSoundPlayer.current
    val filterFocus = LocalFilterFocusState.current
    val browseFocus = LocalBrowseFocusReturnState.current
    val focusRequester = remember { FocusRequester() }
    var focused by remember(item.ratingKey) { mutableStateOf(false) }
    val activate = com.ambient.tv.ui.sound.rememberUiSoundAction(onClick = onClick)
    val info = onInfo?.let { com.ambient.tv.ui.sound.rememberUiSoundAction(onClick = it) }

    LaunchedEffect(requestInitialFocus, filterFocus, browseFocus) {
        if (browseFocus?.managesInitialFocus == true) return@LaunchedEffect
        if (requestInitialFocus && filterFocus?.allowContentAutoFocus != false && !handheld) {
            delay(120)
            if (filterFocus?.allowContentAutoFocus != false)
                runBestEffort { focusRequester.requestFocus() }
        }
    }

    val (cardTitle, meta) = remember(item, androidx.compose.ui.platform.LocalConfiguration.current.locales[0]) {
        smartTubeCardLines(item,
            dateLabel = { relativePublishedLabel(it) },
            durationLabel = { formatDuration(it) },
        )
    }
    // SmartTube cards are the full row/grid cell. Adding MediaTile's outer 8dp
    // gutters here would shrink the artwork and break density/placeholder alignment.
    val surfaceModifier = if (fillCell) modifier.fillMaxWidth()
        else modifier.wrapContentWidth(Alignment.Start).width(width)
    Surface(
        onClick = activate,
        colors = transparentSurfaceColors(),
        scale = noSurfaceScale(),
        shape = ClickableSurfaceDefaults.shape(shape),
        modifier = surfaceModifier
            .focusRequester(focusRequester)
            .browseFocusTarget(item.ratingKey)
            .mediaFocusMotion(focused)
            .activateOnTvKey(onClick = activate, onLongClick = info)
            .onFocusChanged { focus ->
                focused = focus.isFocused
                if (focus.isFocused) {
                    uiSounds?.playFocus()
                    onFocused()
                }
            },
    ) {
        AccentMotionScope(active = focused) {
            Column(
                modifier = Modifier
                    .browseCardSurface(focused, shape)
                    .padding(if (heroRow) 3.dp else 8.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                MonogramArtwork(
                    item = item,
                    style = resolvedStyle,
                    modifier = Modifier.fillMaxWidth().aspectRatio(aspect).clip(artworkShape),
                    staggerUncached = true,
                    prioritizeUncached = focused,
                )
                if (!heroRow) {
                    // SmartTube's two title lines: a long post or caption uses the whole slot
                    // instead of one scrolling line above an empty one.
                    Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
                        androidx.tv.material3.Text(
                            text = cardTitle,
                            style = MaterialTheme.typography.titleSmall.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                            maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    CenteredMarqueeTitle(
                        text = meta,
                        focused = focused,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
