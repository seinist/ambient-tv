package com.ambient.tv.ui.games

import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.diagnostics.DiagnosticLog
import com.ambient.tv.games.GameBiosManager
import com.ambient.tv.games.GameBiosStatus
import com.ambient.tv.games.GameCore
import com.ambient.tv.games.GameCoreExperiment
import com.ambient.tv.games.GameCoreIncompatibleException
import com.ambient.tv.games.GameCoreBuildbotConsentRequired
import com.ambient.tv.games.GameCoreSource
import com.ambient.tv.games.GameSettings
import com.ambient.tv.games.GameCoreManager
import com.ambient.tv.games.GameCoreLaunchResolution
import com.ambient.tv.games.resolveGameCoreLaunch
import com.ambient.tv.games.GameDirectUnavailableException
import com.ambient.tv.games.GameRomPreparer
import com.ambient.tv.games.GameStateEntry
import com.ambient.tv.games.GameStateKind
import com.ambient.tv.games.GameStateStore
import com.ambient.tv.games.GameStorage
import com.ambient.tv.games.GameSystems
import com.ambient.tv.games.PreparedGame
import com.ambient.tv.games.UnknownGameException
import com.ambient.tv.util.runBestEffort
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * One native game session. Identity must differ on every start, even for the same ROM/core:
 * a fast restart may replace Ready before Compose observes the intermediate Preparing state.
 */
class GameSession(
    val game: PreparedGame,
    /** The core playing it (the game's or the system's choice). */
    val core: GameCore,
    /** Ask GPU cores for Vulkan (setting); off after Vulkan failed in this run. */
    val vulkan: Boolean,
    val coreFile: File,
    val coreStamp: String,
    val systemDirectory: File,
    val savesDirectory: File,
    val sram: ByteArray?,
    /** The automatic state to continue from, if its core identity matches. */
    val autoState: ByteArray?,
    /** Initial signed shader is verified during the existing IO preparation, not Compose. */
    val initialPackSelection: String? = null,
    val initialPackConfig: com.ambient.tv.games.RetroShaderConfig.Custom? = null,
    val coreSource: GameCoreSource = GameCoreSource.AUTO,
    val initialPackDigest: String? = null,
)

sealed interface GameUiState {
    /** Copying the game; [progress] 0…1 or null while unknown. */
    data class Preparing(val progress: Float?) : GameUiState
    /** The system's core is not installed yet: the user decides whether to load it. */
    data class NeedsCore(val game: PreparedGame, val core: GameCore, val sourceUrl: String?, val source: GameCoreSource = GameCoreSource.AUTO) : GameUiState
    data class ConfirmBuildbot(val game: PreparedGame, val core: GameCore, val reason: String) : GameUiState
    data class DownloadingCore(val game: PreparedGame, val core: GameCore, val progress: Float?) : GameUiState
    data class Ready(val session: GameSession) : GameUiState
    data class Failed(val reason: GameFailure, val detail: String? = null) : GameUiState
}

enum class GameFailure { NOT_FOUND, UNKNOWN_SYSTEM, DIRECT_ACCESS, CORE_DOWNLOAD, CORE_INCOMPATIBLE, NO_ABI, NO_VULKAN, BIOS_MISSING, PREVIOUS_SESSION, START }

