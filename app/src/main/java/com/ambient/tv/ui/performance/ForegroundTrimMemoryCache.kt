package com.ambient.tv.ui.performance

import android.content.ComponentCallbacks2
import coil3.memory.MemoryCache

/**
 * Coil memory cache that does not give up the browse artwork on a mild foreground memory warning.
 *
 * Coil halves its cache on every [ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW]. MediaTek TVs
 * (Philips TA1) run many system services and send that level again and again while the app is
 * in front, so a few halvings emptied the cache and every card scrolled off screen loaded again
 * on the way back. The SHIELD rarely sends it, which is why it kept its cards.
 *
 * - RUNNING_LOW: trims at most to [RUNNING_LOW_KEEP_FRACTION] of the configured size.
 * - RUNNING_CRITICAL and everything Coil does in the background (clear, max size) pass through.
 *
 * [trimLevel] is the last level the application received; it is read when Coil calls
 * [trimToSize] from its own callback for the same event.
 */
@OptIn(coil3.annotation.ExperimentalCoilApi::class) // initialMaxSize follows the configured size.
internal class ForegroundTrimMemoryCache(
    private val delegate: MemoryCache,
    private val trimLevel: () -> Int,
) : MemoryCache by delegate {
    @Volatile private var configuredMaxSize = delegate.maxSize

    /** Coil restores this size when the app returns from the background. */
    override val initialMaxSize: Long get() = configuredMaxSize

    /** New budget from Settings, effective at once and kept across background trims. */
    fun resize(bytes: Long) {
        configuredMaxSize = bytes
        delegate.maxSize = bytes
    }

    /** ART pressure during playback is not an ordinary mild foreground trim. Keep the
     * configured browse size for the next screen but release cached bitmap references now. */
    fun reclaimForPlayback() = delegate.trimToSize(0)

    override fun trimToSize(size: Long) {
        delegate.trimToSize(foregroundTrimTarget(size, trimLevel(), delegate.maxSize))
    }
}

internal const val RUNNING_LOW_KEEP_FRACTION = 0.75

// Android 14+ no longer sends RUNNING_* levels, but older TVs still do. Keep the
// legacy critical threshold so those devices can release the full requested amount.
@Suppress("DEPRECATION")
private const val LEGACY_RUNNING_CRITICAL = ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL

/** Size Coil's [MemoryCache.trimToSize] request is reduced to for [level]. */
internal fun foregroundTrimTarget(requested: Long, level: Int, maxSize: Long): Long =
    if (level >= LEGACY_RUNNING_CRITICAL) requested
    else maxOf(requested, (maxSize * RUNNING_LOW_KEEP_FRACTION).toLong())
