package com.ambient.tv.ui.common

import com.ambient.tv.ui.theme.AccentMotionScope
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.mobile.deviceDp

import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.sound.LocalUiSoundPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.data.browse.browsePresentationKey
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.ui.theme.animatedFocusBorder
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay

private val POSTER_WIDTH = 160.dp
private val EPISODE_WIDTH = 252.dp
private val CONTINUE_WIDTH = 252.dp
/** Nearly opaque: a poster's own bright tagline often sits right where the metadata text goes. */
private val MetadataBannerFill = Color.Black.copy(alpha = 0.58f)

/**
 * Plex-style rows under a hero (Home, recommendations on TV): the hero already shows title,
 * year and metadata, so tiles drop their captions and the focused poster's metadata banner.
 * Library grids keep both.
 */
val LocalHeroRowTiles = androidx.compose.runtime.staticCompositionLocalOf { false }

/**
 * Tile size factors in those rows. The hero is a share of the screen, so its tiles are too:
 * independent of the UI scale (4K starts at 70 %), one row fills the space under it.
 */
data class HeroRowTileScale(val poster: Float = 1f, val landscape: Float = 1f)

val LocalHeroRowTileScale = androidx.compose.runtime.staticCompositionLocalOf { HeroRowTileScale() }

/**
 * [LocalHeroRowTileScale] for this screen: posters 1 at 100 % on a 540 dp tall TV screen.
 * [rowsArea] is the height under the hero; a page header of fixed dp leaves less of it, so each
 * row is capped to fit there. Landscape tiles are flat and grow further to fill the same space.
 */
@Composable
fun heroRowTileScale(rowsArea: Dp): HeroRowTileScale {
    if (LocalHandheldUi.current) return HeroRowTileScale()
    val height = with(androidx.compose.ui.platform.LocalDensity.current) {
        androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp()
    }
    val poster = minOf(height / 540.dp, (rowsArea - HeroRowChrome) / (POSTER_WIDTH * 1.5f)).coerceIn(0.5f, 2f)
    val landscape = minOf(poster * 1.25f, (rowsArea - HeroRowChrome) / (EPISODE_WIDTH * 9f / 16f)).coerceIn(0.5f, 2.5f)
    return HeroRowTileScale(poster, landscape)
}

// Row heading, paddings, focus growth and a margin to the screen edge.
private val HeroRowChrome = 85.dp

enum class MediaTileStyle { AUTO, POSTER, LANDSCAPE, EPISODE, CONTINUE }

fun resolveMediaTileStyle(style: MediaTileStyle, itemType: String, handheld: Boolean): MediaTileStyle = when (style) {
    MediaTileStyle.AUTO -> if (handheld || itemType != "episode") MediaTileStyle.POSTER else MediaTileStyle.EPISODE
    else -> style
}

/** Media cards and loading placeholders must use exactly the same Home-specific scaling. */
internal fun mediaTileHomeScale(style: MediaTileStyle, heroRow: Boolean, scale: HeroRowTileScale): Float = when {
    !heroRow -> 1f
    style == MediaTileStyle.POSTER || style == MediaTileStyle.AUTO -> scale.poster
    else -> scale.landscape
}

@Composable
internal fun mediaTileWidth(style: MediaTileStyle): Dp {
    val baseWidth = when (style) {
        MediaTileStyle.POSTER, MediaTileStyle.AUTO -> deviceDp(POSTER_WIDTH, 132.dp)
        MediaTileStyle.CONTINUE -> deviceDp(CONTINUE_WIDTH, 240.dp)
        MediaTileStyle.LANDSCAPE, MediaTileStyle.EPISODE -> deviceDp(EPISODE_WIDTH, 240.dp)
    }
    return baseWidth * rememberUhdScale() *
        mediaTileHomeScale(style, LocalHeroRowTiles.current, LocalHeroRowTileScale.current)
}

