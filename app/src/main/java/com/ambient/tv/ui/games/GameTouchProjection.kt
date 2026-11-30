package com.ambient.tv.ui.games

import com.ambient.tv.ui.gamepad.retro.RetroTouchFrame

/** Main-thread cache shared by local and companion overlays, scoped to one layout/presentation. */
internal class GameTouchProjection(
    initial: GameTouchInputState,
    private val presentation: GameTouchPresentation,
    private val independentN64: Boolean,
) {
    private var raw = initial
    var output = gameTouchOutputState(initial, presentation, independentN64)
        private set
    private var cachedFrame: RetroTouchFrame? = null

    /** Legacy callbacks need only projected state; materialize the full frame only on demand. */
    val frame: RetroTouchFrame
        get() = cachedFrame ?: gameTouchFrame(raw, output, presentation).also { cachedFrame = it }

    fun update(next: GameTouchInputState) {
        if (raw == next) return
        raw = next
        // Held flags are UI-only for frame projection. The raw buttons must still be
        // retained because N64 digital directions are derived from pre-projection slots.
        val projected = gameTouchOutputState(next, presentation, independentN64)
        if (projected != output) output = projected
        cachedFrame = null
    }
}
