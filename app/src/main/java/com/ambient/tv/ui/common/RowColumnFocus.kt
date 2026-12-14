package com.ambient.tv.ui.common

import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.sound.LocalUiSoundPlayer
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A physical copy of a Home row in the virtual circular TV list. */
internal data class CyclicRowFocusKey(val logical: String, val lap: Int)

/** The same row remembers one horizontal card across each virtual lap. */
internal fun logicalRowFocusKey(key: Any): Any = (key as? CyclicRowFocusKey)?.logical ?: key

/**
 * Up/Down between stacked horizontal rows, Plex style: every row remembers the tile it was
 * left on and is re-entered there; a row never entered starts at its first tile. Geometry
 * plays no part, so differing tile widths, scale animations or a row still gliding into
 * place cannot shift the target.
 */
class RowColumnFocus(initialMemory: Map<String, String> = emptyMap()) {
    private class Target(val requester: FocusRequester) {
        var coordinates: LayoutCoordinates? = null
        /** The tile plays its own focus sound (MediaTile, TvActionButton). */
        var soundsOnFocus = false
    }

    /** A row able to scroll its own list, so an entry tile not composed yet can be reached. */
    private class RowHandle(
        val itemKeys: () -> List<Any>,
        val state: LazyListState,
        val defaultItemKey: () -> Any?,
        val focusableItemKeys: () -> List<Any>,
    ) {
        val index = RowColumnItemIndex()
    }

    /** An endpoint wrap press, invalidated by a different focus transaction or row registration. */
    internal class HorizontalWrapRequest(
        val rowKey: Any,
        val sourceItemKey: Any,
        val targetItemKey: Any,
        val right: Boolean,
        val focusGeneration: Long,
        val rowHandle: Any,
    )

    private val rows = HashMap<Any, LinkedHashMap<Any, Target>>()
    private val handles = HashMap<Any, RowHandle>()
    private val memory = HashMap<Any, Any>(initialMemory)
    private var focusedRow: Any? = null
    private var focused: Target? = null
    private var lastMoveTarget: Target? = null
    // Unlike the remembered row, these values describe focus that is still inside a target.
    private var activeRow: Any? = null
    private var activeItem: Any? = null
    private var activeTarget: Target? = null
    private var focusGeneration = 0L
    // The last focused tile left composition (fresh data replaced it, its row went away) and
    // no tile has taken focus since. Distinguishes a lost focus from a move to the sidebar,
    // where the last tile stays composed.
    private var focusedTileRemoved = false
    private var removedFocusRow: Any? = null

    /** Whether the target of the last successful move is silent itself and needs the tick. */
    internal val lastMoveNeedsSound: Boolean get() = lastMoveTarget?.soundsOnFocus != true

    /** Tile last focused in [rowKey], for a recreated row's initial scroll position. */
    fun rememberedItem(rowKey: Any): Any? = memory[logicalRowFocusKey(rowKey)]

    /** Next entry of [rowKey] starts at its first tile. */
    fun forget(rowKey: Any) { memory.remove(logicalRowFocusKey(rowKey)) }

    internal fun nextRow(rowOrder: List<Any>, down: Boolean, fromRow: Any? = null): Any? {
        val anchor = fromRow ?: focusedRow ?: return null
        val index = rowOrder.indexOf(anchor).takeIf { it >= 0 } ?: return null
        return rowOrder.getOrNull(if (down) index + 1 else index - 1)
    }

    internal fun isLastRow(rowOrder: List<Any>, row: Any? = null): Boolean {
        val anchor = row ?: focusedRow
        return anchor != null && anchor == rowOrder.lastOrNull()
    }

    internal fun currentRow(): Any? = activeRow ?: focusedRow

    /**
     * The row whose focused tile was removed while the rows lost focus, once; null when focus
     * left for another reason (the last tile is still composed) or a tile was focused since.
     */
    internal fun consumeRemovedFocus(): Any? {
        if (!focusedTileRemoved) return null
        focusedTileRemoved = false
        return removedFocusRow
    }

    internal fun isFirstRow(rowOrder: List<Any>, row: Any? = null): Boolean {
        val anchor = row ?: focusedRow
        return anchor != null && anchor == rowOrder.firstOrNull()
    }

