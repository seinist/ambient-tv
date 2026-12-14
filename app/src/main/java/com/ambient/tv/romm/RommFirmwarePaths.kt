package com.ambient.tv.romm

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Locale

/** Firmware shares a system directory with core data and other platforms. */
internal object RommFirmwarePaths {
    private fun plainName(name: String): Boolean =
        name.isNotEmpty() && name == name.trim() && !name.startsWith('.') &&
            name.length <= 200 && Charsets.UTF_8.newEncoder().canEncode(name) &&
            name.toByteArray(Charsets.UTF_8).size <= 255 &&
            name.none { it.isISOControl() || it in "\\/:*?\"<>|" }

    private fun key(name: String) = name.lowercase(Locale.ROOT)

    fun isRegular(file: File): Boolean = Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)

    /** Validate the entire listing before any download can change the system directory. */
    fun validateTargets(directory: File, names: Collection<String>) {
        requireDirectory(directory)
        val seen = HashSet<String>()
        for (name in names) {
            if (!plainName(name) || !seen.add(key(name)))
                throw IOException("Invalid or ambiguous firmware name: $name")
            val target = File(directory, name)
            if (Files.exists(target.toPath(), NOFOLLOW_LINKS) && !isRegular(target))
                throw IOException("Firmware target is not a regular file: $name")
        }
    }

    private fun requireDirectory(directory: File) {
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS))
            throw IOException("Firmware directory is missing or unsafe")
    }

    /** Manifest names must already be plain names: do not normalize an invalid path into a
     * different file. Never remove core-data directories, symlinks or another platform's file. */
    fun removeStale(directory: File, previous: Map<String, String>, kept: Collection<String>,
                    usedElsewhere: Collection<String>, readDigest: (File) -> String?,
                    checkActive: () -> Unit = {}) {
        checkActive()
        val transaction = RommFirmwareDirectory(directory)
        val protected = (kept + usedElsewhere).filter(::plainName).mapTo(HashSet(), ::key)
        for ((name, record) in previous) {
            checkActive()
            if (!plainName(name) || key(name) in protected) continue
            val target = File(directory, name)
            // A core or another process may have replaced a previously downloaded file.
            // Non-regular paths are intentionally not ours to remove.
            val original = if (isRegular(target)) transaction.snapshot(target) else null
            val matching = if (original != null)
                RommFirmwareRecord.matchingDigest(target, record, 0, null, readDigest) else null
            checkActive()
            transaction.check()
            if (matching != null) {
                transaction.checkFile(target, original)
                Files.deleteIfExists(target.toPath())
            }
        }
        checkActive()
        transaction.check()
    }
}
