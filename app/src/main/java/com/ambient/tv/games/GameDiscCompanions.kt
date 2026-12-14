package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.ensureActive

internal class GameDiscCompanionTraversal {
    private val paths = GameArchivePathIndex()
    private val active = HashSet<String>()
    private val complete = HashSet<String>()

    /** Returns false for an already completed shared track; cycles and collisions are errors. */
    fun begin(relative: String, depth: Int): Boolean {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        if (depth !in 0..8) throw IOException("Excessively nested disc companion: $relative")
        // Exact completed paths were already validated; avoid rebuilding their prefix graph.
        if (relative in complete) return false
        if (relative in active) throw IOException("Cyclic disc descriptor: $relative")
        if (active.size + complete.size >= MAX_FILES) throw IOException("Too many disc companions")
        if ('\\' in relative || relative.count { it == '/' } >= 32)
            throw IOException("Unsafe or excessively nested disc companion: $relative")
        paths.add(relative)
        active.add(relative)
        return true
    }

    fun finish(relative: String) {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        check(active.remove(relative))
        complete.add(relative)
    }

    companion object {
        const val MAX_FILES = 512
        const val MAX_DESCRIPTOR_BYTES = 256 * 1024
    }
}

internal fun discCompanionPath(descriptor: String, reference: String): String {
    val relative = GameRomPreparer.safeRelativePath(reference)
        ?: throw IOException("Unsafe disc companion path: $reference")
    val parent = descriptor.substringBeforeLast('/', "")
    return if (parent.isEmpty()) relative else "$parent/$relative"
}

/** Read only descriptor files, with the same limits for cached and freshly copied games. */
internal fun discCompanionNames(file: File): List<String> {
    val extension = file.extension.lowercase(Locale.ROOT)
    if (extension !in setOf("cue", "gdi", "m3u")) return emptyList()
    val text = readDiscDescriptorText(file)
    val names = when (extension) {
        "cue" -> parseCueTrackNames(text)
        "gdi" -> parseGdiTrackNames(text)
        else -> GameRomPreparer.m3uFiles(text)
    }
    if (names.isEmpty() || names.size > GameDiscCompanionTraversal.MAX_FILES)
        throw IOException("Invalid disc companion count: ${file.name}")
    return names
}

/** Return the actual reachable graph, retaining the caller's cache-directory spelling. */
internal fun collectDiscCompanionFiles(main: File, rootReferences: ((File) -> List<String>)? = null): List<File>? = try {
    val parent = main.absoluteFile.parentFile ?: throw IOException("Missing disc directory")
    val root = parent.canonicalFile
    val traversal = GameDiscCompanionTraversal()
    val files = ArrayList<File>()
    fun walk(relative: String, depth: Int) {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        if (!traversal.begin(relative, depth)) return
        val file = File(root, relative)
        if (file.canonicalFile != file || !file.isFile || file.length() <= 0L)
            throw IOException("Missing or unsafe disc companion: $relative")
        files.add(File(parent, relative))
        val references = if (depth == 0 && rootReferences != null) rootReferences(file) else discCompanionNames(file)
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        if (references.size > GameDiscCompanionTraversal.MAX_FILES)
            throw IOException("Too many disc companion references: $relative")
        for (reference in references) walk(discCompanionPath(relative, reference), depth + 1)
        traversal.finish(relative)
    }
    walk(main.name, 0)
    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
    files
} catch (error: java.io.InterruptedIOException) {
    throw error
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

internal fun validateDiscCompanions(main: File): Boolean = collectDiscCompanionFiles(main) != null

internal fun discCacheStamp(stamp: String, doom: Boolean): String = "disc-v1:$stamp:${if (doom) "doom" else "disc"}"

internal fun discCacheManifestMatches(marker: File, main: File, stamp: String,
                                     rootReferences: ((File) -> List<String>)? = null): Boolean {
    val root = main.absoluteFile.parentFile ?: return false
    val recorded = readGameCacheManifest(marker, root, stamp, GameDiscCompanionTraversal.MAX_FILES) ?: return false
    val current = collectDiscCompanionFiles(main, rootReferences) ?: return false
    val matches = recorded.size == current.size && recorded.toSet() == current.toSet()
    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
    return matches
}

internal fun writeDiscCacheManifest(marker: File, main: File, stamp: String,
                                    rootReferences: ((File) -> List<String>)? = null) {
    val root = main.absoluteFile.parentFile ?: throw IOException("Missing disc directory")
    val files = collectDiscCompanionFiles(main, rootReferences) ?: throw IOException("Incomplete or unsafe disc game")
    writeGameCacheManifest(marker, root, stamp, files, GameDiscCompanionTraversal.MAX_FILES)
}

/** Reuse only a locally complete graph whose remote identities still match the recorded
 * source fingerprint. Legacy markers are deliberately treated as cache misses. */
internal suspend fun remoteDiscCacheMatches(
    marker: File, main: File, rootStamp: String,
    rootReferences: ((File) -> List<String>)? = null,
    stat: suspend (String) -> com.ambient.tv.data.files.FileEntry,
): Boolean {
    val context = kotlinx.coroutines.currentCoroutineContext()
    context.ensureActive()
    val prefix = discSourceStampPrefix(rootStamp)
    val root = main.absoluteFile.parentFile ?: return false
    val record = readGameCacheManifestRecord(marker, root, GameDiscCompanionTraversal.MAX_FILES) { stamp ->
        stamp.startsWith(prefix) && stamp.length == prefix.length + 64 &&
            stamp.substring(prefix.length).all { it in '0'..'9' || it in 'a'..'f' }
    }
    context.ensureActive()
    if (record == null) return false
    val current = collectDiscCompanionFiles(main, rootReferences)
    context.ensureActive()
    if (current == null || record.files.size != current.size || record.files.toSet() != current.toSet()) return false
    val entries = ArrayList<Pair<String, com.ambient.tv.data.files.FileEntry>>(current.size)
    for (file in current) {
        context.ensureActive()
        val relative = file.relativeTo(root).invariantSeparatorsPath
        val entry = stat(relative)
        context.ensureActive()
        if (!discSourceCanReuse(entry, file.length())) return false
        entries.add(relative to entry)
    }
    context.ensureActive()
    return record.stamp == discSourceStamp(rootStamp, entries) { context.ensureActive() }
}

/** Publish only the graph whose source metadata was verified after staging, never a
 * different graph reconstructed from a locally changed descriptor. */
internal fun writeRemoteDiscCacheManifest(
    marker: File, main: File, rootStamp: String,
    entries: List<Pair<String, com.ambient.tv.data.files.FileEntry>>,
    rootReferences: ((File) -> List<String>)? = null,
    checkActive: () -> Unit = {},
) {
    checkActive()
    val root = main.absoluteFile.parentFile ?: throw IOException("Missing disc directory")
    val stamp = discSourceStamp(rootStamp, entries, checkActive)
    val byPath = entries.toMap()
    val files = collectDiscCompanionFiles(main, rootReferences)
        ?: throw IOException("Incomplete or unsafe disc game")
    checkActive()
    if (files.size != byPath.size) throw IOException("Disc source graph changed before publication")
    for (file in files) {
        checkActive()
        val relative = file.relativeTo(root).invariantSeparatorsPath
        val expected = byPath[relative] ?: throw IOException("Disc source graph changed before publication")
        requireDiscSourceSnapshot(expected, expected, file.length())
    }
    checkActive()
    writeGameCacheManifest(marker, root, stamp, files, GameDiscCompanionTraversal.MAX_FILES)
}
