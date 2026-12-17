package com.ambient.tv.games

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Where games keep their data: BIOS files, in-game saves (SRAM) and save states. */
@Singleton
class GameStorage @Inject constructor(@ApplicationContext private val context: Context) {
    private val root: File get() = File(context.filesDir, "games")
    private val files by lazy { GameSaveFileIO(context.filesDir) }

    private fun saveKey(game: PreparedGame): String = game.saveKey.also {
        // Preserve existing opaque save namespaces; only reject unsafe path components.
        require(it.isNotEmpty() && it.length <= 200 && it != "." && it != ".." &&
            it.none { c -> c == '/' || c == '\\' || c.isISOControl() }) { "Invalid game save key" }
    }

    /** RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY: BIOS and core data. */
    val systemDirectory: File get() = files.directory(File(root, "system"))

    /** RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY for cores that write their own files. */
    val savesDirectory: File get() = files.directory(File(root, "saves"))

    /**
     * A RomM game keeps its data apart from the local games, per server: firmware comes from the
     * server's platform, saves and states are mirrored to the server (see RommGameData).
     */
    fun remoteRoot(serverKey: String): File {
        require(com.ambient.tv.romm.RommKeys.validServerKey(serverKey)) { "Invalid server key" }
        return files.directory(File(context.filesDir, "romm/$serverKey"))
    }

    /** RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY for [game]: the shared one, or its RomM server's. */
    fun systemDirectory(game: PreparedGame): File =
        game.remote?.let { files.directory(File(remoteRoot(it.serverKey), "system")) } ?: systemDirectory

    /** RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY for [game]. */
    fun savesDirectory(game: PreparedGame): File =
        game.remote?.let { remoteSavesDirectory(it.serverKey) } ?: savesDirectory

    /** The save folder the cores get for every game of one RomM server. */
    fun remoteSavesDirectory(serverKey: String): File = files.directory(File(remoteRoot(serverKey), "saves"))

    /** Save states of one game (see GameStateStore). */
    fun statesDirectory(game: PreparedGame): File {
        val key = saveKey(game)
        return files.directory(game.remote?.let { File(remoteRoot(it.serverKey), "states/$key") }
            ?: File(root, "states/$key"))
    }

    fun sramFile(game: PreparedGame): File = File(savesDirectory(game), "${saveKey(game)}.srm")

    /**
     * A file below the shared save folder for core-managed data (memory cards and the like), taken
     * over from another frontend; its folders are created with the same safety checks as saves.
     */
    fun sharedSaveFile(relative: String): File {
        val parts = relative.replace('\\', '/').split('/').filter(String::isNotEmpty)
        require(parts.isNotEmpty() && parts.size <= 8 && parts.none { it == "." || it == ".." || it.length > 200 ||
            it.any { c -> c.isISOControl() || c == ':' } }) { "Invalid save path" }
        val parent = parts.dropLast(1).fold(savesDirectory) { directory, name -> files.directory(File(directory, name)) }
        return File(parent, parts.last())
    }

    fun read(file: File, maxBytes: Long = GameSaveFileIO.MAX_BYTES): ByteArray? = files.read(file, maxBytes)

    internal fun stat(file: File) = files.stat(file)

    internal fun statStrict(file: File) = files.statStrict(file)

    internal fun matches(file: File, expected: java.nio.file.attribute.BasicFileAttributes?,
                         bytes: ByteArray, check: () -> Unit): Boolean = files.matches(file, expected, bytes, check)

    internal fun preflightWrite(vararg targets: File) = files.preflightWrite(targets.asList())

    /** The old complete file remains visible until an atomic replacement succeeds. */
    fun write(file: File, bytes: ByteArray) = files.write(file, bytes)

    internal fun writeIfUnchanged(file: File, bytes: ByteArray, condition: () -> Boolean): Boolean =
        files.writeIfUnchanged(file, bytes, condition)
}
