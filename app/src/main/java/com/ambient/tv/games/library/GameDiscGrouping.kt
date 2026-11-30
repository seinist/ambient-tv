package com.ambient.tv.games.library

import com.ambient.tv.games.GameRomPreparer
import com.ambient.tv.games.GameSystems
import java.util.Locale

/**
 * A .m3u is a playable multi-disc game, not one extra game per listed disc.
 * A .cue/.gdi owns its tracks. This only changes presentation in Games; FileSource
 * identifiers and the underlying files remain untouched.
 */
internal object GameDiscGrouping {
    private val types = setOf("m3u", "cue", "gdi")

    // Doom playlists describe mod combinations, not alternative discs. Keep
    // standalone WAD titles visible even when a playlist references them.
    fun groupsDiscTitles(system: com.ambient.tv.games.GameSystem): Boolean =
        system.id != "doom" && GameSystems.acceptsFile(system, "playlist.m3u")

    /** Relative, bounded references; malformed descriptors never hide a real game. */
    fun referenced(descriptor: String, text: String): Set<String> {
        val ext = GameSystems.extension(descriptor)
        if (ext !in types || text.length > 256 * 1024) return emptySet()
        val relatives = when (ext) {
            "m3u" -> GameRomPreparer.m3uFiles(text)
            "cue" -> GameRomPreparer.cueFiles(text)
            else -> GameRomPreparer.gdiFiles(text)
        }
        if (relatives.size !in 1..128) return emptySet()
        val parent = descriptor.substringBeforeLast('/', "")
        val safe = relatives.map { GameRomPreparer.safeRelativePath(it) }
        // Reject the entire descriptor on any unsafe entry. Dropping only that
        // entry could incorrectly hide a playable disc under a broken playlist.
        if (safe.any { it == null }) return emptySet()
        return safe.filterNotNull()
            .map { if (parent.isBlank()) it else "$parent/$it" }
            .toSet()
    }

    private val companionPak = Regex("pak[1-9][0-9]*\\.pak")

    private fun basename(path: String) = path.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)
    private fun parent(path: String) = path.replace('\\', '/').substringBeforeLast('/', "")

    /** Numbered companions need the complete directory snapshot before publication. */
    fun isNumberedEngineCompanion(path: String): Boolean = companionPak.matches(basename(path))

    /** A higher-level playlist or engine primary hides only its own companion entries. */
    fun visiblePaths(paths: Set<String>, references: Map<String, Set<String>>,
                     engineSystems: Map<String, String> = emptyMap(),
                     modPlaylists: Set<String> = emptySet()): Set<String> {
        val hidden = hashSetOf<String>()
        // Suppress only references whose parent descriptor is actually in the scan results.
        // A broken missing playlist never deletes independent games from the library.
        references.forEach { (descriptor, children) ->
            // Explicitly assigned systems also accept raw .bin ROMs. A CUE/GDI owns its
            // matching tracks; those are not separate game tiles beside the descriptor.
            if (descriptor in paths && GameSystems.extension(descriptor) in setOf("cue", "gdi")) {
                hidden += children.filter { it != descriptor }
            }
            // A partial playlist is not playable as a complete multi-disc title.
            // Retain each standalone disc if any referenced disc is missing.
            if (GameSystems.extension(descriptor) == "m3u" && descriptor in paths && descriptor !in modPlaylists &&
                children.isNotEmpty() && children.all { it in paths }) {
                hidden += children.filter { it != descriptor }
            }
        }
        // Each Quake engine folder is one launch entry; separate mission-pack folders
        // remain independent. Missing pak0 or a different system must never hide a file.
        val primaries = engineSystems.asSequence().filter { (path, system) ->
            path in paths && system in setOf("quake", "quake2") && basename(path) == "pak0.pak"
        }.map { (path, system) -> parent(path) to system }.toSet()
        engineSystems.forEach { (path, system) ->
            if (path in paths && isNumberedEngineCompanion(path) && (parent(path) to system) in primaries)
                hidden += path
        }
        return paths - hidden
    }
}
