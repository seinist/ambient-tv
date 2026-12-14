package com.ambient.tv.ui.common

import androidx.compose.foundation.gestures.animateScrollBy
import android.view.View
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.util.runBestEffort

/** Modal bodies point directly to their own footer; never to the page behind the modal. */
internal val LocalScrollListActionFocus = staticCompositionLocalOf<FocusRequester?> { null }
internal val LocalScrollListActions = staticCompositionLocalOf<ScrollListActions?> { null }
/** The current page's A–Z index, if it is displayed to the right of browse content. */
internal val LocalBrowseRightIndexFocus = staticCompositionLocalOf<FocusRequester?> { null }

/** Headers register for their lifetime and window. Disposing a page removes its focus target. */
internal class ScrollListActions {
    private class Target(val view: View, val actions: FocusRequester, val up: (() -> FocusRequester)?)
    private val targets = linkedMapOf<Any, Target>()
    private var requestOrder: List<Target>? = null

    fun register(owner: Any, view: View, requester: FocusRequester, up: (() -> FocusRequester)? = null) {
        targets[owner] = Target(view, requester, up)
        requestOrder = null
    }

    fun unregister(owner: Any) {
        if (targets.remove(owner) != null) requestOrder = null
    }

    fun requestFocus(view: View): Boolean = request(view) { it.actions }
    /** Up out of the top of a page list: the page's next stage up (filter, chips), else its actions. */
    fun requestUpFocus(view: View): Boolean = request(view) { it.up?.invoke() } || requestFocus(view)

    private fun request(view: View, pick: (Target) -> FocusRequester?): Boolean {
        // Focus callbacks may register/dispose targets synchronously. Keep the existing
        // per-request snapshot semantics, but rebuild only after actual registration changes.
        val ordered = requestOrder ?: targets.values.toList().also { requestOrder = it }
        for (index in ordered.lastIndex downTo 0) {
            val target = ordered[index]
            if (target.view === view &&
                pick(target)?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true
            ) return true
        }
        return false
    }
}

@Composable
internal fun RegisterScrollListActions(requester: FocusRequester, up: (() -> FocusRequester)? = null) {
    val actions = LocalScrollListActions.current
    val view = LocalView.current
    val owner = remember { Any() }
    val handheld = LocalHandheldUi.current
    DisposableEffect(actions, view, requester, up, handheld) {
        if (!handheld) actions?.register(owner, view, requester, up)
        onDispose { actions?.unregister(owner) }
    }
}

/** Scroll clipping uses layout bounds, while focus scale draws beyond them. Keep space
 * INSIDE both endpoints, including lists whose callers specify only bottom padding.
 * Larger page gutters and horizontal/RTL padding are preserved. */
@Composable
internal fun PaddingValues.withTvFocusInsets(): PaddingValues {
    if (LocalHandheldUi.current) return this
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(direction),
        top = maxOf(calculateTopPadding(), 8.dp),
        end = calculateEndPadding(direction),
        bottom = maxOf(calculateBottomPadding(), 8.dp),
    )
}

/**
 * Shared TV list shell. Page content opts into [allowUpExit] to reach its header before wrapping.
 * Modal/settings lists keep local wrapping. Touch layout and scrolling remain Compose defaults.
 * Detail pages disable [wrapVerticalFocus] to stop at both vertical endpoints.
 */