    private fun entryIndex(rowKey: Any, handle: RowHandle, keys: List<Any>): Int? =
        handle.index.entryIndex(
            keys, memory[logicalRowFocusKey(rowKey)], handle.defaultItemKey(),
            handle.focusableItemKeys(),
        )

    /** Remembered tile, the row's suggested first entry, or its first tile. */
    private fun entryKey(rowKey: Any): Any? {
        val handle = handles[rowKey]
        if (handle != null) {
            val keys = handle.itemKeys()
            return entryIndex(rowKey, handle, keys)?.let { keys[it] }
        }
        // Shortcut/header rows have no lazy-list handle. The ordered target map already
        // provides both the remembered lookup and the first registered item; no temporary
        // key list, item index or Pair is needed on every focus attempt.
        val targets = rows[rowKey] ?: return null
        val remembered = memory[logicalRowFocusKey(rowKey)]
        return remembered?.takeIf { targets.containsKey(it) } ?: targets.keys.firstOrNull()
    }

    /** Focuses [rowKey]'s entry tile if it is composed. */
    internal fun focusEntry(rowKey: Any): Boolean {
        val itemKey = entryKey(rowKey) ?: return false
        return focusItem(rowKey, itemKey)
    }

    private fun focusItem(rowKey: Any, itemKey: Any): Boolean {
        val target = rows[rowKey]?.get(itemKey)?.takeIf { it.coordinates?.isAttached == true } ?: return false
        lastMoveTarget = target
        return runCatching { target.requester.requestFocus() }.getOrDefault(false)
    }

    internal fun canScrollToEntry(rowKey: Any): Boolean {
        val handle = handles[rowKey] ?: return false
        return entryIndex(rowKey, handle, handle.itemKeys()) != null
    }

    internal fun isEntryPlaced(rowKey: Any): Boolean = entryKey(rowKey)?.let { itemKey ->
        rows[rowKey]?.get(itemKey)?.coordinates?.isAttached == true
    } == true

    internal suspend fun scrollToEntry(rowKey: Any) {
        val handle = handles[rowKey] ?: return
        val index = entryIndex(rowKey, handle, handle.itemKeys()) ?: return
        // A prefetched destination may already be in the horizontal viewport. A redundant
        // scrollToItem cancels active focus relocation and causes a visible sideways twitch.
        // Only scroll if the remembered entry is actually outside the laid-out viewport.
        if (handle.state.layoutInfo.visibleItemsInfo.any { it.index == index }) return
        // Keep one tile of context on entry from outside the row's viewport.
        handle.state.scrollToItem((index - 1).coerceAtLeast(0))
    }

    /** Only registered horizontal rows can wrap; headers and retry actions are not rows. */
    internal fun horizontalWrapRequest(right: Boolean): HorizontalWrapRequest? {
        if (activeTarget?.coordinates?.isAttached != true) return null
        val rowKey = activeRow ?: return null
        val itemKey = activeItem ?: return null
        val handle = handles[rowKey] ?: return null
        val keys = handle.itemKeys()
        val index = if (right) handle.index.wrapRightIndex(keys, itemKey, handle.focusableItemKeys())
            else handle.index.wrapLeftIndex(keys, itemKey, handle.focusableItemKeys())
        index ?: return null
        return HorizontalWrapRequest(rowKey, itemKey, keys[index], right, focusGeneration, handle)
    }

    /** Home shortcut/offline rows have one ordinary button rather than a LazyRow. */
    internal fun isInUnregisteredRow(): Boolean =
        activeTarget?.coordinates?.isAttached == true && activeRow != null && handles[activeRow] == null

    private fun horizontalWrapIndex(request: HorizontalWrapRequest, afterScroll: Boolean = false): Int? {
        val onSource = activeTarget?.coordinates?.isAttached == true &&
            request.focusGeneration == focusGeneration && activeRow == request.rowKey &&
            activeItem == request.sourceItemKey
        // Moving between distant LazyRow endpoints disposes the original tile. This is the
        // *expected* focus-loss generation; do not abort the pending wrap just because the
        // source left composition. Another tile/row taking focus still invalidates it.
        val sourceDetachedByScroll = afterScroll && activeTarget != null &&
            activeTarget?.coordinates?.isAttached == false && activeRow == request.rowKey &&
            activeItem == request.sourceItemKey && focusGeneration == request.focusGeneration
        val sourceDisposedByScroll = afterScroll && activeTarget == null && focused == null &&
            focusedRow == request.rowKey && rememberedItem(request.rowKey) == request.sourceItemKey &&
            focusGeneration == request.focusGeneration + 1
        if (!onSource && !sourceDetachedByScroll && !sourceDisposedByScroll) return null
        val handle = handles[request.rowKey]?.takeIf { it === request.rowHandle } ?: return null
        val keys = handle.itemKeys()
        val index = (if (request.right) handle.index.wrapRightIndex(keys, request.sourceItemKey, handle.focusableItemKeys())
            else handle.index.wrapLeftIndex(keys, request.sourceItemKey, handle.focusableItemKeys())) ?: return null
        return index.takeIf { keys[it] == request.targetItemKey }
    }

