package com.ambient.tv.games

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import com.ambient.tv.util.runBestEffort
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
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where an installed core came from ([GameCoreManager.SOURCE_BUILDBOT] or a file name) and when.
 * [archiveSha256] is the signed channel archive it was installed from (empty for older installs,
 * buildbot and local files), so "update all" can skip cores that are already current.
 */
@Serializable
data class GameCoreInfo(val origin: String, val installedAt: Long, val archiveSha256: String = "")

/** Result of [GameCoreManager.updateInstalled]: failures are core name → message. */
data class GameCoreUpdateSummary(val updated: Int, val current: Int, val failed: List<Pair<String, String>>)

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

    /** Complete interrupted install/rollback recovery before using trusted slot metadata. */
    private fun recoverCoreSlots(core: GameCore, source: GameCoreSource) {
        GameCoreSlotTransaction(directory(source), core.id).recover()
        if (source == GameCoreSource.BUILDBOT)
            GameCoreSlotTransaction(directory, core.id).recover()
    }

    /** Old builds shared the baseline directory. Read them in place until the first write. */
    private fun lookupSlot(core: GameCore, source: GameCoreSource): CoreSlotLookup<GameCoreInfo> {
        fun lookup(root: File) = CoreSlotLookup(root, core.id, ::readInfo, ::compatibleBinary)
        val current = lookup(directory(source))
        return if (source == GameCoreSource.BUILDBOT)
            selectBuildbotCoreSlot(current, { lookup(directory) }) { it.matches(source) }
        else current
    }

    private fun CoreSlotLookup<GameCoreInfo>.matches(source: GameCoreSource): Boolean =
        source == GameCoreSource.AUTO || source.acceptsOrigin(info?.origin)

    /** Preserve old original builds before a baseline install can replace their shared slot. */
    @Synchronized
    private fun migrateLegacyBuildbot(core: GameCore) {
        recoverCoreSlots(core, GameCoreSource.BUILDBOT)
        val target = directory(GameCoreSource.BUILDBOT)
        val pairs = listOf(
            "${core.id}_libretro_android.so" to "${core.id}.json",
            "${core.id}_libretro_android.previous.so" to "${core.id}.previous.json",
        )
        for ((binaryName, infoName) in pairs) {
            val binary = File(directory, binaryName)
            val info = File(directory, infoName)
            if (!Files.isRegularFile(binary.toPath(), NOFOLLOW_LINKS) ||
                !Files.isRegularFile(info.toPath(), NOFOLLOW_LINKS) || !sourceMatches(GameCoreSource.BUILDBOT, info)) continue
            target.mkdirs()
            val newBinary = File(target, binaryName)
            val newInfo = File(target, infoName)
            val legacyUsable = compatibleBinary(binary)
            if (!Files.isRegularFile(newBinary.toPath(), NOFOLLOW_LINKS) ||
                !sourceMatches(GameCoreSource.BUILDBOT, newInfo) ||
                (legacyUsable && !compatibleBinary(newBinary))) {
                val stagedBinary = File.createTempFile("legacy-core-", ".so", target)
                val stagedInfo = File.createTempFile("legacy-core-", ".json", target)
                try {
                    binary.copyTo(stagedBinary, overwrite = true)
                    info.copyTo(stagedInfo, overwrite = true)
                    // Migration only preserves an existing slot; validate the ELF when
                    // selecting or rolling back, not against the current process ABI here.
                    if (!stagedBinary.setReadOnly()) throw IOException("Cannot protect migrated core")
                    GameCoreSlotTransaction(target, core.id).importLegacy(
                        stagedBinary, stagedInfo, previousSlot = binaryName.endsWith(".previous.so"),
                    )
                } finally {
                    stagedBinary.delete()
                    stagedInfo.delete()
                }
            }
            // Only remove a legacy slot once the independent copy is complete.
            if (!Files.isRegularFile(newBinary.toPath(), NOFOLLOW_LINKS) ||
                !Files.isRegularFile(newInfo.toPath(), NOFOLLOW_LINKS) ||
                !sourceMatches(GameCoreSource.BUILDBOT, newInfo) ||
                (legacyUsable && !compatibleBinary(newBinary))) {
                throw IOException("Migrated core pair could not be verified")
            }
            val previousSlot = binaryName.endsWith(".previous.so")
            GameCoreSlotTransaction(directory, core.id).remove(
                activeSlot = !previousSlot, previousSlot = previousSlot,
            )
        }
    }

    /** The buildbot ABI folder for this device, or null when none fits. */
    val abi: String? = Build.SUPPORTED_ABIS.firstOrNull { it in BUILDBOT_ABIS && (it in setOf("arm64-v8a", "x86_64")) == android.os.Process.is64Bit() }

    fun file(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO): File =
        if (source == GameCoreSource.BUILDBOT) lookupSlot(core, source).binary
        else File(directory(source), "${core.id}_libretro_android.so")

    @Synchronized
    fun installed(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO): File? {
        if (runCatching { recoverCoreSlots(core, source) }.isFailure) return null
        val currentAbi = abi
        if (currentAbi != null && !source.supportsCore(core, currentAbi)) return null
        val slot = lookupSlot(core, source)
        return slot.binary.takeIf { slot.regular && slot.matches(source) && slot.compatible }
    }

    private fun compatibleBinary(file: File): Boolean =
        Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() > 0 && runCatching { checkElf(file, pageSize(), abi) }.isSuccess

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
        ?.let { "$BUILDBOT/$it/${core.buildbotId}_libretro_android.so.zip" }

    @Synchronized
    fun remove(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO, keepPrevious: Boolean = false) {
        if (runCatching { recoverCoreSlots(core, source) }.isFailure) return
        // A legacy rollback may belong to a different source than the active file.
        if (source.experimentalProfile == null && runCatching { migrateLegacyBuildbot(core) }.isFailure) return
        // Migration above consolidates legacy Buildbot pairs. Resolve both removal
        // targets in the selected origin's actual slot, not the active-file fallback.
        val slot = directory(source)
        val metadata = File(slot, "${core.id}.json")
        val previousMetadata = File(slot, "${core.id}.previous.json")
        // Incompatible or damaged binaries must still be removable by their recorded source.
        val removeActive = sourceMatches(source, metadata)
        val removePrevious = !keepPrevious && sourceMatches(source, previousMetadata)
        try {
            GameCoreSlotTransaction(slot, core.id).remove(removeActive, removePrevious)
        } catch (_: IOException) {
            // Preserve the existing best-effort public API; the journal protects both pairs
            // and any remaining recovery is retried before the next trusted slot access.
        } catch (_: SecurityException) {
            // The slot is not accessible; never fall back to deleting another origin.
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
        if (runCatching { recoverCoreSlots(core, source) }.isFailure) return false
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
        if (runCatching { recoverCoreSlots(core, source) }.isFailure) return false
        if (source.experimentalProfile == null && runCatching { migrateLegacyBuildbot(core) }.isFailure) return false
        // Migration above consolidates Buildbot slots. Never select rollback paths
        // through lookupSlot(), which follows the active binary's legacy fallback.
        val slot = directory(source)
        val old = File(slot, "${core.id}_libretro_android.previous.so")
        val oldInfo = File(slot, "${core.id}.previous.json")
        val currentInfo = File(slot, "${core.id}.json")
        if (!rollbackMetadataMatches(source, oldInfo) || !regularOrAbsent(currentInfo) ||
            !compatibleBinary(old) || !old.setReadOnly()) return false
        return try {
            GameCoreSlotTransaction(slot, core.id).rollback()
            true
        } catch (_: Exception) {
            false
        }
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
                val integrity = CoreArchiveIntegrity(build.sha256, build.size)
                val archive = fetchCoreZip(url, integrity, onProgress)
                try {
                    if (!Files.isRegularFile(archive.toPath(), NOFOLLOW_LINKS))
                        throw GameCoreSignatureException("Invalid staged core archive")
                    return@withContext installVerifiedArchive(core, Files.newInputStream(archive.toPath(), NOFOLLOW_LINKS),
                        origin = (if (source.experimentalProfile != null) SOURCE_EXPERIMENT_PREFIX else SOURCE_AMBIENT_PREFIX) + tag,
                        source = source, integrity = integrity)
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
        installCore(core, input, zipped, origin, source, integrity = null)

    /** The signed download and integration tests share the same verified installation path. */
    internal suspend fun installVerifiedArchive(
        core: GameCore, input: InputStream, origin: String, source: GameCoreSource, integrity: CoreArchiveIntegrity,
    ): File = installCore(core, input, zipped = true, origin = origin, source = source, integrity = integrity)

    private suspend fun installCore(
        core: GameCore, input: InputStream, zipped: Boolean, origin: String, source: GameCoreSource,
        integrity: CoreArchiveIntegrity?,
    ): File = CoreInstallInput(input).use { owned ->
            require(integrity == null || zipped)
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
                                if (integrity != null) {
                                    extractVerifiedCoreArchive(owned, out, core.id, MAX_CORE_ZIP, MAX_CORE_BINARY, integrity) { job?.ensureActive() }
                                } else {
                                    // Buildbot archives may name the library by its buildbot file stem.
                                    extractCoreArchiveNamed(owned, out, setOf(core.id, core.buildbotId),
                                        MAX_CORE_ZIP, MAX_CORE_BINARY) { job?.ensureActive() }
                                }
                            }
                        } else {
                            partial.outputStream().use { out ->
                                copyRawCoreBinary(owned, out, MAX_CORE_BINARY) { job?.ensureActive() }
                            }
                        }
                        // Close the source before committing the replacement, including close failures.
                        owned.close()
                        validateCoreElf(partial, pageSize(), currentAbi) { job?.ensureActive() }
                        if (!partial.setReadOnly()) throw IOException("Cannot protect core binary")
                        job?.ensureActive()
                        replaceInstalled(core, actualSource, partial, origin, integrity?.sha256.orEmpty()) { job?.ensureActive() }
                    } finally {
                        partial.delete()
                    }
                }
            }
        }

    @Synchronized
    private fun replaceInstalled(
        core: GameCore, source: GameCoreSource, partial: File, origin: String, archiveSha256: String,
        checkActive: () -> Unit,
    ): File {
        checkActive()
        if (source.experimentalProfile == null) migrateLegacyBuildbot(core)
        recoverCoreSlots(core, source)
        checkActive()
        val slot = directory(source)
        val target = File(slot, "${core.id}_libretro_android.so")
        val backupActive = compatibleBinary(target)
        val stagedInfo = File.createTempFile("core-origin-", ".tmp", slot)
        try {
            checkActive()
            writeCoreLocalMetadata(stagedInfo,
                json.encodeToString(GameCoreInfo.serializer(),
                    GameCoreInfo(origin, System.currentTimeMillis(), archiveSha256.lowercase())),
                MAX_CORE_INFO_BYTES, checkActive)
            checkActive()
            GameCoreSlotTransaction(slot, core.id, checkActive).install(partial, stagedInfo, backupActive)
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

    /**
     * Downloadable slots of [core] that hold an installed binary: the signed public variants and
     * an accepted buildbot core. Local imports and retired diagnostic slots have no source to
     * update from and are left alone.
     */
    fun installedUpdatableSources(core: GameCore): List<GameCoreSource> {
        val currentAbi = abi ?: return emptyList()
        if (core.supportedAbis.isNotEmpty() && currentAbi !in core.supportedAbis) return emptyList()
        return (GameCoreSource.publicVariants + GameCoreSource.BUILDBOT)
            .filter { it.supportsCore(core, currentAbi) && installed(core, it) != null }
            .distinctBy { file(core, it).path }
    }

    /**
     * Whether [source] offers a different build than the installed one. A signed core is current
     * when the channel's archive digest equals the recorded one; installs without a recorded
     * digest and buildbot cores (unversioned nightlies) are always refreshed.
     */
    suspend fun updateAvailable(core: GameCore, source: GameCoreSource): Boolean {
        if (source == GameCoreSource.BUILDBOT) return true
        val currentAbi = abi ?: return false
        // Never report "current" just because the signed channel could not be reached.
        if (!channel.available) throw IOException("Signed core channel unavailable")
        val found = channel.build(core, currentAbi, source) ?: return false
        val recorded = info(core, source)?.archiveSha256.orEmpty()
        return recorded.isEmpty() || !recorded.equals(found.build.sha256, ignoreCase = true)
    }

    /**
     * Brings every already loaded core to the newest build of the slot it was loaded from, one
     * core after another. Cores that are not loaded are never fetched, and a failure of one core
     * does not stop the others. [onCore] reports the core being checked (index from 1).
     */
    suspend fun updateInstalled(
        onCore: (core: GameCore, index: Int, total: Int) -> Unit,
        onProgress: (core: GameCore, progress: Float?) -> Unit,
    ): GameCoreUpdateSummary {
        val targets = GameSystems.cores.flatMap { core -> installedUpdatableSources(core).map { core to it } }
        var updated = 0
        var current = 0
        val failed = mutableListOf<Pair<String, String>>()
        targets.forEachIndexed { index, (core, source) ->
            currentCoroutineContext().ensureActive()
            onCore(core, index + 1, targets.size)
            try {
                if (updateAvailable(core, source)) {
                    download(core, source) { onProgress(core, it) }
                    updated++
                } else {
                    current++
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failed += core.name to (error.message ?: error.javaClass.simpleName)
            }
        }
        return GameCoreUpdateSummary(updated, current, failed)
    }

    /** Where the installed core came from and when, or null (older installs, none). */
    @Synchronized
    fun info(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO): GameCoreInfo? {
        if (runCatching { recoverCoreSlots(core, source) }.isFailure) return null
        val slot = lookupSlot(core, source)
        if (!slot.regular || slot.binary.length() <= 0 || !slot.matches(source)) return null
        return slot.info ?: GameCoreInfo(SOURCE_UNKNOWN, slot.binary.lastModified())
    }

    private fun readInfo(path: File): GameCoreInfo? = runCatching {
        json.decodeFromString(GameCoreInfo.serializer(), readCoreLocalMetadata(path, MAX_CORE_INFO_BYTES))
    }.getOrNull()

    /** The options [core] declared when it last ran (key → description), for settings outside a game. */
    fun saveDeclaredOptions(core: GameCore, options: List<Pair<String, String?>>) {
        if (options.isEmpty()) return
        runBestEffort {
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

    companion object {
        /** [GameCoreInfo.origin] of cores from the libretro buildbot. */
        const val SOURCE_BUILDBOT = "buildbot"
        const val SOURCE_UNKNOWN = "unknown"
        /** [GameCoreInfo.origin] prefix of cores from the app's own signed build, followed by the release tag. */
        const val SOURCE_AMBIENT_PREFIX = "ambient:"
        const val SOURCE_EXPERIMENT_PREFIX = "experiment:"
        private const val MAX_CORE_ZIP = MAX_SIGNED_CORE_ARCHIVE_BYTES
        private const val MAX_CORE_BINARY = 128L * 1024 * 1024
        private const val MAX_CORE_INFO_BYTES = 64 * 1024
        private const val MAX_CORE_OPTIONS_BYTES = 2 * 1024 * 1024
        private val json = Json { ignoreUnknownKeys = true }
        private val declaredSerializer = kotlinx.serialization.builtins.ListSerializer(GameCoreDeclaredOption.serializer())
        const val BUILDBOT = "https://buildbot.libretro.com/nightly/android/latest"
        val BUILDBOT_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

        /** Device page size; a non-power-of-two answer (e.g. a JVM test runtime's 0) means 4 KiB. */
        fun pageSize(): Long = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrNull()
            ?.takeIf { it > 0 && (it and (it - 1)) == 0L } ?: 4096L

        /**
         * Checks that [file] is an ELF shared object whose loadable segments fit [pageSize]: a core
         * built for 4 KB pages fails to load on a 16 KB device.
         */
        fun checkElf(file: File, pageSize: Long, expectedAbi: String? = null) =
            validateCoreElf(file, pageSize, expectedAbi)

    }
}
