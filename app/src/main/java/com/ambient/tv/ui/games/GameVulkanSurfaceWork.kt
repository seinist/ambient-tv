package com.ambient.tv.ui.games

/**
 * Render-thread-local WSI bookkeeping. An Android Surface object can survive resize;
 * callers must supply a fresh revision for every real surface lifecycle callback.
 * Probe metadata and attachment ownership have independent lifetimes.
 */
internal class GameVulkanSurfaceWork<C> {
    private data class Formats<C>(val revision: Long, val capabilities: C, val bits: Int)
    private var formats: Formats<C>? = null
    private var attachedFormats: Formats<C>? = null
    private data class Attachment(val revision: Long, val diagnostic: Long)
    private var attachment: Attachment? = null

    fun cachedFormats(revision: Long, capabilities: C): Int? =
        formats?.takeIf { it.revision == revision && it.capabilities == capabilities }?.bits

    fun rememberFormats(revision: Long, capabilities: C, bits: Int): Int {
        // Never cache a failed probe as a measurement.
        formats = if (bits != 0) Formats(revision, capabilities, bits) else null
        if (bits != 0) {
            attachedFormats = formats
            return bits
        }
        // Android can reject a second surface for a still-connected window.
        return attachedFormats?.takeIf { attachment != null && it.capabilities == capabilities }?.bits ?: 0
    }

    fun needsAttachment(revision: Long, diagnostic: Long = 0L): Boolean =
        attachment != Attachment(revision, diagnostic)
    fun attached(revision: Long, diagnostic: Long = 0L) {
        attachment = Attachment(revision, diagnostic)
    }
    fun detached() { attachment = null; formats = null; attachedFormats = null }
}

/** Only a successful native operation for the exact UI generation can authorize WSI.
 * The immutable acknowledgement is published from the GL thread; status readers
 * must revalidate both the key and acknowledgement after reading native bits.
 */
internal class GameVulkanPresentationEvidence {
    data class Key(val generation: Long, val surface: Long, val preset: Long)
    private data class Decision(val key: Key, val accepted: Boolean)
    @Volatile private var decision: Decision? = null

    fun record(key: Key, accepted: Boolean) { decision = Decision(key, accepted) }

    fun isAccepted(key: Key?): Boolean = key != null &&
        decision?.let { it.key == key && it.accepted } == true

    fun read(current: () -> Key?, nativeBits: () -> Int): GameVulkanSdrStatus {
        val key = current() ?: return GameVulkanSdrStatus()
        val proof = decision
        if (proof == null || proof.key != key) return GameVulkanSdrStatus(1)
        val bits = if (proof.accepted) runCatching(nativeBits).getOrDefault(9) else 9
        val after = current()
        return when {
            after == null -> GameVulkanSdrStatus()
            after != key || decision !== proof -> GameVulkanSdrStatus(1)
            else -> GameVulkanSdrStatus(bits)
        }
    }
}

/** UI-thread-only timeout token. Every Surface callback invalidates its predecessor. */
internal class GameVulkanSurfaceWatchdog {
    private var epoch = 0L
    private var wasConfirmed = false

    /** True only on the confirmed-to-unconfirmed edge, never on repeated misses. */
    fun observeConfirmation(confirmed: Boolean): Boolean {
        val lost = wasConfirmed && !confirmed
        wasConfirmed = confirmed
        return lost
    }

    fun advance(): Long {
        wasConfirmed = false
        return ++epoch
    }

    fun shouldDemote(token: Long, fullscreen: Boolean, confirmed: Boolean): Boolean =
        token == epoch && fullscreen && !confirmed

    companion object {
        fun matchesMode(fullscreen: Boolean, width: Int, height: Int): Boolean =
            if (fullscreen) width > 16 && height > 16 else width == 16 && height == 16
    }
}
