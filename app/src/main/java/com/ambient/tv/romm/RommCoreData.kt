package com.ambient.tv.romm

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Files cores write into a server's save folder on their own, apart from the in-game save the
 * player hands them: memory cards, a console's NAND, PSP SAVEDATA, backup RAM. They go to RomM as
 * one archive per game, stored with the game's saves; each file in it keeps its date, and on
 * another device a file is replaced only by a newer copy.
 */
internal object RommCoreData {
    /** The archive's name among the game's saves on the server. */
    const val FILE_NAME = "ambient-data.zip"
    private const val MANIFEST = ".ambient-data.json"
    const val MAX_BUNDLE_BYTES = 64L * 1024 * 1024
    private const val MAX_UNPACKED_BYTES = 256L * 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 4L * 1024 * 1024
    const val MAX_FILES = 20_000

    /** Caches, logs and settings belong to the device and are rebuilt by the core. */
    private val SKIPPED_DIRECTORIES = setOf(
        "cache", "caches", "shadercache", "shaders", "logs", "log", "dump", "dumps", "screenshots",
        "screenshot", "load", "textures", "temp", "tmp", "config",
    )
    private val SKIPPED_EXTENSIONS = setOf("log", "tmp", "lock", "partial", "bak")
    /** The player's own in-game saves ([com.ambient.tv.games.GameStorage.sramFile]); they sync on their own. */
    private val PLAYER_SAVE = Regex("[0-9a-f]{40}\\.srm(\\.before-server)?")

    @Serializable
    internal data class Manifest(val version: Int = 1, val files: Map<String, Long> = emptyMap())

    data class Unpacked(
        /** Paths the archive holds. */
        val paths: Set<String>,
        /** This device has a newer copy of at least one of them. */
        val keptNewer: Boolean,
    )

    fun isBundle(name: String): Boolean =
        name.startsWith("ambient-data", ignoreCase = true) && name.endsWith(".zip", ignoreCase = true)

    /** Whether [path] (relative, "/"-separated) is core data that belongs on the server. */
    fun tracked(path: String): Boolean {
        if (path.isEmpty() || path.startsWith("/") || '\\' in path || path.length > 1024) return false
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." || it.startsWith(".") }) return false
        if (segments.any { segment -> segment.any { it.isISOControl() } }) return false
        if (segments.size == 1 && PLAYER_SAVE.matches(segments[0])) return false
        if (segments.dropLast(1).any { it.lowercase(Locale.ROOT) in SKIPPED_DIRECTORIES }) return false
        return segments.last().substringAfterLast('.', "").lowercase(Locale.ROOT) !in SKIPPED_EXTENSIONS
    }

    fun stamp(file: File): String = "${file.length()}:${file.lastModified()}"

    /** Path → stamp of every eligible file; never return a truncated inventory. */
    fun scan(root: File, check: () -> Unit = ::checkRommDataInterrupted): Map<String, String> = scanRommData(root, MAX_FILES, MAX_FILES * 8,
        descend = { it.lowercase(Locale.ROOT) !in SKIPPED_DIRECTORIES }, tracked = ::tracked, check = check)

    /** Paths that are new or different in [now] compared with [before]. */
    fun changed(before: Map<String, String>, now: Map<String, String>): Set<String> =
        now.filter { (path, stamp) -> before[path] != stamp }.keys

    /** Shared inventory policy for mirrors, digest and upload. Unsafe paths fail closed. */
    fun present(root: File, paths: Collection<String>, check: () -> Unit = ::checkRommDataInterrupted): Set<String> {
        check()
        val base = rommDataRoot(root)
        if (paths.size > MAX_FILES) throw IOException("Too many core data files")
        return paths.filterTo(linkedSetOf()) { path ->
            check()
            tracked(path) && rommDataFilePresent(rommDataPath(base, path))
        }
    }

