package com.ambient.tv.games

import java.io.File
import java.io.OutputStream

/** Publish a complete copy only after both source and output streams have closed successfully. */
internal suspend fun publishGameCopy(
    target: File, checkActive: () -> Unit,
    write: suspend (OutputStream) -> Long,
): Long {
    checkActive()
    checkArchiveReadInterrupted()
    return try {
        GameRomStageDestination(target, ".rom-copy-").use { stage ->
            val copied = stage.openOutput().use { write(it) }
            stage.seal(copied)
            checkActive()
            checkArchiveReadInterrupted()
            stage.publish()
            copied
        }
    } catch (failure: Exception) {
        rethrowDirectGameCancellation(failure)
        throw failure
    }
}
