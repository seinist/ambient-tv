package com.ambient.tv.games

import android.graphics.Bitmap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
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
)

/**
 * Save states on this device, per game: `<id>.state`, `<id>.jpg` (screenshot) and `<id>.json`.
 * The layout keeps one directory per game so a server (RomM) can later mirror it.
 */
@Singleton
class GameStateStore @Inject constructor(private val storage: GameStorage) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun validIdentity(entry: GameStateEntry): Boolean = when (entry.kind) {
        GameStateKind.AUTO -> entry.id == "auto"
        GameStateKind.UNDO -> entry.id == "undo"
        GameStateKind.MANUAL -> entry.id.length in 2..20 && entry.id[0] == 'm' &&
            entry.id.substring(1).all { it in '0'..'9' } && entry.id.substring(1).toLongOrNull() != null
    }

    private fun metadataBytes(entry: GameStateEntry): ByteArray {
        require(validIdentity(entry)) { "Invalid state id for slot kind" }
        return json.encodeToString(GameStateEntry.serializer(), entry).toByteArray().also {
            require(it.size.toLong() <= MAX_METADATA_BYTES) { "Save state metadata exceeds limit" }
        }
    }

    @Synchronized fun list(game: PreparedGame): List<GameStateEntry> {
        val directory = storage.statesDirectory(game)
        val entries = mutableListOf<GameStateEntry>()
        Files.newDirectoryStream(directory.toPath()).use { files ->
            var visited = 0
            for (path in files) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("State listing interrupted")
                if (++visited > MAX_DIRECTORY_ENTRIES) throw IOException("Save state directory exceeds entry limit")
                val meta = path.toFile()
                if (!meta.name.endsWith(".json")) continue
                val bytes = storage.read(meta, MAX_METADATA_BYTES) ?: continue
                val entry = runCatching {
                    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
                    json.decodeFromString<GameStateEntry>(text)
                }.getOrNull() ?: continue
                if (!validIdentity(entry) || meta.name != "${entry.id}.json") continue
                val state = storage.stat(File(directory, "${entry.id}.state")) ?: continue
                if (state.size() !in 1..MAX_STATE_BYTES) continue
                entries.add(entry)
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

    fun entry(game: PreparedGame, kind: GameStateKind): GameStateEntry? = list(game).firstOrNull { it.kind == kind }

    private fun currentEntry(game: PreparedGame, entry: GameStateEntry): GameStateEntry? =
        list(game).firstOrNull { it.id == entry.id && it.kind == entry.kind && it.createdAt == entry.createdAt &&
            it.coreId == entry.coreId && it.coreStamp == entry.coreStamp }

    @Synchronized fun read(game: PreparedGame, entry: GameStateEntry): ByteArray? {
        // AUTO/UNDO slots may have been replaced by a checkpoint or RomM sync.
        if (currentEntry(game, entry) == null) return null
        val state = File(storage.statesDirectory(game), "${entry.id}.state")
        // Old states are untrusted local files. Never allocate an arbitrarily large ByteArray.
        return storage.read(state, MAX_STATE_BYTES)
    }

    fun screenshot(game: PreparedGame, entry: GameStateEntry): File? {
        if (!validIdentity(entry)) return null
        val file = File(storage.statesDirectory(game), "${entry.id}.jpg")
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
        val previous = list(game).firstOrNull { it.kind == kind }
        if (kind != GameStateKind.MANUAL && previous != null &&
            (previous.coreId != coreId || previous.coreStamp != coreStamp)) {
            val previousBytes = read(game, previous)
                ?: throw java.io.IOException("Cannot preserve incompatible checkpoint")
            val archived = previous.copy(id = manualId(directory, previous.createdAt),
                kind = GameStateKind.MANUAL, number = nextManualNumber(list(game)))
            put(game, archived, previousBytes, screenshot(game, previous)?.let { storage.read(it) })
        }
        val existing = list(game)
        // Two requests can share a millisecond. Never replace an earlier manual save.
        val entry = when (kind) {
            GameStateKind.MANUAL -> GameStateEntry(
                id = manualId(directory, now), kind = kind, createdAt = now, coreId = coreId, coreStamp = coreStamp,
                number = nextManualNumber(existing),
            )
            else -> GameStateEntry(kind.name.lowercase(), kind, now, coreId, coreStamp)
        }
        val metadata = metadataBytes(entry)
        val binary = File(directory, "${entry.id}.state")
        val image = File(directory, "${entry.id}.jpg")
        storage.preflightWrite(binary, image, File(directory, "${entry.id}.json"))
        storage.write(binary, bytes)
        if (screenshot != null) runCatching {
            val encoded = java.io.ByteArrayOutputStream().use { output ->
                check(screenshot.compress(Bitmap.CompressFormat.JPEG, 85, output))
                output.toByteArray()
            }
            storage.write(image, encoded)
        }.onFailure { image.delete() } else image.delete()
        storage.write(File(directory, "${entry.id}.json"), metadata)
        // Oldest manual states go once there are too many.
        existing.filter { it.kind == GameStateKind.MANUAL }
            .sortedWith(compareByDescending<GameStateEntry> { it.createdAt }.thenByDescending { it.number })
            .drop(MAX_MANUAL - 1).takeIf { kind == GameStateKind.MANUAL }?.forEach { delete(game, it) }
        return entry
    }

    /** Preserve a rejected automatic state before subsequent progress replaces its slot. */
    @Synchronized fun archiveAutomatic(game: PreparedGame, expected: ByteArray): Boolean {
        val current = entry(game, GameStateKind.AUTO) ?: return true
        val bytes = read(game, current) ?: return false
        if (!bytes.contentEquals(expected)) return false
        val existing = list(game)
        val directory = storage.statesDirectory(game)
        val archived = current.copy(id = manualId(directory, current.createdAt),
            kind = GameStateKind.MANUAL, number = nextManualNumber(existing))
        put(game, archived, bytes, screenshot(game, current)?.let { storage.read(it) })
        // The rejected slot is now a durable manual checkpoint, not a repeatedly retried AUTO.
        delete(game, current)
        return true
    }

    /**
     * Stores a state exactly as a server (RomM) holds it: same id and metadata, no renumbering or
     * pruning. Used to mirror the server's states into this device's working copy.
     */
    @Synchronized fun put(game: PreparedGame, entry: GameStateEntry, bytes: ByteArray, screenshotJpeg: ByteArray?) {
        require(bytes.isNotEmpty() && bytes.size.toLong() <= MAX_STATE_BYTES) { "Save state exceeds the memory safety limit" }
        val metadata = metadataBytes(entry)
        require(screenshotJpeg == null || screenshotJpeg.size.toLong() <= MAX_STATE_BYTES) { "Save screenshot exceeds limit" }
        val directory = storage.statesDirectory(game)
        val binary = File(directory, "${entry.id}.state")
        val image = File(directory, "${entry.id}.jpg")
        storage.preflightWrite(binary, image, File(directory, "${entry.id}.json"))
        storage.write(binary, bytes)
        if (screenshotJpeg != null && screenshotJpeg.isNotEmpty()) storage.write(image, screenshotJpeg) else image.delete()
        storage.write(File(directory, "${entry.id}.json"), metadata)
    }

    /** Size and date of the files behind [entry], to tell whether it changed since it was mirrored. */
    @Synchronized fun stamp(game: PreparedGame, entry: GameStateEntry): String {
        require(validIdentity(entry)) { "Invalid state id for slot kind" }
        val directory = storage.statesDirectory(game)
        return listOf("state", "jpg", "json").joinToString("|") { extension ->
            val attrs = storage.stat(File(directory, "${entry.id}.$extension"))
            if (attrs == null) "0:0" else "${attrs.size()}:${attrs.lastModifiedTime().toMillis()}"
        }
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
        listOf("state", "jpg", "json").forEach { File(directory, "${entry.id}.$it").delete() }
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
        fun coreStamp(core: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            core.inputStream().buffered(256 * 1024).use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return "sha256:" + digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** Same emulator may attempt a persisted load; only retro_unserialize knows its format. */
        fun compatible(entry: GameStateEntry, coreId: String): Boolean =
            coreId.isNotBlank() && entry.coreId == coreId
    }
}
