package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Locale

private val numberedPak = Regex("pak[0-9]\\.pak")

internal fun quakePakFilename(systemId: String, name: String): String {
    if (systemId != "quake" && systemId != "quake2") return name
    val lower = name.lowercase(Locale.ROOT)
    return if (numberedPak.matches(lower) || lower == "maps.lst" || lower.endsWith(".bsp")) lower else name
}

/** Normalize only engine-defined paths, never the source or a shared game installation. */
internal fun quakePakDirectory(systemId: String, name: String, packageRoot: Boolean): String {
    if (systemId != "quake" && systemId != "quake2") return name
    if (packageRoot) engineContentRoot(systemId, name)?.let { return it }
    return if (name.equals("maps", true)) "maps" else name
}

/** VitaQuake II searches only baseq2/pak0.pak … pak9.pak and equivalent expansion paths. */
internal fun normalizeQuakeArchiveLayout(root: File, files: List<File>, selected: File, systemId: String): List<File> {
    if (systemId != "quake" && systemId != "quake2") return files
    if (GameSystems.extension(selected.name) != "pak") return files
    val folder = selected.parentFile ?: throw IOException("Missing Quake data directory")
    val base = if (systemId == "quake2") "baseq2" else "id1"
    val dataRoot = if (folder == root) base else engineContentRoot(systemId, folder.name) ?: base
    val container = if (folder == root) root else folder.parentFile ?: throw IOException("Missing Quake game directory")
    val directoryTargets = if (folder == root) mapOf(folder to File(root, dataRoot)) else buildMap {
        put(folder, File(container, dataRoot))
        // The expansion's base game must remain alongside the selected expansion.
        if (dataRoot != base) {
            container.listFiles()?.filter { it.isDirectory && it.name.equals(base, true) }?.forEach { put(it, File(container, base)) }
        }
    }
    for ((source, target) in directoryTargets) {
        if (source != target && target.exists()) throw IOException("Conflicting Quake data directory: ${target.name}")
    }
    val targets = files.map { file ->
        val mapping = directoryTargets.entries.firstOrNull { file.toPath().startsWith(it.key.toPath()) }
        if (mapping == null) file else {
            val parts = file.relativeTo(mapping.key).invariantSeparatorsPath.split('/')
            val normalized = parts.mapIndexed { i, part ->
                if (i == parts.lastIndex) quakePakFilename(systemId, part)
                else quakePakDirectory(systemId, part, false)
            }.joinToString("/")
            File(mapping.value, normalized)
        }
    }
    validateArchivePaths(targets) { it.relativeTo(root).invariantSeparatorsPath }
    // Paths are private, extracted files with a previously validated path graph.
    // Move only (no second multi-GB copy), before publishing the extraction manifest.
    val outputPaths = GameArchivePaths(root)
    for ((source, target) in files.zip(targets)) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (source == target) continue
        val safeTarget = outputPaths.file(target.relativeTo(root).invariantSeparatorsPath)
        Files.move(source.toPath(), safeTarget.toPath())
    }
    return targets
}

/** Inspect just the PACK directory, not the potentially huge data payload. */
private data class Quake2PackIndex(val maps: Set<String>, val hasMapList: Boolean, val hasValidMap: Boolean)
private val safeMapName = Regex("[a-z0-9_+-]{1,55}")
private fun quake2PackIndex(file: File): Quake2PackIndex = RandomAccessFile(file, "r").use { pak ->
    fun bad(): Nothing = throw IOException("Invalid Quake II PAK: ${file.name} (damaged or wrong format)")
    fun intLE(): Long = Integer.reverseBytes(pak.readInt()).toLong()
    val length = pak.length()
    if (length < 12 || pak.readInt() != 0x5041434b) bad() // PACK
    val offset = intLE()
    val size = intLE()
    // Match the pinned engine's 4096-entry limit; reject wrapped signed offsets.
    if (offset < 12 || size !in 64..(4096L * 64) || size % 64 != 0L || offset > length - size) bad()
    pak.seek(offset)
    val name = ByteArray(56)
    val maps = linkedSetOf<String>()
    var hasMapList = false
    var hasValidMap = false
    repeat((size / 64).toInt()) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        pak.readFully(name)
        val end = name.indexOf(0).let { if (it < 0) name.size else it }
        val path = String(name, 0, end, Charsets.US_ASCII).lowercase(Locale.ROOT)
        val pos = intLE()
        val bytes = intLE()
        if (pos < 0 || bytes < 0 || pos > length - bytes) bad()
        if (path == "maps.lst" && bytes > 0) hasMapList = true
        val map = path.removePrefix("maps/").removeSuffix(".bsp")
        if (path.startsWith("maps/") && path.endsWith(".bsp") && bytes >= 8) {
            val next = pak.filePointer
            pak.seek(pos)
            if (pak.readInt() == 0x49425350 && intLE() == 38L) { // IBSP v38
                hasValidMap = true
                if (safeMapName.matches(map)) maps += map
            }
            pak.seek(next)
        }
    }
    Quake2PackIndex(maps, hasMapList, hasValidMap)
}

/** Fail before native initialization, including installed demo, local, NAS and archived games. */
internal fun requireQuake2Content(selected: File) {
    val folder = selected.parentFile ?: throw IOException("Quake II data directory is missing")
    val name = folder.name
    if (name !in setOf("baseq2", "rogue", "xatrix", "zaero") || !numberedPak.matches(selected.name))
        throw IOException("Quake II requires pak0.pak–pak9.pak inside baseq2 or its expansion directory")
    fun check(directory: File) {
        if (!File(directory, "pak0.pak").isFile) throw IOException("Quake II: ${directory.name}/pak0.pak is missing")
        val maps = linkedSetOf<String>()
        val mapList = File(directory, "maps.lst")
        var hasMapList = mapList.isFile
        var hasValidMap = false
        for (i in 0..9) {
            val pak = File(directory, "pak$i.pak")
            if (pak.isFile) {
                val index = quake2PackIndex(pak)
                maps += index.maps
                hasMapList = hasMapList || index.hasMapList
                hasValidMap = hasValidMap || index.hasValidMap
            }
        }
        File(directory, "maps").listFiles()?.forEach {
            val name = it.name.removeSuffix(".bsp")
            if (it.isFile && it.length() >= 8 && it.name.endsWith(".bsp") &&
                RandomAccessFile(it, "r").use { map ->
                    map.readInt() == 0x49425350 && Integer.reverseBytes(map.readInt()) == 38
                }) {
                hasValidMap = true
                if (safeMapName.matches(name)) maps += name
            }
        }
        if (!hasValidMap) throw IOException("Quake II: no maps/*.bsp found in ${directory.name} PAK files or maps directory")
        // Some demo/mod bundles omit the menu's map list. Only create a fallback
        // in the private working tree, from actual verified map names; never
        // change a vendor-provided list or source PAK.
        if (!hasMapList && maps.isNotEmpty()) {
            val list = maps.sorted().take(2048).joinToString("\r\n", postfix = "\r\n") { "$it \"$it\"" }
            val temporary = Files.createTempFile(directory.toPath(), ".maps-", ".partial")
            try {
                Files.write(temporary, list.toByteArray(Charsets.US_ASCII))
                Files.move(temporary, mapList.toPath())
            } finally { Files.deleteIfExists(temporary) }
        }
    }
    if (name != "baseq2") check(File(folder.parentFile, "baseq2"))
    check(folder)
}
