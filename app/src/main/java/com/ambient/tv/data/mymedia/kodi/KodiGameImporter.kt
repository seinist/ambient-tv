package com.ambient.tv.data.mymedia.kodi

import android.content.Context
import android.graphics.BitmapFactory
import com.ambient.tv.R
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileKeys
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.mymedia.scan.MyMediaScanner
import com.ambient.tv.games.GameDataImporter
import com.ambient.tv.games.GameRomPreparer
import com.ambient.tv.games.GameStateKind
import com.ambient.tv.games.GameStateStore
import com.ambient.tv.games.GameStorage
import com.ambient.tv.games.GameSystems
import com.ambient.tv.games.PreparedGame
import com.ambient.tv.games.library.GameLibraryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.text.DateFormat
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Retro games from Kodi (plan stage 3b, reference part C): the game sources become game folders,
 * in-game saves (SRAM) and RetroPlayer savestates are attached to the same ROMs in Ambient's game
 * library, and core-managed files (memory cards and the like) go to the shared save folder.
 *
 * Nothing that exists in Ambient is replaced: a game that has its own SRAM keeps it, and Kodi's
 * savestates are added as labelled manual states next to Ambient's own.
 */
@Singleton
class KodiGameImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val files: FileStore,
    private val access: FileAccess,
    private val gameLibrary: GameLibraryRepository,
    private val storage: GameStorage,
    private val states: GameStateStore,
) {
    data class Summary(
        val folders: Int = 0,
        val saves: Int = 0,
        val savesKept: Int = 0,
        val states: Int = 0,
        val coreFiles: Int = 0,
        /** No ROM with that name in the mapped game folders, or several without a way to tell them apart. */
        val unmatched: Int = 0,
        /** Savestates of emulators Ambient does not have. */
        val unsupportedCore: Int = 0,
        val unmappedFolders: Int = 0,
    )

    private class Rom(val source: FileSource, val entry: FileEntry)

    suspend fun import(analysis: KodiBackupAnalyzer.Analysis, mapper: KodiPathMapper,
                       decisions: Map<String, KodiPathMapper.Target?> = emptyMap()): Summary = withContext(Dispatchers.IO) {
        var summary = Summary()
        val sources = files.sources()

        // 1. Game sources → game folders (auto-detected system), unless already assigned.
        val mapped = mutableListOf<Pair<FileSource, String>>()
        analysis.sources.filter { it.section == "games" }.flatMap { source -> source.paths.flatMap(KodiPaths::multipathMembers) }.distinct().forEach { path ->
            val target = if (path in decisions) decisions[path] else mapper.map(path)
            val source = target?.let { t -> sources.firstOrNull { it.id == t.sourceId } }
            if (target == null || source == null) { summary = summary.copy(unmappedFolders = summary.unmappedFolders + 1); return@forEach }
            mapped += source to target.path
            val known = gameLibrary.folders().any { it.sourceId == source.id && it.path.trim('/') == target.path.trim('/') }
            if (!known) runCatching { gameLibrary.addFolder(source, target.path, "auto") }
                .onSuccess { summary = summary.copy(folders = summary.folders + 1) }
                .onFailure { Timber.tag("mymedia").i(it, "Game folder not added") }
        }
        // Folders the user assigned in Ambient count as well: saves of games there are found too.
        gameLibrary.folders().forEach { folder -> sources.firstOrNull { it.id == folder.sourceId }?.let { mapped += it to folder.path } }

        // 2. The ROMs there, by file name (Kodi only keeps names; parents and CRC tell duplicates apart).
        val roms = HashMap<String, MutableList<Rom>>()
        val besideRom = mutableListOf<Pair<Rom, FileEntry>>()
        for ((source, root) in mapped.distinct()) walkRoms(source, root, roms, besideRom)
        val available = GameSystems.cores.map { it.id }.toSet()

        // 3. SRAM: Savestates/InGameSaves/<rom>.sav (Kodi 18–22rc1), games/<rom>_<crc>/savedata.srm (Kodi 22).
        val profileHome = profileHome(analysis)
        val inGame = "$profileHome/savestates/ingamesaves/"
        val games = "$profileHome/games/"
        analysis.backup.read({ home ->
            val lower = home.lowercase(Locale.ROOT)
            (lower.startsWith(inGame) && lower.endsWith(".sav")) || (lower.startsWith(games) && lower.endsWith("/savedata.srm"))
        }, MAX_SRAM) { home, bytes ->
            currentCoroutineContext().ensureActive()
            val lower = home.lowercase(Locale.ROOT)
            val rom = if (lower.startsWith(inGame)) single(roms, home.substringAfterLast('/').removeSuffix(".sav").removeSuffix(".SAV"), null)
            else gameFolderRom(roms, home.removeSuffix("/savedata.srm").substringAfterLast('/'))
            if (rom == null) { summary = summary.copy(unmatched = summary.unmatched + 1); return@read }
            summary = if (writeSram(rom, bytes)) summary.copy(saves = summary.saves + 1) else summary.copy(savesKept = summary.savesKept + 1)
        }

        // 4. Savestates: games/<rom>_<crc>/<ts>.sav (Kodi 22), saves/<rom>/<ts>.sav (Kodi 20/21, outside userdata).
        // A large archive may contain thousands of screenshots. Fetch only the matching one.
        fun stateFolder(lower: String) = lower.startsWith(games) || lower.startsWith("saves/")
        suspend fun take(name: String, state: KodiSavestate, rom: Rom?) {
            if (rom == null) { summary = summary.copy(unmatched = summary.unmatched + 1); return }
            val core = state.emulatorAddonId?.let { KodiGameClientMap.ambientCore(it, available) }
            if (core == null) { summary = summary.copy(unsupportedCore = summary.unsupportedCore + 1); return }
            val screenshot = if ('/' in name) analysis.backup.readOne(name.substringBeforeLast('.') + ".jpg", MAX_SCREENSHOT) else null
            if (runCatching { importState(rom, state, name.substringAfterLast('/'), core, screenshot) }
                    .onFailure { if (it is CancellationException) throw it; Timber.tag("mymedia").i(it, "Kodi savestate not imported") }
                    .getOrDefault(false)) summary = summary.copy(states = summary.states + 1)
        }
        analysis.backup.read({ home -> home.lowercase(Locale.ROOT).let { stateFolder(it) && it.endsWith(".sav") } },
            KodiSavestateReader.MAX_MEMORY + MAX_SRAM) { home, bytes ->
            currentCoroutineContext().ensureActive()
            val state = KodiSavestateReader.read(bytes) ?: return@read
            val folder = home.substringBeforeLast('/').substringAfterLast('/')
            val rom = if (home.lowercase(Locale.ROOT).startsWith(games)) gameFolderRom(roms, folder)
                else single(roms, state.gameFileName ?: folder, null)
            take(home, state, rom)
        }
        // Kodi 18/19: one autosave next to the ROM, `<basename>.sav` (told apart from SRAM by its identifier).
        for ((rom, file) in besideRom) {
            currentCoroutineContext().ensureActive()
            val bytes = runCatching { access.readBytes(rom.source, file.path, KodiSavestateReader.MAX_MEMORY + MAX_SRAM) }
                .onFailure { if (it is CancellationException) throw it }.getOrNull() ?: continue
            val state = KodiSavestateReader.read(bytes) ?: continue
            take(file.name, state, rom)
        }

        // 5. Core-managed files: addon_data/game.libretro.<core>/save/ → the shared save folder.
        val addonData = "$profileHome/addon_data/game.libretro."
        analysis.backup.read({ home -> home.lowercase(Locale.ROOT).let { it.startsWith(addonData) && it.contains("/save/") } }, MAX_CORE_FILE) { home, bytes ->
            val relative = home.substringAfter("/save/", "")
            if (relative.isBlank() || bytes.isEmpty()) return@read
            val safe = relative.split('/').filter(String::isNotEmpty).joinToString("/") { GameDataImporter.safeName(it) }
            runCatching {
                val target = storage.sharedSaveFile(safe)
                if (storage.stat(target) == null) { storage.write(target, bytes); summary = summary.copy(coreFiles = summary.coreFiles + 1) }
            }.onFailure { Timber.tag("mymedia").i(it, "Core save file not copied") }
        }
        summary
    }

    private fun profileHome(analysis: KodiBackupAnalyzer.Analysis): String =
        if (analysis.profile.master) "userdata" else "userdata/${analysis.profile.userdataFolder}".lowercase(Locale.ROOT)

    private suspend fun walkRoms(source: FileSource, root: String, roms: MutableMap<String, MutableList<Rom>>, beside: MutableList<Pair<Rom, FileEntry>>) {
        val queue = ArrayDeque(listOf(root to 0))
        var seen = 0
        runCatching { access.prepare(source) }.onFailure { if (it is CancellationException) throw it; return }
        while (queue.isNotEmpty() && seen < MAX_ROMS) {
            currentCoroutineContext().ensureActive()
            val (path, depth) = queue.removeFirst()
            val listing = runCatching { access.list(source, path, 20_000) { it.game || it.name.endsWith(".sav", ignoreCase = true) } }
                .onFailure { if (it is CancellationException) throw it }.getOrNull() ?: continue
            val saves = listing.entries.filter { !it.directory && it.name.endsWith(".sav", ignoreCase = true) }
                .associateBy { it.name.substringBeforeLast('.').lowercase(Locale.ROOT) }
            for (entry in listing.entries) {
                when {
                    entry.directory -> if (depth < MAX_DEPTH) queue += entry.path to depth + 1
                    entry.game -> {
                        val rom = Rom(source, entry)
                        roms.getOrPut(entry.name.lowercase(Locale.ROOT)) { mutableListOf() } += rom
                        saves[entry.name.substringBeforeLast('.').lowercase(Locale.ROOT)]?.let { beside += rom to it }
                        seen++
                    }
                }
            }
        }
    }

    /** The one ROM called [name]; with several, the one whose last three path parts give [crc]. */
    private fun single(roms: Map<String, List<Rom>>, name: String, crc: String?): Rom? {
        val candidates = roms[name.lowercase(Locale.ROOT)].orEmpty()
        if (candidates.size == 1) return candidates.single()
        if (crc == null) return null
        return candidates.filter { KodiGameClientMap.folderName(it.entry.path).endsWith("_$crc") }.singleOrNull()
    }

    private fun gameFolderRom(roms: Map<String, List<Rom>>, folder: String): Rom? {
        val match = Regex("^(.+)_([0-9a-f]{8})$").find(folder) ?: return single(roms, folder, null)
        return single(roms, match.groupValues[1], match.groupValues[2])
    }

    /** A handle with the save key the game library uses for this ROM (`sha1` of its file id). */
    private fun handle(rom: Rom, coreId: String?): PreparedGame? {
        val fileId = FileKeys.key(rom.source.id, rom.entry.path)
        val system = GameSystems.forSourceFile(rom.entry.name, rom.entry.path)
            ?: coreId?.let { id -> GameSystems.all.firstOrNull { it.core(id) != null } } ?: return null
        return PreparedGame(fileId = fileId, title = rom.entry.name.substringBeforeLast('.'), file = File(rom.entry.name), system = system,
            saveKey = GameRomPreparer.sha1(fileId), sourceName = rom.source.name, entry = rom.entry)
    }

    /** True when written; false when the game already has its own in-game save in Ambient. */
    private fun writeSram(rom: Rom, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val game = handle(rom, null) ?: return false
        val file = storage.sramFile(game)
        if ((storage.stat(file)?.size() ?: 0L) > 0L) return false
        storage.write(file, bytes)
        return true
    }

    private fun importState(rom: Rom, state: KodiSavestate, fileName: String, coreId: String, screenshot: ByteArray?): Boolean {
        val game = handle(rom, coreId) ?: return false
        val created = KodiSavestateReader.createdAt(fileName, state) ?: System.currentTimeMillis()
        // A repeated import finds the state it already added.
        if (states.list(game).any { it.createdAt == created && it.coreId == coreId && it.label?.startsWith("Kodi") == true }) return false
        val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(java.util.Date(created))
        val text = state.label?.takeIf { state.version >= 3 } ?: date
        val label = context.getString(if (state.auto) R.string.kodi_state_label_auto else R.string.kodi_state_label, text).take(GameStateStore.MAX_LABEL)
        val bitmap = screenshot?.let { bytes ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) null else {
                bounds.inJustDecodeBounds = false
                bounds.inSampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / bounds.inSampleSize > 1024) bounds.inSampleSize *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            }
        }
        try {
            val entry = states.save(game, GameStateKind.MANUAL, state.memory, bitmap, "kodi:" + state.emulatorVersion.orEmpty(), now = created, coreId = coreId)
            states.rename(game, entry, label)
        } finally {
            bitmap?.recycle()
        }
        return true
    }

    private companion object {
        const val MAX_SRAM = 16 * 1024 * 1024
        const val MAX_SCREENSHOT = 4 * 1024 * 1024
        const val MAX_CORE_FILE = 64 * 1024 * 1024
        const val MAX_ROMS = 100_000
        const val MAX_DEPTH = 8
    }
}
