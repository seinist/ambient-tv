package com.ambient.tv.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.util.runBestEffort

/**
 * Vertical browse lists/grids prepare only about the next visual row. A viewport-fraction
 * window used to precompose up to 0.75 screens on entry; grids therefore created many
 * MediaTiles at once, while a prefetched ContentRow also started its own nested LazyRow.
 * That multiplied composition plus Coil request/decode work in the first frames of a page.
 *
 * A small fixed window keeps the next D-pad target warm without tying startup work to screen
 * height or grid density. Reduced-effects devices use an even smaller window.
 */
internal val BrowseVerticalCacheAhead = 220.dp
internal val BrowseVerticalCacheBehind = 80.dp
internal val BrowseVerticalCacheAheadReduced = 96.dp
internal val BrowseVerticalCacheBehindReduced = 48.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun rememberBrowseCacheWindow(): LazyLayoutCacheWindow {
    val reduced = LocalPerformanceProfile.current.reducedEffects
    return remember(reduced) {
        LazyLayoutCacheWindow(
            ahead = if (reduced) BrowseVerticalCacheAheadReduced else BrowseVerticalCacheAhead,
            behind = if (reduced) BrowseVerticalCacheBehindReduced else BrowseVerticalCacheBehind,
        )
    }
}

/**
 * Window for horizontal rows nested in a vertical browse list: about one tile ahead
 * (poster 160 dp + gap, or part of a 300 dp landscape tile) and a little behind. The viewport
 * fractions of [rememberBrowseCacheWindow] meant ~0.75 screen widths of extra tiles per row,
 * all composed in the frame a row slides in during the vertical glide.
 */
internal val BrowseRowCacheAhead = 200.dp
internal val BrowseRowCacheBehind = 100.dp

/**
 * Vertical columns whose items are themselves horizontal media rows need the next whole row
 * prepared before D-pad focus moves into it. The generic 220 dp browse window is ideal for grids,
 * but can stop halfway through a captioned/large TV row and force nested LazyRow composition
 * during the vertical glide. Keep roughly one complete row ahead instead of enlarging every grid.
 */
internal val BrowseRowColumnCacheAhead = 420.dp
internal val BrowseRowColumnCacheBehind = 160.dp
internal val BrowseRowColumnCacheAheadReduced = 300.dp
internal val BrowseRowColumnCacheBehindReduced = 120.dp

/** [rememberBrowseListState] for a horizontal row inside a browse column; see [BrowseRowCacheAhead]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
// Keep the browse cache window attached to the remembered state.
@Suppress("DEPRECATION")
fun rememberBrowseRowState(
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0,
    itemKeys: List<Any> = emptyList(),
): LazyListState = (if (LocalHandheldUi.current) {
    rememberLazyListState(initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset)
} else {
    rememberLazyListState(
        remember { LazyLayoutCacheWindow(ahead = BrowseRowCacheAhead, behind = BrowseRowCacheBehind) },
        initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset)
}).also { state ->
    ScrollToTopOnReselect { state.scrollToItem(0) }
    if (itemKeys.isNotEmpty()) RegisterBrowseFocusList(state, itemKeys)
}

/** Vertical stack of nested horizontal rows; see [BrowseRowColumnCacheAhead]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
// Keep the browse cache window attached to the remembered state.
@Suppress("DEPRECATION")
fun rememberBrowseRowColumnState(
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0,
    itemKeys: List<Any> = emptyList(),
): LazyListState {
    if (LocalHandheldUi.current) {
        return rememberLazyListState(initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset).also { state ->
            ScrollToTopOnReselect { state.scrollToItem(0) }
            if (itemKeys.isNotEmpty()) RegisterBrowseFocusList(state, itemKeys)
        }
    }
    val reduced = LocalPerformanceProfile.current.reducedEffects
    val window = remember(reduced) {
        LazyLayoutCacheWindow(
            ahead = if (reduced) BrowseRowColumnCacheAheadReduced else BrowseRowColumnCacheAhead,
            behind = if (reduced) BrowseRowColumnCacheBehindReduced else BrowseRowColumnCacheBehind,
        )
    }
    return rememberLazyListState(window, initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset).also { state ->
        ScrollToTopOnReselect { state.scrollToItem(0) }
        if (itemKeys.isNotEmpty()) RegisterBrowseFocusList(state, itemKeys)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
// Keep the browse cache window attached to the remembered state.
@Suppress("DEPRECATION")
fun rememberBrowseListState(
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0,
    itemKeys: List<Any> = emptyList(),
): LazyListState = (if (LocalHandheldUi.current) {
    rememberLazyListState(initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset)
} else {
    rememberLazyListState(rememberBrowseCacheWindow(), initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset)
}).also { state ->
    ScrollToTopOnReselect { state.scrollToItem(0) }
    if (itemKeys.isNotEmpty()) RegisterBrowseFocusList(state, itemKeys)
}

/**
 * Selecting the menu entry of the page that is already open scrolls its lists back to the top.
 * Only the current destination is composed, so only its lists react.
 */
object NavReselect {
    val signal = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Set until focus next enters the page, which then starts at its top. */
    val restoreTop = androidx.compose.runtime.mutableStateOf(false)
    fun fire() {
        restoreTop.value = true
        signal.value = signal.value + 1
    }
}

@Composable
private fun ScrollToTopOnReselect(scroll: suspend () -> Unit) {
    val start = androidx.compose.runtime.remember { NavReselect.signal.value }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        NavReselect.signal.collect { if (it != start) runBestEffort { scroll() } }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
// Keep the browse cache window attached to the remembered state.
@Suppress("DEPRECATION")
fun rememberBrowseGridState(
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0,
    itemKeys: List<Any> = emptyList(),
): LazyGridState = (if (LocalHandheldUi.current) {
    rememberLazyGridState(initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset)
} else {
    rememberLazyGridState(rememberBrowseCacheWindow(), initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset)
}).also { state ->
    ScrollToTopOnReselect { state.scrollToItem(0) }
    if (itemKeys.isNotEmpty()) RegisterBrowseFocusGrid(state, itemKeys)
}
