package com.ambient.tv.ui.games

import com.ambient.tv.ui.gamepad.retro.RetroTouchFrame

/** Main-thread cache shared by local and companion overlays, scoped to one layout/presentation. */
internal class GameTouchProjection(
    initial: GameTouchInputState,
    private val presentation: GameTouchPresentation,
    private val independentN64: Boolean,
) {
    private var raw = initial
    private val mapN64 = presentation.n64 && presentation.stickActions.isEmpty()
    private var mappedButtons = if (mapN64) gameTouchN64Buttons(initial.buttons, independentN64) else null
    var output = gameTouchOutputState(initial, presentation, independentN64, mappedButtons)
        private set
    private var cachedFrame: RetroTouchFrame? = null

    /** Legacy callbacks need only projected state; materialize the full frame only on demand. */
    val frame: RetroTouchFrame
        get() = cachedFrame ?: gameTouchFrame(raw, output, presentation).also { cachedFrame = it }

    fun update(next: GameTouchInputState) {
        if (raw == next) return
        val previousRaw = raw
        if (mapN64 && previousRaw.buttons != next.buttons) {
            val mapped = gameTouchN64Buttons(next.buttons, independentN64)
            if (mapped != mappedButtons) mappedButtons = mapped
        }
        val projected = gameTouchOutputState(next, presentation, independentN64, mappedButtons)
        // Held flags are UI-only. Keypad travel within the same projected direction
        // is also frame-equivalent. N64 raw buttons remain part of the wire contract.
        if (projected.buttons != output.buttons || projected.leftStick != output.leftStick ||
            projected.rightStick != output.rightStick ||
            (presentation.n64 && previousRaw.buttons != next.buttons)) cachedFrame = null
        raw = next
        if (projected != output) output = projected
    }
}
