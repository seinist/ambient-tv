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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.sync.Semaphore

/**
 * Card artwork of the next cards in the direction of movement, loaded into the memory cache before
 * the cards are composed. A card whose artwork is already in memory shows it in its first frame;
 * without this, a card that slides in waits for scrolling to settle and then fades its picture in
 * (see [ArtworkImage]'s staggered admission), which is visible on every move.
 *
 * It starts only once navigation has settled: while a row or the column of rows scrolls, and for
 * a short quiet window after the last move, nothing is requested. Loading during movement made
 * browsing stutter, most where several rows are on screen (each vertical move queued a whole
 * row of cards, each horizontal one four more): decoded bitmaps reach the GPU while the scroll
 * animation needs it. A paced move still finds the next cards in memory. Once it runs:
 * - at most one ahead request starts per frame and two are in flight per view;
 * - their decoding runs on one background-priority thread of its own, so visible cards keep the
 *   regular decoder threads (see AmbientTvApplication.artworkAheadDispatcher);
 * - a new viewport replaces the queued targets; requests already in flight finish.
 *
 * How far ahead depends on the view:
 * - a horizontal row or cinematic strip: 2 cards;
 * - a vertical list: the same, in entries;
 * - a grid or wall: 2 grid lines;
 * - a column of rows ([ArtworkAheadRows]): the visible cards of the next row.
 * Low-RAM devices go half as far.
 *
 * One instance per lazy layout ([ArtworkAheadScope]); its [ArtworkImage]s record the decode size of
 * their cards, so a warm request produces the very memory entry a card of that layout asks for.
 */
