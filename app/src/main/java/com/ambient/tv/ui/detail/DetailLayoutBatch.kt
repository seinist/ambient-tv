package com.ambient.tv.ui.detail

/** Stages independent row updates until the page can present one consistent layout.
 * Applying to the latest state preserves unrelated changes (e.g. action progress). */
internal class DetailLayoutBatch<T> {
    private val changes = mutableListOf<(T) -> T>()
    fun stage(change: (T) -> T) { changes += change }
    fun applyTo(latest: T): T = changes.fold(latest) { state, change -> change(state) }
}

internal fun detailLayoutWaiting(
    verified: Boolean, offline: Boolean, removed: Boolean,
    refreshing: Boolean, layoutReady: Boolean, pendingPlay: Boolean,
): Boolean = !offline && !removed && if (verified) !layoutReady else refreshing && !pendingPlay
