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

    // Quake and Quake II PAKs, Quake III PK3s.
    private val companionPak = Regex("pak[1-9][0-9]*\\.(pak|pk3)")
    // The data files beside a Wolfenstein 3D engine game's map file (GAMEMAPS.*).
    private val doom3Companion = Regex("(pak(?!000)[0-9]{3}|demo(?!00)[0-9]{2})\\.pk4")
    private val wolfCompanion = Regex("(audiohed|audiot|vgadict|vgahead|vgagraph|vswap|maphead|config|savegam[0-9]*)" +
        "\\.(wl1|wl6|sod|sdm|n3d)")

    private fun basename(path: String) = path.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)
    private fun parent(path: String) = path.replace('\\', '/').substringBeforeLast('/', "")

    /** Numbered companions need the complete directory snapshot before publication. */
    fun isNumberedEngineCompanion(path: String): Boolean =
        basename(path).let { companionPak.matches(it) || doom3Companion.matches(it) || wolfCompanion.matches(it) }

    /** The launch entry of an engine game folder: Quake's pak0.pak, Wolfenstein's map file. */
    private fun isEnginePrimary(path: String, system: String): Boolean = when (system) {
        "quake", "quake2" -> basename(path) == "pak0.pak"
        "quake3" -> basename(path) == "pak0.pk3"
        "doom3" -> basename(path) in setOf("pak000.pk4", "demo00.pk4")
        "wolf3d" -> basename(path).startsWith("gamemaps.")
        else -> false
    }

    /** The engines that load every pack of their data folder. */
    private fun isFolderEnginePack(path: String, system: String): Boolean = when (system) {
        "quake", "quake2" -> GameSystems.extension(path) == "pak"
        "quake3" -> GameSystems.extension(path) == "pk3"
        "doom3" -> GameSystems.extension(path) == "pk4"
        else -> false
    }

    private fun packRank(path: String, system: String): Int = when {
        isEnginePrimary(path, system) -> 0
        isNumberedEngineCompanion(path) -> 1
        else -> 2
    }

    private fun packNumber(path: String): Long =
        basename(path).filter(Char::isDigit).take(9).toLongOrNull() ?: Long.MAX_VALUE

    /** Systems whose companion files fold into one launch entry per folder. */
    val groupedEngineSystems = setOf("quake", "quake2", "quake3", "doom3", "wolf3d")

    /** A higher-level playlist or engine primary hides only its own companion entries. */
    fun visiblePaths(paths: Set<String>, references: Map<String, Set<String>>,
                     engineSystems: Map<String, String> = emptyMap(),
                     modPlaylists: Set<String> = emptySet(),
                     systems: Map<String, String> = emptyMap(),
                     protectedPaths: Set<String> = emptySet(),
                     checkActive: () -> Unit = {}): Set<String> {
        fun checkpoint() {
            checkActive()
            checkInterrupted()
        }
        checkpoint()
        val hidden = hashSetOf<String>()
        // Do not hide children under a cyclic or incomplete descriptor graph. Tracks of
        // CUE/GDI files need not appear in the catalog (unlike direct M3U children).
        // Validate independently of map iteration order; nested descriptors must have
        // been parsed successfully and obey the same traversal bounds as launch.
        references.forEach { (descriptor, children) ->
            checkpoint()
            if (descriptor in paths && descriptor !in modPlaylists &&
                validGroup(descriptor, paths, references, modPlaylists, systems, protectedPaths, ::checkpoint)) {
                hidden.addAll(children)
            }
        }
        // Each Quake data folder is one launch entry, whatever packs it holds: pak0 (pak000.pk4),
        // else its lowest-numbered pack. Mission-pack folders stay separate, and a pack of a
        // different system in the same folder keeps its own entry.
        val packs = HashMap<Pair<String, String>, MutableList<String>>()
        engineSystems.forEach { (path, system) ->
            checkpoint()
            if (path in paths && isFolderEnginePack(path, system))
                packs.getOrPut(parent(path) to system) { mutableListOf() } += path
        }
        packs.forEach { (key, group) ->
            checkpoint()
            val entry = group.minWithOrNull(compareBy<String>({ packRank(it, key.second) }, { packNumber(it) }, ::basename))
            group.filterTo(hidden) { it != entry }
        }
        // Wolfenstein: the map file is the entry and only its numbered data files fold into it.
        val primaries = hashSetOf<Pair<String, String>>()
        engineSystems.forEach { (path, system) ->
            checkpoint()
            if (system == "wolf3d" && path in paths && isEnginePrimary(path, system))
                primaries += parent(path) to system
        }
        engineSystems.forEach { (path, system) ->
            checkpoint()
            if (system == "wolf3d" && path in paths && isNumberedEngineCompanion(path) && (parent(path) to system) in primaries)
                hidden += path
        }
        val visible = LinkedHashSet<String>()
        for (path in paths) {
            checkpoint()
            if (path !in hidden || path in protectedPaths) visible += path
        }
        checkpoint()
        return visible
    }

    private fun validGroup(root: String, paths: Set<String>, references: Map<String, Set<String>>,
                           modPlaylists: Set<String>, systems: Map<String, String>,
                           protectedPaths: Set<String>, checkpoint: () -> Unit): Boolean {
        if (GameSystems.extension(root) !in types) return false
        val traversal = GameDiscCompanionTraversal()
        val prefix = root.substring(0, root.lastIndexOf('/') + 1)
        val rootSystem = systems[root]
        fun walk(path: String, depth: Int): Boolean {
            checkpoint()
            if (!path.startsWith(prefix) || path in modPlaylists) return false
            val ext = GameSystems.extension(path)
            // A nested descriptor must launch with the same core family. Raw CUE/GDI
            // tracks can be auto-detected as cartridges; only explicit mappings are
            // authoritative for those files.
            val system = systems[path]
            if (rootSystem != null && system != null && system != rootSystem &&
                (ext in types || path in protectedPaths)) return false
            val relative = path.substring(prefix.length)
            if (!traversal.begin(relative, depth)) return true
            if (ext in types) {
                val children = references[path] ?: return false
                if (path !in paths || children.isEmpty() || children.size > 128) return false
                for (child in children) {
                    checkpoint()
                    if (ext == "m3u") {
                        if (child !in paths) return false
                        val childSystem = systems[child]
                        if (rootSystem != null && childSystem != null && childSystem != rootSystem) return false
                    }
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
            checkpoint()
            false
        }
    }
}

/** A scanner may encounter the same item through overlapping backend listings.
 * Equal observations coalesce; contradictory identities must not publish a
 * truncated or arbitrarily chosen catalog snapshot. */
internal class GameScanIdentity<T : Any>(
    private val id: (T) -> String,
    private val path: (T) -> String,
) {
    private val byId = LinkedHashMap<String, T>()
    private val byPath = HashMap<String, String>()

    /** True only for a newly discovered observation. */
    fun add(value: T): Boolean {
        val key = id(value)
        val location = path(value)
        val previous = byId[key]
        val previousId = byPath[location]
        if ((previous != null && previous != value) || (previousId != null && previousId != key))
            throw IOException("Conflicting game scan identity: $location")
        if (previous != null) return false
        byId[key] = value
        byPath[location] = key
        return true
    }

    fun values(): ArrayList<T> = ArrayList(byId.values)
}

/** Empty references also constitute an observation (a malformed descriptor). */
internal fun recordGameScanDescriptor(
    target: MutableMap<String, Set<String>>,
    path: String,
    references: Set<String>,
) {
    val previous = target[path]
    if (previous != null && previous != references)
        throw IOException("Conflicting disc descriptor observations: $path")
    if (previous == null) target[path] = references
}

/** Revalidate only when the portable preference revision changes. Metadata-only
 * edits can advance the revision without changing the scan's system mappings. */
internal class GameScanSystemSnapshot(initialRevision: String, initialSystems: Map<String, String>) {
    private val systems = initialSystems.toMap()
    private var validatedRevision = initialRevision

    fun matches(revision: String, currentSystems: () -> Map<String, String>): Boolean {
        if (revision == validatedRevision) return true
        if (systems != currentSystems()) return false
        validatedRevision = revision
        return true
    }
}
