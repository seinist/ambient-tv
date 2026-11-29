package com.ambient.tv.ui.games

/**
 * Render-thread-local WSI bookkeeping. An Android Surface object can survive resize;
 * callers must supply a fresh revision for every real surface lifecycle callback.
 * Probe metadata and attachment ownership have independent lifetimes.
 */
internal class GameVulkanSurfaceWork<C> {
    private data class Formats<C>(val revision: Long, val capabilities: C, val bits: Int)
    private var formats: Formats<C>? = null
    // Last successful probe for the window the native presenter owns. A resize
    // creates a new revision, but probing a window whose Vulkan surface is still
    // connected fails on Android (VK_ERROR_NATIVE_WINDOW_IN_USE_KHR).
    private var attachedFormats: Formats<C>? = null
    private var attachment: Long? = null

    fun cachedFormats(revision: Long, capabilities: C): Int? =
        formats?.takeIf { it.revision == revision && it.capabilities == capabilities }?.bits

    /**
     * Probe result to publish. A failed probe while the native presenter is attached
     * keeps the formats previously measured for the same display capabilities instead
     * of reporting the in-use window as unsupported.
     */
    fun rememberFormats(revision: Long, capabilities: C, bits: Int): Int {
        // An unsuccessful probe may be transient; do not persist a negative result.
        formats = if (bits != 0) Formats(revision, capabilities, bits) else null
        if (bits != 0) {
            attachedFormats = Formats(revision, capabilities, bits)
            return bits
        }
        return attachedFormats?.takeIf { attachment != null && it.capabilities == capabilities }?.bits ?: 0
    }

    fun needsAttachment(revision: Long): Boolean = attachment != revision
    fun attached(revision: Long) { attachment = revision }
    fun detached() { attachment = null; formats = null; attachedFormats = null }
}
