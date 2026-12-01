package com.ambient.tv.ui.gamepad.retro

/** Complete projected virtual-pad sample. Discrete stick directions are transport-ordering
 * hints only: the native core still receives ordinary Libretro buttons and analog axes.
 * Low nibble = left stick, high nibble = right stick; bits left/right/up/down.
 */
internal data class RetroTouchFrame(
    val buttons: Int = 0,
    val leftX: Float = 0f,
    val leftY: Float = 0f,
    val rightX: Float = 0f,
    val rightY: Float = 0f,
    val digitalDirections: Int = 0,
)

internal fun retroTouchDirectionBits(x: Float, y: Float): Int =
    (if (x < 0f) 1 else if (x > 0f) 2 else 0) or
        (if (y < 0f) 4 else if (y > 0f) 8 else 0)