@Composable
fun TvLazyColumn(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberBrowseListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    verticalArrangement: Arrangement.Vertical = if (!reverseLayout) Arrangement.Top else Arrangement.Bottom,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    userScrollEnabled: Boolean = true,
    allowUpExit: Boolean = false,
    wrapVerticalFocus: Boolean = true,
    focusActionsOnRight: Boolean = false,
    content: LazyListScope.() -> Unit,
) {
    BrowseScrollBudget(state)
    val animate = !LocalPerformanceProfile.current.reducedEffects
    // The right alphabet index already serves as position/scroll navigation.
    // Never draw a second scrollbar beside or underneath it.
    LazyScrollbarFrame(modifier, LocalBrowseRightIndexFocus.current == null &&
        (state.canScrollForward || state.canScrollBackward),
        scrollbar = { bar, contentFocus -> OverlayLazyScrollbar(state, bar, contentFocus) }) { listModifier ->
        val scrollbarFocus = LocalBrowseRightIndexFocus.current ?: LocalLazyScrollbarRightTarget.current
        androidx.compose.foundation.lazy.LazyColumn(
            modifier = listModifier
                .then(if (LocalHandheldUi.current || focusActionsOnRight) Modifier else Modifier.focusProperties {
                    onExit = {
                        if (requestedFocusDirection == FocusDirection.Right) {
                            cancelFocusChange()
                            scrollbarFocus?.let { runBestEffort { it.requestFocus() } }
                        }
                    }
                })
                .then(if (LocalHandheldUi.current || !userScrollEnabled) Modifier else Modifier.tvModalFocus(
                initialFocus = false,
                allowUpExit = allowUpExit,
                wrapVerticalFocus = wrapVerticalFocus,
                scrollToTop = {
                    if (state.layoutInfo.totalItemsCount > 0) state.glideToItem(animate, if (reverseLayout) state.layoutInfo.totalItemsCount - 1 else 0)
                },
                scrollToEnd = {
                    if (state.layoutInfo.totalItemsCount > 0) state.glideToItem(animate, if (reverseLayout) 0 else state.layoutInfo.totalItemsCount - 1)
                },
                focusActionsOnRight = focusActionsOnRight,
                reverseTraversal = reverseLayout,
                scrollPastEmptyEdge = { state.scrollPastUnfocusableEdge(it != reverseLayout) },
            )),
            state = state, contentPadding = contentPadding.withTvFocusInsets(), reverseLayout = reverseLayout,
            verticalArrangement = verticalArrangement, horizontalAlignment = horizontalAlignment,
            flingBehavior = flingBehavior, userScrollEnabled = userScrollEnabled, content = content,
        )
    }
}

/** Page grids reach controls above before wrapping; Left/Right still traverse tiles. */
@Composable
fun TvLazyVerticalGrid(
    columns: GridCells,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberBrowseGridState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    verticalArrangement: Arrangement.Vertical = if (!reverseLayout) Arrangement.Top else Arrangement.Bottom,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    userScrollEnabled: Boolean = true,
    focusActionsOnRight: Boolean = false,
    content: LazyGridScope.() -> Unit,
) {
    BrowseScrollBudget(state)
    val animate = !LocalPerformanceProfile.current.reducedEffects
    // The right alphabet index already serves as position/scroll navigation.
    // Never draw a second scrollbar beside or underneath it.
    LazyScrollbarFrame(modifier, LocalBrowseRightIndexFocus.current == null &&
        (state.canScrollForward || state.canScrollBackward),
        scrollbar = { bar, contentFocus -> OverlayLazyGridScrollbar(state, bar, contentFocus) }) { listModifier ->
        val scrollbarFocus = LocalBrowseRightIndexFocus.current ?: LocalLazyScrollbarRightTarget.current
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = columns,
            modifier = listModifier
                .then(if (LocalHandheldUi.current || focusActionsOnRight) Modifier else Modifier.focusProperties {
                    onExit = {
                        if (requestedFocusDirection == FocusDirection.Right) {
                            cancelFocusChange()
                            scrollbarFocus?.let { runBestEffort { it.requestFocus() } }
                        }
                    }
                })
                .then(if (LocalHandheldUi.current || !userScrollEnabled) Modifier else Modifier.tvModalFocus(
                initialFocus = false,
                allowUpExit = true,
                scrollToTop = {
                    if (state.layoutInfo.totalItemsCount > 0) state.glideToItem(animate, if (reverseLayout) state.layoutInfo.totalItemsCount - 1 else 0)
                },
                scrollToEnd = {
                    if (state.layoutInfo.totalItemsCount > 0) state.glideToItem(animate, if (reverseLayout) 0 else state.layoutInfo.totalItemsCount - 1)
                },
                focusActionsOnRight = focusActionsOnRight,
                reverseTraversal = reverseLayout,
                scrollPastEmptyEdge = { state.scrollPastUnfocusableEdge(it != reverseLayout) },
            )),
            state = state, contentPadding = contentPadding.withTvFocusInsets(), reverseLayout = reverseLayout,
            verticalArrangement = verticalArrangement, horizontalArrangement = horizontalArrangement,
            flingBehavior = flingBehavior, userScrollEnabled = userScrollEnabled, content = content,
        )
    }
}

/**
 * Wrap jumps (bottom → top and back) keep a short eased slide. Large catalogs first jump near
 * the destination so a fixed-duration animation never measures thousands of intervening rows.
 * The remaining pixel distance is estimated from the new visible items' average size; a final
 * [animateScrollToItem] corrects it.
 */
