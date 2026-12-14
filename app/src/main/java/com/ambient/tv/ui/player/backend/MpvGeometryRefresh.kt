package com.ambient.tv.ui.player.backend

internal fun interface MpvNativeGeometryRead {
    fun read(display: Boolean, values: DoubleArray): Boolean
}

internal fun interface MpvLegacyGeometryRead {
    fun read(name: String): Double
}

/** Owner-thread scratch for two live MPV geometry properties. Never retains a source snapshot across reads. */
internal class MpvGeometryReader(
    private val nativeRead: MpvNativeGeometryRead,
    private val legacyRead: MpvLegacyGeometryRead,
) {
    private val values = DoubleArray(2)
    private var nativeAvailable = true
    val width: Double get() = values[0]
    val height: Double get() = values[1]

    fun clear() {
        values[0] = 0.0
        values[1] = 0.0
    }

    fun read(display: Boolean) {
        if (nativeAvailable) {
            try {
                if (nativeRead.read(display, values)) return
            } catch (_: UnsatisfiedLinkError) {
                // Older optional native builds retain the original independent reads.
                nativeAvailable = false
            }
        }
        values[0] = legacyRead.read(if (display) "video-params/dw" else "width")
        values[1] = legacyRead.read(if (display) "video-params/dh" else "height")
    }
}

/** Numeric equivalent of the previous nullable formatted upscaler geometry signature. */
internal class MpvGeometryRefreshState {
    private var active = false
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    fun reset() { active = false }

    fun update(active: Boolean, sourceWidth: Double, sourceHeight: Double,
               surfaceWidth: Int, surfaceHeight: Int): Boolean {
        if (!active) {
            val changed = this.active
            this.active = false
            return changed
        }
        val sw = dimension(sourceWidth)
        val sh = dimension(sourceHeight)
        val ow = surfaceWidth.coerceAtLeast(0)
        val oh = surfaceHeight.coerceAtLeast(0)
        if (this.active && this.sourceWidth == sw && this.sourceHeight == sh &&
            this.surfaceWidth == ow && this.surfaceHeight == oh) return false
        this.active = true
        this.sourceWidth = sw
        this.sourceHeight = sh
        this.surfaceWidth = ow
        this.surfaceHeight = oh
        return true
    }

    private fun dimension(value: Double): Int = if (value.isFinite() && value > 0.0) value.toInt() else 0
}
