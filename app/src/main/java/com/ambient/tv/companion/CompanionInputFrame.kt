package com.ambient.tv.companion

/** Main-thread snapshot owner. All sender paths consume relative travel on enqueue, not on ACK. */
internal class CompanionInputFrame {
    var value = CompanionGamepadState()

    fun send(offer: (CompanionGamepadState) -> Boolean, sample: CompanionGamepadState = value): Boolean {
        if (!offer(sample)) return false
        // The sender is synchronous on the main thread. Clear only the pointer sample
        // that was accepted; never replay it in a subsequent button edge or heartbeat.
        val pointer = sample.pointer
        if (hasMouseDelta(pointer) && value.pointer == pointer) {
            value = value.copy(pointer = pointer!!.copy(dx = 0f, dy = 0f))
        }
        return true
    }

    /** Keep absolute samples replaceable, but preserve bounded relative segments before edges. */
    fun pointer(next: CompanionPointerState?, offer: (CompanionGamepadState) -> Boolean) {
        val previous = value.pointer
        val edge = companionPointerEdge(previous, next)
        if (!edge && hasMouseDelta(next)) {
            val movement = requireNotNull(next)
            val x = (previous?.dx ?: 0f) + movement.dx
            val y = (previous?.dy ?: 0f) + movement.dy
            if (x in -1f..1f && y in -1f..1f) {
                value = value.copy(pointer = movement.copy(dx = x, dy = y))
                return
            }
            // A normalized packet cannot encode the sum. Flush the old segment
            // rather than clipping valid motion while the connection accepts input.
        }
        if (hasMouseDelta(previous)) {
            // Rejection means no delivery guarantee (closed/overflowed transport or
            // obsolete context). Do not carry rejected old motion across a new edge.
            send(offer)
        }
        if (next != value.pointer) {
            value = value.copy(pointer = next)
            if (edge) send(offer)
        }
    }
}

/** Equal relative samples describe distinct motion, unlike equal absolute snapshots. */
internal fun companionNeedsInputSample(
    sample: CompanionGamepadState, last: CompanionGamepadState?, heartbeat: Boolean,
): Boolean = heartbeat || sample != last || hasMouseDelta(sample.pointer)

private fun hasMouseDelta(pointer: CompanionPointerState?): Boolean =
    pointer?.kind == "mouse" && (pointer.dx != 0f || pointer.dy != 0f)

/** True for transitions that must bypass movement sampling and survive queue pressure. */
internal fun companionPointerEdge(old: CompanionPointerState?, next: CompanionPointerState?): Boolean =
    old?.kind != next?.kind || old?.buttons != next?.buttons ||
        old?.offscreen != next?.offscreen ||
        old?.contacts?.filter { it.pressed }?.map { it.index } !=
        next?.contacts?.filter { it.pressed }?.map { it.index }

/** Bind UI callbacks to the game, interaction revision and port that actually produced them. */
internal data class CompanionGamepadTicket(
    val sessionId: String,
    val revision: Long,
    val interaction: String?,
    val ready: Boolean,
    val port: Int,
) {
    constructor(info: CompanionGamepadInfo, port: Int) :
        this(info.sessionId, info.contextRevision, info.interaction, info.ready, port)

    fun matches(info: CompanionGamepadInfo, currentPort: Int): Boolean =
        port == currentPort && sessionId == info.sessionId && revision == info.contextRevision &&
            interaction == info.interaction && ready == info.ready
}