private const val GLIDE_MS = 520
private const val GLIDE_ROWS = 3

/** Keep at most two visible ranges to animate; short lists retain their continuous wrap. */
internal fun listGlideJumpIndex(currentIndex: Int, targetIndex: Int, visibleItemCount: Int): Int? {
    val span = (visibleItemCount.toLong() * 2).coerceAtLeast(GLIDE_ROWS.toLong())
    val distance = targetIndex.toLong() - currentIndex
    return when {
        distance > span -> (targetIndex - span).toInt()
        distance < -span -> (targetIndex + span).toInt()
        else -> null
    }
}

internal suspend fun LazyListState.glideToItem(animate: Boolean, index: Int) {
    val count = layoutInfo.totalItemsCount
    if (count == 0) return
    val target = index.coerceIn(0, count - 1)
    if (!animate) return scrollToItem(target)
    listGlideJumpIndex(firstVisibleItemIndex, target, layoutInfo.visibleItemsInfo.size)?.let {
        scrollToItem(it)
    }
    // Read the layout again after the jump, including a possible catalog change while suspended.
    val remainingCount = layoutInfo.totalItemsCount
    if (remainingCount == 0) return
    val remainingTarget = target.coerceAtMost(remainingCount - 1)
    val visible = layoutInfo.visibleItemsInfo
    if (visible.isNotEmpty()) {
        val spacing = layoutInfo.mainAxisItemSpacing
        val average = visible.sumOf { it.size + spacing }.toFloat() / visible.size
        val distance = (remainingTarget - firstVisibleItemIndex) * average - firstVisibleItemScrollOffset
        if (distance != 0f) {
            animateScrollBy(distance, androidx.compose.animation.core.tween(GLIDE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        }
    }
    val finalCount = layoutInfo.totalItemsCount
    if (finalCount > 0) animateScrollToItem(remainingTarget.coerceAtMost(finalCount - 1))
}

internal suspend fun LazyGridState.glideToItem(animate: Boolean, index: Int) {
    if (!animate) return scrollToItem(index)
    val current = firstVisibleItemIndex
    val span = (layoutInfo.maxSpan.coerceAtLeast(1)) * GLIDE_ROWS
    if (kotlin.math.abs(current - index) > span) scrollToItem(if (index < current) index + span else (index - span).coerceAtLeast(0))
    animateScrollToItem(index)
}

internal suspend fun LazyListState.scrollPastUnfocusableEdge(sourceEnd: Boolean): Boolean {
    val visible = layoutInfo.visibleItemsInfo
    val next = if (sourceEnd) (visible.minOfOrNull { it.index } ?: 0) - 1
        else (visible.maxOfOrNull { it.index } ?: layoutInfo.totalItemsCount) + 1
    if (next !in 0 until layoutInfo.totalItemsCount) return false
    scrollToItem(next)
    return true
}

internal suspend fun LazyGridState.scrollPastUnfocusableEdge(sourceEnd: Boolean): Boolean {
    val visible = layoutInfo.visibleItemsInfo
    val next = if (sourceEnd) (visible.minOfOrNull { it.index } ?: 0) - 1
        else (visible.maxOfOrNull { it.index } ?: layoutInfo.totalItemsCount) + 1
    if (next !in 0 until layoutInfo.totalItemsCount) return false
    scrollToItem(next)
    return true
}

fun Modifier.wrapVerticalScrollFocus(
    state: ScrollState,
    actionsFocus: FocusRequester? = null,
    focusActionsOnRight: Boolean = false,
    wrapOnRepeat: Boolean = true,
    rightBoundaryAction: (() -> Boolean)? = null,
    downBoundaryAction: (() -> Boolean)? = null,
    wrapVerticalFocus: Boolean = true,
): Modifier = composed {
    if (LocalHandheldUi.current) Modifier else Modifier.tvModalFocus(
        initialFocus = false,
        scrollToTop = { state.scrollTo(0) },
        scrollToEnd = { state.scrollTo(state.maxValue) },
        footerFocus = actionsFocus,
        focusActionsOnRight = focusActionsOnRight,
        wrapOnRepeat = wrapOnRepeat,
        rightBoundaryAction = rightBoundaryAction,
        downBoundaryAction = downBoundaryAction,
        wrapVerticalFocus = wrapVerticalFocus,
    )
}
