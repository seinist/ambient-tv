package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale
import java.util.zip.ZipFile

internal val VALIDATED_ENGINE_CONTENT_SYSTEMS = setOf("doom", "quake", "quake2", "quake3")

internal fun requireEngineLaunchContent(systemId: String, selected: File) {
    when (systemId) {
        "doom" -> requireDoomContent(selected)
        "quake" -> requireQuake1Content(selected)
        "quake2" -> requireQuake2Content(selected)
        "quake3" -> requireQuake3Content(selected)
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
