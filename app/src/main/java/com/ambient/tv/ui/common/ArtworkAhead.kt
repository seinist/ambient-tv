package com.ambient.tv.ui.common

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.snapshotFlow
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.bitmapConfig
import coil3.size.Dimension
import coil3.size.Precision
import coil3.size.Scale
import com.ambient.tv.AmbientTvApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Card artwork of the next cards in the scroll direction, loaded into the memory cache before the
 * cards are composed. A card whose artwork is already in memory shows it in its first frame;
 * without this, a card that slides in waits for scrolling to settle and then fades its picture in
 * (see [ArtworkImage]'s staggered admission), which is visible on every move.
 *
 * Composition stays as it is: the lazy layouts' small cache windows (BrowseLazyState) are
 * unchanged, only images are requested ahead. How far ahead depends on the view:
 * - a horizontal row or cinematic strip: [steps] cards in the direction of movement;
 * - a vertical list: [steps] entries;
 * - a grid or wall: [steps] grid lines, i.e. [steps] x columns cards.
 * Low-RAM devices request one step only.
 *
 * One instance per lazy layout ([ArtworkAheadScope]); its [ArtworkImage]s record the decode size of
 * their cards, so a warm request produces the very memory entry a card of that layout asks for.
 */
internal class ArtworkAhead(context: Context, private val parent: ArtworkAhead? = null) {
    private val app = context.applicationContext as? AmbientTvApplication
    private val lowRam = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
    val steps: Int = if (lowRam) 1 else 2

    private var width = 0
    private var height = 0
    /** Becomes true with the first measured card: the effects then warm their current range. */
    var sized by mutableStateOf(false)
        private set
    private var rgb565 = false
    private val inFlight = HashSet<Any>()
    // A few parallel requests: a grid step is a whole line of cards.
    private val parallel = Semaphore(3)

    /** Warm the cards at [indices] (nearest first); cancelled as soon as the range moves again. */
    suspend fun warmAll(indices: List<Int>, modelAt: suspend (Int) -> Any?) = coroutineScope {
        for (index in indices) launch {
            parallel.withPermit { modelAt(index)?.let { warm(it) } }
        }
    }

    /** Main thread: the decode size of a card in this view (largest seen; a larger bitmap serves smaller cards too). */
    fun record(widthPx: Int, heightPx: Int, rgb565: Boolean) {
        if (widthPx !in 1..MAX_SIDE || heightPx !in 1..MAX_SIDE) return
        if (widthPx * heightPx > width * height) {
            width = widthPx
            height = heightPx
        }
        sized = true
        this.rgb565 = rgb565
        // A column of rows warms the next row with the size its rows' cards decode at.
        parent?.record(widthPx, heightPx, rgb565)
    }

    /** Main thread. Loads [model] as a card of this view would and indexes the memory entry. */
    suspend fun warm(model: Any, headers: Map<String, String> = emptyMap()) {
        val application = app ?: return
        // Telegram's sharp thumbnails have their own bounded decoder (MonogramDecodeHint).
        val url = model as? String
        if (url != null && (url.isBlank() || url.startsWith(com.ambient.tv.data.telegram.MONOGRAM_THUMB_SCHEME + "://"))) return
        if (width == 0 || !inFlight.add(model)) return
        try {
            val loader = SingletonImageLoader.get(application)
            val cache = loader.memoryCache ?: return
            if (cardArtworkKey(model) { cache[it] != null } != null) return
            val requestHeaders = artworkHeadersForModel(model, headers)
            // Offline/unavailable servers: the card itself decides; never key a blocked request.
            if (url != null && application.mediaArtworkNetworkAccess.blocked(url, requestHeaders)) return
            val address = url?.let { application.mediaArtworkRefresh.address(it, requestHeaders) }
            val request = ImageRequest.Builder(application)
                .data(model)
                // The same key extras as ArtworkImage, so the card finds this entry.
                .memoryCacheKeyExtra(com.ambient.tv.network.MEDIA_ARTWORK_IDENTITY_EXTRA, address?.imageKey)
                .memoryCacheKeyExtra(com.ambient.tv.network.MEDIA_ARTWORK_HEADERS_EXTRA,
                    com.ambient.tv.network.mediaArtworkHeadersKey(requestHeaders))
                .requestHeaders(requestHeaders)
                .size(width, height)
                .precision(Precision.INEXACT)
                .scale(Scale.FILL)
                .apply { if (rgb565) bitmapConfig(android.graphics.Bitmap.Config.RGB_565) }
                .build()
            val result = loader.execute(request) as? SuccessResult ?: return
            result.memoryCacheKey?.let { rememberCardArtworkKey(model, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Best effort: the card loads normally.
        } finally {
            inFlight.remove(model)
        }
    }

    private companion object {
        const val MAX_SIDE = 1600
    }
}

internal val LocalArtworkAhead = staticCompositionLocalOf<ArtworkAhead?> { null }

/** Only [ArtworkAheadRows]: the row scopes inside report their card size to it. */
private val LocalArtworkAheadRows = staticCompositionLocalOf<ArtworkAhead?> { null }

/** Decode size a card requests: the measured size, or its 1080p projection (Settings › Appearance). */
internal fun ArtworkAhead.recordCard(widthPx: Int, heightPx: Int, cap1080: Boolean, density: Float, rgb565: Boolean) {
    if (!cap1080) return record(widthPx, heightPx, rgb565)
    val size = cardImage1080Size(widthPx, heightPx, density)
    val w = (size.width as? Dimension.Pixels)?.px ?: return
    val h = (size.height as? Dimension.Pixels)?.px ?: return
    record(w, h, rgb565)
}

/**
 * The indices to warm after the visible range [first]..[last] moved by [direction] (+1 forward,
 * -1 back); [span] items make up one step (1 in a list or row, the column count in a grid).
 */
internal fun artworkAheadIndices(first: Int, last: Int, total: Int, direction: Int, steps: Int, span: Int): List<Int> {
    if (first < 0 || last < first || total <= 0 || steps <= 0 || span <= 0) return emptyList()
    val count = steps * span
    return if (direction < 0) ((first - 1) downTo maxOf(0, first - count)).toList()
    else ((last + 1)..minOf(total - 1, last + count)).toList()
}

/** Tracks the direction of a visible range: forward until it first moves back. */
private class AheadDirection {
    private var previousFirst = -1
    private var direction = 1
    fun update(first: Int): Int {
        if (previousFirst >= 0 && first != previousFirst) direction = if (first > previousFirst) 1 else -1
        previousFirst = first
        return direction
    }
}

@Composable
private fun rememberArtworkAhead(): ArtworkAhead {
    val context = LocalContext.current
    val parent = LocalArtworkAheadRows.current
    return remember(context, parent) { ArtworkAhead(context, parent) }
}

/**
 * Wraps one lazy row/strip or list ([content] holds the LazyRow/LazyColumn using [state]): its
 * cards record their size here, and [ArtworkAhead.steps] items in the direction of movement are
 * warmed. [active] limits it to the row being navigated (focused or scrolled), so the rows a
 * vertical move merely composes do not all request their next cards. [modelAt] resolves an item
 * index of the lazy layout to the artwork its card shows (null for headers and placeholders).
 */
@Composable
internal fun ArtworkAheadScope(
    state: LazyListState,
    /** Read only inside the effect: a row's focus changes must not recompose the row. */
    active: State<Boolean> = AlwaysAhead,
    /** Small, cheap artwork (station logos) needs fewer steps. */
    maxSteps: Int = 2,
    modelAt: suspend (Int) -> Any?,
    content: @Composable () -> Unit,
) {
    val ahead = rememberArtworkAhead()
    val resolve = rememberUpdatedState(modelAt)
    LaunchedEffect(state, ahead, active, maxSteps) {
        val direction = AheadDirection()
        snapshotFlow {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            if (!active.value || visible.isEmpty() || !ahead.sized) null
            else Triple(visible.first().index, visible.last().index, info.totalItemsCount)
        }.distinctUntilChanged().collectLatest { range ->
            if (range == null) return@collectLatest
            val (first, last, total) = range
            val step = direction.update(first)
            awaitArtworkAheadQuiet(state)
            ahead.warmAll(artworkAheadIndices(first, last, total, step, minOf(ahead.steps, maxSteps), 1)) {
                resolve.value(it)
            }
        }
    }
    CompositionLocalProvider(LocalArtworkAhead provides ahead, content = content)
}

/**
 * A vertical column of horizontal rows whose cards all have one size (SmartTube rows): after a
 * vertical move has settled, the first [cardsPerRow] cards of the next row in the direction of
 * movement are loaded, so that row enters with its pictures instead of dark placeholders.
 * The rows inside keep their own [ArtworkAheadScope]; their cards report their size here too.
 * [rowModels] resolves a lazy index of the column to the artwork of that row's cards, in order.
 */
@Composable
internal fun ArtworkAheadRows(
    state: LazyListState,
    cardsPerRow: Int,
    rowModels: (Int) -> List<Any?>?,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val ahead = remember(context) { ArtworkAhead(context) }
    val resolve = rememberUpdatedState(rowModels)
    val cards = rememberUpdatedState(cardsPerRow)
    LaunchedEffect(state, ahead) {
        val direction = AheadDirection()
        snapshotFlow {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            if (visible.isEmpty() || !ahead.sized) null
            else Triple(visible.first().index, visible.last().index, info.totalItemsCount)
        }.distinctUntilChanged().collectLatest { range ->
            if (range == null) return@collectLatest
            val (first, last, total) = range
            val step = direction.update(first)
            awaitArtworkAheadQuiet(state)
            for (row in artworkAheadIndices(first, last, total, step, steps = 1, span = 1)) {
                val models = resolve.value(row)?.take(cards.value.coerceAtLeast(1)) ?: continue
                ahead.warmAll(models.indices.toList()) { models[it] }
            }
        }
    }
    // Not LocalArtworkAhead: only the rows' own scopes record, and forward to this one.
    CompositionLocalProvider(LocalArtworkAheadRows provides ahead, content = content)
}

/** The same for a lazy grid or wall: [ArtworkAhead.steps] grid lines in the direction of movement. */
@Composable
internal fun ArtworkAheadScope(
    state: LazyGridState,
    maxSteps: Int = 2,
    modelAt: suspend (Int) -> Any?,
    content: @Composable () -> Unit,
) {
    val ahead = rememberArtworkAhead()
    val resolve = rememberUpdatedState(modelAt)
    LaunchedEffect(state, ahead, maxSteps) {
        val direction = AheadDirection()
        snapshotFlow {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            if (visible.isEmpty() || !ahead.sized) null else listOf(visible.first().index, visible.last().index,
                info.totalItemsCount, visible.maxOf { it.column } + 1)
        }.distinctUntilChanged().collectLatest { range ->
            if (range == null) return@collectLatest
            val (first, last, total, columns) = range
            val step = direction.update(first)
            awaitArtworkAheadQuiet(state)
            ahead.warmAll(artworkAheadIndices(first, last, total, step, minOf(ahead.steps, maxSteps), columns)) {
                resolve.value(it)
            }
        }
    }
    CompositionLocalProvider(LocalArtworkAhead provides ahead, content = content)
}

/**
 * A row inside a column of rows: only the row being navigated (focused or scrolled) loads ahead.
 * The state is handed to [ArtworkAheadScope] unread, so moving between rows recomposes nothing.
 */
@Composable
internal fun rememberRowAheadActive(state: LazyListState): Pair<Modifier, State<Boolean>> {
    val focused = remember(state) { mutableStateOf(false) }
    val scrolled = remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.first { it }
        scrolled.value = true
    }
    val modifier = remember(state) {
        Modifier.onFocusChanged { if (focused.value != it.hasFocus) focused.value = it.hasFocus }
    }
    val active = remember(state) { derivedStateOf { focused.value || scrolled.value } }
    return modifier to active
}

private val AlwaysAhead: State<Boolean> = object : State<Boolean> { override val value = true }

/**
 * Ahead requests start once navigation has settled. During a held D-pad or a running scroll
 * animation the frame budget belongs to the visible cards (BrowseArtworkStartLimiter); the next
 * move cancels the wait. A paced move still finds the next cards in memory.
 */
private suspend fun awaitArtworkAheadQuiet(state: androidx.compose.foundation.gestures.ScrollableState? = null) {
    // Not every lazy layout reports its scroll animation to BrowseWorkBudget: wait for its own too.
    state?.let { scrollable -> snapshotFlow { scrollable.isScrollInProgress }.first { !it } }
    com.ambient.tv.data.browse.BrowseWorkBudget.awaitQuietWindow(ARTWORK_AHEAD_QUIET_MS, Long.MAX_VALUE)
}

internal const val ARTWORK_AHEAD_QUIET_MS = 120L

/**
 * Cinematic views: the full-screen backdrop of the card the next move will focus (one image, in
 * the direction of the last move), loaded through the backdrop loader as the hero would request
 * it, so the hero changes without waiting for its download. Not on low-RAM or reduced-effects
 * devices, and not where no focus backdrop is shown: one backdrop weighs as much as dozens of cards.
 */
@Composable
internal fun BackdropAheadEffect(focusedIndex: Int, modelAt: suspend (Int) -> Any?) {
    val context = LocalContext.current
    val profile = LocalPerformanceProfile.current
    val lowRam = remember(context) { context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true }
    val enabled = LocalFocusArtworkBackdrop.current && !LocalHomeBackgroundVisible.current &&
        !profile.reducedEffects && !lowRam
    val screen = LocalWindowInfo.current.containerSize
    val rgb565 = profile.constrainImageDecodeSize
    val resolve = rememberUpdatedState(modelAt)
    val direction = remember { AheadDirection() }
    LaunchedEffect(focusedIndex, enabled) {
        if (!enabled || focusedIndex < 0) return@LaunchedEffect
        val step = direction.update(focusedIndex)
        // Only once the hero itself had its turn: rapid moves cancel this.
        delay(BACKDROP_AHEAD_DELAY_MS)
        awaitArtworkAheadQuiet()
        val model = resolve.value(focusedIndex + step) ?: return@LaunchedEffect
        warmBackdrop(context, model, screen, rgb565)
    }
}

private const val BACKDROP_AHEAD_DELAY_MS = 350L

private suspend fun warmBackdrop(context: Context, model: Any, screen: IntSize, rgb565: Boolean) {
    val app = context.applicationContext as? AmbientTvApplication ?: return
    if (model is String && model.isBlank()) return
    if (screen.width !in 1..8192 || screen.height !in 1..8192) return
    try {
        val headers = artworkHeadersForModel(model, emptyMap())
        if (model is String && app.mediaArtworkNetworkAccess.blocked(model, headers)) return
        // Same data, headers and (absent) key extras as CrossfadeBackdropImage; the screen size
        // covers the hero's full-screen box.
        val request = ImageRequest.Builder(app)
            .data(model)
            .requestHeaders(headers)
            .size(screen.width, screen.height)
            .precision(Precision.INEXACT)
            .scale(Scale.FILL)
            .apply { if (rgb565) bitmapConfig(android.graphics.Bitmap.Config.RGB_565) }
            .build()
        com.ambient.tv.backdropImageLoader(app).execute(request)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Best effort: the hero loads normally.
    }
}
