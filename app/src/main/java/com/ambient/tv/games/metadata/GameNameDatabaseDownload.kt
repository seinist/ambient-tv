package com.ambient.tv.games.metadata

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A partial HTTP response can contain complete DAT records, but is not a complete catalog. */
internal fun validateNameDatabaseResponse(status: Int, hasContentRange: Boolean) {
    if (status != 200 || hasContentRange)
        throw GameMetadataProviderException(GameMetadataFailure.INVALID_RESPONSE)
}

/** Enforce the decoded body length when known; otherwise enforce the absolute byte budget. */
internal fun copyCompleteNameDatabase(
    input: InputStream,
    output: OutputStream,
    declaredLength: Long,
    maxBytes: Long,
): Long {
    require(maxBytes > 0)
    if (declaredLength < -1 || declaredLength == 0L || declaredLength > maxBytes)
        throw GameMetadataProviderException(GameMetadataFailure.INVALID_RESPONSE)
    val limit = if (declaredLength >= 0) declaredLength else maxBytes
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val remaining = limit - total
        val requested = if (remaining >= buffer.size) buffer.size else remaining.toInt() + 1
        val count = input.read(buffer, 0, requested)
        if (count == -1) break
        if (count !in 1..requested || count.toLong() > remaining)
            throw GameMetadataProviderException(GameMetadataFailure.INVALID_RESPONSE)
        output.write(buffer, 0, count)
        total += count
    }
    if (total == 0L || declaredLength >= 0 && total != declaredLength)
        throw GameMetadataProviderException(GameMetadataFailure.INVALID_RESPONSE)
    return total
}

/**
 * The callback receives an already-open stream, never the final filename. On cancellation it
 * cannot recreate the staging file after caller cleanup. Publish only after success and close.
 */
internal suspend fun stageNameDatabase(
    destination: File,
    download: suspend (OutputStream) -> Boolean,
): Boolean {
    val temporary = File.createTempFile(".dat-", ".part", destination.absoluteFile.parentFile)
    try {
        val available = temporary.outputStream().use { download(it) }
        currentCoroutineContext().ensureActive()
        if (!available) {
            destination.delete()
            return false
        }
        Files.move(temporary.toPath(), destination.toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return true
    } finally {
        temporary.delete()
    }
}
