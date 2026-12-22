package com.ambient.tv.games.metadata

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl

private const val MIB = 1024L * 1024L
internal const val LIBRETRO_PACK_PROVIDER = "libretro_artwork_pack"
internal const val LIBRETRO_MAX_PACK_BYTES = 2L * 1024L * MIB
internal fun libretroPackBudget(usable: Long): Long =
    minOf(LIBRETRO_MAX_PACK_BYTES, ((usable - 512L * MIB).coerceAtLeast(0L)) / 2)

internal fun libretroPackUrl(repository: String): HttpUrl? =
    repository.takeIf { it in GameMetadataPlatforms.libretroThumbnailRepositories.values }?.let {
        HttpUrl.Builder().scheme("https").host("codeload.github.com")
            .addPathSegments("libretro-thumbnails").addPathSegment(it)
            .addPathSegments("zip/refs/heads/master").build()
    }

internal fun allowedLibretroPackUrl(url: HttpUrl): Boolean =
    url.scheme == "https" && url.username.isEmpty() && url.password.isEmpty() &&
        url.port == 443 && url.query == null && url.fragment == null &&
        url.pathSegments.getOrNull(1)?.let(::libretroPackUrl) == url

/**
 * Never extract an archive into a directory. Only an exact, allowlisted artwork name
 * can be copied into an app-created staging file; each entry has independent byte/CRC
 * validation and the ordinary image decoder still verifies its dimensions and format.
 */
internal class LibretroArtworkPack private constructor(
    private val repository: String,
    private val file: File,
    private val zip: ZipFile,
    private val entries: Map<String, String>,
) : Closeable {
    val bytes: Long get() = file.length()

    suspend fun copyArtwork(url: HttpUrl, destination: File): Boolean {
        val mirror = libretroArtworkMirrorUrl(url) ?: return false
        val parts = mirror.pathSegments
        if (parts[1] != repository) return false
        val job = currentCoroutineContext()
        val entry = try { resolve(parts[3] + "/" + parts[4]) } catch (_: IOException) { null } ?: return false
        return try {
            val crc = CRC32()
            var total = 0L
            zip.getInputStream(entry).use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        job.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > GameMetadataProviders.MAX_IMAGE_BYTES) throw IOException("Artwork entry exceeds limit")
                        crc.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (total != entry.size || total == 0L || crc.value != entry.crc) throw IOException("Invalid artwork ZIP entry")
            true
        } catch (_: IOException) {
            destination.delete()
            false
        }
    }

    /** An alias is a Git symlink: its entry holds the target name instead of an image. */
    private fun resolve(path: String): ZipEntry? {
        var current = path
        for (hop in 0..MAX_ARTWORK_LINKS) {
            val entry = entries[current]?.let(zip::getEntry) ?: return null
            if (entry.size > MAX_ARTWORK_LINK_BYTES) return entry
            val text = zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8)
            current = libretroArtworkLinkPath(current, text) ?: return entry
        }
        return null
    }

    override fun close() {
        try { zip.close() } finally { file.delete() }
    }

    companion object {
        /** Reject duplicate target names, unbounded central directories and invalid entries. */
        fun open(repository: String, file: File): LibretroArtworkPack {
            require(repository in GameMetadataPlatforms.libretroThumbnailRepositories.values)
            if (file.length() !in 1..LIBRETRO_MAX_PACK_BYTES) throw IOException("Invalid artwork ZIP size")
            val zip = ZipFile(file)
            try {
                if (zip.size() !in 1..100_000) throw IOException("Invalid artwork ZIP entry count")
                val entries = HashMap<String, String>()
                val prefix = "$repository-master/"
                val iterator = zip.entries()
                while (iterator.hasMoreElements()) {
                    val entry = iterator.nextElement()
                    if (entry.isDirectory || !entry.name.startsWith(prefix)) continue
                    val path = entry.name.removePrefix(prefix)
                    if (!validLibretroArtworkIndexPath(path)) continue
                    if (entry.size !in 1..GameMetadataProviders.MAX_IMAGE_BYTES ||
                        entry.crc < 0L || entry.compressedSize !in 1..GameMetadataProviders.MAX_IMAGE_BYTES) continue
                    if (entries.put(path, entry.name) != null) throw IOException("Duplicate artwork ZIP entry")
                }
                if (entries.isEmpty()) throw IOException("No supported artwork in ZIP")
                return LibretroArtworkPack(repository, file, zip, entries)
            } catch (error: Throwable) {
                zip.close()
                throw error
            }
        }
    }
}

/** Batch-local ownership: children inherit the archive; unrelated manual edits do not. */
internal class LibretroArtworkPacks(val packs: List<LibretroArtworkPack>) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LibretroArtworkPacks>
}
