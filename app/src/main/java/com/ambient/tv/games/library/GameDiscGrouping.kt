package com.ambient.tv.games.library

import com.ambient.tv.games.GameDiscCompanionTraversal
import com.ambient.tv.games.GameRomPreparer
import com.ambient.tv.games.GameSystems
import com.ambient.tv.games.parseGdiTrackNames
import com.ambient.tv.games.parseCueTrackNames
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale

/**
 * A .m3u is a playable multi-disc game, not one extra game per listed disc.
 * A .cue/.gdi owns its tracks. This only changes presentation in Games; FileSource
 * identifiers and the underlying files remain untouched.
 */
internal object GameDiscGrouping {
    private val types = setOf("m3u", "cue", "gdi")

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }

    // Doom playlists describe mod combinations, not alternative discs. Keep
    // standalone WAD titles visible even when a playlist references them.
    fun groupsDiscTitles(system: com.ambient.tv.games.GameSystem): Boolean =
        system.id != "doom" && GameSystems.acceptsFile(system, "playlist.m3u")

    /** Relative, bounded references; malformed descriptors never hide a real game. */
    fun referenced(descriptor: String, text: String): Set<String> {
        checkInterrupted()
        val ext = GameSystems.extension(descriptor)
        if (ext !in types || text.length > 256 * 1024) return emptySet()
        val relatives = try {
            when (ext) {
                "m3u" -> GameRomPreparer.m3uFiles(text)
                "cue" -> parseCueTrackNames(text)
                else -> parseGdiTrackNames(text)
            }
        } catch (error: InterruptedIOException) {
            throw error
        } catch (_: IOException) {
            checkInterrupted()
            return emptySet()
        }
        checkInterrupted()
        if (relatives.size !in 1..128) return emptySet()
        val prefix = descriptor.substring(0, descriptor.lastIndexOf('/') + 1)
        val safe = relatives.map {
            checkInterrupted()
            GameRomPreparer.safeRelativePath(it)
        }
        checkInterrupted()
        // Reject the entire descriptor on any unsafe entry. Dropping only that
        // entry could incorrectly hide a playable disc under a broken playlist.
        if (safe.any { it == null }) return emptySet()
        val result = safe.filterNotNull()
            .map { prefix + it }
            .toSet()
        checkInterrupted()
        return result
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
        checkInterrupted()
        val hidden = hashSetOf<String>()
        // Do not hide children under a cyclic or incomplete descriptor graph. Tracks of
        // CUE/GDI files need not appear in the catalog (unlike direct M3U children).
        // Validate independently of map iteration order; nested descriptors must have
        // been parsed successfully and obey the same traversal bounds as launch.
        references.forEach { (descriptor, children) ->
            checkInterrupted()
            if (descriptor in paths && descriptor !in modPlaylists &&
                validGroup(descriptor, paths, references, modPlaylists)) {
                hidden.addAll(children)
            }
        }
        // Each Quake engine folder is one launch entry; separate mission-pack folders
        // remain independent. Missing pak0 or a different system must never hide a file.
        val primaries = hashSetOf<Pair<String, String>>()
        engineSystems.forEach { (path, system) ->
            checkInterrupted()
            if (path in paths && (system == "quake" || system == "quake2") && basename(path) == "pak0.pak")
                primaries += parent(path) to system
        }
        engineSystems.forEach { (path, system) ->
            checkInterrupted()
            if (path in paths && isNumberedEngineCompanion(path) && (parent(path) to system) in primaries)
                hidden += path
        }
        val visible = LinkedHashSet<String>()
        for (path in paths) {
            checkInterrupted()
            if (path !in hidden) visible += path
        }
        checkInterrupted()
        return visible
    }

    private fun validGroup(root: String, paths: Set<String>, references: Map<String, Set<String>>,
                           modPlaylists: Set<String>): Boolean {
        if (GameSystems.extension(root) !in types) return false
        val traversal = GameDiscCompanionTraversal()
        val prefix = root.substring(0, root.lastIndexOf('/') + 1)
        fun walk(path: String, depth: Int): Boolean {
            if (!path.startsWith(prefix) || path in modPlaylists) return false
            val relative = path.substring(prefix.length)
            if (!traversal.begin(relative, depth)) return true
            val ext = GameSystems.extension(path)
            if (ext in types) {
                val children = references[path] ?: return false
                if (path !in paths || children.isEmpty() || children.size > 128) return false
                for (child in children) {
                    if (ext == "m3u" && child !in paths) return false
                    if (!walk(child, depth + 1)) return false
                }
            }
            traversal.finish(relative)
            return true
        }
        return try {
            walk(root, 0)
        } catch (error: InterruptedIOException) {
            throw error
        } catch (_: IOException) {
            checkInterrupted()
            false
        }
    }
}
