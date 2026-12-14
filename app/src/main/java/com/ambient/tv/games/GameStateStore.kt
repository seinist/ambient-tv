package com.ambient.tv.games

import android.graphics.Bitmap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import javax.inject.Inject
import javax.inject.Singleton

/** How a save state came about. Stored by name. */
enum class GameStateKind {
    /** Written when leaving the game; the next start continues from it. */
    AUTO,
    /** The moment before a state was loaded, so loading can be undone. */
    UNDO,
    /** Saved by the user. */
    MANUAL,
}

/**
 * One save state: the core's serialized state, a screenshot and when/with which core it was made.
 * [coreStamp] records build provenance, not a save-format version. The core validates the bytes.
 */
@Serializable
data class GameStateEntry(
    val id: String,
    val kind: GameStateKind,
    val createdAt: Long,
    val coreId: String,
    val coreStamp: String,
    val number: Int = 0,
    /** Optional user label; old metadata remains readable without it. */
    val label: String? = null,
    /** Local slot generation, not part of RomM's portable state filename. */
    val localRevision: String? = null,
)

/** Renaming preserves identity; replacing or importing a slot creates a new local generation. */
internal fun GameStateEntry.sameSlotRevision(other: GameStateEntry): Boolean =
    id == other.id && kind == other.kind && createdAt == other.createdAt &&
        coreId == other.coreId && coreStamp == other.coreStamp && localRevision == other.localRevision

private fun newStateRevision(): String = java.util.UUID.randomUUID().toString().replace("-", "")

/** One observed local state version, including rename metadata and the mirror stamp. */
internal data class GameStateSyncVersion(val entry: GameStateEntry, val stamp: String)
internal data class GameStateSyncPayload(val version: GameStateSyncVersion, val bytes: ByteArray, val preview: ByteArray?)

/**
 * Save states on this device, per game: `<id>.state`, `<id>.jpg` (screenshot) and `<id>.json`.
 * The layout keeps one directory per game so a server (RomM) can later mirror it.
 */