fun mediaTileImageUrl(item: MediaItem, style: MediaTileStyle): String? = when {
    // Game Home rows may mix box formats. Their artwork is always the cover, never a
    // gameplay backdrop. Older cached rows used android.resource as a fallback marker.
    isGameHomeTile(item) ->
        item.thumbUrl?.takeUnless { it.startsWith("android.resource:") }
    style == MediaTileStyle.POSTER || style == MediaTileStyle.AUTO -> item.posterArtUrl
    else -> item.landscapeArtUrl
}

/**
 * The artwork a [MediaTile] of [item] in [style] shows, for [ArtworkAheadScope]. Null for Telegram
 * cards, whose sharp thumbnails have their own bounded decoder.
 */
internal fun mediaTileAheadArtwork(item: MediaItem, style: MediaTileStyle, handheld: Boolean): String? = when {
    isMonogramMediaTile(item) -> null
    isGameHomeTile(item) -> mediaTileImageUrl(item, MediaTileStyle.POSTER)
    else -> mediaTileImageUrl(item, resolveMediaTileStyle(style, item.type, handheld))
}

internal fun mediaTileGameCoverRatio(item: MediaItem): Float? {
    if (!isGameHomeTile(item)) return null
    if (item.ratingKey.startsWith(com.ambient.tv.ui.home.MOONLIGHT_HOME_ITEM_PREFIX))
        return item.gameCoverAspectRatio?.takeIf { it.isFinite() && it > 0f } ?: 2f / 3f
    return item.gameCoverAspectRatio?.takeIf { it.isFinite() && it > 0f }
        ?: com.ambient.tv.games.library.GameCoverFormats.aspectRatio(
            systemId = item.ratingKey.substringAfterLast('|', ""), filename = item.title,
        )
}