    internal fun isHorizontalWrapCurrent(request: HorizontalWrapRequest, afterScroll: Boolean = false): Boolean =
        horizontalWrapIndex(request, afterScroll) != null

    internal fun focusHorizontalWrap(request: HorizontalWrapRequest, afterScroll: Boolean = false): Boolean =
        isHorizontalWrapCurrent(request, afterScroll) && focusItem(request.rowKey, request.targetItemKey)

    internal suspend fun scrollToHorizontalWrap(request: HorizontalWrapRequest): Boolean {
        val index = horizontalWrapIndex(request) ?: return false
        val handle = handles[request.rowKey] ?: return false
        handle.state.scrollToItem(index)
        return isHorizontalWrapCurrent(request, afterScroll = true)
    }

    private fun clearActiveTarget(target: Target) {
        if (activeTarget !== target) return
        activeRow = null
        activeItem = null
        activeTarget = null
        focusGeneration++
    }

    internal fun registerRow(
        rowKey: Any,
        state: LazyListState,
        itemKeys: () -> List<Any>,
        defaultItemKey: () -> Any?,
        focusableItemKeys: () -> List<Any>,
    ): () -> Unit {
        val handle = RowHandle(itemKeys, state, defaultItemKey, focusableItemKeys)
        handles[rowKey] = handle
        return { if (handles[rowKey] === handle) handles.remove(rowKey) }
    }

    internal fun Modifier.target(rowKey: Any, itemKey: Any, soundsOnFocus: Boolean): Modifier = composed {
        val target = remember(rowKey, itemKey) { Target(FocusRequester()) }
        target.soundsOnFocus = soundsOnFocus
        DisposableEffect(rowKey, itemKey) {
            rows.getOrPut(rowKey) { LinkedHashMap() }[itemKey] = target
            onDispose {
                rows[rowKey]?.let { row -> if (row[itemKey] === target) row.remove(itemKey) }
                if (rows[rowKey]?.isEmpty() == true) rows.remove(rowKey)
                if (focused === target) {
                    focused = null
                    focusedTileRemoved = true
                    removedFocusRow = rowKey
                }
                if (lastMoveTarget === target) lastMoveTarget = null
                clearActiveTarget(target)
            }
        }
        // The coordinates stay live and are only resolved on a key press; onGloballyPositioned
        // would dispatch for every placed tile on every frame of the vertical glide.
        focusRequester(target.requester)
            .browseFocusTarget(itemKey, rowKey = logicalRowFocusKey(rowKey))
            .onPlaced { target.coordinates = it }
            .onFocusChanged {
                if (it.hasFocus) {
                    if (activeTarget !== target) focusGeneration++
                    activeRow = rowKey
                    activeItem = itemKey
                    activeTarget = target
                    focusedRow = rowKey
                    focused = target
                    focusedTileRemoved = false
                    memory[logicalRowFocusKey(rowKey)] = itemKey
                } else clearActiveTarget(target)
            }
    }

    companion object {
        /** Keeps every row's remembered tile across Detail/Player; String keys are all screens use. */
        val Saver: Saver<RowColumnFocus, HashMap<String, String>> = Saver(
            save = { focus ->
                HashMap<String, String>().apply {
                    focus.memory.forEach { (row, item) -> if (row is String && item is String) put(row, item) }
                }
            },
            restore = { RowColumnFocus(it) },
        )
    }
}

@Composable
fun rememberRowColumnFocus(): RowColumnFocus = rememberSaveable(saver = RowColumnFocus.Saver) { RowColumnFocus() }

