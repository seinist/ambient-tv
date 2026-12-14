package com.ambient.tv.ui.games

import java.io.IOException

/** An absent file is not a newer version of it. Capture errors are independent of valid bytes. */
internal data class GameCheckpointCapture(
    val sram: ByteArray?,
    val auto: ByteArray?,
    val failure: Throwable?,
)

/** Called on the native render thread. A core without SRAM legitimately returns an empty buffer. */
internal fun captureGameCheckpoint(
    maxSramBytes: Long,
    maxStateBytes: Long,
    captureSram: () -> ByteArray?,
    captureAuto: (() -> ByteArray?)?,
): GameCheckpointCapture {
    require(maxSramBytes > 0 && maxStateBytes > 0)
    var failure: Throwable? = null
    fun attempt(read: () -> ByteArray?, maxBytes: Long, optional: Boolean): ByteArray? {
        return try {
            val bytes = read()
            when {
                bytes == null || bytes.isEmpty() -> {
                    if (!optional) throw IOException("Expected game state capture is empty")
                    null
                }
                bytes.size.toLong() > maxBytes -> throw IOException("Game checkpoint capture exceeds size limit")
                else -> bytes
            }
        } catch (error: Throwable) {
            val previous = failure
            if (previous == null) failure = error
            else if (previous !== error) previous.addSuppressed(error)
            null
        }
    }
    val sram = attempt(captureSram, maxSramBytes, optional = true)
    val auto = captureAuto?.let { attempt(it, maxStateBytes, optional = false) }
    return GameCheckpointCapture(sram, auto, failure)
}
