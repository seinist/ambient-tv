package com.ambient.tv.moonlight

import java.util.concurrent.locks.ReentrantLock

/**
 * The native PCM producer must not wait behind AudioTrack lifecycle operations.
 * A busy owner drops that packet; the caller records the loss and native storage
 * can be reused immediately. Lifecycle operations still serialize with writes.
 * Inline to avoid allocating a callback wrapper for each packet.
 */
internal inline fun ReentrantLock.withMoonlightPcmOwner(onBusy: () -> Unit, write: () -> Unit) {
    if (!tryLock()) {
        onBusy()
        return
    }
    try {
        write()
    } finally {
        unlock()
    }
}