/**
 * Scrolls to a remembered tile, or [defaultItemKey] on first entry, even before it is composed.
 * [itemKeys] keeps physical list indices; [focusableItemKeys] can omit decorative/disabled cards.
 */
@Composable
fun RegisterRowColumnFocus(
    focus: RowColumnFocus?,
    rowKey: Any,
    state: LazyListState,
    itemKeys: List<Any>,
    defaultItemKey: Any? = null,
    focusableItemKeys: List<Any> = itemKeys,
) {
    RegisterBrowseFocusList(state, itemKeys, rowKey)
    if (focus == null) return
    val keys by rememberUpdatedState(itemKeys)
    val defaultKey by rememberUpdatedState(defaultItemKey)
    val focusableKeys by rememberUpdatedState(focusableItemKeys)
    DisposableEffect(focus, rowKey, state) {
        val unregister = focus.registerRow(rowKey, state, { keys }, { defaultKey }, { focusableKeys })
        onDispose { unregister() }
    }
}

/**
 * Registers a tile (or a container holding its focusable) as a [RowColumnFocus] target.
 * [soundsOnFocus]: the tile plays its own focus sound, so an Up/Down move adds none.
 */
fun Modifier.rowColumnFocusTarget(focus: RowColumnFocus?, rowKey: Any, itemKey: Any, soundsOnFocus: Boolean = false): Modifier =
    if (focus == null) this else with(focus) { target(rowKey, itemKey, soundsOnFocus) }

private class HorizontalRowMoveState {
    var wrapJob: Job? = null
    var pending: RowColumnFocus.HorizontalWrapRequest? = null
    var consumedWrapDown = false
}

/**
 * On a horizontal row's last enabled card, Right returns to its first card.
 * Left at the first card opens the sidebar on every browse view, Home and the hero pages
 * included. [wrapLeft] makes Left wrap to the last card instead; no screen uses it at present.
 */
fun Modifier.rowColumnFocusWrapRight(focus: RowColumnFocus, wrapLeft: Boolean = false): Modifier = composed {
    if (LocalHandheldUi.current) return@composed Modifier
    val uiSounds = LocalUiSoundPlayer.current
    val scope = rememberCoroutineScope()
    // Like vertical navigation, this bookkeeping is read only by input/coroutine callbacks.
    // Avoid snapshot writes on repeated key presses and async wrap completion.
    val move = remember(focus) { HorizontalRowMoveState() }
    DisposableEffect(focus) {
        onDispose { move.wrapJob?.cancel() }
    }
    onPreviewKeyEvent { event ->
        val right = event.key == Key.DirectionRight
        val left = wrapLeft && event.key == Key.DirectionLeft
        if (!right && !left) {
            if (event.type == KeyEventType.KeyDown) {
                move.wrapJob?.cancel()
                move.pending = null
                move.consumedWrapDown = false
            }
            return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyUp) {
            val consumed = move.consumedWrapDown
            move.consumedWrapDown = false
            return@onPreviewKeyEvent consumed
        }
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        if (move.wrapJob?.isActive == true) {
            if (move.pending?.right == right) {
                move.consumedWrapDown = true
                return@onPreviewKeyEvent true
            }
            move.wrapJob?.cancel()
            move.pending = null
        }
        val request = focus.horizontalWrapRequest(right) ?: run {
            // One-button Home rows still belong to content, not the sidebar.
            if (left && focus.isInUnregisteredRow()) {
                move.consumedWrapDown = true
                return@onPreviewKeyEvent true
            }
            return@onPreviewKeyEvent false
        }
        move.consumedWrapDown = true
        if (request.sourceItemKey == request.targetItemKey) return@onPreviewKeyEvent true
        if (focus.focusHorizontalWrap(request)) {
            if (focus.lastMoveNeedsSound) uiSounds?.playFocus()
            return@onPreviewKeyEvent true
        }
        move.pending = request
        move.wrapJob = scope.launch {
            try {
                if (!focus.scrollToHorizontalWrap(request)) return@launch
                repeat(12) {
                    withFrameNanos { }
                    if (!focus.isHorizontalWrapCurrent(request, afterScroll = true)) return@launch
                    if (focus.focusHorizontalWrap(request, afterScroll = true)) {
                        if (focus.lastMoveNeedsSound) uiSounds?.playFocus()
                        return@launch
                    }
                }
            } finally {
                if (move.pending === request) move.pending = null
            }
        }
        true
    }
}

