package com.ambient.tv.ui.player.backend

/** Owner-thread snapshot of the inputs that can invalidate MPV's SVP filter plan. */
internal class MpvSvpRefreshSignature {
    private var valid = false
    private var enabled = false
    private var allowed = false
    private var sourceFps: Double? = null
    private var targetFps: Double? = null
    private var width = 0
    private var height = 0

    fun reset() { valid = false }

    /** Off mode ignores all inputs; incomplete dimensions previously formatted as null. */
    fun update(enabled: Boolean, allowed: Boolean, sourceFps: Double?, targetFps: Double?,
               width: Int, height: Int): Boolean {
        val hasDimensions = width > 0 && height > 0
        val w = if (hasDimensions) width else 0
        val h = if (hasDimensions) height else 0
        // Boxed equality preserves the original string identity of NaN and signed zero.
        if (valid && this.enabled == enabled && (!enabled ||
                (this.allowed == allowed && java.util.Objects.equals(this.sourceFps, sourceFps) &&
                    java.util.Objects.equals(this.targetFps, targetFps) && this.width == w && this.height == h))) {
            return false
        }
        valid = true
        this.enabled = enabled
        this.allowed = allowed
        this.sourceFps = sourceFps
        this.targetFps = targetFps
        this.width = w
        this.height = h
        return true
    }
}
