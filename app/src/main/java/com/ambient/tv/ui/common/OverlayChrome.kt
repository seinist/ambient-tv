package com.ambient.tv.ui.common

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.ambient.tv.ui.mobile.LocalHandheldUi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.ui.theme.AccentStyle
import com.ambient.tv.ui.theme.LocalAccentStyle
import com.ambient.tv.ui.theme.accentBrush
import com.ambient.tv.util.runBestEffort

@Composable
internal fun overlayPanelBrush(): Brush {
    // One calm, flat surface for dialogs and panels; the accent is kept for focus, the main
    // action and the title mark ([OverlayTitle]).
    val surface = MaterialTheme.colorScheme.surface.copy(alpha = 0.995f)
    return remember(surface) { androidx.compose.ui.graphics.SolidColor(surface) }
}

@Composable
internal fun overlayPanelBorder(): Color = Color.White.copy(alpha = 0.08f)

@Composable
internal fun overlayEdgeFade(): Color = MaterialTheme.colorScheme.surface.copy(alpha = 0.995f)

/**
 * The title of a dialog, side panel or settings page with its small accent mark in front: the
 * one place the accent colour appears in the chrome.
 */
@Composable
internal fun OverlayTitle(
    title: String,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.headlineSmall,
    maxLines: Int = Int.MAX_VALUE,
) {
    androidx.compose.foundation.layout.Row(modifier, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(4.dp).height(22.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.primary))
        androidx.tv.material3.Text(title, style = style, color = MaterialTheme.colorScheme.onSurface, maxLines = maxLines,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}


@Composable
internal fun OverlayHairline(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Color.White.copy(alpha = 0.12f)),
    )
}

private val OverlayScrollbarWidth = 5.dp

private fun DrawScope.drawOverlayScrollbar(scroll: Int, max: Int, topLeft: Offset, barSize: Size, focused: Boolean = false, accent: Color = Color.White, thumbBrush: Brush? = null) {
    val radius = CornerRadius(barSize.width / 2)
    drawRoundRect(if (focused) accent.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.10f), topLeft = topLeft, size = barSize, cornerRadius = radius)
    if (max <= 0) return
    val viewport = barSize.height
    val content = max + viewport
    val minThumb = 28.dp.toPx().coerceAtMost(viewport)
    val thumbHeight = (viewport * viewport / content).coerceIn(minThumb, viewport)
    val travel = (viewport - thumbHeight).coerceAtLeast(0f)
    val thumbY = travel * (scroll.toFloat() / max.toFloat())
    if (focused && thumbBrush != null) {
        drawRoundRect(thumbBrush, topLeft = topLeft + Offset(0f, thumbY),
            size = Size(barSize.width, thumbHeight), cornerRadius = radius)
    } else {
        drawRoundRect(
            color = if (focused) accent else Color.White.copy(alpha = 0.42f),
            topLeft = topLeft + Offset(0f, thumbY),
            size = Size(barSize.width, thumbHeight),
            cornerRadius = radius,
        )
    }
}

// Input gesture state is not rendered and belongs to the event callbacks.
private class ScrollbarInputState {
    var horizontalPress: Key? = null
    var entryViewport: Long? = null
}