/**
 * Routes Up/Down inside this container through [focus]; unresolved moves fall through.
 * Down from the last row wraps to the first via [scrollToTop]; Up from the first row reaches a
 * registered page header or whatever lies above the rows, else wraps to the last via [scrollToBottom]. The
 * list's own wrap would land on whichever tile geometry picks and the row would keep it.
 *
 * [scrollToRow] brings a row into the vertical list before its tiles are focused. A row that is
 * only prefetched (taller than the viewport, so nothing of it is placed) has no focus target yet;
 * scrolling the horizontal row alone would swallow Down.
 */
private class VerticalRowMoveState {
    var job: Job? = null
    var pendingRow: Any? = null
    var generation = 0L
}

/**
 * Share of a row move from rest after which focus moves to the destination, so the focus frame
 * lands as the row arrives. Bound to the list's real movement ([RowGlideProgress]).
 */
internal const val ROW_FOCUS_HANDOFF_FRACTION = .75f

/** Only for a glide that reports no progress: hand over after this long instead. */
internal const val ROW_FOCUS_HANDOFF_FALLBACK_MS = 250L

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.rowColumnFocusNavigation(
    focus: RowColumnFocus,
    scrollToTop: (suspend () -> Unit)? = null,
    scrollToBottom: (suspend () -> Unit)? = null,
    scrollToRow: (suspend (Any) -> Unit)? = null,
    /**
     * Move focus to the destination tile while its glide is still running (once the list has
     * moved most of the way, see [ROW_FOCUS_HANDOFF_FRACTION]) instead of after the spring tail
     * (~1 s). Only
     * for lists whose focused-row centering yields to an in-flight D-pad move.
     */
    focusBeforeScroll: Boolean = false,
    /** On virtual rows, the first logical row still gives Up to the page header. */
    upExitAt: ((Any?) -> Boolean)? = null,
    /** A circular list can choose an interior virtual lap instead of wrapping to physical zero. */
    wrapDownTarget: (() -> Any?)? = null,
    rowOrder: () -> List<Any>,
): Modifier = composed {
    if (LocalHandheldUi.current) return@composed Modifier
    val uiSounds = LocalUiSoundPlayer.current
    val scrollListActions = LocalScrollListActions.current
    val actionFocus = LocalScrollListActionFocus.current
    val view = LocalView.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val move = remember(focus) { VerticalRowMoveState() }
    // Early focus is only safe where focusing a tile never relocates the column itself.
    val earlyFocus = focusBeforeScroll && LocalBringIntoViewSpec.current === ExplicitRowScrollSpec
    DisposableEffect(move) {
        onDispose { move.job?.cancel() }
    }

    // The target row composes and settles its tiles a few frames after a scroll.
    suspend fun focusSettled(rowKey: Any) {
        repeat(12) {
            withFrameNanos { }
            if (focus.focusEntry(rowKey)) {
                if (focus.lastMoveNeedsSound) uiSounds?.playFocus()
                return
            }
        }
    }

    /** [following]: a press while the column still glides; focus then follows at once. */
    fun launchMove(rowKey: Any, following: Boolean = false, scroll: suspend () -> Unit) {
        val generation = ++move.generation
        move.pendingRow = rowKey
        move.job = scope.launch {
            try {
                var focusedEarly = false
                if (earlyFocus) {
                    // Start the glide (it publishes the pending row synchronously), then hand focus
                    // over while the row arrives: not on the key press (focus jumped ahead of the
                    // row), not after the whole spring tail (~1 s), but once the list has really
                    // moved most of the way. A slow device that drops frames hands over later.
                    val progress = RowGlideProgress()
                    val glide = launch(progress, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { scroll() }
                    var startNanos = -1L
                    while (true) {
                        val frameNanos = withFrameNanos { it }
                        if (startNanos < 0) startNanos = frameNanos
                        val moved = progress.fraction
                        val arriving = following || !glide.isActive ||
                            (moved >= 0f && moved >= ROW_FOCUS_HANDOFF_FRACTION) ||
                            (moved < 0f && frameNanos - startNanos >= ROW_FOCUS_HANDOFF_FALLBACK_MS * 1_000_000L)
                        if (!focus.isEntryPlaced(rowKey) && focus.canScrollToEntry(rowKey)) focus.scrollToEntry(rowKey)
                        if (arriving && focus.isEntryPlaced(rowKey) && focus.focusEntry(rowKey)) {
                            focusedEarly = true
                            if (focus.lastMoveNeedsSound) uiSounds?.playFocus()
                            break
                        }
                        if (!glide.isActive) break
                    }
                    glide.join()
                } else scroll()
                // The row's tiles compose after the vertical scroll. Wait for them before
                // scrolling sideways to the remembered one.
                var waited = 0
                while (waited < 12 && !focus.canScrollToEntry(rowKey) && !focus.isEntryPlaced(rowKey)) {
                    withFrameNanos { }
                    waited++
                }
                if (focus.canScrollToEntry(rowKey)) focus.scrollToEntry(rowKey)
                if (!focusedEarly) focusSettled(rowKey)
            } finally {
                // A newer Up/Down may already have retargeted the same shared motion state.
                if (move.generation == generation) {
                    move.pendingRow = null
                    move.job = null
                }
            }
        }
    }

    onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val down = when (event.key) {
            Key.DirectionDown -> true
            Key.DirectionUp -> false
            else -> return@onPreviewKeyEvent false
        }

        val order = rowOrder()
        val hadActiveMove = move.job?.isActive == true
        val pendingAnchor = move.pendingRow.takeIf { hadActiveMove }
        // RowCenteringState deliberately preserves velocity when its coroutine is cancelled.
        // Do not swallow a held/repeated direction; retarget from the row we were moving toward.
        if (hadActiveMove) move.job?.cancel()

        // Virtual wrap copies put a previous-lap row directly above the first logical row.
        // The header nevertheless remains the first Up destination whenever it is reachable.
        if (!down && upExitAt?.invoke(pendingAnchor ?: focus.currentRow()) == true) {
            val exited = if (actionFocus != null) runCatching { actionFocus.requestFocus() }.getOrDefault(false)
                else scrollListActions?.requestUpFocus(view) == true
            if (exited) {
                uiSounds?.playFocus()
                return@onPreviewKeyEvent true
            }
        }

        val next = focus.nextRow(order, down, pendingAnchor)
        if (next != null) {
            // A placed row can still sit behind Home's hero or an unfinished earlier move.
            // Its explicit scroll hook also publishes the new visual row; always finish that
            // transaction before transferring focus. Containers without one can enter directly.
            if (!hadActiveMove && scrollToRow == null && focus.focusEntry(next)) {
                // Exactly one tick per move: self-sounding tiles already play it on focus.
                if (focus.lastMoveNeedsSound) uiSounds?.playFocus()
                return@onPreviewKeyEvent true
            }
            if (scrollToRow == null && !focus.canScrollToEntry(next)) return@onPreviewKeyEvent false
            launchMove(next, following = hadActiveMove) { scrollToRow?.invoke(next) }
            return@onPreviewKeyEvent true
        }

        // If a rapid reversal/repeat reaches an edge while the previous glide is still in
        // flight, first finish parking that edge row. A following repeat can then wrap/exit.
        if (hadActiveMove && pendingAnchor != null && scrollToRow != null) {
            launchMove(pendingAnchor) { scrollToRow(pendingAnchor) }
            return@onPreviewKeyEvent true
        }

        if (!down && scrollToBottom != null && focus.isFirstRow(order, pendingAnchor)) {
            val exited = if (actionFocus != null) runCatching { actionFocus.requestFocus() }.getOrDefault(false)
                else scrollListActions?.requestUpFocus(view) == true
            // Anything focusable above the rows (the app home's update card) comes first; only
            // with nothing there does Up wrap to the last row.
            if (exited || runCatching { focusManager.moveFocus(FocusDirection.Up) }.getOrDefault(false)) {
                uiSounds?.playFocus()
                return@onPreviewKeyEvent true
            }
            val last = order.lastOrNull() ?: return@onPreviewKeyEvent false
            launchMove(last) {
                scrollToBottom()
            }
            return@onPreviewKeyEvent true
        }
        if (scrollToTop == null || !down || !focus.isLastRow(order, pendingAnchor)) return@onPreviewKeyEvent false
        val first = wrapDownTarget?.invoke() ?: order.firstOrNull() ?: return@onPreviewKeyEvent false
        launchMove(first) {
            scrollToTop()
        }
        true
    }
}
