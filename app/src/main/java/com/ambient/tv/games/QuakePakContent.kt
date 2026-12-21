package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Locale

private val numberedPak = Regex("pak[0-9]\\.pak")
private val quake1Pak = Regex("pak(?:0|[1-9][0-9]{0,8})\\.pak")

internal fun quakePakFilename(systemId: String, name: String): String {
    val lower = name.lowercase(Locale.ROOT)
    val normalize = when (systemId) {
        "quake" -> quake1Pak.matches(lower) || lower.endsWith(".bsp")
        "quake2" -> numberedPak.matches(lower) || lower == "maps.lst" || lower.endsWith(".bsp")
        "quake3" -> lower.endsWith(".pk3") || lower == "default.cfg"
        "doom3" -> lower.endsWith(".pk4") || lower == "default.cfg"
        else -> false
    }
    return if (normalize) lower else name
}

/** Normalize only engine-defined paths, never the source or a shared game installation. */
internal fun quakePakDirectory(systemId: String, name: String, packageRoot: Boolean): String {
    if (systemId !in setOf("quake", "quake2", "quake3", "doom3")) return name
    if (packageRoot) engineContentRoot(systemId, name)?.let { return it }
    return if (name.equals("maps", true)) "maps" else name
}

/** VitaQuake II searches only baseq2/pak0.pak … pak9.pak and equivalent expansion paths. */
internal fun normalizeQuakeArchiveLayout(root: File, files: List<File>, selected: File, systemId: String): List<File> {
    val base = when (systemId) {
        "quake" -> "id1"
        "quake2" -> "baseq2"
        "quake3" -> "baseq3"
        "doom3" -> "base"
        else -> return files
    }
    val expectedExtension = when (systemId) { "quake3" -> "pk3"; "doom3" -> "pk4"; else -> "pak" }
    if (GameSystems.extension(selected.name) != expectedExtension) return files
    val folder = selected.parentFile ?: throw IOException("Missing Quake data directory")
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
private fun quakePackIndex(file: File, quake2: Boolean = true): Quake2PackIndex = RandomAccessFile(file, "r").use { pak ->
    fun bad(): Nothing = throw IOException("Invalid Quake PAK: ${file.name} (damaged or wrong format)")
    fun intLE(): Long = Integer.reverseBytes(pak.readInt()).toLong()
    val length = pak.length()
    if (length < 12 || pak.readInt() != 0x5041434b) bad() // PACK
    val offset = intLE()
    val size = intLE()
    // Match the respective pinned engine's entry limit; reject wrapped signed offsets.
    val maxEntries = if (quake2) 4096L else 65_536L
    if (offset < 12 || size !in 64..(maxEntries * 64) || size % 64 != 0L || offset > length - size) bad()
    pak.seek(offset)
    val name = ByteArray(56)
    val maps = linkedSetOf<String>()
    var hasMapList = false
    var hasValidMap = false
    repeat((size / 64).toInt()) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        pak.readFully(name)
        // Both engines consume these names as C strings.
        val end = name.indexOf(0)
        if (end <= 0) bad()
        val path = String(name, 0, end, Charsets.US_ASCII).lowercase(Locale.ROOT)
        val pos = intLE()
        val bytes = intLE()
        if (pos < 0 || bytes < 0 || pos > length - bytes) bad()
        if (path == "maps.lst" && bytes > 0) hasMapList = true
        val map = path.removePrefix("maps/").removeSuffix(".bsp")
        if (path.startsWith("maps/") && path.endsWith(".bsp") && bytes >= (if (quake2) 8 else 4)) {
            val next = pak.filePointer
            pak.seek(pos)
            if (if (quake2) pak.readInt() == 0x49425350 && intLE() == 38L
                else quake1MapHeader(pak.readInt())) { // IBSP v38 or Quake BSP/BSP2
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
                val index = quakePackIndex(pak)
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

private fun quake1MapHeader(magic: Int): Boolean =
    magic == 0x1d000000 || magic == 0x32505342 // little-endian v29 or 2PSB (pinned TyrQuake BSP2)

/** TyrQuake reads consecutive PAKs until the first missing number. Validate
 * the base game, all loaded companions and the selected expansion; expansions
 * may legitimately reuse the original game's maps. */
internal fun requireQuake1Content(selected: File) {
    val folder = selected.parentFile ?: throw IOException("Missing Quake data directory")
    if (engineContentRoot("quake", folder.name) != folder.name || !quake1Pak.matches(selected.name))
        throw IOException("Quake requires PAK files inside id1 or its expansion directory")
    fun check(directory: File, requireMaps: Boolean, launch: File? = null) {
        if (!File(directory, "pak0.pak").isFile) throw IOException("Quake: ${directory.name}/pak0.pak is missing")
        var maps = false
        var reachedLaunch = launch == null
        for (i in 0..4095) {
            val file = File(directory, "pak$i.pak")
            if (!file.isFile) break
            if (file == launch) reachedLaunch = true
            maps = quakePackIndex(file, quake2 = false).hasValidMap || maps
        }
        if (!reachedLaunch) throw IOException("Quake: PAK numbering contains a gap before ${launch?.name}")
        if (requireMaps && !maps) maps = File(directory, "maps").listFiles()?.any {
            it.isFile && it.length() >= 4 && it.extension == "bsp" &&
                RandomAccessFile(it, "r").use { input -> quake1MapHeader(input.readInt()) }
        } == true
        if (requireMaps && !maps) throw IOException("Quake: no compatible maps in ${directory.name}")
    }
    if (folder.name != "id1") check(File(folder.parentFile, "id1"), true)
    check(folder, folder.name == "id1", selected)
}