    /** One value for the current copies of [paths]: whether the archive needs another upload. */
    fun digest(root: File, paths: Collection<String>, check: () -> Unit = ::checkRommDataInterrupted): String {
        check()
        val base = rommDataRoot(root)
        val digest = MessageDigest.getInstance("SHA-256")
        present(root, paths, check).sorted().forEach { path ->
            check()
            val info = rommDataAttributes(rommDataPath(base, path))
            digest.update("$path=${info.size()}:${info.lastModifiedTime().toMillis()}\n".toByteArray())
        }
        check()
        return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    /** A zip of [paths] below [root], with their dates; null when it exceeds a bundle budget. */
    fun pack(root: File, paths: Collection<String>, json: Json, check: () -> Unit = ::checkRommDataInterrupted): ByteArray? {
        check()
        val base = rommDataRoot(root)
        val present = present(root, paths, check).sorted()
        if (present.isEmpty()) return null
        val attributes = present.associateWith { check(); rommDataAttributes(rommDataPath(base, it)) }
        val manifest = Manifest(files = attributes.mapValues { it.value.lastModifiedTime().toMillis() })
        val manifestBytes = json.encodeToString(Manifest.serializer(), manifest).toByteArray()
        if (manifestBytes.size.toLong() > MAX_MANIFEST_BYTES) return null
        var budget = MAX_UNPACKED_BYTES - manifestBytes.size
        for (info in attributes.values) {
            if (info.size() > budget) return null
            budget -= info.size()
        }
        val out = BoundedOutput(MAX_BUNDLE_BYTES)
        try {
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry(MANIFEST))
                zip.write(manifestBytes)
                zip.closeEntry()
                present.forEach { path ->
                    check()
                    val file = rommDataPath(base, path)
                    val expected = attributes.getValue(path)
                    zip.putNextEntry(ZipEntry(path).apply { time = expected.lastModifiedTime().toMillis() })
                    val size = Files.newInputStream(file, NOFOLLOW_LINKS).use { copyRommData(it, zip, expected.size(), check = check) }
                    val actual = rommDataAttributes(file)
                    if (size != expected.size() || actual.size() != expected.size() ||
                        actual.lastModifiedTime() != expected.lastModifiedTime() ||
                        (expected.fileKey() != null && actual.fileKey() != expected.fileKey()))
                        throw IOException("Core data changed during upload preparation")
                    zip.closeEntry()
                }
            }
        } catch (_: TooLargeException) {
            return null
        }
        check()
        return out.toByteArray()
    }

    /**
     * Validate the entire archive and all destination paths before publishing individual files.
     * Each replacement is atomic; the bundle is not a multi-file filesystem transaction.
     */
    fun unpack(bytes: ByteArray, root: File, json: Json,
        existingPaths: Set<String> = emptySet(), check: () -> Unit = ::checkRommDataInterrupted,
    ): Unpacked {
        check()
        val base = rommDataRoot(root)
        return StagedRommData.create(base).use { stage ->
            stage.read(bytes, MAX_BUNDLE_BYTES, MAX_UNPACKED_BYTES, MAX_MANIFEST_BYTES,
                MAX_FILES + 1, MANIFEST, ::tracked, check)
            if (stage.members.size > MAX_FILES) throw IOException("Too many core data files")
            val manifest = stage.manifest?.let { encoded ->
                val decoded = try {
                    json.decodeFromString(Manifest.serializer(), encoded.decodeToString(throwOnInvalidSequence = true))
                } catch (error: Exception) {
                    throw IOException("Invalid core data manifest", error)
                }
                if (decoded.version != 1 || decoded.files.keys != stage.members.keys ||
                    decoded.files.values.any { it < 0L }) throw IOException("Invalid core data manifest entries")
                decoded
            }
            val paths = linkedSetOf<String>()
            val timestamps = linkedMapOf<String, Long>()
            // Validate every target before the first move, even for existing/newer files.
            for ((path, member) in stage.members) {
                check()
                val modified = manifest?.files?.getValue(path) ?: member.timestamp.takeIf { it > 0L } ?: continue
                rommDataPath(base, path)
                timestamps[path] = modified
                paths += path
                Files.setLastModifiedTime(member.staged, FileTime.fromMillis(modified))
            }
            // The resulting ownership ledger must remain representable before any file moves.
            if (existingPaths.size > MAX_FILES || (existingPaths + paths).size > MAX_FILES)
                throw IOException("Too many owned core data files")
            present(root, existingPaths - paths, check)
            var keptNewer = false
            for ((path, modified) in timestamps) {
                check()
                val target = rommDataPath(base, path)
                if (rommDataFilePresent(target)) {
                    val current = rommDataAttributes(target).lastModifiedTime().toMillis()
                    if (current >= modified) {
                        if (current > modified) keptNewer = true
                        continue
                    }
                }
                Files.createDirectories(target.parent)
                rommDataPath(base, path)
                check()
                Files.move(stage.members.getValue(path).staged, target, ATOMIC_MOVE, REPLACE_EXISTING)
            }
            check()
            Unpacked(paths, keptNewer)
        }
    }

    private class TooLargeException : IOException("Core data exceeds the upload limit")

    private class BoundedOutput(private val limit: Long) : ByteArrayOutputStream() {
        override fun write(b: Int) {
            if (size() + 1L > limit) throw TooLargeException()
            super.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (size().toLong() + len > limit) throw TooLargeException()
            super.write(b, off, len)
        }
    }
}
