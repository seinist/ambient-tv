package com.ambient.tv.ui.player

import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.mobile.deviceDp
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.focusable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.basicMarquee
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.LocalPlayerPlayPauseFocus

/**
 * Shared player chrome based on the Plex/Jellyfin player. Provider-specific players should use
 * these primitives instead of creating their own OSD geometry, typography or clock treatment.
 */
@Composable
fun ReferencePlayerOverlayBackground(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.04f),
                    0.48f to Color.Transparent,
                    0.72f to Color.Black.copy(alpha = 0.42f),
                    1f to Color.Black.copy(alpha = 0.94f),
                ),
            ),
    )
}

@Composable
fun BoxScope.ReferencePlayerClock(
    modifier: Modifier = Modifier,
    liveLabel: String? = null,
) {
    val clock = com.ambient.tv.ui.common.LocalClockSettings.current
    if (!clock.inPlayer && liveLabel.isNullOrBlank()) return
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (clock.inPlayer) com.ambient.tv.ui.common.AmbientClock(clock)
        if (!liveLabel.isNullOrBlank()) {
            Text(
                liveLabel,
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/**
 * Alpha for OSD content above the seekbar while the seek preview shows there: it steps aside
 * quickly and returns only after the preview has faded out. Layout stays, only pixels fade.
 */
@Composable
internal fun seekPreviewYieldAlpha(): androidx.compose.runtime.State<Float> {
    val previewVisible = LocalSeekPreviewOverlayState.current?.showing == true
    return animateFloatAsState(
        targetValue = if (previewVisible) 0f else 1f,
        animationSpec = tween(
            durationMillis = if (previewVisible) 90 else 200,
            delayMillis = if (previewVisible) 0 else SEEK_PREVIEW_EXIT_MS,
        ),
        label = "Seek preview yield",
    )
}

@Composable
fun ReferencePlayerHeader(
    title: String,
    artworkUrl: String?,
    modifier: Modifier = Modifier,
    contextLine: String? = null,
    subtitle: String? = null,
    artworkFallbackUrls: List<String> = emptyList(),
    artworkHeaders: Map<String, String> = emptyMap(),
    artworkAspectRatio: Float = 16f / 9f,
    artworkContentScale: ContentScale = ContentScale.Crop,
    showPaused: Boolean = false,
    /** Short metadata trailing the context/channel row without creating another OSD line. */
    contextTrailingText: String? = null,
    /** Short metadata trailing the subtitle/channel row, such as the publication date. */
    subtitleTrailingText: String? = null,
    /** Optional content summary below the subtitle/metadata row. */
    description: String? = null,
    contextSystem: com.ambient.tv.ui.common.MediaSystem? = null,
) {
    // The bubble occupies the area above the timeline. Fade only the header's pixels,
    // never its measured height: the seekbar, badges and actions must not jump.
    val headerAlpha by seekPreviewYieldAlpha()
    val context = androidx.compose.ui.platform.LocalContext.current
    val headerVisible = remember(context) { videoImagePreferences(context) }.playerOsdHeaderVisible
    // Switched off, the header hands its title to the chapter line above the timeline.
    val chrome = LocalPlayerChromeState.current
    val headerOwner = remember { Any() }
    val hiddenHeader = title.trim().takeIf { !headerVisible && it.isNotEmpty() }
        ?.let { HiddenPlayerHeader(it, showPaused, headerOwner) }
    if (chrome != null) {
        SideEffect {
            if (hiddenHeader != null) chrome.hiddenHeader.value = hiddenHeader
            else if (chrome.hiddenHeader.value?.owner === headerOwner) chrome.hiddenHeader.value = null
        }
        DisposableEffect(chrome, headerOwner) {
            onDispose { if (chrome.hiddenHeader.value?.owner === headerOwner) chrome.hiddenHeader.value = null }
        }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        // Minimal OSD: the bottom-anchored seekbar keeps its place; only the block above goes.
        // The skip anchor stays, so skip actions keep their inline position.
        if (headerVisible) Row(
            modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = headerAlpha },
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!artworkUrl.isNullOrBlank() || artworkFallbackUrls.isNotEmpty()) {
                PlaybackArtworkCard(
                    artworkUrl = artworkUrl,
                    fallbackUrls = artworkFallbackUrls,
                    title = title,
                    headers = artworkHeaders,
                    contentScale = artworkContentScale,
                    modifier = Modifier.height(deviceDp(104.dp, 56.dp)).aspectRatio(artworkAspectRatio),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val contextValue = contextLine?.takeIf(String::isNotBlank)
                val contextTrailing = contextTrailingText?.trim()?.takeIf(String::isNotBlank)
                val subtitleValue = subtitle?.takeIf(String::isNotBlank)
                val subtitleTrailing = subtitleTrailingText?.trim()?.takeIf(String::isNotBlank)
                // Trailing metadata gets measured before the weighted channel name. On narrow
                // screens, the channel ellipsizes first and the publish time stays readable.
                // Neither line changes its measured height when a late date arrives.
                // Keep the line composed during exit; otherwise a pause-only header
                // would vanish instantly when playback resumes.
                AnimatedVisibility(
                    visible = contextValue != null || contextTrailing != null || showPaused || contextSystem != null,
                    enter = expandVertically(animationSpec = tween(180)) + fadeIn(tween(180)),
                    exit = shrinkVertically(animationSpec = tween(180)) + fadeOut(tween(180)),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        contextSystem?.let {
                            com.ambient.tv.ui.common.SystemLogo(it, Modifier.padding(end = 6.dp), size = deviceDp(20.dp, 16.dp), tint = Color.White)
                        }
                        contextValue?.let {
                            Text(
                                text = it,
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        contextTrailing?.let {
                            Text(
                                text = if (contextValue == null) it else "· $it",
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(start = if (contextValue != null) 8.dp else 0.dp)
                                    .widthIn(max = deviceDp(244.dp, 144.dp)),
                            )
                        }
                        PlayerPausedIndicator(
                            showPaused,
                            showLabel = true,
                            leadingSpacing = if (contextValue != null || contextTrailing != null) 8.dp else 0.dp,
                        )
                    }
                }
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = if (LocalHandheldUi.current) 20.sp else 27.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    // basicMarquee stays static when the title fits, so long titles can scroll
                    // without changing the appearance or height of normal OSD headers.
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1_500),
                )
                if (subtitleValue != null || subtitleTrailing != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        subtitleValue?.let {
                            Text(
                                text = it,
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        subtitleTrailing?.let {
                            Text(
                                text = if (subtitleValue == null) it else "· $it",
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = deviceDp(244.dp, 144.dp)),
                            )
                        }
                    }
                }
                description?.takeIf(String::isNotBlank)?.let {
                    Text(
                        text = it,
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        // Inline OSD context position, just after the title and before the seekbar.
        // The action itself stays in the playback overlay to retain focus during movement.
        PlayerSkipContextAnchor()
    }
}

/**
 * One animation drives both the action bar and the block above it. Measured geometry keeps
 * the compact endpoint stable when the chapter strip, display density or layout changes.
 */
internal class PlayerOsdStow(initiallyCollapsed: Boolean = false) {
    val progress = androidx.compose.animation.core.Animatable(if (initiallyCollapsed) 1f else 0f)
    val fraction: Float get() = progress.value
    var closing by mutableStateOf(false)
    var barHeightPx by androidx.compose.runtime.mutableIntStateOf(0)
    var gapPx by androidx.compose.runtime.mutableFloatStateOf(0f)
    var bottomInsetPx by androidx.compose.runtime.mutableFloatStateOf(0f)
}

internal val LocalPlayerOsdStow = compositionLocalOf<PlayerOsdStow?> { null }

@Composable
fun BoxScope.ReferencePlayerBottomContent(
    modifier: Modifier = Modifier,
    onTogglePlayback: () -> Unit = BackgroundPlaybackSession::userToggle,
    content: @Composable () -> Unit,
) {
    val handheld = LocalHandheldUi.current
    val playPauseFocus = remember { FocusRequester() }
    val controlFocus = LocalPlayerControlFocus.current ?: remember { PlayerControlFocus() }
    val osd = LocalPlayerChromeState.current?.osd
    val stow = LocalPlayerOsdStow.current
    val compactFocus = remember { FocusRequester() }
    val compactOwner = remember { Any() }
    var compactFocused by remember { mutableStateOf(false) }
    val expand = rememberExpandPlayerControls()
    val density = LocalDensity.current
    val spacing = deviceDp(13.dp, 6.dp)
    val bottomInset = deviceDp(32.dp, 12.dp)
    SideEffect {
        stow?.gapPx = with(density) { spacing.toPx() }
        stow?.bottomInsetPx = with(density) { bottomInset.toPx() }
    }
    DisposableEffect(controlFocus, compactOwner) {
        controlFocus.register("compact-info", compactFocus, compactOwner)
        onDispose { controlFocus.unregister("compact-info", compactOwner) }
    }
    CompositionLocalProvider(
        LocalPlayerPlayPauseFocus provides playPauseFocus,
        LocalPlayerControlFocus provides controlFocus,
    ) {
        Column(
            modifier = modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .then(if (handheld) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(start = deviceDp(58.dp, 16.dp), end = deviceDp(58.dp, 16.dp), bottom = bottomInset)
                .then(if (stow != null) Modifier.graphicsLayer {
                    translationY = stow.fraction * (stow.barHeightPx + stow.gapPx)
                } else Modifier)
                .focusRequester(compactFocus)
                .focusProperties {
                    // Keep the focused loading fallback attached until the existing overlay
                    // focus effect hands it to the newly registered timeline.
                    canFocus = !handheld && osd != null && osd.visible.value && !osd.expanded &&
                        !osd.closing && (controlFocus.seekTarget() == null || compactFocused)
                }
                .onFocusChanged {
                    compactFocused = it.isFocused
                    controlFocus.focused("compact-info", compactOwner, it.isFocused)
                }
                .onPreviewKeyEvent { event ->
                    if (!compactFocused || osd?.closing == true) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionDown -> {
                            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) expand()
                            true
                        }
                        Key.DirectionUp -> true
                        Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> {
                            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                osd?.interact()
                                onTogglePlayback()
                            }
                            true
                        }
                        else -> false
                    }
                }
                .focusable(),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            content()
        }
    }
}
