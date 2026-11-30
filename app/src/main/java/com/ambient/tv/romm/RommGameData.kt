package com.ambient.tv.romm

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.games.GameBiosManager
import com.ambient.tv.games.GameRomPreparer
import com.ambient.tv.games.GameStateStore
import com.ambient.tv.games.GameStorage
import com.ambient.tv.games.GameSystems
import com.ambient.tv.games.PreparedGame
import com.ambient.tv.games.UnknownGameException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** A game from a RomM server, as the player and the data mirror need it. */
data class RommGameRef(
    val serverKey: String,
    val romId: Long,
    val platformId: Long,
    /** The game's file name without extension: the name of its in-game save on the server. */
    val baseName: String,
)

/** Where a RomM game's saves and states stand compared with the server. */
enum class RommSyncState { CHECKING, SYNCED, UPLOADING, PENDING, SIGN_IN }

/** What a server file was when this device last matched its own copy to it. */
@Serializable
internal data class RommMirrorEntry(
    val serverId: Long,
    val fileName: String,
    val updatedAt: String,
    /** Size and date of the device's copy at that moment ([GameStateStore.stamp]). */
    val local: String,
)

@Serializable
internal data class RommMirror(
    val states: Map<String, RommMirrorEntry> = emptyMap(),
    val sram: RommMirrorEntry? = null,
)

/** A game's core data on this device ([RommCoreData]): which files are its, and the last match. */
@Serializable
internal data class RommCoreMirror(
    val romId: Long,
    /** The core of the game's last session: the archive's emulator on the server. */
    val coreId: String,
    val files: Set<String> = emptySet(),
    /** The archive on the server when this device last matched it; local is [RommCoreData.digest]. */
    val entry: RommMirrorEntry? = null,
)

/** The save folder as it was when a game started: what the game writes afterwards is its core data. */
@Serializable
internal data class RommCoreSession(val saveKey: String, val files: Map<String, String> = emptyMap())

@Serializable
internal data class RommFirmwareManifest(
    /** Before per-platform lists: file name → "size:modified:md5" (read only, never written again). */
    val files: Map<String, String> = emptyMap(),
    /**
     * Platform id → its firmware from the server: file name → "size:modified:md5". The system folder
     * is shared by all platforms of a server, so each platform removes only what it brought.
     */
    val platforms: Map<String, Map<String, String>> = emptyMap(),
)

/** How a save state on the server and this device's copy come together before a game starts. */
internal object RommStateSync {
    enum class Action { KEEP, DOWNLOAD }

    /**
     * [known] is the last match, [localStamp] / [localCreatedAt] describe the device's copy (null
     * when it has none). A state unchanged on the server since the last match is kept as it is here,
     * also when it was deleted here: the upload then deletes it on the server.
     */
    fun action(known: RommMirrorEntry?, localStamp: String?, localCreatedAt: Long?, asset: RommAsset): Action {
        val inSync = known != null && known.serverId == asset.id && known.fileName == asset.fileName &&
            known.updatedAt == asset.updatedAt
        if (inSync) return Action.KEEP
        val localChanged = localStamp != null && known?.local != localStamp
        // Changed here since the last match: the upload sends it.
        if (localChanged && known != null && known.serverId == asset.id) return Action.KEEP
        // Both sides made this state independently: the newer one wins.
        if (localChanged && localCreatedAt != null &&
            localCreatedAt >= (RommLibrary.parseInstant(asset.updatedAt) ?: 0L)) return Action.KEEP
        return Action.DOWNLOAD
    }
}

/**
 * Firmware, in-game saves and save states of RomM games are the server's. The player keeps working
 * on a copy on this device (one folder per server, apart from the local games); before a game starts
 * that copy is brought up to the server's, and every change is sent back. Without a connection the
 * last copy is played and the changes wait until the server answers again.
 */
