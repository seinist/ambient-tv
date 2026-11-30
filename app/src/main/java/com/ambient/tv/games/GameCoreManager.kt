package com.ambient.tv.games

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Where an installed core came from ([GameCoreManager.SOURCE_BUILDBOT] or a file name) and when. */
@Serializable
data class GameCoreInfo(val origin: String, val installedAt: Long)

@Serializable
private data class GameCoreDeclaredOption(val key: String, val description: String)

/** A core file that cannot run on this device (wrong layout for its memory pages, not a library). */
class GameCoreIncompatibleException(message: String) : IOException(message)

/** AUTO never silently downgrades signed executable code to an unauthenticated buildbot binary. */
class GameCoreBuildbotConsentRequired(message: String) : IOException(message)

/**
 * Installed libretro cores. A core is fetched once, on the user's request, from the libretro
 * buildbot for this device's ABI, checked (ELF, page alignment) and stored read-only in app storage.
 */
@Singleton
class GameCoreManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val channel: GameCoreChannel,
) {
    private val downloadHttp = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS).followSslRedirects(false).build()

    private val directory: File get() = File(context.noBackupFilesDir, "games/cores")
    private fun directory(source: GameCoreSource): File = when {
        source == GameCoreSource.BUILDBOT -> File(directory, "buildbot")
        source.experimentalProfile != null -> File(directory, "experiments/${source.experimentalProfile}")
        else -> directory
    }

    /** Old builds shared the baseline directory. Read them in place until the first write. */
    private fun variantDirectory(core: GameCore, source: GameCoreSource): File {
        val target = directory(source)
        if (source != GameCoreSource.BUILDBOT) return target
        val name = "${core.id}_libretro_android.so"
        val current = File(target, name)
        val legacy = File(directory, name)
        val currentOwned = current.isFile && sourceMatches(source, File(target, "${core.id}.json"))
        val legacyOwned = legacy.isFile && sourceMatches(source, File(directory, "${core.id}.json"))
        // Prefer a usable old shared slot over a corrupt or wrong-ABI migrated one.
        return when {
            currentOwned && compatibleBinary(current) -> target
            legacyOwned && compatibleBinary(legacy) -> directory
            currentOwned -> target
            legacyOwned -> directory
            else -> target
        }
    }

    /** Preserve old original builds before a baseline install can replace their shared slot. */
    @Synchronized
    private fun migrateLegacyBuildbot(core: GameCore) {
        val target = directory(GameCoreSource.BUILDBOT)
        val pairs = listOf(
            "${core.id}_libretro_android.so" to "${core.id}.json",
            "${core.id}_libretro_android.previous.so" to "${core.id}.previous.json",
        )
        for ((binaryName, infoName) in pairs) {
            val binary = File(directory, binaryName)
            val info = File(directory, infoName)
            if (!binary.isFile || !sourceMatches(GameCoreSource.BUILDBOT, info)) continue
            target.mkdirs()
            val newBinary = File(target, binaryName)
            val newInfo = File(target, infoName)
            val legacyUsable = compatibleBinary(binary)
            if (!newBinary.isFile || !sourceMatches(GameCoreSource.BUILDBOT, newInfo) ||
                (legacyUsable && !compatibleBinary(newBinary))) {
                val stagedBinary = File.createTempFile("legacy-core-", ".so", target)
                val stagedInfo = File.createTempFile("legacy-core-", ".json", target)
                try {
                    binary.copyTo(stagedBinary, overwrite = true)
                    info.copyTo(stagedInfo, overwrite = true)
                    // Migration only preserves an existing slot; validate the ELF when
                    // selecting or rolling back, not against the current process ABI here.
                    if (!stagedBinary.setReadOnly()) throw IOException("Cannot protect migrated core")
                    Files.move(stagedBinary.toPath(), newBinary.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    Files.move(stagedInfo.toPath(), newInfo.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    stagedBinary.delete()
                    stagedInfo.delete()
                }
            }
            // Only remove a legacy slot once the independent copy is complete.
            if (newBinary.isFile && sourceMatches(GameCoreSource.BUILDBOT, newInfo) &&
                (!legacyUsable || compatibleBinary(newBinary))) {
                if (binary.delete()) info.delete()
            }
        }
    }

    /** The buildbot ABI folder for this device, or null when none fits. */
    val abi: String? = Build.SUPPORTED_ABIS.firstOrNull { it in BUILDBOT_ABIS && (it in setOf("arm64-v8a", "x86_64")) == android.os.Process.is64Bit() }

    fun file(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO): File = File(variantDirectory(core, source), "${core.id}_libretro_android.so")

    @Synchronized
    fun installed(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO): File? =
        file(core, source).takeIf {
            (abi == null || source.supportsCore(core, abi)) &&
                sourceMatches(source, infoFile(core, source)) && compatibleBinary(it)
        }

    private fun compatibleBinary(file: File): Boolean =
        file.isFile && file.length() > 0 && runCatching { checkElf(file, pageSize(), abi) }.isSuccess

    /** Only select an A57-tuned build automatically for a known matching SoC. */
    private val cortexA57: Boolean get() =
        (Build.HARDWARE.contains("tegra", ignoreCase = true) && Build.MODEL.contains("shield", ignoreCase = true))

    private fun automaticBuilds(core: GameCore, currentAbi: String, strategy: GameCoreStrategy) =
        GameCoreResolver.builds(core, currentAbi, strategy, cortexA57)

    /** Installed accepted binaries may be used offline. Never silently fetch unsigned code. */
    suspend fun resolveAutomaticSource(core: GameCore, strategy: GameCoreStrategy, preferInstalled: Boolean = true): GameCoreSource {
        val currentAbi = abi ?: throw GameCoreIncompatibleException("No core build for this ABI")
        val candidates = automaticBuilds(core, currentAbi, strategy)
        if (candidates.isEmpty()) throw GameCoreIncompatibleException("No compatible build for ${core.name}")
        if (preferInstalled) {
            candidates.firstOrNull { installed(core, it) != null }?.let { return it }
            // Preserve a previously installed user-imported core.
            if (installed(core, GameCoreSource.AUTO) != null) return GameCoreSource.AUTO
        }
        if (channel.available) {
            firstAvailableCoreSource(candidates.filter { it != GameCoreSource.BUILDBOT }) {
                channel.build(core, currentAbi, it) != null
            }?.let { return it }
        }
        if (installed(core, GameCoreSource.BUILDBOT) != null) return GameCoreSource.BUILDBOT
        throw GameCoreBuildbotConsentRequired("No signed ${core.id} build for $currentAbi. Confirm the libretro buildbot explicitly.")
    }

    /** For presentation and management of an already installed preferred variant. */
    fun installedPreferredSource(core: GameCore, source: GameCoreSource): GameCoreSource? =
        abi?.takeIf { core.supportedAbis.isEmpty() || it in core.supportedAbis }?.let { currentAbi ->
            val requested = source.publicReplacement()
            val candidates = if (requested == GameCoreSource.AUTO)
                automaticBuilds(core, currentAbi, GameSettings.state.coreStrategy) + GameCoreSource.AUTO
            else requested.preferredSources(core, currentAbi, includeInstalledBuildbot = true)
            candidates.firstOrNull { installed(core, it) != null }
        }

    /**
     * Resolve normal optimized playback or a management download to the actual signed channel.
     * Check higher-priority releases before using a lower installed variant. Do not mask an
     * invalid signature, malformed metadata, download error or other integrity failure.
     */
    suspend fun resolvePreferredSource(
        core: GameCore,
        source: GameCoreSource,
        preferInstalled: Boolean = true,
    ): GameCoreSource {
        val requested = source.publicReplacement()
        if (requested !in GameCoreSource.publicExperiments) return requested
        val currentAbi = abi ?: throw GameCoreIncompatibleException("No core build for this ABI")
        if (core.supportedAbis.isNotEmpty() && currentAbi !in core.supportedAbis)
            throw GameCoreIncompatibleException("${core.name} is not available for $currentAbi")
        return firstAvailableCoreSource(requested.preferredSources(core, currentAbi, includeInstalledBuildbot = preferInstalled)) { candidate ->
            // Reuse a previously accepted local buildbot binary, never automatically download one.
            if (candidate == GameCoreSource.BUILDBOT) installed(core, candidate) != null
            else (preferInstalled && installed(core, candidate) != null) ||
                (channel.available && channel.build(core, currentAbi, candidate) != null)
        } ?: throw GameCoreBuildbotConsentRequired(
            "No signed ${core.id} build for $currentAbi. Confirm the unsigned buildbot source explicitly."
        )
    }

    private fun sourceMatches(source: GameCoreSource, metadata: File): Boolean =
        source == GameCoreSource.AUTO || source.acceptsOrigin(readInfo(metadata)?.origin)

    private fun GameCoreSource.acceptsOrigin(origin: String?): Boolean = when (this) {
        GameCoreSource.AUTO -> true
        GameCoreSource.AMBIENT -> origin?.startsWith("${SOURCE_AMBIENT_PREFIX}cores-") == true
        GameCoreSource.BUILDBOT -> origin == SOURCE_BUILDBOT
        else -> origin?.startsWith("${SOURCE_EXPERIMENT_PREFIX}core-experiments-$experimentalProfile--") == true
    }

    fun sourceUrl(core: GameCore): String? = abi
        ?.takeIf { core.supportedAbis.isEmpty() || it in core.supportedAbis }
        ?.let { "$BUILDBOT/$it/${core.id}_libretro_android.so.zip" }

    @Synchronized
    fun remove(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO, keepPrevious: Boolean = false) {
        // A legacy rollback may belong to a different source than the active file.
        if (source.experimentalProfile == null && runCatching { migrateLegacyBuildbot(core) }.isFailure) return
        // Incompatible or damaged binaries must still be removable by their recorded source.
        val active = file(core, source)
        val metadata = infoFile(core, source)
        val previous = rollbackFile(core, source)
        val previousMetadata = rollbackInfoFile(core, source)
        if (sourceMatches(source, metadata)) {
            // Unlinking only needs directory permissions; never make executable code writable.
            if (active.delete() || !active.exists()) metadata.delete()
        }
        if (!keepPrevious && sourceMatches(source, previousMetadata)) {
            if (previous.delete() || !previous.exists()) previousMetadata.delete()
        }

    }

    private fun regularOrAbsent(file: File): Boolean {
        val path = file.toPath()
        return Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.notExists(path, NOFOLLOW_LINKS)
    }

    private fun rollbackMetadataMatches(source: GameCoreSource, metadata: File): Boolean {
        if (!regularOrAbsent(metadata)) return false
        val origin = readInfo(metadata)?.origin
        // AUTO uses the shared non-Buildbot slot; migration moves legacy Buildbot
        // backups to their dedicated directory. Do not offer one as an AUTO rollback.
        return if (source == GameCoreSource.AUTO) origin != SOURCE_BUILDBOT
        else source.acceptsOrigin(origin)
    }

    /** The previous working binary is kept until a replacement has been tested. */
    @Synchronized
    fun canRollback(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO): Boolean {
        fun available(slot: File): Boolean =
            rollbackMetadataMatches(source, File(slot, "${core.id}.previous.json")) &&
                compatibleBinary(File(slot, "${core.id}_libretro_android.previous.so"))
        // Previous builds are independent of the directory selected for the active build.
        return available(directory(source)) ||
            (source == GameCoreSource.BUILDBOT && available(directory))
    }

    /**
     * Recover the previous installed core after a failed library load. One prior build is retained,
     * without relying on the libretro buildbot preserving its overwritten nightly archives.
     */
    @Synchronized
    fun rollback(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO): Boolean {
        if (source.experimentalProfile == null && runCatching { migrateLegacyBuildbot(core) }.isFailure) return false
        // Migration above consolidates Buildbot slots. Never select rollback paths
        // through variantDirectory(), which follows the active binary's legacy fallback.
        val slot = directory(source)
        val old = File(slot, "${core.id}_libretro_android.previous.so")
        val current = File(slot, "${core.id}_libretro_android.so")
        val oldInfo = File(slot, "${core.id}.previous.json")
        val currentInfo = File(slot, "${core.id}.json")
        if (!rollbackMetadataMatches(source, oldInfo) || !regularOrAbsent(currentInfo) ||
            !compatibleBinary(old) || !old.setReadOnly()) return false
        val stagedInfo = File(current.parentFile, "${core.id}.rollback-info.tmp")
        val savedCurrentInfo = File(current.parentFile, "${core.id}.rollback-active-info.tmp")
        var movedCurrentInfo = false
        try {
            // Prepare metadata before touching either binary. A full disk leaves the running
            // core and the previous core untouched.
            stagedInfo.delete()
            if (oldInfo.isFile) oldInfo.copyTo(stagedInfo)
            // Clear the origin before publishing another binary, including across process death.
            savedCurrentInfo.delete()
            if (currentInfo.exists()) {
                Files.move(currentInfo.toPath(), savedCurrentInfo.toPath(), StandardCopyOption.ATOMIC_MOVE)
                movedCurrentInfo = true
            }
            // The source and target live on the same app-private filesystem.
            // ATOMIC_MOVE with REPLACE_EXISTING maps to a single filesystem rename.
            // Never unlink the installed executable before the replacement succeeds.
            // Java NIO also provides real rename semantics in JVM/Robolectric tests.
            Files.move(
                old.toPath(), current.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            stagedInfo.delete()
            if (movedCurrentInfo) savedCurrentInfo.renameTo(currentInfo)
            return false
        }
        savedCurrentInfo.delete()
        // A failed metadata move must not leave the replaced build's origin on the binary.
        if (oldInfo.isFile) {
            if (runCatching {
                Files.move(
                    stagedInfo.toPath(), currentInfo.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                )
            }.isSuccess) {
                oldInfo.delete()
            }
        }
        stagedInfo.delete()
        return true
    }

    /**
     * Downloads and installs [core] from [source]: the app's own signed build (checked against its
     * manifest) and/or the libretro buildbot. [onProgress] gets 0…1, or null while the size is unknown.
     */
    suspend fun download(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO, onProgress: (Float?) -> Unit): File = withContext(Dispatchers.IO) {
        // The resolver normalizes retired selections before download. Never relabel
        // a new optimized binary as a historical diagnostic build or query retired channels.
        if (source !in GameCoreSource.regular)
            throw GameCoreIncompatibleException("Legacy core profile is not downloadable")
        val abi = abi ?: throw GameCoreIncompatibleException("No core build for ${Build.SUPPORTED_ABIS.joinToString()}")
        if (!source.supportsCore(core, abi)) {
            throw GameCoreIncompatibleException("${core.name} is not available for $abi")
        }
        if (source != GameCoreSource.BUILDBOT && channel.available) {
            val found = try {
                channel.build(core, abi, source)
            } catch (error: GameCoreSignatureException) {
                // A signature failure is an integrity incident, never silently downgrade
                // AUTO to an unsigned buildbot artifact.
                throw error
            } catch (error: IOException) {
                if ((source == GameCoreSource.AMBIENT || source.experimentalProfile != null)) throw error
                throw GameCoreBuildbotConsentRequired(
                    "Signed core channel unavailable: ${error.message}. Confirm the buildbot source explicitly."
                )
            }
            if (found != null) {
                val (build, url, tag) = found
                val archive = fetchCoreZip(url, CoreArchiveIntegrity(build.sha256, build.size), onProgress)
                try {
                    return@withContext install(core, archive.inputStream(), zipped = true,
                        origin = (if (source.experimentalProfile != null) SOURCE_EXPERIMENT_PREFIX else SOURCE_AMBIENT_PREFIX) + tag,
                        source = source)
                } finally {
                    archive.delete()
                }
            }
            if ((source == GameCoreSource.AMBIENT || source.experimentalProfile != null)) throw GameCoreIncompatibleException("${core.id} is not in the app's core build for $abi")
            throw GameCoreBuildbotConsentRequired(
                "No signed ${core.id} build for $abi. Confirm the unsigned buildbot source explicitly."
            )
        }
        if ((source == GameCoreSource.AMBIENT || source.experimentalProfile != null)) {
            throw GameCoreIncompatibleException("Signed Ambient TV core channel unavailable")
        }
        if (source == GameCoreSource.AUTO) {
            throw GameCoreBuildbotConsentRequired(
                "No signed core channel configured. Confirm the unsigned buildbot source explicitly."
            )
        }
        val url = sourceUrl(core) ?: throw GameCoreIncompatibleException("No core build for ${Build.SUPPORTED_ABIS.joinToString()}")
        val archive = fetchCoreZip(url, null, onProgress)
        try {
            install(core, archive.inputStream(), zipped = true, origin = SOURCE_BUILDBOT, source = GameCoreSource.BUILDBOT)
        } finally {
            archive.delete()
        }
    }

    /**
     * Installs [core] from [input]: the library itself, or a ZIP holding it ([zipped]). Checked like
     * a download; [origin] is shown in settings (the buildbot or the file it came from).
     */
    suspend fun install(core: GameCore, input: InputStream, zipped: Boolean, origin: String, source: GameCoreSource = GameCoreSource.AUTO): File =
        CoreInstallInput(input).use { owned ->
            // The outer use also covers cancellation before the IO dispatcher starts.
            withContext(Dispatchers.IO) {
                owned.use {
                    val actualSource = if (source == GameCoreSource.AUTO && origin == SOURCE_BUILDBOT) GameCoreSource.BUILDBOT else source
                    val currentAbi = abi
                    if (currentAbi != null && !actualSource.supportsCore(core, currentAbi))
                        throw GameCoreIncompatibleException("${core.name} is not available for $currentAbi")
                    val directory = directory(actualSource)
                    directory.mkdirs()
                    val partial = File.createTempFile("core-${core.id}-", ".download", directory)
                    val job = currentCoroutineContext()[kotlinx.coroutines.Job]
                    try {
                        if (zipped) {
                            partial.outputStream().use { out ->
                                extractCoreArchive(owned, out, core.id, MAX_CORE_ZIP, MAX_CORE_BINARY) { job?.ensureActive() }
                            }
                        } else {
                            partial.outputStream().use { out ->
                                copyRawCoreBinary(owned, out, MAX_CORE_BINARY) { job?.ensureActive() }
                            }
                        }
                        // Close the source before committing the replacement, including close failures.
                        owned.close()
                        checkElf(partial, pageSize(), currentAbi)
                        if (!partial.setReadOnly()) throw IOException("Cannot protect core binary")
                        job?.ensureActive()
                        replaceInstalled(core, actualSource, partial, origin)
                    } finally {
                        partial.delete()
                    }
                }
            }
        }

    @Synchronized
    private fun replaceInstalled(core: GameCore, source: GameCoreSource, partial: File, origin: String): File {
        if (source.experimentalProfile == null) migrateLegacyBuildbot(core)
        val target = File(directory(source), "${core.id}_libretro_android.so")
        val previous = File(target.parentFile, "${core.id}_libretro_android.previous.so")
        val oldInfo = File(target.parentFile, "${core.id}.previous.json")
        val info = File(target.parentFile, "${core.id}.json")
        // Fail before rotating a compatible binary if an obstructed metadata or
        // executable path cannot be replaced with a regular file.
        val backupActive = compatibleBinary(target)
        val requiredSlots = listOf(target, info) + if (backupActive) listOf(previous, oldInfo) else emptyList()
        if (requiredSlots.any { it.exists() && !it.isFile })
            throw IOException("Core installation path is not a regular file")

        // Stage the new origin before touching installed binaries. A full disk
        // or failed metadata write must not consume the last rollback version.
        val stagedInfo = File.createTempFile("core-origin-", ".tmp", target.parentFile)
        try {
            stagedInfo.writeBytes(encodeCoreLocalMetadata(
                json.encodeToString(GameCoreInfo.serializer(), GameCoreInfo(origin, System.currentTimeMillis())),
                MAX_CORE_INFO_BYTES))
            if (backupActive) {
                val stagedPreviousInfo = if (info.isFile) File.createTempFile("core-previous-origin-", ".tmp", target.parentFile) else null
                var savedPreviousInfo: File? = null
                var movedPrevious = false
                var clearedPreviousInfo = false
                try {
                    // Prepare metadata and save its predecessor before moving either binary.
                    if (stagedPreviousInfo != null) info.copyTo(stagedPreviousInfo, overwrite = true)
                    if (oldInfo.isFile) {
                        savedPreviousInfo = File.createTempFile("core-saved-origin-", ".tmp", target.parentFile)
                        Files.move(oldInfo.toPath(), savedPreviousInfo.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                        clearedPreviousInfo = true
                    }
                    Files.move(target.toPath(), previous.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    movedPrevious = true
                    if (stagedPreviousInfo != null)
                        Files.move(stagedPreviousInfo.toPath(), oldInfo.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (error: Exception) {
                    if (movedPrevious) {
                        // Origin is still at the original path; restore the corresponding binary.
                        if (previous.renameTo(target)) oldInfo.delete()
                    } else if (clearedPreviousInfo && savedPreviousInfo != null) {
                        savedPreviousInfo.renameTo(oldInfo)
                    }
                    throw error
                } finally {
                    stagedPreviousInfo?.delete()
                    savedPreviousInfo?.delete()
                }
            }
            try {
                if (info.exists() && !info.delete()) throw IOException("Cannot clear the previous core origin")
                Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                // Publish origin only after the protected executable is in place.
                Files.move(stagedInfo.toPath(), info.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (error: Exception) {
                target.delete()
                info.delete()
                if (backupActive && previous.renameTo(target) && oldInfo.isFile)
                    Files.move(oldInfo.toPath(), info.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                throw error
            }
        } finally {
            stagedInfo.delete()
        }
        return target
    }

    /** Download to a bounded, temporary archive. Open the output before handing it to the HTTP
     * worker so a cancellation cannot recreate the file after the owner has removed it. */
    private suspend fun fetchCoreZip(url: String, integrity: CoreArchiveIntegrity?, onProgress: (Float?) -> Unit): File {
        val coroutine = currentCoroutineContext()
        coroutine.ensureActive()
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
        if (!request.url.isHttps) throw IOException("Core download requires HTTPS")
        val temporary = File.createTempFile("libretro-core-", ".zip", context.cacheDir)
        try {
            temporary.outputStream().buffered(256 * 1024).use { output ->
                awaitCoreArchiveDownload(downloadHttp.newCall(request), output, MAX_CORE_ZIP, integrity, onProgress)
            }
            coroutine.ensureActive()
            return temporary
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    /** Where the installed core came from and when, or null (older installs, none). */
    @Synchronized
    fun info(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO): GameCoreInfo? = file(core, source)
        .takeIf { it.isFile && it.length() > 0 && sourceMatches(source, infoFile(core, source)) }?.let {
            readInfo(infoFile(core, source)) ?: GameCoreInfo(SOURCE_UNKNOWN, it.lastModified())
        }

    private fun readInfo(path: File): GameCoreInfo? = runCatching {
        json.decodeFromString(GameCoreInfo.serializer(), readCoreLocalMetadata(path, MAX_CORE_INFO_BYTES))
    }.getOrNull()

    /** The options [core] declared when it last ran (key → description), for settings outside a game. */
    fun saveDeclaredOptions(core: GameCore, options: List<Pair<String, String?>>) {
        if (options.isEmpty()) return
        runCatching {
            val list = options.map { (key, description) -> GameCoreDeclaredOption(key, description.orEmpty()) }
            writeCoreLocalMetadata(File(optionsDirectory, "${core.id}.json"),
                json.encodeToString(declaredSerializer, list), MAX_CORE_OPTIONS_BYTES)
        }
    }

    fun declaredOptions(core: GameCore): List<Pair<String, String>> = runCatching {
        json.decodeFromString(declaredSerializer,
            readCoreLocalMetadata(File(optionsDirectory, "${core.id}.json"), MAX_CORE_OPTIONS_BYTES)).map { it.key to it.description }
    }.getOrDefault(emptyList())

    private val optionsDirectory: File get() = File(context.noBackupFilesDir, "games/options")
    private fun infoFile(core: GameCore, source: GameCoreSource) = File(variantDirectory(core, source), "${core.id}.json")
    private fun rollbackFile(core: GameCore, source: GameCoreSource) = File(variantDirectory(core, source), "${core.id}_libretro_android.previous.so")
    private fun rollbackInfoFile(core: GameCore, source: GameCoreSource) = File(variantDirectory(core, source), "${core.id}.previous.json")

    companion object {
        /** [GameCoreInfo.origin] of cores from the libretro buildbot. */
        const val SOURCE_BUILDBOT = "buildbot"
        const val SOURCE_UNKNOWN = "unknown"
        /** [GameCoreInfo.origin] prefix of cores from the app's own signed build, followed by the release tag. */
        const val SOURCE_AMBIENT_PREFIX = "ambient:"
        const val SOURCE_EXPERIMENT_PREFIX = "experiment:"
        private const val MAX_CORE_ZIP = 128L * 1024 * 1024
        private const val MAX_CORE_BINARY = 128L * 1024 * 1024
        private const val MAX_CORE_INFO_BYTES = 64 * 1024
        private const val MAX_CORE_OPTIONS_BYTES = 2 * 1024 * 1024
        private val json = Json { ignoreUnknownKeys = true }
        private val declaredSerializer = kotlinx.serialization.builtins.ListSerializer(GameCoreDeclaredOption.serializer())
        const val BUILDBOT = "https://buildbot.libretro.com/nightly/android/latest"
        val BUILDBOT_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

        fun pageSize(): Long = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(4096L)

        /**
         * Checks that [file] is an ELF shared object whose loadable segments fit [pageSize]: a core
         * built for 4 KB pages fails to load on a 16 KB device.
         */
        fun checkElf(file: File, pageSize: Long, expectedAbi: String? = null) =
            validateCoreElf(file, pageSize, expectedAbi)

    }
}
