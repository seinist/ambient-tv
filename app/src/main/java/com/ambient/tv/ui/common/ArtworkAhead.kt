package com.ambient.tv.ui.common

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
 * One instance per browse view; [ArtworkImage] records the decode size of its cards so the warm
 * request produces the very memory entry a card of this view asks for.
 */
internal class ArtworkAhead(context: Context) {
    private val app = context.applicationContext as? AmbientTvApplication
    private val lowRam = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
    val steps: Int = if (lowRam) 1 else 2

    private var width = 0
    private var height = 0
    private var rgb565 = false
    private val inFlight = HashSet<String>()
    // A few parallel requests: a grid step is a whole line of cards.
    private val parallel = Semaphore(3)

    /** Warm the cards at [indices] (nearest first); cancelled as soon as the range moves again. */
    suspend fun warmAll(indices: List<Int>, modelAt: suspend (Int) -> String?) = coroutineScope {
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
        this.rgb565 = rgb565
    }

    /** Main thread. Loads [model] as a card of this view would and indexes the memory entry. */
    suspend fun warm(model: String, headers: Map<String, String> = emptyMap()) {
        val application = app ?: return
        // Telegram's sharp thumbnails have their own bounded decoder (MonogramDecodeHint).
        if (model.startsWith(com.ambient.tv.data.telegram.MONOGRAM_THUMB_SCHEME + "://")) return
        if (width == 0 || model.isBlank() || !inFlight.add(model)) return
        try {
            val loader = SingletonImageLoader.get(application)
            val cache = loader.memoryCache ?: return
            if (cardArtworkKey(model) { cache[it] != null } != null) return
            val requestHeaders = artworkHeadersForModel(model, headers)
            // Offline/unavailable servers: the card itself decides; never key a blocked request.
            if (application.mediaArtworkNetworkAccess.blocked(model, requestHeaders)) return
            val address = application.mediaArtworkRefresh.address(model, requestHeaders)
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

/**
 * A lazy row/strip or list: warm [ArtworkAhead.steps] items in the direction of movement.
 * [active] limits it to the row being navigated (a focused or scrolled row), so the rows a
 * vertical move merely composes do not all request their next cards. [modelAt] resolves an
 * item index of the lazy layout to its card artwork (null for headers/placeholders).
 */
@Composable
internal fun ArtworkAheadEffect(state: LazyListState, active: Boolean = true, modelAt: suspend (Int) -> String?) {
    val ahead = LocalArtworkAhead.current ?: return
    val resolve = rememberUpdatedState(modelAt)
    LaunchedEffect(state, ahead, active) {
        if (!active) return@LaunchedEffect
        val direction = AheadDirection()
        snapshotFlow {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            if (visible.isEmpty()) null else Triple(visible.first().index, visible.last().index, info.totalItemsCount)
        }.distinctUntilChanged().collectLatest { range ->
            if (range == null) return@collectLatest
            val (first, last, total) = range
            ahead.warmAll(artworkAheadIndices(first, last, total, direction.update(first), ahead.steps, 1)) {
                resolve.value(it)
            }
        }
    }
}

/** A lazy grid or wall: warm [ArtworkAhead.steps] grid lines in the direction of movement. */
@Composable
internal fun ArtworkAheadEffect(state: LazyGridState, modelAt: suspend (Int) -> String?) {
    val ahead = LocalArtworkAhead.current ?: return
    val resolve = rememberUpdatedState(modelAt)
    LaunchedEffect(state, ahead) {
        val direction = AheadDirection()
        snapshotFlow {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            if (visible.isEmpty()) null else listOf(visible.first().index, visible.last().index, info.totalItemsCount,
                visible.maxOf { it.column } + 1)
        }.distinctUntilChanged().collectLatest { range ->
            if (range == null) return@collectLatest
            val (first, last, total, columns) = range
            ahead.warmAll(artworkAheadIndices(first, last, total, direction.update(first), ahead.steps, columns)) {
                resolve.value(it)
            }
        }
    }
}