internal class ArtworkAhead(
    context: Context,
    private val parent: ArtworkAhead? = null,
    /** Size class this view's cards report to [parent] (rows of different card shapes). */
    private val parentKey: Any = Unit,
) {
    private val app = context.applicationContext as? AmbientTvApplication
    private val lowRam = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
    val steps: Int = if (lowRam) 1 else 2

    /** Decode size of this view's cards (largest seen; a larger bitmap serves smaller cards too). */
    private var size: AheadSize? = null
    /** Becomes true with the first measured card: the effects then warm their current range. */
    var sized by mutableStateOf(false)
        private set
    /** Column of rows only: card sizes reported by the rows inside, per size class. */
    private val keyedSizes = HashMap<Any, AheadSize>()
    /** Changes when a size class appears, so a column re-targets rows it could not size before. */
    var sizeClasses by mutableStateOf(0)
        private set
    private val inFlight = HashSet<Any>()
    private val targets = AheadTargets()
    private val parallel = Semaphore(2)

    /** Main thread: the decode size of a card in this view. */
    fun record(widthPx: Int, heightPx: Int, rgb565: Boolean) {
        if (widthPx !in 1..MAX_SIDE || heightPx !in 1..MAX_SIDE) return
        val current = size
        val next = if (current == null || widthPx * heightPx > current.width * current.height)
            AheadSize(widthPx, heightPx, rgb565) else current.copy(rgb565 = rgb565)
        size = next
        sized = true
        parent?.recordClass(parentKey, next)
    }

    private fun recordClass(key: Any, cardSize: AheadSize) {
        val current = keyedSizes[key]
        if (current != null && cardSize.width * cardSize.height <= current.width * current.height) return
        keyedSizes[key] = cardSize
        if (current == null) sizeClasses++
    }

    /** Main thread: the card size rows of [key] reported, null before one was composed. */
    fun sizeOf(key: Any): AheadSize? = keyedSizes[key]

    /** Main thread: replace what is still queued; nearest first. */
    fun target(next: List<AheadTarget>) = targets.replace(next)

    /** Main thread, for the lifetime of the view's effect: starts the queued targets. */
    suspend fun serve(): Unit = coroutineScope {
        while (true) {
            // Never while the user is moving: the frames of a scroll belong to the visible cards.
            val target = targets.nextWhen { awaitArtworkAheadQuiet() }
            parallel.acquire()
            try {
                // One start per frame: resolving and building a request stays off busy frames.
                withFrameNanos { }
            } catch (cancelled: CancellationException) {
                parallel.release()
                throw cancelled
            }
            launch {
                try {
                    val cardSize = target.size ?: size
                    if (cardSize != null) target.model()?.let { warm(it, cardSize) }
                } finally {
                    parallel.release()
                }
            }
        }
    }

    /** Main thread. Loads [model] as a card of [cardSize] would and indexes the memory entry. */
    private suspend fun warm(model: Any, cardSize: AheadSize) {
        val application = app ?: return
        // Telegram's sharp thumbnails have their own bounded decoder (MonogramDecodeHint).
        val url = model as? String
        if (url != null && (url.isBlank() || url.startsWith(com.ambient.tv.data.telegram.MONOGRAM_THUMB_SCHEME + "://"))) return
        if (!inFlight.add(model)) return
        try {
            val loader = SingletonImageLoader.get(application)
            val cache = loader.memoryCache ?: return
            if (cardArtworkKey(model) { cache[it] != null } != null) return
            val requestHeaders = artworkHeadersForModel(model, emptyMap())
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
                .size(cardSize.width, cardSize.height)
                .precision(Precision.INEXACT)
                .scale(Scale.FILL)
                .apply { if (cardSize.rgb565) bitmapConfig(android.graphics.Bitmap.Config.RGB_565) }
                .decoderCoroutineContext(application.artworkAheadDispatcher)
                .build()
            val result = loader.execute(request) as? SuccessResult ?: return
            result.memoryCacheKey?.let { rememberCardArtworkKey(model, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Best effort: the card loads normally.
        } finally {
            val _ = inFlight.remove(model)
        }
    }

    private companion object {
        const val MAX_SIDE = 1600
    }
}

internal data class AheadSize(val width: Int, val height: Int, val rgb565: Boolean)

/** One card to load ahead; [size] null means the view's own card size. */
internal class AheadTarget(val size: AheadSize? = null, val model: suspend () -> Any?)

/** Main thread: what an [ArtworkAhead] loads next. A new viewport replaces the whole queue. */
internal class AheadTargets {
    private var pending = ArrayDeque<AheadTarget>()
    private val signal = Channel<Unit>(Channel.CONFLATED)

    fun replace(next: List<AheadTarget>) {
        pending = ArrayDeque(next)
        val _ = signal.trySend(Unit)
    }

    suspend fun next(): AheadTarget {
        while (true) {
            pending.removeFirstOrNull()?.let { return it }
            signal.receive()
        }
    }

    /**
     * The next target once [ready] returned: it is taken after the wait, so a viewport that moved
     * on in the meantime is served instead of the one that was queued when the wait began.
     */
    suspend fun nextWhen(ready: suspend () -> Unit): AheadTarget {
        while (true) {
            while (pending.isEmpty()) signal.receive()
            ready()
            pending.removeFirstOrNull()?.let { return it }
        }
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
private fun rememberArtworkAhead(sizeClass: Any = Unit): ArtworkAhead {
    val context = LocalContext.current
    val parent = LocalArtworkAheadRows.current
    return remember(context, parent, sizeClass) { ArtworkAhead(context, parent, sizeClass) }
}

/**
 * Wraps one lazy row/strip or list ([content] holds the LazyRow/LazyColumn using [state]): its
 * cards record their size here, and the next items in the direction of movement are warmed.
 * [active] limits it to the row being navigated (focused or scrolled), so the rows a vertical move
 * merely composes do not all request their next cards. [modelAt] resolves an item index of the
 * lazy layout to the artwork its card shows (null for headers and placeholders). [sizeClass]
 * groups rows of one card shape inside an [ArtworkAheadRows].
 */
@Composable
internal fun ArtworkAheadScope(
    state: LazyListState,
    /** Read only inside the effect: a row's focus changes must not recompose the row. */
    active: State<Boolean> = AlwaysAhead,
    /** Small, cheap artwork (station logos) needs fewer steps. */
    maxSteps: Int = 2,
    sizeClass: Any = Unit,
    modelAt: suspend (Int) -> Any?,
    content: @Composable () -> Unit,
) {
    val ahead = rememberArtworkAhead(sizeClass)
    val resolve = rememberUpdatedState(modelAt)
    LaunchedEffect(state, ahead, active, maxSteps) {
        launch { ahead.serve() }
        val direction = AheadDirection()
        snapshotFlow {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            if (!active.value || visible.isEmpty() || !ahead.sized) null
            else AheadRange(visible.first().index, visible.last().index, info.totalItemsCount, 1, state.isScrollInProgress)
        }.distinctUntilChanged().collect { range ->
            // While the row scrolls nothing is queued; the settled range follows when it stops.
            if (range == null || range.moving) return@collect ahead.target(emptyList())
            val steps = minOf(ahead.steps, maxSteps)
            ahead.target(artworkAheadIndices(range.first, range.last, range.total, direction.update(range.first), steps, 1)
                .map { index -> AheadTarget { resolve.value(index) } })
        }
    }
    CompositionLocalProvider(LocalArtworkAhead provides ahead, content = content)
}

private data class AheadRange(val first: Int, val last: Int, val total: Int, val span: Int, val moving: Boolean)

/** The cards of one row as [ArtworkAheadRows] loads them: [sizeClass] as the row's scope reports it. */
internal class AheadRowModels(val sizeClass: Any, val models: List<Any?>)

/**
 * A vertical column of horizontal rows: after each vertical move, the cards a row shows when it
 * enters ([rowModels], in order) of the next row in the direction of movement are loaded, so it
 * enters with its pictures instead of dark placeholders. The rows inside keep their own
 * [ArtworkAheadScope] and report their card size here per size class; a row whose class has not
 * been composed yet is skipped. [rowModels] resolves a lazy index of the column.
 */
@Composable
internal fun ArtworkAheadRows(
    state: LazyListState,
    rowModels: (Int) -> AheadRowModels?,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val ahead = remember(context) { ArtworkAhead(context) }
    val resolve = rememberUpdatedState(rowModels)
    LaunchedEffect(state, ahead) {
        launch { ahead.serve() }
        val direction = AheadDirection()
        snapshotFlow {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            // The next row's cards only once the vertical move has come to rest.
            if (visible.isEmpty() || ahead.sizeClasses == 0 || state.isScrollInProgress) null
            else Triple(visible.first().index, visible.last().index, info.totalItemsCount) to ahead.sizeClasses
        }.distinctUntilChanged().collect { snapshot ->
            val (first, last, total) = snapshot?.first ?: return@collect ahead.target(emptyList())
            val step = direction.update(first)
            ahead.target(artworkAheadIndices(first, last, total, step, steps = 1, span = 1).flatMap { row ->
                val entry = resolve.value(row) ?: return@flatMap emptyList()
                val size = ahead.sizeOf(entry.sizeClass) ?: return@flatMap emptyList()
                entry.models.filterNotNull().map { model -> AheadTarget(size) { model } }
            })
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
        launch { ahead.serve() }
        val direction = AheadDirection()
        snapshotFlow {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            if (visible.isEmpty() || !ahead.sized) null else AheadRange(visible.first().index, visible.last().index,
                info.totalItemsCount, visible.maxOf { it.column } + 1, moving = false)
        }.distinctUntilChanged().collect { range ->
            if (range == null) return@collect ahead.target(emptyList())
            ahead.target(artworkAheadIndices(range.first, range.last, range.total, direction.update(range.first),
                minOf(ahead.steps, maxSteps), range.span).map { index -> AheadTarget { resolve.value(index) } })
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

/** Ahead loads and the cinematic backdrop wait for navigation to settle. */
private suspend fun awaitArtworkAheadQuiet() =
    com.ambient.tv.data.browse.BrowseWorkBudget.awaitQuietWindow(ARTWORK_AHEAD_QUIET_MS, Long.MAX_VALUE)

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
