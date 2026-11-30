package com.ambient.tv.romm

import com.ambient.tv.games.GameBiosManager
import com.ambient.tv.games.GameFirmwareDigest
import com.ambient.tv.games.sameFirmwareFileSnapshot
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
import java.nio.file.attribute.BasicFileAttributes

/** Keep the last complete firmware visible until the replacement has been verified. */
internal object RommFirmwareInstall {
    private val md5Pattern = Regex("[0-9a-fA-F]{32}")

    suspend fun replace(target: File, expectedSize: Long, expectedMd5: String?,
                        download: suspend (File) -> Unit): String = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (expectedSize !in 0L..GameFirmwareDigest.MAX_BYTES || expectedMd5?.matches(md5Pattern) == false)
            throw IOException("Invalid firmware size or checksum")
        val parent = target.absoluteFile.parentFile ?: throw IOException("Missing firmware directory")
        val targetPath = target.toPath()
        fun validateDestination() {
            if (!Files.isDirectory(parent.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                (Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS)))
                throw IOException("Unsafe firmware destination")
        }
        validateDestination()
        val stage = Files.createTempFile(parent.toPath(), ".romm-firmware-", ".partial").toFile()
        try {
            download(stage)
            context.ensureActive()
            val path = stage.toPath()
            fun snapshot() = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            val before = snapshot()
            val size = before.size()
            if (!before.isRegularFile || size !in 1L..GameFirmwareDigest.MAX_BYTES || expectedSize > 0 && size != expectedSize)
                throw IOException("Firmware ${target.name} does not match its expected size")
            val digest = GameBiosManager.md5(stage)
            if (expectedMd5 != null && !digest.equals(expectedMd5, ignoreCase = true))
                throw IOException("Firmware ${target.name} does not match its checksum on the server")
            context.ensureActive()
            if (!sameFirmwareFileSnapshot(before, snapshot())) throw IOException("Firmware changed before publication")
            FileChannel.open(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { it.force(true) }
            if (!sameFirmwareFileSnapshot(before, snapshot())) throw IOException("Firmware changed before publication")
            validateDestination()
            context.ensureActive()
            Files.move(path, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            digest
        } finally {
            Files.deleteIfExists(stage.toPath())
        }
    }
}