/** Horizontal entry only: Left returns to content; the host chooses the Right-edge policy. */
@Composable
private fun InteractiveScrollbar(
    canFocus: Boolean,
    scrollGeometry: ScrollGeometryReader,
    modifier: Modifier,
    contentFocus: FocusRequester? = null,
    actionsFocus: FocusRequester? = null,
    scrollState: ScrollableState,
    viewportSize: () -> Float,
    reverseLayout: () -> Boolean = { false },
    allowRightExit: Boolean = true,
    viewportKey: (() -> Long)? = null,
    restoreContent: ((unchangedViewport: Boolean) -> Boolean)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val input = remember { ScrollbarInputState() }
    val scope = rememberCoroutineScope()
    val scrollbarDescription = androidx.compose.ui.res.stringResource(com.ambient.tv.R.string.common_scrollbar)
    val currentViewportSize by rememberUpdatedState(viewportSize)
    val currentReverseLayout by rememberUpdatedState(reverseLayout)
    val scrolling = remember(scope, scrollState) {
        ScrollbarKeyScroller(scope, scrollState, { currentViewportSize() }, { currentReverseLayout() })
    }
    DisposableEffect(scrolling) {
        onDispose { scrolling.stop() }
    }
    val accent = MaterialTheme.colorScheme.primary
    val accentStyle = LocalAccentStyle.current
    val thumbBrush = remember(accent, accentStyle) {
        if (accentStyle == AccentStyle.LIGHT) null else accentBrush(accent, accentStyle)
    }
    val handheld = LocalHandheldUi.current
    val focusManager = LocalFocusManager.current
    val localActions = LocalScrollListActionFocus.current
    val actions = LocalScrollListActions.current
    val view = LocalView.current
    Canvas(modifier.width(OverlayScrollbarWidth)
        .focusProperties {
            onEnter = {
                if (requestedFocusDirection == FocusDirection.Down || requestedFocusDirection == FocusDirection.Up) {
                    if (contentFocus == null || !runCatching {
                            contentFocus.requestFocus(requestedFocusDirection)
                        }.getOrDefault(false)) cancelFocusChange()
                }
            }
        }
        .focusGroup()
        .onFocusChanged {
            if (it.isFocused && !focused) input.entryViewport = viewportKey?.invoke()
            focused = it.isFocused
            if (!it.isFocused) {
                input.entryViewport = null
                input.horizontalPress = null
                scrolling.stop()
            }
        }
        .onPreviewKeyEvent { event ->
            // Select rows dismiss on Left-up. Complete this gesture here before returning
            // focus, so its release cannot accidentally close the newly focused option.
            if (event.key == Key.DirectionLeft) {
                if (event.type == KeyEventType.KeyDown) {
                    // A held repeat may have entered the bar from a content row. Only a
                    // fresh press owns the following release and may leave the scrollbar.
                    if (event.nativeKeyEvent.repeatCount == 0) input.horizontalPress = event.key
                    scrolling.stop()
                }
                if (event.type == KeyEventType.KeyUp && input.horizontalPress == event.key) {
                    input.horizontalPress = null
                    if (event.nativeKeyEvent.isCanceled) return@onPreviewKeyEvent true
                    val unchanged = input.entryViewport?.let { it == viewportKey?.invoke() } == true
                    if (restoreContent?.invoke(unchanged) != true &&
                        (contentFocus == null || !runCatching {
                            contentFocus.requestFocus(FocusDirection.Left)
                        }.getOrDefault(false))) focusManager.moveFocus(FocusDirection.Left)
                }
                return@onPreviewKeyEvent true
            }
            if (event.key == Key.DirectionRight) {
                if (!allowRightExit) {
                    if (event.type == KeyEventType.KeyDown) scrolling.stop()
                    return@onPreviewKeyEvent true
                }
                // The Right-down that entered the bar belongs to the list. Its release
                // must not immediately skip the bar and continue to the footer.
                if (event.type == KeyEventType.KeyDown) {
                    // A held repeat may have entered the bar from a content row. Only a
                    // fresh press owns the following release and may leave the scrollbar.
                    if (event.nativeKeyEvent.repeatCount == 0) input.horizontalPress = event.key
                    scrolling.stop()
                }
                if (event.type == KeyEventType.KeyUp && input.horizontalPress == event.key) {
                    input.horizontalPress = null
                    if (event.nativeKeyEvent.isCanceled) return@onPreviewKeyEvent true
                    // Prefer adjacent controls, then the owning modal footer/page header.
                    // An explicit modal target must never fall through to the page behind it.
                    if (!focusManager.moveFocus(FocusDirection.Right)) {
                        val target = actionsFocus ?: localActions
                        if (target != null) runBestEffort { target.requestFocus() }
                        else actions?.requestFocus(view)
                    }
                }
                return@onPreviewKeyEvent true
            }
            scrolling.onKeyEvent(event)
        }
        .focusProperties {
            // Ancestor D-pad acceleration may attempt a focus move on held repeats.
            // Vertical input belongs to this scrollbar until the user leaves sideways.
            up = FocusRequester.Cancel
            down = FocusRequester.Cancel
            if (!allowRightExit) right = FocusRequester.Cancel
        }
        .semantics { contentDescription = scrollbarDescription }
        .focusable(enabled = canFocus && !handheld)
    ) {
        // Read scroll snapshots in draw, not composition. A lazy list can stop overflowing
        // before the visibility recomposition runs; in that case skip the stale bar.
        val geometry = scrollGeometry.read()
        if (geometry != NO_SCROLL_GEOMETRY) {
            drawOverlayScrollbar(scrollPosition(geometry), scrollRange(geometry), Offset.Zero, size, focused, accent, thumbBrush)
        }
    }
}