@Singleton
class RommGameData @Inject constructor(
    private val client: RommClient,
    private val accounts: RommAccountStore,
    private val library: RommLibrary,
    private val storage: GameStorage,
    private val states: GameStateStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val locks = ConcurrentHashMap<String, Mutex>()
    /** The save folder is shared by every game of a server; its core data change under this lock. */
    private val coreLock = Mutex()
    /** The firmware folder and its manifest are shared by every platform of a server. */
    private val firmwareLock = Mutex()
    private val uploads = ConcurrentHashMap<String, Job>()
    /** Server key → when it last failed to answer; the next steps of the same start skip it. */
    private val unreachable = ConcurrentHashMap<String, Long>()
    private val sync = MutableStateFlow<Map<String, RommSyncState>>(emptyMap())
    /** Per game (save key): the state of its server mirror, for the game's Info panel. */
    val syncStates: StateFlow<Map<String, RommSyncState>> = sync.asStateFlow()

    /** Downloads the game (or reuses the cached download) and describes it for the player. */
    suspend fun prepare(fileId: String, onProgress: (Float?) -> Unit, preparer: GameRomPreparer): PreparedGame {
        val (serverKey, romId) = RommKeys.parse(fileId) ?: throw FileNotFoundException(fileId)
        val account = accounts.account()?.takeIf { it.serverKey == serverKey }
            ?: throw FileNotFoundException("The RomM server of this game is not signed in")
        // Fresh details while the server answers; the device's catalog copy otherwise (cached game).
        var answered = true
        val rom = try {
            client.rom(account, romId).also { unreachable.remove(serverKey) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RommAuthException) {
            throw error
        } catch (error: Exception) {
            if (error !is RommHttpException) unreachable[serverKey] = System.currentTimeMillis()
            answered = false
            library.rom(fileId) ?: throw error
        }
        if (!rom.playable) throw FileNotFoundException("RomM has no file for ${rom.displayTitle}")
        val system = RommPlatforms.system(rom) ?: library.platform(rom.platformId)?.let(RommPlatforms::system)
            ?: throw UnknownGameException(rom.fsName)
        val fileName = rom.fsName.ifBlank { "game" }
        // A game folder with one file is served as that file: its name carries the extension.
        val single = rom.files.singleOrNull()?.fileName?.let(RommFiles::safeName)
        val name = when {
            rom.zipped -> if (GameSystems.extension(fileName) != "zip") "$fileName.zip" else fileName
            single != null -> single
            else -> fileName
        }
        // Without an answer from the server the downloaded copy is played, whatever the device's list says.
        val file = preparer.materialize(fileId, name, rom.contentStamp, system.id, rom.fsSizeBytes, onProgress,
            acceptCached = !answered) { target, maxBytes, progress ->
            client.downloadRom(account, rom, target, maxBytes, progress)
        }
        val chosen = RommPlatforms.preparedSystem(file, rom.fsName, system)
            ?: throw UnknownGameException(file.name)
        return PreparedGame(
            fileId = fileId,
            title = rom.displayTitle,
            file = file,
            system = chosen,
            saveKey = GameRomPreparer.sha1(fileId),
            sourceName = SOURCE_NAME,
            entry = FileEntry(sourceId = "romm-$serverKey", path = "${rom.id}/$fileName", name = fileName,
                directory = false, size = rom.fsSizeBytes),
            remote = RommGameRef(serverKey, rom.id, rom.platformId,
                rom.fsNameNoExt.ifBlank { fileName.substringBeforeLast('.') }),
        )
    }

    /**
     * Before the firmware check: the firmware RomM keeps for the game's platform. Returns false when
     * the server could not be reached (the firmware from the last time is used).
     */
    suspend fun syncFirmware(game: PreparedGame): Boolean {
        val ref = game.remote ?: return true
        try {
            val account = accounts.account()?.takeIf { it.serverKey == ref.serverKey } ?: return false
            if (recentlyUnreachable(ref.serverKey)) return false
            return firmwareLock.withLock {
                try {
                    syncFirmware(account, game)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    com.ambient.tv.diagnostics.DiagnosticLog.warn("romm", "firmware sync failed: ${error.message}")
                    false
                }
            }
        } finally {
            linkCoreData(storage.systemDirectory(game))
        }
    }

    /**
     * Before the core starts: the in-game save and the save states as the server has them. Returns
     * false when the server could not be reached (the last copy is played).
     */
    suspend fun beforeStart(game: PreparedGame, coreId: String, coreStamp: String): Boolean {
        val ref = game.remote ?: return true
        // What the last game wrote after its last upload is its own, before anything here changes.
        val earlier = coreLock.withLock { finishCoreSession(ref.serverKey) }
        val account = accounts.account()?.takeIf { it.serverKey == ref.serverKey }
        if (account == null || recentlyUnreachable(ref.serverKey)) {
            coreLock.withLock { beginCoreSession(game, coreId) }
            // Played from the last copy; the upload waits for the server.
            setState(game, RommSyncState.PENDING)
            if (account != null) scheduleUpload(game, coreId, delayMs = RETRY_DELAYS_MS.first())
            return false
        }
        setState(game, RommSyncState.CHECKING)
        var coreDataReached = false
        val reached = lock(game).withLock {
            try {
                val saves = client.saves(account, ref.romId)
                pullSram(account, game, coreId, saves)
                val statesComplete = pullStates(account, game, coreStamp)
                pullCoreData(account, game, coreId, saves)
                coreDataReached = true
                setState(game, if (statesComplete) RommSyncState.SYNCED else RommSyncState.PENDING)
                statesComplete
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RommAuthException) {
                setState(game, RommSyncState.SIGN_IN)
                false
            } catch (error: Exception) {
                com.ambient.tv.diagnostics.DiagnosticLog.warn("romm", "sync before start failed: ${error.message}")
                setState(game, RommSyncState.PENDING)
                false
            }
        }
        coreLock.withLock { beginCoreSession(game, coreId) }
        // An incomplete state inventory must not suppress a successful independent core-data transfer.
        if (coreDataReached && earlier != null && earlier != game.saveKey) scope.launch {
            try {
                pushCoreData(account, ref.serverKey, earlier)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                com.ambient.tv.diagnostics.DiagnosticLog.warn("romm", "core data upload failed: ${error.message}")
            }
        }
        // Changes made offline in an earlier session go up as soon as the server answers.
        if (reached) scheduleUpload(game, coreId, delayMs = 0L)
        return reached
    }

    /** After a checkpoint, a manual save, a rename or a deletion: send the changes to the server. */
    fun scheduleUpload(game: PreparedGame, coreId: String, delayMs: Long = UPLOAD_DELAY_MS) {
        val ref = game.remote ?: return
        uploads.remove(game.saveKey)?.cancel()
        uploads[game.saveKey] = scope.launch {
            delay(delayMs)
            var attempt = 0
            while (true) {
                val account = accounts.account()?.takeIf { it.serverKey == ref.serverKey }
                if (account == null) { setState(game, RommSyncState.PENDING); return@launch }
                setState(game, RommSyncState.UPLOADING)
                val done = try {
                    lock(game).withLock {
                        pushSram(account, game, coreId)
                        pushStates(account, game)
                        pushCoreData(account, ref.serverKey, game.saveKey)
                    }
                    unreachable.remove(ref.serverKey)
                    setState(game, RommSyncState.SYNCED)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: RommAuthException) {
                    setState(game, RommSyncState.SIGN_IN)
                    return@launch
                } catch (error: Exception) {
                    com.ambient.tv.diagnostics.DiagnosticLog.warn("romm", "upload failed: ${error.message}")
                    setState(game, RommSyncState.PENDING)
                    false
                }
                if (done || attempt >= RETRY_DELAYS_MS.size) return@launch
                delay(RETRY_DELAYS_MS[attempt++])
            }
        }
    }

    fun syncState(game: PreparedGame): RommSyncState? = sync.value[game.saveKey]

    // Firmware ---------------------------------------------------------------------------------

    private suspend fun syncFirmware(account: RommAccount, game: PreparedGame) = withContext(Dispatchers.IO) {
        val ref = game.remote ?: return@withContext
        val context = currentCoroutineContext()
        fun readDigest(file: File): String? {
            context.ensureActive()
            val digest = try { GameBiosManager.md5(file) } catch (_: IOException) { null }
            context.ensureActive()
            return digest
        }
        val directory = storage.systemDirectory(game)
        val transaction = RommFirmwareDirectory(directory)
        val manifestFile = File(directory, FIRMWARE_MANIFEST)
        val originalManifest = transaction.snapshot(manifestFile)
        fun checkManifest() {
            context.ensureActive()
            transaction.checkFile(manifestFile, originalManifest)
        }
        // A corrupt or inaccessible ownership inventory is not an empty one.
        val text = readRommCoreRecord(manifestFile, check = ::checkManifest)
        checkManifest()
        val manifest = if (text == null) RommFirmwareManifest()
            else RommFirmwareManifestReader.decode(text) { context.ensureActive() }
        checkManifest()
        val platformKey = ref.platformId.toString()
        val previous = manifest.platforms[platformKey].orEmpty()
        val kept = mutableMapOf<String, String>()
        val verifiedFiles = mutableMapOf<File, java.nio.file.attribute.BasicFileAttributes>()
        val snapshot = client.firmware(account, ref.platformId)
        checkManifest()
        val planned = snapshot.files.map { firmware ->
            val serverName = RommFiles.safeName(firmware.fileName)
                ?: throw IOException("Invalid firmware file name")
            rommFirmwareName(serverName, firmware.md5, game.system.bios) to firmware
        }
        RommFirmwarePaths.validateTargets(directory, planned.map { it.first })
        val others = manifest.platforms - platformKey
        // Reject a prospective oversized inventory before mutating any local
        // firmware. Each newly generated size:mtime:md5 record is at most 62
        // ASCII characters; the conservative placeholder also bounds JSON bytes.
        val projectedRecords = planned.associate { it.first to "0".repeat(64) }
        val projected = RommFirmwareManifest(platforms = others + (platformKey to
            if (snapshot.complete) projectedRecords else previous + projectedRecords))
        RommFirmwareManifestReader.validate(projected) { context.ensureActive() }
        if (client.json.encodeToString(RommFirmwareManifest.serializer(), projected).toByteArray().size >
            MAX_ROMM_CORE_RECORD_BYTES) throw IOException("Prospective firmware manifest exceeds budget")
        checkManifest()
        val sharedHashes = RommFirmwareOwnership.constraints(
            planned.map { (name, firmware) -> name to firmware.md5 }, others.values,
        )
        planned.forEach { (name, firmware) ->
            val target = File(directory, name)
            checkManifest()
            val original = transaction.snapshot(target)
            val sharedHash = sharedHashes[name]
            val existing = RommFirmwareRecord.matchingDigest(
                target, previous[name], firmware.sizeBytes, firmware.md5, ::readDigest,
            )?.takeIf { sharedHash == null || it.equals(sharedHash, ignoreCase = true) }
            transaction.checkFile(target, original)
            val digest: String
            val verified: java.nio.file.attribute.BasicFileAttributes
            if (existing != null) {
                digest = existing
                verified = checkNotNull(original)
            } else {
                digest = RommFirmwareInstall.replace(target, firmware.sizeBytes, firmware.md5 ?: sharedHash,
                    beforePublish = {
                        checkManifest()
                        transaction.checkFile(target, original)
                    }) { partial ->
                    client.downloadFirmware(account, firmware, partial)
                }
                checkManifest()
                verified = transaction.snapshot(target) ?: throw IOException("Published firmware disappeared")
                if (RommFirmwareRecord.matchingDigest(target, null, firmware.sizeBytes, digest, ::readDigest) == null)
                    throw IOException("Published firmware changed")
                transaction.checkFile(target, verified)
            }
            kept[name] = "${verified.size()}:${verified.lastModifiedTime().toMillis()}:$digest"
            verifiedFiles[target] = verified
        }
        // Firmware removed on the server leaves this device's copy of it, too, unless another
        // platform of the server still uses a file of that name.
        val usedElsewhere = others.values.flatMapTo(hashSetOf()) { it.keys }
        fun checkVerifiedFiles() {
            checkManifest()
            for ((file, verified) in verifiedFiles) {
                context.ensureActive()
                transaction.checkFile(file, verified)
            }
        }
        checkVerifiedFiles()
        val currentPlatform = if (snapshot.complete) {
            RommFirmwarePaths.removeStale(directory, previous, kept.keys, usedElsewhere, ::readDigest, ::checkManifest)
            kept
        } else {
            // A wrapper without a total can contain valid new files, but cannot prove removals.
            previous + kept
        }
        checkVerifiedFiles()
        val updated = RommFirmwareManifest(platforms = others + (platformKey to currentPlatform))
        RommFirmwareManifestReader.validate(updated) { context.ensureActive() }
        transaction.writeManifest(manifestFile, originalManifest,
            client.json.encodeToString(RommFirmwareManifest.serializer(), updated).toByteArray(),
            ::checkManifest, ::checkVerifiedFiles)
    }

    /**
     * Support folders some cores need next to their firmware (fonts, databases from a RetroArch
     * "system" folder) are linked from the shared system folder. Firmware is never linked: a RomM
     * game uses only the server's.
     */
    private fun linkCoreData(directory: File) {
        storage.systemDirectory.listFiles().orEmpty().forEach { child ->
            if (!child.isDirectory || child.name.startsWith(".")) return@forEach
            val link = File(directory, child.name)
            if (link.exists()) return@forEach
            runCatching { android.system.Os.symlink(child.absolutePath, link.absolutePath) }
        }
    }

    // In-game save (SRAM) ---------------------------------------------------------------------

    private suspend fun pullSram(account: RommAccount, game: PreparedGame, coreId: String, saves: List<RommAsset>) {
        if (game.remote == null) return
        val context = currentCoroutineContext()
        fun check() = context.ensureActive()
        val candidates = saves.filter { RommFiles.isSram(it.fileName) }
        val remote = candidates.filter { it.emulator == coreId }.maxByOrNull { RommLibrary.parseInstant(it.updatedAt) ?: 0L }
            ?: candidates.maxByOrNull { RommLibrary.parseInstant(it.updatedAt) ?: 0L }
            ?: return
        val known = readMirror(game).sram
        val local = storage.sramFile(game)
        storage.preflightWrite(local)
        // Do not mistake a missing local copy for an already mirrored save.
        if (known != null && known.serverId == remote.id && known.updatedAt == remote.updatedAt &&
            storage.stat(local)?.size()?.let { it in 1..MAX_SRAM_BYTES } == true) return
        val original = RommSramSnapshot.capture({ storage.stat(local) },
            { storage.read(local, MAX_SRAM_BYTES) }, ::check)
        val localChanged = original.bytes.isNotEmpty() && !original.matchesMirror(known?.local)
        if (localChanged && original.modified > (RommLibrary.parseInstant(remote.updatedAt) ?: 0L)) return
        if (remote.sizeBytes !in 0L..MAX_SRAM_BYTES) throw IOException("Invalid SRAM download size")
        val bytes = client.assetBytes(account, remote.downloadPath ?: "/api/saves/${remote.id}/content", MAX_SRAM_BYTES)
        check()
        if (bytes.isEmpty() || remote.sizeBytes > 0 && bytes.size.toLong() != remote.sizeBytes)
            throw IOException("SRAM download size changed")
        // Record the received bytes, not whatever a later checkpoint may write.
        val receivedStamp = RommSramSnapshot.stampFor(bytes, 0L, ::check)
        fun unchanged() = storage.matches(local, original.attributes, original.bytes, ::check)
        if (localChanged) {
            if (!unchanged()) throw IOException("SRAM changed during download")
            val backup = File(local.parentFile, local.name + ".before-server")
            storage.preflightWrite(backup)
            storage.write(backup, original.bytes)
        }
        check()
        if (!storage.writeIfUnchanged(local, bytes, ::unchanged))
            throw IOException("SRAM changed during download")
        check()
        writeMirror(game, readMirror(game).copy(sram =
            RommMirrorEntry(remote.id, remote.fileName, remote.updatedAt, receivedStamp)))
    }

    private suspend fun pushSram(account: RommAccount, game: PreparedGame, coreId: String) {
        val ref = game.remote ?: return
        val context = currentCoroutineContext()
        fun check() = context.ensureActive()
        val local = storage.sramFile(game)
        storage.preflightWrite(local)
        val known = readMirror(game).sram
        val snapshot = RommSramSnapshot.capture({ storage.stat(local) },
            { storage.read(local, MAX_SRAM_BYTES) }, ::check)
        if (snapshot.bytes.isEmpty() || snapshot.matchesMirror(known?.local)) return
        if (!storage.matches(local, snapshot.attributes, snapshot.bytes, ::check))
            throw IOException("SRAM changed before upload")
        val name = RommFiles.safeName("${ref.baseName}.srm") ?: "game.srm"
        check()
        val uploaded = client.uploadSave(account, ref.romId, coreId, name, snapshot.bytes)
        check()
        if (uploaded.id <= 0 || uploaded.romId != 0L && uploaded.romId != ref.romId ||
            uploaded.sizeBytes < 0 || uploaded.sizeBytes > 0 && uploaded.sizeBytes != snapshot.bytes.size.toLong())
            throw IOException("Invalid SRAM upload receipt")
        // A concurrent checkpoint is left dirty, even if it has the same size and mtime.
        writeMirror(game, readMirror(game).copy(sram = RommMirrorEntry(uploaded.id,
            uploaded.fileName.ifBlank { name }, uploaded.updatedAt, snapshot.stamp)))
    }

    // Save states -----------------------------------------------------------------------------

    private suspend fun pullStates(account: RommAccount, game: PreparedGame, coreStamp: String): Boolean {
        val ref = game.remote ?: return true
        val context = currentCoroutineContext()
        val snapshot = client.stateAssets(account, ref.romId)
        val copies = snapshot.assets
            .mapNotNull { asset -> RommStateNames.parse(asset.fileName, coreStamp)?.let { it to asset } }
            .groupBy { it.first.id }
            .mapValues { (_, list) -> list.sortedByDescending { RommLibrary.parseInstant(it.second.updatedAt) ?: 0L } }
        val remote = copies.mapValues { (_, list) -> list.first() }
        val observedIds = snapshot.assets.mapTo(hashSetOf()) { it.id }
        var mirror = readMirror(game)
        var complete = snapshot.complete
        val superseded = mutableListOf<Long>()
        for ((id, pair) in remote) {
            context.ensureActive()
            val (entry, asset) = pair
            val local = states.syncVersion(game, id)
            val known = mirror.states[id]
            val action = RommStateSync.action(known, local?.stamp, local?.entry?.createdAt, asset)
            val matched = when (action) {
                RommStateSync.Action.KEEP ->
                    known != null && known.serverId == asset.id &&
                        known.fileName == asset.fileName && known.updatedAt == asset.updatedAt
                RommStateSync.Action.DOWNLOAD -> {
                    val bytes = client.assetBytes(account, asset.downloadPath ?: "/api/states/${asset.id}/content",
                        GameStateStore.MAX_STATE_BYTES)
                    val screenshot = asset.screenshot?.downloadPath?.let { path ->
                        try {
                            client.assetBytes(account, path, MAX_SCREENSHOT_BYTES)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: IOException) {
                            null // Optional image is not the state itself.
                        }
                    }
                    context.ensureActive()
                    val imported = states.importIfUnchanged(game, local, entry, bytes, screenshot)
                    if (imported == null) {
                        // A save, rename or delete while the network was suspended wins locally.
                        complete = false
                        continue
                    }
                    mirror = mirror.copy(states = mirror.states + (id to
                        RommMirrorEntry(asset.id, asset.fileName, asset.updatedAt, imported.stamp)))
                    writeMirror(game, mirror)
                    true
                }
            }
            // Only a positively matched newest copy in a complete listing can retire old copies.
            if (snapshot.complete && matched) {
                val ordered = copies.getValue(id)
                val dates = ordered.map { RommLibrary.parseInstant(it.second.updatedAt) }
                val newest = dates.firstOrNull()
                // An invalid or tied timestamp cannot prove which copy was superseded.
                if (newest != null && dates.drop(1).all { it != null && it < newest })
                    ordered.drop(1).forEach { superseded.add(it.second.id) }
            }
        }
        if (snapshot.complete) {
            // Absence is authoritative only for a complete inventory. A known ID whose name
            // cannot be parsed is still present, not proof of a server deletion.
            for ((id, known) in mirror.states.toList()) {
                context.ensureActive()
                if (id in remote || known.serverId in observedIds) continue
                val local = states.syncVersion(game, id)
                if (local != null && known.local == local.stamp &&
                    !states.deleteIfUnchanged(game, local)) {
                    complete = false
                    continue
                }
                mirror = mirror.copy(states = mirror.states - id)
                writeMirror(game, mirror)
            }
        }
        for (id in superseded) {
            context.ensureActive()
            try {
                client.deleteStates(account, listOf(id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                com.ambient.tv.diagnostics.DiagnosticLog.warn("romm", "old state copy not removed: ${error.message}")
            }
        }
        return complete
    }

    private suspend fun pushStates(account: RommAccount, game: PreparedGame) {
        val ref = game.remote ?: return
        val context = currentCoroutineContext()
        val local = states.list(game)
        var mirror = readMirror(game)
        var changed = false
        // Lazily obtain one complete remote inventory before deleting an old known asset.
        // Another client may already have replaced that ID since the last mirror match.
        var retirementInventory: Pair<Boolean, Map<Long, RommAsset>>? = null
        suspend fun retire(known: RommMirrorEntry, stillAllowed: () -> Boolean = { true }): Boolean {
            val inventory = retirementInventory ?: client.stateAssets(account, ref.romId).let {
                (it.complete to it.assets.associateBy { asset -> asset.id }).also { indexed -> retirementInventory = indexed }
            }
            context.ensureActive()
            if (!stillAllowed()) return false
            return when (RommSaveAssetListing.retirement(inventory.first, inventory.second, known)) {
                RommSaveAssetListing.Retirement.UNCONFIRMED -> false
                RommSaveAssetListing.Retirement.ABSENT -> true
                RommSaveAssetListing.Retirement.MATCHED -> {
                    client.deleteStates(account, listOf(known.serverId))
                    true
                }
            }
        }
        for (listed in local) {
            context.ensureActive()
            val current = states.syncVersion(game, listed.id)
            if (current == null) {
                changed = true
                continue
            }
            val entry = current.entry
            val known = mirror.states[entry.id]
            if (known != null && known.local == current.stamp) continue
            val payload = states.syncPayload(game, current)
            if (payload == null) {
                changed = true
                continue
            }
            val name = RommStateNames.fileName(payload.version.entry)
            val uploaded = client.uploadState(account, ref.romId, entry.coreId, name, payload.bytes, payload.preview)
            context.ensureActive()
            if (uploaded.id <= 0 || uploaded.romId !in setOf(0L, ref.romId) || uploaded.fileName != name)
                throw IOException("Invalid state upload receipt")
            // Persist the successful receipt before attempting optional old-copy cleanup.
            // A retry must not lose the identity of the state that was already uploaded.
            mirror = mirror.copy(states = mirror.states + (entry.id to
                RommMirrorEntry(uploaded.id, uploaded.fileName, uploaded.updatedAt, payload.version.stamp)))
            writeMirror(game, mirror)
            if (known != null && known.serverId != uploaded.id && !retire(known))
                com.ambient.tv.diagnostics.DiagnosticLog.warn("romm", "Unconfirmed previous state copy retained")
            if (states.syncVersion(game, entry.id) != payload.version) changed = true
        }
        val present = local.mapTo(hashSetOf()) { it.id }
        for ((id, known) in mirror.states.toList()) {
            context.ensureActive()
            if (id in present) continue
            // A stale local enumeration must not authorize deletion of a newly created slot.
            if (states.syncVersion(game, id) != null) {
                changed = true
                continue
            }
            if (!retire(known) { states.syncVersion(game, id) == null }) {
                changed = true
                continue
            }
            mirror = mirror.copy(states = mirror.states - id)
            writeMirror(game, mirror)
            if (states.syncVersion(game, id) != null) changed = true
        }
        if (changed) throw IOException("Local save states changed during synchronization")
    }

    // Core data (memory cards, NAND, PSP SAVEDATA) --------------------------------------------

    /** Ends the recorded session: what changed in the save folder since it began is that game's. */
    private suspend fun finishCoreSession(serverKey: String): String? = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        val check = { context.ensureActive(); checkRommDataInterrupted() }
        check()
        val sessionFile = coreSessionFile(serverKey)
        val session = readCoreSession(serverKey, check) ?: return@withContext null
        val root = storage.remoteSavesDirectory(serverKey)
        val mirror = readCore(serverKey, session.saveKey, check)
            ?: throw IOException("Missing core data ownership for previous session")
        val changed = RommCoreData.changed(session.files, RommCoreData.scan(root, check))
        val next = mirror.copy(files = mirror.files + changed)
        if (next != mirror) writeCore(serverKey, session.saveKey, next, check)
        check()
        if (!sessionFile.delete()) throw IOException("Cannot finalize core data session")
        session.saveKey
    }

    /** Records the save folder as [game] starts. */
    private suspend fun beginCoreSession(game: PreparedGame, coreId: String) = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        val check = { context.ensureActive(); checkRommDataInterrupted() }
        check()
        val ref = game.remote ?: return@withContext
        val files = RommCoreData.scan(storage.remoteSavesDirectory(ref.serverKey), check)
        val existing = readCore(ref.serverKey, game.saveKey, check)
        val mirror = existing ?: RommCoreMirror(ref.romId, coreId)
        if (existing == null || mirror.coreId != coreId || mirror.romId != ref.romId) {
            writeCore(ref.serverKey, game.saveKey, mirror.copy(romId = ref.romId, coreId = coreId), check)
        }
        writeCoreRecord(coreSessionFile(ref.serverKey), RommCoreSession.serializer(),
            RommCoreSession(game.saveKey, files), check)
    }

    /** Before the core starts: files from the game's archive on the server where they are newer. */
    private suspend fun pullCoreData(account: RommAccount, game: PreparedGame, coreId: String, saves: List<RommAsset>) {
        val ref = game.remote ?: return
        val remote = saves.filter { RommCoreData.isBundle(it.fileName) }
            .maxByOrNull { RommLibrary.parseInstant(it.updatedAt) ?: 0L } ?: return
        val known = coreLock.withLock {
            withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                readCore(ref.serverKey, game.saveKey) { context.ensureActive(); checkRommDataInterrupted() }
            }
        }?.entry
        if (known != null && known.serverId == remote.id && known.updatedAt == remote.updatedAt) return
        val bytes = client.assetBytes(account, remote.downloadPath ?: "/api/saves/${remote.id}/content",
            RommCoreData.MAX_BUNDLE_BYTES)
        coreLock.withLock {
            withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                val check = { context.ensureActive(); checkRommDataInterrupted() }
                check()
                val root = storage.remoteSavesDirectory(ref.serverKey)
                val mirror = readCore(ref.serverKey, game.saveKey, check) ?: RommCoreMirror(ref.romId, coreId)
                val unpacked = RommCoreData.unpack(bytes, root, client.json, mirror.files, check)
                val files = mirror.files + unpacked.paths
                // Files only this device has, or has newer, still have to go up.
                val localOnly = RommCoreData.present(root, files - unpacked.paths, check).isNotEmpty()
                val local = if (unpacked.keptNewer || localOnly) "" else RommCoreData.digest(root, files, check)
                writeCore(ref.serverKey, game.saveKey, mirror.copy(files = files,
                    entry = RommMirrorEntry(remote.id, remote.fileName, remote.updatedAt, local)), check)
            }
        }
    }

    /** Sends a game's core data as one archive when it changed since the last match. */
    private suspend fun pushCoreData(account: RommAccount, serverKey: String, saveKey: String) {
        class Packed(val romId: Long, val coreId: String, val bytes: ByteArray, val digest: String)
        val packed = coreLock.withLock {
            withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                val check = { context.ensureActive(); checkRommDataInterrupted() }
                check()
                var mirror = readCore(serverKey, saveKey, check) ?: return@withContext null
                val root = storage.remoteSavesDirectory(serverKey)
                val session = readCoreSession(serverKey, check)
                if (session?.saveKey == saveKey) {
                    mirror = mirror.copy(files = mirror.files + RommCoreData.changed(session.files, RommCoreData.scan(root, check)))
                }
                val present = RommCoreData.present(root, mirror.files, check)
                mirror = mirror.copy(files = present)
                writeCore(serverKey, saveKey, mirror, check)
                if (present.isEmpty()) return@withContext null
                val digest = RommCoreData.digest(root, present, check)
                if (mirror.entry?.local == digest) return@withContext null
                val bytes = RommCoreData.pack(root, present, client.json, check)
                    ?: throw IOException("Core data exceeds the upload budget")
                if (RommCoreData.digest(root, present, check) != digest)
                    throw IOException("Core data changed during upload preparation")
                Packed(mirror.romId, mirror.coreId, bytes, digest)
            }
        } ?: return
        val emulator = packed.coreId.takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) } ?: "ambient-tv"
        val uploaded = client.uploadSave(account, packed.romId, emulator, RommCoreData.FILE_NAME, packed.bytes)
        coreLock.withLock {
            withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                val check = { context.ensureActive(); checkRommDataInterrupted() }
                check()
                val mirror = readCore(serverKey, saveKey, check) ?: return@withContext
                if (mirror.romId != packed.romId || mirror.coreId != packed.coreId) return@withContext
                writeCore(serverKey, saveKey, mirror.copy(
                    entry = RommMirrorEntry(uploaded.id, uploaded.fileName, uploaded.updatedAt, packed.digest)), check)
            }
        }
    }

    private fun coreRecordFile(serverKey: String, name: String): File {
        val root = storage.remoteRoot(serverKey)
        java.nio.file.Files.createDirectories(root.toPath())
        return rommDataPath(rommDataRoot(root), "mirror/$name").toFile()
    }

    private fun coreMirrorFile(serverKey: String, saveKey: String) =
        coreRecordFile(serverKey, "${rommCoreSaveKey(saveKey)}.core.json")

    private fun coreSessionFile(serverKey: String) = coreRecordFile(serverKey, "session.json")

    private fun validateCorePaths(paths: Collection<String>) {
        if (paths.size > RommCoreData.MAX_FILES || paths.any { !RommCoreData.tracked(it) })
            throw IOException("Invalid core data ownership paths")
    }

    private fun readCoreSession(serverKey: String, check: () -> Unit): RommCoreSession? =
        readCoreRecord(coreSessionFile(serverKey), RommCoreSession.serializer(), check)?.also {
            rommCoreSaveKey(it.saveKey)
            validateCorePaths(it.files.keys)
        }

    private fun readCore(serverKey: String, saveKey: String, check: () -> Unit = ::checkRommDataInterrupted): RommCoreMirror? =
        readCoreRecord(coreMirrorFile(serverKey, saveKey), RommCoreMirror.serializer(), check)?.also {
            validateCorePaths(it.files)
        }

    private fun writeCore(serverKey: String, saveKey: String, mirror: RommCoreMirror, check: () -> Unit) {
        validateCorePaths(mirror.files)
        writeCoreRecord(coreMirrorFile(serverKey, saveKey), RommCoreMirror.serializer(), mirror, check)
    }

    private fun <T> readCoreRecord(file: File, serializer: kotlinx.serialization.KSerializer<T>, check: () -> Unit): T? {
        val text = readRommCoreRecord(file, check = check) ?: return null
        return try {
            client.json.decodeFromString(serializer, text).also { check() }
        } catch (error: kotlinx.serialization.SerializationException) {
            throw IOException("Invalid core data ownership record", error)
        }
    }

    private fun <T> writeCoreRecord(file: File, serializer: kotlinx.serialization.KSerializer<T>, value: T, check: () -> Unit) {
        check()
        writeRommCoreRecord(file, client.json.encodeToString(serializer, value).toByteArray(), check)
    }

    // Files -------------------------------------------------------------------------------------

    private fun lock(game: PreparedGame) = locks.getOrPut(game.saveKey) { Mutex() }

    private fun recentlyUnreachable(serverKey: String): Boolean =
        unreachable[serverKey]?.let { System.currentTimeMillis() - it < UNREACHABLE_SKIP_MS } == true

    private fun setState(game: PreparedGame, state: RommSyncState) = sync.update { it + (game.saveKey to state) }

    private fun mirrorFile(game: PreparedGame): File {
        val ref = requireNotNull(game.remote)
        val directory = File(storage.remoteRoot(ref.serverKey), "mirror")
        val path = directory.toPath()
        val noFollow = java.nio.file.LinkOption.NOFOLLOW_LINKS
        if (!java.nio.file.Files.notExists(path, noFollow) &&
            !java.nio.file.Files.isDirectory(path, noFollow))
            throw IOException("Unsafe save mirror directory")
        return File(directory, "${rommCoreSaveKey(game.saveKey)}.json")
    }

    private val mirrorJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    private suspend fun readMirror(game: PreparedGame): RommMirror = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        context.ensureActive()
        val file = mirrorFile(game)
        if (java.nio.file.Files.notExists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            return@withContext RommMirror()
        val bytes = storage.read(file, MAX_ROMM_SAVE_MIRROR_BYTES.toLong())
            ?: throw IOException("Unreadable save mirror")
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        validateRommSaveJson(text) { context.ensureActive() }
        val mirror = mirrorJson.decodeFromString(RommMirror.serializer(), text)
        validateRommSaveMirror(mirror) { context.ensureActive() }
        mirror
    }

    private suspend fun writeMirror(game: PreparedGame, mirror: RommMirror) = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        validateRommSaveMirror(mirror) { context.ensureActive() }
        val bytes = mirrorJson.encodeToString(RommMirror.serializer(), mirror).toByteArray()
        if (bytes.size > MAX_ROMM_SAVE_MIRROR_BYTES) throw IOException("Save mirror exceeds size limit")
        context.ensureActive()
        storage.write(mirrorFile(game), bytes)
    }

    private fun stamp(file: File) = "${file.length()}:${file.lastModified()}"

    companion object {
        const val SOURCE_NAME = "RomM"
        private const val FIRMWARE_MANIFEST = ".romm-firmware.json"
        private const val UPLOAD_DELAY_MS = 1_500L
        /** One failed answer covers the rest of a game start, not later attempts. */
        private const val UNREACHABLE_SKIP_MS = 60_000L
        private val RETRY_DELAYS_MS = longArrayOf(30_000L, 120_000L, 600_000L)
        private const val MAX_SRAM_BYTES = 32L * 1024 * 1024
        private const val MAX_SCREENSHOT_BYTES = 8L * 1024 * 1024
    }
}

/** File names that come from the server and must stay plain names in this device's folders. */
internal object RommFiles {
    fun safeName(name: String): String? {
        val plain = name.substringAfterLast('/').substringAfterLast('\\').trim()
        if (plain.isEmpty() || plain == "." || plain == ".." || plain.startsWith(".") || plain.length > 200) return null
        if (plain.any { it.isISOControl() || it in "\\/:*?\"<>|" }) return null
        return plain
    }

    fun isSram(name: String): Boolean = GameSystems.extension(name) in setOf("srm", "sav")
}
