package com.ambient.tv.ui.common

import kotlin.math.abs

/** Screen coordinates remain stable when controls scroll or a different window opens. */
internal class TvPointerFocusState {
    // Separate initialization from the coordinates so even NaN/Infinity retain
    // their previous comparison behavior without boxing a Float per pointer move.
    private var hasPosition = false
    private var x = 0f
    private var y = 0f
    private var pointerActive = true

    fun onKeyInput() { pointerActive = false }

    fun onPointer(screenX: Float, screenY: Float, entered: Boolean, pressed: Boolean = false): Boolean {
        val moved = !hasPosition || abs(screenX - x) > 1f || abs(screenY - y) > 1f
        if (moved || pressed) {
            hasPosition = true
            x = screenX
            y = screenY
            pointerActive = true
        }
        return moved || pressed || (entered && pointerActive)
    }
}
