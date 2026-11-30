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
        val previousRaw = raw
        val projected = gameTouchOutputState(next, presentation, independentN64)
        // Held flags are UI-only. Keypad travel within the same projected direction
        // is also frame-equivalent. N64 raw buttons remain part of the wire contract.
        if (projected.buttons != output.buttons || projected.leftStick != output.leftStick ||
            projected.rightStick != output.rightStick ||
            (presentation.n64 && previousRaw.buttons != next.buttons)) cachedFrame = null
        raw = next
        if (projected != output) output = projected
    }
}