@Composable
internal fun OverlayScrollbar(state: ScrollState, modifier: Modifier = Modifier, contentFocus: FocusRequester? = null, actionsFocus: FocusRequester? = null, allowRightExit: Boolean = true, restoreContent: ((Boolean) -> Boolean)? = null) {
    val canFocus by remember(state) { derivedStateOf(structuralEqualityPolicy()) { state.maxValue > 0 } }
    InteractiveScrollbar(
        canFocus, { packScrollGeometry(state.value, state.maxValue) }, modifier, contentFocus, actionsFocus,
        scrollState = state,
        viewportSize = { state.viewportSize.toFloat() },
        allowRightExit = allowRightExit,
        viewportKey = if (restoreContent != null) ({ packScrollGeometry(state.value, state.maxValue) }) else null,
        restoreContent = restoreContent,
    )
}

// Two Ints in one primitive value, avoiding a temporary Pair per draw. Negative
// one is not a valid geometry: scroll positions/ranges are nonnegative.
private fun interface ScrollGeometryReader { fun read(): Long }
internal const val NO_SCROLL_GEOMETRY = -1L
internal fun packScrollGeometry(scroll: Int, max: Int): Long =
    (scroll.toLong() shl 32) or (max.toLong() and 0xffffffffL)
internal fun scrollPosition(geometry: Long): Int = (geometry shr 32).toInt()
internal fun scrollRange(geometry: Long): Int = geometry.toInt()

internal fun estimateListScrollGeometry(
    firstIndex: Int, firstOffset: Int, lastOffset: Int, lastSize: Int,
    visibleCount: Int, total: Int, viewport: Int,
): Long {
    val covered = (lastOffset + lastSize - firstOffset).coerceAtLeast(1)
    val average = covered.toFloat() / visibleCount
    val content = average * total
    val max = (content - viewport).coerceAtLeast(1f)
    val scroll = (firstIndex * average - firstOffset).coerceIn(0f, max)
    return packScrollGeometry(scroll.toInt(), max.toInt())
}

internal fun estimateGridScrollGeometry(
    firstRow: Int, firstOffset: Int, lastRow: Int, lastIndex: Int,
    columns: Int, bottom: Int, total: Int, viewport: Int,
): Long {
    val lines = (lastRow - firstRow + 1).coerceAtLeast(1)
    val average = (bottom - firstOffset).coerceAtLeast(1).toFloat() / lines
    // Lines after the last visible one, assuming full lines from there on.
    val totalLines = lastRow + 1 + (total - 1 - lastIndex + columns - 1) / columns
    val max = (average * totalLines - viewport).coerceAtLeast(1f)
    val scroll = (firstRow * average - firstOffset).coerceIn(0f, max)
    return packScrollGeometry(scroll.toInt(), max.toInt())
}

private fun LazyListState.hasScrollbarGeometry(): Boolean {
    val info = layoutInfo
    return info.visibleItemsInfo.isNotEmpty() && info.totalItemsCount > 0 &&
        (canScrollForward || canScrollBackward)
}

/** Scroll offset/range estimated from the visible items; absent while the list fits. */
private fun LazyListState.estimatedScroll(): Long {
    val info = layoutInfo
    val visible = info.visibleItemsInfo
    val total = info.totalItemsCount
    val viewport = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
    if (visible.isEmpty() || total <= 0 || (!canScrollForward && !canScrollBackward)) return NO_SCROLL_GEOMETRY
    val first = visible.first()
    val last = visible.last()
    return estimateListScrollGeometry(first.index, first.offset, last.offset, last.size,
        visible.size, total, viewport)
}

@Composable
internal fun OverlayLazyScrollbar(state: LazyListState, modifier: Modifier = Modifier, contentFocus: FocusRequester? = null, actionsFocus: FocusRequester? = null, restoreContent: ((Boolean) -> Boolean)? = null, allowRightExit: Boolean = true) {
    val visible by remember(state) { derivedStateOf(structuralEqualityPolicy()) { state.hasScrollbarGeometry() } }
    if (!visible) return
    InteractiveScrollbar(
        true, { state.estimatedScroll() }, modifier, contentFocus, actionsFocus,
        scrollState = state,
        viewportSize = { (state.layoutInfo.viewportEndOffset - state.layoutInfo.viewportStartOffset).toFloat() },
        reverseLayout = { state.layoutInfo.reverseLayout },
        viewportKey = if (restoreContent != null) ({
            (state.firstVisibleItemIndex.toLong() shl 32) or (state.firstVisibleItemScrollOffset.toLong() and 0xffffffffL)
        }) else null,
        restoreContent = restoreContent,
        allowRightExit = allowRightExit,
    )
}

