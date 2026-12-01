package com.ambient.tv.ui.player.backend

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Install only validated content; readers see either a complete old file or the complete new one. */
internal fun installMpvShaderSource(shaderFile: File, source: String, valid: (String) -> Boolean): File {
    check(valid(source)) { "Bundled shader failed validation: ${shaderFile.name}" }
    if (shaderFile.isFile && runCatching { shaderFile.readText() == source }.getOrDefault(false)) return shaderFile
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
