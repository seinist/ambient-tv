package com.ambient.tv.ui.games

import com.ambient.tv.util.runBestEffort

/**
 * Render-thread-local WSI bookkeeping. An Android Surface object can survive resize;
 * callers must supply a fresh revision for every real surface lifecycle callback.
 * Probe metadata and attachment ownership have independent lifetimes.
 */
internal class GameVulkanSurfaceWork<C> {
    private data class Formats<C>(val revision: Long, val window: Long, val capabilities: C, val bits: Int)
    private var formats: Formats<C>? = null
    private var attachedFormats: Formats<C>? = null
    private data class Attachment(val revision: Long, val diagnostic: Long, val window: Long)
    private var attachment: Attachment? = null
    private var retiredSourceRevision = 0L
    private var retirementPending = false

    /** GL-thread only. A rejected detach remains a retirement barrier even
     * if the source revision did not change. Never probe or attach a new
     * window while native ownership may still belong to an obsolete one. */
    fun retireForSourceRevision(revision: Long, nativeAttached: Boolean, retire: () -> Boolean): Boolean {
        if (retiredSourceRevision == revision && !retirementPending) return true
        // A new source invalidates measurements even when no native
        // attachment was made (for example a capability-only probe).
        // Revoke proof before invoking any callback, not after it returns.
        detached()
        if (nativeAttached || retirementPending) {
            retirementPending = true
            val retired = runCatching(retire).getOrDefault(false)
            if (!retired) return false
        }
        retirementPending = false
        retiredSourceRevision = revision
        return true
    }

    fun cachedFormats(revision: Long, capabilities: C, window: Long = 0L): Int? =
        formats?.takeIf { !retirementPending && it.revision == revision && it.window == window && it.capabilities == capabilities }?.bits

    fun rememberFormats(revision: Long, capabilities: C, bits: Int, window: Long = 0L): Int {
        if (retirementPending) return 0
        // Never cache a failed probe as a measurement. A resize of the
        // connected window may reuse a measurement, a new window may not.
        formats = if (bits != 0) Formats(revision, window, capabilities, bits) else null
        if (bits != 0) {
            if (attachment?.window == window) attachedFormats = formats
            return bits
        }
        return attachedFormats?.takeIf {
            attachment?.window == window && it.window == window && it.capabilities == capabilities
        }?.bits ?: 0
    }

    fun needsAttachment(revision: Long, diagnostic: Long = 0L, window: Long = 0L): Boolean =
        attachment != Attachment(revision, diagnostic, window)
    fun attached(revision: Long, diagnostic: Long = 0L, window: Long = 0L) {
        if (retirementPending) return
        attachment = Attachment(revision, diagnostic, window)
        // Adopt only a measurement of this window. A failed detach from a
        // destroyed Surface must not seed capabilities for its replacement.
        attachedFormats = formats?.takeIf { it.window == window }
            ?: attachedFormats?.takeIf { it.window == window }
    }
    fun detached() { attachment = null; formats = null; attachedFormats = null }

    /** GL-thread only. Revoking visibility and retiring the actual window
     * are separate operations: even an exception in the first must not skip
     * the second. A rejected generation must discard all cached proof,
     * but callers may clear native ownership only on confirmed retirement.
     */
    fun retireAttachment(disableFullscreen: () -> Unit, detach: () -> Boolean): Boolean {
        retirementPending = true
        detached()
        runBestEffort(disableFullscreen)
        val retired = runCatching(detach).getOrDefault(false)
        retirementPending = !retired
        return retired
    }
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

    /** GL thread: retire or replace native ownership before allowing any
     * reader to reuse the previously acknowledged presenting frame. */
    fun revokeAccepted() {
        decision?.takeIf { it.accepted }?.let { decision = Decision(it.key, false) }
    }

    /** GL thread: a superseded JNI operation can still have changed native WSI.
     * Retire a failed attempt even if another probe is queued, and retire a
     * successful attempt for a no-longer-current window/generation. The queued
     * successor has not run yet. Same-key successful metadata probes can keep
     * the attachment, but only the latest may publish a positive decision.
     */
    fun finishAttempt(key: Key, activeKey: Key?, latest: Boolean, accepted: Boolean): Boolean {
        if (activeKey == key && (latest || !accepted)) record(key, accepted)
        return !accepted || activeKey != key
    }

    /** A JNI gate exception leaves native visibility/ownership uncertain.
     * Revoke the current acknowledgement before attempting retirement, so
     * readers cannot promote or continue to trust the failed operation.
     * Negative tickets may belong to older generations, but they act on
     * the actual current native window and must fail closed as well.
     */
    fun applyFullscreenGate(current: () -> Key?, apply: () -> Unit, retire: () -> Boolean): Boolean {
        if (runCatching(apply).isSuccess) return true
        decision = current()?.let { Decision(it, false) }
        runBestEffort(retire)
        return false
    }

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

/** A failed native gate operation or rejected negative enqueue must not
 * be overtaken by a later enable. Only a successful disable admitted
 * after the latest failure can discharge this obligation. UI and GL
 * threads may observe or update the barrier independently.
 */
internal class GameVulkanGateFailureBarrier {
    data class Admission(val enable: Boolean, val revision: Long)
    private var revision = 0L
    private var pending = false

    @Synchronized fun blocked(): Boolean = pending

    @Synchronized fun admit(enable: Boolean): Admission =
        Admission(enable && !pending, revision)

    @Synchronized fun failed() {
        revision++
        pending = true
    }

    @Synchronized fun completed(admission: Admission) {
        if (!admission.enable && admission.revision == revision) pending = false
    }
}

/** Coalesce identical outstanding status polls for the same generation.
 * Explicit negative requests are FIFO barriers and always reach the GL thread.
 * A later negative request invalidates any queued positive request, even
 * within the same generation. Never cache the native gate's applied value:
 * the backend may independently revoke it after a failed frame.
 */
internal class GameVulkanFullscreenRequests {
    class Ticket internal constructor(val generation: Long, val enable: Boolean)
    private var pending: Ticket? = null

    @Synchronized fun request(generation: Long, enable: Boolean, statusPoll: Boolean = false): Ticket? {
        val old = pending
        if ((enable || statusPoll) && old?.enable == enable && old.generation == generation) return null
        return Ticket(generation, enable).also { pending = it }
    }

    /** A stale positive request is a no-op, not an extra negative barrier. */
    @Synchronized fun begin(ticket: Ticket): Boolean {
        val current = pending === ticket
        if (current) pending = null
        return !ticket.enable || current
    }

    @Synchronized fun enqueueFailed(ticket: Ticket) {
        if (pending === ticket) pending = null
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

    /** A successful timeout observation is evidence even if no status poll saw it.
     * Stale callbacks and callbacks after demotion must not seed a new recovery window.
     */
    fun timeoutExpired(token: Long, fullscreen: Boolean, confirmed: Boolean): Boolean {
        if (token == epoch && fullscreen && confirmed) observeConfirmation(true)
        return shouldDemote(token, fullscreen, confirmed)
    }

    companion object {
        fun matchesMode(fullscreen: Boolean, width: Int, height: Int): Boolean =
            if (fullscreen) width > 16 && height > 16 else width == 16 && height == 16
    }
}
