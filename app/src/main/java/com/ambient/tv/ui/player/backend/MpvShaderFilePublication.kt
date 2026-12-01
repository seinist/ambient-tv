package com.ambient.tv.ui.player.backend

import java.io.File
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Install only validated content; readers see either a complete old file or the complete new one. */
internal fun installMpvShaderSource(shaderFile: File, source: String, valid: (String) -> Boolean): File {
    check(valid(source)) { "Bundled shader failed validation: ${shaderFile.name}" }
    return installValidatedMpvShaderSource(shaderFile, source)
}

/** The caller already validated these exact immutable source bytes. Always verify disk contents. */
internal fun installValidatedMpvShaderSource(shaderFile: File, source: String): File {
    if (shaderFile.isFile && runCatching { mpvShaderFileMatches(shaderFile, source) }.getOrDefault(false)) return shaderFile
    val directory = requireNotNull(shaderFile.parentFile)
    directory.mkdirs()
    val pendingFile = File.createTempFile("${shaderFile.name}.", ".pending", directory)
    try {
        pendingFile.writeText(source)
        // Same-directory atomic replacement on Android (minSdk 29). Never unlink the live file.
        Files.move(pendingFile.toPath(), shaderFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        pendingFile.delete()
    }
    return shaderFile
}

/** Compare strictly decoded UTF-8 characters without allocating another full shader String on each hit. */
private fun mpvShaderFileMatches(file: File, source: String): Boolean = InputStreamReader(file.inputStream(), Charsets.UTF_8.newDecoder()).use { reader ->
    val buffer = CharArray(4096)
    var offset = 0
    var count = reader.read(buffer)
    while (count >= 0) {
        if (count > source.length - offset) return@use false
        for (i in 0 until count) if (buffer[i] != source[offset + i]) return@use false
        offset += count
        count = reader.read(buffer)
    }
    offset == source.length
}