@Composable
fun MediaTile(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    requestInitialFocus: Boolean = false,
    style: MediaTileStyle = MediaTileStyle.AUTO,
    showDescription: Boolean = true,
    /** Set for rows that contain episodes so every tile reserves the episode's extra label line. */
    reserveEpisodeLines: Boolean = false,
    /** Grid cells: take the cell's width so fewer columns mean bigger tiles, not wider gaps. */
    fillCell: Boolean = false,
    /** Optional constrained width for a viewport-limited cinematic tile. */
    overrideWidth: androidx.compose.ui.unit.Dp? = null,
    /** Menu, Info, or a long press. OK and a short tap stay [onClick]. */
    onInfo: (() -> Unit)? = null,
) {
    // Keep the visual card stable when a refresh only changes provider/playback internals.
    // A visible-field change gets a new key and therefore a new presentation object.
    val presentationKey = remember(item) { item.browsePresentationKey() }
    val visualItem = remember(item.ratingKey, presentationKey) { item }

    // Monogram and X mirror SmartTube's single-surface cards in Home, rows and grids.
    // All other sources keep the existing MediaTile presentation unchanged.
    if (isMonogramMediaTile(visualItem) || isXMediaCard(visualItem)) {
        MonogramMediaCard(
            item = visualItem,
            onClick = onClick,
            modifier = modifier,
            onFocused = onFocused,
            requestInitialFocus = requestInitialFocus,
            style = style,
            fillCell = fillCell,
            onInfo = onInfo,
        )
        return
    }
    // Games use the game library's SmartTube-style card in Home rows as well.
    if (isGameHomeTile(visualItem)) {
        GameHomeCard(
            item = visualItem,
            onClick = onClick,
            modifier = modifier,
            onFocused = onFocused,
            requestInitialFocus = requestInitialFocus,
            fillCell = fillCell,
            overrideWidth = overrideWidth,
            onInfo = onInfo,
        )
        return
    }
    val handheld = LocalHandheldUi.current
    val heroRowTiles = LocalHeroRowTiles.current
    val resolvedStyle = resolveMediaTileStyle(style, visualItem.type, handheld)
    val width = overrideWidth ?: mediaTileWidth(resolvedStyle)
    val aspectRatio = when (resolvedStyle) {
        MediaTileStyle.POSTER, MediaTileStyle.AUTO -> 2f / 3f
        MediaTileStyle.LANDSCAPE, MediaTileStyle.EPISODE, MediaTileStyle.CONTINUE -> 16f / 9f
    }

    var focused by remember { mutableStateOf(false) }
    // Home encodes live/upcoming together as an unknown duration; do not speculate on those.
    if (focused && visualItem.durationMs != null) {
        com.ambient.tv.ui.home.homeYouTubeVideoId(visualItem.ratingKey)?.let { videoId ->
            com.ambient.tv.ui.youtube.YouTubeLocalPreparation(videoId, eligible = true)
        }
    }
    val tokens = LocalUiTokens.current
    val performance = LocalPerformanceProfile.current
    val focusRequester = remember { FocusRequester() }
    // The same focus lift is used by Home rows, library grids and other provider cards.
    // Sparsam keeps a subtle layer-only tween instead of dropping the animation entirely.
    val focusScale by rememberMediaFocusScale(focused, tokens.focusScale)
    val focusElevation by androidx.compose.animation.core.animateFloatAsState(
        if (performance.allowFocusedItemShadow && focused) 5f else 0f,
        androidx.compose.animation.core.tween(if (focused) 230 else 210),
        label = "mediaTileShadow",
    )
    val filterFocus = LocalFilterFocusState.current
    val browseFocus = LocalBrowseFocusReturnState.current
    // A suppressed restore is consumed. Re-entering content must not restart an old tile request.
    LaunchedEffect(requestInitialFocus, filterFocus, browseFocus) {
        if (browseFocus?.managesInitialFocus == true) return@LaunchedEffect
        if (requestInitialFocus && filterFocus?.allowContentAutoFocus != false && !handheld) {
            delay(120)
            if (filterFocus?.allowContentAutoFocus != false) runBestEffort { focusRequester.requestFocus() }
        }
    }
    // The focus scale/shadow visually grow beyond the tile's own layout bounds (Compose
    // doesn't reserve extra space for scale(), and an unclipped shadow paints outside them
    // too). Reserving a gutter here - rather than just relying on the row/grid arrangement
    // spacing - keeps the enlarged focused tile from painting over its own label or the
    // neighboring tile regardless of which container it's placed in.
    Column(
        // Grid cells hand every item their full, often wider, width. Keep the tile at its own
        // width there so the centered labels sit under the artwork, not under the whole cell.
        modifier = if (fillCell) modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)
        else modifier.wrapContentWidth(Alignment.Start).padding(horizontal = 8.dp, vertical = 8.dp).width(width),
    ) {
        val uiSounds = LocalUiSoundPlayer.current
        val activate = com.ambient.tv.ui.sound.rememberUiSoundAction(onClick = onClick)
        val openInfo = onInfo?.let { info -> com.ambient.tv.ui.sound.rememberUiSoundAction(onClick = info) }
        val tileShape = RoundedCornerShape(tokens.cardRadius)
        Surface(
            onClick = activate,
            // The artwork and animated border own the card appearance. Do not let TV
            // Material's light inverse-surface focus fill shine through unloaded artwork.
            colors = transparentSurfaceColors(),
            // Surface applies its own default focus-scale on top of whatever scale we set via
            // the graphics-layer transform below - left at the default, the two compounded to grow well
            // beyond what the reserved padding above accounted for, and the tile bled into its
            // own label and neighboring tiles again despite that padding.
            scale = ClickableSurfaceDefaults.scale(scale = 1f, focusedScale = 1f),
            border = noSurfaceBorder(),
            shape = ClickableSurfaceDefaults.shape(shape = tileShape),
            modifier = Modifier
                .then(if (fillCell) Modifier.fillMaxWidth() else Modifier.width(width))
                .aspectRatio(aspectRatio)
                .activateOnTvKey(onClick = activate, onLongClick = openInfo)
                .graphicsLayer {
                    // Read animation state only when updating the layer, not while composing
                    // artwork, labels, metadata and playback badges on every spring frame.
                    scaleX = focusScale
                    scaleY = focusScale
                    // No second shadow layer or sudden cutoff while focus shrinks.
                    shadowElevation = focusElevation.dp.toPx()
                    shape = tileShape
                    clip = false
                }
                .focusRequester(focusRequester)
                .browseFocusTarget(visualItem.ratingKey)
                .onFocusChanged { state ->
                    focused = state.isFocused
                    if (state.isFocused) {
                        uiSounds?.playFocus()
                        onFocused()
                    }
                },
        ) {
            AccentMotionScope(active = focused) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .animatedFocusBorder(
                            focused = focused,
                            shape = tileShape,
                            // The scheme primary is already contrast-adjusted and HDR-aware.
                            focusedColor = MaterialTheme.colorScheme.primary.copy(alpha = .96f),
                        )
                        .padding(2.dp),
                ) {
                    val imageUrl = mediaTileImageUrl(visualItem, resolvedStyle)
                    // Monogram channel cards follow SmartTube's round-avatar treatment.
                    // Content remains the normal shared card/focus component on TV and phone.
                    if (visualItem.ratingKey.startsWith("telegram-channel:")) {
                        Box(
                            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .45f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (imageUrl != null) ArtworkImage(
                                model = imageUrl, title = visualItem.title,
                                modifier = Modifier.fillMaxHeight(.82f).aspectRatio(1f).clip(CircleShape),
                                contentScale = ContentScale.Crop,
                                staggerUncached = true,
                                prioritizeUncached = focused,
                            ) else Icon(
                                Icons.Filled.AccountCircle, contentDescription = visualItem.title,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxHeight(.64f).aspectRatio(1f),
                            )
                        }
                    } else MediaArtworkWithStreamIcons(
                        item = visualItem,
                        model = imageUrl,
                        title = visualItem.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(tileShape),
                        staggerUncachedArtwork = true,
                        prioritizeUncachedArtwork = focused,
                    )

                    val progress = visualItem.progressFraction?.takeIf { it > 0f && it < 1f }

                    // Only while focused, so unfocused posters stay clean.
                    if (!heroRowTiles) MediaMetadataOverlay(
                        item = visualItem,
                        focused = focused,
                        // The progress bar runs along the bottom edge; the text stays clear of it.
                        bottomInset = if (progress != null) PlaybackStatusBarHeight else 0.dp,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(bottomStart = tokens.cardRadius, bottomEnd = tokens.cardRadius)),
                    )

                    // One spot for the watch state on every tile: a check once seen, otherwise the
                    // number of episodes still to watch.
                    val watchBadge = if (visualItem.isWatched) "✓" else visualItem.unwatchedLeafCount?.takeIf { it > 0 }?.toString()
                    watchBadge?.let {
                        MetaBadge(text = it, emphasized = true, modifier = Modifier.align(Alignment.TopEnd).padding(7.dp))
                    }
                    // Resolution mirrors it in the opposite corner instead of crowding the metadata banner.
                    if (remember(visualItem) { isUhd(visualItem) }) {
                        MetaBadge(text = UHD_LABEL, emphasized = true, modifier = Modifier.align(Alignment.TopStart).padding(7.dp))
                    }

                    progress?.let { fraction ->
                        PlaybackStatusBar(
                            progress = fraction,
                            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // Extra gap so the poster's focus-scale growth never bleeds down into its own
        // label text below (the outer Column padding only guards the top/bottom of the
        // whole tile, not this internal seam).
        if (!heroRowTiles) {
            Spacer(modifier = Modifier.height(6.dp))
            when (resolvedStyle) {
                // A season's own episode list already sits under the series; only feed rows repeat it.
                MediaTileStyle.LANDSCAPE, MediaTileStyle.CONTINUE -> EpisodeLabels(visualItem, focused, showDescription, showSeriesTitle = true, reserveEpisodeLines = reserveEpisodeLines)
                MediaTileStyle.EPISODE -> EpisodeLabels(visualItem, focused, showDescription)
                else -> PosterLabels(visualItem, focused, reserveEpisodeLines)
            }
        }
    }
}

/** Plex-style season/episode marker ("S1 · E3"); the bare episode number when the season is unknown. */
@Composable
private fun seasonEpisodeLabel(item: MediaItem): String? {
    val episode = item.index ?: return null
    return item.parentIndex?.let { season -> "S$season · E$episode" }
        ?: stringResource(R.string.media_episode_short_label, episode)
}

@Composable
private fun SecondaryLabel(text: String, focused: Boolean = false) {
    CenteredMarqueeTitle(
        text = text,
        focused = focused,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The closing facts line (year, season and episode, runtime), centered under the titles. */
@Composable
private fun MetadataLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun MediaMetadataOverlay(
    item: MediaItem,
    focused: Boolean,
    modifier: Modifier = Modifier,
    bottomInset: Dp = 0.dp,
) {
    // The metadata strip sits on the artwork; draw it only while this tile is focused.
    if (!focused) return
    val primaryLine = focusedPrimaryMetadata(item)
    val highlightLine = remember(item) { focusedTechnicalHighlights(item) }
    if (primaryLine.isBlank() && highlightLine.isBlank()) return

    Column(
        modifier = modifier
            .artworkAccentSurface(
                shape = RectangleShape,
                accent = MaterialTheme.colorScheme.primary,
                baseColor = MetadataBannerFill,
            )
            .padding(start = 8.dp, end = 8.dp, top = 5.dp, bottom = 5.dp + bottomInset),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (primaryLine.isNotBlank()) {
            Text(
                text = primaryLine,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = Color.White.copy(alpha = 0.96f),
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
        if (highlightLine.isNotBlank()) {
            Text(
                text = highlightLine,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Provider-specific upload date: all other MediaTile sources retain their original labels. */
private fun monogramPublishedLabel(item: MediaItem): String? =
    item.addedAt?.takeIf { it > 0L && (
        item.ratingKey.startsWith("telegram:") ||
        item.ratingKey.startsWith("telegram-youtube:")
    ) }?.let { relativePublishedLabel(it) }

/** The same four slots for every provider and type: year, length, age rating, score. */
@Composable
private fun focusedPrimaryMetadata(item: MediaItem): String = buildList {
    item.year?.let { add(it.toString()) }
    monogramPublishedLabel(item)?.let(::add)
    focusedLengthLabel(item)?.let(::add)
    item.contentRating?.takeIf { it.isNotBlank() }?.let { rating ->
        val age = parseContentAge(rating)
        add(age?.let { "$it+" } ?: rating.trim())
    }
    primaryFiveStarScore(item)?.let { add("★ %.1f".format(it)) }
}.joinToString(" · ")

/** How long a title runs, or how much a show, season or collection holds. */
@Composable
private fun focusedLengthLabel(item: MediaItem): String? = when (item.type) {
    // Plex reports a typical episode runtime as a show's duration, Jellyfin and Emby often none.
    "show", "season" -> item.leafCount?.takeIf { it > 0 }?.let { stringResource(R.string.media_episode_count, it) }
    "collection" -> item.leafCount?.takeIf { it > 0 }?.let { stringResource(R.string.collection_item_count, it) }
    else -> formatDuration(item.durationMs)
}

private fun primaryFiveStarScore(item: MediaItem): Double? = when {
    item.rating != null -> normalizeRatingToFive(item.rating, 10.0)
    item.audienceRating != null -> normalizeRatingToFive(item.audienceRating, 10.0)
    item.criticRating != null -> normalizeRatingToFive(item.criticRating, 100.0)
    else -> null
}

private const val UHD_LABEL = "4K"

private fun isUhd(item: MediaItem): Boolean = MediaItemStreamProperties(item).any { it.label == UHD_LABEL }

/** HDR and object audio; 4K has its own corner badge. */
private fun focusedTechnicalHighlights(item: MediaItem): String {
    // At most three distinct visible labels, in original stream order. Stop as soon as
    // the output is complete rather than mapping, deduplicating and slicing every property.
    var first: String? = null
    var second: String? = null
    for (property in MediaItemStreamProperties(item)) {
        val label = property.label
        val highlight = when {
            label.contains("DOLBY VISION", ignoreCase = true) -> label
            label.startsWith("HDR", ignoreCase = true) -> label
            label.equals("HLG", ignoreCase = true) -> label
            label.contains("ATMOS", ignoreCase = true) -> "ATMOS"
            else -> continue
        }
        if (highlight == first || highlight == second) continue
        if (first == null) first = highlight
        else if (second == null) second = highlight
        else return "$first · $second · $highlight"
    }
    return if (second != null) "$first · $second" else first.orEmpty()
}

@Composable
private fun PosterLabels(item: MediaItem, focused: Boolean, reserveEpisodeLines: Boolean = false) {
    CenteredMarqueeTitle(
        text = item.posterTitle,
        focused = focused,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(top = 7.dp),
    )
    // Episodes read like Plex: series title, episode name, then season and episode number.
    // Seasons carry the series poster title; their own name ("Season 1") is what tells them apart.
    val episodeTitle = item.title.takeIf { (item.type == "episode" || item.type == "season") && it.isNotBlank() && it != item.posterTitle }
    val secondary = buildList {
        when (item.type) {
            "episode" -> seasonEpisodeLabel(item)?.let(::add)
            "show", "season" -> {
                item.year?.let { add(it.toString()) }
                item.leafCount?.let { add(stringResource(R.string.media_episode_count, it)) }
            }
            else -> {
                item.year?.let { add(it.toString()) }
                monogramPublishedLabel(item)?.let(::add)
            }
        }
    }.joinToString(" · ")
    episodeTitle?.let { SecondaryLabel(it, focused) }
    if (secondary.isNotBlank()) MetadataLabel(secondary)
    if (reserveEpisodeLines) {
        // Keeps the row height stable while tiles with and without an episode line scroll past.
        repeat(2 - (if (episodeTitle != null) 1 else 0) - (if (secondary.isNotBlank()) 1 else 0)) { SecondaryLabel("") }
    }
}

@Composable
private fun EpisodeLabels(
    item: MediaItem,
    focused: Boolean,
    showDescription: Boolean = true,
    showSeriesTitle: Boolean = false,
    reserveEpisodeLines: Boolean = false,
) {
    val seriesTitle = item.grandparentTitle?.takeIf { showSeriesTitle && item.type == "episode" && it.isNotBlank() }
    if (seriesTitle != null) {
        CenteredMarqueeTitle(
            text = seriesTitle,
            focused = focused,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(top = 7.dp),
        )
        SecondaryLabel(item.title, focused)
        MetadataLabel(listOfNotNull(seasonEpisodeLabel(item), formatDuration(item.durationMs)).joinToString(" · "))
    } else {
        val metadata = buildList {
            item.parentTitle?.takeIf { it.isNotBlank() }?.let(::add)
            monogramPublishedLabel(item)?.let(::add)
            item.index?.let { add(stringResource(R.string.media_episode_short_label, it)) }
            formatDuration(item.durationMs)?.let(::add)
        }.joinToString(" · ")
        CenteredMarqueeTitle(
            text = item.title,
            focused = focused,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(top = 7.dp),
        )
        if (metadata.isNotBlank()) MetadataLabel(metadata)
        // Keeps the row height stable while tiles with and without a series line scroll past.
        if (reserveEpisodeLines) repeat(if (metadata.isBlank()) 2 else 1) { SecondaryLabel("") }
    }
    if (showDescription) {
        // Reserve 2 lines whenever descriptions are enabled so tiles in the same row keep
        // identical heights. Recommendation rows disable this block entirely.
        Text(
            text = item.summary?.takeIf { it.isNotBlank() } ?: "",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            minLines = 2,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
    if (item.progressFraction != null && !item.isWatched) {
        item.remainingMs?.let { remaining ->
            Text(
                text = stringResource(R.string.media_remaining, formatDuration(remaining) ?: ""),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** [showDescription] mirrors [MediaTile]'s flag: off, only the title line sits under the artwork. */
@Composable
fun SkeletonTile(
    modifier: Modifier = Modifier,
    style: MediaTileStyle = MediaTileStyle.POSTER,
    showDescription: Boolean = true,
    /** False for a static placeholder (detail rows). Sparsam stays flat either way. */
    shimmer: Boolean = true,
    /** Match [MediaTile]'s fillCell so grid placeholders have the loaded tiles' size. */
    fillCell: Boolean = false,
) {
    if (shimmer && !LocalPerformanceProfile.current.reducedEffects) {
        ShimmeringSkeletonTile(modifier, style, showDescription, fillCell)
    } else {
        SkeletonTileContent(modifier, style, showDescription, fillCell) { SkeletonPulseCurve.REST_ALPHA }
    }
}

@Composable
private fun ShimmeringSkeletonTile(
    modifier: Modifier,
    style: MediaTileStyle,
    showDescription: Boolean,
    fillCell: Boolean,
) {
    // One shared pulse for every placeholder on screen instead of one infinite transition per
    // tile (up to 72 while a grid loads). Read at draw time, so tiles do not recompose per frame.
    val pulse = rememberSharedPulse(SharedSkeletonPulse)
    SkeletonTileContent(modifier, style, showDescription, fillCell) { pulse.value }
}

@Composable
private fun SkeletonTileContent(
    modifier: Modifier,
    style: MediaTileStyle,
    showDescription: Boolean,
    fillCell: Boolean,
    alpha: () -> Float,
) {
    val tokens = LocalUiTokens.current
    val fill = MaterialTheme.colorScheme.surfaceVariant
    val tileShape = RoundedCornerShape(tokens.cardRadius)
    val textShape = RoundedCornerShape(3.dp)
    val resolvedStyle = when (style) {
        MediaTileStyle.AUTO -> MediaTileStyle.POSTER
        else -> style
    }
    val tileWidth = mediaTileWidth(resolvedStyle)
    val tileAspect = when (resolvedStyle) {
        MediaTileStyle.POSTER, MediaTileStyle.AUTO -> 2f / 3f
        else -> 16f / 9f
    }
    Column(
        modifier = (if (fillCell) modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)
        else modifier.wrapContentWidth(Alignment.Start).padding(horizontal = 8.dp, vertical = 8.dp).width(tileWidth)),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .then(if (fillCell) Modifier.fillMaxWidth() else Modifier.width(tileWidth))
                .aspectRatio(tileAspect)
                .clip(tileShape).artworkSkeletonPlate(alpha),
        )
        // Placeholders match the loaded tile, which has no captions under a hero.
        val captions = !LocalHeroRowTiles.current
        if (captions) Box(
            Modifier
                .fillMaxWidth(0.82f)
                .height(13.dp)
                .clip(textShape)
                .graphicsLayer {
                    this.alpha = alpha()
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                }
                .drawBehind { drawRect(fill, alpha = 0.88f) },
        )
        if (captions && showDescription) Box(
            Modifier
                .fillMaxWidth(0.52f)
                .height(10.dp)
                .clip(textShape)
                .graphicsLayer {
                    this.alpha = alpha()
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                }
                .drawBehind { drawRect(fill, alpha = 0.72f) },
        )
    }
}