private fun LazyGridState.hasScrollbarGeometry(): Boolean {
    val info = layoutInfo
    return info.visibleItemsInfo.isNotEmpty() && info.totalItemsCount > 0 &&
        (canScrollForward || canScrollBackward)
}

/** Scroll offset/range estimated from the visible lines; absent while the grid fits. */
private fun LazyGridState.estimatedScroll(): Long {
    val info = layoutInfo
    val visible = info.visibleItemsInfo
    val total = info.totalItemsCount
    val viewport = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
    if (visible.isEmpty() || total <= 0 || (!canScrollForward && !canScrollBackward)) return NO_SCROLL_GEOMETRY
    val first = visible.first()
    val last = visible.last()
    val columns = visible.count { it.row == first.row }.coerceAtLeast(1)
    val bottom = visible.maxOf { it.offset.y + it.size.height }
    return estimateGridScrollGeometry(first.row, first.offset.y, last.row, last.index,
        columns, bottom, total, viewport)
}

/** Consumed by the TV list shells so the bar is a real sibling focus target. */
internal data class LazyScrollbarSpec(val gutter: Dp?, val enabled: Boolean) : Modifier.Element

internal fun Modifier.lazyScrollbarSpec(): LazyScrollbarSpec? =
    foldIn<LazyScrollbarSpec?>(null) { found, element -> (element as? LazyScrollbarSpec) ?: found }

internal fun Modifier.overlayLazyScrollbar(state: LazyListState, gutter: Dp? = null, enabled: Boolean = true): Modifier =
    then(LazyScrollbarSpec(gutter, enabled))

internal fun Modifier.overlayLazyGridScrollbar(state: LazyGridState, gutter: Dp? = null, enabled: Boolean = true): Modifier =
    then(LazyScrollbarSpec(gutter, enabled))

@Composable
internal fun OverlayLazyGridScrollbar(state: LazyGridState, modifier: Modifier = Modifier, contentFocus: FocusRequester? = null, actionsFocus: FocusRequester? = null) {
    val visible by remember(state) { derivedStateOf(structuralEqualityPolicy()) { state.hasScrollbarGeometry() } }
    if (!visible) return
    InteractiveScrollbar(
        true, { state.estimatedScroll() }, modifier, contentFocus, actionsFocus,
        scrollState = state,
        viewportSize = { (state.layoutInfo.viewportEndOffset - state.layoutInfo.viewportStartOffset).toFloat() },
        reverseLayout = { state.layoutInfo.reverseLayout },
    )
}

/** Browse content may exit Right only into its adjacent scrollbar, never a distant header. */
internal val LocalLazyScrollbarRightTarget = staticCompositionLocalOf<FocusRequester?> { null }

/** Match the existing scrollbar gutter without contributing to the list's measured size. */
@Composable
internal fun LazyScrollbarFrame(
    modifier: Modifier,
    overflow: Boolean,
    scrollbar: @Composable (Modifier, FocusRequester) -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    val spec = modifier.lazyScrollbarSpec()
    if (spec == null) {
        content(modifier)
        return
    }
    val contentFocus = remember { FocusRequester() }
    val scrollbarFocus = remember { FocusRequester() }
    val visible = spec.enabled && overflow
    Box(modifier, propagateMinConstraints = true) {
        CompositionLocalProvider(LocalLazyScrollbarRightTarget provides scrollbarFocus.takeIf { visible }) {
            content(Modifier.focusRequester(contentFocus).focusGroup().padding(end = if (visible && spec.gutter == null) 16.dp else 0.dp))
        }
        if (visible) {
            Box(Modifier.matchParentSize().padding(
                end = spec.gutter?.let { ((it - OverlayScrollbarWidth) / 2).coerceAtLeast(0.dp) } ?: 0.dp,
                top = if (spec.gutter != null) 12.dp else 0.dp,
                bottom = if (spec.gutter != null) 12.dp else 0.dp,
            ), contentAlignment = Alignment.CenterEnd) {
                scrollbar(Modifier.fillMaxHeight().focusRequester(scrollbarFocus), contentFocus)
            }
        }
    }
}

@Composable
internal fun BoxScope.OverlayEdgeFades(canScrollBackward: Boolean, canScrollForward: Boolean) {
    val edgeFade = overlayEdgeFade()
    if (canScrollBackward) {
        val brush = remember(edgeFade) { Brush.verticalGradient(listOf(edgeFade, Color.Transparent)) }
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(22.dp)
                .background(brush),
        )
    }
    if (canScrollForward) {
        val brush = remember(edgeFade) { Brush.verticalGradient(listOf(Color.Transparent, edgeFade)) }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(22.dp)
                .background(brush),
        )
    }
}
