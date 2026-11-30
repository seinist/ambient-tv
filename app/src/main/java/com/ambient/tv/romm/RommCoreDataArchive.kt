package com.ambient.tv.romm

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipFile

internal fun copyRommData(input: InputStream, output: OutputStream?, limit: Long, crc: CRC32? = null,
    check: () -> Unit = ::checkRommDataInterrupted,
): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        check()
        val count = input.read(buffer)
        check()
        if (count < 0) return total
        if (count == 0 || count.toLong() > limit - total) throw IOException("Core data exceeds byte budget")
        output?.write(buffer, 0, count)
        crc?.update(buffer, 0, count)
        total += count
    }
}

/** Full central-directory and payload/CRC validation before any live save is changed. */
internal class StagedRommData(private val directory: Path) : Closeable {
    data class Member(val path: String, val timestamp: Long, val staged: Path)
    val members = linkedMapOf<String, Member>()
    var manifest: ByteArray? = null
        private set

    fun read(bytes: ByteArray, maxArchive: Long, maxExpanded: Long, maxManifest: Long,
        maxEntries: Int, manifestName: String, tracked: (String) -> Boolean,
        check: () -> Unit = ::checkRommDataInterrupted,
    ) {
        check()
        if (bytes.isEmpty() || bytes.size.toLong() > maxArchive) throw IOException("Invalid core data archive size")
        val archive = directory.resolve("archive.zip")
        Files.newOutputStream(archive).use { copyRommData(bytes.inputStream(), it, maxArchive, check = check) }
        var remaining = maxExpanded
        ZipFile(archive.toFile()).use { zip ->
            if (zip.size() > maxEntries) throw IOException("Too many core data entries")
            val entries = zip.entries()
            val names = hashSetOf<String>()
            var index = 0
            while (entries.hasMoreElements()) {
                check()
                val entry = entries.nextElement()
                if (!names.add(entry.name)) throw IOException("Duplicate core data entry")
                if (entry.size < 0L || entry.size > remaining) throw IOException("Core data exceeds byte budget")
                val isManifest = !entry.isDirectory && entry.name == manifestName
                val accepted = !entry.isDirectory && tracked(entry.name)
                val target = if (isManifest || accepted) directory.resolve("entry-${index++}") else null
                val limit = if (isManifest) minOf(remaining, maxManifest) else remaining
                if (entry.size > limit) throw IOException("Core data entry exceeds byte budget")
                val crc = CRC32()
                val size = zip.getInputStream(entry).use { input ->
                    if (target == null) copyRommData(input, null, limit, crc, check)
                    else Files.newOutputStream(target).use { copyRommData(input, it, limit, crc, check) }
                }
                if (size != entry.size || crc.value != entry.crc) throw IOException("Invalid core data entry integrity")
                remaining -= size
                if (isManifest) {
                    manifest = Files.readAllBytes(requireNotNull(target))
                } else if (accepted) {
                    members[entry.name] = Member(entry.name, entry.time, requireNotNull(target))
                }
            }
        }
        // A regular file cannot also be a parent of another accepted file.
        for (name in members.keys) {
            check()
            var parent = name.substringBeforeLast('/', "")
            while (parent.isNotEmpty()) {
                if (parent in members) throw IOException("Conflicting core data archive paths")
                parent = parent.substringBeforeLast('/', "")
            }
        }
        check()
    }

    override fun close() {
        Files.newDirectoryStream(directory).use { children ->
            for (child in children) Files.deleteIfExists(child)
        }
        Files.deleteIfExists(directory)
    }

    companion object {
        fun create(root: Path): StagedRommData = StagedRommData(Files.createTempDirectory(root, ".romm-stage-"))
    }
}