@Singleton
class GameStateStore @Inject constructor(private val storage: GameStorage) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun validIdentity(entry: GameStateEntry): Boolean =
        (entry.localRevision == null || (entry.localRevision.length == 32 &&
            entry.localRevision.all { it in '0'..'9' || it in 'a'..'f' })) && when (entry.kind) {
            GameStateKind.AUTO -> entry.id == "auto"
            GameStateKind.UNDO -> entry.id == "undo"
            GameStateKind.MANUAL -> entry.id.startsWith('m') && validGameStateSlotId(entry.id)
        }

    private fun metadataBytes(entry: GameStateEntry): ByteArray {
        require(validIdentity(entry)) { "Invalid state id for slot kind" }
        return json.encodeToString(GameStateEntry.serializer(), entry).toByteArray().also {
            require(it.size.toLong() <= MAX_METADATA_BYTES) { "Save state metadata exceeds limit" }
        }
    }

    @Synchronized fun list(game: PreparedGame): List<GameStateEntry> {
        val directory = storage.statesDirectory(game)
        GameStateSlotTransaction.recoverAll(directory)
        val entries = mutableListOf<GameStateEntry>()
        Files.newDirectoryStream(directory.toPath()).use { files ->
            var visited = 0
            for (path in files) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("State listing interrupted")
                if (++visited > MAX_DIRECTORY_ENTRIES) throw IOException("Save state directory exceeds entry limit")
                val name = path.fileName.toString()
                if (!name.endsWith(".json")) continue
                val id = name.removeSuffix(".json")
                if (!validGameStateSlotId(id)) continue
                readSlot(directory, id)?.let(entries::add)
            }
        }
        return entries.sortedWith(compareBy<GameStateEntry> { it.kind.ordinal }.thenByDescending { it.createdAt }.thenByDescending { it.number })
    }

    /** Do not overwrite orphaned metadata/screenshots, including symlinks or dangling links. */
    private fun manualId(directory: File, preferred: Long): String {
        var time = preferred.coerceAtLeast(0)
        repeat(MAX_DIRECTORY_ENTRIES) {
            val id = "m$time"
            if (listOf("state", "jpg", "json").all { Files.notExists(File(directory, "$id.$it").toPath(), NOFOLLOW_LINKS) })
                return id
            if (time == Long.MAX_VALUE) throw IOException("No free manual save state id")
            time++
        }
        throw IOException("No free manual save state id")
    }

    private fun nextManualNumber(entries: List<GameStateEntry>): Int =
        Math.addExact((entries.filter { it.kind == GameStateKind.MANUAL }.maxOfOrNull { it.number } ?: 0).coerceAtLeast(0), 1)

    fun latestManual(game: PreparedGame): GameStateEntry? =
        list(game).filter { it.kind == GameStateKind.MANUAL }.maxWithOrNull(compareBy<GameStateEntry> { it.createdAt }.thenBy { it.number })

    /** Shared exact-slot validation for both enumeration and individual operations. */
    private fun readSlot(directory: File, id: String): GameStateEntry? {
        checkGameStateInterrupted()
        if (!validGameStateSlotId(id)) return null
        val bytes = storage.read(File(directory, "$id.json"), MAX_METADATA_BYTES) ?: return null
        val entry = runCatching {
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            json.decodeFromString<GameStateEntry>(text)
        }.getOrNull() ?: return null
        if (!validIdentity(entry) || entry.id != id) return null
        val state = storage.stat(File(directory, "$id.state")) ?: return null
        checkGameStateInterrupted()
        return entry.takeIf { state.size() in 1..MAX_STATE_BYTES }
    }

    private fun recoveredSlot(directory: File, id: String): GameStateEntry? {
        if (!validGameStateSlotId(id)) return null
        GameStateSlotTransaction(directory, id).recover()
        return readSlot(directory, id)
    }

    @Synchronized fun entry(game: PreparedGame, kind: GameStateKind): GameStateEntry? =
        when (kind) {
            GameStateKind.MANUAL -> list(game).firstOrNull { it.kind == kind }
            GameStateKind.AUTO -> recoveredSlot(storage.statesDirectory(game), "auto")
            GameStateKind.UNDO -> recoveredSlot(storage.statesDirectory(game), "undo")
        }

    private fun currentEntry(game: PreparedGame, entry: GameStateEntry): GameStateEntry? {
        if (!validIdentity(entry)) return null
        return recoveredSlot(storage.statesDirectory(game), entry.id)?.takeIf { it.sameSlotRevision(entry) }
    }

    @Synchronized fun read(game: PreparedGame, entry: GameStateEntry): ByteArray? {
        // AUTO/UNDO slots may have been replaced by a checkpoint or RomM sync.
        if (currentEntry(game, entry) == null) return null
        val state = File(storage.statesDirectory(game), "${entry.id}.state")
        // Old states are untrusted local files. Never allocate an arbitrarily large ByteArray.
        return storage.read(state, MAX_STATE_BYTES)
    }

    @Synchronized fun screenshot(game: PreparedGame, entry: GameStateEntry): File? {
        if (currentEntry(game, entry) == null) return null
        val directory = storage.statesDirectory(game)
        val file = File(directory, "${entry.id}.jpg")
        val size = storage.stat(file)?.size() ?: return null
        return file.takeIf { size in 1..MAX_STATE_BYTES }
    }

    /** Saves [bytes]; AUTO and UNDO replace their previous state, MANUAL adds a numbered one. */
    @Synchronized fun save(
        game: PreparedGame,
        kind: GameStateKind,
        bytes: ByteArray,
        screenshot: Bitmap?,
        coreStamp: String,
        now: Long = System.currentTimeMillis(),
        coreId: String = game.system.core.id,
    ): GameStateEntry {
        require(bytes.isNotEmpty() && bytes.size.toLong() <= MAX_STATE_BYTES) {
            "Save state exceeds the memory safety limit"
        }
        val directory = storage.statesDirectory(game)
        // A shared slot must not discard the only checkpoint of another binary.
        // Frequent AUTO/UNDO replacements need only their own slot. Enumerate manual
        // saves only when allocating a numbered state or preserving an incompatible build.
        val existing = if (kind == GameStateKind.MANUAL) list(game) else emptyList()
        val previous = if (kind == GameStateKind.MANUAL) null else entry(game, kind)
        if (previous != null && (previous.coreId != coreId || previous.coreStamp != coreStamp)) {
            val previousBytes = read(game, previous)
                ?: throw java.io.IOException("Cannot preserve incompatible checkpoint")
            // Recovery may restore an apparently free manual ID; enumerate before choosing it.
            val manualInventory = list(game)
            val archived = previous.copy(id = manualId(directory, previous.createdAt),
                kind = GameStateKind.MANUAL, number = nextManualNumber(manualInventory), localRevision = newStateRevision())
            put(game, archived, previousBytes, screenshot(game, previous)?.let { storage.read(it) })
        }
        // Two requests can share a millisecond. Never replace an earlier manual save.
        val entry = when (kind) {
            GameStateKind.MANUAL -> GameStateEntry(
                id = manualId(directory, now), kind = kind, createdAt = now, coreId = coreId, coreStamp = coreStamp,
                number = nextManualNumber(existing),
            )
            else -> GameStateEntry(kind.name.lowercase(), kind, now, coreId, coreStamp)
        }.copy(localRevision = newStateRevision())
        val encoded = screenshot?.let { bitmap ->
            encodeGameStatePreview(MAX_STATE_BYTES.toInt()) { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)
            }
        }
        checkGameStateInterrupted()
        put(game, entry, bytes, encoded)
        // Oldest manual states go once there are too many.
        existing.filter { it.kind == GameStateKind.MANUAL }
            .sortedWith(compareByDescending<GameStateEntry> { it.createdAt }.thenByDescending { it.number })
            .drop(MAX_MANUAL - 1).takeIf { kind == GameStateKind.MANUAL }?.forEach { delete(game, it) }
        return entry
    }

    /**
     * Fresh start is a store-level operation: do not interleave an import, reset or another
     * save between reading AUTO, preserving UNDO and conditionally retiring AUTO.
     * A cancelled/failed move may leave both copies, but never deletes the only valid copy.
     */
    @Synchronized internal fun prepareFreshStart(
        game: PreparedGame, coreId: String, checkActive: () -> Unit = {},
    ) {
        checkActive()
        val version = syncVersion(game, "auto") ?: return
        val current = version.entry
        if (!compatible(current, coreId)) return
        val bytes = read(game, current) ?: throw IOException("Cannot preserve automatic checkpoint")
        checkActive()
        if (syncVersion(game, "auto") != version) throw IOException("Automatic checkpoint changed")
        save(game, GameStateKind.UNDO, bytes, null, current.coreStamp, coreId = current.coreId)
        checkActive()
        if (!deleteIfUnchanged(game, version)) throw IOException("Automatic checkpoint changed")
    }

    /** Preserve a rejected automatic state before subsequent progress replaces its slot. */
    @Synchronized fun archiveAutomatic(game: PreparedGame, expected: ByteArray): Boolean {
        val current = entry(game, GameStateKind.AUTO) ?: return true
        val bytes = read(game, current) ?: return false
        if (!bytes.contentEquals(expected)) return false
        val existing = list(game)
        val directory = storage.statesDirectory(game)
        val archived = current.copy(id = manualId(directory, current.createdAt),
            kind = GameStateKind.MANUAL, number = nextManualNumber(existing), localRevision = newStateRevision())
        put(game, archived, bytes, screenshot(game, current)?.let { storage.read(it) })
        // The rejected slot is now a durable manual checkpoint, not a repeatedly retried AUTO.
        delete(game, current)
        return true
    }

    /**
     * Stores the supplied local slot and metadata without renumbering or pruning.
     * Portable RomM imports use putImported to allocate a fresh local revision.
     */
    @Synchronized fun put(game: PreparedGame, entry: GameStateEntry, bytes: ByteArray, screenshotJpeg: ByteArray?) {
        require(bytes.isNotEmpty() && bytes.size.toLong() <= MAX_STATE_BYTES) { "Save state exceeds the memory safety limit" }
        val metadata = metadataBytes(entry)
        require(screenshotJpeg == null || screenshotJpeg.size.toLong() <= MAX_STATE_BYTES) { "Save screenshot exceeds limit" }
        val directory = storage.statesDirectory(game)
        val transaction = GameStateSlotTransaction(directory, entry.id)
        transaction.recover()
        storage.preflightWrite(*listOf("state", "jpg", "json").map { File(directory, "${entry.id}.$it") }.toTypedArray())
        transaction.replace(bytes, screenshotJpeg, metadata)
    }

    /** Preserve portable metadata but distinguish each observed import from an old local handle. */
    @Synchronized internal fun putImported(
        game: PreparedGame, entry: GameStateEntry, bytes: ByteArray, screenshotJpeg: ByteArray?,
    ): GameStateEntry = entry.copy(localRevision = newStateRevision()).also {
        put(game, it, bytes, screenshotJpeg)
    }

    /** Null proves an absent slot, not a malformed or unreadable local save. */
    @Synchronized internal fun syncVersion(game: PreparedGame, id: String): GameStateSyncVersion? {
        require(validGameStateSlotId(id))
        val directory = storage.statesDirectory(game)
        val current = recoveredSlot(directory, id)
        if (current == null) {
            if (listOf("state", "jpg", "json").any {
                    !Files.notExists(File(directory, "$id.$it").toPath(), NOFOLLOW_LINKS)
                }) throw IOException("Unreadable local save state slot")
            return null
        }
        return GameStateSyncVersion(current, stamp(game, current))
    }

    /** Read metadata, state bytes and preview under the same store lock, never across a suspension. */
    @Synchronized internal fun syncPayload(game: PreparedGame, expected: GameStateSyncVersion): GameStateSyncPayload? {
        if (syncVersion(game, expected.entry.id) != expected) return null
        val bytes = read(game, expected.entry) ?: throw IOException("Unreadable local save state")
        val preview = screenshot(game, expected.entry)?.let { storage.read(it) }
        if (syncVersion(game, expected.entry.id) != expected) return null
        return GameStateSyncPayload(expected, bytes, preview)
    }

    /** A local save/rename/delete during a network download wins over that stale download. */
    @Synchronized internal fun importIfUnchanged(
        game: PreparedGame, expected: GameStateSyncVersion?, entry: GameStateEntry,
        bytes: ByteArray, preview: ByteArray?,
    ): GameStateSyncVersion? {
        if (syncVersion(game, entry.id) != expected) return null
        val imported = putImported(game, entry, bytes, preview)
        return checkNotNull(syncVersion(game, imported.id))
    }

    /** Never delete a replacement or a renamed local slot based on an older inventory. */
    @Synchronized internal fun deleteIfUnchanged(game: PreparedGame, expected: GameStateSyncVersion): Boolean {
        if (syncVersion(game, expected.entry.id) != expected) return false
        delete(game, expected.entry)
        return true
    }

    /** Size/date and optional local generation tell whether a mirrored slot changed. */
    @Synchronized fun stamp(game: PreparedGame, entry: GameStateEntry): String {
        require(validIdentity(entry)) { "Invalid state id for slot kind" }
        val directory = storage.statesDirectory(game)
        GameStateSlotTransaction(directory, entry.id).recover()
        val fileStamp = listOf("state", "jpg", "json").joinToString("|") { extension ->
            val attrs = storage.stat(File(directory, "${entry.id}.$extension"))
            if (attrs == null) "0:0" else "${attrs.size()}:${attrs.lastModifiedTime().toMillis()}"
        }
        return entry.localRevision?.let { revision ->
            // Renames do not change slot generation, and equal-size labels can share an mtime.
            // Include the label's actual bytes in the sync identity without changing legacy stamps.
            val metadata = (entry.number.toString() + ":" + (entry.label?.let { "1:$it" } ?: "0"))
                .toByteArray(Charsets.UTF_8)
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(metadata)
                .joinToString("") { "%02x".format(it) }
            "$fileStamp|$revision|$digest"
        } ?: fileStamp
    }

    /** Renaming changes metadata only; binary state, preview, timestamp and compatibility stay intact. */
    @Synchronized fun rename(game: PreparedGame, entry: GameStateEntry, label: String): GameStateEntry {
        val normalized = label.trim().takeIf(String::isNotEmpty)
        require(label.length <= MAX_LABEL && label.none(Char::isISOControl))
        val current = currentEntry(game, entry)
            ?: throw java.io.FileNotFoundException("Save state no longer exists or was replaced")
        val renamed = current.copy(label = normalized)
        storage.write(File(storage.statesDirectory(game), "${entry.id}.json"),
            metadataBytes(renamed))
        return renamed
    }

    @Synchronized fun delete(game: PreparedGame, entry: GameStateEntry) {
        if (currentEntry(game, entry) == null) return
        val directory = storage.statesDirectory(game)
        GameStateSlotTransaction(directory, entry.id).delete()
    }

    companion object {
        const val MAX_MANUAL = 50
        const val MAX_LABEL = 80
        private const val MAX_DIRECTORY_ENTRIES = 20_000
        private const val MAX_METADATA_BYTES = 64L * 1024
        /** Includes native serialization plus the JVM buffer; keep memory use safe on Android TV. */
        const val MAX_STATE_BYTES = 64L * 1024 * 1024

        /** Identifies a core build by size and date of its file. */
        fun legacyCoreStamp(core: File): String = "${core.length()}:${core.lastModified()}"

        /** Stable across devices and installations of the same binary, unlike file mtime. */
        fun coreStamp(core: File): String = gameStateCoreStamp(core)

        /** Same emulator may attempt a persisted load; only retro_unserialize knows its format. */
        fun compatible(entry: GameStateEntry, coreId: String): Boolean =
            coreId.isNotBlank() && entry.coreId == coreId
    }
}