@HiltViewModel
class GamePlayerViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val preparer: GameRomPreparer,
    private val cores: GameCoreManager,
    private val storage: GameStorage,
    private val states: GameStateStore,
    private val bios: GameBiosManager,
    private val files: FileStore,
    private val gameLibrary: com.ambient.tv.games.library.GameLibraryRepository,
    val retroAchievements: com.ambient.tv.games.RetroAchievementsClient,
    private val cheatStore: com.ambient.tv.games.GameCheatStore,
    val shaderPacks: com.ambient.tv.games.GameShaderPackStore,
    private val remoteData: com.ambient.tv.romm.RommGameData,
    private val rommLibrary: com.ambient.tv.romm.RommLibrary,
    @dagger.hilt.android.qualifiers.ApplicationContext appContext: android.content.Context,
) : ViewModel() {
    /** Vulkan 1.1 on the device; without it every core starts with OpenGL ES (PackageManager only). */
    private val deviceGameVulkan = com.ambient.tv.diagnostics.DeviceCapabilities.gameVulkan(appContext)
    private val process64Bit = android.os.Process.is64Bit()
    private val fileId: String = checkNotNull(saved.get<String>("fileId")) { "fileId" }
    /** A game from a RomM server: its firmware, saves and states are the server's. */
    val remote: Boolean = com.ambient.tv.romm.RommKeys.owns(fileId)
    /** Per game: how its saves and states stand compared with the RomM server. */
    val remoteSync: StateFlow<Map<String, com.ambient.tv.romm.RommSyncState>> = remoteData.syncStates
    private val assignedSystem: String? = saved.get<String>("system")?.takeIf(String::isNotBlank)
    private val savedArguments = saved
    val testingCore: Boolean get() = !savedArguments.get<String>("experiment").isNullOrBlank()
    /** "Start over" from the detail page: applies to the first start only, not to later restarts. */
    private var startFresh: Boolean = saved.get<Boolean>("fresh") == true
    private val mutable = MutableStateFlow<GameUiState>(GameUiState.Preparing(null))
    val state: StateFlow<GameUiState> = mutable.asStateFlow()
    private val stateList = MutableStateFlow<List<GameStateEntry>>(emptyList())
    /** Save states of the running game: automatic, undo, then the user's newest first. */
    val saveStates: StateFlow<List<GameStateEntry>> = stateList.asStateFlow()
    private var job: Job? = null
    private val launchSerial = GameLaunchSerial()
    private val launchProgress = GameLaunchProgress<GameUiState> { mutable.value = it }
    private var prepared: PreparedGame? = null
    private var forceCache = false
    private var directFailed = false
    private var recordedSession: GameSession? = null

    /** A failed direct mount or unsupported core can be retried with a LOCAL COPY only by consent. */
    val canUseCache: Boolean get() = directFailed && !forceCache
    fun retryWithCache() {
        forceCache = true
        load()
    }

    override fun onCleared() {
        launchProgress.invalidate()
        job?.cancel()
        val active = launchSerial.active
        active?.cancel()
        // An older operation can still be unwinding while its replacement waits for the mutex.
        // Do not close the prepared mount under a running IO operation.
        val owned = prepared
        prepared = null
        val release = {
            runCatching { owned?.close() }.onFailure {
                timber.log.Timber.w(it, "Could not release cleared game preparation")
            }
            Unit
        }
        if (active == null) release()
        else active.invokeOnCompletion { release() }
        super.onCleared()
    }

    /** Serialize actual work even across three or more rapidly replaced/cancelled requests. */
    private fun launchOperation(block: suspend () -> Unit) {
        job?.cancel()
        val next = viewModelScope.launch(start = CoroutineStart.LAZY) {
            launchSerial.run {
                val operation = currentCoroutineContext()[Job]
                try {
                    currentCoroutineContext().ensureActive()
                    block()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (job === operation) publishLaunchState(GameUiState.Failed(GameFailure.START, error.message), error)
                } finally {
                    // A terminal failure needs no mounted source; retry will prepare it anew.
                    if (job === operation && mutable.value is GameUiState.Failed) {
                        val owned = prepared
                        prepared = null
                        runCatching { owned?.close() }.onFailure {
                            timber.log.Timber.w(it, "Could not release failed game preparation")
                        }
                    }
                }
            }
        }
        // Assign before starting: Main.immediate can enter the operation synchronously.
        job = next
        next.start()
    }

    init { load() }

    fun retry() = load()

    fun startRegular() {
        savedArguments["experiment"] = ""
        restart(retryVulkan = true)
    }

    /** Vulkan did not come up in this run: the game starts again with OpenGL ES. */
    private var vulkanFailed = false

    /** Starts the game again (after its core or graphics interface was changed). */
    fun restart(retryVulkan: Boolean = false) {
        if (retryVulkan) vulkanFailed = false
        load()
    }

    /** The core failed while Vulkan was asked for: try once more with OpenGL ES. */
    fun retryWithoutVulkan(errorCode: Int? = null): Boolean {
        val core = (state.value as? GameUiState.Ready)?.session?.core
        if (vulkanFailed || core?.requiresVulkan == true) {
            if (core?.requiresVulkan == true) com.ambient.tv.diagnostics.DiagnosticLog.warn("games",
                "Vulkan did not start (error $errorCode) and core=${core.id} needs it: no OpenGL ES fallback")
            return false
        }
        com.ambient.tv.diagnostics.DiagnosticLog.warn("games",
            "Vulkan did not start (error $errorCode) core=${core?.id}: starting again with OpenGL ES")
        vulkanFailed = true
        com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.GAME_VULKAN, core?.id)
        load()
        return true
    }

    private suspend fun publishLaunchState(value: GameUiState, error: Exception? = null) {
        currentCoroutineContext().ensureActive()
        if (value is GameUiState.Failed) DiagnosticLog.warn("games",
            "Game launch failed reason=${value.reason} system=${prepared?.system?.id ?: assignedSystem ?: "unknown"}", error)
        mutable.value = value
    }

    private fun load() {
        val progress = launchProgress.begin(GameUiState.Preparing(null))
        launchOperation operation@{
            DiagnosticLog.info("games", "Game player preparing system=${assignedSystem ?: "auto"} remote=$remote forceCache=$forceCache")
            prepared?.close()
            prepared = null
            directFailed = false
            if (!withContext(Dispatchers.IO) { LibretroFrontendAvailability.probe() }) {
                progress.close()
                publishLaunchState(GameUiState.Failed(GameFailure.START))
                return@operation
            }
            // A restart may re-stage the same ROM; wait for its native reader to close first.
            try {
                kotlinx.coroutines.runInterruptible(Dispatchers.IO) { gameNativeSessions.awaitClosed() }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                progress.close()
                publishLaunchState(GameUiState.Failed(GameFailure.PREVIOUS_SESSION), error)
                return@operation
            }
            val loadedGame = try {
                val sessionCore = savedArguments.get<String>("experiment")
                    ?.let(GameCoreExperiment::fromSelectionKey)?.coreId
                try {
                    preparer.prepare(fileId, { value -> progress.update(GameUiState.Preparing(value)) }, forceCache, assignedSystem, sessionCore)
                } finally {
                    progress.close()
                }
            } catch (error: GameDirectUnavailableException) {
                directFailed = true
                publishLaunchState(GameUiState.Failed(GameFailure.DIRECT_ACCESS, error.message), error)
                return@operation
            } catch (error: UnknownGameException) {
                publishLaunchState(GameUiState.Failed(GameFailure.UNKNOWN_SYSTEM, error.name), error); return@operation
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                publishLaunchState(GameUiState.Failed(GameFailure.NOT_FOUND, error.message), error); return@operation
            }
            // Keep ownership of any mounted ROM while resolving the very same offline title
            // projection used by the game grid. Never reopen the source or scrape on launch.
            prepared = loadedGame
            val displayTitle = try {
                withContext(Dispatchers.IO) {
                    if (loadedGame.remote != null) rommLibrary.game(loadedGame.fileId, gameLibrary.titleStyle())?.title
                    else gameLibrary.game(loadedGame.fileId)?.title
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                timber.log.Timber.w("Game catalog title unavailable during playback preparation")
                null
            }
            val game = loadedGame.copy(title = displayTitle?.takeIf(String::isNotBlank) ?: loadedGame.title)
            prepared = game
            DiagnosticLog.info("games", "Game content prepared system=${game.system.id} direct=${game.direct} extension=${GameSystems.extension(game.file.name)} engine=${game.system.directoryContent}")
            directFailed = game.direct
            val abi = cores.abi ?: run { publishLaunchState(GameUiState.Failed(GameFailure.NO_ABI)); return@operation }
            val settings = GameSettings.state
            val selection = if (testingCore) GameCoreExperiment.fromSelectionKey(savedArguments.get<String>("experiment").orEmpty()) else null
            val selectedCore = selection?.let { game.system.core(it.coreId) }
            if (testingCore && (selection == null || selectedCore == null ||
                    (selection.source !in GameCoreSource.regular && !settings.coreExperimentsEnabled) ||
                    !selection.source.supportsPlaybackPreference(selectedCore, abi))) {
                publishLaunchState(GameUiState.Failed(GameFailure.CORE_INCOMPATIBLE))
                return@operation
            }
            // Remote firmware must be synchronized before selecting a compatible emulator.
            if (game.remote != null) remoteData.syncFirmware(game)
            val candidates = selectedCore?.let { listOf(it) } ?: settings.automaticCoreCandidates(
                game.system, game.saveKey, GameSystems.extension(game.file.name),
                // Engine content is staged in its game directory (baseq2, rogue, ...).
                contentRoot = game.file.parentFile?.name?.lowercase(java.util.Locale.ROOT)
                    ?.takeIf { game.system.directoryContent },
            )
            val source = selection?.source ?: settings.gameCoreSource(game.system, game.saveKey)
            // Exact origins remain pinned; optimized profiles are preferences within an emulator.
            val exactSource = source.takeIf { it != GameCoreSource.AUTO && it !in GameCoreSource.publicExperiments &&
                (selection != null || settings.exactGameCoreSource(game.system, game.saveKey)) }
            val extension = GameSystems.extension(game.file.name)
            // Resolve the complete launch plan in strategy order. Firmware checks are lazy;
            // integrity, transport and cancellation errors must stop automatic fallback.
            val resolution = try {
                resolveGameCoreLaunch(candidates, abi, exactSource, missingFirmware = { candidate ->
                    withContext(Dispatchers.IO) {
                        bios.missingRequired(game.system, extension, candidate, storage.systemDirectory(game),
                            settings.effectiveCoreOptions(candidate, game.saveKey))?.file
                    }
                }) { candidate ->
                    if (source == GameCoreSource.AUTO) cores.resolveAutomaticSource(candidate, settings.coreStrategy)
                    else cores.resolvePreferredSource(candidate, source)
                }
            } catch (error: GameCoreIncompatibleException) {
                publishLaunchState(GameUiState.Failed(GameFailure.CORE_INCOMPATIBLE, error.message), error)
                return@operation
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                publishLaunchState(GameUiState.Failed(GameFailure.CORE_DOWNLOAD, error.message), error)
                return@operation
            }
            val chosen = resolution.core
            val decision = when (resolution) {
                is GameCoreLaunchResolution.Ready -> "ready:${resolution.source.key}"
                is GameCoreLaunchResolution.Consent -> "consent"
                is GameCoreLaunchResolution.NoAbi -> "no-abi"
                is GameCoreLaunchResolution.Incompatible -> "incompatible"
                is GameCoreLaunchResolution.MissingFirmware -> "missing-firmware"
            }
            DiagnosticLog.info("games", "Game core resolved system=${game.system.id} core=${chosen.id} abi=$abi decision=$decision")
            // A Vulkan-only core (e.g. Cemu) cannot start without Vulkan 1.1: say so instead of failing in the core.
            if (chosen.requiresVulkan && !deviceGameVulkan) {
                com.ambient.tv.diagnostics.DiagnosticLog.warn("games", "core=${chosen.id} needs Vulkan 1.1; device has none")
                publishLaunchState(GameUiState.Failed(GameFailure.NO_VULKAN, chosen.name))
                return@operation
            }
            when (resolution) {
                is GameCoreLaunchResolution.NoAbi -> {
                    publishLaunchState(GameUiState.Failed(GameFailure.NO_ABI, chosen.name))
                    return@operation
                }
                is GameCoreLaunchResolution.Incompatible -> {
                    publishLaunchState(GameUiState.Failed(GameFailure.CORE_INCOMPATIBLE, chosen.name))
                    return@operation
                }
                is GameCoreLaunchResolution.MissingFirmware -> {
                    publishLaunchState(GameUiState.Failed(GameFailure.BIOS_MISSING, resolution.file))
                    return@operation
                }
                else -> Unit
            }
            // Check the actual selected emulator, not the initial strategy preference.
            if (game.direct && !chosen.directFile) {
                currentCoroutineContext().ensureActive()
                forceCache = true
                load()
                return@operation
            }
            when (resolution) {
                is GameCoreLaunchResolution.Consent ->
                    publishLaunchState(GameUiState.ConfirmBuildbot(game, chosen, resolution.reason))
                is GameCoreLaunchResolution.Ready -> {
                    val core = cores.installed(chosen, resolution.source)
                    if (core == null) publishLaunchState(GameUiState.NeedsCore(game, chosen, cores.sourceUrl(chosen), resolution.source))
                    else start(game, chosen, core, resolution.source)
                }
            }
        }
    }

    /** The user agreed to load the core for this system. */
    fun downloadCore() {
        val needed = state.value as? GameUiState.NeedsCore ?: return
        downloadCoreFrom(needed.game, needed.core, needed.source)
    }
    /** User-facing confirmation after AUTO would otherwise switch to unsigned native code. */
    fun confirmBuildbotCore() {
        val needed = state.value as? GameUiState.ConfirmBuildbot ?: return
        downloadCoreFrom(needed.game, needed.core, GameCoreSource.BUILDBOT)
    }

    private fun downloadCoreFrom(game: PreparedGame, chosen: GameCore, source: GameCoreSource) {
        val progress = launchProgress.begin(GameUiState.DownloadingCore(game, chosen, null))
        launchOperation operation@{
            val file = try {
                try {
                    cores.download(chosen, source) { value ->
                        progress.update(GameUiState.DownloadingCore(game, chosen, value))
                    }
                } finally {
                    progress.close()
                }
            } catch (error: GameCoreBuildbotConsentRequired) {
                publishLaunchState(GameUiState.ConfirmBuildbot(game, chosen, error.message.orEmpty()))
                return@operation
            } catch (error: GameCoreIncompatibleException) {
                publishLaunchState(GameUiState.Failed(GameFailure.CORE_INCOMPATIBLE, error.message), error); return@operation
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                publishLaunchState(GameUiState.Failed(GameFailure.CORE_DOWNLOAD, error.message), error); return@operation
            }
            start(game, chosen, file, source)
        }
    }

    private suspend fun start(originalGame: PreparedGame, chosen: GameCore, core: File, source: GameCoreSource) {
        val game = originalGame.copy(experimentalProfile = source.experimentalProfile)
        try {
            withContext(Dispatchers.IO) {
                kotlinx.coroutines.runInterruptible {
                    gameNativeSessions.awaitClosed()
                    GameCheckpointIo.awaitPendingWrites(setOf(
                        checkpointTarget(game, GameCheckpointTarget.Part.SRAM),
                        checkpointTarget(game, GameCheckpointTarget.Part.AUTO),
                    ))
                }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            publishLaunchState(GameUiState.Failed(GameFailure.PREVIOUS_SESSION), error)
            return
        }
        val initialPackSelection = GameSettings.state.packShader(game.system, game.saveKey)
        val stamp = try {
            kotlinx.coroutines.runInterruptible(Dispatchers.IO) { GameStateStore.coreStamp(core) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            publishLaunchState(GameUiState.Failed(GameFailure.CORE_INCOMPATIBLE, error.message), error)
            return
        }
        val fresh = startFresh
        val session = withContext(Dispatchers.IO) {
            // A RomM game continues from the server's saves and states (the last copy when offline).
            if (game.remote != null) remoteData.beforeStart(game, chosen.id, stamp)
            val initialPack = shaderPacks.resolve(initialPackSelection)
            val systemDirectory = storage.systemDirectory(game)
            val savesDirectory = storage.savesDirectory(game)
            val sram = storage.read(storage.sramFile(game))
            // Do the other fallible preparation first. Preserve and retire AUTO atomically
            // against all app-side writers of this store, with cancellation before deletion.
            val context = currentCoroutineContext()
            if (fresh) states.prepareFreshStart(game, chosen.id) { context.ensureActive() }
            val auto = if (fresh || !chosen.saveStates) null else
                states.entry(game, GameStateKind.AUTO)?.takeIf { GameStateStore.compatible(it, chosen.id) }
            GameSession(
                game = game,
                core = chosen,
                vulkan = com.ambient.tv.games.GameSettings.state.vulkan(chosen) && (chosen.requiresVulkan ||
                    !vulkanFailed && deviceGameVulkan && !gameVulkanNeedsLleRsp(chosen.id, process64Bit)),
                coreFile = core,
                coreStamp = stamp,
                systemDirectory = systemDirectory,
                savesDirectory = savesDirectory,
                sram = sram,
                autoState = auto?.let { states.read(game, it) },
                initialPackSelection = initialPackSelection,
                initialPackConfig = initialPack?.first,
                initialPackDigest = initialPack?.second,
                coreSource = source,
            ).also { session ->
                com.ambient.tv.diagnostics.DiagnosticLog.info("games", "Game start system=${game.system.id} core=${chosen.id} graphics=" +
                    (if (session.vulkan) "vulkan" else if (chosen.hardware && !chosen.vulkanOrSoftware) "opengl-es" else "software") +
                    " vulkanSupported=${chosen.supportsVulkan} vulkanRequired=${chosen.requiresVulkan}" +
                    " vulkanChosen=${com.ambient.tv.games.GameSettings.state.vulkan(chosen)} vulkanFailedBefore=$vulkanFailed" +
                    " lleRspOn32Bit=${gameVulkanNeedsLleRsp(chosen.id, process64Bit)}")
                refreshStates(game)
            }
        }
        currentCoroutineContext().ensureActive()
        // "Start over" moved the automatic state: the server follows.
        if (game.remote != null) remoteData.scheduleUpload(game, chosen.id)
        // Consume the fresh-start intent only on the main thread and after preparation succeeds.
        if (fresh) {
            savedArguments["fresh"] = false
            startFresh = false
        }
        publishLaunchState(GameUiState.Ready(session))
    }

    private fun refreshStates(game: PreparedGame) {
        // A checkpoint scan can race a manual save/delete. Retry the disk snapshot
        // when another refresh publishes first instead of restoring an older list.
        stateList.update { states.list(game) }
    }

    fun biosStatus(game: PreparedGame): List<GameBiosStatus> = bios.status(game.system, storage.systemDirectory(game))

    /** The library cover for the OSD header, like the artwork other players show; null outside the library. */
    suspend fun coverUrl(): String? = withContext(Dispatchers.IO) {
        if (remote) return@withContext runCatching { rommLibrary.game(fileId)?.coverPath }.getOrNull()
        runCatching { gameLibrary.game(fileId)?.coverPath }.getOrNull()
            ?.let { android.net.Uri.fromFile(java.io.File(it)).toString() }
    }

    /** Sends this game's saves and states to its RomM server (after a change); nothing for local games. */
    private fun upload(game: PreparedGame, coreId: String? = null) {
        if (game.remote == null) return
        val core = coreId ?: (state.value as? GameUiState.Ready)?.session?.core?.id
            ?: GameSettings.state.gameCore(game.system, game.saveKey).id
        remoteData.scheduleUpload(game, core)
    }

    /**
     * Record history only after Libretro actually renders its first game frame.
     * Missing cores, failed mounts and crashing cores must not pollute Recent games.
     */
    fun firstFrameRendered(session: GameSession) {
        if ((mutable.value as? GameUiState.Ready)?.session !== session ||
            recordedSession === session) return
        recordedSession = session
        viewModelScope.launch(Dispatchers.IO) {
            if (session.game.remote != null) {
                runBestEffort { rommLibrary.recordPlayed(session.game.fileId) }
                return@launch
            }
            runBestEffort {
                files.awaitReady()
                files.record(session.game.entry)
            }
            runBestEffort { gameLibrary.recordPlayed(session.game.fileId) }
        }
    }

    /** The core failed to load or crashed while starting. */
    fun failed(session: GameSession, detail: String?) {
        if ((mutable.value as? GameUiState.Ready)?.session !== session) return
        DiagnosticLog.warn("games", "Game native launch failed system=${session.game.system.id} core=${session.core.id}")
        mutable.value = GameUiState.Failed(GameFailure.START, detail)
    }

    internal fun previousSessionUnavailable(session: GameSession) {
        if ((mutable.value as? GameUiState.Ready)?.session !== session) return
        DiagnosticLog.warn("games", "Game native session unavailable system=${session.game.system.id} core=${session.core.id}")
        mutable.value = GameUiState.Failed(GameFailure.PREVIOUS_SESSION)
    }

    /** Removes a core (e.g. after it failed) so the next start loads it again. */
    /** A corrupt update can be replaced by its previous installed core without downloading. */
    fun rollbackCore(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO): Boolean = cores.rollback(core, source)
    fun removeCore(core: GameCore, source: GameCoreSource = GameCoreSource.AUTO, keepPrevious: Boolean = false) =
        cores.remove(core, source, keepPrevious)

    fun cheats(game: PreparedGame): List<com.ambient.tv.games.GameCheat> = cheatStore.load(game)

    fun saveCheats(game: PreparedGame, cheats: List<com.ambient.tv.games.GameCheat>) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { cheatStore.save(game, cheats) }
    }

    suspend fun databaseCheats(game: PreparedGame): List<com.ambient.tv.games.GameCheat> = cheatStore.fromDatabase(game)

    /** Remembers what [core] declares, so settings can offer its options outside a game. */
    fun saveDeclaredOptions(core: GameCore, options: List<Pair<String, String?>>) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { cores.saveDeclaredOptions(core, options) }
    }

    private fun checkpointTarget(game: PreparedGame, part: GameCheckpointTarget.Part) =
        GameCheckpointTarget(game.remote?.serverKey, game.saveKey, part)

    /** Reserve before GL capture; disk/JPEG work outlives the screen on the serial IO queue. */
    internal fun reserveCheckpoint(session: GameSession, screenshot: Bitmap?): GameCheckpointTicket<GameCheckpointCapture> {
        val game = session.game
        val sramTarget = checkpointTarget(game, GameCheckpointTarget.Part.SRAM)
        val autoTarget = checkpointTarget(game, GameCheckpointTarget.Part.AUTO)
        return GameCheckpointIo.reserve(
            targets = setOf(sramTarget, autoTarget),
            select = { capture ->
                buildSet {
                    if (capture.sram != null) add(sramTarget)
                    if (capture.auto != null) add(autoTarget)
                }
            },
            captureFailure = { it.failure },
        ) { capture, active ->
            // Persist each independent file even if its sibling fails, but report the error to
            // the next preparation instead of silently publishing an apparently successful save.
            var failure: Throwable? = null
            fun attempt(step: () -> Unit) {
                runCatching(step).onFailure { error ->
                    val previous = failure
                    if (previous == null) failure = error
                    else if (previous !== error) previous.addSuppressed(error)
                }
            }
            if (sramTarget in active) attempt {
                storage.write(storage.sramFile(game), checkNotNull(capture.sram))
            }
            if (autoTarget in active) attempt {
                states.save(game, GameStateKind.AUTO, checkNotNull(capture.auto), screenshot, session.coreStamp,
                    coreId = session.core.id)
            }
            attempt { refreshStates(game) }
            failure?.let { throw it }
            upload(game, session.core.id)
        }
    }

    suspend fun saveState(session: GameSession, kind: GameStateKind, bytes: ByteArray, screenshot: Bitmap?): GameStateEntry = withContext(Dispatchers.IO) {
        val entry = states.save(session.game, kind, bytes, screenshot, session.coreStamp, coreId = session.core.id)
        refreshStates(session.game)
        upload(session.game, session.core.id)
        entry
    }

    suspend fun readState(game: PreparedGame, entry: GameStateEntry): ByteArray? =
        withContext(Dispatchers.IO) { states.read(game, entry) }

    suspend fun archiveRejectedAuto(session: GameSession, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        states.archiveAutomatic(session.game, bytes).also { archived ->
            if (archived) {
                refreshStates(session.game)
                upload(session.game, session.core.id)
            }
        }
    }

    fun screenshot(game: PreparedGame, entry: GameStateEntry): File? = states.screenshot(game, entry)

    fun latestManualState(game: PreparedGame): GameStateEntry? =
        stateList.value.filter { it.kind == GameStateKind.MANUAL }
            .maxWithOrNull(compareBy<GameStateEntry> { it.createdAt }.thenBy { it.number })

    suspend fun renameState(game: PreparedGame, entry: GameStateEntry, label: String) = withContext(Dispatchers.IO) {
        states.rename(game, entry, label)
        refreshStates(game)
        upload(game)
    }

    fun deleteState(game: PreparedGame, entry: GameStateEntry) {
        val remove = {
            states.delete(game, entry)
            refreshStates(game)
            upload(game)
        }
        // Only AUTO shares files with asynchronous checkpoints. Fence its deletion like
        // "Start over", including captures that complete late after the IO wait timed out.
        if (entry.kind == GameStateKind.AUTO)
            GameCheckpointIo.execute(checkpointTarget(game, GameCheckpointTarget.Part.AUTO), remove)
        else viewModelScope.launch(Dispatchers.IO) { remove() }
    }

    /** "Start over": the next start does not continue from the automatic state. */
    fun clearAutoState(game: PreparedGame) {
        // Ordered after an earlier background save, so it cannot resurrect an old auto-state.
        GameCheckpointIo.execute(checkpointTarget(game, GameCheckpointTarget.Part.AUTO)) {
            states.entry(game, GameStateKind.AUTO)?.let { states.delete(game, it) }
            refreshStates(game)
            upload(game)
        }
    }
}
