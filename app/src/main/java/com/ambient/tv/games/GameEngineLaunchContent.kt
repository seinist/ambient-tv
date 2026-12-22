package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale
import java.util.zip.ZipFile

internal val VALIDATED_ENGINE_CONTENT_SYSTEMS = setOf("doom", "quake", "quake2", "quake3", "doom3")

internal fun requireEngineLaunchContent(systemId: String, selected: File) {
    when (systemId) {
        "doom" -> requireDoomContent(selected)
        "quake" -> requireQuake1Content(selected)
        "quake2" -> requireQuake2Content(selected)
        "quake3" -> requireQuake3Content(selected)
        "doom3" -> requireDoom3Content(selected)
    }
}

/** Quake III's native startup can terminate its hosting process if filesystem
 * startup cannot find default.cfg. Inspect PK3 central directories before launch.
 * Do not enforce retail checksums or require all point-release packs: demos,
 * partial CD installations and compatible mods can use different contents. */
internal fun requireQuake3Content(selected: File) {
    val folder = selected.parentFile ?: throw IOException("Quake III data directory is missing")
    if (folder.name !in setOf("baseq3", "missionpack") || selected.extension != "pk3")
        throw IOException("Quake III requires PK3 files inside baseq3 or missionpack")
    fun check(directory: File, requireDefaults: Boolean) {
        if (!File(directory, "pak0.pk3").isFile) throw IOException("Quake III: ${directory.name}/pak0.pk3 is missing")
        var defaults = File(directory, "default.cfg").let { it.isFile && it.length() > 0 }
        val packages = directory.listFiles { file -> file.isFile && file.extension == "pk3" }
            ?: throw IOException("Cannot read Quake III data directory")
        if (packages.size > 4096) throw IOException("Too many Quake III PK3 files")
        for (pak in packages) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            ZipFile(pak).use { zip ->
                if (zip.size() !in 1..65_536) throw IOException("Invalid Quake III PK3 directory: ${pak.name}")
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && entry.size > 0 &&
                        entry.name.lowercase(Locale.ROOT) == "default.cfg") defaults = true
                }
            }
        }
        if (requireDefaults && !defaults) throw IOException("Quake III: default.cfg is missing from ${directory.name} PK3 files")
    }
    val base = if (folder.name == "baseq3") folder else File(folder.parentFile, "baseq3")
    check(base, true)
    if (folder != base) check(folder, false)
}


/** Boom3 reads ZIP-based PK4 files in base and (optionally) the sibling d3xp.
 * Inspect only the bounded central directory, not gigabytes of texture data. */
internal fun requireDoom3Content(selected: File) {
    val folder = selected.parentFile ?: throw IOException("Doom 3 data directory is missing")
    if (folder.name !in setOf("base", "d3xp") || selected.extension != "pk4" || !selected.isFile)
        throw IOException("Doom 3 requires PK4 files inside base or d3xp")
    val base = if (folder.name == "base") folder else File(folder.parentFile, "base")
    fun check(directory: File, original: Boolean) {
        val primary = File(directory, "pak000.pk4").isFile
        val demo = original && folder == base && File(directory, "demo00.pk4").isFile
        if (!primary && !demo) throw IOException("Doom 3: ${directory.name}/pak000.pk4 is missing (demo: demo00.pk4)")
        var defaults = File(directory, "default.cfg").let { it.isFile && it.length() > 0 }
        var maps = false
        val packages = directory.listFiles { file -> file.isFile && file.extension == "pk4" }
            ?: throw IOException("Cannot read Doom 3 data directory")
        if (packages.size > 4096) throw IOException("Too many Doom 3 PK4 files")
        for (pak in packages) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            ZipFile(pak).use { zip ->
                if (zip.size() !in 1..65_536) throw IOException("Invalid Doom 3 PK4: ${pak.name}")
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                    val entry = entries.nextElement()
                    if (entry.isDirectory || entry.size <= 0) continue
                    val path = entry.name.lowercase(Locale.ROOT)
                    if (path == "default.cfg") defaults = true
                    if (path.startsWith("maps/") && path.endsWith(".map")) maps = true
                }
            }
        }
        if (original && !defaults) throw IOException("Doom 3: default.cfg is missing from base PK4 files")
        if (!maps) {
            // Staging already bounds the directory tree; do not accept an empty maps folder.
            val loose = File(directory, "maps")
            var checked = 0
            maps = loose.isDirectory && loose.walkTopDown().maxDepth(16).any {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                if (++checked > 65_536) throw IOException("Too many loose Doom 3 map files")
                it.isFile && it.extension.equals("map", true) && it.length() > 0
            }
        }
        if (!maps) throw IOException("Doom 3: maps are missing from ${directory.name} PK4 files")
    }
    check(base, true)
    if (folder != base) check(folder, false)
}
