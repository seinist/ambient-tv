package com.ambient.tv.games

import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileKeys
import com.ambient.tv.data.files.FileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

enum class GameBiosState { PRESENT, OTHER_VERSION, MISSING }

data class GameBiosStatus(val system: GameSystem, val bios: GameBios, val state: GameBiosState)

/**
 * Match the firmware actually opened by the core. O2EM's emulated-hardware option
 * selects exactly one BIOS; the other recognized dumps cannot satisfy that selection.
 */
internal fun missingGameFirmware(
    system: GameSystem, extension: String, core: GameCore,
    statuses: List<GameBiosStatus>, coreOptions: Map<String, String>,
): GameBios? {
    fun present(bios: GameBios) = statuses.any { it.bios == bios && it.state == GameBiosState.PRESENT }
    system.bios.firstOrNull { it.requiredFor(extension) && !present(it) }?.let { return it }
    if (!core.needsBios || system.bios.isEmpty()) return null
    if (core.id == "o2em") {
        val selected = when (val option = coreOptions["o2em_bios"]) {
            "c52.bin", "g7400.bin", "jopac.bin" -> option
            else -> "o2rom.bin" // Mirrors the upstream default and unknown-option fallback.
        }
        system.bios.firstOrNull { it.file == selected }?.let {
            return it.takeUnless(::present)
        }
    }
    return system.bios.first().takeIf { system.bios.none(::present) }
}

/** Result of taking a firmware file over from a file source. */
data class GameBiosImport(val file: String, val systems: List<String>, val verified: Boolean)

/**
 * Firmware files in the cores' system directory. They come from the user's own storage: opening a
 * known file name in the file browser copies it here; its MD5 tells whether it is the expected dump.
 */
@Singleton
class GameBiosManager @Inject constructor(
    private val storage: GameStorage,
    private val store: FileStore,
    private val access: FileAccess,
) {
    private val checked = GameBiosDigestCache { md5(it) }

    fun file(bios: GameBios, directory: File = storage.systemDirectory): File = File(directory, bios.file)

    /**
     * Status of every firmware file of [system] in [directory] (the shared system folder, or a RomM
     * server's for its games); checksums are cached only for a stable file identity.
     */
    fun status(system: GameSystem, directory: File = storage.systemDirectory): List<GameBiosStatus> = system.bios.map { bios ->
        val file = file(bios, directory)
        val digest = checked.lookup(file)
        val state = when {
            digest == null -> GameBiosState.MISSING
            digest.equals(bios.md5, ignoreCase = true) -> GameBiosState.PRESENT
            else -> GameBiosState.OTHER_VERSION
        }
        GameBiosStatus(system, bios, state)
    }

    /** A firmware file [core] cannot start [system]'s game without, or null when it has what it needs. */
    fun missingRequired(system: GameSystem, extension: String, core: GameCore = system.core,
                        directory: File = storage.systemDirectory,
                        coreOptions: Map<String, String> = core.defaultOptions): GameBios? =
        missingGameFirmware(system, extension, core, status(system, directory), coreOptions)

    suspend fun import(fileId: String): GameBiosImport = withContext(Dispatchers.IO) {
        val (sourceId, path) = FileKeys.parse(fileId)
        val source = store.sources().firstOrNull { it.id == sourceId } ?: throw FileNotFoundException(path)
        val name = path.substringAfterLast('/').substringAfterLast(':')
        val matches = GameSystems.bios(name)
        if (matches.isEmpty()) throw FileNotFoundException(name)
        access.prepare(source)
        val target = File(storage.systemDirectory, matches.first().second.file)
        runInterruptible {
            access.open(source, path).use { media ->
                GameBiosInstall.install(target, media.size, matches.map { it.second.md5 }, media::read)
            }
        }
        checked.invalidate(target)
        GameBiosImport(
            file = target.name,
            systems = matches.map { it.first.name }.distinct(),
            verified = true,
        )
    }

    fun remove(bios: GameBios) {
        val target = file(bios)
        checked.invalidate(target)
        target.delete()
    }

    companion object {
        fun md5(file: File): String {
            val digest = MessageDigest.getInstance("MD5")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
