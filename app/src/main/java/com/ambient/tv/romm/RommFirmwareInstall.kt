package com.ambient.tv.romm

import com.ambient.tv.games.GameBiosManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** Keep the last complete firmware visible until the replacement has been verified. */
internal object RommFirmwareInstall {
    suspend fun replace(target: File, expectedSize: Long, expectedMd5: String?,
                        download: suspend (File) -> Unit): String = withContext(Dispatchers.IO) {
        val parent = target.absoluteFile.parentFile ?: throw IOException("Missing firmware directory")
        val stage = Files.createTempFile(parent.toPath(), ".romm-firmware-", ".partial").toFile()
        try {
            download(stage)
            currentCoroutineContext().ensureActive()
            if (!Files.isRegularFile(stage.toPath(), LinkOption.NOFOLLOW_LINKS))
                throw IOException("Missing downloaded firmware")
            val size = stage.length()
            if (size <= 0 || expectedSize > 0 && size != expectedSize)
                throw IOException("Firmware ${target.name} does not match its expected size")
            val digest = GameBiosManager.md5(stage)
            if (expectedMd5 != null && !digest.equals(expectedMd5, ignoreCase = true))
                throw IOException("Firmware ${target.name} does not match its checksum on the server")
            FileChannel.open(stage.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
            currentCoroutineContext().ensureActive()
            Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            digest
        } finally {
            Files.deleteIfExists(stage.toPath())
        }
    }
}
